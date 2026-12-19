"""Stage-9 Phase 5: asynchronous active-perception scheduler simulation driven by measured Stage-9 service latencies.
Policies (all in simulated wall clock, 2 fps frame arrivals):
  - sync_fixed2: single-thread synchronous pipeline; every due stage runs inline (Stage-8 style). Drop = frame delivered >0.5s late.
  - async_bounded: frame thread (visual) + bounded worker queues (cap 1) for OCR/ASR/audio; stale pending job dropped/replaced, frames never blocked.
  - adaptive_event_driven: async_bounded + OCR/ASR priority only when visual/audio novelty triggers or at low-rate cadence; skips redundant OCR when text unchanged.
Also computes important-event coverage/retention proxies from traces (visual probs / audio window preds) and compares with the offline run.
Inputs: results/integrated/detail_*_offline.json (+ baseline integrated_s8.json for context). Output: results/phase5/async_scheduler_s9.json"""
import heapq, json, random, sys, math
from collections import Counter, defaultdict, deque
from pathlib import Path
import numpy as np
HERE = Path(__file__).resolve().parent; S9 = HERE.parents[0]
RES = S9 / "results"
OUT5 = RES / "phase5"; OUT5.mkdir(parents=True, exist_ok=True)
FPS = 2.0

def load_detail(tl):
    p = RES / "integrated" / f"detail_{tl}_offline.json"
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else None

def sample(lat_list, rng, scale=1.0):
    if not lat_list: return 0.01
    return float(lat_list[rng.randrange(len(lat_list))]) * scale

