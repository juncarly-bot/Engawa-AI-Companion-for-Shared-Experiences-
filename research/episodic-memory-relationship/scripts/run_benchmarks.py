#!/usr/bin/env python3
"""Compiles the standalone Java library/benchmarks, runs tests and synthetic benchmarks.

Dependencies (sqlite-jdbc, slf4j-api, slf4j-nop) are downloaded to a temporary directory with pinned SHA-256 hashes;
they are not bundled into the repository or the library. Python standard library only.
"""
from __future__ import annotations

import argparse
import hashlib
import os
import shutil
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEPS = {
    "sqlite-jdbc-3.46.1.3.jar": (
        "https://repo1.maven.org/maven2/org/xerial/sqlite-jdbc/3.46.1.3/sqlite-jdbc-3.46.1.3.jar",
        "4a4832720a65eaf7f4d6fd7ede52087b994dc5633c076f9e994dc0c8b4b0b4fa",
    ),
    "slf4j-api-2.0.16.jar": (
        "https://repo1.maven.org/maven2/org/slf4j/slf4j-api/2.0.16/slf4j-api-2.0.16.jar",
        "a12578dde1ba00bd9b816d388a0b879928d00bab3c83c240f7013bf4196c579a",
    ),
    "slf4j-nop-2.0.16.jar": (
        "https://repo1.maven.org/maven2/org/slf4j/slf4j-nop/2.0.16/slf4j-nop-2.0.16.jar",
        "deca6c04ed35515a0a911fa44c0e836bee92c0c59d2e8fa9bab8ffbc464a9ba7",
    ),
}
FULL_SEEDS = "42,101,202,303,404"
ABLATIONS = ["hot_only", "no_salient", "no_counter_scope", "no_slot", "no_abstention", "no_merge", "all_hot"]


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def ensure_deps(deps_dir: Path) -> list[Path]:
    deps_dir.mkdir(parents=True, exist_ok=True)
    jars = []
    for name, (url, expected) in DEPS.items():
        path = deps_dir / name
        if not path.exists() or sha256(path) != expected:
            print(f"downloading {name} ...", flush=True)
            req = urllib.request.Request(url, headers={"User-Agent": "engawa-episodic-research/1.0"})
            with urllib.request.urlopen(req, timeout=180) as r, open(path, "wb") as f:
                shutil.copyfileobj(r, f)
        actual = sha256(path)
        if actual != expected:
            raise RuntimeError(f"SHA-256 mismatch for {name}: {actual} != {expected}")
        jars.append(path)
    return jars


