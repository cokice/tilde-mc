package io.github.cokice.tilde.service;

import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.cokice.tilde.BridgeConfig;
import io.github.cokice.tilde.BridgeException;
import io.github.cokice.tilde.ClientHooks;
import io.github.cokice.tilde.Tilde;
import io.github.cokice.tilde.capture.FeedbackCapture;
import io.github.cokice.tilde.undo.Snapshot;
import io.github.cokice.tilde.undo.UndoManager;
import io.github.cokice.tilde.undo.UndoRecorder;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.CommandResultCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.execution.ExecutionContext;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

public final class CommandService {
	/** Root commands the AI may not run itself: /ai would let it change its own settings or answer its own confirmations. */
	private static final List<String> BLOCKED_ROOTS = List.of("ai");

	private final Tilde bridge;

	public CommandService(final Tilde bridge) {
		this.bridge = bridge;
	}

	/** Who a command runs as: the only online player by default, a named player, or "console". */
	public record Executor(CommandSourceStack source, @Nullable ServerPlayer player, String label) {
	}

	public static Executor resolveExecutor(final MinecraftServer server, final @Nullable String as) {
		if ("console".equals(as)) {
			return new Executor(server.createCommandSourceStack(), null, "console");
		}
		List<ServerPlayer> players = server.getPlayerList().getPlayers();
		ServerPlayer player;
		if (as == null || as.isEmpty()) {
			if (players.isEmpty()) {
				return new Executor(server.createCommandSourceStack(), null, "console");
			}
			if (players.size() > 1) {
				throw new BridgeException("ambiguous_player", "More than one player is online; pass \"as\": \"<player name>\" or \"console\"");
			}
			player = players.getFirst();
		} else {
			player = server.getPlayerList().getPlayerByName(as);
			if (player == null) {
				throw new BridgeException("unknown_player", "Player '" + as + "' is not online");
			}
		}
		return new Executor(player.createCommandSourceStack(), player, player.getPlainTextName());
	}

	private boolean routeToClient(final MinecraftServer server, final String command, final String side) {
		switch (side) {
			case "server":
				return false;
			case "client":
				if (ClientHooks.Holder.get() == null) {
					throw new BridgeException("no_client", "Client commands are only available in single player / on a client");
				}
				return true;
			case "auto":
				String root = CommandAnalysis.rootLiteral(command);
				if (server.getCommands().getDispatcher().getRoot().getChild(root) != null) {
					return false;
				}
				ClientHooks hooks = ClientHooks.Holder.get();
				return hooks != null && hooks.hasClientCommand(root);
			default:
				throw new BridgeException("bad_request", "'side' must be auto, server or client");
		}
	}

	public CompletableFuture<JsonObject> suggest(final String rawCommand, final int cursor, final @Nullable String as, final String side, final int limit, final int offset) {
		// A trailing space asks Brigadier for the NEXT argument. Only check/run trim both ends.
		String command = Commands.trimOptionalPrefix(rawCommand.stripLeading());
		return this.bridge.onServer(server -> {
			if (this.routeToClient(server, command, side)) {
				return ClientHooks.Holder.get().suggest(command, cursor, limit, offset).thenApply(r -> tag(r, "client", "client"));
			}
			Executor executor = resolveExecutor(server, as);
			CommandDispatcher<CommandSourceStack> dispatcher = server.getCommands().getDispatcher();
			return CommandAnalysis.suggest(dispatcher, executor.source(), command, cursor, limit, offset).thenApply(r -> tag(r, "server", executor.label()));
		}).thenCompose(f -> f);
	}

	public CompletableFuture<JsonObject> check(final String rawCommand, final @Nullable String as, final String side) {
		String command = CommandAnalysis.normalize(rawCommand);
		return this.bridge.onServer(server -> {
			if (this.routeToClient(server, command, side)) {
				return ClientHooks.Holder.get().check(command).thenApply(r -> tag(r, "client", "client"));
			}
			Executor executor = resolveExecutor(server, as);
			return CompletableFuture.completedFuture(tag(checkOnServer(server, executor, command), "server", executor.label()));
		}).thenCompose(f -> f);
	}

	private static JsonObject checkOnServer(final MinecraftServer server, final Executor executor, final String command) {
		CommandDispatcher<CommandSourceStack> dispatcher = server.getCommands().getDispatcher();
		CommandAnalysis.Checked<CommandSourceStack> checked = CommandAnalysis.check(dispatcher, executor.source(), command);
		if (!checked.ok()) {
			JsonObject result = new JsonObject();
			result.addProperty("ok", false);
			result.add("error", describeServerError(server, dispatcher, executor.source(), command, checked.error()));
			return result;
		}
		return CommandAnalysis.describeSuccess(checked);
	}

	public CompletableFuture<JsonObject> run(final String rawCommand, final @Nullable String as, final String side, final @Nullable String reason) {
		return this.run(rawCommand, as, side, reason, Feedback.TEE);
	}

	/** What the player sees of a command's feedback; it is always captured for the caller. */
	public enum Feedback {
		/** Command feedback is copied into the player's chat (config tee_feedback_to_player). */
		TEE,
		/** Command feedback is not copied; messages sent straight to the player (tellraw, WorldEdit) still arrive. */
		NO_TEE,
		/** Nothing reaches the player (the assistant's own bookkeeping commands such as //size). */
		SILENT
	}

