package io.github.cokice.tilde.client.voice;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.function.BooleanSupplier;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.TargetDataLine;

/** Bounded, in-memory PCM capture from the system default input. */
final class Microphone {
	private Microphone() {
	}

	private static TargetDataLine open() throws VoiceInput.Failure {
		for (int rate : new int[]{16000, 48000, 44100}) {
			AudioFormat format = new AudioFormat(rate, 16, 1, true, false);
			try {
				TargetDataLine line = AudioSystem.getTargetDataLine(format);
				line.open(format);
				return line;
			} catch (LineUnavailableException | IllegalArgumentException ignored) {
				// Some devices expose only their native sample rate.
			}
		}
		throw new VoiceInput.Failure("无法打开麦克风，请检查默认输入设备和麦克风权限");
	}

	static byte[] record(final BooleanSupplier held, final Runnable ready, final Waveform waveform) throws VoiceInput.Failure, InterruptedException {
		if (!held.getAsBoolean()) {
			throw tooShort();
		}
		try (TargetDataLine line = open()) {
			return capture(line, held, ready, waveform);
		} catch (SecurityException e) {
			throw new VoiceInput.Failure("请在系统隐私设置里允许游戏使用麦克风");
		}
	}

	static byte[] capture(final TargetDataLine line, final BooleanSupplier held, final Runnable ready, final Waveform waveform)
		throws VoiceInput.Failure, InterruptedException {
		if (!held.getAsBoolean()) {
			throw tooShort();
		}
		AudioFormat format = line.getFormat();
		int bytesPerSecond = (int) format.getSampleRate() * format.getFrameSize();
		// Even at 48 kHz, 60 seconds is only 5.76 MB (the ASR limit is 8 MiB).
		byte[] pcm = new byte[bytesPerSecond * VoiceInput.MAX_SECONDS];
		int length = 0;
		line.start();
		long deadline = System.nanoTime() + VoiceInput.MAX_SECONDS * 1_000_000_000L;
		ready.run();
		while (length < pcm.length && System.nanoTime() < deadline && held.getAsBoolean()) {
			// Never block on a full buffer. Release and cancellation must work even if a device stops.
			int available = Math.min(pcm.length - length, line.available());
			int count = available < 2 ? 0 : line.read(pcm, length, available & ~1);
			if (count <= 0) {
				Thread.sleep(10);
			} else {
				waveform.accept(pcm, length, count, (int) format.getSampleRate());
				length += count;
			}
		}
		line.stop();
		if (length < bytesPerSecond / 5) {
			throw tooShort();
		}
		if (waveform.audible()) {
			return wav(pcm, length, format);
		}
		throw new VoiceInput.Failure("未检测到声音，请检查麦克风是否静音");
	}

	private static VoiceInput.Failure tooShort() {
		return new VoiceInput.Failure("录音太短，请按住快捷键或麦克风，看到红色计时后再说话");
	}

	private static byte[] wav(final byte[] pcm, final int length, final AudioFormat format) throws VoiceInput.Failure {
		ByteArrayOutputStream out = new ByteArrayOutputStream(length + 44);
		try (AudioInputStream stream = new AudioInputStream(new ByteArrayInputStream(pcm, 0, length), format, length / 2)) {
			AudioSystem.write(stream, AudioFileFormat.Type.WAVE, out);
			return out.toByteArray();
		} catch (IOException e) {
			throw new VoiceInput.Failure("无法生成录音，请重试");
		}
	}
}
