package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.cokice.tilde.BridgePaths;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Records each request in {@code <gameDir>/tilde/logs/<date>.jsonl}, one JSON object per line: what the player
 * asked, every step with the game's answer, the model's thinking, memory changes, the reply and the tokens used.
 * Only on this computer; files older than {@link #KEEP_DAYS} days are deleted. Passes every event on to the real output.
 */
final class ConversationLog implements AgentSession.Output {
	private static final int KEEP_DAYS = 30;
	private static final int MAX_THOUGHT = 4000;

	private final AgentSession.Output out;
	private final @Nullable ConversationStore saved;
	private final JsonObject entry = new JsonObject();
	private final JsonArray steps = new JsonArray();
	private final long start = System.currentTimeMillis();

	ConversationLog(final AgentSession.Output out, final String player, final String world, final String request, final @Nullable ConversationStore saved) {
		this.out = out;
		this.saved = saved;
		this.entry.addProperty("time", LocalDateTime.now().withNano(0).toString());
		this.entry.addProperty("player", player);
		this.entry.addProperty("world", world);
		this.entry.addProperty("request", request);
		var config = Tilde.get().config();
		this.entry.addProperty("model", config.deepseekModel);
		this.entry.addProperty("thinking", config.reasoningEffort);
		this.entry.addProperty("mode", config.permissionMode);
		this.entry.add("steps", this.steps);
	}

	private void add(final JsonObject step) {
		synchronized (this.steps) {
			this.steps.add(step);
		}
	}

	@Override
	public void thinking() {
		this.out.thinking();
	}

	@Override
	public java.util.function.Consumer<String> stream() {
		return this.out.stream();
	}

	@Override
	public void working(final String activity) {
		this.out.working(activity);
	}

	@Override
	public void step(final String line, final JsonObject result) {
		JsonObject step = new JsonObject();
		step.addProperty("tool", line);
		step.addProperty("ok", Json.getBool(result, "ok", true));
		String detail = ChatOutput.detail(result);
		if (!detail.isEmpty()) {
			step.addProperty("detail", detail);
		}
		for (String key : new String[] {"inventory_changes", "changed_blocks", "changed_inventory_slots", "spawned_entities",
			"time_changed", "weather_changed", "partial", "skipped_inventory_slots", "missing_entities", "risks", "denied"}) {
			if (result.has(key)) {
				step.add(key, result.get(key));
			}
		}
		this.add(step);
		this.out.step(line, result);
	}

	@Override
	public void said(final String text) {
		JsonObject step = new JsonObject();
		step.addProperty("said", text);
		this.add(step);
		this.out.said(text);
	}

	@Override
	public void thought(final String text) {
		JsonObject step = new JsonObject();
		step.addProperty("thought", text.length() > MAX_THOUGHT ? text.substring(0, MAX_THOUGHT) + "…" : text);
		this.add(step);
		this.out.thought(text);
	}

	@Override
	public void memory(final String text, final String undoToken) {
		JsonObject step = new JsonObject();
		step.addProperty("memory", text);
		this.add(step);
		this.out.memory(text, undoToken);
	}

	@Override
	public void notice(final String text) {
		JsonObject step = new JsonObject();
		step.addProperty("notice", text);
		this.add(step);
		this.out.notice(text);
	}

	@Override
	public void usage(final Usage usage) {
		this.entry.add("usage", usage.toJson());
		this.out.usage(usage);
	}

	@Override
	public void reply(final String text) {
		if (this.saved != null && !text.isBlank()) {
			try {
				this.saved.append(this.entry.get("request").getAsString(), ChatOutput.plain(text));
			} catch (IOException e) {
				Tilde.LOGGER.warn("[AI] cannot save conversation", e);
				this.out.notice("未能保存本轮对话，请检查 " + BridgePaths.displayRoot() + "/memory/conversations 目录");
			}
		}
		this.finish("reply", text);
		this.out.reply(text);
	}

	@Override
	public void error(final String text) {
		this.finish("error", text);
		this.out.error(text);
	}

	private void finish(final String kind, final String text) {
		this.entry.addProperty(kind, text);
		this.entry.addProperty("seconds", Math.round((System.currentTimeMillis() - this.start) / 100.0) / 10.0);
		String line;
		synchronized (this.steps) {
			line = Json.COMPACT.toJson(this.entry);
		}
		write(line);
	}

	private static synchronized void write(final String line) {
		Path dir = BridgePaths.root().resolve("logs");
		try {
			Files.createDirectories(dir);
			Files.writeString(dir.resolve(LocalDate.now() + ".jsonl"), line + "\n", StandardCharsets.UTF_8,
				StandardOpenOption.CREATE, StandardOpenOption.APPEND);
			String oldest = LocalDate.now().minusDays(KEEP_DAYS).format(DateTimeFormatter.ISO_LOCAL_DATE);
			try (Stream<Path> files = Files.list(dir)) {
				for (Path file : files.toList()) {
					String name = file.getFileName().toString();
					if (name.endsWith(".jsonl") && name.compareTo(oldest) < 0) {
						Files.deleteIfExists(file);
					}
				}
			}
		} catch (IOException e) {
			Tilde.LOGGER.warn("[AI] could not write the conversation log", e);
		}
	}
}
