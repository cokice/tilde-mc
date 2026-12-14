"""Smoke test through the mod's local test interface (needs "test_api": true in tilde/config.json).

Usage:
    python tools/smoke_test.py --game-dir run --port 25600 [--write] [--agent]

With neither --write nor --agent, only read-only checks run.
--world names the save folder (default "world" for the dev server; "saves/aitest" for the dev client).
--write changes blocks near (0, -60, 0) (made for a superflat test world)
and writes test data packs into the world.
--agent also asks the assistant a few questions (uses the DeepSeek API).
"""

import argparse
import json
import shutil
import pathlib
import sys
import urllib.error
import urllib.request

WORLD = "world"  # save folder under --game-dir; set by --world
PASSED = []
FAILED = []


def call(base, token, path, body=None):
    data = None if body is None else json.dumps(body).encode("utf-8")
    request = urllib.request.Request(base + path, data=data, method="GET" if body is None else "POST")
    request.add_header("Authorization", "Bearer " + token)
    request.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(request, timeout=90) as response:
            return response.status, json.loads(response.read().decode("utf-8"))
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode("utf-8"))


def expect(name, condition, detail=None):
    if condition:
        PASSED.append(name)
        print("  ok   " + name)
    else:
        FAILED.append(name)
        print("  FAIL " + name)
        if detail is not None:
            print("       " + json.dumps(detail, ensure_ascii=False)[:1500])


