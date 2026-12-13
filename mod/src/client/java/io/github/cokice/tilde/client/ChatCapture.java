package io.github.cokice.tilde.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import org.jspecify.annotations.Nullable;

/** Collects chat lines added while one client command runs on the client thread. */
public final class ChatCapture {
	private static @Nullable ChatCapture active;

	private final List<JsonObject> messages = new ArrayList<>();

	static ChatCapture begin() {
		ChatCapture capture = new ChatCapture();
		active = capture;
		return capture;
	}

	void end() {
		if (active == this) {
			active = null;
		}
	}

	/** Called from the ChatComponent mixin. */
	public static void onChatMessage(final Component message) {
		ChatCapture capture = active;
		if (capture == null) {
			return;
		}
		JsonObject entry = new JsonObject();
		entry.addProperty("text", message.getString());
		entry.addProperty("channel", "client_chat");
		TextColor red = TextColor.fromLegacyFormat(ChatFormatting.RED);
		if (red.equals(message.getStyle().getColor()) || message.getSiblings().stream().anyMatch(s -> red.equals(s.getStyle().getColor()))) {
			entry.addProperty("error", true);
		}
		capture.messages.add(entry);
	}

	boolean hasError() {
		return this.messages.stream().anyMatch(m -> m.has("error"));
	}

	JsonArray messages() {
		JsonArray array = new JsonArray();
		this.messages.forEach(array::add);
		return array;
	}
}
