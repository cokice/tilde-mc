---
name: version-fixes
description: 写物品组件、数据包或不确定新版命令写法时读。列出 26.2 里已验证的旧写法到新写法。
---

# 版本修正清单（Minecraft Java 26.2）

你的训练数据里有很多旧写法。下面每条都在 26.2 里用 check 验证过（2026-10-12）。

## 物品：用组件，不用旧 NBT

- 格式：`物品id[组件=值,组件=值]`；`[!组件]` 去掉默认组件。
- 旧写法 `netherite_sword{Enchantments:[{id:"sharpness",lvl:5}]}` 已失效（报“参数后应有空格分隔”）。

| 需求 | 正确写法 |
|---|---|
| 附魔 | `give @s netherite_sword[enchantments={sharpness:5,looting:3}]` |
| ✗ 旧附魔组件 | `enchantments={levels:{sharpness:5}}` 会报错 |
| 附魔书 | `give @s enchanted_book[stored_enchantments={mending:1}]` |
| 名字 | `give @s diamond_sword[custom_name="神剑"]` 或 `custom_name={text:"神剑",color:"gold",italic:false}` |
| 描述 | `give @s diamond_sword[lore=[{text:"第一行",color:"gray"}]]` |
| 无法破坏 | `give @s diamond_sword[unbreakable={}]` |
| 药水 | `give @s potion[potion_contents={potion:"minecraft:strong_healing"}]` |
| 烟花 | `give @s firework_rocket[fireworks={flight_duration:3}] 64` |
| 属性 | `give @s diamond_sword[attribute_modifiers=[{type:"attack_damage",amount:10,operation:"add_value",id:"ai:dmg",slot:"mainhand"}]]` |
| 玩家头 | `give @s player_head[profile={name:"Notch"}]` |

- 附魔等级以 search 返回的 `max_level` 为准；`exclusive_with` 里的附魔不能同时出现在生存附魔台/铁砧，但命令能强行加。

## 文本组件

用 SNBT 写对象即可：`tellraw @s {text:"hi",color:"gold"}`；实体名 `summon zombie ~ ~ ~ {CustomName:{text:"Bob"},PersistenceRequired:1b}`。

## 背包与装备

- 判断：`execute if items entity @s armor.head * run ...`
- 放置：`item replace entity @s weapon.offhand with totem_of_undying`
- 槽位名：`hotbar.0`~`hotbar.8`、`inventory.0`~`inventory.26`、`armor.head/chest/legs/feet`、`weapon.mainhand`、`weapon.offhand`（inspect player 返回的就是这些名字）
- `clear <目标> <物品> 0`：数量写 0 **只计数、不清除**（反馈是“找到…”）。要全部清掉就不写数量：`clear @s coal_ore`；清指定数量写正数：`clear @s coal_ore 64`。
- 把一种物品换成另一种：先 `clear @s 旧物品`，再 `give @s 新物品 数量`，然后看 run 结果里的 inventory_changes 确认两边都变了。

## 数据包

- 目录都是**单数**：`data/<ns>/function/`、`structure/`、`loot_table/`、`recipe/`、`advancement/`、`tags/function/`。
- `pack.mcmeta`：`{"pack": {"description": "...", "min_format": [107, 1], "max_format": 107}}`（write_datapack 会自动生成）。
- 函数文件里命令不带开头的 `/`；一行出错整个函数都加载失败。
- `data/minecraft/tags/function/load.json` / `tick.json` 里的函数会在重载时/每 tick 自动运行，危险命令会被要求确认。

## 结构

- 结构文件：`saves/<世界>/generated/<ns>/structure/<名>.nbt`（单数）。
- 放置：`place template <ns>:<名> ~ ~ ~`

## 26.x 新内容

- 矛：`wooden_spear` … `netherite_spear`；新附魔 `lunge`（例如 `give @s netherite_spear[enchantments={lunge:3}]`）。
