package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Long-term memory in {@code <gameDir>/tilde/memory/}, as plain JSON the player can read and edit:
 * <ul>
 * <li>{@code places/<world>.json}: named places of one world (set when the player asks).</li>
 * <li>{@code preferences.json}: the player's standing instructions, for every world (set when the player asks).</li>
 * <li>{@code corrections.json}: "wrong → right" fixes learned automatically when a command failed and its fix passed.</li>
 * <li>{@code mod_commands.json}: versioned command forms with execution evidence, without argument values.</li>
 * <li>{@code trusted_commands.json}: mod commands the player allowed once, so they are not asked about again. No
 * tool of the assistant can write this file.</li>
 * </ul>
 * Live state (inventory, position, health) is never stored: it changes between messages.
 */
public final class MemoryStore {
	private static final int MAX_PLACES = 200;
	private static final int MAX_PREFERENCES = 50;
	private static final int MAX_CORRECTIONS = 500;
	private static final int PROMPT_CORRECTIONS = 15;
	private static final int MAX_TRUSTED = 500;
	private static final int MAX_MOD_COMMANDS = 300;

	private final Path root;

	public MemoryStore(final Path root) {
		this.root = root;
	}

	private Path placesFile(final String world) {
		String safe = world.replaceAll("[\\\\/:*?\"<>|]", "_");
		return this.root.resolve("places").resolve(safe + ".json");
	}

	private Path preferencesFile() {
		return this.root.resolve("preferences.json");
	}

	private Path correctionsFile() {
		return this.root.resolve("corrections.json");
	}

	private static JsonArray read(final Path file) {
		try {
			if (Files.isRegularFile(file)) {
				return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonArray();
			}
		} catch (IOException | RuntimeException e) {
			Tilde.LOGGER.warn("[AI] cannot read memory file {}", file, e);
		}
		return new JsonArray();
	}

	private static void write(final Path file, final JsonArray entries) {
		try {
			// A failed read presents an empty view. Never overwrite unreadable memory with that view.
			if (!Files.notExists(file)) {
				JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonArray();
			}
			Json.writeAtomically(file, entries);
		} catch (IOException | RuntimeException e) {
			Tilde.LOGGER.error("[AI] cannot write memory file {}", file, e);
			throw new io.github.cokice.tilde.BridgeException("memory_write_failed", "记忆文件异常或无法写入，已保留原文件 " + file.getFileName());
		}
	}

	/** Ids are a letter per kind plus a number: p3 (place), f2 (preference), c17 (correction), e1 (mod usage). */
	private static String nextId(final JsonArray entries, final String letter) {
		int max = 0;
		for (JsonElement entry : entries) {
			String id = Json.getString(entry.getAsJsonObject(), "id", "");
			if (id.startsWith(letter)) {
				try {
					max = Math.max(max, Integer.parseInt(id.substring(1)));
				} catch (NumberFormatException ignored) {
				}
			}
		}
		return letter + (max + 1);
	}

	private static String today() {
		return LocalDate.now().toString();
	}

	// ---------------------------------------------------------------- places

	/** Saves or updates (same name) a place. Returns the stored entry. */
	public synchronized JsonObject rememberPlace(final String world, final String name, final String dimension, final int[] pos, final int @Nullable [] size, final @Nullable String note) {
		Path file = this.placesFile(world);
		JsonArray places = read(file);
		JsonObject place = null;
		for (JsonElement entry : places) {
			if (Json.getString(entry.getAsJsonObject(), "name", "").equals(name)) {
				place = entry.getAsJsonObject();
			}
		}
		if (place == null) {
			if (places.size() >= MAX_PLACES) {
				throw new IllegalStateException("最多记 " + MAX_PLACES + " 个地点，先删掉一些");
			}
			place = new JsonObject();
			place.addProperty("id", nextId(places, "p"));
			place.addProperty("name", name);
			place.addProperty("created", today());
			places.add(place);
		}
		place.addProperty("dimension", dimension.contains(":") ? dimension : "minecraft:" + dimension);
		place.add("pos", ints(pos));
		if (size != null) {
			place.add("size", ints(size));
		} else {
			place.remove("size");
		}
		if (note != null && !note.isBlank()) {
			place.addProperty("note", note.strip());
		}
		place.addProperty("updated", today());
		write(file, places);
		return place;
	}

