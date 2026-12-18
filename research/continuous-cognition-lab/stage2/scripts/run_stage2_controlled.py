"""Stage-2 corrected controlled evaluation (audit spec A).

- Retrieval input: queries.jsonl only (id,text,work,cap_pos,now_ms,top_k)
- Answers: answers.jsonl (never passed to retrieval)
- Java: unmodified b88d60d NarrativeRecall via JVM harness on identical JSONL
"""
from __future__ import annotations

import argparse
import copy
import csv
import json
import math
import os
import subprocess
import sys
import time
from collections import defaultdict
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
STAGE2 = HERE.parents[0]
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parents[1] / "scripts"))
from stage2_memory import (  # noqa: E402
    Record, QueryInput, load_records_jsonl, OldB0, FilteredB0, JavaRecallStub, P1V2, M_v1,
    SQLiteStore, infer_intent,
)
from run_memory_eval import Embedder  # noqa: E402

DATA = STAGE2 / "data" / "controlled_v2"
RESULTS = STAGE2 / "results"
JAVA_CLASSES = STAGE2 / "java" / "classes"


def find_json_jar() -> str:
    root = Path(os.environ.get("USERPROFILE", str(Path.home()))) / ".gradle" / "caches" / "modules-2" / "files-2.1" / "org.json" / "json"
    jars = list(root.rglob("json-20240303.jar"))
    if not jars:
        raise FileNotFoundError("org.json jar not found")
    return str(jars[0])


