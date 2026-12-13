package io.github.cokice.tilde.dump;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import com.mojang.serialization.JsonOps;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.commands.synchronization.ArgumentTypeInfo;
import net.minecraft.commands.synchronization.ArgumentTypeInfos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionProviderCheck;
import org.jspecify.annotations.Nullable;

/**
 * Same format as the vanilla data generator's commands report, but tolerant of mod argument types that
 * have no registered serializer, and with the owning mod of each top-level command.
 */
public final class CommandTreeSerializer {
	private final Map<Path, String> modByPath = new HashMap<>();

	public CommandTreeSerializer() {
		for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
			String id = mod.getMetadata().getId();
			for (Path path : mod.getOrigin().getKind() == net.fabricmc.loader.api.metadata.ModOrigin.Kind.PATH ? mod.getOrigin().getPaths() : List.<Path>of()) {
				this.modByPath.putIfAbsent(path.toAbsolutePath().normalize(), id);
			}
		}
	}

	public <S> JsonObject serializeRoot(final CommandDispatcher<S> dispatcher) {
		JsonObject root = this.serialize(dispatcher, dispatcher.getRoot());
		JsonObject children = root.getAsJsonObject("children");
		if (children != null) {
			for (CommandNode<S> child : dispatcher.getRoot().getChildren()) {
				JsonObject node = children.getAsJsonObject(child.getName());
				String mod = this.ownerMod(child);
				if (node != null && mod != null) {
					node.addProperty("mod", mod);
				}
			}
		}
		return root;
	}

	public <S> JsonObject serialize(final CommandDispatcher<S> dispatcher, final CommandNode<S> node) {
		JsonObject result = new JsonObject();
		switch (node) {
			case RootCommandNode<S> ignored -> result.addProperty("type", "root");
			case LiteralCommandNode<S> ignored -> result.addProperty("type", "literal");
			case ArgumentCommandNode<S, ?> argument -> serializeArgument(result, argument.getType());
			default -> result.addProperty("type", "unknown");
		}

		Collection<CommandNode<S>> children = node.getChildren();
		if (!children.isEmpty()) {
			JsonObject childrenJson = new JsonObject();
			for (CommandNode<S> child : children) {
				childrenJson.add(child.getName(), this.serialize(dispatcher, child));
			}
			result.add("children", childrenJson);
		}
		if (node.getCommand() != null) {
			result.addProperty("executable", true);
		}
		if (node.getRequirement() instanceof PermissionProviderCheck<?> permissionCheck) {
			PermissionCheck.CODEC.encodeStart(JsonOps.INSTANCE, permissionCheck.test()).result().ifPresent(p -> result.add("permissions", p));
		}
		if (node.getRedirect() != null) {
			Collection<String> path = dispatcher.getPath(node.getRedirect());
			JsonArray target = new JsonArray();
			path.forEach(target::add);
			result.add("redirect", target);
		}
		return result;
	}

	private static void serializeArgument(final JsonObject result, final ArgumentType<?> type) {
		result.addProperty("type", "argument");
		if (!ArgumentTypeInfos.isClassRecognized(type.getClass())) {
			result.addProperty("parser", "unregistered:" + type.getClass().getName());
			addExamples(result, type);
			return;
		}
		try {
			serializeKnown(result, type);
		} catch (RuntimeException e) {
			result.addProperty("parser", "unserializable:" + type.getClass().getName());
		}
		addExamples(result, type);
	}

	private static <T extends ArgumentType<?>> void serializeKnown(final JsonObject result, final T argument) {
		ArgumentTypeInfo.Template<T> template = ArgumentTypeInfos.unpack(argument);
		result.addProperty("parser", String.valueOf(BuiltInRegistries.COMMAND_ARGUMENT_TYPE.getKey(template.type())));
		JsonObject properties = new JsonObject();
		serializeTemplate(properties, template.type(), template);
		if (!properties.isEmpty()) {
			result.add("properties", properties);
		}
	}

	@SuppressWarnings("unchecked")
	private static <A extends ArgumentType<?>, T extends ArgumentTypeInfo.Template<A>> void serializeTemplate(
		final JsonObject result, final ArgumentTypeInfo<A, T> info, final ArgumentTypeInfo.Template<A> template
	) {
		info.serializeToJson((T) template, result);
	}

	private static void addExamples(final JsonObject result, final ArgumentType<?> type) {
		try {
			Collection<String> examples = type.getExamples();
			if (examples != null && !examples.isEmpty()) {
				JsonArray array = new JsonArray();
				examples.stream().limit(5).forEach(array::add);
				result.add("examples", array);
			}
		} catch (RuntimeException ignored) {
		}
	}

	/** Finds the mod jar that defines the command implementation of this node or its first executable descendant. */
	private <S> @Nullable String ownerMod(final CommandNode<S> node) {
		List<CommandNode<S>> queue = new ArrayList<>();
		Set<CommandNode<S>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		queue.add(node);
		seen.add(node);
		for (int i = 0; i < queue.size() && i < 2048; i++) {
			CommandNode<S> current = queue.get(i);
			if (current.getCommand() != null) {
				return this.modOf(current.getCommand().getClass());
			}
			// Aliases such as /tp -> /teleport are bare redirects; follow them (but never back to the root).
			CommandNode<S> redirect = current.getRedirect();
			if (redirect != null && !(redirect instanceof RootCommandNode) && seen.add(redirect)) {
				queue.add(redirect);
			}
			for (CommandNode<S> child : current.getChildren()) {
				if (seen.add(child)) {
					queue.add(child);
				}
			}
		}
		return null;
	}

	private @Nullable String modOf(final Class<?> cls) {
		try {
			CodeSource source = cls.getProtectionDomain().getCodeSource();
			if (source == null || source.getLocation() == null) {
				return null;
			}
			Path path = Path.of(source.getLocation().toURI()).toAbsolutePath().normalize();
			String id = this.modByPath.get(path);
			if (id != null) {
				return id;
			}
			// Dev environments use directories; fall back to the longest matching prefix.
			String best = null;
			int bestLength = -1;
			for (Map.Entry<Path, String> entry : this.modByPath.entrySet()) {
				if (path.startsWith(entry.getKey()) && entry.getKey().getNameCount() > bestLength) {
					best = entry.getValue();
					bestLength = entry.getKey().getNameCount();
				}
			}
			return best;
		} catch (URISyntaxException | RuntimeException e) {
			return null;
		}
	}
}
