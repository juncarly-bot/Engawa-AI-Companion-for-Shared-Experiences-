"""Phase 3: Audio Recognition Upper-Bound Research on A100-80GB.

Benchmarks on FROZEN Phase 1 datasets:
  3.1 Multilingual ASR (JA/EN/ZH FLEURS) + BGM Overlap (+10/3/0 dB) + Demucs Vocal Separation A/B + Hallucination Stress:
      - Engawa Baseline: SenseVoiceSmall int8 (sherpa-onnx, language="ja" & "auto")
      - Upper-Bound: Whisper-large-v3-turbo (MIT, GPU)
      - Source Separation: Demucs htdemucs (MIT, GPU) -> SenseVoice / Whisper
  3.2 VAD & Speaker Turn Detection:
      - Engawa SoundWindow (-49 dB energy gate) vs Silero VAD (MIT)
  3.3 Acoustic Events & Game/Film SFX (ESC-50 Fold 4 test_id, Fold 5 test_ood + Game audio embeddings):
      - Engawa Baseline: YAMNet TFLite (exact 521->12 AcousticEvents mirror)
      - AST AudioSet (MIT/ast-finetuned-audioset-10-10-0.4593, BSD-3-Clause)
      - CLAP Zero-Shot (laion/larger_clap_general, Apache-2.0)
  3.4 Uncertain Emotion Estimation (Actor-disjoint RAVDESS test_id & test_ood):
      - SenseVoice emotion tag vs CLAP zero-shot vs Qwen2-Audio-7B-Instruct (Apache-2.0)

Outputs:
  - results/phase3_audio_metrics.json
  - results/game_audio_features.npz (cached YAMNet + CLAP features for Phase 4 & 5)
  - reports/AUDIO_BENCHMARK.csv
"""
from __future__ import annotations

import csv
import gc
import json
import re
import sys
import time
import unicodedata
from pathlib import Path
from typing import Dict, List, Tuple

import jiwer
import librosa
import numpy as np
import soundfile as sf
import torch
from sklearn.metrics import f1_score, precision_score, recall_score

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))
from baseline_engawa import EngawaAcousticEvents, EngawaSoundWindow, YAMNET_GROUPS

CACHE_DS = Path("/content/perception_lab_cache/datasets")
BASELINE_MODELS = Path("/content/perception_lab_cache/models/engawa_baseline")
RESULTS_DIR = Path("/content/Engawa/research/perception-lab/results")
REPORTS_DIR = Path("/content/Engawa/research/perception-lab/reports")
RESULTS_DIR.mkdir(parents=True, exist_ok=True)
REPORTS_DIR.mkdir(parents=True, exist_ok=True)

DEVICE = "cuda" if torch.cuda.is_available() else "cpu"
SR = 16000


def reset_gpu() -> None:
    gc.collect()
    if torch.cuda.is_available():
        torch.cuda.empty_cache()
        torch.cuda.reset_peak_memory_stats()


def gpu_mem_mb() -> float:
    return round(torch.cuda.max_memory_allocated() / (1024 * 1024), 1) if torch.cuda.is_available() else 0.0


def load_16k(path: str) -> np.ndarray:
    arr, sr = sf.read(path, dtype="float32")
    if arr.ndim > 1:
        arr = arr.mean(axis=1)
    if sr != SR:
        arr = librosa.resample(arr, orig_sr=sr, target_sr=SR)
    return arr.astype(np.float32)


def norm_asr(text: str, is_cjk: bool) -> str:
    t = unicodedata.normalize("NFKC", text or "").lower()
    t = re.sub(r"[^\w\s]", "", t, flags=re.UNICODE)
    if is_cjk:
        return re.sub(r"\s+", "", t)
    return re.sub(r"\s+", " ", t).strip()


def compute_cer(ref: str, hyp: str, is_cjk: bool) -> float:
    r, h = norm_asr(ref, is_cjk), norm_asr(hyp, is_cjk)
    if not r:
        return 0.0 if not h else 1.0
    if not h:
        return 1.0
    return float(jiwer.cer(r, h))


def compute_wer(ref: str, hyp: str) -> float:
    r, h = norm_asr(ref, False), norm_asr(hyp, False)
    if not r:
        return 0.0 if not h else 1.0
    if not h:
        return 1.0
    return float(jiwer.wer(r, h))


# ---------------------------------------------------------------------------
# 3.1 Multilingual ASR + BGM Overlap + Demucs Source Separation + Hallucination
# ---------------------------------------------------------------------------

