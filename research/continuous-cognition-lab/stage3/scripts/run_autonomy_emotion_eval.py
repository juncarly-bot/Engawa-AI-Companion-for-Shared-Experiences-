"""Phase 7: Causal online autonomy with immediate VAD speech suppression and
emotion/afterglow continuity (proxy metrics only; no human naturalness evaluation)."""
from __future__ import annotations
import copy, json, math, random, sys
from collections import defaultdict
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]
COG = HERE.parents[1]
STAGE2 = COG / "stage2"
sys.path.insert(0, str(STAGE2 / "scripts"))
from run_stage2_autonomy import build_stream, observe_stream, speaking_at, silence_since  # noqa: E402

RESULTS = STAGE3 / "results"; RESULTS.mkdir(exist_ok=True)
POS = ("ゴール", "完了", "勝利", "成功", "開いた", "90点", "返して", "嬉し", "笑")
NEG = ("失敗", "負け", "爆発", "落雷", "焦げ", "怖い", "すまなかった", "だめ", "悲し", "ごめん", "傷つけ")


def polarity(text):
    p = sum(1 for k in POS if k in text); n = sum(1 for k in NEG if k in text)
    if p > n: return 1.0
    if n > p: return -1.0
    return 0.0


def run_policy(stream, policy, vad_enabled=False):
    evs = sorted(stream["events"], key=lambda e: (e["available_ms"], e["id"]))
    speech = stream["speech_intervals"]
    text_arrival = {e["id"]: e["available_ms"] for e in evs}
    # VAD observation: speech active intervals start+100ms, end (no ASR text needed)
    vad_intervals = [{"id": s["id"], "start": s["start"] + 100, "end": s["end"]} for s in speech]

    def observed_speech_until(t):
        return [s for s in speech if text_arrival.get(s["id"], 10**18) <= t]

    def vad_active(t):
        return any(v["start"] <= t < v["end"] for v in vad_intervals)

    def vad_silence(t):
        # time since last VAD speech end at/before t
        ends = [v["end"] for v in vad_intervals if v["start"] <= t and v["end"] <= t]
        return (t - max(ends)) if ends else 10**18

    actions = []
    pending = []
    last_gesture = {}
    last_speech_t = -10**9
    last_by_text = {}
    if evs:
        t0 = min(e["available_ms"] for e in evs); t1 = max(e["media_ms"] for e in evs) + 5000
        clock = sorted(set([e["available_ms"] for e in evs] + list(range(t0, t1, 100))))
    else:
        clock = []

    def try_speak(t):
        nonlocal last_speech_t
        keep = []
        for p in pending:
            if t - p["trigger"] > 3000:
                p["cancelled"] = "wait_gt_3s"; keep.append(p); continue
            if p.get("cancelled"):
                keep.append(p); continue
            if vad_enabled:
                # immediate VAD gate: never speak while VAD sees speech; require 700ms VAD silence
                if vad_active(t) or vad_silence(t) < 700:
                    keep.append(p); continue
            else:
                obs = observed_speech_until(t)
                if speaking_at(obs, t): keep.append(p); continue
                if silence_since(obs, t) < 700: keep.append(p); continue
            if p["text"] in last_by_text and t - last_by_text[p["text"]] < 60000:
                p["cancelled"] = "repeat_suppressed"; keep.append(p); continue
            actions.append({"id": p["event"]["id"], "t_ms": t, "action": "speak", "text": p["text"], "kind": "speech"})
            last_speech_t = t; last_by_text[p["text"]] = t; p["spoken"] = True; keep.append(p)
        pending[:] = [p for p in keep if not p.get("spoken") and not p.get("cancelled")]

    for t in clock:
        for e in [x for x in evs if x["available_ms"] == t]:
            imp = e["importance"]
            if policy == "always_silent": continue
            if policy == "always_nod":
                actions.append({"id": e["id"], "t_ms": t, "action": "gesture", "text": "nod", "kind": "gesture"}); continue
            if policy == "immediate_speech":
                if imp >= 75 and t - last_speech_t >= 20000:
                    actions.append({"id": e["id"], "t_ms": t, "action": "speak", "text": "この場面すごいね", "kind": "speech"})
                    last_speech_t = t
                continue
            # two-stage policy (with or without VAD gate for speech timing)
            cands = ["wide_eyes", "lean_in", "nod"] if imp >= 75 else (["nod", "lean_in"] if e["emotion"] >= 50 and e["modality"] in ("visual", "audio") else [])
            g = next((c for c in cands if t - last_gesture.get(c, -10**9) >= 8000), None)
            if g:
                actions.append({"id": e["id"], "t_ms": t, "action": "gesture", "text": g, "kind": "gesture"}); last_gesture[g] = t
            if imp >= 75 and not e["somber"]:
                # immediate VAD-gated policy suppresses scheduling while speech active even before ASR arrives
                if any(k in e["text"] for k in ("ゴール", "完了", "90点", "開いた", "解の公式", "返して")):
                    txt = "ここ、大切な場面だね"
                elif any(k in e["text"] for k in ("雷", "爆発", "落雷", "失敗")):
                    txt = "今の音と画面、びっくりしたね"
                else:
                    txt = "一緒に見てて嬉しい場面だね"
                pending.append({"event": e, "trigger": t, "text": txt})
        if policy == "two_stage_vad":
            try_speak(t)
        elif policy == "two_stage_asr":
            try_speak(t)
    return actions, pending


