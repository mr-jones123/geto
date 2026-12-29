#!/usr/bin/env python3
"""Unified host runner for Geto paper evaluations on physical QDC Snapdragon devices.

Usage:
  python3 tools/run_paper_evals.py compaction --port 5037 [--with-main Nanbeige4.3-3B-Q4_K_M.gguf]
  python3 tools/run_paper_evals.py hmx-parity --port 5037 --model Ouro-1.4B-Q8_0.gguf
"""
import argparse, json, os, re, subprocess, sys

ADB = os.environ.get("ADB", os.path.expanduser("~/Library/Android/sdk/platform-tools/adb"))
MDIR = "/data/data/io.github.mrjones123.geto/files/models"
OUT_DIR = "docs/research/paper-evals"


def adb(port, args, timeout=1200):
    env = dict(os.environ, ANDROID_ADB_SERVER_ADDRESS="127.0.0.1", ANDROID_ADB_SERVER_PORT=str(port))
    r = subprocess.run([ADB] + args, env=env, capture_output=True, text=True, timeout=timeout)
    return r.returncode, r.stdout + r.stderr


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
    rc, out = adb(args.port, ["shell", cmd], timeout=1200)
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
    for name, m in report["methods"].items():
        print(
            f"{name:<15} {m['auc']:>7.4f} {m['top5_hit']:>8.3f} {m['recall5']:>7.3f} "
            f"{m['fold_recall']:>8.3f} {m['compression_pct']:>6.1f}% {m['avg_ms']:>8.1f}"
        )
    print(f"\nPeak RSS (Spotlight only): {report['rss_spotlight_hwm_mb']:.1f} MB")
    if report["gen_summary_avg_ms"] > 0:
        print(f"Peak RSS (Spotlight + Main): {report['rss_with_main_hwm_mb']:.1f} MB")
        print(f"Generative Summary avg latency: {report['gen_summary_avg_ms']:.1f} ms")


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

    h = sub.add_parser("hmx-parity")
    h.add_argument("--port", type=int, default=5037)
    h.add_argument("--model", required=True)
    h.add_argument("--device", default="HTP0")

    args = p.parse_args()
    if args.cmd == "compaction":
        run_compaction(args)
    elif args.cmd == "hmx-parity":
        run_hmx_parity(args)


if __name__ == "__main__":
    main()
