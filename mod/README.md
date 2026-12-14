# Tilde 使用手册

[← 项目首页](../README.md) · [下载 JAR](https://github.com/cokice/tilde-mc/releases/latest) · [架构与开发](../docs/DESIGN.md) · [非商用许可与署名](../README.md#使用许可)

## 安装

1. 请使用 Minecraft Java 26.2、Java 25、Fabric Loader 0.19.3 或更新版本，以及适用于 26.2 的 Fabric API。把 `tilde-<版本>.jar` 放进 `.minecraft/mods/`。
2. 第一次启动后，完全退出游戏，在 `.minecraft/tilde/config.json` 里填 `deepseek_api_key`，然后重新启动游戏。
3. 单人世界要开启作弊（多人服务器要 op）。
4. 默认确认方式是 Auto：AI 可以直接做普通的事，危险命令先问你。

旧版 AI Bridge 用户请先移走旧 JAR。若已有 `ai-bridge/config.json` 或 `ai-bridge/memory/`，且尚未建立 `tilde/config.json`，Tilde 会继续使用原目录。此时请将下文的数据目录 `tilde/` 理解为 `ai-bridge/`。不会自行复制密钥，也不会导入旧聊天日志。

非商用分享时，直接分发官方 JAR 即可，其中已包含许可和署名。修改后再分发也要保留 [NOTICE](../NOTICE) 中的署名行，并附上[许可](../LICENSE)或其官方链接。不要发送 `tilde` 文件夹，里面可能有你的密钥。

## 游戏里怎么用

| 操作 | 作用 |
|---|---|
| **短按反引号键**（Tab 上方，与 `~` 共用）或输入 `/ai` | 打开右下角的 **AI 面板**，游戏不暂停。拖动左边缘可调宽度。长句自动换行，最多显示四行，超过后可滚动。Shift+Enter 换行，Enter 或回车图标发送。单行时用 ↑↓ 查看历史输入 |
| **长按同一个键** | 游戏中按住约 0.3 秒直接录音，松开识别，结果填入面板。可在选项 → 控制中改键，冲突时进世界会提示 |
| 面板顶部的 **[设置]** | 切换到第二页，调整确认方式和深度思考，查看今日用量与账户余额。点 [返回] 或按 Esc 回到对话，保留输入框中的文字 |
| `/ai <需求>` | 不开面板直接让 AI 做，例如 `/ai 把我脚下 5x5 铺成石砖`。进度显示在物品栏上方，做完聊天里出一条 `[AI]` 回复，鼠标悬停看每一步 |
| `/ai stop` | 停止正在进行的请求 |
| `/ai reset` 或面板 [清空] | 清除当前玩家在此存档的对话及续聊记录。保留长期记忆和独立的诊断日志 |
| `/ai undo` | 撤销上一次请求改动的方块 |
| `/ai confirm <编号>` / `/ai deny <编号>` | 回答危险命令确认（一般直接点按钮） |
| `/ai 记住 <名字>` | 把你站的位置记成一个地点（只属于当前存档），不调用 AI |
| `/ai 记忆` / `/ai 忘记 <编号>` | 查看 / 删除长期记忆 |
| `/ai 记忆撤销 <编号>` | 撤销 AI 刚做的一次记忆改动（一般直接点那行后面的 [撤销]） |
| `/ai 用量` | 最近 7 天每天用了多少 tokens（带比例条，悬停看细分）和账户余额 |
| `/ai settings`（或 `/ai 设置`） | 设置页：确认方式、深度思考、模型、密钥是否已填、重新读取游戏资料、查看记忆 |
| `/ai settings thinking none` / `low` / `high` / `max` | 设置页的深度思考滑块有 关 / 低 / 高 / 最高 四档（`on` = 高，`off` = 关）。档位越高，AI 动手前想得越仔细，但更慢、费用更高。思考过程显示在“▸ N 步”里 |
| `/ai settings mode manual` / `auto` / `bypass` | 确认方式。Manual：每条会改变世界的命令（含写数据包、撤销）都先问；Auto（默认）：只有危险命令先问；Bypass：从不询问（仍会备份、可撤销）。确认时可以点 [本次都允许]，这次请求后面的不再问 |

面板等待回复时，两格蓝色方块沿点阵左右扫动，身后最多有三格渐暗的拖尾。关闭面板或直接输入 `/ai <需求>` 时，动画显示在物品栏上方。面板通过 [DeepSeek 流式接口](https://api-docs.deepseek.com/zh-cn/api/create-chat-completion/) 边生成边显示文字。只返回完整 JSON 的服务会整条显示。往上翻时可以点 [回到最新]。

运行时仅显示当前进度，点“▸ N 步”可展开或收起详情。确认卡支持 Y 允许、A 本次都允许、N 拒绝。修改长期记忆后会单独显示记忆和 [撤销]。回复下方显示 token 数、缓存命中率，以及适用的 [撤销] 和 [重试]。

`/ai` 只接受玩家亲自在聊天栏输入或点击。函数、命令方块、控制台、`execute as` 都会被拒绝，所以 AI 改不了自己的设置，也不能替你点确认。

## 用语音输入需求

1. 在游戏里直接长按打开 AI 的键，约 0.3 秒后，物品栏上方会出现红色录音计时和实时音量波形。开始说话即可。也可以打开面板，按住输入框右侧的 **麦克风图标**。
2. 松开按键或鼠标后，客户端把完整录音发送给识别服务。结果插入当前光标处，原文保留。可继续录下一段或用键盘修改，**点击回车图标或按 Enter 才会发给 AI**。
3. 录音时按 **Esc** 可以放弃本段，不上传。录满 60 秒自动停录，松开才上传。识别中按 **Esc** 或点击麦克风可以放弃结果，已经发出的请求仍可能计费。切到设置页、关闭面板或切换到其他窗口也会取消当前录音或识别。

语音功能使用系统默认麦克风和本机 `.minecraft/tilde/config.json` 的 `deepseek_api_key`，也支持 `DEEPSEEK_API_KEY` 环境变量。多人游戏也需要在客户端配置密钥。改配置后请重启游戏。如果无法录音，请检查默认输入设备和系统的麦克风权限。

录音只放在内存中，由客户端直接上传到 `deepseek_base_url` 指定的服务，游戏服务器收不到录音和本机密钥。默认使用 [DeepSeek 语音识别](https://api-docs.deepseek.com/zh-cn/guides/asr/)，按音频时长单独计费，不计入面板的 token 统计。自定义服务需要支持 `POST /v1/tools/asr` 和 HTTPS，本机回环地址可用 HTTP。

## 执行、确认和撤销

以下确认规则适用于默认 Auto 模式。Manual 会增加确认，Bypass 会跳过确认。模型可能误解需求，命令通过检查也可能在执行时失败。

1. **先查后跑**：每条命令先用游戏解析器检查，不通过不执行；出错时把出错位置和“你是不是想写 …”告诉 AI。
2. **识别出高风险操作时先询问**：kill、`fill`/`clone` 超过 4096 格、setworldspawn、改 gamerule/难度、op/deop、stop、ban/kick、datapack disable、对其他玩家 tp/clear；WorldEdit 的 `//set` `//replace` `//regen` `//cut`、不带 `-n` 的 `//paste`、选区超过 50000 格的区域操作。
   - 会拆开 `execute ... run` 检查里面的命令。
   - `function` 会检查函数内容，包括函数标签和任意层嵌套调用；读不到内容或调用太深时也先问你。
   - 数据包里的 load/tick 函数在写入前就检查，会合并所有数据包的 load/tick 标签。
   - 你拒绝后，AI 会被告知不要换写法绕过。
3. **改世界前备份**。每次进世界后，第一个会改变世界的命令执行前，把整个存档打包到 `.minecraft/tilde/backups/<存档>-<时间>.zip`，每个存档保留最近 5 份。备份失败就不执行。恢复时先退出游戏，另存现有存档，在空目录解压备份，确认存档根目录含有 `level.dat` 后再放入游戏的存档目录。
4. **连续失败保护**。同一轮连续失败 3 次后，工具会返回停止信号和最近的错误，让模型把问题交给玩家。
5. **背包变化由代码核对**：AI 每执行一条命令，mod 都对比执行前后你的背包，把实际变化（例如“煤炭 +105，煤矿石没变”）附在结果里交给 AI，它的回复要按这个写。
6. **方块改动可撤销**。点 [撤销] 可恢复记录到的方块及其方块实体数据。默认在内存里保留最近 20 次，退出世界就清空，一次最多 32768 格。生物、物品、时间天气、游戏规则不在撤销范围内。WorldEdit 的改动用它自己的 `//undo`。
7. **不认识的 mod 命令先问你**：系统不知道 mod 的命令会改什么，所以第一次用某个 mod 的某条命令（包括 `execute` 和函数里的）先问你。你在确认卡片上允许后，这个 mod 这个版本的这条命令以后不再问，记录在 `memory/trusted_commands.json`，AI 没有工具能改这个文件；mod 更新后会重新问。选 [本次都允许] 跳过的命令和 Bypass 模式都不会记录。删掉这个文件就能全部重新询问。查看帮助（`<命令> help`）和 WorldEdit 的只读命令不问。Manual 模式仍然每条都问。
8. **撤销不了时会提醒**：[撤销] 只能还原游戏记录到的方块改动，而 mod 可能用自己的方式改世界。所以 mod 命令执行后都会单独提醒你：没有记录到改动时，[撤销] 可能无效；记录到一部分时，[撤销] 可能只还原这部分。

## 续聊与长期记忆

面板和 `/ai <需求>` 会把最近 8 轮成功的问答保存在游戏实例的 `tilde/memory/conversations/` 中。按存档文件夹名和玩家 UUID 分开，每条长文本截取前约 4000 字符。下次进同一存档，面板自动显示这些问答，提问时也会把它们作为上下文发给模型。不会重放工具操作或导入旧版日志。

更新时替换 `mods/` 中的 JAR 即可。换整合包或游戏目录时，保留原来的 `tilde/memory/` 和 `tilde/notes/`。存档文件夹改名或玩家 UUID 改变也会影响续聊。

文件在 `.minecraft/tilde/memory/`，可以直接打开改：

- **地点** `places/<存档>.json`：`/ai 记住 家`，或对 AI 说“记住这里叫农场”。AI 用之前会看一看周围一大片，和备注对不上时先问你，不会断定东西没了。
- **偏好** `preferences.json`：对 AI 说“以后附魔都给满级”这类话时记下，所有存档通用。
- **纠错经验** `corrections.json`：代码自动记录。同一次请求里，一条命令被游戏拒绝，紧接着只改动一小处就通过了，就记下“左边不行，要写右边”（例如 `sharpnes → sharpness`）。换了个命令，或者靠删掉那部分才通过的，不记。按游戏版本区分，换版本后旧经验不再使用。
- **模组命令用法**保存在 `mod_commands.json`。直接执行模组命令成功后，只有观察到方块或背包变化，或游戏对结构化命令返回正值，才会记录。仅检查、被拒绝、报错或仅有文字反馈都不计入。模组自己解析自由文本时还必须观察到方块或背包变化。最多保留 300 种格式，按游戏版本和模组版本匹配。这里只保存命令格式、次数、依据和日期，不保存实际参数或聊天内容。用 `/ai 记忆` 查看最近 10 条，`/ai 忘记 e1` 可删除对应条目。这些记录不影响授权。
- **信任的 mod 命令** `trusted_commands.json`：只有你在确认卡片上允许时才写入，见安全规则第 7 条。

AI 新记、改动地点或偏好时，会在聊天或面板里单独告诉你，并带 [撤销]。每次请求会附带偏好、地点、纠错和当前玩家状态。背包和当前位置会重新读取，诊断日志及相关对话可能包含这些信息。

## 文件位置（`.minecraft/tilde/`）

| 文件 | 说明 |
|---|---|
| `config.json` | 首次启动生成。`deepseek_api_key`（必填，也可以用环境变量 `DEEPSEEK_API_KEY`）、`deepseek_model`（默认 `deepseek-flash`）、`deepseek_reasoning_effort`（`none`/`low`/`high`/`max`，默认 `none`）、`permission_mode`（默认 `auto`）、`backups_keep`、`confirm_timeout_seconds` 等 |
| `backups/` | 自动备份 |
| `memory/` | 长期记忆和按存档及玩家保存的近期问答 |
| `notes/mods/<modid>.md` | 自定义 UTF-8 速查卡，可选 front matter 写 `description`（见[和其他 mod 一起用](#和其他-mod-一起用)）。优先于同名内置卡，更新 JAR 时保留。AI 可按需读取前 20000 字符 |
| `logs/<日期>.jsonl` | 对话记录：每次请求一行，包括你说的话、每一步和游戏的回应、AI 的思考、记忆改动、回复和用量。只存在本机，保留 30 天 |
| `usage.json` | 每天的 tokens 用量（命中缓存的输入 / 未命中的输入 / 输出） |
| `panel.json` | 面板宽度 |

## AI 能用的工具

`search`（按中英文名、ID 或模组查物品、方块、附魔、实体和命令）、`mod_info`（模组资料、命令树、近期用法）、`recipes`（实际加载的配方）、`suggest`、`check`、`run`、`inspect`（读玩家背包、方块、区域、实体）、`write_datapack`、`read_notes`（新版本写法纠正和模组速查卡）、`undo`、`remember` / `recall` / `forget`（长期记忆）。

定义在 `src/main/resources/tilde/tools.json`，系统提示在 `system_prompt.txt`，速查卡在 `notes/`。

## 和其他 mod 一起用

装了其他 mod 不用额外配置。系统提示只列前 60 个模组，AI 可以用 `mod_info` 继续翻页。进世界和 `/reload` 后，游戏会重新提供物品、方块、命令、配方和语言文件里的说明。

| AI 要查的内容 | 工具和参数 |
|---|---|
| 已安装的模组、名称和版本 | `mod_info({})` |
| 模组简介、命令列表、分类计数、配方类型、速查卡和最近用过的格式 | `mod_info({"mod":"worldedit"})` |
| 不知道命令名时列出命令 | `search({"mod":"worldedit","type":"command"})`，也可以指定 `item` 等类型 |
| 查看所有参数节点、类型、示例和重定向 | `mod_info({"command":"//replace"})`，保留完整斜杠 |
| 查看下一层候选 | `suggest({"command":"time set "})`，注意末尾空格 |
| 查看某个模组的命令经验 | `recall({"kind":"mod_command","query":"worldedit"})` |

`search`、`mod_info` 每页最多 20 项，`suggest` 每页最多 40 项。返回 `next_offset` 时将它作为下次的 `offset`，其他参数保持不变。命令树来自服务端，物品等按命名空间匹配，可能与模组 ID 不同。模组自定义语法可能只暴露一个 `<args>`，仍需查模组帮助并核对执行结果。仅在客户端注册的命令不在这棵树中。

**mod 作者可以附带速查卡**：在 jar 里放 `tilde/notes/mods/<你的 mod id>.md`，AI 就能用 `read_notes('mods/<id>')` 读到。写法参考 `src/main/resources/tilde/notes/mods/worldedit.md`。一个 mod 只能写自己的那张卡，不能替换 `version_fixes` 或别的 mod 的卡；单张最多读 20000 字符，AI 读到时会被告知这只是参考，不能改变规则。

速查卡开头可以写一段和 Agent Skills 相同格式的 front matter，用 `description` 说明什么时候该读这张卡：

```markdown
---
name: worldedit
description: 用 WorldEdit 选区、批量替换、复制粘贴或加载蓝图前读。含参数写法、确认规则和撤销的坑。
---

# WorldEdit 7.4.4（Fabric）
```

`description` 会接在系统提示的模组列表里，最多显示 100 字，只用来帮 AI 判断什么时候读这张卡。AI 读卡时拿到的是 front matter 之后的正文。目前只认单行的 `键: 值`，`name` 只是展示用，卡片仍按文件名里的 mod id 查找。不写 front matter 的旧卡照常可用。速查卡只是参考资料，不是 skill 意义上的指令：写进去的内容不能改变确认规则，也不能代替玩家授权。

不支持的情况：纯界面 mod，和只有机器、需要手动操作的玩法。AI 能看到这些 mod 的物品和配方，但不能替你操作。

## 开发

请先切换到仓库的 `mod/` 目录。以下测试仅用于单独创建的测试存档。

```bash
./gradlew build      # 产物 build/libs/tilde-<版本>.jar，同时跑单元测试（危险命令规则、纠错识别）
./gradlew runServer  # 开发服务器，目录 run/
./gradlew runClient  # 开发客户端
```

**自动测试接口**：mod 里有一个只给自动测试用的本机 HTTP 接口，玩家的游戏里默认关闭（不开端口，也不生成 token）。开发时在 `run/tilde/config.json` 里设 `"test_api": true` 和 `"port": 25600`（不和正在玩的游戏冲突）。打开后它只监听 `127.0.0.1`，每个请求都要带 `Authorization: Bearer <tilde/token 的内容>`。

```bash
python tools/smoke_test.py --game-dir run --port 25600
```

对开发客户端（有玩家在线，会多测背包变化）：`--world saves/aitest`。

默认仅做只读检查。添加 `--write` 会修改方块、数据包和测试记忆。添加 `--agent` 会向 DeepSeek 发送真实请求并消耗额度。测试接口包括以下路径。

- `/check`、`/suggest`、`/run`、`/inspect`、`/undo`、`/reload_datapacks`、`/search`
- `/tool`：直接调用 AI 的某个工具，不经过模型
- `/agent`：跑一次完整的 AI 请求
- `/debug/panel`：只在开发环境里有，用来驱动面板做界面测试和截图
