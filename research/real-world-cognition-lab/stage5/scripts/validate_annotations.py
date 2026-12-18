"""Lightweight human-annotation review validator for Stage-5 mini-GT template.
Usage: python validate_annotations.py [annotations_review_template.csv]
Checks required columns, valid film keys, media_ms, and human_verified consistency.
Does NOT modify the file; prints summary counts (currently human verification should be 0)."""
from __future__ import annotations
import csv, json, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE5 = HERE.parents[0]
R = STAGE5 / "results"


def main():
    path = Path(sys.argv[1]) if len(sys.argv) > 1 else R / "annotations_review_template.csv"
    rows = list(csv.DictReader(path.open(encoding="utf-8-sig")))
    media = json.loads((R / "media_info.json").read_text(encoding="utf-8")) if (R / "media_info.json").exists() else {"films": {}}
    req = ["film", "media_ms", "type", "machine_label", "human_label", "human_verified", "reviewer", "notes"]
    errors = []; verified = 0; by_type = {}
    for i, r in enumerate(rows, 2):
        for c in req:
            if c not in r: errors.append(f"row {i}: missing {c}")
        if r.get("film") not in ("bbb", "tos", "ed"): errors.append(f"row {i}: bad film {r.get('film')}")
        try:
            ms = int(r.get("media_ms", ""))
            dur_ms = media["films"].get(r.get("film"), {}).get("duration_s", 1e9) * 1000
            if ms < 0 or ms > dur_ms + 1000: errors.append(f"row {i}: media_ms out of range")
        except Exception: errors.append(f"row {i}: media_ms not int")
        hv = (r.get("human_verified") or "").strip().lower()
        if hv not in ("yes", "no", ""): errors.append(f"row {i}: human_verified must be yes/no")
        if hv == "yes":
            if not (r.get("human_label") or "").strip(): errors.append(f"row {i}: verified row missing human_label")
            if not (r.get("reviewer") or "").strip(): errors.append(f"row {i}: verified row missing reviewer")
            verified += 1
        by_type[r.get("type", "?")] = by_type.get(r.get("type", "?"), 0) + 1
    print(json.dumps({"file": str(path), "n_rows": len(rows), "human_verified_rows": verified, "by_type": by_type, "errors": errors[:20], "n_errors": len(errors)}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
