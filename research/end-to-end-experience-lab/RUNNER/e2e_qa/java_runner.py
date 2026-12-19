"""Compile and execute product pure-Java sources + the E2E/regression harnesses against one ref.

Product sources are extracted read-only via `git archive` and compiled into an isolated work dir.
No Gradle, no Android SDK, no emulator, no network. Compile adapters (documented, compile-only):
  * PlaybackWords.Result stub (Android/sherpa-bound PlaybackWords is excluded; Result is referenced
    by CognitionEvent)
  * CharacterProfile copy with only `configured(Store)` removed (Android Store-bound method)
  * Diary copy with only `write(Book, Store, ...)` removed (Store-bound static helper); Diary.Book,
    collect/compose/grounded/forgetSource all remain the unmodified product code.
All other compiled classes are the unmodified product sources of the ref.
"""
from __future__ import annotations

import os
import re
import shutil
import urllib.request
from pathlib import Path

from .util import run_text, sha256_file

JSON_URL = "https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar"
JSON_SHA256 = "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed"
BLOCKED_IMPORT = re.compile(r"^import\s+(android|androidx|org\.tensorflow|com\.google|ai\.onnxruntime|com\.k2fsa|kotlin|kotlinx|org\.jetbrains)\b", re.M)
HEAD_RE = re.compile(r"^(.+?\.java):(\d+): error: (.*)$")

PLAYBACKWORDS_STUB = """package dev.muse.plus;
/** Compile-only stub for Android-bound PlaybackWords; only the Result record is referenced by CognitionEvent. */
public final class PlaybackWords {
    public record Result(String text, String event, long startMs, long endMs, long decodedAtMs, long decodeMs) {
        public Result(String text, String event) { this(text, event, 0, 0, 0, 0); }
    }
}
"""


def find_json_jar(workdir: Path) -> tuple[Path | None, str]:
    candidates = []
    home = Path.home()
    gradle = home / ".gradle" / "caches" / "modules-2" / "files-2.1" / "org.json" / "json"
    if gradle.exists():
        for ver in sorted(gradle.iterdir(), reverse=True):
            for jar in ver.rglob("json-*.jar"):
                if "sources" not in jar.name:
                    candidates.append(jar)
    if candidates:
        jar = candidates[0]
        if sha256_file(jar) != JSON_SHA256:
            return None, f"cached json jar sha256 mismatch: {jar}"
        return jar, f"gradle-cache:{jar.name}"
    cache = workdir / "deps" / "json-20240303.jar"
    cache.parent.mkdir(parents=True, exist_ok=True)
    if not cache.exists():
        try:
            urllib.request.urlretrieve(JSON_URL, cache)
        except Exception as e:
            return None, f"org.json jar not found and download failed: {e}"
    if sha256_file(cache) != JSON_SHA256:
        cache.unlink(missing_ok=True)
        return None, "downloaded json jar sha256 mismatch"
    return cache, f"maven-central:{cache.name}"


def strip_method(src_text: str, signature: str) -> str:
    i = src_text.find(signature)
    if i < 0:
        return src_text
    start = src_text.rfind("\n", 0, i) + 1
    j = src_text.find("{", i)
    if j < 0:
        return src_text
    depth, k = 0, j
    while k < len(src_text):
        if src_text[k] == "{":
            depth += 1
        elif src_text[k] == "}":
            depth -= 1
            if depth == 0:
                k += 1
                break
        k += 1
    while k < len(src_text) and src_text[k] in "\r\n":
        k += 1
    return src_text[:start] + src_text[k:]


