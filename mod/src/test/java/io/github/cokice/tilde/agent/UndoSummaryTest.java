package io.github.cokice.tilde.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

class UndoSummaryTest {
	@Test
	void groupsCommandsAndRemovesChangesAlreadyUndoneByTheAgent() {
		UndoSummary summary = new UndoSummary();
		JsonObject give = new JsonObject();
		give.addProperty("undo_id", "u1");
		give.addProperty("changed_inventory_slots", 2);
		summary.step(give);
		JsonObject function = new JsonObject();
		function.addProperty("undo_id", "u2");
		function.addProperty("changed_blocks", 3);
		function.addProperty("spawned_entities", 50);
		function.addProperty("weather_changed", true);
		function.addProperty("time_changed", true);
		summary.step(function);
		assertEquals(List.of("u1", "u2"), summary.ids());
		assertEquals(new UndoSummary.Counts(3, 2, 50, true, true), summary.total());
		JsonObject undone = new JsonObject();
		undone.addProperty("undone_id", "u2");
		summary.step(undone);
		assertEquals(List.of("u1"), summary.ids());
		String tooltip = ChatOutput.undoTooltip(summary.total().describe(false));
		assertTrue(tooltip.contains("2 次背包槽位改动"));
		assertTrue(tooltip.contains("退出世界后不能撤销"));
		assertFalse(tooltip.contains("方块"));
	}

	@Test
	void describesOnlyWhatWasActuallyRestored() {
		JsonObject result = new JsonObject();
		result.addProperty("restored_blocks", 0);
		result.addProperty("skipped_inventory_slots", 3);
		result.addProperty("removed_entities", 4);
		result.addProperty("restored_time", true);
		result.addProperty("restored_weather", true);
		assertEquals("移除 4 个实体、恢复时间、恢复天气", UndoSummary.Counts.read(result, true).describe(true));
	}

	@Test
	void readOnlyAndUnrecordedCommandsHaveNoButton() {
		UndoSummary summary = new UndoSummary();
		JsonObject result = new JsonObject();
		result.addProperty("changed_blocks", 40000);
		result.addProperty("undo_unavailable", "超出范围");
		summary.step(result);
		summary.step(new JsonObject());
		assertTrue(summary.ids().isEmpty());
		assertEquals(UndoSummary.Counts.NONE, summary.total());
	}
}
