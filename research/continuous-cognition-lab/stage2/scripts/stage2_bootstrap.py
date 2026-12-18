"""Paired work/genre bootstrap for Stage-2 independent exploratory suite."""
from __future__ import annotations
import json, random, statistics as st
from collections import defaultdict
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE2 = HERE.parents[0]
RESULTS = STAGE2 / "results"


def main():
    preds = [json.loads(l) for l in (RESULTS / "stage2_independent_predictions.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    ans = {json.loads(l)["id"]: json.loads(l) for l in (STAGE2 / "data" / "independent_v2" / "answers.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()}
    ind = json.loads((RESULTS / "stage2_independent.json").read_text(encoding="utf-8"))
    # map qid -> work via system summary? qid prefix is work_key; map work_key from manifest rows
    man = json.loads((RESULTS.parent / "DATASET_MANIFEST.json").read_text(encoding="utf-8"))
    key_to_work = {r["work_key"]: r["work"] for r in man["manifest_rows"] if r["split"] == "sealed_pilot"}
    key_to_genre = {r["work_key"]: r["genre"] for r in man["manifest_rows"] if r["split"] == "sealed_pilot"}
    by_sys_work = defaultdict(lambda: defaultdict(list))
    for p in preds:
        key = p["qid"].split("/")[0]
        work = key_to_work.get(key, key)
        a = ans[p["qid"]]
        if not a.get("correct"):
            continue
        by_sys_work[p["system"]][work].append(p["success"])
    out = {"works": {}, "comparisons": {}}
    for w in sorted({w for d in by_sys_work.values() for w in d}):
        out["works"][w] = {}
        for s in sorted(by_sys_work):
            v = by_sys_work[s].get(w, [])
            out["works"][w][s] = {"n": len(v), "success": sum(v) / len(v) if v else None}
    # primary J vs M genre deltas
    for other in ["M_v1_lex", "OldB0", "B0_work_pos_recorded", "M_v1_dense"]:
        if other not in by_sys_work:
            # derive dense not in predictions? optional
            if other == "M_v1_dense":
                continue
        deltas = {}
        for w in out["works"]:
            a = out["works"][w].get("Java_b88d60d_FULL", {}).get("success")
            b = out["works"][w].get(other, {}).get("success")
            if a is not None and b is not None:
                deltas[w] = b - a
        vals = list(deltas.values())
        if not vals:
            continue
        rng = random.Random(42)
        boot = sorted(sum(rng.choices(vals, k=len(vals))) / len(vals) for _ in range(10000))
        out["comparisons"][f"Java_vs_{other}"] = {
            "mean_delta": st.mean(vals), "genre_deltas": deltas,
            "bootstrap_ci95": [boot[249], boot[9749]],
            "leave_one_work_out": {w: st.mean(x for k, x in deltas.items() if k != w) for w in deltas},
            "passes_primary_gate_5pt": bool(st.mean(vals) >= 0.05 and boot[249] > 0 and min(vals) >= -0.05),
            "note": "6 works/6 genres exploratory pilot; bootstrap over works/genres is unstable and not a 32-work confirmatory CI",
        }
    (RESULTS / "stage2_bootstrap.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(out["comparisons"], ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