	/** Finds a place by exact name, as a copy; null when there is none. */
	public synchronized @Nullable JsonObject place(final String world, final String name) {
		for (JsonObject place : this.places(world)) {
			if (Json.getString(place, "name", "").equals(name)) {
				return place.deepCopy();
			}
		}
		return null;
	}

	/** Puts an earlier version of a place back (same id), undoing an update. */
	public synchronized void restorePlace(final String world, final JsonObject previous) {
		Path file = this.placesFile(world);
		JsonArray places = read(file);
		String id = Json.getString(previous, "id", "");
		for (int i = 0; i < places.size(); i++) {
			if (Json.getString(places.get(i).getAsJsonObject(), "id", "").equals(id)) {
				places.set(i, previous.deepCopy());
				write(file, places);
				return;
			}
		}
		places.add(previous.deepCopy());
		write(file, places);
	}

	private static JsonArray ints(final int[] values) {
		JsonArray array = new JsonArray();
		for (int value : values) {
			array.add(value);
		}
		return array;
	}

	public synchronized List<JsonObject> places(final String world) {
		List<JsonObject> list = new ArrayList<>();
		read(this.placesFile(world)).forEach(e -> list.add(e.getAsJsonObject()));
		return list;
	}

	// ---------------------------------------------------------------- preferences

	public synchronized JsonObject rememberPreference(final String text) {
		JsonArray preferences = read(this.preferencesFile());
		for (JsonElement entry : preferences) {
			if (Json.getString(entry.getAsJsonObject(), "text", "").equals(text.strip())) {
				return entry.getAsJsonObject();
			}
		}
		if (preferences.size() >= MAX_PREFERENCES) {
			throw new IllegalStateException("最多记 " + MAX_PREFERENCES + " 条偏好，先删掉一些");
		}
		JsonObject preference = new JsonObject();
		preference.addProperty("id", nextId(preferences, "f"));
		preference.addProperty("text", text.strip());
		preference.addProperty("created", today());
		preferences.add(preference);
		write(this.preferencesFile(), preferences);
		return preference;
	}

	public synchronized List<JsonObject> preferences() {
		List<JsonObject> list = new ArrayList<>();
		read(this.preferencesFile()).forEach(e -> list.add(e.getAsJsonObject()));
		return list;
	}

	// ---------------------------------------------------------------- corrections

	/** Records a learned fix; the same fix seen again only increases its count. */
	public synchronized void recordCorrection(final String command, final Corrections.Fix fix, final String error, final String gameVersion) {
		JsonArray corrections = read(this.correctionsFile());
		for (JsonElement entry : corrections) {
			JsonObject existing = entry.getAsJsonObject();
			if (Json.getString(existing, "wrong", "").equals(fix.wrong()) && Json.getString(existing, "right", "").equals(fix.right())
				&& Json.getString(existing, "game_version", "").equals(gameVersion)) {
				existing.addProperty("times", Json.getInt(existing, "times", 1) + 1);
				existing.addProperty("last_seen", today());
				write(this.correctionsFile(), corrections);
				return;
			}
		}
		JsonObject correction = new JsonObject();
		correction.addProperty("id", nextId(corrections, "c"));
		correction.addProperty("wrong", fix.wrong());
		correction.addProperty("right", fix.right());
		correction.addProperty("error", error.length() > 200 ? error.substring(0, 200) : error);
		correction.addProperty("command", Danger.tokenize(Danger.normalize(command)).getFirst());
		correction.addProperty("times", 1);
		correction.addProperty("game_version", gameVersion);
		correction.addProperty("first_seen", today());
		correction.addProperty("last_seen", today());
		corrections.add(correction);
		while (corrections.size() > MAX_CORRECTIONS) {
			corrections.remove(0);
		}
		write(this.correctionsFile(), corrections);
		Tilde.LOGGER.info("[AI] learned correction: {} -> {}", fix.wrong(), fix.right());
	}

	/** Corrections for this game version, most frequent first. Older versions' are kept but not used. */
	public synchronized List<JsonObject> corrections(final String gameVersion) {
		List<JsonObject> list = new ArrayList<>();
		read(this.correctionsFile()).forEach(e -> {
			if (Json.getString(e.getAsJsonObject(), "game_version", "").equals(gameVersion)) {
				list.add(e.getAsJsonObject());
			}
		});
		list.sort(Comparator.comparingInt((JsonObject c) -> Json.getInt(c, "times", 1)).reversed());
		return list;
	}

