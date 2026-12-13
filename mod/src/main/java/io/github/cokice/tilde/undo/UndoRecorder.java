package io.github.cokice.tilde.undo;

import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Records the previous state of every block changed through {@code Level.setBlock} while one AI command runs.
 * This covers setblock/fill/clone/place, functions and {@code execute ... run} without having to understand each command.
 */
public final class UndoRecorder {
	private static @Nullable UndoRecorder active;

	private final int limit;
	private final Map<Key, Snapshot.Entry> entries = new LinkedHashMap<>();
	private boolean overflow;

	private UndoRecorder(final int limit) {
		this.limit = limit;
	}

	public static UndoRecorder begin(final int limit) {
		UndoRecorder recorder = new UndoRecorder(limit);
		active = recorder;
		return recorder;
	}

	public void end() {
		if (active == this) {
			active = null;
		}
	}

	/** Called from the Level mixin before a block is replaced. */
	public static void beforeSetBlock(final Level level, final BlockPos pos) {
		UndoRecorder recorder = active;
		if (recorder == null || !(level instanceof ServerLevel serverLevel)) {
			return;
		}
		Key key = new Key(serverLevel.dimension(), pos.asLong());
		if (recorder.overflow || recorder.entries.containsKey(key)) {
			return;
		}
		if (recorder.entries.size() >= recorder.limit) {
			recorder.overflow = true;
			return;
		}
		BlockPos immutable = pos.immutable();
		BlockState state = serverLevel.getBlockState(immutable);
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

	public Snapshot toSnapshot(final String id, final String command) {
		return new Snapshot(id, command, System.currentTimeMillis(), this.entries.values().stream().toList());
	}

	private record Key(ResourceKey<Level> dimension, long pos) {
	}
}
