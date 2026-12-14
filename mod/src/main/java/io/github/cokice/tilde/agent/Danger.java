package io.github.cokice.tilde.agent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * Decides which commands need the player's confirmation before they run.
 * Enforced in code, never left to the model. Only reads the command text plus facts supplied through {@link Context}.
 */
public final class Danger {
	public static final int FILL_CLONE_LIMIT = 4096;
	public static final int WORLDEDIT_REGION_LIMIT = 50000;

	private static final Map<String, String> ALWAYS_CONFIRM = Map.ofEntries(
		Map.entry("kill", "会杀死实体"),
		Map.entry("setworldspawn", "会修改世界出生点"),
		Map.entry("op", "会修改管理员权限"),
		Map.entry("deop", "会修改管理员权限"),
		Map.entry("stop", "会关闭服务器"),
		Map.entry("save-off", "会关闭自动保存"),
		Map.entry("ban", "会封禁玩家"),
		Map.entry("ban-ip", "会封禁 IP"),
		Map.entry("pardon", "会解封玩家"),
		Map.entry("pardon-ip", "会解封 IP"),
		Map.entry("kick", "会踢出玩家"),
		Map.entry("whitelist", "会修改白名单"),
		Map.entry("publish", "会对局域网开放世界"),
		Map.entry("transfer", "会把玩家转移到其他服务器"),
		Map.entry("defaultgamemode", "会修改默认游戏模式")
	);
	/** WorldEdit roots as the game sees them ("//set" arrives as "/set"). */
	private static final Map<String, String> WORLDEDIT_ALWAYS = Map.of(
		"/set", "WorldEdit 会替换整个选区",
		"/replace", "WorldEdit 会替换选区内的方块",
		"/rep", "WorldEdit 会替换选区内的方块",
		"/re", "WorldEdit 会替换选区内的方块",
		"/regen", "WorldEdit 会重新生成选区地形",
		"/cut", "WorldEdit 会剪切（清空）选区"
	);
	private static final Set<String> WORLDEDIT_REGION_OPS = Set.of(
		"/walls", "/faces", "/outline", "/overlay", "/smooth", "/naturalize", "/move", "/stack", "/hollow",
		"/center", "/middle", "/deform", "/forest", "/flora", "/line", "/curve", "/generate", "/gen", "/g",
		"/setbiome", "/snowsmooth"
	);
	private static final Set<String> WORLDEDIT_READ_ONLY = Set.of(
		"/help", "/size", "/count", "/distr", "/pos1", "/pos2", "/hpos1", "/hpos2", "/sel", "/desel", "/deselect",
		"/expand", "/contract", "/shift", "/outset", "/inset", "/chunk", "/wand", "/calc", "/calculate", "/eval"
	);
	private static final Set<String> READ_ONLY_ROOTS = Set.of(
		"help", "list", "seed", "locate", "say", "tellraw", "msg", "tell", "w", "me", "teammsg", "tm", "title",
		"particle", "playsound", "stopsound"
	);
	private static final Set<String> EXECUTE_POSITION_MODIFIERS = Set.of("as", "at", "positioned", "rotated", "facing", "anchored", "align", "in", "on", "summon");

	private Danger() {
	}

	/**
	 * Facts about the environment; suppliers are only called when a rule needs them. {@code readFunction} gives a
	 * function's lines and {@code functionTag} a function tag's direct values (may include "#tag"); null = unknown.
	 * {@code modCommandRisk} gets a command's tokens and returns why a mod's command needs asking, or null when it is
	 * vanilla or the player already allowed it: no rule here can know what a mod's command does.
	 */
	public record Context(
		@Nullable String executor,
		List<String> playersOnline,
		Supplier<double @Nullable []> playerPos,
		Supplier<@Nullable Integer> worldEditSelectionSize,
		Function<String, @Nullable List<String>> readFunction,
		Function<String, @Nullable List<String>> functionTag,
		Function<List<String>, @Nullable String> modCommandRisk
	) {
		public Context(final @Nullable String executor, final List<String> playersOnline, final Supplier<double @Nullable []> playerPos,
			final Supplier<@Nullable Integer> worldEditSelectionSize, final Function<String, @Nullable List<String>> readFunction,
			final Function<String, @Nullable List<String>> functionTag) {
			this(executor, playersOnline, playerPos, worldEditSelectionSize, readFunction, functionTag, tokens -> null);
		}

		public Context(final @Nullable String executor, final List<String> playersOnline, final Supplier<double @Nullable []> playerPos,
			final Supplier<@Nullable Integer> worldEditSelectionSize, final Function<String, @Nullable List<String>> readFunction) {
			this(executor, playersOnline, playerPos, worldEditSelectionSize, readFunction, id -> null);
		}

		public static Context of(final @Nullable String executor, final List<String> playersOnline) {
			return new Context(executor, playersOnline, () -> null, () -> null, id -> null);
		}
	}

