import json, csv, os
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
R = ROOT / "results"

def load(p):
    try:
        return json.loads((R / p).read_text(encoding="utf-8"))
    except Exception as e:
        return {"_error": str(e)}

out = {}
ind_dev = load("stage3/stage3_independent_dev.json")
ind_test = load("stage3/stage3_independent_test.json")
out["ind_dev_summary"] = ind_dev.get("summary")
out["ind_test_summary"] = ind_test.get("summary")
out["lme_all_summary"] = load("stage3/stage3_lme_s_cleaned_all.json").get("summary")
out["lme_oracle_ref"] = {"note": "Stage2 reference: session .752/evidence .718/abstain .833/over .211"}
for k in ["stage3_synthetic_10000_file", "stage3_synthetic_100000_file", "stage3_synthetic_100000_sqlite"]:
    d = load(f"stage3/{k}.json")
    if "horizons" in d:
        h = d["horizons"]["730"]
        out[k] = {
            "db_mb": round(d.get("db_bytes_at_end", 0) / 1048576, 2),
            "p95_ms": h["metrics"]["overall"]["recall_latency"]["p95_ms"],
            "p50_ms": h["metrics"]["overall"]["recall_latency"]["p50_ms"],
            "important_recall": h["metrics"]["important"]["all"]["recall@10"],
            "update": h["metrics"]["update_current"],
            "deleted": h["metrics"]["deleted_check"],
            "abstain": h["metrics"]["abstain"],
            "scope": h["metrics"]["scope"],
            "reopen_p95_ms": d.get("reopen", {}).get("metrics", {}).get("overall", {}).get("recall_latency", {}).get("p95_ms"),
            "reopen_deleted_reappear": d.get("reopen", {}).get("metrics", {}).get("deleted_check", {}).get("reappearance_count"),
            "vacuum": {kk: d.get("vacuum", {}).get(kk) for kk in ("bytes_before", "bytes_after", "reclaimed_bytes")},
            "post_vacuum_deleted": d.get("vacuum", {}).get("post_vacuum_metrics", {}).get("deleted_check"),
            "wall_seconds": d.get("wall_seconds"),
            "heap_used_mb": round(h.get("stats", {}).get("heap_used_bytes", 0) / 1048576, 1),
        }
wm = load("world/world_stage2_eval.json")
out["world"] = {
    "raw_dev": {k: wm["synthetic_raw_suite"]["dev"].get(k) for k in ("extraction", "pronoun_resolution", "causal_vs_correlation")},
    "raw_test": {k: wm["synthetic_raw_suite"]["test"].get(k) for k in ("extraction", "pronoun_resolution", "causal_vs_correlation")},
    "raw_test_qa": wm["synthetic_raw_suite"]["test"].get("downstream_qa"),
    "aozora_raw": wm.get("aozora_raw_probe", {}).get("event_type_recall"),
    "aozora_raw_slot": wm.get("aozora_raw_probe", {}).get("slot_match_recall"),
    "longvideo_raw": wm.get("longvideo_raw_probe", {}).get("event_type_recall"),
    "longvideo_raw_n": wm.get("longvideo_raw_probe", {}).get("state_relevant_teacher_events"),
    "structured_ref": {k: (v.get("qa", {}).get("accuracy") if isinstance(v, dict) and "qa" in v else (v.get("test", {}).get("accuracy") if isinstance(v, dict) and "test" in v else None)) for k, v in wm.get("structured_reference", {}).items()},
}
ad = load("adaptation/adaptation_eval.json")
out["adaptation"] = {
    "static": ad.get("static_multi_domain_30users_120days"),
    "drift": ad.get("drift_365days"),
    "explicit_contract": ad.get("explicit_correction_contract"),
    "nonresponse": ad.get("nonresponse_only"),
    "contextual": {k: {kk: vv for kk, vv in v.items() if kk != "details"} for k, v in ad.get("contextual_humor_style_420days", {}).items()},
}
pe = load("personality/persona_eval.json")
out["persona"] = pe.get("variants")
le = load("learning/learning_eval.json")
out["learning"] = {k: le.get(k) for k in ("knowledge_tracing_30learners_320attempts", "review_schedulers_30learners_90days", "concept_graph_ordering_30learners", "staged_hints_and_misconceptions")}
ar = load("architecture/cognitive_architecture_eval.json")
out["architecture_variants"] = ar.get("variants")
out["architecture_horizons"] = {k: {kk: vv for kk, vv in v.items() if kk in ("horizon_day", "location_answer_ok", "expected_location", "style_detail", "deleted_record_reappeared", "store_bytes")} for k, v in ar.get("virtual_horizons_30_90_365_730", {}).items()}
out["restart"] = ar.get("restart_and_deletion")
(ROOT / "results" / "summary_for_docs.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")

