package io.github.cokice.tilde.client.panel;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.cursor.CursorTypes;
import io.github.cokice.tilde.BridgePaths;
import io.github.cokice.tilde.Tilde;
import io.github.cokice.tilde.agent.ChatOutput;
import io.github.cokice.tilde.agent.Usage;
import io.github.cokice.tilde.agent.UsageText;
import io.github.cokice.tilde.client.mixin.MultiLineEditBoxAccessor;
import io.github.cokice.tilde.client.voice.VoiceInput;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.MultilineTextField;
import net.minecraft.client.gui.components.Whence;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import org.jspecify.annotations.Nullable;

/**
 * The AI panel: a translucent box in the bottom right corner, the world stays visible and keeps running. It is only as
 * tall as its content, keeps clear of the hotbar, and the player can drag its left edge to change the width.
 * Transcript on top, input at the bottom, confirmation cards inline. Built from text lines so it wraps Chinese and
 * scrolls like chat.
 */
public final class AiPanelScreen extends Screen {
	private static final int BACKGROUND = 0xA8101016;
	private static final int BORDER = 0xFF3C3C4A;
	private static final int EDGE = 0x803C3C4A;
	private static final int EDGE_ACTIVE = 0xFFFFC14D;
	private static final int CARD = 0xD02A2412;
	private static final int GOLD = 0xFFFFC14D;
	private static final int WHITE = 0xFFEDEDED;
	private static final int GRAY = 0xFFB4B4C0;
	private static final int DARK = 0xFF8E8E9C;
	private static final int USER = 0xFFA8C8FF;
	private static final int GREEN = 0xFF6EE07A;
	private static final int DARK_GREEN = 0xFF3FA34D;
	private static final int RED = 0xFFFF6B6B;
	private static final int YELLOW = 0xFFFFE066;
	private static final int AQUA = 0xFF66E0E0;
	private static final int PAD = 6;
	private static final int LINE = 10;
	private static final int MARGIN = 4;
	private static final int MIN_WIDTH = 150;
	private static final int INPUT_LIMIT = 1000;
	private static final int BUTTON_WIDTH = 18;
	private static final int BUTTON_GAP = 3;
	private static final int INPUT_HEIGHT = 17;
	private static final int MAX_INPUT_LINES = 4;
	private static final int HEADER_HEIGHT = 21;
	private static final int SETTINGS_ROW = 16;
	private static final int SETTINGS_HEIGHT = HEADER_HEIGHT + 4 * SETTINGS_ROW + 6;
	/** Hotbar with offhand slot reaches 120 px right of the centre; hunger, air and mount hearts reach 50 px up. */
	private static final int HUD_HALF_WIDTH = 122;
	private static final int HUD_HEIGHT = 52;

	private record Segment(String text, int color, @Nullable Runnable action, @Nullable String tooltip) {
	}

	/** One rendered row: text, buttons, spacing or the animated model status. */
	private record Line(int indent, @Nullable FormattedCharSequence text, int color, List<Segment> segments, int height, boolean card, long thinkingSince) {
		Line(final int indent, final @Nullable FormattedCharSequence text, final int color, final List<Segment> segments, final int height, final boolean card) {
			this(indent, text, color, segments, height, card, 0);
		}
	}

	private record Hit(int x0, int y0, int x1, int y1, String label, Runnable action, @Nullable Component tooltip) {
		boolean contains(final double x, final double y) {
			return x >= this.x0 && x < this.x1 && y >= this.y0 && y < this.y1;
		}
	}

	private static @Nullable AiPanelScreen open;

	private final List<Hit> hits = new ArrayList<>();
	private MultiLineEditBox input;
	private boolean keyVoice;
	private boolean quickVoice;
	private long panelKeySince;
	private @Nullable CharacterEvent pendingCharacter;
	private int lastTotal;
	private int lastViewport;
	private boolean settingsOpen;
	private @Nullable VoiceInput voice;
	private String voiceError = "";
	private long voiceErrorUntil;
	private boolean suppressEnter;
	private int left;
	private int right;
	private int top;
	private int bottom;
	private int panelWidth;
	private boolean dragging;
	private boolean sliderDragging;
	private int scroll;
	private int historyIndex = -1;
	private long suppressCharUntil;
	private @Nullable String answered;

	AiPanelScreen() {
		super(Component.literal("Tilde"));
	}

	static @Nullable AiPanelScreen current() {
		return open;
	}

	MultiLineEditBox input() {
		return this.input;
	}

	MultilineTextField field() {
		return ((MultiLineEditBoxAccessor) this.input).tilde$textField();
	}

	@Override
	protected void init() {
		this.placeColumn();
		this.createInput();
		open = this;
		var hello = new com.google.gson.JsonObject();
		hello.addProperty("action", "hello");
		hello.addProperty("history", PanelClient.MODEL.entries.isEmpty());
		PanelClient.sendAction(hello);
	}

	/** The native multiline editor fixes its wrap width at construction. Reflow on resize only. */
	private void createInput() {
		String text = this.input == null ? "" : this.input.getValue();
		int cursor = this.input == null ? 0 : this.field().cursor();
		if (this.input != null) {
			this.removeWidget(this.input);
		}
		this.input = MultiLineEditBox.builder().setX(this.left + PAD).setShowDecorations(false).setShowBackground(false)
			.setPlaceholder(Component.literal("回车发送")).build(this.font, this.inputWidth(), INPUT_HEIGHT, Component.literal("AI"));
		this.input.setCharacterLimit(INPUT_LIMIT);
		this.input.setValueListener(value -> this.sizeInput());
		this.input.setValue(text);
		this.field().seekCursor(Whence.ABSOLUTE, cursor);
		this.addRenderableWidget(this.input);
		this.input.visible = !this.settingsOpen;
		if (!this.settingsOpen) {
			this.setFocused(this.input);
		}
	}

	private void sizeInput() {
		int height = Mth.clamp(this.input.getInnerHeight() + 8, INPUT_HEIGHT, MAX_INPUT_LINES * 9 + 8);
		this.input.setHeight(height);
		this.input.setY(this.bottom - PAD - height);
		this.input.refreshScrollAmount();
	}

