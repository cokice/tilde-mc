package io.github.cokice.tilde.undo;

import com.google.gson.JsonObject;
import io.github.cokice.tilde.BridgeException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.TagValueInput;
import org.jspecify.annotations.Nullable;

/** Keeps the most recent command snapshots in memory until the world closes. Server thread only. */
public final class UndoManager {
	/** Place silently: no neighbour updates, no drops, no onPlace side effects, so the restore is an exact copy. */
	private static final int RESTORE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;

	// Buttons from an earlier world must not refer to the first command of the next world.
	private static final AtomicInteger NEXT_ID = new AtomicInteger(ThreadLocalRandom.current().nextInt(1 << 20));
	private final Deque<Snapshot> history = new ArrayDeque<>();
	private final int capacity;

	public UndoManager(final int capacity) {
		this.capacity = Math.max(1, capacity);
	}

	public String nextId() {
		return "u" + Integer.toUnsignedString(NEXT_ID.incrementAndGet(), 36);
	}

	public void clear() {
		this.history.clear();
	}

	public void push(final Snapshot snapshot) {
		this.history.addFirst(snapshot);
		while (this.history.size() > this.capacity) {
			this.history.removeLast();
		}
	}

	public JsonObject undo(final MinecraftServer server, final String id) {
		return this.undo(server, id, null);
	}

	public JsonObject undo(final MinecraftServer server, final String id, final @Nullable ServerPlayer requester) {
		Snapshot snapshot = this.history.stream()
			.filter(s -> s.id().equals(id) && (requester == null || requester.getUUID().equals(s.owner())))
			.findFirst()
			.orElseThrow(() -> new BridgeException("unknown_undo_id", "没有可用的撤销记录 " + id + "（只保留最近 " + this.capacity + " 次，退出世界后不能撤销）"));

		int removed = 0;
		for (UUID uuid : snapshot.spawned().reversed()) {
			Entity entity = server.overworld().getEntityInAnyDimension(uuid);
			if (entity != null && entity.isAlive() && !(entity instanceof Player)) {
				entity.discard();
				removed++;
			}
		}
		List<Snapshot.Entry> entries = snapshot.entries();
		int restored = 0;
		// Reverse order so that a block changed twice ends at its earliest recorded state.
		for (int i = entries.size() - 1; i >= 0; i--) {
			Snapshot.Entry entry = entries.get(i);
			ServerLevel level = server.getLevel(entry.dimension());
			if (level == null) {
				continue;
			}
			BlockPos pos = entry.pos();
			level.setBlock(pos, entry.state(), RESTORE_FLAGS);
			if (entry.blockEntity() != null) {
				BlockEntity blockEntity = level.getBlockEntity(pos);
				if (blockEntity != null) {
					blockEntity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), entry.blockEntity()));
					blockEntity.setChanged();
					level.sendBlockUpdated(pos, entry.state(), entry.state(), Block.UPDATE_CLIENTS);
				}
			}
			restored++;
		}
		int slots = 0;
		for (InventoryChange change : snapshot.inventories()) {
			ServerPlayer player = server.getPlayerList().getPlayer(change.playerId());
			if (player != null && change.restore(player)) {
				slots += change.slots().size();
			}
		}
		for (Snapshot.ClockChange clock : snapshot.clocks()) {
			clock.restore(server.clockManager());
		}
		if (snapshot.weather() != null) {
			snapshot.weather().restore(server.getWeatherData());
		}
		this.history.remove(snapshot);

		JsonObject result = new JsonObject();
		result.addProperty("ok", true);
		result.addProperty("undo_id", id);
		result.addProperty("command", snapshot.command());
		result.addProperty("restored_blocks", restored);
		result.addProperty("restored_inventory_slots", slots);
		result.addProperty("removed_entities", removed);
		result.addProperty("restored_time", !snapshot.clocks().isEmpty());
		result.addProperty("restored_weather", snapshot.weather() != null);
		result.addProperty("skipped_blocks", entries.size() - restored);
		result.addProperty("skipped_inventory_slots", snapshot.inventorySlots() - slots);
		result.addProperty("missing_entities", snapshot.spawned().size() - removed);
		boolean partial = restored != entries.size() || slots != snapshot.inventorySlots() || removed != snapshot.spawned().size();
		result.addProperty("partial", partial);
		return result;
	}
}
