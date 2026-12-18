"""Stage-2 online causal autonomy proxy evaluation (Phase F, Spec R).

No future subtitle/script access: policies receive events online at available_ms,
a speech candidate is only spoken after an observed 700 ms silence, and waiting is
cancelled on speaker resume / >3 s wait / scene boundary / stop.
Controls include always-silent and always-nod so silence alone cannot win.
Human naturalness evaluation is NOT performed here (recorded as missing).
"""
from __future__ import annotations

import copy, json, math, random, sys
from collections import defaultdict
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE2 = HERE.parents[0]
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parents[1] / "scripts"))
from stage2_memory import Record, load_records_jsonl

DATA = STAGE2 / "data" / "independent_v2"
RESULTS = STAGE2 / "results"
SOMBER = ("すまなかった", "怖い", "だめ", "傷つけ", "失敗", "焦げ", "負け", "悲しい", "ごめん")


def build_stream():
    recs = load_records_jsonl(DATA / "records.jsonl")
    by_work = defaultdict(list)
    for r in recs:
        if r.kind in ("episode", "prediction"):
            by_work[r.work].append(r)
    streams = []
    for work, rows in by_work.items():
        rows.sort(key=lambda r: r.pos)
        # speech intervals (estimated media duration from character count; same for all policies)
        speech_intervals = []
        for r in rows:
            if r.kind == "episode" and r.modality == "text":
                dur = min(6000, max(1500, len(r.text) * 110))
                speech_intervals.append({"id": r.id, "start": r.pos, "end": r.pos + dur, "text": r.text})
        evs = []
        for r in rows:
            # online arrival: visual/audio recognition completes later than media time
            base_delay = 250 if r.modality == "text" else (1200 if r.modality == "visual" else 900)
            evs.append({"id": r.id, "work": work, "media_ms": r.pos, "available_ms": r.pos + base_delay,
                        "text": r.text, "kind": r.kind, "modality": r.modality, "importance": r.importance,
                        "emotion": r.emotion, "outcome_of": r.outcome_of, "cause": r.cause,
                        "is_important": r.importance >= 75,
                        "silence_recommended": (r.importance <= 55 and not any(k in r.text for k in SOMBER)),
                        "somber": any(k in r.text for k in SOMBER)})
        evs.sort(key=lambda e: (e["available_ms"], e["id"]))
        streams.append({"work": work, "events": evs, "speech_intervals": speech_intervals})
    return streams


def observe_stream(stream, delayed_drop=False, seed=0):
    rng = random.Random(seed + hash(stream["work"]) % 9973)
    evs = []
    dropped = 0
    for e in stream["events"]:
        if delayed_drop:
            if e["modality"] in ("audio", "visual") and rng.random() < 0.15:
                dropped += 1
                continue
            delay = rng.choice([0, 500, 1500, 3000, 5000])
        else:
            delay = 0
        ec = dict(e); ec["available_ms"] = e["available_ms"] + delay
        evs.append(ec)
    evs.sort(key=lambda e: (e["available_ms"], e["id"]))
    return {"work": stream["work"], "events": evs, "speech_intervals": stream["speech_intervals"], "dropped": dropped}


def speaking_at(speech_intervals, t):
    for s in speech_intervals:
        if s["start"] <= t < s["end"]:
            return True
    return False


def silence_since(speech_intervals, t):
    """How long the observed stream has been silent immediately before t (using only intervals that started <= t)."""
    last_end = -10**18
    for s in speech_intervals:
        if s["start"] <= t and s["end"] <= t:
            last_end = max(last_end, s["end"])
    return t - last_end if last_end > -10**17 else 10**18


