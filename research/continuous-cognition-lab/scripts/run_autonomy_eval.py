"""Phase 6 proxy evaluation: spontaneous reaction timing on the real Tears of Steel
subtitle timeline (76 timed lines) plus GPU audio-visual observations when available.

No human naturalness rating is claimed. Metrics are objective policy properties:
interruption during speech, over-silence on salient events, repetition, prediction
answer-check coverage, and CPU decision latency.
"""
from __future__ import annotations

import json
import time
from pathlib import Path

from real_suites import parse_srt, RAW, SUITES, build_tos

ROOT = Path(__file__).resolve().parents[1]
RESULTS = ROOT / "results"

KEY = ("メモリ", "上書き", "完了", "中止", "同期", "すまなかった", "世界は変わった", "教訓", "キャプテン", "愛を")


def events():
    subs = parse_srt(RAW / "TOS-JP.srt")
    evs = []
    for s in subs:
        imp = 85 if any(k in s["text"] for k in KEY) else 55
        emo = 65 if imp >= 80 else 25
        evs.append({"id": f"sub{s['idx']}", "t_ms": s["start_ms"], "end_ms": s["end_ms"], "text": s["text"],
                    "importance": imp, "emotion": emo, "kind": "dialogue", "dialogue_active_until": s["end_ms"]})
    # prediction / outcome annotations from the suite
    recs, _, _ = build_tos(include_av=False)
    for r in recs:
        if r.kind == "prediction":
            evs.append({"id": r.id, "t_ms": r.pos, "end_ms": r.pos + 1000, "text": r.text, "importance": 70,
                        "emotion": 40, "kind": "prediction", "dialogue_active_until": 0})
    # add visual/audio observations as salient events when present
    av = SUITES / "tos_gpu_observations.json"
    if av.exists():
        for ob in json.loads(av.read_text(encoding="utf-8")).get("observations", []):
            t = int(ob["pos_ms"])
            sal = 75 if any(k in ob["text"] for k in ("ロボット", "爆発", "炎", "武器", "銃", "戦", "倒れ")) else 55
            evs.append({"id": ob["id"], "t_ms": t, "end_ms": t + 500, "text": ob["text"], "importance": sal,
                        "emotion": 55, "kind": ob.get("modality", "visual"), "dialogue_active_until": 0})
    evs.sort(key=lambda e: e["t_ms"])
    return evs


def active_dialogue(evs, t, exclude_id=None):
    for e in evs:
        if e["kind"] != "dialogue" or e["id"] == exclude_id:
            continue
        if e["t_ms"] <= t < e["end_ms"]:
            return True
    return False


def next_gap(evs, t, gap_ms=600):
    """Earliest time >= t with no active dialogue for gap_ms (bounded by film end)."""
    cur = t
    for e in sorted([x for x in evs if x["kind"] == "dialogue" and x["end_ms"] > t], key=lambda x: x["t_ms"]):
        if e["t_ms"] > cur + gap_ms:
            return cur
        cur = max(cur, e["end_ms"])
    return cur


def run_policy_baseline(evs):
    """Reactive rule: speak immediately on important lines, 20s global cooldown, no gesture stage."""
    actions = []
    last_t = -100000
    for e in evs:
        if e["kind"] == "prediction" or e["importance"] < 80:
            continue
        if e["t_ms"] - last_t < 20000:
            continue
        act = "speak"
        if active_dialogue(evs, e["t_ms"]):
            act = "speak_interrupt"
        actions.append({"id": e["id"], "t_ms": e["t_ms"], "action": act, "text": "すごい！" if e["emotion"] >= 50 else "なるほど"})
        last_t = e["t_ms"]
    return actions


