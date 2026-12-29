#!/usr/bin/env python3
"""Unified host runner for Geto paper evaluations on physical QDC Snapdragon devices.

Subcommands:
  compaction  20-case on-device SpotlightBenchTest (Head-Tail, BM25, NativeSpotlight, optional Gen Summary)
  gsm8k       Paired Serial vs. w16s3 GSM8K eval (up to 50 official problems)
  humaneval   Paired Serial vs. w16s3 HumanEval eval (up to 50 official problems, graded locally)
  hmx-parity  Batch-width sweep (M=1,2,4,5,8,16,32) + HVX vs. HMX logit-margin parity probe

Examples:
  python3 tools/run_paper_evals.py compaction --port 5037 --tag sm8850 --with-main Nanbeige4.3-3B-Q4_K_M.gguf
  python3 tools/run_paper_evals.py gsm8k --port 5037 --model Nanbeige4.3-3B-Q4_K_M.gguf --n 50 --tag nb_sm8850
  python3 tools/run_paper_evals.py humaneval --port 5037 --model Ouro-1.4B-Q8_0.gguf --n 50 --tag ouro_sm8850
  python3 tools/run_paper_evals.py hmx-parity --port 5037 --model Ouro-1.4B-Q8_0.gguf
"""
import argparse, json, os, re, statistics, subprocess, sys, time

ADB = os.environ.get("ADB", os.path.expanduser("~/Library/Android/sdk/platform-tools/adb"))
MDIR = "/data/data/io.github.mrjones123.geto/files/models"
OUT_DIR = "docs/research/paper-evals"
DS_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "datasets")


def adb(port, args, timeout=1200):
    env = dict(os.environ, ANDROID_ADB_SERVER_ADDRESS="127.0.0.1", ANDROID_ADB_SERVER_PORT=str(port))
    r = subprocess.run([ADB] + args, env=env, capture_output=True, text=True, timeout=timeout)
    return r.returncode, r.stdout + r.stderr


def sample_telemetry(port):
    cmd = (
        "cat /sys/class/thermal/thermal_zone34/temp /sys/class/thermal/thermal_zone35/temp "
        "/sys/class/thermal/thermal_zone36/temp 2>/dev/null; echo ---; "
        "cat /sys/class/thermal/thermal_zone29/temp /sys/class/thermal/thermal_zone30/temp 2>/dev/null; echo ---; "
        "grep -E '^(MemTotal|MemAvailable):' /proc/meminfo 2>/dev/null"
    )
    _, out = adb(port, ["shell", cmd], timeout=15)
    parts = out.split("---")
    def parse_temps(chunk):
        vals = []
        for ln in chunk.splitlines():
            ln = ln.strip()
            if ln.isdigit():
                v = float(ln)
                vals.append(v / 1000.0 if v > 1000 else v)
        return round(max(vals), 1) if vals else None
    npu_c = parse_temps(parts[0]) if len(parts) > 0 else None
    cpu_c = parse_temps(parts[1]) if len(parts) > 1 else None
    mem_total_mb, mem_avail_mb = None, None
    if len(parts) > 2:
        for ln in parts[2].splitlines():
            m = re.match(r"(MemTotal|MemAvailable):\s+(\d+)", ln)
            if m:
                mb = round(int(m.group(2)) / 1024.0, 1)
                if m.group(1) == "MemTotal":
                    mem_total_mb = mb
                else:
                    mem_avail_mb = mb
    mem_used_mb = round(mem_total_mb - mem_avail_mb, 1) if (mem_total_mb and mem_avail_mb) else None
    return {"npu_c": npu_c, "cpu_c": cpu_c, "mem_avail_mb": mem_avail_mb, "mem_used_mb": mem_used_mb}


