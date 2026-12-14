package io.github.cokice.tilde;

import com.google.gson.JsonObject;
import io.github.cokice.tilde.agent.AgentManager;
import io.github.cokice.tilde.agent.HttpAgent;
import io.github.cokice.tilde.agent.PanelChannel;
import io.github.cokice.tilde.command.AiCommand;
import io.github.cokice.tilde.dump.Dumper;
import io.github.cokice.tilde.http.BridgeHttpServer.Route;
import io.github.cokice.tilde.http.BridgeHttpServer;
import io.github.cokice.tilde.net.PanelPayloads;
import io.github.cokice.tilde.service.CommandService;
import io.github.cokice.tilde.service.ConfirmService;
import io.github.cokice.tilde.service.InspectService;
import io.github.cokice.tilde.service.ReloadService;
import io.github.cokice.tilde.undo.UndoManager;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class Tilde implements ModInitializer {
	public static final String MOD_ID = "tilde";
	public static final Logger LOGGER = LoggerFactory.getLogger("tilde");

	private static Tilde instance;

	private BridgeConfig config;
	private volatile @Nullable MinecraftServer server;
	private UndoManager undo;
	private final ConfirmService confirm = new ConfirmService(this);
	private AgentManager agent;
	private @Nullable BridgeHttpServer http;

	public static Tilde get() {
		return instance;
	}

	@Override
	public void onInitialize() {
		instance = this;
		this.config = BridgeConfig.load();
		this.undo = new UndoManager(this.config.undoHistory);
		this.agent = new AgentManager(this);
		ServerLifecycleEvents.SERVER_STARTED.register(this::onServerStarted);
		ServerLifecycleEvents.SERVER_STOPPING.register(this::onServerStopping);
		ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((server, resourceManager, success) -> {
			if (success) {
				this.dump(server);
			}
		});
		PayloadTypeRegistry.serverboundPlay().register(PanelPayloads.ToServer.TYPE, PanelPayloads.ToServer.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(PanelPayloads.ToClient.TYPE, PanelPayloads.ToClient.CODEC);
		PanelChannel.register();
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
			AiCommand.register(dispatcher);
		});
	}

	public BridgeConfig config() {
		return this.config;
	}

	public ConfirmService confirm() {
		return this.confirm;
	}

	public AgentManager agent() {
		return this.agent;
	}

	public UndoManager undo() {
		return this.undo;
	}

	/** Re-reads registries, names and the command tree into the assistant's search catalog. */
	public void dump(final MinecraftServer server) {
		try {
			Dumper.dumpAll(server);
		} catch (Exception e) {
			LOGGER.error("[tilde] dump failed", e);
		}
	}

	/**
	 * Runs the function on the server thread. Fails fast when no world is open. If the server only gets to the task
	 * after main_thread_timeout_ms (lag, pause), the task is dropped instead of running late: the caller has given up
	 * by then, and running it anyway would make a retry apply the same change twice.
	 */
	public <T> CompletableFuture<T> onServer(final Function<MinecraftServer, T> task) {
		MinecraftServer current = this.server;
		if (current == null) {
			throw new BridgeException("no_world", "No world is running", 503);
		}
		long startWithinMs = this.config.mainThreadTimeoutMs;
		long deadline = System.currentTimeMillis() + startWithinMs;
		return CompletableFuture.supplyAsync(() -> {
			if (System.currentTimeMillis() > deadline) {
				throw new BridgeException("timeout", "The game did not start this request within " + startWithinMs + " ms (lag or pause), so it was not executed; it is safe to retry", 504);
			}
			return task.apply(current);
		}, current);
	}

	/** How long callers wait for {@link #onServer}: the start deadline plus time for a task that started to finish. */
	public long awaitMs() {
		return this.config.mainThreadTimeoutMs + 3000L;
	}

	private void onServerStarted(final MinecraftServer server) {
		this.server = server;
		this.undo = new UndoManager(this.config.undoHistory);
		this.agent.reset();
		this.agent.refreshSkills();
		this.dump(server);
		if (this.config.testApi) {
			this.startHttp();
		}
	}

	private void onServerStopping(final MinecraftServer server) {
		this.agent.reset();
		this.stopHttp();
		this.undo.clear();
		this.server = null;
	}

	/** The local test interface; only started when {@code test_api} is on in the config. */
	private synchronized void startHttp() {
		this.stopHttp();
		CommandService commands = new CommandService(this);
		InspectService inspect = new InspectService(this);
		ReloadService reload = new ReloadService(this);
		long timeout = this.awaitMs();

		Map<String, Route> routes = new LinkedHashMap<>();
		routes.put("/health", new Route("GET", body -> this.onServer(this::health), timeout));
		routes.put("/suggest", new Route("POST", body -> commands.suggest(
			requireCommand(body), Json.getInt(body, "cursor", -1), Json.getString(body, "as", null), Json.getString(body, "side", "auto"),
			Json.getInt(body, "limit", 100), Json.getInt(body, "offset", 0)
		), timeout));
		routes.put("/check", new Route("POST", body -> commands.check(
			requireCommand(body), Json.getString(body, "as", null), Json.getString(body, "side", "auto")
		), timeout));
		routes.put("/run", new Route("POST", body -> commands.run(
			requireCommand(body), Json.getString(body, "as", null), Json.getString(body, "side", "auto"), Json.getString(body, "reason", null)
		), timeout));
		routes.put("/inspect", new Route("POST", inspect::inspect, timeout));
		routes.put("/reload_datapacks", new Route("POST", body -> reload.reload(), this.config.reloadTimeoutMs + 5000L));
		routes.put("/undo", new Route("POST", body -> {
			String id = Json.getString(body, "undo_id", null);
			if (id == null) {
				throw new BridgeException("bad_request", "'undo_id' is required");
			}
			return this.onServer(server -> this.undo.undo(server, id));
		}, timeout));
		routes.put("/search", new Route("POST", body -> CompletableFuture.completedFuture(this.agent.catalog().searchPage(body)), timeout));
		routes.put("/agent", new Route("POST", body -> HttpAgent.handle(this, body), 15L * 60 * 1000));
		routes.put("/tool", new Route("POST", body -> HttpAgent.tool(this, body), this.config.reloadTimeoutMs + 60_000L));
		if (FabricLoader.getInstance().isDevelopmentEnvironment()) {
			// Drives the AI panel for automated UI tests; only in the development environment.
			routes.put("/debug/panel", new Route("POST", body -> {
				ClientHooks hooks = ClientHooks.Holder.get();
				if (hooks == null) {
					throw new BridgeException("no_client", "No client in this process");
				}
				return hooks.panelDebug(body);
			}, 30_000L));
		}

		BridgeHttpServer http = new BridgeHttpServer(this, routes);
		try {
			http.start(this.config.port);
			this.http = http;
			LOGGER.info("[tilde] test interface listening on http://127.0.0.1:{}", this.config.port);
		} catch (Exception e) {
			LOGGER.error("[tilde] cannot listen on port {}; change 'port' in {}", this.config.port, BridgePaths.configFile(), e);
		}
	}

	private synchronized void stopHttp() {
		if (this.http != null) {
			this.http.stop();
			this.http = null;
		}
	}

	public boolean httpRunning() {
		return this.http != null;
	}

	private JsonObject health(final MinecraftServer server) {
		JsonObject json = new JsonObject();
		json.addProperty("ok", true);
		json.addProperty("permission_mode", this.config.permissionMode);
		json.addProperty("game_version", SharedConstants.getCurrentVersion().name());
		json.addProperty("mod_version", FabricLoader.getInstance().getModContainer(MOD_ID).map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("?"));
		json.addProperty("world", server.getWorldData().getLevelName());
		json.addProperty("world_dir", server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().toString());
		json.addProperty("dedicated_server", server.isDedicatedServer());
		json.addProperty("client_commands", ClientHooks.Holder.get() != null);
		json.add("players", Json.strings(server.getPlayerList().getPlayers().stream().map(ServerPlayer::getPlainTextName).toList()));
		return json;
	}

	private static String requireCommand(final JsonObject body) {
		return requireString(body, "command");
	}

	private static String requireString(final JsonObject body, final String key) {
		String value = Json.getString(body, key, null);
		if (value == null || value.isBlank()) {
			throw new BridgeException("bad_request", "'" + key + "' is required");
		}
		return value;
	}
}