	/** Most nested function calls followed, and most function bodies read, for one command. */
	private static final int MAX_CALL_DEPTH = 16;
	private static final int MAX_FUNCTIONS = 256;

	/** State of one assessment through function calls: the current call path (to cut cycles) and a budget. */
	private static final class Walk {
		final List<String> path = new ArrayList<>();
		int functionsRead;
		long blocks;
		@Nullable Supplier<@Nullable Integer> clipboardSize;

		void count(final @Nullable Number volume) {
			if (volume != null && volume.longValue() > 0 && blocks <= FILL_CLONE_LIMIT) {
				blocks += Math.min(volume.longValue(), FILL_CLONE_LIMIT + 1L);
			}
		}
	}

	/** Area and permission are independent. Even Bypass backs up large edits, while /kill alone never does. */
	record Assessment(List<String> risks, boolean largeEdit) {
	}

	static Assessment analyze(final String command, final Context context, final Supplier<@Nullable Integer> clipboardSize) {
		Walk walk = new Walk();
		walk.clipboardSize = clipboardSize;
		List<String> risks = assess(command, context, walk, Scope.NONE);
		return new Assessment(risks, walk.blocks > FILL_CLONE_LIMIT);
	}

	/**
	 * What the enclosing 'execute' modifiers (and functions called through them) changed: position, who '@s' is, and
	 * whether the modifiers themselves write something ('store', 'summon').
	 */
	private record Scope(boolean positionChanged, List<String> executorTargets, boolean sideEffects) {
		static final Scope NONE = new Scope(false, List.of(), false);

		Scope with(final List<String> modifiers) {
			boolean position = this.positionChanged;
			boolean effects = this.sideEffects;
			List<String> targets = new ArrayList<>(this.executorTargets);
			for (int i = 0; i < modifiers.size(); i++) {
				String token = modifiers.get(i);
				position |= EXECUTE_POSITION_MODIFIERS.contains(token);
				effects |= token.equals("store") || token.equals("summon");
				if (token.equals("as") && i + 1 < modifiers.size()) {
					targets.add(modifiers.get(i + 1));
				}
			}
			return new Scope(position, List.copyOf(targets), effects);
		}
	}

	private record Inner(List<String> tokens, Scope scope) {
	}

	public static String normalize(final String command) {
		String trimmed = command.strip();
		return trimmed.startsWith("/") ? trimmed.substring(1) : trimmed;
	}

	/** Split on spaces outside brackets and quotes, so NBT and item components stay in one token. */
	public static List<String> tokenize(final String command) {
		List<String> tokens = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		int depth = 0;
		char quote = 0;
		for (int i = 0; i < command.length(); i++) {
			char c = command.charAt(i);
			if (quote != 0) {
				current.append(c);
				if (c == '\\' && i + 1 < command.length()) {
					current.append(command.charAt(++i));
				} else if (c == quote) {
					quote = 0;
				}
			} else if (c == '"' || c == '\'') {
				quote = c;
				current.append(c);
			} else if (c == '[' || c == '{' || c == '(') {
				depth++;
				current.append(c);
			} else if (c == ']' || c == '}' || c == ')') {
				depth = Math.max(0, depth - 1);
				current.append(c);
			} else if (c == ' ' && depth == 0) {
				if (!current.isEmpty()) {
					tokens.add(current.toString());
					current.setLength(0);
				}
			} else {
				current.append(c);
			}
		}
		if (!current.isEmpty()) {
			tokens.add(current.toString());
		}
		return tokens;
	}

	/**
	 * Peels 'execute ... run X' layers. A "run" token may also be an argument (a score holder named "run"), so every
	 * "run" is tried as the split point and all resulting inner commands are returned: the real one is always among them.
	 */
	private static List<Inner> innermost(final String command, final Scope inherited) {
		List<Inner> out = new ArrayList<>();
		peel(tokenize(normalize(command)), inherited, out);
		return out;
	}

