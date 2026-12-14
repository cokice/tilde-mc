package io.github.cokice.tilde.command;

import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import io.github.cokice.tilde.BridgeConfig;
import io.github.cokice.tilde.BridgePaths;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import io.github.cokice.tilde.agent.AgentActions;
import io.github.cokice.tilde.agent.AgentManager;
import io.github.cokice.tilde.agent.ChatOutput;
import io.github.cokice.tilde.agent.MemoryStore;
import io.github.cokice.tilde.agent.PanelChannel;
import io.github.cokice.tilde.agent.Usage;
import io.github.cokice.tilde.agent.UsageStore;
import io.github.cokice.tilde.agent.UsageText;
import io.github.cokice.tilde.mixin.CommandSourceStackAccessor;
import io.github.cokice.tilde.service.ConfirmService;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;

/**
 * The player's side of the assistant. The command tree itself has no permission requirement: the client shows an
 * extra "this command needs elevated permissions" screen for clickable chat buttons that run restricted commands.
 * Permissions are checked when the command runs instead, and only the player who was asked can confirm.
 * {@code /ai <request>}, {@code /ai stop}, {@code /ai reset},
 * and {@code /ai confirm|deny <id>} to answer a confirmation request.
 */
public final class AiCommand {
	private AiCommand() {
	}

	public static void register(final CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(
			Commands.literal("ai")
				.executes(c -> usage(c.getSource()))
				.then(Commands.literal("confirm").then(Commands.argument("id", StringArgumentType.word())
					.executes(c -> answer(c.getSource(), StringArgumentType.getString(c, "id"), ConfirmService.Answer.ALLOW))
					.then(Commands.literal("all").executes(c -> answer(c.getSource(), StringArgumentType.getString(c, "id"), ConfirmService.Answer.ALLOW_ALL)))))
				.then(Commands.literal("deny").then(Commands.argument("id", StringArgumentType.word()).executes(c -> answer(c.getSource(), StringArgumentType.getString(c, "id"), ConfirmService.Answer.DENY))))
				.then(Commands.literal("stop").executes(c -> stop(c.getSource())))
				.then(Commands.literal("reset").executes(c -> reset(c.getSource())))
				.then(settings("settings"))
				.then(settings("设置"))
				.then(Commands.literal("记忆").executes(c -> listMemory(c.getSource())))
				.then(Commands.literal("记住").then(Commands.argument("name", StringArgumentType.greedyString())
					.executes(c -> rememberHere(c.getSource(), StringArgumentType.getString(c, "name")))))
				.then(Commands.literal("忘记").then(Commands.argument("id", StringArgumentType.word())
					.executes(c -> forget(c.getSource(), StringArgumentType.getString(c, "id")))))
				.then(Commands.literal("记忆撤销").then(Commands.argument("token", StringArgumentType.word())
					.executes(c -> undoMemory(c.getSource(), StringArgumentType.getString(c, "token")))))
				.then(Commands.literal("用量").executes(c -> showUsage(c.getSource())))
				.then(Commands.literal("undo")
					.executes(c -> undo(c.getSource(), Tilde.get().agent().lastUndoIds(c.getSource().getTextName())))
					.then(Commands.argument("ids", StringArgumentType.greedyString())
						.executes(c -> undo(c.getSource(), List.of(StringArgumentType.getString(c, "ids").trim().split(" +"))))))
				.then(Commands.argument("request", StringArgumentType.greedyString()).executes(c -> ask(c.getSource(), StringArgumentType.getString(c, "request"))))
		);
	}

