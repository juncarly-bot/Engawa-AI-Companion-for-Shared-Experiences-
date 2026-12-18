"""Stage-5 CPU: memory update/correction/similar-confusion/deletion tests on real books
plus rejection/abstention calibration on a mixed answerable+pseudo-reject real-book set.
All data are real public-domain book chunks; update templates and reject queries are
constructed/machine-generated (labeled as such, not human annotation)."""
from __future__ import annotations
import copy, gzip, json, re, sys
from collections import defaultdict
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE5 = HERE.parents[0]
STAGE4 = STAGE5.parents[0] / "stage4"
sys.path.insert(0, str(STAGE4 / "scripts"))
from stage4_memory import (DAY_MS, Record, FastRanker, build_archive_index, build_real_active_archive, clean_book, chunk_book, build_real_queries, ser)
RESULTS = STAGE5 / "results"; RESULTS.mkdir(exist_ok=True)
RAW = STAGE4 / "data_raw"


def add_synthetic_update_records(corpus):
    """Create update/correction test cases using real chunk tokens.
    Old = original real chunk containing a unique number/katakana token; new = constructed
    correction record with same token at later pos/time."""
    by_work = defaultdict(list)
    for r in corpus: by_work[r.work].append(r)
    cases = []; extra = []
    rng = np.random.RandomState(707)
    for work, rs in by_work.items():
        tok2 = defaultdict(list)
        for r in rs:
            for t in set(re.findall(r"[0-9０-９]+|[ァ-ヶー]{2,}", r.text)):
                tok2[t].append(r)
        uniq = [(t, r) for t, lst in tok2.items() if len(lst) == 1 and len(t) >= 2 for r in lst]
        rng.shuffle(uniq)
        for k, (tok, old) in enumerate(uniq[:30]):
            nid = f"{work}/upd_new{k:02d}"
            newtext = f"更新: {tok} は後に変更され、最新の状態になった。以前の記述は古い。"
            new = Record(id=nid, text=newtext, kind="episode", work=work, episode=old.episode, pos=old.pos + 500000, recorded_at=old.recorded_at + 86400000,
                         importance=60, confidence=90, source="text", numbers=[tok] if re.fullmatch(r"[0-9０-９]+", tok) else [], proper_nouns=[tok] if not re.fullmatch(r"[0-9０-９]+", tok) else [])
            extra.append(new)
            cases.append({"case_id": f"{work}/upd{k:02d}", "work": work, "token": tok, "old_id": old.id, "new_id": nid,
                          "query": f"現在の{tok}はどうなった？", "old_text": old.text[:100], "new_text": newtext})
    return extra, cases