	private static void peel(final List<String> tokens, final Scope scope, final List<Inner> out) {
		if (tokens.isEmpty() || !tokens.getFirst().equals("execute")) {
			out.add(new Inner(tokens, scope));
			return;
		}
		boolean split = false;
		for (int i = 1; i < tokens.size(); i++) {
			// "execute if|unless function <id>" runs that function to test its result.
			if (i + 1 < tokens.size() && tokens.get(i).equals("function")
					&& (tokens.get(i - 1).equals("if") || tokens.get(i - 1).equals("unless"))) {
				out.add(new Inner(List.of("function", tokens.get(i + 1)), scope.with(tokens.subList(1, i))));
			}
			if (tokens.get(i).equals("run")) {
				split = true;
				peel(tokens.subList(i + 1, tokens.size()), scope.with(tokens.subList(1, i)), out);
				// A nested execute has already visited every remaining split point.
				if (i + 1 < tokens.size() && tokens.get(i + 1).equals("execute")) {
					break;
				}
			}
		}
		if (!split) {
			out.add(new Inner(tokens, scope.with(tokens.subList(1, tokens.size())))); // condition-only execute
		}
	}

	// ---------------------------------------------------------------- coordinates

	private enum Kind { ABS, REL, LOCAL }

	private record Coordinate(Kind kind, double value) {
	}

	private static Coordinate coordinate(final String token) {
		if (token.startsWith("^")) {
			return new Coordinate(Kind.LOCAL, 0);
		}
		if (token.startsWith("~")) {
			String rest = token.substring(1);
			return new Coordinate(Kind.REL, rest.isEmpty() ? 0 : Double.parseDouble(rest));
		}
		return new Coordinate(Kind.ABS, Double.parseDouble(token));
	}

	/** Volume of the block box between two coordinate triples, or null when it cannot be known. */
	public static @Nullable Long boxVolume(final List<String> cornerA, final List<String> cornerB, final double @Nullable [] origin) {
		long volume = 1;
		try {
			for (int axis = 0; axis < 3; axis++) {
				Coordinate a = coordinate(cornerA.get(axis));
				Coordinate b = coordinate(cornerB.get(axis));
				if (a.kind() == Kind.LOCAL || b.kind() == Kind.LOCAL) {
					return null;
				}
				double valueA = a.value();
				double valueB = b.value();
				if (a.kind() != b.kind()) {
					if (origin == null) {
						return null;
					}
					valueA = a.kind() == Kind.REL ? valueA + origin[axis] : valueA;
					valueB = b.kind() == Kind.REL ? valueB + origin[axis] : valueB;
				}
				volume *= Math.abs((long) Math.floor(valueA) - (long) Math.floor(valueB)) + 1;
			}
		} catch (NumberFormatException e) {
			return null;
		}
		return volume;
	}

	private static boolean isCoordinate(final String token) {
		try {
			coordinate(token);
			return true;
		} catch (NumberFormatException e) {
			return false;
		}
	}

	// ---------------------------------------------------------------- targets

	/** True when a selector or name could select a player other than the one running the command. */
	private static boolean mayHitOtherPlayers(final String target, final Context context, final Scope scope) {
		boolean othersOnline = context.playersOnline().stream().anyMatch(p -> !p.equals(context.executor()));
		if (target.startsWith("@")) {
			if (target.startsWith("@s")) {
				return scope.executorTargets().stream().anyMatch(t -> mayHitOtherPlayers(t, context, Scope.NONE));
			}
			return othersOnline || context.executor() == null;
		}
		return !target.equals(context.executor());
	}

	// ---------------------------------------------------------------- rules

	/** Reasons (Chinese) why this command needs confirmation; empty means it may run directly. */
	public static List<String> assess(final String command, final Context context) {
		return assess(command, context, new Walk(), Scope.NONE);
	}

	/** {@code inherited}: the execute scope a function was called with, so "execute as Alex run function x" judges x as Alex. */
	private static List<String> assess(final String command, final Context context, final Walk walk, final Scope inherited) {
		Set<String> reasons = new LinkedHashSet<>();
		for (Inner inner : innermost(command, inherited)) {
			reasons.addAll(rules(inner, context, walk));
		}
		return new ArrayList<>(reasons);
	}