	public synchronized int otherVersionCorrections(final String gameVersion) {
		return read(this.correctionsFile()).size() - this.corrections(gameVersion).size();
	}

	/** Known fixes whose wrong form appears in a command that just failed. */
	public synchronized List<JsonObject> correctionsFor(final String failedCommand, final String gameVersion) {
		return this.corrections(gameVersion).stream().filter(c -> failedCommand.contains(Json.getString(c, "wrong", "\u0000"))).limit(3).toList();
	}

	// ---------------------------------------------------------------- observed mod usage (independent of permission decisions)

	private Path modCommandsFile() {
		return this.root.resolve("mod_commands.json");
	}

	/**
	 * Only the game's executed command nodes are eligible. The template contains literal names and
	 * argument placeholders, never argument values, player feedback or model-written instructions.
	 */
	synchronized void recordModCommand(final String mod, final @Nullable String version, final String gameVersion, final JsonObject run) {
		if (version == null || version.isBlank() || mod.equals("minecraft") || mod.equals(Tilde.MOD_ID)
			|| !Json.getBool(run, "ok", false) || !Json.getBool(run, "executed", false) || run.has("error")
			|| !"server".equals(Json.getString(run, "side", "")) || !run.has("nodes")) {
			return;
		}
		JsonArray contexts = run.getAsJsonArray("nodes");
		if (contexts.size() != 1 || contexts.get(0).getAsJsonArray().isEmpty()) {
			return;
		}
		JsonArray nodes = contexts.get(0).getAsJsonArray();
		List<String> words = new ArrayList<>();
		nodes.forEach(node -> words.add(node.getAsString()));
		String command = "/" + words.getFirst();
		String form = "/" + String.join(" ", words);
		if (form.length() > 256 || words.contains("help") || words.getFirst().equals("/help")) {
			return;
		}
		// A positive callback alone cannot validate arguments parsed privately by a mod.
		String evidence;
		if (Json.getInt(run, "changed_blocks", 0) > 0) {
			evidence = "blocks";
		} else if (run.has("inventory_changes") && !run.getAsJsonArray("inventory_changes").isEmpty()) {
			evidence = "inventory";
		} else if (!run.has("warning") && Json.getInt(run, "command_result", 0) > 0) {
			evidence = "command_result";
		} else {
			return;
		}
		JsonArray entries = read(this.modCommandsFile());
		JsonObject entry = null;
		for (int i = 0; i < entries.size(); i++) {
			JsonObject existing = entries.get(i).getAsJsonObject();
			if (mod.equals(Json.getString(existing, "mod", "")) && version.equals(Json.getString(existing, "version", ""))
				&& gameVersion.equals(Json.getString(existing, "game_version", "")) && form.equals(Json.getString(existing, "form", ""))) {
				entry = entries.remove(i).getAsJsonObject();
				break;
			}
		}
		if (entry == null) {
			entry = new JsonObject();
			entry.addProperty("id", nextId(entries, "e"));
			entry.addProperty("mod", mod);
			entry.addProperty("version", version);
			entry.addProperty("game_version", gameVersion);
			entry.addProperty("command", command);
			entry.addProperty("form", form);
		}
		entry.addProperty("times", Json.getInt(entry, "times", 0) + 1);
		entry.addProperty("evidence", evidence);
		entry.addProperty("last_seen", today());
		entries.add(entry);
		while (entries.size() > MAX_MOD_COMMANDS) {
			entries.remove(0);
		}
		write(this.modCommandsFile(), entries);
	}

	public List<JsonObject> modCommands(final String gameVersion) {
		return this.modCommands(gameVersion, InstalledMods::version);
	}

	synchronized List<JsonObject> modCommands(final String gameVersion, final Function<String, String> versionOf) {
		List<JsonObject> active = new ArrayList<>();
		for (JsonElement element : read(this.modCommandsFile())) {
			JsonObject entry = element.getAsJsonObject();
			String mod = Json.getString(entry, "mod", "");
			if (gameVersion.equals(Json.getString(entry, "game_version", ""))
				&& Json.getString(entry, "version", "").equals(versionOf.apply(mod))) {
				active.add(entry);
			}
		}
		return active.reversed();
	}

	// ---------------------------------------------------------------- trusted mod commands

	private Path trustedFile() {
		return this.root.resolve("trusted_commands.json");
	}

