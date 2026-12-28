#!/usr/bin/env python3
"""SM8850 (Hexagon v81) identical-prompt Ouro vs Nanbeige, adaptive width gate, and GSM8K/HumanEval+ suite."""
import json, os, re, subprocess, time

ADB = "/Users/xy/Library/Android/sdk/platform-tools/adb"
ENV = dict(os.environ, ANDROID_ADB_SERVER_ADDRESS="127.0.0.1", ANDROID_ADB_SERVER_PORT="5038")
MDIR = "/data/data/io.github.mrjones123.geto/files/models"
NB = f"{MDIR}/Nanbeige4.3-3B-Q4_K_M.gguf"
OURO = f"{MDIR}/Ouro-1.4B-Q8_0.gguf"
OUT = "docs/research/2026-12-28-sm8850-gated"
RAW = f"{OUT}/raw"
os.makedirs(RAW, exist_ok=True)


def adb(args, timeout=300):
    r = subprocess.run([ADB] + args, env=ENV, capture_output=True, text=True, timeout=timeout)
    return r.returncode, r.stdout + r.stderr


def temps():
    _, o = adb(["shell", "for z in /sys/class/thermal/thermal_zone*; do t=$(cat $z/type 2>/dev/null); case $t in *nsp*|*npu*) echo $t=$(cat $z/temp 2>/dev/null);; esac; done | head -n 4"], 15)
    vals = []
    for line in o.splitlines():
        if "=" in line:
            k, v = line.strip().split("=", 1)
            if v.isdigit():
                vals.append(f"{k}:{int(v)/1000.0:.1f}C")
    return vals


def run_probe(name, model, extra, cooldown=10):
    if cooldown:
        time.sleep(cooldown)
    adb(["logcat", "-c"], 15)
    cmd = (
        f"am instrument -w -e class io.github.mrjones123.geto.UiBenchTest#lookaheadProbe "
        f"-e model {model} -e label {name} -e threads 6 -e device HTP0 -e greedy 1 {extra} "
        f"io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner"
    )
    t0 = time.time()
    rc, inst = adb(["shell", cmd], 300)
    wall = time.time() - t0
    _, log = adb(["logcat", "-d", "-s", "GetoUiBench", "geto", "GetoPerf"], 30)
    t = temps()
    open(f"{RAW}/{name}.inst.txt", "w").write(inst)
    open(f"{RAW}/{name}.logcat", "w").write(log)
    ok = (rc == 0) and ("OK (" in inst)
    pl = next((l for l in log.splitlines() if "PROBE label=" in l), "")
    la = next((l for l in log.splitlines() if "LOOKAHEAD rows=" in l), "")
    m = re.search(r"ids=([0-9,]*)", pl)
    rec = {
        "name": name,
        "ok": ok,
        "wall_s": round(wall, 2),
        "temps": t,
        "ids": [int(x) for x in m.group(1).split(",") if x] if m else [],
        "la": la.split("geto")[-1].strip() if la else "",
    }
    for k in ("promptTokens", "tokens", "ms", "ttftMs", "decodeTps"):
        km = re.search(rf"{k}=([0-9.]+)", pl)
        if km:
            rec[k] = float(km.group(1)) if "." in km.group(1) else int(km.group(1))
    print(
        f"[{name:24s}] ok={ok} pt={rec.get('promptTokens','?')} n={len(rec['ids']):3d} "
        f"ms={rec.get('ms','?')} ttft={rec.get('ttftMs','?')} tps={rec.get('decodeTps','?')} temps={t}",
        flush=True,
    )
    if rec["la"]:
        print(f"    {rec['la']}", flush=True)
    return rec


def cmp(res, a, b):
    ia, ib = res[a]["ids"], res[b]["ids"]
    if ia == ib:
        print(f"  MATCH: {a} == {b} ({len(ia)} tok)", flush=True)
        return True
    i = next((i for i in range(min(len(ia), len(ib))) if ia[i] != ib[i]), min(len(ia), len(ib)))
    print(f"  DIFF : {a} vs {b} at idx={i}: {ia[i] if i < len(ia) else 'END'} vs {ib[i] if i < len(ib) else 'END'} (lens {len(ia)} vs {len(ib)})", flush=True)
    return False