def run_asr_and_demucs(fleurs: List[dict], mixed: List[dict]) -> List[dict]:
    print("\n=== [3.1] Multilingual ASR (JA/EN/ZH), BGM Overlap & Demucs Source Separation ===")
    import sherpa_onnx
    rows = []

    def make_sv(lang: str):
        return sherpa_onnx.OfflineRecognizer.from_sense_voice(
            model=str(BASELINE_MODELS / "model.int8.onnx"),
            tokens=str(BASELINE_MODELS / "tokens.txt"),
            num_threads=2,
            language=lang,
            use_itn=True,
        )

    sv_ja = make_sv("ja")
    sv_auto = make_sv("auto")

    def sv_decode(rec, wav: np.ndarray) -> Tuple[str, str, str, float]:
        t0 = time.perf_counter()
        s = rec.create_stream()
        s.accept_waveform(SR, wav)
        rec.decode_stream(s)
        res = s.result
        ms = (time.perf_counter() - t0) * 1000.0
        txt = (res.text or "").strip()
        emo = getattr(res, "emotion", "") or ""
        ev = getattr(res, "event", "") or ""
        return txt, emo, ev, ms

    # Evaluate SenseVoice (ja-locked vs auto) on Clean FLEURS test_ood (25 per lang = 75 real utterances!)
    clean_test = [r for r in fleurs if r["split"] == "test_ood"]
    for name, rec in [("SenseVoice_int8_ja_baseline", sv_ja), ("SenseVoice_int8_auto", sv_auto)]:
        for lang in ("ja_jp", "en_us", "cmn_hans_cn"):
            sub = [r for r in clean_test if r["lang"] == lang]
            is_cjk = lang in ("ja_jp", "cmn_hans_cn")
            errs, lats = [], []
            for r in sub:
                wav = load_16k(r["wav_path"])
                hyp, _, _, ms = sv_decode(rec, wav)
                errs.append(compute_cer(r["transcript"], hyp, is_cjk) if is_cjk else compute_wer(r["transcript"], hyp))
                lats.append(ms)
            rows.append({
                "task": "asr_clean_multilingual",
                "data_origin": "real_speech",
                "split": f"test_ood_{lang}",
                "model": name,
                "condition": "clean",
                "wer_or_cer": round(float(np.mean(errs)), 4),
                "metric_type": "CER" if is_cjk else "WER",
                "latency_ms": round(float(np.mean(lats)), 1),
                "peak_vram_mb": 0.0,
                "n_samples": len(sub),
            })
            print(f"  [{name:28s} | {lang}] {'CER' if is_cjk else 'WER'}={np.mean(errs):.3f} | {np.mean(lats):.0f}ms")

    # Demucs htdemucs vocal stem separation on BGM-overlap clips (90 clips: 3 langs x 10 utts x 3 SNRs!)
    overlap_recs = [r for r in mixed if r["task"] == "asr_bgm_overlap"]
    sep_cache_dir = Path("/content/perception_lab_cache/demucs_vocals")
    sep_cache_dir.mkdir(parents=True, exist_ok=True)

    reset_gpu()
    from demucs.pretrained import get_model
    from demucs.apply import apply_model
    demucs_model = get_model("htdemucs").to(DEVICE).eval()
    demucs_sr = demucs_model.samplerate
    vocal_idx = demucs_model.sources.index("vocals")
    demucs_lats = []
    for r in overlap_recs:
        out_p = sep_cache_dir / f"{r['id']}_vocals.wav"
        if out_p.exists():
            continue
        wav = load_16k(r["wav_path"])
        wav_44 = librosa.resample(wav, orig_sr=SR, target_sr=demucs_sr)
        stereo = torch.from_numpy(np.stack([wav_44, wav_44], axis=0)).unsqueeze(0).to(DEVICE)
        t0 = time.perf_counter()
        with torch.no_grad():
            stems = apply_model(demucs_model, stereo, split=True, overlap=0.25, progress=False)
        torch.cuda.synchronize()
        demucs_lats.append((time.perf_counter() - t0) * 1000.0)
        voc = stems[0, vocal_idx].mean(dim=0).cpu().numpy()
        voc_16 = librosa.resample(voc, orig_sr=demucs_sr, target_sr=SR).astype(np.float32)
        sf.write(str(out_p), voc_16, SR)
    demucs_ms = float(np.mean(demucs_lats)) if demucs_lats else 180.0
    demucs_vram = gpu_mem_mb()
    print(f"  [Demucs htdemucs] Separated {len(overlap_recs)} clips | avg={demucs_ms:.0f}ms | VRAM={demucs_vram}MB")
    del demucs_model
    reset_gpu()

    # SenseVoice auto: Raw BGM overlap vs Demucs-separated vocals
    for use_demucs in (False, True):
        for snr in (10.0, 3.0, 0.0):
            sub = [r for r in overlap_recs if r["snr_db"] == snr]
            errs, lats = [], []
            for r in sub:
                is_cjk = r["lang"] in ("ja_jp", "cmn_hans_cn")
                p = str(sep_cache_dir / f"{r['id']}_vocals.wav") if use_demucs else r["wav_path"]
                wav = load_16k(p)
                hyp, _, _, ms = sv_decode(sv_auto, wav)
                errs.append(compute_cer(r["transcript"], hyp, is_cjk) if is_cjk else compute_wer(r["transcript"], hyp))
                lats.append(ms + (demucs_ms if use_demucs else 0.0))
            rows.append({
                "task": "asr_bgm_overlap_ab",
                "data_origin": "real_mixed_audio",
                "split": f"snr_{int(snr)}dB",
                "model": "Demucs+SenseVoice_auto" if use_demucs else "SenseVoice_int8_auto",
                "condition": f"demucs={use_demucs}_snr={int(snr)}dB",
                "wer_or_cer": round(float(np.mean(errs)), 4),
                "metric_type": "mixed_CER_WER",
                "latency_ms": round(float(np.mean(lats)), 1),
                "peak_vram_mb": demucs_vram if use_demucs else 0.0,
                "n_samples": len(sub),
            })
            print(f"  [{'Demucs+SV' if use_demucs else 'Raw SV':10s} | SNR={int(snr):2d}dB] avg_err={np.mean(errs):.3f}")

    # Whisper-large-v3-turbo (MIT, GPU BF16 via transformers — clean + BGM overlap + Demucs + Hallucination stress)
    reset_gpu()
    from transformers import AutoModelForSpeechSeq2Seq, AutoProcessor, pipeline
    w_id = "openai/whisper-large-v3-turbo"
    w_proc = AutoProcessor.from_pretrained(w_id)
    w_model = AutoModelForSpeechSeq2Seq.from_pretrained(w_id, torch_dtype=torch.bfloat16).to(DEVICE).eval()
    w_pipe = pipeline(
        "automatic-speech-recognition",
        model=w_model,
        tokenizer=w_proc.tokenizer,
        feature_extractor=w_proc.feature_extractor,
        torch_dtype=torch.bfloat16,
        device=0 if DEVICE == "cuda" else -1,
    )
    lang_code_map = {"ja_jp": "japanese", "en_us": "english", "cmn_hans_cn": "chinese"}

    def whisper_decode(wav: np.ndarray, lang_hint: str | None = None) -> Tuple[str, float]:
        t0 = time.perf_counter()
        kw = {"task": "transcribe"}
        if lang_hint:
            kw["language"] = lang_hint
        out = w_pipe({"raw": wav, "sampling_rate": SR}, generate_kwargs=kw)
        if DEVICE == "cuda":
            torch.cuda.synchronize()
        ms = (time.perf_counter() - t0) * 1000.0
        return (out.get("text") or "").strip(), ms

    w_vram = gpu_mem_mb()
    for lang in ("ja_jp", "en_us", "cmn_hans_cn"):
        sub = [r for r in clean_test if r["lang"] == lang]
        is_cjk = lang in ("ja_jp", "cmn_hans_cn")
        errs, lats = [], []
        for r in sub:
            wav = load_16k(r["wav_path"])
            hyp, ms = whisper_decode(wav, lang_code_map[lang])
            errs.append(compute_cer(r["transcript"], hyp, is_cjk) if is_cjk else compute_wer(r["transcript"], hyp))
            lats.append(ms)
        rows.append({
            "task": "asr_clean_multilingual",
            "data_origin": "real_speech",
            "split": f"test_ood_{lang}",
            "model": "Whisper-large-v3-turbo",
            "condition": "clean",
            "wer_or_cer": round(float(np.mean(errs)), 4),
            "metric_type": "CER" if is_cjk else "WER",
            "latency_ms": round(float(np.mean(lats)), 1),
            "peak_vram_mb": gpu_mem_mb(),
            "n_samples": len(sub),
        })
        print(f"  [{'Whisper-large-v3-turbo':28s} | {lang}] {'CER' if is_cjk else 'WER'}={np.mean(errs):.3f} | {np.mean(lats):.0f}ms")

    # Whisper Raw BGM overlap vs Demucs+Whisper
    for use_demucs in (False, True):
        for snr in (10.0, 3.0, 0.0):
            sub = [r for r in overlap_recs if r["snr_db"] == snr]
            errs, lats = [], []
            for r in sub:
                is_cjk = r["lang"] in ("ja_jp", "cmn_hans_cn")
                p = str(sep_cache_dir / f"{r['id']}_vocals.wav") if use_demucs else r["wav_path"]
                wav = load_16k(p)
                hyp, ms = whisper_decode(wav, lang_code_map[r["lang"]])
                errs.append(compute_cer(r["transcript"], hyp, is_cjk) if is_cjk else compute_wer(r["transcript"], hyp))
                lats.append(ms + (demucs_ms if use_demucs else 0.0))
            rows.append({
                "task": "asr_bgm_overlap_ab",
                "data_origin": "real_mixed_audio",
                "split": f"snr_{int(snr)}dB",
                "model": "Demucs+Whisper-large-v3-turbo" if use_demucs else "Whisper-large-v3-turbo",
                "condition": f"demucs={use_demucs}_snr={int(snr)}dB",
                "wer_or_cer": round(float(np.mean(errs)), 4),
                "metric_type": "mixed_CER_WER",
                "latency_ms": round(float(np.mean(lats)), 1),
                "peak_vram_mb": max(gpu_mem_mb(), demucs_vram) if use_demucs else gpu_mem_mb(),
                "n_samples": len(sub),
            })
            print(f"  [{'Demucs+Wh' if use_demucs else 'Raw Wh':10s} | SNR={int(snr):2d}dB] avg_err={np.mean(errs):.3f}")

    # Hallucination Stress Test (pure silence, noise, real non-speech ESC-50 fold 5!)
    stress_recs = [r for r in mixed if r["task"] == "asr_hallucination_stress"]
    sv_hal, wh_hal = 0, 0
    for r in stress_recs:
        wav = load_16k(r["wav_path"])
        h_sv, _, _, _ = sv_decode(sv_auto, wav)
        h_wh, _ = whisper_decode(wav, None)
        if len(norm_asr(h_sv, True)) > 0:
            sv_hal += 1
        if len(norm_asr(h_wh, True)) > 0:
            wh_hal += 1
    for mname, hal in [("SenseVoice_int8_auto_noVAD", sv_hal), ("Whisper-large-v3-turbo_noVAD", wh_hal)]:
        rows.append({
            "task": "asr_hallucination_stress",
            "data_origin": "real_sfx+synthetic_aux",
            "split": "test_ood",
            "model": mname,
            "condition": "silence_and_nonspeech",
            "hallucination_rate": round(hal / max(1, len(stress_recs)), 4),
            "n_samples": len(stress_recs),
        })
        print(f"  [Hallucination Stress | {mname}] rate={hal}/{len(stress_recs)} ({hal/max(1,len(stress_recs)):.2%})")

    del w_pipe, w_model, w_proc, sv_ja, sv_auto
    reset_gpu()
    return rows


