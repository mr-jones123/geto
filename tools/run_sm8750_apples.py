#!/usr/bin/env python3
"""Apples-to-apples SM8750 (Hexagon v79) suite for Nanbeige4.3-3B Q4 and Ouro-1.4B Q8."""
import json, os, re, subprocess, time

ADB = "/Users/xy/Library/Android/sdk/platform-tools/adb"
ENV = dict(os.environ, ANDROID_ADB_SERVER_ADDRESS="127.0.0.1", ANDROID_ADB_SERVER_PORT="5038")
MDIR = "/data/data/io.github.mrjones123.geto/files/models"
NB = f"{MDIR}/Nanbeige4.3-3B-Q4_K_M.gguf"
OURO = f"{MDIR}/Ouro-1.4B-Q8_0.gguf"
OUT = "docs/research/2026-12-28-sm8750-apples"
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


def run_probe(name, model, method, extra, cooldown=10):
    if cooldown:
        time.sleep(cooldown)
    adb(["logcat", "-c"], 15)
    cmd = (
        f"am instrument -w -e class io.github.mrjones123.geto.UiBenchTest#{method} "
        f"-e model {model} -e label {name} -e threads 6 {extra} "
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
    rec = {"name": name, "ok": ok, "wall_s": round(wall, 2), "temps": t}
    if method == "lookaheadProbe":
        pl = next((l for l in log.splitlines() if "PROBE label=" in l), "")
        la = next((l for l in log.splitlines() if "LOOKAHEAD rows=" in l), "")
        m = re.search(r"ids=([0-9,]*)", pl)
        rec["ids"] = [int(x) for x in m.group(1).split(",") if x] if m else []
        for k in ("promptTokens", "tokens", "ms", "ttftMs", "decodeTps"):
            km = re.search(rf"{k}=([0-9.]+)", pl)
            if km:
                rec[k] = float(km.group(1)) if "." in km.group(1) else int(km.group(1))
        rec["la"] = la.split("geto")[-1].strip() if la else ""
        print(
            f"[{name:22s}] ok={ok} pt={rec.get('promptTokens','?')} n={len(rec['ids']):3d} "
            f"ms={rec.get('ms','?')} ttft={rec.get('ttftMs','?')} tps={rec.get('decodeTps','?')} temps={t}",
            flush=True,
        )
        if rec["la"]:
            print(f"    {rec['la']}", flush=True)
    elif method == "rowScalingProbe":
        m = re.search(r"ROWSCALE_DONE .* json=(\{.*\})", log)
        rec["data"] = json.loads(m.group(1)) if m else None
        print(f"[{name:22s}] ok={ok} wall={wall:.1f}s temps={t}", flush=True)
        if rec["data"]:
            print(f"    pt={rec['data']['promptTokens']} prefillMs={rec['data']['prefillMs']:.1f} anchor={rec['data']['anchor']}", flush=True)
            by_w = {}
            for row in rec["data"]["rows"]:
                by_w.setdefault(row["width"], []).append(row)
            for w, items in sorted(by_w.items()):
                med = sorted(x["msBatch"] for x in items)[len(items) // 2]
                rb = sorted(x["msRollback"] for x in items)[len(items) // 2]
                t1s = sorted({x["top1"] for x in items})
                print(f"    M={w:2d}: medBatch={med:7.2f}ms  ms/row={med/w:6.2f}  rb={rb:5.2f}ms  top1={t1s}  margin={items[0]['margin']:.4f}", flush=True)
    return rec


def cmp(res, a, b):
    ia, ib = res[a]["ids"], res[b]["ids"]
    if ia == ib:
        print(f"  MATCH: {a} == {b} ({len(ia)} tok)", flush=True)
    else:
        i = next((i for i in range(min(len(ia), len(ib))) if ia[i] != ib[i]), min(len(ia), len(ib)))
        print(f"  DIFF : {a} vs {b} at idx={i}: {ia[i] if i < len(ia) else 'END'} vs {ib[i] if i < len(ib) else 'END'} (lens {len(ia)} vs {len(ib)})", flush=True)


print("=== 1. NANBEIGE SM8750 ROW SCALING ===", flush=True)
nb_scale = {}
for name, extra in [
    ("nb_sc_500",  "-e device HTP0 -e ctx 4096 -e fill 50  -e widths 1,2,4,5,8,16,32 -e repeats 3"),
    ("nb_sc_2000", "-e device HTP0 -e ctx 8192 -e fill 200 -e widths 1,2,4,5,8,16,32 -e repeats 3"),
]:
    nb_scale[name] = run_probe(name, NB, "rowScalingProbe", extra, cooldown=15)
json.dump(nb_scale, open(f"{OUT}/nb_scale.json", "w"), indent=2)

print("\n=== 2. NANBEIGE SM8750 APPLES-TO-APPLES vs V2 ===", flush=True)
nb = {}
rep_html = "Repeat~this~exact~HTML~card~line~six~times:~<div~class=\"card~menu-item\"><h3>CopperPan~Dish</h3><p>Fresh~seasonal~menu</p></div>"
for name, extra in [
    # Repeating HTML cards (96 tok)
    ("nb_rep_ser",  f"-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 0 -e greedy 1 -e lookahead 0 -e prompt '{rep_html}'"),
    ("nb_rep_w8",   f"-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 0 -e greedy 1 -e lookahead 8 -e prompt '{rep_html}'"),
    ("nb_rep_w16",  f"-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 0 -e greedy 1 -e lookahead 16 -e prompt '{rep_html}'"),
    # Exact v2 screen: 515->2048 (maxTokens=128) & 2035->4096 (maxTokens=128) & 3045->8192 (maxTokens=32)
    ("nb_515_ser",  "-e device HTP0 -e ctx 2048 -e maxTokens 128 -e fill 50 -e greedy 1 -e lookahead 0"),
    ("nb_515_w2",   "-e device HTP0 -e ctx 2048 -e maxTokens 128 -e fill 50 -e greedy 1 -e lookahead 2"),
    ("nb_515_w8",   "-e device HTP0 -e ctx 2048 -e maxTokens 128 -e fill 50 -e greedy 1 -e lookahead 8"),
    ("nb_2035_ser", "-e device HTP0 -e ctx 4096 -e maxTokens 128 -e fill 200 -e greedy 1 -e lookahead 0"),
    ("nb_2035_w2",  "-e device HTP0 -e ctx 4096 -e maxTokens 128 -e fill 200 -e greedy 1 -e lookahead 2"),
    ("nb_2035_w8",  "-e device HTP0 -e ctx 4096 -e maxTokens 128 -e fill 200 -e greedy 1 -e lookahead 8"),
    ("nb_3045_ser", "-e device HTP0 -e ctx 8192 -e maxTokens 32  -e fill 300 -e greedy 1 -e lookahead 0"),
    ("nb_3045_w2",  "-e device HTP0 -e ctx 8192 -e maxTokens 32  -e fill 300 -e greedy 1 -e lookahead 2"),
    ("nb_3045_w8",  "-e device HTP0 -e ctx 8192 -e maxTokens 32  -e fill 300 -e greedy 1 -e lookahead 8"),
]:
    nb[name] = run_probe(name, NB, "lookaheadProbe", extra, cooldown=15)

print("\n--- NANBEIGE SM8750 PARITY ---", flush=True)
cmp(nb, "nb_rep_ser", "nb_rep_w8")
cmp(nb, "nb_rep_ser", "nb_rep_w16")
cmp(nb, "nb_515_ser", "nb_515_w2")
cmp(nb, "nb_515_ser", "nb_515_w8")
cmp(nb, "nb_2035_ser", "nb_2035_w2")
cmp(nb, "nb_2035_ser", "nb_2035_w8")
cmp(nb, "nb_3045_ser", "nb_3045_w2")
cmp(nb, "nb_3045_ser", "nb_3045_w8")
json.dump(nb, open(f"{OUT}/nb_probes.json", "w"), indent=2)

print("\n=== 3. OURO-1.4B (4 LOOPS, Q8_0) ON SM8750 ===", flush=True)
ouro = {}
ouro["ouro_sc_500"] = run_probe("ouro_sc_500", OURO, "rowScalingProbe", "-e device HTP0 -e ctx 4096 -e fill 50 -e widths 1,2,4,5,8,16,32 -e repeats 3", cooldown=15)
ouro["ouro_sc_2000"] = run_probe("ouro_sc_2000", OURO, "rowScalingProbe", "-e device HTP0 -e ctx 8192 -e fill 200 -e widths 1,2,4,5,8,16,32 -e repeats 3", cooldown=15)
math_p = "Solve~step~by~step~in~LaTeX:~What~is~the~integral~of~x^2~from~0~to~3?"
rep_latex = "Repeat~this~exact~LaTeX~equation~five~times:~$$\\frac{d}{dx}(x^n)~=~n~x^{n-1}$$"
for name, extra in [
    ("ouro_math",    f"-e device HTP0 -e ctx 2048 -e maxTokens 64 -e fill 0 -e greedy 1 -e lookahead 0 -e prompt '{math_p}'"),
    ("ouro_rep_ser", f"-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 0 -e greedy 1 -e lookahead 0 -e prompt '{rep_latex}'"),
    ("ouro_rep_w8",  f"-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 0 -e greedy 1 -e lookahead 8 -e prompt '{rep_latex}'"),
    ("ouro_rep_w16", f"-e device HTP0 -e ctx 2048 -e maxTokens 96 -e fill 0 -e greedy 1 -e lookahead 16 -e prompt '{rep_latex}'"),
]:
    ouro[name] = run_probe(name, OURO, "lookaheadProbe", extra, cooldown=12)

print("\n--- OURO SM8750 PARITY ---", flush=True)
cmp(ouro, "ouro_rep_ser", "ouro_rep_w8")
cmp(ouro, "ouro_rep_ser", "ouro_rep_w16")
json.dump(ouro, open(f"{OUT}/ouro.json", "w"), indent=2)
