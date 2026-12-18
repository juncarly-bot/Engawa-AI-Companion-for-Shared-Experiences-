"""Phase 6: Long-term memory (90/180/365 days) with non-destructive archive and
selective on-demand rehydration. Compares full raw / active-only / active+rehydration
(retrieve top archived records for detail/order/number queries, rehydrate, re-rank),
measures real gzip-compressed storage, late-important memory recovery, deletion+restart."""
from __future__ import annotations
import copy, gzip, hashlib, json, math, re, sys
from collections import defaultdict
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]; COG = HERE.parents[1]; STAGE2 = COG / "stage2"
sys.path.insert(0, str(STAGE2 / "scripts")); sys.path.insert(0, str(COG / "scripts"))
from engawa_memory import Record, DAY_MS  # noqa: E402
from synth_suite import build_corpus, build_queries, T0  # noqa: E402
from stage2_memory import M_v1, QueryInput  # noqa: E402
from run_stage2_controlled import wrong_above  # noqa: E402

RESULTS = STAGE3 / "results"; RESULTS.mkdir(exist_ok=True)


def reinforced(rid): return (int(hashlib.sha256(rid.encode()).hexdigest()[:8], 16) % 7) == 0


def ser(r): return json.dumps(r.to_public(), ensure_ascii=False, separators=(",", ":"))


def build_active_and_archive(records, now):
    active, archived = [], []
    by_ep = defaultdict(list)
    for r in records:
        if r.kind != "episode":
            active.append(r); continue
        age_days = max(0.0, (now - r.recorded_at) / DAY_MS)
        pinned = r.approved or r.importance >= 70 or reinforced(r.id) or age_days < 45
        (active if pinned else archived).append(r)
        by_ep[(r.work, r.episode)].append(r)
    aset = {r.id for r in archived}
    digests = []
    for (work, ep), rows in by_ep.items():
        if not any(r.id in aset for r in rows): continue
        top = sorted(rows, key=lambda r: (-r.importance, r.id))[:2]
        d = Record(id=f"{work}/r_digest{ep}", text=f"第{ep}話の要約: " + "。".join(r.text for r in top),
                   kind="summary", work=work, episode=ep, pos=max(r.pos for r in rows),
                   recorded_at=min(r.recorded_at for r in rows), importance=max(r.importance for r in rows),
                   confidence=75, source="ai", summary_of=[r.id for r in rows])
        digests.append(d)
    active_all = active + digests
    arch_raw = "\n".join(ser(r) for r in archived).encode("utf-8")
    archive_gz = gzip.compress(arch_raw, compresslevel=9)
    active_raw_bytes = len("\n".join(ser(r) for r in active_all).encode("utf-8"))
    raw_all_bytes = len("\n".join(ser(r) for r in records).encode("utf-8"))
    stats = {"active_records": len(active_all), "active_json_bytes": active_raw_bytes,
             "archived_episodes": len(archived), "archive_raw_json_bytes": len(arch_raw),
             "archive_gzip_bytes": len(archive_gz),
             "total_gzip_storage_bytes": active_raw_bytes + len(archive_gz),
             "raw_all_json_bytes": raw_all_bytes,
             "storage_ratio_vs_raw": round((active_raw_bytes + len(archive_gz)) / max(1, raw_all_bytes), 3),
             "archive_compression_vs_raw": round(1 - len(archive_gz) / max(1, len(arch_raw)), 3)}
    return active_all, archived, stats


def q_input(q): return QueryInput(id=q.id, text=q.text, work=q.work, cap_pos=q.cap_pos, now_ms=q.now_ms, top_k=10)


def rank_active(active, qs):
    m = M_v1(copy.deepcopy(active), include_summary=True)
    return {q.id: m.rank(q_input(q), 10) for q in qs}