def run_policy_two_stage(evs):
    """Two-stage policy: immediate non-verbal gesture, deferred verbal comment only in a
    speech gap, no repetition within 60s, per-minute cap, prediction answer-check, and
    respectful silence on low-arousal/negative lines."""
    actions = []
    last_gesture = -100000
    last_speech_t = -100000
    last_text = ""
    speech_times = []
    pending = []
    for e in evs:
        if e["kind"] == "prediction":
            # stage 1: notice / lean in, remember the prediction for later answer check
            if e["t_ms"] - last_gesture >= 8000:
                actions.append({"id": e["id"], "t_ms": e["t_ms"], "action": "gesture_notice", "text": "prediction_noted"})
                last_gesture = e["t_ms"]
            pending.append(e)
            continue
        salience = e["importance"] * 0.7 + e["emotion"] * 0.3
        # stage 1: immediate non-verbal micro-reaction. High-importance events always get a
        # micro-gesture (presence guarantee); ordinary salient events respect an 8s cooldown.
        if e["importance"] >= 80 or (salience >= 50 and e["t_ms"] - last_gesture >= 8000):
            g = "lean_in" if e["kind"] in ("visual", "audio") else "nod"
            if e["importance"] >= 80:
                g = "wide_eyes"
            actions.append({"id": e["id"], "t_ms": e["t_ms"], "action": "gesture", "text": g})
            last_gesture = e["t_ms"]
        # prediction answer-check: at outcome-looking lines, schedule a short recall prompt
        if any(k in e["text"] for k in ("完了", "進行中", "90", "同期")) and pending:
            t_speak = next_gap(evs, e["t_ms"] + 800, 700)
            txt = "さっきの予想、ここで答え合わせだね"
            pending.pop(0)
            pending_text = txt
            pending.append({"id": e["id"], "t_ms": t_speak, "text": pending_text, "kind": "answer_check",
                            "importance": 80, "emotion": 60, "end_ms": t_speak + 500})
            continue
        # stage 2: verbal comment only for very salient events, in a gap, with cooldown
        if e["importance"] < 80:
            continue
        t_speak = next_gap(evs, e["t_ms"] + 500, 700)
        # do not speak negative/somber lines; presence is enough
        if any(k in e["text"] for k in ("すまなかった", "怖い", "だめ", "傷つけた")):
            continue
        txt = "ここ、大事な場面だね"
        if "完了" in e["text"] or "90" in e["text"]:
            txt = "メモリの上書きが進んでるね"
        elif "中止" in e["text"] or "キャプテン" in e["text"]:
            txt = "止めようとしてるね"
        elif "世界" in e["text"] or "教訓" in e["text"]:
            txt = "ここは印象的な結末だね"
        recent = len([x for x in speech_times if t_speak - x < 60000])
        if recent >= 4 or t_speak - last_speech_t < 5500:
            continue
        if txt == last_text and t_speak - last_speech_t < 60000:
            continue
        actions.append({"id": e["id"], "t_ms": t_speak, "action": "speak", "text": txt})
        speech_times.append(t_speak); last_speech_t = t_speak; last_text = txt
    # answer_check entries scheduled above
    extra = []
    for e in list(evs):
        pass
    # convert pending answer-check pseudo events: handled via actions list generated in loop? add explicit ones
    # (the pending dict entry above was appended to pending; generate its action here)
    for p in pending:
        if p.get("kind") == "answer_check":
            if p["t_ms"] - last_speech_t < 5500 or (p["text"] == last_text and p["t_ms"] - last_speech_t < 60000):
                continue
            if len([x for x in speech_times if p["t_ms"] - x < 60000]) >= 4:
                continue
            extra.append({"id": p["id"], "t_ms": p["t_ms"], "action": "speak", "text": p["text"]})
            speech_times.append(p["t_ms"]); last_speech_t = p["t_ms"]; last_text = p["text"]
    actions.extend(extra)
    actions.sort(key=lambda a: (a["t_ms"], a["id"]))
    return actions


def evaluate(name, evs, actions):
    speech = [a for a in actions if a["action"].startswith("speak")]
    interrupts = [a for a in speech if active_dialogue(evs, a["t_ms"])]
    important = [e for e in evs if e["importance"] >= 80]
    covered = 0
    for e in important:
        if any(a["id"] == e["id"] or (e["kind"] != "dialogue" and abs(a["t_ms"] - e["t_ms"]) <= 3000) for a in actions):
            covered += 1
    silent = len(important) - covered
    # repetition: same text twice within 60s
    reps = 0
    last_t = {}
    for a in speech:
        if a["text"] in last_t and a["t_ms"] - last_t[a["text"]] < 60000:
            reps += 1
        last_t[a["text"]] = a["t_ms"]
    answer_checks = [a for a in actions if "答え合わせ" in a.get("text", "")]
    # per minute peak
    counts = {}
    for a in speech:
        m = int(a["t_ms"] // 60000)
        counts[m] = counts.get(m, 0) + 1
    durations_min = (max(e["t_ms"] for e in evs) - min(e["t_ms"] for e in evs)) / 60000
    return {
        "policy": name, "events": len(evs), "important_events": len(important),
        "gestures": sum(1 for a in actions if a["action"].startswith("gesture")),
        "speech_acts": len(speech),
        "speech_per_min": round(len(speech) / durations_min, 2),
        "interruptions": len(interrupts),
        "interruption_rate": round(len(interrupts) / max(1, len(speech)), 3),
        "important_coverage": round(covered / max(1, len(important)), 3),
        "over_silence_rate": round(silent / max(1, len(important)), 3),
        "repetition_violations": reps,
        "prediction_answer_checks": len(answer_checks),
        "peak_speech_per_min": max(counts.values()) if counts else 0,
        "actions": actions,
    }


def main():
    evs = events()
    res_b = evaluate("P0_reactive_rule_baseline", evs, run_policy_baseline(evs))
    t0 = time.perf_counter()
    acts = run_policy_two_stage(evs)
    us_per_event = (time.perf_counter() - t0) * 1e6 / len(evs)
    res_p = evaluate("P6_two_stage_rules", evs, acts)
    res_p["policy_latency_us_per_event"] = round(us_per_event, 1)
    out = {"events": evs, "results": [res_b, res_p]}
    (RESULTS / "autonomy_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    for r in (res_b, res_p):
        print({k: v for k, v in r.items() if k != "actions"})


if __name__ == "__main__":
    main()