def main():
    all_recs = []
    for work, fn in [("botchan", "botchan.txt"), ("kokoro", "kokoro.txt")]:
        all_recs.extend(chunk_book(clean_book(RAW / fn), work, chunk_chars=220))
    base_t0 = min(r.recorded_at for r in all_recs)
    now = base_t0 + 730 * DAY_MS
    corpus = [r for r in all_recs if r.recorded_at <= now]
    out = {"memory_update_note": "Update/correction records are constructed templates over real-book tokens; answerable/reject queries are machine-generated; NOT human gold."}
    # ---- 1) update/correction ----
    extra, cases = add_synthetic_update_records(corpus)
    aug = corpus + extra
    fr = FastRanker(aug)
    ids_all = [r.id for r in aug]
    cmap = {r.id: r for r in aug}
    update_ok = 0; stale_above = 0; no_new = 0
    for c in cases:
        top = fr.rank(c["query"], ids_all, work=c["work"], cap_pos=10**15, now_ms=now + 2 * DAY_MS, include_summary=False, top_k=10)
        rank_new = top.index(c["new_id"]) + 1 if c["new_id"] in top else None
        rank_old = top.index(c["old_id"]) + 1 if c["old_id"] in top else None
        if rank_new == 1: update_ok += 1
        elif rank_new is None: no_new += 1
        if rank_old is not None and (rank_new is None or rank_old < rank_new): stale_above += 1
    out["state_update_correction"] = {"n_cases": len(cases), "new_fact_top1_rate": round(update_ok / max(1, len(cases)), 4),
                                      "stale_old_above_new_rate": round(stale_above / max(1, len(cases)), 4), "new_fact_not_in_top10_rate": round(no_new / max(1, len(cases)), 4),
                                      "note": "constructed update records appended to real book corpus; query asks current state"}
    # ---- 2) similar-event confusion using real chunks sharing a token ----
    by_work = defaultdict(list)
    for r in corpus: by_work[r.work].append(r)
    rng = np.random.RandomState(808); sim_total = 0; sim_hit = 0; sim_confuse = 0
    for work, rs in by_work.items():
        tok_map = defaultdict(list)
        for r in rs:
            for t in set(re.findall(r"[ァ-ヶー]{2,}", r.text)): tok_map[t].append(r)
        pairs = []
        for t, lst in tok_map.items():
            if 2 <= len(lst) <= 6:
                for i in range(len(lst)):
                    for j in range(len(lst)):
                        if i != j: pairs.append((t, lst[i], lst[j]))
        rng.shuffle(pairs)
        for t, target, dist in pairs[:150]:
            # find a distinctive token from target not in distractor
            dset = set(re.findall(r"[0-9０-９]+|[ァ-ヶー]{2,}", dist.text))
            tset = [x for x in re.findall(r"[0-9０-９]+|[ァ-ヶー]{2,}", target.text) if x not in dset and x != t]
            if not tset: continue
            q = f"「{t}」と「{tset[0]}」の場面は？"
            top = fr.rank(q, [r.id for r in rs], work=work, cap_pos=10**15, now_ms=now, include_summary=False, top_k=10)
            sim_total += 1
            if top[:1] == [target.id]: sim_hit += 1
            elif top[:1] == [dist.id]: sim_confuse += 1
    out["similar_event_confusion"] = {"n_pairs": sim_total, "target_top1_rate": round(sim_hit / max(1, sim_total), 4), "similar_distractor_top1_confusion_rate": round(sim_confuse / max(1, sim_total), 4),
                                      "note": "queries use two real tokens (shared motif + unique token); real chunks"}
    # ---- 3) deletion cascade + restart on 730d representation ----
    active, archived = build_real_active_archive(corpus, now)
    chosen = [r.id for r in archived[:20]]; chosen_set = set(chosen)
    live_arch = [r for r in archived if r.id not in chosen_set]
    live_active = [r for r in active if not (r.kind == "summary" and any(s in chosen_set for s in (r.summary_of or [])))]
    raw = gzip.compress("\n".join(ser(r) for r in live_arch).encode("utf-8"), compresslevel=9)
    reloaded = [json.loads(l) for l in gzip.decompress(raw).decode("utf-8").splitlines()]
    reem = sum(1 for rid in chosen if any(x["id"] == rid for x in reloaded) or any(rid in (r.summary_of or []) for r in live_active))
    out["deletion_restart"] = {"n_deleted_archived": len(chosen), "reemerged_after_gzip_reload": reem, "active_digests_after_cascade": len(live_active), "note": "delete cascade includes summary digests referencing deleted records; gzip archive reloaded"}

    # ---- 4) rejection calibration on real-book answerable + machine reject ----
    queries = build_real_queries(all_recs, seed=404)
    # answerable queries present at 730d
    cmap0 = {r.id: r for r in corpus}
    ans_queries = [q for q in queries if (q["qtype"] == "order" and q["a_id"] in cmap0 and q["b_id"] in cmap0) or (q["qtype"] != "order" and q["correct"][0] in cmap0)]
    fr_clean = FastRanker(corpus); ids_corpus = [r.id for r in corpus]
    # early time (90d) for future reject: choose queries whose targets are after 90d but query tokens unique in full corpus
    now90 = base_t0 + 90 * DAY_MS
    corpus90 = [r for r in all_recs if r.recorded_at <= now90]; ids90 = [r.id for r in corpus90]
    def score_info(fr_obj, pool_ids, q, work, now_t):
        top = fr_obj.rank(q, pool_ids, work=work, cap_pos=10**15, now_ms=now_t, include_summary=True, top_k=10)
        if not top: return top, 0.0, 0.0, False
        # use rank helper's bm25 via internal _bm25 for confidence
        raw = fr_obj._bm25(q, [i for i in pool_ids if fr_obj.records[i].work == work])
        s = sorted(raw.values(), reverse=True); s1 = s[0] if s else 0.0; s2 = s[1] if len(s) > 1 else 0.0
        recmap = fr_obj.records
        qterms = list(dict.fromkeys([t for t in __import__("stage4_memory").terms(q) if t not in {"こと", "もの", "ため", "よう", "のこ", "とは", "です", "ます", "した", "して", "する", "いる", "ある", "ない"}]))
        qterms = [t for t in qterms if t not in "何誰どこいつなぜどうどちらどれどのを含む場面は？?"]
        top_txt = recmap[top[0]].text if top and top[0] in recmap else ""
        cov = sum(1 for t in qterms if t in top_txt) / max(1, len(qterms)) if qterms else 1.0
        sal = set(re.findall(r"[0-9０-９]+|[ァ-ヶー]{2,}", q))
        sal_ok = (all(t in top_txt for t in sal) if sal else True)
        return top, s1, (s1 - s2) / max(1e-9, s1) if len(s) > 1 else 1.0, (cov, sal_ok)
    answerable = []; reject_future = []; reject_nonexist = []
    for q in ans_queries:
        top, s1, marg, (cov, sal_ok) = score_info(fr_clean, ids_corpus, q["text"], q["work"], now)
        answerable.append({"id": q["id"], "work": q["work"], "text": q["text"], "expected": "answer", "top": top[:1], "score": s1, "margin": marg, "coverage": cov, "salient_ok": bool(sal_ok), "qtype": q["qtype"]})
    # future reject: query from late target asked at 90d with no matching token in corpus90
    for q in [x for x in ans_queries if x["qtype"] != "order"][:200]:
        target = cmap0[q["correct"][0]]
        if target.recorded_at <= now90: continue
        top, s1, marg, (cov, sal_ok) = score_info(fr_clean, ids90, q["text"], q["work"], now90)
        reject_future.append({"id": "future/" + q["id"], "work": q["work"], "text": q["text"], "expected": "reject", "top": top[:1], "score": s1, "margin": marg, "coverage": cov, "salient_ok": bool(sal_ok), "qtype": "future_unobserved"})
        if len(reject_future) >= 30: break
    # nonexistent token reject
    rng3 = np.random.RandomState(909)
    for i in range(30):
        work = ["botchan", "kokoro"][i % 2]; fake = f"架空語{chr(0x30A2 + (i % 20))}{chr(0x30AB + (i * 3) % 20)}XY{i}"
        q = {"id": f"nonexist/{i}", "work": work, "text": f"「{fake}」を含む場面は？"}
        top, s1, marg, (cov, sal_ok) = score_info(fr_clean, ids_corpus, q["text"], work, now)
        reject_nonexist.append({"id": q["id"], "work": work, "text": q["text"], "expected": "reject", "top": top[:1], "score": s1, "margin": marg, "coverage": cov, "salient_ok": bool(sal_ok), "qtype": "nonexistent"})
    all_eval = answerable + reject_future + reject_nonexist
    # calibrate on botchan, test on kokoro; rule: abstain if not salient_ok OR coverage < cov_thr (optionally margin)
    cal = [x for x in all_eval if x["work"] == "botchan"]; test = [x for x in all_eval if x["work"] == "kokoro"]
    sweep = []
    for cov_thr in [0.0, 0.3, 0.5, 0.7, 1.0]:
        for need_sal in [True, False]:
            def apply(rows):
                out = []
                for r in rows:
                    abstain = ((need_sal and not r["salient_ok"]) or r["coverage"] < cov_thr)
                    out.append(abstain)
                return out
            def met(rows):
                ab = apply(rows); ans = [i for i, r in enumerate(rows) if r["expected"] == "answer"]; rej = [i for i, r in enumerate(rows) if r["expected"] == "reject"]
                ans_ans = sum(1 for i in ans if not ab[i]); rej_ab = sum(1 for i in rej if ab[i])
                prec = rej_ab / max(1, rej_ab + (len(ans) - ans_ans))
                return {"answerable_answered_rate": round(ans_ans / max(1, len(ans)), 4), "reject_abstain_recall": round(rej_ab / max(1, len(rej)), 4),
                        "reject_over_answer_rate": round(1 - rej_ab / max(1, len(rej)), 4), "abstain_precision": round(prec, 4),
                        "balanced_accuracy": round(0.5 * (ans_ans / max(1, len(ans)) + rej_ab / max(1, len(rej))), 4)}
            sweep.append({"cov_thr": cov_thr, "need_salient": need_sal, "cal_botchan": met(cal), "test_kokoro": met(test)})
    best = max(sweep, key=lambda x: (x["cal_botchan"]["balanced_accuracy"], x["cal_botchan"]["reject_abstain_recall"]))
    def full_met(thr, sal):
        rows = all_eval; ab = [((sal and not r["salient_ok"]) or r["coverage"] < thr) for r in rows]
        ans = [i for i, r in enumerate(rows) if r["expected"] == "answer"]; rej = [i for i, r in enumerate(rows) if r["expected"] == "reject"]
        ans_ans = sum(1 for i in ans if not ab[i]); rej_ab = sum(1 for i in rej if ab[i])
        return {"n_answer": len(ans), "n_reject": len(rej), "reject_fraction": round(len(rej) / len(rows), 3), "answerable_answered_rate": round(ans_ans / len(ans), 4),
                "reject_abstain_recall": round(rej_ab / len(rej), 4), "reject_over_answer_rate": round(1 - rej_ab / len(rej), 4),
                "abstain_precision": round(rej_ab / max(1, rej_ab + len(ans) - ans_ans), 4)}
    out["rejection_calibration"] = {"n_answerable": len(answerable), "n_reject_future": len(reject_future), "n_reject_nonexist": len(reject_nonexist), "total": len(all_eval),
                                    "reject_fraction": round((len(reject_future) + len(reject_nonexist)) / len(all_eval), 3), "selected_params": {"cov_thr": best["cov_thr"], "need_salient": best["need_salient"]},
                                    "calibration_botchan": best["cal_botchan"], "test_kokoro": best["test_kokoro"], "all_data": full_met(best["cov_thr"], best["need_salient"]),
                                    "sweep": sweep, "example_reject_reasons": {"future": [{"text": r["text"], "salient_ok": r["salient_ok"], "coverage": round(r["coverage"], 2), "top": r["top"][:1]} for r in reject_future[:3]],
                                                                               "nonexist": [{"text": r["text"], "salient_ok": r["salient_ok"], "coverage": round(r["coverage"], 2), "top": r["top"][:1]} for r in reject_nonexist[:3]]}}
    (RESULTS / "memory_update_rejection_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({k: out[k] for k in ("state_update_correction", "similar_event_confusion", "deletion_restart")}, ensure_ascii=False, indent=1))
    print(json.dumps({k: out["rejection_calibration"][k] for k in ("n_answerable", "n_reject_future", "n_reject_nonexist", "reject_fraction", "selected_params", "calibration_botchan", "test_kokoro", "all_data")}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
