package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Every recipe the game has loaded, as the game itself would write it to JSON, so mods' own recipe types work without
 * knowing their formats: an item named under a key like "result" is an output, any other item or item tag an input.
 */
public final class RecipeBook {
	private static final Set<String> OUTPUT_KEYS = Set.of("result", "results", "output", "outputs");
	/** Components on a result (e.g. its enchantments) say nothing about what the recipe makes or uses. */
	private static final Set<String> SKIPPED_KEYS = Set.of("type", "group", "category", "components");
	private static final int MAX_RECIPE_LENGTH = 1500;

	private record Recipe(String id, JsonObject json, Set<String> outputs, Set<String> inputs, Set<String> named) {
	}

	private volatile List<Recipe> recipes = List.of();

	public boolean isEmpty() {
		return this.recipes.isEmpty();
	}

	/** Recipe serializers registered in the requested namespace, including recipes added by other packs. */
	List<String> types(final String mod) {
		return this.recipes.stream().map(recipe -> recipe.json().get("type"))
			.filter(value -> value != null && value.isJsonPrimitive()).map(JsonElement::getAsString)
			.filter(type -> type.startsWith(mod + ":")).distinct().sorted().toList();
	}

	/**
	 * @param entries  {@code {id, recipe}} for each recipe
	 * @param items    all item ids
	 * @param itemTags {@code {"#tag": [item ids]}}, nested tags already expanded
	 */
	public void update(final List<JsonObject> entries, final Set<String> items, final JsonObject itemTags) {
		List<Recipe> list = new ArrayList<>();
		for (JsonObject entry : entries) {
			JsonObject json = entry.getAsJsonObject("recipe");
			Set<String> outputs = new HashSet<>();
			Set<String> inputs = new HashSet<>();
			Set<String> named = new HashSet<>();
			collect(json, false, items, itemTags, outputs, inputs, named);
			list.add(new Recipe(entry.get("id").getAsString(), json, outputs, inputs, named));
		}
		list.sort(Comparator.comparing(Recipe::id));
		this.recipes = List.copyOf(list);
	}

	private static void collect(final JsonElement element, final boolean output, final Set<String> items, final JsonObject itemTags,
		final Set<String> outputs, final Set<String> inputs, final Set<String> named) {
		if (element.isJsonObject()) {
			for (Map.Entry<String, JsonElement> e : element.getAsJsonObject().entrySet()) {
				if (!SKIPPED_KEYS.contains(e.getKey())) {
					collect(e.getValue(), output || OUTPUT_KEYS.contains(e.getKey()), items, itemTags, outputs, inputs, named);
				}
			}
		} else if (element.isJsonArray()) {
			element.getAsJsonArray().forEach(child -> collect(child, output, items, itemTags, outputs, inputs, named));
		} else if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
			String text = element.getAsString();
			if (text.startsWith("#") && itemTags.has(text)) {
				itemTags.getAsJsonArray(text).forEach(item -> (output ? outputs : inputs).add(item.getAsString()));
			} else if (items.contains(text)) {
				(output ? outputs : inputs).add(text);
				named.add(text);
			}
		}
	}

	/**
	 * Recipes that make {@code item}, or with {@code usage} that use it.
	 *
	 * @param nameOf gives the display name of an item id, or null
	 */
	public JsonObject find(final String item, final boolean usage, final int limit, final Function<String, @Nullable String> nameOf) {
		List<Recipe> matches = new ArrayList<>();
		for (Recipe recipe : this.recipes) {
			if ((usage ? recipe.inputs() : recipe.outputs()).contains(item)) {
				matches.add(recipe);
			}
		}
		JsonArray found = new JsonArray();
		Map<String, String> names = new HashMap<>();
		for (Recipe recipe : matches.subList(0, Math.min(limit, matches.size()))) {
			JsonObject json = new JsonObject();
			json.addProperty("id", recipe.id());
			json.addProperty("type", recipe.json().has("type") ? recipe.json().get("type").getAsString() : "?");
			if (recipe.json().toString().length() <= MAX_RECIPE_LENGTH) {
				json.add("recipe", recipe.json());
			} else {
				json.addProperty("recipe_too_long", true);
			}
			found.add(json);
			for (String id : recipe.named()) {
				String name = nameOf.apply(id);
				if (name != null) {
					names.put(id, name);
				}
			}
		}
		JsonObject namesJson = new JsonObject();
		names.keySet().stream().sorted().forEach(id -> namesJson.addProperty(id, names.get(id)));
		JsonObject out = new JsonObject();
		out.addProperty("total", matches.size());
		out.add("recipes", found);
		out.add("names", namesJson);
		return out;
	}
}
