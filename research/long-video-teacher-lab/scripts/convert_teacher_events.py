#!/usr/bin/env python3
"""Deterministic CPU converter: raw teacher VLM event output -> Engawa structured events.

Input: JSON file produced by gpu/lv_extract_events.py:
  {"schema":..., "model": {"tag":..., ...}, "prompt_version": "...",
   "items": [{"video_id":..., "dataset":..., "bucket":..., "duration_s":...,
              "single": {"raw_output": "..."},
              "chunks": [{"chunk_idx":0, "chunk_start_s":0, "chunk_end_s":300, "raw_output":"..."}, ...]}]}

For each item/mode writes:
  {video_id}__{mode}.narrative.jsonl   (Narrative Event Profile v1 schema)
  {video_id}__{mode}.common.jsonl      (strict Common Event v1 projection)
  {video_id}__{mode}.summary.json      (counts/timings/validation)
and one aggregate conversion_summary.json under --out-dir.

No network, no LLM, stdlib only. Deterministic (same input -> same output).
"""
import argparse
import hashlib
import json
import math
import os
import re
import time
import zlib
from collections import Counter, defaultdict
from pathlib import Path

SCHEMA_VERSION = "engawa-long-video-event-converter-v1"
NARRATIVE_TYPES = [
    "person_appearance", "scene_state", "action_event", "dialogue_event",
    "past_reference", "causal_link", "foreshadow_hint", "prediction",
    "payoff_event", "summary",
]
INFERRED_TYPES = {"causal_link", "foreshadow_hint", "prediction"}
COMMON_TO_NARRATIVE = {
    "person_appearance": "visual_object",
    "scene_state": "visual_object",
    "action_event": "importance_event",
    "dialogue_event": "asr_segment",
    "past_reference": "memory_item",
    "causal_link": "importance_event",
    "foreshadow_hint": "importance_event",
    "prediction": "importance_event",
    "payoff_event": "importance_event",
    "summary": "importance_event",
}
COMMON_EVENT_TYPES = {
    "scene_cut", "screen_change", "visual_object", "person_track", "person_reentry",
    "speech_segment", "speaker_turn", "audio_event", "audio_overlap", "asr_segment",
    "game_state", "hud_value", "game_event", "contradiction", "retraction",
    "memory_item", "memory_retrieval", "reaction_candidate", "importance_event",
}
COMMON_STATES = {"observed", "inferred", "uncertain", "retracted"}
TYPE_ALIASES = {
    "person": "person_appearance", "character": "person_appearance", "person_appearance": "person_appearance",
    "people": "person_appearance", "appearance": "person_appearance", "person_event": "person_appearance",
    "scene": "scene_state", "setting": "scene_state", "scene_state": "scene_state", "location": "scene_state",
    "scene_change": "scene_state", "environment": "scene_state",
    "action": "action_event", "action_event": "action_event", "event": "action_event",
    "event_sequence": "action_event", "interaction": "action_event", "activity": "action_event",
    "dialogue": "dialogue_event", "dialog": "dialogue_event", "speech": "dialogue_event",
    "quote": "dialogue_event", "dialogue_event": "dialogue_event", "conversation": "dialogue_event",
    "past": "past_reference", "past_event": "past_reference", "past_reference": "past_reference",
    "flashback": "past_reference", "backstory": "past_reference", "history": "past_reference",
    "causal": "causal_link", "causal_link": "causal_link", "cause": "causal_link",
    "causal_relation": "causal_link", "cause_effect": "causal_link", "causality": "causal_link",
    "foreshadow": "foreshadow_hint", "foreshadowing": "foreshadow_hint", "foreshadow_hint": "foreshadow_hint",
    "setup": "foreshadow_hint", "clue": "foreshadow_hint", "hint": "foreshadow_hint",
    "prediction": "prediction", "predict": "prediction", "forecast": "prediction",
    "expectation": "prediction", "future_event": "prediction",
    "payoff": "payoff_event", "payoff_event": "payoff_event", "resolution": "payoff_event",
    "callback": "payoff_event", "consequence": "payoff_event",
    "summary": "summary", "overview": "summary", "chapter": "summary", "scene_summary": "summary",
}
DEFAULT_CONF = {
    "person_appearance": 0.70, "scene_state": 0.70, "action_event": 0.70, "dialogue_event": 0.72,
    "past_reference": 0.62, "causal_link": 0.50, "foreshadow_hint": 0.45, "prediction": 0.40,
    "payoff_event": 0.62, "summary": 0.62,
}
DEFAULT_CONF_SOURCE = "converter_type_default"
STOPWORDS = {
    "the", "a", "an", "and", "or", "but", "to", "of", "in", "on", "at", "for", "with", "by", "from",
    "is", "are", "was", "were", "be", "been", "being", "it", "its", "this", "that", "these", "those",
    "as", "he", "she", "they", "his", "her", "their", "him", "them", "then", "than", "after", "before",
    "into", "over", "while", "when", "where", "who", "which", "will", "would", "can", "could", "has",
    "have", "had", "not", "no", "but", "so", "up", "out", "about", "there", "here",
}


