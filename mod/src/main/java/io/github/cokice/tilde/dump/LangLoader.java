package io.github.cokice.tilde.dump;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.Tilde;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.jspecify.annotations.Nullable;

/**
 * Reads en_us and zh_cn translation files directly, independent of the language the player selected:
 * every mod jar's {@code assets/<ns>/lang/*.json}, plus vanilla zh_cn from the launcher's asset index
 * (vanilla only ships en_us inside the game jar).
 */
public final class LangLoader {
	private static final List<String> DESCRIPTION_SUFFIXES = List.of(".desc", ".description", ".tooltip", ".lore", ".info", ".tip");
	private static final int DESCRIPTION_LINES = 4;
	private static final int MAX_DESCRIPTION = 200;

	public final Map<String, String> en = new HashMap<>();
	public final Map<String, String> zh = new HashMap<>();
	public @Nullable String vanillaZhSource;

	public static LangLoader load() {
		LangLoader loader = new LangLoader();
		// Vanilla first: readJson keeps the first value seen for a key.
		Stream<ModContainer> mods = FabricLoader.getInstance().getAllMods().stream()
			.sorted((a, b) -> Boolean.compare(!a.getMetadata().getId().equals("minecraft"), !b.getMetadata().getId().equals("minecraft")));
		mods.forEach(mod -> mod.getRootPaths().forEach(loader::readModLang));
		loader.readVanillaZhFromAssetIndex();
		return loader;
	}

	/**
	 * What a mod's language files say an item or block is for, if they follow one of the usual key patterns; Chinese
	 * when there is any. Null when nothing was found: most vanilla items have no such text.
	 */
	public @Nullable String description(final String key, final String id) {
		int colon = id.indexOf(':');
		String namespace = colon < 0 ? "minecraft" : id.substring(0, colon);
		String path = id.substring(colon + 1);
		List<String> keys = new ArrayList<>();
		for (String suffix : DESCRIPTION_SUFFIXES) {
			keys.add(key + suffix);
			for (int i = 0; i < DESCRIPTION_LINES; i++) {
				keys.add(key + suffix + "." + i);
				keys.add(key + suffix + i);
			}
		}
		keys.add("tooltip." + namespace + "." + path);
		keys.add(namespace + ".tooltip." + path);
		keys.add("tooltip." + key);
		for (Map<String, String> language : List.of(this.zh, this.en)) {
			StringBuilder text = new StringBuilder();
			for (String candidate : keys) {
				String line = language.get(candidate);
				if (line != null && !line.isBlank()) {
					text.append(text.isEmpty() ? "" : " ").append(line.replaceAll("§.", "").strip());
				}
			}
			if (!text.isEmpty()) {
				return text.length() > MAX_DESCRIPTION ? text.substring(0, MAX_DESCRIPTION) + "…" : text.toString();
			}
		}
		return null;
	}

	private void readModLang(final Path root) {
		Path assets = root.resolve("assets");
		if (!Files.isDirectory(assets)) {
			return;
		}
		try (Stream<Path> namespaces = Files.list(assets)) {
			namespaces.forEach(ns -> {
				readInto(ns.resolve("lang").resolve("en_us.json"), this.en);
				readInto(ns.resolve("lang").resolve("zh_cn.json"), this.zh);
			});
		} catch (IOException e) {
			Tilde.LOGGER.warn("Cannot list {}", assets, e);
		}
	}

	private static void readInto(final Path file, final Map<String, String> target) {
		if (!Files.isRegularFile(file)) {
			return;
		}
		try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			readJson(reader, target);
		} catch (IOException | RuntimeException e) {
			Tilde.LOGGER.warn("Cannot read language file {}", file, e);
		}
	}

	private static void readJson(final Reader reader, final Map<String, String> target) {
		JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
		for (Map.Entry<String, JsonElement> entry : json.entrySet()) {
			if (entry.getValue().isJsonPrimitive()) {
				target.putIfAbsent(entry.getKey(), entry.getValue().getAsString());
			}
		}
	}

	private void readVanillaZhFromAssetIndex() {
		String[] args = FabricLoader.getInstance().getLaunchArguments(true);
		String assetsDir = argument(args, "--assetsDir");
		String assetIndex = argument(args, "--assetIndex");
		// A dedicated server has no launch arguments for assets; look where launchers normally keep them.
		Path assets = assetsDir != null ? Path.of(assetsDir) : findAssetsDir();
		if (assets == null) {
			Tilde.LOGGER.warn("No Minecraft assets directory found; vanilla Chinese names will be missing");
			return;
		}
		try {
			Path index = assetIndex != null ? assets.resolve("indexes").resolve(assetIndex + ".json") : newestIndex(assets.resolve("indexes"));
			if (index == null || !Files.isRegularFile(index)) {
				Tilde.LOGGER.warn("No asset index found under {}; vanilla Chinese names will be missing", assets);
				return;
			}
			JsonObject objects = JsonParser.parseString(Files.readString(index, StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("objects");
			JsonObject entry = objects.getAsJsonObject("minecraft/lang/zh_cn.json");
			if (entry == null) {
				return;
			}
			String hash = entry.get("hash").getAsString();
			Path object = assets.resolve("objects").resolve(hash.substring(0, 2)).resolve(hash);
			Map<String, String> vanilla = new HashMap<>();
			try (Reader reader = Files.newBufferedReader(object, StandardCharsets.UTF_8)) {
				readJson(reader, vanilla);
			}
			// Vanilla entries win over mods that happen to reuse a vanilla key.
			this.zh.putAll(vanilla);
			this.vanillaZhSource = object.toString();
		} catch (IOException | RuntimeException e) {
			Tilde.LOGGER.warn("Cannot read vanilla zh_cn from the asset index in {}", assets, e);
		}
	}

	private static @Nullable Path findAssetsDir() {
		String home = System.getProperty("user.home");
		String appData = System.getenv("APPDATA");
		Path[] candidates = {
			FabricLoader.getInstance().getGameDir().resolve("assets"),
			appData == null ? null : Path.of(appData, ".minecraft", "assets"),
			Path.of(home, ".minecraft", "assets"),
			Path.of(home, "Library", "Application Support", "minecraft", "assets"),
		};
		for (Path candidate : candidates) {
			if (candidate != null && Files.isDirectory(candidate.resolve("indexes"))) {
				return candidate;
			}
		}
		return null;
	}

	private static @Nullable Path newestIndex(final Path indexes) throws IOException {
		if (!Files.isDirectory(indexes)) {
			return null;
		}
		try (Stream<Path> files = Files.list(indexes)) {
			return files.filter(p -> p.toString().endsWith(".json")).max((a, b) -> {
				try {
					return Files.getLastModifiedTime(a).compareTo(Files.getLastModifiedTime(b));
				} catch (IOException e) {
					return 0;
				}
			}).orElse(null);
		}
	}

	private static @Nullable String argument(final String[] args, final String name) {
		for (int i = 0; i + 1 < args.length; i++) {
			if (args[i].equals(name)) {
				return args[i + 1];
			}
		}
		return null;
	}
}
