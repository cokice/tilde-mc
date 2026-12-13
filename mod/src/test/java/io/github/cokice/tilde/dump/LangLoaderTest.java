package io.github.cokice.tilde.dump;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LangLoaderTest {
	private static final String KEY = "item.example.wrench";
	private static final String ID = "example:wrench";

	@Test
	void nothingFound() {
		LangLoader lang = new LangLoader();
		lang.en.put(KEY, "Wrench");
		assertNull(lang.description(KEY, ID));
	}

	@Test
	void chineseWins() {
		LangLoader lang = new LangLoader();
		lang.en.put(KEY + ".tooltip", "Turns machines");
		lang.zh.put(KEY + ".tooltip", "转动机器");
		assertEquals("转动机器", lang.description(KEY, ID));
	}

	@Test
	void numberedLinesAreJoinedInOrder() {
		LangLoader lang = new LangLoader();
		lang.en.put(KEY + ".tooltip.0", "First");
		lang.en.put(KEY + ".tooltip.1", "second");
		assertEquals("First second", lang.description(KEY, ID));
	}

	@Test
	void otherKeyPatterns() {
		LangLoader lang = new LangLoader();
		lang.en.put("tooltip.example.wrench", "By id");
		assertEquals("By id", lang.description(KEY, ID));
		lang = new LangLoader();
		lang.en.put("example.tooltip.wrench", "By namespace");
		assertEquals("By namespace", lang.description(KEY, ID));
		lang = new LangLoader();
		lang.en.put("tooltip." + KEY, "By key");
		assertEquals("By key", lang.description(KEY, ID));
	}

	@Test
	void colorCodesAreRemovedAndLongTextCut() {
		LangLoader lang = new LangLoader();
		lang.en.put(KEY + ".desc", "§6Gold§r text");
		assertEquals("Gold text", lang.description(KEY, ID));
		lang.en.put(KEY + ".desc", "x".repeat(500));
		String text = lang.description(KEY, ID);
		assertEquals(201, text.length());
		assertTrue(text.endsWith("…"));
	}
}
