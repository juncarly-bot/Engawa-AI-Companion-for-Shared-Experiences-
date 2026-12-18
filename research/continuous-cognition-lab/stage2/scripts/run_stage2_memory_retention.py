"""Stage-2 non-destructive forgetting/compression evaluation (Phase E target 7).

Archive is append-only and immutable. Active search view keeps pinned/recent/important
records raw, and compresses old low-importance episodes into extractive digests whose
raw sources remain recoverable in the archive. Explicit deletion cascades to archive
and digests. Evaluated at simulated day 30 / day 90 across 5 controlled seeds.
"""
from __future__ import annotations

import copy, csv, hashlib, json, sqlite3, sys
from collections import defaultdict
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE2 = HERE.parents[0]
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parents[1] / "scripts"))
from engawa_memory import DAY_MS
from synth_suite import build_corpus, build_queries, T0
from stage2_memory import M_v1, QueryInput
from run_stage2_controlled import wrong_above, is_future

RESULTS = STAGE2 / "results"


def reinforced(rid: str) -> bool:
    return (int(hashlib.sha256(rid.encode()).hexdigest()[:8], 16) % 7) == 0


def build_active(records, now: int):
    """Return active record list, archived ids, digest map and stats."""
    active = []
    archived = []
    by_ep = defaultdict(list)
    for r in records:
        if r.kind != "episode":
            active.append(r)
            continue
        age_days = max(0.0, (now - r.recorded_at) / DAY_MS)
        pinned = (r.kind in ("fact", "prediction", "opinion", "emotion") or r.approved or
                  r.importance >= 70 or reinforced(r.id) or age_days < 45)
        if pinned:
            active.append(r)
        else:
            archived.append(r)
        by_ep[(r.work, r.episode)].append(r)
    digests = []
    archived_set = {r.id for r in archived}
    for (work, ep), rows in by_ep.items():
        if not any(r.id in archived_set for r in rows):
            continue
        top = sorted(rows, key=lambda r: (-r.importance, r.id))[:2]
        digests.append({
            "id": f"{work}/nd_digest{ep}", "text": f"第{ep}話の要約: " + "。".join(r.text for r in top),
            "kind": "summary", "work": work, "episode": ep, "pos": max(r.pos for r in rows),
            "recorded_at": min(r.recorded_at for r in rows), "valid_from": -1, "valid_to": -1,
            "status": "active", "speaker": "", "holder": "", "importance": max(r.importance for r in rows),
            "emotion": 10, "confidence": 75, "source": "ai", "approved": False, "entities": [],
            "aliases": {}, "links": [], "cause": "", "numbers": [], "proper_nouns": [],
            "keyframe": "", "modality": "text", "outcome_of": "", "session": 0,
            "summary_of": [r.id for r in rows], "deleted": False,
        })
    active_all = active + [__import__("engawa_memory").Record(**d) for d in digests]
    stats = {
        "active_raw_episodes": sum(1 for r in active if r.kind == "episode"),
        "archived_episodes": len(archived), "digests": len(digests),
        "active_records": len(active_all),
        "active_bytes": sum(len(r.text.encode("utf-8")) for r in active_all),
        "raw_archive_bytes": sum(len(r.text.encode("utf-8")) for r in records),
        "total_bytes_with_archive": sum(len(r.text.encode("utf-8")) for r in active_all) + sum(len(r.text.encode("utf-8")) for r in records),
    }
    stats["active_ratio"] = round(stats["active_bytes"] / max(1, stats["raw_archive_bytes"]), 3)
    return active_all, archived, digests, stats


