package io.github.cokice.tilde;

import com.google.gson.JsonObject;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;

/**
 * Client-side command access, installed by the client entrypoint. Absent on a dedicated server.
 * Some mods register commands only on the client (Fabric client command API); those are checked and run here.
 */
public interface ClientHooks {
	/** True when the client command dispatcher has a root literal with this name. */
	boolean hasClientCommand(String rootLiteral);

	CompletableFuture<JsonObject> suggest(String command, int cursor, int limit, int offset);

	CompletableFuture<JsonObject> check(String command);

	CompletableFuture<JsonObject> run(String command);

	/** Development test hook: drives the AI panel (open, type, send, click, scroll, screenshot). */
	CompletableFuture<JsonObject> panelDebug(JsonObject request);

	final class Holder {
		private static volatile @Nullable ClientHooks instance;

		private Holder() {
		}

		public static @Nullable ClientHooks get() {
			return instance;
		}

		public static void set(final ClientHooks hooks) {
			instance = hooks;
		}
	}
}
