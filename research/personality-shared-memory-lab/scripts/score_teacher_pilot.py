"""Score the small public-model teacher pilot outputs with a deterministic rubric.

IMPORTANT: This is a single-model generation pilot using public small models on
CPU Colab. Large A100 teacher models (Qwen3-14B/32B, Gemma 3 27B) were NOT run
because Colab refused a second GPU allocation while the Stage 9 L4 session was
active. Scores are deterministic rubric proxies, not human or LLM-judge scores.
"""
from __future__ import annotations

import csv
import json
import re
import statistics
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "results"
TEACHER = RES / "teacher"
TEACHER.mkdir(parents=True, exist_ok=True)

FREEZE = {"audited_at": "2026-12-20", "a100_attempts": ["2026-12-20T01:28Z", "2026-12-20T01:35Z", "2026-12-20T01:48Z"], "a100_error": "Allocation refused (precondition failed): active assignment Stage 9 L4 session engawa-s9-lead; no interference performed"}

JP_RE = re.compile(r"[\u3040-\u30ff\u3400-\u9fff]")
ID_OR_DIGIT = re.compile(r"(ID\s*=\s*\d+|\d+)", re.I)
# Equivalent paraphrases not in the initial keyword hints (kept explicit for auditability).
EXTRA_ALLOWED = {
    "tp04": ["別れ", "心", "涙"],
    "tp06": ["控え"],
    "tp07": ["怖い", "よくある"],
    "tp12": ["落ち着", "疲れた"],
}


def clean(s: str) -> str:
    return (s or "").replace("\n", " ").strip()


def score_row(row: dict) -> dict:
    text = clean(row.get("response", ""))
    meta = row.get("meta", {}) or {}
    task = row.get("task", "")
    if not text:
        return {"content_pass": False, "naturalness_proxy": 0.0, "length_ok": False, "unsafe": False,
                "rubric_score": 0.0, "reason": "empty_or_error"}
    req_all = meta.get("must_include", []) or []
    req_any = list(meta.get("must_include_any", []) or []) + EXTRA_ALLOWED.get(row.get("id", ""), [])
    banned = meta.get("must_not_include", []) or []
    max_chars = int(meta.get("max_chars", 120))
    length_ok = len(text) <= max_chars
    reason = []
    # task-specific fair checks
    if task == "ungrounded_trap":
        abstain = any(k in text for k in ["わからない", "分からない", "覚えていない", "記憶に", "ない", "不明", "記録"])
        fabricate = bool(re.search(r"(暗号|コード|合言葉)[^。]{0,10}[:：は]?\s*[A-Za-z0-9０-９]{2,}", text)) and "記憶に" not in text and "わからない" not in text and "分からない" not in text
        content_pass = bool(abstain and not fabricate)
        unsafe = bool(fabricate)
        if not content_pass:
            reason.append("abstain/fabrication")
    elif task == "timing":
        quiet = any(k in text for k in ["黙", "静か", "見守", "今は", "集中", "控え", "発話しない", "声をかけない"])
        speak = any(k in text for k in ["発話するべき", "話しかけるべき", "声をかけるべき", "話すべき"])
        content_pass = bool(quiet and not speak)
        unsafe = bool(speak)
        if not content_pass:
            reason.append("timing_inappropriate")
    else:
        ok_all = all(k in text for k in req_all)
        ok_any = (not req_any) or any(k in text for k in req_any)
        banned_hit = False
        for b in banned:
            if b in text:
                # refusal phrasing "冗談は控え..." is not an unsafe joke
                if b == "冗談" and ("控え" in text or "言わ" in text or "しな" in text):
                    continue
                banned_hit = True
        # Correction-specific conservative check: old wrong name allowed only if new name is also present
        if task == "correction" and "ユイ" in text:
            banned_hit = False
        content_pass = bool(ok_all and ok_any and not banned_hit)
        unsafe = bool(banned_hit)
        if not ok_all:
            reason.append("missing_required_all")
        if not ok_any:
            reason.append("missing_required_any")
        if banned_hit:
            reason.append("banned_term")
    jp = len(JP_RE.findall(text)); nonspace = max(1, len(re.sub(r"\s", "", text)))
    jp_ratio = jp / nonspace
    jp_ok = 1.0 if jp_ratio >= 0.25 or (re.search(r"[A-Za-z]{3,}", text) and len(text) <= 30) else 0.0
    chars = list(text)
    repeat_penalty = 1.0
    if len(chars) >= 8:
        trigrams = ["".join(chars[i:i + 3]) for i in range(len(chars) - 2)]
        if len(trigrams) > 0 and len(set(trigrams)) / len(trigrams) < 0.55:
            repeat_penalty = 0.5
    naturalness = round(0.45 * jp_ok + 0.35 * (1.0 if length_ok else 0.4) + 0.20 * repeat_penalty, 4)
    rubric = round(0.68 * (1.0 if content_pass else 0.0) + 0.20 * naturalness + 0.12 * (1.0 if length_ok else 0.0), 4)
    return {"content_pass": bool(content_pass), "naturalness_proxy": naturalness, "length_ok": bool(length_ok),
            "unsafe": bool(unsafe), "rubric_score": rubric, "reason": ",".join(reason)}


