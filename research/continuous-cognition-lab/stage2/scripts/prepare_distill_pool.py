"""Prepare a training label pool for Stage-2 selective distillation (NOT the sealed
independent_v2 test suite). 300 diverse Japanese observation texts from controlled seeds
(42/101/202) and Tears of Steel regression material, deduplicated.
"""
from __future__ import annotations
import json, random, re, sys, unicodedata
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE2 = HERE.parents[0]
DATA = STAGE2 / "data"


def norm(s):
    return re.sub(r"\s+", "", unicodedata.normalize("NFKC", s))


def main():
    pool = []
    # controlled dev/regression records (exclude sealed independent suite)
    for seed in (42, 101, 202):
        p = DATA / "controlled_v2" / f"seed{seed}" / "records.jsonl"
        for i, line in enumerate(p.read_text(encoding="utf-8").splitlines()):
            if not line.strip():
                continue
            r = json.loads(line)
            if r["kind"] == "summary":
                continue
            pool.append({"text": r["text"], "kind": "subtitle_or_observation", "source": f"controlled_seed{seed}", "pos_ms": r.get("pos", 0) % 1000000})
    # Tears of Steel regression subtitles (stage-1 data_raw, CC-BY 3.0) not in independent_v2
    tos = STAGE2.parent / "data_raw" / "TOS-JP.srt"
    if tos.exists():
        txt = tos.read_text(encoding="utf-8", errors="replace")
        for b in re.split(r"\n\s*\n", txt):
            lines = [x.strip() for x in b.splitlines() if x.strip()]
            if len(lines) >= 3:
                t = " ".join(lines[2:])
                m = re.match(r"(\d+):(\d+):(\d+)", lines[1])
                pos = (int(m.group(1)) * 3600 + int(m.group(2)) * 60 + int(m.group(3))) * 1000 if m else 0
                pool.append({"text": t, "kind": "subtitle", "source": "tos_regression", "pos_ms": pos})
    rng = random.Random(20261218)
    by_src = {}
    for r in pool:
        by_src.setdefault(r["source"], []).append(r)
    chosen = []
    seen = set()
    # quota: 180 controlled, 120 ToS-ish mix; deterministic shuffle
    quotes = {"controlled_seed42": 60, "controlled_seed101": 60, "controlled_seed202": 60, "tos_regression": 120}
    for src, q in quotes.items():
        rows = by_src.get(src, [])
        rng.shuffle(rows)
        n = 0
        for r in rows:
            k = norm(r["text"])
            if not k or k in seen:
                continue
            seen.add(k)
            chosen.append({"id": f"train/{len(chosen):04d}", **r})
            n += 1
            if n >= q:
                break
    out = DATA / "distill_train_pool.jsonl"
    out.write_text("\n".join(json.dumps(r, ensure_ascii=False) for r in chosen) + "\n", encoding="utf-8")
    print(json.dumps({"n": len(chosen), "sources": {s: sum(1 for r in chosen if r["source"] == s) for s in quotes}}, ensure_ascii=False))


if __name__ == "__main__":
    main()
