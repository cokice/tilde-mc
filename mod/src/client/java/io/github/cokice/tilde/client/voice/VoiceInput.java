package io.github.cokice.tilde.client.voice;

import io.github.cokice.tilde.BridgeConfig;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/** One push-to-talk gesture. Only its owner consumes the result, on the client thread. */
public final class VoiceInput {
	public static final int MAX_SECONDS = 60;
	public static final int INPUT_LIMIT = 1000;

	/** Only locally authored, user-facing messages are safe to show. */
	public static final class Failure extends Exception {
		Failure(final String message) {
			super(message);
		}
	}

	public record Result(String text, String error) {
	}

	@FunctionalInterface
	interface Recorder {
		byte[] record(BooleanSupplier held, Runnable ready, Waveform waveform) throws Failure, InterruptedException;
	}

	@FunctionalInterface
	interface Transcriber {
		String transcribe(byte[] wav) throws Failure, InterruptedException;
	}

	private final CountDownLatch release = new CountDownLatch(1);
	private final Waveform waveform = new Waveform();
	private final Thread worker;
	private volatile long started;
	private volatile boolean cancelled;
	private volatile @Nullable Result result;

	public static VoiceInput start(final BridgeConfig config) throws Failure {
		DeepSeekAsr api = new DeepSeekAsr(config);
		return new VoiceInput(Microphone::record, api::transcribe);
	}

	VoiceInput(final Recorder recorder, final Transcriber asr) {
		this.worker = Thread.ofPlatform().daemon().name("ai-voice-input").unstarted(() -> this.run(recorder, asr));
		this.worker.start();
	}

	private void run(final Recorder recorder, final Transcriber asr) {
		try {
			byte[] wav = recorder.record(this::held, () -> this.started = System.nanoTime(), this.waveform);
			// The mic closes at the duration limit, but uploading still requires an explicit release.
			this.release.await();
			if (!this.cancelled) {
				this.result = new Result(asr.transcribe(wav), "");
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Failure e) {
			this.result = new Result("", e.getMessage());
		} catch (RuntimeException | LinkageError e) {
			this.result = new Result("", this.held() ? "无法录音，请检查音频设备和 Java 环境" : "语音识别失败，请检查设备和服务设置");
		}
	}

	public boolean held() {
		return !this.cancelled && this.release.getCount() != 0;
	}

	public int[] waveform() {
		return this.waveform.snapshot();
	}

	/** Negative while opening the audio device. */
	public int seconds() {
		long since = this.started;
		return since == 0 ? -1 : Math.min(MAX_SECONDS, (int) ((System.nanoTime() - since) / 1_000_000_000L));
	}

	public void release() {
		this.release.countDown();
	}

	public void cancel() {
		this.cancelled = true;
		this.release.countDown();
		this.worker.interrupt();
	}

	public @Nullable Result result() {
		return this.cancelled ? null : this.result;
	}
}