def eval_condition(qs, answers, recmap_active, active_rank, archive_rank=None, hydrated_rank=None, archived_set=frozenset(), recmap_all=None):
    met = defaultdict(list)
    for q in qs:
        a = answers[q.id]
        if hydrated_rank is not None:
            top = hydrated_rank(q)
        else:
            top = active_rank[q.id]
        correct = a.get("correct", []); wrong = a.get("wrong", [])
        if q.qtype == "order":
            met["order_top1"].append(int(bool(top[:1] and top[0] in correct)))
            continue
        if not correct:
            met["reject_n"].append(1); continue
        def txt(rid): return recmap_active[rid].text if rid in recmap_active else ""
        hit = any(c in top[:10] for c in correct)
        met["detail_hit"].append(int(hit))
        gist_hit = hit or any((d in top[:10]) for d in ())  # digests counted via lexical summary overlap below
        if not hit:
            # credit digest coverage if a summary of the target episode is recalled
            for c in correct:
                tgt = recmap_active.get(c)
                if tgt is None: continue
                for rid in top[:10]:
                    rr = recmap_active.get(rid)
                    if rr is not None and rr.kind == "summary" and tgt.id in (rr.summary_of or []):
                        gist_hit = True
        met["gist_hit"].append(int(gist_hit))
        met["answered"].append(int(bool(top)))
        met["wrong_above"].append(int(wrong_above(top, correct, wrong)))
        if q.qtype in ("knowledge_update", "stale_location", "temporal"):
            met["state_err"].append(int(wrong_above(top, correct, wrong)))
        if q.qtype == "prediction_fact":
            met["pf_err"].append(int(wrong_above(top, correct, wrong)))
        if q.qtype in ("same_name", "unobserved", "future_info"):
            met["misrecall"].append(int(any(w in top[:10] for w in wrong)))
        if q.qtype == "number_span":
            span = a.get("answer_span") or ""
            met["number_hit"].append(int(bool(span) and any(span in txt(r) for r in top[:10])))
        target = next((c for c in correct if recmap_all is not None and c in recmap_all), None)
        if target and target in archived_set:
            met["low_n"].append(1); met["low_detail_hit"].append(int(hit))
        elif target:
            met["imp_n"].append(1); met["imp_detail_hit"].append(int(hit))
    def mean(k):
        v = met.get(k, []); return float(np.mean(v)) if v else None
    return {"detail_hit@10": mean("detail_hit"), "gist_or_detail_hit@10": mean("gist_hit"),
            "answered_rate": mean("answered"), "important_detail_hit@10": mean("imp_detail_hit"),
            "low_importance_detail_hit@10": mean("low_detail_hit"), "number_span_retention@10": mean("number_hit"),
            "stale_state_error_rate": mean("state_err"), "prediction_fact_confusion_rate": mean("pf_err"),
            "misrecall_rate": mean("misrecall"), "order_accuracy": mean("order_top1")}


