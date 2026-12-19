#!/usr/bin/env python3
"""Local CPU aggregation for Long-Video Teacher Lab experiment outputs.

Reads results/raw/*.json (downloaded from Colab), writes:
  results/eval_predictions.jsonl          (combined per-question predictions)
  results/ablation_overall.csv
  results/ablation_by_bucket.csv
  results/ablation_by_ability.csv
  results/model_comparison.csv
  results/dev_narrative_results.csv
  results/event_conversion_metrics.json
  results/event_qa_results.csv
  results/summary_metrics.json
No fabrication: only files actually present are aggregated; missing parts are skipped.
"""
import argparse
import csv
import json
import math
from collections import Counter, defaultdict
from pathlib import Path


def wilson(k, n, z=1.96):
    if n == 0:
        return (None, None)
    p = k / n
    den = 1 + z * z / n
    centre = (p + z * z / (2 * n)) / den
    half = z * math.sqrt((p * (1 - p) + z * z / (4 * n)) / n) / den
    return round(max(0.0, centre - half), 4), round(min(1.0, centre + half), 4)


def median(xs):
    xs = [x for x in xs if isinstance(x, (int, float))]
    if not xs:
        return None
    xs = sorted(xs)
    n = len(xs)
    return round(xs[n // 2] if n % 2 else 0.5 * (xs[n // 2 - 1] + xs[n // 2]), 3)


def mean(xs):
    xs = [x for x in xs if isinstance(x, (int, float))]
    return round(sum(xs) / len(xs), 3) if xs else None


def agg_group(preds):
    n = len(preds)
    k = sum(1 for p in preds if p.get("correct"))
    inv = sum(1 for p in preds if p.get("parsed_index") is None)
    lo, hi = wilson(k, n)
    return {
        "n": n, "correct": k, "accuracy": round(k / max(1, n), 4), "wilson_low": lo, "wilson_high": hi,
        "invalid": inv, "invalid_rate": round(inv / max(1, n), 4),
        "mean_input_tokens": mean([p.get("input_tokens") for p in preds]),
        "mean_visual_tokens": mean([p.get("visual_tokens") for p in preds]),
        "mean_prompt_chars": mean([p.get("prompt_text_chars") for p in preds]),
        "mean_latency_s": mean([p.get("latency_s") for p in preds]),
        "median_latency_s": median([p.get("latency_s") for p in preds]),
        "mean_vram_gb": mean([p.get("vram_max_alloc_gb") for p in preds]),
    }


def write_csv(path, rows, fieldnames=None):
    if not rows:
        return
    fieldnames = fieldnames or list(rows[0].keys())
    with open(path, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fieldnames, extrasaction="ignore")
        w.writeheader()
        for r in rows:
            w.writerow(r)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--raw-dir", default="results/raw")
    ap.add_argument("--results-dir", default="results")
    args = ap.parse_args()
    raw_dir = Path(args.raw_dir)
    res_dir = Path(args.results_dir)
    res_dir.mkdir(parents=True, exist_ok=True)
    summary = {"schema": "engawa-long-video-summary-metrics-v1", "eval_jobs": [], "event_qa_jobs": []}

    # ---------- VLM evaluations ----------
    eval_files = sorted(raw_dir.glob("eval_*.json"))
    all_preds = []
    for fp in eval_files:
        d = json.loads(fp.read_text(encoding="utf-8-sig"))
        job = d.get("job", {})
        model_tag = job.get("model") or d.get("model", {}).get("tag")
        model_meta = d.get("model", {})
        preds = d.get("predictions", [])
        summary["eval_jobs"].append({
            "file": fp.name, "job_id": job.get("job_id"), "model": model_tag,
            "hf_id": model_meta.get("hf_id"), "params_b": model_meta.get("params_b"),
            "quant": job.get("quant"), "gpu_name": d.get("gpu_name"), "load_time_s": d.get("load_time_s"),
            "conditions": job.get("conditions"), "datasets": job.get("datasets"),
            "n_predictions": len(preds), "model_extra": d.get("model_extra"),
        })
        for p in preds:
            q = dict(p)
            q["model"] = model_tag
            q["hf_id"] = model_meta.get("hf_id")
            q["quant"] = job.get("quant")
            all_preds.append(q)
    with open(res_dir / "eval_predictions.jsonl", "w", encoding="utf-8", newline="\n") as f:
        for p in all_preds:
            f.write(json.dumps(p, ensure_ascii=False) + "\n")
    summary["n_eval_predictions"] = len(all_preds)

    # ablation overall / by bucket / by ability (public datasets only)
    pub = [p for p in all_preds if p.get("dataset") in ("lvb", "vmme")]
    groups = defaultdict(list)
    for p in pub:
        groups[(p["model"], p["dataset"], p["condition"])].append(p)
    overall_rows, bucket_rows, ability_rows, category_rows = [], [], [], []
    summary["ablation"] = {}
    for (model, ds, cond), ps in sorted(groups.items()):
        a = agg_group(ps)
        row = {"model": model, "dataset": ds, "condition": cond, **a}
        overall_rows.append(row)
        summary["ablation"].setdefault(model, {}).setdefault(ds, {})[cond] = a
        for dim, out_rows, keyf in (("bucket", bucket_rows, lambda p: p.get("bucket")),
                                    ("ability", ability_rows, lambda p: p.get("ability_proxy")),
                                    ("category", category_rows, lambda p: p.get("question_category"))):
            sub = defaultdict(list)
            for p in ps:
                sub[keyf(p)].append(p)
            for val, sps in sorted(sub.items(), key=lambda kv: str(kv[0])):
                out_rows.append({"model": model, "dataset": ds, "condition": cond, dim: val, **agg_group(sps)})
    write_csv(res_dir / "ablation_overall.csv", overall_rows)
    write_csv(res_dir / "ablation_by_bucket.csv", bucket_rows)
    write_csv(res_dir / "ablation_by_ability.csv", ability_rows)
    write_csv(res_dir / "ablation_by_category.csv", category_rows)

    # model comparison: all public rows at full condition + any model/dataset full-like condition
    full_rows = [r for r in overall_rows if r["condition"] in ("frames64_full", "frames32_full")]
    write_csv(res_dir / "MODEL_COMPARISON.csv", full_rows)
    # also per-bucket for full conditions
    full_buckets = [r for r in bucket_rows if r["condition"] in ("frames64_full", "frames32_full")]
    write_csv(res_dir / "MODEL_COMPARISON_BY_BUCKET.csv", full_buckets)

    # dev narrative results
    dev = [p for p in all_preds if p.get("dataset") == "dev"]
    dev_rows = []
    dgroups = defaultdict(list)
    for p in dev:
        dgroups[(p["model"], p["condition"])].append(p)
    for (model, cond), ps in sorted(dgroups.items()):
        dev_rows.append({"model": model, "condition": cond, "group": "all", "value": "all", **agg_group(ps)})
        sub = defaultdict(list)
        for p in ps:
            sub[p.get("ability_proxy")].append(p)
        for val, sps in sorted(sub.items()):
            dev_rows.append({"model": model, "condition": cond, "group": "ability", "value": val, **agg_group(sps)})
        sub2 = defaultdict(list)
        for p in ps:
            sub2[p.get("bucket")].append(p)
        for val, sps in sorted(sub2.items()):
            dev_rows.append({"model": model, "condition": cond, "group": "bucket", "value": val, **agg_group(sps)})
    write_csv(res_dir / "dev_narrative_results.csv", dev_rows)
    summary["dev_narrative"] = {
        f"{r['model']}|{r['condition']}|{r['group']}={r['value']}": {k: r[k] for k in ("n", "correct", "accuracy", "wilson_low", "wilson_high", "mean_latency_s")}
        for r in dev_rows
    }

    # ---------- Event conversion ----------
    conv_files = sorted(raw_dir.glob("conversion_summary.json"))
    if conv_files:
        conv = json.loads(conv_files[0].read_text(encoding="utf-8-sig"))
        (res_dir / "event_conversion_metrics.json").write_text(json.dumps(conv, ensure_ascii=False, indent=2), encoding="utf-8")
        rows = []
        for it in conv.get("items", []):
            rows.append({k: it.get(k) for k in ("video_id", "dataset", "bucket", "mode", "duration_s", "raw_chars", "parsed_events_raw", "invalid_events", "duplicate_removed", "valid_events", "schema_valid", "common_projection_valid", "events_per_min", "n_entities", "narrative_jsonl_bytes", "narrative_zlib_bytes", "compact_tsv_bytes", "raw_chars_per_event", "event_text_chars_per_event", "conversion_ms")})
        write_csv(res_dir / "event_conversion_summary.csv", rows)
        summary["event_conversion"] = {k: conv.get(k) for k in ("n_items", "total_valid_events", "total_parsed_events", "all_schema_valid", "all_common_projection_valid")}
    # validation extras if present (jsonschema results)
    val_file = raw_dir / "jsonschema_validation.json"
    if val_file.exists():
        summary["jsonschema_validation"] = json.loads(val_file.read_text(encoding="utf-8-sig"))
    java_file = raw_dir / "event_lite_java_benchmark.json"
    if java_file.exists():
        summary["event_lite_java"] = json.loads(java_file.read_text(encoding="utf-8-sig"))

    # ---------- Event QA ----------
    qa_files = sorted(raw_dir.glob("eventqa_*.json"))
    qa_rows = []
    for fp in qa_files:
        d = json.loads(fp.read_text(encoding="utf-8-sig"))
        summary["event_qa_jobs"].append({"file": fp.name, "job_id": d.get("job_id"), "model": d.get("model"), "n_predictions": len(d.get("predictions", []))})
        groups2 = defaultdict(list)
        for p in d.get("predictions", []):
            groups2[(p["context_kind"], p.get("dataset"), p.get("bucket"))].append(p)
            groups2[(p["context_kind"], "ALL", "ALL")].append(p)
        for (kind, ds, bucket), ps in sorted(groups2.items(), key=lambda kv: str(kv[0])):
            qa_rows.append({"context_kind": kind, "dataset": ds, "bucket": bucket, **agg_group(ps)})
    write_csv(res_dir / "EVENT_QA_RESULTS.csv", qa_rows)
    summary["event_qa"] = {f"{r['context_kind']}|{r['dataset']}|{r['bucket']}": {k: r[k] for k in ("n", "correct", "accuracy", "wilson_low", "wilson_high", "mean_input_tokens", "mean_latency_s")} for r in qa_rows}

    # local coverage summary from prepare_event_qa
    cov = sorted(raw_dir.glob("event_qa_prep_summary*.json"))
    if cov:
        summary["event_qa_local_coverage"] = json.loads(cov[0].read_text(encoding="utf-8-sig"))

    (res_dir / "summary_metrics.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"n_eval_predictions": len(all_preds), "ablation_rows": len(overall_rows), "dev_rows": len(dev_rows),
                      "event_qa_jobs": len(qa_files), "eval_jobs": len(eval_files)}, ensure_ascii=False))


if __name__ == "__main__":
    main()