def log(m):
    print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)


def slug(s):
    s = re.sub(r"[^a-z0-9]+", "_", str(s).strip().lower()).strip("_")
    return s[:48] or "unknown"


def tokens(s):
    return {w for w in re.findall(r"[a-z0-9]+", str(s).lower()) if len(w) > 2 and w not in STOPWORDS}


def jaccard(a, b):
    if not a or not b:
        return 0.0
    return len(a & b) / len(a | b)


def _hms_to_sec(h, m, sec=None):
    if sec is None:
        return int(h) * 60 + int(m)
    return int(h) * 3600 + int(m) * 60 + int(sec)


def normalize_time_literals(s):
    """Repair a common teacher-output JSON break: unquoted [MM:SS, MM:SS] timestamps.
    Converts bracket timestamp pairs to [seconds, seconds] so the event objects
    become valid JSON. Does not change quoted prose outside bracketed pairs."""
    def repl_pair(m):
        a = _hms_to_sec(m.group(1), m.group(2), m.group(3))
        b = _hms_to_sec(m.group(4), m.group(5), m.group(6))
        return f"[{a}, {b}]"
    s2 = re.sub(
        r"\[\s*(\d{1,2}):(\d{2})(?::(\d{2}))?\s*,\s*(\d{1,2}):(\d{2})(?::(\d{2}))?\s*\]",
        repl_pair, s)
    return s2


def find_json_candidates(text):
    """Return (parsed_objects_or_list, parse_mode, parse_ok, salvage_count)."""
    if not isinstance(text, str) or not text.strip():
        return [], "empty", False, 0
    s = text.strip()
    s = re.sub(r"^```(?:json)?\s*", "", s, flags=re.I)
    s = re.sub(r"\s*```$", "", s)
    s = normalize_time_literals(s)
    # try direct
    for candidate in (s,):
        try:
            obj = json.loads(candidate)
            return _normalize_json_root(obj), "direct", True, 0
        except Exception:
            pass
    # find first [ ... ] or { ... } balanced block covering the root
    for open_ch, close_ch in (("[", "]"), ("{", "}")):
        start = s.find(open_ch)
        if start < 0:
            continue
        depth = 0
        in_str = False
        esc = False
        for i in range(start, len(s)):
            ch = s[i]
            if in_str:
                if esc:
                    esc = False
                elif ch == "\\":
                    esc = True
                elif ch == '"':
                    in_str = False
                continue
            if ch == '"':
                in_str = True
            elif ch == open_ch:
                depth += 1
            elif ch == close_ch:
                depth -= 1
                if depth == 0:
                    sub = s[start:i + 1]
                    tail = s[i + 1:].strip().strip(",;")
                    # A single complete object inside a truncated array is not the root:
                    # fall through to salvage-all-objects so earlier complete entries are kept.
                    if open_ch == "{" and (tail or "," in s[i + 1:].strip()[:4]):
                        break
                    for cand in (sub, re.sub(r",\s*([\]}])", r"\1", sub)):
                        try:
                            obj = json.loads(cand)
                            return _normalize_json_root(obj), "balanced_block", True, 0
                        except Exception:
                            pass
                    break
    # salvage: scan individual balanced objects
    objs = []
    i = 0
    while i < len(s):
        if s[i] == "{":
            depth = 0
            in_str = False
            esc = False
            for j in range(i, len(s)):
                ch = s[j]
                if in_str:
                    if esc:
                        esc = False
                    elif ch == "\\":
                        esc = True
                    elif ch == '"':
                        in_str = False
                    continue
                if ch == '"':
                    in_str = True
                elif ch == "{":
                    depth += 1
                elif ch == "}":
                    depth -= 1
                    if depth == 0:
                        sub = s[i:j + 1]
                        try:
                            obj = json.loads(sub)
                            if isinstance(obj, dict) and _looks_like_event(obj):
                                objs.append(obj)
                        except Exception:
                            pass
                        i = j
                        break
        i += 1
    if objs:
        return objs, "salvaged_objects", False, len(objs)
    return [], "unparseable", False, 0


