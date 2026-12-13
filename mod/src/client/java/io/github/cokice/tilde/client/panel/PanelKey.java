package io.github.cokice.tilde.client.panel;

/** One press either opens the panel on release or starts dictation while still held. */
final class PanelKey {
	enum Action { NONE, OPEN, RECORD }
	static final long HOLD_NANOS = 300_000_000L;
	private long started;
	private boolean pressed;
	private boolean consumed;

	Action update(final boolean allowed, final boolean clicked, final boolean down, final long now) {
		if (!allowed || this.consumed) {
			this.pressed = false;
			this.consumed = down;
			return Action.NONE;
		}
		if (clicked && !this.pressed) {
			this.pressed = true;
			this.started = now;
		}
		if (this.pressed && !down) {
			this.pressed = false;
			return Action.OPEN;
		}
		if (this.pressed && now - this.started >= HOLD_NANOS) {
			this.pressed = false;
			this.consumed = true;
			return Action.RECORD;
		}
		return Action.NONE;
	}
}
