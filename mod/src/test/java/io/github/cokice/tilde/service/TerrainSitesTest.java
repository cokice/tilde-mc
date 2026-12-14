package io.github.cokice.tilde.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.cokice.tilde.service.TerrainSnapshot.Cell;
import io.github.cokice.tilde.service.TerrainSnapshot.Surface;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class TerrainSitesTest {
	private static final Cell PLAIN = new Cell(Surface.GRASS, 60, 0, 0, false, true, "grass", "plains");

	@Test
	void threeExactFitsBeatTheClosestMiddleSite() {
		// Any off-by-one shift would make it impossible to fit all three sites.
		TerrainQuery query = new TerrainQuery(1, -5, 4, 1, new TerrainQuery.Size(3, 9), false);
		TerrainSnapshot s = TerrainSnapshot.capture(query, "world", 0, 61, -5, (x, z, map) -> PLAIN);
		JsonArray sites = TerrainSites.find(s);
		assertEquals(3, sites.size());
		assertEquals("[0,-9]", sites.get(0).getAsJsonObject().get("from").toString());
		assertEquals("[2,-1]", sites.get(0).getAsJsonObject().get("to").toString());
		assertEquals(1, sites.get(0).getAsJsonObject().get("distance").getAsDouble());
	}

	private record Rect(int x, int z, int w, int h) {
		boolean overlaps(final Rect other) {
			return Math.abs(x - other.x) < w && Math.abs(z - other.z) < h;
		}

		boolean dry(final Cell[][] land) {
			for (int j = z; j < z + h; j++) {
				for (int i = x; i < x + w; i++) {
					if (!land[j][i].dry()) {
						return false;
					}
				}
			}
			return true;
		}
	}

	/** Independent brute-force check for all triples, including L shapes, gaps and narrow strips. */
	private static int maximum(final List<Rect> possible) {
		int count = possible.isEmpty() ? 0 : 1;
		for (int i = 0; i < possible.size(); i++) {
			for (int j = 0; j < i; j++) {
				if (possible.get(i).overlaps(possible.get(j))) {
					continue;
				}
				count = 2;
				for (int k = 0; k < j; k++) {
					if (!possible.get(k).overlaps(possible.get(i)) && !possible.get(k).overlaps(possible.get(j))) {
						return 3;
					}
				}
			}
		}
		return count;
	}

	@Test
	void selectedFootprintsAgreeWithExhaustiveSearch() {
		Random random = new Random(7452);
		for (int trial = 0; trial < 300; trial++) {
			int w = 1 + random.nextInt(7);
			int h = 1 + random.nextInt(7);
			TerrainQuery query = new TerrainQuery(3, 3, 3, 2, new TerrainQuery.Size(w, h), false);
			double gaps = random.nextDouble() * 0.25;
			TerrainSnapshot snapshot = TerrainSnapshot.capture(query, "world", 3, 61, 3,
				(x, z, map) -> random.nextDouble() < gaps ? Cell.UNKNOWN : PLAIN);
			List<Rect> possible = new ArrayList<>();
			for (int z = 0; z <= 7 - h; z++) {
				for (int x = 0; x <= 7 - w; x++) {
					Rect rect = new Rect(x, z, w, h);
					if (rect.dry(snapshot.land())) {
						possible.add(rect);
					}
				}
			}
			List<Rect> chosen = new ArrayList<>();
			for (var element : TerrainSites.find(snapshot)) {
				JsonObject site = element.getAsJsonObject();
				JsonArray from = site.getAsJsonArray("from");
				Rect rect = new Rect(from.get(0).getAsInt(), from.get(1).getAsInt(), w, h);
				assertTrue(possible.contains(rect));
				assertTrue(chosen.stream().noneMatch(rect::overlaps));
				assertEquals(TerrainAnalysis.numbers(rect.x + w - 1, rect.z + h - 1), site.get("to"));
				chosen.add(rect);
			}
			assertEquals(maximum(possible), chosen.size(), "Trial " + trial + " " + query);
		}
	}
}