	/**
	 * Using the assistant needs the same rights as running commands yourself (cheats on / op), and the player must
	 * issue /ai themselves: typed or clicked in chat. Functions (also scheduled, load and tick ones), command blocks,
	 * the console and the assistant's own commands are refused, even through "execute as &lt;player&gt;", so the
	 * assistant cannot change its own settings or answer its own confirmations through a datapack it wrote.
	 */
	private static boolean allowed(final CommandSourceStack source) {
		ServerPlayer player = source.getPlayer();
		// A player's own commands carry player.commandSource(); functions, command blocks, the console and the
		// assistant use other sources, and "execute as <player>" keeps the original one.
		if (player == null || ((CommandSourceStackAccessor) source).tilde$source() != player.commandSource()) {
			source.sendFailure(Component.literal("[AI] /ai 只能由玩家亲自在聊天栏输入或点击，不能通过函数、命令方块或控制台使用"));
			return false;
		}
		if (source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
			return true;
		}
		source.sendFailure(Component.literal("[AI] 需要管理员权限（单人世界要开启作弊）"));
		return false;
	}

	/** Plain /ai opens the AI panel when the player has the client mod; otherwise explains the chat usage. */
	private static int usage(final CommandSourceStack source) {
		ServerPlayer player = source.getPlayer();
		if (player != null && PanelChannel.hasPanel(player)) {
			JsonObject open = new JsonObject();
			open.addProperty("type", "open");
			PanelChannel.send(player, open);
			return 1;
		}
		source.sendSystemMessage(Component.literal("[AI] 用法：/ai 你的需求（例如 /ai 给我一把锋利5的钻石剑）；/ai stop 停止；/ai reset 清空对话").withStyle(ChatFormatting.GOLD));
		return 1;
	}

	private static int ask(final CommandSourceStack source, final String request) {
		if (!allowed(source)) {
			return 0;
		}
		ServerPlayer player = source.getPlayer();
		if (player == null) {
			source.sendFailure(Component.literal("/ai 只能由玩家使用"));
			return 0;
		}
		Tilde bridge = Tilde.get();
		if (bridge.config().apiKey().isEmpty()) {
			source.sendFailure(Component.literal("[AI] 还没有 DeepSeek 密钥：在 .minecraft/" + BridgePaths.displayRoot() + "/config.json 里填 deepseek_api_key，然后重启游戏"));
			return 0;
		}
		String name = player.getPlainTextName();
		AgentManager agent = bridge.agent();
		boolean started = agent.submitPlayer(player, request,
			(command, risks, reason) -> bridge.confirm().ask(name, command, String.join("；", risks), reason, bridge.config().confirmTimeoutSeconds)
				.get(bridge.config().confirmTimeoutSeconds + 5L, TimeUnit.SECONDS),
			new ChatOutput(bridge, name, request, PanelChannel.hasPanel(player)));
		if (!started) {
			source.sendFailure(Component.literal("[AI] 上一个请求还在处理；输入 /ai stop 可以停止"));
			return 0;
		}
		source.sendSystemMessage(Component.literal("› " + request).withStyle(ChatFormatting.GRAY));
		return 1;
	}

	private static int stop(final CommandSourceStack source) {
		if (!allowed(source)) {
			return 0;
		}
		String name = source.getTextName();
		boolean stopped = Tilde.get().agent().stop(name);
		source.sendSystemMessage(Component.literal(stopped ? "[AI] 正在停止…" : "[AI] 没有正在进行的请求").withStyle(ChatFormatting.GOLD));
		return 1;
	}

	private static int reset(final CommandSourceStack source) {
		if (!allowed(source)) {
			return 0;
		}
		AgentManager agent = Tilde.get().agent();
		String name = source.getTextName();
		if (agent.isBusy(name)) {
			source.sendFailure(Component.literal("[AI] 请求还在处理，先 /ai stop"));
			return 0;
		}
		if (source.getPlayer() == null || !agent.forgetPlayer(source.getPlayer())) {
			source.sendFailure(Component.literal("[AI] 未能清空已保存的对话"));
			return 0;
		}
		source.sendSystemMessage(Component.literal("[AI] 对话已清空").withStyle(ChatFormatting.GOLD));
		return 1;
	}

