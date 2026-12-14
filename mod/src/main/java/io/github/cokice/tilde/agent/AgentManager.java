package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.BridgePaths;
import io.github.cokice.tilde.Tilde;
import io.github.cokice.tilde.service.LookTarget;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

/** Owns the per-player conversations, the agent threads and the search catalog. */
public final class AgentManager {
	private static final Pattern PROMPT_FIELD = Pattern.compile("\\{([a-z_]+)\\}");
	private final Tilde bridge;
	private final Catalog catalog = new Catalog();
	private final RecipeBook recipes = new RecipeBook();
	private final String installedMods = InstalledMods.promptSection();
	private volatile InstalledSkills skills = InstalledSkills.EMPTY;
	private final DeepSeekClient client;
	private final JsonArray toolSpecs;
	private final String promptTemplate;
	private final Map<String, AgentSession> sessions = new ConcurrentHashMap<>();
	private final ExecutorService threads;
	private final MemoryStore memory = new MemoryStore(BridgePaths.root().resolve("memory"));
	private final UsageStore usage = new UsageStore(BridgePaths.root().resolve("usage.json"));
	/** Last known DeepSeek balance ("¥23.50"), refreshed in the background; null until known. */
	private volatile @Nullable String balance;
	private volatile @Nullable String worldKey;

	public AgentManager(final Tilde bridge) {
		this.bridge = bridge;
		this.client = new DeepSeekClient(bridge.config());
		this.toolSpecs = loadToolSpecs();
		this.promptTemplate = resource("system_prompt.txt");
		AtomicInteger counter = new AtomicInteger();
		this.threads = Executors.newCachedThreadPool(r -> {
			Thread thread = new Thread(r, "ai-agent-" + counter.incrementAndGet());
			thread.setDaemon(true);
			return thread;
		});
	}

	/** Undo actions for memory changes the assistant made, by short token (newest kept). */
	private final java.util.LinkedHashMap<String, Runnable> memoryUndo = new java.util.LinkedHashMap<>();
	private int memoryUndoCounter;

	/** Registers how to undo a memory change; returns the token for the [撤销] button. */
	public synchronized String registerMemoryUndo(final Runnable undo) {
		String token = "m" + (++this.memoryUndoCounter);
		this.memoryUndo.put(token, undo);
		while (this.memoryUndo.size() > 50) {
			this.memoryUndo.remove(this.memoryUndo.keySet().iterator().next());
		}
		return token;
	}

	/** Runs and forgets the undo for a token; false when unknown (already undone or too old). */
	public synchronized boolean undoMemory(final String token) {
		Runnable undo = this.memoryUndo.remove(token);
		if (undo == null) {
			return false;
		}
		undo.run();
		return true;
	}

	public UsageStore usage() {
		return this.usage;
	}

	public @Nullable String balance() {
		return this.balance;
	}

	/** Fetches the balance in the background, then runs {@code then} (e.g. to update the player's panel). */
	public void refreshBalance(final Runnable then) {
		java.util.concurrent.CompletableFuture.runAsync(() -> {
			String latest = this.client.balance();
			if (latest != null) {
				this.balance = latest;
			}
			then.run();
		}, this.threads);
	}

	public MemoryStore memory() {
		return this.memory;
	}

	/** Places are remembered per world; the key is the world's folder name. */
	public String worldKey() {
		String key = this.worldKey;
		if (key == null) {
			try {
				key = this.bridge.onServer(server -> server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString())
					.get(this.bridge.awaitMs(), TimeUnit.MILLISECONDS);
			} catch (Exception e) {
				return "world";
			}
			this.worldKey = key;
		}
		return key;
	}

	public RecipeBook recipes() {
		return this.recipes;
	}

	public Catalog catalog() {
		return this.catalog;
	}

	/** Publish the lookup table and the stable prompt prefix together at world start or explicit refresh. */
	public void refreshSkills() {
		this.skills = InstalledSkills.scan(BridgePaths.skillsDirectory(), FabricLoader.getInstance()::isModLoaded);
	}

