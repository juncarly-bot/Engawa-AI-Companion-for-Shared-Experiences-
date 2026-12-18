"""Phase 4 (CPU part): AV audio timing skew, ASR/audio drop rates, and AV pair matching."""
from __future__ import annotations
import copy, json, sys
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]
COG = HERE.parents[1]
STAGE2 = COG / "stage2"
sys.path.insert(0, str(STAGE2 / "scripts")); sys.path.insert(0, str(COG / "scripts")); sys.path.insert(0, str(HERE))
from stage2_memory import QueryInput, load_records_jsonl, M_v1  # noqa: E402
from run_stage2_independent import eval_suite  # noqa: E402

RESULTS = STAGE3 / "results"; RESULTS.mkdir(exist_ok=True)


def overlap(a, b):
    ta, tb = set(a), set(b)
    return len(ta & tb) / max(1, len(ta | tb)) if ta and tb else 0.0


def main():
    base = STAGE2 / "data" / "independent_v2"
    recs = load_records_jsonl(base / "records.jsonl")
    qs = [QueryInput(**json.loads(l)) for l in (base / "queries.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    ans = {json.loads(l)["id"]: json.loads(l) for l in (base / "answers.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()}
    out = {"retrieval_drop_audio": {}, "av_pair_matching": {}}
    # 1) drop audio observation records by 5/15/30%
    audio_ids = sorted([r.id for r in recs if r.modality == "audio"])
    for drop in [0.0, 0.05, 0.15, 0.30]:
        rs = random.Random(7); to_drop = set(rs.sample(audio_ids, int(len(audio_ids) * drop)))
        corpus = [r for r in recs if r.id not in to_drop]
        s = eval_suite("M_v1_lex", M_v1(copy.deepcopy(corpus)), corpus, qs, ans, None)
        avs = eval_suite("M_v1_lex", M_v1(copy.deepcopy(corpus)), corpus, [q for q in qs if ans[q.id]["qtype"] == "av_audio"], ans, None)
        out["retrieval_drop_audio"][f"drop_{int(drop*100)}pct"] = {
            "n_audio_records": len(audio_ids), "dropped": len(to_drop),
            "work_equal_success": round(s["work_equal_success"], 4), "av_audio_success": round(avs["micro_all_query_success"], 4),
            "av_audio_answered_rate": round(avs["micro_answered_rate"], 4)}
        print("drop", drop, out["retrieval_drop_audio"][f"drop_{int(drop*100)}pct"], flush=True)
    # 2) AV pair matching: pairs (e_vis, e_aud) from Stage2 authored records (same base event id)
    vis = {r.id: r for r in recs if r.modality == "visual" and r.id.endswith("_vis")}
    aud = {r.id: r for r in recs if r.modality == "audio" and r.id.endswith("_aud")}
    pairs = [(vis[v].work, vis[v], aud[v[:-4] + "_aud"]) for v in vis if v[:-4] + "_aud" in aud]
    out["n_av_pairs"] = len(pairs)
    for delta in [-3.0, -1.0, -0.5, 0.0, 0.5, 1.0, 3.0]:
        for drop in [0.0, 0.30]:
            rr = random.Random(11); remain = [p for p in pairs if rr.random() >= drop]
            for window in [0.5, 1.0, 3.0, None]:
                ok = 0; total = len(remain)
                for work, v, a in remain:
                    # match this audio to best visual in same work by text overlap, gated by shifted time window
                    best = None; best_score = 0.0
                    for (w2, v2, a2) in pairs:
                        if w2 != work: continue
                        dt = abs((a2.pos if False else a.pos + delta * 1000) - v2.pos) / 1000.0
                        if window is not None and dt > window: continue
                        ov = overlap(a.text, v2.text)
                        score = ov - 0.01 * dt
                        if score > best_score: best_score, best = score, v2.id
                    if best == v.id: ok += 1
                out["av_pair_matching"][f"delta_{delta:+.1f}s_drop{int(drop*100)}_win{window}"] = round(ok / max(1, total), 4)
    print(json.dumps({k: v for k, v in out.items() if k != "av_pair_matching"}, ensure_ascii=False, indent=2))
    (RESULTS / "audio_timing_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    import random
    main()