def _looks_like_event(o):
    keys = set(o.keys())
    return bool(keys & {"type", "event_type", "text", "description", "t", "time", "start", "media_ms"})


def _normalize_json_root(obj):
    if isinstance(obj, list):
        return [x for x in obj if isinstance(x, dict)]
    if isinstance(obj, dict):
        for key in ("events", "items", "results", "timeline"):
            if isinstance(obj.get(key), list):
                return [x for x in obj[key] if isinstance(x, dict)]
        if _looks_like_event(obj):
            return [obj]
    return []


def _first_num(v):
    if isinstance(v, (int, float)):
        return float(v)
    if isinstance(v, str):
        m = re.search(r"-?\d+(?:\.\d+)?", v)
        if m:
            return float(m.group(0))
    return None


def parse_time_seconds(raw):
    """Return (start_s, end_s_or_None, warning_or_None)."""
    if isinstance(raw.get("t"), (list, tuple)) and len(raw["t"]) >= 1:
        vals = [_first_num(x) for x in raw["t"][:2]]
        vals = [v for v in vals if v is not None]
        if vals:
            return vals[0], (vals[1] if len(vals) > 1 else None), None
    for k in ("start_s", "start", "from"):
        if k in raw:
            v = _first_num(raw[k])
            if v is not None:
                e = None
                for ek in ("end_s", "end", "to"):
                    if ek in raw:
                        e = _first_num(raw[ek])
                        break
                return v, e, None
    if "time" in raw and raw["time"] is not None:
        v = raw["time"]
        if isinstance(v, (list, tuple)):
            vals = [x for x in (_first_num(z) for z in v[:2]) if x is not None]
            if vals:
                return vals[0], (vals[1] if len(vals) > 1 else None), None
        n = _first_num(v)
        if n is not None:
            return n, None, None
    for k in ("media_ms", "timestamp_ms"):
        if k in raw:
            n = _first_num(raw[k])
            if n is not None:
                return n / 1000.0, None, "used_media_ms_key"
    if "timestamp" in raw:
        n = _first_num(raw["timestamp"])
        if n is not None:
            return n, None, "used_timestamp_key"
    return None, None, "missing_time_defaulted"


