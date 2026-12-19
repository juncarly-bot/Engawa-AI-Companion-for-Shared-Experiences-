#!/usr/bin/env python3
"""Stage 8 Phase 0: re-audit Stage 7 (commit 3c7b114 / content commit 2108709) and the
Long-Video Teacher Lab (commit 669436f) from committed artifacts only.

Checks:
  1. All 157 SHA256 entries in stage7/results/SHA256SUMS.txt recomputed from files.
  2. Key reported metrics recomputed from the JSON artifacts and compared with the
     values quoted in FINAL_REPORT.md / RESEARCH_STATE.json (no trusting prose).
  3. Long-video lab: subtitle effect and acoustic-tag harm recomputed from raw eval JSON.
  4. Recovery of the distilled frame MLP: hash/parity/consistency checks + explicit
     statement that original weights are unrecoverable.
  5. Quantization integrity: which conversions are valid and which failed.
  6. License inventory from Stage 7 manifest + report.
Outputs: results/phase0_audit_stage8.json and prints a summary.
"""
import argparse, hashlib, json, math, os, re, sys
from pathlib import Path

S8 = Path(__file__).resolve().parents[1]
RL = S8.parent                      # research/real-world-cognition-lab
S7 = RL / "stage7"
DEFAULT_LV = S8.parents[3] / "Engawa-long-video-teacher-lab" / "research" / "long-video-teacher-lab"
OUT = S8 / "results"


def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""):
            h.update(ch)
    return h.hexdigest()


def load(p):
    return json.loads(Path(p).read_text(encoding="utf-8"))


