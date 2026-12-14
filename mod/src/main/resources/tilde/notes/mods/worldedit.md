---
name: worldedit
description: 用 WorldEdit 选区、批量替换、复制粘贴或加载蓝图前读。含参数写法、确认规则和撤销的坑。
---

# WorldEdit 7.4.4（Fabric）

## 必须知道

- 游戏只认命令名，后面的参数是 WorldEdit 自己解析的：**check 通过不代表写对**，以 run 的反馈为准。
- 不确定用法时：`run('//help <命令>')`，反馈里有 Usage 和参数说明。
- 撤销用 `//undo`（bridge 的 undo 工具对 WorldEdit 无效）。
- `//set`、`//replace`、`//regen`、`//cut`、不带 `-n` 的 `//paste`、选区超过 50000 格的区域操作，会先请用户确认。

## 选区

- `//pos1 [坐标]`、`//pos2 [坐标]`：不带坐标时用玩家脚下位置；带坐标写成 `//pos1 10,64,-20`。
- `//size`：显示选区大小和方块数。
- 手里拿木斧左/右键也会改选区，提醒用户别拿着木斧乱点。

## 常用

| 命令 | 用法 |
|---|---|
| `//set <图案>` | 整个选区设为图案，如 `//set stone`、`//set 50%stone,50%cobblestone` |
| `//replace [遮罩] <图案>` | 如 `//replace dirt grass_block` |
| `//copy` / `//paste [-a]` | `-a` 跳过空气，`-o` 粘贴到原位置，`-n` 只选区不粘贴 |
| `//schem load <名>.schem` | 文件名要带 `.schem`；文件在 `.minecraft/config/worldedit/schematics/` |

方块状态写法和原版一样：`oak_stairs[facing=north]`。