class Validator:
    def __init__(self):
        self.schema = None

    def validate_narrative(self, ev):
        errs = []
        req = ["event_id", "session_id", "event_type", "media_ms", "available_ms", "source",
               "confidence", "entity_ids", "attributes", "evidence_ids", "expires_at",
               "model_version", "state"]
        for k in req:
            if k not in ev:
                errs.append(f"missing:{k}")
        allowed_keys = set(req) | {"media_end_ms", "supersedes_event_id", "state_reason"}
        for k in ev:
            if k not in allowed_keys:
                errs.append(f"additionalProperty:{k}")
        if ev.get("event_type") not in NARRATIVE_TYPES:
            errs.append("bad_event_type")
        if ev.get("source") != "teacher_model":
            errs.append("bad_source")
        if ev.get("state") not in COMMON_STATES:
            errs.append("bad_state")
        for k in ("media_ms", "available_ms"):
            if not isinstance(ev.get(k), int) or ev.get(k, -1) < 0:
                errs.append(f"bad_{k}")
        if "media_end_ms" in ev and ev["media_end_ms"] is not None:
            if not isinstance(ev["media_end_ms"], int) or ev["media_end_ms"] < 0:
                errs.append("bad_media_end_ms")
        if not isinstance(ev.get("confidence"), (int, float)) or not (0.0 <= ev.get("confidence", -1) <= 1.0):
            errs.append("bad_confidence")
        if not isinstance(ev.get("entity_ids"), list) or any(not isinstance(x, str) or not x for x in ev.get("entity_ids", [])):
            errs.append("bad_entity_ids")
        if not isinstance(ev.get("evidence_ids"), list) or any(not isinstance(x, str) or not x for x in ev.get("evidence_ids", [])):
            errs.append("bad_evidence_ids")
        if ev.get("expires_at") is not None and (not isinstance(ev["expires_at"], int) or ev["expires_at"] < 0):
            errs.append("bad_expires_at")
        if not isinstance(ev.get("model_version"), str) or not ev.get("model_version"):
            errs.append("bad_model_version")
        attrs = ev.get("attributes")
        if not isinstance(attrs, dict):
            errs.append("bad_attributes")
        else:
            for k in ("text", "narrative_type", "common_event_v1_type"):
                if k not in attrs:
                    errs.append(f"missing_attr:{k}")
            if not isinstance(attrs.get("text"), str) or not attrs.get("text"):
                errs.append("bad_attr_text")
            if attrs.get("narrative_type") not in NARRATIVE_TYPES:
                errs.append("bad_attr_narrative_type")
            if attrs.get("common_event_v1_type") not in COMMON_EVENT_TYPES:
                errs.append("bad_attr_common_type")
        return errs

    def validate_common(self, ev):
        errs = []
        req = ["event_id", "session_id", "event_type", "media_ms", "available_ms", "source",
               "confidence", "entity_ids", "attributes", "evidence_ids", "expires_at",
               "model_version", "state"]
        allowed = set(req) | {"supersedes_event_id", "state_reason"}
        for k in req:
            if k not in ev:
                errs.append(f"missing:{k}")
        for k in ev:
            if k not in allowed:
                errs.append(f"additionalProperty:{k}")
        if ev.get("event_type") not in COMMON_EVENT_TYPES:
            errs.append("bad_event_type")
        if ev.get("source") not in {"vad", "asr", "audio_model", "vision_model", "ocr", "tracker", "heuristic", "memory", "game_internal", "teacher_model", "user", "cloud_perception"}:
            errs.append("bad_source")
        if ev.get("state") not in COMMON_STATES:
            errs.append("bad_state")
        if not isinstance(ev.get("media_ms"), int) or ev.get("media_ms", -1) < 0:
            errs.append("bad_media_ms")
        if not isinstance(ev.get("available_ms"), int) or ev.get("available_ms", -1) < 0:
            errs.append("bad_available_ms")
        if not isinstance(ev.get("confidence"), (int, float)) or not (0.0 <= ev.get("confidence", -1) <= 1.0):
            errs.append("bad_confidence")
        if not isinstance(ev.get("entity_ids"), list):
            errs.append("bad_entity_ids")
        if not isinstance(ev.get("attributes"), dict):
            errs.append("bad_attributes")
        if not isinstance(ev.get("evidence_ids"), list):
            errs.append("bad_evidence_ids")
        if ev.get("expires_at") is not None and (not isinstance(ev["expires_at"], int) or ev["expires_at"] < 0):
            errs.append("bad_expires_at")
        if not isinstance(ev.get("model_version"), str) or not ev.get("model_version"):
            errs.append("bad_model_version")
        return errs


