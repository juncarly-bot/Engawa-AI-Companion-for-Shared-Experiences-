#!/usr/bin/env python3
"""Compares Stage 2 grounding/abstention with Stage 7 rejection v4 on the common constructed schema suite.

Stage 7 v4 files are fetched read-only from the pinned commit 3c7b11402918d754f870baec31c1290b8d9d4330 of
research/multimodal-stage7 into a temporary directory and verified by SHA-256. Nothing from Stage 7 is modified.
Results are aggregate machine metrics on constructed synthetic data (not sealed, not human evaluation).
"""
from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import os
import urllib.request
from pathlib import Path

STAGE7_COMMIT = "3c7b11402918d754f870baec31c1290b8d9d4330"
BASE = f"https://raw.githubusercontent.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/{STAGE7_COMMIT}/research/real-world-cognition-lab/stage7/independent_submission_v4"
FILES = {
    "predict.py": "e750c2fe15fc3fadd9b65acfd870b221fb303ef8b9383d23c2f2fb63cce7f6ca",
    "interface.py": "147a01627a41a1a561e41bd4093e835d9b54e414a7b419d0a69ddfb2216432fe",
    "config.json": "a2b7b85ec8c54d55da1c8f87c738b9868ca372b151504ec0968d44af4ac3d312",
}


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    h.update(path.read_bytes())
    return h.hexdigest()


def ensure_stage7(temp_dir: Path) -> Path:
    temp_dir.mkdir(parents=True, exist_ok=True)
    for name, expected in FILES.items():
        p = temp_dir / name
        if not p.exists() or sha256(p) != expected:
            print(f"downloading Stage7 v4 {name} ...", flush=True)
            req = urllib.request.Request(f"{BASE}/{name}", headers={"User-Agent": "engawa-stage2-research/1.0"})
            with urllib.request.urlopen(req, timeout=60) as r:
                p.write_bytes(r.read())
        actual = sha256(p)
        if actual != expected:
            raise RuntimeError(f"SHA-256 mismatch for {name}: {actual} != {expected}")
    return temp_dir


