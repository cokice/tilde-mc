package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

/**
 * Shows one request in a player's game: while working, a status line above the hotbar; when done, a single chat
 * message whose hover text lists every step, followed by buttons. Safe to call from agent threads.
 */
public final class ChatOutput implements AgentSession.Output {
	private static final ScheduledExecutorService TICKER = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread thread = new Thread(r, "ai-status");
		thread.setDaemon(true);
		return thread;
	});
	/** Action bar text fades after about 3 seconds; resend it more often than that. */
	private static final long REFRESH_MS = 1500;
	private static final int MAX_STATUS = 60;
	private static final int MAX_CHAT_COMMAND = 240;
	/** With a no-break space, because chat breaks a line at its last space and would leave "[AI]" alone on a line. */
	public static final String PREFIX = "[AI]\u00A0";

	private final Tilde bridge;
	private final String player;
	private final String request;
	private final boolean hasPanel;
	private final List<Component> steps = new ArrayList<>();
	private int changedBlocks;
	private final List<String> undoIds = new ArrayList<>();
	private boolean usedWorldEdit;
	private volatile @Nullable String status;
	private boolean thinking;
	private volatile @Nullable Usage usage;
	private final ScheduledFuture<?> refresher;

	public ChatOutput(final Tilde bridge, final String player, final String request, final boolean hasPanel) {
		this.bridge = bridge;
		this.player = player;
		this.request = request;
		this.hasPanel = hasPanel;
		this.refresher = TICKER.scheduleAtFixedRate(this::showStatus, REFRESH_MS, REFRESH_MS, TimeUnit.MILLISECONDS);
	}

	private void send(final Component message, final boolean actionBar) {
		try {
			this.bridge.onServer(server -> {
				ServerPlayer target = server.getPlayerList().getPlayerByName(this.player);
				if (target != null) {
					target.sendSystemMessage(message, actionBar);
				}
				return null;
			});
		} catch (RuntimeException e) {
			Tilde.LOGGER.info("[AI] (to {}) {}", this.player, message.getString());
		}
	}

	/** Notify the modded HUD only on transitions. Animation frames never travel over the network. */
	private void setThinking(final boolean active) {
		if (this.thinking == active) {
			return;
		}
		this.thinking = active;
		JsonObject event = new JsonObject();
		event.addProperty("type", "chat_thinking");
		event.addProperty("active", active);
		PanelChannel.send(this.bridge, this.player, event);
	}

	private void setStatus(final String text) {
		this.setThinking(false);
		this.status = text.length() > MAX_STATUS ? text.substring(0, MAX_STATUS) + "…" : text;
		this.showStatus();
	}

	private void showStatus() {
		String current = this.status;
		if (current != null) {
			this.send(Component.literal(current).withStyle(ChatFormatting.GOLD), true);
		}
	}

	private void finish() {
		this.refresher.cancel(false);
		this.setThinking(false);
		this.status = null;
		this.send(Component.empty(), true);
	}

	@Override
	public void thinking() {
		if (!this.hasPanel) {
			this.setStatus("■■······");
			return;
		}
		this.status = null;
		this.send(Component.empty(), true);
		this.setThinking(true);
	}

	@Override
	public void working(final String activity) {
		this.setStatus("AI " + activity);
	}

	@Override
	public void step(final String line, final JsonObject result) {
		boolean ok = Json.getBool(result, "ok", true);
		MutableComponent entry = Component.literal("· " + line).withStyle(ChatFormatting.GRAY)
			.append(Component.literal(ok ? " ✓" : " ✗").withStyle(ok ? ChatFormatting.GREEN : ChatFormatting.RED));
		String detail = detail(result);
		if (!detail.isEmpty()) {
			entry.append(Component.literal("\n    " + detail).withStyle(ChatFormatting.DARK_GRAY));
		}
		int changed = Json.getInt(result, "changed_blocks", 0);
		synchronized (this.steps) {
			this.steps.add(entry);
			if (result.has("undo_id")) {
				this.changedBlocks += changed;
				this.undoIds.add(result.get("undo_id").getAsString());
			}
			this.usedWorldEdit |= line.startsWith("执行 //");
		}
	}

	/** One short line about what a tool returned: the game's feedback, the hint, or the number of hits. */
	static String detail(final JsonObject result) {
		String text = "";
		if (result.has("feedback") && result.get("feedback").isJsonArray() && !result.getAsJsonArray("feedback").isEmpty()) {
			text = result.getAsJsonArray("feedback").get(0).getAsString();
		} else if (result.has("hint")) {
			text = result.get("hint").getAsString();
		} else if (result.has("results") && result.get("results").isJsonArray()) {
			JsonArray results = result.getAsJsonArray("results");
			text = results.isEmpty() ? "没找到" : "找到 " + Json.getString(results.get(0).getAsJsonObject(), "id", "") + (results.size() > 1 ? " 等 " + results.size() + " 个" : "");
		}
		text = text.replace("\n", " ");
		return text.length() > 80 ? text.substring(0, 80) + "…" : text;
	}

	@Override
	public void said(final String text) {
		synchronized (this.steps) {
			this.steps.add(Component.literal(plain(text)).withStyle(ChatFormatting.WHITE));
		}
	}

	@Override
	public void reply(final String text) {
		this.finish();
		MutableComponent message = this.message(plain(text), ChatFormatting.WHITE);
		this.appendUndo(message);
		message.append(Component.literal(" ")).append(button("[清空对话]", "/ai reset", ChatFormatting.DARK_GRAY, "让 AI 忘掉之前的对话"));
		this.send(message, false);
	}

	@Override
	public void error(final String text) {
		this.finish();
		MutableComponent message = this.message(text, ChatFormatting.RED).append(Component.literal(" "));
		String retry = "/ai " + this.request;
		if (retry.length() <= MAX_CHAT_COMMAND) {
			message.append(button("[重试]", retry, ChatFormatting.YELLOW, "再问一次：" + this.request));
		} else {
			message.append(Component.literal("[重试]").withStyle(s -> s.withColor(ChatFormatting.YELLOW).withBold(true)
				.withClickEvent(new ClickEvent.SuggestCommand(retry.substring(0, Math.min(retry.length(), 256))))
				.withHoverEvent(new HoverEvent.ShowText(Component.literal("把请求放回输入框")))));
		}
		this.appendUndo(message);
		this.send(message, false);
	}

	/** "[AI] " plus the text; hovering anywhere on it shows every step of this request. */
	private MutableComponent message(final String text, final ChatFormatting color) {
		Component hover = this.hover();
		return Component.empty()
			.append(Component.literal(PREFIX).withStyle(s -> s.withColor(ChatFormatting.GOLD).withHoverEvent(new HoverEvent.ShowText(hover))))
			.append(Component.literal(text).withStyle(s -> s.withColor(color).withHoverEvent(new HoverEvent.ShowText(hover))));
	}

	/** The undo button names this request's own snapshots, so an old message never undoes a newer request. */
	private void appendUndo(final MutableComponent message) {
		synchronized (this.steps) {
			if (this.undoIds.isEmpty()) {
				return;
			}
			message.append(Component.literal(" ")).append(button("[撤销]", "/ai undo " + String.join(" ", this.undoIds), ChatFormatting.GREEN,
				"撤销 AI 这次改动的 " + this.changedBlocks + " 格方块" + (this.usedWorldEdit ? "（WorldEdit 的改动请用 //undo）" : "")));
		}
	}

	private Component hover() {
		MutableComponent hover = Component.literal("这次的过程：").withStyle(ChatFormatting.GOLD);
		synchronized (this.steps) {
			if (this.steps.isEmpty()) {
				hover.append(Component.literal("\n（没有调用工具）").withStyle(ChatFormatting.GRAY));
			}
			for (Component step : this.steps) {
				hover.append(Component.literal("\n")).append(step);
			}
		}
		Usage used = this.usage;
		if (used != null && used.calls > 0) {
			hover.append(Component.literal("\n\n")).append(UsageText.details("用量", used));
		}
		return hover;
	}

	@Override
	public void usage(final Usage usage) {
		this.usage = usage;
	}

	/** Memory changes are shown at once, as their own chat line, so the player cannot miss them. */
	@Override
	public void memory(final String text, final String undoToken) {
		this.send(Component.literal(PREFIX).withStyle(ChatFormatting.GOLD)
			.append(Component.literal(text).withStyle(ChatFormatting.YELLOW))
			.append(Component.literal(" "))
			.append(button("[撤销]", "/ai 记忆撤销 " + undoToken, ChatFormatting.GREEN, "把这条记忆改回去")), false);
	}

	@Override
	public void notice(final String text) {
		this.send(Component.literal(PREFIX).withStyle(ChatFormatting.GOLD)
			.append(Component.literal(text).withStyle(ChatFormatting.YELLOW)), false);
	}

	private static Component button(final String label, final String command, final ChatFormatting color, final String tooltip) {
		return Component.literal(label).withStyle(s -> s.withColor(color).withBold(true)
			.withClickEvent(new ClickEvent.RunCommand(command))
			.withHoverEvent(new HoverEvent.ShowText(Component.literal(tooltip))));
	}

	/** Chat cannot render Markdown; drop the markers the model still sometimes uses. */
	public static String plain(final String text) {
		return text.replace("**", "").replace("__", "").replace("`", "").replaceAll("(?m)^#{1,6}\\s*", "");
	}
}
