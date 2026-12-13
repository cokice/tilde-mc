package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.BridgeConfig;
import io.github.cokice.tilde.BridgePaths;
import io.github.cokice.tilde.Json;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/** Chat completions with tool calls against DeepSeek's OpenAI-compatible API. */
public final class DeepSeekClient {
	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
	private final BridgeConfig config;

	public DeepSeekClient(final BridgeConfig config) {
		this.config = config;
	}

	public static final class ApiException extends IOException {
		public ApiException(final String message) {
			super(message);
		}
	}

	/** choices[0].message of a response, and its "usage" (token counts; empty when the API sent none). */
	public record Reply(JsonObject message, JsonObject usage) {
	}

	public Reply chat(final JsonArray messages, final JsonArray tools, final @Nullable Consumer<String> display) throws IOException, InterruptedException {
		String key = this.config.apiKey();
		if (key.isEmpty()) {
			throw new ApiException("没有 DeepSeek 密钥：在 .minecraft/" + BridgePaths.displayRoot() + "/config.json 里填 deepseek_api_key");
		}
		JsonObject body = new JsonObject();
		body.addProperty("model", this.config.deepseekModel);
		body.add("messages", messages);
		body.add("tools", tools);
		body.addProperty("stream", display != null);
		JsonObject thinking = new JsonObject();
		thinking.addProperty("type", this.config.thinking() ? "enabled" : "disabled");
		body.add("thinking", thinking);
		if (this.config.thinking()) {
			body.addProperty("reasoning_effort", this.config.reasoningEffort);
		}

		String base = this.config.deepseekBaseUrl.replaceAll("/+$", "");
		HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/chat/completions"))
			.timeout(Duration.ofSeconds(180))
			.header("Content-Type", "application/json")
			.header("Authorization", "Bearer " + key)
			.POST(HttpRequest.BodyPublishers.ofString(Json.COMPACT.toJson(body), StandardCharsets.UTF_8))
			.build();
		ChatStream stream = display == null ? null : new ChatStream(display);
		HttpResponse<String> response = this.http.send(request, info -> {
			if (stream != null && info.statusCode() == 200 && isStream(info.headers())) {
				return HttpResponse.BodySubscribers.fromLineSubscriber(stream, ignored -> "", StandardCharsets.UTF_8, null);
			}
			return HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
		});
		if (response.statusCode() != 200) {
			throw new ApiException("DeepSeek 返回 HTTP " + response.statusCode() + "：" + errorMessage(response.body()));
		}
		if (stream != null && isStream(response.headers())) {
			return stream.reply();
		}
		// Some compatible endpoints always return a single JSON message.
		JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
		JsonArray choices = json.getAsJsonArray("choices");
		if (choices == null || choices.isEmpty()) {
			throw new ApiException("DeepSeek 没有返回内容");
		}
		JsonObject usage = json.has("usage") && json.get("usage").isJsonObject() ? json.getAsJsonObject("usage") : new JsonObject();
		return new Reply(choices.get(0).getAsJsonObject().getAsJsonObject("message"), usage);
	}

	private static boolean isStream(final java.net.http.HttpHeaders headers) {
		return headers.firstValue("Content-Type").orElse("").toLowerCase(java.util.Locale.ROOT).startsWith("text/event-stream");
	}

	/**
	 * The account balance from GET /user/balance, e.g. "¥23.50" (several currencies joined with " / "); null when
	 * there is no key or the API cannot be reached.
	 */
	public @org.jspecify.annotations.Nullable String balance() {
		String key = this.config.apiKey();
		if (key.isEmpty()) {
			return null;
		}
		try {
			String base = this.config.deepseekBaseUrl.replaceAll("/+$", "");
			HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/user/balance"))
				.timeout(Duration.ofSeconds(15))
				.header("Authorization", "Bearer " + key)
				.GET()
				.build();
			HttpResponse<String> response = this.http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (response.statusCode() != 200) {
				return null;
			}
			JsonArray infos = JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonArray("balance_infos");
			java.util.List<String> parts = new java.util.ArrayList<>();
			for (var info : infos == null ? new JsonArray() : infos) {
				JsonObject entry = info.getAsJsonObject();
				String currency = Json.getString(entry, "currency", "");
				String symbol = switch (currency) {
					case "CNY" -> "¥";
					case "USD" -> "$";
					default -> currency + " ";
				};
				String amount = Json.getString(entry, "total_balance", "?");
				boolean zero;
				try {
					zero = Double.parseDouble(amount) == 0;
				} catch (NumberFormatException e) {
					zero = false;
				}
				// An account usually has one currency in use; "¥112.08 / $0.00" only adds noise.
				if (!zero) {
					parts.add(symbol + amount);
				} else if (parts.isEmpty() && infos.size() == 1) {
					parts.add(symbol + amount);
				}
			}
			return parts.isEmpty() ? (infos == null || infos.isEmpty() ? null : "0") : String.join(" / ", parts);
		} catch (IOException | RuntimeException e) {
			return null;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return null;
		}
	}

	private static String errorMessage(final String body) {
		try {
			JsonObject error = JsonParser.parseString(body).getAsJsonObject().getAsJsonObject("error");
			if (error != null && error.has("message")) {
				return error.get("message").getAsString();
			}
		} catch (RuntimeException ignored) {
		}
		return body.length() > 300 ? body.substring(0, 300) : body;
	}
}
