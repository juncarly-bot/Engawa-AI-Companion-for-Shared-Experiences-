#!/usr/bin/env python3
"""Compiles the JDK-only Java core, runs TestSuite, runs the Python/Java parity check and writes reports."""
from __future__ import annotations

import glob
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
JAVA = ROOT / "java"
RESULTS = ROOT / "results"


def decode(b: bytes) -> str:
    for enc in ("utf-8", "cp932", "latin-1"):
        try:
            return b.decode(enc)
        except Exception:
            continue
    return repr(b)


def main() -> int:
    work = Path(tempfile.gettempdir()) / "opencode" / "dwb-java-classes"
    work.mkdir(parents=True, exist_ok=True)
    src = sorted(glob.glob(str(JAVA / "src" / "dev" / "engawa" / "world" / "*.java")))
    tests = sorted(glob.glob(str(JAVA / "test" / "dev" / "engawa" / "world" / "*.java")))
    # Normalise Java sources to UTF-8 without BOM and LF line endings for byte-stable hashes.
    for f in src + tests:
        b = Path(f).read_bytes()
        if b.startswith(b"\xef\xbb\xbf"):
            b = b[3:]
        b = b.replace(b"\r\n", b"\n")
        Path(f).write_bytes(b)
    r = subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(work)] + src + tests, capture_output=True)
    compile_out = decode(r.stdout) + decode(r.stderr)
    compile_ok = r.returncode == 0
    print("javac rc", r.returncode)
    if not compile_ok:
        print(compile_out[-4000:])
    tests_report = {"compiled": compile_ok, "suite": {"passed": 0, "failed": 0, "ok": False}, "parity": {"ok": False}}
    if compile_ok:
        r2 = subprocess.run(["java", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-cp", str(work), "dev.engawa.world.TestSuite"], capture_output=True)
        out = decode(r2.stdout) + decode(r2.stderr)
        lines = [l.strip() for l in out.splitlines() if l.strip()]
        passed = sum(1 for l in lines if l.startswith("PASS "))
        failed = sum(1 for l in lines if l.startswith("FAIL "))
        summary = next((l for l in lines if l.startswith("JAVA_TEST_SUMMARY")), "")
        tests_report["suite"] = {"passed": passed, "failed": failed, "ok": r2.returncode == 0 and failed == 0, "summary": summary,
                                 "failures": [l for l in lines if l.startswith("FAIL ")]}
        print(summary or out[-1000:])
        # ---- parity ----
        sys.path.insert(0, str(ROOT / "scripts"))
        import export_parity_case
        export_parity_case.main()
        java_out = work / "parity_java.json"
        r3 = subprocess.run(["java", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-cp", str(work), "dev.engawa.world.ParityCheck",
                             str(ROOT / "data" / "parity_case.json"), str(java_out)], capture_output=True)
        exp = json.loads((RESULTS / "parity_expected.json").read_text(encoding="utf-8"))
        act = json.loads(java_out.read_text(encoding="utf-8")) if java_out.exists() else {}
        checks = []
        # beliefs
        b_ok = len(exp["belief_probes"]) == len(act.get("belief_probes", []))
        belief_diffs = []
        for e, a in zip(exp["belief_probes"], act.get("belief_probes", [])):
            same = (e["variable"] == a["variable"] and e["now_ms"] == a["now_ms"] and e["value"] == a["value"] and e["status"] == a["status"]
                    and e["duplicate_count"] == a["duplicate_count"]
                    and abs(e["confidence"] - a["confidence"]) <= 1e-4
                    and set(e["posterior"]) == set(a["posterior"])
                    and all(abs(e["posterior"][k] - a["posterior"][k]) <= 1e-4 for k in e["posterior"]))
            if not same:
                b_ok = False
                belief_diffs.append({"variable": e["variable"], "now": e["now_ms"], "expected": e, "java": a})
        checks.append(("belief_probes", b_ok, len(exp["belief_probes"]), len(belief_diffs), belief_diffs[:5]))
        # causal
        ec = {(r["cause"], r["effect"]): r for r in exp["causal_edges"]}
        ac = {(r["cause"], r["effect"]): r for r in act.get("causal_edges", [])}
        c_diffs = []
        for k in sorted(set(ec) | set(ac)):
            e, a = ec.get(k), ac.get(k)
            if e is None or a is None or e["status"] != a["status"] or abs(e["posterior"] - a["posterior"]) > 2e-3 or e["asserted"] != a["asserted"] or e["confounded"] != a["confounded"] or e["necessary"] != a["necessary"] or e["sufficient"] != a["sufficient"]:
                c_diffs.append({"key": k, "expected": e, "java": a})
        checks.append(("causal_edges", not c_diffs, len(ec), len(c_diffs), c_diffs[:5]))
        # forecasts
        f_diffs = []
        for e, a in zip(exp["forecasts"], act.get("forecasts", [])):
            if e["pid"] != a["pid"] or e["now_ms"] != a["now_ms"] or abs(e["prob"] - a["prob"]) > 2e-3 or e["resolved"] != a["resolved"] or e["revision_count"] != a["revision_count"] or e["independent_n"] != a["independent_n"]:
                f_diffs.append({"expected": e, "java": a})
        checks.append(("forecasts", not f_diffs and len(exp["forecasts"]) == len(act.get("forecasts", [])), len(exp["forecasts"]), len(f_diffs), f_diffs[:5]))
        # predictions
        p_diffs = []
        for e, a in zip(exp["predictions"], act.get("predictions", [])):
            for k in ("predictor", "now_ms", "which", "prediction_id", "proposition", "status", "actual"):
                if e.get(k) != a.get(k):
                    p_diffs.append({"field": k, "expected": e, "java": a}); break
            else:
                if (e.get("brier") is None) != (a.get("brier") is None) or (e.get("brier") is not None and abs(e["brier"] - a["brier"]) > 1e-4):
                    p_diffs.append({"field": "brier", "expected": e, "java": a})
        checks.append(("predictions", not p_diffs and len(exp["predictions"]) == len(act.get("predictions", [])), len(exp["predictions"]), len(p_diffs), p_diffs[:5]))
        # foresight
        fs_ok = exp["foresight"] == act.get("foresight")
        checks.append(("foresight", fs_ok, 1, 0 if fs_ok else 1, [] if fs_ok else [{"expected": exp["foresight"], "java": act.get("foresight")}]))
        # deliberation
        d_ok = exp["deliberation_targets"] == act.get("deliberation_targets")
        checks.append(("deliberation_targets", d_ok, len(exp["deliberation_targets"]), 0 if d_ok else len(set(exp["deliberation_targets"]) ^ set(act.get("deliberation_targets", []))),
                       {"expected": exp["deliberation_targets"], "java": act.get("deliberation_targets")} if not d_ok else []))
        # retrieval
        r_ok = exp["retrieval"] == act.get("retrieval")
        checks.append(("retrieval", r_ok, 1, 0 if r_ok else 1, [] if r_ok else [{"expected": exp["retrieval"], "java": act.get("retrieval")}]))
        # summary
        s_ok = all(exp["summary"][k] == act.get("summary", {}).get(k) for k in ("error_count_400000", "event_count", "graph_nodes"))
        checks.append(("summary", s_ok, 3, 0 if s_ok else 1, [] if s_ok else [{"expected": exp["summary"], "java": act.get("summary")}]))
        parity_ok = all(c[1] for c in checks)
        tests_report["parity"] = {"ok": parity_ok, "checks": [{"name": n, "ok": ok, "n": n_total, "diffs": nd, "examples": ex} for n, ok, n_total, nd, ex in checks]}
        print("PARITY", "OK" if parity_ok else "MISMATCH", [(c[0], c[1], c[3]) for c in checks])
    tests_report["compile_output_tail"] = compile_out[-1500:]
    (RESULTS / "java_test_results.json").write_text(json.dumps(tests_report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    ok = tests_report["compiled"] and tests_report["suite"]["ok"] and tests_report["parity"]["ok"]
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
