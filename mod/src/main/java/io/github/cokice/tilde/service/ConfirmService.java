package io.github.cokice.tilde.service;

import com.google.gson.JsonObject;
import io.github.cokice.tilde.BridgeException;
import io.github.cokice.tilde.Tilde;
import io.github.cokice.tilde.agent.PanelChannel;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Asks the player before the assistant runs something dangerous: a card in the AI panel, or a chat message whose
 * buttons run {@code /ai confirm <id>} or {@code /ai deny <id>}.
 */
public final class ConfirmService {
	/** The player's answer. ALLOW_ALL also allows the rest of the same assistant request without asking again. */
	public enum Answer {
		DENY,
		ALLOW,
		ALLOW_ALL
	}

	private final Tilde bridge;
	private final Map<String, Pending> pending = new ConcurrentHashMap<>();

	private static final class Pending {
		final long expiresAt;
		final String player;
		final boolean panel;
		final CompletableFuture<Answer> answer = new CompletableFuture<>();

		Pending(final long expiresAt, final String player, final boolean panel) {
			this.expiresAt = expiresAt;
			this.player = player;
			this.panel = panel;
		}
	}

	public ConfirmService(final Tilde bridge) {
		this.bridge = bridge;
	}

	/** Asks the player; a timeout counts as DENY. Call from any thread. */
	public CompletableFuture<Answer> ask(final String playerName, final String command, final String risk, final String reason, final int timeoutSeconds) {
		return this.ask(playerName, command, risk, reason, timeoutSeconds, false);
	}

	/** {@code panel}: show the question as a card in the player's AI panel instead of a chat message. */
	public CompletableFuture<Answer> ask(final String playerName, final String command, final String risk, final String reason, final int timeoutSeconds, final boolean panel) {
		return this.bridge.onServer(server -> this.open(server, playerName, command, risk, reason, timeoutSeconds, panel).answer)
			.thenCompose(answer -> answer.completeOnTimeout(Answer.DENY, timeoutSeconds + 1L, TimeUnit.SECONDS));
	}

	private record Opened(String id, CompletableFuture<Answer> answer) {
	}

	private Opened open(final MinecraftServer server, final String as, final String command, final String risk, final String reason, final int timeoutSeconds, final boolean panel) {
		CommandService.Executor executor = CommandService.resolveExecutor(server, as);
		ServerPlayer player = executor.player();
		if (player == null) {
			throw new BridgeException("no_player", "No player is online to confirm");
		}
		long now = System.currentTimeMillis();
		this.pending.values().removeIf(p -> p.expiresAt < now);
		String id;
		do {
			id = Integer.toString(ThreadLocalRandom.current().nextInt(1000, 10000));
		} while (this.pending.containsKey(id));
		boolean toPanel = panel && PanelChannel.hasPanel(player);
		Pending entry = new Pending(now + timeoutSeconds * 1000L, player.getPlainTextName(), toPanel);
		this.pending.put(id, entry);
		if (toPanel) {
			JsonObject event = new JsonObject();
			event.addProperty("type", "confirm");
			event.addProperty("id", id);
			event.addProperty("command", command);
			event.addProperty("risk", risk);
			event.addProperty("reason", reason);
			event.addProperty("timeout_s", timeoutSeconds);
			PanelChannel.send(player, event);
		} else {
			player.sendSystemMessage(message(id, command, reason, risk, timeoutSeconds));
		}
		Tilde.LOGGER.info("[AI] asked {} to confirm #{}: /{}", player.getPlainTextName(), id, command);
		return new Opened(id, entry.answer);
	}

	private static Component message(final String id, final String command, final String reason, final String risk, final int timeoutSeconds) {
		MutableComponent text = Component.literal("[AI] ").withStyle(ChatFormatting.GOLD)
			.append(Component.literal("想执行：").withStyle(ChatFormatting.WHITE))
			.append(Component.literal("/" + command).withStyle(ChatFormatting.AQUA));
		if (!risk.isEmpty()) {
			text.append(Component.literal("\n风险：" + risk).withStyle(ChatFormatting.RED));
		}
		if (!reason.isEmpty()) {
			text.append(Component.literal("\n理由：" + reason).withStyle(ChatFormatting.GRAY));
		}
		text.append(Component.literal("\n"))
			.append(button("[允许]", "/ai confirm " + id, ChatFormatting.GREEN, "只允许这一条"))
			.append(Component.literal("  "))
			.append(button("[本次都允许]", "/ai confirm " + id + " all", ChatFormatting.DARK_GREEN, "允许这一条，并且这次请求后面的也不再问"))
			.append(Component.literal("  "))
			.append(button("[拒绝]", "/ai deny " + id, ChatFormatting.RED, "不执行"))
			.append(Component.literal("  （或输入 /ai confirm " + id + "，" + timeoutSeconds + " 秒内有效）").withStyle(ChatFormatting.GRAY));
		return text;
	}

	private static Component button(final String label, final String command, final ChatFormatting color, final String tooltip) {
		return Component.literal(label).withStyle(s -> s.withColor(color).withBold(true)
			.withClickEvent(new ClickEvent.RunCommand(command))
			.withHoverEvent(new HoverEvent.ShowText(Component.literal(tooltip))));
	}

	/** Called by /ai confirm|deny. Returns a message for the player. */
	public Component answer(final MinecraftServer server, final String id, final Answer answer, final String answeredBy) {
		boolean approved = answer != Answer.DENY;
		Pending entry = this.pending.get(id);
		if (entry != null && !entry.player.equals(answeredBy)) {
			return Component.literal("[AI] #" + id + " 是问 " + entry.player + " 的，只有他能回答").withStyle(ChatFormatting.RED);
		}
		if (entry == null || entry.expiresAt < System.currentTimeMillis()) {
			return Component.literal("[AI] 没有编号为 " + id + " 的待确认请求（可能已过期）").withStyle(ChatFormatting.RED);
		}
		if (!entry.answer.complete(answer)) {
			return Component.literal("[AI] #" + id + " 已经处理过了").withStyle(ChatFormatting.GRAY);
		}
		if (entry.panel) {
			ServerPlayer player = server.getPlayerList().getPlayerByName(entry.player);
			if (player != null) {
				JsonObject event = new JsonObject();
				event.addProperty("type", "confirm_done");
				event.addProperty("id", id);
				event.addProperty("answer", answer.name().toLowerCase(java.util.Locale.ROOT));
				PanelChannel.send(player, event);
			}
		}
		String text = switch (answer) {
			case ALLOW -> "[AI] 已允许 #" + id;
			case ALLOW_ALL -> "[AI] 已允许 #" + id + "，这次请求后面的也不再问";
			case DENY -> "[AI] 已拒绝 #" + id;
		};
		return Component.literal(text).withStyle(approved ? ChatFormatting.GREEN : ChatFormatting.YELLOW);
	}
}