def evaluate(stream, policy, actions, pending=None):
    evs = stream["events"]; speech = stream["speech_intervals"]
    spoken = [a for a in actions if a["action"] == "speak"]; gestures = [a for a in actions if a["action"] == "gesture"]
    imp = [e for e in evs if e["is_important"] and e["kind"] in ("episode", "prediction")]
    low = [e for e in evs if e["silence_recommended"] and e["kind"] == "episode"]
    cov = sum(1 for e in imp if any(a["id"] == e["id"] for a in actions))
    cov_g = sum(1 for e in imp if any(a["id"] == e["id"] and a["kind"] == "gesture" for a in actions))
    over = sum(1 for e in low if any(a["id"] == e["id"] and a["kind"] == "speech" for a in actions))
    inter = sum(1 for a in spoken if speaking_at(speech, a["t_ms"]))
    reps = 0; last = {}
    for a in spoken:
        if a["text"] in last and a["t_ms"] - last[a["text"]] < 60000: reps += 1
        last[a["text"]] = a["t_ms"]
    delays = sorted([max(0, a["t_ms"] - next((e["media_ms"] for e in evs if e["id"] == a["id"]), a["t_ms"])) for a in actions])
    canc = defaultdict(int)
    for p in (pending or []):
        if p.get("cancelled"): canc[p["cancelled"]] += 1
    return {"policy": policy, "important_n": len(imp), "important_coverage": round(cov / max(1, len(imp)), 3),
            "important_gesture_rate": round(cov_g / max(1, len(imp)), 3),
            "over_silence_rate": round(1 - cov / max(1, len(imp)), 3),
            "overreaction_on_low_salience": round(over / max(1, len(low)), 3),
            "speech_n": len(spoken), "gesture_n": len(gestures), "repetition_violations": reps,
            "interruptions": inter, "interruption_rate": round(inter / len(spoken), 3) if spoken else None,
            "median_delay_ms": round(float(np.median(delays)), 0) if delays else None,
            "p95_delay_ms": round(float(np.percentile(delays, 95)), 0) if delays else None,
            "cancellations": dict(canc)}


def emotion_metrics(stream):
    """Compare decaying emotion state vs reset-per-event on afterglow and continuity."""
    evs = sorted(stream["events"], key=lambda e: e["media_ms"])
    vals = [(e["media_ms"], polarity(e["text"]) * (0.4 + 0.6 * e["emotion"] / 100.0), e["emotion"] / 100.0) for e in evs]
    if not vals: return {}
    out = {}
    for label, lam in [("no_memory_reset", 0.0), ("decay_half_life_10s", math.log(2) / 10.0), ("decay_half_life_30s", math.log(2) / 30.0)]:
        t_prev = vals[0][0]; state = 0.0; arous = 0.0
        series = []
        for t, v, a in vals:
            dt = (t - t_prev) / 1000.0; t_prev = t
            decay = math.exp(-lam * dt) if lam > 0 else 0.0
            state = decay * state + (1 - decay) * v if lam > 0 else v
            arous = decay * arous + (1 - decay) * a if lam > 0 else a
            series.append((t, state, arous, v, a))
        # afterglow: residual state abs on zero-valence events; continuity: mean abs diff between consecutive states
        zero_res = [abs(s) for _, s, _, v, _ in series if v == 0.0]
        diffs = [abs(series[i][1] - series[i - 1][1]) for i in range(1, len(series))]
        xs = [s for _, s, _, _, _ in series]; ys = [v for _, _, _, v, _ in series]
        if len(series) > 2 and np.std(xs) > 1e-9 and np.std(ys) > 1e-9:
            corr = float(np.corrcoef(xs, ys)[0, 1])
        else:
            corr = 0.0
        out[label] = {"afterglow_mean_abs_on_neutral": round(float(np.mean(zero_res)), 4) if zero_res else 0.0,
                      "continuity_mean_abs_change": round(float(np.mean(diffs)), 4),
                      "state_valence_corr": round(corr, 4)}
    return out


