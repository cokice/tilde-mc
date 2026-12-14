<p align="center"><img src="docs/media/tilde.svg" width="100%" alt="Tilde"></p>

<h3 align="center">Ask your Minecraft world to do something. Check what actually changed.</h3>
<p align="center"><a href="https://github.com/cokice/tilde-mc/releases/latest"><b>Download Tilde</b></a> · <a href="README.md">简体中文</a> · <a href="docs/DESIGN.md">Developer guide (Chinese)</a> · <a href="#license">Noncommercial license</a></p>

Tilde is a Fabric mod for Minecraft Java 26.2. It uses DeepSeek to turn text or voice input into actions in your world. It can inspect your inventory, look up loaded recipes and mod commands, and check proposals against the game's own command parser. The panel and assistant replies are currently in **Simplified Chinese**.

![A request to change the time to sunset, followed by command approval and the actual change in-game](docs/media/sunset.gif)

In this run, Minecraft rejected `time set sunset`. Tilde checked completions and tried `time set 12000`. The second command worked. The animation uses accelerated footage from a test world with scripted text input and approval clicks. DeepSeek generated the commands. [See the game feedback](docs/media/steps.png).

## Try it

1. Use Java 25, [Fabric Loader](https://fabricmc.net/use/installer/) 0.19.3 or newer and [Fabric API](https://modrinth.com/mod/fabric-api) for Minecraft Java 26.2. Place the [release JAR](https://github.com/cokice/tilde-mc/releases/latest) in the instance's `mods/` directory.
2. Launch and quit the game once. Set `deepseek_api_key` in `tilde/config.json` or use the `DEEPSEEK_API_KEY` environment variable. Restart Minecraft. When upgrading from AI Bridge, remove its JAR and keep its data folder. Existing installations continue to use `ai-bridge/` until a new `tilde/config.json` exists.
3. Open a single-player test world with cheats enabled. Press the grave accent key (the key sharing <kbd>~</kbd> on US keyboards) or type `/ai`. In multiplayer, the server needs Tilde, Fabric API and the model key. Players need operator permissions.
4. Select **设置 → Manual** to review world changes before execution. Try `把时间调到日落` (set the time to sunset). Hold the panel key for 0.3 seconds to speak while moving. Release to see the text above the hotbar. Press Enter to send, Esc to cancel, or tap the panel key to edit. Voice input requires a local client key.

## What does “survival gear” mean?

With empty inventories and no prior conversation, we asked twice. DeepSeek selected the items independently on each run. Other runs may differ. The player still has to equip the armor.

| Basic survival gear | Advanced survival gear |
| --- | --- |
| [![Basic inventory](docs/media/basic.png)](docs/media/basic-chat.png) | [![Advanced inventory](docs/media/advanced.png)](docs/media/advanced-chat.png) |
| Stone tools, leather armor, bread, torches and a bed | Enchanted netherite gear, elytra, totems and potions |

## Before using it in a real world

- Aim at a block or entity before asking about it. Each message includes the target under your crosshair, its distance and either the block coordinates or the entity UUID.
- **Auto** is the default. It runs ordinary commands without asking and requests confirmation for recognized risks. Tilde backs up a save only before edits estimated to cover **more than 4,096 blocks**, once per request. By default it retains one archive per save. Keep independent backups of important worlds.
- `/ai stop` stops further work. `/ai undo` can restore recorded blocks, inventory slots, time and weather, and remove newly spawned entities that are still loaded. Undo skips conflicting inventories and cannot revive entities or restore every third-party change. **Undo history expires when the world closes.**
- Requests may incur API charges. The model receives context such as world and player names, current state, tool feedback and conversation history. The client uploads a complete recording to the recognition endpoint on release. Press Esc while recording to cancel.
- Tilde keeps up to eight completed exchanges per player and save. `/ai reset` clears this context. Separate logs and long-term memories remain. Keep keys, config, backups and logs private.

## Build

From the repository root, run `cd mod` and then `./gradlew build` (PowerShell: `.\gradlew.bat build`) with JDK 25. The JAR is in `mod/build/libs/`. Unit tests run without a key or microphone.

## License

You may use, modify and share Tilde for noncommercial purposes under [PolyForm Noncommercial 1.0.0](LICENSE). You do not have to publish your changes.

When distributing covered source code, forks, JARs or modpacks, include the license text or [its URL](https://polyformproject.org/licenses/noncommercial/1.0.0) and keep this line from [NOTICE](NOTICE) intact.

> Required Notice: Tilde by cokice (https://github.com/cokice/tilde-mc)

The official JAR includes both files. Commercial use requires separate permission. See the license for specific permissions for educational institutions, charities and other listed organizations.

This applies to copyrightable additions and changes from v0.1.8 onward. Material already published under [CC0 1.0 in v0.1.7](https://github.com/cokice/tilde-mc/blob/v0.1.7/LICENSE) remains available on those terms. Third-party materials retain their respective terms.

Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.