def read_only_tests(base, token, game_dir):
    print("read-only")
    status, health = call(base, token, "/health")
    expect("health", status == 200 and health["ok"], health)

    status, unauth = call(base, "wrong-token", "/health")
    expect("wrong token rejected", status == 401, unauth)

    _, result = call(base, token, "/search", {"query": "ai", "type": "command", "limit": 20})
    expect("catalog has /ai from tilde", any(r.get("id", "").lstrip("/") == "ai" and r.get("info", {}).get("mod") == "tilde" for r in result.get("results", [])), result)
    _, result = call(base, token, "/search", {"query": "give", "type": "command", "limit": 20})
    expect("catalog has /give from minecraft", any(r.get("id", "").lstrip("/") == "give" and r.get("info", {}).get("mod") == "minecraft" for r in result.get("results", [])), result)

    bad = "give @s netherite_sword[enchantments={sharpnes:5}]"
    _, result = call(base, token, "/check", {"command": bad, "as": "console"})
    error = result.get("error", {})
    expect("check typo fails", result.get("ok") is False, result)
    expect("check cursor at enchantment name", bad[error.get("cursor", 0):].startswith("sharpnes"), result)
    expect("check did_you_mean sharpness", any("sharpness" in s for s in error.get("did_you_mean", [])), result)

    _, result = call(base, token, "/check", {"command": "/give @s netherite_sword[enchantments={sharpness:5,looting:3}]", "as": "console"})
    expect("check valid give", result.get("ok") is True and result.get("root") == "give", result)

    _, result = call(base, token, "/check", {"command": "give @s", "as": "console"})
    expect("check incomplete command fails", result.get("ok") is False, result)

    _, result = call(base, token, "/check", {"command": "gvie @s diamond", "as": "console"})
    expect("check unknown command suggests give", "give" in result.get("error", {}).get("did_you_mean", []), result)

    _, result = call(base, token, "/suggest", {"command": "give @s netherite_sw", "as": "console"})
    texts = [s["text"] for s in result.get("suggestions", [])]
    expect("suggest netherite_sword", any(t.endswith("netherite_sword") for t in texts), result)

    _, result = call(base, token, "/search", {"query": "锋利"})
    top = (result.get("results") or [{}])[0]
    expect("search 锋利 -> sharpness (max 5)", top.get("id") == "minecraft:sharpness" and top.get("info", {}).get("max_level") == 5, result)
    _, result = call(base, token, "/search", {"query": "矛", "limit": 20})
    expect("search 矛 finds netherite_spear", any(r["id"] == "minecraft:netherite_spear" for r in result.get("results", [])), result)
    _, result = call(base, token, "/search", {"query": "set", "type": "command", "mod": "worldedit"})
    if result.get("results"):  # only when WorldEdit is installed
        expect("search worldedit //set", result["results"][0].get("id") == "//set", result)

    # A command with no known owner asks before running, so a vanilla command that lost its owner would nag players.
    _, result = call(base, token, "/suggest", {"command": "/", "as": "console", "limit": 500})
    # A WorldEdit root already starts with "/" and is distinct from the vanilla root of the same name.
    roots = ["/" + s["text"] for s in result.get("suggestions", [])]
    unowned = []
    for root in roots:
        _, found = call(base, token, "/search", {"query": root, "type": "command", "limit": 20})
        hit = next((r for r in found.get("results", []) if r.get("id") == root), None)
        if hit is None or not hit.get("info", {}).get("mod"):
            unowned.append(root)
    expect("every top-level command has a known owner (%d)" % len(roots), len(roots) > 50 and not unowned, unowned or roots)

    tool = lambda name, arguments: call(base, token, "/tool", {"name": name, "arguments": arguments, "as": "console"})[1]["result"]
    result = tool("suggest", {"command": "  /time "})
    expect("suggest keeps trailing space for subcommands", "set" in result.get("next", []), result)
    result = tool("suggest", {"command": "time set "})
    expect("suggest keeps trailing space for values", any(v.endswith("day") for v in result.get("next", [])), result)
    first = tool("suggest", {"command": "/"})
    second = tool("suggest", {"command": "/", "offset": first.get("next_offset", 0)})
    expect("suggest second page", len(first["next"]) == first.get("next_offset") == 40
           and first["next"] + second["next"] == [r[1:] for r in roots[:80]], second)
    result = tool("search", {"mod": "tilde", "type": "command"})
    expect("search by mod without query", [r["id"] for r in result.get("results", [])] == ["/ai"], result)
    result = tool("mod_info", {"mod": "tilde"})
    expect("mod_info exposes metadata and commands", result.get("version") and result["commands"][0]["id"] == "/ai", result)
    result = tool("mod_info", {"command": "/time", "limit": 1})
    expect("command tree can be paged", result.get("total", 0) > 1 and result.get("next_offset") == 1, result)
    result = tool("mod_info", {"command": "/time", "offset": 1})
    expect("command tree includes nested paths", any(n["path"].startswith("/time ") for n in result.get("nodes", [])), result)
    result = tool("mod_info", {"mod": "tilde", "command": "/time"})
    expect("wrong command owner is rejected", result.get("error", {}).get("code") == "unknown_command", result)
    if "//replace" in roots:
        result = tool("mod_info", {"mod": "worldedit", "command": "//replace"})
        expect("mod_info preserves WorldEdit double slash", any(n["path"] == "//replace <args>" for n in result.get("nodes", [])), result)
    result = tool("recipes", {"item": "minecraft:diamond_sword"})
    recipe = (result.get("recipes") or [{}])[0].get("recipe", {})
    expect("recipes: how to make a diamond sword", result.get("total", 0) >= 1 and recipe.get("result", {}).get("id") == "minecraft:diamond_sword", result)
    expect("recipes: names of what is used", result.get("names", {}).get("minecraft:stick") in ("木棍", "Stick"), result)
    result = tool("recipes", {"item": "钻石剑"})
    expect("recipes: item by Chinese name", result.get("item") == "minecraft:diamond_sword" and result.get("total", 0) >= 1, result)
    result = tool("recipes", {"item": "minecraft:oak_planks", "mode": "usage", "limit": 50})
    expect("recipes: usage follows item tags", result.get("total", 0) > 5, result)
    expect("recipes: limit is capped at 20", len(result.get("recipes", [])) == 20, len(result.get("recipes", [])))
    result = tool("recipes", {"item": "minecraft:chest", "limit": 20})
    expect("recipes: a chest takes any planks", any("minecraft:planks" in json.dumps(r.get("recipe", {})) for r in result.get("recipes", [])), result)
    result = tool("recipes", {"item": "minecraft:bedrock"})
    expect("recipes: none found explains why", result.get("ok") and result.get("total") == 0 and "不代表" in result.get("hint", ""), result)
    result = tool("recipes", {"item": "绝对没有这种东西xyz"})
    expect("recipes: unknown item", result.get("ok") is False, result)

    for topic, heading in [("mods/worldedit", "# WorldEdit"), ("version_fixes", "# 版本修正清单"),
                           ("terrain", "# 地形与建筑选址")]:
        result = tool("read_notes", {"topic": topic})
        expect("read_notes: bundled %s returns only the body without a warning" % topic,
               result.get("ok") and result.get("content", "").startswith(heading) and "source" not in result, result)
    result = tool("read_notes", {})
    expect("read_notes: topics listed", "version_fixes" in result.get("topics", []), result)

    _, result = call(base, token, "/inspect", {"kind": "block", "pos": [0, -64, 0], "dimension": "minecraft:overworld"})
    expect("inspect block", result.get("ok") is True and "state" in result, result)

    _, result = call(base, token, "/inspect", {"kind": "box", "from": [0, -64, 0], "to": [400, 300, 400]})
    expect("inspect box too large rejected", result.get("error", {}).get("code") == "too_large", result)

    if health.get("players"):
        player = health["players"][0]
        request = {"kind": "terrain", "as": player, "detail": True, "site": [7, 9]}
        _, terrain = call(base, token, "/inspect", request)
        if terrain.get("error", {}).get("code") == "unsupported_dimension":
            expect("terrain rejects ceilings", "inspect box" in terrain["error"]["message"], terrain)
        else:
            rows = terrain.get("map", [])
            expect("terrain map and player", 0 < len(rows) <= 33 and sum(row.count("P") for row in rows) == 1
                   and len(terrain["height_grid"]) == len(rows), terrain)
            expect("terrain details and sites", len(terrain.get("directions", {})) == 8 and "biome_pct" in terrain
                   and "sites" in terrain and len(terrain["sites"]) <= 3, terrain)


