package io.github.cokice.tilde.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.cokice.tilde.BridgeException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConversationStoreTest {
	@TempDir Path root;
	private final UUID player = UUID.randomUUID();

	@Test
	void reopeningRestoresOnlyRecentPairsForTheSameSaveAndPlayer() throws IOException {
		Files.createDirectories(this.root.resolve("logs"));
		Files.writeString(this.root.resolve("logs/legacy.jsonl"), "{\"request\":\"old\",\"reply\":\"old\"}\n");
		ConversationStore store = new ConversationStore(this.root, "demo", this.player);
		assertTrue(store.read().isEmpty());
		for (int i = 0; i < 11; i++) {
			store.append("第" + i + "问", "答" + i);
		}
		ConversationStore reopened = new ConversationStore(this.root, "demo", this.player);
		var turns = reopened.read();
		assertEquals(8, turns.size());
		assertEquals("第3问", turns.get(0).getAsJsonObject().get("question").getAsString());
		assertEquals("答10", turns.get(7).getAsJsonObject().get("answer").getAsString());
		assertTrue(new ConversationStore(this.root, "另一个世界", this.player).read().isEmpty());
		assertTrue(new ConversationStore(this.root, "demo", UUID.randomUUID()).read().isEmpty());
		reopened.clear();
		assertTrue(store.read().isEmpty());
		assertTrue(Files.exists(this.root.resolve("logs/legacy.jsonl")));
	}

	@Test
	void corruptFileIsNeverReplacedByANewTurn() throws IOException {
		ConversationStore store = new ConversationStore(this.root, "demo", this.player);
		store.append("问题", "答案");
		Path file;
		try (var files = Files.walk(this.root)) {
			file = files.filter(Files::isRegularFile).findFirst().orElseThrow();
		}
		Files.writeString(file, "[{");
		assertThrows(IOException.class, () -> store.append("下一问", "答"));
		assertEquals("[{", Files.readString(file));
	}

	@Test
	void invalidMemorySurvivesAWriteAttempt() throws IOException {
		Path file = this.root.resolve("preferences.json");
		Files.writeString(file, "[{");
		MemoryStore store = new MemoryStore(this.root);
		assertThrows(BridgeException.class, () -> store.rememberPreference("喜欢木屋"));
		assertEquals("[{", Files.readString(file));
	}

	@Test
	void playerCardsOverrideOnlyTheirOwnModTopicAndSurviveReloads() throws IOException {
		Path dir = this.root.resolve("notes/mods");
		var notes = new HashMap<String, InstalledMods.Note>();
		InstalledMods.addLocalNotes(notes, dir);
		Files.writeString(dir.resolve("garden.md"), "花园");
		Files.writeString(dir.resolve("garden.md.bak"), "old");
		Files.writeString(dir.resolve("bad name.md"), "invalid");
		for (int i = 0; i < 2; i++) {
			notes.put("mods/garden", new InstalledMods.Note(Path.of("bundled.md"), false));
			InstalledMods.addLocalNotes(notes, dir);
			assertEquals(1, notes.size());
			assertTrue(notes.get("mods/garden").external());
			assertEquals("花园", notes.get("mods/garden").body());
		}
	}
}
