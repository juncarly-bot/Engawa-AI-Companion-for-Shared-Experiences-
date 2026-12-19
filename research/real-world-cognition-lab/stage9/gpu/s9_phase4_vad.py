"""Stage-9 Phase 4b: Silero VAD speech start/end evaluation on constructed speech+BGM mixtures from FSD50K speech clips and ESC-50 backgrounds.
No paid API; synthetic mixture timing is known exactly (constructed benchmark, not natural conversation GT).
Outputs -> /content/s9_outputs/phase4/vad_s9.json"""
import csv, json, math, random, sys, time
from pathlib import Path
import numpy as np, torch, soundfile as sf, librosa
sys.path.insert(0, "/content/s9_code")
import s9_common as C
OUT4 = C.OUT / "phase4"; OUT4.mkdir(parents=True, exist_ok=True)
SR = 16000; C.seed_all(949)
try:
    from silero_vad import load_silero_vad, get_speech_timestamps
except Exception:
    import subprocess; subprocess.run([sys.executable, "-m", "pip", "install", "-q", "silero-vad"], check=False, timeout=300)
    from silero_vad import load_silero_vad, get_speech_timestamps
vad_model = load_silero_vad(); C.log("silero vad loaded")

def load_wav(p, dur_s=5.0):
    w, sr = sf.read(str(p), dtype="float32")
    if w.ndim > 1: w = w.mean(1)
    if sr != SR: w = librosa.resample(w, orig_sr=sr, target_sr=SR)
    n = int(dur_s * SR)
    if len(w) < n: w = np.pad(w, (0, n - len(w)))
    return w[:n].astype(np.float32)

manifest = list(csv.DictReader((C.INPUTS / "fsd50k_selected_manifest.csv").open(encoding="utf-8")))
fsd_eval = [r for r in manifest if r["split"] == "eval"]
speech_rows = [r for r in fsd_eval if "speech" in (r.get("labels", "") + " " + r.get("label", "")).lower() or "speech" in str(r).lower()]
# manifest columns: split,fname,labels,mids,license,... labels might include Speech classes; fallback use explicit class list via mids from official labels? use labels text if present
C.log(f"FSD eval rows {len(fsd_eval)}, speech candidates {len(speech_rows)}")
if len(speech_rows) < 10:
    # use dev split speech rows too if eval has few
    speech_rows += [r for r in manifest if "speech" in str(r).lower()][:200]
esc_dir = C.WORK / "audio" / "ESC-50-master"; esc_rows = list(csv.DictReader((esc_dir / "meta" / "esc50.csv").open(encoding="utf-8")))
bg_cats = ["rain", "sea_waves", "crackling_fire", "crickets", "chirping_birds", "water_drops", "wind", "thunderstorm", "pouring_water", "church_bells", "clock_alarm", "clock_tick", "siren", "engine", "train", "helicopter", "chainsaw", "can_opening", "vacuum_cleaner", "washing_machine"]
bg_rows = [r for r in esc_rows if r["category"] in bg_cats]
rng = random.Random(949)
speech_wavs = []
for r in speech_rows:
    p = C.WORK / "audio" / "fsd50k" / r["split"] / f"{r['fname']}.wav"
    if p.exists():
        try: speech_wavs.append(load_wav(p, 4.0))
        except Exception: pass
    if len(speech_wavs) >= 80: break
bg_wavs = []
for r in bg_rows:
    p = esc_dir / "audio" / r["filename"]
    if p.exists():
        try: bg_wavs.append(load_wav(p, 5.0))
        except Exception: pass
C.log(f"speech wavs {len(speech_wavs)}, bg wavs {len(bg_wavs)}")

def vad_segments(x):
    try: vad_model.reset_states()
    except Exception: pass
    ts = get_speech_timestamps(torch.from_numpy(x), vad_model, sampling_rate=SR, threshold=0.5, min_speech_duration_ms=200, min_silence_duration_ms=250, return_seconds=True)
    return [(float(t["start"]), float(t["end"])) for t in ts]