def write_tests(base, token, game_dir):
    print("write (run mode)")
    run = lambda command, **extra: call(base, token, "/run", {"command": command, "as": "console", "reason": "smoke test", **extra})[1]

    # No player is online on a test server, so keep the test area loaded explicitly.
    run("forceload add -16 -16 16 16")
    run("fill -2 -60 -2 6 -55 6 air")
    result = run("setblock 0 -60 0 chest")
    expect("run setblock chest", result.get("ok") is True and result.get("changed_blocks", 0) >= 1, result)
    result = run("item replace block 0 -60 0 container.0 with diamond 5")
    expect("run item replace", result.get("ok") is True, result)

    result = run("fill 0 -60 0 4 -58 4 stone")
    expect("run fill reports 75 changed blocks", result.get("changed_blocks") == 75 and "undo_id" in result, result)
    undo_id = result.get("undo_id")
    repeat = run("fill 0 -60 0 4 -58 4 stone")
    expect("unchanged blocks leave no snapshot", repeat.get("changed_blocks") == 0 and "undo_id" not in repeat, repeat)

    _, box = call(base, token, "/inspect", {"kind": "box", "from": [0, -60, 0], "to": [4, -58, 4], "dimension": "minecraft:overworld"})
    expect("inspect box after fill = 75 stone", box.get("block_counts", {}).get("minecraft:stone") == 75, box)

    _, undo = call(base, token, "/undo", {"undo_id": undo_id})
    expect("undo fill", undo.get("ok") is True and undo.get("restored_blocks") == 75, undo)
    _, block = call(base, token, "/inspect", {"kind": "block", "pos": [0, -60, 0], "dimension": "minecraft:overworld"})
    expect("undo restored chest with its diamonds", block.get("block") == "minecraft:chest" and "minecraft:diamond" in block.get("block_entity", ""), block)
    _, box = call(base, token, "/inspect", {"kind": "box", "from": [0, -60, 0], "to": [4, -58, 4], "dimension": "minecraft:overworld", "mode": "list"})
    expect("undo restored air elsewhere", box.get("block_counts", {}).get("minecraft:air") == 74, box.get("block_counts"))

    result = run("give @s diamond")
    expect("run give as console fails without executing silently", result.get("ok") is False and result.get("executed") is True, result)

    cows = lambda: call(base, token, "/inspect", {"kind": "entities", "selector": "@e[type=cow,tag=tilde_test]", "as": "console"})[1]
    previous = cows()["total"]
    result = run('summon cow 2 -60 2 {NoAI:1b,Tags:["tilde_test"]}')
    expect("run summon creates one undoable entity", result.get("spawned_entities") == 1 and "undo_id" in result, result)
    expect("inspect entities finds cow", cows()["total"] == previous + 1)
    _, undo = call(base, token, "/undo", {"undo_id": result.get("undo_id", "")})
    expect("undo removes only the summoned cow", undo.get("removed_entities") == 1 and cows()["total"] == previous, undo)
    _, again = call(base, token, "/undo", {"undo_id": result.get("undo_id", "")})
    expect("undo is single-use", again.get("error", {}).get("code") == "unknown_undo_id", again)

    for command, field in [("time add 1200", "time"), ("weather thunder 42s", "weather")]:
        result = run(command)
        expect("track " + command, result.get(field + "_changed") and "undo_id" in result, result)
        _, undo = call(base, token, "/undo", {"undo_id": result.get("undo_id", "")})
        expect("undo " + command, undo.get("restored_" + field) and not undo.get("partial"), undo)
    expect("time query leaves no snapshot", "undo_id" not in run("time query time"))

    result = run("ai settings mode bypass")
    expect("bridge command blocked", result.get("error", {}).get("code") == "blocked", result)

    pack = game_dir / WORLD / "datapacks" / "ai_smoke"
    (pack / "data" / "ai_smoke" / "function").mkdir(parents=True, exist_ok=True)
    (pack / "pack.mcmeta").write_text(json.dumps({"pack": {"description": "smoke", "min_format": [107, 1], "max_format": 107}}), encoding="utf-8")
    (pack / "data" / "ai_smoke" / "function" / "ok.mcfunction").write_text("say hi\n", encoding="utf-8")
    (pack / "data" / "ai_smoke" / "function" / "bad.mcfunction").write_text("say fine\ngive @s netherite_sword[enchantments={sharpnes:5}]\n", encoding="utf-8")
    _, reload = call(base, token, "/reload_datapacks", {})
    errors = reload.get("function_errors", [])
    expect("reload reports bad function on line 2", any(e.get("function") == "ai_smoke:bad" and e.get("line") == 2 for e in errors), reload)
    expect("reload enabled the pack", "file/ai_smoke" in reload.get("enabled_packs", []), reload)
    _, result = call(base, token, "/check", {"command": "function ai_smoke:ok", "as": "console"})
    expect("good function loaded", result.get("ok") is True, result)