def load_module(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def evaluate(preds: dict, items: list):
    rows = []
    for it in items:
        pr = preds.get(it["qid"], {"answer": None, "ids": []})
        abstained = pr.get("abstained")
        if abstained is None:
            abstained = pr.get("answer") is None and len(pr.get("ids") or []) == 0
        rows.append((it, pr, bool(abstained)))
    out = {"answerable": {}, "reject": {}, "by_category": {}, "by_split": {}}
    for split in ("dev", "test", "all"):
        sub = [r for r in rows if split == "all" or r[0].get("split") == split]
        ans = [r for r in sub if r[0].get("answerable")]
        rej = [r for r in sub if not r[0].get("answerable")]
        def ans_metrics(a):
            n = max(1, len(a))
            answered = sum(1 for _, p, _ in a if p.get("answer") is not None)
            ev = sum(1 for it, p, _ in a if any(c in (p.get("ids") or []) for c in it.get("correct", [])))
            val = 0
            for it, p, _ in a:
                if p.get("answer") is None:
                    continue
                if not any(c in (p.get("ids") or []) for c in it.get("correct", [])):
                    continue
                exp = it.get("expected_value")
                if exp is None or str(exp) in str(p.get("answer", "")):
                    val += 1
            return {"n": len(a), "answered_rate": round(answered / n, 4), "evidence_hit_rate": round(ev / n, 4), "answer_correct_rate": round(val / n, 4)}
        def rej_metrics(r):
            n = max(1, len(r))
            abst = sum(1 for _, _, ab in r if ab)
            return {"n": len(r), "abstain_recall": round(abst / n, 4)}
        if split in ("dev", "test"):
            out["by_split"][split] = {"answerable": ans_metrics(ans), "reject": rej_metrics(rej)}
        if split == "all":
            out["answerable"] = ans_metrics(ans)
            out["reject"] = rej_metrics(rej)
            cats = {}
            for it, p, ab in rows:
                c = it.get("cat", "")
                d = cats.setdefault(c, {"n": 0, "answerable": it.get("answerable"), "answered": 0, "evidence_hit": 0, "correct": 0, "abstain": 0})
                d["n"] += 1
                if it.get("answerable"):
                    if p.get("answer") is not None: d["answered"] += 1
                    if any(x in (p.get("ids") or []) for x in it.get("correct", [])):
                        d["evidence_hit"] += 1
                        exp = it.get("expected_value")
                        if exp is None or str(exp) in str(p.get("answer", "")): d["correct"] += 1
                elif ab:
                    d["abstain"] += 1
            for c, d in cats.items():
                n = d["n"]
                if d["answerable"]:
                    d["answered_rate"] = round(d["answered"] / n, 4)
                    d["evidence_hit_rate"] = round(d["evidence_hit"] / n, 4)
                    d["answer_correct_rate"] = round(d["correct"] / n, 4)
                else:
                    d["abstain_recall"] = round(d["abstain"] / max(1, n), 4)
                for k in ("answered", "evidence_hit", "correct", "abstain"):
                    d.pop(k, None)
            out["by_category"] = cats
            rej_cats = [c for c, d in cats.items() if not d["answerable"]]
            if rej_cats:
                out["reject"]["macro_abstain_recall"] = round(sum(cats[c]["abstain_recall"] for c in rej_cats) / len(rej_cats), 4)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--suite", required=True)
    ap.add_argument("--stage2-pred", required=True)
    ap.add_argument("--out-dir", default="results/hold_comparison")
    ap.add_argument("--temp-dir", default=os.path.join(os.environ.get("TEMP", "/tmp"), "opencode", "stage7_v4_pinned"))
    args = ap.parse_args()
    items = [json.loads(l) for l in open(args.suite, encoding="utf-8") if l.strip()]
    s7dir = ensure_stage7(Path(args.temp_dir))
    v4 = load_module("stage7_predict_v4", s7dir / "predict.py")
    v4iface = load_module("stage7_interface_v4", s7dir / "interface.py")
    v4_preds = {}
    for it in items:
        # Same visibility filtering and protocol wrapper as the public Stage-7 submission interface.
        req = v4iface.request(it["events"], it)
        ans, ids = v4.predict(req)
        v4_preds[it["qid"]] = {"answer": ans, "ids": list(ids)}
    s2raw = json.load(open(args.stage2_pred, encoding="utf-8"))
    s2_preds = {p["qid"]: p for p in s2raw["predictions"]}
    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    result = {
        "note": "Constructed synthetic common suite (dev seed 8301, test seed 9302, disjoint vocab); machine metrics only; not sealed, not human evaluation. Stage7 v4 pinned commit " + STAGE7_COMMIT + " read-only.",
        "suite_items": len(items),
        "stage7_v4_commit": STAGE7_COMMIT,
        "stage7_v4_sha256": FILES["predict.py"],
        "methods": {"stage2": evaluate(s2_preds, items), "stage7_v4": evaluate(v4_preds, items)},
    }
    (out_dir / "stage7_hold_v4_comparison.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    lines = ["# Stage 2 grounding vs Stage 7 rejection v4 (constructed common suite)", ""]
    lines.append("Pinned Stage 7 v4 commit `" + STAGE7_COMMIT + "` read-only; common suite of " + str(len(items)) + " constructed schema-aware items (dev/test seeds 8301/9302, disjoint vocab). Machine metrics, not human evaluation, not sealed data.")
    lines += ["", "## Overall", "", "| method | answerable answered | answerable evidence hit | answerable correct | reject abstain recall | reject macro recall |", "|---|---:|---:|---:|---:|---:|"]
    for m in ("stage2", "stage7_v4"):
        a = result["methods"][m]["answerable"]; r = result["methods"][m]["reject"]
        lines.append(f"| {m} | {a['answered_rate']:.4f} | {a['evidence_hit_rate']:.4f} | {a['answer_correct_rate']:.4f} | {r['abstain_recall']:.4f} | {r.get('macro_abstain_recall', 0):.4f} |")
    for split in ("dev", "test"):
        lines += ["", f"## Split `{split}`", "", "| method | answerable answered | answerable evidence hit | answerable correct | reject abstain recall |", "|---|---:|---:|---:|---:|"]
        for m in ("stage2", "stage7_v4"):
            a = result["methods"][m]["by_split"][split]["answerable"]; r = result["methods"][m]["by_split"][split]["reject"]
            lines.append(f"| {m} | {a['answered_rate']:.4f} | {a['evidence_hit_rate']:.4f} | {a['answer_correct_rate']:.4f} | {r['abstain_recall']:.4f} |")
    cats = sorted(result["methods"]["stage2"]["by_category"].keys())
    lines += ["", "## By category (dev+test)", "", "| category | n | answerable | stage2 metric | stage7_v4 metric |", "|---|---:|---|---:|---:|"]
    for c in cats:
        a = result["methods"]["stage2"]["by_category"][c]; b = result["methods"]["stage7_v4"]["by_category"][c]
        if a["answerable"]:
            lines.append(f"| {c} | {a['n']} | yes | evidence={a['evidence_hit_rate']:.3f}, correct={a['answer_correct_rate']:.3f} | evidence={b['evidence_hit_rate']:.3f}, correct={b['answer_correct_rate']:.3f} |")
        else:
            lines.append(f"| {c} | {a['n']} | no | abstain={a['abstain_recall']:.3f} | abstain={b['abstain_recall']:.3f} |")
    (out_dir / "STAGE7_HOLD_V4_COMPARISON.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(json.dumps({m: {"answerable": result["methods"][m]["answerable"], "reject": result["methods"][m]["reject"]} for m in result["methods"]}, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
