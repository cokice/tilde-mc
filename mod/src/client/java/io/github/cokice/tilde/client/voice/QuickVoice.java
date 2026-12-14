package io.github.cokice.tilde.client.voice;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/** In-world dictation owns no Screen or text focus. Only the client thread changes the draft. */
public final class QuickVoice {
	private @Nullable VoiceInput voice;
	private String draft = "";
	private int page;
	private int pages = 1;

	public boolean active() {
		return this.voice != null || !this.draft.isEmpty();
	}

	public @Nullable VoiceInput voice() {
		return this.voice;
	}

	public String draft() {
		return this.draft;
	}

	public void start(final VoiceInput recording) {
		this.voice = recording;
	}

	/** Cancel before interpreting a lost key state as a release that would upload audio. */
	public void tick(final boolean allowed, final boolean down, final Consumer<String> error) {
		if (!allowed) {
			this.cancel();
			return;
		}
		if (this.voice == null) {
			return;
		}
		if (!down && this.voice.held()) {
			this.voice.release();
		}
		VoiceInput.Result result = this.voice.result();
		if (result == null) {
			return;
		}
		this.voice = null;
		if (!result.error().isEmpty()) {
			error.accept(result.error());
		} else if (this.draft.length() + result.text().length() > VoiceInput.INPUT_LIMIT) {
			error.accept("语音内容超过 " + VoiceInput.INPUT_LIMIT + " 字，请分段说。原文已保留");
		} else {
			this.draft += result.text();
			this.page = 0;
			this.pages = 1;
		}
	}

	public void cancel() {
		if (this.voice != null) {
			this.voice.cancel();
			this.voice = null;
		}
		this.draft = "";
		this.page = 0;
		this.pages = 1;
	}

	/** Re-clamp when a window resize or GUI scale change reflows the text. */
	public int page(final int count) {
		this.pages = count;
		this.page = Math.min(this.page, count - 1);
		return this.page;
	}

	public boolean key(final int key, final int action, final boolean busy, final Consumer<String> send) {
		if (!this.active() || action == InputConstants.RELEASE) {
			return false;
		}
		if (key == InputConstants.KEY_ESCAPE) {
			this.cancel();
			return true;
		}
		if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) {
			// Holding Enter through transcription or a busy request must never submit on repeat.
			if (action == InputConstants.PRESS && this.voice == null && !busy && !this.draft.isBlank()) {
				String text = this.draft.strip();
				this.cancel();
				send.accept(text);
			}
			return true;
		}
		if (this.voice == null && this.pages > 1 && (key == InputConstants.KEY_PAGEUP || key == InputConstants.KEY_PAGEDOWN)) {
			this.page = Math.clamp(this.page + (key == InputConstants.KEY_PAGEUP ? -1 : 1), 0, this.pages - 1);
			return true;
		}
		return false;
	}
}
