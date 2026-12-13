package io.github.cokice.tilde.agent;

import io.github.cokice.tilde.BridgeConfig;
import io.github.cokice.tilde.BridgeException;
import io.github.cokice.tilde.Tilde;
import java.util.List;
import net.minecraft.server.MinecraftServer;

/** Player actions shared by the /ai chat command and the AI panel. Server thread. */
public final class AgentActions {
	private AgentActions() {
	}

	/** Restores the blocks changed by one assistant request (newest change first). Returns a message for the player. */
	public static String undo(final MinecraftServer server, final List<String> ids) {
		if (ids.isEmpty()) {
			return "上一次请求没有改动方块（WorldEdit 的改动请用 //undo）";
		}
		int restored = 0;
		int missing = 0;
		for (String id : ids.reversed()) {
			try {
				restored += Tilde.get().undo().undo(server, id).get("restored_blocks").getAsInt();
			} catch (BridgeException e) {
				missing++;
			}
		}
		return "已撤销，恢复了 " + restored + " 格方块" + (missing > 0 ? "（有 " + missing + " 次改动已经撤销过或记录已过期）" : "");
	}

	public static void setMode(final String mode) {
		BridgeConfig config = Tilde.get().config();
		config.permissionMode = mode;
		save(config);
	}

	/** {@code effort}: one of {@link BridgeConfig#REASONING_EFFORTS}. */
	public static void setReasoningEffort(final String effort) {
		BridgeConfig config = Tilde.get().config();
		config.reasoningEffort = effort;
		save(config);
	}

	/** Chinese name of a reasoning level, for the player. */
	public static String effortName(final String effort) {
		return switch (effort) {
			case "low" -> "低";
			case "high" -> "高";
			case "max" -> "最高";
			default -> "关";
		};
	}

	private static void save(final BridgeConfig config) {
		try {
			config.save();
		} catch (Exception e) {
			Tilde.LOGGER.error("[tilde] cannot save config", e);
		}
	}
}
