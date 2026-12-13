package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Recent completed Q&A, scoped to a save and player. Never restore executable messages or old logs. */
final class ConversationStore {
	private static final int LIMIT = 8;
	private static final int MAX_CHARS = 4000;
	private final Path file;

	ConversationStore(final Path directory, final String world, final UUID player) {
		UUID id = UUID.nameUUIDFromBytes(world.getBytes(StandardCharsets.UTF_8));
		this.file = directory.resolve(id.toString()).resolve(player + ".json");
	}

	JsonArray read() throws IOException {
		if (Files.notExists(this.file)) {
			return new JsonArray();
		}
		try {
			JsonArray saved = JsonParser.parseString(Files.readString(this.file)).getAsJsonArray();
			JsonArray turns = new JsonArray();
			for (int i = Math.max(0, saved.size() - LIMIT); i < saved.size(); i++) {
				JsonObject turn = saved.get(i).getAsJsonObject();
				turns.add(pair(turn.get("question").getAsString(), turn.get("answer").getAsString()));
			}
			return turns;
		} catch (RuntimeException e) {
			throw new IOException("Cannot read saved dialogue " + this.file, e);
		}
	}

	private static String clipped(final String text) {
		return text.length() <= MAX_CHARS ? text : text.substring(0, Character.isHighSurrogate(text.charAt(MAX_CHARS - 1))
			? MAX_CHARS - 1 : MAX_CHARS) + "…";
	}

	private static JsonObject pair(final String question, final String answer) {
		JsonObject turn = new JsonObject();
		turn.addProperty("question", clipped(question));
		turn.addProperty("answer", clipped(answer));
		return turn;
	}

	void append(final String question, final String answer) throws IOException {
		JsonArray turns = this.read();
		if (turns.size() == LIMIT) {
			turns.remove(0);
		}
		turns.add(pair(question, answer));
		Json.writeAtomically(this.file, turns);
	}

	void clear() throws IOException {
		Json.writeAtomically(this.file, new JsonArray());
	}
}
