package io.github.cokice.tilde.dump;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.serialization.JsonOps;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.Property;
import org.jspecify.annotations.Nullable;

/**
 * Collects what the assistant's search needs from the running game: command tree, help, registries and translations
 * (English and Chinese). Kept in memory only, in {@link io.github.cokice.tilde.agent.Catalog}.
 */
public final class Dumper {
	private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
		Thread thread = new Thread(r, "tilde-dump");
		thread.setDaemon(true);
		return thread;
	});

	private Dumper() {
	}

	/** One translated registry entry, resolved to en/zh once the language files are loaded. */
	private record Named(String id, String type, String key) {
	}

	/**
	 * Must be called on the server thread, which collects the command tree, help and registries; translations are
	 * loaded and the catalog rebuilt on a background thread.
	 */
	public static void dumpAll(final MinecraftServer server) {
		long start = System.nanoTime();
		CommandDispatcher<CommandSourceStack> dispatcher = server.getCommands().getDispatcher();
		JsonObject commands = new CommandTreeSerializer().serializeRoot(dispatcher);
		JsonObject help = help(dispatcher, server.createCommandSourceStack());
		List<Named> named = new ArrayList<>();
		JsonObject registries = registries(server.registryAccess(), named);
		List<JsonObject> recipes = recipes(server);
		Tilde.LOGGER.info("[tilde] collected game data in {} ms", (System.nanoTime() - start) / 1_000_000);

		CompletableFuture.runAsync(() -> {
			try {
				Tilde.get().agent().catalog().update(registries, lang(named), help, commands);
				Tilde.get().agent().recipes().update(recipes, registries.getAsJsonObject("items").keySet(), registries.getAsJsonObject("tags").getAsJsonObject("item"));
			} catch (Exception e) {
				Tilde.LOGGER.error("[tilde] failed to build the search catalog", e);
			}
		}, WORKER);
	}

	// ---------------------------------------------------------------- recipes

	/** {@code {id, recipe}} for every loaded recipe a codec can write; a mod's broken recipe only loses that recipe. */
	private static List<JsonObject> recipes(final MinecraftServer server) {
		RegistryOps<JsonElement> ops = server.registryAccess().createSerializationContext(JsonOps.INSTANCE);
		List<JsonObject> recipes = new ArrayList<>();
		int skipped = 0;
		for (RecipeHolder<?> holder : server.getRecipeManager().getRecipes()) {
			try {
				Optional<JsonElement> json = Recipe.CODEC.encodeStart(ops, holder.value()).result();
				if (json.isPresent() && json.get().isJsonObject()) {
					JsonObject entry = new JsonObject();
					entry.addProperty("id", holder.id().identifier().toString());
					entry.add("recipe", json.get());
					recipes.add(entry);
				} else {
					skipped++;
				}
			} catch (RuntimeException e) {
				skipped++;
			}
		}
		if (skipped > 0) {
			Tilde.LOGGER.info("[tilde] {} recipes could not be written as JSON and are not searchable", skipped);
		}
		return recipes;
	}

	// ---------------------------------------------------------------- help

	private static <S> JsonObject help(final CommandDispatcher<S> dispatcher, final S source) {
		JsonObject help = new JsonObject();
		Map<CommandNode<S>, String> smart = dispatcher.getSmartUsage(dispatcher.getRoot(), source);
		List<CommandNode<S>> roots = new ArrayList<>(dispatcher.getRoot().getChildren());
		roots.sort(Comparator.comparing(CommandNode::getName));
		for (CommandNode<S> node : roots) {
			JsonObject entry = new JsonObject();
			String usage = smart.get(node);
			entry.addProperty("usage", usage != null ? usage : node.getName());
			String[] all = dispatcher.getAllUsage(node, source, false);
			JsonArray forms = new JsonArray();
			for (int i = 0; i < all.length && i < 100; i++) {
				forms.add(all[i].isEmpty() ? node.getName() : node.getName() + " " + all[i]);
			}
			entry.add("forms", forms);
			if (all.length > 100) {
				entry.addProperty("forms_truncated", all.length);
			}
			help.add(node.getName(), entry);
		}
		return help;
	}

	// ---------------------------------------------------------------- registries

	private static JsonObject registries(final RegistryAccess access, final List<Named> named) {
		JsonObject json = new JsonObject();

		Registry<Item> items = access.lookupOrThrow(Registries.ITEM);
		JsonObject itemsJson = new JsonObject();
		for (Item item : items) {
			String id = items.getKey(item).toString();
			JsonObject entry = new JsonObject();
			entry.addProperty("name_key", item.getDescriptionId());
			entry.addProperty("max_stack", item.getDefaultMaxStackSize());
			Integer maxDamage = item.components().get(DataComponents.MAX_DAMAGE);
			if (maxDamage != null) {
				entry.addProperty("max_damage", maxDamage);
			}
			itemsJson.add(id, entry);
			named.add(new Named(id, "item", item.getDescriptionId()));
		}
		json.add("items", itemsJson);

		Registry<Block> blocks = access.lookupOrThrow(Registries.BLOCK);
		JsonObject blocksJson = new JsonObject();
		for (Block block : blocks) {
			String id = blocks.getKey(block).toString();
			JsonObject entry = new JsonObject();
			entry.addProperty("name_key", block.getDescriptionId());
			JsonObject properties = new JsonObject();
			for (Property<?> property : block.getStateDefinition().getProperties()) {
				properties.add(property.getName(), propertyValues(property));
			}
			if (!properties.isEmpty()) {
				entry.add("properties", properties);
				entry.addProperty("default_state", BlockStateParser.serialize(block.defaultBlockState()));
			}
			if (block.defaultBlockState().hasBlockEntity()) {
				entry.addProperty("has_block_entity", true);
			}
			Item asItem = block.asItem();
			if (asItem != Items.AIR) {
				entry.addProperty("item", items.getKey(asItem).toString());
			}
			blocksJson.add(id, entry);
			named.add(new Named(id, "block", block.getDescriptionId()));
		}
		json.add("blocks", blocksJson);

		Registry<Enchantment> enchantments = access.lookupOrThrow(Registries.ENCHANTMENT);
		JsonObject enchantmentsJson = new JsonObject();
		for (Holder.Reference<Enchantment> holder : enchantments.listElements().toList()) {
			Enchantment enchantment = holder.value();
			String id = holder.key().identifier().toString();
			JsonObject entry = new JsonObject();
			String key = translationKey(enchantment.description());
			if (key != null) {
				entry.addProperty("name_key", key);
				named.add(new Named(id, "enchantment", key));
			}
			Enchantment.EnchantmentDefinition definition = enchantment.definition();
			entry.addProperty("max_level", definition.maxLevel());
			entry.addProperty("weight", definition.weight());
			entry.add("supported_items", ids(definition.supportedItems()));
			definition.primaryItems().ifPresent(primary -> entry.add("primary_items", ids(primary)));
			entry.add("exclusive_set", ids(enchantment.exclusiveSet()));
			JsonArray slots = new JsonArray();
			for (EquipmentSlotGroup slot : definition.slots()) {
				slots.add(slot.getSerializedName());
			}
			entry.add("slots", slots);
			enchantmentsJson.add(id, entry);
		}
		json.add("enchantments", enchantmentsJson);

		Registry<EntityType<?>> entities = access.lookupOrThrow(Registries.ENTITY_TYPE);
		JsonObject entitiesJson = new JsonObject();
		for (EntityType<?> type : entities) {
			String id = entities.getKey(type).toString();
			JsonObject entry = new JsonObject();
			entry.addProperty("name_key", type.getDescriptionId());
			entry.addProperty("category", type.getCategory().getSerializedName());
			entry.addProperty("summonable", type.canSummon());
			entitiesJson.add(id, entry);
			named.add(new Named(id, "entity_type", type.getDescriptionId()));
		}
		json.add("entity_types", entitiesJson);

		Registry<MobEffect> effects = access.lookupOrThrow(Registries.MOB_EFFECT);
		JsonObject effectsJson = new JsonObject();
		for (MobEffect effect : effects) {
			String id = effects.getKey(effect).toString();
			JsonObject entry = new JsonObject();
			entry.addProperty("name_key", effect.getDescriptionId());
			entry.addProperty("category", effect.getCategory().name().toLowerCase(java.util.Locale.ROOT));
			effectsJson.add(id, entry);
			named.add(new Named(id, "mob_effect", effect.getDescriptionId()));
		}
		json.add("mob_effects", effectsJson);

		Registry<Biome> biomes = access.lookupOrThrow(Registries.BIOME);
		for (Identifier biome : sortedKeys(biomes)) {
			named.add(new Named(biome.toString(), "biome", "biome." + biome.getNamespace() + "." + biome.getPath()));
		}

		json.add("data_component_types", Json.strings(sortedKeys(access.lookupOrThrow(Registries.DATA_COMPONENT_TYPE)).stream().map(Identifier::toString).toList()));

		JsonObject tags = new JsonObject();
		tags.add("item", tags(items));
		tags.add("block", tags(blocks));
		tags.add("entity_type", tags(entities));
		tags.add("enchantment", tags(enchantments));
		json.add("tags", tags);

		// Every other registry (biomes, dimensions, sounds, particles, loot tables...): ids only.
		JsonObject others = new JsonObject();
		List<ResourceKey<? extends Registry<?>>> detailed = List.of(Registries.ITEM, Registries.BLOCK, Registries.ENCHANTMENT, Registries.ENTITY_TYPE, Registries.MOB_EFFECT, Registries.DATA_COMPONENT_TYPE);
		access.registries()
			.filter(entry -> !detailed.contains(entry.key()))
			.sorted(Comparator.comparing(entry -> entry.key().identifier().toString()))
			.forEach(entry -> others.add(entry.key().identifier().toString(), Json.strings(sortedKeys(entry.value()).stream().map(Identifier::toString).toList())));
		json.add("other", others);
		return json;
	}

	private static List<Identifier> sortedKeys(final Registry<?> registry) {
		return registry.keySet().stream().sorted(Comparator.comparing(Identifier::toString)).toList();
	}

	private static <T extends Comparable<T>> JsonArray propertyValues(final Property<T> property) {
		JsonArray values = new JsonArray();
		for (T value : property.getPossibleValues()) {
			values.add(property.getName(value));
		}
		return values;
	}

	private static <T> JsonArray ids(final HolderSet<T> set) {
		JsonArray array = new JsonArray();
		set.stream().forEach(holder -> holder.unwrapKey().ifPresent(key -> array.add(key.identifier().toString())));
		return array;
	}

	private static <T> JsonObject tags(final Registry<T> registry) {
		JsonObject json = new JsonObject();
		registry.getTags()
			.sorted(Comparator.comparing(tag -> tag.key().location().toString()))
			.forEach(tag -> json.add("#" + tag.key().location(), ids(tag)));
		return json;
	}

	private static @Nullable String translationKey(final Component component) {
		return component.getContents() instanceof TranslatableContents translatable ? translatable.getKey() : null;
	}

	// ---------------------------------------------------------------- lang

	/**
	 * {@code {id: {en, zh, key, type}}}. When the same id names different things (block "wheat" = "Wheat Crops",
	 * item "wheat" = "Wheat"), the first type wins and the others are listed under "also".
	 */
	private static JsonObject lang(final List<Named> named) {
		LangLoader lang = LangLoader.load();
		JsonObject json = new JsonObject();
		for (Named entry : named) {
			JsonObject value = new JsonObject();
			value.addProperty("type", entry.type());
			value.addProperty("key", entry.key());
			String en = lang.en.get(entry.key());
			String zh = lang.zh.get(entry.key());
			if (en != null) {
				value.addProperty("en", en);
			}
			if (zh != null) {
				value.addProperty("zh", zh);
			}
			if (entry.type().equals("item") || entry.type().equals("block")) {
				String description = lang.description(entry.key(), entry.id());
				if (description != null) {
					value.addProperty("description", description);
				}
			}
			JsonObject existing = json.getAsJsonObject(entry.id());
			if (existing == null) {
				json.add(entry.id(), value);
			} else if (!existing.get("key").getAsString().equals(entry.key())) {
				JsonArray also = existing.has("also") ? existing.getAsJsonArray("also") : new JsonArray();
				also.add(value);
				existing.add("also", also);
			} else {
				existing.addProperty("type", existing.get("type").getAsString() + "," + entry.type());
			}
		}
		JsonObject meta = new JsonObject();
		meta.addProperty("en_keys", lang.en.size());
		meta.addProperty("zh_keys", lang.zh.size());
		meta.addProperty("vanilla_zh_source", lang.vanillaZhSource == null ? "missing" : lang.vanillaZhSource);
		JsonObject result = new JsonObject();
		result.add("_meta", meta);
		for (Map.Entry<String, com.google.gson.JsonElement> e : json.entrySet()) {
			result.add(e.getKey(), e.getValue());
		}
		return result;
	}
}