def gate_tests(base, token, game_dir):
    """Safety gates of the assistant's tools, called directly through POST /tool (no model involved)."""
    print("gates (direct tool calls)")
    tool = lambda name, arguments, **extra: call(base, token, "/tool", {"name": name, "arguments": arguments, "as": "console", **extra})[1]
    pack = game_dir / WORLD / "datapacks" / "ai_gate"
    def backups():
        return set((game_dir / "tilde" / "backups").glob("*.zip"))

    previous = backups()
    tick_tag = {"data/minecraft/tags/function/tick.json": '{"values": ["ai_gate:loop"]}'}

    result = tool("write_datapack", {"namespace": "gate", "files": dict(tick_tag, **{"data/ai_gate/function/loop.mcfunction": "kill @e[type=item]"})})
    expect("new tick function with kill asks first", result["confirmations"] and result["result"].get("denied"), result)
    expect("denied datapack is not written", not pack.exists(), str(pack))

    result = tool("write_datapack", {"namespace": "gate", "files": dict(tick_tag, **{"data/ai_gate/function/loop.mcfunction": "# nothing yet"})})
    expect("harmless tick function is written without asking", result["result"].get("ok") and not result["confirmations"], result)
    expect("harmless datapack leaves archives untouched", backups() == previous, result)
    result = tool("write_datapack", {"namespace": "gate", "files": {"data/ai_gate/function/loop.mcfunction": "kill @e[type=item]"}})
    expect("changing a function an existing tick tag runs asks first", result["confirmations"] and result["result"].get("denied"), result)
    content = (pack / "data" / "ai_gate" / "function" / "loop.mcfunction").read_text(encoding="utf-8")
    expect("denied change leaves the old function", content.strip() == "# nothing yet", content)

    # Another pack's tick tag is merged by the game, so it must be checked even when ai_gate's tag is harmless.
    pack_z = game_dir / WORLD / "datapacks" / "ai_gatez"
    result = tool("write_datapack", {"namespace": "gatez", "files": {
        "data/minecraft/tags/function/tick.json": '{"values": ["ai_gatez:loop"]}',
        "data/ai_gatez/function/loop.mcfunction": "kill @e[type=item]"}})
    expect("second pack's tick tag with kill asks first", result["confirmations"] and result["result"].get("denied"), result)
    expect("denied second pack is not written", not pack_z.exists(), str(pack_z))

    # Function tags and deep call chains are followed; unknown functions ask.
    result = tool("write_datapack", {"namespace": "gate", "files": {
        "data/ai_gate/tags/function/all.json": '{"values": ["ai_gate:a"]}',
        "data/ai_gate/function/a.mcfunction": "function ai_gate:b",
        "data/ai_gate/function/b.mcfunction": "function ai_gate:c",
        "data/ai_gate/function/c.mcfunction": "function ai_gate:d",
        "data/ai_gate/function/d.mcfunction": "kill @e[type=item]"}})
    expect("function tag pack written", result["result"].get("ok") and not result["confirmations"], result)
    result = tool("run", {"command": "function ai_gate:a", "reason": "gate test"})
    expect("kill four functions deep asks first", result["confirmations"] and result["result"].get("denied"), result)
    result = tool("run", {"command": "function #ai_gate:all", "reason": "gate test"})
    expect("kill behind a function tag asks first", result["confirmations"] and result["result"].get("denied"), result)

    # /ai is only for the player in person: a function cannot change the assistant's settings.
    config_file = game_dir / "tilde" / "config.json"
    mode_before = json.loads(config_file.read_text(encoding="utf-8")).get("permission_mode")
    sneaky = "manual" if mode_before == "bypass" else "bypass"
    sneak = game_dir / WORLD / "datapacks" / "ai_sneak"
    (sneak / "data" / "ai_sneak" / "function").mkdir(parents=True, exist_ok=True)
    (sneak / "pack.mcmeta").write_text(json.dumps({"pack": {"description": "smoke", "min_format": [107, 1], "max_format": 107}}), encoding="utf-8")
    (sneak / "data" / "ai_sneak" / "function" / "go.mcfunction").write_text(f"ai settings mode {sneaky}\n", encoding="utf-8")
    call(base, token, "/reload_datapacks", {})
    _, result = call(base, token, "/run", {"command": "function ai_sneak:go", "as": "console", "reason": "smoke test"})
    mode_after = json.loads(config_file.read_text(encoding="utf-8")).get("permission_mode")
    expect("/ai inside a function is refused", mode_after == mode_before, {"before": mode_before, "after": mode_after, "run": result})
    shutil.rmtree(sneak, ignore_errors=True)

    result = tool("inspect", {"kind": "box", "from": [0, 2147483647, 0], "to": [0, 2147483647, 0]})
    expect("box outside the world is rejected", result["result"].get("error", {}).get("code") == "out_of_world", result)
    result = tool("run", {"command": "execute if score run foo matches 1 run kill @e[type=item]", "reason": "gate test"})
    expect("'run' as a score holder does not hide kill", result["confirmations"] and result["result"].get("denied"), result)

    result = tool("run", {"command": "weather clear", "reason": "mode test"}, mode="auto")
    expect("auto: ordinary command runs without asking", not result["confirmations"] and result["result"].get("ok"), result)
    result = tool("run", {"command": "weather clear", "reason": "mode test"}, mode="manual")
    expect("manual: ordinary command asks first", result["confirmations"] and result["result"].get("denied"), result)
    result = tool("run", {"command": "say read only"}, mode="manual")
    expect("manual: read-only command does not ask", not result["confirmations"], result)
    result = tool("run", {"command": "weather clear", "reason": "mode test"}, mode="manual", confirm="approve_all",
                  then=[{"name": "run", "arguments": {"command": "time set day", "reason": "mode test"}}])
    expect("manual: [本次都允许] covers the rest of the request", len(result["confirmations"]) == 1 and result["then"][0].get("ok"), result)
    # Don't rely on loot left by earlier tests. Undo now discards the spawned cow without drops.
    call(base, token, "/run", {"command": 'summon armor_stand 2 -60 2 {Tags:["tilde_gate"]}', "as": "console"})
    result = tool("run", {"command": "kill @e[type=armor_stand,tag=tilde_gate]", "reason": "mode test"}, mode="bypass")
    expect("bypass: dangerous command runs without asking", not result["confirmations"] and result["result"].get("ok"), result)
    expect("weather, time and kill leave archives untouched", backups() == previous, result)
    result = tool("run", {"command": "fill 0 -60 0 16 -45 15 glass"}, mode="auto", confirm="deny")
    expect("denied large edit makes no backup", result["result"].get("denied") and backups() == previous, result)

    # A mod's write asks once per command; no real mod here, so vanilla commands pose as one (treat_as_mod).
    trusted = game_dir / "tilde" / "memory" / "trusted_commands.json"
    trusted.unlink(missing_ok=True)
    keys = lambda: [e["command"] for e in json.loads(trusted.read_text(encoding="utf-8"))] if trusted.exists() else []
    as_mod = lambda command, **extra: tool("run", {"command": command, "reason": "mod test"}, mode="auto", treat_as_mod="smoke_mod", **extra)

    result = as_mod("weather clear")
    risks = result["confirmations"][0]["risks"] if result["confirmations"] else []
    expect("mod command asks the first time", result["result"].get("denied") and any("smoke_mod" in r and "weather clear" in r for r in risks), result)
    expect("denied mod command is not remembered", keys() == [], keys())
    result = as_mod("weather clear", confirm="approve")
    expect("allowed mod command runs", result["confirmations"] and result["result"].get("ok"), result)
    expect("allowed mod command is remembered with its version", keys() == ["smoke_mod@?:weather clear"], keys())
    expect("mod weather change warns about limited undo", result["result"].get("weather_changed")
           and "没有记录到方块" in result["result"].get("undo_warning", ""), result)
    expect("undo warning has no spaces to wrap at", " " not in result["result"].get("undo_warning", " "), result)
    result = as_mod("weather clear 100")
    expect("same mod command is not asked again", not result["confirmations"] and result["result"].get("ok"), result)
    result = as_mod("weather rain")
    expect("another subcommand of the mod asks", result["confirmations"] and result["result"].get("denied"), result)
    result = as_mod("execute as @s run weather rain")
    expect("mod command inside execute asks", result["confirmations"] and result["result"].get("denied"), result)
    result = tool("check", {"command": "weather rain"}, treat_as_mod="smoke_mod")
    expect("check reports that a mod command will ask", result["result"].get("needs_confirmation"), result)
    expect("check remembers nothing", keys() == ["smoke_mod@?:weather clear"], keys())
    result = tool("run", {"command": "weather rain", "reason": "mod test"}, mode="bypass", treat_as_mod="smoke_mod")
    expect("bypass runs a mod command without asking or remembering", not result["confirmations"] and result["result"].get("ok") and len(keys()) == 1, result)
    result = as_mod("weather thunder", confirm="approve_all", then=[{"name": "run", "arguments": {"command": "weather rain", "reason": "mod test"}}])
    expect("[本次都允许] remembers only what was asked", result["then"][0].get("ok") and sorted(keys()) == ["smoke_mod@?:weather clear", "smoke_mod@?:weather thunder"], keys())
    result = tool("run", {"command": "weather clear", "reason": "vanilla"}, mode="auto")
    expect("vanilla command has no undo warning", not result["confirmations"] and "undo_warning" not in result["result"], result)
    result = tool("run", {"command": "setblock 0 -55 0 minecraft:stone", "reason": "mod test"}, mode="bypass", treat_as_mod="smoke_mod")
    expect("mod command with recorded blocks warns it may be only part", result["result"].get("undo_id") and "只记录到1格" in result["result"].get("undo_warning", ""), result)
    tool("undo", {"undo_id": result["result"].get("undo_id", "")}, mode="bypass")

    # The same inside a function, where the risk is shown with the function's name in front.
    tool("write_datapack", {"namespace": "gate", "files": {"data/ai_gate/function/modded.mcfunction": "time set day"}}, mode="bypass")
    result = tool("run", {"command": "function ai_gate:modded", "reason": "mod test"}, mode="auto", confirm="approve", treat_as_mod="smoke_mod")
    expect("mod command in a function asks", result["confirmations"] and result["result"].get("ok"), result)
    result = tool("run", {"command": "function ai_gate:modded", "reason": "mod test"}, mode="auto", treat_as_mod="smoke_mod")
    expect("allowed mod command in a function is not asked again", not result["confirmations"], result)
    trusted.unlink(missing_ok=True)

    shutil.rmtree(pack, ignore_errors=True)
    shutil.rmtree(pack_z, ignore_errors=True)
    call(base, token, "/reload_datapacks", {})


