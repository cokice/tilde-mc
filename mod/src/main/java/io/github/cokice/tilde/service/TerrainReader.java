package io.github.cokice.tilde.service;

import io.github.cokice.tilde.service.TerrainSnapshot.Cell;
import io.github.cokice.tilde.service.TerrainSnapshot.Surface;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap.Types;

/** Server-thread only. Resolve already-present chunks once and never fall back to a Level lookup. */
final class TerrainReader implements TerrainSnapshot.Reader {
	private static final int MAX_TRUNK_DESCENT = 64;
	private final LevelChunk[][] chunks;
	private final int firstX;
	private final int firstZ;
	private final boolean detail;
	private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

	TerrainReader(final ServerLevel level, final TerrainQuery query) {
		int r = query.radius();
		this.detail = query.detail();
		this.firstX = (query.x() - r) >> 4;
		this.firstZ = (query.z() - r) >> 4;
		int lastX = (query.x() + r) >> 4;
		int lastZ = (query.z() + r) >> 4;
		this.chunks = new LevelChunk[lastZ - firstZ + 1][lastX - firstX + 1];
		for (int z = firstZ; z <= lastZ; z++) {
			for (int x = firstX; x <= lastX; x++) {
				LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
				// ChunkAccess.getHeight would prime a missing map by scanning the chunk.
				if (chunk != null && chunk.hasPrimedHeightmap(Types.MOTION_BLOCKING_NO_LEAVES)
					&& chunk.hasPrimedHeightmap(Types.MOTION_BLOCKING) && chunk.hasPrimedHeightmap(Types.OCEAN_FLOOR)) {
					chunks[z - firstZ][x - firstX] = chunk;
				}
			}
		}
	}

	@Override
	public Cell read(final int x, final int z, final boolean mapPoint) {
		LevelChunk chunk = chunks[(z >> 4) - firstZ][(x >> 4) - firstX];
		if (chunk == null) {
			return Cell.UNKNOWN;
		}
		// Chunk heights are inclusive block Y, unlike the world's first-free Y.
		int y = chunk.getHeight(Types.MOTION_BLOCKING_NO_LEAVES, x, z);
		if (y < chunk.getMinY()) {
			return Cell.EMPTY;
		}
		int top = chunk.getHeight(Types.MOTION_BLOCKING, x, z);
		BlockState ground = chunk.getBlockState(cursor.set(x, y, z));
		boolean trunk = false;
		if (ground.is(BlockTags.LOGS)) {
			// NO_LEAVES still sees trunks and branches. Only follow those columns, across air gaps too.
			int bottom = Math.max(chunk.getMinY(), y - MAX_TRUNK_DESCENT);
			do {
				if (y <= bottom) {
					return Cell.EMPTY;
				}
				trunk = ground.is(BlockTags.LOGS);
				ground = chunk.getBlockState(cursor.set(x, --y, z));
			} while (ground.is(BlockTags.LOGS) || ground.is(BlockTags.LEAVES)
				|| !Types.MOTION_BLOCKING_NO_LEAVES.isOpaque().test(ground));
		}
		int canopy = Math.max(0, top - y);
		boolean dry = ground.getFluidState().isEmpty();
		boolean water = !dry && ground.getFluidState().is(FluidTags.WATER);
		int depth = 0;
		if (water) {
			// A branch over water can hide the bottom from OCEAN_FLOOR.
			int floor = chunk.getHeight(Types.OCEAN_FLOOR, x, z);
			depth = floor < y && floor >= chunk.getMinY() ? y - floor : -1;
		}
		Surface surface = water ? Surface.WATER : canopy > 0 ? Surface.TREE : classify(ground);
		String block = "";
		String biome = "";
		if (mapPoint) {
			BlockState visible = surface == Surface.TREE ? chunk.getBlockState(cursor.set(x, top, z)) : ground;
			block = BuiltInRegistries.BLOCK.getKey(visible.getBlock()).toString();
			if (detail) {
				biome = chunk.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z)).getRegisteredName();
			}
		}
		return new Cell(surface, y, depth, canopy, trunk, dry, block, biome);
	}

	private static Surface classify(final BlockState state) {
		if (state.is(BlockTags.GRASS_BLOCKS) || state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.PALE_MOSS_BLOCK)) {
			return Surface.GRASS;
		}
		if (state.is(BlockTags.SAND)) {
			return Surface.SAND;
		}
		if (state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(Blocks.CALCITE) || state.is(Blocks.DRIPSTONE_BLOCK)
			|| state.is(Blocks.END_STONE) || state.is(Blocks.BEDROCK)) {
			return Surface.ROCK;
		}
		return Surface.OTHER;
	}
}