	/** Remembers where the player stands under a name, without asking the model. */
	private static int rememberHere(final CommandSourceStack source, final String name) {
		if (!allowed(source)) {
			return 0;
		}
		ServerPlayer player = source.getPlayer();
		if (player == null) {
			source.sendFailure(Component.literal("[AI] 只能由玩家使用"));
			return 0;
		}
		AgentManager agent = Tilde.get().agent();
		try {
			JsonObject place = agent.memory().rememberPlace(agent.worldKey(), name.strip(), player.level().dimension().identifier().toString(),
				new int[] {player.getBlockX(), player.getBlockY(), player.getBlockZ()}, null, null);
			source.sendSystemMessage(Component.literal("[AI] 已记住 " + MemoryStore.describePlace(place) + " ").withStyle(ChatFormatting.GOLD)
				.append(deleteButton(Json.getString(place, "id", ""))));
			return 1;
		} catch (IllegalStateException e) {
			source.sendFailure(Component.literal("[AI] " + e.getMessage()));
			return 0;
		}
	}

	private static final Map<String, String> MODE_DESCRIPTIONS = Map.of(
		"manual", "每条会改变世界的命令都先问你",
		"auto", "只有危险命令先问你",
		"bypass", "从不询问，直接执行（仅大范围编辑前备份，只有部分改动可撤销）"
	);

	public static final Map<String, String> EFFORT_DESCRIPTIONS = Map.of(
		"none", "不思考，最快最省",
		"low", "动手前简单想一下",
		"high", "认真想清楚再动手",
		"max", "想得最久最仔细，最慢最贵"
	);

	/** {@code /ai settings} (or {@code /ai 设置}): show, {@code run on|off}, {@code mode manual|auto|bypass}, {@code dump}. */
	private static LiteralArgumentBuilder<CommandSourceStack> settings(final String literal) {
		LiteralArgumentBuilder<CommandSourceStack> mode = Commands.literal("mode");
		for (String name : BridgeConfig.PERMISSION_MODES) {
			mode.then(Commands.literal(name).executes(c -> setMode(c.getSource(), name)));
		}
		// thinking none|low|high|max; on = high (DeepSeek's default level), off = none.
		LiteralArgumentBuilder<CommandSourceStack> thinking = Commands.literal("thinking");
		for (String level : BridgeConfig.REASONING_EFFORTS) {
			thinking.then(Commands.literal(level).executes(c -> setThinking(c.getSource(), level)));
		}
		thinking.then(Commands.literal("on").executes(c -> setThinking(c.getSource(), "high")));
		thinking.then(Commands.literal("off").executes(c -> setThinking(c.getSource(), "none")));
		return Commands.literal(literal)
			.executes(c -> showSettings(c.getSource()))
			.then(thinking)
			.then(mode)
			.then(Commands.literal("dump").executes(c -> {
				if (!allowed(c.getSource())) {
					return 0;
				}
				Tilde.get().agent().refreshSkills();
				Tilde.get().dump(c.getSource().getServer());
				c.getSource().sendSystemMessage(Component.literal("[AI] 已重新读取游戏资料和 skill 目录").withStyle(ChatFormatting.GOLD));
				return 1;
			}));
	}

