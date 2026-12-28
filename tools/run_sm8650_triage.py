#!/usr/bin/env python3
"""Automated SM8650 triage runner for Nanbeige4.3-3B (Stages 1-3) and LFM3-1.7B HTP0."""
import json
import os
import re
import subprocess
import sys
import time

ADB = "/Users/xy/Library/Android/sdk/platform-tools/adb"
ENV = dict(os.environ, ANDROID_ADB_SERVER_ADDRESS="127.0.0.1", ANDROID_ADB_SERVER_PORT="5038")
MDIR = "/data/data/io.github.mrjones123.geto/files/models"
NB_DEV = f"{MDIR}/Nanbeige4.3-3B-Q4_K_M.gguf"
LFM3_DEV = f"{MDIR}/LFM3-1.7B-Q4_K_M.gguf"
OUT = "docs/research/2026-12-28-sm8650-triage"
RAW = f"{OUT}/raw"
os.makedirs(RAW, exist_ok=True)


def adb(args, timeout=600):
    res = subprocess.run([ADB] + args, env=ENV, capture_output=True, text=True, timeout=timeout)
    return res.returncode, res.stdout + res.stderr


def read_temps():
    _, out = adb(["shell", "cat /sys/class/thermal/thermal_zone30/temp /sys/class/thermal/thermal_zone32/temp /sys/class/thermal/thermal_zone10/temp 2>/dev/null"], timeout=15)
    vals = []
    for line in out.splitlines():
        line = line.strip()
        if line.isdigit():
            vals.append(round(int(line) / 1000.0, 1))
    return vals