def compile_product(extracted: Path, build_dir: Path, json_jar: Path, log: dict) -> tuple[bool, Path]:
    src = extracted / "engawa" / "app" / "src" / "main" / "java"
    out = build_dir / "product"
    out.mkdir(parents=True, exist_ok=True)
    adapters = build_dir / "adapters" / "dev" / "muse" / "plus"
    if adapters.exists():
        shutil.rmtree(adapters)
    adapters.mkdir(parents=True, exist_ok=True)
    adapter_files = []
    adapter_names = set()
    (adapters / "PlaybackWords.java").write_text(PLAYBACKWORDS_STUB, encoding="utf-8")
    adapter_files.append(adapters / "PlaybackWords.java")
    adapter_names.add("PlaybackWords.java")
    cp_src = src / "dev" / "muse" / "plus" / "CharacterProfile.java"
    if cp_src.exists():
        orig = cp_src.read_text(encoding="utf-8", errors="replace")
        (adapters / "CharacterProfile.java").write_text(strip_method(orig, "static CharacterProfile configured(Store store)"), encoding="utf-8")
        adapter_files.append(adapters / "CharacterProfile.java")
        adapter_names.add("CharacterProfile.java")
    diary_src = src / "dev" / "muse" / "plus" / "Diary.java"
    if diary_src.exists():
        orig = diary_src.read_text(encoding="utf-8", errors="replace")
        adapted = strip_method(orig, "static Entry write(Book book, Store store, NarrativeMemory memory, LifeSupport life, String date, long from, long to, long now)")
        (adapters / "Diary.java").write_text(adapted, encoding="utf-8")
        adapter_files.append(adapters / "Diary.java")
        adapter_names.add("Diary.java")

    cands, blocked = [], []
    for p in sorted(src.rglob("*.java")):
        if p.name in adapter_names and p.parent.name == "plus":
            continue
        text = p.read_text(encoding="utf-8", errors="replace")
        if BLOCKED_IMPORT.search(text):
            blocked.append(p.name)
        else:
            cands.append(p)
    excluded: list[str] = []
    ok, last_err = False, ""
    for _ in range(30):
        cmd = ["javac", "-J-Duser.language=en", "-J-Duser.country=US", "-encoding", "UTF-8", "-nowarn",
               "-cp", str(json_jar), "-d", str(out)] + [str(f) for f in adapter_files + cands]
        r = run_text(cmd, timeout=300)
        if r.returncode == 0:
            ok = True
            break
        last_err = r.stderr_text
        bad_files, current = set(), None
        for line in last_err.splitlines():
            m = HEAD_RE.match(line)
            if m:
                current = os.path.normpath(m.group(1))
                if any(k in m.group(3) for k in ("cannot find symbol", "does not exist", "cannot access")):
                    bad_files.add(current)
            elif current and ("cannot find symbol" in line or "does not exist" in line):
                bad_files.add(current)
        bad_norm = {os.path.normpath(str(f)) for f in cands}
        drop = bad_files & bad_norm
        if not drop:
            break
        for f in list(cands):
            if os.path.normpath(str(f)) in drop:
                cands.remove(f)
                excluded.append(f.name)
    log.update({
        "ok": ok,
        "compiled_files": len(cands),
        "adapter_files": sorted(adapter_names),
        "excluded_jvm_incompatible": sorted(excluded),
        "blocked_android_imports": sorted(set(blocked)),
        "blocked_count": len(blocked),
        "compiler_error_tail": "" if ok else last_err[-2500:],
    })
    return ok, out


def compile_harness(harness_sources: list[Path], cp: str, out: Path) -> dict:
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True, exist_ok=True)
    r = run_text(["javac", "-J-Duser.language=en", "-J-Duser.country=US", "-encoding", "UTF-8", "-nowarn",
                  "-cp", cp, "-d", str(out)] + [str(p) for p in harness_sources], timeout=180)
    return {"ok": r.returncode == 0, "returncode": r.returncode, "error_tail": "" if r.returncode == 0 else r.stderr_text[-3000:]}


