"""Run the virtual-time replay matrix and write JSON / CSV / Markdown summaries.

Evidence class: deterministic simulation with an analytical cost model.
Not a device or emulator measurement.
"""
from __future__ import annotations

import csv
import json
import os
import statistics
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(os.path.dirname(HERE), "results")
sys.path.insert(0, HERE)

import runtime_replay as rr  # noqa: E402

BUNDLES = ["baseline", "A_a11y_turbo", "B_render", "C_thermal_ocr", "D_audio_lifecycle", "ALL"]

KEY_METRICS = [
    "captures", "ocr_calls", "ocr_skips", "a11y_schedule_calls", "observe_wakes",
    "mascot_draws", "expression_ticks", "overlay_invalidations", "main_wakeups",
    "sensor_reads", "light_scans", "tree_scans", "notification_updates",
    "audio_blocks", "audio_block_allocs", "vad_windows", "vad_bypassed_blocks",
    "yamnet_inferences", "asr_decodes", "asr_offers", "asr_drops_power",
    "asr_drops_thermal", "engine_loads", "engine_reused", "audio_sessions",
    "jpeg_calls", "important_total", "important_detected",
    "important_total_thermal", "important_detected_thermal",
    "bitmap_mb", "audio_block_mb", "yamnet_mb", "phrase_mb", "jpeg_mb",
    "alloc_mb_total", "proxy_index", "tier_FULL", "tier_LIGHT", "tier_MODERATE",
    "tier_SEVERE", "screen_off_ticks", "process_restarts", "permission_revocations",
    "record_revocations", "app_switches", "renders_rebuild", "daily_ticks",
]


def pct(new: float, base: float) -> float | None:
    if base in (0, 0.0):
        return None
    return (new - base) / base * 100.0


def main():
    os.makedirs(OUT, exist_ok=True)
    jobs = []
    for profile in ("game", "video", "study", "idle"):
        for minutes in (30, 60, 120):
            jobs.append((profile, minutes, f"{profile}_{minutes}m"))
    for minutes in (30, 60):
        jobs.append(("thermal_ramp", minutes, f"thermal_ramp_{minutes}m"))
    jobs.append(("mixed_8h", 480, "mixed_8h"))
    # also a long single-activity 8 h replay for game & study (pure endurance)
    for profile in ("game", "study"):
        jobs.append((profile, 480, f"{profile}_8h"))

    results = {}
    rows = []
    t_start = time.time()
    for profile, minutes, label in jobs:
        scenario = rr.build_scenario(profile, minutes)
        for bundle in BUNDLES:
            t0 = time.time()
            m = rr.simulate(scenario, bundle)
            elapsed = time.time() - t0
            key = f"{label}::{bundle}"
            m = {k: (round(v, 4) if isinstance(v, float) else v) for k, v in m.items()}
            m["_sim_seconds"] = round(elapsed, 3)
            results[key] = m
            row = {"scenario": label, "profile": profile, "minutes": minutes, "bundle": bundle}
            for k in KEY_METRICS:
                row[k] = m.get(k, 0)
            if m.get("important_total", 0) > 0:
                row["important_detect_pct"] = round(100.0 * m["important_detected"] / m["important_total"], 2)
            else:
                row["important_detect_pct"] = None
            rows.append(row)
        print(f"ran {label} ({len(BUNDLES)} bundles) elapsed={time.time() - t_start:.1f}s", flush=True)

    # ---- seed sensitivity for important-event detection (30 min, 5 seeds) ----
    seed_runs = {}
    for profile in ("game", "video", "thermal_ramp"):
        for bundle in ("baseline", "A_a11y_turbo", "ALL"):
            det = []
            cap = []
            proxy = []
            for seed in (1, 2, 3, 4, 5):
                sc = rr.build_scenario(profile, 30, seed=20261219 + seed * 7919)
                m = rr.simulate(sc, bundle)
                det.append(round(100.0 * m["important_detected"] / max(1.0, m["important_total"]), 2))
                cap.append(m["captures"])
                proxy.append(round(m["proxy_index"], 1))
            seed_runs[f"{profile}::{bundle}"] = {
                "detect_pct": det, "detect_mean": round(statistics.mean(det), 2),
                "detect_min": min(det), "detect_max": max(det),
                "captures": cap, "captures_mean": round(statistics.mean(cap), 1),
                "proxy_mean": round(statistics.mean(proxy), 1),
            }

    with open(os.path.join(OUT, "replay_results.json"), "w", encoding="utf-8") as f:
        json.dump({"evidence_class": "deterministic_simulation", "results": results,
                   "seed_sensitivity": seed_runs}, f, ensure_ascii=False, indent=1)

    fieldnames = ["scenario", "profile", "minutes", "bundle"] + KEY_METRICS + ["important_detect_pct"]
    with open(os.path.join(OUT, "replay_results.csv"), "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fieldnames, extrasaction="ignore")
        w.writeheader()
        for r in rows:
            w.writerow(r)

    # ---- markdown summary ----
    lines = []
    lines.append("# Virtual-time replay summary (deterministic simulation, NOT device measurement)\n")
    lines.append("Evidence class: simulated replay with analytical cost model (`simulator/cost_model.py`).")
    lines.append("`proxy_index` is a relative weighted sum (baseline per scenario = 100 %), not energy in mJ.\n")
    for label in [j[2] for j in jobs if j[2] in ("game_30m", "video_30m", "study_30m", "idle_30m",
                                                 "game_120m", "video_120m", "study_120m", "idle_120m",
                                                 "thermal_ramp_60m", "mixed_8h", "game_8h", "study_8h")]:
        base = results[f"{label}::baseline"]
        lines.append(f"\n## {label}\n")
        lines.append("| bundle | captures | OCR calls | a11y sched | draws | main wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |")
        lines.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
        for b in BUNDLES:
            m = results[f"{label}::{b}"]
            det = (f"{m['important_detected']:.0f}/{m['important_total']:.0f}"
                   if m.get("important_total", 0) else "n/a (no labeled events)")
            lines.append("| {} | {:.0f} | {:.0f} | {:.0f} | {:.0f} | {:.0f} | {:.0f} | {:.0f} | {:.0f} | {:.1f} | {} | {:.1f}% |".format(
                b, m["captures"], m["ocr_calls"], m["a11y_schedule_calls"], m["mascot_draws"],
                m["main_wakeups"], m["yamnet_inferences"], m["asr_decodes"], m.get("engine_loads", 0),
                m["alloc_mb_total"], det, 100.0 * m["proxy_index"] / base["proxy_index"]))
    lines.append("\n## Seed sensitivity (30 min, 5 seeds): important-event detection %\n")
    lines.append("| scenario::bundle | mean % | min % | max % | captures mean | proxy mean |")
    lines.append("|---|---:|---:|---:|---:|---:|")
    for k, v in seed_runs.items():
        lines.append(f"| {k} | {v['detect_mean']} | {v['detect_min']} | {v['detect_max']} | {v['captures_mean']} | {v['proxy_mean']} |")
    with open(os.path.join(OUT, "summary_table.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")

    print(f"done in {time.time() - t_start:.1f}s; wrote {OUT}")


if __name__ == "__main__":
    main()