def check(name, recomputed, reported, ok=None, note=""):
    if ok is None:
        ok = (recomputed == reported) if not isinstance(recomputed, float) else abs(recomputed - reported) < 5e-5
    return {"check": name, "recomputed": recomputed, "reported": reported, "match": bool(ok), "note": note}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--lv-dir", default=str(DEFAULT_LV))
    args = ap.parse_args()
    audit = {"schema": "engawa-stage8-phase0-audit-v1", "stage7_dir": str(S7), "checks": {}, "failures": []}

    # ---- 1. SHA256 of 157 files ----
    sums_path = S7 / "results" / "SHA256SUMS.txt"
    entries = []
    for line in sums_path.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        h, rel = line.split("  ", 1)
        entries.append((h.strip(), rel.strip()))
    bad = []; missing = []
    for h, rel in entries:
        p = S7 / rel
        if not p.exists():
            missing.append(rel); continue
        got = sha256_file(p)
        if got != h:
            bad.append({"file": rel, "expected": h, "got": got})
    listed = {rel for _, rel in entries}
    extra = []
    for p in S7.rglob("*"):
        if p.is_file():
            rel = p.relative_to(S7).as_posix()
            if rel == "results/SHA256SUMS.txt":
                continue
            if rel not in listed:
                extra.append(rel)
    audit["checks"]["sha256_157"] = {
        "entries": len(entries), "verified": len(entries) - len(bad) - len(missing),
        "mismatched": bad, "missing": missing, "unlisted_files": extra,
        "pass": (len(entries) == 157 and not bad and not missing and not extra),
        "sha256sums_sha256": sha256_file(sums_path),
    }
    if not audit["checks"]["sha256_157"]["pass"]:
        audit["failures"].append("stage7_sha256")

    # ---- 2. Key Stage 7 numbers recomputed from JSON ----
    R = S7 / "results"
    frame = load(R / "frame_s7.json")
    track = load(R / "tracking_s7.json")
    audio = load(R / "audio_s7.json")
    asr = load(R / "asr_s7.json")
    rej = load(R / "rejection_v4_eval.json")
    wm = load(R / "world_model_s7.json")
    integ = load(R / "integrated_trial_s7.json")
    android = load(R / "android_lightweight_s7.json")
    rec = load(R / "frame_mlp80_recovery.json")
    st7 = load(S7 / "RESEARCH_STATE.json")

    ce7 = frame["controlled_events"]["hgb_stage7_features_80"]
    hgb7_recall = round(float(sum(ce7["important"][e]["recall"] for e in ce7["important"]) / len(ce7["important"])), 4)
    sel = track["selected_config_on_dev"]["per_seq"]["MOT17-11-FRCNN"]
    ev_cal = audio["student_conformer"]["events_calibrated"]
    asr_ja = asr["summary_metric_by_method_lang_cond"]["sensevoice_small_funasr"]["ja_jp"]
    test_split = rej["splits"]["test"]
    test_summary = test_split["summary"]
    test_reject_micro = test_summary["reject_micro_recall"]["v4"]
    test_reject_macro = test_summary["reject_macro_recall"]["v4"]
    c = []
    c.append(check("frame_hgb7_important_macro_recall", hgb7_recall, 0.4389, note="mean of notification/subtitle/hud_change recall"))
    c.append(check("frame_hgb7_notification_recall", ce7["important"]["notification"]["recall"], 0.3667))
    c.append(check("frame_hgb7_subtitle_recall", ce7["important"]["subtitle"]["recall"], 0.55))
    c.append(check("frame_hgb7_hud_recall", ce7["important"]["hud_change"]["recall"], 0.40, ok=abs(ce7["important"]["hud_change"]["recall"] - 0.4) < 1e-9))
    c.append(check("frame_hgb7_mean_new_f1", frame["models"]["hgb_stage7_features_80"]["mean_new_f1"], 0.8779))
    c.append(check("frame_hgb7_false_triggers_per_min", frame["models"]["hgb_stage7_features_80"]["mean_new_false_triggers_per_min"], 0.798))
    c.append(check("tracking_test11_idf1", sel["idf1"], 0.5323))
    c.append(check("tracking_test11_reentry_same_id_rate", sel["reentry_same_id_rate"], 0.44))
    c.append(check("tracking_test11_idsw", sel["id_switches"], 36))
    c.append(check("audio_conformer_event_precision", ev_cal["event_precision"], 0.4466))
    c.append(check("audio_conformer_event_recall", ev_cal["event_recall"], 0.5175))
    c.append(check("audio_conformer_onset_mae_s", ev_cal["onset_mae_s"], 0.454))
    c.append(check("asr_sensevoice_ja_snr0_cer", asr_ja["snr0"], 0.0786))
    c.append(check("rejection_v4_test_reject_micro", test_reject_micro, 0.9858))
    c.append(check("rejection_v4_test_reject_macro", test_reject_macro, 0.9917))
    c.append(check("rejection_v4_test_answerable_answered", test_summary["answerable_answer_rate"]["v4"], 0.963))
    audit["checks"]["stage7_key_metrics"] = c
    for x in c:
        if not x["match"] and not (abs((x["recomputed"] or 0) - (x["reported"] or 0)) < 5e-4):
            audit["failures"].append("metric:" + x["check"])

    # tracker / audio / asr context for baseline table
    audit["stage7_baseline"] = {
        "frame": {
            "hgb6_mean_new_f1": frame["models"]["hgb_stage6_features_56"]["mean_new_f1"],
            "hgb7_mean_new_f1": frame["models"]["hgb_stage7_features_80"]["mean_new_f1"],
            "hgb7_important_macro_recall": hgb7_recall,
            "hgb7_json_bytes": frame["models"]["hgb_stage7_features_80"].get("json_export_bytes"),
            "mlp_original_new_f1": frame["models"]["distilled_mlp_80"]["mean_new_f1"],
            "mlp_recovered_heldout_f1": rec["heldout_distill_val"]["f1"],
            "mlp_recovered_bytes": rec["weights_bytes"],
            "mlp_recovered_sha256": rec["weights_sha256"],
            "distill_n": frame.get("distill_data", {}).get("n"),
            "films_new_total_min": round(sum(v["duration_min"] for k, v in frame["films"].items() if v["split"] == "new_independent"), 2),
        },
        "tracking": {
            "dev_10_idf1": track["selected_config_on_dev"]["per_seq"]["MOT17-10-FRCNN"]["idf1"],
            "dev_13_idf1": track["selected_config_on_dev"]["per_seq"]["MOT17-13-FRCNN"]["idf1"],
            "test11_idf1": sel["idf1"], "test11_mota": sel["mota"], "test11_idsw": sel["id_switches"],
            "test11_reentry": sel["reentry_same_id_rate"],
            "test11_reentry_gap30": sel["reentry_same_id_rate_gap30"],
            "stage6_equiv_test11_idf1": track["stage6_equivalent"]["MOT17-11-FRCNN"]["idf1"],
            "best_test11_note": "public_frcnn bytetrack_tuned 0.5917 per TRACKING_REPORT (dev-selected config is 0.5323)",
        },
        "audio": {
            "ensemble_mix_macro_f1_val_thr": audio["teacher_ensemble_ast_clap"]["mix_at_val_thr"]["macro_f1"],
            "ensemble_mix_macro_f1_default": audio["teacher_ensemble_ast_clap"]["mix_default"]["macro_f1"],
            "ast_mix_macro_f1_calibrated": audio["teacher_ast"]["mix_calibrated"]["macro_f1"],
            "clap_mix_macro_f1_calibrated": audio["teacher_clap"]["mix_calibrated"]["macro_f1"],
            "conformer_mix_macro_f1_default": audio["student_conformer"]["mix_default"]["macro_f1"],
            "conformer_event_precision": ev_cal["event_precision"], "conformer_event_recall": ev_cal["event_recall"],
            "conformer_onset_mae_s": ev_cal["onset_mae_s"], "conformer_params": audio["student_conformer"]["n_params"],
        },
        "asr": {"sensevoice_ja": asr_ja, "whisper_small_hf_ja": asr["summary_metric_by_method_lang_cond"]["whisper_small_hf"]["ja_jp"]},
        "rejection_v4": {"test_reject_micro": test_reject_micro, "test_reject_macro": test_reject_macro},
        "world_model": {"keys": list(wm.keys())[:12]},
        "integrated": {"keys": list(integ.keys())[:12]},
    }

    # ---- 3. Long-video lab cross-check (subtitle effect & acoustic tag harm) ----
    lv = Path(args.lv_dir)
    if lv.exists():
        sm = load(lv / "results" / "summary_metrics.json")
        abl = sm.get("ablation", {})
        # structure discovery: ablation is dict keyed by dataset -> condition -> model or list
        def find_metric(obj, *names):
            if isinstance(obj, dict):
                for n in names:
                    if n in obj and isinstance(obj[n], (int, float)):
                        return obj[n]
                for v in obj.values():
                    r = find_metric(v, *names)
                    if r is not None:
                        return r
            elif isinstance(obj, list):
                for v in obj:
                    r = find_metric(v, *names)
                    if r is not None:
                        return r
            return None
        # evaluate raw predictions directly for an independent recomputation
        raw = load(lv / "results" / "raw" / "eval_qwen3_4b_vmme_ablation.json")
        # raw schema: find list of prediction dicts
        preds = raw if isinstance(raw, list) else next((v for v in raw.values() if isinstance(v, list) and v and isinstance(v[0], dict) and "condition" in v[0]), [])
        by_cond = {}
        for p in preds:
            cond = p.get("condition"); ds = p.get("dataset", "vmme")
            by_cond.setdefault((ds, cond), [0, 0])
            by_cond[(ds, cond)][0] += 1
            by_cond[(ds, cond)][1] += int(bool(p.get("correct")))
        lv_abl = {f"{ds}:{cond}": {"n": n, "correct": k, "acc": round(k / max(1, n), 4)} for (ds, cond), (n, k) in sorted(by_cond.items())}
        audit["checks"]["long_video_lab"] = {
            "source_dir": str(lv),
            "qwen3_4b_vmme_ablation_recomputed": lv_abl,
            "subtitle_effect_frames32_to_subs": round(lv_abl.get("vmme:frames32_subs", {}).get("acc", 0) - lv_abl.get("vmme:frames32", {}).get("acc", 0), 4),
            "audio_tag_effect_frames32_to_audio": round(lv_abl.get("vmme:frames32_audio", {}).get("acc", 0) - lv_abl.get("vmme:frames32", {}).get("acc", 0), 4),
            "note": "recomputed from results/raw/eval_qwen3_4b_vmme_ablation.json in commit 669436f; n=45 per condition",
        }
        # SHA256SUMS of long-video lab
        lvsums = lv / "results" / "SHA256SUMS.txt"
        if lvsums.exists():
            okc = 0; badc = 0; total = 0
            for line in lvsums.read_text(encoding="utf-8").splitlines():
                if not line.strip(): continue
                parts = line.split("  ", 1)
                if len(parts) != 2: continue
                h, rel = parts; total += 1
                p = lv / rel
                if p.exists() and sha256_file(p) == h.strip(): okc += 1
                else: badc += 1
            audit["checks"]["long_video_lab"]["sha256sums_entries"] = total
            audit["checks"]["long_video_lab"]["sha256sums_verified"] = okc
            audit["checks"]["long_video_lab"]["sha256sums_bad"] = badc
        # event conversion
        ecm_p = lv / "results" / "event_conversion_metrics.json"
        if ecm_p.exists():
            ecm = load(ecm_p)
            audit["checks"]["long_video_lab"]["event_conversion_keys"] = list(ecm.keys())[:12]
        # event QA table
        audit["checks"]["long_video_lab"]["event_qa_csv"] = (lv / "results" / "EVENT_QA_RESULTS.csv").read_text(encoding="utf-8")[:1200]
    else:
        audit["checks"]["long_video_lab"] = {"error": "long-video dir not found", "path": str(lv)}

    # ---- 4. Weight recovery checks ----
    w_pt = S7 / "weights" / "s7_frame_mlp80.pt"
    w_onnx = S7 / "weights" / "s7_frame_mlp80.onnx"
    w_onnx_i8 = S7 / "weights" / "s7_frame_mlp80_int8.onnx"
    w_pruned = S7 / "weights" / "s7_frame_mlp80_pruned50.pt"
    rec_checks = {
        "s7_frame_mlp80_pt_bytes": w_pt.stat().st_size, "pt_sha256": sha256_file(w_pt),
        "matches_recovery_record": sha256_file(w_pt) == rec["weights_sha256"],
        "onnx_bytes": w_onnx.stat().st_size, "onnx_int8_bytes": w_onnx_i8.stat().st_size, "pruned50_bytes": w_pruned.stat().st_size,
        "original_weights_recoverable": False,
        "reason": "Original in-memory model was lost on kernel restart before torch.save; recovery is deterministic retrain from saved npz with identical code/seed/epochs. NEW-film metrics in frame_s7.json belong to the lost original run and cannot be recomputed.",
        "distill_npz_sha256": sha256_file(R / "frame_distill_data.npz"),
        "recovered_heldout": rec["heldout_distill_val"],
    }
    audit["checks"]["weight_recovery"] = rec_checks
    if not rec_checks["matches_recovery_record"]:
        audit["failures"].append("recovered_weight_hash_mismatch")

    # ---- 5. Quantization integrity ----
    fme = android.get("frame_mlp_eval", {})
    q = {"frame_mlp_eval_keys": list(fme.keys()) if isinstance(fme, dict) else None, "errors": android.get("errors"), "note": android.get("note")}
    def walk_find(obj, key_sub):
        out = []
        if isinstance(obj, dict):
            for k, v in obj.items():
                if key_sub in str(k).lower():
                    out.append({k: v if not isinstance(v, (dict, list)) else (list(v.keys()) if isinstance(v, dict) else f"list[{len(v)}]")})
                out += walk_find(v, key_sub)
        elif isinstance(obj, list):
            for v in obj:
                out += walk_find(v, key_sub)
        return out
    q["frame_mlp_f1_entries"] = walk_find(fme, "f1")[:40]
    q["all_f1_values"] = re.findall(r'"([a-zA-Z0-9_+]+)":\s*\{[^{}]*"f1":\s*([0-9.]+)', json.dumps(fme))[:40]
    audit["checks"]["quantization"] = q

    # ---- 6. License inventory (from stage7 manifest) ----
    man = load(S7 / "DATASET_MANIFEST.json")
    audit["checks"]["stage7_manifest_keys"] = list(man.keys())[:20]
    audit["checks"]["licenses_from_research_state"] = st7.get("data_and_licenses", {})

    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "phase0_audit_stage8.json").write_text(json.dumps(audit, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({k: (v if k != "long_video_lab" else {kk: vv for kk, vv in v.items() if kk != "event_qa_csv"}) for k, v in audit["checks"].items()}, ensure_ascii=False, indent=1)[:6000])
    print("FAILURES:", audit["failures"])


if __name__ == "__main__":
    main()
