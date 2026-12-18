"""Stage-4 Phase 9/API cost: CPU benchmark of distilled linear gate features, model-size
inventory for Android feasibility categories A/B/C, and explicit hypothetical API-cost model.
All desktop-CPU measurements are NOT Android-device measurements."""
from __future__ import annotations
import json, sys, time
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE4 = HERE.parents[0]
ROOT = HERE.parents[4]
STAGE3 = ROOT / "Engawa-research-stage3" / "research" / "continuous-cognition-lab" / "stage3"
RESULTS = STAGE4 / "results"; RESULTS.mkdir(exist_ok=True)
sys.path.insert(0, str(STAGE3 / "scripts"))


def main():
    from run_teacher_quality_distill import featurize
    wpaths = {"reaction_non_silent": STAGE3 / "results" / "distilled_stage3_reaction_non_silent_linear_weights.json",
              "remember_true": STAGE3 / "results" / "distilled_stage3_remember_true_linear_weights.json"}
    specs = {}
    for task, p in wpaths.items():
        w = json.loads(p.read_text(encoding="utf-8"))
        coef = np.array(w["coef"], dtype=np.float64); b = float(w["intercept"])
        texts = ["試合に勝利してゴールした！スコア9339", "今日は晴れです。画面を開いた", "先生は黒板に数式を書いた", "ロボットが爆発した、怖い"] * 250
        # warmup
        for t in texts[:10]:
            x = np.array(featurize(t, "text")); v = x @ coef + b
        t0 = time.perf_counter()
        feats = []
        for t in texts:
            feats.append(featurize(t, "text"))
        t_feat = (time.perf_counter() - t0) / len(texts)
        X = np.array(feats)
        t0 = time.perf_counter()
        for i in range(len(texts)):
            _ = float(X[i] @ coef + b)
        t_dot = (time.perf_counter() - t0) / len(texts)
        # INT8 quantized weights size (symmetric per-tensor int8 + float32 scale)
        def qint(v):
            m = float(np.max(np.abs(v))) or 1.0; sc = m / 127.0
            return np.clip(np.round(v / sc), -127, 127).astype(np.int8), sc
        qc, sc = qint(coef); qb, sb = qint(np.atleast_1d(b))
        int8_bytes = int(qc.nbytes + qb.nbytes + 4 + 4 + 16)
        # INT8 prediction latency (int8 weights stored, dequantized dot in Python/numpy)
        t0 = time.perf_counter()
        for i in range(len(texts)):
            _ = float(X[i] @ (qc.astype(np.float64) * sc) + qb[0] * sb)
        t_int8 = (time.perf_counter() - t0) / len(texts)
        specs[task] = {"json_bytes": p.stat().st_size, "feature_dim": int(len(coef)), "int8_weight_bytes": int8_bytes,
                       "desktop_cpu_feature_us": round(t_feat * 1e6, 1), "desktop_cpu_float_dot_us": round(t_dot * 1e6, 2),
                       "desktop_cpu_int8_dequant_dot_us": round(t_int8 * 1e6, 2),
                       "total_desktop_cpu_ms_per_sample": round((t_feat + t_dot) * 1000, 3),
                       "note": "measured on Windows desktop CPU in Python; not Android device measurement"}
    # model inventory from Stage-3/Stage-4 GPU metrics if present
    models = []
    def add(name, category, params_m, size_mb, latency, where, note):
        models.append({"model": name, "category": category, "params_m": params_m, "approx_size_mb": size_mb,
                       "measured_latency_note": latency, "evidence": where, "note": note})
    add("rule + linear distilled gate (289-dim, 3 KB JSON / ~1.2 KB INT8)", "A_always_on_device", 0.000289, 0.0012,
        f"{specs['remember_true']['total_desktop_cpu_ms_per_sample']} ms/sample desktop CPU",
        "stage3/results/distilled_stage3_*_linear_weights.json", "candidate for on-device always-on gating; OOD accuracy low (Stage3 .29-.55), use with rule fallback")
    add("Silero VAD (small ONNX)", "A_always_on_device", 0.0009, 2.0, "not measured locally (not installed); literature <1 ms/chunk on mobile", "official silero-vad distribution (not run)", "candidate always-on speech activity gate; needs on-device verification")
    add("ML Kit OCR / Text Recognition (Google Play Services)", "A_always_on_device", None, 0.0, "not measured", "Android on-device ML Kit (not in this environment)", "system-provided model, no APK model size; sub-frame latency on device reported by Google; verify on target device")
    add("YOLOS-tiny (COCO object detection)", "B_on_demand_device_or_edge", 6.3, "~25 MB fp32 / ~13 MB fp16", "L4 GPU latency in results/coco_yolos_tiny_metrics.json; mobile CPU not measured", "hustvl/yolos-tiny", "smallest tested real detector; may run on high-end phone via ONNX/TFLite after conversion; verify")
    add("DETR-ResNet50 (COCO)", "C_research_gpu_or_server", 41.0, "~160 MB fp32", "L4 GPU latency in results/coco_detr_resnet50_metrics.json", "facebook/detr-resnet-50", "too heavy for always-on phone; server/GPU")
    add("AST AudioSet (frozen embedding + linear probe)", "B_on_demand_device_or_edge", 86.7, "~350 MB fp32", "L4 GPU latency in results/esc50_metrics.json", "MIT/ast-finetuned-audioset-10-10-0.4593", "research CPU/GPU; lightweight student needed for phone")
    add("CLAP HTSAT (audio-text embedding)", "C_research_gpu_or_server", 150.0, "~600 MB fp32", "L4 GPU latency in results/esc50_metrics.json", "laion/clap-htsat-unfused", "heavy; use as teacher / server analyzer")
    add("Whisper base / small", "C_research_gpu_or_server", "74 / 244", "~150 / 500 MB fp32", "L4 GPU CER in results/whisper_*_metrics.json; tiny/base could be on-demand on-device in quantized form", "openai/whisper-base, openai/whisper-small", "C for research; quantized tiny on-device is a candidate to verify")
    add("Qwen2-Audio-7B-Instruct", "C_external_api_or_research_gpu", 7000.0, "~16000 MB bf16", "L4 GPU 5-6 s/clip, 16.5 GB VRAM (Stage3/4)", "stage4 gpu outputs qwen2_audio_metrics_s4.json", "not for phone; teacher/server only")
    add("Qwen3-VL-8B-Instruct", "C_external_api_or_research_gpu", 8000.0, "~16000 MB bf16", "L4 GPU ~1.8 s/text item, 16.8 GB VRAM (Stage3)", "stage3 gpu outputs", "teacher/server only")
    out = {"linear_gate_desktop_cpu_benchmark": specs, "model_inventory": models,
           "android_device_measurement": "not performed (no Android device/emulator SDK attached); desktop CPU and GPU numbers are explicitly distinguished",
           "apk_size_estimate": {"linear_gate_weights_only_kb": 3.1, "int8_weights_only_kb": 1.2, "onnxruntime_mobile_aar_mb": "~8-15 (estimate, not built)", "model_download_vs_bundled": "recommend on-demand download for any model >10 MB; only rule/linear weights bundled"},
           "ram_estimate_mb": {"always_on_rules_plus_linear": "<5 (estimate incl. Java heap)", "on_demand_yolos_tiny_quantized": "50-150 (estimate, unverified)", "never_on_device_llm": "16+ GB"},
           "privacy_design": ["process screen/audio locally first; send to external API only coarse text/derived features when enabled by user", "no raw frame/audio persistence by default; opt-in consent per session", "exclude sensitive UI via allowlist/redaction before any external call", "local VAD/OCR/change detection can avoid external calls when no important event"]}
    (RESULTS / "android_feasibility.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    # API cost estimate (explicit hypothetical pricing; no paid API was called)
    # Assumptions: low-cost hosted VLM/ASR tier: $0.20 / 1M input tokens, $0.80 / 1M output tokens; image input billed ~258 tokens/image; ASR $0.006/min.
    PIC_IN, PIC_OUT, IMG_TOK, ASR_PER_MIN = 0.20 / 1e6, 0.80 / 1e6, 258, 0.006
    def cost_per_call(in_tok, out_tok): return in_tok * PIC_IN + out_tok * PIC_OUT
    scenarios = {
        "single_frame_text_label": {"input_tokens": 120 + IMG_TOK, "output_tokens": 35},
        "audio_clip_10s_caption": {"input_tokens": 300, "output_tokens": 90},
    }
    costs = {k: round(cost_per_call(v["input_tokens"], v["output_tokens"]), 6) for k, v in scenarios.items()}
    # 1-hour session: sampling at 0.5 fps uniform = 1800 frames; adaptive frame selection 10.42% = 188 frames; plus audio 60 min ASR at $0.006/min
    uniform = {"frames": 1800, "frame_cost_usd": round(1800 * costs["single_frame_text_label"], 4), "asr_cost_usd": round(60 * ASR_PER_MIN, 4)}
    uniform["total_usd"] = round(uniform["frame_cost_usd"] + uniform["asr_cost_usd"], 4)
    adaptive = {"frames": int(round(1800 * 0.1042)), "frame_cost_usd": round(round(1800 * 0.1042) * costs["single_frame_text_label"], 4), "asr_cost_usd": round(60 * ASR_PER_MIN, 4)}
    adaptive["total_usd"] = round(adaptive["frame_cost_usd"] + adaptive["asr_cost_usd"], 4)
    no_api = {"frames": 0, "frame_cost_usd": 0.0, "asr_cost_usd": 0.0, "total_usd": 0.0, "note": "local rules/VAD/linear gate + on-device small model only"}
    api_out = {"note": "HYPOTHETICAL ESTIMATE ONLY. No paid external API was used or billed in Stage 4. Assumed unit prices are generic low-cost hosted-tier assumptions, not quotes from any vendor.",
               "assumptions": {"input_usd_per_million_tokens": 0.20, "output_usd_per_million_tokens": 0.80, "image_tokens_per_frame": IMG_TOK, "asr_usd_per_minute": ASR_PER_MIN,
                               "frame_sampling_uniform_fps": 0.5, "adaptive_selected_fraction": 0.1042},
               "per_call_cost_usd": costs,
               "one_hour_session_estimates_usd": {"uniform_0.5fps_plus_asr": uniform, "adaptive_10.42pct_plus_asr": adaptive, "local_only_no_api": no_api,
                                                   "savings_adaptive_vs_uniform_pct": round(100 * (1 - adaptive["total_usd"] / uniform["total_usd"]), 1)},
               "reduction_levers": ["adaptive frame selection (Stage3 synthetic 10.4% frames; real-world fraction unverified)", "text-only events to LLM instead of images where OCR/detector suffices",
                                    "local VAD/ASR + local important-event gate", "batch/cache repeated UI states", "on-device linear model predicts whether API call is needed"]}
    (RESULTS / "api_cost_estimate.json").write_text(json.dumps(api_out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"linear": specs, "api": api_out["one_hour_session_estimates_usd"]}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
