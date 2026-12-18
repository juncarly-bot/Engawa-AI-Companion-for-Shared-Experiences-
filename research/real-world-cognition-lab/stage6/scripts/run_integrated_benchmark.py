"""Stage-6 Phase 9 integrated benchmark: offline replay/throughput on real-film timelines.
Uses real film durations and full cut timelines (Stage5 artifacts); module costs are taken from
measured Stage5/6 per-unit timings (T4/CPU as noted). Heavy models are NOT re-run end-to-end
for 60 minutes; this is an explicit offline replay benchmark, distinct from live real-time run.
5/15/30 min are distinct prefixes of the concatenated 3-film timeline; 60 min is a CONSTRUCTED
loop of the 33.07-min timeline (clearly labeled)."""
from __future__ import annotations
import json, time
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE6 = HERE.parents[0]
LAB = STAGE6.parents[0]
STAGE5 = LAB / "stage5"
R = STAGE6 / "results"


def load(p, d=None):
    p = Path(p)
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else d


def main():
    media = load(STAGE5 / "results" / "media_info.json")
    scene = load(STAGE5 / "results" / "video_scene_metrics.json")
    tracking = load(STAGE5 / "results" / "tracking_metrics.json")
    vad = load(STAGE5 / "results" / "audio_vad.json")
    audio_ev = load(R / "audio_event_metrics_v2.json")
    enh = load(R / "enhancement_asr_metrics.json")
    frame_sel = load(R / "frame_selection.json")
    game = load(R / "game_metrics.json")
    seqs = ["bbb", "tos", "ed"]
    durs = {k: media["films"][k]["duration_s"] for k in seqs}
    cuts = {k: scene["scene_additional"][k]["ref_cut_times"] for k in seqs}
    # concatenate real films timeline
    timeline_cuts = []; offset = 0.0; spans = []
    for k in seqs:
        spans.append((offset, offset + durs[k], k))
        for t in cuts[k]: timeline_cuts.append(offset + float(t))
        offset += durs[k]
    total_real_s = offset
    # measured per-unit costs
    vad_rtf = float(np.mean([vad["films"][k]["vad_realtime_factor"] for k in seqs]))
    speech_frac = float(np.mean([vad["films"][k]["speech_fraction"] for k in seqs]))
    # Whisper-small enhanced/noisy RTF from Stage6 enhancement if present, else Stage5 clean
    wh_rtf = None; wh_src = None
    if enh and enh.get("models", {}).get("small"):
        c = enh["models"]["small"]["conditions"]
        # use snr0 unet if present else clean noisy
        key = "snr0:unet" if "snr0:unet" in c else ("clean:noisy" if "clean:noisy" in c else None)
        if key:
            # latency_mean / approx clip duration ~? RTF not stored; approximate from clean latency /13.0s Stage5 (same model)
            wh_rtf = c[key]["latency_mean_s"] / 13.0; wh_src = "stage6:" + key + " latency/13s(avg clip)"
    if wh_rtf is None:
        wh_rtf = load(STAGE5 / "results" / "whisper_stress.json")["models"]["small"]["conditions"]["clean"]["rtf"]; wh_src = "stage5:small_clean_rtf"
    # CRNN audio event cost: batch per clip from stage6 if present (5s window) else estimate 10ms/window
    crnn_rtf = None; crnn_ms = None
    if audio_ev and "crnn_v2" in audio_ev:
        crnn_ms = audio_ev["crnn_v2"].get("single_latency_ms", 2.04); crnn_rtf = audio_ev["crnn_v2"].get("rtf")
    if crnn_rtf is None: crnn_rtf = 0.002; crnn_ms = 10.0
    # frame selection per-film feature extraction cost (Stage6 frame script elapsed / frames)
    fs_cost_ms = []
    if frame_sel and "films" in frame_sel:
        for k in seqs:
            f = frame_sel["films"].get(k)
            if f and f.get("elapsed_s") and f.get("n_frames"):
                fs_cost_ms.append(1000.0 * f["elapsed_s"] / f["n_frames"])
    fs_ms_default = float(np.mean(fs_cost_ms)) if fs_cost_ms else 15.0
    # selected fraction: best method per frame_selection if present
    sel_frac = 0.10
    fs_method = "default_assumed_0.10"
    if frame_sel and frame_sel.get("methods"):
        best_name = max(frame_sel["methods"].items(), key=lambda kv: kv[1].get("f1", 0))[0]
        sel_frac = float(frame_sel["methods"][best_name].get("selected_fraction", 0.10)); fs_method = best_name
    # tracking cost per frame (Stage5 T4 YOLOS+CLIP per film)
    track_ms = []
    if tracking:
        for k in seqs:
            t = tracking["tracking_segments"][k]["_timing"]
            track_ms.append(t.get("total_perception_plus_tracker_ms_mean_estimate", 45.0))
    track_ms_default = float(np.mean(track_ms)) if track_ms else 45.0  # T4 GPU
    # memory/retrieval CPU cost measured from submission v2 local test (~1.45 ms/query)
    mem_ms = 1.45
    windows_per_min = 60  # 5s window, 1s hop
    rows = []
    for minutes, constructed in [(5, False), (15, False), (30, False), (60, True)]:
        dur_s = minutes * 60.0
        # gather real cut events in window; if constructed 60 loop timeline
        cut_ts = []
        if not constructed:
            cut_ts = [t for t in timeline_cuts if t < dur_s]
        else:
            reps = int(np.ceil(dur_s / total_real_s))
            for r in range(reps):
                for t in timeline_cuts:
                    tt = r * total_real_s + t
                    if tt < dur_s: cut_ts.append(tt)
        cut_ts = sorted(cut_ts)
        n_cuts = len(cut_ts)
        # simulated audio event triggers at fixed 1/min plus speech segments proxy (count only, not used for precision)
        n_audio_windows = int(minutes * windows_per_min * (dur_s / dur_s))  # 60 windows/min over full stream
        n_speech_s = dur_s * speech_frac
        # module times (seconds)
        n_sampled_frames = dur_s * 2.0  # 2fps sampling (frame selection evaluated at 2fps)
        n_selected_frames = n_sampled_frames * sel_frac
        t_frameselect = n_sampled_frames * fs_ms_default / 1000.0
        t_track = n_selected_frames * track_ms_default / 1000.0
        t_vad = dur_s * vad_rtf
        t_audio_event = dur_s * crnn_rtf  # continuous audio event model over whole stream (CRNN RTF)
        t_asr = n_speech_s * wh_rtf + (n_speech_s / 8.0) * 0.15  # whisper + chunk overhead proxy (8s chunks)
        # CPU actual event/state/memory/reaction loop on cut events
        t0 = time.perf_counter(); memory = []; states = {}; reactions = 0
        for i, t in enumerate(cut_ts):
            ev = {"id": f"cut_{i}", "t": t, "type": "scene_cut", "text": f"シーン切替 時刻 {t:.1f}秒"}
            memory.append(ev); states["last_cut"] = t
            if i % 5 == 0:
                # simple memory retrieval query
                q = "直近のシーン切替"
                _ = max(memory[-20:], key=lambda x: x["t"])
            if i % 4 == 0: reactions += 1
        t_logic = time.perf_counter() - t0
        total = t_frameselect + t_track + t_vad + t_audio_event + t_asr + t_logic + n_cuts * mem_ms / 1000.0
        rows.append({"minutes": minutes, "constructed_loop_60min": constructed, "media_seconds": dur_s, "cut_events": n_cuts, "selected_frames_2fps": round(n_selected_frames, 1),
                     "audio_windows": n_audio_windows, "speech_seconds_est": round(n_speech_s, 1), "reaction_candidates": reactions,
                     "module_seconds": {"frame_selection_2fps": round(t_frameselect, 2), "detect_track_selected_frames_T4": round(t_track, 2), "vad_cpu": round(t_vad, 2),
                                        "audio_event_crnn": round(t_audio_event, 2), "whisper_small_est": round(t_asr, 2), "event_state_memory_reaction_cpu_actual": round(t_logic, 4), "retrieval_overhead": round(n_cuts * mem_ms / 1000.0, 4)},
                     "total_processing_seconds": round(total, 2), "realtime_factor": round(total / dur_s, 4), "realtime_playback_feasible_T4": bool(total < dur_s)})
        # module ablations (time saved, proxy events lost)
        if minutes == 30:
            base = total
            abl = {"full": round(total, 2),
                   "without_tracking": round(base - t_track, 2),
                   "without_audio_event": round(base - t_audio_event, 2),
                   "without_vad_and_asr": round(base - t_vad - t_asr, 2),
                   "without_frame_selection_all_frames": round(base - t_track + dur_s * 2.0 * track_ms_default / 1000.0, 2),
                   "without_event_state_memory_logic": round(base - t_logic - n_cuts * mem_ms / 1000.0, 2)}
            abl["note"] = "modelled durations: removing a module saves its processing time but loses corresponding event streams (tracking visual identities, audio events, speech) - not re-executed"
        else: abl = None
        rows[-1]["ablation_30min"] = abl
    out = {"note": "OFFLINE REPLAY/THROUGHPUT benchmark on real film durations and real cut timelines; module costs use measured Stage5/6 per-unit timings (T4 for neural visual/audio/ASR; CPU for VAD/logic/memory). Not a live end-to-end 60min run. 5/15/30min are distinct prefixes of 3-film (33.07min) timeline; 60min is a CONSTRUCTED loop of the same 3 films.",
           "inputs": {"film_seconds": durs, "total_real_timeline_min": round(total_real_s / 60, 2), "frame_select_feature_ms_per_sampled_frame": round(fs_ms_default, 2), "frame_select_method": fs_method, "selected_fraction": sel_frac,
                      "tracking_ms_per_selected_frame_T4": round(track_ms_default, 2), "vad_rtf_cpu": round(vad_rtf, 5), "speech_fraction_mean": round(speech_frac, 4),
                      "whisper_small_rtf_source": wh_src, "whisper_small_rtf_used": round(wh_rtf, 5), "crnn_rtf": crnn_rtf, "crnn_ms_per_5s_window": crnn_ms, "memory_retrieval_ms_assumed_from_v2_local": mem_ms},
           "rows": rows, "comparison_stage5": {"stage5_did_not_run_5_15_30_60_min_continuous": True, "stage5_single_workload_reference": "MOT17/public detections and Stage5 film proxy at 45s segments; 5/15/30/60min continuous benchmark was not performed in Stage5"}}
    (R / "integrated_benchmark.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(out["rows"], ensure_ascii=False, indent=1)[:3000])
    print("INPUTS", json.dumps(out["inputs"], ensure_ascii=False))


if __name__ == "__main__":
    main()
