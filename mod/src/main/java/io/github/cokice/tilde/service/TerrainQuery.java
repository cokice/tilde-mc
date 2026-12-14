package io.github.cokice.tilde.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.cokice.tilde.BridgeException;
import org.jspecify.annotations.Nullable;

/** A square centered on (x,z). The last interval can be shorter to include both edges. */
record TerrainQuery(int x, int z, int radius, int requestedStep, @Nullable Size site, boolean detail) {
	private static final int MAX_RADIUS = 96;
	private static final int MAX_HALF_GRID = 16;
	private static final int TARGET_HALF_GRID = 12;

	record Size(int width, int length) {
	}

	static TerrainQuery parse(final JsonObject request, final int playerX, final int playerZ) {
		int radius = request.has("radius") ? integer(request.get("radius"), "radius", 1, MAX_RADIUS) : 32;
		int step = request.has("step") ? integer(request.get("step"), "step", 1, MAX_RADIUS) : autoStep(radius);
		int x = playerX;
		int z = playerZ;
		if (request.has("center")) {
			JsonArray center = pair(request, "center");
			x = integer(center.get(0), "center[0]", Integer.MIN_VALUE + MAX_RADIUS, Integer.MAX_VALUE - MAX_RADIUS);
			z = integer(center.get(1), "center[1]", Integer.MIN_VALUE + MAX_RADIUS, Integer.MAX_VALUE - MAX_RADIUS);
		}
		Size size = null;
		if (request.has("site")) {
			JsonArray site = pair(request, "site");
			int side = 2 * radius + 1;
			size = new Size(integer(site.get(0), "site[0]", 1, side), integer(site.get(1), "site[1]", 1, side));
		}
		JsonElement detail = request.get("detail");
		if (detail != null && !(detail.isJsonPrimitive() && detail.getAsJsonPrimitive().isBoolean())) {
			throw new BridgeException("bad_request", "detail 必须是 true 或 false");
		}
		return new TerrainQuery(x, z, radius, step, size, detail != null && detail.getAsBoolean());
	}

	private static JsonArray pair(final JsonObject request, final String key) {
		JsonElement value = request.get(key);
		if (!value.isJsonArray() || value.getAsJsonArray().size() != 2) {
			throw new BridgeException("bad_request", key + " 需要两个整数");
		}
		return value.getAsJsonArray();
	}

	private static int integer(final JsonElement value, final String key, final int min, final int max) {
		if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
			try {
				int n = value.getAsBigDecimal().intValueExact();
				if (min <= n && n <= max) {
					return n;
				}
			} catch (NumberFormatException | ArithmeticException ignored) {
				// Fractions and overflows get the same parameter error.
			}
		}
		throw new BridgeException("bad_request", key + " 必须是 " + min + ".." + max + " 的整数");
	}

	private static int autoStep(final int radius) {
		int best = 1;
		int error = Math.abs(radius - TARGET_HALF_GRID);
		for (int step = 2; step <= radius; step++) {
			int next = Math.abs(Math.ceilDiv(radius, step) - TARGET_HALF_GRID);
			if (next < error) {
				error = next;
				best = step;
			}
		}
		return best;
	}

	int step() {
		return Math.clamp(requestedStep, Math.ceilDiv(radius, MAX_HALF_GRID), radius);
	}

	int[] offsets() {
		int interval = step();
		int half = Math.ceilDiv(radius, interval);
		int[] offsets = new int[2 * half + 1];
		for (int i = 0; i < offsets.length; i++) {
			offsets[i] = Math.clamp((i - half) * interval, -radius, radius);
		}
		return offsets;
	}
}