	private static List<String> rules(final Inner inner, final Context context, final Walk walk) {
		List<String> tokens = inner.tokens();
		List<String> reasons = new ArrayList<>();
		if (tokens.isEmpty()) {
			return reasons;
		}
		String root = tokens.getFirst();
		List<String> args = tokens.subList(1, tokens.size());
		Scope scope = inner.scope();

		if (ALWAYS_CONFIRM.containsKey(root)) {
			reasons.add(ALWAYS_CONFIRM.get(root));
		} else if (root.equals("gamerule") && args.size() >= 2) {
			reasons.add("会修改游戏规则 " + args.getFirst());
		} else if (root.equals("difficulty") && !args.isEmpty()) {
			reasons.add("会修改难度");
		} else if (root.equals("datapack") && !args.isEmpty() && args.getFirst().equals("disable")) {
			reasons.add("会禁用数据包");
		} else if (root.equals("fill") || root.equals("clone")) {
			reasons.addAll(fillClone(root, args, context, scope, walk));
		} else if (root.equals("tp") || root.equals("teleport")) {
			String target = teleportTarget(args);
			if (target != null && mayHitOtherPlayers(target, context, scope)) {
				reasons.add("会传送其他玩家（" + target + "）");
			} else if (target == null && !scope.executorTargets().isEmpty() && mayHitOtherPlayers("@s", context, scope)) {
				reasons.add("会传送其他玩家（execute as " + String.join(", ", scope.executorTargets()) + "）");
			}
		} else if (root.equals("clear")) {
			String target = args.isEmpty() ? "@s" : args.getFirst();
			if (mayHitOtherPlayers(target, context, scope)) {
				reasons.add("会清空其他玩家的物品（" + target + "）");
			}
		} else if (WORLDEDIT_ALWAYS.containsKey(root)) {
			reasons.add(WORLDEDIT_ALWAYS.get(root));
			if (walk.clipboardSize != null) {
				walk.count(context.worldEditSelectionSize().get());
			}
		} else if (root.equals("/paste")) {
			boolean selectOnly = args.stream().anyMatch(a -> a.startsWith("-") && a.substring(1).contains("n"));
			if (!selectOnly) {
				reasons.add("WorldEdit 粘贴会覆盖目标位置（不带 -n）");
				if (walk.clipboardSize != null) {
					walk.count(walk.clipboardSize.get());
				}
			}
		} else if (WORLDEDIT_REGION_OPS.contains(root)) {
			Integer size = context.worldEditSelectionSize().get();
			if (size != null && !root.equals("/center") && !root.equals("/middle")) {
				walk.count((long) size * (root.equals("/stack") ? stackCopies(args) : 1));
			}
			if (size == null) {
				reasons.add("WorldEdit 区域操作，但无法确定选区大小");
			} else if (size > WORLDEDIT_REGION_LIMIT) {
				reasons.add("WorldEdit 选区有 " + size + " 格，超过 " + WORLDEDIT_REGION_LIMIT);
			}
		} else if (root.equals("function") && !args.isEmpty()) {
			reasons.addAll(function(args.getFirst(), context, walk, scope));
		} else if (!WORLDEDIT_READ_ONLY.contains(root) && !(!args.isEmpty() && args.getFirst().equals("help"))) {
			if (root.equals("setblock")) {
				walk.count(1);
			} else if (root.equals("fillbiome") && args.size() >= 6) {
				walk.count(regionVolume(args, 0, context, scope));
			}
			String risk = context.modCommandRisk().apply(tokens);
			if (risk != null) {
				reasons.add(risk);
			}
		}
		return reasons;
	}

	private static int stackCopies(final List<String> args) {
		for (String token : args) {
			if (!token.startsWith("-")) {
				try {
					return Math.max(1, Integer.parseInt(token));
				} catch (NumberFormatException ignored) {
					break;
				}
			}
		}
		return 1;
	}

	private static @Nullable Long regionVolume(final List<String> args, final int start, final Context context, final Scope scope) {
		double[] origin = scope.positionChanged() || context.executor() == null ? null : context.playerPos().get();
		return boxVolume(args.subList(start, start + 3), args.subList(start + 3, start + 6), origin);
	}

	private static List<String> fillClone(final String root, final List<String> args, final Context context, final Scope scope, final Walk walk) {
		int start = root.equals("clone") && !args.isEmpty() && args.getFirst().equals("from") ? 2 : 0;
		if (args.size() < start + 6) {
			return List.of();
		}
		Long volume = regionVolume(args, start, context, scope);
		walk.count(volume);
		if (volume == null) {
			return List.of(root + " 的范围无法确定（用了 ^ 坐标或 execute 改了位置）");
		}
		if (volume > FILL_CLONE_LIMIT) {
			return List.of(root + " 会影响 " + volume + " 格，超过 " + FILL_CLONE_LIMIT);
		}
		return List.of();
	}

