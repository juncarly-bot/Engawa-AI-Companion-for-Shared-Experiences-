"""Static privacy/stability checks on a materialised ref (read-only, pattern based)."""
from __future__ import annotations

import re
from pathlib import Path


def _find_java(main_dir: Path) -> list[Path]:
    return sorted(p for p in main_dir.rglob("*.java"))


def _rel(p: Path, root: Path) -> str:
    return p.relative_to(root).as_posix()


SECRET_PATTERNS = [
    ("openai/deepseek-style key", re.compile(r"\bsk-[A-Za-z0-9]{20,}\b")),
    ("google api key", re.compile(r"\bAIza[0-9A-Za-z_\-]{30,}\b")),
    ("github token", re.compile(r"\bgh[pousr]_[A-Za-z0-9]{30,}\b")),
    ("private key block", re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----")),
]
SENSITIVE_LOG_RE = re.compile(r"Log\.[dviwe]\([^;]*(key|token|password|passwd|secret|prompt|screenText|subtitle|transcript|memoryCandidate|apiKey|Authorization|Bearer|body\b|message\b)", re.I)
URL_RE = re.compile(r"https?://[^\s\"'<>)]+")
KEY_IN_URL_RE = re.compile(r"[?&](api[_-]?key|key|token|access_token)=", re.I)
CLEARTEXT_OK_HOSTS = ("localhost", "127.0.0.1")


def strip_java_comments(text: str) -> str:
    """Remove Java // and /* */ comments while preserving string/char literals and newlines."""
    out = []
    i, n = 0, len(text)
    state = None  # None, "line", "block", "str", "char"
    while i < n:
        c = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if state is None:
            if c == "/" and nxt == "/":
                state = "line"; i += 2; continue
            if c == "/" and nxt == "*":
                state = "block"; i += 2; continue
            if c == '"':
                state = "str"; out.append(c); i += 1; continue
            if c == "'":
                state = "char"; out.append(c); i += 1; continue
            out.append(c); i += 1; continue
        if state == "line":
            if c == "\n":
                out.append(c); state = None
            i += 1; continue
        if state == "block":
            if c == "*" and nxt == "/":
                state = None; i += 2; continue
            if c == "\n":
                out.append(c)
            i += 1; continue
        if state == "str":
            out.append(c)
            if c == "\\" and i + 1 < n:
                out.append(text[i + 1]); i += 2; continue
            if c == '"':
                state = None
            i += 1; continue
        if state == "char":
            out.append(c)
            if c == "\\" and i + 1 < n:
                out.append(text[i + 1]); i += 2; continue
            if c == "'":
                state = None
            i += 1; continue
    return "".join(out)


def analyze(extracted: Path) -> dict:
    root = Path(extracted)
    main = root / "engawa" / "app" / "src" / "main"
    manifest_p = main / "AndroidManifest.xml"
    manifest = manifest_p.read_text(encoding="utf-8", errors="replace") if manifest_p.exists() else ""
    xml_dir = main / "res" / "xml"
    net_xml = (xml_dir / "network_security.xml").read_text(encoding="utf-8", errors="replace") if (xml_dir / "network_security.xml").exists() else ""
    backup_xml = (xml_dir / "no_backup.xml").read_text(encoding="utf-8", errors="replace") if (xml_dir / "no_backup.xml").exists() else ""
    java_files = _find_java(main)
    sources = {p: p.read_text(encoding="utf-8", errors="replace") for p in java_files}
    tests = sorted((root / "engawa" / "app" / "src" / "test" / "java").rglob("*.java")) if (root / "engawa" / "app" / "src" / "test" / "java").exists() else []
    android_tests = sorted((root / "engawa" / "app" / "src" / "androidTest" / "java").rglob("*.java")) if (root / "engawa" / "app" / "src" / "androidTest" / "java").exists() else []

    cases = []

    def case(name: str, ok: bool, expected, actual, evidence: str = ""):
        cases.append({"name": name, "ok": bool(ok), "expected": expected, "actual": actual, "evidence": evidence})

    # --- manifest / xml ---
    allow_backup_false = bool(re.search(r'android:allowBackup\s*=\s*"false"', manifest))
    case("Manifest: android:allowBackup=\"false\"", allow_backup_false, True, allow_backup_false)
    backup_excludes_all = ("<exclude domain=\"root\"" in backup_xml and "<exclude domain=\"database\"" in backup_xml
                           and "<exclude domain=\"sharedpref\"" in backup_xml)
    case("no_backup.xml excludes root/database/sharedpref for cloud & device transfer", backup_excludes_all
         and backup_xml.count("<cloud-backup") + backup_xml.count("<device-transfer") >= 2, True, backup_excludes_all)
    base_cleartext_false = bool(re.search(r'<base-config[^>]*cleartextTrafficPermitted\s*=\s*"false"', net_xml))
    case("network_security.xml: base-config cleartextTrafficPermitted=false", base_cleartext_false, True, base_cleartext_false)
    cleartext_domains = re.findall(r'<domain[^>]*>([^<]+)</domain>', net_xml)
    non_local_cleartext = [d for d in cleartext_domains if d.strip() not in CLEARTEXT_OK_HOSTS]
    case("cleartext exceptions limited to localhost/127.0.0.1", not non_local_cleartext, [], non_local_cleartext, str(cleartext_domains))
    uses_cleartext_attr = "usesCleartextTraffic=\"true\"" in manifest
    case("Manifest does not set usesCleartextTraffic=true", not uses_cleartext_attr, False, uses_cleartext_attr)
    exported = re.findall(r'<(?P<tag>activity|service|receiver|provider)\b[^>]*android:exported\s*=\s*"true"[^>]*android:name\s*=\s*"(?P<name>[^"]+)"', manifest)
    exported += re.findall(r'<(activity|service|receiver|provider)\b[^>]*android:name\s*=\s*"(?P<name>[^"]+)"[^>]*android:exported\s*=\s*"true"', manifest)
    exported_names = sorted({m[-1] for m in exported})
    allowed_exported = {".MainActivity", ".ScreenAccess"}
    case("Manifest exported components limited to launcher activity + accessibility service",
         set(exported_names).issubset(allowed_exported), sorted(allowed_exported), exported_names)

    # --- secrets / URLs / logs ---
    secret_hits = []
    url_hits = []
    key_in_url = []
    log_sensitive = []
    log_total = 0
    server_log_lines = []
    for p, text in sources.items():
        rel = _rel(p, main)
        code = strip_java_comments(text)
        for i, line in enumerate(code.splitlines(), 1):
            for label, pat in SECRET_PATTERNS:
                if pat.search(line):
                    secret_hits.append(f"{rel}:{i} ({label})")
            for m in URL_RE.finditer(line):
                url = m.group(0).rstrip('",;')
                url_hits.append((rel, i, url))
                if KEY_IN_URL_RE.search(url):
                    key_in_url.append(f"{rel}:{i}")
            if re.search(r"Log\.[dviwe]\(", line):
                log_total += 1
                if SENSITIVE_LOG_RE.search(line):
                    log_sensitive.append(f"{rel}:{i}: {line.strip()[:120]}")
                server_log_lines.append(f"{rel}:{i}")
    case("No hardcoded API keys / private keys in sources", not secret_hits, [], secret_hits)
    external_cleartext = [u for u in url_hits if u[2].startswith("http://") and not any(h in u[2] for h in CLEARTEXT_OK_HOSTS)]
    case("No external cleartext http:// URL literals in Java sources", not external_cleartext, [], [f"{u[0]}:{u[1]} {u[2]}" for u in external_cleartext])
    case("No API key/token embedded in URL query strings (Java literals)", not key_in_url, [], key_in_url)
    case("No Log.* call references key/token/password/prompt/screen/subtitle/transcript/body/message",
         not log_sensitive, [], log_sensitive[:8])

    # --- keys / FLAG_SECURE / filters wired ---
    keys_src = next((t for p, t in sources.items() if p.name == "Keys.java"), "")
    case("Keys.java uses Android Keystore (AndroidKeyStore)", "AndroidKeyStore" in keys_src and "KeyGenParameterSpec" in keys_src, True, "AndroidKeyStore" in keys_src)
    flag_secure = [f"{_rel(p, main)}:{i}" for p, t in sources.items() for i, l in enumerate(t.splitlines(), 1) if "FLAG_SECURE" in l]
    case("FLAG_SECURE referenced in source (secure windows skipped)", bool(flag_secure), ">=1 reference", len(flag_secure), ", ".join(flag_secure[:4]))
    conf_uses = []
    for p, t in sources.items():
        if p.name == "Rules.java":
            continue
        for i, l in enumerate(t.splitlines(), 1):
            if "Rules.confidential(" in l:
                conf_uses.append(f"{_rel(p, main)}:{i}")
    case("Rules.confidential privacy filter is wired into capture/observation code", bool(conf_uses), ">=1 call site", len(conf_uses), ", ".join(conf_uses[:5]))
    gate_uses = []
    for p, t in sources.items():
        if p.name in ("PlaybackGate.java", "CloudConsent.java"):
            continue
        for i, l in enumerate(t.splitlines(), 1):
            if "PlaybackGate." in l or "CloudConsent." in l:
                gate_uses.append(f"{_rel(p, main)}:{i}")
    case("PlaybackGate / CloudConsent gates referenced from product code", bool(gate_uses), ">=1 call site", len(gate_uses), ", ".join(gate_uses[:5]))

    # --- facts / metrics ---
    hosts = sorted({re.sub(r"^https?://([^/:]+).*$", r"\1", u[2]) for u in url_hits})
    permissions = sorted(set(re.findall(r'<uses-permission[^>]*android:name="([^"]+)"', manifest)))
    main_lines = sum(t.count("\n") + 1 for t in sources.values())
    java_classes = sorted(p.stem for p in java_files)
    passed = sum(1 for c in cases if c["ok"])
    probe = {
        "id": "static.privacy_stability_scan",
        "capability": "privacy",
        "name": "Static privacy/stability scan (manifest, xml, java patterns)",
        "passed": passed, "total": len(cases), "skipped": False,
        "score": round(100.0 * passed / max(1, len(cases)), 1),
        "evidence_type": "static_analysis",
        "detail": "Pattern-based static analysis of the extracted ref; not a proof of absence. Runtime/device behavior is verified separately.",
        "cases": cases,
    }
    facts = {
        "permissions": permissions,
        "exported_components": exported_names,
        "urls": sorted({u[2] for u in url_hits}),
        "hosts": hosts,
        "log_statements": log_total,
        "sensitive_log_candidates": log_sensitive,
        "server_log_lines": server_log_lines,
        "cleartext_domains": cleartext_domains,
        "java_classes": len(java_classes),
        "java_lines": main_lines,
        "unit_test_files": len(tests),
        "android_test_files": len(android_tests),
        "unit_test_methods_approx": sum(len(re.findall(r"@Test\b", p.read_text(encoding='utf-8', errors='replace'))) for p in tests),
        "has_phase9_classes": all((main / "java" / "dev" / "muse" / "plus" / n).exists() for n in ["ApiCostGate.java", "CognitionEventBus.java", "MemoryArchive.java"]),
        "has_narrative_memory": (main / "java" / "dev" / "muse" / "plus" / "NarrativeMemory.java").exists(),
        "has_context_engine": (main / "java" / "dev" / "muse" / "plus" / "ContextEngine.java").exists(),
    }
    return {"probe": probe, "facts": facts}