	InstalledSkills skills() {
		return this.skills;
	}

	/** Called when a world starts: conversations belong to one world session. */
	public void reset() {
		this.sessions.keySet().forEach(this::stop);
		this.sessions.clear();
		this.worldKey = null;
	}

	public boolean isBusy(final String key) {
		AgentSession session = this.sessions.get(key);
		return session != null && session.busy.get();
	}

	/**
	 * Starts handling one request on an agent thread. {@code player} is who the commands run as (null = console);
	 * returns false when that conversation is still busy.
	 */
	public boolean submit(final String key, final @Nullable String player, final String text, final ToolRunner.Confirmer confirmer, final AgentSession.Output out) {
		return this.submit(key, player, text, confirmer, out, null);
	}

	static ConversationStore conversations(final ServerPlayer player) {
		String world = player.level().getServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString();
		return new ConversationStore(BridgePaths.root().resolve("memory/conversations"), world, player.getUUID());
	}

	public boolean submitPlayer(final ServerPlayer player, final String text, final ToolRunner.Confirmer confirmer, final AgentSession.Output out) {
		String name = player.getPlainTextName();
		return this.submit(name, name, text, confirmer, out, conversations(player));
	}

	private boolean submit(final String key, final @Nullable String player, final String text, final ToolRunner.Confirmer confirmer,
		final AgentSession.Output out, final @Nullable ConversationStore saved) {
		AgentSession session = this.sessions.computeIfAbsent(key, k -> new AgentSession(this.bridge, this.client, new ToolRunner(this.bridge, this, player, confirmer)));
		if (!session.busy.compareAndSet(false, true)) {
			return false;
		}
		session.cancelled.set(false);
		// Sample before queueing work or opening the conversation file. The player may look away immediately.
		CompletableFuture<String> live = this.liveState(player);
		this.threads.submit(() -> {
			session.worker = Thread.currentThread();
			// Created here, not on the caller's thread: worldKey() waits for the server thread, which may be the caller.
			AgentSession.Output logged = new ConversationLog(out, player == null ? key : player, this.worldKey(), text, saved);
			try {
				if (saved != null) {
					session.restore(saved);
				}
				String state = live.join();
				String message = state == null ? text
					: text + "\n\n（系统附注：发这条消息时的实时状态。之前对话里的背包、位置等信息可能已经过时，以这里和新的 inspect 为准）\n" + state;
				Usage used = session.handle(message, this.systemPrompt(player), this.toolSpecs, confirmer, logged);
				this.usage.add(used);
				if (player != null) {
					this.refreshBalance(() -> PanelChannel.sendState(this.bridge, player));
				}
			} catch (RuntimeException e) {
				Tilde.LOGGER.error("[AI] request failed", e);
				logged.error("内部错误：" + e);
			} finally {
				session.worker = null;
				Thread.interrupted();
				session.busy.set(false);
			}
		});
		return true;
	}

	public boolean stop(final String key) {
		AgentSession session = this.sessions.get(key);
		if (session == null || !session.busy.get()) {
			return false;
		}
		session.cancelled.set(true);
		// Interrupts a DeepSeek request that is still waiting; the session then reports "已停止".
		Thread worker = session.worker;
		if (worker != null) {
			worker.interrupt();
		}
		return true;
	}

	public List<String> lastUndoIds(final String key) {
		AgentSession session = this.sessions.get(key);
		return session == null ? List.of() : List.copyOf(session.lastUndoIds);
	}

	public void forget(final String key) {
		AgentSession session = this.sessions.get(key);
		if (session != null && !this.isBusy(key)) {
			session.reset();
		}
	}

	public boolean forgetPlayer(final ServerPlayer player) {
		String key = player.getPlainTextName();
		if (this.isBusy(key)) {
			return false;
		}
		try {
			conversations(player).clear();
			this.forget(key);
			JsonObject event = new JsonObject();
			event.addProperty("type", "cleared");
			PanelChannel.send(player, event);
			return true;
		} catch (IOException e) {
			Tilde.LOGGER.warn("[AI] failed to clear saved conversation", e);
			return false;
		}
	}