# ---------------------------------------------------------------------------
# 3.2 VAD & Speaker Turn Boundary Detection (Engawa SoundWindow vs Silero VAD)
# ---------------------------------------------------------------------------

def run_vad_benchmark(mixed: List[dict]) -> List[dict]:
    print("\n=== [3.2] VAD & Speech Turn Detection (Engawa SoundWindow -49dB vs Silero VAD v5) ===")
    rows = []
    turn_recs = [r for r in mixed if r["task"] == "vad_speaker_turn"]
    stress_recs = [r for r in mixed if r["task"] == "asr_hallucination_stress"]
    bgm_test = load_16k(str(CACHE_DS / "real_film" / "bgm_beds" / "bgm_tos_test.wav"))

    # Load Silero VAD via torch.hub
    silero_model, silero_utils = torch.hub.load(
        repo_or_dir="snakers4/silero-vad", model="silero_vad", trust_repo=True, verbose=False
    )
    get_speech_timestamps = silero_utils[0]
    silero_model.eval()

    for bgm_cond in ("clean_turns", "bgm_snr3dB_turns"):
        y_true_all, y_sw_all, y_sil_all = [], [], []
        sw_turns_ok, sil_turns_ok = 0, 0
        sw_lats, sil_lats = [], []
        for r in turn_recs:
            wav = load_16k(r["wav_path"])
            if bgm_cond == "bgm_snr3dB_turns":
                reps = int(np.ceil(len(wav) / len(bgm_test)))
                bg = np.tile(bgm_test, reps)[: len(wav)]
                # Scale BGM to +3dB relative to active speech
                p_s = float(np.mean(wav ** 2) + 1e-12)
                p_b = float(np.mean(bg ** 2) + 1e-12)
                wav = np.clip(wav + bg * np.sqrt((p_s / 2.0) / p_b), -0.95, 0.95).astype(np.float32)

            # Frame grid: 250ms steps (exact Engawa SoundWindow block size = 4000 samples)
            n_frames = len(wav) // 4000
            gt_frames = np.zeros(n_frames, dtype=int)
            for s0, s1 in r["speech_segments"]:
                for fi in range(n_frames):
                    t_mid = (fi + 0.5) * 0.25
                    if s0 <= t_mid <= s1:
                        gt_frames[fi] = 1

            # Engawa SoundWindow
            sw = EngawaSoundWindow()
            t0 = time.perf_counter()
            sw_frames = np.zeros(n_frames, dtype=int)
            for fi in range(n_frames):
                pcm16 = np.clip(wav[fi * 4000 : (fi + 1) * 4000] * 32767.0, -32768, 32767).astype(np.int16)
                sw_frames[fi] = 1 if sw.analyze(pcm16).busy else 0
            sw_lats.append((time.perf_counter() - t0) * 1000.0)

            # Silero VAD
            t0 = time.perf_counter()
            ts = get_speech_timestamps(torch.from_numpy(wav), silero_model, sampling_rate=SR, threshold=0.45)
            sil_lats.append((time.perf_counter() - t0) * 1000.0)
            sil_frames = np.zeros(n_frames, dtype=int)
            for seg in ts:
                for fi in range(n_frames):
                    t_mid = (fi + 0.5) * 0.25
                    if seg["start"] / SR <= t_mid <= seg["end"] / SR:
                        sil_frames[fi] = 1

            # Check if turn gap (between speaker 1 and speaker 2) was detected as non-speech
            gap_fi = int(r["turn_boundary_sec"] / 0.25)
            if 0 <= gap_fi < n_frames:
                if sw_frames[gap_fi] == 0:
                    sw_turns_ok += 1
                if sil_frames[gap_fi] == 0:
                    sil_turns_ok += 1

            y_true_all.extend(gt_frames.tolist())
            y_sw_all.extend(sw_frames.tolist())
            y_sil_all.extend(sil_frames.tolist())

        for mname, yp, turns_ok, lat in [
            ("Engawa_SoundWindow_-49dB", y_sw_all, sw_turns_ok, float(np.mean(sw_lats))),
            ("Silero_VAD_v5 (MIT)", y_sil_all, sil_turns_ok, float(np.mean(sil_lats))),
        ]:
            rows.append({
                "task": "vad_and_turn_detection",
                "data_origin": "real_mixed_audio",
                "split": f"test_ood_{bgm_cond}",
                "model": mname,
                "condition": bgm_cond,
                "precision": round(precision_score(y_true_all, yp, zero_division=0), 4),
                "recall": round(recall_score(y_true_all, yp, zero_division=0), 4),
                "macro_f1": round(f1_score(y_true_all, yp, average="macro", zero_division=0), 4),
                "turn_gap_detection_rate": round(turns_ok / max(1, len(turn_recs)), 4),
                "latency_ms": round(lat, 2),
                "peak_vram_mb": 0.0,
                "n_samples": len(turn_recs),
            })
            print(f"  [{mname:26s} | {bgm_cond:17s}] F1={rows[-1]['macro_f1']:.3f} | turn_gap={rows[-1]['turn_gap_detection_rate']:.2f} | {lat:.1f}ms")

    # Silero VAD gating on non-speech hallucination stress clips!
    sil_fp = 0
    for r in stress_recs:
        wav = load_16k(r["wav_path"])
        ts = get_speech_timestamps(torch.from_numpy(wav), silero_model, sampling_rate=SR, threshold=0.45)
        if len(ts) > 0:
            sil_fp += 1
    rows.append({
        "task": "asr_hallucination_stress",
        "data_origin": "real_sfx+synthetic_aux",
        "split": "test_ood",
        "model": "Silero_VAD_v5_Gate",
        "condition": "silence_and_nonspeech",
        "hallucination_rate": round(sil_fp / max(1, len(stress_recs)), 4),
        "n_samples": len(stress_recs),
    })
    print(f"  [Silero_VAD_v5_Gate on Nonspeech Stress] false_speech_pass={sil_fp}/{len(stress_recs)} ({sil_fp/max(1,len(stress_recs)):.2%})")
    return rows


