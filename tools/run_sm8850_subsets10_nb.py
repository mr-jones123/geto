#!/usr/bin/env python3
"""10-problem GSM8K + 10-problem HumanEval+ subset eval for Nanbeige4.3-3B Q4 on SM8850 HTP0."""
import json, os, re
from run_sm8850_subsets10 import GSM8K_10, HUMANEVAL_10, NB, adb, grade_gsm, grade_he

OUT = "docs/research/2026-12-28-sm8850-subsets10-nb"
RAW = f"{OUT}/raw"
os.makedirs(RAW, exist_ok=True)


def load_nb_decoder():
    toks = json.load(open("/tmp/nb-vocab.json"))
    def dec(ids):
        return "".join(toks[i] if 0 <= i < len(toks) else "" for i in ids).replace("Ġ", " ").replace("Ċ", "\n")
    return dec


def run_one(name, prompt, lookahead, env_extra="", max_tokens=256):
    adb(["logcat", "-c"], 15)
    p = prompt.replace(" ", "~").replace("'", "")
    env_arg = f"-e env {env_extra}" if env_extra else ""
    cmd = (
        f"am instrument -w -e class io.github.mrjones123.geto.UiBenchTest#lookaheadProbe "
        f"-e model {NB} -e label {name} -e threads 6 -e device HTP0 -e greedy 1 "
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


dec = load_nb_decoder()
summary = {"gsm8k": [], "humaneval": []}

print("=== NANBEIGE4.3-3B: 10-PROBLEM GSM8K SUBSET (Serial vs Suffix-Gated W16) ===", flush=True)
for tid, prompt, gold in GSM8K_10:
    s = run_one(f"nb_{tid}_ser", prompt, 0, max_tokens=256)
    g = run_one(f"nb_{tid}_w16s3", prompt, 16, "GETO_LOOKAHEAD_MIN_SUFFIX=3", max_tokens=256)
    st, gt = dec(s["ids"]), dec(g["ids"])
    sp, gp = grade_gsm(st, gold), grade_gsm(gt, gold)
    spd = s.get("ms", 0) / g.get("ms", 1) if g.get("ms") else 0
    exact = s["ids"] == g["ids"]
    print(f"  [{tid}] ser={s.get('ms','?')}ms pass={sp} | w16s3={g.get('ms','?')}ms pass={gp} | spd={spd:.2f}x exact={exact}", flush=True)
    summary["gsm8k"].append({"id": tid, "gold": gold, "ser_ms": s.get("ms"), "w16_ms": g.get("ms"), "ser_pass": sp, "w16_pass": gp, "exact": exact, "la": g["la"]})

print("\n=== NANBEIGE4.3-3B: 10-PROBLEM HUMANEVAL+ SUBSET (Serial vs Suffix-Gated W16) ===", flush=True)
for tid, prompt, tests in HUMANEVAL_10:
    s = run_one(f"nb_{tid}_ser", prompt, 0, max_tokens=256)
    g = run_one(f"nb_{tid}_w16s3", prompt, 16, "GETO_LOOKAHEAD_MIN_SUFFIX=3", max_tokens=256)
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
