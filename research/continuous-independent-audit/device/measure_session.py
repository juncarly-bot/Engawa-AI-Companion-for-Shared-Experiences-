#!/usr/bin/env python3
"""Read-only Motorola edge 40 session sampler for the Engawa device QA protocol.

Collects periodic, non-personal telemetry with `adb shell dumpsys ...` only:
battery level/temperature/voltage/current, thermal status, Engawa process PSS/RSS,
gfxinfo frame/jank counters and percentiles, CPU load, focus window and screen wake state.
It never takes screenshots, reads UI text, pulls app databases, writes settings or
changes device state. Run it from a PC while the tester performs a scripted session
(see DEVICE_TEST_PROTOCOL.md).

Usage (example):
  python -X utf8 device/measure_session.py --serial ZY22XXXXXX --duration-min 30 \
      --interval-s 30 --package dev.muse.plus --label anime-30min \
      --out runs/edge40-anime-30min.csv

Stop early with Ctrl+C; partial samples and a summary JSON are still written.
"""
from __future__ import annotations

import argparse
import csv
import json
import os
import re
import signal
import subprocess
import sys
import time
from datetime import datetime

FIELDS = [
    "time_iso", "elapsed_s", "battery_level_pct", "battery_temp_c", "battery_voltage_mv",
    "battery_current_ua", "battery_status", "thermal_status", "wakefulness", "focus",
    "engawa_pss_kb", "engawa_rss_kb", "engawa_cpu_pct", "cpu_load1", "gfx_total_frames",
    "gfx_janky_frames", "gfx_janky_pct", "gfx_p50_ms", "gfx_p90_ms", "gfx_p95_ms", "gfx_p99_ms",
    "notes",
]


def adb(adb_path: str, serial: str, args: list[str], timeout: float = 20.0) -> str:
    cmd = [adb_path, "-s", serial] + args
    try:
        proc = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              text=True, encoding="utf-8", errors="replace", timeout=timeout)
        return proc.stdout or ""
    except (OSError, subprocess.TimeoutExpired) as error:
        return f"__ADB_ERROR__ {error}"


def shell(adb_path: str, serial: str, command: str) -> str:
    return adb(adb_path, serial, ["shell", command])


def first_int(pattern: str, text: str, group: int = 1):
    match = re.search(pattern, text, re.M)
    return int(match.group(group)) if match else ""


def first_float(pattern: str, text: str, group: int = 1):
    match = re.search(pattern, text, re.M)
    return float(match.group(group)) if match else ""


def parse_battery(text: str) -> dict:
    return {
        "battery_level_pct": first_int(r"\blevel:\s*(\d+)", text),
        "battery_temp_c": round(first_int(r"\btemperature:\s*(-?\d+)", text) / 10.0, 1)
        if first_int(r"\btemperature:\s*(-?\d+)", text) != "" else "",
        "battery_voltage_mv": first_int(r"\bvoltage:\s*(\d+)", text),
        "battery_current_ua": first_int(r"\bcurrent now:\s*(-?\d+)", text),
        "battery_status": first_int(r"\bstatus:\s*(\d+)", text),
    }


def parse_thermal(text: str):
    for pattern in (r"Thermal Status:\s*(\d+)", r"mThermalStatus[=:]\s*(\d+)",
                    r"thermal status[=:]\s*(\d+)", r"Thermal Status internal:\s*(\d+)"):
        value = first_int(pattern, text)
        if value != "":
            return value
    return ""


def parse_meminfo(text: str, package: str) -> dict:
    pss = first_int(r"^\s*TOTAL\s+(\d+)\s", text)
    if pss == "":
        pss = first_int(r"TOTAL PSS:\s*(\d+)", text)
    rss = first_int(r"TOTAL RSS:\s*(\d+)", text)
    return {"engawa_pss_kb": pss, "engawa_rss_kb": rss}


def parse_focus(text: str) -> str:
    match = re.search(r"mCurrentFocus=([^\n\r]+)", text)
    if not match:
        match = re.search(r"mFocusedApp=([^\n\r]+)", text)
    if not match:
        return ""
    return re.sub(r"\s+", " ", match.group(1)).strip().strip('"')[:160]


def parse_wakefulness(text: str) -> str:
    match = re.search(r"mWakefulness=([A-Za-z]+)", text)
    return match.group(1) if match else ""


def parse_gfx(text: str) -> dict:
    total = first_int(r"Total frames rendered:\s*(\d+)", text)
    janky = first_int(r"Janky frames:\s*(\d+)", text)
    pct = first_float(r"Janky frames \(([0-9.]+)%\)", text)
    if pct == "":
        match = re.search(r"Janky frames:\s*\d+\s*\(([0-9.]+)%\)", text)
        if match:
            pct = float(match.group(1))
    if pct == "" and total not in ("", 0) and janky != "":
        pct = round(100.0 * janky / total, 2)
    out = {
        "gfx_total_frames": total, "gfx_janky_frames": janky, "gfx_janky_pct": pct,
        "gfx_p50_ms": first_float(r"50th percentile:\s*(\d+)ms", text),
        "gfx_p90_ms": first_float(r"90th percentile:\s*(\d+)ms", text),
        "gfx_p95_ms": first_float(r"95th percentile:\s*(\d+)ms", text),
        "gfx_p99_ms": first_float(r"99th percentile:\s*(\d+)ms", text),
    }
    return out


