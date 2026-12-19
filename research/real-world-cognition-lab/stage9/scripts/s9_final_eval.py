"""Stage-9 Phase 10: aggregate held-out results into goal table with Wilson CIs and status (met/partial/unmet/not evaluated).
Reads measured result JSONs only; no fabrication. Outputs -> results/phase10/final_eval_s9.json"""
import json, math, sys
from pathlib import Path
HERE = Path(__file__).resolve().parent; S9 = HERE.parents[0]; RES = S9 / "results"
OUT10 = RES / "phase10"; OUT10.mkdir(parents=True, exist_ok=True)
def lj(p, d=None):
    try: return json.loads(Path(p).read_text(encoding="utf-8"))
    except Exception: return d
def wilson(k, n, z=1.96):
    if not n: return None
    p = k / n; den = 1 + z * z / n; c = (p + z * z / (2 * n)) / den; h = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / den
    return [round(max(0.0, c - h), 4), round(min(1.0, c + h), 4)]
def st_ge(v, target, partial_margin=0.15):
    if v is None: return "未評価"
    if v >= target: return "達成"
    if v >= target - partial_margin * target: return "部分達成"
    return "未達"
def st_le(v, target, partial_margin=1.0):
    if v is None: return "未評価"
    if v <= target: return "達成"
    if v <= target + partial_margin * target + 1e-9: return "部分達成"
    return "未達"

targets = {}
# 1) visual Recall / Precision on independent Sintel S9-style controlled test (S9-CNN)
v3 = lj(RES / "phase3" / "visual_s9_results.json", {})
if v3:
    md = (v3.get("models") or {}).get("s9_cnn", {})
    s = ((md.get("sets") or {}).get("sintel_s9") or {}).get("summary", {})
    tp = int(s.get("important_detected", 0)); nimp = int(s.get("important_events", 0)); fpb = int(s.get("benign_triggered_clips", 0))
    rec = s.get("important_macro_recall"); prec = s.get("event_precision")
    targets["visual_recall"] = {"value": rec, "target": ">=0.80", "status": st_ge(rec, 0.80), "ci": wilson(tp, nimp), "n": nimp, "dataset": "Sintel S9-style injected controlled (held-out)", "note": "controlled injected overlays, not human natural-event GT; macro recall"}
    targets["visual_precision"] = {"value": prec, "target": ">=0.75", "status": st_ge(prec, 0.75), "ci": wilson(tp, tp + fpb), "n": tp + fpb, "dataset": "Sintel S9-style injected controlled (held-out)", "note": "event precision = TP important detections / (TP + benign clips triggered)"}
    targets["visual_recall_hard"] = {"value": ((md.get("sets") or {}).get("sintel_hard") or {}).get("summary", {}).get("important_macro_recall"), "target": ">=0.80 (robustness diagnostic)", "status": "参考", "dataset": "Sintel hard corruptions", "note": "JPEG/blur/dark/noise/downsample; not a separate target"}
# 2) audio event precision/recall/FA/onset
a4 = lj(RES / "phase4" / "audio_s9.json", {})
if a4:
    esc = ((a4.get("student_stage9") or {}).get("esc") or {})
    ev = esc.get("events_calibrated") or {}
    hits = ev.get("hits"); ng = ev.get("total_gt_events"); npred = ev.get("pred_events")
    P = ev.get("event_precision"); R = ev.get("event_recall"); fa = ev.get("false_alarms_per_min"); onset = ev.get("onset_mae_s")
    targets["audio_event_recall"] = {"value": R, "target": ">=0.65", "status": st_ge(R, 0.65), "ci": wilson(int(hits or 0), int(ng or 0)), "n": ng, "dataset": "ESC-50 seed607 test mixtures 285 (630 events)", "note": "artificial mixtures of real ESC recordings; controlled synthetic GT"}
    targets["audio_event_precision"] = {"value": P, "target": ">=0.70", "status": st_ge(P, 0.70), "ci": wilson(int(hits or 0), int(npred or 0)), "n": npred, "dataset": "ESC-50 seed607 test mixtures 285", "note": "event precision"}
    targets["audio_false_alarms_per_min"] = {"value": fa, "target": "<=1.0/min", "status": st_le(fa, 1.0, 1.0), "ci": None, "n": 285, "dataset": "ESC-50 seed607 test mixtures", "note": "false alarms per minute of mixture content"}
    targets["audio_onset_mae_s"] = {"value": onset, "target": "<=0.40s (Stage-8 goal)", "status": st_le(onset, 0.40, 0.25), "ci": None, "n": ng, "dataset": "ESC-50 seed607 test mixtures", "note": "onset MAE on hits"}
# 3) OCR subtitle recall from integrated
i9 = lj(RES / "integrated" / "integrated_s9.json", {})
if i9 and i9.get("runs"):
    hits = 0; tot = 0; per = {}
    for k, r in i9["runs"].items():
        oc = r.get("ocr_eval") or {}; ngt = int(oc.get("subtitle_gt") or 0); rec = oc.get("recall_keyword_overlap")
        if ngt > 0 and rec is not None:
            hits += int(round(float(rec) * ngt)); tot += ngt; per[k] = rec
    val = round(hits / tot, 4) if tot else None
    targets["ocr_subtitle_recall"] = {"value": val, "target": ">=0.95", "status": st_ge(val, 0.95), "ci": wilson(hits, tot), "n": tot, "dataset": "Sintel15/HGF30/Night60 injected subtitle changes (Tesseract OCR)", "note": f"per-timeline={per}"}
