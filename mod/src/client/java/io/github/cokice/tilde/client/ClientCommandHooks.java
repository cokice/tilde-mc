package io.github.cokice.tilde.client;

import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.cokice.tilde.BridgeException;
import io.github.cokice.tilde.ClientHooks;
import io.github.cokice.tilde.Tilde;
import io.github.cokice.tilde.client.panel.PanelDebug;
import io.github.cokice.tilde.service.CommandAnalysis;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;

/** Checks and runs commands registered through Fabric's client command API, on the client thread. */
final class ClientCommandHooks implements ClientHooks {
	@Override
	public boolean hasClientCommand(final String rootLiteral) {
		CommandDispatcher<FabricClientCommandSource> dispatcher = ClientCommands.getActiveDispatcher();
		return dispatcher != null && dispatcher.getRoot().getChild(rootLiteral) != null;
	}

	private static <T> CompletableFuture<T> onClient(final Supplier<T> task) {
		return CompletableFuture.supplyAsync(task, Minecraft.getInstance());
	}

	private static CommandDispatcher<FabricClientCommandSource> dispatcher() {
		CommandDispatcher<FabricClientCommandSource> dispatcher = ClientCommands.getActiveDispatcher();
		if (dispatcher == null) {
			throw new BridgeException("no_client", "The client is not connected to a world");
		}
		return dispatcher;
	}

	private static FabricClientCommandSource source() {
		ClientPacketListener connection = Minecraft.getInstance().getConnection();
		if (connection == null) {
			throw new BridgeException("no_client", "The client is not connected to a world");
		}
		// Fabric makes the client suggestion provider implement FabricClientCommandSource.
		return (FabricClientCommandSource) connection.getSuggestionsProvider();
	}

	@Override
	public CompletableFuture<JsonObject> suggest(final String command, final int cursor, final int limit, final int offset) {
		return onClient(() -> CommandAnalysis.suggest(dispatcher(), source(), command, cursor, limit, offset)).thenCompose(f -> f);
	}

	@Override
	public CompletableFuture<JsonObject> check(final String command) {
		return onClient(() -> {
			CommandDispatcher<FabricClientCommandSource> dispatcher = dispatcher();
			FabricClientCommandSource source = source();
			CommandAnalysis.Checked<FabricClientCommandSource> checked = CommandAnalysis.check(dispatcher, source, command);
			if (!checked.ok()) {
				JsonObject result = new JsonObject();
				result.addProperty("ok", false);
				result.add("error", CommandAnalysis.describeError(dispatcher, source, command, checked.error()));
				return result;
			}
			return CommandAnalysis.describeSuccess(checked);
		});
	}

	@Override
	public CompletableFuture<JsonObject> run(final String command) {
		return onClient(() -> {
			CommandDispatcher<FabricClientCommandSource> dispatcher = dispatcher();
			FabricClientCommandSource source = source();
			CommandAnalysis.Checked<FabricClientCommandSource> checked = CommandAnalysis.check(dispatcher, source, command);
			JsonObject result = new JsonObject();
			if (!checked.ok()) {
				result.addProperty("ok", false);
				result.addProperty("executed", false);
				result.add("error", CommandAnalysis.describeError(dispatcher, source, command, checked.error()));
				return result;
			}
			ChatCapture capture = ChatCapture.begin();
			try {
				int value = dispatcher.execute(checked.parse());
				result.addProperty("ok", !capture.hasError());
				result.addProperty("result_value", value);
			} catch (CommandSyntaxException e) {
				result.addProperty("ok", false);
				result.add("error", CommandAnalysis.describeError(dispatcher, source, command, e));
			} catch (RuntimeException e) {
				Tilde.LOGGER.warn("[AI] client command threw", e);
				JsonObject error = new JsonObject();
				error.addProperty("message", String.valueOf(e.getMessage()));
				result.addProperty("ok", false);
				result.add("error", error);
			} finally {
				capture.end();
			}
			result.addProperty("executed", true);
			result.add("feedback", capture.messages());
			return result;
		});
	}

	@Override
	public CompletableFuture<JsonObject> panelDebug(final JsonObject request) {
		return onClient(() -> PanelDebug.handle(request)).thenCompose(f -> f);
	}
}