	private static int showSettings(final CommandSourceStack source) {
		if (!allowed(source)) {
			return 0;
		}
		Tilde bridge = Tilde.get();
		BridgeConfig config = bridge.config();
		MutableComponent text = Component.literal("[AI] 设置").withStyle(ChatFormatting.GOLD)
			.append(Component.literal("（配置文件 .minecraft/" + BridgePaths.displayRoot() + "/config.json）").withStyle(ChatFormatting.DARK_GRAY));
		text.append(Component.literal("\n确认方式：").withStyle(ChatFormatting.YELLOW));
		for (String name : BridgeConfig.PERMISSION_MODES) {
			String label = Character.toUpperCase(name.charAt(0)) + name.substring(1);
			if (name.equals(config.permissionMode)) {
				text.append(Component.literal("[" + label + "]").withStyle(s -> s.withColor(ChatFormatting.GOLD).withBold(true)
					.withHoverEvent(new HoverEvent.ShowText(Component.literal("当前：" + MODE_DESCRIPTIONS.get(name))))));
			} else {
				text.append(button(label, "/ai settings mode " + name, ChatFormatting.GRAY, "切换到 " + label + "：" + MODE_DESCRIPTIONS.get(name)));
			}
			text.append(Component.literal(" "));
		}
		text.append(Component.literal("\n  " + MODE_DESCRIPTIONS.get(config.permissionMode)).withStyle(ChatFormatting.GRAY));
		text.append(Component.literal("\n模型：").withStyle(ChatFormatting.YELLOW))
			.append(Component.literal(config.deepseekModel + "  ").withStyle(ChatFormatting.WHITE));
		text.append(Component.literal("\n深度思考：").withStyle(ChatFormatting.YELLOW));
		for (String level : BridgeConfig.REASONING_EFFORTS) {
			String label = AgentActions.effortName(level);
			if (level.equals(config.reasoningEffort)) {
				text.append(Component.literal("[" + label + "]").withStyle(s -> s.withColor(ChatFormatting.GOLD).withBold(true)
					.withHoverEvent(new HoverEvent.ShowText(Component.literal("当前：" + EFFORT_DESCRIPTIONS.get(level))))));
			} else {
				text.append(button(label, "/ai settings thinking " + level, ChatFormatting.GRAY, "切换到 " + label + "：" + EFFORT_DESCRIPTIONS.get(level)));
			}
			text.append(Component.literal(" "));
		}
		text.append(Component.literal("\nDeepSeek 密钥：").withStyle(ChatFormatting.YELLOW))
			.append(config.apiKey().isEmpty()
				? Component.literal("未设置，在配置文件里填 deepseek_api_key").withStyle(ChatFormatting.RED)
				: Component.literal("已设置").withStyle(ChatFormatting.WHITE));
		text.append(Component.literal("\n游戏资料：").withStyle(ChatFormatting.YELLOW))
			.append(Component.literal("每次进世界和 /reload 后自动读取 ").withStyle(ChatFormatting.WHITE))
			.append(button("[重新读取]", "/ai settings dump", ChatFormatting.AQUA, "刷新游戏资料和已安装的 skill"));
		text.append(Component.literal("\n长期记忆：").withStyle(ChatFormatting.YELLOW))
			.append(button("[查看]", "/ai 记忆", ChatFormatting.AQUA, "地点、偏好、纠错经验"));
		if (config.testApi) {
			text.append(Component.literal("\n测试接口：").withStyle(ChatFormatting.YELLOW))
				.append(Component.literal(bridge.httpRunning() ? "127.0.0.1:" + config.port + "（只供自动测试用）" : "未运行（端口 " + config.port + " 被占用，不影响 /ai）").withStyle(ChatFormatting.GRAY));
		}
		source.sendSystemMessage(text);
		return 1;
	}

	private static int setThinking(final CommandSourceStack source, final String effort) {
		if (!allowed(source)) {
			return 0;
		}
		AgentActions.setReasoningEffort(effort);
		source.sendSystemMessage(Component.literal("[AI] 深度思考：" + AgentActions.effortName(effort) + "（" + EFFORT_DESCRIPTIONS.get(effort) + "）")
			.withStyle(ChatFormatting.GOLD));
		return 1;
	}

	private static int setMode(final CommandSourceStack source, final String mode) {
		if (!allowed(source)) {
			return 0;
		}
		AgentActions.setMode(mode);
		String label = Character.toUpperCase(mode.charAt(0)) + mode.substring(1);
		MutableComponent text = Component.literal("[AI] 确认方式已切换为 " + label + "：" + MODE_DESCRIPTIONS.get(mode)).withStyle(ChatFormatting.GOLD);
		if (mode.equals("bypass")) {
			text.append(Component.literal("\n  kill、大范围 fill、WorldEdit //set 等都会直接执行。只有预计编辑超过 4096 格时才会备份到 .minecraft/" + BridgePaths.displayRoot() + "/backups/。kill 无法撤销。").withStyle(ChatFormatting.RED));
		}
		source.sendSystemMessage(text);
		return 1;
	}