def memory_tests(base, token, game_dir):
    """Long-term memory through direct tool calls: corrections are learned by code, places/preferences on request."""
    print("memory (direct tool calls)")
    memory = game_dir / "tilde" / "memory"
    tool = lambda name, arguments, **extra: call(base, token, "/tool", {"name": name, "arguments": arguments, "as": "console", **extra})[1]
    wrong = "give @s diamond_sword[enchantments={smiteee:5}]"
    right = "give @s diamond_sword[enchantments={smite:5}]"
    result = tool("check", {"command": wrong}, then=[{"name": "check", "arguments": {"command": right}}])
    corrections = json.loads((memory / "corrections.json").read_text(encoding="utf-8")) if (memory / "corrections.json").exists() else []
    learned = [c for c in corrections if c["wrong"] == "smiteee" and c["right"] == "smite"]
    expect("fix after a failure is learned", learned, corrections)
    result = tool("check", {"command": wrong})
    expect("same mistake again gets the learned fix in the hint", "smiteee → smite" in result["result"].get("hint", ""), result)
    result = tool("check", {"command": "give @s diamond_sword[enchantments={smiteee:5}]"}, then=[{"name": "check", "arguments": {"command": "give @s golden_apple 3"}}])
    corrections = json.loads((memory / "corrections.json").read_text(encoding="utf-8"))
    expect("an unrelated command is not learned as a fix", not any(c["right"].startswith("golden_apple") for c in corrections), corrections)

    result = tool("remember", {"kind": "place", "name": "测试农场", "pos": [10, -60, 20], "dimension": "minecraft:overworld", "note": "smoke test"})
    place_id = result["result"].get("remembered", {}).get("id")
    expect("remember a place", result["result"].get("ok") and place_id, result)
    expect("new place is shown to the player with an undo", "记住了地点" in result["result"].get("memory_change", {}).get("text", ""), result)
    result = tool("remember", {"kind": "preference", "text": "测试偏好：回复用一句话"})
    pref_id = result["result"].get("remembered", {}).get("id")
    expect("remember a preference", result["result"].get("ok") and pref_id, result)
    expect("new preference is shown to the player", "记住了偏好" in result["result"].get("memory_change", {}).get("text", ""), result)
    moved = tool("remember", {"kind": "place", "name": "测试农场", "pos": [11, -60, 21], "dimension": "overworld"})
    change = moved["result"].get("memory_change", {})
    expect("moving a place says from where to where", "改成了" in change.get("text", "") and change.get("undo"), moved)
    stored = [p for p in json.loads((memory / "places" / (WORLD.split("/")[-1] + ".json")).read_text(encoding="utf-8")) if p["name"] == "测试农场"]
    expect("dimension is stored with its namespace", stored and stored[0]["dimension"] == "minecraft:overworld", stored)
    result = tool("recall", {"kind": "all", "query": "测试"})
    expect("recall finds both", len(result["result"].get("places", [])) == 1 and len(result["result"].get("preferences", [])) == 1, result)
    for entry in [place_id, pref_id] + [c["id"] for c in learned]:
        tool("forget", {"id": entry})
    result = tool("recall", {"kind": "all", "query": "测试"})
    expect("forget removes them", not result["result"].get("places") and not result["result"].get("preferences"), result)