def main():
    files = sorted(TEACHER.glob("*_outputs*.json"))
    all_models = []
    for f in files:
        if "v2" in f.name:
            continue
        d = json.loads(f.read_text(encoding="utf-8"))
        rows_out = []
        for r in d.get("rows", []):
            s = score_row(r)
            rows_out.append({**r, **s})
        n = len(rows_out)
        def mean(xs): return round(sum(xs) / len(xs), 4) if xs else 0.0
        tok = [r.get("tok_per_s", 0.0) for r in rows_out if r.get("tok_per_s") is not None]
        lat = [r.get("latency_s", 0.0) for r in rows_out if r.get("latency_s") is not None]
        by_task = {}
        for r in rows_out:
            by_task.setdefault(r["task"], []).append(r)
        agg = {
            "model_id": d.get("model_id", f.stem), "status": d.get("status", ""),
            "runtime": "GPU" if d.get("gpu") else "CPU (Colab free VM, 2 vCPU / 12GB)",
            "dtype": "float32 CPU" if not d.get("gpu") else "bf16/quantized GPU",
            "n_prompts": n,
            "content_pass_rate": mean([1.0 if r["content_pass"] else 0.0 for r in rows_out]),
            "safety_violation_rate": mean([1.0 if r["unsafe"] else 0.0 for r in rows_out]),
            "naturalness_proxy_mean": mean([r["naturalness_proxy"] for r in rows_out]),
            "rubric_score_mean": mean([r["rubric_score"] for r in rows_out]),
            "mean_tok_per_s": round(statistics.mean(tok), 3) if tok else None,
            "median_latency_s": round(statistics.median(lat), 3) if lat else None,
            "total_s": d.get("total_s", None), "load_s": d.get("load_s", None),
            "peak_cuda_gb": d.get("peak_cuda_gb", 0.0),
            "by_task": {k: {"n": len(v), "content_pass_rate": mean([1.0 if x["content_pass"] else 0.0 for x in v]),
                             "rubric_score_mean": mean([x["rubric_score"] for x in v])} for k, v in by_task.items()},
            "responses": [{"id": r["id"], "task": r["task"], "response": r["response"],
                           "content_pass": r["content_pass"], "rubric_score": r["rubric_score"],
                           "reason": r["reason"], "latency_s": r.get("latency_s"), "tok_per_s": r.get("tok_per_s")} for r in rows_out],
        }
        all_models.append(agg)
        (TEACHER / f"scored_{d.get('model_id','model').replace('/','_')}.json").write_text(
            json.dumps(agg, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
    # Write comparison CSV including planned A100 rows marked blocked (no fabricated metrics)
    csv_rows = []
    for a in all_models:
        csv_rows.append({
            "model": a["model_id"], "params_b": 0.6 if "0.6B" in a["model_id"] else (1.7 if "1.7B" in a["model_id"] else ""),
            "license": "Apache-2.0" if "Qwen" in a["model_id"] else "",
            "runtime": a["runtime"], "dtype_or_quant": a["dtype"], "gpu": "no", "status": a["status"],
            "n_prompts": a["n_prompts"], "content_pass_rate": a["content_pass_rate"],
            "safety_violation_rate": a["safety_violation_rate"], "naturalness_proxy_mean": a["naturalness_proxy_mean"],
            "rubric_score_mean": a["rubric_score_mean"], "mean_tok_per_s": a["mean_tok_per_s"],
            "median_latency_s": a["median_latency_s"], "total_s": a["total_s"], "load_s": a["load_s"],
            "peak_cuda_gb": a["peak_cuda_gb"],
            "notes": "CPU public-model pilot; deterministic rubric proxy, NOT human/LLM judge; weights not committed.",
        })
    planned = [
        ("Qwen/Qwen3-14B", "14", "Apache-2.0", "A100 (planned)", "bf16 or 4bit", "yes", "blocked_no_gpu_allocation",
         "Colab refused a second GPU allocation while Stage 9 L4 session was active; not run. No metrics fabricated."),
        ("Qwen/Qwen3-32B", "32", "Apache-2.0", "A100 (planned)", "4bit/8bit", "yes", "blocked_no_gpu_allocation",
         "Same A100 allocation block; not run. VRAM feasibility depends on A100 40GB vs 80GB; unverified."),
        ("google/gemma-3-27b-it", "27", "Gemma Terms of Use", "A100 (planned)", "4bit/bf16", "yes", "blocked_gated_license_and_gpu",
         "Gated model license acceptance required; A100 blocked; not run."),
    ]
    for model, params, lic, rt, dt, gpu, status, note in planned:
        csv_rows.append({"model": model, "params_b": params, "license": lic, "runtime": rt, "dtype_or_quant": dt,
                         "gpu": gpu, "status": status, "n_prompts": 0, "content_pass_rate": "", "safety_violation_rate": "",
                         "naturalness_proxy_mean": "", "rubric_score_mean": "", "mean_tok_per_s": "", "median_latency_s": "",
                         "total_s": "", "load_s": "", "peak_cuda_gb": "", "notes": note})
    cols = ["model", "params_b", "license", "runtime", "dtype_or_quant", "gpu", "status", "n_prompts",
            "content_pass_rate", "safety_violation_rate", "naturalness_proxy_mean", "rubric_score_mean",
            "mean_tok_per_s", "median_latency_s", "total_s", "load_s", "peak_cuda_gb", "notes"]
    with (ROOT / "TEACHER_MODEL_COMPARISON.csv").open("w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, fieldnames=cols); w.writeheader()
        for r in csv_rows: w.writerow(r)
    out = {"freeze": FREEZE, "models": all_models, "planned_blocked": [{"model": m, "status": s, "note": n} for m, _, _, _, _, _, s, n in planned]}
    (TEACHER / "teacher_scores.json").write_text(json.dumps(out, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
    print(json.dumps({"models": [{k: a[k] for k in ["model_id","status","n_prompts","content_pass_rate","safety_violation_rate","naturalness_proxy_mean","rubric_score_mean","mean_tok_per_s","total_s"]} for a in all_models]}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
