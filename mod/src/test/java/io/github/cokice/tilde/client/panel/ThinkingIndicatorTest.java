package io.github.cokice.tilde.client.panel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ThinkingIndicatorTest {
	@Test
	void pairBouncesWithoutWrappingOrPausingAtEnds() {
		int[] expected = {0, 1, 2, 3, 4, 5, 6, 5, 4, 3, 2, 1, 0};
		for (int i = 0; i < expected.length; i++) {
			assertEquals(expected[i], ThinkingIndicator.position(110L * i));
			assertEquals(expected[i], ThinkingIndicator.position(110L * i + 109));
		}
	}

	@Test
	void twoBrightBlocksLeaveThreeDarkerBlocksBehindInEitherDirection() {
		int[] shades = {0xFF5B98F5, 0xFF60A0E8, 0xFF3E67A1, 0xFF2C4570, 0xFF223555};
		for (int slot = 0; slot < 8; slot++) {
			int expected = slot >= 3 ? shades[slot - 3] : 0;
			assertEquals(expected, ThinkingIndicator.blockColor(330, 7 - slot));
			assertEquals(expected, ThinkingIndicator.blockColor(990, slot));
		}
	}

	@Test
	void tailClipsAtEdgesAndChangesSidesAfterEachTurn() {
		int[] lengths = {2, 3, 4, 5, 5, 5, 5, 3, 4, 5, 5, 5, 5, 3};
		for (int step = 0; step < lengths.length; step++) {
			int blocks = 0;
			for (int slot = 0; slot < 8; slot++) {
				if (ThinkingIndicator.blockColor(110L * step + 50, slot) != 0) {
					blocks++;
				}
			}
			assertEquals(lengths[step], blocks, "step " + step);
		}
		assertEquals(0, ThinkingIndicator.blockColor(770, 4));
		assertEquals(0xFF3E67A1, ThinkingIndicator.blockColor(770, 7));
		assertEquals(0xFF3E67A1, ThinkingIndicator.blockColor(1430, 0));
		assertEquals(0, ThinkingIndicator.blockColor(1430, 3));
	}

	@Test
	void onlyPendingModelResponsesAnimate() {
		var model = new PanelModel();
		var entry = model.current();
		assertTrue(entry.thinking());
		entry.status = "等待你确认";
		assertFalse(entry.thinking());
		entry.status = "读取背包";
		assertFalse(entry.thinking());
		entry.status = "";
		assertTrue(entry.thinking());
		entry.done = true;
		assertFalse(entry.thinking());
		assertFalse(model.busy());
		model.chatThinkingSince = 123;
		model.clear();
		assertEquals(0, model.chatThinkingSince);
	}
}