def summarize_speedups(rows):
    spds = sorted(r["speedup"] for r in rows if r.get("speedup", 0) > 0)
    if not spds:
        return {}
    n = len(spds)
    q1 = spds[n // 4]
    q3 = spds[(3 * n) // 4]
    return {
        "n": n,
        "median_speedup": round(statistics.median(spds), 4),
        "iqr": [round(q1, 4), round(q3, 4)],
        "mean_speedup": round(statistics.mean(spds), 4),
        "std_speedup": round(statistics.stdev(spds), 4) if n > 1 else 0.0,
        "win_rate": round(sum(1 for s in spds if s > 1.0) / n, 4),
        "exact_parity_rate": round(sum(1 for r in rows if r.get("exact")) / len(rows), 4),
        "ser_pass": sum(1 for r in rows if r.get("ser_pass")),
        "w16_pass": sum(1 for r in rows if r.get("w16_pass")),
    }


def run_probe_one(port, name, model_path, prompt, device, ctx, max_tokens, lookahead, env_extra=""):
    adb(port, ["logcat", "-c"], timeout=15)
    safe_prompt = prompt.replace("\n", "\\n").replace(" ", "~").replace("'", "")
    env_arg = f"-e env {env_extra}" if env_extra else ""
    cmd = (
        f"am instrument -w -e class io.github.mrjones123.geto.UiBenchTest#lookaheadProbe "
        f"-e model {model_path} -e label {name} -e threads 6 -e device {device} -e greedy 1 "
        f"-e ctx {ctx} -e maxTokens {max_tokens} -e fill 0 -e lookahead {lookahead} {env_arg} "
        f"-e prompt '{safe_prompt}' io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner"
    )
    rc, inst = adb(port, ["shell", cmd], timeout=240)
    _, log = adb(port, ["logcat", "-d", "-s", "GetoUiBench", "geto", "GetoPerf"], timeout=30)
    pl = next((l for l in log.splitlines() if "PROBE label=" in l), "")
    la = next((l for l in log.splitlines() if "LOOKAHEAD rows=" in l), "")
    m = re.search(r"ids=([0-9,]*)", pl)
    ids = [int(x) for x in m.group(1).split(",") if x] if m else []
    text_m = re.search(r"TEXT=(.*)", log, re.DOTALL)
    rec = {
        "name": name,
        "ok": rc == 0 and "OK (" in inst,
        "ids": ids,
        "text": text_m.group(1).strip() if text_m else "",
        "la": la.split("geto")[-1].strip() if la else "",
    }
    for k in ("ms", "ttftMs", "decodeTps", "tokens"):
        km = re.search(rf"{k}=([0-9.]+)", pl)
        if km:
            rec[k] = float(km.group(1)) if "." in km.group(1) else int(km.group(1))
    return rec


def load_decoder(tokenizer_path):
    if not tokenizer_path or not os.path.isfile(tokenizer_path):
        return lambda ids: ""
    from tokenizers import Tokenizer
    tok = Tokenizer.from_file(tokenizer_path)
    return lambda ids: tok.decode(ids, skip_special_tokens=True) if ids else ""


def strip_thinking(text):
    t = re.sub(r"<think>[\s\S]*?</think>", "", text, flags=re.IGNORECASE)
    if "</think>" in t.lower():
        t = re.split(r"</think>", t, flags=re.IGNORECASE)[-1]
    return t.strip()


def grade_gsm(text, gold):
    text = strip_thinking(text)
    m = re.search(r"####\s*\$?(-?[0-9][0-9,\.]*)", text)
    if m:
        val = m.group(1).replace(",", "")
    else:
        nums = re.findall(r"-?[0-9]+(?:\.[0-9]+)?", text)
        val = nums[-1] if nums else None
    try:
        return val is not None and abs(float(val) - float(gold)) < 1e-3
    except ValueError:
        return False


def grade_humaneval(raw_prompt, generated, test_code, entry_point):
    generated = strip_thinking(generated)
    code = generated
    m = re.search(r"```(?:python)?\s*\n([\s\S]*?)```", generated)
    if m:
        code = m.group(1)
    if f"def {entry_point}" not in code:
        code = raw_prompt + "\n" + code
    script = f"{code}\n\n{test_code}\n\ncheck({entry_point})\n"
    try:
        r = subprocess.run([sys.executable, "-c", script], capture_output=True, text=True, timeout=6)
        return r.returncode == 0
    except Exception:
        return False


def run_compaction(args):
    os.makedirs(OUT_DIR, exist_ok=True)
    adb(args.port, ["logcat", "-c"], timeout=15)
    extra = f"-e spotlight {MDIR}/{args.spotlight} -e budget {args.budget} -e device {args.device}"
    if args.with_main:
        extra += f" -e mainModel {MDIR}/{args.with_main}"
    cmd = (
        f"am instrument -w -e class io.github.mrjones123.geto.SpotlightBenchTest "
        f"{extra} io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner"
    )
    print(f"Running on-device 20-case SpotlightBenchTest (port {args.port})...", flush=True)
    _, out = adb(args.port, ["shell", cmd], timeout=1200)
    print(out)
    _, logs = adb(args.port, ["logcat", "-d", "-s", "GetoSpotlightBench"], timeout=30)
    m = re.search(r"BENCH_JSON (\{.*\})", logs)
    if not m:
        print("ERROR: BENCH_JSON not found in logcat", file=sys.stderr)
        print(logs[-2000:])
        sys.exit(1)
    report = json.loads(m.group(1))
    out_file = os.path.join(OUT_DIR, f"compaction_{args.tag}.json")
    with open(out_file, "w") as f:
        json.dump(report, f, indent=2)
    print(f"\nSaved raw report to {out_file}\n")
    print(f"{'Method':<15} {'AUC':>7} {'Top5Hit':>8} {'Rec@5':>7} {'FoldRec':>8} {'Comp%':>7} {'AvgMs':>8}")
    print("-" * 68)
    for name, st in report["methods"].items():
        print(
            f"{name:<15} {st['auc']:>7.4f} {st['top5_hit']:>8.3f} {st['recall5']:>7.3f} "
            f"{st['fold_recall']:>8.3f} {st['compression_pct']:>6.1f}% {st['avg_ms']:>8.1f}"
        )
    print(f"\nPeak RSS (Spotlight only): {report['rss_spotlight_hwm_mb']:.1f} MB")
    if report["gen_summary_avg_ms"] > 0:
        print(f"Peak RSS (Spotlight + Main): {report['rss_with_main_hwm_mb']:.1f} MB")
        print(f"Generative Summary avg latency: {report['gen_summary_avg_ms']:.1f} ms")


def run_paired_bench(args, kind):
    os.makedirs(OUT_DIR, exist_ok=True)
    ds_file = os.path.join(DS_DIR, "gsm8k_50.json" if kind == "gsm8k" else "humaneval_50.json")
    items = json.load(open(ds_file))[: args.n]
    model_path = f"{MDIR}/{args.model}"
    decode_ids = load_decoder(args.tokenizer)
    rows = []
    print(f"=== {kind.upper()} (N={len(items)}) on {args.model} ({args.device}) ===", flush=True)
    for item in items:
        tid = item["id"]
        t_ser_pre = sample_telemetry(args.port)
        s = run_probe_one(args.port, f"{tid}_ser", model_path, item["prompt"], args.device, args.ctx, args.max_tokens, 0)
        t_ser_post = sample_telemetry(args.port)
        if args.cooldown > 0:
            time.sleep(args.cooldown)
        t_w16_pre = sample_telemetry(args.port)
        g = run_probe_one(
            args.port, f"{tid}_w16s3", model_path, item["prompt"], args.device, args.ctx, args.max_tokens, 16,
            "GETO_LOOKAHEAD_MIN_SUFFIX=3",
        )
        t_w16_post = sample_telemetry(args.port)
        if args.cooldown > 0:
            time.sleep(args.cooldown)
        ser_ms, w16_ms = s.get("ms", 0.0), g.get("ms", 0.0)
        spd = (ser_ms / w16_ms) if w16_ms else 0.0
        exact = bool(s["ids"]) and s["ids"] == g["ids"]
        s_text = decode_ids(s["ids"]) or s["text"]
        g_text = decode_ids(g["ids"]) or g["text"]
        if kind == "gsm8k":
            sp = grade_gsm(s_text, item["gold"]) if s_text else False
            gp = grade_gsm(g_text, item["gold"]) if g_text else False
        else:
            sp = grade_humaneval(item["raw_prompt"], s_text, item["test"], item["entry_point"]) if s_text else False
            gp = grade_humaneval(item["raw_prompt"], g_text, item["test"], item["entry_point"]) if g_text else False
        row = {
            "id": tid, "ser_ms": ser_ms, "w16_ms": w16_ms, "speedup": round(spd, 4),
            "ser_tps": s.get("decodeTps"), "w16_tps": g.get("decodeTps"),
            "exact": exact, "ser_pass": sp, "w16_pass": gp, "la": g["la"],
            "ser_text": s_text, "w16_text": g_text,
            "ser_npu_c": t_ser_post["npu_c"], "w16_npu_c": t_w16_post["npu_c"],
            "ser_cpu_c": t_ser_post["cpu_c"], "w16_cpu_c": t_w16_post["cpu_c"],
            "ser_mem_used_mb": t_ser_post["mem_used_mb"], "w16_mem_used_mb": t_w16_post["mem_used_mb"],
            "ser_npu_pre_c": t_ser_pre["npu_c"], "w16_npu_pre_c": t_w16_pre["npu_c"],
        }
        rows.append(row)
        print(
            f"  [{tid}] ser={ser_ms:.0f}ms ({t_ser_post['npu_c']}C) "
            f"w16s3={w16_ms:.0f}ms ({t_w16_post['npu_c']}C) "
            f"spd={spd:.2f}x exact={exact} pass={sp}/{gp} mem={t_w16_post['mem_used_mb']}MB",
            flush=True,
        )

    summary = summarize_speedups(rows)
    for key in ("ser_npu_c", "w16_npu_c", "ser_cpu_c", "w16_cpu_c", "ser_mem_used_mb", "w16_mem_used_mb"):
        vals = [r[key] for r in rows if r.get(key) is not None]
        if vals:
            summary[f"{key}_median"] = round(statistics.median(vals), 1)
            summary[f"{key}_max"] = round(max(vals), 1)
    out_file = os.path.join(OUT_DIR, f"{kind}_{args.tag}_n{len(items)}.json")
    with open(out_file, "w") as f:
        json.dump({"model": args.model, "device": args.device, "summary": summary, "rows": rows}, f, indent=2)
    print(f"\nSaved {out_file}")
    print("SUMMARY:", json.dumps(summary, indent=2))


def run_hmx_parity(args):
    os.makedirs(OUT_DIR, exist_ok=True)
    adb(args.port, ["logcat", "-c"], timeout=15)
    cmd = (
        f"am instrument -w -e class io.github.mrjones123.geto.PerfTest#rowScalingProbe "
        f"-e model {MDIR}/{args.model} -e device {args.device} -e ctx 2048 -e fill 50 "
        f"-e widths 1,2,4,5,8,16,32 -e repeats 3 "
        f"io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner"
    )
    print(f"Running HMX row-scaling & parity probe for {args.model}...", flush=True)
    _, out = adb(args.port, ["shell", cmd], timeout=300)
    print(out)
    _, logs = adb(args.port, ["logcat", "-d", "-s", "GetoPerf", "geto"], timeout=30)
    for line in logs.splitlines():
        if "ROWSCALE" in line:
            print(line)


def main():
    p = argparse.ArgumentParser()
    sub = p.add_subparsers(dest="cmd", required=True)

    c = sub.add_parser("compaction")
    c.add_argument("--port", type=int, default=5037)
    c.add_argument("--spotlight", default="Qwen3.5-0.8B-Q4_K_M.gguf")
    c.add_argument("--with-main", default=None)
    c.add_argument("--device", default="HTP0")
    c.add_argument("--budget", type=int, default=250)
    c.add_argument("--tag", default="qdc")

    for name in ("gsm8k", "humaneval"):
        b = sub.add_parser(name)
        b.add_argument("--port", type=int, default=5037)
        b.add_argument("--model", required=True)
        b.add_argument("--device", default="HTP0")
        b.add_argument("--ctx", type=int, default=2048)
        b.add_argument("--max-tokens", type=int, default=256)
        b.add_argument("--n", type=int, default=50)
        b.add_argument("--cooldown", type=int, default=3)
        b.add_argument("--tokenizer", default="/Users/xy/models/tokenizers/nanbeige43_tokenizer.json")
        b.add_argument("--tag", default="qdc")

    h = sub.add_parser("hmx-parity")
    h.add_argument("--port", type=int, default=5037)
    h.add_argument("--model", required=True)
    h.add_argument("--device", default="HTP0")

    args = p.parse_args()
    if args.cmd == "compaction":
        run_compaction(args)
    elif args.cmd in ("gsm8k", "humaneval"):
        run_paired_bench(args, args.cmd)
    elif args.cmd == "hmx-parity":
        run_hmx_parity(args)


if __name__ == "__main__":
    main()
