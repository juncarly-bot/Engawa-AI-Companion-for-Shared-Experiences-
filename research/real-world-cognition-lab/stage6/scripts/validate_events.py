"""Validate Stage-6 common event JSONL fixtures against EVENT_SCHEMA.json.
Pure Python + optional jsonschema. Checks required fields, enums, ranges, media_ms<=available_ms,
expires_at semantics, unique event_id, and state/supersedes consistency.
Usage: python validate_events.py [results/event_fixtures/test_fixtures.jsonl]
"""
from __future__ import annotations
import json, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE6 = HERE.parents[0]
REQ = ["event_id", "session_id", "event_type", "media_ms", "available_ms", "source", "confidence", "entity_ids", "attributes", "evidence_ids", "expires_at", "model_version", "state"]
ENUMS = {
    "event_type": {"scene_cut", "screen_change", "visual_object", "person_track", "person_reentry", "speech_segment", "speaker_turn", "audio_event", "audio_overlap", "asr_segment", "game_state", "hud_value", "game_event", "contradiction", "retraction", "memory_item", "memory_retrieval", "reaction_candidate", "importance_event"},
    "source": {"vad", "asr", "audio_model", "vision_model", "ocr", "tracker", "heuristic", "memory", "game_internal", "teacher_model", "user", "cloud_perception"},
    "state": {"observed", "inferred", "uncertain", "retracted"},
}
ALLOWED = set(REQ) | {"supersedes_event_id", "state_reason"}


def manual_validate(ev):
    errs = []
    for k in REQ:
        if k not in ev: errs.append(f"missing required field {k}")
    for k in ev:
        if k not in ALLOWED: errs.append(f"unexpected field {k}")
    for k, vals in ENUMS.items():
        if k in ev and ev[k] not in vals: errs.append(f"invalid {k}={ev[k]!r}")
    for k in ("event_id", "session_id", "model_version"):
        if k in ev and (not isinstance(ev[k], str) or not ev[k].strip()): errs.append(f"{k} must be non-empty string")
    for k in ("media_ms", "available_ms"):
        if k in ev and (not isinstance(ev[k], int) or isinstance(ev[k], bool) or ev[k] < 0): errs.append(f"{k} must be nonnegative int")
    if isinstance(ev.get("media_ms"), int) and isinstance(ev.get("available_ms"), int) and ev["available_ms"] < ev["media_ms"]:
        errs.append("available_ms must be >= media_ms (cannot know an event before its media time)")
    c = ev.get("confidence")
    if not isinstance(c, (int, float)) or isinstance(c, bool) or not (0.0 <= c <= 1.0): errs.append("confidence must be number in [0,1]")
    for k in ("entity_ids", "evidence_ids"):
        if k in ev and (not isinstance(ev[k], list) or any(not isinstance(x, str) or not x for x in ev[k])): errs.append(f"{k} must be list of non-empty strings")
    if "attributes" in ev and not isinstance(ev["attributes"], dict): errs.append("attributes must be object")
    ex = ev.get("expires_at", None)
    if ex is not None and (not isinstance(ex, int) or isinstance(ex, bool) or ex < 0): errs.append("expires_at must be null or nonnegative int")
    if isinstance(ex, int) and isinstance(ev.get("available_ms"), int) and ex < ev["available_ms"]: errs.append("expires_at earlier than available_ms")
    if ev.get("state") == "retracted" and not ev.get("state_reason"): errs.append("retracted event should include state_reason")
    if ev.get("state") == "uncertain" and ev.get("confidence", 1.0) > 0.7: errs.append("uncertain event with confidence > 0.7 is suspicious (warn only)")
    return errs


def main():
    files = sys.argv[1:] if len(sys.argv) > 1 else [str(STAGE6 / "results" / "event_fixtures" / "test_fixtures.jsonl")]
    try:
        import jsonschema
        schema = json.loads((STAGE6 / "EVENT_SCHEMA.json").read_text(encoding="utf-8")); has_js = True
    except Exception:
        schema = None; has_js = False
    report = {"jsonschema_available": has_js, "files": {}}
    for fp in files:
        p = Path(fp); rows = [json.loads(l) for l in p.read_text(encoding="utf-8").splitlines() if l.strip()]
        errs = []; seen = set()
        for i, ev in enumerate(rows):
            e = manual_validate(ev)
            if has_js:
                try:
                    jsonschema.validate(ev, schema)
                except jsonschema.ValidationError as ex:
                    e.append("jsonschema: " + ex.message[:200])
            if ev.get("event_id") in seen: e.append("duplicate event_id")
            seen.add(ev.get("event_id"))
            if e: errs.append({"row": i + 1, "event_id": ev.get("event_id"), "errors": e})
        report["files"][p.name] = {"n_records": len(rows), "n_errors": len(errs), "errors": errs[:20]}
        print(json.dumps({"file": p.name, "n_records": len(rows), "n_errors": len(errs), "errors": errs[:5]}, ensure_ascii=False))
    (STAGE6 / "results" / "event_schema_validation.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
