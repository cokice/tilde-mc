package io.github.cokice.tilde.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import io.github.cokice.tilde.service.TerrainSnapshot.Cell;
import io.github.cokice.tilde.service.TerrainSnapshot.Surface;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Pure reduction of a detached snapshot, including the JSON size limits. */
final class TerrainAnalysis {
	private static final String[] COMPASS = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
	private static final int MAX_IDS = 16;
	private static final int MAX_ID_LENGTH = 128;

	private TerrainAnalysis() {
	}

	static JsonObject report(final TerrainSnapshot snapshot) {
		TerrainQuery query = snapshot.query();
		JsonObject result = new JsonObject();
		result.addProperty("ok", true);
		result.addProperty("dimension", snapshot.dimension().length() <= MAX_ID_LENGTH ? snapshot.dimension() : "other");
		result.add("player", numbers(snapshot.playerX(), snapshot.playerY(), snapshot.playerZ()));
		result.add("center", numbers(query.x(), query.z()));
		result.addProperty("radius", query.radius());
		result.addProperty("step", query.step());
		if (query.requestedStep() != query.step()) {
			result.addProperty("requested_step", query.requestedStep());
		}
		result.add("offsets", numbers(snapshot.offsets()));
		result.addProperty("order", "rows +Z (south), columns +X (east), Y relative to player");
		map(snapshot, result);
		result.add("flattest", flattest(snapshot));
		if (query.site() != null) {
			result.add("site", numbers(query.site().width(), query.site().length()));
			result.add("sites", TerrainSites.find(snapshot));
		}
		if (query.detail()) {
			detail(snapshot, result);
		}
		return result;
	}

	static JsonArray numbers(final int... values) {
		JsonArray array = new JsonArray(values.length);
		for (int value : values) {
			array.add(value);
		}
		return array;
	}

	private static int nearest(final int[] offsets, final int offset) {
		if (offset < offsets[0] || offset > offsets[offsets.length - 1]) {
			return -1;
		}
		int best = 0;
		for (int i = 1; i < offsets.length; i++) {
			if (Math.abs(offsets[i] - offset) < Math.abs(offsets[best] - offset)) {
				best = i;
			}
		}
		return best;
	}

	private static void map(final TerrainSnapshot s, final JsonObject result) {
		int px = nearest(s.offsets(), s.playerX() - s.query().x());
		int pz = nearest(s.offsets(), s.playerZ() - s.query().z());
		JsonArray rows = new JsonArray();
		JsonArray heights = new JsonArray();
		int[] counts = new int[Surface.values().length];
		Map<String, Integer> blocks = new HashMap<>();
		int depthSum = 0;
		int depths = 0;
		int maxDepth = 0;
		for (int z = 0; z < s.samples().length; z++) {
			StringBuilder row = new StringBuilder();
			JsonArray levels = new JsonArray();
			for (int x = 0; x < s.samples().length; x++) {
				Cell cell = s.samples()[z][x];
				counts[cell.surface().ordinal()]++;
				char symbol = cell.surface().symbol;
				if (x == px && z == pz) {
					result.addProperty("under_player_marker", String.valueOf(symbol));
					symbol = 'P';
				}
				row.append(symbol);
				if (cell.known()) {
					levels.add(cell.y() - s.playerY());
					blocks.merge(cell.block(), 1, Integer::sum);
				} else {
					levels.add(JsonNull.INSTANCE);
				}
				if (cell.depth() > 0) {
					depthSum += cell.depth();
					depths++;
					maxDepth = Math.max(maxDepth, cell.depth());
				}
			}
			rows.add(row.toString());
			heights.add(levels);
		}
		JsonObject legend = new JsonObject();
		JsonObject totals = new JsonObject();
		for (Surface surface : Surface.values()) {
			legend.addProperty(String.valueOf(surface.symbol), surface.label);
			totals.addProperty(String.valueOf(surface.symbol), counts[surface.ordinal()]);
		}
		legend.addProperty("P", "玩家");
		result.add("legend", legend);
		result.add("map", rows);
		result.add("surface_counts", totals);
		result.add("block_counts", distribution(blocks, false));
		result.add("height_grid", heights);
		if (counts[Surface.WATER.ordinal()] > 0) {
			JsonObject water = new JsonObject();
			water.addProperty("known", depths);
			if (depths > 0) {
				water.addProperty("avg", ratio(depthSum, depths));
				water.addProperty("max", maxDepth);
			}
			result.add("water_depth", water);
		}
	}

