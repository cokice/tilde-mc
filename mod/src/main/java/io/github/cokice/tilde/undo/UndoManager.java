package io.github.cokice.tilde.undo;

import com.google.gson.JsonObject;
import io.github.cokice.tilde.BridgeException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.TagValueInput;

/** Keeps the most recent block snapshots in memory (lost when the world closes). All methods run on the server thread. */
public final class UndoManager {
	/** Place silently: no neighbour updates, no drops, no onPlace side effects, so the restore is an exact copy. */
	private static final int RESTORE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;

	private final Deque<Snapshot> history = new ArrayDeque<>();
	private final AtomicInteger counter = new AtomicInteger();
	private final int capacity;

	public UndoManager(final int capacity) {
		this.capacity = Math.max(1, capacity);
	}

	public String nextId() {
		return "u" + this.counter.incrementAndGet();
	}

	public void push(final Snapshot snapshot) {
		this.history.addFirst(snapshot);
		while (this.history.size() > this.capacity) {
			this.history.removeLast();
		}
	}

	public JsonObject undo(final MinecraftServer server, final String id) {
		Snapshot snapshot = this.history.stream()
			.filter(s -> s.id().equals(id))
			.findFirst()
			.orElseThrow(() -> new BridgeException("unknown_undo_id", "No undo snapshot '" + id + "' (only the last " + this.capacity + " are kept, and they are lost when the world closes)"));

		List<Snapshot.Entry> entries = snapshot.entries();
		int restored = 0;
		// Reverse order so that a block changed twice ends at its earliest recorded state.
		for (int i = entries.size() - 1; i >= 0; i--) {
			Snapshot.Entry entry = entries.get(i);
			ServerLevel level = server.getLevel(entry.dimension());
			if (level == null) {
				continue;
			}
			BlockPos pos = entry.pos();
			level.setBlock(pos, entry.state(), RESTORE_FLAGS);
			if (entry.blockEntity() != null) {
				BlockEntity blockEntity = level.getBlockEntity(pos);
				if (blockEntity != null) {
					blockEntity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), entry.blockEntity()));
					blockEntity.setChanged();
					level.sendBlockUpdated(pos, entry.state(), entry.state(), Block.UPDATE_CLIENTS);
				}
			}
			restored++;
		}
		this.history.remove(snapshot);

		JsonObject result = new JsonObject();
		result.addProperty("ok", true);
		result.addProperty("undo_id", id);
		result.addProperty("command", snapshot.command());
		result.addProperty("restored_blocks", restored);
		return result;
	}
}
