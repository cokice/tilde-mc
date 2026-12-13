package io.github.cokice.tilde.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class CorrectionsTest {
	@Test
	void typoIsWidenedToTheWholeName() {
		assertEquals(new Corrections.Fix("sharpnes", "sharpness"),
			Corrections.diff("give @s netherite_sword[enchantments={sharpnes:5}]", "/give @s netherite_sword[enchantments={sharpness:5}]"));
	}

	@Test
	void typoFixedByDeletingLetters() {
		assertEquals(new Corrections.Fix("smiteee", "smite"),
			Corrections.diff("give @s diamond_sword[enchantments={smiteee:5}]", "give @s diamond_sword[enchantments={smite:5}]"));
	}

	@Test
	void oldComponentSyntax() {
		Corrections.Fix fix = Corrections.diff("give @s netherite_sword[enchantments={levels:{sharpness:5}}]", "give @s netherite_sword[enchantments={sharpness:5}]");
		assertEquals("levels:{sharpness:5}", fix.wrong());
		assertEquals("sharpness:5", fix.right());
	}

	@Test
	void blockStateValue() {
		assertEquals(new Corrections.Fix("nroth", "north"), Corrections.diff("setblock ~ ~ ~ oak_stairs[facing=nroth]", "setblock ~ ~ ~ oak_stairs[facing=north]"));
	}

	@Test
	void notACorrection() {
		assertNull(Corrections.diff("give @s diamond", "fill ~ ~ ~ ~1 ~1 ~1 stone"), "different command");
		assertNull(Corrections.diff("give @s", "give @s diamond"), "only something added");
		assertNull(Corrections.diff("give @s diamond_sword[enchantments={sharpnes:5}]", "give @s diamond_sword"), "the broken part was dropped");
		assertNull(Corrections.diff("give @s diamond", "give @s diamond"), "identical");
		assertNull(Corrections.diff("give @s diamond_sword[enchantments={sharpnes:5}]", "give @s golden_apple 64"), "a different item, not a fix");
	}
}
