#!/usr/bin/env python3
import json, os, re, subprocess, time

ADB = "/Users/xy/Library/Android/sdk/platform-tools/adb"
ENV = dict(os.environ, ANDROID_ADB_SERVER_ADDRESS="127.0.0.1", ANDROID_ADB_SERVER_PORT="5038")
MDIR = "/data/data/io.github.mrjones123.geto/files/models"
NB = f"{MDIR}/Nanbeige4.3-3B-Q4_K_M.gguf"
OUT = "docs/research/2026-12-28-sm8650-triage"
RAW = f"{OUT}/raw"
os.makedirs(RAW, exist_ok=True)

def adb(args, timeout=300):
    r = subprocess.run([ADB] + args, env=ENV, capture_output=True, text=True, timeout=timeout)
    return r.returncode, r.stdout + r.stderr

def temps():
    _, o = adb(["shell", "cat /sys/class/thermal/thermal_zone30/temp /sys/class/thermal/thermal_zone32/temp /sys/class/thermal/thermal_zone10/temp 2>/dev/null"], 15)
    return [round(int(x.strip())/1000.0, 1) for x in o.splitlines() if x.strip().isdigit()]

def run_probe(name, method, extra, cooldown=5):
    if cooldown: time.sleep(cooldown)
    adb(["logcat", "-c"], 15)
    cmd = f"am instrument -w -e class io.github.mrjones123.geto.UiBenchTest#{method} -e model {NB} -e label {name} -e threads 6 {extra} io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner"
    t0 = time.time()
    rc, inst = adb(["shell", cmd], 300)
    wall = time.time() - t0
    _, log = adb(["logcat", "-d", "-s", "GetoUiBench", "geto", "GetoPerf"], 30)
    t = temps()
    open(f"{RAW}/{name}.inst.txt", "w").write(inst)
    open(f"{RAW}/{name}.logcat", "w").write(log)
    ok = (rc == 0) and ("OK (" in inst)
    rec = {"name": name, "ok": ok, "wall_s": round(wall, 2), "temps_c": t}
    if method == "lookaheadProbe":
        pl = next((l for l in log.splitlines() if "PROBE label=" in l), "")
        la = next((l for l in log.splitlines() if "LOOKAHEAD rows=" in l), "")
        m = re.search(r"ids=([0-9,]*)", pl)
        rec["ids"] = [int(x) for x in m.group(1).split(",") if x] if m else []
        for k in ("promptTokens", "tokens", "ms", "ttftMs", "decodeTps"):
            km = re.search(rf"{k}=([0-9.]+)", pl)
            if km: rec[k] = float(km.group(1)) if "." in km.group(1) else int(km.group(1))
        rec["la"] = la.split("geto")[-1].strip() if la else ""
        print(f"[{name:22s}] ok={ok} pt={rec.get('promptTokens','?')} n={len(rec['ids']):3d} ms={rec.get('ms','?')} ttft={rec.get('ttftMs','?')} tps={rec.get('decodeTps','?')} temps={t}", flush=True)
        if rec["la"]: print(f"    {rec['la']}", flush=True)
    elif method == "rowScalingProbe":
        m = re.search(r"ROWSCALE_DONE .* json=(\{.*\})", log)
        rec["data"] = json.loads(m.group(1)) if m else None
        print(f"[{name:22s}] ok={ok} wall={wall:.1f}s temps={t}", flush=True)
        if rec["data"]:
            print(f"    pt={rec['data']['promptTokens']} prefillMs={rec['data']['prefillMs']:.1f} anchor={rec['data']['anchor']}", flush=True)
            by_w = {}
            for row in rec["data"]["rows"]: by_w.setdefault(row["width"], []).append(row)
            for w, items in sorted(by_w.items()):
                med = sorted(x["msBatch"] for x in items)[len(items)//2]
                rb = sorted(x["msRollback"] for x in items)[len(items)//2]
                t1s = sorted({x["top1"] for x in items})
                print(f"    M={w:2d}: medBatch={med:7.2f}ms  ms/row={med/w:6.2f}  rb={rb:5.2f}ms  top1={t1s}  margin={items[0]['margin']:.4f}", flush=True)
    return rec

def cmp(res, a, b):
    ia, ib = res[a]["ids"], res[b]["ids"]
    if ia == ib:
        print(f"  MATCH: {a} == {b} ({len(ia)} tok)", flush=True)
    else:
        i = next((i for i in range(min(len(ia), len(ib))) if ia[i] != ib[i]), min(len(ia), len(ib)))
        print(f"  DIFF : {a} vs {b} at idx={i}: {ia[i] if i<len(ia) else 'END'} vs {ib[i] if i<len(ib) else 'END'} (lens {len(ia)} vs {len(ib)})", flush=True)

print("=== STAGE 2: HTP0 ROW SCALING AT CTX=2048 ===", flush=True)
s2 = {}
for name, extra in [
    ("sc2k_def_500",    "-e device HTP0 -e ctx 2048 -e fill 50  -e widths 1,2,4,5,8,16,32 -e repeats 3"),
    ("sc2k_fa1_500",    "-e device HTP0 -e ctx 2048 -e fill 50  -e widths 1,2,4,5,8,16,32 -e repeats 3 -e env GGML_HEXAGON_FA_SELECT=1"),
    ("sc2k_mm1_500",    "-e device HTP0 -e ctx 2048 -e fill 50  -e widths 1,2,4,5,8,16,32 -e repeats 3 -e env GGML_HEXAGON_MM_SELECT=1"),
    ("sc2k_fa1mm1_500", "-e device HTP0 -e ctx 2048 -e fill 50  -e widths 1,2,4,5,8,16,32 -e repeats 3 -e env GGML_HEXAGON_FA_SELECT=1,GGML_HEXAGON_MM_SELECT=1"),
    ("sc2k_def_1400",   "-e device HTP0 -e ctx 2048 -e fill 140 -e widths 1,2,4,5,8,16,32 -e repeats 3"),
]:
    s2[name] = run_probe(name, "rowScalingProbe", extra, cooldown=10)
json.dump(s2, open(f"{OUT}/stage2_2k.json", "w"), indent=2)

print("\n=== STAGE 1+3: HTP0 PARITY & SPEEDUP AT CTX=2048 ===", flush=True)
s13 = {}
# Repeating HTML/CSS-like prompt (high replay opportunity) + medium 515-tok prompt
rep_prompt = "Repeat~this~exact~HTML~card~line~six~times:~<div~class=\"card~menu-item\"><h3>CopperPan~Dish</h3><p>Fresh~seasonal~menu</p></div>"
for name, extra in [
    ("htp2k_rep_ser",  f"-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 0 -e greedy 1 -e lookahead 0 -e prompt '{rep_prompt}'"),
    ("htp2k_rep_w2",   f"-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 0 -e greedy 1 -e lookahead 2 -e prompt '{rep_prompt}'"),
    ("htp2k_rep_w4",   f"-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 0 -e greedy 1 -e lookahead 4 -e prompt '{rep_prompt}'"),
    ("htp2k_rep_w8",   f"-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 0 -e greedy 1 -e lookahead 8 -e prompt '{rep_prompt}'"),
    ("htp2k_rep_w16",  f"-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 0 -e greedy 1 -e lookahead 16 -e prompt '{rep_prompt}'"),
    ("htp2k_500_ser",  "-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 50 -e greedy 1 -e lookahead 0"),
    ("htp2k_500_w2",   "-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 50 -e greedy 1 -e lookahead 2"),
    ("htp2k_500_w4",   "-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 50 -e greedy 1 -e lookahead 4"),
    ("htp2k_500_w8",   "-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 50 -e greedy 1 -e lookahead 8"),
    ("htp2k_500_fa1_s","-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 50 -e greedy 1 -e lookahead 0 -e env GGML_HEXAGON_FA_SELECT=1"),
    ("htp2k_500_fa1_8","-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 50 -e greedy 1 -e lookahead 8 -e env GGML_HEXAGON_FA_SELECT=1"),
    ("htp2k_500_m1_s", "-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 50 -e greedy 1 -e lookahead 0 -e env GGML_HEXAGON_FA_SELECT=1,GGML_HEXAGON_MM_SELECT=1"),
    ("htp2k_500_m1_8", "-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 50 -e greedy 1 -e lookahead 8 -e env GGML_HEXAGON_FA_SELECT=1,GGML_HEXAGON_MM_SELECT=1"),
]:
    s13[name] = run_probe(name, "lookaheadProbe", extra, cooldown=10)

print("\n--- HTP0 2K PARITY SUMMARY ---", flush=True)
for b in ("htp2k_rep_w2", "htp2k_rep_w4", "htp2k_rep_w8", "htp2k_rep_w16"):
    cmp(s13, "htp2k_rep_ser", b)
for b in ("htp2k_500_w2", "htp2k_500_w4", "htp2k_500_w8"):
    cmp(s13, "htp2k_500_ser", b)
cmp(s13, "htp2k_500_fa1_s", "htp2k_500_fa1_8")
cmp(s13, "htp2k_500_m1_s", "htp2k_500_m1_8")
json.dump(s13, open(f"{OUT}/stage13_2k.json", "w"), indent=2)
