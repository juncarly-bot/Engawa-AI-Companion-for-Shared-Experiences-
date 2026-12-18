"""Build & execute the Java evaluation harnesses against product sources of a materialised ref.

The product sources are compiled read-only into an isolated work directory. Android-only classes
(`Store`-bound helpers, `PlaybackWords`, `CharacterPack`-bound `AnimationSpec`, etc.) are excluded
from JVM compilation through a documented adapter: a same-package `PlaybackWords.Result` stub and a
copy of `CharacterProfile` with only the Android/Store-bound `configured(Store)` method removed.
All other compiled classes are the unmodified product files of the ref.
"""
from __future__ import annotations

import os
import re
import shutil
import urllib.request
from pathlib import Path

from .refs import lab_root
from .util import run, sha256_file, write_json

JSON_VERSION = "20240303"
JSON_URL = f"https://repo1.maven.org/maven2/org/json/json/{JSON_VERSION}/json-{JSON_VERSION}.jar"
# Pinned SHA-256 of json-20240303.jar (Maven Central / Gradle cache copy)
JSON_SHA256 = "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed"

BLOCKED_IMPORT = re.compile(r"^import\s+(android|androidx|org\.tensorflow|com\.google|ai\.onnxruntime|com\.k2fsa|kotlin|kotlinx|org\.jetbrains)\b", re.M)
HEAD_RE = re.compile(r"^(.+?\.java):(\d+): error: (.*)$")

