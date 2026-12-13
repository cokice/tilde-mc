package io.github.cokice.tilde.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModMemoryTest {
	@TempDir Path root;

	private static JsonObject success() {
		return JsonParser.parseString("""
			{"ok":true,"side":"server","executed":true,"nodes":[["orchard","irrigate","<profile>"]],
			 "command_result":1,"feedback":[{"text":"private feedback"}],"command":"orchard irrigate private_value"}""").getAsJsonObject();
	}

	@Test
	void storedFormsSurviveRestartWithoutSavingInputsOrGrantingTrust() throws IOException {
		MemoryStore store = new MemoryStore(this.root);
		store.recordModCommand("garden", "1", "26.2", success());
		store.recordModCommand("garden", "1", "26.2", success());
		assertFalse(Files.readString(this.root.resolve("mod_commands.json")).contains("private"));
		assertFalse(Files.exists(this.root.resolve("trusted_commands.json")));
		MemoryStore reloaded = new MemoryStore(this.root);
		var forms = reloaded.modCommands("26.2", id -> "1");
		assertEquals(1, forms.size());
		assertEquals("/orchard irrigate <profile>", forms.getFirst().get("form").getAsString());
		assertEquals(2, forms.getFirst().get("times").getAsInt());
		assertTrue(reloaded.modCommands("26.3", id -> "1").isEmpty());
		assertTrue(reloaded.modCommands("26.2", id -> "2").isEmpty());
		assertTrue(reloaded.modCommands("26.2", id -> null).isEmpty());
		assertTrue(reloaded.forget("world", forms.getFirst().get("id").getAsString()));
		assertTrue(reloaded.modCommands("26.2", id -> "1").isEmpty());
	}

	@Test
	void rejectsFailedUnexecutedUnknownAndAmbiguousOperations() {
		MemoryStore store = new MemoryStore(this.root);
		for (String field : new String[] {"ok", "executed"}) {
			JsonObject run = success();
			run.addProperty(field, false);
			store.recordModCommand("garden", "1", "26.2", run);
		}
		store.recordModCommand("minecraft", "1", "26.2", success());
		store.recordModCommand("garden", null, "26.2", success());
		JsonObject run = success();
		run.addProperty("command_result", 0);
		store.recordModCommand("garden", "1", "26.2", run);
		run.remove("command_result");
		store.recordModCommand("garden", "1", "26.2", run);
		run.addProperty("command_result", 1);
		run.getAsJsonArray("nodes").add(JsonParser.parseString("[\"indirect\"]"));
		store.recordModCommand("garden", "1", "26.2", run);
		assertTrue(store.modCommands("26.2", id -> "1").isEmpty());
	}

	@Test
	void opaqueArgumentsNeedObservedEffectsEvenIfModReturnedSuccess() {
		MemoryStore store = new MemoryStore(this.root);
		JsonObject run = success();
		run.addProperty("warning", "opaque");
		store.recordModCommand("garden", "1", "26.2", run);
		assertTrue(store.modCommands("26.2", id -> "1").isEmpty());
		run.addProperty("changed_blocks", 2);
		store.recordModCommand("garden", "1", "26.2", run);
		assertEquals("blocks", store.modCommands("26.2", id -> "1").getFirst().get("evidence").getAsString());
	}
}
