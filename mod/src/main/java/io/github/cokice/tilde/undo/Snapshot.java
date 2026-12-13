package io.github.cokice.tilde.undo;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

public record Snapshot(String id, String command, long createdAt, List<Entry> entries) {
	public record Entry(ResourceKey<Level> dimension, BlockPos pos, BlockState state, @Nullable CompoundTag blockEntity) {
	}
}
