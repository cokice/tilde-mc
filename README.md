<p align="center">
  <img src="docs/media/tilde.svg" width="100%" alt="Tilde">
</p>

<h3 align="center">波浪</h3>

<p align="center">
  <b>Minecraft Java 26.2</b>　·　Fabric　·　Java 25　·　DeepSeek
</p>

<p align="center">
  <a href="https://github.com/cokice/tilde-mc/releases/latest"><b>下载模组</b></a>　·　
  <a href="#安装">安装</a>　·　
  <a href="#agent-架构">Agent 架构</a>　·　
  <a href="mod/README.md">使用手册</a>　·　
  <a href="docs/DESIGN.md">开发指南</a>　·　
  <a href="#使用许可">非商用许可</a>　·　
  <a href="README.en.md">English</a>
</p>

Tilde 是一个能在游戏里执行操作的中文 AI 助手。你可以打字，也可以按住 <kbd>~</kbd> 所在的键说话。它会查当前世界里的物品、配方和命令，调用 Minecraft 自己的命令解析器，再根据实际执行结果回答。整个助手都在 Fabric 模组里，不用另开程序。

## 「把时间调到日落」

![Tilde 在村庄里收到请求，展示待确认命令，随后太阳落向地平线](docs/media/sunset.gif)

这次，游戏拒绝了 `time set sunset`。Tilde 查了当前版本的命令补全，改用 `time set 12000`。第二条命令获准执行后，村庄的天色变了。[展开看游戏返回的错误和修正过程](docs/media/steps.png)

## 只换两个字，背包里会有什么？

两次都从空背包和空对话开始。我们没有指定材质、物品清单或数量。

| 给我一套**基础**生存装备 | 给我一套**高级**生存装备 |
| :---: | :---: |
| [![基础装备的实机背包](docs/media/basic.png)](docs/media/basic.png) | [![高级装备的实机背包](docs/media/advanced.png)](docs/media/advanced.png) |
| 石制工具、皮甲、面包、火把、木板、工作台、熔炉和床 | 附魔下界合金装备、鞘翅、不死图腾、治疗药水和烟花 |
| [查看对话](docs/media/basic-chat.png) | [查看对话](docs/media/advanced-chat.png) |

这是 DeepSeek 在测试存档里做出的两次选择。装备进了背包，需要自己穿上。换个模型、存档或问法，结果可能不同。

## Agent 架构

![玩家请求通过权限检查后，AgentSession 把上下文交给 DeepSeek。模型可以直接回答，也可以调用工具。查询结果、执行反馈和错误都会回到会话，供模型决定下一步。](docs/media/agent.svg)

**DeepSeek 选择下一步，Minecraft 判断命令能否执行。** 即使在单人世界，权限检查和工具调用也由游戏的集成服务端处理。