def run_probe(name, model, method="lookaheadProbe", extra=None, cooldown=0):
    if cooldown > 0:
        time.sleep(cooldown)
    adb(["logcat", "-c"], timeout=15)
    cmd = (
        f"am instrument -w -e class io.github.mrjones123.geto.UiBenchTest#{method} "
        f"-e model {model} -e label {name} -e threads 6 {extra or ''} "
        f"io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner"
    )
    t0 = time.time()
    rc, inst = adb(["shell", cmd], timeout=600)
    wall = time.time() - t0
    _, log = adb(["logcat", "-d", "-s", "GetoUiBench", "geto", "GetoPerf"], timeout=30)
    temps = read_temps()
    with open(f"{RAW}/{name}.inst.txt", "w") as f:
        f.write(inst)
    with open(f"{RAW}/{name}.logcat", "w") as f:
        f.write(log)
    ok = (rc == 0) and ("OK (" in inst)
    rec = {"name": name, "ok": ok, "wall_s": round(wall, 2), "temps_c": temps}
    if method == "lookaheadProbe":
        probe_line = next((l for l in log.splitlines() if "PROBE label=" in l), "")
        la_line = next((l for l in log.splitlines() if "LOOKAHEAD rows=" in l), "")
        ids_m = re.search(r"ids=([0-9,]*)", probe_line)
        rec["ids"] = [int(x) for x in ids_m.group(1).split(",") if x] if ids_m else []
        for k in ("promptTokens", "tokens", "ms", "loadMs", "ttftMs", "decodeTps"):
            m = re.search(rf"{k}=([0-9.]+)", probe_line)
            if m:
                rec[k] = float(m.group(1)) if "." in m.group(1) else int(m.group(1))
        rec["la_line"] = la_line.split("geto")[-1].strip() if la_line else ""
        print(
            f"[{name:24s}] ok={ok} pt={rec.get('promptTokens','?')} n={len(rec['ids']):3d} "
            f"ms={rec.get('ms','?')} ttft={rec.get('ttftMs','?')} tps={rec.get('decodeTps','?')} temps={temps}",
            flush=True,
        )
        if rec["la_line"]:
            print(f"    {rec['la_line']}", flush=True)
    elif method == "rowScalingProbe":
        m = re.search(r"ROWSCALE_DONE .* json=(\{.*\})", log)
        rec["data"] = json.loads(m.group(1)) if m else None
        print(f"[{name:24s}] ok={ok} wall={wall:.1f}s temps={temps}", flush=True)
        if rec["data"]:
            pt = rec["data"]["promptTokens"]
            print(f"    pt={pt} prefillMs={rec['data']['prefillMs']:.1f} anchor={rec['data']['anchor']}", flush=True)
            by_w = {}
            for row in rec["data"]["rows"]:
                by_w.setdefault(row["width"], []).append(row)
            for w, items in sorted(by_w.items()):
                ms_list = sorted(x["msBatch"] for x in items)
                med = ms_list[len(ms_list) // 2]
                rb = sorted(x["msRollback"] for x in items)[len(items) // 2]
                t1s = {x["top1"] for x in items}
                m0 = items[0]["margin"]
                print(f"    M={w:2d}: medBatch={med:7.2f}ms  ms/row={med/w:6.2f}  rb={rb:5.2f}ms  top1={t1s}  margin={m0:.4f}", flush=True)
    return rec


def cmp_ids(results, a_name, b_name):
    a, b = results[a_name]["ids"], results[b_name]["ids"]
    if a == b:
        print(f"  MATCH: {a_name} == {b_name} ({len(a)} tok)", flush=True)
        return True
    idx = next((i for i in range(min(len(a), len(b))) if a[i] != b[i]), min(len(a), len(b)))
    va = a[idx] if idx < len(a) else "END"
    vb = b[idx] if idx < len(b) else "END"
    print(f"  DIFF : {a_name} vs {b_name} at idx={idx}: {va} vs {vb} (lens {len(a)} vs {len(b)})", flush=True)
    return False


def stage1():
    print("\n================ STAGE 1: DIVERGENCE ISOLATION ================", flush=True)
    results = {}
    # 1a. CPU parity control (long fill=300 -> ~3045 prompt tokens, greedy, maxTokens=32)
    for name, extra in [
        ("cpu_long_serial",   "-e device CPU -e ctx 8192 -e maxTokens 32 -e fill 300 -e greedy 1 -e lookahead 0"),
        ("cpu_long_w2",       "-e device CPU -e ctx 8192 -e maxTokens 32 -e fill 300 -e greedy 1 -e lookahead 2"),
        ("cpu_long_w4",       "-e device CPU -e ctx 8192 -e maxTokens 32 -e fill 300 -e greedy 1 -e lookahead 4"),
        ("cpu_long_w8",       "-e device CPU -e ctx 8192 -e maxTokens 32 -e fill 300 -e greedy 1 -e lookahead 8"),
        ("cpu_long_capture",  "-e device CPU -e ctx 8192 -e maxTokens 32 -e fill 300 -e greedy 1 -e lookahead 0 -e capture 1"),
    ]:
        results[name] = run_probe(name, NB_DEV, "lookaheadProbe", extra)

    # 1b. HTP0 default: serial stability (2x), w2, w4, w8, capture-only
    for name, extra in [
        ("htp_long_serial1",  "-e device HTP0 -e ctx 8192 -e maxTokens 32 -e fill 300 -e greedy 1 -e lookahead 0"),
        ("htp_long_serial2",  "-e device HTP0 -e ctx 8192 -e maxTokens 32 -e fill 300 -e greedy 1 -e lookahead 0"),
        ("htp_long_w2",       "-e device HTP0 -e ctx 8192 -e maxTokens 32 -e fill 300 -e greedy 1 -e lookahead 2"),
        ("htp_long_w4",       "-e device HTP0 -e ctx 8192 -e maxTokens 32 -e fill 300 -e greedy 1 -e lookahead 4"),
        ("htp_long_w8",       "-e device HTP0 -e ctx 8192 -e maxTokens 32 -e fill 300 -e greedy 1 -e lookahead 8"),
        ("htp_long_capture",  "-e device HTP0 -e ctx 8192 -e maxTokens 32 -e fill 300 -e greedy 1 -e lookahead 0 -e capture 1"),
    ]:
        results[name] = run_probe(name, NB_DEV, "lookaheadProbe", extra)

    # 1c. HTP0 kernel-select isolation (FA_SELECT=1 HVX FA, MM_SELECT=1 HVX MM, both=1, FP16 HMX=2)
    for tag, env_str in [
        ("fa1",      "GGML_HEXAGON_FA_SELECT=1"),
        ("mm1",      "GGML_HEXAGON_MM_SELECT=1"),
        ("fa1_mm1",  "GGML_HEXAGON_FA_SELECT=1,GGML_HEXAGON_MM_SELECT=1"),
        ("fa2_mm2",  "GGML_HEXAGON_FA_SELECT=2,GGML_HEXAGON_MM_SELECT=2"),
    ]:
        results[f"htp_{tag}_ser"] = run_probe(
            f"htp_{tag}_ser", NB_DEV, "lookaheadProbe",
            f"-e device HTP0 -e ctx 8192 -e maxTokens 32 -e fill 300 -e greedy 1 -e lookahead 0 -e env {env_str}",
        )
        results[f"htp_{tag}_w8"] = run_probe(
            f"htp_{tag}_w8", NB_DEV, "lookaheadProbe",
            f"-e device HTP0 -e ctx 8192 -e maxTokens 32 -e fill 300 -e greedy 1 -e lookahead 8 -e env {env_str}",
        )

    print("\n--- STAGE 1 PARITY SUMMARY ---", flush=True)
    for b in ("cpu_long_w2", "cpu_long_w4", "cpu_long_w8", "cpu_long_capture"):
        cmp_ids(results, "cpu_long_serial", b)
    for b in ("htp_long_serial2", "htp_long_w2", "htp_long_w4", "htp_long_w8", "htp_long_capture"):
        cmp_ids(results, "htp_long_serial1", b)
    for tag in ("fa1", "mm1", "fa1_mm1", "fa2_mm2"):
        cmp_ids(results, f"htp_{tag}_ser", f"htp_{tag}_w8")
    cmp_ids(results, "cpu_long_serial", "htp_long_serial1")

    with open(f"{OUT}/stage1.json", "w") as f:
        json.dump(results, f, indent=2)
    return results


def stage2():
    print("\n================ STAGE 2: HTP0 ROW SCALING SWEEP ================", flush=True)
    results = {}
    for name, extra in [
        ("scale_htp_def_512",  "-e device HTP0 -e ctx 4096 -e fill 50  -e widths 1,2,4,5,8,16,32 -e repeats 3"),
        ("scale_htp_def_2048", "-e device HTP0 -e ctx 8192 -e fill 200 -e widths 1,2,4,5,8,16,32 -e repeats 3"),
        ("scale_htp_fa1_2048", "-e device HTP0 -e ctx 8192 -e fill 200 -e widths 1,2,4,5,8,16,32 -e repeats 3 -e env GGML_HEXAGON_FA_SELECT=1"),
        ("scale_htp_mm1_2048", "-e device HTP0 -e ctx 8192 -e fill 200 -e widths 1,2,4,5,8,16,32 -e repeats 3 -e env GGML_HEXAGON_MM_SELECT=1"),
        ("scale_htp_fa1mm1_2048", "-e device HTP0 -e ctx 8192 -e fill 200 -e widths 1,2,4,5,8,16,32 -e repeats 3 -e env GGML_HEXAGON_FA_SELECT=1,GGML_HEXAGON_MM_SELECT=1"),
        ("scale_htp_def_4096", "-e device HTP0 -e ctx 8192 -e fill 400 -e widths 1,2,4,5,8,16,32 -e repeats 3"),
    ]:
        results[name] = run_probe(name, NB_DEV, "rowScalingProbe", extra, cooldown=15)
    with open(f"{OUT}/stage2.json", "w") as f:
        json.dump(results, f, indent=2)
    return results


def stage_lfm3():
    print("\n================ LFM3-1.7B HTP0 TRIAGE ================", flush=True)
    results = {}
    # Compare CPU vs HTP0 default vs HTP0 env toggles on a deterministic greedy prompt
    for name, extra in [
        ("lfm3_cpu_ser",     "-e device CPU  -e ctx 4096 -e maxTokens 64 -e fill 0 -e greedy 1 -e lookahead 0"),
        ("lfm3_htp_def",     "-e device HTP0 -e ctx 4096 -e maxTokens 64 -e fill 0 -e greedy 1 -e lookahead 0"),
        ("lfm3_htp_fa1",     "-e device HTP0 -e ctx 4096 -e maxTokens 64 -e fill 0 -e greedy 1 -e lookahead 0 -e env GGML_HEXAGON_FA_SELECT=1"),
        ("lfm3_htp_mm1",     "-e device HTP0 -e ctx 4096 -e maxTokens 64 -e fill 0 -e greedy 1 -e lookahead 0 -e env GGML_HEXAGON_MM_SELECT=1"),
        ("lfm3_htp_nhmx0",   "-e device HTP0 -e ctx 4096 -e maxTokens 64 -e fill 0 -e greedy 1 -e lookahead 0 -e env GGML_HEXAGON_NHMX=0"),
    ]:
        results[name] = run_probe(name, LFM3_DEV, "lookaheadProbe", extra)
    print("\n--- LFM3 PARITY vs CPU ---", flush=True)
    for b in ("lfm3_htp_def", "lfm3_htp_fa1", "lfm3_htp_mm1", "lfm3_htp_nhmx0"):
        cmp_ids(results, "lfm3_cpu_ser", b)
    with open(f"{OUT}/lfm3_triage.json", "w") as f:
        json.dump(results, f, indent=2)
    return results


if __name__ == "__main__":
    which = sys.argv[1:] or ["stage1", "stage2", "lfm3"]
    if "stage1" in which:
        stage1()
    if "stage2" in which:
        stage2()
    if "lfm3" in which:
        stage_lfm3()
