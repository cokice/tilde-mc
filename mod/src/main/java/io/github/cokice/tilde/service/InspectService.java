package io.github.cokice.tilde.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.cokice.tilde.BridgeException;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.advancements.predicates.NbtPredicate;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Read-only views of the live world. World access always runs on the server thread. */
public final class InspectService {
	private final Tilde bridge;

	public InspectService(final Tilde bridge) {
		this.bridge = bridge;
	}

	public CompletableFuture<JsonObject> inspect(final JsonObject request) {
		String kind = Json.getString(request, "kind", "");
		if ("terrain".equals(kind)) {
			return this.bridge.onServer(server -> this.terrain(server, request)).thenApplyAsync(TerrainAnalysis::report);
		}
		return this.bridge.onServer(server -> switch (kind) {
			case "player" -> this.player(server, request);
			case "block" -> this.block(server, request);
			case "box" -> this.box(server, request);
			case "entities" -> this.entities(server, request);
			default -> throw new BridgeException("bad_request", "'kind' must be player, block, box, terrain or entities");
		});
	}

	private TerrainSnapshot terrain(final MinecraftServer server, final JsonObject request) {
		String name = Json.getString(request, "name", Json.getString(request, "as", null));
		ServerPlayer player = CommandService.resolveExecutor(server, name).player();
		if (player == null) {
			throw new BridgeException("no_player", "地形高度和距离需要一位在线玩家");
		}
		ServerLevel level = request.has("dimension") ? this.level(server, request) : player.level();
		if (level.dimensionType().hasCeiling()) {
			throw new BridgeException("unsupported_dimension", "有顶维度的高度图只能看到顶层，请改用 inspect box 查看指定区域");
		}
		if (level != player.level()) {
			throw new BridgeException("bad_request", "terrain 只能查看玩家所在的维度");
		}
		BlockPos pos = player.blockPosition();
		TerrainQuery query = TerrainQuery.parse(request, pos.getX(), pos.getZ());
		int r = query.radius();
		inWorld(level, new BlockPos(query.x() - r, level.getMinY(), query.z() - r), "center - radius");
		inWorld(level, new BlockPos(query.x() + r, level.getMinY(), query.z() + r), "center + radius");
		return TerrainSnapshot.capture(query, level.dimension().identifier().toString(), pos.getX(), pos.getY(), pos.getZ(),
			new TerrainReader(level, query));
	}

	private JsonObject player(final MinecraftServer server, final JsonObject request) {
		String name = Json.getString(request, "name", Json.getString(request, "as", null));
		CommandService.Executor executor = CommandService.resolveExecutor(server, name);
		ServerPlayer player = executor.player();
		if (player == null) {
			throw new BridgeException("no_player", "No player is online");
		}
		JsonObject json = new JsonObject();
		json.addProperty("ok", true);
		json.addProperty("name", player.getPlainTextName());
		json.addProperty("uuid", player.getStringUUID());
		json.addProperty("dimension", player.level().dimension().identifier().toString());
		json.add("pos", Json.vec(player.position()));
		json.add("block_pos", Json.pos(player.blockPosition()));
		JsonObject rotation = new JsonObject();
		rotation.addProperty("yaw", Json.round(player.getYRot()));
		rotation.addProperty("pitch", Json.round(player.getXRot()));
		rotation.addProperty("facing", player.getDirection().getSerializedName());
		json.add("rotation", rotation);
		json.addProperty("looking_at", LookTarget.describe(player));
		json.addProperty("gamemode", player.gameMode().getName());
		json.addProperty("health", Json.round(player.getHealth()));
		json.addProperty("max_health", Json.round(player.getMaxHealth()));
		json.addProperty("food", player.getFoodData().getFoodLevel());
		json.addProperty("saturation", Json.round(player.getFoodData().getSaturationLevel()));
		json.addProperty("xp_level", player.experienceLevel);
		Inventory inventory = player.getInventory();
		json.addProperty("selected_slot", "hotbar." + inventory.getSelectedSlot());

		JsonArray items = new JsonArray();
		for (int index = 0; index < inventory.getContainerSize(); index++) {
			ItemStack stack = inventory.getItem(index);
			if (stack.isEmpty()) {
				continue;
			}
			JsonObject item = describeItem(server, stack);
			item.addProperty("slot", slotName(index));
			item.addProperty("index", index);
			items.add(item);
		}
		json.add("inventory", items);

		JsonArray effects = new JsonArray();
		for (MobEffectInstance effect : player.getActiveEffects()) {
			JsonObject e = new JsonObject();
			e.addProperty("id", effect.getEffect().unwrapKey().map(k -> k.identifier().toString()).orElse("?"));
			e.addProperty("amplifier", effect.getAmplifier());
			e.addProperty("duration_ticks", effect.getDuration());
			effects.add(e);
		}
		json.add("effects", effects);
		return json;
	}

