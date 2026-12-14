package io.github.cokice.tilde.client.panel;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import io.github.cokice.tilde.agent.ChatOutput;
import io.github.cokice.tilde.agent.Usage;
import io.github.cokice.tilde.client.voice.QuickVoice;
import io.github.cokice.tilde.client.voice.VoiceInput;
import io.github.cokice.tilde.net.PanelPayloads;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;

/**
 * Client side of the AI panel: the ` key, events from the server, and actions back. When the panel is closed,
 * events still reach the player: status above the hotbar, replies and confirmations in chat.
 */
public final class PanelClient {
	static final PanelModel MODEL = new PanelModel();
	static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("tilde", "ai"));
	// Retain the translation key so existing options.txt bindings still work.
	static final KeyMapping OPEN_KEY = new KeyMapping("key.ai_bridge.open_panel", InputConstants.Type.KEYSYM, InputConstants.KEY_GRAVE, CATEGORY);

	private static int overlayTicks;
	private static final PanelKey PANEL_KEY = new PanelKey();
	private static final QuickVoice QUICK_VOICE = new QuickVoice();

	private PanelClient() {
	}

	public static void register() {
		KeyMappingHelper.registerKeyMapping(OPEN_KEY);
		HudElementRegistry.attachElementAfter(VanillaHudElements.OVERLAY_MESSAGE, Identifier.fromNamespaceAndPath("tilde", "thinking"),
			(graphics, delta) -> {
				if (QUICK_VOICE.active() && inWorld(Minecraft.getInstance())) {
					VoiceHud.draw(graphics, Minecraft.getInstance().font, QUICK_VOICE, MODEL.busy());
					return;
				}
				long since = MODEL.chatThinkingSince;
				if (MODEL.current != null && MODEL.current.thinking() && !panelOpen()) {
					since = MODEL.current.thinkingSince;
				}
				if (since != 0) {
					ThinkingIndicator.draw(graphics, (graphics.guiWidth() - ThinkingIndicator.WIDTH) / 2, graphics.guiHeight() - 71, since);
				}
			});
		ClientPlayNetworking.registerGlobalReceiver(PanelPayloads.ToClient.TYPE, (payload, context) -> {
			try {
				onEvent(JsonParser.parseString(payload.json()).getAsJsonObject());
			} catch (RuntimeException e) {
				Tilde.LOGGER.warn("[AI] bad panel event", e);
			}
		});
		ClientTickEvents.END_CLIENT_TICK.register(PanelClient::tick);
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(() -> {
			clearSession();
			warnAboutKeyConflict(client);
		}));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(PanelClient::clearSession));
	}

	private static void clearSession() {
		QUICK_VOICE.cancel();
		MODEL.clear();
	}

	static void hello() {
		JsonObject hello = new JsonObject();
		hello.addProperty("action", "hello");
		hello.addProperty("history", MODEL.entries.isEmpty());
		sendAction(hello);
	}

	static boolean available() {
		return ClientPlayNetworking.canSend(PanelPayloads.ToServer.TYPE);
	}

	static void sendAction(final JsonObject action) {
		if (available()) {
			ClientPlayNetworking.send(new PanelPayloads.ToServer(Json.COMPACT.toJson(action)));
		}
	}

	static void action(final String name) {
		JsonObject action = new JsonObject();
		action.addProperty("action", name);
		sendAction(action);
	}

	/** The player asks something from the panel. */
	static void ask(final String text) {
		PanelModel.Entry user = new PanelModel.Entry(PanelModel.Kind.USER, text);
		MODEL.entries.add(user);
		PanelModel.Entry reply = new PanelModel.Entry(PanelModel.Kind.AI, "");
		MODEL.entries.add(reply);
		MODEL.current = reply;
		MODEL.history.remove(text);
		MODEL.history.add(text);
		JsonObject action = new JsonObject();
		action.addProperty("action", "ask");
		action.addProperty("text", text);
		sendAction(action);
	}

	static void answer(final String id, final String answer) {
		JsonObject action = new JsonObject();
		action.addProperty("action", "answer");
		action.addProperty("id", id);
		action.addProperty("answer", answer);
		sendAction(action);
	}

	static void undo(final List<String> ids) {
		JsonObject action = new JsonObject();
		action.addProperty("action", "undo");
		action.add("ids", Json.strings(ids));
		sendAction(action);
	}

	public static void open() {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.player == null || !available()) {
			return;
		}
		// A deliberate short press lets the player edit a transcript before sending it.
		String draft = QUICK_VOICE.draft();
		QUICK_VOICE.cancel();
		AiPanelScreen screen = new AiPanelScreen();
		minecraft.gui.setScreen(screen);
		if (!draft.isEmpty() && minecraft.gui.screen() == screen) {
			screen.input().setValue(draft);
		}
	}

	private static boolean panelOpen() {
		return Minecraft.getInstance().gui.screen() instanceof AiPanelScreen;
	}

	private static boolean inWorld(final Minecraft minecraft) {
		return minecraft.player != null && minecraft.gui.screen() == null && minecraft.gui.overlay() == null && minecraft.isWindowActive();
	}

	public static boolean quickVoiceKey(final long window, final int action, final int key) {
		if (!QUICK_VOICE.active() || action == InputConstants.RELEASE) {
			return false;
		}
		Minecraft minecraft = Minecraft.getInstance();
		return window == minecraft.getWindow().handle() && inWorld(minecraft) && !minecraft.gui.hud.isHidden()
			&& available() && QUICK_VOICE.key(key, action, MODEL.busy(), PanelClient::ask);
	}

	private static void voiceError(final String message) {
		chat(Component.literal(ChatOutput.PREFIX + message).withStyle(ChatFormatting.RED));
	}

	private static void tick(final Minecraft minecraft) {
		boolean clicked = false;
		while (OPEN_KEY.consumeClick()) {
			clicked = true;
		}
		boolean allowed = inWorld(minecraft);
		boolean down = OPEN_KEY.isDown();
		PanelKey.Action action = PANEL_KEY.update(allowed && QUICK_VOICE.voice() == null, clicked, down, System.nanoTime());
		if (QUICK_VOICE.active()) {
			QUICK_VOICE.tick(allowed && !minecraft.gui.hud.isHidden() && available(), down, PanelClient::voiceError);
		}
		if (action == PanelKey.Action.OPEN) {
			open();
		} else if (action == PanelKey.Action.RECORD && !minecraft.gui.hud.isHidden() && available()) {
			try {
				QUICK_VOICE.start(VoiceInput.start(Tilde.get().config()));
				if (MODEL.entries.isEmpty()) {
					hello();
				}
			} catch (VoiceInput.Failure e) {
				voiceError(e.getMessage());
			}
		}
		// Action bar text fades after a few seconds; keep the status visible while a request runs.
		if (MODEL.busy() && !panelOpen() && ++overlayTicks % 30 == 0) {
			showStatus(minecraft, MODEL.current.status);
		}
	}

	private static void showStatus(final Minecraft minecraft, final String status) {
		if (!status.isEmpty() && !QUICK_VOICE.active()) {
			minecraft.gui.hud.setOverlayMessage(Component.literal("AI " + status).withStyle(ChatFormatting.GOLD), false);
		}
	}

	private static void chat(final Component message) {
		Minecraft.getInstance().gui.hud.getChat().addClientSystemMessage(message);
	}

	private static Component openButton() {
		return Component.literal(" [打开 Tilde 面板]").withStyle(s -> s.withColor(ChatFormatting.AQUA)
			.withClickEvent(new ClickEvent.RunCommand("/ai"))
			.withHoverEvent(new HoverEvent.ShowText(Component.literal("也可以按 " + OPEN_KEY.getTranslatedKeyMessage().getString() + " 键"))));
	}

	private static List<String> strings(final JsonObject event, final String key) {
		List<String> list = new ArrayList<>();
		for (JsonElement element : event.has(key) ? event.getAsJsonArray(key) : new JsonArray()) {
			list.add(element.getAsString());
		}
		return list;
	}

	static void onEvent(final JsonObject event) {
		Minecraft minecraft = Minecraft.getInstance();
		boolean open = panelOpen();
		switch (Json.getString(event, "type", "")) {
			case "open" -> open();
			case "cleared" -> MODEL.clear();
			case "history" -> {
				if (MODEL.entries.isEmpty() && !MODEL.busy()) {
					for (JsonElement element : event.getAsJsonArray("turns")) {
						JsonObject pair = element.getAsJsonObject();
						String request = Json.getString(pair, "question", "");
						MODEL.history.add(request);
						MODEL.entries.add(new PanelModel.Entry(PanelModel.Kind.USER, request));
						PanelModel.Entry answer = new PanelModel.Entry(PanelModel.Kind.AI, Json.getString(pair, "answer", ""));
						answer.done = true;
						MODEL.entries.add(answer);
					}
				}
			}
			case "delta" -> {
				PanelModel.Entry entry = MODEL.current;
				if (entry != null && !entry.done) {
					entry.text += Json.getString(event, "text", "");
					entry.status = "";
				}
			}
			case "state" -> {
				MODEL.mode = Json.getString(event, "mode", "auto");
				MODEL.keySet = Json.getBool(event, "key_set", true);
				MODEL.effort = Json.getString(event, "effort", "none");
				if (event.has("today") && event.get("today").isJsonObject()) {
					MODEL.today = Usage.fromJson(event.getAsJsonObject("today"));
					MODEL.todayRequests = Json.getInt(event.getAsJsonObject("today"), "requests", 0);
				}
				if (event.has("balance")) {
					MODEL.balance = Json.getString(event, "balance", null);
				}
				MODEL.allowed = Json.getBool(event, "allowed", true);
			}
			case "chat_thinking" -> MODEL.chatThinkingSince = Json.getBool(event, "active", false) ? System.nanoTime() : 0;
			case "status" -> {
				PanelModel.Entry entry = MODEL.current();
				String text = Json.getString(event, "text", "");
				boolean thinking = Json.getBool(event, "thinking", false) || text.isEmpty();
				if (thinking && !entry.thinking()) {
					entry.thinkingSince = System.nanoTime();
				}
				entry.status = thinking ? "" : text;
				entry.text = "";
				if (!open) {
					if (thinking) {
						minecraft.gui.hud.setOverlayMessage(Component.empty(), false);
					} else {
						showStatus(minecraft, entry.status);
					}
				}
			}
			case "step" -> {
				PanelModel.Entry entry = MODEL.current();
				String line = Json.getString(event, "line", "");
				entry.steps.add(new PanelModel.Step(line, Json.getBool(event, "ok", true), Json.getString(event, "detail", null), false));
				entry.text = "";
				if (entry.status.isEmpty() || entry.status.equals("等待你确认")) {
					entry.status = "处理中";
				}
				if (!open) {
					showStatus(minecraft, entry.status);
				}
			}
			case "said" -> MODEL.current().steps.add(new PanelModel.Step(Json.getString(event, "text", ""), true, null, true));
			case "thought" -> MODEL.current().steps.add(new PanelModel.Step(Json.getString(event, "text", ""), true, null, false, true));
			case "usage" -> MODEL.current().usage = Usage.fromJson(event.getAsJsonObject("usage"));
			case "memory" -> {
				PanelModel.MemoryNote note = new PanelModel.MemoryNote(Json.getString(event, "text", ""), Json.getString(event, "undo", ""));
				MODEL.current().memories.add(note);
				if (!open) {
					chat(Component.literal(ChatOutput.PREFIX).withStyle(ChatFormatting.GOLD)
						.append(Component.literal(note.text).withStyle(ChatFormatting.YELLOW))
						.append(Component.literal(" "))
						.append(chatButton("[撤销]", "/ai 记忆撤销 " + note.token, ChatFormatting.GREEN)));
				}
			}
			case "reply", "error" -> {
				boolean error = Json.getString(event, "type", "").equals("error");
				PanelModel.Entry entry = MODEL.current();
				entry.text = Json.getString(event, "text", "");
				entry.error = error;
				entry.done = true;
				entry.status = "";
				entry.undoIds = strings(event, "undo_ids");
				entry.undoSummary = Json.getString(event, "undo_summary", "");
				entry.retry = error ? Json.getString(event, "retry", null) : null;
				MODEL.confirm = null;
				if (!open) {
					minecraft.gui.hud.setOverlayMessage(Component.empty(), false);
					MutableComponent message = Component.literal(ChatOutput.PREFIX).withStyle(ChatFormatting.GOLD)
						.append(Component.literal(entry.text).withStyle(error ? ChatFormatting.RED : ChatFormatting.WHITE));
					if (!entry.undoIds.isEmpty()) {
						message.append(Component.literal(" ")).append(chatButton("[撤销]", "/ai undo " + String.join(" ", entry.undoIds), ChatFormatting.GREEN)
							.withStyle(s -> s.withHoverEvent(new HoverEvent.ShowText(Component.literal(ChatOutput.undoTooltip(entry.undoSummary))))));
					}
					chat(message.append(openButton()));
				}
			}
			case "confirm" -> {
				PanelModel.Confirm confirm = new PanelModel.Confirm(Json.getString(event, "id", ""), Json.getString(event, "command", ""),
					Json.getString(event, "risk", ""), Json.getString(event, "reason", ""),
					System.currentTimeMillis() + Json.getInt(event, "timeout_s", 120) * 1000L);
				MODEL.confirm = confirm;
				MODEL.current().text = "";
				MODEL.current().status = "等待你确认";
				if (!open) {
					chat(confirmMessage(confirm));
				}
			}
			case "confirm_done" -> {
				PanelModel.Confirm confirm = MODEL.confirm;
				String id = Json.getString(event, "id", "");
				if (confirm != null && confirm.id().equals(id)) {
					MODEL.confirm = null;
					String answer = Json.getString(event, "answer", "");
					String text = switch (answer) {
						case "allow" -> "已允许";
						case "allow_all" -> "已允许（这次请求后面的不再问）";
						default -> "已拒绝";
					};
					MODEL.current().steps.add(new PanelModel.Step(text + "：/" + confirm.command(), !answer.equals("deny"), null, false));
				}
			}
			case "notice" -> {
				PanelModel.Entry pending = MODEL.current;
				if (Json.getBool(event, "rejected", false) && pending != null && !pending.done && pending.steps.isEmpty()) {
					MODEL.entries.remove(pending);
					MODEL.current = null;
				}
				PanelModel.Entry notice = new PanelModel.Entry(PanelModel.Kind.NOTICE, Json.getString(event, "text", ""));
				notice.error = Json.getBool(event, "error", false);
				MODEL.entries.add(notice);
				if (!open) {
					chat(Component.literal(ChatOutput.PREFIX + notice.text).withStyle(notice.error ? ChatFormatting.RED : ChatFormatting.GOLD));
				}
			}
			default -> {
			}
		}
	}

	/** Chat version of a confirmation, for when the panel is closed; the buttons run the same /ai commands. */
	private static Component confirmMessage(final PanelModel.Confirm confirm) {
		MutableComponent text = Component.literal("[AI] ").withStyle(ChatFormatting.GOLD)
			.append(Component.literal("想执行：").withStyle(ChatFormatting.WHITE))
			.append(Component.literal("/" + confirm.command()).withStyle(ChatFormatting.AQUA));
		if (!confirm.risk().isEmpty()) {
			text.append(Component.literal("\n风险：" + confirm.risk()).withStyle(ChatFormatting.RED));
		}
		text.append(Component.literal("\n"))
			.append(chatButton("[允许]", "/ai confirm " + confirm.id(), ChatFormatting.GREEN))
			.append(Component.literal("  "))
			.append(chatButton("[本次都允许]", "/ai confirm " + confirm.id() + " all", ChatFormatting.DARK_GREEN))
			.append(Component.literal("  "))
			.append(chatButton("[拒绝]", "/ai deny " + confirm.id(), ChatFormatting.RED))
			.append(openButton());
		return text;
	}

	private static MutableComponent chatButton(final String label, final String command, final ChatFormatting color) {
		return Component.literal(label).withStyle(s -> s.withColor(color).withBold(true).withClickEvent(new ClickEvent.RunCommand(command)));
	}

	/** Tells the player once per join when another key uses the same key as the panel. */
	private static void warnAboutKeyConflict(final Minecraft minecraft) {
		for (KeyMapping other : minecraft.options.keyMappings) {
			if (other != OPEN_KEY && other.same(OPEN_KEY) && !OPEN_KEY.isUnbound()) {
				chat(Component.literal("[AI] 打开 Tilde 面板的快捷键 " + OPEN_KEY.getTranslatedKeyMessage().getString() + " 和「"
					+ Component.translatable(other.getName()).getString() + "」冲突，可以在 选项 → 控制 → 按键绑定 里改；也可以直接输入 /ai 打开").withStyle(ChatFormatting.YELLOW));
				return;
			}
		}
	}
}
