package io.github.cokice.tilde.client.panel;

import net.minecraft.client.gui.GuiGraphicsExtractor;

/** Two bright blocks and a fading three-block tail on an eight-stop track. */
final class ThinkingIndicator {
	private static final int STOPS = 8;
	private static final int STRIDE = 6;
	private static final int TRAVEL = STOPS - 2;
	private static final int STEP_MS = 110;
	private static final int[] SHADES = {0xFF5B98F5, 0xFF60A0E8, 0xFF3E67A1, 0xFF2C4570, 0xFF223555};
	static final int WIDTH = STOPS * STRIDE - 1;

	private ThinkingIndicator() {
	}

	static int position(final long elapsedMs) {
		int phase = (int) ((elapsedMs / STEP_MS) % (TRAVEL * 2));
		return Math.min(phase, TRAVEL * 2 - phase);
	}

	/** Zero marks an idle dot. Compare adjacent time steps so skipped frames never reverse the trail. */
	static int blockColor(final long elapsedMs, final int slot) {
		int first = position(elapsedMs);
		boolean right = elapsedMs < STEP_MS || first > position(elapsedMs - STEP_MS);
		int distance = right ? first + 1 - slot : slot - first;
		return distance >= 0 && distance < SHADES.length ? SHADES[distance] : 0;
	}

	static void draw(final GuiGraphicsExtractor graphics, final int left, final int y, final long started) {
		long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
		for (int i = 0; i < STOPS; i++) {
			int x = left + i * STRIDE;
			int color = blockColor(elapsedMs, i);
			if (color != 0) {
				graphics.fill(x, y, x + 5, y + 5, color);
			} else {
				graphics.fill(x + 2, y + 2, x + 4, y + 4, 0xFF34496C);
			}
		}
	}
}
