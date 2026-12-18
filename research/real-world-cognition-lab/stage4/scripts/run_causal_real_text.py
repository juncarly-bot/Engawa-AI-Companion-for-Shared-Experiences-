"""Stage-4 real-text causal retrieval probe on public-domain Japanese books (Botchan, Kokoro).
Cause/effect pairs are auto-extracted from explicit Japanese causal connectives (ので/ため),
with cause/effect records plus real book-sentence distractors. Compares no-cause-edge retrieval
with the M_v3 explicit-cause resolver. Auto-labels are linguistic cues, not human causal gold."""
from __future__ import annotations
import copy, json, random, re, sys
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE4 = HERE.parents[0]
sys.path.insert(0, str(HERE))
from stage4_memory import clean_book, M_v1, Record, QueryInput
from stage3_memory import M_v3

RESULTS = STAGE4 / "results"; RESULTS.mkdir(exist_ok=True)
RAW = STAGE4 / "data_raw"


def main():
    rng = random.Random(404)
    all_records = []; queries = []; qmeta = []
    for work, fn in [("botchan", "botchan.txt"), ("kokoro", "kokoro.txt")]:
        txt = clean_book(RAW / fn)
        sents = [s.strip() for s in re.split(r"(?<=[。！？])|\n+", txt) if 20 <= len(s.strip()) <= 120]
        pairs = []
        for s in sents:
            m = re.match(r"^(.{8,}?)(?:ので|ため)(.{8,})$", s)
            if m:
                cause, effect = m.group(1).strip("、。 "), m.group(2).strip("、。 ")
                if len(cause) >= 8 and len(effect) >= 8: pairs.append((s, cause, effect))
        rng.shuffle(pairs)
        selected = pairs[:80]
        # distractor sentences from same work
        dist = [s for s in sents if s not in {p[0] for p in selected}]
        rng.shuffle(dist)
        recs = []
        for i, s in enumerate(dist[:240]):
            recs.append(Record(id=f"{work}/d{i:03d}", text=s, kind="episode", work=work, episode=i // 10, pos=1000 + i, recorded_at=1_800_000_000_000 + i, importance=40, confidence=85))
        for j, (s, cause, effect) in enumerate(selected):
            cid = f"{work}/cause{j:03d}"; eid = f"{work}/effect{j:03d}"
            recs.append(Record(id=cid, text=cause, kind="episode", work=work, episode=100 + j, pos=100000 + 2 * j, recorded_at=1_800_100_000_000 + 2 * j, importance=60, confidence=85))
            recs.append(Record(id=eid, text=effect, kind="episode", work=work, episode=100 + j, pos=100000 + 2 * j + 1, recorded_at=1_800_100_000_000 + 2 * j + 1, importance=60, confidence=85, cause=cid))
            qtext = f"なぜ「{effect[:36]}」となった？"
            queries.append({"id": f"{work}/q{j:03d}", "qtext": qtext, "work": work, "correct": eid, "cause": cid, "sentence": s})
        all_records.extend(recs)
    by_work = {}
    for r in all_records: by_work.setdefault(r.work, []).append(r)
    systems = {"M_v1_lex": lambda recs: M_v1(copy.deepcopy(recs)),
               "M_v3_no_causal": lambda recs: M_v3(copy.deepcopy(recs), use_causal=False, use_foreshadow=False, use_goal=False),
               "M_v3_causal": lambda recs: M_v3(copy.deepcopy(recs), use_causal=True, use_foreshadow=False, use_goal=False)}
    out = {"benchmark": "real public-domain Japanese books: auto-extracted explicit causal connective pairs (ので/ため) + 240 distractors per work",
           "n_queries": len(queries), "n_records": len(all_records), "auto_labels": True, "human_gold": False, "systems": {}}
    for name, factory in systems.items():
        hit1 = hit10 = cause_in_top3 = 0
        for q in queries:
            recs = by_work[q["work"]]
            m = factory(recs)
            top = m.rank(QueryInput(id=q["id"], text=q["qtext"], work=q["work"], cap_pos=10**15, now_ms=1_900_000_000_000, top_k=10), 10)
            hit10 += int(q["cause"] in top)
            hit1 += int(bool(top[:1]) and top[0] == q["cause"])
            cause_in_top3 += int(q["cause"] in top[:3])
        out["systems"][name] = {"cause_hit@1": round(hit1 / len(queries), 4), "cause_hit@3": round(cause_in_top3 / len(queries), 4), "cause_hit@10": round(hit10 / len(queries), 4)}
        print(name, out["systems"][name], flush=True)
    (RESULTS / "causal_real_text_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
