#!/usr/bin/env python3
"""Run the independent Runtime Reliability & Replay evaluation tests against a clean archive of the target ref.

The product repository is read-only: `git archive <ref> engawa` is extracted into a temporary directory, only
the throw-away copy's local.properties / app/build.gradle are adjusted (Robolectric offline test dependency and
testOptions), and this branch's evaluation tests/fixtures are copied into the copy's test sources. No product
source, main, integration branch, research branch or other worktree is modified.

Usage:
  python -X utf8 research/runtime-reliability-replay/runner/run_replay_suite.py \
    --repo "<product repo>" --ref 9b9745e --out research/runtime-reliability-replay/evidence/replay

Default target is Phase 14 (9b9745e, origin/integration/phase14-unified-companion); pass --ref to evaluate
another integrated commit. Stage8GateSignalState / Phase 14 feature mapping require a Phase 14 or newer ref.
"""
from __future__ import annotations

import argparse
import io
import json
import os
import platform
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
import xml.etree.ElementTree as ET
from pathlib import Path

DEFAULT_REF = "9b9745e"
ROBOLECTRIC_VERSION = "4.14.1"
ROBOLECTRIC_SDK = "15-robolectric-12650502-i7"
TEST_CLASSES = [
    "dev.muse.plus.RuntimeReplayTest",
    "dev.muse.plus.LongRunStressTest",
    "dev.muse.plus.ApiRouteEvalTest",
    "dev.muse.plus.FaultInjectionTest",
]


def run(cmd, cwd=None, timeout=1800, env=None):
    started = time.time()
    proc = subprocess.run(cmd, cwd=str(cwd) if cwd else None, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, timeout=timeout, env=env)
    return proc.returncode, proc.stdout.decode("utf-8", "replace"), time.time() - started


def git(repo: Path, *args: str) -> str:
    code, out, _ = run(["git", "-C", str(repo), *args], timeout=120)
    if code != 0:
        raise SystemExit(f"git {' '.join(args)} failed:\n{out}")
    return out


def extract_ref_bytes(repo: Path, sha: str, dest: Path) -> None:
    proc = subprocess.run(["git", "-C", str(repo), "archive", "--format=tar", sha, "engawa"],
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=300)
    if proc.returncode != 0:
        raise SystemExit(proc.stderr.decode("utf-8", "replace"))
    dest.mkdir(parents=True, exist_ok=True)
    with tarfile.open(fileobj=io.BytesIO(proc.stdout)) as tar:
        tar.extractall(dest)


def find_sdk() -> str | None:
    for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        value = os.environ.get(key)
        if value and Path(value).is_dir():
            return value
    candidate = Path(os.environ.get("LOCALAPPDATA", str(Path.home()))) / "Android" / "Sdk"
    return str(candidate) if candidate.is_dir() else None


def patch_build_gradle(project: Path, robolectric_dir: Path) -> None:
    gradle = project / "app" / "build.gradle"
    text = gradle.read_text(encoding="utf-8")
    if "runtimeReplayProbe" in text:
        return
    if "    compileOptions {" not in text:
        raise SystemExit(f"unexpected build.gradle layout: {gradle}")
    test_options = (
        "    testOptions {\n"
        "        unitTests.includeAndroidResources = true\n"
        "        unitTests.all {\n"
        "            systemProperty 'robolectric.offline', 'true'\n"
        f"            systemProperty 'robolectric.dependency.dir', '{str(robolectric_dir).replace(chr(92), chr(92) * 2)}'\n"
        "        }\n"
        "    }\n"
        "    // runtimeReplayProbe\n"
    )
    text = text.replace("    compileOptions {", test_options + "    compileOptions {", 1)
    marker = "    testImplementation 'org.json:json:20240303'"
    if marker not in text:
        raise SystemExit(f"unexpected test dependency block: {gradle}")
    text = text.replace(marker, marker + f"\n    testImplementation 'org.robolectric:robolectric:{ROBOLECTRIC_VERSION}'", 1)
    gradle.write_text(text, encoding="utf-8")