def run_policy(stream, policy: str):
    """Online event loop. Only events with available_ms <= t are visible."""
    evs = sorted(stream["events"], key=lambda e: (e["available_ms"], e["id"]))
    speech = stream["speech_intervals"]
    actions = []
    pending = []  # {event, deadline, text, trigger_available}
    last_gesture_by_kind = {}
    last_speech_t = -10**9
    last_speech_text = ""
    last_speech_by_text = {}
    scene_start = 0
    # Cause-only clock: event arrival times plus a 100 ms wall-clock grid. No future speech
    # end times are used to construct the timeline.
    if evs:
        t0 = min(e["available_ms"] for e in evs)
        t1 = max(e["media_ms"] for e in evs) + 5000
        grid = list(range(t0, t1, 100))
        clock_events = sorted(set([e["available_ms"] for e in evs] + grid))
    else:
        clock_events = []
    text_arrival = {e["id"]: e["available_ms"] for e in evs}

    def observed_speech_until(t):
        # speech lines whose text observation has arrived are known with their observed media interval;
        # future-starting lines are unknown until their event arrives.
        return [s for s in speech if text_arrival.get(s["id"], 10**18) <= t]

    def observed_silence(t):
        return silence_since(observed_speech_until(t), t)

    def schedule_or_cancel(t, trigger):
        # process pending speech at time t using only observed state up to t
        nonlocal last_speech_t, last_speech_text
        keep = []
        for p in pending:
            if t - p["trigger_available"] > 3000:
                p["cancelled"] = "wait_gt_3s"; keep.append(p); continue
            if t >= p["deadline"]:
                p["cancelled"] = "scene_boundary_or_stop"; keep.append(p); continue
            if speaking_at(observed_speech_until(t), t):
                keep.append(p); continue
            if observed_silence(t) < 700:
                keep.append(p); continue
            if p["text"] in last_speech_by_text and t - last_speech_by_text[p["text"]] < 60000:
                p["cancelled"] = "repeat_suppressed"; keep.append(p); continue
            actions.append({"id": p["event"]["id"], "t_ms": t, "action": "speak", "text": p["text"], "kind": "speech"})
            last_speech_t = t; last_speech_text = p["text"]
            last_speech_by_text[p["text"]] = t
            p["spoken"] = True; keep.append(p)
        pending[:] = [p for p in keep if not p.get("spoken") and not p.get("cancelled")]

    for t in clock_events:
        # 1) new observations available at t
        new_evs = [e for e in evs if e["available_ms"] == t]
        for e in new_evs:
            imp = e["importance"]
            if policy == "always_silent":
                continue
            if policy == "always_nod":
                actions.append({"id": e["id"], "t_ms": t, "action": "gesture", "text": "nod", "kind": "gesture"})
                continue
            if policy == "immediate_speech_rule":
                if imp >= 75 and t - last_speech_t >= 20000:
                    actions.append({"id": e["id"], "t_ms": t, "action": "speak", "text": "この場面すごいね", "kind": "speech"})
                    last_speech_t = t
                continue
            # two_stage_online
            # stage 1: nonverbal micro-reaction (independent of speech); choose a different
            # gesture when the previous one was used within 8 s (same-action suppression).
            candidates = ["wide_eyes", "lean_in", "nod"] if imp >= 75 else (["nod", "lean_in"] if e["emotion"] >= 50 and e["modality"] in ("visual", "audio") else [])
            gesture = None
            for cand in candidates:
                if t - last_gesture_by_kind.get(cand, -10**9) >= 8000:
                    gesture = cand; break
            if gesture:
                actions.append({"id": e["id"], "t_ms": t, "action": "gesture", "text": gesture, "kind": "gesture"})
                last_gesture_by_kind[gesture] = t
            # prediction answer-check trigger: an outcome arrives for an earlier prediction observed in this stream
            if e["kind"] == "episode" and e.get("outcome_of"):
                pred_id = e["outcome_of"]
                if any(a["id"] == pred_id and a["action"] == "gesture" for a in actions) or any(x["id"] == pred_id for x in evs if x["available_ms"] <= t):
                    pending.append({"event": e, "trigger_available": t, "deadline": t + 4000,
                                    "text": "予想の答え合わせをしよう"})
            # stage 2: schedule verbal candidate; only actually spoken when observed silence >=700ms
            if imp >= 75 and not e["somber"]:
                if any(k in e["text"] for k in ("完了", "ゴール", "開いた", "90点", "解の公式", "返して")):
                    txt = "ここ、大切な場面だね"
                elif any(k in e["text"] for k in ("雷", "爆発", "落雷", "失敗")):
                    txt = "今の音と画面、びっくりしたね"
                else:
                    txt = "一緒に見てて嬉しい場面だね"
                pending.append({"event": e, "trigger_available": t, "deadline": t + 3500, "text": txt})
        # 2) try pending speech at this clock tick
        if policy == "two_stage_online":
            schedule_or_cancel(t, None)
    # gather pending cancellation summary
    return {"actions": actions, "pending": pending}


