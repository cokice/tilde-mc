package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/** One player's conversation with the model: history plus the tool loop. Runs on an agent thread, never the server thread. */
public final class AgentSession {
	/** At most this many past user turns (with their tool calls) are kept in the context... */
	private static final int KEEP_TURNS = 8;
	/**
	 * ...and when that is reached, the history is cut down to this many in one go. Cutting one turn per request would
	 * change the start of the history every time, so DeepSeek's prompt cache (which only matches an unchanged
	 * beginning) would miss the whole history on every request.
	 */
	private static final int KEEP_AFTER_TRIM = 4;

	/** Where the conversation shows up: the player's chat, or a collector for the HTTP test endpoint. */
	public interface Output {
		/** The model is being asked (the slow part of each step). */
		void thinking();

		default @Nullable Consumer<String> stream() {
			return null;
		}

		default void working(final String activity) {
		}

		/** One tool call finished; {@code line} is a short description, {@code result} what the tool returned. */
		void step(String line, JsonObject result);

		void said(String text);

		/** The model's reasoning before this step (deep thinking mode only). */
		default void thought(final String text) {
		}

		/** The assistant changed long-term memory; the player must see it, with an [撤销] for {@code undoToken}. */
		default void memory(final String text, final String undoToken) {
		}

		/** Tokens this request used; sent right before {@link #reply} or {@link #error}. */
		default void usage(final Usage usage) {
		}

		/** Something the player must know whatever the model says; shown at once, as its own line. */
		default void notice(final String text) {
		}

		void reply(String text);

		void error(String text);
	}

	private final Tilde bridge;
	private final DeepSeekClient client;
	private final ToolRunner tools;
	private final List<JsonObject> history = new ArrayList<>();
	final AtomicBoolean cancelled = new AtomicBoolean();
	final AtomicBoolean busy = new AtomicBoolean();
	/** The agent thread handling the current request, or null when idle. */
	volatile @Nullable Thread worker;
	/** Remaining snapshots from the last request, for a bare /ai undo. */
	volatile List<String> lastUndoIds = List.of();

	AgentSession(final Tilde bridge, final DeepSeekClient client, final ToolRunner tools) {
		this.bridge = bridge;
		this.client = client;
		this.tools = tools;
	}

	void reset() {
		this.history.clear();
	}

	void restore(final ConversationStore saved) {
		if (!this.history.isEmpty()) {
			return;
		}
		try {
			for (JsonElement item : saved.read()) {
				JsonObject pair = item.getAsJsonObject();
				JsonObject user = new JsonObject();
				user.addProperty("role", "user");
				user.add("content", pair.get("question"));
				JsonObject assistant = new JsonObject();
				assistant.addProperty("role", "assistant");
				assistant.addProperty("reasoning_content", "");
				assistant.add("content", pair.get("answer"));
				this.history.add(user);
				this.history.add(assistant);
			}
		} catch (java.io.IOException e) {
			Tilde.LOGGER.warn("[AI] cannot restore conversation, leaving the file intact", e);
		}
	}

	/** Runs one request; returns the tokens it used. */
	Usage handle(final String userText, final String systemPrompt, final JsonArray toolSpecs, final ToolRunner.Confirmer confirmer, final Output out) {
		Usage usage = new Usage();
		this.run(userText, systemPrompt, toolSpecs, confirmer, out, usage);
		return usage;
	}

