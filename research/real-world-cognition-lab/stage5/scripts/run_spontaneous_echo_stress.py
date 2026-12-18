"""Stage-5 CPU proxy: VAD microphone bleed / imperfect echo-cancellation stress test
on the Stage-2/3 synthetic autonomy streams. Echo intervals (video audio captured by mic)
are injected into VAD observations; measures important speech-response coverage vs
interruption tradeoff. Proxy simulation only, not real users/real devices."""
from __future__ import annotations
import copy, json, hashlib, sys
from collections import defaultdict
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE5 = HERE.parents[0]
LAB = STAGE5.parents[0]
STAGE2 = LAB.parents[0] / "continuous-cognition-lab" / "stage2"
STAGE3 = LAB.parents[0] / "continuous-cognition-lab" / "stage3"
sys.path.insert(0, str(STAGE2 / "scripts")); sys.path.insert(0, str(STAGE3 / "scripts"))
from run_stage2_autonomy import build_stream, observe_stream  # noqa: E402
from run_autonomy_emotion_eval import run_policy, evaluate, speaking_at  # noqa: E402

RESULTS = STAGE5 / "results"; RESULTS.mkdir(exist_ok=True)


def add_echo(obs, p, tail_ms=300, seed=42):
    o = copy.deepcopy(obs)
    extra = []
    for i, s in enumerate(o.get("speech_intervals", [])):
        h = int(hashlib.sha256(f"{seed}:{s.get('id')}:{i}".encode()).hexdigest()[:8], 16) / 0xFFFFFFFF
        if h < p:
            extra.append({"id": f"echo_{s.get('id')}_{i}", "start": s["start"], "end": s["end"] + tail_ms})
    o["speech_intervals"] = list(o.get("speech_intervals", [])) + extra
    return o, len(extra), len(obs.get("speech_intervals", []))


def speech_response_metrics(stream, actions):
    evs = stream["events"]
    imp = [e for e in evs if e["is_important"] and e["kind"] in ("episode", "prediction")]
    cov_speech = sum(1 for e in imp if any(a["id"] == e["id"] and a["action"] == "speak" for a in actions))
    cov_any = sum(1 for e in imp if any(a["id"] == e["id"] for a in actions))
    return {"important_speech_response_rate": round(cov_speech / max(1, len(imp)), 3), "important_any_response_rate": round(cov_any / max(1, len(imp)), 3),
            "important_n": len(imp)}


def main():
    streams = build_stream()
    rows = []
    tails = [300, 1500, 3000]
    for delayed in [False, True]:
        cond = "delayed_drop_15pct" if delayed else "on_time"
        for tail_ms in tails:
            for p in [0.0, 0.25, 0.5, 0.75, 1.0]:
                agg = defaultdict(list); echo_counts = []
                for st in streams:
                    obs = observe_stream(st, delayed_drop=delayed, seed=42)
                    for pol in ["two_stage_asr", "two_stage_vad"]:
                        obs2 = obs
                        if pol == "two_stage_vad":
                            obs2, n_echo, n_sp = add_echo(obs, p, tail_ms=tail_ms); echo_counts.append((n_echo, n_sp))
                        acts, pend = run_policy(obs2, pol, vad_enabled=(pol == "two_stage_vad"))
                        ev = evaluate(obs2, pol, acts, pend)
                        ev.update(speech_response_metrics(obs2, acts))
                        ev.update({"echo_rate": p, "echo_tail_ms": tail_ms, "policy": pol, "condition": cond, "work": st["work"],
                                   "vad_echo_intervals": n_echo if pol == "two_stage_vad" else 0})
                        rows.append(ev)
                for pol in ["two_stage_asr", "two_stage_vad"]:
                    rr = [r for r in rows if r["condition"] == cond and r["policy"] == pol and r["echo_rate"] == p and r["echo_tail_ms"] == tail_ms]
                    agg[pol] = {"important_any_response_rate": round(float(np.mean([r["important_any_response_rate"] for r in rr])), 3),
                                "important_speech_response_rate": round(float(np.mean([r["important_speech_response_rate"] for r in rr])), 3),
                                "interruption_rate": (None if all(r["interruption_rate"] is None for r in rr) else round(float(np.mean([r["interruption_rate"] for r in rr if r["interruption_rate"] is not None])), 3)),
                                "speech_n": round(float(np.mean([r["speech_n"] for r in rr])), 2),
                                "gesture_n": round(float(np.mean([r["gesture_n"] for r in rr])), 2),
                                "repetition_violations": round(float(np.mean([r["repetition_violations"] for r in rr])), 2),
                                "cancellations_wait_gt3s": round(float(np.mean([r.get("cancellations", {}).get("wait_gt_3s", 0) for r in rr])), 2),
                                "cancellations_repeat": round(float(np.mean([r.get("cancellations", {}).get("repeat_suppressed", 0) for r in rr])), 2)}
                print(cond, "tail", tail_ms, "echo", p, json.dumps(agg, ensure_ascii=False), flush=True)
    out = {"note": "PROXY simulation on synthetic autonomy streams: video-audio speech intervals are probabilistically duplicated as VAD echo detections with tail extension (mic bleed / imperfect AEC). ASR-path is kept echo-free in this simulation (optimistic ASR-only reference); not real device/user evaluation.",
           "rows": rows,
           "summary": {f"{cond}:tail{tail}:echo{p}:{pol}": {k: (round(float(np.mean([r[k] for r in rows if r['condition'] == cond and r['policy'] == pol and r['echo_rate'] == p and r['echo_tail_ms'] == tail and r.get(k) is not None])), 3) if any(r.get(k) is not None for r in rows if r['condition'] == cond and r['policy'] == pol and r['echo_rate'] == p and r['echo_tail_ms'] == tail) else None)
                        for k in ("important_any_response_rate", "important_speech_response_rate", "interruption_rate", "speech_n", "gesture_n", "repetition_violations", "cancellations_wait_gt3s")}
                       for cond in ["on_time", "delayed_drop_15pct"] for tail in tails for p in [0.0, 0.25, 0.5, 0.75, 1.0] for pol in ["two_stage_asr", "two_stage_vad"]}}
    (RESULTS / "spontaneous_echo_stress.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(out["summary"], ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