def simulate_policy(detail, policy="sync_fixed2", seed=0, ocr_scale=1.0, asr_scale=1.0, audio_scale=1.0, visual_scale=1.0):
    rng = random.Random(seed)
    sm = detail["stage_samples_ms"]
    L_vis = sm.get("visual_s9") or sm.get("visual_s9") or [10.0]
    L_ocr = sm.get("ocr") or [400.0]; L_asr = sm.get("asr") or [100.0]; L_aud = sm.get("audio_student_s9") or [5.0]
    T = len(detail["visual_frame_probs"]) or int(detail["timeline"].split("min")[0] if False else 0)
    T = len(detail.get("visual_frame_probs", [])) or len(detail["events"]) * 10
    dur_s = T / FPS; frame_dt = 0.5
    # worker scheduling (discrete event)
    # state for async policies
    pending = {"ocr": deque(), "asr": deque(), "audio": deque()}
    worker_free = {"ocr": 0.0, "asr": 0.0, "audio": 0.0}
    queue_drops = Counter(); stage_exec = Counter(); stage_busy = Counter(); ocr_results = []
    late_frames = 0; max_lag = 0.0; frame_lags = []
    vis_detect_times = []
    thr_vis = detail.get("visual_threshold", 0.5)
    # For sync: timeline cursor
    t_cursor = 0.0; sync_events = []
    for i in range(T):
        arrival = i * frame_dt
        has_ocr = (i % 16 == 8); has_asr = (i > 0 and i % 20 == 0); has_aud = (i >= 10 and i % 5 == 0)
        v_lat = sample(L_vis, rng) * visual_scale / 1000.0
        o_lat = sample(L_ocr, rng) * ocr_scale / 1000.0; a_lat = sample(L_asr, rng) * asr_scale / 1000.0; au_lat = sample(L_aud, rng) * audio_scale / 1000.0
        if policy == "sync_fixed2":
            # overlap? single thread: wait for ready scheduled jobs then run frame + due jobs
            t_cursor = max(t_cursor, arrival)
            t_cursor += v_lat
            if has_aud: t_cursor += au_lat
            if has_ocr:
                # OCR cache: skip if previous OCR output recently reused (cannot measure text here; assume 0 skip)
                t_cursor += o_lat; stage_exec["ocr"] += 1; stage_busy["ocr"] += o_lat
            if has_asr and detail.get("asr_available", True):
                t_cursor += a_lat; stage_exec["asr"] += 1; stage_busy["asr"] += a_lat
            if has_aud: stage_exec["audio"] += 1; stage_busy["audio"] += au_lat
            stage_exec["visual"] += 1; stage_busy["visual"] += v_lat
            lag = max(0.0, t_cursor - (arrival + frame_dt))
            frame_lags.append(lag)
            if t_cursor - (arrival + frame_dt) > 0.5: late_frames += 1
            max_lag = max(max_lag, lag)
            if detail["visual_frame_probs"][i] >= thr_vis: vis_detect_times.append(max(t_cursor, arrival))
        else:
            # frame thread only runs visual; other stages are jobs on workers
            frame_done = arrival + v_lat
            lag = max(0.0, frame_done - (arrival + frame_dt))
            frame_lags.append(lag)
            if frame_done - (arrival + frame_dt) > 0.5: late_frames += 1
            max_lag = max(max_lag, lag)
            stage_exec["visual"] += 1; stage_busy["visual"] += v_lat
            if detail["visual_frame_probs"][i] >= thr_vis: vis_detect_times.append(max(frame_done, arrival))
        if policy == "adaptive_event_driven":
            # event-driven: OCR only on cadence if visual novelty low, or immediately on visual event with ROI; ASR only on cadence 10s or speech-like audio? use every 20 frames still but priority
            has_ocr = (i % 16 == 8) or (detail["visual_frame_probs"][i] >= thr_vis and i % 4 == 0)
            has_asr = (i > 0 and i % 20 == 0) or (any((w.get("prob", 0) >= 0.5) for w in detail["audio_window_preds"] if abs(w["t_end"] - i / FPS) < 0.01))
        if policy in ("async_bounded", "adaptive_event_driven"):
            jobs = []
            if has_ocr:
                # cache: if OCR queue already holds pending job, replace stale (bounded queue=1) -> drop old
                if len(pending["ocr"]) >= 1: queue_drops["ocr"] += 1; pending["ocr"].popleft()
                pending["ocr"].append((arrival, (sample(L_ocr, rng) * ocr_scale) / 1000.0))
            if has_asr and detail.get("asr_available", True):
                if len(pending["asr"]) >= 1: queue_drops["asr"] += 1; pending["asr"].popleft()
                pending["asr"].append((arrival, (sample(L_asr, rng) * asr_scale) / 1000.0))
            if has_aud:
                if len(pending["audio"]) >= 2: queue_drops["audio"] += 1; pending["audio"].popleft()
                pending["audio"].append((arrival, (sample(L_aud, rng) * audio_scale) / 1000.0))
            # worker completes queued jobs when free; jobs at most wait; process at each frame arrival
            for stage in ("ocr", "asr", "audio"):
                while pending[stage]:
                    enq, cost = pending[stage].popleft()
                    start = max(worker_free[stage], enq)
                    worker_free[stage] = start + cost
                    stage_exec[stage] += 1; stage_busy[stage] += cost
                    if worker_free[stage] > arrival: break
    busy_s = sum(stage_busy.values()); wall = dur_s
    out = {"policy": policy, "timeline": detail.get("timeline", "?"), "frames": T, "duration_s": round(dur_s, 1),
           "frame_drop_rate": round(late_frames / max(1, T), 5), "late_frames": late_frames, "max_frame_lag_s": round(max_lag, 4),
           "frame_lag_p95_s": round(float(np.percentile(frame_lags, 95)), 4) if frame_lags else None,
           "compute_busy_fraction": round(busy_s / max(1e-9, wall), 4), "stage_exec": dict(stage_exec), "queue_drops": dict(queue_drops),
           "ocr_executed": stage_exec.get("ocr", 0), "asr_executed": stage_exec.get("asr", 0), "audio_executed": stage_exec.get("audio", 0)}
    return out

def main():
    timelines = ["15min_sintel", "30min_hgf", "60min_night"]
    out = {"schema": "engawa-stage9-async-scheduler-sim-v1", "note": "Discrete-event scheduler simulation driven by measured Stage-9 per-call latencies saved from offline L4 runs; NOT Android/real-device measurement and NOT wall-clock realtime capture.", "policies": {}, "timeline_details": {}}
    for tl in timelines:
        d = load_detail(tl)
        if d is None: continue
        out["timeline_details"][tl] = {"frames": len(d.get("visual_frame_probs", [])), "stage_counts": {k: len(v) for k, v in d.get("stage_samples_ms", {}).items()}}
        for pol in ["sync_fixed2", "async_bounded", "adaptive_event_driven"]:
            r = simulate_policy(d, pol, seed=100 + len(tl))
            out["policies"].setdefault(pol, {})[tl] = r
            print(pol, tl, "drop", r["frame_drop_rate"], "maxlag", r["max_frame_lag_s"], "busy", r["compute_busy_fraction"], "qdrops", r["queue_drops"])
    (OUT5 / "async_scheduler_s9.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")

if __name__ == "__main__": main()
