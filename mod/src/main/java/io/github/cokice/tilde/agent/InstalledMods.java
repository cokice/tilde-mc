package io.github.cokice.tilde.agent;

import com.google.gson.JsonObject;
import io.github.cokice.tilde.BridgeException;
import io.github.cokice.tilde.BridgePaths;
import io.github.cokice.tilde.Tilde;
import java.io.IOException;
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

	/** One mod for the prompt. */
	record Row(String id, String name, boolean hasNotes) {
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
			rows.add(new Row(id, mod.getMetadata().getName(), notes.containsKey("mods/" + id)));
		}
		return format(rows);
	}

	static String format(final List<Row> rows) {
		if (rows.isEmpty()) {
			return "已安装的其他 mod：无。";
		}
		StringBuilder text = new StringBuilder("已安装的其他 mod（要查它的物品和命令，用 search 的 mod 参数填 id）：\n");
		for (Row row : rows.subList(0, Math.min(MAX_LISTED, rows.size()))) {
			String name = row.name().replaceAll("\\s+", " ").strip();
			text.append("- ").append(row.id()).append("：").append(name.length() > MAX_NAME ? name.substring(0, MAX_NAME) + "…" : name);
			if (row.hasNotes()) {
				text.append("（有速查卡 mods/").append(row.id()).append("）");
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
		if (notes().containsKey(topic)) {
			data.addProperty("notes", topic);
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

	/** True when a note comes from the mod it describes, not from this mod. */
	static boolean isFromOtherMod(final Path note) {
		Optional<Path> own = FabricLoader.getInstance().getModContainer(Tilde.MOD_ID).flatMap(mod -> mod.findPath(NOTES));
		return own.isEmpty() || !note.startsWith(own.get());
	}
}
