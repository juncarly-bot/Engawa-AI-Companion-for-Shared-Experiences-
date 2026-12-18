"""Stage-2 corrected controlled benchmark (CPU, audit spec A).

Separates retrieval-visible input (records.jsonl, queries.jsonl) from scoring keys
(answers.jsonl). Adds counterbalanced order-robustness queries and removes every
qtype/intent field from retrieval-visible input.
"""
from __future__ import annotations

import hashlib
import json
import random
import sys
import unicodedata
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE1_SCRIPTS = HERE.parents[1] / "scripts"
sys.path.insert(0, str(STAGE1_SCRIPTS))
import synth_suite as s1  # noqa: E402

STAGE2 = HERE.parents[0]
DATA = STAGE2 / "data" / "controlled_v2"

SEEDS = [42, 101, 202, 303, 404]


def public_record(d: dict) -> dict:
    # Retrieval-visible record fields only. No answer / query-type side information.
    keep = ["id", "text", "kind", "work", "episode", "pos", "recorded_at", "valid_from", "valid_to",
            "status", "holder", "speaker", "source", "confidence", "importance", "emotion", "approved",
            "entities", "modality", "cause", "outcome_of", "summary_of", "keyframe"]
    return {k: d.get(k) for k in keep if k in d}


def paraphrase_text(e: dict) -> str:
    return f"{e['actor']}が{e['place']}で{e['adj']}{e['noun']}を{s1.VERB_SYN[e['verb']]}"


def build_order_queries(meta: dict, seed: int, pairs_per_seed: int = 20) -> list[dict]:
    rng = random.Random(seed * 9973 + 17)
    out = []
    pools = [meta["works"][w]["events"] for w in range(6)]
    all_ev = [(w, e) for w in range(6) for e in pools[w]]
    n = 0
    attempts = 0
    while n < pairs_per_seed and attempts < 5000:
        attempts += 1
        w, a = rng.choice(all_ev)
        b = rng.choice(pools[w])
        if a["id"] == b["id"] or a["pos"] == b["pos"]:
            continue
        if a["text"] == b["text"]:
            continue
        early, late = (a, b) if a["pos"] < b["pos"] else (b, a)
        early_f = rng.random() < 0.5  # left/right balance of the earlier event
        def q(etext, ltext, which, early_left):
            left, right = (etext, ltext) if early_left else (ltext, etext)
            ask = "先に起きたのはどちら？" if which == "early" else "後に起きたのはどちら？"
            return f"「{left}」と「{right}」では、{ask}"
        early_punct = early["text"][:1] + "、" + early["text"][1:]
        late_punct = late["text"][:1] + "、" + late["text"][1:]
        early_norm = unicodedata.normalize("NFKC", early["text"]).replace(" ", "")
        late_norm = unicodedata.normalize("NFKC", late["text"]).replace(" ", "")
        variants = [
            ("orig", "early", early_f, q(early["text"], late["text"], "early", early_f)),
            ("reversed", "early", not early_f, q(early["text"], late["text"], "early", not early_f)),
            ("punct", "early", early_f, q(early_punct, late_punct, "early", early_f)),
            ("short8", "late", early_f, q(early["text"][:8], late["text"][:8], "late", early_f)),
            ("normalized", "late", not early_f, q(early_norm, late_norm, "late", not early_f)),
            ("paraphrase", "late", early_f, q(paraphrase_text(early), paraphrase_text(late), "late", early_f)),
        ]
        for variant, which, early_left, text in variants:
            target = early if which == "early" else late
            other = late if which == "early" else early
            qid = f"ord_{seed}_{n:03d}_{variant}"
            out.append({
                "input": {"id": qid, "text": text, "work": s1.title(w),
                          "cap_pos": s1.pos_of(12, 23 * 60_000), "now_ms": s1.T0, "top_k": 10},
                "answer": {"id": qid, "qtype": "order", "correct": [target["id"]], "wrong": [other["id"]],
                           "meta": {"variant": variant, "which": which, "early_id": early["id"],
                                    "late_id": late["id"], "early_left": bool(early_left),
                                    "paraphrase_uses_synonym": variant == "paraphrase"}},
            })
        n += 1
    return out


def build_seed(seed: int) -> dict:
    recs, meta = s1.build_corpus(seed)
    recmap = {r.id: r for r in recs}
    stage1_queries = s1.build_queries(recs, meta, seed)
    items = []
    for q in stage1_queries:
        if q.qtype == "order":
            continue
        inp = {"id": q.id, "text": q.text, "work": q.work, "cap_pos": q.cap_pos, "now_ms": q.now_ms, "top_k": 10}
        ans = {"id": q.id, "qtype": q.qtype, "intent": q.meta.get("intent", ""), "correct": list(q.correct),
               "wrong": list(q.wrong), "answer_span": q.answer_span, "meta": dict(q.meta)}
        items.append({"input": inp, "answer": ans})
    items.extend(build_order_queries(meta, seed))
    outdir = DATA / f"seed{seed}"
    outdir.mkdir(parents=True, exist_ok=True)
    rec_rows = [public_record(r.to_public()) for r in recs]
    # records.jsonl / queries.jsonl / answers.jsonl are strictly separated
    (outdir / "records.jsonl").write_text("\n".join(json.dumps(x, ensure_ascii=False) for x in rec_rows) + "\n", encoding="utf-8")
    (outdir / "queries.jsonl").write_text("\n".join(json.dumps(x["input"], ensure_ascii=False) for x in items) + "\n", encoding="utf-8")
    (outdir / "answers.jsonl").write_text("\n".join(json.dumps(x["answer"], ensure_ascii=False) for x in items) + "\n", encoding="utf-8")
    hashes = {fn: hashlib.sha256((outdir / fn).read_bytes()).hexdigest() for fn in ("records.jsonl", "queries.jsonl", "answers.jsonl")}
    return {"seed": seed, "records": len(rec_rows), "queries": len(items),
            "order_queries": sum(1 for x in items if x["answer"]["qtype"] == "order"),
            "hashes": hashes}


def main():
    manifest = {"suite": "controlled_v2", "seeds": SEEDS, "files": {}}
    for seed in SEEDS:
        m = build_seed(seed)
        manifest["files"][str(seed)] = m
        print(json.dumps(m, ensure_ascii=False))
    (DATA / "MANIFEST.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