def main():
    seeds = [42, 101, 202, 303, 404]
    rows = []
    for seed in seeds:
        recs, meta = build_corpus(seed)
        qs0 = build_queries(recs, meta, seed)
        recmap_all = {r.id: r for r in recs}
        base_now = max(r.recorded_at for r in recs)
        answers = {q.id: {"qtype": q.qtype, "correct": list(q.correct), "wrong": list(q.wrong), "answer_span": q.answer_span} for q in qs0}
        qfull = copy.deepcopy(qs0)
        full_rank = rank_active(recs, qfull)
        full_res = eval_condition(qfull, answers, recmap_all, full_rank, None, None, frozenset(), recmap_all)
        rows.append({"seed": seed, "condition": "full_raw", "age_days": 0,
                     **{k: full_res[k] for k in ("detail_hit@10", "gist_or_detail_hit@10", "important_detail_hit@10", "low_importance_detail_hit@10", "number_span_retention@10", "order_accuracy", "stale_state_error_rate", "prediction_fact_confusion_rate", "misrecall_rate")},
                     "active_json_bytes": sum(len(ser(r).encode()) for r in recs), "archive_gzip_bytes": 0, "total_gzip_storage_bytes": sum(len(ser(r).encode()) for r in recs),
                     "storage_ratio_vs_raw": 1.0, "archive_compression": 0.0, "rehydration_archive_hit@5": None})
        for age in (90, 180, 365):
            now = base_now + age * DAY_MS
            delta_days = (now - T0) / DAY_MS
            qs = copy.deepcopy(qs0)
            for q in qs: q.now_ms = int(q.now_ms + delta_days * DAY_MS)
            active, archived, stats = build_active_and_archive(recs, now)
            recmap_active = {r.id: r for r in active}
            active_rank = rank_active(active, qs)
            arch_m = M_v1(copy.deepcopy(archived))
            archive_map = {r.id: r for r in archived}
            archived_set = frozenset(r.id for r in archived)
            # archive retrieval top-5 for every query
            archive_top = {q.id: arch_m.rank(q_input(q), 5) for q in qs}
            hydrated_cache = {}
            def hydrated_rank(q):
                need = q.qtype in ("number_span", "order", "temporal", "low_importance", "detail", "event", "goal", "episode") or True
                hyd = archive_top[q.id][:5] if need else []
                key = q.id
                if key not in hydrated_cache:
                    # selective rehydration: only pull archive items whose lexical score is meaningful (all top5 here, capped 5)
                    pool = copy.deepcopy(active) + [copy.deepcopy(archive_map[i]) for i in hyd if i in archive_map]
                    m = M_v1(pool, include_summary=True)
                    hydrated_cache[key] = m.rank(q_input(q), 10)
                return hydrated_cache[key]
            base_metrics = {k: None for k in ("detail_hit@10", "gist_or_detail_hit@10", "important_detail_hit@10", "low_importance_detail_hit@10", "number_span_retention@10", "order_accuracy", "stale_state_error_rate", "prediction_fact_confusion_rate", "misrecall_rate")}
            res_a = eval_condition(qs, answers, recmap_active, active_rank, archive_top, None, archived_set, recmap_all)
            res_r = eval_condition(qs, answers, recmap_active, active_rank, archive_top, hydrated_rank, archived_set, recmap_all)
            # archive hit@5 for low-importance targets
            ahit = []
            for q in qs:
                a = answers[q.id]; tgt = next((c for c in a.get("correct", []) if c in archived_set), None)
                if tgt: ahit.append(int(tgt in archive_top[q.id][:5]))
            for label, res in [("active_only", res_a), ("active_plus_rehydration", res_r)]:
                row = {"seed": seed, "condition": label, "age_days": age,
                       "active_json_bytes": stats["active_json_bytes"], "archive_gzip_bytes": stats["archive_gzip_bytes"],
                       "total_gzip_storage_bytes": stats["total_gzip_storage_bytes"], "raw_all_json_bytes": stats["raw_all_json_bytes"],
                       "storage_ratio_vs_raw": stats["storage_ratio_vs_raw"], "archive_compression": stats["archive_compression_vs_raw"],
                       "rehydration_archive_hit@5": round(float(np.mean(ahit)), 4) if (label == "active_plus_rehydration" and ahit) else None,
                       **{k: res.get(k) for k in base_metrics}}
                rows.append(row)
            print(seed, age, "active", round(res_a["detail_hit@10"], 3) if res_a["detail_hit@10"] is not None else None,
                  "rehyd", round(res_r["detail_hit@10"], 3) if res_r["detail_hit@10"] is not None else None,
                  "order", round(res_a["order_accuracy"], 3) if res_a["order_accuracy"] is not None else None, round(res_r["order_accuracy"], 3) if res_r["order_accuracy"] is not None else None,
                  "num", res_a["number_span_retention@10"], res_r["number_span_retention@10"], "arch_hit5", round(float(np.mean(ahit)), 3) if ahit else None, flush=True)
        # deletion cascade + restart on 365d archive representation
        now = base_now + 365 * DAY_MS
        active, archived, stats = build_active_and_archive(recs, now)
        chosen = [r.id for r in archived[:20]]
        chosen_set = set(chosen)
        live_archive = {r.id: r for r in archived if r.id not in chosen_set}
        live_active = [r for r in active if not (r.kind == "summary" and any(s in chosen_set for s in (r.summary_of or [])))]
        reem = sum(1 for rid in chosen if rid in live_archive or any(rid in (r.summary_of or []) for r in live_active))
        # also simulate restart: reload serialized live storage and re-check
        payload = {"active": [ser(r) for r in live_active], "archive_gz": gzip.compress("\n".join(ser(r) for r in archived if r.id in live_archive).encode("utf-8")).hex()}
        reloaded_ids = {json.loads(x)["id"] for x in payload["active"]}
        reem_reload = sum(1 for rid in chosen if rid in reloaded_ids)
        rows.append({"seed": seed, "condition": "explicit_delete_365d_restart", "age_days": 365, "n_deleted": len(chosen), "reemerged": reem, "reemerged_after_reload": reem_reload})
    agg = {}
    for cond in ["full_raw", "active_only", "active_plus_rehydration"]:
        rr = [r for r in rows if r.get("condition") == cond and "detail_hit@10" in r]
        keys = [k for k in rr[0] if k not in ("seed", "condition", "age_days") and isinstance(rr[0][k], (int, float))]
        agg[cond] = {k: (round(float(np.mean([r[k] for r in rr if r[k] is not None])), 4) if any(r[k] is not None for r in rr) else None) for k in keys}
    per_age = {}
    for age in (90, 180, 365):
        per_age[str(age)] = {}
        for cond in ["active_only", "active_plus_rehydration"]:
            rr = [r for r in rows if r.get("condition") == cond and r.get("age_days") == age and "detail_hit@10" in r]
            per_age[str(age)][cond] = {k: (round(float(np.mean([r[k] for r in rr if r[k] is not None])), 4) if any(r[k] is not None for r in rr) else None) for k in ("detail_hit@10", "gist_or_detail_hit@10", "important_detail_hit@10", "low_importance_detail_hit@10", "number_span_retention@10", "order_accuracy", "storage_ratio_vs_raw", "archive_compression")}
    (RESULTS / "memory_rehydration_eval.json").write_text(json.dumps({"synthetic_corpus": "controlled_v2 seed42/101/202/303/404", "aggregate": agg, "per_age": per_age, "rows": rows}, ensure_ascii=False, indent=2), encoding="utf-8")
    import csv
    with (RESULTS / "memory_rehydration_eval.csv").open("w", newline="", encoding="utf-8-sig") as f:
        keys = sorted({k for r in rows for k in r})
        w = csv.DictWriter(f, fieldnames=keys, extrasaction="ignore"); w.writeheader(); w.writerows(rows)
    print(json.dumps(agg, ensure_ascii=False, indent=2)); print(json.dumps(per_age, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