# 4) fusion / compiler retention, duplicate reduction
f6 = lj(RES / "phase6" / "fusion_compiler_s9.json", {})
if f6:
    hits = tot = 0; dup_rates = []; tok = []
    for tl, td in (f6.get("timelines") or {}).items():
        m = (td.get("methods") or {}).get("compiled_context") or {}
        gt = int(m.get("gt_total") or 0); gh = int(m.get("gt_hits") or 0); hits += gh; tot += gt
        if m.get("duplicate_reduction_rate") is not None: dup_rates.append(float(m["duplicate_reduction_rate"]))
        if m.get("context_tokens_est") is not None: tok.append(int(m["context_tokens_est"]))
    ret = round(hits / tot, 4) if tot else None; dupr = round(float(sum(dup_rates) / max(1, len(dup_rates))), 4) if dup_rates else None
    targets["important_event_retention"] = {"value": ret, "target": ">=0.90", "status": st_ge(ret, 0.90), "ci": wilson(hits, tot), "n": tot, "dataset": "S9 integrated traces, compiled context (mean over timelines pooled)", "note": "detector recall limits retention; controlled injected GT"}
    targets["duplicate_reduction_rate"] = {"value": dupr, "target": ">=0.70", "status": st_ge(dupr, 0.70), "ci": None, "n": len(dup_rates), "dataset": "S9 integrated traces (raw frame/window candidates -> dedupe)", "note": "mean over timelines"}
    # QA answerable / abstention from compiled context
    ans_hit = ans_n = ab_hit = ab_n = 0; raw_ans_hit = raw_n = 0
    for tl, td in (f6.get("timelines") or {}).items():
        qc = td.get("qa_compiled") or {}; qr = td.get("qa_raw") or {}
        na = int(qc.get("n_answerable") or 0); ans_n += na; ans_hit += int(round(float(qc.get("answerable_correct") or 0) * na))
        nb = int(qc.get("n_unanswerable") or 0); ab_n += nb; ab_hit += int(round(float(qc.get("unanswerable_abstained") or 0) * nb))
        nr = int(qr.get("n_answerable") or 0); raw_n += nr; raw_ans_hit += int(round(float(qr.get("answerable_correct") or 0) * nr))
    qa = round(ans_hit / ans_n, 4) if ans_n else None; ab = round(ab_hit / ab_n, 4) if ab_n else None
    targets["qa_answerable_correct"] = {"value": qa, "target": ">=0.70", "status": st_ge(qa, 0.70), "ci": wilson(ans_hit, ans_n), "n": ans_n, "dataset": "scripted 18Q x timelines on Compiled Context (v4; keyword scoring proxy)", "note": f"raw-context answerable correct={round(raw_ans_hit/max(1,raw_n),4)}; v4 keyword scoring can be optimistic"}
    targets["qa_unanswerable_abstain"] = {"value": ab, "target": ">=0.85", "status": st_ge(ab, 0.85), "ci": wilson(ab_hit, ab_n), "n": ab_n, "dataset": "scripted 6 unanswerable Q x timelines on Compiled Context (v4)", "note": "abstention rate"}
# 5) realtime drop (simulation)
s5 = lj(RES / "phase5" / "async_scheduler_s9.json", {})
if s5:
    pols = s5.get("policies") or {}
    if "adaptive_event_driven" in pols:
        drops = [v.get("frame_drop_rate") for v in pols["adaptive_event_driven"].values() if v.get("frame_drop_rate") is not None]
        mx = max(drops) if drops else None
        targets["realtime_frame_drop_rate"] = {"value": mx, "target": "<0.001 (0.1%)", "status": ("達成" if mx is not None and mx < 0.001 else st_le(mx, 0.001, 1.0)), "ci": None, "n": len(drops), "dataset": "discrete-event scheduler simulation with measured Stage-9 latencies (adaptive_event_driven)", "note": "simulation, not Android/wall-clock realtime; sync_fixed2 comparison in async_scheduler_s9.json"}
# Stage 8 baseline targets for comparison note
base = lj(RES / "phase10" / "stage8_reference.json", {})
out = {"schema": "engawa-stage9-final-eval-v1", "note": "Held-out/independent measurements where possible; controlled injected/synthetic GT explicitly marked; real-device/Android untested. Status thresholds: 達成=target met; 部分達成=within 15% relative (or <=2x for error metrics); 未達=otherwise.", "targets": targets, "counts": {"met": sum(1 for v in targets.values() if v["status"] == "達成"), "partial": sum(1 for v in targets.values() if v["status"] == "部分達成"), "unmet": sum(1 for v in targets.values() if v["status"] == "未達"), "reference": sum(1 for v in targets.values() if v["status"] == "参考")}}
OUT10.mkdir(parents=True, exist_ok=True)
(OUT10 / "final_eval_s9.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
print(json.dumps({"counts": out["counts"], "targets": {k: (v.get("value"), v.get("status"), v.get("ci")) for k, v in targets.items()}}, ensure_ascii=False, indent=1))
