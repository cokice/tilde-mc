package io.github.cokice.tilde.client.panel;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.cokice.tilde.BridgeException;
import io.github.cokice.tilde.Json;
import java.io.File;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;

/**
 * Development-only test hook behind POST /debug/panel, so the panel can be exercised and screenshotted without a
 * person at the keyboard. Runs on the client thread.
 */
public final class PanelDebug {
	private PanelDebug() {
	}

	public static CompletableFuture<JsonObject> handle(final JsonObject request) {
		Minecraft minecraft = Minecraft.getInstance();
		String action = Json.getString(request, "action", "");
		JsonObject result = new JsonObject();
		result.addProperty("ok", true);
		switch (action) {
			case "open" -> PanelClient.open();
			// Sends a command as if the player typed it in chat (without the leading slash).
			case "command" -> minecraft.player.connection.sendCommand(Json.getString(request, "text", ""));
			case "close" -> minecraft.gui.setScreen(null);
			case "type" -> screen().input().setValue(Json.getString(request, "text", ""));
			case "send" -> {
				screen().input().setValue(Json.getString(request, "text", ""));
				screen().send();
			}
			case "key" -> result.addProperty("handled", screen().keyPressed(new KeyEvent(Json.getInt(request, "key", 0), 0, 0)));
			case "click" -> result.addProperty("clicked", screen().click(Json.getString(request, "label", "")));
			case "scroll" -> screen().scrollBy(Json.getInt(request, "pixels", 0));
			case "resize" -> {
				// Re-layout at a different GUI size, e.g. to check a narrow window.
				AiPanelScreen screen = screen();
				screen.resize(Json.getInt(request, "width", screen.width), Json.getInt(request, "height", screen.height));
			}
			case "drag" -> {
				// Drags the panel's left edge to x, through the same mouse handlers a player uses.
				AiPanelScreen screen = screen();
				double y = screen.panelTop() + 10;
				MouseButtonInfo button = new MouseButtonInfo(0, 0);
				result.addProperty("grabbed", screen.mouseClicked(new MouseButtonEvent(screen.panelLeft(), y, button), false));
				double x = Json.getInt(request, "x", screen.panelLeft());
				screen.mouseDragged(new MouseButtonEvent(x, y, button), x - screen.panelLeft(), 0);
				screen.mouseReleased(new MouseButtonEvent(x, y, button));
				result.addProperty("width_share", PanelPrefs.width);
			}
			case "mouse" -> {
				// Raw mouse input: {type: press|drag|release, x, y}.
				AiPanelScreen screen = screen();
				MouseButtonEvent mouse = new MouseButtonEvent(Json.getInt(request, "x", 0), Json.getInt(request, "y", 0), new MouseButtonInfo(0, 0));
				boolean handled = switch (Json.getString(request, "type", "press")) {
					case "drag" -> screen.mouseDragged(mouse, 0, 0);
					case "release" -> screen.mouseReleased(mouse);
					default -> screen.mouseClicked(mouse, false);
				};
				result.addProperty("handled", handled);
				result.addProperty("effort", PanelClient.MODEL.effort);
			}
			case "state" -> {
				PanelModel model = PanelClient.MODEL;
				AiPanelScreen screen = AiPanelScreen.current();
				if (screen != null) {
					result.addProperty("left", screen.panelLeft());
					result.addProperty("top", screen.panelTop());
					result.addProperty("screen_width", screen.width);
					JsonArray slider = new JsonArray();
					for (int value : screen.sliderBounds()) {
						slider.add(value);
					}
					result.add("slider", slider);
				}
				result.addProperty("open", AiPanelScreen.current() != null);
				result.addProperty("busy", model.busy());
				result.addProperty("mode", model.mode);
				result.addProperty("expanded", screen != null && screen.settingsOpen());
				result.addProperty("effort", model.effort);
				result.addProperty("confirm", model.confirm == null ? null : model.confirm.command());
				JsonArray entries = new JsonArray();
				for (PanelModel.Entry entry : model.entries) {
					JsonObject e = new JsonObject();
					e.addProperty("kind", entry.kind.name());
					e.addProperty("text", entry.text);
					e.addProperty("done", entry.done);
					e.addProperty("steps", entry.steps.size());
					e.addProperty("undo", entry.undoIds.size());
					entries.add(e);
				}
				result.add("entries", entries);
			}
			case "screenshot" -> {
				String name = Json.getString(request, "name", "panel") + ".png";
				CompletableFuture<JsonObject> done = new CompletableFuture<>();
				Screenshot.grab(minecraft.gameDirectory, name, minecraft.gameRenderer.mainRenderTarget(), 1, message -> {
					result.addProperty("path", new File(new File(minecraft.gameDirectory, "screenshots"), name).getAbsolutePath());
					done.complete(result);
				});
				return done;
			}
			default -> throw new BridgeException("bad_request", "unknown action " + action);
		}
		return CompletableFuture.completedFuture(result);
	}

	private static AiPanelScreen screen() {
		AiPanelScreen screen = AiPanelScreen.current();
		if (screen == null) {
			throw new BridgeException("not_open", "The AI panel is not open");
		}
		return screen;
	}
}
