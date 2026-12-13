package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.cokice.tilde.BridgeException;
import io.github.cokice.tilde.Json;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Searchable names, ids and key properties, built from the same data the dumps contain.
 * The model never sees whole dumps, only the top hits of {@link #search}.
 */
public final class Catalog {
	public record Entry(String id, String type, @Nullable String en, @Nullable String zh, JsonObject info) {
		JsonObject toJson() {
			JsonObject json = new JsonObject();
			json.addProperty("id", this.id);
			json.addProperty("type", this.type);
			if (this.zh != null) {
				json.addProperty("zh", this.zh);
			}
			if (this.en != null) {
				json.addProperty("en", this.en);
			}
			if (!this.info.isEmpty()) {
				json.add("info", this.info);
			}
			return json;
		}
	}

	private static final Map<String, String> TYPE_ALIASES = Map.ofEntries(
		Map.entry("物品", "item"), Map.entry("方块", "block"), Map.entry("附魔", "enchantment"),
		Map.entry("entity", "entity_type"), Map.entry("实体", "entity_type"), Map.entry("生物", "entity_type"),
		Map.entry("effect", "mob_effect"), Map.entry("效果", "mob_effect"), Map.entry("药水效果", "mob_effect"),
		Map.entry("生物群系", "biome"), Map.entry("命令", "command")
	);
	private static final Map<String, Integer> TYPE_PRIORITY = Map.of("item", 3, "enchantment", 3, "mob_effect", 2, "entity_type", 2, "block", 1);

	private volatile List<Entry> entries = List.of();
	private volatile Map<String, List<Entry>> byId = Map.of();
	private volatile Map<String, String> commandMods = Map.of();
	private volatile Map<String, Set<String>> subcommands = Map.of();
	/** Already serialized at world load. Keep the actual argument nodes, including branches absent from /help. */
	private volatile JsonObject commandRoots = new JsonObject();

	public boolean isEmpty() {
		return this.entries.isEmpty();
	}

	/** The mod that owns a top-level command ("minecraft" for vanilla); null when that could not be found out. */
	public @Nullable String commandMod(final String root) {
		return this.commandMods.get(root);
	}

	/** True when {@code word} is a fixed subcommand of {@code root}, not a free argument. */
	public boolean isSubcommand(final String root, final String word) {
		return this.subcommands.getOrDefault(root, Set.of()).contains(word);
	}

	/** The item an id or a name (any language) means; null when there is none. */
	public @Nullable String itemId(final String query) {
		String id = query.strip();
		for (Entry entry : this.byId.getOrDefault(id.contains(":") ? id : "minecraft:" + id, List.of())) {
			if (entry.type().equals("item")) {
				return entry.id();
			}
		}
		List<Entry> found = this.search(id, "item", null, 1);
		return found.isEmpty() ? null : found.getFirst().id();
	}

	/** The name of an id for showing to people: Chinese if known, else English; null when it has none. */
	public @Nullable String name(final String id) {
		List<Entry> candidates = this.byId.get(id);
		if (candidates == null || candidates.isEmpty()) {
			return null;
		}
		Entry entry = candidates.getFirst();
		return entry.zh() != null ? entry.zh() : entry.en();
	}

	/** Rebuilds the catalog from dump data (registries.json, lang.json, help.json, commands.json). */
	public void update(final JsonObject registries, final JsonObject lang, final JsonObject help, final JsonObject commands) {
		List<Entry> list = new ArrayList<>();

		for (Map.Entry<String, JsonElement> e : registries.getAsJsonObject("items").entrySet()) {
			JsonObject item = e.getValue().getAsJsonObject();
			JsonObject info = new JsonObject();
			info.add("max_stack", item.get("max_stack"));
			if (item.has("max_damage")) {
				info.add("durability", item.get("max_damage"));
			}
			list.add(entry(lang, e.getKey(), "item", info));
		}
		for (Map.Entry<String, JsonElement> e : registries.getAsJsonObject("blocks").entrySet()) {
			JsonObject block = e.getValue().getAsJsonObject();
			JsonObject info = new JsonObject();
			if (block.has("properties")) {
				info.add("states", block.get("properties"));
			}
			if (block.has("has_block_entity")) {
				info.addProperty("block_entity", true);
			}
			if (!block.has("item")) {
				info.addProperty("no_item", true);
			}
			list.add(entry(lang, e.getKey(), "block", info));
		}
		for (Map.Entry<String, JsonElement> e : registries.getAsJsonObject("enchantments").entrySet()) {
			JsonObject enchantment = e.getValue().getAsJsonObject();
			JsonObject info = new JsonObject();
			info.add("max_level", enchantment.get("max_level"));
			JsonArray exclusive = new JsonArray();
			enchantment.getAsJsonArray("exclusive_set").forEach(x -> {
				if (!x.getAsString().equals(e.getKey())) {
					exclusive.add(x);
				}
			});
			info.add("exclusive_with", exclusive);
			info.add("slots", enchantment.get("slots"));
			JsonArray supported = enchantment.getAsJsonArray("supported_items");
			info.addProperty("supported_items_count", supported.size());
			JsonArray sample = new JsonArray();
			for (int i = 0; i < Math.min(8, supported.size()); i++) {
				sample.add(supported.get(i));
			}
			info.add("supported_items_sample", sample);
			list.add(entry(lang, e.getKey(), "enchantment", info));
		}
		for (Map.Entry<String, JsonElement> e : registries.getAsJsonObject("entity_types").entrySet()) {
			JsonObject entity = e.getValue().getAsJsonObject();
			JsonObject info = new JsonObject();
			info.add("category", entity.get("category"));
			info.add("summonable", entity.get("summonable"));
			list.add(entry(lang, e.getKey(), "entity_type", info));
		}
		for (Map.Entry<String, JsonElement> e : registries.getAsJsonObject("mob_effects").entrySet()) {
			JsonObject info = new JsonObject();
			info.add("category", e.getValue().getAsJsonObject().get("category"));
			list.add(entry(lang, e.getKey(), "mob_effect", info));
		}
		for (Map.Entry<String, JsonElement> e : lang.entrySet()) {
			if (e.getValue().isJsonObject() && hasType(e.getValue().getAsJsonObject(), "biome")) {
				list.add(entry(lang, e.getKey(), "biome", new JsonObject()));
			}
		}
		JsonObject roots = commands.has("children") ? commands.getAsJsonObject("children") : new JsonObject();
		for (Map.Entry<String, JsonElement> e : help.entrySet()) {
			JsonObject usage = e.getValue().getAsJsonObject();
			JsonObject node = roots.has(e.getKey()) ? roots.getAsJsonObject(e.getKey()) : new JsonObject();
			JsonObject info = new JsonObject();
			info.add("usage", usage.get("usage"));
			JsonArray forms = new JsonArray();
			JsonArray all = usage.getAsJsonArray("forms");
			for (int i = 0; i < Math.min(6, all.size()); i++) {
				forms.add(all.get(i));
			}
			info.add("forms", forms);
			if (all.size() > forms.size()) {
				info.addProperty("forms_total", Json.getInt(usage, "forms_truncated", all.size()));
			}
			String mod = node.has("mod") ? node.get("mod").getAsString() : null;
			if (mod != null) {
				info.addProperty("mod", mod);
			}
			if (mod != null && !mod.equals("minecraft")) {
				info.addProperty("note", "mod 命令。参数若是自由文本（如 WorldEdit），check 只能验证命令名，要以 run 的反馈为准；WorldEdit 可用 //help <命令> 查用法");
			}
			list.add(new Entry("/" + e.getKey(), "command", e.getKey(), null, info));
		}

		Map<String, String> mods = new HashMap<>();
		Map<String, Set<String>> literals = new HashMap<>();
		for (Map.Entry<String, JsonElement> e : roots.entrySet()) {
			JsonObject node = e.getValue().getAsJsonObject();
			if (node.has("mod")) {
				mods.put(e.getKey(), node.get("mod").getAsString());
			}
			Set<String> words = new HashSet<>();
			if (node.has("children")) {
				node.getAsJsonObject("children").entrySet().forEach(child -> {
					if ("literal".equals(child.getValue().getAsJsonObject().get("type").getAsString())) {
						words.add(child.getKey());
					}
				});
			}
			literals.put(e.getKey(), words);
		}

		Map<String, List<Entry>> index = new HashMap<>();
		for (Entry entry : list) {
			index.computeIfAbsent(entry.id(), k -> new ArrayList<>()).add(entry);
		}
		this.commandMods = mods;
		this.commandRoots = roots;
		this.subcommands = literals;
		this.entries = List.copyOf(list);
		this.byId = index;
	}

	private static boolean hasType(final JsonObject langEntry, final String type) {
		if (langEntry.has("type") && List.of(langEntry.get("type").getAsString().split(",")).contains(type)) {
			return true;
		}
		if (langEntry.has("also")) {
			for (JsonElement alt : langEntry.getAsJsonArray("also")) {
				if (alt.getAsJsonObject().get("type").getAsString().equals(type)) {
					return true;
				}
			}
		}
		return false;
	}

	private static Entry entry(final JsonObject lang, final String id, final String type, final JsonObject info) {
		String en = null;
		String zh = null;
		if (lang.has(id) && lang.get(id).isJsonObject()) {
			JsonObject names = lang.getAsJsonObject(id);
			if (!List.of(names.get("type").getAsString().split(",")).contains(type) && names.has("also")) {
				for (JsonElement alt : names.getAsJsonArray("also")) {
					if (alt.getAsJsonObject().get("type").getAsString().equals(type)) {
						names = alt.getAsJsonObject();
						break;
					}
				}
			}
			en = names.has("en") ? names.get("en").getAsString() : null;
			zh = names.has("zh") ? names.get("zh").getAsString() : null;
			if (names.has("description")) {
				info.add("description", names.get("description"));
			}
		}
		return new Entry(id, type, en, zh, info);
	}

	// ---------------------------------------------------------------- search

	private static String shortId(final String id) {
		return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
	}

	static double score(final Entry entry, final String query) {
		String id = entry.id().toLowerCase(Locale.ROOT);
		String shortId = shortId(id);
		String path = shortId.substring(shortId.indexOf(':') + 1).replaceFirst("^/+", "");
		String en = entry.en() == null ? "" : entry.en().toLowerCase(Locale.ROOT);
		String zh = entry.zh() == null ? "" : entry.zh();
		if (query.equals(id) || query.equals(shortId) || query.equals(path) || query.equals("/" + path)) {
			return 100;
		}
		if (query.equals(en) || query.equals(zh)) {
			return 95;
		}
		double best = 0;
		String[] fields = {zh, en, path};
		double[] bases = {80, 70, 70};
		for (int i = 0; i < fields.length; i++) {
			String field = fields[i];
			if (field.isEmpty()) {
				continue;
			}
			double lengthPenalty = Math.min(field.length() - query.length(), 20) * 0.5;
			if (field.startsWith(query)) {
				best = Math.max(best, bases[i] - lengthPenalty);
			} else if (field.contains(query)) {
				best = Math.max(best, bases[i] - 15 - lengthPenalty);
			}
		}
		if (best == 0) {
			String[] words = query.split("[\\s_]+");
			String haystack = id + " " + en + " " + zh;
			if (words.length > 1 && java.util.Arrays.stream(words).allMatch(haystack::contains)) {
				best = 40;
			}
		}
		return best;
	}

	public List<Entry> search(final String rawQuery, final @Nullable String type, final @Nullable String mod, final int limit) {
		return this.matches(rawQuery, type, mod).stream().limit(limit).toList();
	}

	List<Entry> matches(final String rawQuery, final @Nullable String type, final @Nullable String mod) {
		String query = rawQuery.strip().toLowerCase(Locale.ROOT);
		if (query.startsWith("minecraft:")) {
			query = query.substring("minecraft:".length());
		}
		String wanted = type == null ? null : TYPE_ALIASES.getOrDefault(type, type);
		if (query.isEmpty()) {
			if (mod == null || mod.isBlank()) {
				throw new BridgeException("bad_request", "请给出 query，或指定 mod 来浏览该模组。");
			}
			return this.entries.stream().filter(e -> (wanted == null || wanted.equals(e.type())) && matchesMod(e, mod))
				.sorted(Comparator.comparing(Entry::id).thenComparing(Entry::type)).toList();
		}
		record Scored(double score, int priority, int idLength, Entry entry) {
		}
		List<Scored> scored = new ArrayList<>();
		for (Entry entry : this.entries) {
			if (wanted != null && !entry.type().equals(wanted)) {
				continue;
			}
			if (mod != null && !matchesMod(entry, mod)) {
				continue;
			}
			double score = score(entry, query);
			if (score > 0) {
				scored.add(new Scored(score, TYPE_PRIORITY.getOrDefault(entry.type(), 0), entry.id().length(), entry));
			}
		}
		scored.sort(Comparator.comparingDouble(Scored::score).reversed()
			.thenComparing(Comparator.comparingInt(Scored::priority).reversed())
			.thenComparingInt(Scored::idLength).thenComparing(s -> s.entry().id()).thenComparing(s -> s.entry().type()));
		return scored.stream().map(Scored::entry).toList();
	}

	public JsonObject searchPage(final JsonObject args) {
		String mod = Json.getString(args, "mod", "").strip();
		List<Entry> found = this.matches(Json.getString(args, "query", ""), Json.getString(args, "type", null), mod.isEmpty() ? null : mod);
		JsonObject result = ResultPage.from(args, 8).render("results", found, Entry::toJson);
		if (found.isEmpty()) {
			result.addProperty("hint", "没找到。可用 mod_info 核对 mod id，或去掉 type、换用中文名、英文名或 id 的一部分。");
		}
		return result;
	}

	/** Indexed counts only. Resource namespaces need not coincide with a Fabric mod id. */
	JsonObject counts(final String mod) {
		Map<String, Integer> counts = new java.util.TreeMap<>();
		for (Entry entry : this.entries) {
			if (matchesMod(entry, mod)) {
				counts.merge(entry.type(), 1, Integer::sum);
			}
		}
		JsonObject out = new JsonObject();
		counts.forEach(out::addProperty);
		return out;
	}

	private record Node(String path, JsonObject data) {
		JsonObject describe() {
			JsonObject row = new JsonObject();
			row.addProperty("path", this.path);
			this.data.entrySet().forEach(field -> {
				if (!field.getKey().equals("children")) {
					row.add(field.getKey(), field.getValue().deepCopy());
				}
			});
			return row;
		}
	}

	/** A preorder traversal preserves every node without sending all descendants on every page. Never follow redirects. */
	private static void collectNodes(final List<Node> nodes, final String path, final JsonObject node) {
		nodes.add(new Node(path, node));
		if (node.has("children")) {
			node.getAsJsonObject("children").entrySet().forEach(e -> {
				JsonObject child = e.getValue().getAsJsonObject();
				String name = "argument".equals(Json.getString(child, "type", "")) ? "<" + e.getKey() + ">" : e.getKey();
				collectNodes(nodes, path + " " + name, child);
			});
		}
	}

	JsonObject commandTree(final String command, final @Nullable String mod, final ResultPage page) {
		String root = Danger.normalize(command);
		JsonObject tree = this.commandRoots.getAsJsonObject(root);
		if (tree == null || mod != null && !mod.equals(Json.getString(tree, "mod", null))) {
			throw new BridgeException("unknown_command", "未找到这个命令。请使用 search 返回的完整命令名（如 //replace），不要带参数。");
		}
		List<Node> nodes = new ArrayList<>();
		collectNodes(nodes, "/" + root, tree);
		JsonObject result = page.render("nodes", nodes, Node::describe);
		result.addProperty("command", "/" + root);
		if (tree.has("mod")) {
			result.add("mod", tree.get("mod"));
		}
		return result;
	}

	private static boolean matchesMod(final Entry entry, final String mod) {
		if (entry.type().equals("command")) {
			return entry.info().has("mod") && entry.info().get("mod").getAsString().equals(mod);
		}
		return entry.id().startsWith(mod + ":");
	}

	public JsonArray searchJson(final String query, final @Nullable String type, final @Nullable String mod, final int limit) {
		JsonArray array = new JsonArray();
		this.search(query, type, mod, limit).forEach(e -> array.add(e.toJson()));
		return array;
	}

	/** One-line description used in error hints, e.g. "minecraft:sharpness（锋利，最高 5 级）". */
	public String describe(final String id) {
		List<Entry> candidates = this.byId.getOrDefault(id, this.byId.get("minecraft:" + id));
		if (candidates == null || candidates.isEmpty()) {
			return id;
		}
		Entry entry = candidates.getFirst();
		String name = entry.zh() != null ? entry.zh() : entry.en();
		StringBuilder detail = new StringBuilder(name == null ? "" : name);
		if (entry.type().equals("enchantment") && entry.info().has("max_level")) {
			detail.append(detail.isEmpty() ? "" : "，").append("最高 ").append(entry.info().get("max_level").getAsInt()).append(" 级");
		}
		return detail.isEmpty() ? entry.id() : entry.id() + "（" + detail + "）";
	}
}
