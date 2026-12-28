#!/usr/bin/env python3
"""10-problem GSM8K + 10-problem HumanEval+ subset eval on SM8850 HTP0 (Serial vs Suffix-Gated W16)."""
import json, os, re, subprocess, sys, time

ADB = "/Users/xy/Library/Android/sdk/platform-tools/adb"
ENV = dict(os.environ, ANDROID_ADB_SERVER_ADDRESS="127.0.0.1", ANDROID_ADB_SERVER_PORT="5038")
MDIR = "/data/data/io.github.mrjones123.geto/files/models"
NB = f"{MDIR}/Nanbeige4.3-3B-Q4_K_M.gguf"
OURO = f"{MDIR}/Ouro-1.4B-Q8_0.gguf"
OUT = "docs/research/2026-12-28-sm8850-subsets10"
RAW = f"{OUT}/raw"
os.makedirs(RAW, exist_ok=True)

GSM8K_10 = [
    ("gsm01", "Natalia sold clips to 48 of her friends in April, and then she sold half as many clips in May. How many clips did Natalia sell altogether in April and May? Solve step by step and end with #### <number>.", 72),
    ("gsm02", "Weng earns $12 an hour for babysitting. Yesterday, she just did 50 minutes of babysitting. How much did she earn? Solve step by step and end with #### <number>.", 10),
    ("gsm03", "Betty is saving money for a new wallet which costs $100. Betty has only half of the money she needs. Her parents decided to give her $15 for that purpose, and her grandparents twice as much as her parents. How much more money does Betty need to buy the wallet? Solve step by step and end with #### <number>.", 5),
    ("gsm04", "Julie is reading a 120-page book. Yesterday, she was able to read 12 pages and today, she read twice as many pages as yesterday. If she wants to read half of the remaining pages tomorrow, how many pages should she read? Solve step by step and end with #### <number>.", 42),
    ("gsm05", "James writes a 3-page letter to 2 different friends twice a week. How many pages does he write a year (52 weeks)? Solve step by step and end with #### <number>.", 624),
    ("gsm06", "Mark has a garden with flowers. He planted plants of three different colors in it. Ten of them are yellow, and there are 80% more of those in purple. There are only 25% as many green flowers as there are yellow and purple flowers. How many flowers does Mark have in his garden? Solve step by step and end with #### <number>.", 35),
    ("gsm07", "Albert is wondering how much pizza he can eat in one day. He buys 2 large pizzas and 2 small pizzas. A large pizza has 16 slices and a small pizza has 8 slices. If he eats it all, how many pieces does he eat that day? Solve step by step and end with #### <number>.", 48),
    ("gsm08", "Ken created a care package to send to his brother, who was away at boarding school. Ken placed a box on a scale, and then he poured into the box enough jelly beans to bring the weight to 2 pounds. Then, he added enough brownies to cause the weight to triple. Next, he added another 2 pounds of jelly beans. And finally, he added enough gummy worms to double the weight once again. What was the final weight of the box of goodies, in pounds? Solve step by step and end with #### <number>.", 16),
    ("gsm09", "Alexis is applying for a new job and bought a new set of business clothes to wear to the interview. She went to a department store with a budget of $200 and spent $30 on a button-up shirt, $46 on suit pants, $38 on a suit coat, $11 on socks, and $18 on a belt. She also purchased a pair of shoes, but lost the receipt for them. She has $16 left from her budget. How much did Alexis pay for the shoes? Solve step by step and end with #### <number>.", 41),
    ("gsm10", "Tina makes $18.00 an hour. If she works more than 8 hours per shift, she is eligible for overtime, which is paid by your hourly wage + 1/2 your hourly wage. If she works 10 hours every day for 5 days, how much money does she make? Solve step by step and end with #### <number>.", 990),
]

