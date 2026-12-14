package io.github.cokice.tilde.undo;

import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.clock.ClockState;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.saveddata.WeatherData;
import org.jspecify.annotations.Nullable;

public record Snapshot(String id, String command, @Nullable UUID owner, List<Entry> entries,
		List<InventoryChange> inventories, List<UUID> spawned, List<ClockChange> clocks, @Nullable Weather weather) {
	public record Entry(ResourceKey<Level> dimension, BlockPos pos, BlockState state, @Nullable CompoundTag blockEntity) {
	}

	public boolean isEmpty() {
		return entries.isEmpty() && inventories.isEmpty() && spawned.isEmpty() && clocks.isEmpty() && weather == null;
	}

	public int inventorySlots() {
		return inventories.stream().mapToInt(change -> change.slots().size()).sum();
	}

	record ClockChange(Holder<WorldClock> clock, ClockState before, ClockState after) {
		void restore(final ServerClockManager manager) {
			// Undoing a rate change alone must not rewind the time that has since elapsed.
			if (before.totalTicks() != after.totalTicks() || before.partialTick() != after.partialTick()) {
				manager.setTotalTicks(clock, before.totalTicks());
			}
			if (before.rate() != after.rate()) {
				manager.setRate(clock, before.rate());
			}
			if (before.paused() != after.paused()) {
				manager.setPaused(clock, before.paused());
			}
		}
	}

	record Weather(int clearTime, int rainTime, int thunderTime, boolean raining, boolean thundering) {
		static Weather capture(final WeatherData data) {
			return new Weather(data.getClearWeatherTime(), data.getRainTime(), data.getThunderTime(), data.isRaining(), data.isThundering());
		}

		void restore(final WeatherData data) {
			data.setClearWeatherTime(clearTime);
			data.setRainTime(rainTime);
			data.setThunderTime(thunderTime);
			data.setRaining(raining);
			data.setThundering(thundering);
		}
	}
}
