package io.github.cokice.tilde.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RecipeBookTest {
	private static final Set<String> ITEMS = Set.of("minecraft:stick", "minecraft:diamond", "minecraft:diamond_sword", "minecraft:oak_planks",
		"minecraft:birch_planks", "minecraft:iron_ingot", "minecraft:iron_ore", "minecraft:chest", "minecraft:paper", "example:gear", "example:press");
	private static final JsonObject TAGS = JsonParser.parseString("{\"#minecraft:planks\": [\"minecraft:oak_planks\", \"minecraft:birch_planks\"]}").getAsJsonObject();

	private static JsonObject recipe(final String id, final String json) {
		JsonObject entry = new JsonObject();
		entry.addProperty("id", id);
		entry.add("recipe", JsonParser.parseString(json));
		return entry;
	}

	private static RecipeBook book() {
		RecipeBook book = new RecipeBook();
		book.update(List.of(
			recipe("minecraft:diamond_sword", """
				{"type": "minecraft:crafting_shaped", "category": "equipment", "pattern": ["#", "#", "X"],
				 "key": {"#": "minecraft:diamond", "X": "minecraft:stick"}, "result": {"id": "minecraft:diamond_sword", "count": 1}}"""),
			recipe("minecraft:chest", """
				{"type": "minecraft:crafting_shaped", "key": {"#": "#minecraft:planks"}, "pattern": ["###", "# #", "###"], "result": {"id": "minecraft:chest"}}"""),
			recipe("minecraft:iron_ingot", """
				{"type": "minecraft:smelting", "ingredient": "minecraft:iron_ore", "result": {"id": "minecraft:iron_ingot"}, "cookingtime": 200}"""),
			recipe("example:gear", """
				{"type": "example:pressing", "machine": "example:press", "inputs": [{"item": "minecraft:iron_ingot"}], "outputs": [{"id": "example:gear"}]}"""),
			recipe("minecraft:tagged_result", """
				{"type": "minecraft:crafting_shapeless", "ingredients": ["minecraft:paper"],
				 "result": {"id": "minecraft:stick", "components": {"minecraft:custom": "minecraft:diamond"}}}""")
		), ITEMS, TAGS);
		return book;
	}

	private static List<String> ids(final JsonObject found) {
		return found.getAsJsonArray("recipes").asList().stream().map(r -> r.getAsJsonObject().get("id").getAsString()).toList();
	}

	@Test
	void findsWhatMakesAnItem() {
		JsonObject found = book().find("minecraft:diamond_sword", false, 5, id -> id.equals("minecraft:stick") ? "木棍" : null);
		assertEquals(1, found.get("total").getAsInt());
		assertEquals(List.of("minecraft:diamond_sword"), ids(found));
		assertEquals("木棍", found.getAsJsonObject("names").get("minecraft:stick").getAsString());
	}

	@Test
	void inputsAreNotOutputs() {
		assertEquals(0, book().find("minecraft:diamond", false, 5, id -> null).get("total").getAsInt());
		assertEquals(List.of("minecraft:diamond_sword"), ids(book().find("minecraft:diamond", true, 5, id -> null)));
	}

	@Test
	void itemTagsCountAsTheirItems() {
		assertEquals(List.of("minecraft:chest"), ids(book().find("minecraft:birch_planks", true, 5, id -> null)));
	}

	@Test
	void unknownRecipeTypesStillWork() {
		assertEquals(List.of("example:pressing"), book().types("example"));
		assertTrue(book().types("missing").isEmpty());
		assertEquals(List.of("example:gear"), ids(book().find("example:gear", false, 5, id -> null)));
		assertEquals(List.of("example:gear"), ids(book().find("minecraft:iron_ingot", true, 5, id -> null)));
	}

	@Test
	void componentsOfAResultAreNotIngredients() {
		assertFalse(ids(book().find("minecraft:diamond", true, 5, id -> null)).contains("minecraft:tagged_result"));
	}

	@Test
	void limitCutsTheListButNotTheTotal() {
		RecipeBook book = new RecipeBook();
		book.update(List.of(
			recipe("a:one", "{\"type\": \"x\", \"result\": \"minecraft:stick\"}"),
			recipe("a:two", "{\"type\": \"x\", \"result\": \"minecraft:stick\"}")
		), ITEMS, TAGS);
		JsonObject found = book.find("minecraft:stick", false, 1, id -> null);
		assertEquals(2, found.get("total").getAsInt());
		assertEquals(List.of("a:one"), ids(found));
	}

	@Test
	void veryLongRecipesAreLeftOut() {
		RecipeBook book = new RecipeBook();
		book.update(List.of(recipe("a:long", "{\"type\": \"x\", \"note\": \"" + "x".repeat(2000) + "\", \"result\": \"minecraft:stick\"}")), ITEMS, TAGS);
		JsonObject first = book.find("minecraft:stick", false, 1, id -> null).getAsJsonArray("recipes").get(0).getAsJsonObject();
		assertFalse(first.has("recipe"));
		assertTrue(first.get("recipe_too_long").getAsBoolean());
	}
}
