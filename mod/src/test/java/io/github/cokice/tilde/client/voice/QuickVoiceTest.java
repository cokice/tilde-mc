package io.github.cokice.tilde.client.voice;

import static com.mojang.blaze3d.platform.InputConstants.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(5)
class QuickVoiceTest {
	private final QuickVoice quick = new QuickVoice();
	private final List<String> sent = new ArrayList<>();
	private final List<String> errors = new ArrayList<>();

	private void record(final String text) {
		this.quick.start(new VoiceInput((held, ready, waveform) -> new byte[]{1}, wav -> text));
	}

	private void releaseAndWait() throws InterruptedException {
		while (this.quick.voice() != null) {
			this.quick.tick(true, false, this.errors::add);
			Thread.sleep(1);
		}
	}

	@ParameterizedTest
	@ValueSource(ints = {KEY_RETURN, KEY_NUMPADENTER})
	void requiresFreshEnterAndSendsOnceWithoutTakingMovementKeys(int enter) throws Exception {
		assertFalse(this.quick.key(enter, PRESS, false, this.sent::add));
		this.record("帮我看看前面的村庄");
		this.quick.tick(true, true, this.errors::add);
		assertTrue(this.quick.voice().held());
		assertTrue(this.quick.key(enter, PRESS, false, this.sent::add));
		for (int key : List.of(KEY_W, KEY_A, KEY_S, KEY_D, KEY_SPACE, KEY_LSHIFT)) {
			assertFalse(this.quick.key(key, PRESS, false, this.sent::add));
			assertFalse(this.quick.key(key, RELEASE, false, this.sent::add));
		}
		this.releaseAndWait();
		assertEquals("帮我看看前面的村庄", this.quick.draft());
		assertFalse(this.quick.key(KEY_W, PRESS, false, this.sent::add));
		assertTrue(this.quick.key(enter, REPEAT, false, this.sent::add));
		assertFalse(this.quick.key(enter, RELEASE, false, this.sent::add));
		assertTrue(this.quick.key(enter, PRESS, true, this.sent::add));
		assertTrue(this.quick.key(enter, REPEAT, false, this.sent::add));
		assertTrue(this.sent.isEmpty());
		assertTrue(this.quick.key(enter, PRESS, false, this.sent::add));
		assertFalse(this.quick.active());
		assertFalse(this.quick.key(enter, PRESS, false, this.sent::add));
		assertEquals(List.of("帮我看看前面的村庄"), this.sent);
	}

	@Test
	void escapeCancelsWhileWaitingForRecognitionAndAfterReview() throws Exception {
		var uploading = new CountDownLatch(1);
		var voice = new VoiceInput((held, ready, waveform) -> new byte[]{1}, wav -> {
			uploading.countDown();
			Thread.sleep(3000);
			return "旧结果";
		});
		this.quick.start(voice);
		this.quick.tick(true, false, this.errors::add);
		assertTrue(uploading.await(2, TimeUnit.SECONDS));
		assertTrue(this.quick.key(KEY_RETURN, PRESS, false, this.sent::add));
		assertTrue(this.quick.key(KEY_ESCAPE, PRESS, false, this.sent::add));
		assertFalse(this.quick.active());
		this.record("新结果");
		this.releaseAndWait();
		assertEquals("新结果", this.quick.draft());
		assertTrue(this.quick.key(KEY_ESCAPE, PRESS, false, this.sent::add));
		assertFalse(this.quick.key(KEY_ESCAPE, PRESS, false, this.sent::add));
		assertFalse(this.quick.key(KEY_RETURN, PRESS, false, this.sent::add));
		assertTrue(this.sent.isEmpty());
	}

	@Test
	void losingGameFocusCancelsBeforeReleaseAndClearsPendingText() throws Exception {
		var stopped = new CountDownLatch(1);
		var voice = new VoiceInput((held, ready, waveform) -> {
			try {
				while (held.getAsBoolean()) {
					Thread.sleep(1);
				}
				return new byte[]{1};
			} finally {
				stopped.countDown();
			}
		}, wav -> "不能提交");
		this.quick.start(voice);
		this.quick.tick(false, false, this.errors::add);
		assertTrue(stopped.await(2, TimeUnit.SECONDS));
		assertFalse(this.quick.active());
		assertFalse(voice.held());
		this.record("待发送");
		this.releaseAndWait();
		this.quick.tick(false, false, this.errors::add);
		assertTrue(this.quick.draft().isEmpty());
	}

	@Test
	void appendsAndPagesWithoutLosingTheOriginalOnOverflow() throws Exception {
		String original = "走".repeat(VoiceInput.INPUT_LIMIT - 1);
		this.record(original);
		this.releaseAndWait();
		this.record("吧");
		this.releaseAndWait();
		this.record("多");
		this.releaseAndWait();
		assertEquals(1, this.errors.size());
		assertEquals(0, this.quick.page(3));
		assertTrue(this.quick.key(KEY_PAGEDOWN, PRESS, false, this.sent::add));
		assertEquals(1, this.quick.page(3));
		assertEquals(0, this.quick.page(1));
		assertFalse(this.quick.key(KEY_PAGEUP, PRESS, false, this.sent::add));
		assertTrue(this.quick.key(KEY_RETURN, PRESS, false, this.sent::add));
		assertEquals(List.of(original + "吧"), this.sent);
	}
}
