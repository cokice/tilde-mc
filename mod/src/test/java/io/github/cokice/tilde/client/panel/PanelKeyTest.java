package io.github.cokice.tilde.client.panel;

import static io.github.cokice.tilde.client.panel.PanelKey.Action.NONE;
import static io.github.cokice.tilde.client.panel.PanelKey.Action.OPEN;
import static io.github.cokice.tilde.client.panel.PanelKey.Action.RECORD;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class PanelKeyTest {
	private final PanelKey key = new PanelKey();

	@Test
	void shortAndBetweenTicksTapsOpenOnRelease() {
		assertEquals(NONE, this.key.update(true, true, true, 0));
		assertEquals(OPEN, this.key.update(true, false, false, 100_000_000));
		assertEquals(OPEN, this.key.update(true, true, false, 200_000_000));
	}

	@Test
	void holdStartsOnceAndNeverOpensAgainOnRelease() {
		assertEquals(NONE, this.key.update(true, true, true, 0));
		assertEquals(NONE, this.key.update(true, true, true, PanelKey.HOLD_NANOS - 1));
		assertEquals(RECORD, this.key.update(true, false, true, PanelKey.HOLD_NANOS));
		assertEquals(NONE, this.key.update(true, true, true, 500_000_000));
		assertEquals(NONE, this.key.update(true, false, false, 600_000_000));
	}

	@Test
	void losingFocusRequiresANewPress() {
		assertEquals(NONE, this.key.update(true, true, true, 0));
		assertEquals(NONE, this.key.update(false, false, true, 100_000_000));
		assertEquals(NONE, this.key.update(true, true, true, 500_000_000));
		assertEquals(NONE, this.key.update(true, false, false, 600_000_000));
		assertEquals(OPEN, this.key.update(true, true, false, 700_000_000));
	}
}
