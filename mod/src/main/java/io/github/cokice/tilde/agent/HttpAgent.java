package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.cokice.tilde.BridgeException;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import io.github.cokice.tilde.service.CommandService;
import io.github.cokice.tilde.service.ConfirmService;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * {@code POST /agent {message, as?, confirm?: "deny"|"approve"|"ask", reset?}}: runs one assistant request and returns
 * the transcript. For automated tests; players use /ai in chat.
 */
public final class HttpAgent {
	private HttpAgent() {
	}

	private static final class Collector implements AgentSession.Output {
		final JsonArray steps = new JsonArray();
		final CompletableFuture<JsonObject> done = new CompletableFuture<>();

		private void step(final String kind, final String text) {
			JsonObject step = new JsonObject();
			step.addProperty(kind, text);
			synchronized (this.steps) {
				this.steps.add(step);
			}
		}

		@Override
		public void thinking() {
		}

		@Override
		public void step(final String line, final JsonObject result) {
			this.step(Json.getBool(result, "ok", true) ? "tool" : "tool_failed", line);
		}

		@Override
		public void said(final String text) {
			this.step("said", text);
		}

		@Override
		public void thought(final String text) {
			this.step("thought", text);
		}

		@Override
		public void memory(final String text, final String undoToken) {
			this.step("memory", text);
		}

		@Override
		public void notice(final String text) {
			this.step("notice", text);
		}

		volatile @org.jspecify.annotations.Nullable Usage usage;

		@Override
		public void usage(final Usage usage) {
			this.usage = usage;
		}

		@Override
		public void reply(final String text) {
			this.finish(true, text);
		}

		@Override
		public void error(final String text) {
			this.finish(false, text);
		}

		private void finish(final boolean ok, final String text) {
			JsonObject result = new JsonObject();
			result.addProperty("ok", ok);
			result.addProperty(ok ? "reply" : "error", text);
			synchronized (this.steps) {
				result.add("steps", this.steps.deepCopy());
			}
			Usage used = this.usage;
			if (used != null) {
				result.add("usage", used.toJson());
			}
			this.done.complete(result);
		}
	}

	/**
	 * {@code POST /tool {name, arguments, as?, confirm?}}: runs one assistant tool directly, without the model,
	 * so the safety gates can be tested deterministically.
	 */
	public static CompletableFuture<JsonObject> tool(final Tilde bridge, final JsonObject body) {
		String name = Json.getString(body, "name", null);
		if (name == null) {
			throw new BridgeException("bad_request", "'name' is required");
		}
		String arguments = body.has("arguments") ? Json.COMPACT.toJson(body.get("arguments")) : "{}";
		ConfirmService.Answer reply = switch (Json.getString(body, "confirm", "deny")) {
			case "approve" -> ConfirmService.Answer.ALLOW;
			case "approve_all" -> ConfirmService.Answer.ALLOW_ALL;
			default -> ConfirmService.Answer.DENY;
		};
		String mode = Json.getString(body, "mode", null);
		String as = Json.getString(body, "as", null);
		return bridge.onServer(server -> {
			CommandService.Executor executor = CommandService.resolveExecutor(server, as);
			return executor.player() == null ? null : executor.player().getPlainTextName();
		}).thenApplyAsync(player -> {
			JsonArray confirmations = new JsonArray();
			ToolRunner runner = new ToolRunner(bridge, bridge.agent(), player, (command, risks, reason) -> {
				JsonObject asked = new JsonObject();
				asked.addProperty("command", command);
				asked.add("risks", Json.strings(risks));
				asked.addProperty("approved", reply != ConfirmService.Answer.DENY);
				confirmations.add(asked);
				return reply;
			});
			runner.modeOverride = mode;
			runner.treatAsMod = Json.getString(body, "treat_as_mod", null);
			JsonObject result = new JsonObject();
			result.add("result", runner.call(name, arguments));
			// "then": more calls on the same runner, like later steps of one request (e.g. a fix after a failure).
			if (body.has("then") && body.get("then").isJsonArray()) {
				JsonArray later = new JsonArray();
				for (var step : body.getAsJsonArray("then")) {
					JsonObject call = step.getAsJsonObject();
					later.add(runner.call(Json.getString(call, "name", ""), call.has("arguments") ? Json.COMPACT.toJson(call.get("arguments")) : "{}"));
				}
				result.add("then", later);
			}
			result.add("confirmations", confirmations);
			result.addProperty("ok", true);
			return result;
		});
	}

	public static CompletableFuture<JsonObject> handle(final Tilde bridge, final JsonObject body) {
		String message = Json.getString(body, "message", null);
		if (message == null || message.isBlank()) {
			throw new BridgeException("bad_request", "'message' is required");
		}
		String confirmMode = Json.getString(body, "confirm", "deny");
		if (!List.of("deny", "approve", "ask").contains(confirmMode)) {
			throw new BridgeException("bad_request", "'confirm' must be deny, approve or ask");
		}
		String as = Json.getString(body, "as", null);
		return bridge.onServer(server -> {
			CommandService.Executor executor = CommandService.resolveExecutor(server, as);
			return executor.player() == null ? null : executor.player().getPlainTextName();
		}).thenCompose(player -> {
			String key = "http:" + (player == null ? "console" : player);
			AgentManager agent = bridge.agent();
			if (Json.getBool(body, "reset", false)) {
				agent.forget(key);
			}
			Collector out = new Collector();
			JsonArray confirmations = new JsonArray();
			ToolRunner.Confirmer confirmer = (command, risks, reason) -> {
				JsonObject asked = new JsonObject();
				asked.addProperty("command", command);
				asked.add("risks", Json.strings(risks));
				ConfirmService.Answer answer = switch (confirmMode) {
					case "approve" -> ConfirmService.Answer.ALLOW;
					case "ask" -> player == null ? ConfirmService.Answer.DENY
						: bridge.confirm().ask(player, command, String.join("；", risks), reason, bridge.config().confirmTimeoutSeconds)
							.get(bridge.config().confirmTimeoutSeconds + 5L, TimeUnit.SECONDS);
					default -> ConfirmService.Answer.DENY;
				};
				asked.addProperty("approved", answer != ConfirmService.Answer.DENY);
				synchronized (confirmations) {
					confirmations.add(asked);
				}
				return answer;
			};
			if (!agent.submit(key, player, message, confirmer, out)) {
				throw new BridgeException("busy", "The previous request of this conversation is still running", 409);
			}
			return out.done.thenApply(result -> {
				result.addProperty("as", player == null ? "console" : player);
				synchronized (confirmations) {
					result.add("confirmations", confirmations.deepCopy());
				}
				return result;
			});
		});
	}
}
