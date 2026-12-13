package io.github.cokice.tilde.agent;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** How token usage is shown to the player, in chat and in the panel; colors follow DeepSeek's usage page. */
public final class UsageText {
	public static final int HIT = 0x9BD7FF;
	public static final int MISS = 0x5AA8FF;
	public static final int OUTPUT = 0x1769FF;

	private UsageText() {
	}

	/** "1.3万 tokens · 缓存命中 86%" */
	public static String summary(final Usage usage) {
		return Usage.tokens(usage.total()) + " tokens · 缓存命中 " + usage.hitPercent() + "%";
	}

	/** A bar of {@code width} blocks split into cached input, uncached input and output. */
	public static MutableComponent bar(final Usage usage, final int width) {
		long total = Math.max(1, usage.total());
		int hit = (int) Math.round(width * (double) usage.cacheHit / total);
		int output = usage.output > 0 ? Math.max(1, (int) Math.round(width * (double) usage.output / total)) : 0;
		int miss = Math.max(0, width - hit - output);
		return Component.empty()
			.append(Component.literal("█".repeat(hit)).withColor(HIT))
			.append(Component.literal("█".repeat(miss)).withColor(MISS))
			.append(Component.literal("█".repeat(output)).withColor(OUTPUT));
	}

	/** Bar plus one line per part, for hover text. */
	public static MutableComponent details(final String title, final Usage usage) {
		MutableComponent text = Component.literal(title + "：" + summary(usage)).withStyle(ChatFormatting.GOLD)
			.append(Component.literal("\n")).append(bar(usage, 30))
			.append(Component.literal("\n■ ").withColor(HIT)).append(Component.literal("输入（命中缓存）" + Usage.tokens(usage.cacheHit)).withStyle(ChatFormatting.GRAY))
			.append(Component.literal("\n■ ").withColor(MISS)).append(Component.literal("输入（未命中缓存）" + Usage.tokens(usage.cacheMiss)).withStyle(ChatFormatting.GRAY))
			.append(Component.literal("\n■ ").withColor(OUTPUT)).append(Component.literal("输出 " + Usage.tokens(usage.output)
				+ (usage.reasoning > 0 ? "（其中思考 " + Usage.tokens(usage.reasoning) + "）" : "")).withStyle(ChatFormatting.GRAY));
		return text;
	}
}