	public synchronized boolean isTrustedCommand(final String key) {
		for (JsonElement entry : read(this.trustedFile())) {
			if (Json.getString(entry.getAsJsonObject(), "command", "").equals(key)) {
				return true;
			}
		}
		return false;
	}

	/** Records commands the player just allowed. {@code key} names the mod's version, so an update asks again. */
	public synchronized void trustCommands(final Collection<String> keys) {
		JsonArray entries = read(this.trustedFile());
		for (String key : keys) {
			if (this.isTrustedCommand(key) || entries.size() >= MAX_TRUSTED) {
				continue;
			}
			JsonObject entry = new JsonObject();
			entry.addProperty("command", key);
			entry.addProperty("created", today());
			entries.add(entry);
			write(this.trustedFile(), entries);
		}
	}

	// ---------------------------------------------------------------- forget

	/** Removes one entry by id. Command usage and trust are stored separately. */
	public synchronized boolean forget(final String world, final String id) {
		List<Path> files = switch (id.isEmpty() ? ' ' : id.charAt(0)) {
			case 'p' -> List.of(this.placesFile(world));
			case 'f' -> List.of(this.preferencesFile());
			case 'c' -> List.of(this.correctionsFile());
			case 'e' -> List.of(this.modCommandsFile());
			default -> List.of();
		};
		for (Path file : files) {
			JsonArray entries = read(file);
			for (int i = 0; i < entries.size(); i++) {
				if (Json.getString(entries.get(i).getAsJsonObject(), "id", "").equals(id)) {
					entries.remove(i);
					write(file, entries);
					return true;
				}
			}
		}
		return false;
	}

	// ---------------------------------------------------------------- prompt

	public static String describePlace(final JsonObject place) {
		JsonArray pos = place.getAsJsonArray("pos");
		StringBuilder text = new StringBuilder(Json.getString(place, "name", "?"))
			.append("：").append(Json.getString(place, "dimension", "minecraft:overworld").replace("minecraft:", ""))
			.append(" ").append(pos.get(0).getAsInt()).append(" ").append(pos.get(1).getAsInt()).append(" ").append(pos.get(2).getAsInt());
		if (place.has("size")) {
			JsonArray size = place.getAsJsonArray("size");
			text.append("，大小 ").append(size.get(0).getAsInt()).append("x").append(size.get(1).getAsInt()).append("x").append(size.get(2).getAsInt());
		}
		if (place.has("note")) {
			text.append("（").append(Json.getString(place, "note", "")).append("）");
		}
		return text.toString();
	}

	/** Short memory section for the system prompt; empty string when nothing is remembered. */
	public synchronized String promptSection(final String world, final String gameVersion) {
		StringBuilder text = new StringBuilder();
		List<JsonObject> preferences = this.preferences();
		if (!preferences.isEmpty()) {
			text.append("玩家的长期偏好（要遵守）：\n");
			preferences.forEach(p -> text.append("- ").append(Json.getString(p, "text", "")).append("\n"));
		}
		List<JsonObject> places = this.places(world);
		if (!places.isEmpty()) {
			text.append("这个存档里记住的地点（用之前先 inspect 核对那里是否还是原样）：\n");
			if (places.size() <= 30) {
				places.forEach(p -> text.append("- ").append(describePlace(p)).append("\n"));
			} else {
				text.append("- 共 ").append(places.size()).append(" 个，用 recall 查：")
					.append(String.join("、", places.stream().map(p -> Json.getString(p, "name", "")).toList())).append("\n");
			}
		}
		List<JsonObject> corrections = this.corrections(gameVersion);
		if (!corrections.isEmpty()) {
			text.append("以前在这个版本里写错过、已验证的改法（别再写左边的）：\n");
			// The most frequent ones, listed in the order they were learned: a count going up must not reorder the
			// prompt, which would make DeepSeek's prompt cache miss from here on.
			List<JsonObject> chosen = corrections.subList(0, Math.min(PROMPT_CORRECTIONS, corrections.size()));
			List<JsonObject> learned = new ArrayList<>();
			read(this.correctionsFile()).forEach(e -> {
				if (chosen.contains(e.getAsJsonObject())) {
					learned.add(e.getAsJsonObject());
				}
			});
			learned.forEach(c -> text.append("- ").append(Json.getString(c, "wrong", "")).append(" → ").append(Json.getString(c, "right", "")).append("\n"));
		}
		return text.toString();
	}
}
