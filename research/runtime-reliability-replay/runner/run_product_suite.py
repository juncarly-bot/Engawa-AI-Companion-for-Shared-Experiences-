#!/usr/bin/env python3
"""Run the unmodified product JVM unit-test suite at a clean ref (default 9b9745e, Phase 14) and capture the JUnit totals.

Read-only extraction via `git archive`; only the throw-away copy's local.properties is written (the product
build.gradle is untouched). No Robolectric dependency is added; only product tests are executed.
"""
from __future__ import annotations

import argparse
import io
import json
import os
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
import xml.etree.ElementTree as ET
from pathlib import Path


def run(cmd, cwd=None, timeout=1800):
    started = time.time()
    proc = subprocess.run(cmd, cwd=str(cwd) if cwd else None, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, timeout=timeout)
    return proc.returncode, proc.stdout.decode("utf-8", "replace"), time.time() - started


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--repo", required=True)
    ap.add_argument("--ref", default="9b9745e")
    ap.add_argument("--out", required=True)
    ap.add_argument("--sdk", default=os.environ.get("ANDROID_HOME") or str(
        Path(os.environ.get("LOCALAPPDATA", str(Path.home()))) / "Android" / "Sdk"))
    args = ap.parse_args()
    repo = Path(args.repo).resolve(); out = Path(args.out).resolve(); out.mkdir(parents=True, exist_ok=True)
    sha = subprocess.check_output(["git", "-C", str(repo), "rev-parse", f"{args.ref}^{{commit}}"], text=True).strip()
    work = Path(tempfile.mkdtemp(prefix="engawa-runtime-product-"))
    try:
        proc = subprocess.run(["git", "-C", str(repo), "archive", "--format=tar", sha, "engawa"],
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=300)
        if proc.returncode != 0:
            raise SystemExit(proc.stderr.decode("utf-8", "replace"))
        with tarfile.open(fileobj=io.BytesIO(proc.stdout)) as tar:
            tar.extractall(work)
        app = work / "engawa"
        (app / "local.properties").write_text("sdk.dir=" + args.sdk.replace("\\", "\\\\") + "\n", encoding="utf-8")
        code, log, seconds = run(["cmd", "/c", str(app / "gradlew.bat"), "--offline", "--no-daemon", "--console=plain",
                                  ":app:testDebugUnitTest"], cwd=app, timeout=1800)
        (out / "gradle.log").write_text(log, encoding="utf-8")
        classes, total = [], {"classes": 0, "tests": 0, "failures": 0, "errors": 0, "skipped": 0}
        for xml in sorted((app / "app" / "build" / "test-results" / "testDebugUnitTest").glob("TEST-*.xml")):
            r = ET.parse(xml).getroot()
            entry = {"name": r.get("name"), "tests": int(r.get("tests", 0)), "failures": int(r.get("failures", 0)),
                     "errors": int(r.get("errors", 0)), "skipped": int(r.get("skipped", 0)),
                     "time_s": float(r.get("time", 0) or 0)}
            classes.append(entry)
            total["classes"] += 1
            for k in ("tests", "failures", "errors", "skipped"):
                total[k] += entry[k]
        meta = {"target_ref": args.ref, "sha": sha, "gradle_exit": code, "gradle_seconds": round(seconds, 1),
                "totals": total, "classes": classes,
                "command": "gradlew.bat --offline --no-daemon --console=plain :app:testDebugUnitTest (clean extraction)"}
        (out / "SUMMARY.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
        print(json.dumps({"sha": sha, "gradle_exit": code, "totals": total, "seconds": round(seconds, 1)}, ensure_ascii=False))
        return 0 if code == 0 else 1
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