def parse_cpu(text: str, package: str):
    load = ""
    first = text.strip().split()
    if first:
        load = first[0]
    cpu_pct = ""
    for line in text.splitlines():
        if package in line:
            match = re.search(r"([0-9.]+)%", line)
            if match:
                cpu_pct = float(match.group(1))
            break
    return {"cpu_load1": load, "engawa_cpu_pct": cpu_pct}


def take_sample(adb_path: str, serial: str, package: str, elapsed: float, notes: str) -> dict:
    battery_text = shell(adb_path, serial, "dumpsys battery")
    thermal_text = shell(adb_path, serial, "dumpsys thermalservice")
    mem_text = shell(adb_path, serial, "dumpsys meminfo " + package)
    gfx_text = shell(adb_path, serial, "dumpsys gfxinfo " + package)
    window_text = shell(adb_path, serial, "dumpsys window")
    power_text = shell(adb_path, serial, "dumpsys power")
    cpu_text = shell(adb_path, serial, "dumpsys cpuinfo")
    load_text = shell(adb_path, serial, "cat /proc/loadavg")
    row = {field: "" for field in FIELDS}
    row["time_iso"] = datetime.now().astimezone().isoformat(timespec="seconds")
    row["elapsed_s"] = round(elapsed, 1)
    row["notes"] = notes
    row.update(parse_battery(battery_text))
    row["thermal_status"] = parse_thermal(thermal_text)
    row.update(parse_meminfo(mem_text, package))
    row.update(parse_gfx(gfx_text))
    row["focus"] = parse_focus(window_text)
    row["wakefulness"] = parse_wakefulness(power_text)
    row.update(parse_cpu(cpu_text, package))
    if load_text and not load_text.startswith("__ADB_ERROR__"):
        row["cpu_load1"] = load_text.strip().split()[0] if load_text.strip() else row["cpu_load1"]
    return row


def to_number(value):
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def summarize(rows: list[dict], label: str, package: str) -> dict:
    def values(key):
        return [v for v in (to_number(r.get(key)) for r in rows) if v is not None]

    out = {"label": label, "package": package, "samples": len(rows)}
    if not rows:
        return out
    for key in ("battery_level_pct", "battery_temp_c", "thermal_status", "engawa_pss_kb",
                "engawa_rss_kb", "gfx_total_frames", "gfx_janky_frames"):
        vals = values(key)
        if vals:
            out[key] = {"start": vals[0], "end": vals[-1], "min": min(vals), "max": max(vals),
                        "avg": round(sum(vals) / len(vals), 3)}
    if out.get("battery_level_pct"):
        out["battery_drop_pct"] = round(out["battery_level_pct"]["start"] - out["battery_level_pct"]["end"], 1)
    if out.get("gfx_total_frames"):
        out["frames_delta"] = int(out["gfx_total_frames"]["end"] - out["gfx_total_frames"]["start"])
    if out.get("gfx_janky_frames"):
        out["janky_frames_delta"] = int(out["gfx_janky_frames"]["end"] - out["gfx_janky_frames"]["start"])
    out["thermal_status_max"] = max(values("thermal_status")) if values("thermal_status") else None
    out["focus_seen"] = sorted({r.get("focus", "") for r in rows if r.get("focus")})
    return out


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--serial", required=True, help="target device serial (adb devices); never guessed")
    parser.add_argument("--duration-min", type=float, required=True, help="session length in minutes (e.g. 30, 60, 120)")
    parser.add_argument("--interval-s", type=float, default=30.0, help="sampling interval in seconds (default 30)")
    parser.add_argument("--package", default="dev.muse.plus", help="Engawa package name (default dev.muse.plus)")
    parser.add_argument("--label", default="session", help="session label written into the summary")
    parser.add_argument("--out", required=True, help="output CSV path")
    parser.add_argument("--adb", default="adb", help="adb executable (default: adb on PATH)")
    parser.add_argument("--notes", default="", help="optional note attached to every sample")
    args = parser.parse_args()

    out_path = os.path.abspath(args.out)
    os.makedirs(os.path.dirname(out_path) or ".", exist_ok=True)
    state = adb(args.adb, args.serial, ["get-state"]).strip()
    if state != "device":
        print(f"error: target {args.serial!r} not available (adb get-state={state!r}); "
              "pass --serial from `adb devices`", file=sys.stderr)
        return 2

    rows: list[dict] = []
    stop = {"now": False}

    def ask_stop(_signum, _frame):
        stop["now"] = True

    try:
        signal.signal(signal.SIGINT, ask_stop)
    except Exception:
        pass

    started = time.monotonic()
    end_at = started + max(0.1, args.duration_min) * 60.0
    interval = max(1.0, args.interval_s)
    try:
        with open(out_path, "w", encoding="utf-8", newline="") as fh:
            writer = csv.DictWriter(fh, fieldnames=FIELDS)
            writer.writeheader()
            while True:
                now = time.monotonic()
                row = take_sample(args.adb, args.serial, args.package, now - started, args.notes)
                writer.writerow(row)
                rows.append(row)
                fh.flush()
                if stop["now"] or now >= end_at:
                    break
                time.sleep(min(interval, max(0.0, end_at - time.monotonic())))
    except KeyboardInterrupt:
        pass
    finally:
        summary = summarize(rows, args.label, args.package)
        summary_path = out_path + ".summary.json"
        with open(summary_path, "w", encoding="utf-8") as fh:
            json.dump(summary, fh, ensure_ascii=False, indent=2)
        print(json.dumps(summary, ensure_ascii=False, indent=2))
        print(f"wrote {out_path} ({len(rows)} samples) and {summary_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