	private void run(final String userText, final String systemPrompt, final JsonArray toolSpecs, final ToolRunner.Confirmer confirmer, final Output out, final Usage usage) {
		this.tools.newTurn(confirmer);
		List<String> undoIds = new CopyOnWriteArrayList<>();
		this.lastUndoIds = undoIds;
		this.trimHistory();
		JsonObject user = new JsonObject();
		user.addProperty("role", "user");
		user.addProperty("content", userText);
		this.history.add(user);
		int mark = this.history.size() - 1;

		boolean warnedUndo = false;
		int maxSteps = this.bridge.config().agentMaxSteps;
		for (int step = 0; step < maxSteps; step++) {
			if (this.cancelled.get()) {
				out.usage(usage);
				out.error("已停止。");
				return;
			}
			JsonObject message;
			out.thinking();
			try {
				DeepSeekClient.Reply reply = this.client.chat(this.messages(systemPrompt), toolSpecs, out.stream());
				message = reply.message();
				usage.add(reply.usage());
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				out.usage(usage);
				out.error("已停止。");
				return;
			} catch (Exception e) {
				Tilde.LOGGER.warn("[AI] DeepSeek call failed", e);
				out.usage(usage);
				out.error("调用 DeepSeek 失败：" + e.getMessage());
				// Drop the unanswered turn so the history stays well-formed.
				this.history.subList(mark, this.history.size()).clear();
				return;
			}
			message.addProperty("role", "assistant");
			this.history.add(message);
			String reasoning = Json.getString(message, "reasoning_content", "");
			if (!reasoning.isBlank()) {
				out.thought(reasoning.strip());
			}
			String content = Json.getString(message, "content", "");
			JsonArray calls = message.has("tool_calls") && message.get("tool_calls").isJsonArray() ? message.getAsJsonArray("tool_calls") : new JsonArray();
			if (calls.isEmpty()) {
				out.usage(usage);
				out.reply(content.strip());
				return;
			}
			// Interim remarks before tool calls; DeepSeek often writes these in English despite the prompt,
			// and they carry no information the steps do not show, so only Chinese ones are passed on.
			if (!content.isBlank() && content.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN)) {
				out.said(content.strip());
			}
			for (JsonElement element : calls) {
				JsonObject call = element.getAsJsonObject();
				JsonObject function = call.getAsJsonObject("function");
				String name = function.get("name").getAsString();
				String arguments = Json.getString(function, "arguments", "{}");
				out.working(activity(name));
				JsonObject result = this.cancelled.get() ? cancelledResult() : this.tools.call(name, arguments);
				if (result.has("undone_id")) {
					undoIds.remove(result.get("undone_id").getAsString());
				} else if (result.has("undo_id")) {
					undoIds.add(result.get("undo_id").getAsString());
				}
				out.step(describe(name, arguments), result);
				if (result.has("undo_warning") && !warnedUndo) {
					warnedUndo = true;
					out.notice(result.get("undo_warning").getAsString());
				}
				if (result.has("memory_change")) {
					JsonObject change = result.getAsJsonObject("memory_change");
					out.memory(Json.getString(change, "text", ""), Json.getString(change, "undo", ""));
				}
				JsonObject toolMessage = new JsonObject();
				toolMessage.addProperty("role", "tool");
				toolMessage.addProperty("tool_call_id", call.get("id").getAsString());
				toolMessage.addProperty("content", Json.COMPACT.toJson(result));
				this.history.add(toolMessage);
			}
		}
		out.usage(usage);
		out.error("连续调用工具 " + maxSteps + " 次还没完成，先停下。可以换个说法再试。");
	}

	private static JsonObject cancelledResult() {
		JsonObject result = new JsonObject();
		result.addProperty("ok", false);
		result.addProperty("hint", "玩家已停止本次请求，不要再调用工具。");
		return result;
	}

	private JsonArray messages(final String systemPrompt) {
		JsonArray messages = new JsonArray();
		JsonObject system = new JsonObject();
		system.addProperty("role", "system");
		system.addProperty("content", systemPrompt);
		messages.add(system);
		this.history.forEach(messages::add);
		return messages;
	}

	/** Drops the oldest turns; cuts only at user messages so tool calls and their results stay together. */
	private void trimHistory() {
		List<Integer> userIndexes = new ArrayList<>();
		for (int i = 0; i < this.history.size(); i++) {
			if ("user".equals(Json.getString(this.history.get(i), "role", ""))) {
				userIndexes.add(i);
			}
		}
		// Preserve all eight restored pairs on the first follow-up after reconnecting.
		if (userIndexes.size() > KEEP_TURNS) {
			this.history.subList(0, userIndexes.get(userIndexes.size() - KEEP_AFTER_TRIM)).clear();
		}
	}

	/** The collapsed progress row never includes raw arguments or results. */
	static String activity(final String name) {
		return switch (name) {
			case "search", "mod_info", "read_notes", "recipes" -> "查资料";
			case "suggest", "check" -> "检查指令";
			case "inspect" -> "查看环境";
			case "run", "write_datapack" -> "执行操作";
			case "undo" -> "撤销操作";
			case "recall" -> "查找记忆";
			case "remember", "forget" -> "更新记忆";
			default -> "处理中";
		};
	}

	/** Short progress line for expanded details. */
	static String describe(final String name, final String arguments) {
		JsonObject args;
		try {
			args = JsonParser.parseString(arguments).getAsJsonObject();
		} catch (RuntimeException e) {
			args = new JsonObject();
		}
		return switch (name) {
			case "search" -> "查找 " + (Json.getString(args, "query", "").isBlank()
				? Json.getString(args, "mod", "") + " 的 " + Json.getString(args, "type", "内容") : Json.getString(args, "query", ""));
			case "mod_info" -> args.has("command") ? "查看命令参数 " + Json.getString(args, "command", "")
				: "查看模组 " + Json.getString(args, "mod", "列表");
			case "recipes" -> ("usage".equals(Json.getString(args, "mode", "craft")) ? "查用途 " : "查配方 ") + Json.getString(args, "item", "");
			case "suggest" -> "补全 /" + strip(Json.getString(args, "command", ""));
			case "check" -> "检查 /" + strip(Json.getString(args, "command", ""));
			case "run" -> "执行 /" + strip(Json.getString(args, "command", ""));
			case "inspect" -> "查看 " + Json.getString(args, "kind", "");
			case "write_datapack" -> "写数据包 ai_" + Json.getString(args, "namespace", "");
			case "read_notes" -> "读笔记 " + Json.getString(args, "topic", "");
			case "undo" -> "撤销 " + Json.getString(args, "undo_id", "");
			case "remember" -> "记住 " + Json.getString(args, "name", Json.getString(args, "text", ""));
			case "recall" -> "查记忆 " + Json.getString(args, "query", "");
			case "forget" -> "忘掉 " + Json.getString(args, "id", "");
			default -> name;
		};
	}

	private static String strip(final String command) {
		return command.startsWith("/") ? command.substring(1) : command;
	}
}
