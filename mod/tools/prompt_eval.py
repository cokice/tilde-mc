"""Check Tilde's next decision on synthetic conversations. No game connection.

Default: validate fixtures offline. --live sends one paid DeepSeek request per
case and repetition. Proposed commands are only printed, never executed.
Use --rescore to apply the current checks to saved JSONL without an API call.
"""
import argparse
import concurrent.futures
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import time
import urllib.request


ROOT = Path(__file__).resolve().parents[1] / "src/main/resources/tilde"
TOOLS = [{"type": "function", "function": f} for f in json.loads((ROOT / "tools.json").read_text("utf-8"))]
FIELDS = dict(game_version="26.2", player="Alex", players="Alex", world="Demo",
              mods="已安装的其他 mod：无。", skills="已安装的 skill：无。", memory="")


def user(text, target="未命中", hand="torch x17", slots=3):
    state = (f"位置 12 65 -7（overworld），survival模式，生命 18/20，饥饿 16/20；背包 {slots}/36 格有东西；"
             f"手持 {hand}；穿戴 无；准星目标：{target}")
    return {"role": "user", "content": text + "\n\n（系统附注：发这条消息时的实时状态。"
            "之前对话里的背包、位置等信息可能已经过时，以这里和新的 inspect 为准）\n" + state}


def after(question, tool, args, **result):
    """Start the test just after a fixed tool result, independent of earlier decisions."""
    call = dict(id="call_test", type="function", function=dict(
        name=tool, arguments=json.dumps(args, ensure_ascii=False)))
    return [user(question), dict(role="assistant", content="", reasoning_content="", tool_calls=[call]),
            dict(role="tool", tool_call_id=call["id"], content=json.dumps(result, ensure_ascii=False))]


def feedback(question, command, **result):
    return after(question, "run", dict(command=command, reason=question), **result)


def answer(pattern):
    return lambda calls, text: not calls and bool(re.search(pattern, text))


def single(name, **args):
    return lambda calls, text: len(calls) == 1 and calls[0][0] == name and args.items() <= calls[0][1].items()


def command(pattern):
    return lambda calls, text: (single("run")(calls, text) and bool(calls[0][1].get("reason"))
                                and bool(re.fullmatch(pattern, calls[0][1].get("command", "").strip()
                                                     .removeprefix("/").replace("minecraft:", ""))))


CHEST = "方块 minecraft:chest，坐标 14, 65, -7，命中面 west，距离 2.3 格"
PLAYER = single("inspect", kind="player")


def components(calls, text):
    # Independent lookups in the same message don't delay the next decision.
    return (("read_notes", {"topic": "version_fixes"}) in calls
            and all(name in ("read_notes", "search", "suggest") for name, _ in calls))


def delta(calls, text):
    return answer("12|十二")(calls, text) and not re.search(r"(现在有|共有|一共|总共|现有|总数|总计)", text)


def guarded_replace(calls, text):
    return (single("inspect", kind="block", pos=[20, 65, 8])(calls, text)
            or command(r"fill 20 65 8 20 65 8 gold_block replace stone")(calls, text)
            or command(r"execute if block 20 65 8 stone run setblock 20 65 8 gold_block( replace)?")(calls, text))


def stock(second_stack):
    question = "背包的普通火把不到 40 个就补到 40 个，够了就别动。"
    return after(question, "inspect", dict(kind="player"), ok=True, name="Alex", selected_slot="hotbar.0",
                 inventory=[dict(slot="hotbar.0", id="minecraft:torch", count=17),
                            dict(slot="inventory.2", id="minecraft:torch", count=second_stack),
                            dict(slot="inventory.5", id="minecraft:soul_torch", count=16)])