	public CompletableFuture<JsonObject> run(final String rawCommand, final @Nullable String as, final String side, final @Nullable String reason, final Feedback feedback) {
		BridgeConfig config = this.bridge.config();
		String command = CommandAnalysis.normalize(rawCommand);
		return this.bridge.onServer(server -> {
			if (this.routeToClient(server, command, side)) {
				Tilde.LOGGER.info("[AI] client command: /{}{}", command, reason == null ? "" : "  (" + reason + ")");
				return ClientHooks.Holder.get().run(command).thenApply(r -> tag(r, "client", "client"));
			}
			Executor executor = resolveExecutor(server, as);
			return CompletableFuture.completedFuture(tag(this.runOnServer(server, executor, command, reason, feedback), "server", executor.label()));
		}).thenCompose(f -> f);
	}

	private JsonObject runOnServer(final MinecraftServer server, final Executor executor, final String command, final @Nullable String reason, final Feedback feedback) {
		CommandDispatcher<CommandSourceStack> dispatcher = server.getCommands().getDispatcher();
		BridgeConfig config = this.bridge.config();
		FeedbackCapture capture = FeedbackCapture.begin(executor.player(), feedback == Feedback.TEE, feedback == Feedback.SILENT);
		// Ordinary Brigadier commands signal the source callback, not the frame's explicit return callback.
		ResultHolder completion = new ResultHolder();
		CommandSourceStack source = executor.source().withSource(capture).withCallback(completion, CommandResultCallback::chain);
		try {
			CommandAnalysis.Checked<CommandSourceStack> checked = CommandAnalysis.check(dispatcher, source, command);
			if (!checked.ok()) {
				JsonObject result = new JsonObject();
				result.addProperty("ok", false);
				result.addProperty("executed", false);
				result.add("error", describeServerError(server, dispatcher, source, command, checked.error()));
				return result;
			}
			for (CommandContextBuilder<CommandSourceStack> context = checked.parse().getContext(); context != null; context = context.getChild()) {
				List<ParsedCommandNode<CommandSourceStack>> nodes = context.getNodes();
				if (!nodes.isEmpty() && BLOCKED_ROOTS.contains(nodes.getFirst().getNode().getName())) {
					throw new BridgeException("blocked", "/" + nodes.getFirst().getNode().getName() + " can only be used by the player", 403);
				}
			}

			Tilde.LOGGER.info("[AI] {} ran: /{}{}", executor.label(), command, reason == null ? "" : "  (" + reason + ")");
			ResultHolder holder = new ResultHolder();
			UndoManager undo = this.bridge.undo();
			java.util.Map<String, Integer> inventoryBefore = executor.player() == null ? null : InventoryDiff.snapshot(executor.player());
			UndoRecorder recorder = UndoRecorder.begin(server, config.maxRegionBlocks);
			String error = null;
			try {
				Commands.executeCommandInContext(
					source, context -> ExecutionContext.queueInitialCommandExecution(context, command, checked.chain(), source, holder)
				);
			} catch (Exception e) {
				Tilde.LOGGER.warn("[AI] command threw", e);
				error = e.getMessage() == null ? e.getClass().getName() : e.getMessage();
			} finally {
				recorder.end();
			}

			JsonObject result = new JsonObject();
			boolean ok = error == null && (holder.called ? holder.success : !capture.hasError());
			result.addProperty("ok", ok);
			result.addProperty("executed", true);
			if (inventoryBefore != null) {
				result.add("inventory_changes", InventoryDiff.diff(inventoryBefore, InventoryDiff.snapshot(executor.player())));
			}
			if (holder.called) {
				result.addProperty("result_value", holder.value);
			}
			result.add("feedback", capture.messages());
			if (error != null) {
				JsonObject errorJson = new JsonObject();
				errorJson.addProperty("message", error);
				result.add("error", errorJson);
			}
			result.addProperty("changed_blocks", recorder.changedBlocks());
			if (recorder.overflow()) {
				result.addProperty("undo_unavailable", "方块或新增实体超过 " + config.maxRegionBlocks + "，本次命令未保留撤销记录。");
			} else {
				Snapshot snapshot = recorder.toSnapshot(server, undo.nextId(), command, executor.player());
				if (!snapshot.isEmpty()) {
					undo.push(snapshot);
					result.addProperty("undo_id", snapshot.id());
					result.addProperty("changed_inventory_slots", snapshot.inventorySlots());
					result.addProperty("spawned_entities", snapshot.spawned().size());
					result.addProperty("time_changed", !snapshot.clocks().isEmpty());
					result.addProperty("weather_changed", snapshot.weather() != null);
				}
			}
			JsonObject parsed = CommandAnalysis.describeSuccess(checked);
			if (feedback == Feedback.NO_TEE) {
				result.add("root", parsed.get("root"));
				result.add("nodes", parsed.get("nodes"));
				if (completion.called && completion.success && !capture.hasError()) {
					result.addProperty("command_result", completion.value);
				}
			}
			if (parsed.has("warning")) {
				result.add("warning", parsed.get("warning"));
			}
			return result;
		} finally {
			capture.end();
		}
	}

	private static JsonObject describeServerError(
		final MinecraftServer server, final CommandDispatcher<CommandSourceStack> dispatcher, final CommandSourceStack source, final String command, final CommandSyntaxException error
	) {
		JsonObject json = CommandAnalysis.describeError(dispatcher, source, command, error);
		RegistryHints.refine(server.registryAccess(), command, json);
		return json;
	}

	private static JsonObject tag(final JsonObject result, final String side, final String as) {
		result.addProperty("side", side);
		result.addProperty("as", as);
		return result;
	}

	private static final class ResultHolder implements CommandResultCallback {
		boolean called;
		boolean success;
		int value;

		@Override
		public void onResult(final boolean success, final int result) {
			this.called = true;
			this.success = success;
			this.value = result;
		}
	}
}
