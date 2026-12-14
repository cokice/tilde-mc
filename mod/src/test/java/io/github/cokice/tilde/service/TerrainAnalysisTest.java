package io.github.cokice.tilde.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.BridgeException;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.service.TerrainSnapshot.Cell;
import io.github.cokice.tilde.service.TerrainSnapshot.Surface;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class TerrainAnalysisTest {
	private static final Cell PLAIN = grass(63);
	private static final Cell RIVER = new Cell(Surface.WATER, 62, 5, 0, false, false, "minecraft:water", "minecraft:river");

	private static Cell grass(final int y) {
		return new Cell(Surface.GRASS, y, 0, 0, false, true, "minecraft:grass_block", "minecraft:plains");
	}

	private static TerrainQuery query(final String options) {
		return TerrainQuery.parse(JsonParser.parseString(options).getAsJsonObject(), 0, 0);
	}

	private static JsonObject report(final String options, final TerrainSnapshot.Reader reader) {
		TerrainSnapshot snapshot = TerrainSnapshot.capture(query(options), "minecraft:overworld", 0, 64, 0, reader);
		return TerrainAnalysis.report(snapshot);
	}

	private static int at(final JsonObject row, final String key, final int index) {
		return row.getAsJsonArray(key).get(index).getAsInt();
	}

	@Test
	void plainsUseOnlyMapSamplesAndCountTheBlockUnderThePlayer() {
		AtomicInteger reads = new AtomicInteger();
		JsonObject r = report("{}", (x, z, map) -> {
			assertTrue(map);
			reads.incrementAndGet();
			return PLAIN;
		});
		assertEquals(32, r.get("radius").getAsInt());
		assertEquals(3, r.get("step").getAsInt());
		assertEquals(23 * 23, reads.get());
		assertEquals(-32, at(r, "offsets", 0));
		assertEquals(32, at(r, "offsets", 22));
		assertEquals("G".repeat(11) + "P" + "G".repeat(11), r.getAsJsonArray("map").get(11).getAsString());
		assertEquals("G", r.get("under_player_marker").getAsString());
		assertEquals(529, r.getAsJsonObject("surface_counts").get("G").getAsInt());
		assertEquals(529, r.getAsJsonObject("block_counts").get("minecraft:grass_block").getAsInt());
		assertEquals(-1, r.getAsJsonArray("height_grid").get(11).getAsJsonArray().get(11).getAsInt());
		assertEquals("[0,63,0]", r.getAsJsonObject("flattest").get("center").toString());
		for (String key : List.of("sites", "directions", "biome_pct", "water_depth")) {
			assertFalse(r.has(key));
		}
	}

	@Test
	void riverDepthAndProportionsAreMeasuredAtTheSurface() {
		JsonObject r = report("{\"radius\":2,\"detail\":true}", (x, z, map) -> x > 0 ? RIVER : PLAIN);
		assertEquals("GGPWW", r.getAsJsonArray("map").get(2).getAsString());
		assertEquals(10, r.getAsJsonObject("water_depth").get("known").getAsInt());
		assertEquals(5, r.getAsJsonObject("water_depth").get("avg").getAsDouble());
		assertEquals(40, r.getAsJsonObject("biome_pct").get("minecraft:river").getAsDouble());
		JsonObject east = r.getAsJsonObject("directions").getAsJsonObject("E");
		assertEquals(100, east.get("water_pct").getAsDouble());
		assertEquals(62, east.get("avg_y").getAsDouble());
		assertEquals(-2, r.getAsJsonArray("height_grid").get(2).getAsJsonArray().get(3).getAsInt());
		assertEquals(0, at(r.getAsJsonObject("flattest"), "to", 0));
	}

	@Test
	void offCenterPlayerMarksTheNearestSampleWithoutChangingItsData() {
		JsonObject r = report("{\"center\":[-4,2],\"radius\":6,\"step\":3}", (x, z, map) ->
			x == -1 && z == -1 ? RIVER : PLAIN);
		assertEquals("GGGPG", r.getAsJsonArray("map").get(1).getAsString());
		assertEquals("W", r.get("under_player_marker").getAsString());
		assertEquals(1, r.getAsJsonObject("surface_counts").get("W").getAsInt());
		assertEquals(-2, r.getAsJsonArray("height_grid").get(1).getAsJsonArray().get(3).getAsInt());
	}

	@Test
	void branchesOverWaterDoNotInventDepthOrDrySites() {
		Cell canopy = new Cell(Surface.WATER, 62, -1, 7, false, false, "minecraft:water", "minecraft:river");
		JsonObject r = report("{\"radius\":2,\"site\":[1,1],\"detail\":true}", (x, z, map) -> canopy);
		assertEquals(0, r.getAsJsonObject("water_depth").get("known").getAsInt());
		assertFalse(r.getAsJsonObject("water_depth").has("avg"));
		assertTrue(r.getAsJsonArray("sites").isEmpty());
		JsonObject east = r.getAsJsonObject("directions").getAsJsonObject("E");
		assertEquals(100, east.get("water_pct").getAsDouble());
		assertEquals(100, east.get("tree_pct").getAsDouble());
	}

	@Test
	void cliffMeasuresBiggestNeighborDropNotTheWholeSlope() {
		JsonObject r = report("{\"radius\":6,\"detail\":true}", (x, z, map) -> grass(z < -2 ? 40 + z : 63));
		JsonObject directions = r.getAsJsonObject("directions");
		assertEquals(8, directions.size());
		JsonObject north = directions.getAsJsonObject("N");
		assertEquals(34, north.get("min_y").getAsInt());
		assertEquals(63, north.get("max_y").getAsInt());
		assertEquals(26, north.get("max_drop").getAsInt());
		assertEquals(0, directions.getAsJsonObject("S").get("max_drop").getAsInt());
		assertEquals(0, r.getAsJsonObject("flattest").get("relief").getAsInt());
	}

	@Test
	void forestUsesGroundForHeightsAndCountsTrunksSeparatelyFromCanopy() {
		JsonObject r = report("{\"radius\":2,\"detail\":true,\"site\":[5,5]}", (x, z, map) ->
			new Cell(Surface.TREE, 63, 0, 11, (x < 0 && z < 0) || (x == 2 && z == 2), true,
				"minecraft:oak_leaves", "minecraft:forest"));
		JsonObject south = r.getAsJsonObject("directions").getAsJsonObject("S");
		assertEquals(100, south.get("tree_pct").getAsDouble());
		assertEquals(63, south.get("avg_y").getAsDouble());
		assertEquals(1, r.getAsJsonArray("sites").size());
		JsonObject site = r.getAsJsonArray("sites").get(0).getAsJsonObject();
		assertEquals(2, site.get("trees_to_clear").getAsInt());
		assertEquals(25, site.get("tree_columns").getAsInt());
		assertEquals(0, site.get("cut").getAsInt());
		assertEquals(0, site.get("fill").getAsInt());
	}

	@Test
	void unknownAndVoidCellsAreNeverCountedAsLowLand() {
		JsonObject r = report("{\"radius\":3,\"site\":[3,3],\"detail\":true}", (x, z, map) ->
			x < 0 ? Cell.UNKNOWN : x == 0 ? Cell.EMPTY : PLAIN);
		assertEquals("???.GGG", r.getAsJsonArray("map").get(0).getAsString());
		assertTrue(r.getAsJsonArray("height_grid").get(0).getAsJsonArray().get(0).isJsonNull());
		assertEquals(21, r.getAsJsonObject("surface_counts").get("?").getAsInt());
		assertEquals(100, r.getAsJsonObject("biome_pct").get("minecraft:plains").getAsDouble());
		JsonObject west = r.getAsJsonObject("directions").getAsJsonObject("W");
		assertEquals(0, west.get("samples").getAsInt());
		assertFalse(west.has("min_y"));
		assertEquals(2, r.getAsJsonArray("sites").size());
		assertEquals(1, at(r.getAsJsonObject("flattest"), "from", 0));
		for (JsonElement site : r.getAsJsonArray("sites")) {
			assertEquals(1, at(site.getAsJsonObject(), "from", 0));
		}
		JsonObject empty = report("{\"center\":[-100,80],\"site\":[1,1],\"detail\":true}", (x, z, map) -> Cell.UNKNOWN);
		assertFalse(empty.getAsJsonObject("flattest").get("available").getAsBoolean());
		assertTrue(empty.getAsJsonArray("sites").isEmpty());
		assertTrue(empty.getAsJsonObject("biome_pct").isEmpty());
		assertFalse(empty.get("map").toString().contains("P"));
	}

	@Test
	void siteChecksEveryColumnEvenWhenTheMapSkipsAStreamAndAnUnloadedStrip() {
		AtomicInteger reads = new AtomicInteger();
		JsonObject r = report("{\"radius\":5,\"step\":5,\"site\":[4,3]}", (x, z, map) -> {
			reads.incrementAndGet();
			return x == 1 ? RIVER : x == -1 ? Cell.UNKNOWN : PLAIN;
		});
		assertEquals(121, reads.get());
		assertEquals(9, r.getAsJsonObject("surface_counts").get("G").getAsInt());
		JsonArray sites = r.getAsJsonArray("sites");
		assertEquals(3, sites.size());
		for (JsonElement site : sites) {
			int x = at(site.getAsJsonObject(), "from", 0);
			assertTrue(x == -5 || x == 2);
		}
	}

	@Test
	void medianMinimizesCutAndFillAndDistanceUsesTheRealPlayer() {
		JsonObject r = report("{\"center\":[-3,4],\"radius\":1,\"site\":[3,3]}", (x, z, map) ->
			grass(x == -4 ? 61 : x == -2 ? 67 : 63));
		JsonObject site = r.getAsJsonArray("sites").get(0).getAsJsonObject();
		assertEquals("[-4,3]", site.get("from").toString());
		assertEquals("[-2,5]", site.get("to").toString());
		assertEquals(63, site.get("target_y").getAsInt());
		assertEquals(6, site.get("relief").getAsInt());
		assertEquals(6, site.get("fill").getAsInt());
		assertEquals(12, site.get("cut").getAsInt());
		assertEquals(5, site.get("distance").getAsDouble());
	}

	@Test
	void maximumRadiusAndArbitraryRegistryNamesHaveBoundedOutput() {
		JsonObject r = report("{\"radius\":96,\"step\":1,\"site\":[17,19],\"detail\":true}", (x, z, map) -> {
			if (!map) {
				return PLAIN;
			}
			String id = "mod:" + "a".repeat(z == 0 ? 1000 : 108) + x + "_" + z;
			return new Cell(Surface.ROCK, -2000, 0, 0, false, true, id, id);
		});
		assertEquals(8, query("{\"radius\":96}").step());
		assertEquals(6, r.get("step").getAsInt());
		assertEquals(1, r.get("requested_step").getAsInt());
		assertEquals(33, r.getAsJsonArray("map").size());
		assertEquals(17, r.getAsJsonObject("biome_pct").size());
		assertEquals(17, r.getAsJsonObject("block_counts").size());
		assertTrue(Json.COMPACT.toJson(r).getBytes(StandardCharsets.UTF_8).length < 16 * 1024);
	}

	@Test
	void malformedAndOutOfRangeArgumentsAreRejectedBeforeSampling() {
		for (String options : List.of("{\"radius\":0}", "{\"radius\":97}", "{\"radius\":1.2}", "{\"step\":-1}",
			"{\"center\":[2]}", "{\"center\":[null,2]}", "{\"center\":[4294967296,0]}", "{\"site\":[1,0]}",
			"{\"site\":[66,4]}", "{\"site\":[2,3,4]}", "{\"detail\":\"false\"}", "{\"step\":0}")) {
			assertEquals("bad_request", assertThrows(BridgeException.class, () -> query(options), options).code());
		}
	}
}