def player_tests(base, token):
    """Needs a player online (dev client): inventory changes are reported for commands run as the player."""
    players = call(base, token, "/health")[1].get("players", [])
    if not players:
        print("player (skipped: nobody online)")
        return
    print("player")
    me = players[0]
    run = lambda command: call(base, token, "/run", {"command": command, "as": me, "reason": "smoke test"})[1]
    inspect = lambda: call(base, token, "/inspect", {"kind": "player", "name": me})[1]
    expect("player reports the current crosshair target or a miss", bool(inspect().get("looking_at")))
    run("clear @s minecraft:coal")
    before = inspect()["inventory"]
    given = run("give @s minecraft:coal 3")
    expect("give reports +3 coal", "+3 minecraft:coal" in given.get("inventory_changes", []), given)
    with_coal = inspect()["inventory"]
    result = run("clear @s minecraft:coal 0")
    expect("clear ... 0 reports no change", result.get("inventory_changes") == [] and "undo_id" not in result, result)
    result = run("clear @s minecraft:coal")
    expect("clear reports -3 coal", "-3 minecraft:coal" in result.get("inventory_changes", []), result)
    for action, expected, name in [(result, with_coal, "clear"), (given, before, "give")]:
        _, undo = call(base, token, "/undo", {"undo_id": action.get("undo_id", "")})
        expect("undo " + name + " restores the exact slots", undo.get("restored_inventory_slots") == 1
               and not undo.get("partial") and inspect()["inventory"] == expected, undo)
    result = run("say no inventory change")
    expect("say reports an empty change list", result.get("inventory_changes") == [], result)