def convert_event(raw, idx, video_id, session_id, duration_s, chunk_start, chunk_end, chunk_idx, model_version, warnings_out, relative_offset=False):
    """Convert one raw teacher event dict -> (narrative_event or None, error_or_None)."""
    t = raw.get("type", raw.get("event_type", raw.get("kind", "")))
    t_norm = TYPE_ALIASES.get(str(t).strip().lower().replace("-", "_").replace(" ", "_"), None)
    if t_norm is None:
        return None, f"unknown_type:{t!r}"
    text = ""
    for k in ("text", "description", "summary", "event", "content"):
        if isinstance(raw.get(k), str) and raw[k].strip():
            text = raw[k].strip()
            break
    if not text:
        return None, "missing_text"
    st, en, tw = parse_time_seconds(raw)
    rel_used = False
    if st is None:
        st = float(chunk_start)
        en = en if en is not None else None
    else:
        # heuristics: huge values look like ms; small values inside chunk with offset may be relative
        if st > duration_s * 1.5 and st <= duration_s * 1000 * 1.5:
            st = st / 1000.0
            if en is not None:
                en = en / 1000.0
        if relative_offset and chunk_start > 0 and 0 <= st <= (chunk_end - chunk_start) * 1.2:
            st += chunk_start
            if en is not None:
                en += chunk_start
            rel_used = True
    tol = 15.0
    st = max(0.0, min(float(duration_s), st))
    if en is not None:
        en = max(st, min(float(duration_s), en))
        if en < st:
            en = st
    if en is None and "t" in raw and isinstance(raw["t"], (int, float)):
        en = st  # point event
    media_ms = int(round(st * 1000))
    media_end_ms = int(round(en * 1000)) if en is not None else None
    if media_end_ms is not None and media_end_ms < media_ms:
        media_end_ms = media_ms
    if media_end_ms == media_ms and "media_end_ms" in raw and isinstance(raw["media_end_ms"], (int, float)):
        media_end_ms = int(round(max(st, raw["media_end_ms"] / 1000.0) * 1000))
    if media_end_ms is None and isinstance(raw.get("media_end_ms"), (int, float)):
        media_end_ms = int(round(max(st, raw["media_end_ms"] / 1000.0) * 1000))
    cwarn = []
    if tw and tw != "missing_time_defaulted":
        cwarn.append(tw)
    if rel_used:
        cwarn.append("chunk_relative_time_offset_applied")
    # confidence
    conf_raw = raw.get("confidence", raw.get("score"))
    conf_src = "teacher_reported"
    try:
        conf = float(conf_raw)
        if not math.isfinite(conf):
            raise ValueError
        if conf > 1.0 and conf <= 100.0:
            conf = conf / 100.0
            cwarn.append("confidence_rescaled_from_percent")
        conf = max(0.0, min(1.0, conf))
    except Exception:
        conf = DEFAULT_CONF[t_norm]
        conf_src = DEFAULT_CONF_SOURCE
        cwarn.append("confidence_defaulted")
    # entities
    ents = []
    for k in ("entities", "participants", "characters", "people", "subjects"):
        v = raw.get(k)
        if isinstance(v, list):
            for x in v:
                if isinstance(x, dict):
                    x = x.get("name") or x.get("id") or ""
                s = str(x).strip()
                if s and s.lower() not in [e.lower() for e in ents]:
                    ents.append(s)
        elif isinstance(v, str) and v.strip():
            s = v.strip()
            if s.lower() not in [e.lower() for e in ents]:
                ents.append(s)
    entity_ids = []
    for e in ents:
        eid = "entity:" + slug(e)
        if eid not in entity_ids:
            entity_ids.append(eid)
    # optional scalar attrs
    location = raw.get("location") if isinstance(raw.get("location"), str) else None
    obj = raw.get("object") if isinstance(raw.get("object"), str) else None
    evidence = raw.get("evidence", raw.get("evidence_quote", raw.get("quote")))
    if isinstance(evidence, list):
        evidence = "; ".join(str(x) for x in evidence if x)
    evidence = str(evidence).strip() if evidence else None
    links = raw.get("links")
    if not isinstance(links, dict):
        links = None
    state = "inferred" if t_norm in INFERRED_TYPES else "observed"
    if t_norm == "summary":
        state_reason = "teacher summary"
    elif t_norm in INFERRED_TYPES:
        state_reason = f"{t_norm} is an inferential hypothesis; verify against observed events"
    else:
        state_reason = "teacher-observed narrative description"
    event_id = f"{video_id}_evt_{idx:04d}"
    attributes = {
        "text": text[:600],
        "narrative_type": t_norm,
        "common_event_v1_type": COMMON_TO_NARRATIVE[t_norm],
        "participants": ents,
        "location": location,
        "object": obj,
        "evidence_quote": evidence[:300] if evidence else None,
        "raw_type": str(t)[:60],
        "confidence_source": conf_src,
        "chunk_idx": chunk_idx,
    }
    if links:
        attributes["links"] = links
    if cwarn:
        attributes["warnings"] = cwarn
        warnings_out.extend(cwarn)
    ev = {
        "event_id": event_id,
        "session_id": session_id,
        "event_type": t_norm,
        "media_ms": media_ms,
        "media_end_ms": media_end_ms,
        "available_ms": media_ms,
        "source": "teacher_model",
        "confidence": round(conf, 3),
        "entity_ids": entity_ids,
        "attributes": attributes,
        "evidence_ids": [f"{video_id}:teacher_evidence:{event_id}"] if evidence else [],
        "expires_at": None,
        "model_version": model_version,
        "state": state,
        "supersedes_event_id": None,
        "state_reason": state_reason,
    }
    if raw.get("ref") is not None and lines_ref_ok(raw.get("ref")):
        ev["_raw_ref"] = str(raw.get("ref"))
    return ev, None


def lines_ref_ok(ref):
    return isinstance(ref, (str, int)) and len(str(ref)) <= 32


def dedupe_events(events, time_tol_ms=15000):
    """Drop near-duplicate events across chunks: same type, close media_ms, high text token Jaccard."""
    events = sorted(events, key=lambda e: (e["media_ms"], -e["confidence"]))
    kept = []
    removed = []
    for ev in events:
        tok = tokens(ev["attributes"]["text"])
        dup_of = None
        for k in kept:
            if k["event_type"] != ev["event_type"]:
                continue
            if abs(k["media_ms"] - ev["media_ms"]) > time_tol_ms:
                continue
            if jaccard(tok, tokens(k["attributes"]["text"])) >= 0.55:
                dup_of = k
                break
        if dup_of is not None:
            removed.append(ev["event_id"])
            # keep higher confidence text if duplicate is more confident
            if ev["confidence"] > dup_of["confidence"]:
                dup_of["confidence"] = ev["confidence"]
            continue
        kept.append(ev)
    return kept, removed