	/** Horizontal extent from the saved width, and the bottom edge: above the hotbar when the panel is wide enough to reach it. */
	private void placeColumn() {
		int maxWidth = Math.max(MIN_WIDTH, (int) (this.width * PanelPrefs.MAX_WIDTH));
		this.panelWidth = Mth.clamp((int) Math.round(this.width * PanelPrefs.width), Math.min(MIN_WIDTH, this.width - MARGIN * 2), maxWidth);
		this.right = this.width - MARGIN;
		this.left = this.right - this.panelWidth;
		this.bottom = this.left < this.width / 2 + HUD_HALF_WIDTH ? this.height - HUD_HEIGHT : this.height - MARGIN;
	}

	private int inputWidth() {
		return this.panelWidth - PAD * 2 - 2 * (BUTTON_WIDTH + BUTTON_GAP) - 6;
	}

	private boolean onEdge(final double x, final double y) {
		return x >= this.left - 3 && x <= this.left + 2 && y >= this.top && y < this.bottom;
	}

	int panelLeft() {
		return this.left;
	}

	int panelTop() {
		return this.top;
	}

	@Override
	public void removed() {
		this.cancelVoice();
		if (open == this) {
			open = null;
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	/** No blur and no dimming: the world stays visible next to the panel. */
	@Override
	public void extractBackground(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float a) {
	}

	@Override
	public void tick() {
		if (!this.minecraft.isWindowActive()) {
			this.cancelVoice();
			this.suppressEnter = false;
		} else if (this.panelKeySince != 0 && !this.keyVoice && System.nanoTime() - this.panelKeySince >= PanelKey.HOLD_NANOS) {
			this.startKeyVoice(false);
		} else if (this.voice != null) {
			VoiceInput.Result result = this.voice.result();
			if (result != null) {
				this.voice = null;
				this.quickVoice = false;
				if (!result.error().isEmpty()) {
					this.voiceError(result.error());
				} else if (this.input.getValue().length() + result.text().length() > INPUT_LIMIT) {
					this.voiceError("加上录音会超过 " + INPUT_LIMIT + " 字，请分段说。原文已保留");
				} else {
					// Use the current cursor and keep any text selected while ASR was running.
					MultilineTextField field = this.field();
					field.setSelecting(false);
					field.seekCursor(Whence.ABSOLUTE, field.cursor());
					field.insertText(result.text());
					this.setFocused(this.input);
					this.historyIndex = -1;
				}
			}
		}
		PanelModel.Confirm confirm = PanelClient.MODEL.confirm;
		if (confirm != null && System.currentTimeMillis() > confirm.expiresAt()) {
			PanelClient.MODEL.confirm = null;
		}
	}

	private void cancelVoice() {
		this.quickVoice = false;
		this.keyVoice = false;
		this.panelKeySince = 0;
		this.pendingCharacter = null;
		if (this.voice != null) {
			this.voice.cancel();
			this.voice = null;
		}
	}

	private void beginVoice() {
		this.voiceErrorUntil = 0;
		try {
			this.voice = VoiceInput.start(Tilde.get().config());
		} catch (VoiceInput.Failure e) {
			this.voiceError(e.getMessage());
		}
	}

	void startKeyVoice(final boolean quick) {
		this.panelKeySince = 0;
		this.pendingCharacter = null;
		this.keyVoice = true;
		if (this.voice == null && !this.settingsOpen && this.minecraft.isWindowActive()) {
			this.beginVoice();
			this.quickVoice = quick && this.voice != null;
		}
	}

	private void releaseVoice() {
		this.quickVoice = false;
		this.keyVoice = false;
		if (this.voice != null && this.voice.held()) {
			if (this.minecraft.isWindowActive()) {
				this.voice.release();
			} else {
				this.cancelVoice();
			}
		}
	}

	private void voiceError(final String message) {
		this.voiceError = message;
		this.voiceErrorUntil = System.currentTimeMillis() + 8000;
		this.scroll = 0;
	}

	private int micX() {
		return this.right - PAD - 2 * BUTTON_WIDTH - BUTTON_GAP;
	}

	private int sendX() {
		return this.micX() + BUTTON_WIDTH + BUTTON_GAP;
	}

	private boolean onButton(final int left, final double x, final double y) {
		return !this.settingsOpen && x >= left && x < left + BUTTON_WIDTH
			&& y >= this.bottom - PAD - INPUT_HEIGHT && y < this.bottom - PAD;
	}

	private boolean canSend() {
		return !this.settingsOpen && this.voice == null && !PanelClient.MODEL.busy() && !this.input.getValue().isBlank();
	}

	// ---------------------------------------------------------------- rendering

	@Override
	public void extractRenderState(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float a) {
		this.hits.clear();
		this.placeColumn();
		if (this.input.getWidth() != this.inputWidth()) {
			this.createInput();
		}
		if (this.quickVoice && this.voice != null) {
			int x = this.width / 2 - 88;
			int y = this.height - HUD_HEIGHT - 20;
			graphics.fill(x, y, x + 176, y + 19, BACKGROUND);
			this.voiceStatus(graphics, x + PAD, x + 176 - PAD, y + 5, this.voice);
			return;
		}
		List<Line> lines = this.settingsOpen ? List.of() : this.layout(this.panelWidth - PAD * 2);
		int total = lines.stream().mapToInt(Line::height).sum();
		// As tall as the content, growing upwards like chat, up to the top of the screen.
		int height = this.settingsOpen ? SETTINGS_HEIGHT : HEADER_HEIGHT + total + this.footerHeight();
		this.top = Math.max(MARGIN, this.bottom - height);
		graphics.fill(this.left, this.top, this.right, this.bottom, BACKGROUND);
		boolean edge = this.dragging || this.onEdge(mouseX, mouseY);
		graphics.fill(this.left, this.top, this.left + 1, this.bottom, edge ? EDGE_ACTIVE : EDGE);
		if (edge) {
			graphics.requestCursor(CursorTypes.RESIZE_EW);
		}
		graphics.fill(this.left + PAD, this.top + HEADER_HEIGHT - 4, this.right - PAD, this.top + HEADER_HEIGHT - 3, BORDER);
		if (this.settingsOpen) {
			this.settingsPage(graphics, mouseX, mouseY);
		} else {
			this.header(graphics, mouseX, mouseY);
			this.transcript(graphics, lines, total, mouseX, mouseY);
			int divider = this.input.getY() - 5;
			graphics.fill(this.left + PAD, divider, this.right - PAD, divider + 1, BORDER);
			this.renderInput(graphics, mouseX, mouseY, a);
			this.inputButtons(graphics, mouseX, mouseY);
		}
		if (edge && !this.dragging) {
			graphics.setTooltipForNextFrame(Component.literal("拖动调整宽度"), mouseX, mouseY);
		}
		for (Hit hit : this.hits) {
			if (hit.tooltip() != null && hit.contains(mouseX, mouseY)) {
				graphics.setTooltipForNextFrame(hit.tooltip(), mouseX, mouseY);
			}
		}
	}

	private void renderInput(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float a) {
		int x = this.input.getX();
		int y = this.input.getY();
		int end = this.input.getRight();
		int bottom = this.input.getBottom();
		graphics.fill(x, y, end, bottom, this.input.isFocused() ? USER : BORDER);
		graphics.fill(x + 1, y + 1, end - 1, bottom - 1, 0xFF11151C);
		// The native widget clips at its border, leaving fragments of adjacent rows in its padding.
		if (this.input.maxScrollAmount() > 0) {
			graphics.enableScissor(x, y + 4, end + 6, bottom - 4);
			super.extractRenderState(graphics, mouseX, mouseY, a);
			graphics.disableScissor();
		} else {
			super.extractRenderState(graphics, mouseX, mouseY, a);
		}
	}

	/** Both icons are drawn at GUI pixel scale so they work with any language or font pack. */
	private void inputButtons(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY) {
		int y = this.bottom - PAD - INPUT_HEIGHT;
		int mic = this.micX();
		boolean overMic = this.onButton(mic, mouseX, mouseY);
		boolean held = this.voice != null && this.voice.held();
		int color = this.voice == null ? AQUA : held ? RED : GOLD;
		this.iconFrame(graphics, mic, y, color, overMic);
		int x = mic + (BUTTON_WIDTH - 7) / 2;
		y++;
		graphics.fill(x + 2, y + 2, x + 5, y + 7, color);
		graphics.fill(x, y + 5, x + 1, y + 8, color);
		graphics.fill(x + 6, y + 5, x + 7, y + 8, color);
		graphics.fill(x + 1, y + 8, x + 6, y + 9, color);
		graphics.fill(x + 3, y + 9, x + 4, y + 11, color);
		graphics.fill(x + 1, y + 11, x + 6, y + 12, color);

		int send = this.sendX();
		boolean enabled = this.canSend();
		boolean overSend = enabled && this.onButton(send, mouseX, mouseY);
		int arrow = enabled ? GREEN : DARK;
		this.iconFrame(graphics, send, y - 1, arrow, overSend);
		graphics.fill(send + 12, y + 3, send + 14, y + 9, arrow);
		graphics.fill(send + 4, y + 7, send + 13, y + 9, arrow);
		for (int i = 1; i <= 3; i++) {
			graphics.fill(send + 4 + i, y + 7 - i, send + 6 + i, y + 8 - i, arrow);
			graphics.fill(send + 4 + i, y + 8 + i, send + 6 + i, y + 9 + i, arrow);
		}
		if (overMic || overSend) {
			graphics.requestCursor(CursorTypes.POINTING_HAND);
		}
		if (overSend) {
			graphics.setTooltipForNextFrame(Component.literal("发送（Enter）"), mouseX, mouseY);
		}
		if (this.voice != null) {
			this.voiceStatus(graphics, this.left + PAD, this.right - PAD, this.input.getY() - 16, this.voice);
		}
	}

	private void voiceStatus(final GuiGraphicsExtractor graphics, final int left, final int right, final int y, final VoiceInput recording) {
		int seconds = recording.seconds();
		String status = !recording.held() ? "识别中…" : seconds < 0 ? "准备中…" : seconds >= VoiceInput.MAX_SECONDS
			? "请松开识别" : "录音 " + seconds + "s";
		graphics.text(this.font, status, left, y, recording.held() ? RED : GOLD);
		int end = right - this.font.width("Esc 取消");
		graphics.text(this.font, "Esc 取消", end, y, GRAY);
		if (recording.held() && seconds >= 0 && seconds < VoiceInput.MAX_SECONDS) {
			int[] bars = recording.waveform();
			int x0 = left + this.font.width(status) + 5;
			int count = Math.min(bars.length, (end - x0 - 4) / 3);
			for (int i = 0; i < count; i++) {
				int amplitude = bars[bars.length - count + i];
				int x = (x0 + end - 4 - count * 3) / 2 + i * 3;
				graphics.fill(x, y + 4 - amplitude, x + 2, y + 5 + amplitude, amplitude == 0 ? DARK : AQUA);
			}
		}
	}

	private void iconFrame(final GuiGraphicsExtractor graphics, final int x, final int y, final int color, final boolean hover) {
		graphics.fill(x, y, x + BUTTON_WIDTH, y + INPUT_HEIGHT, hover ? color : BORDER);
		graphics.fill(x + 1, y + 1, x + BUTTON_WIDTH - 1, y + INPUT_HEIGHT - 1, hover ? 0xFF26303B : 0xFF171A23);
	}

	private int footerHeight() {
		return this.bottom - this.input.getY() + 8 + (this.voice == null ? 0 : LINE + 2);
	}

	private static final List<String> MODES = List.of("manual", "auto", "bypass");

	private static int modeColor(final String mode) {
		return switch (mode) {
			case "manual" -> GREEN;
			case "bypass" -> RED;
			default -> GOLD;
		};
	}

	private static String modeLabel(final String mode) {
		return Character.toUpperCase(mode.charAt(0)) + mode.substring(1);
	}

	private void header(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY) {
		PanelModel model = PanelClient.MODEL;
		int row = this.top + 5;
		int room = this.panelWidth - PAD * 2;
		List<Segment> actions = new ArrayList<>();
		if (model.busy()) {
			actions.add(new Segment("[停止]", RED, () -> PanelClient.action("stop"), "停止这次请求"));
		}
		actions.add(new Segment("[清空]", GRAY, this::reset, "清空对话，让 AI 忘掉之前说过的话（长期记忆不受影响）"));
		int actionsWidth = this.segmentsWidth(actions);
		List<Segment> summary = List.of(
			new Segment(modeLabel(model.mode), modeColor(model.mode), null, null),
			new Segment("[设置]", AQUA, this::toggleSettings, null));
		int x = this.left + PAD;
		if (this.font.width("Tilde") + 8 + this.segmentsWidth(summary) + 8 + actionsWidth <= room) {
			graphics.text(this.font, "Tilde", x, row, USER);
			x += this.font.width("Tilde") + 8;
		}
		this.segments(graphics, summary, x, row, mouseX, mouseY);
		this.segments(graphics, actions, this.right - PAD - actionsWidth, row, mouseX, mouseY);
	}

	private void settingsPage(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY) {
		PanelModel model = PanelClient.MODEL;
		graphics.text(this.font, "设置", this.left + PAD, this.top + 5, GOLD);
		boolean pending = model.confirm != null;
		List<Segment> back = List.of(new Segment(pending ? "[返回确认]" : "[返回]", pending ? YELLOW : AQUA, this::toggleSettings, "Esc 返回对话"));
		this.segments(graphics, back, this.right - PAD - this.segmentsWidth(back), this.top + 5, mouseX, mouseY);
		int y = this.top + HEADER_HEIGHT + 2;
		this.modeBar(graphics, model, y, mouseX, mouseY);
		this.effortSlider(graphics, model, y + SETTINGS_ROW, mouseX, mouseY);
		y += 2 * SETTINGS_ROW;
		graphics.fill(this.left + PAD, y - 2, this.right - PAD, y - 1, BORDER);
		y += 4;
		this.usageRow(graphics, model, y);
		y += SETTINGS_ROW;
		graphics.text(this.font, "账户余额", this.left + PAD, y, GRAY);
		graphics.text(this.font, model.balance == null ? (model.keySet ? "查询中…" : "未设置密钥") : model.balance,
			this.left + PAD + this.labelWidth(), y, model.balance == null ? DARK : WHITE);
	}

	/** Left column of the settings rows, wide enough for the longest label. */
	private int labelWidth() {
		return this.font.width("深度思考") + 8;
	}

	/** "确认方式 │ Manual │ Auto │ Bypass │": three boxes, the current one filled in its color. */
	private void modeBar(final GuiGraphicsExtractor graphics, final PanelModel model, final int y, final int mouseX, final int mouseY) {
		graphics.text(this.font, "确认方式", this.left + PAD, y, GRAY);
		int x0 = this.left + PAD + this.labelWidth();
		int x1 = this.right - PAD;
		int fullWidth = Math.max(this.font.width("Manual"), this.font.width("Bypass"));
		boolean compact = fullWidth + 3 > (x1 - x0) / MODES.size();
		for (int i = 0; i < MODES.size(); i++) {
			String mode = MODES.get(i);
			int left = x0 + (x1 - x0) * i / MODES.size();
			int right = x0 + (x1 - x0) * (i + 1) / MODES.size() - 1;
			boolean current = mode.equals(model.mode);
			int color = modeColor(mode);
			boolean hover = mouseX >= left && mouseX < right && mouseY >= y - 2 && mouseY < y + 10;
			graphics.fill(left, y - 2, right, y + 10, current ? (color & 0x00FFFFFF) | 0x50000000 : hover ? 0x30FFFFFF : 0x18FFFFFF);
			if (current) {
				graphics.fill(left, y + 9, right, y + 10, color);
			}
			String label = compact ? switch (mode) {
				case "manual" -> "手动";
				case "bypass" -> "跳过";
				default -> "自动";
			} : modeLabel(mode);
			int textWidth = this.font.width(label);
			graphics.text(this.font, label, (left + right - textWidth) / 2, y, current ? color : hover ? WHITE : GRAY);
			this.hits.add(new Hit(left, y - 2, right, y + 10, "确认方式 " + modeLabel(mode), current ? () -> { } : () -> this.setMode(mode),
				Component.literal(modeTooltip(mode))));
		}
	}

	/** Today's tokens as an inline bar (cached input, uncached input, output). */
	private void usageRow(final GuiGraphicsExtractor graphics, final PanelModel model, final int y) {
		graphics.text(this.font, "今日用量", this.left + PAD, y, GRAY);
		Usage today = model.today;
		String amount = today.total() == 0 ? "还没用" : Usage.tokens(today.total());
		int amountWidth = this.font.width(amount);
		int x0 = this.left + PAD + this.labelWidth();
		int x1 = this.right - PAD - amountWidth - 6;
		int mid = y + 4;
		long total = Math.max(1, today.total());
		int width = Math.max(0, x1 - x0);
		int hit = (int) (width * today.cacheHit / total);
		int output = today.output > 0 ? Math.max(1, (int) (width * today.output / total)) : 0;
		if (today.total() == 0) {
			graphics.fill(x0, mid - 2, x1, mid + 2, BORDER);
		} else {
			graphics.fill(x0, mid - 2, x0 + hit, mid + 2, 0xFF000000 | UsageText.HIT);
			graphics.fill(x0 + hit, mid - 2, x1 - output, mid + 2, 0xFF000000 | UsageText.MISS);
			graphics.fill(x1 - output, mid - 2, x1, mid + 2, 0xFF000000 | UsageText.OUTPUT);
		}
		graphics.text(this.font, amount, this.right - PAD - amountWidth, y, today.total() == 0 ? DARK : WHITE);
	}

	boolean settingsOpen() {
		return this.settingsOpen;
	}

	private void toggleSettings() {
		this.cancelVoice();
		this.settingsOpen = !this.settingsOpen;
		this.sliderDragging = false;
		this.hits.clear();
		this.input.visible = !this.settingsOpen;
		this.setFocused(this.settingsOpen ? null : this.input);
	}

	/** Track of the deep-thinking slider: x range, and the y of its row. Set while rendering, used by the mouse handlers. */
	private int sliderX0;
	private int sliderX1;
	private int sliderY;

	/** "深度思考 ──●── 高": four notches (关 低 高 最高); click or drag to choose. */
	private void effortSlider(final GuiGraphicsExtractor graphics, final PanelModel model, final int y, final int mouseX, final int mouseY) {
		String title = "深度思考";
		graphics.text(this.font, title, this.left + PAD, y, GRAY);
		int valueWidth = this.font.width("最高");
		int x0 = this.left + PAD + this.labelWidth();
		int x1 = this.right - PAD - valueWidth - 8;
		this.sliderX0 = x0;
		this.sliderX1 = x1;
		this.sliderY = y;
		int current = Math.max(0, EFFORTS.indexOf(model.effort));
		int knob = notchX(current);
		int mid = y + 4;
		boolean hover = this.onSlider(mouseX, mouseY) || this.sliderDragging;
		graphics.fill(x0, mid - 1, x1, mid + 1, BORDER);
		graphics.fill(x0, mid - 1, knob, mid + 1, current == 0 ? BORDER : AQUA);
		for (int i = 0; i < EFFORTS.size(); i++) {
			int x = notchX(i);
			graphics.fill(x, mid - 2, x + 1, mid + 2, i <= current && current > 0 ? AQUA : DARK);
		}
		graphics.fill(knob - 2, mid - 4, knob + 3, mid + 4, hover ? 0xFFFFFFFF : current == 0 ? GRAY : AQUA);
		graphics.text(this.font, EFFORT_NAMES.get(current), this.right - PAD - valueWidth, y, current == 0 ? GRAY : AQUA);
		// One invisible hit zone per notch: clicks, tooltips, and the test hook's click-by-label.
		for (int i = 0; i < EFFORTS.size(); i++) {
			int left = i == 0 ? x0 - 4 : (notchX(i - 1) + notchX(i)) / 2;
			int right = i == EFFORTS.size() - 1 ? x1 + 4 : (notchX(i) + notchX(i + 1)) / 2;
			String effort = EFFORTS.get(i);
			this.hits.add(new Hit(left, y - 2, right, y + 10, "深度思考 " + EFFORT_NAMES.get(i), () -> this.setEffort(effort),
				Component.literal("深度思考：" + EFFORT_NAMES.get(i) + "，" + EFFORT_TIPS.get(i))));
		}
	}

	private static final List<String> EFFORTS = List.of("none", "low", "high", "max");
	private static final List<String> EFFORT_NAMES = List.of("关", "低", "高", "最高");
	private static final List<String> EFFORT_TIPS = List.of("不思考，最快最省", "动手前简单想一下", "认真想清楚再动手", "想得最久最仔细，最慢最贵");

	/** [x0, x1, y] of the slider track, for the test hook. */
	int[] sliderBounds() {
		return new int[] {this.sliderX0, this.sliderX1, this.sliderY};
	}

	private int notchX(final int index) {
		return this.sliderX0 + (this.sliderX1 - this.sliderX0) * index / (EFFORTS.size() - 1);
	}

	private boolean onSlider(final double x, final double y) {
		return this.settingsOpen && this.sliderX1 > this.sliderX0 && x >= this.sliderX0 - 4 && x <= this.sliderX1 + 4
			&& y >= this.sliderY - 2 && y < this.sliderY + 10;
	}

	/** The notch nearest to x. */
	private int notchAt(final double x) {
		int best = 0;
		for (int i = 1; i < EFFORTS.size(); i++) {
			if (Math.abs(x - this.notchX(i)) < Math.abs(x - this.notchX(best))) {
				best = i;
			}
		}
		return best;
	}

	private void setEffort(final String effort) {
		if (effort.equals(PanelClient.MODEL.effort)) {
			return;
		}
		PanelClient.MODEL.effort = effort; // move the knob now; the server's state event confirms it
		com.google.gson.JsonObject action = new com.google.gson.JsonObject();
		action.addProperty("action", "set_effort");
		action.addProperty("effort", effort);
		PanelClient.sendAction(action);
	}

	private static String modeTooltip(final String mode) {
		return switch (mode) {
			case "manual" -> "Manual：每条会改变世界的命令都先问你";
			case "bypass" -> "Bypass：从不询问。仅大范围编辑前备份，只有部分改动可撤销。";
			default -> "Auto：只有危险命令先问你";
		};
	}

	private void transcript(final GuiGraphicsExtractor graphics, final List<Line> lines, final int total, final int mouseX, final int mouseY) {
		int top = this.top + HEADER_HEIGHT;
		int bottom = this.bottom - this.footerHeight();
		int viewHeight = bottom - top;
		int maxScroll = Math.max(0, total - viewHeight);
		if (this.scroll > 0 && this.lastViewport > 0) {
			// Keep the visible history anchored when a reply grows below it.
			this.scroll += total - this.lastTotal - (viewHeight - this.lastViewport);
		}
		this.lastTotal = total;
		this.lastViewport = viewHeight;
		this.scroll = Mth.clamp(this.scroll, 0, maxScroll);
		int y = total <= viewHeight ? top : bottom - total + this.scroll;
		if (this.scroll > 0) {
			bottom -= LINE + 2;
			viewHeight -= LINE + 2;
		}

		graphics.enableScissor(this.left, top, this.right, bottom);
		// Card backgrounds first, so the text is drawn on top of them.
		int cardTop = -1;
		int cursor = y;
		for (Line line : lines) {
			if (line.card() && cardTop < 0) {
				cardTop = cursor;
			}
			if (!line.card() && cardTop >= 0) {
				graphics.fill(this.left + PAD - 2, cardTop - 2, this.right - PAD + 2, cursor + 1, CARD);
				cardTop = -1;
			}
			cursor += line.height();
		}
		if (cardTop >= 0) {
			graphics.fill(this.left + PAD - 2, cardTop - 2, this.right - PAD + 2, cursor + 1, CARD);
		}
		for (Line line : lines) {
			if (line.height() > 0 && y + line.height() > top && y < bottom) {
				int x = this.left + PAD + line.indent();
				if (line.thinkingSince() != 0) {
					ThinkingIndicator.draw(graphics, x, y + 2, line.thinkingSince());
					x += ThinkingIndicator.WIDTH + 6;
				}
				if (line.text() != null) {
					graphics.text(this.font, line.text(), x, y, line.color());
				} else {
					boolean visible = y >= top && y + LINE <= bottom;
					this.segments(graphics, visible ? line.segments() : withoutActions(line.segments()), x, y, mouseX, mouseY);
				}
			}
			y += line.height();
		}
		graphics.disableScissor();
		if (this.scroll > 0) {
			List<Segment> latest = List.of(new Segment("[回到最新]", AQUA, () -> this.scroll = 0, null));
			this.segments(graphics, latest, this.right - PAD - this.segmentsWidth(latest), bottom + 2, mouseX, mouseY);
		}
		if (maxScroll > 0) {
			int barHeight = Math.max(12, viewHeight * viewHeight / total);
			int barY = top + (viewHeight - barHeight) * (maxScroll - this.scroll) / maxScroll;
			graphics.fill(this.right - 3, barY, this.right - 1, barY + barHeight, BORDER);
		}
	}

	private static List<Segment> withoutActions(final List<Segment> segments) {
		return segments.stream().map(s -> new Segment(s.text(), s.color(), null, null)).toList();
	}

	private int segmentsWidth(final List<Segment> segments) {
		int width = 0;
		for (Segment segment : segments) {
			width += this.font.width(segment.text()) + 6;
		}
		return Math.max(0, width - 6);
	}

	private void segments(final GuiGraphicsExtractor graphics, final List<Segment> segments, int x, final int y, final int mouseX, final int mouseY) {
		for (Segment segment : segments) {
			int width = this.font.width(segment.text());
			boolean hover = segment.action() != null && mouseX >= x && mouseX < x + width && mouseY >= y - 1 && mouseY < y + 9;
			graphics.text(this.font, segment.text(), x, y, hover ? 0xFFFFFFFF : segment.color());
			if (hover) {
				graphics.fill(x, y + 9, x + width, y + 10, segment.color());
			}
			Component tooltip = segment.tooltip() == null ? null : Component.literal(segment.tooltip());
			if (segment.action() != null || tooltip != null) {
				this.hits.add(new Hit(x, y - 1, x + width, y + 9, segment.text(), segment.action() == null ? () -> { } : segment.action(), tooltip));
			}
			x += width + 6;
		}
	}

	private void wrap(final List<Line> out, final String text, final int color, final int indent, final int width, final boolean card) {
		for (FormattedCharSequence piece : this.font.split(Component.literal(text), Math.max(40, width - indent))) {
			out.add(new Line(indent, piece, color, List.of(), LINE, card));
		}
	}

	/** A row of buttons, continued on the next row when the panel is too narrow for all of them. */
	private void buttons(final List<Line> out, final List<Segment> segments, final int indent, final int width, final int height, final boolean card) {
		List<Segment> row = new ArrayList<>();
		for (Segment segment : segments) {
			row.add(segment);
			if (row.size() > 1 && indent + this.segmentsWidth(row) > width) {
				row.removeLast();
				out.add(new Line(indent, null, 0, List.copyOf(row), height, card));
				row = new ArrayList<>(List.of(segment));
			}
		}
		if (!row.isEmpty()) {
			out.add(new Line(indent, null, 0, row, height, card));
		}
	}

	private static Line gap(final int pixels) {
		return new Line(0, null, 0, List.of(), pixels, false);
	}

	/** Turns the transcript into rows for the current width. */
	private List<Line> layout(final int width) {
		PanelModel model = PanelClient.MODEL;
		List<Line> lines = new ArrayList<>();
		if (model.entries.isEmpty()) {
			this.wrap(lines, "说说你想让 AI 做什么，例如：", GRAY, 0, width, false);
			this.wrap(lines, "· 给我一把锋利5的钻石剑", DARK, 4, width, false);
			this.wrap(lines, "· 把我脚下 5x5 铺成石砖", DARK, 4, width, false);
			this.wrap(lines, "· 记住这里叫家", DARK, 4, width, false);
			lines.add(gap(6));
			this.wrap(lines, "回车发送，Shift+回车换行。长按 " + PanelClient.OPEN_KEY.getTranslatedKeyMessage().getString() + " 说话，松开转文字。Esc 关闭，游戏不暂停。", DARK, 0, width, false);
			if (!model.keySet) {
				lines.add(gap(6));
				this.wrap(lines, "还没有 DeepSeek 密钥：在 .minecraft/" + BridgePaths.displayRoot() + "/config.json 里填 deepseek_api_key，然后重启游戏。", RED, 0, width, false);
			}
			if (!model.allowed) {
				lines.add(gap(6));
				this.wrap(lines, "需要管理员权限（单人世界要开启作弊）。", RED, 0, width, false);
			}
		}
		for (PanelModel.Entry entry : model.entries) {
			switch (entry.kind) {
				case USER -> this.wrap(lines, "你：" + entry.text, USER, 0, width, false);
				case NOTICE -> this.wrap(lines, entry.text, entry.error ? RED : GRAY, 0, width, false);
				case AI -> this.aiEntry(lines, entry, width);
			}
			lines.add(gap(5));
		}
		PanelModel.Confirm confirm = model.confirm;
		if (confirm != null) {
			this.confirmCard(lines, confirm, width);
		}
		if (System.currentTimeMillis() < this.voiceErrorUntil) {
			this.wrap(lines, this.voiceError, RED, 0, width, false);
		}
		return lines;
	}

	private void aiEntry(final List<Line> lines, final PanelModel.Entry entry, final int width) {
		if (entry.done || !entry.text.isEmpty()) {
			String message = entry.done ? entry.text : ChatOutput.plain(entry.text);
			this.wrap(lines, "AI：" + message, entry.error ? RED : WHITE, 0, width, false);
		}
		this.memoryNotes(lines, entry, width);
		List<Segment> row = new ArrayList<>();
		if (!entry.done && !entry.status.isEmpty()) {
			row.add(new Segment(entry.status, GOLD, null, null));
		}
		if (!entry.steps.isEmpty()) {
			long tools = entry.steps.stream().filter(s -> !s.said() && !s.thought()).count();
			String label = tools == 0 ? "过程" : tools + " 步";
			row.add(new Segment((entry.expanded ? "▾ " : "▸ ") + label, DARK, () -> entry.expanded = !entry.expanded, entry.expanded ? "收起过程" : "展开看每一步"));
		}
		if (entry.thinking()) {
			lines.add(new Line(0, null, 0, row, LINE, false, entry.thinkingSince));
			row = new ArrayList<>();
		}
		Usage usage = entry.done ? entry.usage : null;
		if (usage != null && usage.calls > 0) {
			row.add(new Segment(Usage.tokens(usage.total()) + " tokens · 命中 " + usage.hitPercent() + "%", DARK, null, null));
		}
		if (!entry.undoIds.isEmpty()) {
			row.add(new Segment("[撤销]", GREEN, () -> {
				PanelClient.undo(entry.undoIds);
				entry.undoIds = List.of();
			}, ChatOutput.undoTooltip(entry.undoSummary)));
		}
		if (entry.retry != null) {
			String retry = entry.retry;
			row.add(new Segment("[重试]", YELLOW, () -> {
				entry.retry = null;
				PanelClient.ask(retry);
			}, "再问一次：" + retry));
		}
		if (!row.isEmpty()) {
			this.buttons(lines, row, 0, width, LINE, false);
		}
		if (entry.expanded) {
			for (PanelModel.Step step : entry.steps) {
				this.stepLine(lines, step, width);
			}
		}
	}

	/** Memory changes the assistant made, always visible (not folded into the steps), each with its own [撤销]. */
	private void memoryNotes(final List<Line> lines, final PanelModel.Entry entry, final int width) {
		for (PanelModel.MemoryNote note : entry.memories) {
			this.wrap(lines, "记忆：" + note.text, note.undone ? DARK : YELLOW, 0, width, false);
			Segment button = note.undone
				? new Segment("已撤销", DARK, null, null)
				: new Segment("[撤销]", GREEN, () -> {
					note.undone = true;
					com.google.gson.JsonObject action = new com.google.gson.JsonObject();
					action.addProperty("action", "memory_undo");
					action.addProperty("token", note.token);
					PanelClient.sendAction(action);
				}, "把这条记忆改回去");
			this.buttons(lines, List.of(button), 6, width, LINE, false);
		}
	}

	private void stepLine(final List<Line> lines, final PanelModel.Step step, final int width) {
		if (step.thought()) {
			this.wrap(lines, "思考：" + step.line().replaceAll("\\s+", " "), DARK, 6, width, false);
			return;
		}
		if (step.said()) {
			this.wrap(lines, step.line(), GRAY, 6, width, false);
			return;
		}
		this.wrap(lines, "· " + step.line() + (step.ok() ? " ✓" : " ✗"), step.ok() ? GRAY : RED, 6, width, false);
		if (step.detail() != null) {
			this.wrap(lines, step.detail(), DARK, 14, width, false);
		}
	}

	private void confirmCard(final List<Line> lines, final PanelModel.Confirm confirm, final int width) {
		this.wrap(lines, "⚠ AI 想执行：", YELLOW, 0, width, true);
		this.wrap(lines, "/" + confirm.command(), AQUA, 6, width, true);
		if (!confirm.risk().isEmpty()) {
			this.wrap(lines, "风险：" + confirm.risk(), RED, 6, width, true);
		}
		if (!confirm.reason().isEmpty()) {
			this.wrap(lines, "理由：" + confirm.reason(), GRAY, 6, width, true);
		}
		long seconds = Math.max(0, (confirm.expiresAt() - System.currentTimeMillis()) / 1000);
		boolean done = confirm.id().equals(this.answered);
		List<Segment> buttons = new ArrayList<>();
		buttons.add(new Segment("[Y 允许]", GREEN, done ? null : () -> this.answer(confirm, "allow"), "只允许这一条"));
		buttons.add(new Segment("[A 本次都允许]", DARK_GREEN, done ? null : () -> this.answer(confirm, "all"), "这次请求后面的也不再问"));
		buttons.add(new Segment("[N 拒绝]", RED, done ? null : () -> this.answer(confirm, "deny"), "不执行"));
		buttons.add(new Segment(seconds + "s", DARK, null, null));
		this.buttons(lines, buttons, 6, width, LINE + 2, true);
	}

	// ---------------------------------------------------------------- actions

	private void answer(final PanelModel.Confirm confirm, final String answer) {
		if (!confirm.id().equals(this.answered)) {
			this.answered = confirm.id();
			PanelClient.answer(confirm.id(), answer);
		}
	}

	private void setMode(final String mode) {
		PanelClient.MODEL.mode = mode;
		com.google.gson.JsonObject action = new com.google.gson.JsonObject();
		action.addProperty("action", "set_mode");
		action.addProperty("mode", mode);
		PanelClient.sendAction(action);
	}

	private void reset() {
		if (PanelClient.MODEL.busy()) {
			return;
		}
		this.historyIndex = -1;
		PanelClient.action("reset");
	}

	void send() {
		if (this.settingsOpen || this.voice != null) {
			return;
		}
		String text = this.input.getValue().strip();
		if (text.isEmpty()) {
			return;
		}
		if (PanelClient.MODEL.busy()) {
			PanelModel.Entry notice = new PanelModel.Entry(PanelModel.Kind.NOTICE, "上一个请求还在处理，可以点上面的 [停止]");
			PanelClient.MODEL.entries.add(notice);
			return;
		}
		PanelClient.ask(text);
		this.input.setValue("");
		this.historyIndex = -1;
		this.scroll = 0;
	}

	/** Clicks the visible button whose label contains {@code label} (for the development test hook). */
	boolean click(final String label) {
		for (Hit hit : List.copyOf(this.hits)) {
			if (hit.label().contains(label)) {
				hit.action().run();
				return true;
			}
		}
		return false;
	}

	void scrollBy(final int pixels) {
		this.scroll += pixels;
	}

	// ---------------------------------------------------------------- input

	@Override
	public boolean mouseClicked(final MouseButtonEvent event, final boolean doubleClick) {
		if (this.quickVoice) {
			return true;
		}
		if (event.button() == 0 && this.onButton(this.sendX(), event.x(), event.y())) {
			if (this.canSend()) {
				this.send();
			}
			return true;
		}
		if (event.button() == 0 && this.onButton(this.micX(), event.x(), event.y())) {
			if (this.voice != null) {
				this.cancelVoice();
			} else if (this.minecraft.isWindowActive()) {
				this.beginVoice();
			}
			return true;
		}
		if (event.button() == 0 && this.onEdge(event.x(), event.y())) {
			this.dragging = true;
			return true;
		}
		if (event.button() == 0 && this.onSlider(event.x(), event.y()) && PanelClient.available()) {
			this.sliderDragging = true;
			this.setEffort(EFFORTS.get(this.notchAt(event.x())));
			return true;
		}
		for (Hit hit : List.copyOf(this.hits)) {
			if (hit.contains(event.x(), event.y())) {
				hit.action().run();
				return true;
			}
		}
		return this.settingsOpen || super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseDragged(final MouseButtonEvent event, final double dx, final double dy) {
		if (this.sliderDragging) {
			this.setEffort(EFFORTS.get(this.notchAt(event.x())));
			return true;
		}
		if (this.dragging) {
			double share = (this.width - MARGIN - event.x()) / Math.max(1, this.width);
			PanelPrefs.width = Mth.clamp(share, (double) MIN_WIDTH / Math.max(1, this.width), PanelPrefs.MAX_WIDTH);
			this.placeColumn();
			return true;
		}
		return super.mouseDragged(event, dx, dy);
	}

	@Override
	public boolean mouseReleased(final MouseButtonEvent event) {
		if (this.keyVoice && PanelClient.OPEN_KEY.matchesMouse(event)) {
			this.releaseVoice();
			return true;
		}
		if (!this.keyVoice && event.button() == 0 && this.voice != null && this.voice.held()) {
			this.releaseVoice();
			return true;
		}
		if (this.sliderDragging) {
			this.sliderDragging = false;
			return true;
		}
		if (this.dragging) {
			this.dragging = false;
			PanelPrefs.save();
			return true;
		}
		return super.mouseReleased(event);
	}

	@Override
	public boolean mouseScrolled(final double x, final double y, final double scrollX, final double scrollY) {
		if (this.quickVoice) {
			return true;
		}
		if (this.input.isMouseOver(x, y) && this.input.maxScrollAmount() > 0) {
			this.input.setScrollAmount(this.input.scrollAmount() - scrollY * 9);
			return true;
		}
		if (!this.settingsOpen && x >= this.left && x < this.right && y >= this.top && y < this.bottom) {
			this.scroll += (int) (scrollY * 3 * LINE);
			return true;
		}
		return super.mouseScrolled(x, y, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(final KeyEvent event) {
		int key = event.key();
		if (this.settingsOpen) {
			if (key == 256 || PanelClient.OPEN_KEY.matches(event)) {
				if (key != 256) {
					this.suppressCharUntil = System.currentTimeMillis() + 200;
				}
				this.toggleSettings();
			} else if (key == 257 || key == 335) {
				this.suppressEnter = true;
			}
			return true;
		}
		boolean empty = this.input.getValue().isEmpty();
		if (key == 256 && (this.voice != null || this.panelKeySince != 0)) {
			boolean close = this.quickVoice;
			this.cancelVoice();
			if (close) {
				this.onClose();
			}
			return true;
		}
		if (PanelClient.OPEN_KEY.matches(event) && (this.keyVoice || this.panelKeySince != 0)) {
			return true;
		}
		if (this.quickVoice) {
			if (key == 257 || key == 335) {
				this.suppressEnter = true;
			}
			return true;
		}
		if (key == 257 || key == 335) {
			// A key held down during transcription must not submit the result on auto-repeat.
			if (this.voice != null) {
				this.suppressEnter = true;
			} else if (!this.suppressEnter && event.hasShiftDown()) {
				this.input.keyPressed(event);
			} else if (!this.suppressEnter) {
				this.send();
			}
			return true;
		}
		PanelModel.Confirm confirm = PanelClient.MODEL.confirm;
		if (confirm != null && empty && (key == 89 || key == 65 || key == 78)) {
			this.answer(confirm, key == 89 ? "allow" : key == 65 ? "all" : "deny");
			this.suppressCharUntil = System.currentTimeMillis() + 200;
			return true;
		}
		// A short grave press in a draft still types its character. Leave remapped editing keys alone.
		if ((empty || key == InputConstants.KEY_GRAVE) && this.voice == null && PanelClient.OPEN_KEY.matches(event)) {
			this.panelKeySince = System.nanoTime();
			return true;
		}
		List<String> history = PanelClient.MODEL.history;
		if ((key == 265 || key == 264) && !event.hasShiftDown() && this.field().getLineCount() == 1 && !history.isEmpty()) {
			if (key == 265) {
				this.historyIndex = this.historyIndex < 0 ? history.size() - 1 : Math.max(0, this.historyIndex - 1);
			} else {
				this.historyIndex = this.historyIndex < 0 ? -1 : this.historyIndex + 1;
				if (this.historyIndex >= history.size()) {
					this.historyIndex = -1;
				}
			}
			this.input.setValue(this.historyIndex < 0 ? "" : history.get(this.historyIndex));
			return true;
		}
		if (key == 266 || key == 267) {
			this.scroll += (key == 266 ? 1 : -1) * ((this.bottom - this.top) / 2);
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean keyReleased(final KeyEvent event) {
		if (PanelClient.OPEN_KEY.matches(event)) {
			if (this.keyVoice) {
				this.releaseVoice();
				return true;
			}
			if (this.panelKeySince != 0) {
				this.panelKeySince = 0;
				if (this.input.getValue().isEmpty()) {
					this.onClose();
				} else if (this.pendingCharacter != null) {
					this.input.charTyped(this.pendingCharacter);
				}
				this.pendingCharacter = null;
				return true;
			}
		}
		if (event.key() == 257 || event.key() == 335) {
			this.suppressEnter = false;
		}
		return super.keyReleased(event);
	}

	/** Swallows the character of a key that was used as a shortcut (Y/A/N, the panel key). */
	@Override
	public boolean charTyped(final CharacterEvent event) {
		if (this.panelKeySince != 0) {
			this.pendingCharacter = event;
			return true;
		}
		if (this.settingsOpen || this.keyVoice) {
			return true;
		}
		if (System.currentTimeMillis() < this.suppressCharUntil) {
			this.suppressCharUntil = 0;
			return true;
		}
		return super.charTyped(event);
	}
}