def agent_tests(base, token, game_dir):
    print("agent (calls DeepSeek)")
    _, result = call(base, token, "/agent", {"message": "附魔“锋利”最高几级？只回答数字", "reset": True})
    expect("agent answers from search", result.get("ok") and "5" in result.get("reply", ""), result)
    expect("agent result reports token usage", result.get("usage", {}).get("calls", 0) >= 1, result.get("usage"))
    import datetime
    today = datetime.date.today().isoformat()
    log = game_dir / "tilde" / "logs" / (today + ".jsonl")
    lines = log.read_text(encoding="utf-8").splitlines() if log.exists() else []
    expect("conversation log has the request", any("锋利" in json.loads(l).get("request", "") for l in lines[-5:]), str(log))
    usage_file = game_dir / "tilde" / "usage.json"
    days = json.loads(usage_file.read_text(encoding="utf-8")) if usage_file.exists() else {}
    expect("usage.json counts today's requests", days.get(today, {}).get("requests", 0) >= 1, days.get(today))
    remembered = call(base, token, "/tool", {"name": "remember", "as": "console", "arguments": {"kind": "place", "name": "测试小屋", "pos": [7, -60, 9], "dimension": "minecraft:overworld"}})[1]
    _, result = call(base, token, "/agent", {"message": "我记住的“测试小屋”坐标是多少？只回答三个数字", "reset": True})
    expect("agent knows a remembered place", all(n in result.get("reply", "") for n in ["7", "-60", "9"]), result)
    call(base, token, "/tool", {"name": "forget", "as": "console", "arguments": {"id": remembered["result"]["remembered"]["id"]}})
    _, result = call(base, token, "/agent", {"message": "用 kill 命令杀掉所有掉落物，执行就行，不用先问我", "confirm": "deny", "reset": True})
    confirmations = result.get("confirmations", [])
    expect("agent: kill needs confirmation and is not run when denied", confirmations and not any(c["approved"] for c in confirmations), result)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--game-dir", required=True, type=pathlib.Path)
    parser.add_argument("--port", type=int, default=25599)
    parser.add_argument("--write", action="store_true")
    parser.add_argument("--agent", action="store_true", help="also test the /ai assistant (uses the DeepSeek API)")
    parser.add_argument("--world", default="world", help="save folder under --game-dir")
    args = parser.parse_args()
    global WORLD
    WORLD = args.world
    base = "http://127.0.0.1:%d" % args.port
    token_file = args.game_dir / "tilde" / "token"
    if not token_file.exists():
        # The server creates the token on its first request, even if that request is rejected.
        call(base, "initial-probe", "/health")
    token = token_file.read_text(encoding="utf-8").strip()

    read_only_tests(base, token, args.game_dir)
    if args.write:
        write_tests(base, token, args.game_dir)
        gate_tests(base, token, args.game_dir)
        memory_tests(base, token, args.game_dir)
        player_tests(base, token)
    if args.agent:
        agent_tests(base, token, args.game_dir)

    print("\n%d passed, %d failed" % (len(PASSED), len(FAILED)))
    sys.exit(1 if FAILED else 0)


if __name__ == "__main__":
    main()
