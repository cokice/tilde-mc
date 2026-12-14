package io.github.cokice.tilde.undo;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/** Slot-level snapshots retain stack components even when a command changed no item counts. */
record InventoryChange(UUID playerId, List<Slot> slots) {
	record Slot(int index, ItemStack before, ItemStack after) {
	}

	// /clear also visits the 2x2 crafting grid and the stack on the cursor.
	static List<ItemStack> capture(final ServerPlayer player) {
		int size = player.getInventory().getContainerSize() + player.inventoryMenu.getCraftSlots().getContainerSize() + 1;
		List<ItemStack> stacks = new ArrayList<>(size);
		for (int i = 0; i < size; i++) {
			stacks.add(get(player, i).copy());
		}
		return stacks;
	}

	private static ItemStack get(final ServerPlayer player, final int index) {
		int inventorySize = player.getInventory().getContainerSize();
		if (index < inventorySize) {
			return player.getInventory().getItem(index);
		}
		int slot = index - inventorySize;
		var grid = player.inventoryMenu.getCraftSlots();
		return slot < grid.getContainerSize() ? grid.getItem(slot) : player.containerMenu.getCarried();
	}

	static InventoryChange between(final ServerPlayer player, final List<ItemStack> before) {
		List<Slot> changed = new ArrayList<>();
		for (int i = 0; i < before.size(); i++) {
			ItemStack after = get(player, i);
			if (!ItemStack.matches(before.get(i), after)) {
				changed.add(new Slot(i, before.get(i), after.copy()));
			}
		}
		return new InventoryChange(player.getUUID(), List.copyOf(changed));
	}

	boolean restore(final ServerPlayer player) {
		// Don't undo half of a swap or overwrite items acquired since the command.
		for (Slot slot : slots) {
			if (!ItemStack.matches(get(player, slot.index()), slot.after())) {
				return false;
			}
		}
		var inventory = player.getInventory();
		var grid = player.inventoryMenu.getCraftSlots();
		for (Slot slot : slots) {
			ItemStack stack = slot.before().copy();
			int index = slot.index() - inventory.getContainerSize();
			if (index < 0) {
				inventory.setItem(slot.index(), stack);
			} else if (index < grid.getContainerSize()) {
				grid.setItem(index, stack);
			} else {
				player.containerMenu.setCarried(stack);
			}
		}
		inventory.setChanged();
		player.inventoryMenu.slotsChanged(inventory);
		player.containerMenu.broadcastChanges();
		return true;
	}
}
