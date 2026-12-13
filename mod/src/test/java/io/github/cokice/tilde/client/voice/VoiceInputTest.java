package io.github.cokice.tilde.client.voice;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.TargetDataLine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(5)
class VoiceInputTest {
	@Test
	void waveformUsesRealPeaksAcrossPartialBuffersAndFallsBackToSilence() {
		Waveform levels = new Waveform();
		byte[] pcm = new byte[1280];
		levels.accept(pcm, 0, pcm.length, 16000);
		assertFalse(levels.audible());
		assertEquals(0, levels.snapshot()[19]);
		pcm[1] = -128;
		levels.accept(pcm, 0, 2, 16000);
		assertTrue(levels.audible());
		assertEquals(0, levels.snapshot()[19]);
		levels.accept(pcm, 2, pcm.length - 2, 16000);
		int[] previous = levels.snapshot();
		assertEquals(5, previous[19]);
		pcm[1] = 0;
		levels.accept(pcm, 0, pcm.length, 16000);
		assertEquals(5, previous[19]);
		assertEquals(5, levels.snapshot()[18]);
		assertEquals(0, levels.snapshot()[19]);
	}

	/** Feed deterministic PCM blocks through the actual capture loop without using an audio device. */
	private byte[] capture(final byte[] data, final int rate) throws Exception {
		ByteBuffer pcm = ByteBuffer.wrap(data);
		AudioFormat format = new AudioFormat(rate, 16, 1, true, false);
		var line = (TargetDataLine) Proxy.newProxyInstance(getClass().getClassLoader(),
			new Class<?>[]{TargetDataLine.class}, (obj, method, args) -> switch (method.getName()) {
				case "start", "stop" -> null;
				case "getFormat" -> format;
				case "available" -> Math.min(2048, pcm.remaining());
				case "read" -> {
					int count = (int) args[2];
					pcm.get((byte[]) args[0], (int) args[1], count);
					yield count;
				}
				default -> throw new AssertionError(method.getName());
			});
		return Microphone.capture(line, pcm::hasRemaining, () -> {}, new Waveform());
	}

	@ParameterizedTest
	@ValueSource(ints = {16000, 44100, 48000})
	void wavPreservesSignedMonoSamples(final int rate) throws Exception {
		byte[] pcm = new byte[rate * 2];
		pcm[1] = -128;
		byte[] wav = this.capture(pcm, rate);
		try (var in = AudioSystem.getAudioInputStream(new ByteArrayInputStream(wav))) {
			assertEquals(rate, in.getFrameLength());
			assertEquals(rate, in.getFormat().getSampleRate());
			assertEquals(1, in.getFormat().getChannels());
			assertEquals(16, in.getFormat().getSampleSizeInBits());
			assertFalse(in.getFormat().isBigEndian());
			assertEquals(AudioFormat.Encoding.PCM_SIGNED, in.getFormat().getEncoding());
			assertArrayEquals(pcm, in.readAllBytes());
		}
	}

	@Test
	void captureCapsEvenWhenStillHeld() throws Exception {
		int rate = 48000;
		byte[] pcm = new byte[rate * 2 * (VoiceInput.MAX_SECONDS + 1)];
		pcm[1] = 100;
		byte[] wav = this.capture(pcm, rate);
		assertTrue(wav.length < 8 * 1024 * 1024);
		try (var in = AudioSystem.getAudioInputStream(new ByteArrayInputStream(wav))) {
			assertEquals(rate * VoiceInput.MAX_SECONDS, in.getFrameLength());
		}
	}

	@Test
	void suppressesShortAndSilentClips() {
		byte[] shortClip = new byte[3200];
		shortClip[1] = 100;
		assertTrue(assertThrows(VoiceInput.Failure.class, () -> this.capture(shortClip, 16000)).getMessage().contains("太短"));
		assertTrue(assertThrows(VoiceInput.Failure.class, () -> this.capture(new byte[32000], 16000)).getMessage().contains("静音"));
	}

	@Test
	void waitsForExplicitReleaseEvenWhenRecordingHasFinished() throws Exception {
		var recorded = new CountDownLatch(1);
		var uploads = new AtomicInteger();
		var voice = new VoiceInput((held, ready, waveform) -> {
			ready.run();
			recorded.countDown();
			return new byte[]{42};
		}, wav -> {
			uploads.incrementAndGet();
			return "种三棵树" + wav[0];
		});
		assertTrue(recorded.await(2, TimeUnit.SECONDS));
		assertTrue(voice.held());
		assertTrue(voice.seconds() >= 0);
		assertEquals(0, uploads.get());
		assertNull(voice.result());
		voice.release();
		voice.release();
		while (voice.result() == null) {
			Thread.sleep(5);
		}
		assertFalse(voice.held());
		assertEquals(new VoiceInput.Result("种三棵树42", ""), voice.result());
		assertEquals(1, uploads.get());
	}

	@Test
	void cancellingStopsCaptureWithoutUpload() throws Exception {
		var recording = new CountDownLatch(1);
		var stopped = new CountDownLatch(1);
		var uploads = new AtomicInteger();
		var voice = new VoiceInput((held, ready, waveform) -> {
			try {
				recording.countDown();
				while (held.getAsBoolean()) {
					Thread.sleep(10);
				}
				return new byte[]{1};
			} finally {
				stopped.countDown();
			}
		}, wav -> String.valueOf(uploads.incrementAndGet()));
		assertTrue(recording.await(2, TimeUnit.SECONDS));
		voice.cancel();
		voice.release();
		assertTrue(stopped.await(2, TimeUnit.SECONDS));
		assertFalse(voice.held());
		assertNull(voice.result());
		assertEquals(0, uploads.get());
	}

	@Test
	void cancelledRequestCannotPublishLateText() throws Exception {
		var uploading = new CountDownLatch(1);
		var finished = new CountDownLatch(1);
		var voice = new VoiceInput((held, ready, waveform) -> new byte[]{1}, wav -> {
			uploading.countDown();
			try {
				Thread.sleep(3000);
			} catch (InterruptedException ignored) {
				// Simulate an already completed HTTP reply racing with the user's cancellation.
			}
			finished.countDown();
			return "旧结果";
		});
		voice.release();
		assertTrue(uploading.await(2, TimeUnit.SECONDS));
		voice.cancel();
		assertTrue(finished.await(2, TimeUnit.SECONDS));
		assertNull(voice.result());
	}

	@Test
	void unavailableMicReportsFailureWithoutAnUpload() throws Exception {
		var voice = new VoiceInput((held, ready, waveform) -> {
			throw new VoiceInput.Failure("设备忙");
		}, wav -> "unexpected");
		while (voice.result() == null) {
			Thread.sleep(5);
		}
		assertEquals(new VoiceInput.Result("", "设备忙"), voice.result());
	}
}
