package io.github.cokice.tilde;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

public final class Json {
	public static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	public static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();

	private Json() {
	}

	public static void writeAtomically(final Path file, final JsonElement json) throws IOException {
		Files.createDirectories(file.getParent());
		Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
		try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
			PRETTY.toJson(json, writer);
		}
		Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
	}

	public static String getString(final JsonObject json, final String key, final String fallback) {
		JsonElement e = json.get(key);
		return e == null || e.isJsonNull() ? fallback : e.getAsString();
	}

	public static int getInt(final JsonObject json, final String key, final int fallback) {
		JsonElement e = json.get(key);
		return e == null || e.isJsonNull() ? fallback : e.getAsInt();
	}

	public static boolean getBool(final JsonObject json, final String key, final boolean fallback) {
		JsonElement e = json.get(key);
		return e == null || e.isJsonNull() ? fallback : e.getAsBoolean();
	}

	public static JsonArray strings(final Collection<String> values) {
		JsonArray array = new JsonArray();
		values.forEach(array::add);
		return array;
	}

	public static JsonArray pos(final BlockPos pos) {
		JsonArray array = new JsonArray();
		array.add(pos.getX());
		array.add(pos.getY());
		array.add(pos.getZ());
		return array;
	}

	public static JsonArray vec(final Vec3 vec) {
		JsonArray array = new JsonArray();
		array.add(round(vec.x));
		array.add(round(vec.y));
		array.add(round(vec.z));
		return array;
	}

	public static double round(final double value) {
		return Math.round(value * 1000.0) / 1000.0;
	}

	/** Reads {@code [x, y, z]} as a block position. */
	public static BlockPos readPos(final JsonObject json, final String key) {
		JsonElement e = json.get(key);
		if (e == null || !e.isJsonArray() || e.getAsJsonArray().size() != 3) {
			throw new BridgeException("bad_request", "'" + key + "' must be [x, y, z]");
		}
		JsonArray a = e.getAsJsonArray();
		return new BlockPos(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt());
	}
}