日落演示里的 `time set sunset` 通过了语法检查，执行时才报错。模型拿到这条反馈后，就能在同一次请求里查补全、改参数、再试一次。你可以用 `/ai stop` 中止后续步骤。[查看模块分工和源码](docs/DESIGN.md#一条请求经过哪些地方)

## 安装

1. 在 **Minecraft Java 26.2** 安装 [Fabric Loader](https://fabricmc.net/use/installer/) 0.19.3 或更新版，以及对应游戏版本的 [Fabric API](https://modrinth.com/mod/fabric-api)。使用 Java 25。
2. 在 [Releases](https://github.com/cokice/tilde-mc/releases/latest) 下载 `tilde-*.jar`，放到当前游戏实例的 `mods/`。首次启动后退出游戏。
3. 打开实例目录下的 `tilde/config.json`，把 [DeepSeek API 密钥](https://platform.deepseek.com/api_keys) 填到 `deepseek_api_key`，也可以设置环境变量 `DEEPSEEK_API_KEY`。重新启动游戏。
4. 进入开启作弊的单人测试世界，短按 <kbd>~</kbd> 所在的键（不用按 Shift），或输入 `/ai`。先试试「看看我背包里有什么」。

**从 AI Bridge 升级**　先移走旧 JAR，保留原来的 `ai-bridge/` 数据目录。Tilde 会继续读取里面的设置和记忆。[查看目录选择规则](mod/README.md#安装)

**多人游戏**　服务端也要装 Tilde 和 Fabric API，并配置模型密钥。使用者需要管理员权限。客户端装好模组后可用面板，语音还需要客户端自己的密钥。普通玩家无法靠客户端获得服务器权限。

## 在游戏里

| 操作 | 用法 |
| --- | --- |
| 打开面板 | 短按 <kbd>~</kbd> 所在的键，或输入 `/ai`。拖动左边缘调整宽度 |
| 边走边说 | 长按约 0.3 秒，看到波形后说话。松开后在物品栏上方看文字，按 <kbd>Enter</kbd> 发送、<kbd>Esc</kbd> 取消。想修改就短按同一个键打开面板 |
| 编辑和阅读 | <kbd>Shift</kbd> + <kbd>Enter</kbd> 换行，输入框最多显示四行。回复逐段出现，点击步骤数展开执行过程 |
| 记住位置 | 站在家门口输入 `/ai 记住 家`。用 `/ai 记忆` 查看，用 `/ai 忘记 <编号>` 删除 |
| 和其他模组一起用 | 试试「我装了哪些模组？这个物品在当前整合包里怎么合成？」[查看适配范围和速查卡](mod/README.md#和其他-mod-一起用) |
| 指着目标提问 | 把准星对准箱子或生物，再说「这个箱子里有什么」「把这只羊染成红色」 |
| 停止或撤销 | `/ai stop` 停止后续操作，`/ai undo` 撤销上次请求中记录到的改动 |

## 第一次使用，建议先开 Manual

默认的 **Auto** 会直接执行普通操作，遇到识别出的高风险操作再询问。希望每次改动世界前都看一眼命令，可以点面板顶部的 **设置 → Manual**，或输入 `/ai settings mode manual`。

- 只有在能估算出编辑范围超过 **4096 格**时，Tilde 才会提前备份整个存档。同一轮请求最多备份一次，默认每个存档仅保留最新一份。重要存档请另存一份。
- **退出世界后不能撤销**。本次会话内可恢复记录到的方块、背包、时间和天气，移除命令新生成且仍在加载范围内的实体。撤销无法复活生物、还原原有实体的状态或保证恢复其他模组的全部改动。
- 模型和语音使用你配置的 API，可能产生费用。提问时会发送相关上下文，包括玩家名、在线玩家、世界名、位置、记忆和工具查询结果。录音在松开按键后由客户端上传给识别服务。
- 续聊按存档和玩家保存最近 8 轮成功问答。`/ai reset` 清除续聊，长期记忆和独立日志仍保留。**请勿分享配置文件、存档备份或日志原件。** [数据与权限说明](mod/README.md)

## 开发

在仓库根目录运行以下命令。使用 JDK 25，首次构建需要联网下载依赖。

```sh
cd mod
./gradlew build
```

Windows PowerShell 下使用 `.\gradlew.bat build`。测试会随构建执行，JAR 在 `mod/build/libs/`。普通构建不需要 API 密钥或麦克风。

[架构与测试](docs/DESIGN.md)　·　[提交问题](https://github.com/cokice/tilde-mc/issues)

## 社区

Tilde 认可 [LINUX DO 社区](https://linux.do/)，感谢佬友们分享技术经验。

## 使用许可

**非商用可自由使用、修改和分享，分发时请保留署名。** Tilde 采用 [PolyForm Noncommercial 1.0.0](LICENSE)，无需公开修改后的源码。

分发源码、修改版、JAR 或包含 Tilde 的整合包时，请一并提供许可全文或[官方链接](https://polyformproject.org/licenses/noncommercial/1.0.0)，并原样保留 [NOTICE](NOTICE) 中的署名行。

> Required Notice: Tilde by cokice (https://github.com/cokice/tilde-mc)

官方 JAR 已包含许可和署名。商业用途需另获授权。许可对教育机构、慈善组织等另有规定，具体以许可原文为准。

新许可适用于自 v0.1.8 起新增和修改中受版权保护的部分。[v0.1.7 已按 CC0 1.0 发布的内容](https://github.com/cokice/tilde-mc/blob/v0.1.7/LICENSE) 仍可按原条款使用。

<sub>独立社区项目，与 Mojang 和 Microsoft 无隶属关系。Minecraft 及游戏画面中的第三方素材归各自权利人所有。</sub>