def eval_speech(snr_db, n=40):
    stats = {"n": 0, "detected": 0, "onset_errs": [], "offset_errs": [], "fa_segments": 0, "total_dur": 0.0}
    for i in range(n):
        sw = speech_wavs[rng.randrange(len(speech_wavs))]; bw = bg_wavs[rng.randrange(len(bg_wavs))]
        total_s = 12.0; mix = np.zeros(int(total_s * SR), np.float32)
        for k in range(int(total_s * SR) // len(bw) + 1):
            st = k * len(bw); en = min(len(mix), st + len(bw)); mix[st:en] += bw[:en - st] * 0.5
        dur = rng.uniform(2.0, 4.0); onset = rng.uniform(1.5, 5.5); speech = sw[:int(dur * SR)]
        rms_b = np.sqrt(np.mean(mix[int(onset * SR):int((onset + dur) * SR)] ** 2)) + 1e-6; rms_s = np.sqrt(np.mean(speech ** 2)) + 1e-6
        g = rms_b / rms_s * 10 ** (-snr_db / 20.0)
        st = int(onset * SR); mix[st:st + len(speech)] += speech * g; mx = np.max(np.abs(mix));
        if mx > 0.98: mix *= 0.98 / mx
        segs = vad_segments(mix); gt0, gt1 = onset, onset + dur; stats["n"] += 1; stats["total_dur"] += total_s
        best = None; best_iou = 0.0
        for (a, b) in segs:
            inter = max(0.0, min(b, gt1) - max(a, gt0)); union = max(b, gt1) - min(a, gt0)
            iou = inter / max(1e-9, union)
            if iou > best_iou: best_iou = iou; best = (a, b)
        if best is not None and best_iou >= 0.1:
            stats["detected"] += 1; stats["onset_errs"].append(abs(best[0] - gt0)); stats["offset_errs"].append(abs(best[1] - gt1))
        stats["fa_segments"] += max(0, len(segs) - (1 if best is not None and best_iou >= 0.1 else 0))
    return {"snr_db": snr_db, "n": stats["n"], "segment_recall": round(stats["detected"] / max(1, stats["n"]), 4), "onset_mae_s": round(float(np.mean(stats["onset_errs"])), 3) if stats["onset_errs"] else None, "offset_mae_s": round(float(np.mean(stats["offset_errs"])), 3) if stats["offset_errs"] else None, "extra_segments_per_min": round(stats["fa_segments"] / max(1e-9, stats["total_dur"] / 60.0), 3)}

res = {"schema": "engawa-stage9-vad-v1", "note": "Silero VAD (MIT, ONNX) on constructed speech+background mixtures (FSD50K speech clips + ESC-50 background); synthetic timing GT, not natural conversation.", "model": "silero-vad", "mixtures": {}}
for snr in [10, 5, 0, -5]:
    res["mixtures"][str(snr)] = eval_speech(snr, n=40); C.log(f"VAD snr{snr}: {res['mixtures'][str(snr)]}")
# false-alarm test on pure background (no speech)
fa = 0; tot_segs = 0; seg_durs = 0.0; total = 0.0
for i in range(30):
    bw = bg_wavs[rng.randrange(len(bg_wavs))]; x = np.tile(bw, 2)[:int(10 * SR)]
    segs = vad_segments(x); fa += len(segs); tot_segs += len(segs); total += 10.0; seg_durs += sum(b - a for a, b in segs)
res["background_only"] = {"n_clips": 30, "total_s": total, "segments": tot_segs, "segments_per_min": round(tot_segs / (total / 60.0), 3), "speech_fraction_flagged": round(seg_durs / total, 4)}
(OUT4 / "vad_s9.json").write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
print("VAD_DONE=" + json.dumps({"bg": res["background_only"], "snr0": res["mixtures"]["0"]}))