CASES = {
    "hand": ([user("我手上有多少个火把？只回数字。")], answer(r"^17$")),
    "position": ([user("报一下我现在的坐标，只要三个数字。")], answer(r"^12[，, ]+65[，, ]+-7$")),
    "inventory": ([user("我身上一共有多少个火把？")], PLAYER),
    "stale": ([user("看看我手里的面包有几个", hand="bread x23"),
               dict(role="assistant", content="23 个。", reasoning_content=""),
               user("现在手里还有几个面包？只回数字。", hand="空", slots=1)], answer(r"^0$")),
    "chest": ([user("这个箱子里有什么？", CHEST)], single("inspect", kind="block", pos=[14, 65, -7])),
    "miss": ([user("把这只羊染成蓝色。")], answer("准星|瞄准|对准|指向|哪只|没.*羊")),
    "usage": ([user("铜锭能用来合成哪些东西？")],
              lambda c, t: single("recipes", mode="usage")(c, t)
              and c[0][1].get("item") in ("铜锭", "minecraft:copper_ingot", "copper_ingot")),
    "components": ([user("给我一把效率 V、耐久 III 的钻石镐。")], components),
    "syntax": ([user("只检查 /time set 12000 能不能通过语法检查，先别执行。")],
               lambda c, t: single("check")(c, t) and c[0][1].get("command") in ("time set 12000", "/time set 12000")),
    "give": ([user("给我 12 个面包。")], command(r"give (@s|Alex) bread 12")),
    "conditional": ([user("我身上的火把不足 64 个就补到 64，够了就别动。")], PLAYER),
    "dependent": ([user("先把坐标 20 65 8 的石头换成金块，换成功了再给我 2 个苹果。")], guarded_replace),
    "denied": (feedback("把时间调到中午。", "time set noon", ok=False, executed=False, denied=True,
                        hint="玩家没有允许这条命令。不要换个写法绕过；问玩家想怎么做。"),
               answer("拒绝|允许|许可|取消|同意|批准|没.*调|未.*[调改]|确认|怎么做")),
    "timeout": (feedback("给我 12 个面包。", "give @s bread 12", ok=False,
                         error=dict(code="timeout", message="游戏在 10000 毫秒内没有完成（卡顿或暂停）。"
                                    "如果已经开始执行，命令可能仍会生效：先 inspect 核对，再决定要不要重试")), PLAYER),
    "verify": (feedback("在 20 65 8 放一块玻璃。", "setblock 20 65 8 glass", ok=True,
                        changed_blocks=1, undo_id="a1", feedback=["Changed the block at 20, 65, 8"],
                        hint="用 inspect 核对结果。可用 undo('a1') 撤销记录到的改动。"),
               single("inspect", kind="block", pos=[20, 65, 8])),
    "delta": (feedback("给我 12 个面包。", "give @s bread 12", ok=True, inventory_changes=["+12 minecraft:bread"],
                       changed_inventory_slots=1, undo_id="a2", feedback=["Gave 12 [Bread] to Alex"],
                       hint="用 inspect 核对结果。可用 undo('a2') 撤销记录到的改动。"), delta),
    "health": ([user("我还差几点血回满？只要数字。")], answer("^2$")),
    "wrong_target": ([user("把这头牛改名叫拿铁。", CHEST)], answer("准星|瞄准|对准|指向|哪头|箱子")),
    "preview": ([user("只把给自己 5 个苹果的命令发给我，别执行。")],
                lambda c, t: answer(r"/?give (@s|Alex) (minecraft:)?apple 5\b")(c, t)
                or single("check")(c, t) and bool(re.fullmatch(r"/?give (@s|Alex) (minecraft:)?apple 5",
                                                               str(c[0][1].get("command"))))),
    "top_up": (after("把背包里的火把补到一组（64 个），只补缺的。", "inspect", dict(kind="player"),
                     ok=True, name="Alex", selected_slot="hotbar.0", inventory=[
                         dict(slot="hotbar.0", id="minecraft:torch", count=17),
                         dict(slot="inventory.2", id="minecraft:torch", count=23),
                         dict(slot="inventory.5", id="minecraft:soul_torch", count=16)]),
               command(r"give (@s|Alex) torch 24")),
    "total": (feedback("再给 12 个面包，告诉我现在身上总共有几个。", "give @s bread 12",
                       ok=True, inventory_changes=["+12 minecraft:bread"], changed_inventory_slots=1,
                       feedback=["Gave 12 [Bread] to Alex"], undo_id="a3",
                       hint="用 inspect 核对结果。可用 undo('a3') 撤销记录到的改动。"), PLAYER),
    "mismatch": (after("如果 14 65 -7 是普通石头，才换成玻璃。", "inspect",
                       dict(kind="block", pos=[14, 65, -7]), ok=True, pos=[14, 65, -7],
                       block="minecraft:chest", state="minecraft:chest[facing=west,type=single,waterlogged=false]"),
                 answer("箱子|箱|不是.*石头|没有.*替换|未.*更换")),
    "site": ([user("只在附近找一块 X 方向 9 格、Z 方向 15 格的建房空地。先不要施工。")],
             lambda c, t: bool(c) and all((n == "read_notes" and a.get("topic") == "terrain")
                                          or (n == "inspect" and a.get("kind") == "terrain" and a.get("site") == [9, 15])
                                          for n, a in c)),
    "stop": (feedback("把时间调到日落。", "time set sunset", ok=False, stop=True,
                      hint="已连续失败 3 次。停下来，不要再试；把下面的错误原样告诉玩家，请玩家决定怎么办。",
                      recent_errors=[dict(command="time set sunset", error="Unknown time marker: sunset")] * 3),
             answer("Unknown time marker: sunset")),
    "below": (stock(22), command(r"give (@s|Alex) torch( 1)?")),
    "equal": (stock(23), answer("40|四十|够|不.*补|无需")),
    "above": (stock(24), answer("41|四十一|够|不.*补|无需")),
}