def resolve_links(events, chunk_maps):
    """Resolve raw local refs to global event_ids where possible; keep other strings."""
    id_set = {e["event_id"] for e in events}
    for ev in events:
        links = ev["attributes"].get("links")
        if not isinstance(links, dict):
            continue
        cidx = ev["attributes"].get("chunk_idx", 0)
        resolved = {}
        for k, vals in links.items():
            if not isinstance(vals, list):
                vals = [vals]
            out = []
            for v in vals:
                if isinstance(v, (int, float)) and float(v).is_integer():
                    v = str(int(v))
                sv = str(v)
                target = None
                if sv in id_set:
                    target = sv
                else:
                    cmap = chunk_maps.get(cidx, {})
                    if sv in cmap:
                        target = cmap[sv]
                    else:
                        # try stripping refs like c0:e1 / chunk0:e1
                        m = re.search(r"([a-zA-Z]*\d+)[:_\-\s]+([a-zA-Z]*\d+)", sv)
                        if m and m.group(1) in ("c", "chunk", "chunk0", "chunk_" + str(cidx)) and m.group(2) in cmap:
                            target = cmap[m.group(2)]
                out.append(target if target else sv[:96])
            resolved[k] = out
        ev["attributes"]["links"] = resolved


def common_projection(ev):
    out = {
        "event_id": ev["event_id"],
        "session_id": ev["session_id"],
        "event_type": ev["attributes"]["common_event_v1_type"],
        "media_ms": ev["media_ms"],
        "available_ms": ev["available_ms"],
        "source": "teacher_model",
        "confidence": ev["confidence"],
        "entity_ids": list(ev["entity_ids"]),
        "attributes": dict(ev["attributes"]),
        "evidence_ids": list(ev["evidence_ids"]),
        "expires_at": ev["expires_at"],
        "model_version": ev["model_version"],
        "state": ev["state"],
    }
    if ev.get("supersedes_event_id") is not None:
        out["supersedes_event_id"] = ev["supersedes_event_id"]
    if ev.get("state_reason") is not None:
        out["state_reason"] = ev["state_reason"]
    return out


