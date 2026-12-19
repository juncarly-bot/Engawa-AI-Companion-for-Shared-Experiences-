#!/usr/bin/env python3
"""Turn one or more measure_session.py CSV files into a Markdown report table.

Read-only, standard library only. Missing/blank cells are reported as 'n/a' (never zero).
Values are the raw measured samples from the device; this script does not estimate missing data.

Usage:
  python -X utf8 device/summarize_session.py runs/*.csv
  python -X utf8 device/summarize_session.py --json-out runs/summary.json runs/*.csv
"""
from __future__ import annotations

import argparse
import csv
import glob
import json
import os
import sys


def num(value):
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def stats(rows, key):
    values = [v for v in (num(r.get(key)) for r in rows) if v is not None]
    if not values:
        return None
    return {"start": values[0], "end": values[-1], "min": min(values), "max": max(values),
            "avg": sum(values) / len(values)}


def fmt(value, digits=1):
    if value is None:
        return "n/a"
    if isinstance(value, int):
        return str(value)
    return f"{value:.{digits}f}"


def summarize(path: str) -> dict:
    with open(path, encoding="utf-8", newline="") as fh:
        rows = list(csv.DictReader(fh))
    label = os.path.basename(path)
    summary_path = path + ".summary.json"
    if os.path.exists(summary_path):
        try:
            label = json.load(open(summary_path, encoding="utf-8")).get("label", label)
        except Exception:
            pass
    out = {"file": os.path.basename(path), "label": label, "samples": len(rows)}
    for key in ("battery_level_pct", "battery_temp_c", "thermal_status", "engawa_pss_kb",
                "engawa_rss_kb", "engawa_cpu_pct", "cpu_load1", "gfx_total_frames",
                "gfx_janky_frames", "gfx_p50_ms", "gfx_p90_ms", "gfx_p95_ms", "gfx_p99_ms"):
        out[key] = stats(rows, key)
    level = out["battery_level_pct"]
    out["battery_drop_pct"] = (level["start"] - level["end"]) if level else None
    temp = out["battery_temp_c"]
    out["battery_temp_max"] = temp["max"] if temp else None
    pss = out["engawa_pss_kb"]
    out["pss_max_mb"] = (pss["max"] / 1024.0) if pss else None
    frames = out["gfx_total_frames"]
    out["frames_delta"] = (frames["end"] - frames["start"]) if frames else None
    jank = out["gfx_janky_frames"]
    out["janky_delta"] = (jank["end"] - jank["start"]) if jank else None
    out["thermal_max"] = out["thermal_status"]["max"] if out["thermal_status"] else None
    out["focus_seen"] = sorted({r.get("focus", "") for r in rows if r.get("focus")})
    return out


def markdown(summaries: list[dict]) -> str:
    lines = [
        "| Session | Samples | Battery start→end (%) | Drop (%) | Battery temp max (°C) | Thermal max (0-6) | Engawa PSS max (MB) | Frames Δ | Janky Δ | p90/p95/p99 frame (ms, end) |",
        "| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |",
    ]
    for s in summaries:
        lvl = s.get("battery_level_pct")
        p90 = s.get("gfx_p90_ms")
        p95 = s.get("gfx_p95_ms")
        p99 = s.get("gfx_p99_ms")
        lines.append(
            f"| {s['label']} | {s['samples']} | "
            f"{fmt(lvl['start'] if lvl else None, 0)}→{fmt(lvl['end'] if lvl else None, 0)} | "
            f"{fmt(s.get('battery_drop_pct'))} | {fmt(s.get('battery_temp_max'))} | "
            f"{fmt(s.get('thermal_max'), 0)} | {fmt(s.get('pss_max_mb'))} | "
            f"{fmt(s.get('frames_delta'), 0)} | {fmt(s.get('janky_delta'), 0)} | "
            f"{fmt(p90['end'] if p90 else None, 0)}/{fmt(p95['end'] if p95 else None, 0)}/{fmt(p99['end'] if p99 else None, 0)} |"
        )
    lines.append("")
    lines.append("Notes: battery drop and frame/jank deltas are differences between the first and last sample; "
                 "PSS max is the maximum Engawa process total PSS sampled; 'n/a' means the device/adb output did not "
                 "provide that field (not zero). gfxinfo counters may exclude some overlay windows on some builds; "
                 "record that limitation alongside the run.")
    return "\n".join(lines) + "\n"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("csv", nargs="+", help="measure_session.py CSV file(s) (globs are expanded by the shell)")
    parser.add_argument("--json-out", help="optional path to write the full JSON summaries")
    args = parser.parse_args()
    paths = []
    for pattern in args.csv:
        matches = sorted(glob.glob(pattern))
        paths.extend(matches if matches else [pattern])
    summaries = []
    for path in paths:
        if not os.path.isfile(path):
            print(f"missing: {path}", file=sys.stderr)
            continue
        summaries.append(summarize(path))
    if not summaries:
        print("no readable CSV files", file=sys.stderr)
        return 2
    print(markdown(summaries))
    if args.json_out:
        with open(args.json_out, "w", encoding="utf-8") as fh:
            json.dump(summaries, fh, ensure_ascii=False, indent=2)
    return 0


if __name__ == "__main__":
    sys.exit(main())