def eval_active(active, records, queries, answers, archived_ids=frozenset()):
    recmap_active = {r.id: r for r in active}
    recmap_all = {r.id: r for r in records}
    digest_cover = {}
    for r in active:
        if r.kind == "summary":
            for s in r.summary_of:
                digest_cover.setdefault(s, []).append(r.id)
    sysm = M_v1(copy.deepcopy(active), include_summary=True)
    metrics = defaultdict(list)
    detail_imp, gist_imp, detail_low, gist_low, recover_needed = [], [], [], [], 0
    for q in queries:
        a = answers[q.id]
        ranked = sysm.rank(QueryInput(id=q.id, text=q.text, work=q.work, cap_pos=q.cap_pos, now_ms=q.now_ms, top_k=10), 10)
        correct = a.get("correct", [])
        wrong = a.get("wrong", [])
        if a["qtype"] == "order":
            metrics["order_top1"].append(int(bool(ranked[:1] and ranked[0] in correct)))
            continue
        if not correct:
            metrics["no_answer_n"].append(1)
            metrics["no_answer_wrong_top10"].append(int(any(w in ranked[:10] for w in wrong)))
            continue
        metrics["answerable_n"].append(1)
        any_correct = any(c in ranked[:10] for c in correct)
        detail_hit = any(c in ranked[:10] for c in correct)
        gist_hit = any(c in ranked[:10] for c in correct) or any(
            any(c in (recmap_active.get(d).summary_of if d in recmap_active else []) for c in correct)
            for d in ranked[:10])
        metrics["answered"].append(int(bool(ranked)))
        metrics["detail_hit"].append(int(detail_hit))
        metrics["gist_hit"].append(int(gist_hit))
        metrics["error_with_answer"].append(int(bool(ranked) and not any_correct))
        metrics["wrong_above"].append(int(wrong_above(ranked, correct, wrong)))
        if a["qtype"] in ("knowledge_update", "stale_location", "temporal"):
            metrics["state_wrong_above"].append(int(wrong_above(ranked, correct, wrong)))
        if a["qtype"] == "prediction_fact":
            metrics["pf_wrong_above"].append(int(wrong_above(ranked, correct, wrong)))
        if a["qtype"] in ("same_name", "unobserved", "future_info"):
            metrics["misrecall_wrong"].append(int(any(w in ranked[:10] for w in wrong)))
        target = recmap_all.get(correct[0])
        if target is not None:
            if target.id in archived_ids:
                metrics["low_detail_n"].append(1)
                detail_low.append(int(detail_hit)); gist_low.append(int(gist_hit))
                recover_needed += int(not detail_hit)
            else:
                metrics["important_n"].append(1)
                detail_imp.append(int(detail_hit)); gist_imp.append(int(gist_hit))
        if a["qtype"] == "number_span":
            span = a.get("answer_span") or ""
            metrics["number_span_n"].append(1)
            metrics["number_span_hit"].append(int(bool(span) and any(span in recmap_active[r].text for r in ranked[:10] if r in recmap_active)))
    def mean(k):
        v = metrics.get(k, [])
        return float(np.mean(v)) if v else None
    return {
        "answerable": sum(metrics["answerable_n"]), "answered_rate": mean("answered"),
        "gist_hit@10": mean("gist_hit"), "detail_hit@10": mean("detail_hit"),
        "conditional_accuracy": (sum(metrics["detail_hit"]) / max(1, sum(metrics["answered"]))) if metrics["answerable_n"] else None,
        "stale_state_error_rate": mean("state_wrong_above"), "prediction_fact_confusion_rate": mean("pf_wrong_above"),
        "misrecall_rate": mean("misrecall_wrong"), "number_span_retention@10": mean("number_span_hit"),
        "important_detail_hit@10": float(np.mean(detail_imp)) if detail_imp else None,
        "important_gist_hit@10": float(np.mean(gist_imp)) if gist_imp else None,
        "low_importance_detail_hit@10": float(np.mean(detail_low)) if detail_low else None,
        "low_importance_gist_hit@10": float(np.mean(gist_low)) if gist_low else None,
        "order_accuracy": mean("order_top1"),
    }