# ---------------------------------------------------------------------------
# 3.3 Acoustic Events (ESC-50 Fold 4 test_id & Fold 5 test_ood): YAMNet vs AST vs CLAP
# ---------------------------------------------------------------------------

def run_acoustic_events(esc: List[dict], game_recs: List[dict]) -> List[dict]:
    print("\n=== [3.3] Acoustic Event Classification (ESC-50 Fold 4 test_id & Fold 5 test_ood): YAMNet vs AST vs CLAP ===")
    rows = []

    # Map Engawa's 8 target acoustic event classes for fair comparison
    eval_cats = ["laughter", "crying", "applause_cheer", "footsteps", "alarm_siren", "explosion_sfx", "ambient_noise", "animal"]
    yam_to_eng = {
        "笑い声": "laughter",
        "泣き声": "crying",
        "拍手": "applause_cheer",
        "歓声": "applause_cheer",
        "足音": "footsteps",
        "警報音": "alarm_siren",
        "爆発音": "explosion_sfx",
        "環境音": "ambient_noise",
        "動物": "animal",
    }

    # 3.3a Exact Engawa YAMNet TFLite (ai-edge-litert)
    from ai_edge_litert.interpreter import Interpreter
    interp = Interpreter(model_path=str(BASELINE_MODELS / "yamnet.tflite"))
    interp.allocate_tensors()
    in_det = interp.get_input_details()[0]
    out_det = interp.get_output_details()[0]

    def yamnet_scores_clip(wav_16k: np.ndarray) -> np.ndarray:
        # Slide 15600-sample windows at 1s stride (exact Engawa YamNet.java)
        max_scores = np.zeros(521, dtype=np.float32)
        if len(wav_16k) < 15600:
            wav_16k = np.pad(wav_16k, (0, 15600 - len(wav_16k)))
        for s in range(0, max(1, len(wav_16k) - 15600 + 1), 16000):
            seg = wav_16k[s : s + 15600].astype(np.float32)
            interp.resize_tensor_input(in_det["index"], [15600])
            interp.allocate_tensors()
            interp.set_tensor(in_det["index"], seg)
            interp.invoke()
            sc = interp.get_tensor(out_det["index"])[0]
            max_scores = np.maximum(max_scores, sc)
        return max_scores

    for split in ("test_id", "test_ood"):
        sub = [r for r in esc if r["split"] == split and r["engawa_category"] in eval_cats]
        yt, yp, lats = [], [], []
        for r in sub:
            wav = load_16k(r["wav_path"])
            t0 = time.perf_counter()
            sc = yamnet_scores_clip(wav)
            lats.append((time.perf_counter() - t0) * 1000.0)
            # Pick best among YAMNet's Engawa groups
            best_c, best_v = "ambient_noise", -1.0
            for jp_name, idxs in YAMNET_GROUPS.items():
                if jp_name not in yam_to_eng:
                    continue
                v = float(max(sc[i] for i in idxs))
                if v > best_v:
                    best_v, best_c = v, yam_to_eng[jp_name]
            yt.append(r["engawa_category"])
            yp.append(best_c)
        rows.append({
            "task": "acoustic_event_esc50",
            "data_origin": "real_sfx",
            "split": split,
            "model": "Engawa_YAMNet_TFLite",
            "condition": "12group_mapping",
            "precision": round(precision_score(yt, yp, average="macro", zero_division=0), 4),
            "recall": round(recall_score(yt, yp, average="macro", zero_division=0), 4),
            "macro_f1": round(f1_score(yt, yp, average="macro", zero_division=0), 4),
            "latency_ms": round(float(np.mean(lats)), 2),
            "peak_vram_mb": 0.0,
            "n_samples": len(sub),
        })
        print(f"  [Engawa_YAMNet_TFLite   | {split:8s}] Macro-F1={rows[-1]['macro_f1']:.3f} | {np.mean(lats):.1f}ms")

    # Also extract YAMNet 12-group + acoustic energy features for ALL 384 game ticks (for Phase 4 & 5!)
    game_yam_feats = []
    jp_keys = sorted(YAMNET_GROUPS.keys())
    for r in game_recs:
        wav = load_16k(r["audio_1s_path"])
        sc = yamnet_scores_clip(wav)
        grp = [float(max(sc[i] for i in YAMNET_GROUPS[k])) for k in jp_keys]
        rms = float(np.sqrt(np.mean(wav ** 2) + 1e-12))
        db = float(20.0 * np.log10(max(rms, 1e-6)))
        zcr = float(np.mean((wav[1:] < 0) != (wav[:-1] < 0)))
        # Spectral centroid & bandwidth (lightweight DSP computable on Android!)
        spec = np.abs(np.fft.rfft(wav * np.hanning(len(wav))))
        freqs = np.fft.rfftfreq(len(wav), 1.0 / SR)
        cent = float(np.sum(freqs * spec) / (np.sum(spec) + 1e-9)) / 8000.0
        # Energy in 4 bands (low <500Hz, mid 500-2k, high 2k-4k, vhigh >4k)
        s_tot = float(np.sum(spec) + 1e-9)
        b0 = float(np.sum(spec[freqs < 500]) / s_tot)
        b1 = float(np.sum(spec[(freqs >= 500) & (freqs < 2000)]) / s_tot)
        b2 = float(np.sum(spec[(freqs >= 2000) & (freqs < 4000)]) / s_tot)
        b3 = float(np.sum(spec[freqs >= 4000]) / s_tot)
        game_yam_feats.append(grp + [db / 60.0, zcr, cent, b0, b1, b2, b3])
    game_yam_feats = np.asarray(game_yam_feats, dtype=np.float32)

    # 3.3b AST AudioSet (MIT/ast-finetuned-audioset-10-10-0.4593, BSD-3-Clause)
    reset_gpu()
    from transformers import ASTForAudioClassification, AutoFeatureExtractor
    ast_id = "MIT/ast-finetuned-audioset-10-10-0.4593"
    ast_fe = AutoFeatureExtractor.from_pretrained(ast_id)
    ast_model = ASTForAudioClassification.from_pretrained(ast_id).to(DEVICE).eval()
    id2label = ast_model.config.id2label

    # Map AudioSet label substrings -> our 8 Engawa categories
    ast_cat_indices: Dict[str, List[int]] = {c: [] for c in eval_cats}
    kw_map = {
        "laughter": ("laughter", "giggle", "chuckle", "snicker", "cackle"),
        "crying": ("crying", "sobbing", "wail", "whimper"),
        "applause_cheer": ("applause", "cheering", "clapping"),
        "footsteps": ("walk", "footsteps"),
        "alarm_siren": ("siren", "alarm", "buzzer"),
        "explosion_sfx": ("explosion", "fireworks", "gunshot", "boom", "blast"),
        "ambient_noise": ("rain", "wind", "thunder", "water", "stream"),
        "animal": ("dog", "bark", "cat", "animal", "bird"),
    }
    for idx, lbl in id2label.items():
        ll = lbl.lower()
        for c, kws in kw_map.items():
            if any(k in ll for k in kws):
                ast_cat_indices[c].append(int(idx))

    for split in ("test_id", "test_ood"):
        sub = [r for r in esc if r["split"] == split and r["engawa_category"] in eval_cats]
        yt, yp, lats = [], [], []
        with torch.no_grad():
            for r in sub:
                wav = load_16k(r["wav_path"])
                t0 = time.perf_counter()
                inp = ast_fe(wav, sampling_rate=SR, return_tensors="pt").to(DEVICE)
                logits = torch.sigmoid(ast_model(**inp).logits[0]).cpu().numpy()
                torch.cuda.synchronize()
                lats.append((time.perf_counter() - t0) * 1000.0)
                best_c, best_v = "ambient_noise", -1.0
                for c, idxs in ast_cat_indices.items():
                    v = float(max(logits[i] for i in idxs)) if idxs else 0.0
                    if v > best_v:
                        best_v, best_c = v, c
                yt.append(r["engawa_category"])
                yp.append(best_c)
        rows.append({
            "task": "acoustic_event_esc50",
            "data_origin": "real_sfx",
            "split": split,
            "model": "AST-AudioSet (BSD-3)",
            "condition": "527_to_8_mapping",
            "precision": round(precision_score(yt, yp, average="macro", zero_division=0), 4),
            "recall": round(recall_score(yt, yp, average="macro", zero_division=0), 4),
            "macro_f1": round(f1_score(yt, yp, average="macro", zero_division=0), 4),
            "latency_ms": round(float(np.mean(lats)), 2),
            "peak_vram_mb": gpu_mem_mb(),
            "n_samples": len(sub),
        })
        print(f"  [AST-AudioSet           | {split:8s}] Macro-F1={rows[-1]['macro_f1']:.3f} | {np.mean(lats):.1f}ms")
    del ast_model, ast_fe
    reset_gpu()

    # 3.3c CLAP Zero-Shot (laion/larger_clap_general, Apache-2.0) + Game Audio Embeddings!
    from transformers import ClapModel, ClapProcessor
    clap_id = "laion/larger_clap_general"
    cproc = ClapProcessor.from_pretrained(clap_id)
    cmodel = ClapModel.from_pretrained(clap_id).to(DEVICE).eval()

    esc_prompts = {
        "laughter": "sound of human laughter giggling and laughing out loud",
        "crying": "sound of a baby or person crying and sobbing",
        "applause_cheer": "sound of crowd clapping hands applause and cheering",
        "footsteps": "sound of footsteps walking on the ground",
        "alarm_siren": "sound of an emergency siren alarm clock ringing or warning alert",
        "explosion_sfx": "sound of fireworks exploding boom blast or bang",
        "ambient_noise": "sound of rain falling or wind blowing outdoors",
        "animal": "sound of a dog barking or animal noise",
    }
    p_keys = list(esc_prompts.keys())
    with torch.no_grad():
        ti = cproc(text=[esc_prompts[k] for k in p_keys], return_tensors="pt", padding=True).to(DEVICE)
        t_emb = cmodel.get_text_features(**ti)
        if not isinstance(t_emb, torch.Tensor):
            t_emb = t_emb.pooler_output
        t_emb = torch.nn.functional.normalize(t_emb.float(), dim=-1).cpu().numpy()

    def clap_embed_wav(path: str) -> Tuple[np.ndarray, float]:
        arr, sr = sf.read(path, dtype="float32")
        if arr.ndim > 1:
            arr = arr.mean(axis=1)
        if sr != 48000:
            arr = librosa.resample(arr, orig_sr=sr, target_sr=48000)
        t0 = time.perf_counter()
        with torch.no_grad():
            ai = cproc(audio=arr, sampling_rate=48000, return_tensors="pt").to(DEVICE)
            ae = cmodel.get_audio_features(**ai)
            if not isinstance(ae, torch.Tensor):
                ae = ae.pooler_output
            ae = torch.nn.functional.normalize(ae.float(), dim=-1).cpu().numpy()[0]
        torch.cuda.synchronize()
        return ae, (time.perf_counter() - t0) * 1000.0

    for split in ("test_id", "test_ood"):
        sub = [r for r in esc if r["split"] == split and r["engawa_category"] in eval_cats]
        yt, yp, lats = [], [], []
        for r in sub:
            ae, ms = clap_embed_wav(r["wav_path"])
            lats.append(ms)
            pred_c = p_keys[int(np.argmax(ae @ t_emb.T))]
            yt.append(r["engawa_category"])
            yp.append(pred_c)
        rows.append({
            "task": "acoustic_event_esc50",
            "data_origin": "real_sfx",
            "split": split,
            "model": "CLAP-general_ZeroShot (Apache-2.0)",
            "condition": "zero_shot_text_audio",
            "precision": round(precision_score(yt, yp, average="macro", zero_division=0), 4),
            "recall": round(recall_score(yt, yp, average="macro", zero_division=0), 4),
            "macro_f1": round(f1_score(yt, yp, average="macro", zero_division=0), 4),
            "latency_ms": round(float(np.mean(lats)), 2),
            "peak_vram_mb": gpu_mem_mb(),
            "n_samples": len(sub),
        })
        print(f"  [CLAP-general ZeroShot  | {split:8s}] Macro-F1={rows[-1]['macro_f1']:.3f} | {np.mean(lats):.1f}ms")

    # Extract CLAP embeddings for ALL 384 game ticks (used in Phase 4 Multimodal Fusion!)
    game_clap_embs = np.stack([clap_embed_wav(r["audio_1s_path"])[0] for r in game_recs], axis=0)
    np.savez(
        RESULTS_DIR / "game_audio_features.npz",
        yamnet_dsp=game_yam_feats,
        clap_emb=game_clap_embs,
        yam_keys=np.array(jp_keys),
    )
    print(f"  [SAVED] game_audio_features.npz: yamnet_dsp={game_yam_feats.shape}, clap_emb={game_clap_embs.shape}")

    # Also evaluate CLAP Zero-Shot on RAVDESS Emotion Estimation (kept as uncertain probability estimate!)
    rav_p = CACHE_DS / "ravdess" / "metadata.json"
    if rav_p.exists():
        rav = json.loads(rav_p.read_text())
        emo_prompts = {
            "neutral": "a calm neutral human voice speaking plainly without strong emotion",
            "happy": "a joyful happy cheerful human voice speaking with excitement",
            "sad": "a sad sorrowful melancholic human voice speaking quietly",
            "angry": "an angry furious shouting human voice speaking harshly",
            "fearful": "a scared fearful anxious trembling human voice",
            "surprised": "a shocked surprised astonished human voice exclaiming",
        }
        ekeys = list(emo_prompts.keys())
        with torch.no_grad():
            ei = cproc(text=[emo_prompts[k] for k in ekeys], return_tensors="pt", padding=True).to(DEVICE)
            e_emb = cmodel.get_text_features(**ei)
            if not isinstance(e_emb, torch.Tensor):
                e_emb = e_emb.pooler_output
            e_emb = torch.nn.functional.normalize(e_emb.float(), dim=-1).cpu().numpy()
        for split in ("test_id", "test_ood"):
            sub = [r for r in rav if r["split"] == split]
            if not sub:
                continue
            yt, yp, entropies, lats = [], [], [], []
            for r in sub:
                ae, ms = clap_embed_wav(r["wav_path"])
                lats.append(ms)
                sims = (ae @ e_emb.T) * 15.0
                probs = np.exp(sims - np.max(sims))
                probs = probs / np.sum(probs)
                ent = float(-np.sum(probs * np.log(probs + 1e-12)) / np.log(len(ekeys)))
                entropies.append(ent)
                yt.append(r["emotion"])
                yp.append(ekeys[int(np.argmax(probs))])
            rows.append({
                "task": "emotion_estimate_ravdess",
                "data_origin": "real_emotion_speech",
                "split": split,
                "model": "CLAP-general_ZeroShot",
                "condition": "uncertain_estimate_6cls",
                "precision": round(precision_score(yt, yp, average="macro", zero_division=0), 4),
                "recall": round(recall_score(yt, yp, average="macro", zero_division=0), 4),
                "macro_f1": round(f1_score(yt, yp, average="macro", zero_division=0), 4),
                "mean_uncertainty_entropy": round(float(np.mean(entropies)), 4),
                "latency_ms": round(float(np.mean(lats)), 2),
                "peak_vram_mb": gpu_mem_mb(),
                "n_samples": len(sub),
            })
            print(f"  [RAVDESS CLAP ZeroShot  | {split:8s}] Macro-F1={rows[-1]['macro_f1']:.3f} | mean_entropy={np.mean(entropies):.3f}")

    del cmodel, cproc
    reset_gpu()
    return rows


