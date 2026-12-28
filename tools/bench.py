#!/usr/bin/env python3
"""Benchmark harness for one device session.

    bench.py run --label NAME --class PerfTest --model PATH --out DIR [options]
    bench.py report DIR

`run` executes one instrumented workload and samples the device every few
seconds: thermal zones, battery current/voltage/charge and the app's memory.
It writes DIR/NAME.json with the four axes of the benchmark workflow:
model quality, speed and memory, battery and energy, thermal behaviour.
`report` reads every run JSON in DIR and writes DIR/report.md.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

APP = "io.github.mrjones123.geto"
RUNNER = APP + ".test/androidx.test.runner.AndroidJUnitRunner"
BAT = "/sys/class/power_supply/battery"

SAMPLE_CMD = (
    'for z in /sys/class/thermal/thermal_zone*; do '
    'printf "T %s %s\\n" "$(cat $z/type 2>/dev/null)" "$(cat $z/temp 2>/dev/null)"; done; '
    'echo "B $(cat ' + BAT + '/capacity 2>/dev/null) $(cat ' + BAT + '/voltage_now 2>/dev/null) '
    '$(cat ' + BAT + '/current_now 2>/dev/null) $(cat ' + BAT + '/charge_counter 2>/dev/null) '
    '$(cat ' + BAT + '/temp 2>/dev/null)"; '
    'p=$(pidof ' + APP + ' 2>/dev/null); echo "P $p"; '
    'if [ -n "$p" ]; then grep -E "VmRSS|VmHWM" /proc/$p/status; fi; '
    'echo "M $(grep MemAvailable /proc/meminfo)"'
)
BAT_KEYS = ("capacity", "voltage_uv", "current_ua", "charge_uah", "temp_dc")
NON_TEMP = ("vbat", "bcl", "ibat", "lvl", "trip")
LINE_CAP = 200
ERR_CAP = 10
GROUPS = (
    ("cpu-", "cpu"),
    ("cpullc", "cpu"),
    ("gpuss", "gpu"),
    ("nsp", "npu"),
    ("ddr", "ddr"),
    ("mdmss", "modem"),
    ("qmx", "modem"),
    ("sdr0", "modem"),
    ("mmw", "modem"),
    ("sys-therm", "sys"),
)
KV = re.compile(r"(\w+)=([^\s]+)")


def adb_env(port: str | None) -> dict[str, str]:
    env = dict(os.environ)
    if port:
        env["ANDROID_ADB_SERVER_ADDRESS"] = "127.0.0.1"
        env["ANDROID_ADB_SERVER_PORT"] = port
    return env


def adb_path(arg: str | None) -> str:
    if arg:
        return arg
    sdk = os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Library/Android/sdk")
    return shutil.which("adb") or os.path.join(sdk, "platform-tools", "adb")


def adb(adb_bin: str, port: str | None, *args: str, timeout: float = 60) -> str:
    p = subprocess.run(
        [adb_bin, *args],
        capture_output=True,
        text=True,
        env=adb_env(port),
        timeout=timeout,
    )
    return p.stdout + p.stderr


def _field(line: str, idx: int) -> int | None:
    try:
        return int(line.split()[idx])
    except (IndexError, ValueError):
        return None


def _parse_battery(line: str, out: dict) -> None:
    for k, v in zip(BAT_KEYS, line.split()[1:]):
        try:
            out["battery"][k] = float(v)
        except ValueError:
            pass


def _parse_sample(out: str) -> dict:
    s: dict = {"thermal": {}, "battery": {}, "rss_kb": None, "hwm_kb": None, "mem_avail_kb": None}
    for line in out.splitlines():
        line = line.strip()
        if line.startswith("T ") and len(line.split()) == 3:
            try:
                s["thermal"][line.split()[1]] = int(line.split()[2]) / 1000.0
            except ValueError:
                pass
        elif line.startswith("B "):
            _parse_battery(line, s)
        elif line.startswith("VmRSS:"):
            s["rss_kb"] = _field(line, 1)
        elif line.startswith("VmHWM:"):
            s["hwm_kb"] = _field(line, 1)
        elif line.startswith("M "):
            m = re.search(r"(\d+)", line)
            if m:
                s["mem_avail_kb"] = int(m.group(1))
    return s


def sample(adb_bin: str, port: str | None) -> dict:
    """One device sample: thermal zones, battery, app RSS/HWM, MemAvailable."""
    return _parse_sample(adb(adb_bin, port, "shell", SAMPLE_CMD, timeout=30))


def zone_group(name: str) -> str:
    for prefix, group in GROUPS:
        if name.startswith(prefix):
            return group
    return "other"


def is_temp(name: str, value: float) -> bool:
    if any(tok in name for tok in NON_TEMP):
        return False
    return -40.0 <= value <= 150.0


def _zone_rows(samples: list[dict]) -> dict[str, dict]:
    zones: dict[str, dict] = {}
    for s in samples:
        for name, val in s["thermal"].items():
            if not is_temp(name, val):
                continue
            rec = zones.setdefault(name, {"start": val, "peak": val, "end": val})
            rec["peak"] = max(rec["peak"], val)
            rec["end"] = val
    return zones


def _thermal_summary(samples: list[dict]) -> dict[str, dict]:
    best: dict[str, dict] = {}
    for name, rec in _zone_rows(samples).items():
        g = zone_group(name)
        if g not in best or rec["peak"] > best[g]["peak"]:
            best[g] = {"start": rec["start"], "peak": rec["peak"], "peak_zone": name, "end": rec["end"]}
    return {g: {k: (round(v, 1) if isinstance(v, float) else v) for k, v in r.items()} for g, r in best.items()}


def _power(b: dict) -> float:
    return abs(b["voltage_uv"] * 1e-6 * b["current_ua"] * 1e-6)


def _col(points: list[dict], key: str, scale: float = 1.0, absolute: bool = False) -> list[float]:
    out = []
    for b in points:
        v = b.get(key)
        if v is not None:
            out.append(abs(v) * scale if absolute else v * scale)
    return out


def _power_series(points: list[dict]) -> list[float]:
    return [_power(b) for b in points if b.get("voltage_uv") and b.get("current_ua") is not None]


def _energy_j(points: list[dict]) -> float | None:
    """Joules integrated with the trapezoid rule over the sample times."""
    series = [(b["t"], _power(b)) for b in points if b.get("voltage_uv") and b.get("current_ua") is not None]
    if len(series) < 2:
        return None
    steps = [0.5 * (p0 + p1) * (t1 - t0) for (t0, p0), (t1, p1) in zip(series, series[1:])]
    return sum(steps)


def _mean(vals: list[float], digits: int = 2) -> float | None:
    return round(sum(vals) / len(vals), digits) if vals else None


def _rounded(val: float | None, digits: int = 2) -> float | None:
    return round(val, digits) if val is not None else None


def _battery_summary(points: list[dict]) -> dict:
    caps = _col(points, "capacity")
    cur = _col(points, "current_ua", 1e-3, True)
    charge = _col(points, "charge_uah", 1e-3)
    energy = _energy_j(points)
    return {
        "capacity_start": caps[0] if caps else None,
        "capacity_end": caps[-1] if caps else None,
        "voltage_mean_v": _mean(_col(points, "voltage_uv", 1e-6)),
        "current_mean_ma": _mean(cur, 1),
        "current_max_ma": _rounded(max(cur), 1) if cur else None,
        "power_mean_w": _mean(_power_series(points)),
        "energy_j": _rounded(energy),
        "energy_mwh": _rounded(energy / 3.6 if energy is not None else None),
        "charge_delta_mah": _rounded(charge[-1] - charge[0]) if len(charge) >= 2 else None,
    }


def _peak_mb(vals: list[int]) -> float | None:
    return round(max(vals) / 1024.0, 1) if vals else None


def _memory_summary(samples: list[dict]) -> dict:
    peak = _peak_mb([s["rss_kb"] for s in samples if s["rss_kb"]])
    hwm = _peak_mb([s["hwm_kb"] for s in samples if s["hwm_kb"]])
    avail = [s["mem_avail_kb"] for s in samples if s["mem_avail_kb"] is not None]
    return {"peak_rss_mb": peak, "peak_hwm_mb": hwm, "min_mem_available_mb": _peak_mb(avail)}


def summarise(samples: list[dict]) -> dict:
    points = [{"t": s["t"], **s["battery"]} for s in samples if s["battery"]]
    return {
        "thermal": _thermal_summary(samples),
        "memory": _memory_summary(samples),
        "battery": _battery_summary(points),
    }


def parse_kv(text: str) -> dict:
    out = {}
    for k, v in KV.findall(text):
        try:
            out[k] = float(v) if "." in v else int(v)
        except ValueError:
            out[k] = v
    return out


D1_SPEED_KEYS = ("msPer", "prefillMs", "prefillTps", "promptTokens", "loadMs")
D1_ERRORS = ("D1EVAL_LOAD_FAILED", "D1EVAL_NOT_DECISION", "D1EVAL_ERROR")
CRASHES = ("Fatal signal", "Process crashed")


def _on_result(line: str, acc: dict) -> None:
    acc["speed"]["perf"] = parse_kv(line.split("RESULT", 1)[1])


def _on_eval(line: str, acc: dict) -> None:
    acc["tasks"].append(parse_kv(line.split("EVAL", 1)[1]))


UBENCH = re.compile(r"DONE model=\S+ task=(\d+) ms=(\d+) rounds=(\d+) calls=(\d+) files=(\d+)")


def _on_ubench_done(line: str, acc: dict) -> None:
    m = UBENCH.search(line)
    if m:
        task, ms, rounds, calls, files = (int(x) for x in m.groups())
        acc["quality"]["ubench"] = {
            "task": task, "ms": ms, "rounds": rounds, "calls": calls, "files": files,
        }


def _on_gen(line: str, acc: dict) -> None:
    acc["speed"].setdefault("gens", []).append(parse_kv(line.split("GEN ", 1)[1]))


def _on_spec(line: str, acc: dict) -> None:
    acc["speed"]["spec"] = parse_kv("tokens=" + line.split("spec tokens=", 1)[1])


def _on_lookahead(line: str, acc: dict) -> None:
    acc["speed"].setdefault("lookaheads", []).append(parse_kv(line.split("LOOKAHEAD ", 1)[1]))


def _on_probe(line: str, acc: dict) -> None:
    acc["speed"].setdefault("probes", []).append(parse_kv(line.split("PROBE ", 1)[1]))


def _on_d1(line: str, acc: dict) -> None:
    rec = parse_kv(line.split("D1EVAL_SUMMARY", 1)[1])
    acc["quality"]["d1"] = rec
    acc["speed"]["d1"] = {k: rec[k] for k in D1_SPEED_KEYS if k in rec}


HANDLERS = (
    ("RESULT model=", _on_result),
    ("EVAL model=", _on_eval),
    ("DONE model=", _on_ubench_done),
    ("GEN device=", _on_gen),
    ("D1EVAL_SUMMARY", _on_d1),
    ("spec tokens=", _on_spec),
    ("LOOKAHEAD ", _on_lookahead),
    ("PROBE label=", _on_probe),
)


def _log_line(line: str, acc: dict) -> None:
    for marker, handler in HANDLERS:
        if marker in line:
            handler(line, acc)
            return
    if any(tag in line for tag in D1_ERRORS + CRASHES) and len(acc["errors"]) < ERR_CAP:
        acc["errors"].append(line.strip()[:LINE_CAP])


def _tally_evals(acc: dict) -> None:
    tasks = acc["tasks"]
    if not tasks:
        return
    acc["quality"]["eval"] = {"pass": sum(1 for t in tasks if t.get("pass") == 1), "total": len(tasks)}
    acc["speed"]["eval_ms"] = sum(t.get("ms", 0) for t in tasks)


def parse_logcat(text: str) -> dict:
    acc: dict = {"quality": {}, "speed": {}, "tasks": [], "errors": []}
    for line in text.splitlines():
        _log_line(line, acc)
    _tally_evals(acc)
    if acc["errors"]:
        acc["quality"]["errors"] = acc["errors"]
    return {"quality": acc["quality"], "speed": acc["speed"]}


def _instrument_cmd(cls: str, model: str, extra: list[str] | None) -> list[str]:
    am = ["shell", "am", "instrument", "-w", "-e", "class", cls, "-e", "model", model]
    for item in extra or []:
        k, _, v = item.partition("=")
        am += ["-e", k, v]
    return am + [RUNNER]


def _sampled_run(adb_bin: str, port: str | None, am: list[str], interval: float):
    """Run the instrument command and sample the device until it exits."""
    samples: list[dict] = []
    t0 = time.monotonic()
    proc = subprocess.Popen(
        [adb_bin, *am], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=adb_env(port)
    )
    while proc.poll() is None:
        s = sample(adb_bin, port)
        s["t"] = round(time.monotonic() - t0, 2)
        samples.append(s)
        time.sleep(interval)
    out = proc.communicate()[0]
    return proc.returncode, out, samples, time.monotonic() - t0


def cmd_run(args: argparse.Namespace) -> int:
    adb_bin = adb_path(args.adb)
    cls = args.cls if "." in args.cls else APP + "." + args.cls
    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    props = adb(
        adb_bin, args.port, "shell",
        "getprop ro.soc.model; getprop ro.build.version.release; grep MemTotal /proc/meminfo",
    )
    adb(adb_bin, args.port, "logcat", "-c")
    log_path = out_dir / (args.label + ".logcat")
    log_file = log_path.open("w")
    logcat_proc = subprocess.Popen(
        [adb_bin, "logcat", "-v", "time", "-s", "GetoPerf", "GetoD1", "GetoEval", "GetoUiBench", "geto"],
        stdout=log_file, stderr=subprocess.STDOUT, env=adb_env(args.port),
    )
    base = sample(adb_bin, args.port)
    base["t"] = 0.0
    am = _instrument_cmd(cls, args.model, args.arg)
    started = dt.datetime.now().isoformat(timespec="seconds")
    code, out, samples, duration = _sampled_run(adb_bin, args.port, am, args.interval)
    logcat_proc.terminate()
    logcat_proc.wait(timeout=10)
    log_file.close()
    parsed = parse_logcat(log_path.read_text() + "\n" + out)
    summary = summarise([base, *samples])
    record = {
        "label": args.label,
        "class": cls,
        "model": args.model,
        "args": args.arg or [],
        "started": started,
        "duration_s": round(duration, 1),
        "exit_code": code,
        "device_info": {"props": props.strip().splitlines()},
        "quality": parsed["quality"],
        "speed": parsed["speed"],
        "memory": summary["memory"],
        "battery": summary["battery"],
        "thermal": summary["thermal"],
        "samples": len(samples) + 1,
        "instrument_tail": out.strip()[-1500:],
    }
    (out_dir / (args.label + ".json")).write_text(json.dumps(record, indent=2))
    keep = ("label", "duration_s", "exit_code", "quality", "speed", "memory", "battery", "thermal")
    print(json.dumps({k: record[k] for k in keep}, indent=2))
    return 0


def qcell(r: dict) -> str:
    q = r.get("quality", {})
    if "eval" in q:
        return "eval %d/%d" % (q["eval"]["pass"], q["eval"]["total"])
    if "ubench" in q:
        u = q["ubench"]
        return "ubench task %d: %d calls, %d files, %d rounds, %d ms" % (
            u["task"], u["calls"], u["files"], u["rounds"], u["ms"])
    if "d1" in q:
        d = q["d1"]
        return "typeAcc %.3f hit %.3f scroll %.3f" % (d.get("typeAcc", 0), d.get("hit", 0), d.get("scroll", 0))
    return "n/a"


def scell(r: dict) -> str:
    s = r.get("speed", {})
    if "perf" in s:
        p = s["perf"]
        return f"{p.get('decodeTps', 'n/a')} tok/s, TTFT {p.get('ttftMs', 'n/a')} ms, total {p.get('totalMs', 'n/a')} ms"
    if "gens" in s and s["gens"]:
        g = s["gens"]
        tps = sorted(x.get("decodeTps", 0) for x in g)
        ttft = [x.get("ttftMs", 0) for x in g]
        total = sum(x.get("totalMs", 0) for x in g) / 1000.0
        toks = sum(x.get("tokens", 0) for x in g)
        med = tps[len(tps) // 2]
        return ("%d gens, %d tok, %.2f tok/s median, TTFT %.0f-%.0f ms, %.1f s" %
                (len(g), toks, med, min(ttft), max(ttft), total))
    if "d1" in s:
        d = s["d1"]
        return f"{d.get('msPer', 'n/a')} ms/decision, prefill {d.get('prefillMs', 'n/a')} ms, {int(d.get('promptTokens', 0))} tokens"
    return "n/a"


def mcell(r: dict) -> str:
    m = r.get("memory", {})
    return f"peak RSS {m.get('peak_rss_mb')} MB, HWM {m.get('peak_hwm_mb')} MB, free {m.get('min_mem_available_mb')} MB"


def bcell(r: dict) -> str:
    b = r.get("battery", {})
    return f"{b.get('power_mean_w')} W mean, {b.get('energy_j')} J, {b.get('energy_mwh')} mWh, charge {b.get('charge_delta_mah')} mAh"


def tcell(r: dict) -> str:
    th = r.get("thermal", {})
    if not th:
        return "n/a"
    peak = max(th.items(), key=lambda kv: kv[1]["peak"])
    parts = [f"{g} {v['peak']:.1f}" for g, v in sorted(th.items(), key=lambda kv: -kv[1]["peak"])[:3]]
    return f"peak {peak[1]['peak']:.1f} C ({peak[1]['peak_zone']}), " + ", ".join(parts)


LOOKAHEAD_COUNT_KEYS = ("steps", "committed", "drafts", "accepted", "rejected", "rowsSpent")
LOOKAHEAD_MS_KEYS = (
    "msLookup",
    "msBatch",
    "msLogits",
    "msRollback",
    "msPrefill",
    "msHead",
    "msHidden",
    "msSetup",
)
LOOKAHEAD_HEADER = (
    "| run | mode/k | " + " | ".join(LOOKAHEAD_COUNT_KEYS) + " | "
    + "/".join(LOOKAHEAD_MS_KEYS) + " | entries | tableBytes |",
    "| --- | --- | " + " | ".join("---:" for _ in LOOKAHEAD_COUNT_KEYS) + " | --- | ---: | ---: |",
)
PROBE_HEADER = (
    "| run | mode | k | lookahead | tokens | promptTokens | ms | ttftMs | decodeTps |",
    "| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |",
)


def _lookahead_totals(records: list[dict]) -> dict[str, float]:
    keys = LOOKAHEAD_COUNT_KEYS + LOOKAHEAD_MS_KEYS + ("entries", "tableBytes")
    out = {k: sum(x.get(k, 0) for x in records) for k in keys}
    out["entries"] = max((x.get("entries", 0) for x in records), default=0)
    out["tableBytes"] = max((x.get("tableBytes", 0) for x in records), default=0)
    return out


def _lookahead_row(label: str, records: list[dict]) -> str:
    totals = _lookahead_totals(records)
    modes = sorted({f"{x.get('mode', 0)}/k{x.get('k', 0)}" for x in records})
    counts = [str(totals[k]) for k in LOOKAHEAD_COUNT_KEYS]
    ms = "/".join(f"{totals[k]:.0f}" for k in LOOKAHEAD_MS_KEYS)
    tail = f"{totals['entries']} | {totals['tableBytes']}"
    return f"| {label} | {','.join(modes)} | " + " | ".join(counts) + f" | {ms} | {tail} |"


def _lookahead_rows(runs: list[dict]) -> list[str]:
    rows = [
        _lookahead_row(r["label"], r.get("speed", {}).get("lookaheads", []))
        for r in runs
        if r.get("speed", {}).get("lookaheads")
    ]
    if not rows:
        return []
    return ["", "## Lookahead replay", "", *LOOKAHEAD_HEADER, *rows]


def _probe_row(label: str, probe: dict) -> str:
    return (
        f"| {label} | {probe.get('mode', 'n/a')} | {probe.get('k', 0)} | {probe.get('lookahead', 0)} | "
        f"{probe.get('tokens', 0)} | {probe.get('promptTokens', 0)} | {probe.get('ms', 0)} | "
        f"{probe.get('ttftMs', 0):.1f} | {probe.get('decodeTps', 0):.2f} |"
    )


def _probe_rows(runs: list[dict]) -> list[str]:
    rows = []
    for r in runs:
        for probe in r.get("speed", {}).get("probes", []):
            rows.append(_probe_row(r["label"], probe))
    if not rows:
        return []
    return ["", "## Fixed-context probes", "", *PROBE_HEADER, *rows]


def _report_sections(runs: list[dict]) -> list[str]:
    lines = ["# Benchmark report", ""]
    info = runs[0].get("device_info", {}).get("props", [])
    if info:
        lines += ["Device: " + " | ".join(x.strip() for x in info), ""]
    lines += ["## Model quality", "", "| run | class | quality |", "| --- | --- | --- |"]
    lines += [f"| {r['label']} | {r['class'].rsplit('.', 1)[-1]} | {qcell(r)} |" for r in runs]
    lines += ["", "## Speed and memory", "", "| run | speed | memory |", "| --- | --- | --- |"]
    lines += [f"| {r['label']} | {scell(r)} | {mcell(r)} |" for r in runs]
    lines += ["", "## Battery and energy", "", "| run | duration s | battery |", "| --- | ---: | --- |"]
    lines += [f"| {r['label']} | {r.get('duration_s')} | {bcell(r)} |" for r in runs]
    lines += ["", "## Thermal behavior", "", "| run | peak | top zones |", "| --- | ---: | --- |"]
    for r in runs:
        th = r.get("thermal", {})
        peak = max((v["peak"] for v in th.values()), default=0)
        zones = ", ".join(f"{g} {v['peak']:.1f}" for g, v in sorted(th.items(), key=lambda kv: -kv[1]["peak"])[:4])
        lines.append(f"| {r['label']} | {peak:.1f} C | {zones} |")
    lines += _lookahead_rows(runs)
    lines += _probe_rows(runs)
    lines += ["", "## Aggregate", "", "| run | quality | speed | memory | energy | thermal |", "| --- | --- | --- | --- | --- | --- |"]
    for r in runs:
        lines.append(f"| {r['label']} | {qcell(r)} | {scell(r)} | {mcell(r)} | {bcell(r)} | {tcell(r)} |")
    lines.append("")
    return lines


def cmd_report(args: argparse.Namespace) -> int:
    out_dir = Path(args.dir)
    runs = [json.loads(p.read_text()) for p in sorted(out_dir.glob("*.json"))]
    if not runs:
        print("no run json found in", out_dir)
        return 1
    text = "\n".join(_report_sections(runs))
    (out_dir / "report.md").write_text(text)
    print(text)
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    sub = ap.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run")
    r.add_argument("--label", required=True)
    r.add_argument("--class", dest="cls", required=True)
    r.add_argument("--model", required=True)
    r.add_argument("--out", required=True)
    r.add_argument("--arg", action="append", metavar="KEY=VALUE")
    r.add_argument("--interval", type=float, default=2.0)
    r.add_argument("--port", default=os.environ.get("ANDROID_ADB_SERVER_PORT", "5038"))
    r.add_argument("--adb", default=None)
    r.set_defaults(func=cmd_run)
    p = sub.add_parser("report")
    p.add_argument("dir")
    p.set_defaults(func=cmd_report)
    args = ap.parse_args()
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
