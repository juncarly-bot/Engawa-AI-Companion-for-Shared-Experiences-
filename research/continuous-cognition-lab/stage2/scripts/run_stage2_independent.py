"""Stage-2 independent suite evaluation (CPU): J vs B vs M, modality ablation,
strict evidence-budget scoring (max 6 ids, UTF-8 <= 2400 bytes), per-work/per-genre."""
from __future__ import annotations

import argparse
import copy
import csv
import json
import os
import subprocess
import sys
from collections import defaultdict
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
STAGE2 = HERE.parents[0]
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parents[1] / "scripts"))
from stage2_memory import (  # noqa: E402
    Record, QueryInput, load_records_jsonl, OldB0, FilteredB0, JavaRecallStub, M_v1, P1V2,
)
from run_stage2_controlled import run_java, find_json_jar  # noqa: E402
from run_memory_eval import Embedder  # noqa: E402

DATA = STAGE2 / "data" / "independent_v2"
RESULTS = STAGE2 / "results"


def dump_records(path: Path, records: list[Record]):
    path.write_text("\n".join(json.dumps(r.to_public(), ensure_ascii=False) for r in records) + "\n", encoding="utf-8")


def budget(ids: list[str], recmap: dict[str, Record], max_ids: int = 6, max_bytes: int = 2400) -> list[str]:
    out, used = [], 0
    for rid in ids:
        if len(out) >= max_ids:
            break
        b = len(recmap[rid].text.encode("utf-8")) if rid in recmap else 0
        if used + b > max_bytes:
            continue
        out.append(rid); used += b
    return out


def strict_hit(a: dict, ids: list[str]) -> int:
    correct, wrong = a.get("correct", []), a.get("wrong", [])
    if correct:
        return int(all(c in ids for c in correct) and not any(w in ids for w in wrong))
    return int(not ids)


def eval_suite(name: str, system, records: list[Record], queries: list[QueryInput], answers: dict,
               per_query_rows: list[dict] | None = None) -> dict:
    recmap = {r.id: r for r in records}
    by_work = defaultdict(list)
    by_qt = defaultdict(list)
    order_variants = defaultdict(list)
    for q in queries:
        a = answers[q.id]
        raw = system.rank(q, 10)
        top6 = budget(raw, recmap)
        top5 = budget(raw[:5], recmap)
        correct = a.get("correct", []); wrong = a.get("wrong", [])
        if a["qtype"] == "order":
            # For order questions the counterpart event is named in the question, not forbidden evidence;
            # success is whether the requested (earlier/later) event is ranked first.
            ok = int(bool(raw and raw[0] in correct))
            top5_ok = int(bool(raw and raw[0] in correct))
            wrong_in = 0
        else:
            ok = strict_hit(a, top6)
            top5_ok = strict_hit(a, top5)
            wrong_in = int(any(w in top6 for w in wrong))
        answered = int(bool(top6))
        answerable = int(bool(a.get("correct")))
        row = {"system": name, "qid": q.id, "work": recmap[q.id.split("/")[0] + "/" + a["correct"][0].split("/")[1]] .work if False else "", "qtype": a["qtype"],
               "answerable": answerable, "answered": answered, "success_budget": ok, "success_top5": top5_ok,
               "wrong_in_budget": wrong_in, "n_returned": len(top6), "raw_n": len(raw)}
        # work from qid prefix map
        row["work"] = q.work
        by_work[q.work].append(row); by_qt[a["qtype"]].append(row)
        if a["qtype"] == "order":
            order_variants[a.get("meta", {}).get("variant", "?")].append(row)
        if per_query_rows is not None:
            per_query_rows.append({"system": name, "qid": q.id, "top10": raw, "budget_ids": top6, "success": ok})

    def agg(rows, answerable_only=True):
        rr = [r for r in rows if (r["answerable"] if answerable_only else not r["answerable"])]
        if not rr:
            return {"n": 0}
        ans = [r for r in rr if r["answerable"]]
        answered = sum(r["answered"] for r in ans)
        corr = sum(r["success_budget"] for r in ans)
        return {"n": len(rr), "answered_rate": answered / len(ans) if ans else None,
                "conditional_success": corr / answered if answered else None,
                "all_query_success": corr / len(ans) if ans else None,
                "success_top5": float(np.mean([r["success_top5"] for r in ans])) if ans else None,
                "abstain_on_answerable": (len(ans) - answered) / len(ans) if ans else None,
                "wrong_in_budget_rate": float(np.mean([r["wrong_in_budget"] for r in rr]))}

    all_answerable = [r for rows in by_work.values() for r in rows if r["answerable"]]
    work_means = {w: agg(rows)["all_query_success"] for w, rows in by_work.items() if any(r["answerable"] for r in rows)}
    qt_means = {qt: agg(rows) for qt, rows in by_qt.items()}
    variants = {v: {"n": len(rows), "success": float(np.mean([r["success_budget"] for r in rows]))} for v, rows in order_variants.items()}
    # conditional order identification detail for M_v1 handled separately
    summary = {"system": name, "n_queries": len(queries),
               "n_answerable": sum(1 for q in queries if answers[q.id].get("correct")),
               "n_reject": sum(1 for q in queries if not answers[q.id].get("correct")),
               "work_equal_success": float(np.mean(list(work_means.values()))) if work_means else None,
               "micro_all_query_success": sum(r["success_budget"] for r in all_answerable) / max(1, len(all_answerable)),
               "micro_answered_rate": sum(r["answered"] for r in all_answerable) / max(1, len(all_answerable)),
               "micro_conditional_success": (sum(r["success_budget"] for r in all_answerable) /
                                             max(1, sum(r["answered"] for r in all_answerable))),
               "by_work": work_means, "by_qtype": qt_means, "order_variants": variants}
    return summary


