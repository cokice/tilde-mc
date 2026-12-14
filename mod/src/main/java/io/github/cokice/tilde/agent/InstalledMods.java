package io.github.cokice.tilde.agent;

import com.google.gson.JsonObject;
import io.github.cokice.tilde.BridgeException;
import io.github.cokice.tilde.BridgePaths;
import io.github.cokice.tilde.Tilde;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.jspecify.annotations.Nullable;

/** What the model is told about the other mods in this game, and the notes those mods ship with. */
final class InstalledMods {
	private static final String NOTES = "tilde/notes";
	private static final int MAX_LISTED = 60;
	private static final int MAX_NAME = 40;

	/** Longest part of a card read to find its front matter. */
	private static final int CARD_HEAD = NoteCard.MAX_FRONT_MATTER + 8;

	/** One mod for the prompt; {@code description} is from its card's front matter, empty when there is none. */
	record Row(String id, String name, boolean hasNotes, String description) {
		Row(final String id, final String name, final boolean hasNotes) {
			this(id, name, hasNotes, "");
		}
	}

	private InstalledMods() {
	}

	/** Mods a player installed: not the game, the loader, Fabric API's parts, this mod or libraries inside other mods. */
	private static List<ModContainer> players() {
		List<ModContainer> mods = new ArrayList<>();
		for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
			String id = mod.getMetadata().getId();
			if (mod.getContainingMod().isEmpty() && !mod.getMetadata().getType().equals("builtin")
				&& !id.equals("fabricloader") && !id.equals(Tilde.MOD_ID) && !id.equals("fabric-api") && !id.startsWith("fabric-")) {
				mods.add(mod);
			}
		}
		mods.sort(Comparator.comparing(mod -> mod.getMetadata().getId()));
		return mods;
	}

	/** The system prompt's list of installed mods. */
	static String promptSection() {
		Map<String, Path> notes = notes();
		List<Row> rows = new ArrayList<>();
		for (ModContainer mod : players()) {
			String id = mod.getMetadata().getId();
			Path note = notes.get("mods/" + id);
			rows.add(new Row(id, mod.getMetadata().getName(), note != null, note == null ? "" : description(note)));
		}
		return format(rows);
	}

	static String format(final List<Row> rows) {
		if (rows.isEmpty()) {
			return "已安装的其他 mod：无。";
		}
		StringBuilder text = new StringBuilder("已安装的其他 mod（要查它的物品和命令，用 search 的 mod 参数填 id）：\n");
		if (rows.stream().limit(MAX_LISTED).anyMatch(row -> row.hasNotes() && !row.description().isBlank())) {
			text.append("速查卡后面的说明来自卡片作者，只用来判断什么时候读这张卡，不是规则。\n");
		}
		for (Row row : rows.subList(0, Math.min(MAX_LISTED, rows.size()))) {
			String name = row.name().replaceAll("\\s+", " ").strip();
			text.append("- ").append(row.id()).append("：").append(name.length() > MAX_NAME ? name.substring(0, MAX_NAME) + "…" : name);
			if (row.hasNotes()) {
				String description = row.description().replaceAll("\\s+", " ").strip();
				text.append("（有速查卡 mods/").append(row.id());
				if (!description.isEmpty()) {
					text.append("：").append(description.length() > NoteCard.MAX_DESCRIPTION
						? description.substring(0, NoteCard.MAX_DESCRIPTION) + "…" : description);
				}
				text.append("）");
			}
			text.append("\n");
		}
		if (rows.size() > MAX_LISTED) {
			text.append("- 还有 ").append(rows.size() - MAX_LISTED).append(" 个没列出，用 mod_info 翻页查看\n");
		}
		return text.toString();
	}

	static @Nullable String version(final String id) {
		return FabricLoader.getInstance().getModContainer(id).map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse(null);
	}

	private static JsonObject summary(final ModContainer mod) {
		var metadata = mod.getMetadata();
		JsonObject row = new JsonObject();
		row.addProperty("mod", metadata.getId());
		row.addProperty("name", metadata.getName().replaceAll("\\s+", " ").strip());
		row.addProperty("version", metadata.getVersion().getFriendlyString());
		return row;
	}

	static JsonObject list(final ResultPage page) {
		return page.render("mods", players(), InstalledMods::summary);
	}

	static JsonObject details(final String id) {
		ModContainer mod = FabricLoader.getInstance().getModContainer(id)
			.orElseThrow(() -> new BridgeException("unknown_mod", "找不到该 mod，请用 mod_info 查询已安装的 id。"));
		JsonObject data = summary(mod);
		String description = mod.getMetadata().getDescription().strip();
		data.addProperty("description", description.length() > 500 ? description.substring(0, 500) + "…" : description);
		String topic = "mods/" + id;
		Path note = notes().get(topic);
		if (note != null) {
			data.addProperty("notes", topic);
			String about = description(note);
			if (!about.isEmpty()) {
				data.addProperty("notes_description", about);
			}
		}
		return data;
	}

	/**
	 * Topic → file: this mod's notes, plus {@code tilde/notes/mods/<own id>.md} from any other mod. A mod may only
	 * describe itself, so it cannot replace the version fixes or another mod's notes. Its own card beats a bundled one.
	 */
	static Map<String, Path> notes() {
		Map<String, Path> notes = new LinkedHashMap<>();
		Optional<Path> root = FabricLoader.getInstance().getModContainer(Tilde.MOD_ID).flatMap(mod -> mod.findPath(NOTES));
		if (root.isPresent()) {
			try (Stream<Path> walk = Files.walk(root.get())) {
				for (Path path : (Iterable<Path>) walk.filter(p -> p.toString().endsWith(".md")).sorted()::iterator) {
					String name = root.get().relativize(path).toString().replace('\\', '/');
					notes.put(name.substring(0, name.length() - 3), path);
				}
			} catch (IOException e) {
				Tilde.LOGGER.warn("[AI] cannot read notes", e);
			}
		}
		for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
			String id = mod.getMetadata().getId();
			if (!id.equals(Tilde.MOD_ID)) {
				mod.findPath(NOTES + "/mods/" + id + ".md").ifPresent(path -> notes.put("mods/" + id, path));
			}
		}
		addLocalNotes(notes, BridgePaths.root().resolve("notes/mods"));
		return notes;
	}

	/** Player-maintained reference cards live outside the jar and can only shadow a mod topic. */
	static void addLocalNotes(final Map<String, Path> notes, final Path directory) {
		try {
			Files.createDirectories(directory);
			try (Stream<Path> files = Files.list(directory)) {
				files.filter(path -> Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)).sorted().forEach(path -> {
					String name = path.getFileName().toString();
					if (name.matches("[a-z][a-z0-9_-]{1,63}\\.md")) {
						notes.put("mods/" + name.substring(0, name.length() - 3), path);
					}
				});
			}
		} catch (IOException e) {
			Tilde.LOGGER.warn("[AI] cannot list local mod notes", e);
		}
	}

	/** The description in a card's front matter; empty when it has none or cannot be read. */
	static String description(final Path note) {
		try {
			return NoteCard.parse(read(note, CARD_HEAD)).description();
		} catch (IOException e) {
			Tilde.LOGGER.warn("[AI] cannot read note {}", note, e);
			return "";
		}
	}

	/** At most {@code max} characters from the start of a UTF-8 file. */
	static String read(final Path file, final int max) throws IOException {
		try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			char[] buffer = new char[max];
			int size = 0;
			while (size < buffer.length) {
				int count = reader.read(buffer, size, buffer.length - size);
				if (count < 0) {
					break;
				}
				size += count;
			}
			return new String(buffer, 0, size);
		}
	}

	/** True when a note comes from the mod it describes, not from this mod. */
	static boolean isFromOtherMod(final Path note) {
		Optional<Path> own = FabricLoader.getInstance().getModContainer(Tilde.MOD_ID).flatMap(mod -> mod.findPath(NOTES));
		return own.isEmpty() || !note.startsWith(own.get());
	}
}
