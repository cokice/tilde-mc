package io.github.cokice.tilde.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ContextChain;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.Commands;
import net.minecraft.commands.synchronization.ArgumentTypeInfos;
import org.jspecify.annotations.Nullable;

/** Parse-only analysis shared by the server and client command dispatchers. */
public final class CommandAnalysis {
	private static final String TOKEN_DELIMITERS = " ,[]{}=:\"'()";

	private CommandAnalysis() {
	}

	/** Strips one optional leading slash, so "//set" (WorldEdit) stays "/set". */
	public static String normalize(final String command) {
		return Commands.trimOptionalPrefix(command.strip());
	}

	public static String rootLiteral(final String command) {
		int space = command.indexOf(' ');
		return space < 0 ? command : command.substring(0, space);
	}

	public record Checked<S>(ParseResults<S> parse, @Nullable ContextChain<S> chain, @Nullable CommandSyntaxException error) {
		public boolean ok() {
			return this.error == null && this.chain != null;
		}
	}

	public static <S> Checked<S> check(final CommandDispatcher<S> dispatcher, final S source, final String command) {
		ParseResults<S> parse = dispatcher.parse(command, source);
		CommandSyntaxException error = Commands.getParseException(parse);
		if (error != null) {
			return new Checked<>(parse, null, error);
		}
		Optional<ContextChain<S>> chain = ContextChain.tryFlatten(parse.getContext().build(command));
		if (chain.isEmpty()) {
			// Every token parsed but the last node is not executable: the command is incomplete.
			CommandSyntaxException incomplete = CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().createWithContext(parse.getReader());
			return new Checked<>(parse, null, incomplete);
		}
		return new Checked<>(parse, chain.get(), null);
	}

	/** {@code {ok:true, root, nodes, opaque_arguments?}} for a successful parse. */
	public static <S> JsonObject describeSuccess(final Checked<S> checked) {
		JsonObject result = new JsonObject();
		result.addProperty("ok", true);
		JsonArray contexts = new JsonArray();
		List<String> opaque = new ArrayList<>();
		for (CommandContextBuilder<S> context = checked.parse().getContext(); context != null; context = context.getChild()) {
			JsonArray nodes = new JsonArray();
			for (ParsedCommandNode<S> parsed : context.getNodes()) {
				CommandNode<S> node = parsed.getNode();
				nodes.add(node instanceof LiteralCommandNode ? node.getName() : "<" + node.getName() + ">");
				if (node instanceof ArgumentCommandNode<S, ?> argument && isOpaque(argument.getType())) {
					opaque.add(node.getName());
				}
			}
			contexts.add(nodes);
		}
		JsonArray first = contexts.isEmpty() ? new JsonArray() : contexts.get(0).getAsJsonArray();
		result.addProperty("root", first.isEmpty() ? "" : first.get(0).getAsString());
		result.add("nodes", contexts);
		if (!opaque.isEmpty()) {
			result.add("opaque_arguments", io.github.cokice.tilde.Json.strings(opaque));
			result.addProperty(
				"warning",
				"Arguments " + opaque + " are free text parsed by the mod itself at run time; a passing check only proves the command name and shape. Judge success by the run feedback."
			);
		}
		return result;
	}

	/** Free-form string arguments or argument types the game cannot describe (registered by mods without a serializer). */
	public static boolean isOpaque(final ArgumentType<?> type) {
		if (type instanceof StringArgumentType string) {
			return string.getType() == StringArgumentType.StringType.GREEDY_PHRASE;
		}
		return !ArgumentTypeInfos.isClassRecognized(type.getClass());
	}

	/**
	 * Error object with the game's own message plus hints: the offending token and close matches among the
	 * completions the game would offer at that position.
	 */
	public static <S> JsonObject describeError(final CommandDispatcher<S> dispatcher, final S source, final String command, final CommandSyntaxException error) {
		JsonObject json = new JsonObject();
		json.addProperty("message", error.getRawMessage().getString());
		int cursor = error.getCursor();
		json.addProperty("cursor", cursor);
		if (error.getInput() != null && cursor >= 0) {
			String context = error.getContext();
			if (context != null) {
				json.addProperty("context", context);
			}
			int at = Math.min(cursor, command.length());
			String token = tokenAt(command, at);
			json.addProperty("near", token);
			List<String> options = completionsAt(dispatcher, source, command.substring(0, at));
			if (!options.isEmpty()) {
				List<String> close = closeMatches(token, options);
				if (!close.isEmpty()) {
					json.add("did_you_mean", io.github.cokice.tilde.Json.strings(close));
				}
				json.add("expected", io.github.cokice.tilde.Json.strings(options.subList(0, Math.min(options.size(), 20))));
				json.addProperty("expected_total", options.size());
			}
		}
		return json;
	}