	/** Prefer the flattest dry 3x3 sample window, breaking ties by tree cover and proximity. */
	private static JsonObject flattest(final TerrainSnapshot s) {
		JsonObject best = new JsonObject();
		best.addProperty("available", false);
		int bestRelief = Integer.MAX_VALUE;
		int bestTrees = Integer.MAX_VALUE;
		double bestDistance = Double.MAX_VALUE;
		int[] offsets = s.offsets();
		for (int z = 1; z < offsets.length - 1; z++) {
			next: for (int x = 1; x < offsets.length - 1; x++) {
				int low = Integer.MAX_VALUE;
				int high = Integer.MIN_VALUE;
				int trees = 0;
				for (int j = z - 1; j <= z + 1; j++) {
					for (int i = x - 1; i <= x + 1; i++) {
						Cell cell = s.samples()[j][i];
						if (!cell.dry()) {
							continue next;
						}
						low = Math.min(low, cell.y());
						high = Math.max(high, cell.y());
						trees += cell.canopy() > 0 ? 1 : 0;
					}
				}
				int cx = s.query().x() + offsets[x];
				int cz = s.query().z() + offsets[z];
				double distance = Math.hypot(cx - s.playerX(), cz - s.playerZ());
				int relief = high - low;
				if (relief < bestRelief || (relief == bestRelief && (trees < bestTrees
					|| (trees == bestTrees && distance < bestDistance)))) {
					bestRelief = relief;
					bestTrees = trees;
					bestDistance = distance;
					best.addProperty("available", true);
					best.add("center", numbers(cx, s.samples()[z][x].y(), cz));
					best.add("from", numbers(s.query().x() + offsets[x - 1], s.query().z() + offsets[z - 1]));
					best.add("to", numbers(s.query().x() + offsets[x + 1], s.query().z() + offsets[z + 1]));
					best.addProperty("relief", relief);
				}
			}
		}
		return best;
	}

	private static void detail(final TerrainSnapshot s, final JsonObject result) {
		Sector[] sectors = new Sector[8];
		Arrays.setAll(sectors, i -> new Sector());
		Map<String, Integer> biomes = new HashMap<>();
		Cell[][] cells = s.samples();
		for (int z = 0; z < cells.length; z++) {
			for (int x = 0; x < cells.length; x++) {
				Cell cell = cells[z][x];
				if (!cell.known()) {
					continue;
				}
				biomes.merge(cell.biome(), 1, Integer::sum);
				int dx = s.offsets()[x];
				int dz = s.offsets()[z];
				if (dx != 0 || dz != 0) {
					int index = (int) Math.round(Math.atan2(dx, -dz) * 4 / Math.PI) & 7;
					sectors[index].add(cells, x, z);
				}
			}
		}
		JsonObject directions = new JsonObject();
		for (int i = 0; i < sectors.length; i++) {
			directions.add(COMPASS[i], sectors[i].json());
		}
		result.add("directions", directions);
		result.add("biome_pct", distribution(biomes, true));
	}

	/** Limit arbitrary mod block and biome identifiers, retaining their weight in the denominator. */
	private static JsonObject distribution(final Map<String, Integer> counts, final boolean percent) {
		int total = counts.values().stream().mapToInt(Integer::intValue).sum();
		int remaining = total;
		Map<String, Integer> top = new LinkedHashMap<>();
		var byCount = Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey());
		for (var entry : counts.entrySet().stream().sorted(byCount).limit(MAX_IDS).toList()) {
			if (entry.getKey().length() <= MAX_ID_LENGTH) {
				top.put(entry.getKey(), entry.getValue());
				remaining -= entry.getValue();
			}
		}
		if (remaining > 0) {
			top.put("other", remaining);
		}
		JsonObject result = new JsonObject();
		top.forEach((id, n) -> {
			if (percent) {
				result.addProperty(id, ratio(100 * n, total));
			} else {
				result.addProperty(id, n);
			}
		});
		return result;
	}

	private static double ratio(final int sum, final int n) {
		return Math.round(100.0 * sum / n) / 100.0;
	}

	private static final class Sector {
		int n, sum, trees, water, maxDrop;
		int low = Integer.MAX_VALUE;
		int high = Integer.MIN_VALUE;

		void add(final Cell[][] cells, final int x, final int z) {
			Cell cell = cells[z][x];
			n++;
			int y = cell.y();
			sum += y;
			low = Math.min(low, y);
			high = Math.max(high, y);
			water += cell.surface() == Surface.WATER ? 1 : 0;
			trees += cell.canopy() > 0 ? 1 : 0;
			// Include edges touching the center or a sector boundary, without jumping over unknown samples.
			if (x > 0) {
				edge(y, cells[z][x - 1]);
			}
			if (z > 0) {
				edge(y, cells[z - 1][x]);
			}
			if (x + 1 < cells.length) {
				edge(y, cells[z][x + 1]);
			}
			if (z + 1 < cells.length) {
				edge(y, cells[z + 1][x]);
			}
		}

		void edge(final int y, final Cell neighbor) {
			if (neighbor.known()) {
				maxDrop = Math.max(maxDrop, Math.abs(y - neighbor.y()));
			}
		}

		JsonObject json() {
			JsonObject row = new JsonObject();
			row.addProperty("samples", n);
			if (n > 0) {
				row.addProperty("min_y", low);
				row.addProperty("max_y", high);
				row.addProperty("avg_y", ratio(sum, n));
				row.addProperty("water_pct", ratio(100 * water, n));
				row.addProperty("tree_pct", ratio(100 * trees, n));
				row.addProperty("max_drop", maxDrop);
			}
			return row;
		}
	}
}
