package io.github.cokice.tilde.service;

import com.google.gson.JsonObject;
import io.github.cokice.tilde.Json;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.Identifier;

/**
 * Item components and other codec-parsed values fail with the cursor at the start of the whole value and a message
 * such as "Failed to get element minecraft:sharpnes". This moves the cursor onto the bad id and suggests registry ids.
 */
final class RegistryHints {
	private static final String ID = "([a-z0-9_.-]+:[a-z0-9_./-]+)";
	private static final Pattern UNKNOWN_KEY = Pattern.compile("Unknown registry key in ResourceKey\\[[^ ]+ / ([a-z0-9_.-]+:[a-z0-9_./-]+)\\]: " + ID);
	private static final Pattern FAILED_ELEMENT = Pattern.compile("(?:Failed to get element|Missing element) (?:ResourceKey\\[([a-z0-9_.-]+:[a-z0-9_./-]+) / )?" + ID);

	private RegistryHints() {
	}

	static void refine(final RegistryAccess registries, final String command, final JsonObject error) {
		String message = Json.getString(error, "message", "");
		String registry = null;
		String badId = null;
		Matcher unknownKey = UNKNOWN_KEY.matcher(message);
		Matcher failedElement = FAILED_ELEMENT.matcher(message);
		if (unknownKey.find()) {
			registry = unknownKey.group(1);
			badId = unknownKey.group(2);
		} else if (failedElement.find()) {
			registry = failedElement.group(1);
			badId = failedElement.group(2);
		}
		if (badId == null) {
			return;
		}
		Identifier id = Identifier.tryParse(badId);
		if (id == null) {
			return;
		}

		int gameCursor = Json.getInt(error, "cursor", 0);
		int at = locate(command, Math.max(0, gameCursor), id);
		if (at >= 0) {
			String written = command.startsWith(id.toString(), at) ? id.toString() : id.getPath();
			error.addProperty("game_cursor", gameCursor);
			error.addProperty("cursor", at);
			error.addProperty("near", written);
			error.addProperty("context", (at > 10 ? "..." : "") + command.substring(Math.max(0, at - 10), at) + "<--[HERE]");
		}

		// Candidate ids per registry; restrict to the named registry when the message says which one.
		Map<String, String> registryOf = new HashMap<>();
		List<String> candidates = new ArrayList<>();
		String wanted = registry;
		registries.registries()
			.filter(entry -> wanted == null || entry.key().identifier().toString().equals(wanted))
			.forEach(entry -> entry.value().keySet().forEach(key -> {
				String text = key.toString();
				if (registryOf.putIfAbsent(text, entry.key().identifier().toString()) == null) {
					candidates.add(text);
				}
			}));
		List<String> close = CommandAnalysis.closeMatches(id.toString(), candidates);
		if (!close.isEmpty()) {
			error.add("did_you_mean", Json.strings(close));
			error.addProperty("did_you_mean_registry", registryOf.get(close.getFirst()));
		}
		error.remove("expected");
		error.remove("expected_total");
	}

	/** Position of the id as written (with or without namespace) at or after the game's cursor. */
	private static int locate(final String command, final int from, final Identifier id) {
		for (String form : List.of(id.toString(), id.getPath())) {
			int index = command.indexOf(form, from);
			while (index >= 0) {
				boolean startsToken = index == 0 || !isIdChar(command.charAt(index - 1));
				int end = index + form.length();
				// A ':' right after the id is SNBT syntax ("sharpness:5"), not part of the id.
				boolean endsToken = end >= command.length() || command.charAt(end) == ':' || !isIdChar(command.charAt(end));
				if (startsToken && endsToken) {
					return index;
				}
				index = command.indexOf(form, index + 1);
			}
		}
		return -1;
	}

	private static boolean isIdChar(final char c) {
		return Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '-' || c == '/' || c == ':';
	}
}
