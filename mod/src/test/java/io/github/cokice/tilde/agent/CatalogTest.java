package io.github.cokice.tilde.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.BridgeException;
import org.junit.jupiter.api.Test;

class CatalogTest {
	private static Catalog catalog() {
		Catalog catalog = new Catalog();
		catalog.update(
			json("""
				{"items": {"example:wrench": {"max_stack": 1}, "minecraft:stick": {"max_stack": 64}}, "blocks": {},
				 "enchantments": {}, "entity_types": {}, "mob_effects": {}}"""),
			json("""
				{"example:wrench": {"type": "item", "en": "Wrench", "zh": "扳手", "description": "转动机器"},
				 "minecraft:stick": {"type": "item", "en": "Stick"}}"""),
			json("""
				{"machine": {"usage":"machine (start|<target>)","forms":["machine start","machine <target>"]},
				 "/copy": {"usage":"/copy [<args>]","forms":["/copy"]},
				 "give": {"usage":"give","forms":[]}}"""),
			json("""
				{"children": {
				  "give": {"type": "literal", "mod": "minecraft"},
				  "/copy": {"type":"literal","mod":"example","redirect":["machine"]},
				  "machine": {"type": "literal", "mod": "example", "children": {
				    "start": {"type": "literal","executable":true},
				    "target": {"type": "argument","parser":"brigadier:string","examples":["one","two"],
				      "properties":{"type":"word"},"executable":true}}},
				  "mystery": {"type": "literal"}}}""")
		);
		return catalog;
	}

	private static JsonObject json(final String text) {
		return JsonParser.parseString(text).getAsJsonObject();
	}

	@Test
	void searchShowsAnItemsDescription() {
		JsonObject first = catalog().searchJson("扳手", "item", null, 1).get(0).getAsJsonObject();
		assertEquals("转动机器", first.getAsJsonObject("info").get("description").getAsString());
	}

	@Test
	void commandOwners() {
		Catalog catalog = catalog();
		assertEquals("minecraft", catalog.commandMod("give"));
		assertEquals("example", catalog.commandMod("machine"));
		assertNull(catalog.commandMod("mystery"), "a command nobody claims stays unknown");
		assertNull(catalog.commandMod("missing"));
	}

	@Test
	void onlyFixedWordsAreSubcommands() {
		Catalog catalog = catalog();
		assertTrue(catalog.isSubcommand("machine", "start"));
		assertFalse(catalog.isSubcommand("machine", "target"), "an argument's name is not a subcommand");
		assertFalse(catalog.isSubcommand("machine", "anything"));
	}

	@Test
	void namesPreferChinese() {
		Catalog catalog = catalog();
		assertEquals("扳手", catalog.name("example:wrench"));
		assertEquals("Stick", catalog.name("minecraft:stick"));
		assertNull(catalog.name("example:missing"));
	}

	@Test
	void itemIdAcceptsIdsAndNames() {
		Catalog catalog = catalog();
		assertEquals("example:wrench", catalog.itemId("example:wrench"));
		assertEquals("minecraft:stick", catalog.itemId("stick"));
		assertEquals("example:wrench", catalog.itemId("扳手"));
		assertNull(catalog.itemId("完全没有这个东西"));
	}

	@Test
	void browseByModWithoutKnowingAnyCommandNames() {
		Catalog catalog = catalog();
		JsonObject args = json("""
			{"mod":"example","type":"command","limit":1}""");
		JsonObject first = catalog.searchPage(args);
		assertEquals(2, first.get("total").getAsInt());
		assertEquals("//copy", first.getAsJsonArray("results").get(0).getAsJsonObject().get("id").getAsString());
		args.add("offset", first.get("next_offset"));
		args.addProperty("query", " ");
		JsonObject last = catalog.searchPage(args);
		assertEquals("/machine", last.getAsJsonArray("results").get(0).getAsJsonObject().get("id").getAsString());
		assertFalse(last.has("next_offset"));
		args.addProperty("offset", Integer.MAX_VALUE);
		assertTrue(catalog.searchPage(args).getAsJsonArray("results").isEmpty());
		assertEquals(1, catalog.counts("example").get("item").getAsInt());
		assertThrows(BridgeException.class, () -> catalog.searchPage(new JsonObject()));
	}

	@Test
	void commandPagesExposeArgumentsAndRedirectsWithoutExpandingOrLosingNodes() {
		Catalog catalog = catalog();
		JsonObject first = catalog.commandTree("/machine", "example", new ResultPage(0, 2));
		assertEquals(3, first.get("total").getAsInt());
		assertFalse(first.getAsJsonArray("nodes").get(0).getAsJsonObject().has("children"));
		JsonObject last = catalog.commandTree("machine", null, new ResultPage(first.get("next_offset").getAsInt(), 2));
		assertFalse(last.has("next_offset"));
		JsonObject arg = last.getAsJsonArray("nodes").get(0).getAsJsonObject();
		assertEquals("/machine <target>", arg.get("path").getAsString());
		assertEquals("brigadier:string", arg.get("parser").getAsString());
		assertEquals("word", arg.getAsJsonObject("properties").get("type").getAsString());
		assertEquals(2, arg.getAsJsonArray("examples").size());
		JsonObject alias = catalog.commandTree("//copy", "example", new ResultPage(0, 20));
		assertEquals("machine", alias.getAsJsonArray("nodes").get(0).getAsJsonObject().getAsJsonArray("redirect").get(0).getAsString());
		assertThrows(BridgeException.class, () -> catalog.commandTree("/machine", "other", new ResultPage(0, 20)));
		assertThrows(BridgeException.class, () -> catalog.commandTree("/not_registered", null, new ResultPage(0, 20)));
	}
}