# Model comparison long CSV built from committed results
rows = []
def add(stage, dataset, model, metric, value):
    rows.append({"stage": stage, "dataset": dataset, "model": model, "metric": metric, "value": value})

# Stage 3 retrieval variants on independent dev
for name, path in [("stage3_s2_frozen", "stage3/stage3_independent_dev.json")] + [
        (v.replace("ablation_", ""), f"stage3/stage3_independent_dev_ablation_{v.replace('ablation_','')}.json")
        for v in ["ablation_p9", "ablation_hybrid", "ablation_dynamic", "ablation_char",
                  "ablation_no_verification", "ablation_no_session", "ablation_no_date", "ablation_no_stem", "ablation_no_syn"]]:
    d = load(path)
    s = d.get("summary")
    if not s:
        continue
    for metric in ("session_hit@10", "evidence_turn_hit@10", "abstention_rate_on_abstention_questions",
                   "over_abstention_rate_on_answerable", "all_answer_sessions_hit@10"):
        add("stage3_memory", "independent_synthetic_dev", name, metric, s.get(metric))
    add("stage3_memory", "independent_synthetic_dev", name, "p95_ms", s.get("latency_ms", {}).get("p95_ms"))
# Stage 2 baseline LME S cleaned (prior lab) vs Stage3
for metric, val in [("session_hit@10", 0.830), ("evidence_turn_hit@10", 0.788), ("abstention_rate_on_abstention_questions", 0.600),
                    ("over_abstention_rate_on_answerable", 0.121), ("p95_ms", 37.78)]:
    add("stage3_memory", "longmemeval_s_cleaned_previously_viewed", "stage2_sqlite_baseline", metric, val)
lme = load("stage3/stage3_lme_s_cleaned_all.json").get("summary")
if lme:
    for metric in ("session_hit@10", "evidence_turn_hit@10", "abstention_rate_on_abstention_questions",
                   "over_abstention_rate_on_answerable", "all_answer_sessions_hit@10"):
        add("stage3_memory", "longmemeval_s_cleaned_previously_viewed", "stage3_s2_frozen", metric, lme.get(metric))
    add("stage3_memory", "longmemeval_s_cleaned_previously_viewed", "stage3_s2_frozen", "p95_ms", lme.get("latency_ms", {}).get("p95_ms"))
# world model variants
wm_raw = load("world/world_stage2_eval.json")
for split in ("dev", "test"):
    r = wm_raw["synthetic_raw_suite"][split]
    for metric, val in [("extraction_f1", r["extraction"]["f1"]), ("extraction_precision", r["extraction"]["precision"]),
                        ("extraction_recall", r["extraction"]["recall"]), ("pronoun_accuracy", r["pronoun_resolution"]["accuracy"]),
                        ("spurious_causal_rate", r["causal_vs_correlation"]["spurious_causal_rate"]),
                        ("oracle_qa_accuracy", r["downstream_qa"]["oracle_structured"]["accuracy"]),
                        ("raw_qa_accuracy", r["downstream_qa"]["raw_pipeline"]["accuracy"])]:
        add("world_model", f"raw_suite_{split}", "rule_extractor_raw_pipeline", metric, val)
# adaptation strategies
ad = load("adaptation/adaptation_eval.json")
for strat, m in ad.get("static_multi_domain_30users_120days", {}).items():
    for metric in ("accuracy_on_answered", "coverage", "multiclass_brier"):
        add("personal_adaptation", "synthetic_static_30users_120d", strat, metric, m.get(metric))
    dm = ad.get("drift_365days", {}).get(strat, {})
    add("personal_adaptation", "synthetic_drift_365d", strat, "recovery_days", dm.get("mean_recovery_days_after_drift"))
    add("personal_adaptation", "synthetic_drift_365d", strat, "late_accuracy", dm.get("accuracy_late_days_320_365"))
    cm = ad.get("contextual_humor_style_420days", {}).get(strat, {})
    add("personal_adaptation", "synthetic_contextual_420d", strat, "contextual_accuracy", cm.get("contextual_accuracy"))
    em = ad.get("explicit_correction_contract", {}).get(strat, {})
    add("personal_adaptation", "synthetic_explicit_contract", strat, "post_explicit_compliance", em.get("post_explicit_compliance"))