	/** The entity being teleported, or null when the executor teleports itself. */
	private static @Nullable String teleportTarget(final List<String> args) {
		if (args.size() <= 1) {
			return null;
		}
		if (args.size() >= 3 && isCoordinate(args.get(0)) && isCoordinate(args.get(1)) && isCoordinate(args.get(2))) {
			return null;
		}
		return args.getFirst();
	}

	private static String qualified(final String id) {
		return id.contains(":") ? id : "minecraft:" + id;
	}

	/**
	 * Risks of the commands a function (or every function in a "#tag") runs. Whatever cannot be read completely (an
	 * unknown function or tag, too deep or too many calls) is itself a reason to ask: unchecked is not safe.
	 */
	private static List<String> function(final String target, final Context context, final Walk walk, final Scope scope) {
		boolean tag = target.startsWith("#");
		String id = qualified(tag ? target.substring(1) : target);
		String key = (tag ? "#" : "") + id;
		if (walk.path.contains(key)) {
			return List.of(); // a call cycle: the commands on it are being checked further up
		}
		if (walk.path.size() >= MAX_CALL_DEPTH || walk.functionsRead >= MAX_FUNCTIONS) {
			return List.of("函数调用太深或太多，无法检查完（" + key + "）");
		}
		walk.functionsRead++;
		walk.path.add(key);
		try {
			List<String> reasons = new ArrayList<>();
			if (tag) {
				List<String> members = context.functionTag().apply(id);
				if (members == null) {
					return List.of("无法读取函数标签 #" + id + " 的内容");
				}
				for (String member : members) {
					reasons.addAll(function(member, context, walk, scope));
				}
				return reasons;
			}
			List<String> lines = context.readFunction().apply(id);
			if (lines == null) {
				return List.of("无法读取函数 " + id + " 的内容（存档的数据包文件夹里找不到它）");
			}
			for (int i = 0; i < lines.size(); i++) {
				String line = lines.get(i).strip();
				if (line.isEmpty() || line.startsWith("#")) {
					continue;
				}
				if (line.startsWith("$")) {
					line = line.substring(1);
				}
				for (String reason : assess(line, context, walk, scope)) {
					reasons.add("函数 " + id + " 第 " + (i + 1) + " 行：" + reason);
				}
			}
			return reasons;
		} finally {
			walk.path.removeLast();
		}
	}

	/** The command names a line really runs, with 'execute ... run' layers peeled off; asking for help does not count. */
	public static List<String> rootCommands(final String command) {
		List<String> roots = new ArrayList<>();
		for (Inner inner : innermost(command, Scope.NONE)) {
			List<String> tokens = inner.tokens();
			if (!tokens.isEmpty() && !(tokens.size() > 1 && tokens.get(1).equals("help"))) {
				roots.add(tokens.getFirst());
			}
		}
		return roots;
	}

	/** Commands that cannot change the world. Manual mode asks before other commands. */
	public static boolean isReadOnly(final String command) {
		return innermost(command, Scope.NONE).stream().allMatch(Danger::isReadOnly);
	}

	private static boolean isReadOnly(final Inner inner) {
		if (inner.scope().sideEffects()) {
			return false; // execute store / execute summon write even when the inner command only reads
		}
		List<String> tokens = inner.tokens();
		if (tokens.isEmpty()) {
			return true;
		}
		String root = tokens.getFirst();
		List<String> args = tokens.subList(1, tokens.size());
		String first = args.isEmpty() ? "" : args.getFirst();
		return switch (root) {
			case "execute" -> true; // condition-only execute: no 'run'
			case "data", "worldborder" -> first.equals("get");
			// By position, never by searching the arguments: "scoreboard objectives remove list" removes an objective named list.
			// scoreboard objectives list | scoreboard players list [target] | scoreboard players get <target> <objective>
			case "scoreboard" -> args.size() >= 2 && (first.equals("objectives") && args.get(1).equals("list") && args.size() == 2
				|| first.equals("players") && (args.get(1).equals("list") || args.get(1).equals("get")));
			case "time" -> first.equals("query");
			case "gamerule" -> args.size() <= 1;
			case "difficulty" -> args.isEmpty();
			// attribute <target> <attribute> get [scale] | ... base get [scale] | ... modifier value get <id> [scale]
			case "attribute" -> args.size() >= 3 && (args.get(2).equals("get")
				|| args.get(2).equals("base") && args.size() >= 4 && args.get(3).equals("get")
				|| args.get(2).equals("modifier") && args.size() >= 5 && args.get(3).equals("value") && args.get(4).equals("get"));
			default -> READ_ONLY_ROOTS.contains(root) || WORLDEDIT_READ_ONLY.contains(root);
		};
	}
}