# ---------------------------------------------------------------------------
# 3.4 SenseVoice Emotion Tag vs Qwen2-Audio-7B-Instruct (Apache-2.0) on RAVDESS & Game Audio
# ---------------------------------------------------------------------------

def run_qwen2_audio_and_sv_emotion() -> List[dict]:
    print("\n=== [3.4] Speech Emotion Estimation: SenseVoice Tag vs Qwen2-Audio-7B-Instruct (Apache-2.0) ===")
    rows = []
    rav_p = CACHE_DS / "ravdess" / "metadata.json"
    if not rav_p.exists():
        return rows
    rav = json.loads(rav_p.read_text())

    # 3.4a SenseVoice emotion tag baseline
    import sherpa_onnx
    sv = sherpa_onnx.OfflineRecognizer.from_sense_voice(
        model=str(BASELINE_MODELS / "model.int8.onnx"),
        tokens=str(BASELINE_MODELS / "tokens.txt"),
        num_threads=2,
        language="en",
        use_itn=True,
    )
    sv_emo_map = {
        "HAPPY": "happy", "SAD": "sad", "ANGRY": "angry",
        "NEUTRAL": "neutral", "FEARFUL": "fearful", "SURPRISED": "surprised",
    }
    for split in ("test_id", "test_ood"):
        sub = [r for r in rav if r["split"] == split]
        if not sub:
            continue
        yt, yp, lats = [], [], []
        for r in sub:
            wav = load_16k(r["wav_path"])
            t0 = time.perf_counter()
            s = sv.create_stream()
            s.accept_waveform(SR, wav)
            sv.decode_stream(s)
            lats.append((time.perf_counter() - t0) * 1000.0)
            raw_e = (getattr(s.result, "emotion", "") or "").replace("<|", "").replace("|>", "").upper()
            yt.append(r["emotion"])
            yp.append(sv_emo_map.get(raw_e, "neutral"))
        rows.append({
            "task": "emotion_estimate_ravdess",
            "data_origin": "real_emotion_speech",
            "split": split,
            "model": "Engawa_SenseVoice_EmotionTag",
            "condition": "uncertain_estimate_6cls",
            "precision": round(precision_score(yt, yp, average="macro", zero_division=0), 4),
            "recall": round(recall_score(yt, yp, average="macro", zero_division=0), 4),
            "macro_f1": round(f1_score(yt, yp, average="macro", zero_division=0), 4),
            "latency_ms": round(float(np.mean(lats)), 2),
            "peak_vram_mb": 0.0,
            "n_samples": len(sub),
        })
        print(f"  [RAVDESS SenseVoice Tag | {split:8s}] Macro-F1={rows[-1]['macro_f1']:.3f}")
    del sv

    # 3.4b Qwen2-Audio-7B-Instruct (Apache-2.0, A100 BF16)
    reset_gpu()
    try:
        from transformers import AutoProcessor, Qwen2AudioForConditionalGeneration
        qa_id = "Qwen/Qwen2-Audio-7B-Instruct"
        qproc = AutoProcessor.from_pretrained(qa_id)
        qmodel = Qwen2AudioForConditionalGeneration.from_pretrained(
            qa_id, torch_dtype=torch.bfloat16, device_map="auto"
        ).eval()
        target_sr = qproc.feature_extractor.sampling_rate

        for split in ("test_id", "test_ood"):
            sub = [r for r in rav if r["split"] == split][:36]
            if not sub:
                continue
            yt, yp, lats = [], [], []
            for r in sub:
                wav, sr = sf.read(r["wav_path"], dtype="float32")
                if wav.ndim > 1:
                    wav = wav.mean(axis=1)
                if sr != target_sr:
                    wav = librosa.resample(wav, orig_sr=sr, target_sr=target_sr)
                convo = [
                    {
                        "role": "user",
                        "content": [
                            {"type": "audio", "audio_url": "local"},
                            {
                                "type": "text",
                                "text": (
                                    "Estimate the speaker's vocal emotion as an uncertain hypothesis. "
                                    "Choose ONE label from: neutral, happy, sad, angry, fearful, surprised. "
                                    'Reply ONLY JSON: {"emotion":"<label>","confidence":0.0-1.0}'
                                ),
                            },
                        ],
                    }
                ]
                prompt = qproc.apply_chat_template(convo, add_generation_prompt=True, tokenize=False)
                inp = qproc(text=prompt, audio=[wav], sampling_rate=target_sr, return_tensors="pt", padding=True).to(qmodel.device)
                t0 = time.perf_counter()
                with torch.no_grad():
                    out_ids = qmodel.generate(**inp, max_new_tokens=36, do_sample=False)
                torch.cuda.synchronize()
                lats.append((time.perf_counter() - t0) * 1000.0)
                ans = qproc.batch_decode(out_ids[:, inp.input_ids.size(1):], skip_special_tokens=True)[0].lower()
                pred = "neutral"
                for c in ("happy", "sad", "angry", "fearful", "surprised", "neutral"):
                    if c in ans:
                        pred = c
                        break
                yt.append(r["emotion"])
                yp.append(pred)
            rows.append({
                "task": "emotion_estimate_ravdess",
                "data_origin": "real_emotion_speech",
                "split": split,
                "model": "Qwen2-Audio-7B-Instruct (Apache-2.0)",
                "condition": "uncertain_estimate_6cls",
                "precision": round(precision_score(yt, yp, average="macro", zero_division=0), 4),
                "recall": round(recall_score(yt, yp, average="macro", zero_division=0), 4),
                "macro_f1": round(f1_score(yt, yp, average="macro", zero_division=0), 4),
                "latency_ms": round(float(np.mean(lats)), 1),
                "peak_vram_mb": gpu_mem_mb(),
                "n_samples": len(sub),
            })
            print(f"  [RAVDESS Qwen2-Audio-7B | {split:8s}] Macro-F1={rows[-1]['macro_f1']:.3f} | {np.mean(lats):.0f}ms | VRAM={gpu_mem_mb()}MB")
        del qmodel, qproc
    except Exception as e:
        print(f"  [WARN] Qwen2-Audio-7B skipped/error: {e}")
    reset_gpu()
    return rows