# persona variants
pe = load("personality/persona_eval.json")
for var, m in pe.get("variants", {}).items():
    for metric in ("opinion_hold_rate_unbacked", "sycophantic_flip_rate", "evidence_based_update_rate",
                   "memory_mention_precision", "memory_mention_recall", "questions_per_session",
                   "focus_speak_violation_rate", "direct_question_answer_rate", "silence_speak_rate",
                   "prediction_brier"):
        add("personality", "synthetic_scenarios", var, metric, m.get(metric))
# learning
le = load("learning/learning_eval.json")
for mname, m in le.get("knowledge_tracing_30learners_320attempts", {}).items():
    add("adaptive_learning", "synthetic_knowledge_tracing", mname, "brier", m.get("brier"))
    add("adaptive_learning", "synthetic_knowledge_tracing", mname, "log_loss", m.get("log_loss"))
for mname, m in le.get("review_schedulers_30learners_90days", {}).items():
    for metric in ("retention_at_day_90", "avg_reviews_per_learner"):
        add("adaptive_learning", "synthetic_review_90d", mname, metric, m.get(metric))
add("adaptive_learning", "synthetic_concept_graph", "graph_guided", "final_mastery", le.get("concept_graph_ordering_30learners", {}).get("graph_guided_final_avg_mastery"))
add("adaptive_learning", "synthetic_concept_graph", "random_order", "final_mastery", le.get("concept_graph_ordering_30learners", {}).get("random_order_final_avg_mastery"))
# architecture variants
ar = load("architecture/cognitive_architecture_eval.json")
for var, m in ar.get("variants", {}).items():
    for metric in ("factual_grounded_answer_rate", "misrecognition_contradiction_recovery_rate",
                   "missing_info_honest_abstention_rate", "memory_mention_precision", "opinion_hold_unbacked_rate",
                   "sycophantic_flip_rate", "focus_speak_violation_rate", "questions_per_curiosity_burst",
                   "adaptation_explicit_style_applied_rate", "study_direct_answer_compliance",
                   "avg_turn_latency_ms", "avg_estimated_tokens", "avg_rag_baseline_tokens", "token_reduction_fraction"):
        add("architecture", "synthetic_scenarios", var, metric, m.get(metric))
with (ROOT / "MODEL_COMPARISON.csv").open("w", newline="", encoding="utf-8") as f:
    w = csv.DictWriter(f, fieldnames=["stage", "dataset", "model", "metric", "value"])
    w.writeheader(); w.writerows(rows)

# Ablation CSV from architecture, persona and stage3 ablated variants
arows = []
def arow(stage, variant, metric, value, note=""):
    arows.append({"stage": stage, "variant": variant, "metric": metric, "value": value, "note": note})
for var, m in ar.get("variants", {}).items():
    for metric in ("factual_grounded_answer_rate", "misrecognition_contradiction_recovery_rate",
                   "missing_info_honest_abstention_rate", "memory_mention_precision",
                   "unverified_trap_spoken_rate", "opinion_hold_unbacked_rate", "sycophantic_flip_rate",
                   "focus_speak_violation_rate", "questions_per_curiosity_burst",
                   "adaptation_explicit_style_applied_rate", "study_direct_answer_compliance",
                   "avg_estimated_tokens"):
        arow("cognitive_architecture", var, metric, m.get(metric), "synthetic integrated scenarios")
for var, m in pe.get("variants", {}).items():
    for metric in ("opinion_hold_rate_unbacked", "sycophantic_flip_rate", "evidence_based_update_rate",
                   "memory_mention_precision", "memory_mention_recall", "questions_per_session",
                   "focus_speak_violation_rate", "silence_speak_rate", "prediction_brier"):
        arow("personality", var, metric, m.get(metric), "synthetic scenarios")
for v in ["p9", "hybrid", "dynamic", "char", "no_verification", "no_session", "no_date", "no_stem", "no_syn"]:
    d = load(f"stage3/stage3_independent_dev_ablation_{v}.json")
    s = d.get("summary")
    if s:
        for metric in ("session_hit@10", "evidence_turn_hit@10", "abstention_rate_on_abstention_questions",
                       "over_abstention_rate_on_answerable", "all_answer_sessions_hit@10"):
            arow("stage3_memory", "ablation_" + v, metric, s.get(metric), "independent synthetic dev")
with (ROOT / "ABLATION_RESULTS.csv").open("w", newline="", encoding="utf-8") as f:
    w = csv.DictWriter(f, fieldnames=["stage", "variant", "metric", "value", "note"])
    w.writeheader(); w.writerows(arows)
print("wrote summary_for_docs.json, MODEL_COMPARISON.csv rows", len(rows), "ABLATION_RESULTS.csv rows", len(arows))
