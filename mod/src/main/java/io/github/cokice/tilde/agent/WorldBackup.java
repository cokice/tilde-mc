package io.github.cokice.tilde.agent;

import io.github.cokice.tilde.BridgePaths;
import io.github.cokice.tilde.Tilde;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

/**
 * Zips the whole world before the first world-changing command of a session.
 * Must not be called on the server thread: it waits for the server to flush the world.
 */
public final class WorldBackup {
	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

	private WorldBackup() {
	}

	public static Path backup(final Tilde bridge, final int keep) throws Exception {
		MinecraftServer server = bridge.onServer(s -> s).get(10, TimeUnit.SECONDS);
		Path world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
		Path dir = BridgePaths.root().resolve("backups");
		Files.createDirectories(dir);
		String prefix = world.getFileName() + "-";
		Path target = dir.resolve(prefix + LocalDateTime.now().format(STAMP) + ".zip");
		Path part = target.resolveSibling(target.getFileName() + ".part");

		// Pause autosave so region files do not change while zipping, then flush everything to disk. Both tasks go
		// straight onto the server queue, without onServer's start deadline: the restore must never be skipped, and
		// the queue runs them in order, so it always comes after the pause, even when this thread is interrupted
		// (/ai stop) while waiting and the pause only runs later.
		AtomicReference<@Nullable Boolean> autosaveWas = new AtomicReference<>();
		try {
			CompletableFuture.runAsync(() -> autosaveWas.set(setAutosave(server, false)), server).get(10, TimeUnit.SECONDS);
			boolean saved = bridge.onServer(s -> s.saveEverything(true, true, true)).get(60, TimeUnit.SECONDS);
			if (!saved) {
				throw new IOException("the game could not save the world");
			}
			zip(world, part);
			Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
		} finally {
			server.execute(() -> {
				Boolean was = autosaveWas.get();
				if (was != null) {
					setAutosave(server, was);
				}
			});
			Files.deleteIfExists(part);
		}

		try (Stream<Path> files = Files.list(dir)) {
			List<Path> old = files.filter(p -> p.getFileName().toString().startsWith(prefix) && p.toString().endsWith(".zip")).sorted().toList();
			for (int i = 0; i < old.size() - keep; i++) {
				Files.deleteIfExists(old.get(i));
			}
		}
		Tilde.LOGGER.info("[AI] world backed up to {}", target);
		return target;
	}

	/** Returns whether autosave was on in every dimension before the change. */
	public static boolean setAutosave(final MinecraftServer server, final boolean enabled) {
		boolean was = true;
		for (ServerLevel level : server.getAllLevels()) {
			was &= !level.noSave;
			level.noSave = !enabled;
		}
		return was;
	}

	private static void zip(final Path world, final Path target) throws IOException {
		Path base = world.getFileName();
		try (OutputStream out = Files.newOutputStream(target); ZipOutputStream zip = new ZipOutputStream(out); Stream<Path> walk = Files.walk(world)) {
			zip.setLevel(Deflater.BEST_SPEED);
			for (Path path : (Iterable<Path>) walk.sorted()::iterator) {
				// session.lock is held open by the game and is not part of the world data.
				if (!Files.isRegularFile(path) || path.getFileName().toString().equals("session.lock")) {
					continue;
				}
				zip.putNextEntry(new ZipEntry(base.resolve(world.relativize(path)).toString().replace('\\', '/')));
				Files.copy(path, zip);
				zip.closeEntry();
			}
		}
	}
}
