package io.github.cokice.tilde;

import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

public final class BridgePaths {
	private BridgePaths() {
	}

	public static Path root() {
		return resolveRoot(FabricLoader.getInstance().getGameDir());
	}

	/** Never duplicate the key or move memory files when upgrading an AI Bridge installation. */
	static Path resolveRoot(final Path game) {
		Path home = game.resolve("tilde");
		Path previous = game.resolve("ai-bridge");
		if (!Files.exists(home.resolve("config.json")) && (Files.isRegularFile(previous.resolve("config.json"))
			|| Files.isDirectory(previous.resolve("memory")))) {
			return previous;
		}
		return home;
	}

	public static String displayRoot() {
		return root().getFileName().toString();
	}

	public static Path configFile() {
		return root().resolve("config.json");
	}

	/** Skills have one install location, even when configuration and notes still live under ai-bridge. */
	public static Path skillsDirectory() {
		return FabricLoader.getInstance().getGameDir().resolve("tilde/skills");
	}

	public static Path tokenFile() {
		return root().resolve("token");
	}
}
