#!/usr/bin/env python3
"""Aggregate Stage8 Qwen3-VL-4B eval predictions: accuracies with Wilson CI, per-bucket/topic/ability tables,
paired McNemar comparisons between conditions (same questions)."""
import csv, json, math
from collections import defaultdict
from pathlib import Path
S8 = Path(__file__).resolve().parents[1]; RES = S8 / "results" / "longvideo"
def wilson(k, n, z=1.96):
    if n == 0: return (None, None)
    p = k / n; den = 1 + z * z / n; c = (p + z * z / (2 * n)) / den; h = z * math.sqrt((p * (1 - p) + z * z / (4 * n)) / n) / den
    return round(max(0, c - h), 4), round(min(1, c + h), 4)
def mcnemar(a, b):
    # a,b lists of bool same length; exact two-sided binomial on discordant pairs
    n10 = sum(1 for x, y in zip(a, b) if x and not y); n01 = sum(1 for x, y in zip(a, b) if y and not x); n = n10 + n01
    if n == 0: return {"a_only": 0, "b_only": 0, "p_exact_two_sided": 1.0}
    k = min(n10, n01); p = sum(math.comb(n, i) for i in range(0, k + 1)) / (2 ** n) * 2
    return {"a_only": n10, "b_only": n01, "p_exact_two_sided": round(min(1.0, p), 5)}
def main():
    p = RES / "eval_predictions.json"
    if not p.exists(): print("no predictions file"); return
    preds = json.loads(p.read_text(encoding="utf-8"))["predictions"]
    groups = defaultdict(lambda: [0, 0, 0])
    by = {}
    for r in preds:
        ds = r["dataset"]; cond = r["condition"]; key = f"{ds}|{cond}"
        by.setdefault(key, {})[r["qa_id"]] = r
        for dim, val in [("all", "all"), ("dur", str(r.get("duration_group"))), ("topic", str(r.get("topic_category"))), ("level", str(r.get("level")))]:
            g = groups[(key, dim, val)]; g[0] += 1; g[1] += int(bool(r.get("correct"))); g[2] += int(r.get("parsed_index") is None)
    summary = {}
    for (key, dim, val), (n, k, inv) in sorted(groups.items()):
        if dim == "all" or n >= 10:
            lo, hi = wilson(k, n)
            summary.setdefault(key, {}).setdefault(dim, {})[val] = {"n": n, "correct": k, "accuracy": round(k / max(1, n), 4), "wilson_low": lo, "wilson_high": hi, "invalid": inv}
    pairs = []
    for key in sorted(by):
        conds = sorted(by[key]);
    def compare(ds, c1, c2):
        k1 = f"{ds}|{c1}"; k2 = f"{ds}|{c2}"
        if k1 not in by or k2 not in by: return None
        ids = sorted(set(by[k1]) & set(by[k2]))
        if not ids: return None
        a = [bool(by[k1][i].get("correct")) for i in ids]; b = [bool(by[k2][i].get("correct")) for i in ids]
        return {"dataset": ds, "cond_a": c1, "cond_b": c2, "n_paired": len(ids), "acc_a": round(sum(a) / len(a), 4), "acc_b": round(sum(b) / len(b), 4), "diff_a_minus_b": round((sum(a) - sum(b)) / len(a), 4), **mcnemar(a, b)}
    comps_spec = {
        "lvb": [("frames32_subs", "frames32"), ("subs_only", "frames32"), ("frames32_subs", "subs_only"), ("adaptive32", "frames32"), ("frames64", "frames32"), ("frames16", "frames32"), ("frames32_time", "frames32"), ("question_only", "frames32")],
        "vmme": [("frames32_subs_ideal", "frames32"), ("frames32_subs_ideal", "subs_only_ideal"), ("frames32_subs_ideal", "frames32_subs_asr"), ("frames32_subs_asr", "frames32"), ("frames32_subs_ideal_audio_raw", "frames32_subs_ideal"), ("frames32_subs_ideal_audio_gated", "frames32_subs_ideal"), ("frames32_subs_ideal_audio_gated", "frames32_subs_ideal_audio_raw"), ("frames32_subs_ideal_audio_random", "frames32_subs_ideal"), ("frames32_subs_ideal_audio_gated", "frames32_subs_ideal_audio_random"), ("asr_only", "subs_only_ideal")],
    }
    for ds, spec in comps_spec.items():
        for c1, c2 in spec:
            r = compare(ds, c1, c2)
            if r: pairs.append(r)
    out = {"n_predictions": len(preds), "summary": summary, "paired_comparisons": pairs, "note": "Qwen3-VL-4B-Instruct fp16 T4. Wilson 95% CI. McNemar exact two-sided on paired questions. LVB ablation questions (100-Q stratified subset) are the same across ablation conditions; main conditions cover all 520 Q."}
    (RES / "longvideo_summary.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    with open(RES / "longvideo_paired_comparisons.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f); w.writerow(["dataset", "cond_a", "cond_b", "n_paired", "acc_a", "acc_b", "diff_a_minus_b", "a_only", "b_only", "p_exact_two_sided"])
        for r in pairs: w.writerow([r["dataset"], r["cond_a"], r["cond_b"], r["n_paired"], r["acc_a"], r["acc_b"], r["diff_a_minus_b"], r["a_only"], r["b_only"], r["p_exact_two_sided"]])
    for k in sorted(summary):
        a = summary[k].get("all", {}).get("all")
        if a: print(f"{k}: acc {a['accuracy']} ({a['correct']}/{a['n']}) CI [{a['wilson_low']},{a['wilson_high']}] invalid {a['invalid']}")
    for r in pairs: print(f"PAIR {r['dataset']} {r['cond_a']} vs {r['cond_b']}: n={r['n_paired']} {r['acc_a']} vs {r['acc_b']} diff {r['diff_a_minus_b']} p={r['p_exact_two_sided']}")
if __name__ == "__main__": main()
