"""Stage-3 Phase 0: reproduce/audit Stage-2 assets before any GPU work."""
from __future__ import annotations
import copy, hashlib, json, os, platform, subprocess, sys
from collections import Counter
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]          # .../stage3
COG = HERE.parents[1]             # .../continuous-cognition-lab
STAGE2 = COG / "stage2"
sys.path.insert(0, str(STAGE2 / "scripts"))
sys.path.insert(0, str(STAGE2 / "scripts"))
from stage2_memory import QueryInput, M_v1, load_records_jsonl  # noqa: E402

OUT = STAGE3 / "results"; OUT.mkdir(exist_ok=True, parents=True)


def sha(p):
    return hashlib.sha256(Path(p).read_bytes()).hexdigest()


def main():
    res = {"phase": 0, "python": sys.version.split()[0], "platform": platform.platform()}
    # Stage-2 asset presence / hashes
    s2_required = ["stage2_controlled.json", "stage2_independent.json", "stage2_memory_retention.json",
                   "stage2_autonomy_agg.json", "teacher_eval.json", "stage2_distill_eval.json",
                   "distilled_stage2_speak_gate_linear_weights.json"]
    res["stage2_assets"] = {f: {"exists": (STAGE2 / "results" / f).exists(),
                                "sha256": sha(STAGE2 / "results" / f) if (STAGE2 / "results" / f).exists() else None}
                            for f in s2_required}
    # Check labels & data assets and overlap train pool vs independent_v2
    def rows(p):
        return [json.loads(l) for l in Path(p).read_text(encoding="utf-8").splitlines() if l.strip()]
    ind_recs = rows(STAGE2 / "data" / "independent_v2" / "records.jsonl")
    ind_q = rows(STAGE2 / "data" / "independent_v2" / "queries.jsonl")
    ind_ans = rows(STAGE2 / "data" / "independent_v2" / "answers.jsonl")
    pool = rows(STAGE2 / "data" / "distill_train_pool.jsonl")
    lab1 = rows(STAGE2 / "gpu" / "outputs" / "teacher_labels.jsonl")
    lab2 = rows(STAGE2 / "gpu" / "outputs" / "distill_labels.jsonl")
    ind_texts = {r["text"] for r in ind_recs}
    pool_texts = {r["text"] for r in pool}
    res["datasets"] = {
        "independent_records": len(ind_recs), "independent_queries": len(ind_q), "independent_answers": len(ind_ans),
        "independent_answerable": sum(1 for a in ind_ans if a.get("correct")),
        "independent_reject": sum(1 for a in ind_ans if not a.get("correct")),
        "independent_questions_type_counts": dict(Counter(a["qtype"] for a in ind_ans)),
        "distill_pool": len(pool), "teacher_labels_stage1": len(lab1), "teacher_labels_stage2": len(lab2),
        "train_pool_text_overlap_with_independent": len(ind_texts & pool_texts),
        "stage2_manifest_exists": (STAGE2 / "DATASET_MANIFEST.json").exists(),
        "stage2_freeze_amendment": (STAGE2 / "results" / "FREEZE_AMENDMENT.json").exists(),
    }
    # Reproduce M_v1_lex on Stage-2 independent suite and compare to stored predictions
    recs = load_records_jsonl(STAGE2 / "data" / "independent_v2" / "records.jsonl")
    qs = [QueryInput(**q) for q in ind_q]
    ans = {a["id"]: a for a in ind_ans}
    sysm = M_v1(copy.deepcopy(recs))
    stored = {}
    pred_path = STAGE2 / "results" / "stage2_independent_predictions.jsonl"
    if pred_path.exists():
        for l in pred_path.read_text(encoding="utf-8").splitlines():
            if l.strip():
                d = json.loads(l)
                if d["system"] == "M_v1_lex":
                    stored[d["qid"]] = d
    same = 0; compared = 0; success = 0; answerable = 0
    for q in qs:
        top = sysm.rank(q, 10)
        compared += 1
        if q.id in stored and stored[q.id].get("top10") == top:
            same += 1
        a = ans[q.id]
        if not a.get("correct"):
            continue
        # budget emulation enough for single evidence queries; use stored budget if available
        if q.id in stored and "budget_ids" in stored[q.id]:
            ids = stored[q.id]["budget_ids"]
            success += int(stored[q.id].get("success", 0)); answerable += 1
        else:
            answerable += 1
    rmap = {r.id: r for r in recs}
    rec_success = 0; rec_answerable = 0
    for q in qs:
        a = ans[q.id]
        if not a.get("correct"):
            continue
        rec_answerable += 1
        top = sysm.rank(q, 10)
        # budget 6 ids / 2400 bytes (same as stage2 strict)
        budget_ids, used = [], 0
        for rid in top:
            if len(budget_ids) >= 6:
                break
            b = len(rmap[rid].text.encode("utf-8"))
            if used + b <= 2400:
                budget_ids.append(rid); used += b
        if a["qtype"] == "order":
            ok = bool(top and top[0] in a["correct"])
        else:
            ok = all(c in budget_ids for c in a["correct"]) and not any(w in budget_ids for w in a.get("wrong", []))
        rec_success += int(ok)
    res["reproduction"] = {
        "m_v1_lex_matches_stored_top10": f"{same}/{compared}",
        "m_v1_lex_recomputed_all_query_success": round(rec_success / max(1, rec_answerable), 4),
        "stage2_saved_all_query_success": json.loads((STAGE2 / "results" / "stage2_independent.json").read_text(encoding="utf-8"))["systems"]["M_v1_lex"]["micro_all_query_success"],
        "note": "Deterministic pure-Python M_v1_lex rerun on the frozen independent suite; no embeddings needed. Data paths resolved inside Stage-3 worktree.",
    }
    # Asset availability notes
    res["unavailable_assets"] = {
        "15000_item_dataset": "not present in repository (Stage-1 and Stage-2 searched; only 1,911 frozen manifest in perception-lab and stage2/3 sets)",
        "drive_weights": "not accessible from this environment; no external Drive mount verified",
        "sealed_stage3_test": "not accessed by design; only public handoff/interface read",
    }
    res["stage3_interface"] = {
        "handoff_present": (STAGE3 / "astra_handoff" / "STAGE3_RESEARCH_HANDOFF.md").exists(),
        "interface_present": (STAGE3 / "astra_handoff" / "interface.py").exists(),
        "protocol": "JSONL stdin/stdout; one independent query per line; events filtered by available_ms<=now_ms and media_ms<=cap_ms; answer short string; ids<=6; abstain=(null,[])",
    }
    (OUT / "phase0_reproduction.json").write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(res, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
