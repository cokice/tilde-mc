package io.github.cokice.tilde.agent;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldBackupTest {
	@Test
	void keepsCurrentEvenWithClockSkewAndOnlyPrunesMatchingNames(@TempDir Path dir) throws IOException {
		String world = "新的世界 (1)";
		Path current = Files.createFile(dir.resolve(world + "-20260101-100000-005.zip"));
		Path legacy = Files.createFile(dir.resolve(world + "-20260102-100000.zip"));
		Path previous = Files.createFile(dir.resolve(world + "-20260101-100000-001.zip"));
		Path sibling = Files.createFile(dir.resolve(world + "-2-20260101-100000.zip"));
		Path manual = Files.createFile(dir.resolve(world + "-manual.zip"));
		Path partial = Files.createFile(dir.resolve(world + "-20260101-100000.zip.part"));
		WorldBackup.prune(current, world, 2);
		assertFalse(Files.exists(previous));
		assertTrue(Files.exists(legacy));
		WorldBackup.prune(current, world, 0);
		assertFalse(Files.exists(legacy));
		assertTrue(Files.exists(current));
		assertTrue(Files.exists(sibling));
		assertTrue(Files.exists(manual));
		assertTrue(Files.exists(partial));
	}
}