HUMANEVAL_10 = [
    ("he01", "Write ONLY a Python function `def has_close_elements(numbers: list[float], threshold: float) -> bool:` returning True if any two numbers in numbers are closer to each other than threshold.", "assert has_close_elements([1.0, 2.0, 3.0], 0.5) == False\nassert has_close_elements([1.0, 2.8, 3.0, 4.0, 5.0, 2.0], 0.3) == True"),
    ("he02", "Write ONLY a Python function `def below_zero(operations: list[int]) -> bool:` returning True if the running balance starting at 0 ever falls below zero.", "assert below_zero([1, 2, 3]) == False\nassert below_zero([1, 2, -4, 5]) == True"),
    ("he03", "Write ONLY a Python function `def mean_absolute_deviation(numbers: list[float]) -> float:` returning the mean absolute deviation around the mean of numbers.", "assert abs(mean_absolute_deviation([1.0, 2.0, 3.0, 4.0]) - 1.0) < 1e-6"),
    ("he04", "Write ONLY a Python function `def intersperse(numbers: list[int], delimeter: int) -> list[int]:` inserting delimeter between every two consecutive elements of numbers.", "assert intersperse([], 4) == []\nassert intersperse([1, 2, 3], 4) == [1, 4, 2, 4, 3]"),
    ("he05", "Write ONLY a Python function `def sum_product(numbers: list[int]) -> tuple[int, int]:` returning (sum, product) of numbers, with (0, 1) for an empty list.", "assert sum_product([]) == (0, 1)\nassert sum_product([1, 2, 3, 4]) == (10, 24)"),
    ("he06", "Write ONLY a Python function `def rolling_max(numbers: list[int]) -> list[int]:` returning the rolling maximum at each position.", "assert rolling_max([1, 2, 3, 2, 3, 4, 2]) == [1, 2, 3, 3, 3, 4, 4]"),
    ("he07", "Write ONLY a Python function `def string_xor(a: str, b: str) -> str:` performing binary XOR on two equal-length strings of 0s and 1s.", "assert string_xor('010', '110') == '100'"),
    ("he08", "Write ONLY a Python function `def greatest_common_divisor(a: int, b: int) -> int:` returning the GCD of two integers.", "assert greatest_common_divisor(3, 5) == 1\nassert greatest_common_divisor(25, 15) == 5"),
    ("he09", "Write ONLY a Python function `def all_prefixes(string: str) -> list[str]:` returning all non-empty prefixes of string from shortest to longest.", "assert all_prefixes('abc') == ['a', 'ab', 'abc']"),
    ("he10", "Write ONLY a Python function `def count_distinct_characters(string: str) -> int:` returning the count of distinct characters ignoring case.", "assert count_distinct_characters('xyzXYZ') == 3\nassert count_distinct_characters('Jerry') == 4"),
]


def adb(args, timeout=180):
    r = subprocess.run([ADB] + args, env=ENV, capture_output=True, text=True, timeout=timeout)
    return r.returncode, r.stdout + r.stderr


def run_one(name, model, prompt, lookahead, env_extra="", max_tokens=256):
    adb(["logcat", "-c"], 15)
    p = prompt.replace(" ", "~").replace("'", "")
    env_arg = f"-e env {env_extra}" if env_extra else ""
    cmd = (
        f"am instrument -w -e class io.github.mrjones123.geto.UiBenchTest#lookaheadProbe "
        f"-e model {model} -e label {name} -e threads 6 -e device HTP0 -e greedy 1 "
        f"-e ctx 2048 -e maxTokens {max_tokens} -e fill 0 -e lookahead {lookahead} {env_arg} "
        f"-e prompt '{p}' io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner"
    )
    rc, inst = adb(["shell", cmd], 180)
    _, log = adb(["logcat", "-d", "-s", "GetoUiBench", "geto", "GetoPerf"], 30)
    open(f"{RAW}/{name}.logcat", "w").write(log)
    pl = next((l for l in log.splitlines() if "PROBE label=" in l), "")
    la = next((l for l in log.splitlines() if "LOOKAHEAD rows=" in l), "")
    m = re.search(r"ids=([0-9,]*)", pl)
    ids = [int(x) for x in m.group(1).split(",") if x] if m else []
    rec = {"name": name, "ok": rc == 0 and "OK (" in inst, "ids": ids, "la": la.split("geto")[-1].strip() if la else ""}
    for k in ("ms", "ttftMs", "decodeTps", "tokens"):
        km = re.search(rf"{k}=([0-9.]+)", pl)
        if km:
            rec[k] = float(km.group(1)) if "." in km.group(1) else int(km.group(1))
    return rec