def run(cmd: list[str], log_path: Path | None = None, timeout: int | None = None) -> int:
    print("+", " ".join(str(c) for c in cmd), flush=True)
    t0 = time.time()
    proc = subprocess.run([str(c) for c in cmd], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
    text = proc.stdout.decode("utf-8", "replace")
    print(text, end="" if text.endswith("\n") else "\n")
    if log_path:
        log_path.parent.mkdir(parents=True, exist_ok=True)
        log_path.write_text(text, encoding="utf-8")
    print(f"[exit={proc.returncode} {time.time()-t0:.1f}s]", flush=True)
    return proc.returncode


def compile_all(work: Path, jars: list[Path], javac: str) -> Path:
    classes = work / "classes"
    classes.mkdir(parents=True, exist_ok=True)
    files = []
    for sub in ("java/src", "java/test", "java/bench"):
        files += sorted(str(p) for p in (ROOT / sub).rglob("*.java"))
    rc = run([javac, "-encoding", "UTF-8", "-d", str(classes)] + files)
    if rc != 0:
        raise SystemExit("javac failed")
    return classes


def classpath(classes: Path, jars: list[Path]) -> str:
    return os.pathsep.join([str(classes)] + [str(j) for j in jars])


def java_cmd(java: str, cp: str, xmx: str, main: str, *args: str) -> list[str]:
    return [java, "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", f"-Xmx{xmx}", "-cp", cp, main, *args]


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", default=os.path.join(os.environ.get("TEMP", "/tmp"), "opencode", "episodic-run"))
    ap.add_argument("--deps", default=os.path.join(os.environ.get("TEMP", "/tmp"), "opencode", "episodic-deps"))
    ap.add_argument("--results", default=str(ROOT / "results"))
    ap.add_argument("--only", default="all", choices=["all", "tests", "full", "baseline", "ablations", "public"])
    ap.add_argument("--seeds", default=FULL_SEEDS)
    ap.add_argument("--sizes", default="10000,100000")
    ap.add_argument("--xmx", default="1400m")
    ap.add_argument("--java", default="java")
    ap.add_argument("--javac", default="javac")
    ap.add_argument("--python", default=sys.executable)
    ap.add_argument("--no-reopen", action="store_true")
    args = ap.parse_args()

    work = Path(args.work)
    results = Path(args.results)
    (results / "synthetic").mkdir(parents=True, exist_ok=True)
    (results / "logs").mkdir(parents=True, exist_ok=True)
    jars = ensure_deps(Path(args.deps))
    classes = compile_all(work, jars, args.javac)
    cp = classpath(classes, jars)
    only = args.only

    if only in ("all", "tests"):
        rc = run(java_cmd(args.java, cp, args.xmx, "dev.engawa.episodic.TestSuite", str(work / "tests")),
                 results / "logs" / "test_suite.log")
        if rc != 0:
            return rc

    def bench(variant: str, seeds: str, sizes: str, tag: str) -> int:
        tdir = work / "bench_work" / tag
        tdir.mkdir(parents=True, exist_ok=True)
        cmd = java_cmd(args.java, cp, args.xmx, "dev.engawa.episodic.SyntheticBenchmark",
                       "--variant", variant, "--seeds", seeds, "--sizes", sizes, "--store", "sqlite",
                       "--out", str(results / "synthetic"), "--work", str(tdir))
        if args.no_reopen:
            cmd.append("--skip-reopen")
        return run(cmd, results / "logs" / f"synthetic_{tag}.log")

    if only in ("all", "full"):
        for size in args.sizes.split(","):
            rc = bench("full", args.seeds, size.strip(), f"full_n{size.strip()}")
            if rc != 0:
                return rc
    if only in ("all", "baseline"):
        for size in args.sizes.split(","):
            rc = bench("baseline", args.seeds, size.strip(), f"baseline_n{size.strip()}")
            if rc != 0:
                return rc
    if only in ("all", "ablations"):
        for size in args.sizes.split(","):
            for variant in ABLATIONS:
                if variant == "all_hot" and size.strip() == "100000":
                    continue  # 100k all-hot exceeds the memory budget of this machine; 10k measured instead
                rc = bench(variant, "42", size.strip(), f"{variant}_n{size.strip()}")
                if rc != 0:
                    return rc
    if only in ("all", "public"):
        prep_lme = [args.python, str(ROOT / "scripts" / "prepare_longmemeval.py"), "--out", str(work / "public")]
        rc = run(prep_lme, results / "logs" / "prepare_longmemeval.log")
        if rc != 0:
            return rc
        prep_books = [args.python, str(ROOT / "scripts" / "prepare_public_books.py"), "--out", str(work / "public")]
        rc = run(prep_books, results / "logs" / "prepare_public_books.log")
        if rc != 0:
            return rc
        # LongMemEval cleaned S (500 questions) and oracle (500 questions)
        for split in ("s_cleaned", "oracle"):
            cmd = java_cmd(args.java, cp, args.xmx, "dev.engawa.episodic.PublicBenchmark",
                           "--dataset", f"longmemeval_{split}", "--data", str(work / "public" / f"longmemeval_{split}.jsonl"),
                           "--out", str(results / "public"), "--store", "sqlite", "--work", str(work / "public_work"))
            rc = run(cmd, results / "logs" / f"public_longmemeval_{split}.log", timeout=1800)
            if rc != 0:
                return rc
        cmd = java_cmd(args.java, cp, args.xmx, "dev.engawa.episodic.PublicBenchmark",
                       "--dataset", "aozora_books", "--data", str(work / "public" / "aozora_chunks.jsonl"),
                       "--out", str(results / "public"), "--store", "sqlite", "--work", str(work / "public_work"))
        rc = run(cmd, results / "logs" / "public_aozora_books.log", timeout=1200)
        if rc != 0:
            return rc
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
