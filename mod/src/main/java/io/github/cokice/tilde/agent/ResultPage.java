package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.cokice.tilde.Json;
import java.util.List;
import java.util.function.Function;

/** A small, repeatable window into a potentially large registry or command tree. */
record ResultPage(int offset, int limit) {
	static ResultPage from(final JsonObject args, final int defaultLimit) {
		return new ResultPage(Math.max(0, Json.getInt(args, "offset", 0)), Math.clamp(Json.getInt(args, "limit", defaultLimit), 1, 20));
	}

	<T> JsonObject render(final String key, final List<T> values, final Function<T, JsonObject> describe) {
		int start = Math.min(this.offset, values.size());
		int end = start + Math.min(values.size() - start, this.limit);
		JsonObject result = new JsonObject();
		result.addProperty("ok", true);
		result.addProperty("total", values.size());
		if (end < values.size()) {
			result.addProperty("next_offset", end);
		}
		JsonArray page = new JsonArray();
		values.subList(start, end).forEach(value -> page.add(describe.apply(value)));
		result.add(key, page);
		return result;
	}
}