	private static Component button(final String label, final String command, final ChatFormatting color, final String tooltip) {
		return Component.literal(label).withStyle(s -> s.withColor(color).withBold(true)
			.withClickEvent(new ClickEvent.RunCommand(command))
			.withHoverEvent(new HoverEvent.ShowText(Component.literal(tooltip))));
	}

	private static int listMemory(final CommandSourceStack source) {
		if (!allowed(source)) {
			return 0;
		}
		AgentManager agent = Tilde.get().agent();
		MemoryStore memory = agent.memory();
		String version = SharedConstants.getCurrentVersion().name();
		List<JsonObject> places = memory.places(agent.worldKey());
		List<JsonObject> preferences = memory.preferences();
		List<JsonObject> corrections = memory.corrections(version);
		MutableComponent text = Component.literal("[AI] 长期记忆").withStyle(ChatFormatting.GOLD)
			.append(Component.literal("（文件在 .minecraft/" + BridgePaths.displayRoot() + "/memory/）").withStyle(ChatFormatting.DARK_GRAY));
		text.append(Component.literal("\n地点（本存档）：").withStyle(ChatFormatting.YELLOW));
		if (places.isEmpty()) {
			text.append(Component.literal("无。站到那里输入 /ai 记住 名字").withStyle(ChatFormatting.GRAY));
		}
		places.forEach(p -> text.append(Component.literal("\n  " + MemoryStore.describePlace(p) + " ").withStyle(ChatFormatting.WHITE)).append(deleteButton(Json.getString(p, "id", ""))));
		text.append(Component.literal("\n偏好：").withStyle(ChatFormatting.YELLOW));
		if (preferences.isEmpty()) {
			text.append(Component.literal("无。例如 /ai 记住：以后附魔都给满级").withStyle(ChatFormatting.GRAY));
		}
		preferences.forEach(p -> text.append(Component.literal("\n  " + Json.getString(p, "text", "") + " ").withStyle(ChatFormatting.WHITE)).append(deleteButton(Json.getString(p, "id", ""))));
		text.append(Component.literal("\n纠错经验（" + version + "）：").withStyle(ChatFormatting.YELLOW));
		if (corrections.isEmpty()) {
			text.append(Component.literal("还没有").withStyle(ChatFormatting.GRAY));
		}
		corrections.stream().limit(20).forEach(c -> text
			.append(Component.literal("\n  " + Json.getString(c, "wrong", "") + " → " + Json.getString(c, "right", "") + "（" + Json.getInt(c, "times", 1) + " 次） ").withStyle(ChatFormatting.WHITE))
			.append(deleteButton(Json.getString(c, "id", ""))));
		if (corrections.size() > 20) {
			text.append(Component.literal("\n  …另有 " + (corrections.size() - 20) + " 条").withStyle(ChatFormatting.GRAY));
		}
		int old = memory.otherVersionCorrections(version);
		if (old > 0) {
			text.append(Component.literal("\n  （另有 " + old + " 条其他游戏版本的经验，不再使用）").withStyle(ChatFormatting.DARK_GRAY));
		}
		List<JsonObject> forms = memory.modCommands(version);
		if (!forms.isEmpty()) {
			text.append(Component.literal("\n最近用过的模组命令（当前版本）：").withStyle(ChatFormatting.YELLOW));
			forms.stream().limit(10).forEach(e -> text.append(Component.literal("\n  " + Json.getString(e, "mod", "") + " "
				+ Json.getString(e, "form", "") + " ").withStyle(ChatFormatting.WHITE)).append(deleteButton(Json.getString(e, "id", ""))));
		}
		source.sendSystemMessage(text);
		return 1;
	}