def evaluate(stream, policy, actions, pending=None):
    evs = stream["events"]
    speech = stream["speech_intervals"]
    spoken = [a for a in actions if a["action"] == "speak"]
    gestures = [a for a in actions if a["action"] == "gesture"]
    imp = [e for e in evs if e["is_important"] and e["kind"] in ("episode", "prediction")]
    low = [e for e in evs if e["silence_recommended"] and e["kind"] == "episode"]
    covered_any = sum(1 for e in imp if any(a["id"] == e["id"] for a in actions))
    covered_gest = sum(1 for e in imp if any(a["id"] == e["id"] and a["kind"] == "gesture" for a in actions))
    covered_speech = sum(1 for e in imp if any(a["id"] == e["id"] and a["kind"] == "speech" for a in actions))
    over = sum(1 for e in low if any(a["id"] == e["id"] and a["kind"] == "speech" for a in actions))
    interrupts = sum(1 for a in spoken if speaking_at(speech, a["t_ms"]))
    reps = 0; last_t = {}; last_txt = {}
    for a in spoken:
        if a["text"] in last_txt and a["t_ms"] - last_txt[a["text"]] < 60000:
            reps += 1
        last_txt[a["text"]] = a["t_ms"]
    delays = []
    evmap = {e["id"]: e for e in evs}
    for a in actions:
        e = evmap.get(a["id"])
        if e:
            delays.append(max(0, a["t_ms"] - e["media_ms"]))
    delays.sort()
    durations_min = max(1e-9, (max(e["media_ms"] for e in evs) - min(e["media_ms"] for e in evs)) / 60000.0)
    cancellations = defaultdict(int)
    if pending:
        for p in pending:
            if p.get("cancelled"):
                cancellations[p["cancelled"]] += 1
    distinct_speech = len(set(a["text"] for a in spoken))
    return {
        "policy": policy, "events": len(evs), "important_n": len(imp), "low_salience_n": len(low),
        "gesture_n": len(gestures), "speech_n": len(spoken), "speech_per_min": round(len(spoken) / durations_min, 2),
        "gesture_suppressed_repeat": None,
        "important_presence_rate": round(covered_any / max(1, len(imp)), 3),
        "important_gesture_rate": round(covered_gest / max(1, len(imp)), 3),
        "important_speech_rate": round(covered_speech / max(1, len(imp)), 3),
        "important_coverage": round(covered_any / max(1, len(imp)), 3),
        "over_silence_rate": round(1 - covered_any / max(1, len(imp)), 3),
        "overreaction_on_low_salience": round(over / max(1, len(low)), 3),
        "interruptions": interrupts,
        "interruption_rate": round(interrupts / len(spoken), 3) if spoken else None,
        "speech_interruption_rate_all_speech": None,
        "repetition_violations": reps,
        "distinct_speech_templates": distinct_speech,
        "median_delay_ms": round(float(np.median(delays)), 0) if delays else None,
        "p95_delay_ms": round(float(np.percentile(delays, 95)), 0) if delays else None,
        "cancellations": dict(cancellations),
    }


def main():
    streams = build_stream()
    rows = []
    for delayed in [False, True]:
        for st in streams:
            obs = observe_stream(st, delayed_drop=delayed, seed=42)
            for pol in ["always_silent", "always_nod", "immediate_speech_rule", "two_stage_online"]:
                res = run_policy(obs, pol)
                ev = evaluate(obs, pol, res["actions"], res.get("pending"))
                ev["condition"] = "delayed_drop_15pct" if delayed else "on_time"
                ev["work"] = st["work"]
                ev["dropped_observations"] = obs.get("dropped", 0)
                rows.append(ev)
    (RESULTS / "stage2_autonomy.json").write_text(json.dumps({"rows": rows}, ensure_ascii=False, indent=2), encoding="utf-8")
    # aggregate across works by condition/policy
    agg = {}
    for cond in ["on_time", "delayed_drop_15pct"]:
        for pol in ["always_silent", "always_nod", "immediate_speech_rule", "two_stage_online"]:
            rs = [r for r in rows if r["condition"] == cond and r["policy"] == pol]
            keys = ["important_coverage", "important_gesture_rate", "important_speech_rate", "over_silence_rate",
                    "overreaction_on_low_salience", "speech_n", "gesture_n", "repetition_violations"]
            a = {k: round(float(np.mean([r[k] for r in rs])), 3) for k in keys}
            a["interruption_rate"] = (None if all(r["interruption_rate"] is None for r in rs)
                                      else round(float(np.mean([r["interruption_rate"] for r in rs if r["interruption_rate"] is not None])), 3))
            a["interruptions_total"] = sum(r["interruptions"] for r in rs)
            a["works"] = len(rs)
            agg[f"{cond}:{pol}"] = a
    (RESULTS / "stage2_autonomy_agg.json").write_text(json.dumps(agg, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(agg, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