	private static String tokenAt(final String command, final int cursor) {
		int end = cursor;
		while (end < command.length() && TOKEN_DELIMITERS.indexOf(command.charAt(end)) < 0) {
			end++;
		}
		return command.substring(cursor, end);
	}

	private static <S> List<String> completionsAt(final CommandDispatcher<S> dispatcher, final S source, final String prefix) {
		try {
			ParseResults<S> parse = dispatcher.parse(prefix, source);
			CompletableFuture<Suggestions> future = dispatcher.getCompletionSuggestions(parse, prefix.length());
			Suggestions suggestions = future.getNow(null);
			if (suggestions == null) {
				return List.of();
			}
			Set<String> texts = new LinkedHashSet<>();
			for (Suggestion suggestion : suggestions.getList()) {
				texts.add(suggestion.getText());
			}
			return new ArrayList<>(texts);
		} catch (RuntimeException e) {
			return List.of();
		}
	}

	static List<String> closeMatches(final String token, final List<String> options) {
		if (token.isEmpty()) {
			return List.of();
		}
		String needle = stripNamespace(token.toLowerCase(Locale.ROOT));
		record Scored(String text, int distance) {
		}
		List<Scored> scored = new ArrayList<>();
		for (String option : options) {
			String candidate = stripNamespace(option.toLowerCase(Locale.ROOT));
			int distance = candidate.startsWith(needle) || candidate.contains(needle) ? 0 : levenshtein(needle, candidate);
			int allowed = Math.max(2, needle.length() / 3);
			if (distance <= allowed) {
				scored.add(new Scored(option, distance));
			}
		}
		scored.sort(Comparator.comparingInt(Scored::distance).thenComparingInt(s -> s.text().length()));
		return scored.stream().limit(5).map(Scored::text).toList();
	}

	private static String stripNamespace(final String id) {
		return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
	}

	private static int levenshtein(final String a, final String b) {
		int[] previous = new int[b.length() + 1];
		int[] current = new int[b.length() + 1];
		for (int j = 0; j <= b.length(); j++) {
			previous[j] = j;
		}
		for (int i = 1; i <= a.length(); i++) {
			current[0] = i;
			for (int j = 1; j <= b.length(); j++) {
				int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
				current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
			}
			int[] swap = previous;
			previous = current;
			current = swap;
		}
		return previous[b.length()];
	}

	/** Starts completion on the calling thread; the returned future may complete later. */
	public static <S> CompletableFuture<JsonObject> suggest(final CommandDispatcher<S> dispatcher, final S source, final String command, final int cursor, final int limit, final int offset) {
		int at = cursor < 0 ? command.length() : Math.min(cursor, command.length());
		ParseResults<S> parse = dispatcher.parse(command.substring(0, at), source);
		return dispatcher.getCompletionSuggestions(parse, at).thenApply(suggestions -> {
			JsonObject result = new JsonObject();
			result.addProperty("ok", true);
			JsonArray list = new JsonArray();
			List<Suggestion> all = suggestions.getList();
			int start = Math.clamp(offset, 0, all.size());
			int end = start + Math.min(all.size() - start, Math.max(1, limit));
			for (Suggestion suggestion : all.subList(start, end)) {
				JsonObject item = new JsonObject();
				item.addProperty("text", suggestion.getText());
				if (suggestion.getTooltip() != null) {
					item.addProperty("tooltip", suggestion.getTooltip().getString());
				}
				JsonArray range = new JsonArray();
				range.add(suggestion.getRange().getStart());
				range.add(suggestion.getRange().getEnd());
				item.add("range", range);
				list.add(item);
			}
			result.add("suggestions", list);
			result.addProperty("total", all.size());
			result.addProperty("truncated", end < all.size());
			if (end < all.size()) {
				result.addProperty("next_offset", end);
			}
			return result;
		});
	}
}
