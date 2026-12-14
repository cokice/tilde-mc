package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.BridgeConfig;
import io.github.cokice.tilde.BridgePaths;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import io.github.cokice.tilde.net.PanelPayloads;
import io.github.cokice.tilde.service.ConfirmService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;

/**
 * Server side of the AI panel. Actions arrive from the client mod; everything the assistant does for a request made
 * in the panel is sent back as events. Players without the client mod keep using /ai in chat.
 */
public final class PanelChannel {
	private PanelChannel() {
	}

	public static boolean hasPanel(final ServerPlayer player) {
		return ServerPlayNetworking.canSend(player, PanelPayloads.ToClient.TYPE);
	}

	/** Sends an event to a player's panel; safe from any thread. */
	public static void send(final Tilde bridge, final String playerName, final JsonObject event) {
		try {
			bridge.onServer(server -> {
				ServerPlayer player = server.getPlayerList().getPlayerByName(playerName);
				if (player != null) {
					send(player, event);
				}
				return null;
			});
		} catch (RuntimeException e) {
			Tilde.LOGGER.debug("[AI] panel event dropped: no world");
		}
	}

	/** Sends the current settings and usage to a player's panel; safe from any thread. */
	public static void sendState(final Tilde bridge, final String playerName) {
		try {
			bridge.onServer(server -> {
				ServerPlayer player = server.getPlayerList().getPlayerByName(playerName);
				if (player != null) {
					send(player, state(bridge, player));
				}
				return null;
			});
		} catch (RuntimeException e) {
			Tilde.LOGGER.debug("[AI] panel state dropped: no world");
		}
	}

	/** Server thread only. */
	public static void send(final ServerPlayer player, final JsonObject event) {
		if (hasPanel(player)) {
			ServerPlayNetworking.send(player, new PanelPayloads.ToClient(Json.COMPACT.toJson(event)));
		}
	}

	public static void register() {
		ServerPlayNetworking.registerGlobalReceiver(PanelPayloads.ToServer.TYPE, (payload, context) -> {
			try {
				handle(context.server(), context.player(), JsonParser.parseString(payload.json()).getAsJsonObject());
			} catch (RuntimeException e) {
				Tilde.LOGGER.warn("[AI] bad panel action from {}", context.player().getPlainTextName(), e);
			}
		});
	}

	private static JsonObject event(final String type) {
		JsonObject event = new JsonObject();
		event.addProperty("type", type);
		return event;
	}

	private static void notice(final ServerPlayer player, final String text, final boolean error) {
		notice(player, text, error, false);
	}

	/** {@code rejected}: the panel's request was not started, so its pending "thinking" entry must go. */
	private static void notice(final ServerPlayer player, final String text, final boolean error, final boolean rejected) {
		JsonObject event = event("notice");
		event.addProperty("text", text);
		event.addProperty("error", error);
		event.addProperty("rejected", rejected);
		send(player, event);
	}

