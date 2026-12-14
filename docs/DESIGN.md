# Tilde 开发指南

[首页](../README.md) · [玩家手册](../mod/README.md) · [工具定义](../mod/src/main/resources/tilde/tools.json) · [系统提示](../mod/src/main/resources/tilde/system_prompt.txt)

## 一条请求经过哪些地方

```mermaid
flowchart LR
    A[面板或 /ai] --> B[服务端权限检查]
    B --> C[AgentSession]
    C <-->|文本与工具调用| D[DeepSeek]
    C --> E[ToolRunner]
    E --> F[资料检索与世界查询]
    F --> C
    E --> G[命令解析与确认]
    G --> H[按需备份并执行]
    H --> I[反馈与变化记录]
    I --> C
```

| 入口 | 职责 |
| --- | --- |
| [Tilde](../mod/src/main/java/io/github/cokice/tilde/Tilde.java) | 初始化模组，注册命令和网络事件，跟随存档启停服务 |
| [PanelClient](../mod/src/client/java/io/github/cokice/tilde/client/panel/PanelClient.java) | 处理快捷键和面板事件。语音输入在客户端转写，只在用户发送后把文字交给游戏服务端 |
| [PanelChannel](../mod/src/main/java/io/github/cokice/tilde/agent/PanelChannel.java) | 检查玩家权限、接收请求、处理确认，将状态和消息发回对应玩家 |
| [AgentManager](../mod/src/main/java/io/github/cokice/tilde/agent/AgentManager.java) | 管理会话、线程、玩家快照和目录索引 |
| [AgentSession](../mod/src/main/java/io/github/cokice/tilde/agent/AgentSession.java) | 执行模型和工具之间的循环。每次只处理同一玩家的一个请求 |
| [ChatStream](../mod/src/main/java/io/github/cokice/tilde/agent/ChatStream.java) | 转发可见文本，按索引组装工具调用。收到完整结束标记和合法参数后，才把工具调用交给会话 |
| [ToolRunner](../mod/src/main/java/io/github/cokice/tilde/agent/ToolRunner.java) | 执行工具、匹配确认规则、调用备份和记录可撤销内容 |
| [CommandService](../mod/src/main/java/io/github/cokice/tilde/service/CommandService.java) | 在游戏线程上检查和执行命令，收集返回值、输出、背包差异与方块记录 |

### 模型可以尝试，游戏负责裁定

命令通过语法解析，仍可能在执行时失败。比如 [日落实测](media/steps.png) 里，游戏接受命令结构，却找不到名为 `sunset` 的时间标记。模型收到失败信息后调用补全工具，再提出有效参数。不要把解析成功、执行成功和达成目标合并成一个布尔值。

模组加载与数据包重载时会更新命令树、注册表、翻译和配方。需要帮助模型理解第三方命令时，可以为该模组编写 [速查卡](../mod/src/main/resources/tilde/notes/mods/worldedit.md)。本地卡片放在 `tilde/notes/mods/<modid>.md`。卡片不具有授权效力。

### 数据边界

单人世界也有集成服务端。聊天密钥和世界数据在服务端，语音密钥和麦克风在客户端。模型只能看到请求中附带的上下文与工具提供的信息。发送请求会把相关内容交给配置的 API 提供方。

[ConversationStore](../mod/src/main/java/io/github/cokice/tilde/agent/ConversationStore.java) 只恢复近期问答。工具调用、确认权限、玩家状态快照和撤销记录不会从续聊文件中重放。玩家偏好、地点和纠错经验由 [MemoryStore](../mod/src/main/java/io/github/cokice/tilde/agent/MemoryStore.java) 管理。诊断日志独立存放。

## 构建与测试

使用 JDK 25，在仓库的 `mod/` 目录运行。首次构建需联网获取依赖。

| 目标 | macOS / Linux | Windows PowerShell |
| --- | --- | --- |
| 编译、测试并打包 | `./gradlew build` | `.\gradlew.bat build` |
| 仅运行单元测试 | `./gradlew test` | `.\gradlew.bat test` |
| 启动开发客户端 | `./gradlew runClient` | `.\gradlew.bat runClient` |

测试通过本地回环服务和模拟音频验证流式解析及录音逻辑。日常构建不需要真实密钥。检查测试结果可打开 `mod/build/reports/tests/test/index.html`。

### 对比 DeepSeek 提示词

在 `mod/` 下用 Python 3.10+ 运行 [prompt_eval.py](../mod/tools/prompt_eval.py)。脚本使用项目的系统提示、工具定义、虚构的玩家快照和预设反馈，记录模型下一步的回复或工具参数。它不连接游戏，也不会执行模型返回的命令。

```sh
python -X utf8 tools/prompt_eval.py
python -X utf8 tools/prompt_eval.py --rescore build/results.jsonl
```

第一条离线检查模板和工具，第二条给已有的 JSONL 重新打分。**加上 `--live` 才会向 DeepSeek 官方接口发起付费请求**。可用 `DEEPSEEK_API_KEY`，或用 `--config` 指向 Tilde 的配置文件读取密钥、模型和推理档位。以下示例只测三个场景，各两次。

```sh
python -X utf8 tools/prompt_eval.py --live --effort high --cases hand inventory top_up --repeat 2 > build/results.jsonl
```

用 `--prompt` 指定另一份模板，保持工具定义、模型、档位和题目一致。比较时检查实际调用和回复。多一次只读查询也可能扣分，命中下一步不代表整个任务完成。

需要联机验证时，再在**独立测试实例**启用 `test_api`。它只监听回环地址，能代表游戏执行操作。不要暴露端口或分享令牌。参见 [本机测试接口](../mod/README.md#开发)。

## 反馈问题

请注明 Minecraft、Fabric Loader、Fabric API、Tilde 的版本，以及单人或多人环境。尽量给出一句可复现的请求、确认方式、预期行为和游戏实际反馈。截图请遮住玩家名、坐标、余额和服务器地址。不要上传配置、日志原件或世界备份。
