#!/usr/bin/env python3
"""External JSON Schema validation for converted event fixtures.

Validates:
  *.narrative.jsonl against data/narrative_event_schema.json (Draft 2020-12)
  *.common.jsonl    against stage6 EVENT_SCHEMA.json (Engawa Common Event v1, Draft 2020-12)
Usage (local CPU via uv):
  uv run --with jsonschema python scripts/validate_events.py --conv-dir event_fixtures \
      --narrative-schema data/narrative_event_schema.json \
      --common-schema ../real-world-cognition-lab/stage6/EVENT_SCHEMA.json \
      --out results/raw/jsonschema_validation.json
"""
import argparse
import json
from pathlib import Path


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--conv-dir", required=True)
    ap.add_argument("--narrative-schema", required=True)
    ap.add_argument("--common-schema", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    import jsonschema
    from jsonschema import Draft202012Validator
    narr_schema = json.loads(Path(args.narrative_schema).read_text(encoding="utf-8"))
    common_schema = json.loads(Path(args.common_schema).read_text(encoding="utf-8"))
    nv = Draft202012Validator(narr_schema)
    cv = Draft202012Validator(common_schema)
    # schema self-check
    Draft202012Validator.check_schema(narr_schema)
    Draft202012Validator.check_schema(common_schema)
    out = {
        "schema": "engawa-long-video-jsonschema-validation-v1",
        "validator": f"jsonschema {getattr(jsonschema, '__version__', '?')} Draft202012Validator",
        "narrative_schema": str(args.narrative_schema),
        "common_schema": str(args.common_schema),
        "files": [],
        "totals": {},
    }
    conv_dir = Path(args.conv_dir)
    narr_files = sorted(conv_dir.glob("*.narrative.jsonl"))
    common_files = sorted(conv_dir.glob("*.common.jsonl"))
    totals = {"narrative": {"files": 0, "events": 0, "valid": 0, "invalid": 0},
              "common": {"files": 0, "events": 0, "valid": 0, "invalid": 0}}
    for kind, files, validator in (("narrative", narr_files, nv), ("common", common_files, cv)):
        for fp in files:
            n = 0
            valid = 0
            errors = []
            for i, line in enumerate(fp.read_text(encoding="utf-8").splitlines(), 1):
                if not line.strip():
                    continue
                n += 1
                try:
                    obj = json.loads(line)
                except Exception as e:
                    errors.append({"line": i, "error": f"parse:{e}"})
                    continue
                errs = sorted(validator.iter_errors(obj), key=lambda e: list(e.path))
                if errs:
                    if len(errors) < 5:
                        for e in errs[:3]:
                            errors.append({"line": i, "path": "/".join(str(x) for x in e.path), "error": e.message[:200]})
                else:
                    valid += 1
            out["files"].append({"file": fp.name, "kind": kind, "events": n, "valid": valid, "invalid": n - valid, "error_samples": errors[:6]})
            totals[kind]["files"] += 1
            totals[kind]["events"] += n
            totals[kind]["valid"] += valid
            totals[kind]["invalid"] += n - valid
    out["totals"] = totals
    out["all_valid"] = all(t["invalid"] == 0 for t in totals.values()) and totals["narrative"]["events"] > 0 and totals["common"]["events"] > 0
    Path(args.out).parent.mkdir(parents=True, exist_ok=True)
    Path(args.out).write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"totals": totals, "all_valid": out["all_valid"]}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
