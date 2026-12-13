package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Reads functions and function tags from a world's folder datapacks for the danger check. Deliberately over-inclusive:
 * when several packs define the same function or tag, all definitions count (a tag's "replace" is ignored), so the
 * check sees at least everything the game could run. Zipped packs are not read; their functions count as unknown.
 */
final class PackReader {
	private final List<Path> packs;
	private final Map<Path, String> overlay;

	/** {@code overlay}: planned file contents that replace (or add to) what is on disk. */
	PackReader(final List<Path> packs, final Map<Path, String> overlay) {
		this.packs = packs;
		this.overlay = overlay;
	}

	/** Folder datapacks in {@code datapacks}, ai_ packs first. */
	static List<Path> directoryPacks(final Path datapacks) {
		List<Path> ai = new ArrayList<>();
		List<Path> other = new ArrayList<>();
		if (Files.isDirectory(datapacks)) {
			try (DirectoryStream<Path> dirs = Files.newDirectoryStream(datapacks, Files::isDirectory)) {
				for (Path dir : dirs) {
					(dir.getFileName().toString().startsWith("ai_") ? ai : other).add(dir.normalize());
				}
			} catch (IOException ignored) {
			}
		}
		ai.sort(null);
		other.sort(null);
		ai.addAll(other);
		return ai;
	}

	private List<String> definitions(final String id, final String folder, final String extension) {
		String qualified = id.contains(":") ? id : "minecraft:" + id;
		String namespace = qualified.substring(0, qualified.indexOf(':'));
		String path = qualified.substring(qualified.indexOf(':') + 1);
		List<String> found = new ArrayList<>();
		for (Path pack : this.packs) {
			Path file = pack.resolve("data").resolve(namespace).resolve(folder).resolve(path + extension).normalize();
			if (!file.startsWith(pack)) {
				continue; // "..": not a real id
			}
			if (this.overlay.containsKey(file)) {
				found.add(this.overlay.get(file));
				continue;
			}
			try {
				if (Files.isRegularFile(file)) {
					found.add(Files.readString(file, StandardCharsets.UTF_8));
				}
			} catch (IOException ignored) {
			}
		}
		return found;
	}

	/** The function's lines (all definitions one after another), or null when no folder pack defines it. */
	@Nullable List<String> function(final String id) {
		List<String> definitions = this.definitions(id, "function", ".mcfunction");
		if (definitions.isEmpty()) {
			return null;
		}
		List<String> lines = new ArrayList<>();
		for (String definition : definitions) {
			lines.addAll(definition.lines().toList());
		}
		return lines;
	}

	/** The tag's direct values from every pack (may include "#tag"), or null when unknown or unreadable. */
	@Nullable List<String> tag(final String id) {
		List<String> definitions = this.definitions(id, "tags/function", ".json");
		if (definitions.isEmpty()) {
			return null;
		}
		List<String> values = new ArrayList<>();
		try {
			for (String definition : definitions) {
				JsonArray array = JsonParser.parseString(definition).getAsJsonObject().getAsJsonArray("values");
				for (JsonElement value : array == null ? new JsonArray() : array) {
					String member = value.isJsonObject() ? Json.getString(value.getAsJsonObject(), "id", "") : value.getAsString();
					if (!member.isEmpty() && !values.contains(member)) {
						values.add(member);
					}
				}
			}
		} catch (RuntimeException e) {
			return null; // malformed: cannot say what it runs
		}
		return values;
	}
}