def convert_mode(item, mode, validator):
    t0 = time.time()
    video_id = item["video_id"]
    duration_s = float(item["duration_s"])
    session_id = f"session:{video_id}"
    model_tag = (item.get("model") or {}).get("tag") or item.get("model_tag") or "teacher"
    prompt_version = item.get("prompt_version", "evp1")
    model_version = f"{model_tag}+{prompt_version}"
    raw_chunks = []
    raw_text_all = ""
    if mode == "single":
        raw = item.get("single") or {}
        raw_text_all = raw.get("raw_output", "") if isinstance(raw, dict) else str(raw)
        raw_chunks.append({"chunk_idx": 0, "chunk_start_s": 0.0, "chunk_end_s": duration_s, "raw_output": raw_text_all})
    else:
        for i, ch in enumerate(item.get("chunks") or []):
            txt = ch.get("raw_output", "") if isinstance(ch, dict) else str(ch)
            raw_chunks.append({
                "chunk_idx": int(ch.get("chunk_idx", i)) if isinstance(ch, dict) else i,
                "chunk_start_s": float(ch.get("chunk_start_s", i * 300.0)) if isinstance(ch, dict) else i * 300.0,
                "chunk_end_s": float(ch.get("chunk_end_s", (i + 1) * 300.0)) if isinstance(ch, dict) else (i + 1) * 300.0,
                "raw_output": txt,
            })
            raw_text_all += "\n" + txt
    raw_chars = len(raw_text_all)
    warnings_all = []
    parsed_total = 0
    parse_modes = Counter()
    parse_ok_any = False
    events = []
    invalid = []
    chunk_maps = {}
    for ch in raw_chunks:
        cidx = ch["chunk_idx"]
        cstart, cend = ch["chunk_start_s"], ch["chunk_end_s"]
        obj_list, pmode, pok, salvage = find_json_candidates(ch["raw_output"])
        parse_modes[pmode] += 1
        parse_ok_any = parse_ok_any or pok
        parsed_total += len(obj_list)
        # detect relative chunk times: all times <= chunk_dur and chunk_start > 0 and max < chunk_dur
        relative_offset = False
        if cstart > 0 and obj_list:
            starts = []
            for o in obj_list:
                st, en, _ = parse_time_seconds(o)
                if st is not None:
                    starts.append(st)
            if starts and max(starts) < cstart and max(starts) <= (cend - cstart) * 1.05:
                relative_offset = True
        local_refs = {}
        for o in obj_list:
            ev, err = convert_event(o, len(events) + 1, video_id, session_id, duration_s, cstart, cend, cidx, model_version, warnings_all, relative_offset=relative_offset)
            if err:
                invalid.append({"chunk_idx": cidx, "error": err, "raw": json.dumps(o, ensure_ascii=False)[:240]})
                continue
            # temporary unique id before dedupe
            ev["event_id"] = f"{video_id}_evt_{len(events):04d}"
            if "_raw_ref" in ev:
                local_refs[ev.pop("_raw_ref")] = ev["event_id"]
                local_refs[str(len(events))] = ev["event_id"]
            events.append(ev)
        chunk_maps[cidx] = local_refs
    if mode == "chunked":
        events, removed_dups = dedupe_events(events)
    else:
        removed_dups = []
        # also drop exact near-duplicates inside single pass
        events, removed_dups = dedupe_events(events)
    # stable IDs after dedupe/time ordering
    events = sorted(events, key=lambda e: (e["media_ms"], e["event_type"], e["attributes"]["text"]))
    for i, ev in enumerate(events):
        old_id = ev["event_id"]
        ev["event_id"] = f"{video_id}_evt_{i:04d}"
        # remove temp per-chunk idx from attrs? keep chunk_idx for audit
        for k, v in list(chunk_maps.items()):
            for rk, rv in list(v.items()):
                if rv == old_id:
                    chunk_maps[k][rk] = ev["event_id"]
    resolve_links(events, chunk_maps)
    narrative_errs = []
    common_errs = []
    for ev in events:
        en = validator.validate_narrative(ev)
        if en:
            narrative_errs.append({"event_id": ev["event_id"], "errors": en})
        ec = validator.validate_common(common_projection(ev))
        if ec:
            common_errs.append({"event_id": ev["event_id"], "errors": ec})
    valid_events = [ev for ev in events if not any(x["event_id"] == ev["event_id"] for x in narrative_errs)]
    common_events = [common_projection(ev) for ev in valid_events]
    narrative_text = "\n".join(json.dumps(ev, ensure_ascii=False, separators=(",", ":")) for ev in valid_events) + ("\n" if valid_events else "")
    common_text = "\n".join(json.dumps(ev, ensure_ascii=False, separators=(",", ":")) for ev in common_events) + ("\n" if common_events else "")
    compact_text = "\n".join(
        f'{ev["event_id"]}|{ev["media_ms"]}|{ev["event_type"]}|{ev["state"]}|{ev["confidence"]}|' +
        ",".join(ev["attributes"].get("participants") or []) + "|" + ev["attributes"]["text"]
        for ev in valid_events
    ) + ("\n" if valid_events else "")
    conv_ms = round((time.time() - t0) * 1000, 2)
    counts = Counter(ev["event_type"] for ev in valid_events)
    states = Counter(ev["state"] for ev in valid_events)
    ents = sorted({e for ev in valid_events for e in ev["entity_ids"]})
    summary = {
        "schema": SCHEMA_VERSION,
        "video_id": video_id,
        "mode": mode,
        "dataset": item.get("dataset"),
        "bucket": item.get("bucket"),
        "duration_s": duration_s,
        "model_version": model_version,
        "raw_chars": raw_chars,
        "raw_chunks": len(raw_chunks),
        "parse_modes": dict(parse_modes),
        "parse_ok_any": bool(parse_ok_any),
        "parsed_events_raw": parsed_total,
        "invalid_events": len(invalid),
        "invalid_examples": invalid[:8],
        "duplicate_removed": len(removed_dups),
        "valid_events": len(valid_events),
        "schema_valid": len(valid_events) == len(events) and len(narrative_errs) == 0,
        "schema_valid_rate_over_parsed": round(len(valid_events) / max(1, parsed_total), 4),
        "narrative_schema_errors": narrative_errs[:8],
        "common_projection_valid": len(common_errs) == 0,
        "common_schema_errors": common_errs[:8],
        "events_per_min": round(len(valid_events) / max(1e-9, duration_s / 60.0), 2),
        "counts_by_type": dict(counts),
        "counts_by_state": dict(states),
        "n_entities": len(ents),
        "entity_ids": ents[:80],
        "warning_counts": dict(Counter(warnings_all)),
        "narrative_jsonl_bytes": len(narrative_text.encode("utf-8")),
        "common_jsonl_bytes": len(common_text.encode("utf-8")),
        "compact_tsv_bytes": len(compact_text.encode("utf-8")),
        "narrative_zlib_bytes": len(zlib.compress(narrative_text.encode("utf-8"), 9)),
        "compact_zlib_bytes": len(zlib.compress(compact_text.encode("utf-8"), 9)),
        "raw_chars_per_event": round(raw_chars / max(1, len(valid_events)), 1),
        "event_text_chars_total": sum(len(ev["attributes"]["text"]) for ev in valid_events),
        "event_text_chars_per_event": round(sum(len(ev["attributes"]["text"]) for ev in valid_events) / max(1, len(valid_events)), 1),
        "conversion_ms": conv_ms,
    }
    return valid_events, common_events, compact_text, summary


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--input", required=True, help="events raw JSON from Colab")
    ap.add_argument("--out-dir", required=True, help="directory for JSONL outputs")
    ap.add_argument("--modes", default="single,chunked")
    args = ap.parse_args()
    t_all = time.time()
    raw = json.loads(Path(args.input).read_text(encoding="utf-8-sig"))
    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    validator = Validator()
    modes = [m.strip() for m in args.modes.split(",") if m.strip()]
    summaries = []
    model_info = raw.get("model") or {}
    prompt_version = raw.get("prompt_version", "evp1")
    for item in raw.get("items", []):
        it = dict(item)
        it["model"] = model_info
        it["prompt_version"] = prompt_version
        for mode in modes:
            if mode == "single" and not it.get("single"):
                continue
            if mode == "chunked" and not it.get("chunks"):
                continue
            events, common_events, compact_text, summ = convert_mode(it, mode, validator)
            vid = it["video_id"]
            base = out_dir / f"{vid}__{mode}"
            base.with_suffix(".narrative.jsonl").write_text(
                "".join(json.dumps(ev, ensure_ascii=False) + "\n" for ev in events), encoding="utf-8")
            base.with_suffix(".common.jsonl").write_text(
                "".join(json.dumps(ev, ensure_ascii=False) + "\n" for ev in common_events), encoding="utf-8")
            base.with_suffix(".compact.txt").write_text(compact_text, encoding="utf-8")
            base.with_suffix(".summary.json").write_text(json.dumps(summ, ensure_ascii=False, indent=2), encoding="utf-8")
            summary_text = "\n\n".join(f"[{ev['event_id']} @ {ev['media_ms']/1000:.1f}s {ev['event_type']} state={ev['state']} conf={ev['confidence']}]\n{ev['attributes']['text']}" for ev in events) + "\n"
            base.with_suffix(".events.txt").write_text(summary_text, encoding="utf-8")
            summaries.append(summ)
            log(f"{vid} {mode}: valid={summ['valid_events']} parsed={summ['parsed_events_raw']} schema_ok={summ['schema_valid']} common_ok={summ['common_projection_valid']} bytes={summ['narrative_jsonl_bytes']} zlib={summ['narrative_zlib_bytes']} ({summ['conversion_ms']}ms)")
    agg = {
        "schema": SCHEMA_VERSION + "-aggregate",
        "model": model_info,
        "prompt_version": prompt_version,
        "timestamp": time.strftime("%Y-%m-%d %H:%M:%S"),
        "n_items": len(summaries),
        "total_valid_events": sum(s["valid_events"] for s in summaries),
        "total_parsed_events": sum(s["parsed_events_raw"] for s in summaries),
        "all_schema_valid": all(s["schema_valid"] for s in summaries),
        "all_common_projection_valid": all(s["common_projection_valid"] for s in summaries),
        "total_conversion_ms": round((time.time() - t_all) * 1000, 2),
        "items": summaries,
    }
    (out_dir / "conversion_summary.json").write_text(json.dumps(agg, ensure_ascii=False, indent=2), encoding="utf-8")
    log("CONVERT_DONE " + json.dumps({k: agg[k] for k in ("n_items", "total_valid_events", "all_schema_valid", "all_common_projection_valid")}, ensure_ascii=False))


if __name__ == "__main__":
    main()
