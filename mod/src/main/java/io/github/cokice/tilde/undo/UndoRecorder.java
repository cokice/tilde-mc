package io.github.cokice.tilde.undo;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.clock.PackedClockStates;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Captures synchronous changes during one command, including functions and execute subcommands.
 */
public final class UndoRecorder {
	private static final ThreadLocal<UndoRecorder> ACTIVE = new ThreadLocal<>();

	private final int limit;
	private final Map<Key, Snapshot.Entry> entries = new LinkedHashMap<>();
	private final Map<ServerPlayer, List<ItemStack>> inventories = new LinkedHashMap<>();
	private final Map<UUID, Entity> spawned = new LinkedHashMap<>();
	private final PackedClockStates clocks;
	private final Snapshot.Weather weather;
	private boolean overflow;

	private UndoRecorder(final MinecraftServer server, final int limit) {
		this.limit = limit;
		this.clocks = server.clockManager().packState();
		this.weather = Snapshot.Weather.capture(server.getWeatherData());
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			this.inventories.put(player, InventoryChange.capture(player));
		}
	}

	public static UndoRecorder begin(final MinecraftServer server, final int limit) {
		UndoRecorder recorder = new UndoRecorder(server, limit);
		ACTIVE.set(recorder);
		return recorder;
	}

	public void end() {
		if (ACTIVE.get() == this) {
			ACTIVE.remove();
		}
	}

	public static void spawned(final Entity entity) {
		UndoRecorder recorder = ACTIVE.get();
		if (recorder == null || recorder.overflow || entity instanceof Player) {
			return;
		}
		if (recorder.spawned.size() >= recorder.limit) {
			recorder.overflow = true;
		} else {
			recorder.spawned.put(entity.getUUID(), entity);
		}
	}

	/** Called from the Level mixin before a block is replaced. */
	public static void beforeSetBlock(final Level level, final BlockPos pos, final BlockState replacement) {
		UndoRecorder recorder = ACTIVE.get();
		if (recorder == null || !(level instanceof ServerLevel serverLevel)) {
			return;
		}
		Key key = new Key(serverLevel.dimension(), pos.asLong());
		if (recorder.overflow || recorder.entries.containsKey(key)) {
			return;
		}
		BlockState state = serverLevel.getBlockState(pos);
		if (state == replacement && !state.hasBlockEntity()) {
			return;
		}
		if (recorder.entries.size() >= recorder.limit) {
			recorder.overflow = true;
			return;
		}
		BlockPos immutable = pos.immutable();
		BlockEntity blockEntity = serverLevel.getBlockEntity(immutable);
		CompoundTag tag = blockEntity == null ? null : blockEntity.saveWithFullMetadata(serverLevel.registryAccess());
		recorder.entries.put(key, new Snapshot.Entry(serverLevel.dimension(), immutable, state, tag));
	}

	public int changedBlocks() {
		return this.entries.size();
	}

	public boolean overflow() {
		return this.overflow;
	}

	public Snapshot toSnapshot(final MinecraftServer server, final String id, final String command, final @Nullable ServerPlayer owner) {
		var changes = this.inventories.entrySet().stream().map(entry -> InventoryChange.between(entry.getKey(), entry.getValue()))
			.filter(change -> !change.slots().isEmpty()).toList();
		// /give briefly spawns a fake item for its pickup animation even when all items fit.
		List<UUID> entities = this.spawned.values().stream().filter(Entity::isAlive)
			.filter(entity -> !(entity instanceof ItemEntity item && item.getAge() == 5999 && item.hasPickUpDelay()))
			.map(Entity::getUUID).toList();
		var now = server.clockManager().packState().clocks();
		var times = this.clocks.clocks().entrySet().stream().filter(entry -> !entry.getValue().equals(now.get(entry.getKey())))
			.map(entry -> new Snapshot.ClockChange(entry.getKey(), entry.getValue(), now.get(entry.getKey()))).toList();
		boolean sameWeather = this.weather.equals(Snapshot.Weather.capture(server.getWeatherData()));
		return new Snapshot(id, command, owner == null ? null : owner.getUUID(), List.copyOf(this.entries.values()),
			changes, entities, times, sameWeather ? null : this.weather);
	}

	private record Key(ResourceKey<Level> dimension, long pos) {
	}
}
