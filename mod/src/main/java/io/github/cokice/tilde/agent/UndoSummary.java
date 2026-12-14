package io.github.cokice.tilde.agent;

import com.google.gson.JsonObject;
import io.github.cokice.tilde.Json;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The same request can run several commands and undo some of them before replying. */
final class UndoSummary {
	private final Map<String, Counts> pending = new LinkedHashMap<>();

	void step(final JsonObject result) {
		if (result.has("undone_id")) {
			this.pending.remove(result.get("undone_id").getAsString());
		} else if (result.has("undo_id")) {
			this.pending.put(result.get("undo_id").getAsString(), Counts.read(result, false));
		}
	}

	List<String> ids() {
		return List.copyOf(this.pending.keySet());
	}

	Counts total() {
		return this.pending.values().stream().reduce(Counts.NONE, Counts::plus);
	}

	record Counts(int blocks, int slots, int entities, boolean time, boolean weather) {
		static final Counts NONE = new Counts(0, 0, 0, false, false);

		static Counts read(final JsonObject result, final boolean restored) {
			return new Counts(Json.getInt(result, restored ? "restored_blocks" : "changed_blocks", 0),
				Json.getInt(result, restored ? "restored_inventory_slots" : "changed_inventory_slots", 0),
				Json.getInt(result, restored ? "removed_entities" : "spawned_entities", 0),
				Json.getBool(result, restored ? "restored_time" : "time_changed", false),
				Json.getBool(result, restored ? "restored_weather" : "weather_changed", false));
		}

		Counts plus(final Counts other) {
			return new Counts(blocks + other.blocks, slots + other.slots, entities + other.entities, time || other.time, weather || other.weather);
		}

		String describe(final boolean restored) {
			List<String> parts = new ArrayList<>();
			String prefix = restored ? "恢复" : "";
			if (blocks > 0) {
				parts.add((restored ? "恢复 " : "") + blocks + " 格方块");
			}
			if (slots > 0) {
				parts.add((restored ? "撤回 " : "") + slots + " 次背包槽位改动");
			}
			if (entities > 0) {
				parts.add((restored ? "移除 " : "新增 ") + entities + " 个实体");
			}
			if (time) {
				parts.add(prefix + "时间");
			}
			if (weather) {
				parts.add(prefix + "天气");
			}
			return String.join("、", parts);
		}
	}
}
