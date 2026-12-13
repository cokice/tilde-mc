package io.github.cokice.tilde.agent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Tokens per day in {@code <gameDir>/tilde/usage.json}: {"2026-10-14": {cache_hit, cache_miss, output, reasoning, calls, requests}}. */
public final class UsageStore {
	private static final int KEEP_DAYS = 400;

	private final Path file;

	UsageStore(final Path file) {
		this.file = file;
	}

	public record Day(String date, Usage usage, int requests) {
	}

	private JsonObject read() {
		try {
			if (Files.exists(this.file)) {
				return JsonParser.parseString(Files.readString(this.file, StandardCharsets.UTF_8)).getAsJsonObject();
			}
		} catch (IOException | RuntimeException e) {
			Tilde.LOGGER.warn("[AI] could not read {}", this.file, e);
		}
		return new JsonObject();
	}

	/** Adds one finished request. */
	public synchronized void add(final Usage usage) {
		JsonObject days = this.read();
		String today = LocalDate.now().toString();
		Day day = day(days, today);
		Usage total = new Usage();
		total.add(day.usage());
		total.add(usage);
		JsonObject json = total.toJson();
		json.addProperty("requests", day.requests() + 1);
		days.add(today, json);
		String oldest = LocalDate.now().minusDays(KEEP_DAYS).toString();
		for (String date : new ArrayList<>(days.keySet())) {
			if (date.compareTo(oldest) < 0) {
				days.remove(date);
			}
		}
		try {
			Files.createDirectories(this.file.getParent());
			Json.writeAtomically(this.file, days);
		} catch (IOException e) {
			Tilde.LOGGER.warn("[AI] could not write {}", this.file, e);
		}
	}

	private static Day day(final JsonObject days, final String date) {
		JsonElement json = days.get(date);
		if (json == null || !json.isJsonObject()) {
			return new Day(date, new Usage(), 0);
		}
		return new Day(date, Usage.fromJson(json.getAsJsonObject()), Json.getInt(json.getAsJsonObject(), "requests", 0));
	}

	public synchronized Day today() {
		return day(this.read(), LocalDate.now().toString());
	}

	/** The last {@code count} days, oldest first, including days without use. */
	public synchronized List<Day> lastDays(final int count) {
		JsonObject days = this.read();
		List<Day> list = new ArrayList<>();
		for (int i = count - 1; i >= 0; i--) {
			list.add(day(days, LocalDate.now().minusDays(i).toString()));
		}
		return list;
	}
}
