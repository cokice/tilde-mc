package io.github.cokice.tilde.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class DangerTest {
	@ParameterizedTest
	@ValueSource(strings = {
		"tp @s 0 60 0", "kill @e", "summon sheep", "give @s stone 64", "clear @s", "weather rain",
		"time set day", "setblock ~ ~ ~ stone", "fill 0 0 0 15 15 15 stone", "clone 0 0 0 15 15 15 20 0 0",
		"execute as @a run execute at @s run fill ~ ~ ~ ~15 ~15 ~15 stone", "fill ^ ^ ^ ^2 ^2 ^2 stone",
		"function unknown", "//set stone", "//paste -n", "//copy"
	})
	void skipsBackupUnlessLargeEditIsKnown(String command) {
		assertFalse(Danger.analyze(command, SOLO, () -> 8000).largeEdit());
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"fill 0 0 0 4096 0 0 air", "clone from minecraft:the_nether 0 0 0 16 15 15 100 0 0",
		"execute at @s run fill ~-10 ~-10 ~-10 ~10 ~10 ~10 stone", "fillbiome 0 0 0 30 30 30 plains"
	})
	void largeAreaTriggersBackup(String command) {
		assertTrue(Danger.analyze(command, SOLO, () -> null).largeEdit());
	}

	@Test
	void countsFunctionEditsOnceThroughExecuteAndTags() {
		Danger.Context ctx = new Danger.Context("Steve", List.of("Steve"), () -> null, () -> null,
			id -> List.of("fill 0 0 0 15 15 15 stone"), id -> List.of("a", "b"));
		assertFalse(Danger.analyze("execute at @s run function a", ctx, () -> null).largeEdit());
		assertFalse(Danger.analyze("execute at @s run execute if function a run say ok", ctx, () -> null).largeEdit());
		assertTrue(Danger.analyze("function #test", ctx, () -> null).largeEdit());
	}

	@Test
	void usesWorldEditSelectionOrClipboardIndependentlyOfPermission() {
		Danger.Context ctx = new Danger.Context("Steve", List.of("Steve"), () -> null, () -> 2049, id -> null);
		Danger.Assessment small = Danger.analyze("//set stone", ctx, () -> 8000);
		assertFalse(small.largeEdit());
		assertFalse(small.risks().isEmpty());
		assertTrue(Danger.analyze("//stack 2", ctx, () -> null).largeEdit());
		assertTrue(Danger.analyze("//stack -a 2 north", ctx, () -> null).largeEdit());
		assertTrue(Danger.analyze("//paste -a", ctx, () -> 8000).largeEdit());
		Danger.Context big = new Danger.Context("Steve", List.of("Steve"), () -> null, () -> 8000, id -> null);
		assertTrue(Danger.analyze("//replace dirt stone", big, () -> null).largeEdit());
		assertFalse(Danger.analyze("//center stone", big, () -> null).largeEdit());
		assertFalse(Danger.analyze("//paste", big, () -> 100).largeEdit());
	}

	private static final Danger.Context SOLO = new Danger.Context("Steve", List.of("Steve"), () -> new double[] {100.5, 64.0, -20.5}, () -> null, id -> null);
	private static final Danger.Context DUO = new Danger.Context("Steve", List.of("Steve", "Alex"), () -> new double[] {0, 64, 0}, () -> null, id -> null);

	@ParameterizedTest
	@ValueSource(strings = {
		"kill @e",
		"kill @e[type=zombie]",
		"/kill",
		"setworldspawn",
		"gamerule keepInventory true",
		"difficulty peaceful",
		"op Alex",
		"deop Steve",
		"stop",
		"save-off",
		"ban Alex",
		"datapack disable \"file/x\"",
		"execute as @a at @s run kill @s",
		"execute positioned 0 0 0 run execute if block ~ ~ ~ air run kill @e[type=item]",
		"fill 0 0 0 20 20 20 stone",
		"fill ~-10 ~-10 ~-10 ~10 ~10 ~10 air",
		"fill 100 64 -20 ~20 ~20 ~20 stone",
		"clone 0 0 0 20 20 20 100 0 100",
		"clone from minecraft:the_nether 0 0 0 20 20 20 100 0 100",
		"fill ^ ^ ^ ^5 ^5 ^5 stone",
		"execute at @e[type=cow] run fill ~ ~ ~ 1 1 1 stone",
		"//set stone",
		"//replace dirt stone",
		"//regen",
		"//cut",
		"//paste",
		"//paste -a",
	})
	void dangerous(final String command) {
		assertFalse(Danger.assess(command, SOLO).isEmpty(), command);
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"give @s diamond 64",
		"give @s netherite_sword[enchantments={sharpness:5}]",
		"gamerule keepInventory",
		"difficulty",
		"fill 0 0 0 9 9 9 stone",
		"fill ~-5 ~ ~-5 ~5 ~10 ~5 air",
		"fill 100 64 -20 ~5 ~5 ~5 stone",
		"execute as @s run fill ~ ~ ~ ~3 ~3 ~3 stone",
		"tp @s 0 100 0",
		"tp 0 100 0",
		"tp Steve",
		"clear",
		"clear @s diamond",
		"tp @a 0 100 0",
		"//paste -n",
		"//paste -an",
		"//pos1",
		"//help set",
		"say hello",
	})
	void safeInSinglePlayer(final String command) {
		assertTrue(Danger.assess(command, SOLO).isEmpty(), command + " -> " + Danger.assess(command, SOLO));
	}

	@ParameterizedTest
	@ValueSource(strings = {"tp Alex 0 100 0", "tp @a 0 100 0", "clear Alex", "clear @a", "execute as @a run clear @s", "tp @p ~ ~ ~"})
	void otherPlayers(final String command) {
		assertFalse(Danger.assess(command, DUO).isEmpty(), command);
	}

	@Test
	void nbtWithSpacesStaysInOneToken() {
		assertEquals(List.of("give", "@s", "diamond_sword[custom_name={text:\"a b c\"}]", "1"), Danger.tokenize("give @s diamond_sword[custom_name={text:\"a b c\"}] 1"));
	}

	@Test
	void boxVolume() {
		assertEquals(4096L, Danger.boxVolume(List.of("0", "0", "0"), List.of("15", "15", "15"), null));
		assertEquals(4096L, Danger.boxVolume(List.of("~", "~", "~"), List.of("~-15", "~15", "~15"), null));
		assertNull(Danger.boxVolume(List.of("0", "0", "0"), List.of("~", "~", "~"), null));
		assertEquals(1000L, Danger.boxVolume(List.of("0", "0", "0"), List.of("~", "~", "~"), new double[] {9.7, 9.2, 9.9}));
	}

	@Test
	void worldEditRegionOpsUseSelectionSize() {
		assertFalse(Danger.assess("//walls stone", new Danger.Context("Steve", List.of("Steve"), () -> null, () -> 60000, id -> null)).isEmpty());
		assertTrue(Danger.assess("//walls stone", new Danger.Context("Steve", List.of("Steve"), () -> null, () -> 100, id -> null)).isEmpty());
		assertFalse(Danger.assess("//walls stone", Danger.Context.of("Steve", List.of("Steve"))).isEmpty());
	}

	@Test
	void functionContentsAreScanned() {
		Map<String, List<String>> functions = Map.of(
			"ai_kit:clean", List.of("# comment", "say cleaning", "kill @e[type=item]"),
			"ai_kit:safe", List.of("give @s apple")
		);
		Danger.Context context = new Danger.Context("Steve", List.of("Steve"), () -> null, () -> null, functions::get);
		List<String> reasons = Danger.assess("function ai_kit:clean", context);
		assertFalse(reasons.isEmpty());
		assertTrue(reasons.getFirst().contains("第 3 行"), reasons.toString());
		assertTrue(Danger.assess("function ai_kit:safe", context).isEmpty());
		assertFalse(Danger.assess("execute as @s run function ai_kit:clean", context).isEmpty());
	}

	@Test
	void runAsArgumentDoesNotHideTheRealCommand() {
		// A score holder named "run" must not be taken as the execute keyword.
		assertFalse(Danger.assess("execute if score run foo matches 1 run kill @e", SOLO).isEmpty());
		assertFalse(Danger.assess("execute if score run foo matches 1 run fill 0 0 0 99 99 99 air", SOLO).isEmpty());
	}

	@Test
	void functionKeepsTheOuterExecutor() {
		Map<String, List<String>> functions = Map.of("ai_test:clear", List.of("clear @s"));
		Danger.Context duo = new Danger.Context("Steve", List.of("Steve", "Alex"), () -> null, () -> null, functions::get);
		assertFalse(Danger.assess("execute as Alex run function ai_test:clear", duo).isEmpty());
		assertTrue(Danger.assess("function ai_test:clear", duo).isEmpty());
	}

	@Test
	void conditionFunctionsAreScanned() {
		Map<String, List<String>> functions = Map.of("ai_kit:clean", List.of("kill @e[type=item]"));
		Danger.Context context = new Danger.Context("Steve", List.of("Steve"), () -> null, () -> null, functions::get);
		assertFalse(Danger.assess("execute if function ai_kit:clean run say hi", context).isEmpty());
		assertFalse(Danger.assess("execute unless function ai_kit:clean", context).isEmpty());
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"execute summon minecraft:pig run say spawned",
		"execute store result score @s x run data get entity @s Health",
		"execute if function ai_kit:clean run say hi",
	})
	void executeSideEffectsAreWrites(final String command) {
		assertFalse(Danger.isReadOnly(command), command);
	}

	@Test
	void deepFunctionChainsAreFollowed() {
		Map<String, List<String>> functions = Map.of(
			"ai_kit:a", List.of("function ai_kit:b"),
			"ai_kit:b", List.of("function ai_kit:c"),
			"ai_kit:c", List.of("function ai_kit:d"),
			"ai_kit:d", List.of("kill @e")
		);
		Danger.Context context = new Danger.Context("Steve", List.of("Steve"), () -> null, () -> null, functions::get);
		assertFalse(Danger.assess("function ai_kit:a", context).isEmpty());
	}

	@Test
	void functionTagsAreExpanded() {
		Map<String, List<String>> functions = Map.of("ai_kit:clean", List.of("kill @e"), "ai_kit:safe", List.of("say hi"));
		Map<String, List<String>> tags = Map.of("ai_kit:all", List.of("ai_kit:safe", "#ai_kit:inner"), "ai_kit:inner", List.of("ai_kit:clean"),
			"ai_kit:harmless", List.of("ai_kit:safe"));
		Danger.Context context = new Danger.Context("Steve", List.of("Steve"), () -> null, () -> null, functions::get, tags::get);
		assertFalse(Danger.assess("function #ai_kit:all", context).isEmpty());
		assertFalse(Danger.assess("execute if function #ai_kit:all run say x", context).isEmpty());
		assertTrue(Danger.assess("function #ai_kit:harmless", context).isEmpty());
	}

	@Test
	void callCyclesEndAndKeepTheirRisks() {
		Map<String, List<String>> functions = Map.of(
			"ai_kit:ping", List.of("say ping", "function ai_kit:pong"),
			"ai_kit:pong", List.of("function ai_kit:ping"),
			"ai_kit:bad", List.of("function ai_kit:bad", "kill @e")
		);
		Danger.Context context = new Danger.Context("Steve", List.of("Steve"), () -> null, () -> null, functions::get);
		assertTrue(Danger.assess("function ai_kit:ping", context).isEmpty());
		assertFalse(Danger.assess("function ai_kit:bad", context).isEmpty());
	}

	@Test
	void uncheckableFunctionsNeedConfirmation() {
		// Unknown function or tag: the check cannot see what runs, so it must ask.
		assertFalse(Danger.assess("function other:thing", SOLO).isEmpty());
		assertFalse(Danger.assess("function #other:things", SOLO).isEmpty());
		// A long chain past the depth limit is not silently treated as safe.
		Map<String, List<String>> functions = new java.util.HashMap<>();
		for (int i = 0; i < 40; i++) {
			functions.put("ai_kit:f" + i, List.of("function ai_kit:f" + (i + 1)));
		}
		functions.put("ai_kit:f40", List.of("say end"));
		Danger.Context context = new Danger.Context("Steve", List.of("Steve"), () -> null, () -> null, functions::get);
		assertFalse(Danger.assess("function ai_kit:f0", context).isEmpty());
	}

	private static Danger.Context modCommands(final java.util.function.Function<List<String>, String> risk) {
		return new Danger.Context("Steve", List.of("Steve"), () -> new double[] {0, 64, 0}, () -> null, id -> null, id -> null, risk);
	}

	@ParameterizedTest
	@ValueSource(strings = {"machine start", "execute as @s run machine start", "execute as @s at @s run execute if block ~ ~ ~ air run machine start"})
	void aModCommandAsksEvenInsideExecute(final String command) {
		assertEquals(List.of("mod 命令"), Danger.assess(command, modCommands(tokens -> tokens.getFirst().equals("machine") ? "mod 命令" : null)));
	}

	@Test
	void aModCommandInAFunctionAsks() {
		Danger.Context context = new Danger.Context("Steve", List.of("Steve"), () -> new double[] {0, 64, 0}, () -> null,
			id -> id.equals("a:b") ? List.of("machine start") : null, id -> null, tokens -> tokens.getFirst().equals("machine") ? "mod 命令" : null);
		assertEquals(List.of("函数 a:b 第 1 行：mod 命令"), Danger.assess("function a:b", context));
	}

	@Test
	void anAllowedModCommandDoesNotAsk() {
		assertEquals(List.of(), Danger.assess("machine start", modCommands(tokens -> null)));
	}

	@ParameterizedTest
	@ValueSource(strings = {"machine help", "machine help start", "//size"})
	void askingForHelpOrReadingDoesNotAsk(final String command) {
		assertEquals(List.of(), Danger.assess(command, modCommands(tokens -> "mod 命令")));
	}

	@Test
	void theFunctionSeesTheWholeCommand() {
		List<List<String>> seen = new java.util.ArrayList<>();
		Danger.assess("execute as @s run machine start now", modCommands(tokens -> {
			seen.add(List.copyOf(tokens));
			return null;
		}));
		assertEquals(List.of(List.of("machine", "start", "now")), seen);
	}

	@Test
	void rulesWithTheirOwnCheckAreNotAskedTwice() {
		assertEquals(1, Danger.assess("kill @e", modCommands(tokens -> "mod 命令")).size());
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
		"give @s apple|give",
		"execute as @a run machine start|machine",
		"/machine start|machine",
		"machine help|",
	})
	void rootCommands(final String command, final String root) {
		assertEquals(root == null ? List.of() : List.of(root), Danger.rootCommands(command), command);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
		"data get entity @s|true",
		"//size|true",
		"execute if block ~ ~ ~ air|true",
		"give @s apple|false",
		"setblock ~ ~ ~ stone|false",
		"//set stone|false",
		"scoreboard objectives list|true",
		"scoreboard players list|true",
		"scoreboard players list @s|true",
		"scoreboard players get @s kills|true",
		"scoreboard objectives remove list|false",
		"scoreboard players set get kills 1|false",
		"scoreboard players reset @s list|false",
		"attribute @s minecraft:scale get|true",
		"attribute @s minecraft:scale base get 2|true",
		"attribute @s minecraft:scale modifier value get minecraft:foo|true",
		"attribute @s minecraft:scale modifier remove get|false",
		"attribute @s minecraft:scale base set 2|false",
	})
	void readOnly(final String command, final boolean readOnly) {
		assertEquals(readOnly, Danger.isReadOnly(command), command);
	}
}
