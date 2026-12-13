package io.github.cokice.tilde.client.voice;

/** 40 ms peak envelopes from the same signed 16-bit samples that are encoded for recognition. */
final class Waveform {
	private final int[] heights = new int[20];
	private int frames;
	private int peak;
	private boolean audible;

	void accept(final byte[] pcm, final int offset, final int size, final int sampleRate) {
		for (int i = offset; i < offset + size; i += 2) {
			int sample = (pcm[i + 1] << 8) | (pcm[i] & 255);
			this.peak = Math.max(this.peak, Math.abs(sample));
			if (this.peak >= 32) {
				this.audible = true;
			}
			if (++this.frames >= sampleRate / 25) {
				this.push(this.peak < 32 ? 0 : Math.min(5, (int) Math.ceil(6 * Math.sqrt(this.peak / 32768.0))));
				this.frames = 0;
				this.peak = 0;
			}
		}
	}

	private synchronized void push(final int value) {
		System.arraycopy(this.heights, 1, this.heights, 0, this.heights.length - 1);
		this.heights[this.heights.length - 1] = value;
	}

	synchronized int[] snapshot() {
		return this.heights.clone();
	}

	boolean audible() {
		return this.audible;
	}
}