PLAYBACKWORDS_STUB = """package dev.muse.plus;
/** Compile-only stub for the Android-bound PlaybackWords; only the Result record is referenced by CognitionEvent. */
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
        if JSON_SHA256 and sha256_file(jar) != JSON_SHA256:
            return None, f"cached json jar sha256 mismatch: {jar}"
        return jar, f"gradle-cache:{jar.name}"
    cache = workdir / "deps" / f"json-{JSON_VERSION}.jar"
    cache.parent.mkdir(parents=True, exist_ok=True)
    if not cache.exists():
        try:
            urllib.request.urlretrieve(JSON_URL, cache)
        except Exception as e:  # offline and no cache
            return None, f"org.json jar not found and download failed: {e}"
    if JSON_SHA256 and sha256_file(cache) != JSON_SHA256:
        cache.unlink(missing_ok=True)
        return None, "downloaded json jar sha256 mismatch"
    return cache, f"maven-central:{cache.name}"


def _strip_method(src_text: str, signature: str) -> str:
    i = src_text.find(signature)
    if i < 0:
        return src_text
    start = src_text.rfind("\n", 0, i) + 1
    j = src_text.find("{", i)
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


def compile_product(extracted: Path, build_dir: Path, json_jar: Path, log: dict) -> tuple[bool, Path, list[str]]:
    src = extracted / "engawa" / "app" / "src" / "main" / "java"
    out = build_dir / "product"
    out.mkdir(parents=True, exist_ok=True)
    stubs = build_dir / "stubs" / "dev" / "muse" / "plus"
    stubs.mkdir(parents=True, exist_ok=True)
    (stubs / "PlaybackWords.java").write_text(PLAYBACKWORDS_STUB, encoding="utf-8")
    cp_src = (src / "dev" / "muse" / "plus" / "CharacterProfile.java")
    if cp_src.exists():
        orig = cp_src.read_text(encoding="utf-8", errors="replace")
        (stubs / "CharacterProfile.java").write_text(_strip_method(orig, "static CharacterProfile configured(Store store)"), encoding="utf-8")
    stub_files = [stubs / "PlaybackWords.java"] + ([stubs / "CharacterProfile.java"] if cp_src.exists() else [])
    stub_names = {"PlaybackWords.java", "CharacterProfile.java"}
    cands = []
    blocked = []
    for p in sorted(src.rglob("*.java")):
        if p.name in stub_names:
            continue
        text = p.read_text(encoding="utf-8", errors="replace")
        if BLOCKED_IMPORT.search(text):
            blocked.append(p.name)
        else:
            cands.append(p)
    excluded: list[str] = []
    ok = False
    last_err = ""
    for _ in range(16):
        r = run(["javac", "-J-Duser.language=en", "-J-Duser.country=US", "-encoding", "UTF-8", "-nowarn",
                 "-cp", str(json_jar), "-d", str(out)] + [str(f) for f in cands + stub_files], timeout=300)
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
        for f in sorted(drop):
            cands.remove(Path(f))
            excluded.append(Path(f).name)
    log.update({
        "ok": ok,
        "compiled_files": len(cands),
        "excluded_jvm_incompatible": sorted(excluded),
        "blocked_android_imports": sorted(set(blocked))[:60],
        "blocked_count": len(blocked),
        "compiler_error_tail": "" if ok else last_err[-2000:],
        "adapter": "PlaybackWords.Result stub + CharacterProfile with configured(Store) removed + 4 Android-bound classes excluded",
    })
    return ok, out, excluded


def _javac(files: list[Path], cp: str, out: Path, log: dict) -> bool:
    out.mkdir(parents=True, exist_ok=True)
    r = run(["javac", "-J-Duser.language=en", "-J-Duser.country=US", "-encoding", "UTF-8", "-nowarn", "-cp", cp,
             "-d", str(out)] + [str(f) for f in files], timeout=180)
    log["returncode"] = r.returncode
    log["error_tail"] = "" if r.returncode == 0 else r.stderr_text[-2500:]
    return r.returncode == 0


def evaluate_ref(name: str, meta: dict, extracted: Path, workdir: Path, scenarios_path: Path | None,
                 longterm_cfg: Path | None, json_jar: Path, timeout_scen: int = 600, timeout_lt: int = 900) -> dict:
    build_dir = workdir / "build" / name
    build_dir.mkdir(parents=True, exist_ok=True)
    hroot = lab_root() / "BENCHMARK_RUNNER" / "java" / "dev" / "muse" / "plus"
    result = {"name": name, "ref": meta, "build": {}, "legacy": None, "probes": [], "scenario_results": [],
              "longterm": None, "errors": []}
    log: dict = {}
    ok, product_dir, _ = compile_product(extracted, build_dir, json_jar, log)
    result["build"]["product"] = log
    if not ok:
        result["errors"].append("product JVM compile failed")
        return result
    base_cp = str(product_dir) + os.pathsep + str(json_jar)

    # ---- LegacyHarness (reflection baseline; every ref) ----
    legacy_out = build_dir / "legacy"
    llog: dict = {}
    if _javac([hroot / "LegacyHarness.java"], base_cp, legacy_out, llog):
        r = run(["java", "-Xmx768m", "-Dfile.encoding=UTF-8", "-cp", str(legacy_out) + os.pathsep + base_cp,
                 "dev.muse.plus.LegacyHarness"], timeout=300)
        if r.returncode == 0:
            try:
                import json as _json
                result["legacy"] = _json.loads(r.stdout_text)
                llog["ok"] = True
            except Exception as e:
                llog["ok"] = False
                llog["parse_error"] = str(e)
                llog["stdout_tail"] = r.stdout_text[-500:]
        else:
            llog["ok"] = False
            llog["run_error"] = r.stderr_text[-1500:]
    else:
        llog["ok"] = False
    result["build"]["legacy_harness"] = llog

    # ---- QualityHarness (Phase 8 / Phase 9 common profile) ----
    qlog: dict = {}
    has_quality = (extracted / "engawa" / "app" / "src" / "main" / "java" / "dev" / "muse" / "plus" / "ContextEngine.java").exists()
    has_ext = all((extracted / "engawa" / "app" / "src" / "main" / "java" / "dev" / "muse" / "plus" / f).exists()
                  for f in ("ScreenChangeAnalyzer.java", "ApiCostGate.java", "MemoryArchive.java"))
    result["build"]["profile"] = "extended_phase9" if has_ext else ("extended_phase8" if has_quality else "legacy_only")
    if has_quality:
        q_out = build_dir / "quality"
        qfiles = [hroot / "QualityHarness.java"] + ([hroot / "Phase9Ext.java"] if has_ext else [])
        q_cp = base_cp
        if _javac(qfiles, q_cp, q_out, qlog):
            run_cp = str(q_out) + os.pathsep + base_cp
            r = run(["java", "-Xmx1g", "-Dfile.encoding=UTF-8", "-cp", run_cp, "dev.muse.plus.QualityHarness", "probes"], timeout=300)
            if r.returncode == 0:
                try:
                    import json as _json
                    parsed = _json.loads(r.stdout_text)
                    result["probes"] = parsed.get("probes", [])
                    qlog["probes_run"] = True
                except Exception as e:
                    qlog["probes_parse_error"] = str(e)
            else:
                qlog["probes_run_error"] = r.stderr_text[-1500:]
            if scenarios_path and scenarios_path.exists():
                scen_out = build_dir / "scenario_results.json"
                r = run(["java", "-Xmx1g", "-Dfile.encoding=UTF-8", "-cp", run_cp, "dev.muse.plus.QualityHarness",
                         "scenarios", str(scenarios_path), str(scen_out)], timeout=timeout_scen)
                if r.returncode == 0 and scen_out.exists():
                    try:
                        import json as _json
                        result["scenario_results"] = _json.loads(scen_out.read_text(encoding="utf-8"))
                        qlog["scenarios_run"] = len(result["scenario_results"])
                    except Exception as e:
                        qlog["scenarios_parse_error"] = str(e)
                else:
                    qlog["scenarios_run_error"] = (r.stderr_text or r.stdout_text)[-1500:]
            if longterm_cfg and longterm_cfg.exists():
                lt_out = build_dir / "longterm_results.json"
                r = run(["java", "-Xmx2g", "-Dfile.encoding=UTF-8", "-cp", run_cp, "dev.muse.plus.QualityHarness",
                         "longterm", str(longterm_cfg), str(lt_out)], timeout=timeout_lt)
                if r.returncode == 0 and lt_out.exists():
                    try:
                        import json as _json
                        result["longterm"] = _json.loads(lt_out.read_text(encoding="utf-8"))
                        qlog["longterm_run"] = True
                    except Exception as e:
                        qlog["longterm_parse_error"] = str(e)
                else:
                    qlog["longterm_run_error"] = (r.stderr_text or r.stdout_text)[-1500:]
            qlog["ok"] = True
        result["build"]["quality_harness"] = qlog
    return result