def parse_report(path: Path) -> dict:
    root = ET.parse(path).getroot()
    cases = []
    for case in root.iter("testcase"):
        failure = case.find("failure")
        error = case.find("error")
        node = failure if failure is not None else error
        cases.append({
            "class": case.get("classname", ""),
            "name": case.get("name"),
            "time_s": float(case.get("time", "0") or 0),
            "status": "pass" if node is None else ("failure" if failure is not None else "error"),
            "message": (node.get("message") or "")[:2000] if node is not None else "",
        })
    return {
        "tests": int(root.get("tests", "0")), "failures": int(root.get("failures", "0")),
        "errors": int(root.get("errors", "0")), "skipped": int(root.get("skipped", "0")),
        "cases": cases,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--repo", required=True)
    parser.add_argument("--ref", default=DEFAULT_REF)
    parser.add_argument("--out", required=True)
    parser.add_argument("--sdk", default=find_sdk())
    parser.add_argument("--robolectric-dir", default=str(
        Path.home() / ".m2" / "repository" / "org" / "robolectric" / "android-all-instrumented" / ROBOLECTRIC_SDK))
    parser.add_argument("--keep-work", action="store_true")
    parser.add_argument("--timeout", type=int, default=1800)
    args = parser.parse_args()

    repo = Path(args.repo).resolve()
    out = Path(args.out).resolve()
    out.mkdir(parents=True, exist_ok=True)
    robolectric_dir = Path(args.robolectric_dir).resolve()
    if not (robolectric_dir / f"android-all-instrumented-{ROBOLECTRIC_SDK}.jar").is_file():
        raise SystemExit(f"Robolectric offline jar not found: {robolectric_dir}")
    if not args.sdk:
        raise SystemExit("Android SDK not found; pass --sdk")
    sha = git(repo, "rev-parse", f"{args.ref}^{{commit}}").strip()
    here = Path(__file__).resolve().parent.parent
    evaluation = here / "evaluation" / "java" / "dev" / "muse" / "plus"
    fixtures = here / "fixtures"

    work = Path(tempfile.mkdtemp(prefix="engawa-runtime-replay-"))
    started = time.time()
    record = {"ref": args.ref, "sha": sha, "out": str(out), "started": time.strftime("%Y-%m-%dT%H:%M:%S%z")}
    try:
        extract_ref_bytes(repo, sha, work)
        app = work / "engawa"
        (app / "local.properties").write_text("sdk.dir=" + args.sdk.replace("\\", "\\\\") + "\n", encoding="utf-8")
        patch_build_gradle(app, robolectric_dir)
        test_dir = app / "app" / "src" / "test" / "java" / "dev" / "muse" / "plus"
        test_dir.mkdir(parents=True, exist_ok=True)
        for src in sorted(evaluation.glob("*.java")):
            shutil.copy2(src, test_dir / src.name)
        res_dir = app / "app" / "src" / "test" / "resources" / "replay"
        res_dir.mkdir(parents=True, exist_ok=True)
        for src in sorted(fixtures.glob("*")):
            if src.is_file():
                shutil.copy2(src, res_dir / src.name)
        cmd = ["cmd", "/c", str(app / "gradlew.bat"), "--offline", "--no-daemon", "--console=plain",
               ":app:testDebugUnitTest"]
        for test in TEST_CLASSES:
            cmd += ["--tests", test]
        code, log, seconds = run(cmd, cwd=app, timeout=args.timeout)
        log_path = out / "gradle.log"
        log_path.write_text(log, encoding="utf-8")
        xml_dir = app / "app" / "build" / "test-results" / "testDebugUnitTest"
        reports = []
        all_cases = []
        totals = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0}
        for cls in TEST_CLASSES:
            xml = xml_dir / f"TEST-{cls}.xml"
            if xml.exists():
                parsed = parse_report(xml)
                reports.append({"class": cls, "report": f"{cls}.xml", **{k: parsed[k] for k in ("tests", "failures", "errors", "skipped")}})
                all_cases.extend(parsed["cases"])
                for k in totals:
                    totals[k] += parsed[k]
                shutil.copy2(xml, out / f"{cls}.xml")
            else:
                reports.append({"class": cls, "report": None, "missing": True})
        replay_build = app / "app" / "build" / "replay"
        if replay_build.is_dir():
            shutil.copytree(replay_build, out / "replay", dirs_exist_ok=True)
        record.update({
            "gradle_exit": code, "elapsed_s": round(time.time() - started, 1), "gradle_seconds": round(seconds, 1),
            "log": "gradle.log", "reports": reports, "totals": totals, "cases": all_cases,
            "outputs": [p.name for p in sorted((out / "replay").glob("*"))] if (out / "replay").is_dir() else [],
        })
    finally:
        record["workdir"] = str(work) if args.keep_work else "(removed)"
        if not args.keep_work:
            shutil.rmtree(work, ignore_errors=True)
    meta = {
        "schema": "engawa-runtime-replay-run/v1",
        "target_ref": args.ref, "target_sha": sha, "repo": str(repo),
        "generated": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "host": platform.platform(), "python": platform.python_version(),
        "robolectric": ROBOLECTRIC_VERSION,
        "command": "gradlew.bat --offline --no-daemon --console=plain :app:testDebugUnitTest --tests <4 replay test classes>",
        "run": record,
    }
    (out / "SUMMARY.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"sha": sha, "gradle_exit": record["gradle_exit"], "totals": record["totals"],
                      "reports": record["reports"], "outputs": record.get("outputs", []),
                      "seconds": record.get("gradle_seconds")}, ensure_ascii=False, indent=2))
    return 0 if record["gradle_exit"] == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
