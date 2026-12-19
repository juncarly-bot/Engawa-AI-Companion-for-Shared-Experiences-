#!/usr/bin/env python3
"""Visualization CLI: renders a self-contained HTML/SVG snapshot (timeline, scene graph, beliefs,
causal candidates, forecasts, foreshadow questions, deliberation candidates, calibration/metrics)."""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from dwb.calibration import Calibrator
from dwb.engine import WorldModelEngine
from dwb.schema import event_from_dict, from_narrative_event
from dwb.viz import render_html


def load_calibrators(path: Path) -> dict[str, Calibrator] | None:
    if not path.exists():
        return None
    d = json.loads(path.read_text(encoding="utf-8"))
    return {k: Calibrator.from_dict(v) for k, v in d.items()}


def make_engine(variant: str, cals: dict[str, Calibrator] | None, *, origins: tuple[str, ...] = ()) -> WorldModelEngine:
    eng = WorldModelEngine(variant, auto_extract_origins=origins)
    if cals and variant in ("calibrated", "full"):
        eng.set_calibrators(state=cals.get("state"), causal=cals.get("causal"), prediction=cals.get("prediction"))
    return eng


def render_snapshot(snap: dict[str, Any], out: Path, title: str, metrics: dict[str, Any] | None = None,
                    calibration: dict[str, Any] | None = None) -> None:
    out.parent.mkdir(parents=True, exist_ok=True)
    html_doc = render_html(snap, title=title, metrics=metrics, calibration=calibration)
    out.write_text(html_doc, encoding="utf-8", newline="\n")
    print(f"wrote {out} ({len(html_doc.encode('utf-8'))} bytes)")


def cmd_synth(args: argparse.Namespace) -> None:
    scs = [json.loads(l) for l in open(ROOT / "data" / "synth" / f"synth_{args.split}.jsonl", encoding="utf-8") if l.strip()]
    sc = scs[args.index]
    cals = load_calibrators(ROOT / "results" / "calibrators_synth.json")
    eng = make_engine(args.variant, cals)
    evs = sorted((event_from_dict(e) for e in sc["events"]), key=lambda e: e.key())
    now = args.now_ms
    for ev in evs:
        if ev.available_time <= now:
            eng.ingest(ev)
    snap = eng.snapshot(now)
    summary_path = ROOT / "results" / f"synth_summary_{args.split}.json"
    metrics = None; cal = None
    if summary_path.exists():
        all_s = json.loads(summary_path.read_text(encoding="utf-8"))
        if isinstance(all_s, dict) and "full" in all_s:
            cal = all_s[args.variant if args.variant in all_s else "full"].get("calibration")
            if args.index == 0 or True:
                metrics = all_s
    render_snapshot(snap, Path(args.out), f"Synthetic world snapshot — {sc['scenario_id']} ({sc['genre']})", metrics=metrics, calibration=cal)


def cmd_aozora(args: argparse.Namespace) -> None:
    work = json.loads((ROOT / "data" / "aozora" / f"{args.work_id}.json").read_text(encoding="utf-8"))
    cals = load_calibrators(ROOT / "results" / "calibrators_synth.json")
    eng = make_engine(args.variant, cals)
    evs = sorted((event_from_dict(e) for e in work["events"]), key=lambda e: e.key())
    now = max((e.available_time for e in evs), default=0)
    for ev in evs:
        eng.ingest(ev)
    out = Path(args.out or ROOT / "docs" / f"demo_aozora_{args.work_id}.html")
    render_snapshot(eng.snapshot(now), out, f"Aozora Bunko annotation — {work['title']} ({work['author']}, {work['genre']})")


def cmd_longvideo(args: argparse.Namespace) -> None:
    p = ROOT / "data" / "long_video" / args.file
    raw = [json.loads(l) for l in open(p, encoding="utf-8") if l.strip()]
    cals = load_calibrators(ROOT / "results" / "calibrators_synth.json")
    eng = make_engine(args.variant, cals, origins=("long_video",))
    evs = sorted((from_narrative_event(e) for e in raw), key=lambda e: e.key())
    for ev in evs:
        eng.ingest(ev)
    now = max((e.available_time for e in evs), default=0)
    out = Path(args.out or ROOT / "docs" / "demo_longvideo.html")
    render_snapshot(eng.snapshot(now), out, f"Long-video teacher events — {args.file} (variant={args.variant})")


def cmd_snapshot(args: argparse.Namespace) -> None:
    p = Path(args.snapshot)
    snap = json.loads(p.read_text(encoding="utf-8"))
    render_snapshot(snap, Path(args.out), args.title or f"World snapshot — {p.name}")


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    sub = ap.add_subparsers(dest="cmd")
    d = sub.add_parser("demo", help="generate the three committed demo HTML files")
    d.add_argument("--variant", default="full")
    d.add_argument("--synth-index", type=int, default=4)
    d.add_argument("--now-ms", type=int, default=400000)
    s = sub.add_parser("synth", help="render a synthetic scenario snapshot")
    s.add_argument("--split", default="test", choices=["dev", "test"])
    s.add_argument("--index", type=int, default=4)
    s.add_argument("--variant", default="full")
    s.add_argument("--now-ms", type=int, default=400000)
    s.add_argument("--out", required=True)
    a = sub.add_parser("aozora")
    a.add_argument("--work-id", default="yabu_no_naka")
    a.add_argument("--variant", default="full")
    a.add_argument("--out", default="")
    lv = sub.add_parser("longvideo")
    lv.add_argument("--file", default="dev_30min_night_of_the_living_dead__chunked.narrative.jsonl")
    lv.add_argument("--variant", default="full")
    lv.add_argument("--out", default="")
    sn = sub.add_parser("snapshot")
    sn.add_argument("--snapshot", required=True)
    sn.add_argument("--out", required=True)
    sn.add_argument("--title", default="")
    args = ap.parse_args()
    if args.cmd == "demo":
        docs = ROOT / "docs"; docs.mkdir(exist_ok=True)
        # synth
        ns = argparse.Namespace(split="test", index=args.synth_index, variant=args.variant, now_ms=args.now_ms, out=str(docs / "demo_synth.html"))
        cmd_synth(ns)
        # long video
        cmd_longvideo(argparse.Namespace(file="dev_30min_night_of_the_living_dead__chunked.narrative.jsonl", variant=args.variant, out=str(docs / "demo_longvideo.html")))
        # aozora (yabu no naka shows conflicting testimonies + held judgement)
        cmd_aozora(argparse.Namespace(work_id="yabu_no_naka", variant=args.variant, out=str(docs / "demo_aozora.html")))
        return 0
    if args.cmd == "synth":
        cmd_synth(args); return 0
    if args.cmd == "aozora":
        cmd_aozora(args); return 0
    if args.cmd == "longvideo":
        cmd_longvideo(args); return 0
    if args.cmd == "snapshot":
        cmd_snapshot(args); return 0
    ap.print_help(); return 0


if __name__ == "__main__":
    raise SystemExit(main())