	/** Slot names as used by /item replace and /execute if items. */
	private static String slotName(final int index) {
		if (index < Inventory.SELECTION_SIZE) {
			return "hotbar." + index;
		}
		if (index < Inventory.INVENTORY_SIZE) {
			return "inventory." + (index - Inventory.SELECTION_SIZE);
		}
		EquipmentSlot slot = Inventory.EQUIPMENT_SLOT_MAPPING.get(index);
		if (slot == null) {
			return "index." + index;
		}
		return switch (slot) {
			case OFFHAND -> "weapon.offhand";
			case MAINHAND -> "weapon.mainhand";
			case SADDLE -> "saddle";
			default -> "armor." + slot.getName();
		};
	}

	static JsonObject describeItem(final MinecraftServer server, final ItemStack stack) {
		JsonObject item = new JsonObject();
		item.addProperty("id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
		item.addProperty("count", stack.getCount());
		ItemEnchantments enchantments = stack.getEnchantments();
		if (!enchantments.isEmpty()) {
			item.add("enchantments", enchantmentMap(enchantments));
		}
		ItemEnchantments stored = stack.get(DataComponents.STORED_ENCHANTMENTS);
		if (stored != null && !stored.isEmpty()) {
			item.add("stored_enchantments", enchantmentMap(stored));
		}
		if (stack.isDamageableItem()) {
			item.addProperty("damage", stack.getDamageValue());
			item.addProperty("max_damage", stack.getMaxDamage());
		}
		ItemStack.CODEC.encodeStart(server.registryAccess().createSerializationContext(NbtOps.INSTANCE), stack)
			.result()
			.ifPresent(tag -> item.addProperty("snbt", tag.toString()));
		return item;
	}

	private static JsonObject enchantmentMap(final ItemEnchantments enchantments) {
		JsonObject map = new JsonObject();
		for (var entry : enchantments.entrySet()) {
			Holder<Enchantment> holder = entry.getKey();
			map.addProperty(holder.unwrapKey().map(k -> k.identifier().toString()).orElse("?"), entry.getIntValue());
		}
		return map;
	}

	private ServerLevel level(final MinecraftServer server, final JsonObject request) {
		String dimension = Json.getString(request, "dimension", null);
		if (dimension == null) {
			try {
				CommandService.Executor executor = CommandService.resolveExecutor(server, Json.getString(request, "as", null));
				return executor.source().getLevel();
			} catch (BridgeException e) {
				return server.overworld();
			}
		}
		Identifier id = Identifier.tryParse(dimension);
		ServerLevel level = id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
		if (level == null) {
			throw new BridgeException("unknown_dimension", "Unknown dimension '" + dimension + "'");
		}
		return level;
	}

	private static BlockPos inWorld(final ServerLevel level, final BlockPos pos, final String name) {
		if (!level.isInValidBounds(pos)) {
			throw new BridgeException("out_of_world", "'" + name + "' " + pos.toShortString() + " is outside the world (y must be "
				+ level.getMinY() + ".." + level.getMaxY() + ", x/z within ±" + Level.MAX_LEVEL_SIZE + ")");
		}
		return pos;
	}

	private JsonObject block(final MinecraftServer server, final JsonObject request) {
		ServerLevel level = this.level(server, request);
		BlockPos pos = inWorld(level, Json.readPos(request, "pos"), "pos");
		JsonObject json = new JsonObject();
		json.addProperty("ok", true);
		json.addProperty("dimension", level.dimension().identifier().toString());
		json.add("pos", Json.pos(pos));
		BlockState state = level.getBlockState(pos);
		json.addProperty("block", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
		json.addProperty("state", BlockStateParser.serialize(state));
		BlockEntity blockEntity = level.getBlockEntity(pos);
		if (blockEntity != null) {
			json.addProperty("block_entity", blockEntity.saveWithFullMetadata(level.registryAccess()).toString());
		}
		return json;
	}

	private JsonObject box(final MinecraftServer server, final JsonObject request) {
		ServerLevel level = this.level(server, request);
		// Both corners inside the world: also keeps the int loops below far from overflow.
		BlockPos a = inWorld(level, Json.readPos(request, "from"), "from");
		BlockPos b = inWorld(level, Json.readPos(request, "to"), "to");
		BlockPos min = BlockPos.min(a, b);
		BlockPos max = BlockPos.max(a, b);
		int dx = max.getX() - min.getX() + 1;
		int dy = max.getY() - min.getY() + 1;
		int dz = max.getZ() - min.getZ() + 1;
		long volume = (long) dx * dy * dz;
		int limit = this.bridge.config().maxRegionBlocks;
		if (volume > limit) {
			throw new BridgeException("too_large", "Box has " + volume + " blocks; the limit is " + limit + ". Split it into smaller boxes.");
		}
		String mode = Json.getString(request, "mode", "stats");
		boolean list = "list".equals(mode);
		if (!list && !"stats".equals(mode)) {
			throw new BridgeException("bad_request", "'mode' must be stats or list");
		}

		Map<String, Integer> paletteIndex = new LinkedHashMap<>();
		Map<String, Integer> stateCounts = new HashMap<>();
		Map<String, Integer> blockCounts = new HashMap<>();
		JsonArray layers = new JsonArray();
		JsonArray blockEntities = new JsonArray();
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		for (int y = min.getY(); y <= max.getY(); y++) {
			JsonArray rows = new JsonArray();
			for (int z = min.getZ(); z <= max.getZ(); z++) {
				JsonArray row = new JsonArray();
				for (int x = min.getX(); x <= max.getX(); x++) {
					cursor.set(x, y, z);
					BlockState state = level.getBlockState(cursor);
					String stateString = BlockStateParser.serialize(state);
					stateCounts.merge(stateString, 1, Integer::sum);
					blockCounts.merge(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), 1, Integer::sum);
					if (list) {
						row.add(paletteIndex.computeIfAbsent(stateString, s -> paletteIndex.size()));
						if (state.hasBlockEntity()) {
							BlockEntity blockEntity = level.getBlockEntity(cursor);
							if (blockEntity != null) {
								JsonObject be = new JsonObject();
								be.add("pos", Json.pos(cursor));
								be.addProperty("snbt", blockEntity.saveWithFullMetadata(level.registryAccess()).toString());
								blockEntities.add(be);
							}
						}
					}
				}
				rows.add(row);
			}
			layers.add(rows);
		}

		JsonObject json = new JsonObject();
		json.addProperty("ok", true);
		json.addProperty("dimension", level.dimension().identifier().toString());
		json.add("from", Json.pos(min));
		json.add("to", Json.pos(max));
		JsonArray size = new JsonArray();
		size.add(dx);
		size.add(dy);
		size.add(dz);
		json.add("size", size);
		json.addProperty("volume", volume);
		json.add("block_counts", sortedCounts(blockCounts));
		json.add("state_counts", sortedCounts(stateCounts));
		if (list) {
			json.add("palette", Json.strings(paletteIndex.keySet()));
			json.addProperty("order", "blocks[y][z][x], relative to 'from'; values index into 'palette'");
			json.add("blocks", layers);
			json.add("block_entities", blockEntities);
		}
		return json;
	}

	private static JsonObject sortedCounts(final Map<String, Integer> counts) {
		JsonObject json = new JsonObject();
		counts.entrySet().stream()
			.sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
			.forEach(e -> json.addProperty(e.getKey(), e.getValue()));
		return json;
	}

	private JsonObject entities(final MinecraftServer server, final JsonObject request) {
		String selector = Json.getString(request, "selector", "@e[distance=..16]");
		int limit = Json.getInt(request, "limit", 50);
		boolean withNbt = Json.getBool(request, "nbt", false);
		CommandService.Executor executor = CommandService.resolveExecutor(server, Json.getString(request, "as", null));
		// Reading entities changes nothing, so selectors are allowed even if the player lacks command permission.
		CommandSourceStack source = executor.source().withMaximumPermission(LevelBasedPermissionSet.GAMEMASTER).withSuppressedOutput();
		List<? extends Entity> found;
		try {
			found = EntityArgument.entities().parse(new StringReader(selector)).findEntities(source);
		} catch (CommandSyntaxException e) {
			throw new BridgeException("bad_selector", e.getMessage());
		}
		JsonArray list = new JsonArray();
		for (Entity entity : found.subList(0, Math.min(found.size(), limit))) {
			list.add(describeEntity(server, entity, withNbt));
		}
		JsonObject json = new JsonObject();
		json.addProperty("ok", true);
		json.addProperty("selector", selector);
		json.addProperty("total", found.size());
		json.addProperty("truncated", found.size() > limit);
		json.add("entities", list);
		return json;
	}

	private static JsonObject describeEntity(final MinecraftServer server, final Entity entity, final boolean withNbt) {
		JsonObject json = new JsonObject();
		json.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
		json.addProperty("uuid", entity.getStringUUID());
		json.addProperty("name", entity.getPlainTextName());
		if (entity.getCustomName() != null) {
			json.addProperty("custom_name", entity.getCustomName().getString());
		}
		Level level = entity.level();
		json.addProperty("dimension", level.dimension().identifier().toString());
		json.add("pos", Json.vec(entity.position()));
		if (entity instanceof LivingEntity living) {
			json.addProperty("health", Json.round(living.getHealth()));
			json.addProperty("max_health", Json.round(living.getMaxHealth()));
			List<String> equipment = new ArrayList<>();
			for (EquipmentSlot slot : EquipmentSlot.values()) {
				ItemStack stack = living.getItemBySlot(slot);
				if (!stack.isEmpty()) {
					equipment.add(slot.getName() + "=" + BuiltInRegistries.ITEM.getKey(stack.getItem()));
				}
			}
			if (!equipment.isEmpty()) {
				json.add("equipment", Json.strings(equipment));
			}
		}
		if (!entity.entityTags().isEmpty()) {
			json.add("tags", Json.strings(entity.entityTags()));
		}
		if (withNbt) {
			json.addProperty("snbt", NbtPredicate.getEntityTagToCompare(entity).toString());
		}
		return json;
	}
}
