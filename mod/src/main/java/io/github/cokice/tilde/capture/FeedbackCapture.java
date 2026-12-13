package io.github.cokice.tilde.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSource;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

/**
 * Collects every message produced while one AI command runs on the server thread:
 * feedback sent to the command source, plus system messages sent straight to the executing player
 * (mods such as WorldEdit talk to the player directly instead of through the command source).
 */
public final class FeedbackCapture implements CommandSource {
	private static @Nullable FeedbackCapture active;

	private final @Nullable ServerPlayer player;
	private final boolean tee;
	private final boolean quiet;
	private final List<JsonObject> messages = new ArrayList<>();
	private boolean forwarding;

	private FeedbackCapture(final @Nullable ServerPlayer player, final boolean tee, final boolean quiet) {
		this.player = player;
		this.tee = tee;
		this.quiet = quiet;
	}

	/** {@code quiet}: messages sent straight to the player are captured but not shown to them. */
	public static FeedbackCapture begin(final @Nullable ServerPlayer player, final boolean tee, final boolean quiet) {
		FeedbackCapture capture = new FeedbackCapture(player, tee, quiet);
		active = capture;
		return capture;
	}

	public void end() {
		if (active == this) {
			active = null;
		}
	}

	/** Called from the ServerPlayer mixin. Returns true when the message must not reach the player. */
	public static boolean onPlayerSystemMessage(final ServerPlayer target, final Component message, final boolean overlay) {
		FeedbackCapture capture = active;
		if (capture != null && !capture.forwarding && capture.player == target) {
			capture.add(message, overlay ? "overlay" : "player");
			return capture.quiet;
		}
		return false;
	}

	private void add(final Component message, final String channel) {
		JsonObject entry = new JsonObject();
		entry.addProperty("text", message.getString());
		entry.addProperty("channel", channel);
		if (isRed(message)) {
			entry.addProperty("error", true);
		}
		this.messages.add(entry);
	}

	private static boolean isRed(final Component message) {
		TextColor red = TextColor.fromLegacyFormat(ChatFormatting.RED);
		if (red.equals(message.getStyle().getColor())) {
			return true;
		}
		for (Component sibling : message.getSiblings()) {
			if (red.equals(sibling.getStyle().getColor())) {
				return true;
			}
		}
		return false;
	}

	public JsonArray messages() {
		JsonArray array = new JsonArray();
		this.messages.forEach(array::add);
		return array;
	}

	public boolean hasError() {
		return this.messages.stream().anyMatch(m -> m.has("error"));
	}

	@Override
	public void sendSystemMessage(final Component message) {
		this.add(message, "source");
		if (this.tee && this.player != null) {
			this.forwarding = true;
			try {
				this.player.sendSystemMessage(message);
			} finally {
				this.forwarding = false;
			}
		}
	}

	@Override
	public boolean acceptsSuccess() {
		return true;
	}

	@Override
	public boolean acceptsFailure() {
		return true;
	}

	@Override
	public boolean shouldInformAdmins() {
		return false;
	}
}