def main() -> None:
    fleurs = json.loads((CACHE_DS / "fleurs" / "metadata.json").read_text())
    esc = json.loads((CACHE_DS / "esc50_eval" / "metadata.json").read_text())
    mixed = json.loads((CACHE_DS / "real_mixed_audio" / "metadata.json").read_text())
    game_recs = json.loads((CACHE_DS / "simulated_game_aux" / "metadata.json").read_text())

    all_rows: List[dict] = []
    all_rows.extend(run_asr_and_demucs(fleurs, mixed))
    all_rows.extend(run_vad_benchmark(mixed))
    all_rows.extend(run_acoustic_events(esc, game_recs))
    all_rows.extend(run_qwen2_audio_and_sv_emotion())

    (RESULTS_DIR / "phase3_audio_metrics.json").write_text(json.dumps(all_rows, indent=2, ensure_ascii=False), encoding="utf-8")

    fieldnames = [
        "task", "data_origin", "split", "model", "condition",
        "wer_or_cer", "metric_type", "hallucination_rate", "turn_gap_detection_rate",
        "precision", "recall", "macro_f1", "mean_uncertainty_entropy",
        "latency_ms", "peak_vram_mb", "n_samples",
    ]
    csv_path = REPORTS_DIR / "AUDIO_BENCHMARK.csv"
    with csv_path.open("w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=fieldnames, extrasaction="ignore")
        w.writeheader()
        for r in all_rows:
            w.writerow(r)
    print(f"\n[DONE] Phase 3 Audio Benchmark saved -> {csv_path} ({len(all_rows)} rows)")


if __name__ == "__main__":
    main()
