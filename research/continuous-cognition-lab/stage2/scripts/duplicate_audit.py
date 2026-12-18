"""Duplicate / leakage audit for Stage-2 independent suite (Spec B)."""
from __future__ import annotations
import hashlib, json, re, unicodedata
from collections import defaultdict
from pathlib import Path
import numpy as np
from PIL import Image

HERE = Path(__file__).resolve().parent
STAGE2 = HERE.parents[0]
DATA = STAGE2 / "data" / "independent_v2"
RESULTS = STAGE2 / "results"


def norm(s):
    s = unicodedata.normalize("NFKC", s).lower()
    return re.sub(r"[\s。、，．,.!?！？「」『』（）()\[\]【】:：;；・\-—–]+", "", s)


def ngrams(s, n=5):
    s = norm(s)
    return {s[i:i+n] for i in range(max(0, len(s) - n + 1))}


def dhash(path, size=8):
    img = Image.open(path).convert("L").resize((size + 1, size), Image.Resampling.LANCZOS)
    a = np.asarray(img, dtype=np.int16)
    bits = (a[:, 1:] > a[:, :-1]).flatten()
    v = 0
    for b in bits:
        v = (v << 1) | int(b)
    return v


def main():
    recs = [json.loads(l) for l in (DATA / "records.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    qs = [json.loads(l) for l in (DATA / "queries.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    ans = [json.loads(l) for l in (DATA / "answers.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    by_exact = defaultdict(list); by_norm = defaultdict(list)
    for r in recs:
        by_exact[r["text"]].append(r["id"]); by_norm[norm(r["text"])].append(r["id"])
    exact_dups = {k: v for k, v in by_exact.items() if len(v) > 1}
    norm_dups = {k: v for k, v in by_norm.items() if len(v) > 1 and v not in exact_dups.values()}
    # 5-gram Jaccard >= .8 across works
    ng = {r["id"]: ngrams(r["text"]) for r in recs}
    ids = list(ng)
    near = []
    for i in range(len(ids)):
        if len(ng[ids[i]]) < 3: continue
        for j in range(i + 1, len(ids)):
            a, b = ng[ids[i]], ng[ids[j]]
            if not a or not b: continue
            jac = len(a & b) / len(a | b)
            if jac >= 0.8:
                near.append({"a": ids[i], "b": ids[j], "jaccard": round(jac, 3)})
    # exact question duplicate / answer duplicates
    qtext = defaultdict(list)
    for q in qs: qtext[norm(q["text"])].append(q["id"])
    q_dups = {k: v for k, v in qtext.items() if len(v) > 1}
    # image dHash pairs (authored frames + extra frames)
    frames = sorted((DATA / "media").rglob("*.jpg")) + sorted((DATA / "media_extra").rglob("*.jpg"))
    hashes = {str(p.relative_to(DATA)).replace("\\", "/"): dhash(p) for p in frames}
    names = list(hashes); img_pairs = []
    for i in range(len(names)):
        for j in range(i + 1, len(names)):
            dist = bin(hashes[names[i]] ^ hashes[names[j]]).count("1")
            if dist <= 6:
                img_pairs.append({"a": names[i], "b": names[j], "phash_hamming": dist})
    # cross-split check for controlled_v2 seeds (same generator, different seeds) simple exact-text overlap
    out = {
        "n_records": len(recs), "n_queries": len(qs),
        "exact_text_duplicates": exact_dups, "normalized_duplicates": norm_dups,
        "near_duplicate_pairs_jaccard>=0.8": near,
        "exact_duplicate_questions": {k: v for k, v in q_dups.items()},
        "n_frames": len(frames), "image_pairs_dhash<=6": img_pairs,
        "notes": "Authored suite is self-generated; similar template strings across works are candidates for review, not training duplication. Image pairs require manual review (near-identical neutral frames can legitimately occur).",
    }
    (RESULTS / "duplicate_audit.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({k: (len(v) if isinstance(v, (list, dict)) else v) for k, v in out.items()}, ensure_ascii=False, indent=2))
    print("exact dups sample", list(exact_dups.items())[:3])
    print("near sample", near[:3])


if __name__ == "__main__":
    main()