	/** Current settings for the panel header. */
	public static JsonObject state(final Tilde bridge, final ServerPlayer player) {
		BridgeConfig config = bridge.config();
		JsonObject event = event("state");
		event.addProperty("mode", config.permissionMode);
		event.addProperty("key_set", !config.apiKey().isEmpty());
		event.addProperty("effort", config.reasoningEffort);
		UsageStore.Day today = bridge.agent().usage().today();
		JsonObject usage = today.usage().toJson();
		usage.addProperty("requests", today.requests());
		event.add("today", usage);
		String balance = bridge.agent().balance();
		if (balance != null) {
			event.addProperty("balance", balance);
		}
		event.addProperty("allowed", player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER));
		return event;
	}

	private static void handle(final MinecraftServer server, final ServerPlayer player, final JsonObject action) {
		Tilde bridge = Tilde.get();
		String name = player.getPlainTextName();
		String type = Json.getString(action, "action", "");
		if (type.equals("hello")) {
			send(player, state(bridge, player));
			if (Json.getBool(action, "history", false) && player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
				try {
					JsonObject history = event("history");
					history.add("turns", AgentManager.conversations(player).read());
					send(player, history);
				} catch (java.io.IOException e) {
					Tilde.LOGGER.warn("[AI] failed to load dialogue", e);
					notice(player, "无法读取最近对话，已保留原文件", true);
				}
			}
			bridge.agent().refreshBalance(() -> sendState(bridge, name));
			return;
		}
		if (!player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
			notice(player, "需要管理员权限（单人世界要开启作弊）", true, type.equals("ask"));
			return;
		}
		AgentManager agent = bridge.agent();
		switch (type) {
			case "ask" -> {
				String text = Json.getString(action, "text", "").strip();
				if (text.isEmpty()) {
					return;
				}
				if (bridge.config().apiKey().isEmpty()) {
					notice(player, "还没有 DeepSeek 密钥：在 .minecraft/" + BridgePaths.displayRoot() + "/config.json 里填 deepseek_api_key，然后重启游戏", true, true);
					return;
				}
				boolean started = agent.submitPlayer(player, text, panelConfirmer(bridge, name), new PanelOutput(bridge, name, text));
				if (!started) {
					notice(player, "上一个请求还在处理；点 [停止] 可以停止", true, true);
				}
				send(player, state(bridge, player));
			}
			case "stop" -> notice(player, agent.stop(name) ? "正在停止…" : "没有正在进行的请求", false);
			case "reset" -> {
				if (agent.isBusy(name)) {
					notice(player, "请求还在处理，先停止", true);
				} else if (agent.forgetPlayer(player)) {
					notice(player, "对话已清空（长期记忆不受影响）", false);
				} else {
					notice(player, "无法清空已保存的对话，请检查目录权限", true);
				}
			}
			case "answer" -> {
				ConfirmService.Answer answer = switch (Json.getString(action, "answer", "deny")) {
					case "allow" -> ConfirmService.Answer.ALLOW;
					case "all" -> ConfirmService.Answer.ALLOW_ALL;
					default -> ConfirmService.Answer.DENY;
				};
				Tilde.LOGGER.info("[AI] {} answered #{} in the panel: {}", name, Json.getString(action, "id", ""), answer);
				bridge.confirm().answer(server, Json.getString(action, "id", ""), answer, name);
			}
			case "undo" -> {
				List<String> ids = new ArrayList<>();
				for (JsonElement id : action.has("ids") ? action.getAsJsonArray("ids") : new JsonArray()) {
					ids.add(id.getAsString());
				}
				notice(player, AgentActions.undo(server, player, ids), false);
			}
			case "set_mode" -> {
				String mode = Json.getString(action, "mode", "auto");
				if (BridgeConfig.PERMISSION_MODES.contains(mode)) {
					AgentActions.setMode(mode);
				}
				send(player, state(bridge, player));
			}
			case "memory_undo" -> notice(player, bridge.agent().undoMemory(Json.getString(action, "token", ""))
				? "已撤销这条记忆改动" : "这条记忆改动已经撤销过，或者太久了找不到", false);
			case "set_effort" -> {
				String effort = Json.getString(action, "effort", "none");
				if (BridgeConfig.REASONING_EFFORTS.contains(effort)) {
					AgentActions.setReasoningEffort(effort);
				}
				send(player, state(bridge, player));
			}
			default -> Tilde.LOGGER.debug("[AI] unknown panel action {}", type);
		}
	}

	/** Confirmations for panel requests appear as cards in the panel (or in chat when the panel is closed). */
	private static ToolRunner.Confirmer panelConfirmer(final Tilde bridge, final String name) {
		int timeout = bridge.config().confirmTimeoutSeconds;
		return (command, risks, reason) -> bridge.confirm().ask(name, command, String.join("；", risks), reason, timeout, true)
			.get(timeout + 5L, TimeUnit.SECONDS);
	}
}
