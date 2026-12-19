#!/usr/bin/env python3
"""Run the independent Audit synthetic privacy probes against clean refs.

The probes in AuditPrivacyProbeTest.java assert the *observed residual* behavior of the product classes
(keyword-only confidential filter, wildcard-allowed dialer/messaging packages, async episodic erase lost on
process death, stale saveNarrative resurrecting narrative rows after delete-all).  A passing run therefore
documents the confirmed findings; the test is expected to PASS on post=10dacab.

The runner extracts `engawa/` from a commit with `git archive` into a throw-away directory, adds only the
audit test (plus the Robolectric test dependency / offline settings needed to run it), and executes it.
The product repository, the frozen lab and all research branches are never modified.

Usage (Windows, from any directory):

    python -X utf8 research/continuous-independent-audit/probes/run_privacy_probes.py \
        --repo "<product repo>" --out research/continuous-independent-audit/evidence/privacy-probes

Defaults run post=10dacab.  Product sources are byte-identical between 10dacab and 7eb2ffc
(`git diff 10dacab 7eb2ffc -- engawa/app/src/main` is empty), so one clean extraction is enough.
"""
from __future__ import annotations

import argparse
import hashlib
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

PROBE = "dev.muse.plus.AuditPrivacyProbeTest"
TEST_FILE = "AuditPrivacyProbeTest.java"
DEFAULT_REFS = [("post", "10dacab")]
ROBOLECTRIC_VERSION = "4.14.1"
ROBOLECTRIC_SDK = "15-robolectric-12650502-i7"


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
    if "auditProbe" in text:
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
        "    // auditProbe\n"
    )
    text = text.replace("    compileOptions {", test_options + "    compileOptions {", 1)
    marker = "    testImplementation 'org.json:json:20240303'"
    if marker not in text:
        raise SystemExit(f"unexpected test dependency block: {gradle}")
    text = text.replace(marker, marker + f"\n    testImplementation 'org.robolectric:robolectric:{ROBOLECTRIC_VERSION}'", 1)
    gradle.write_text(text, encoding="utf-8")


def parse_report(path: Path) -> dict:
    root = ET.parse(path).getroot()
    tests = []
    for case in root.iter("testcase"):
        failure = case.find("failure")
        error = case.find("error")
        node = failure if failure is not None else error
        tests.append({
            "name": case.get("name"),
            "time_s": float(case.get("time", "0") or 0),
            "status": "pass" if node is None else ("failure" if failure is not None else "error"),
            "message": (node.get("message") or "")[:1200] if node is not None else "",
        })
    return {
        "tests": int(root.get("tests", "0")),
        "failures": int(root.get("failures", "0")),
        "errors": int(root.get("errors", "0")),
        "skipped": int(root.get("skipped", "0")),
        "cases": tests,
    }


