package io.github.cokice.tilde.client.panel;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.BridgePaths;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.util.Mth;

/** Panel width in {@code <gameDir>/tilde/panel.json}. Every new panel starts on the conversation. */
final class PanelPrefs {
	static final double DEFAULT_WIDTH = 0.3;
	static final double MAX_WIDTH = 0.7;
	private static final Path FILE = BridgePaths.root().resolve("panel.json");

	/** Panel width as a share of the screen width, so it survives window and GUI scale changes. */
	static double width = DEFAULT_WIDTH;

	static {
		try {
			if (Files.exists(FILE)) {
				JsonObject json = JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
				if (json.has("width")) {
					width = Mth.clamp(json.get("width").getAsDouble(), 0.1, MAX_WIDTH);
				}
			}
		} catch (IOException | RuntimeException e) {
			Tilde.LOGGER.warn("[AI] could not read {}", FILE, e);
		}
	}

	private PanelPrefs() {
	}

	static void save() {
		JsonObject json = new JsonObject();
		json.addProperty("width", Json.round(width));
		try {
			Files.createDirectories(FILE.getParent());
			Json.writeAtomically(FILE, json);
		} catch (IOException e) {
			Tilde.LOGGER.warn("[AI] could not save {}", FILE, e);
		}
	}
}
