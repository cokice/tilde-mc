package io.github.cokice.tilde.service;

import static io.github.cokice.tilde.service.TerrainAnalysis.numbers;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.cokice.tilde.service.TerrainSnapshot.Cell;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Search the full height field only when an exact footprint was requested. */
final class TerrainSites {
	private TerrainSites() {
	}

	private record Plot(int x, int z, int relief, int cover, double distance, double score) {
	}

	static JsonArray find(final TerrainSnapshot snapshot) {
		int width = snapshot.query().site().width();
		int length = snapshot.query().site().length();
		Plot[][] plots = candidates(snapshot, width, length);
		Choice best = new Choice();
		for (boolean reverse : new boolean[] {false, true}) {
			sweep(plots, width, length, false, reverse, best);
			sweep(plots, length, width, true, reverse, best);
		}
		JsonArray result = new JsonArray();
		best.plots.stream().sorted(Comparator.comparingDouble(Plot::score))
			.forEach(plot -> result.add(describe(snapshot, plot, width, length)));
		return result;
	}

	/** Reduce each vertical strip once per northern edge. At most 193 columns per pass, even for huge sites. */
	private static Plot[][] candidates(final TerrainSnapshot s, final int width, final int length) {
		Cell[][] cells = s.land();
		int n = cells.length;
		Plot[][] plots = new Plot[n - length + 1][n - width + 1];
		int[] low = new int[n];
		int[] high = new int[n];
		int[] cover = new int[n];
		double originX = s.query().x() - s.query().radius() - s.playerX() + (width - 1) * 0.5;
		double originZ = s.query().z() - s.query().radius() - s.playerZ() + (length - 1) * 0.5;
		for (int z = 0; z < plots.length; z++) {
			for (int x = 0; x < n; x++) {
				low[x] = Integer.MAX_VALUE;
				high[x] = Integer.MIN_VALUE;
				cover[x] = 0;
				for (int j = z; j < z + length; j++) {
					Cell cell = cells[j][x];
					if (!cell.dry()) {
						cover[x] = -1;
						break;
					}
					low[x] = Math.min(low[x], cell.y());
					high[x] = Math.max(high[x], cell.y());
					cover[x] += cell.canopy() > 0 ? 1 : 0;
				}
			}
			next: for (int x = 0; x < plots[z].length; x++) {
				int min = Integer.MAX_VALUE;
				int max = Integer.MIN_VALUE;
				int trees = 0;
				for (int i = x; i < x + width; i++) {
					if (cover[i] < 0) {
						continue next;
					}
					min = Math.min(min, low[i]);
					max = Math.max(max, high[i]);
					trees += cover[i];
				}
				double distance = Math.hypot(originX + x, originZ + z);
				// Full tree cover costs two levels of relief. Distance only breaks ties within the search square.
				double score = (max - min) * width * length + 2 * trees + distance / 1024;
				plots[z][x] = new Plot(x, z, max - min, trees, distance, score);
			}
		}
		return plots;
	}

	private static Plot better(final Plot a, final Plot b) {
		return a == null || (b != null && b.score < a.score) ? b : a;
	}

	private static final class Choice {
		List<Plot> plots = List.of();
		double score;

		void consider(final Plot a, final Plot b, final Plot c) {
			if (a == null) {
				return;
			}
			int count = b == null ? 1 : c == null ? 2 : 3;
			double cost = a.score + (b == null ? 0 : b.score) + (c == null ? 0 : c.score);
			if (count > plots.size() || (count == plots.size() && cost < score)) {
				plots = b == null ? List.of(a) : c == null ? List.of(a, b) : List.of(a, b, c);
				score = cost;
			}
		}
	}

	/**
	 * Three disjoint rectangles always admit a horizontal or vertical cut separating one from the other two.
	 * Sweep all four ways, keeping the best pair entirely before the cut and the best single beyond it.
	 * The pair itself can be separated along either axis. No greedy center pick can block a valid triple.
	 */
	private static void sweep(final Plot[][] plots, final int width, final int length, final boolean transpose,
			final boolean reverse, final Choice best) {
		int columns = transpose ? plots.length : plots[0].length;
		int rows = transpose ? plots[0].length : plots.length;
		Plot[] strip = new Plot[columns];
		Plot[] suffix = new Plot[columns + 1];
		Plot[] byRow = new Plot[rows];
		for (int i = columns - 1; i >= 0; i--) {
			int x = reverse ? columns - 1 - i : i;
			for (int j = 0; j < rows; j++) {
				strip[i] = better(strip[i], transpose ? plots[x][j] : plots[j][x]);
			}
			suffix[i] = better(strip[i], suffix[i + 1]);
		}
		best.consider(suffix[0], null, null);
		Choice pair = new Choice();
		Plot left = null;
		for (int i = 0; i < columns; i++) {
			if (i >= width) {
				left = better(left, strip[i - width]);
				pair.consider(left, strip[i], null);
			}
			int x = reverse ? columns - 1 - i : i;
			Plot above = null;
			for (int j = 0; j < rows; j++) {
				byRow[j] = better(byRow[j], transpose ? plots[x][j] : plots[j][x]);
				if (j >= length) {
					above = better(above, byRow[j - length]);
					pair.consider(above, byRow[j], null);
				}
			}
			if (pair.plots.size() == 2) {
				Plot right = i + width < columns ? suffix[i + width] : null;
				best.consider(pair.plots.get(0), pair.plots.get(1), right);
			}
		}
	}

	private static JsonObject describe(final TerrainSnapshot s, final Plot plot, final int width, final int length) {
		int[] heights = new int[width * length];
		int index = 0;
		int trees = 0;
		for (int z = plot.z; z < plot.z + length; z++) {
			for (int x = plot.x; x < plot.x + width; x++) {
				Cell cell = s.land()[z][x];
				heights[index++] = cell.y();
				// Estimate trunks by their NW base corners, counting a 2x2 trunk once.
				if (cell.trunk() && (x == plot.x || !s.land()[z][x - 1].trunk())
					&& (z == plot.z || !s.land()[z - 1][x].trunk())) {
					trees++;
				}
			}
		}
		Arrays.sort(heights);
		int target = heights[heights.length / 2]; // Median minimizes total cut + fill.
		int fill = 0;
		int cut = 0;
		for (int y : heights) {
			fill += Math.max(0, target - y);
			cut += Math.max(0, y - target);
		}
		int x = s.query().x() - s.query().radius() + plot.x;
		int z = s.query().z() - s.query().radius() + plot.z;
		JsonObject result = new JsonObject();
		result.add("from", numbers(x, z));
		result.add("to", numbers(x + width - 1, z + length - 1));
		result.addProperty("target_y", target);
		result.addProperty("relief", plot.relief);
		result.addProperty("fill", fill);
		result.addProperty("cut", cut);
		result.addProperty("trees_to_clear", trees);
		result.addProperty("tree_columns", plot.cover);
		result.addProperty("distance", Math.round(plot.distance * 10) / 10.0);
		return result;
	}
}