	private static Component deleteButton(final String id) {
		return Component.literal("[删除]").withStyle(s -> s.withColor(ChatFormatting.RED)
			.withClickEvent(new ClickEvent.RunCommand("/ai 忘记 " + id))
			.withHoverEvent(new HoverEvent.ShowText(Component.literal("删除这条记忆（" + id + "）"))));
	}

	private static int forget(final CommandSourceStack source, final String id) {
		if (!allowed(source)) {
			return 0;
		}
		AgentManager agent = Tilde.get().agent();
		boolean removed = agent.memory().forget(agent.worldKey(), id);
		source.sendSystemMessage(Component.literal(removed ? "[AI] 已删除记忆 " + id : "[AI] 没有找到记忆 " + id).withStyle(removed ? ChatFormatting.GOLD : ChatFormatting.RED));
		return removed ? 1 : 0;
	}

	/** Restores the changes recorded for one assistant request (newest change first). */
	private static int undo(final CommandSourceStack source, final List<String> ids) {
		if (!allowed(source)) {
			return 0;
		}
		source.sendSystemMessage(Component.literal("[AI] " + AgentActions.undo(source.getServer(), source.getPlayer(), ids)).withStyle(ChatFormatting.GOLD));
		return ids.isEmpty() ? 0 : 1;
	}

	private static int undoMemory(final CommandSourceStack source, final String token) {
		if (!allowed(source)) {
			return 0;
		}
		boolean undone = Tilde.get().agent().undoMemory(token);
		source.sendSystemMessage(Component.literal(undone ? "[AI] 已撤销这条记忆改动" : "[AI] 这条记忆改动已经撤销过，或者太久了找不到")
			.withStyle(undone ? ChatFormatting.GREEN : ChatFormatting.GRAY));
		return undone ? 1 : 0;
	}

	/** {@code /ai 用量}: tokens per day for the last 7 days, today's balance-relevant split on hover. */
	private static int showUsage(final CommandSourceStack source) {
		if (!allowed(source)) {
			return 0;
		}
		AgentManager agent = Tilde.get().agent();
		MutableComponent text = Component.literal("[AI] 最近 7 天的用量（鼠标悬停看细分）").withStyle(ChatFormatting.GOLD);
		long max = 1;
		List<UsageStore.Day> days = agent.usage().lastDays(7);
		for (UsageStore.Day day : days) {
			max = Math.max(max, day.usage().total());
		}
		for (UsageStore.Day day : days) {
			Usage used = day.usage();
			int width = (int) Math.round(20.0 * used.total() / max);
			MutableComponent line = Component.literal("\n" + day.date().substring(5) + " ").withStyle(ChatFormatting.GRAY)
				.append(width == 0 ? Component.literal("·").withStyle(ChatFormatting.DARK_GRAY) : UsageText.bar(used, width))
				.append(Component.literal(used.total() == 0 ? "" : " " + Usage.tokens(used.total()) + " · " + day.requests() + " 次 · 命中 " + used.hitPercent() + "%")
					.withStyle(ChatFormatting.WHITE));
			if (used.total() > 0) {
				line.withStyle(s -> s.withHoverEvent(new HoverEvent.ShowText(UsageText.details(day.date(), used))));
			}
			text.append(line);
		}
		String balance = agent.balance();
		text.append(Component.literal("\n账户余额：" + (balance == null ? "查询中，稍后再看" : balance)).withStyle(ChatFormatting.YELLOW));
		agent.refreshBalance(() -> { });
		source.sendSystemMessage(text);
		return 1;
	}

	private static int answer(final CommandSourceStack source, final String id, final ConfirmService.Answer answer) {
		if (!allowed(source)) {
			return 0;
		}
		Tilde.LOGGER.info("[AI] {} answered #{}: {}", source.getTextName(), id, answer);
		source.sendSystemMessage(Tilde.get().confirm().answer(source.getServer(), id, answer, source.getTextName()));
		return 1;
	}
}