MODALITY_VIEWS = {
    "text_only": lambda r: r.modality == "text" or r.kind in ("fact", "prediction", "opinion"),
    "text_visual": lambda r: (r.modality in ("text", "visual")) or r.kind in ("fact", "prediction", "opinion"),
    "text_audio": lambda r: (r.modality in ("text", "audio")) or r.kind in ("fact", "prediction", "opinion"),
    "all_oracle": lambda r: True,
}


def run_view(view_name: str, records, queries, answers, works_filter=None, qtype_filter=None):
    fn = MODALITY_VIEWS[view_name]
    recs = [copy.deepcopy(r) for r in records if fn(r)]
    # work filter for per-view/per-work later if needed
    qs = [q for q in queries if (works_filter is None or q.work in works_filter)
          and (qtype_filter is None or answers[q.id]["qtype"] in qtype_filter)]
    return recs, qs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--embed-model", default="")
    ap.add_argument("--output", default="stage2_independent")
    args = ap.parse_args()
    RESULTS.mkdir(exist_ok=True)
    records = load_records_jsonl(DATA / "records.jsonl")
    queries = [QueryInput(**json.loads(l)) for l in (DATA / "queries.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    answers = {json.loads(l)["id"]: json.loads(l) for l in (DATA / "answers.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()}
    json_jar = find_json_jar()
    embedder = Embedder(args.embed_model, device="cpu") if args.embed_model else None
    out = {"suite": "independent_v2_exploratory", "note": "6 authored/composed works, 272 questions; not the 64-work/32-sealed target of RESEARCH_STAGE2_SPEC v1.0",
           "systems": {}, "modality_ablation": {}, "predictions": []}
    views_dir = DATA / "views"; views_dir.mkdir(exist_ok=True)
    # Main systems on full oracle observations
    recpath = views_dir / "all_records.jsonl"; qpath = views_dir / "queries.jsonl"
    dump_records(recpath, records)
    qpath.write_text((DATA / "queries.jsonl").read_text(encoding="utf-8"), encoding="utf-8")
    java_out = views_dir / "java_all.jsonl"
    java_rank = run_java(recpath, qpath, java_out, json_jar)
    systems = {
        "OldB0": OldB0(copy.deepcopy(records)),
        "Java_b88d60d_FULL": JavaRecallStub(copy.deepcopy(records), java_rank),
        "B0_work_pos_recorded": FilteredB0(copy.deepcopy(records), use_pos=True, use_recorded=True, use_work=True),
        "M_v1_lex": M_v1(copy.deepcopy(records)),
        "M_v1_no_type": M_v1(copy.deepcopy(records), use_type=False),
        "M_v1_causal_1hop": M_v1(copy.deepcopy(records), causal_hops=1),
    }
    if embedder is not None:
        systems["M_v1_dense"] = M_v1(copy.deepcopy(records), embedder=embedder, use_dense=True)
    for name, sysm in systems.items():
        s = eval_suite(name, sysm, records, queries, answers, out["predictions"])
        out["systems"][name] = s
        print(f"{name:22s} work_eq={s['work_equal_success']:.3f} all={s['micro_all_query_success']:.3f} "
              f"ans={s['micro_answered_rate']:.3f} cond={s['micro_conditional_success']:.3f}", flush=True)
    # modality ablation for M_v1 (and Java on text_only for separation reference)
    for view in MODALITY_VIEWS:
        recs, qs = run_view(view, records, queries, answers)
        # all systems in modality comparison must receive the same subset of records and same queries
        s = eval_suite("M_v1_lex", M_v1(copy.deepcopy(recs)), recs, qs, answers, None)
        out["modality_ablation"][view] = s
        # subset metrics for AV-only questions
        avqs = [q for q in qs if answers[q.id]["qtype"] in ("av_visual", "av_audio")]
        s_av = eval_suite("M_v1_lex", M_v1(copy.deepcopy(recs)), recs, avqs, answers, None)
        out["modality_ablation"][view]["av_only"] = {
            "n": len(avqs), "work_equal_success": s_av["work_equal_success"],
            "micro_all_query_success": s_av["micro_all_query_success"],
            "by_qtype": {k: v for k, v in s_av["by_qtype"].items()},
        }
        print(f"[modality {view:11s}] work_eq={s['work_equal_success']:.3f} all={s['micro_all_query_success']:.3f} "
              f"av_only={s_av['micro_all_query_success']:.3f}", flush=True)
    # Java on text_only for fair modality reference (J is fixed; same observations)
    recs_t, qs_t = run_view("text_only", records, queries, answers)
    tp = views_dir / "text_records.jsonl"; tq = views_dir / "text_queries.jsonl"; dump_records(tp, recs_t)
    tq.write_text("\n".join(json.dumps({"id": q.id, "text": q.text, "work": q.work, "cap_pos": q.cap_pos, "now_ms": q.now_ms, "top_k": 10}, ensure_ascii=False) for q in qs_t) + "\n", encoding="utf-8")
    jr_t = run_java(tp, tq, views_dir / "java_text.jsonl", json_jar)
    sj = eval_suite("Java_b88d60d_FULL", JavaRecallStub(copy.deepcopy(recs_t), jr_t), recs_t, qs_t, answers, None)
    out["modality_ablation"]["text_only"]["java_reference"] = {
        "work_equal_success": sj["work_equal_success"], "micro_all_query_success": sj["micro_all_query_success"]}
    # strict order trace for M_v1 on full
    m = M_v1(copy.deepcopy(records))
    ord_rows = []
    for q in queries:
        a = answers[q.id]
        if a["qtype"] != "order":
            continue
        top = m.rank(q, 10)
        ident = bool(m.last_trace.get("identified"))
        ord_rows.append((a["meta"]["variant"], int(bool(top and top[0] in a["correct"])), int(ident)))
    out["m_v1_order_trace"] = {}
    for v in sorted({r[0] for r in ord_rows}):
        rr = [r for r in ord_rows if r[0] == v]
        out["m_v1_order_trace"][v] = {"n": len(rr), "success": float(np.mean([r[1] for r in rr])),
                                      "identified": float(np.mean([r[2] for r in rr]))}
    (RESULTS / f"{args.output}.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    (RESULTS / f"{args.output}_predictions.jsonl").write_text("\n".join(json.dumps(x, ensure_ascii=False) for x in out["predictions"]) + "\n", encoding="utf-8")
    # CSV per-work for primary systems
    rows = []
    for name in ["OldB0", "Java_b88d60d_FULL", "B0_work_pos_recorded", "M_v1_lex"]:
        if name not in out["systems"]: continue
        for w, v in out["systems"][name]["by_work"].items():
            rows.append({"system": name, "work": w, "work_equal_success": v})
    with (RESULTS / f"{args.output}_by_work.csv").open("w", newline="", encoding="utf-8-sig") as f:
        wr = csv.DictWriter(f, fieldnames=["system", "work", "work_equal_success"]); wr.writeheader(); wr.writerows(rows)
    if embedder is not None:
        print(f"embedder texts={embedder.encode_texts} sec={embedder.encode_seconds:.1f}")


if __name__ == "__main__":
    main()
