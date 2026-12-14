package io.github.cokice.tilde.client.panel;

import io.github.cokice.tilde.client.voice.QuickVoice;
import io.github.cokice.tilde.client.voice.VoiceInput;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Shared microphone status and the in-world preview, anchored above the hotbar. */
final class VoiceHud {
	private static final int BACKGROUND = 0xDD101016;
	private static final int WHITE = 0xFFEDEDED;
	private static final int GRAY = 0xFFB4B4C0;
	private static final int DARK = 0xFF8E8E9C;
	private static final int RED = 0xFFFF6B6B;
	private static final int GOLD = 0xFFFFC14D;
	private static final int AQUA = 0xFF66E0E0;
	private static final int PAD = 6;
	private static final int LINE = 11;

	private VoiceHud() {
	}

	static void draw(final GuiGraphicsExtractor graphics, final Font font, final QuickVoice quick, final boolean busy) {
		int bottom = graphics.guiHeight() - 53;
		int center = graphics.guiWidth() / 2;
		VoiceInput recording = quick.voice();
		if (recording != null) {
			int left = center - 88;
			graphics.fill(left, bottom - 19, left + 176, bottom, BACKGROUND);
			status(graphics, font, left + PAD, left + 176 - PAD, bottom - 14, recording);
			return;
		}

		String text = quick.draft();
		int width = Math.min(graphics.guiWidth() - 12, Math.clamp(font.width(text) + 2 * PAD, 176, 288));
		int left = center - width / 2;
		int right = left + width;
		List<FormattedCharSequence> lines = font.split(Component.literal(text), width - 2 * PAD);
		int perPage = Math.clamp((bottom - 36) / LINE, 1, 5);
		int pages = Math.max(1, Math.ceilDiv(lines.size(), perPage));
		int page = quick.page(pages);
		int first = page * perPage;
		int top = bottom - 26 - Math.min(lines.size(), perPage) * LINE;
		graphics.fill(left, top, right, bottom, BACKGROUND);
		for (int i = first; i < Math.min(lines.size(), first + perPage); i++) {
			graphics.text(font, lines.get(i), left + PAD, top + PAD + (i - first) * LINE, WHITE);
		}
		int y = bottom - 14;
		graphics.fill(left + PAD, y - 4, right - PAD, y - 3, 0xFF3C3C4A);
		String send = busy ? "等待上个请求" : "Enter 发送";
		String cancel = "Esc 取消";
		graphics.text(font, send, left + PAD, y, busy ? GOLD : AQUA);
		graphics.text(font, cancel, right - PAD - font.width(cancel), y, GRAY);
		String hint = pages > 1 ? "PgUp/PgDn " + (page + 1) + "/" + pages
			: PanelClient.OPEN_KEY.getTranslatedKeyMessage().getString() + " 编辑";
		if (font.width(hint) + 2 * Math.max(font.width(send), font.width(cancel)) + 2 * PAD + 10 <= width) {
			graphics.text(font, hint, center - font.width(hint) / 2, y, GRAY);
		}
	}

	static void status(final GuiGraphicsExtractor graphics, final Font font, final int left, final int right, final int y, final VoiceInput recording) {
		int seconds = recording.seconds();
		String status = !recording.held() ? "识别中…" : seconds < 0 ? "准备中…" : seconds >= VoiceInput.MAX_SECONDS
			? "请松开识别" : "录音 " + seconds + "s";
		graphics.text(font, status, left, y, recording.held() ? RED : GOLD);
		int end = right - font.width("Esc 取消");
		graphics.text(font, "Esc 取消", end, y, GRAY);
		if (recording.held() && seconds >= 0 && seconds < VoiceInput.MAX_SECONDS) {
			int[] bars = recording.waveform();
			int x0 = left + font.width(status) + 5;
			int count = Math.min(bars.length, (end - x0 - 4) / 3);
			for (int i = 0; i < count; i++) {
				int amplitude = bars[bars.length - count + i];
				int x = (x0 + end - 4 - count * 3) / 2 + i * 3;
				graphics.fill(x, y + 4 - amplitude, x + 2, y + 5 + amplitude, amplitude == 0 ? DARK : AQUA);
			}
		}
	}
}