def run_e2e_harness(extracted: Path, build_dir: Path, json_jar: Path, inputs_path: Path,
                    log: dict) -> dict | None:
    result = {"build": {}, "trace": None, "run": {}}
    log["product"] = {}
    ok, product_dir = compile_product(extracted, build_dir, json_jar, log["product"])
    if not ok:
        result["build"] = log
        return result
    base_cp = str(product_dir) + os.pathsep + str(json_jar)
    hroot = Path(__file__).resolve().parents[1] / "java" / "dev" / "muse" / "plus"
    classes = build_dir / "harness"
    hlog = compile_harness([hroot / "E2EHarness.java"], base_cp, classes)
    log["harness"] = hlog
    if not hlog["ok"]:
        result["build"] = log
        return result
    # Phase-9 extension compiled only when the product classes exist and compile.
    ext_src = hroot / "E2EPhase9Ext.java"
    ext_out = build_dir / "harness_ext"
    ext_present = all((extracted / "engawa" / "app" / "src" / "main" / "java" / "dev" / "muse" / "plus" / f).exists()
                      for f in ("ScreenChangeAnalyzer.java", "BodyPresence.java"))
    ext_log = {"present": ext_present, "compiled": False}
    if ext_present:
        elog = compile_harness([ext_src], base_cp, ext_out)
        ext_log.update(elog)
        ext_log["compiled"] = elog["ok"]
    log["phase9_ext"] = ext_log
    out_path = build_dir / "e2e_trace.json"
    if out_path.exists():
        out_path.unlink()
    cp = str(classes) + os.pathsep + (str(ext_out) if ext_log["compiled"] else "") + os.pathsep + base_cp
    assets = extracted / "engawa" / "app" / "src" / "main" / "assets"
    r = run_text(["java", "-Xmx1g", "-Dfile.encoding=UTF-8", "-cp", cp, "dev.muse.plus.E2EHarness",
                  "scenarios", str(inputs_path), str(out_path), str(assets)], timeout=300)
    log["run"] = {"returncode": r.returncode, "stderr_tail": r.stderr_text[-1500:], "stdout_tail": r.stdout_text[-500:]}
    if r.returncode == 0 and out_path.exists():
        import json as _json
        try:
            result["trace"] = _json.loads(out_path.read_text(encoding="utf-8"))
        except Exception as e:
            log["run"]["parse_error"] = str(e)
    result["build"] = log
    return result


def run_regression_harness(extracted: Path, build_dir: Path, json_jar: Path, log: dict) -> dict | None:
    """Run reflection-based regression/old-finding harness against one ref."""
    result = {"build": {}, "probes": None, "run": {}}
    log["product"] = {}
    ok, product_dir = compile_product(extracted, build_dir, json_jar, log["product"])
    if not ok:
        result["build"] = log
        return result
    base_cp = str(product_dir) + os.pathsep + str(json_jar)
    hroot = Path(__file__).resolve().parents[1] / "java" / "dev" / "muse" / "plus"
    classes = build_dir / "regression_classes"
    hlog = compile_harness([hroot / "RegressionHarness.java"], base_cp, classes)
    log["harness"] = hlog
    if not hlog["ok"]:
        result["build"] = log
        return result
    out_path = build_dir / "regression_probes.json"
    if out_path.exists():
        out_path.unlink()
    assets = extracted / "engawa" / "app" / "src" / "main" / "assets"
    r = run_text(["java", "-Xmx512m", "-Dfile.encoding=UTF-8", "-Dengawa.assets=" + str(assets),
                  "-cp", str(classes) + os.pathsep + base_cp, "dev.muse.plus.RegressionHarness",
                  "probes", str(out_path)], timeout=180)
    log["run"] = {"returncode": r.returncode, "stderr_tail": r.stderr_text[-1500:], "stdout_tail": r.stdout_text[-500:]}
    if r.returncode == 0 and out_path.exists():
        import json as _json
        try:
            result["probes"] = _json.loads(out_path.read_text(encoding="utf-8"))
        except Exception as e:
            log["run"]["parse_error"] = str(e)
    result["build"] = log
    return result