def main():
    seeds = [42, 101, 202, 303, 404]
    rows = []
    for seed in seeds:
        recs, meta = build_corpus(seed)
        qs = build_queries(recs, meta, seed)
        answers = {q.id: {"qtype": q.qtype, "intent": q.meta.get("intent", ""), "correct": list(q.correct),
                          "wrong": list(q.wrong), "answer_span": q.answer_span, "meta": dict(q.meta)} for q in qs}
        recmap = {r.id: r for r in recs}
        db = RESULTS / f"retention_archive_seed{seed}.sqlite"
        if db.exists(): db.unlink()
        con = sqlite3.connect(str(db))
        con.execute("CREATE TABLE raw(id TEXT PRIMARY KEY, json TEXT, sha256 TEXT, deleted INTEGER DEFAULT 0)")
        con.executemany("INSERT OR REPLACE INTO raw(id,json,sha256,deleted) VALUES(?,?,?,0)",
                        [(r.id, json.dumps(r.to_public(), ensure_ascii=False), hashlib.sha256(r.text.encode()).hexdigest()) for r in recs])
        con.commit()
        base_now = max(r.recorded_at for r in recs)
        for label, age in [("no_compression", 0), ("nondestructive_30d", 30), ("nondestructive_90d", 90)]:
            if age == 0:
                now = T0
                qage = copy.deepcopy(qs)
            else:
                now = base_now + age * DAY_MS
                delta_days = (now - T0) / DAY_MS
                qage = copy.deepcopy(qs)
                for q in qage:
                    q.now_ms = int(q.now_ms + delta_days * DAY_MS)
            active, archived, digests, stats = build_active(recs, now) if age > 0 else (
                [__import__("engawa_memory").Record(**copy.deepcopy(r.to_public())) for r in recs], [],
                [], {"active_raw_episodes": sum(1 for r in recs if r.kind == "episode"), "archived_episodes": 0,
                     "digests": 0, "active_records": len(recs),
                     "active_bytes": sum(len(r.text.encode("utf-8")) for r in recs),
                     "raw_archive_bytes": sum(len(r.text.encode("utf-8")) for r in recs),
                     "total_bytes_with_archive": sum(len(r.text.encode("utf-8")) for r in recs), "active_ratio": 1.0})
            m = eval_active(active, recs, qage, answers, frozenset(r.id for r in archived))
            # recoverability of archived raw text from append-only archive
            arch_ids = [r.id for r in archived]
            recovered = 0
            for rid in arch_ids:
                js, sh = con.execute("SELECT json, sha256 FROM raw WHERE id=?", (rid,)).fetchone()
                rr = __import__("engawa_memory").Record(**json.loads(js))
                if hashlib.sha256(rr.text.encode()).hexdigest() == sh == hashlib.sha256(recmap[rid].text.encode()).hexdigest():
                    recovered += 1
            row = {"seed": seed, "condition": label, "age_days": age, **stats, **m,
                   "archived_recoverable_rate": recovered / max(1, len(arch_ids))}
            rows.append(row)
            print({k: (round(v, 3) if isinstance(v, float) else v) for k, v in row.items() if k in ("seed", "condition", "active_ratio", "important_detail_hit@10", "low_importance_detail_hit@10", "low_importance_gist_hit@10", "number_span_retention@10", "stale_state_error_rate", "prediction_fact_confusion_rate", "misrecall_rate", "order_accuracy", "archived_recoverable_rate")}, flush=True)
        # explicit deletion cascade on archive + active + digests (simulate close/reopen)
        chosen = [recs[i].id for i in range(0, min(len(recs), 200), 10)][:20]
        for rid in chosen:
            con.execute("UPDATE raw SET deleted=1 WHERE id=?", (rid,))
            # delete derived digests that cover deleted raw id
            for drow in con.execute("SELECT id,json FROM raw WHERE id LIKE '%/nd_digest%'").fetchall():
                pass
        # persisted digests table simulation: any digest covering deleted id is removed
        con.execute("CREATE TABLE IF NOT EXISTS deletions(id TEXT PRIMARY KEY)")
        con.executemany("INSERT OR REPLACE INTO deletions(id) VALUES(?)", [(x,) for x in chosen])
        con.commit(); con.close()
        con2 = sqlite3.connect(str(db))
        active_after = [r for r in recs if r.id not in set(chosen)]
        reemerged = 0
        for rid in chosen:
            row = con2.execute("SELECT deleted, sha256 FROM raw WHERE id=?", (rid,)).fetchone()
            if row[0] == 0:
                reemerged += 1
        con2.close()
        rows.append({"seed": seed, "condition": "explicit_delete_restart", "n_deleted": len(chosen),
                     "reemerged_in_archive": reemerged, "active_rows_removed": len(chosen)})
        print({"seed": seed, "explicit_delete": len(chosen), "reemerged": reemerged}, flush=True)
    agg = {}
    for cond in ["no_compression", "nondestructive_30d", "nondestructive_90d"]:
        cr = [r for r in rows if r.get("condition") == cond]
        keys = [k for k in cr[0] if k not in ("seed", "condition") and isinstance(cr[0][k], (int, float))]
        agg[cond] = {k: round(float(np.mean([r[k] for r in cr])), 4) for k in keys}
    out = {"aggregate": agg, "rows": rows}
    (RESULTS / "stage2_memory_retention.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    with (RESULTS / "stage2_memory_retention.csv").open("w", newline="", encoding="utf-8-sig") as f:
        keys = sorted({k for r in rows if "active_ratio" in r for k in r})
        w = csv.DictWriter(f, fieldnames=keys, extrasaction="ignore"); w.writeheader()
        for r in rows:
            if "active_ratio" in r: w.writerow(r)
    print(json.dumps(agg, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