def run_ref(label: str, ref: str, repo: Path, out: Path, sdk: str, robolectric_dir: Path,
            keep_work: bool, timeout: int) -> dict:
    sha = git(repo, "rev-parse", f"{ref}^{{commit}}").strip()
    work = Path(tempfile.mkdtemp(prefix=f"engawa-audit-privacy-{label}-"))
    started = time.time()
    record = {"label": label, "ref": ref, "sha": sha, "workdir": str(work),
              "started": time.strftime("%Y-%m-%dT%H:%M:%S%z")}
    try:
        extract_ref_bytes(repo, sha, work)
        app = work / "engawa"
        (app / "local.properties").write_text(
            "sdk.dir=" + sdk.replace("\\", "\\\\") + "\n", encoding="utf-8")
        patch_build_gradle(app, robolectric_dir)
        test_dir = app / "app" / "src" / "test" / "java" / "dev" / "muse" / "plus"
        test_dir.mkdir(parents=True, exist_ok=True)
        shutil.copy2(Path(__file__).with_name(TEST_FILE), test_dir / TEST_FILE)

        env = dict(os.environ)
        env.setdefault("GRADLE_OPTS", "-Dorg.gradle.daemon=false")
        code, log, seconds = run(
            ["cmd", "/c", str(app / "gradlew.bat"), "--offline", "--no-daemon", "--console=plain",
             ":app:testDebugUnitTest", "--tests", PROBE],
            cwd=app, timeout=timeout, env=env)
        log_path = out / f"{label}-{sha[:7]}.log"
        log_path.write_text(log, encoding="utf-8")
        xml = app / "app" / "build" / "test-results" / "testDebugUnitTest" / f"TEST-{PROBE}.xml"
        if not xml.exists():
            record.update({"gradle_exit": code, "build": "no-report", "seconds": round(seconds, 1)})
            return record
        report_path = out / f"{label}-{sha[:7]}.xml"
        shutil.copy2(xml, report_path)
        report = parse_report(xml)
        record.update({
            "gradle_exit": code,
            "build": "report",
            "seconds": round(seconds, 1),
            "report": report_path.name,
            "log": log_path.name,
            "summary": report,
        })
        return record
    finally:
        record["elapsed_s"] = round(time.time() - started, 1)
        if not keep_work:
            shutil.rmtree(work, ignore_errors=True)
            record["workdir"] = "(removed)"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--repo", required=True, help="product repository root (read-only)")
    parser.add_argument("--out", required=True, help="evidence output directory")
    parser.add_argument("--ref", action="append", default=[], metavar="LABEL=SHA",
                        help="override/add a ref (repeatable); default post=10dacab")
    parser.add_argument("--robolectric-dir", default=str(
        Path.home() / ".m2" / "repository" / "org" / "robolectric" / "android-all-instrumented" / ROBOLECTRIC_SDK))
    parser.add_argument("--sdk", default=find_sdk(), help="Android SDK directory")
    parser.add_argument("--keep-work", action="store_true", help="keep extracted copies")
    parser.add_argument("--timeout", type=int, default=1800)
    parser.add_argument("--require", action="append", default=[], metavar="LABEL=pass|fail",
                        help="fail with exit 2 when a run's outcome differs")
    args = parser.parse_args()

    repo = Path(args.repo).resolve()
    out = Path(args.out).resolve()
    out.mkdir(parents=True, exist_ok=True)
    robolectric_dir = Path(args.robolectric_dir).resolve()
    if not (robolectric_dir / f"android-all-instrumented-{ROBOLECTRIC_SDK}.jar").is_file():
        raise SystemExit(f"Robolectric offline SDK jar not found: {robolectric_dir}")
    if not args.sdk:
        raise SystemExit("Android SDK not found; pass --sdk")

    refs = DEFAULT_REFS if not args.ref else []
    for item in args.ref:
        label, _, ref = item.partition("=")
        if not label or not ref:
            raise SystemExit(f"bad --ref {item!r}; expected LABEL=SHA")
        refs.append((label, ref))

    records = []
    for label, ref in refs:
        print(f"== {label} {ref} ==", flush=True)
        record = run_ref(label, ref, repo, out, args.sdk, robolectric_dir, args.keep_work, args.timeout)
        records.append(record)
        summary = record.get("summary")
        if summary:
            print(f"   {summary['tests']} tests, {summary['failures']} failures, "
                  f"{summary['errors']} errors ({record['seconds']}s)")
            for case in summary["cases"]:
                print(f"   - {case['status']:7} {case['name']}")
        else:
            print(f"   no JUnit report (gradle exit {record.get('gradle_exit')})")

    meta = {
        "probe": PROBE,
        "probe_sha256": hashlib.sha256(Path(__file__).with_name(TEST_FILE).read_bytes()).hexdigest(),
        "repo": str(repo),
        "generated": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "host": platform.platform(),
        "python": platform.python_version(),
        "java_home": os.environ.get("JAVA_HOME", ""),
        "robolectric": ROBOLECTRIC_VERSION,
        "scope": "Synthetic data only. Passing probes document confirmed residual behavior (assertions describe "
                 "the current undesired state). Only Robolectric test dependency / offline testOptions are added "
                 "to the throw-away extraction; product sources are unmodified.",
        "source_equivalence": "git diff 10dacab 7eb2ffc -- engawa/app/src/main is empty (no product source "
                              "changes between baseline 10dacab and latest 7eb2ffc).",
        "runs": records,
    }
    (out / "SUMMARY.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"wrote {out / 'SUMMARY.json'}")

    unexpected = []
    expectations = {}
    for item in args.require:
        label, _, expected = item.partition("=")
        expectations[label] = expected
    for record in records:
        expected = expectations.get(record["label"])
        if not expected:
            continue
        summary = record.get("summary") or {}
        passed = summary.get("tests", 0) > 0 and summary.get("failures") == 0 and summary.get("errors") == 0
        if (expected == "pass") != passed:
            unexpected.append(f"{record['label']} expected {expected}, got "
                              f"{summary.get('tests', 0)} tests / {summary.get('failures', '?')} failures")
    if unexpected:
        print("UNEXPECTED OUTCOME:\n  " + "\n  ".join(unexpected), file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