	/**
	 * A short snapshot of the player taken when the message is sent. The player changes the world between messages
	 * (e.g. /clear), and the model otherwise trusts what earlier tool results said.
	 */
	private CompletableFuture<String> liveState(final @Nullable String player) {
		if (player == null) {
			return CompletableFuture.completedFuture(null);
		}
		try {
			return this.bridge.onServer(server -> {
				ServerPlayer p = server.getPlayerList().getPlayerByName(player);
				if (p == null) {
					return null;
				}
				Inventory inventory = p.getInventory();
				int used = 0;
				for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) {
					used += inventory.getItem(i).isEmpty() ? 0 : 1;
				}
				List<String> worn = new ArrayList<>();
				for (EquipmentSlot slot : List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND)) {
					ItemStack stack = p.getItemBySlot(slot);
					if (!stack.isEmpty()) {
						worn.add(slot.getName() + "=" + BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath());
					}
				}
				ItemStack hand = p.getMainHandItem();
				return String.format(
					"位置 %d %d %d（%s），%s模式，生命 %.0f/%.0f，饥饿 %d/20；背包 %d/36 格有东西；手持 %s；穿戴 %s",
					p.getBlockX(), p.getBlockY(), p.getBlockZ(), p.level().dimension().identifier().getPath(),
					p.gameMode().getName(), p.getHealth(), p.getMaxHealth(), p.getFoodData().getFoodLevel(), used,
					hand.isEmpty() ? "空" : BuiltInRegistries.ITEM.getKey(hand.getItem()).getPath() + " x" + hand.getCount(),
					worn.isEmpty() ? "无" : String.join(", ", worn)) + "；准星目标：" + LookTarget.describe(p);
			}).orTimeout(5, TimeUnit.SECONDS).exceptionally(error -> {
				Tilde.LOGGER.warn("[AI] cannot read player state", error);
				return null;
			});
		} catch (RuntimeException e) {
			return CompletableFuture.completedFuture(null);
		}
	}

	private String systemPrompt(final @Nullable String player) {
		String world = "?";
		String players = "?";
		try {
			JsonObject info = this.bridge.onServer(server -> {
				JsonObject json = new JsonObject();
				json.addProperty("world", server.getWorldData().getLevelName());
				json.addProperty("players", String.join(", ", server.getPlayerList().getPlayers().stream().map(ServerPlayer::getPlainTextName).toList()));
				return json;
			}).get();
			world = info.get("world").getAsString();
			players = info.get("players").getAsString();
		} catch (Exception ignored) {
		}
		String version = SharedConstants.getCurrentVersion().name();
		return renderPrompt(this.promptTemplate, Map.of(
			"game_version", version,
			"mods", this.installedMods.strip(),
			"skills", this.skills.promptSection(),
			"player", player == null ? "（控制台）" : player,
			"world", world,
			"players", players.isEmpty() ? "无" : players,
			"memory", this.memory.promptSection(this.worldKey(), version)));
	}

	/** Only expand fields in the template. A card containing "{memory}" must stay literal. */
	static String renderPrompt(final String template, final Map<String, String> fields) {
		return PROMPT_FIELD.matcher(template).replaceAll(match ->
			Matcher.quoteReplacement(fields.getOrDefault(match.group(1), match.group())));
	}

	private static JsonArray loadToolSpecs() {
		JsonArray specs = new JsonArray();
		for (var tool : JsonParser.parseString(resource("tools.json")).getAsJsonArray()) {
			JsonObject wrapped = new JsonObject();
			wrapped.addProperty("type", "function");
			wrapped.add("function", tool);
			specs.add(wrapped);
		}
		return specs;
	}

	static String resource(final String name) {
		try (InputStream in = AgentManager.class.getResourceAsStream("/tilde/" + name)) {
			if (in == null) {
				throw new IllegalStateException("missing resource tilde/" + name);
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}
}
