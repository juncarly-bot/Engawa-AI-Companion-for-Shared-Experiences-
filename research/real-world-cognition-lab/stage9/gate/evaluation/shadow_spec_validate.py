#!/usr/bin/env python3
"""Validator for privacy-minimized SHADOW-mode evaluation events (no external deps)."""
from __future__ import annotations

import json
import pathlib
import re
import sys

EVAL_DIR = pathlib.Path(__file__).resolve().parent
SCHEMA_PATH = EVAL_DIR / "shadow_event_schema.json"
SESSION_RE = re.compile(r"^[a-f0-9]{16}$")

REQUIRED = {
    "schema_version", "gate_mode", "session_id", "seq", "t_bucket_5s", "activity_coarse",
    "legacy_decision", "distilled_decision", "legacy_call_api", "distilled_call_api",
    "avoided_api", "distilled_hint", "guard_triggered", "reason_category", "confidence_bin",
    "feature_presence_bits", "diagnostic_capture_level",
}
ALLOWED = REQUIRED | {"features_q"}
DECISIONS = {"IGNORE", "SILENT_EMBODIED", "SPEAK"}
HINTS = {"NONE", "ATTENTIVE_TENSE", "NOD_LISTENING", "QUIET_EMPATHY", "SURPRISE_GLANCE", "COOLDOWN_PRESENCE"}
REASONS = {
    "legacy_mode", "ignore_low_salience_or_cooldown", "silent_tense_immersion",
    "silent_media_dialogue", "silent_reading_focus", "silent_pacing_presence",
    "silent_budget_or_quiet_pref", "speak_foreshadow_payoff", "speak_prediction_outcome",
    "speak_truth_correction", "speak_salient_clear_window", "guard_duplicate_evidence",
    "guard_user_speaking", "guard_budget_or_quiet",
}
ACTIVITIES = {"video", "game", "reading", "idle", "unknown"}


def validate_event(ev: dict) -> list[str]:
    errs = []
    if not isinstance(ev, dict):
        return ["event must be a JSON object"]
    keys = set(ev.keys())
    missing = REQUIRED - keys
    extra = keys - ALLOWED
    if missing:
        errs.append(f"missing keys: {sorted(missing)}")
    if extra:
        errs.append(f"not-allowlisted keys: {sorted(extra)}")
    if ev.get("schema_version") != "engawa-shadow-v1":
        errs.append("schema_version must be engawa-shadow-v1")
    if ev.get("gate_mode") != "SHADOW":
        errs.append("gate_mode must be SHADOW")
    sid = ev.get("session_id")
    if not isinstance(sid, str) or not SESSION_RE.match(sid):
        errs.append("session_id must be 16 lowercase hex characters (random per-session)")
    for k, maxv in (("seq", 10**9), ("t_bucket_5s", 2 * 10**9), ("confidence_bin", 10), ("feature_presence_bits", 31)):
        v = ev.get(k)
        if not isinstance(v, int) or isinstance(v, bool) or not (0 <= v <= maxv):
            errs.append(f"{k} must be int in [0,{maxv}]")
    if ev.get("activity_coarse") not in ACTIVITIES:
        errs.append("activity_coarse not in allowlist")
    if ev.get("legacy_decision") not in DECISIONS:
        errs.append("legacy_decision invalid")
    if ev.get("distilled_decision") not in DECISIONS:
        errs.append("distilled_decision invalid")
    for k in ("legacy_call_api", "distilled_call_api", "avoided_api", "guard_triggered"):
        if not isinstance(ev.get(k), bool):
            errs.append(f"{k} must be boolean")
    if ev.get("distilled_hint") not in HINTS:
        errs.append("distilled_hint invalid")
    if ev.get("reason_category") not in REASONS:
        errs.append("reason_category invalid")
    level = ev.get("diagnostic_capture_level")
    if level not in ("minimal", "extended"):
        errs.append("diagnostic_capture_level must be minimal or extended")
    if "features_q" in ev:
        if level != "extended":
            errs.append("features_q only allowed when diagnostic_capture_level == extended")
        fq = ev["features_q"]
        if not isinstance(fq, list) or len(fq) != 22:
            errs.append("features_q must be a list of 22 quantized ints")
        elif any((not isinstance(v, int) or isinstance(v, bool) or not (0 <= v <= 10)) for v in fq):
            errs.append("features_q values must be ints in 0..10 (quantized tenths)")
    elif level == "extended":
        errs.append("extended diagnostic_capture_level requires features_q")
    # Semantic consistency rules
    if isinstance(ev.get("legacy_call_api"), bool) and isinstance(ev.get("legacy_decision"), str):
        if ev["legacy_call_api"] != (ev["legacy_decision"] == "SPEAK"):
            errs.append("legacy_call_api must equal (legacy_decision == SPEAK)")
    if isinstance(ev.get("distilled_call_api"), bool) and isinstance(ev.get("distilled_decision"), str):
        if ev["distilled_call_api"] != (ev["distilled_decision"] == "SPEAK"):
            errs.append("distilled_call_api must equal (distilled_decision == SPEAK)")
    if isinstance(ev.get("avoided_api"), bool) and isinstance(ev.get("legacy_call_api"), bool) and isinstance(ev.get("distilled_call_api"), bool):
        if ev["avoided_api"] != (ev["legacy_call_api"] and not ev["distilled_call_api"]):
            errs.append("avoided_api must equal legacy_call_api && !distilled_call_api")
    if isinstance(ev.get("distilled_decision"), str) and isinstance(ev.get("distilled_hint"), str):
        if ev["distilled_decision"] == "SILENT_EMBODIED" and ev["distilled_hint"] == "NONE":
            errs.append("SILENT_EMBODIED outcome must carry a non-NONE hint")
        if ev["distilled_decision"] != "SILENT_EMBODIED" and ev["distilled_hint"] != "NONE":
            errs.append("non-SILENT outcome must have distilled_hint NONE")
    return errs


def validate_jsonl(path: pathlib.Path) -> dict:
    total, bad = 0, []
    with path.open(encoding="utf-8") as f:
        for lens, line in enumerate(f, 1):
            line = line.strip()
            if not line:
                continue
            total += 1
            try:
                ev = json.loads(line)
            except json.JSONDecodeError as e:
                bad.append((lens, [f"invalid json: {e}"]))
                continue
            errs = validate_event(ev)
            if errs:
                bad.append((lens, errs))
    return {"total": total, "invalid": len(bad), "errors": bad[:20]}


def main(argv) -> int:
    if len(argv) < 2:
        print("usage: shadow_spec_validate.py <events.jsonl>")
        return 2
    res = validate_jsonl(pathlib.Path(argv[1]))
    print(json.dumps(res, ensure_ascii=False))
    return 0 if res["invalid"] == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
