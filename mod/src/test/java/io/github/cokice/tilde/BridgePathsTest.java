package io.github.cokice.tilde;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BridgePathsTest {
	@TempDir Path game;

	@Test
	void freshSetupUsesTildeAndIgnoresUnrelatedLegacyFolders() throws IOException {
		Files.createDirectories(this.game.resolve("ai-bridge/logs"));
		assertEquals(this.game.resolve("tilde"), BridgePaths.resolveRoot(this.game));
	}

	@Test
	void upgradeReusesLegacyDataWithoutCopyingIt() throws IOException {
		Path previous = this.game.resolve("ai-bridge");
		Files.createDirectories(previous.resolve("memory"));
		assertEquals(previous, BridgePaths.resolveRoot(this.game));
		Files.writeString(previous.resolve("config.json"), "{}");
		assertEquals(previous, BridgePaths.resolveRoot(this.game));
		assertFalse(Files.exists(this.game.resolve("tilde")));
	}

	@Test
	void explicitTildeConfigWinsOverLegacyConfig() throws IOException {
		Path previous = Files.createDirectories(this.game.resolve("ai-bridge"));
		Files.writeString(previous.resolve("config.json"), "{}");
		assertEquals(previous, BridgePaths.resolveRoot(this.game));
		Path current = Files.createDirectories(this.game.resolve("tilde"));
		Files.writeString(current.resolve("config.json"), "{}");
		assertEquals(current, BridgePaths.resolveRoot(this.game));
	}
}
