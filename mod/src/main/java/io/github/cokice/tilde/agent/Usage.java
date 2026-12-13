package io.github.cokice.tilde.agent;

import com.google.gson.JsonObject;
import io.github.cokice.tilde.Json;

/** Tokens used by DeepSeek calls, split like DeepSeek's own usage page: cached input, uncached input, output. */
public final class Usage {
	public long cacheHit;
	public long cacheMiss;
	public long output;
	/** Part of {@link #output} spent on deep thinking. */
	public long reasoning;
	public int calls;

	/** Adds the "usage" object of one chat completion response. */
	public synchronized void add(final JsonObject usage) {
		long prompt = Json.getInt(usage, "prompt_tokens", 0);
		long hit = Json.getInt(usage, "prompt_cache_hit_tokens", 0);
		long miss = usage.has("prompt_cache_miss_tokens") ? Json.getInt(usage, "prompt_cache_miss_tokens", 0) : prompt - hit;
		this.cacheHit += hit;
		this.cacheMiss += miss;
		this.output += Json.getInt(usage, "completion_tokens", 0);
		if (usage.has("completion_tokens_details") && usage.get("completion_tokens_details").isJsonObject()) {
			this.reasoning += Json.getInt(usage.getAsJsonObject("completion_tokens_details"), "reasoning_tokens", 0);
		}
		this.calls++;
	}

	public synchronized void add(final Usage other) {
		this.cacheHit += other.cacheHit;
		this.cacheMiss += other.cacheMiss;
		this.output += other.output;
		this.reasoning += other.reasoning;
		this.calls += other.calls;
	}

	public synchronized long total() {
		return this.cacheHit + this.cacheMiss + this.output;
	}

	/** Share of input tokens served from the cache, 0-100. */
	public synchronized int hitPercent() {
		long input = this.cacheHit + this.cacheMiss;
		return input == 0 ? 0 : (int) Math.round(this.cacheHit * 100.0 / input);
	}

	public synchronized JsonObject toJson() {
		JsonObject json = new JsonObject();
		json.addProperty("cache_hit", this.cacheHit);
		json.addProperty("cache_miss", this.cacheMiss);
		json.addProperty("output", this.output);
		json.addProperty("reasoning", this.reasoning);
		json.addProperty("calls", this.calls);
		return json;
	}

	public static Usage fromJson(final JsonObject json) {
		Usage usage = new Usage();
		usage.cacheHit = json.has("cache_hit") ? json.get("cache_hit").getAsLong() : 0;
		usage.cacheMiss = json.has("cache_miss") ? json.get("cache_miss").getAsLong() : 0;
		usage.output = json.has("output") ? json.get("output").getAsLong() : 0;
		usage.reasoning = json.has("reasoning") ? json.get("reasoning").getAsLong() : 0;
		usage.calls = json.has("calls") ? json.get("calls").getAsInt() : 0;
		return usage;
	}

	/** "1.3万" style token counts for the player. */
	public static String tokens(final long count) {
		if (count >= 100_000_000L) {
			return String.format("%.1f亿", count / 100_000_000.0);
		}
		if (count >= 10_000L) {
			return String.format("%.1f万", count / 10_000.0);
		}
		return Long.toString(count);
	}
}