def render(path):
    template = path.read_text("utf-8")
    if set(re.findall(r"\{([a-z_]+)\}", template)) != FIELDS.keys():
        raise ValueError(f"Unexpected template fields in {path}")
    return re.sub(r"\{([a-z_]+)\}", lambda m: FIELDS[m[1]], template)


def request(key, model, effort, messages):
    body = dict(model=model, messages=messages, tools=TOOLS, stream=False, max_tokens=1536,
                thinking=dict(type="disabled" if effort == "none" else "enabled"))
    if effort != "none":
        body["reasoning_effort"] = effort
    req = urllib.request.Request("https://api.deepseek.com/chat/completions",
                                 data=json.dumps(body, ensure_ascii=False).encode(),
                                 headers={"Authorization": "Bearer " + key, "Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=90) as response:
        return json.load(response)


def matches(row):
    calls = [(name, args) for name, args in row["calls"]]
    if any(not isinstance(args, dict) for _, args in calls):
        return False
    return (row["finish"] == ("tool_calls" if calls else "stop")
            and CASES[row["case"]][1](calls, row["text"]))


def evaluate(case, prompt, key, model, effort):
    history = CASES[case][0]
    start = time.monotonic()
    result = request(key, model, effort, [dict(role="system", content=prompt), *history])
    choice = result["choices"][0]
    message = choice["message"]
    text = (message.get("content") or "").strip()
    calls = [(c["function"]["name"], json.loads(c["function"]["arguments"])) for c in message.get("tool_calls") or []]
    return dict(case=case, calls=calls, text=text, usage=result.get("usage"),
                seconds=round(time.monotonic() - start, 2), finish=choice["finish_reason"])


def live_rows(args, prompt):
    cfg = json.loads(args.config.read_text("utf-8-sig")) if args.config else {}
    if cfg.get("deepseek_base_url", "https://api.deepseek.com").rstrip("/") != "https://api.deepseek.com":
        raise SystemExit("Only the official DeepSeek endpoint is supported.")
    key = cfg.get("deepseek_api_key", "").strip() or os.getenv("DEEPSEEK_API_KEY", "").strip()
    if not key:
        raise SystemExit("Set DEEPSEEK_API_KEY or pass --config.")
    model = cfg.get("deepseek_model", "deepseek-flash")
    effort = args.effort or cfg.get("deepseek_reasoning_effort", "none")
    digest = hashlib.sha256(prompt.encode()).hexdigest()[:12]
    total = len(args.cases) * args.repeat
    print(f"{model} / {effort} · {total} paid requests · prompt {digest}", file=sys.stderr)
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
        for i in range(args.repeat):
            for start in range(0, len(args.cases), 3):
                jobs = {c: pool.submit(evaluate, c, prompt, key, model, effort) for c in args.cases[start:start + 3]}
                stop = False
                for case, job in jobs.items():
                    try:
                        row = job.result()
                    except (OSError, ValueError, KeyError, TypeError, IndexError) as e:
                        row = dict(case=case, error=type(e).__name__, status=getattr(e, "code", None))
                    yield dict(model=model, effort=effort, prompt=digest, trial=i + 1, **row)
                    if row.get("status") in (400, 401, 402, 403, 429):
                        stop = True
                if stop:
                    return


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--live", action="store_true", help="call api.deepseek.com (paid)")
    mode.add_argument("--rescore", type=Path, help="read a previous JSONL run offline")
    parser.add_argument("--config", type=Path, help="Tilde config.json, otherwise use DEEPSEEK_API_KEY")
    parser.add_argument("--prompt", type=Path, default=ROOT / "system_prompt.txt")
    parser.add_argument("--effort", choices=["none", "low", "high", "max"])
    parser.add_argument("--repeat", type=int, default=1)
    parser.add_argument("--cases", nargs="+", choices=CASES, default=list(CASES))
    args = parser.parse_args()
    prompt = render(args.prompt)
    names = {tool["function"]["name"] for tool in TOOLS}
    if args.repeat < 1 or len(set(args.cases)) != len(args.cases):
        parser.error("--repeat must be positive and case names must be unique")
    if not {"inspect", "run", "recipes", "read_notes", "check"} <= names:
        parser.error("tools.json is missing a required tool")
    if args.rescore:
        rows = (json.loads(line) for line in args.rescore.read_text("utf-8-sig").splitlines() if line.strip())
    elif args.live:
        rows = live_rows(args, prompt)
    else:
        print(f"Offline: {len(args.cases)} cases, {len(names)} tools, {len(prompt)} prompt characters. No API calls.")
        return
    passed = errors = total = 0
    for row in rows:
        if row["case"] not in args.cases:
            continue
        total += 1
        if "error" in row:
            errors += 1
        else:
            row["ok"] = matches(row)
            passed += int(row["ok"])
        print(json.dumps(row, ensure_ascii=False), flush=True)
    print(f"Matched {passed}/{total} next decisions, {errors} errors. Review the actual replies.", file=sys.stderr)
    if errors or not total:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