# Identical prompt set for BOTH Nanbeige and Ouro:
PROMPTS = {
    "html": "Repeat~this~exact~HTML~card~line~six~times:~<div~class=\"card~menu-item\"><h3>CopperPan~Dish</h3><p>Fresh~seasonal~menu</p></div>",
    "latex": "Repeat~this~exact~LaTeX~equation~five~times:~$$\\frac{d}{dx}(x^n)~=~n~x^{n-1}$$",
    "gsm8k": "Natalia~sold~clips~to~48~of~her~friends~in~April,~and~then~she~sold~half~as~many~clips~in~May.~How~many~clips~did~Natalia~sell~altogether~in~April~and~May?~Solve~step~by~step.",
    "humaneval": "Write~a~Python~function~has_close_elements(numbers:~list[float],~threshold:~float)~->~bool~that~checks~if~any~two~numbers~in~the~list~are~closer~to~each~other~than~threshold.~Include~docstring~and~two~test~asserts.",
    "prose": "Write~one~short~sentence~about~a~neighborhood~bistro.",
}

res = {}
print("=== 1. IDENTICAL PROMPTS: NANBEIGE vs OURO (Serial vs W16 ungated vs W16 gated) ===", flush=True)
for mtag, mpath, gate_val in [("nb", NB, "2.5"), ("ouro", OURO, "2.2")]:
    for ptag, ptext in PROMPTS.items():
        fill = 50 if ptag == "prose" else 0
        max_tok = 96 if ptag in ("html", "latex") else 128
        for vtag, extra in [
            ("ser",   f"-e ctx 2048 -e maxTokens {max_tok} -e fill {fill} -e lookahead 0 -e prompt '{ptext}'"),
            ("w16",   f"-e ctx 2048 -e maxTokens {max_tok} -e fill {fill} -e lookahead 16 -e prompt '{ptext}'"),
            ("w16g",  f"-e ctx 2048 -e maxTokens {max_tok} -e fill {fill} -e lookahead 16 -e env GETO_LOOKAHEAD_MIN_EXP={gate_val} -e prompt '{ptext}'"),
        ]:
            k = f"{mtag}_{ptag}_{vtag}"
            res[k] = run_probe(k, mpath, extra, cooldown=8)

print("\n=== 2. FIVE MATCHED ALTERNATING PAIRS ON REAL GSM8K (OURO) ===", flush=True)
pairs = []
for rep in range(1, 6):
    s = run_probe(f"ouro_gsm_pair{rep}_ser", OURO, f"-e ctx 2048 -e maxTokens 128 -e fill 0 -e lookahead 0 -e prompt '{PROMPTS['gsm8k']}'", cooldown=12)
    g = run_probe(f"ouro_gsm_pair{rep}_w16g", OURO, f"-e ctx 2048 -e maxTokens 128 -e fill 0 -e lookahead 16 -e env GETO_LOOKAHEAD_MIN_EXP=2.2 -e prompt '{PROMPTS['gsm8k']}'", cooldown=12)
    pairs.append({"rep": rep, "ser_ms": s.get("ms"), "w16g_ms": g.get("ms"), "ser_tps": s.get("decodeTps"), "w16g_tps": g.get("decodeTps"), "exact": s["ids"] == g["ids"]})

print("\n--- PARITY SUMMARY ---", flush=True)
for mtag in ("nb", "ouro"):
    for ptag in PROMPTS:
        cmp(res, f"{mtag}_{ptag}_ser", f"{mtag}_{ptag}_w16")
        cmp(res, f"{mtag}_{ptag}_ser", f"{mtag}_{ptag}_w16g")

print("\n--- 5-PAIR GSM8K SUMMARY (OURO) ---", flush=True)
for p in pairs:
    sp = (p["ser_ms"] / p["w16g_ms"]) if p["ser_ms"] and p["w16g_ms"] else 0
    print(f"  pair {p['rep']}: ser={p['ser_ms']}ms ({p['ser_tps']:.2f} t/s) vs w16g={p['w16g_ms']}ms ({p['w16g_tps']:.2f} t/s)  speedup={sp:.2f}x  exact={p['exact']}", flush=True)

json.dump({"probes": res, "gsm8k_pairs": pairs}, open(f"{OUT}/results.json", "w"), indent=2)