def main():
    streams = build_stream()
    rows = []
    emo = {}
    for delayed in [False, True]:
        cond = "delayed_drop_15pct" if delayed else "on_time"
        agg = defaultdict(list)
        for st in streams:
            obs = observe_stream(st, delayed_drop=delayed, seed=42)
            emo_key = f"{cond}:{st['work']}"
            emo[emo_key] = emotion_metrics(st)
            for pol in ["always_silent", "always_nod", "immediate_speech", "two_stage_asr", "two_stage_vad"]:
                acts, pend = run_policy(obs, pol, vad_enabled=(pol == "two_stage_vad"))
                ev = evaluate(obs, pol, acts, pend)
                ev.update({"condition": cond, "work": st["work"]}); rows.append(ev)
        for pol in ["always_silent", "always_nod", "immediate_speech", "two_stage_asr", "two_stage_vad"]:
            rr = [r for r in rows if r["condition"] == cond and r["policy"] == pol]
            agg[pol] = {"important_coverage": round(float(np.mean([r["important_coverage"] for r in rr])), 3),
                        "over_silence_rate": round(float(np.mean([r["over_silence_rate"] for r in rr])), 3),
                        "overreaction_on_low_salience": round(float(np.mean([r["overreaction_on_low_salience"] for r in rr])), 3),
                        "speech_n": round(float(np.mean([r["speech_n"] for r in rr])), 2),
                        "gesture_n": round(float(np.mean([r["gesture_n"] for r in rr])), 2),
                        "repetition_violations": round(float(np.mean([r["repetition_violations"] for r in rr])), 2),
                        "interruptions_total": sum(r["interruptions"] for r in rr),
                        "interruption_rate": (None if all(r["interruption_rate"] is None for r in rr) else round(float(np.mean([r["interruption_rate"] for r in rr if r["interruption_rate"] is not None])), 3)),
                        "median_delay_ms": (round(float(np.mean([r["median_delay_ms"] for r in rr if r["median_delay_ms"] is not None])), 1) if any(r["median_delay_ms"] is not None for r in rr) else None),
                        "p95_delay_ms": (round(float(np.mean([r["p95_delay_ms"] for r in rr if r["p95_delay_ms"] is not None])), 1) if any(r["p95_delay_ms"] is not None for r in rr) else None)}
        # summarize emotion across works
        keys = next(iter(emo.values())).keys()
        emo_agg = {}
        for cond_name in ["on_time", "delayed_drop_15pct"]:
            # recompute matched condition
            pass
        print(cond, json.dumps(agg, ensure_ascii=False, indent=2))
    # aggregate emotion separately (same across delayed; use on_time)
    emo_agg = {}
    on_emo = [v for k, v in emo.items() if k.startswith("on_time:")]
    for label in on_emo[0]:
        emo_agg[label] = {m: round(float(np.mean([v[label][m] for v in on_emo])), 4) for m in on_emo[0][label]}
    # aggregate rows by condition/policy
    summary = {}
    for cond in ["on_time", "delayed_drop_15pct"]:
        for pol in ["always_silent", "always_nod", "immediate_speech", "two_stage_asr", "two_stage_vad"]:
            rr = [r for r in rows if r["condition"] == cond and r["policy"] == pol]
            summary[f"{cond}:{pol}"] = {
                "important_coverage": round(float(np.mean([r["important_coverage"] for r in rr])), 3),
                "important_gesture_rate": round(float(np.mean([r["important_gesture_rate"] for r in rr])), 3),
                "over_silence_rate": round(float(np.mean([r["over_silence_rate"] for r in rr])), 3),
                "overreaction_on_low_salience": round(float(np.mean([r["overreaction_on_low_salience"] for r in rr])), 3),
                "speech_n": round(float(np.mean([r["speech_n"] for r in rr])), 2),
                "gesture_n": round(float(np.mean([r["gesture_n"] for r in rr])), 2),
                "repetition_violations": round(float(np.mean([r["repetition_violations"] for r in rr])), 2),
                "interruptions_total": sum(r["interruptions"] for r in rr),
                "interruption_rate": (None if all(r["interruption_rate"] is None for r in rr) else round(float(np.mean([r["interruption_rate"] for r in rr if r["interruption_rate"] is not None])), 3)),
                "median_delay_ms": (round(float(np.mean([r["median_delay_ms"] for r in rr if r["median_delay_ms"] is not None])), 1) if any(r["median_delay_ms"] is not None for r in rr) else None),
                "p95_delay_ms": (round(float(np.mean([r["p95_delay_ms"] for r in rr if r["p95_delay_ms"] is not None])), 1) if any(r["p95_delay_ms"] is not None for r in rr) else None),
            }
    (RESULTS / "autonomy_emotion_eval.json").write_text(json.dumps({"proxy_only_no_human_eval": True, "summary": summary, "emotion_continuity": emo_agg, "rows": rows}, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"summary": summary, "emotion": emo_agg}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