def run_java(records_path: Path, queries_path: Path, out_path: Path, json_jar: str):
    cp = f"{JAVA_CLASSES}{os.pathsep}{json_jar}"
    cmd = ["java", "-Dfile.encoding=UTF-8", "-cp", cp, "dev.muse.plus.Stage2JavaRecallHarness",
           str(records_path), str(queries_path), str(out_path)]
    subprocess.run(cmd, check=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8")
    out = {}
    for line in out_path.read_text(encoding="utf-8").splitlines():
        if line.strip():
            d = json.loads(line)
            out[d["qid"]] = d["ids"]
    return out


def evidence_recall(ranked: list[str], correct: list[str], k: int = 10) -> float:
    if not correct:
        return 0.0
    top = ranked[:k]
    return sum(1 for c in correct if c in top) / len(correct)


def wrong_above(ranked: list[str], correct: list[str], wrong: list[str]) -> bool:
    first_correct = next((i for i, r in enumerate(ranked) if r in correct), -1)
    first_wrong = next((i for i, r in enumerate(ranked) if r in wrong), -1)
    return first_wrong >= 0 and (first_correct < 0 or first_wrong < first_correct)


def is_future(rec: Record, q: QueryInput) -> bool:
    if q.now_ms > 0 and rec.recorded_at > q.now_ms:
        return True
    if q.cap_pos >= 0 and rec.pos >= 0 and (not q.work or rec.work == q.work) and rec.pos > q.cap_pos:
        return True
    return False


def eval_rankings(system_name: str, system, records: dict[str, Record], queries: list[QueryInput],
                  answers: dict[str, dict], per_query_out: list[dict], traces: dict | None = None) -> dict:
    metrics = defaultdict(list)
    qtypes = defaultdict(list)
    order_variants = defaultdict(list)
    order_left = defaultdict(list)
    future_viol_queries = 0
    future_viol_items = 0
    answer_rows = []
    for q in queries:
        a = answers[q.id]
        ranked = system.rank(q, q.top_k)[:q.top_k]
        per_query_out.append({"system": system_name, "qid": q.id, "top10": ranked})
        correct = a.get("correct", [])
        wrong = a.get("wrong", [])
        hit_correct = any(r in correct for r in ranked)
        hit5 = any(r in correct for r in ranked[:5])
        top1 = bool(ranked and ranked[0] in correct)
        evrec = evidence_recall(ranked, correct, 10)
        all_ev = bool(correct) and all(c in ranked[:10] for c in correct)
        wrong_above_flag = int(wrong_above(ranked, correct, wrong))
        wrong_top10 = int(any(r in wrong for r in ranked[:10]))
        # future violation across ALL returned candidates (not only registered wrong)
        fv = [i for i, rid in enumerate(ranked) if rid in records and is_future(records[rid], q)]
        if fv:
            future_viol_queries += 1
            future_viol_items += len(fv)
        row = {"qid": q.id, "qtype": a["qtype"], "intent": a.get("intent", ""),
               "answerable": int(bool(correct)), "answered": int(bool(ranked)), "correct": int(hit_correct),
               "top1": int(top1), "hit5": int(hit5), "evidence_recall@10": evrec, "all_evidence@10": int(all_ev),
               "wrong_above": wrong_above_flag, "wrong_in_top10": wrong_top10,
               "future_violation": int(bool(fv)), "n_future_violation_items": len(fv),
               "wrong_empty": int(not wrong), "n_correct_ids": len(correct)}
        answer_rows.append(row)
        if a["qtype"] == "order":
            metrics["order_n"].append(1)
            metrics["order_top1"].append(int(top1))
            both10 = int(all(x in ranked[:10] for x in (correct + wrong)))
            metrics["order_both_in_top10"].append(both10)
            if both10:
                metrics["order_top1_given_both10"].append(int(top1))
            variant = a.get("meta", {}).get("variant", "?")
            order_variants[variant].append(row)
            early_left = a.get("meta", {}).get("early_left")
            if early_left is not None:
                # left/right of the correct answer in the question is not directly stored in input;
                # use variant metadata only for counterbalancing audit
                order_left[str(early_left)].append(row)
            if traces is not None:
                t = system.last_trace
                ident = int(bool(t.get("identified")))
                metrics["order_identified"].append(ident)
                if ident:
                    metrics["order_cond_correct"].append(int(top1))
            continue
        qtypes[a["qtype"]].append(row)
        if correct:
            metrics["n_answerable"].append(1)
            metrics["answered"].append(int(bool(ranked)))
            metrics["correct"].append(int(hit_correct))
            metrics["hit5"].append(int(hit5))
            metrics["top1"].append(int(top1))
            metrics["evidence_recall@10"].append(evrec)
            metrics["all_evidence@10"].append(int(all_ev))
            metrics["abstain"].append(int(not ranked))
            metrics["wrong_answer"].append(int(bool(ranked) and not hit_correct))
            if wrong:
                metrics["wrong_nonempty_n"].append(1)
                metrics["wrong_above_on_nonempty"].append(wrong_above_flag)
                metrics["wrong_top10_on_nonempty"].append(wrong_top10)
            if a["qtype"] in ("knowledge_update", "stale_location", "temporal"):
                metrics["state_n"].append(1)
                metrics["state_wrong_above"].append(wrong_above_flag)
            if a["qtype"] == "prediction_fact":
                metrics["pf_n"].append(1)
                metrics["pf_wrong_above"].append(wrong_above_flag)
                metrics["pf_wrong_top10"].append(wrong_top10)
            if a["qtype"] in ("same_name",):
                metrics["same_name_n"].append(1)
                metrics["same_name_wrong_above"].append(wrong_above_flag)
                metrics["same_name_wrong_top10"].append(wrong_top10)
        else:
            # unobserved / future_info / abstention probes (no correct answer)
            metrics["no_answer_n"].append(1)
            metrics["no_answer_nonempty"].append(int(bool(ranked)))
            metrics["no_answer_wrong_top10"].append(wrong_top10)
        if a["qtype"] in ("future_info", "revealed_fact"):
            metrics[f"{a['qtype']}_n"].append(1)
            metrics[f"{a['qtype']}_correct"].append(int(hit_correct))
            metrics[f"{a['qtype']}_wrong_top10"].append(wrong_top10)
        if a["qtype"] == "number_span":
            span = a.get("answer_span") or ""
            hit_span = any(span and span in records[r].text for r in ranked[:10]) if span else False
            metrics["number_span_n"].append(1)
            metrics["number_span_retained"].append(int(hit_span))

    def mean(key):
        vals = metrics.get(key, [])
        return float(np.mean(vals)) if vals else None

    answerable_count = len(metrics.get("n_answerable", []))
    correct_count = sum(metrics.get("correct", []))
    answered_count = sum(metrics.get("answered", []))
    summary = {
        "system": system_name,
        "n_queries": len(queries),
        "n_answerable": answerable_count,
        "n_order": len(metrics.get("order_n", [])),
        "n_no_answer": len(metrics.get("no_answer_n", [])),
        "correct": correct_count,
        "wrong_answer": sum(metrics.get("wrong_answer", [])),
        "abstain": sum(metrics.get("abstain", [])),
        "answer_rate_answerable": (answered_count / answerable_count) if answerable_count else None,
        "conditional_accuracy": (correct_count / answered_count) if answered_count else None,
        "all_query_accuracy": (correct_count / answerable_count) if answerable_count else None,
        "hit@5": mean("hit5"),
        "ndcg_proxy_top1": mean("top1"),
        "evidence_recall@10": mean("evidence_recall@10"),
        "all_evidence@10": mean("all_evidence@10"),
        "wrong_empty_query_n": sum(1 for r in answer_rows if r["wrong_empty"] and r["answerable"]),
        "wrong_nonempty_n": len(metrics.get("wrong_nonempty_n", [])),
        "stale_state_error_rate": (sum(metrics.get("state_wrong_above", [])) / len(metrics["state_n"])) if metrics.get("state_n") else None,
        "state_n": len(metrics.get("state_n", [])),
        "prediction_fact_confusion_rate": (sum(metrics.get("pf_wrong_above", [])) / len(metrics["pf_n"])) if metrics.get("pf_n") else None,
        "prediction_fact_wrong_top10_rate": (sum(metrics.get("pf_wrong_top10", [])) / len(metrics["pf_n"])) if metrics.get("pf_n") else None,
        "prediction_fact_n": len(metrics.get("pf_n", [])),
        "same_name_confusion_rate": (sum(metrics.get("same_name_wrong_above", [])) / len(metrics["same_name_n"])) if metrics.get("same_name_n") else None,
        "same_name_n": len(metrics.get("same_name_n", [])),
        "no_answer_nonempty_rate": (sum(metrics.get("no_answer_nonempty", [])) / len(metrics["no_answer_n"])) if metrics.get("no_answer_n") else None,
        "no_answer_wrong_top10_rate": (sum(metrics.get("no_answer_wrong_top10", [])) / len(metrics["no_answer_n"])) if metrics.get("no_answer_n") else None,
        "no_answer_n": len(metrics.get("no_answer_n", [])),
        "future_info_wrong_top10_rate": (sum(metrics.get("future_info_wrong_top10", [])) / len(metrics["future_info_n"])) if metrics.get("future_info_n") else None,
        "revealed_fact_recall_top10": (sum(metrics.get("revealed_fact_correct", [])) / len(metrics["revealed_fact_n"])) if metrics.get("revealed_fact_n") else None,
        "future_violation_queries": future_viol_queries,
        "future_violation_rate_queries": future_viol_queries / len(queries) if queries else None,
        "future_violation_items": future_viol_items,
        "number_span_retention@10": (sum(metrics.get("number_span_retained", [])) / len(metrics["number_span_n"])) if metrics.get("number_span_n") else None,
        "order_top1_accuracy": mean("order_top1"),
        "order_both_in_top10_rate": mean("order_both_in_top10"),
        "order_top1_given_both_in_top10": mean("order_top1_given_both10"),
        "order_identified_rate": mean("order_identified"),
        "order_conditional_accuracy": mean("order_cond_correct"),
        "order_variants": {},
        "per_qtype": {},
    }
    for v, rows in order_variants.items():
        summary["order_variants"][v] = {
            "n": len(rows), "top1": float(np.mean([r["top1"] for r in rows])),
            "both_in_top10": float(np.mean([r["hit5"] for r in rows])) if False else None,
        }
    for qt, rows in qtypes.items():
        summary["per_qtype"][qt] = {
            "n": len(rows),
            "all_query_accuracy": float(np.mean([r["correct"] for r in rows if r["answerable"]])) if any(r["answerable"] for r in rows) else None,
            "hit5": float(np.mean([r["hit5"] for r in rows if r["answerable"]])) if any(r["answerable"] for r in rows) else None,
            "wrong_above": float(np.mean([r["wrong_above"] for r in rows if r["answerable"] and not r["wrong_empty"]])) if any(r["answerable"] and not r["wrong_empty"] for r in rows) else None,
            "answered": float(np.mean([r["answered"] for r in rows if r["answerable"]])) if any(r["answerable"] for r in rows) else None,
        }
    return summary, answer_rows


def swap_future_records(records: list[Record], q: QueryInput) -> list[Record]:
    out = []
    for r in records:
        rc = copy.deepcopy(r)
        if is_future(r, q):
            rc.text = f"【未来改変】{r.id} 秘密の結末 {r.text[::-1]}"
            rc.importance = 100
            rc.emotion = 100
            rc.confidence = 100
            rc.approved = True
        out.append(rc)
    return out


def deletion_restart_test(records: list[Record], queries: list[QueryInput], answers: dict, seed: int) -> dict:
    db = STAGE2 / "results" / f"deletion_{seed}.sqlite"
    if db.exists():
        db.unlink()
    store = SQLiteStore(db)
    store.write_records(records)
    active = store.reload_records()
    sysm = P1V2(active)
    import random
    rng = random.Random(seed * 13 + 5)
    # choose 20 non-summary records
    candidates = [r for r in records if r.kind in ("episode", "fact") and not r.deleted]
    chosen = rng.sample(candidates, min(20, len(candidates)))
    # add derived digest rows that reference chosen records to test cascade
    chosen_ids = {c.id for c in chosen}
    derived_ids = []
    for r in records:
        if r.kind == "summary" and any(s in chosen_ids for s in r.summary_of):
            derived_ids.append(r.id)
    removed_all = set(chosen_ids)
    for c in chosen:
        removed_all.update(store.delete_cascade(c.id))
    store.close()
    # reopen: simulate process restart
    store2 = SQLiteStore(db)
    active2 = store2.reload_records()
    tombstones = [x[0] for x in store2.con.execute("SELECT id FROM tombstones").fetchall()]
    sysm2 = P1V2(active2)
    reemerged = 0
    reemerged_queries = 0
    for q in queries:
        ranked = sysm2.rank(q, 10)
        hits = [r for r in ranked if r in removed_all or r in tombstones]
        if hits:
            reemerged_queries += 1
            reemerged += len(hits)
    # direct deleted-text probes
    direct = 0
    for c in chosen:
        q = QueryInput(id=f"del_{c.id}", text=c.text, work=c.work, cap_pos=10**15, now_ms=max(r.recorded_at for r in records), top_k=10)
        direct += sum(1 for r in sysm2.rank(q, 10) if r in removed_all or r in tombstones)
    store2.close()
    return {"seed": seed, "n_deleted": len(chosen), "derived_rows_removed": len(removed_all) - len(chosen_ids),
            "tombstones": len(tombstones), "reemerged_in_eval_queries": reemerged,
            "reemerged_query_count": reemerged_queries, "reemerged_direct_probes": direct}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--seeds", default="42,101,202,303,404")
    ap.add_argument("--embed-model", default="")
    ap.add_argument("--output", default="stage2_controlled")
    args = ap.parse_args()
    RESULTS.mkdir(exist_ok=True)
    seeds = [int(x) for x in args.seeds.split(",")]
    json_jar = find_json_jar()
    embedder = Embedder(args.embed_model, device="cpu") if args.embed_model else None
    all_summaries = []
    per_seed_details = {}
    all_predictions = []
    for seed in seeds:
        sd = DATA / f"seed{seed}"
        records = load_records_jsonl(sd / "records.jsonl")
        recmap = {r.id: r for r in records}
        queries = []
        for line in (sd / "queries.jsonl").read_text(encoding="utf-8").splitlines():
            if line.strip():
                d = json.loads(line); queries.append(QueryInput(**d))
        answers = {}
        for line in (sd / "answers.jsonl").read_text(encoding="utf-8").splitlines():
            if line.strip():
                d = json.loads(line); answers[d["id"]] = d
        # Java harness on identical JSONL
        java_out = sd / "java_rankings.jsonl"
        java_rankings = run_java(sd / "records.jsonl", sd / "queries.jsonl", java_out, json_jar)
        systems = {
            "OldB0": OldB0(copy.deepcopy(records)),
            "Java_b88d60d_FULL": JavaRecallStub(copy.deepcopy(records), java_rankings),
            "B0_pos": FilteredB0(copy.deepcopy(records), use_pos=True, use_recorded=False),
            "B0_recorded": FilteredB0(copy.deepcopy(records), use_pos=False, use_recorded=True),
            "B0_pos_recorded": FilteredB0(copy.deepcopy(records), use_pos=True, use_recorded=True),
            "B0_work_pos_recorded": FilteredB0(copy.deepcopy(records), use_pos=True, use_recorded=True, use_work=True),
            "P1_v2_no_decay_lex": P1V2(copy.deepcopy(records)),
            "M_v1_lex": M_v1(copy.deepcopy(records)),
            "M_v1_no_type": M_v1(copy.deepcopy(records), use_type=False),
            "M_v1_no_time_diag": M_v1(copy.deepcopy(records), use_time=False),
            "M_v1_causal_1hop": M_v1(copy.deepcopy(records), causal_hops=1),
        }
        if embedder is not None:
            systems["P1_v2_no_decay_dense"] = P1V2(copy.deepcopy(records), embedder=embedder, use_dense=True)
            systems["M_v1_dense"] = M_v1(copy.deepcopy(records), embedder=embedder, use_dense=True)
        seed_summaries = []
        for name, system in systems.items():
            s, rows = eval_rankings(name, system, recmap, queries, answers, all_predictions,
                                    traces=True if isinstance(system, (P1V2, M_v1)) else None)
            s["seed"] = seed
            seed_summaries.append(s)
            all_summaries.append(s)
            print(f"[{seed}] {name:24s} all_acc={s['all_query_accuracy']:.3f} hit5={s['hit@5']:.3f} "
                  f"stale={s['stale_state_error_rate']} pf={s['prediction_fact_confusion_rate']} "
                  f"order={s['order_top1_accuracy']:.3f} fut_viol_q={s['future_violation_queries']} "
                  f"abst={s['abstain']}", flush=True)
        # order variant breakdown for both resolver systems
        for res_name in ["P1_v2_no_decay_lex", "M_v1_lex"]:
            sysm = systems[res_name]
            var = defaultdict(list)
            for q in queries:
                if answers[q.id]["qtype"] == "order":
                    top = sysm.rank(q, 10)
                    top1 = bool(top[:1] and top[:1][0] in answers[q.id]["correct"])
                    var[answers[q.id]["meta"]["variant"]].append((int(top1), int(bool(sysm.last_trace.get("identified")))))
            for s in seed_summaries:
                if s["system"] == res_name:
                    s["order_variant_detail"] = {k: {"n": len(v), "top1": float(np.mean([x[0] for x in v])),
                                                      "identified": float(np.mean([x[1] for x in v]))} for k, v in var.items()}
        # future-side swap sensitivity: representative future_info queries
        probe_qids = [q.id for q in queries if answers[q.id]["qtype"] == "future_info"][:3]
        sensitivity = {}
        for name, system in systems.items():
            if name == "Java_b88d60d_FULL":
                # run Java on swapped corpus for probe queries
                # build one swapped corpus using first probe query's now/cap? per-query future set differs;
                # swap criterion for future_info/temporal: make ALL records with recorded_at > min(now) or pos > min(cap) future-like.
                swapped_recs = []
                for r in records:
                    rc = copy.deepcopy(r)
                    if any(is_future(r, next(q for q in queries if q.id == qid)) for qid in probe_qids[:1]):
                        pass
                    swapped_recs.append(rc)
                # To be exact for each query, create per-query swapped Java run in a loop (small probe set)
                inv = 0; total = 0
                for qid in probe_qids:
                    q = next(x for x in queries if x.id == qid)
                    sw = swap_future_records(records, q)
                    swpath = sd / "records_swapped_tmp.jsonl"
                    swq = sd / "queries_tmp.jsonl"
                    swo = sd / "java_swapped_tmp.jsonl"
                    swpath.write_text("\n".join(json.dumps({k: getattr(r, k) for k in ["id","text","kind","work","episode","pos","recorded_at","valid_from","valid_to","status","holder","speaker","source","confidence","importance","emotion","approved","entities","modality","cause","outcome_of","summary_of","keyframe"]}, ensure_ascii=False) for r in sw) + "\n", encoding="utf-8")
                    swq.write_text(json.dumps({"id": q.id, "text": q.text, "work": q.work, "cap_pos": q.cap_pos, "now_ms": q.now_ms, "top_k": q.top_k}, ensure_ascii=False) + "\n", encoding="utf-8")
                    r2 = run_java(swpath, swq, swo, json_jar)
                    base_future = {r.id for r in records if is_future(r, q)}
                    base_past = [x for x in system.rank(q, 10) if x not in base_future]
                    sw_past = [x for x in r2.get(q.id, []) if x not in base_future]
                    inv += int(base_past == sw_past); total += 1
                sensitivity[name] = {"n": total, "past_ranking_invariant_rate": inv / total if total else None}
            else:
                # rebuild system on swapped corpus? cheaper: OldB0/Filtered/P1V2 support new records only at init.
                inv = 0; total = 0
                for qid in probe_qids[:8]:
                    q = next(x for x in queries if x.id == qid)
                    sw = swap_future_records(records, q)
                    if name in ("OldB0",):
                        sys2 = OldB0(sw)
                    elif name.startswith("B0_"):
                        sys2 = FilteredB0(sw, use_pos=("pos" in name), use_recorded=("recorded" in name), use_work=("work" in name))
                    elif name.startswith("P1_v2"):
                        sys2 = P1V2(sw, embedder=embedder if "dense" in name else None, use_dense=("dense" in name))
                    elif name.startswith("M_v1"):
                        sys2 = M_v1(sw, embedder=embedder if "dense" in name else None, use_dense=("dense" in name),
                                    use_type=("no_type" not in name), use_time=("no_time" not in name),
                                    causal_hops=(1 if "causal" in name else 0))
                    else:
                        continue
                    base_future = {r.id for r in records if is_future(r, q)}
                    base_past = [x for x in system.rank(q, 10) if x not in base_future]
                    sw_past = [x for x in sys2.rank(q, 10) if x not in base_future]
                    inv += int(base_past == sw_past); total += 1
                sensitivity[name] = {"n": total, "past_ranking_invariant_rate": inv / total if total else None}
        per_seed_details[str(seed)] = {"systems": seed_summaries, "future_sensitivity": sensitivity}
        print(f"[{seed}] future sensitivity: {json.dumps(sensitivity, ensure_ascii=False)}", flush=True)
        # deletion persistence test on seed (first seed only to save time, plus all seeds direct)
        if seed == seeds[0]:
            per_seed_details[str(seed)]["deletion_restart"] = deletion_restart_test(records, queries, answers, seed)
            print("[del]", per_seed_details[str(seed)]["deletion_restart"], flush=True)

    # aggregate across seeds per system
    names = sorted({s["system"] for s in all_summaries})
    keys = ["all_query_accuracy", "conditional_accuracy", "answer_rate_answerable", "hit@5", "evidence_recall@10",
            "all_evidence@10", "stale_state_error_rate", "prediction_fact_confusion_rate",
            "prediction_fact_wrong_top10_rate", "same_name_confusion_rate", "no_answer_nonempty_rate",
            "future_info_wrong_top10_rate", "future_violation_rate_queries", "number_span_retention@10",
            "order_top1_accuracy", "order_both_in_top10_rate", "order_top1_given_both_in_top10",
            "order_identified_rate", "order_conditional_accuracy"]
    # keep both key spellings for downstream readers
    for s in all_summaries:
        if "future_info_wrong_top10_rate" in s:
            s["future_information_wrong_top10_rate"] = s["future_info_wrong_top10_rate"]
    agg = []
    for name in names:
        rows = [s for s in all_summaries if s["system"] == name]
        r = {"system": name, "seeds": len(rows)}
        for k in keys:
            vals = [s[k] for s in rows if s.get(k) is not None]
            if vals:
                r[k + "_mean"] = float(np.mean(vals))
                r[k + "_std"] = float(np.std(vals, ddof=1)) if len(vals) > 1 else 0.0
        r["order_variant_detail"] = rows[0].get("order_variant_detail") if rows else None
        agg.append(r)
    out = {"config": vars(args), "aggregate": agg, "per_seed": per_seed_details, "per_seed_summaries": all_summaries}
    (RESULTS / f"{args.output}.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    (RESULTS / f"{args.output}_predictions.jsonl").write_text("\n".join(json.dumps(x, ensure_ascii=False) for x in all_predictions) + "\n", encoding="utf-8")
    # CSV aggregate
    flat = ["system", "seeds", "all_query_accuracy_mean", "conditional_accuracy_mean", "answer_rate_answerable_mean",
            "hit@5_mean", "evidence_recall@10_mean", "all_evidence@10_mean", "stale_state_error_rate_mean",
            "prediction_fact_confusion_rate_mean", "same_name_confusion_rate_mean", "no_answer_nonempty_rate_mean",
            "future_info_wrong_top10_rate_mean", "future_violation_rate_queries_mean", "number_span_retention@10_mean",
            "order_top1_accuracy_mean", "order_identified_rate_mean", "order_conditional_accuracy_mean"]
    with (RESULTS / f"{args.output}.csv").open("w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=flat, extrasaction="ignore")
        w.writeheader(); w.writerows(agg)
    if embedder is not None:
        print(f"embedder texts={embedder.encode_texts} sec={embedder.encode_seconds:.1f}")
    print("wrote", RESULTS / f"{args.output}.json")


if __name__ == "__main__":
    main()
