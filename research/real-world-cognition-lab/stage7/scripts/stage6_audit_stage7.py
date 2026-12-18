"""Stage-7 Phase 0 audit: verify Stage-6 headline numbers from saved Stage-6 artifacts (read-only).
Loads research/real-world-cognition-lab/stage6/results/*.json (via relative path from stage7) and
recomputes derived metrics where raw quantities exist."""
from __future__ import annotations
import json, math, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE7 = HERE.parents[0]
STAGE6 = STAGE7.parent / "stage6"
S6R = STAGE6 / "results"
R = STAGE7 / "results"


def load(p):
    return json.loads(Path(p).read_text(encoding="utf-8"))


def approx(a, b, tol=1e-3):
    return abs(float(a) - float(b)) <= tol


def main():
    out = {"source_stage6_dir": str(STAGE6), "checks": [], "derived": {}}
    def chk(name, value, expected, ok, note=""):
        out["checks"].append({"name": name, "value": value, "expected_stage6": expected, "match": bool(ok), "note": note})

    # 1 frame selection
    fs = load(S6R / "frame_selection.json"); hgb = fs["methods"]["learned_hgb"]
    chk("HGB F1", hgb["f1"], 0.9139, approx(hgb["f1"], 0.9139), "leave-one-film-out mean, ffmpeg scene proxy")
    chk("HGB false triggers/min non-ref", hgb["false_triggers_per_min_nonref"], 0.8387, approx(hgb["false_triggers_per_min_nonref"], 0.8387), "machine proxy")
    chk("HGB precision/recall/selected_fraction", [hgb["precision"], hgb["recall"], hgb["selected_fraction"]], [0.9099, 0.9185, 0.0833],
        approx(hgb["precision"], 0.9099) and approx(hgb["recall"], 0.9185) and approx(hgb["selected_fraction"], 0.0833))
    base = fs["methods"]["baseline_global_mae_thr"]; chk("baseline global MAE F1", base["f1"], 0.7195, approx(base["f1"], 0.7195)); 
    # 2 tracking
    tr = load(S6R / "tracking_metrics_mot17.json"); tk = tr["trackers"]
    id10 = tk["MOT17-10-FRCNN:bytetrack_like"]; id13 = tk["MOT17-13-FRCNN:bytetrack_like"]
    chk("MOT17-10 ByteTrack-like IDF1", id10["idf1"], 0.4283, approx(id10["idf1"], 0.4283), "public FRCNN dets, GT seq10")
    chk("MOT17-13 ByteTrack-like IDF1", id13["idf1"], 0.4621, approx(id13["idf1"], 0.4621), "public FRCNN dets, GT seq13")
    chk("MOT17-10 ByteTrack IDSW", id10["id_switches"], 426, id10["id_switches"] == 426)
    chk("MOT17-13 ByteTrack IDSW", id13["id_switches"], 618, id13["id_switches"] == 618)
    # independent recompute of IDF1 proxy from tp/fp/fn + idtp not possible; recompute ratio from stored
    u = tr["gt_detection_upper_bound"]
    chk("GT det upper MOT17-10 IDF1", u["MOT17-10-FRCNN:kalman_iou"]["idf1"], 0.93, approx(u["MOT17-10-FRCNN:kalman_iou"]["idf1"], 0.93), "diagnostic GT-box upper bound")
    chk("GT det upper MOT17-13 IDF1", u["MOT17-13-FRCNN:kalman_iou"]["idf1"], 0.895, approx(u["MOT17-13-FRCNN:kalman_iou"]["idf1"], 0.895), "diagnostic")
    chk("MOT17-10 detA (public dets, ByteTrack-like)", id10["detA"], 0.5276, approx(id10["detA"], 0.5276), "detection recall bound; Stage6 FINAL_REPORT rounded as detA .52")
    chk("MOT17-13 detA (public dets, ByteTrack-like)", id13["detA"], 0.5309, approx(id13["detA"], 0.5309), "detection recall bound")
    # 3 audio event
    ae = load(S6R / "audio_event_metrics_v2.json")
    mlp = ae["clap"]["trained_heads"]["clap_mlp_head"]; c2 = ae["crnn_v2"]
    chk("CLAP+MLP mixture macro-F1", mlp["mixtures_overall"]["macro_f1"], 0.5848, approx(mlp["mixtures_overall"]["macro_f1"], 0.5848), "ESC-50 fold4-5 artificial mixtures n=285")
    chk("CLAP+MLP mixture mAP", mlp["mixtures_overall"]["mAP"], 0.6898, approx(mlp["mixtures_overall"]["mAP"], 0.6898))
    chk("CRNN v2 event precision", c2["event_metrics"]["event_precision"], 0.1856, approx(c2["event_metrics"]["event_precision"], 0.1856), "threshold 0.4, min_len 2, IoU>=0.1")
    chk("CRNN v2 event recall", c2["event_metrics"]["event_recall"], 0.5429, approx(c2["event_metrics"]["event_recall"], 0.5429))
    # recompute precision/recall from counts
    em = c2["event_metrics"]; rec_calc = em["hits"] / em["total_gt_events"]; pr_calc = em["hits"] / em["pred_events"]
    chk("CRNN v2 event recall recomputed", round(rec_calc, 4), 0.5429, approx(rec_calc, 0.5429), "recomputed hits/total_gt_events from counts")
    chk("CRNN v2 event precision recomputed", round(pr_calc, 4), 0.1856, approx(pr_calc, 0.1856), "recomputed hits/pred_events from counts")
    chk("CLAP zero-shot mixture macro-F1", ae["clap"]["zero_shot_prev"]["mixtures_overall"]["macro_f1"], 0.0904, approx(ae["clap"]["zero_shot_prev"]["mixtures_overall"]["macro_f1"], 0.0904))
    # 4 ASR
    en = load(S6R / "enhancement_asr_metrics.json"); sm = en["models"]["small"]["conditions"]
    chk("Whisper-small SNR0 noisy CER", sm["snr0:noisy"]["corpus_cer"], 0.205, approx(sm["snr0:noisy"]["corpus_cer"], 0.205), "16 held-out FLEURS clips + BBB BGM")
    chk("Whisper-small SNR0 U-Net CER", sm["snr0:unet"]["corpus_cer"], 0.218, approx(sm["snr0:unet"]["corpus_cer"], 0.218))
    chk("Whisper-small clean CER", sm["clean:noisy"]["corpus_cer"], 0.1126, approx(sm["clean:noisy"]["corpus_cer"], 0.1126))
    chk("Env event retention U-Net", en["environmental_event_retention"]["clap_zero_shot_top1_after_unet"], 0.73, approx(en["environmental_event_retention"]["clap_zero_shot_top1_after_unet"], 0.73))
    # 5 game
    gm = load(S6R / "game_metrics.json"); stg = gm["state_metrics"]
    chk("HUD CNN synthetic event macro-F1", stg["event_macro_f1"], 0.874, approx(stg["event_macro_f1"], 0.874), "unseen synthetic titles (simulation, platformer); NOT real games")
    chk("HUD CNN event accuracy", stg["event_accuracy"], 0.9869, approx(stg["event_accuracy"], 0.9869))
    chk("HUD CNN combat_end F1", stg["event_f1_by_class"]["combat_end"], 0.0, stg["event_f1_by_class"]["combat_end"] == 0.0)
    chk("HUD CNN HP MAE", stg["hp_mae"], 15.498, approx(stg["hp_mae"], 15.498))
    # 6 rejection v3
    rj = load(S6R / "rejection_v3_eval.json"); sets = rj["sets"]
    chk("v3 answerable answered rate", sets["answerable"]["v3"]["answered_rate"], 0.9375, approx(sets["answerable"]["v3"]["answered_rate"], 0.9375))
    chk("v3 answerable id-hit@6", sets["answerable"]["v3"]["id_hit@6_rate"], 0.875, approx(sets["answerable"]["v3"]["id_hit@6_rate"], 0.875))
    chk("v3 future reject abstain", sets["future_reject"]["v3"]["abstain_rate"], 0.2333, approx(sets["future_reject"]["v3"]["abstain_rate"], 0.2333))
    chk("v3 evidence-hidden reject abstain", sets["evidence_hidden_reject"]["v3"]["abstain_rate"], 0.2333, approx(sets["evidence_hidden_reject"]["v3"]["abstain_rate"], 0.2333))
    chk("v3 contradiction reject abstain", sets["contradiction_reject"]["v3"]["abstain_rate"], 0.3, approx(sets["contradiction_reject"]["v3"]["abstain_rate"], 0.3))
    chk("v2 contradiction reject abstain", sets["contradiction_reject"]["v2"]["abstain_rate"], 0.1333, approx(sets["contradiction_reject"]["v2"]["abstain_rate"], 0.1333))
    # derived: v3 overall construct reject recall (future,evidence_hidden,nonexistent,contradiction)
    n_tot = 60 + 60 + 40 + 30
    rej_correct = sum(round(sets[k]["v3"]["abstain_rate"] * sets[k]["v3"]["n"]) for k in ["future_reject", "evidence_hidden_reject", "nonexistent_reject", "contradiction_reject"])
    out["derived"]["v3_constructed_reject_macro_recall"] = round(float(sum(sets[k]["v3"]["abstain_rate"] for k in ["future_reject", "evidence_hidden_reject", "nonexistent_reject", "contradiction_reject"]) / 4), 4)
    out["derived"]["v3_constructed_reject_micro_recall"] = round(rej_correct / n_tot, 4)
    out["derived"]["v3_overall_reject_micro_recall_note"] = "constructed reject sets only (190 queries), public non-sealed"
    # Stage6 centroid-head consistency: feature dim mismatch check flag for reuse feasibility
    fe_cfg = {}
    try:
        import importlib.util
        spec = importlib.util.spec_from_file_location("s6fe", STAGE6 / "scripts" / "eval_rejection_v3.py")
        fe_cfg["eval_rejection_v3_py_present"] = spec is not None and (STAGE6 / "scripts" / "eval_rejection_v3.py").exists()
    except Exception as e:
        fe_cfg["eval_rejection_v3_py_present"] = False
    out["derived"]["reusable_stage6_artifacts"] = {
        "v3_submission_dir": (STAGE6 / "independent_submission_v3").exists(), "event_schema": (STAGE6 / "EVENT_SCHEMA.json").exists(),
        "frame_hgb_script": (STAGE6 / "gpu" / "s6_frame.py").exists(), "audio_script": (STAGE6 / "gpu" / "s6_audio_event2.py").exists(),
        "enhance_script": (STAGE6 / "gpu" / "s6_enhance_asr.py").exists(), "tracking_script": (STAGE6 / "gpu" / "s6_tracking_reid.py").exists(),
        "tracking_metrics": (S6R / "tracking_metrics_mot17.json").exists(), "weights_count": len(list((STAGE6 / "weights").glob("*"))) if (STAGE6 / "weights").exists() else 0,
        "eval_rejection_v3_py": fe_cfg["eval_rejection_v3_py_present"]}
    out["all_checks_match"] = all(c["match"] for c in out["checks"])
    out["n_checks"] = len(out["checks"])
    R.mkdir(exist_ok=True)
    (R / "stage6_audit.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"checks {len(out['checks'])} all_match {out['all_checks_match']}")
    for c in out["checks"]:
        if not c["match"]: print("MISMATCH", c)
    print("derived", json.dumps(out["derived"], ensure_ascii=False)[:500])


if __name__ == "__main__":
    main()
