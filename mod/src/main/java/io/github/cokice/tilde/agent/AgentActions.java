package io.github.cokice.tilde.agent;

import com.google.gson.JsonObject;
import io.github.cokice.tilde.BridgeConfig;
import io.github.cokice.tilde.BridgeException;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Player actions shared by the /ai chat command and the AI panel. Server thread. */
public final class AgentActions {
	private AgentActions() {
	}

	/** Undo one request, newest command first so adjacent inventory snapshots match. */
	public static String undo(final MinecraftServer server, final ServerPlayer player, final List<String> ids) {
		if (ids.isEmpty()) {
			return "上一次请求没有可撤销的记录。退出世界后不能撤销，WorldEdit 请用 //undo。";
		}
		UndoSummary.Counts restored = UndoSummary.Counts.NONE;
		int missing = 0;
		int slots = 0;
		int entities = 0;
		int blocks = 0;
		for (String id : ids.reversed()) {
			try {
				JsonObject result = Tilde.get().undo().undo(server, id, player);
				restored = restored.plus(UndoSummary.Counts.read(result, true));
				slots += Json.getInt(result, "skipped_inventory_slots", 0);
				entities += Json.getInt(result, "missing_entities", 0);
				blocks += Json.getInt(result, "skipped_blocks", 0);
			} catch (BridgeException e) {
				missing++;
			}
		}
		List<String> details = new ArrayList<>();
		if (slots > 0) {
			details.add("背包已变化或玩家离线，跳过 " + slots + " 个槽位");
		}
		if (entities > 0) {
			details.add(entities + " 个实体已消失或未加载");
		}
		if (blocks > 0) {
			details.add("跳过 " + blocks + " 格方块");
		}
		if (missing > 0) {
			details.add(missing + " 条记录已用过或不可用，退出世界后不能撤销");
		}
		String done = restored.describe(true);
		if (details.isEmpty()) {
			return "已撤销，" + done;
		}
		return (done.isEmpty() ? "未撤销。" : "部分撤销，" + done + "。") + String.join("。", details);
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