def load_ouro_decoder():
    tok = json.load(open("/tmp/ouro-1.4b/tokenizer.json"))
    inv = {v: k for k, v in tok["model"]["vocab"].items()}
    for add in tok.get("added_tokens", []):
        inv[add["id"]] = add["content"]
    def dec(ids):
        return "".join(inv.get(i, "") for i in ids).replace("Ġ", " ").replace("Ċ", "\n")
    return dec


def grade_gsm(text, gold):
    m = re.search(r"####\s*\$?(-?[0-9][0-9,\.]*)", text)
    if not m:
        nums = re.findall(r"-?[0-9]+(?:\.[0-9]+)?", text)
        val = nums[-1] if nums else None
    else:
        val = m.group(1).replace(",", "")
    try:
        return val is not None and abs(float(val) - float(gold)) < 1e-3
    except ValueError:
        return False


def grade_he(text, tests):
    code = text
    m = re.search(r"```(?:python)?\s*\n([\s\S]*?)```", text)
    if m:
        code = m.group(1)
    script = code + "\n" + tests + "\n"
    try:
        r = subprocess.run([sys.executable, "-c", script], capture_output=True, text=True, timeout=5)
        return r.returncode == 0
    except Exception:
        return False


def main():
    dec = load_ouro_decoder()
    summary = {"gsm8k": [], "humaneval": []}

    print("=== OURO-1.4B: 10-PROBLEM GSM8K SUBSET (Serial vs Suffix-Gated W16) ===", flush=True)
    for tid, prompt, gold in GSM8K_10:
        s = run_one(f"ouro_{tid}_ser", OURO, prompt, 0, max_tokens=256)
        g = run_one(f"ouro_{tid}_w16s3", OURO, prompt, 16, "GETO_LOOKAHEAD_MIN_SUFFIX=3", max_tokens=256)
        st, gt = dec(s["ids"]), dec(g["ids"])
        sp, gp = grade_gsm(st, gold), grade_gsm(gt, gold)
        spd = s.get("ms", 0) / g.get("ms", 1) if g.get("ms") else 0
        exact = s["ids"] == g["ids"]
        print(f"  [{tid}] ser={s.get('ms','?')}ms pass={sp} | w16s3={g.get('ms','?')}ms pass={gp} | spd={spd:.2f}x exact={exact}", flush=True)
        summary["gsm8k"].append({"id": tid, "gold": gold, "ser_ms": s.get("ms"), "w16_ms": g.get("ms"), "ser_pass": sp, "w16_pass": gp, "exact": exact, "la": g["la"]})

    print("\n=== OURO-1.4B: 10-PROBLEM HUMANEVAL+ SUBSET (Serial vs Suffix-Gated W16) ===", flush=True)
    for tid, prompt, tests in HUMANEVAL_10:
        s = run_one(f"ouro_{tid}_ser", OURO, prompt, 0, max_tokens=256)
        g = run_one(f"ouro_{tid}_w16s3", OURO, prompt, 16, "GETO_LOOKAHEAD_MIN_SUFFIX=3", max_tokens=256)
        st, gt = dec(s["ids"]), dec(g["ids"])
        sp, gp = grade_he(st, tests), grade_he(gt, tests)
        spd = s.get("ms", 0) / g.get("ms", 1) if g.get("ms") else 0
        exact = s["ids"] == g["ids"]
        print(f"  [{tid}] ser={s.get('ms','?')}ms pass={sp} | w16s3={g.get('ms','?')}ms pass={gp} | spd={spd:.2f}x exact={exact}", flush=True)
        summary["humaneval"].append({"id": tid, "ser_ms": s.get("ms"), "w16_ms": g.get("ms"), "ser_pass": sp, "w16_pass": gp, "exact": exact, "la": g["la"]})

    for k in ("gsm8k", "humaneval"):
        rows = summary[k]
        sp = sum(r["ser_pass"] for r in rows)
        gp = sum(r["w16_pass"] for r in rows)
        ex = sum(r["exact"] for r in rows)
        st = sum(r["ser_ms"] or 0 for r in rows)
        gt = sum(r["w16_ms"] or 0 for r in rows)
        print(f"\nTOTAL {k:10s}: ser={sp}/10 ({st/1000:.1f}s) | w16s3={gp}/10 ({gt/1000:.1f}s) | wall={st/max(1,gt):.2f}x | exact={ex}/10", flush=True)

    json.dump(summary, open(f"{OUT}/summary.json", "w"), indent=2)


if __name__ == "__main__":
    main()
