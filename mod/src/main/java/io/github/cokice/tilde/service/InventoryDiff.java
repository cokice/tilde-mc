package io.github.cokice.tilde.service;

import com.google.gson.JsonArray;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.ItemEnchantments;

/**
 * What a command did to the executing player's inventory, so the assistant reports facts instead of its intent
 * (e.g. "clear @s coal_ore 0" only counts and removes nothing). Server thread only.
 */
final class InventoryDiff {
	private static final int MAX_LINES = 20;

	private InventoryDiff() {
	}

	/** Item count per kind (id, enchantments, custom name), over every slot including armor and offhand. */
	static Map<String, Integer> snapshot(final ServerPlayer player) {
		Map<String, Integer> counts = new TreeMap<>();
		Inventory inventory = player.getInventory();
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack stack = inventory.getItem(slot);
			if (!stack.isEmpty()) {
				counts.merge(kind(stack), stack.getCount(), Integer::sum);
			}
		}
		return counts;
	}

	/** "minecraft:iron_sword[sharpness 5]", "minecraft:netherite_hoe「超级锄头」" */
	static String kind(final ItemStack stack) {
		StringBuilder text = new StringBuilder(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
		List<String> enchantments = new ArrayList<>();
		describe(stack.getEnchantments(), "", enchantments);
		ItemEnchantments stored = stack.get(DataComponents.STORED_ENCHANTMENTS);
		if (stored != null) {
			describe(stored, "stored ", enchantments);
		}
		if (!enchantments.isEmpty()) {
			text.append('[').append(String.join(", ", enchantments)).append(']');
		}
		Component name = stack.get(DataComponents.CUSTOM_NAME);
		if (name != null) {
			text.append('「').append(name.getString()).append('」');
		}
		return text.toString();
	}

	private static void describe(final ItemEnchantments enchantments, final String prefix, final List<String> out) {
		List<String> parts = new ArrayList<>();
		for (var entry : enchantments.entrySet()) {
			String id = entry.getKey().unwrapKey().map(k -> k.identifier().getPath()).orElse("?");
			parts.add(prefix + id + " " + entry.getIntValue());
		}
		parts.sort(null);
		out.addAll(parts);
	}

	/** ["+105 minecraft:coal", "-1 minecraft:iron_sword[sharpness 5]", ...]; empty when nothing changed. */
	static JsonArray diff(final Map<String, Integer> before, final Map<String, Integer> after) {
		JsonArray lines = new JsonArray();
		TreeSet<String> kinds = new TreeSet<>(before.keySet());
		kinds.addAll(after.keySet());
		int skipped = 0;
		for (String kind : kinds) {
			int change = after.getOrDefault(kind, 0) - before.getOrDefault(kind, 0);
			if (change == 0) {
				continue;
			}
			if (lines.size() < MAX_LINES) {
				lines.add((change > 0 ? "+" : "") + change + " " + kind);
			} else {
				skipped++;
			}
		}
		if (skipped > 0) {
			lines.add("…另外还有 " + skipped + " 种物品有变化");
		}
		return lines;
	}
}
