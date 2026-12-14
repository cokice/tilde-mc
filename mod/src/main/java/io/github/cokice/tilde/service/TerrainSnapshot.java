package io.github.cokice.tilde.service;

import org.jspecify.annotations.Nullable;

/** Detached column data. No world, chunk, entity or registry objects cross the server thread boundary. */
record TerrainSnapshot(TerrainQuery query, String dimension, int playerX, int playerY, int playerZ,
		int[] offsets, Cell[][] samples, Cell @Nullable [][] land) {
	enum Surface {
		GRASS('G', "草"), WATER('W', "水"), TREE('T', "树"), ROCK('R', "石头"),
		SAND('S', "沙"), OTHER('.', "其他"), UNLOADED('?', "未加载");

		final char symbol;
		final String label;

		Surface(final char symbol, final String label) {
			this.symbol = symbol;
			this.label = label;
		}
	}

	/** y is the ground block (water surface for water). Negative depth means the bottom is obscured. */
	record Cell(Surface surface, int y, int depth, int canopy, boolean trunk, boolean dry, String block, String biome) {
		static final int NO_HEIGHT = Integer.MIN_VALUE;
		static final Cell UNKNOWN = new Cell(Surface.UNLOADED, NO_HEIGHT, 0, 0, false, false, "", "");
		static final Cell EMPTY = new Cell(Surface.OTHER, NO_HEIGHT, 0, 0, false, false, "", "");

		boolean known() {
			return y != NO_HEIGHT;
		}
	}

	@FunctionalInterface
	interface Reader {
		Cell read(int x, int z, boolean mapPoint);
	}

	static TerrainSnapshot capture(final TerrainQuery query, final String dimension, final int px, final int py,
			final int pz, final Reader reader) {
		int[] offsets = query.offsets();
		Cell[][] samples = new Cell[offsets.length][offsets.length];
		int r = query.radius();
		Cell[][] land = query.site() == null ? null : new Cell[2 * r + 1][2 * r + 1];
		for (int z = 0; z < offsets.length; z++) {
			for (int x = 0; x < offsets.length; x++) {
				Cell cell = reader.read(query.x() + offsets[x], query.z() + offsets[z], true);
				samples[z][x] = cell;
				if (land != null) {
					land[r + offsets[z]][r + offsets[x]] = cell;
				}
			}
		}
		// Site footprints must include narrow streams and unloaded chunks between map samples.
		if (land != null) {
			for (int z = 0; z < land.length; z++) {
				for (int x = 0; x < land.length; x++) {
					if (land[z][x] == null) {
						land[z][x] = reader.read(query.x() - r + x, query.z() - r + z, false);
					}
				}
			}
		}
		return new TerrainSnapshot(query, dimension, px, py, pz, offsets, samples, land);
	}
}
