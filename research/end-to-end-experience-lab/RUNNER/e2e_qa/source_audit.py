# -*- coding: utf-8 -*-
"""Static execution-path and wiring audit over the extracted ref's product sources.

This module never executes Android code. It reads the product sources of each git ref and derives:
  * feature reachability statuses (reachable / reachable_if_enabled / unconnected / disabled / mock_only / absent)
  * source evidence (file:line snippets)
  * call-graph facts (e.g. callers of Store.memoryArchive(), legacy-only evaluate() calls, flag writers)
  * settings/flag inventory (read by product vs writable from UI; debug-only; onboarding; never written)
  * deletion / privacy / API / thermal / audio wiring facts

Status vocabulary (per task brief):
  reachable            - reachable from normal user operation without changing a hidden setting
  reachable_if_enabled - reachable after a user-visible setting/permission/consent/model install is enabled
  research_or_test_only- only in research branches / tests / debug-only developer tools
  unconnected          - code exists but no production call path reaches it
  disabled             - explicitly disabled or unreachable because a hard-coded constant blocks it
  mock_only            - only canned/mock response path is reachable
  absent               - class/feature not present in this ref
"""
from __future__ import annotations

import re
from pathlib import Path


def _lines(text: str) -> list[str]:
    return text.replace("\r\n", "\n").replace("\r", "\n").split("\n")


def _snippet(line: str, n: int = 180) -> str:
    return line.strip()[:n]


class RefSources:
    def __init__(self, extracted: Path):
        self.root = Path(extracted)
        self.java_root = self.root / "engawa" / "app" / "src" / "main" / "java" / "dev" / "muse" / "plus"
        self.main_root = self.root / "engawa" / "app" / "src" / "main"
        self.files: dict[str, list[str]] = {}
        if self.java_root.exists():
            for p in sorted(self.java_root.glob("*.java")):
                self.files[p.name] = _lines(p.read_text(encoding="utf-8", errors="replace"))
        self.text: dict[str, str] = {k: "\n".join(v) for k, v in self.files.items()}
        self.manifest = ""
        mf = self.main_root / "AndroidManifest.xml"
        if mf.exists():
            self.manifest = mf.read_text(encoding="utf-8", errors="replace")

    def has(self, cls: str) -> bool:
        return (cls + ".java") in self.files

    def lines_matching(self, pattern: str, files: list[str] | None = None, flags=0) -> list[dict]:
        rx = re.compile(pattern, flags)
        out = []
        for fn in (files or sorted(self.files)):
            if fn not in self.files:
                continue
            for i, line in enumerate(self.files[fn], 1):
                if rx.search(line):
                    out.append({"file": fn, "line": i, "snippet": _snippet(line)})
        return out

    def method_at(self, fn: str, lineno: int) -> str:
        lines = self.files.get(fn, [])
        best = ""
        rx = re.compile(r"^\s{4}(?:@\w+\s+)?(?:[\w<>\[\].]+\s+)+(\w+)\s*\([^;]*\)\s*\{?\s*$")
        for i in range(min(lineno, len(lines)) - 1, -1, -1):
            m = rx.match(lines[i])
            if m and m.group(1) not in ("if", "for", "while", "switch", "catch", "new", "return"):
                return m.group(1)
        return best

    def first(self, fn: str, pattern: str) -> dict | None:
        hits = self.lines_matching(pattern, [fn])
        return hits[0] if hits else None


def _classify_method(fn: str, method: str, text: str) -> str:
    if method in ("developerSettings", "diagnostics", "decisionTrace", "logs"):
        # In Phase 8/9 developerSettings is only invoked inside `if (BuildConfig.DEBUG)`.
        if "BuildConfig.DEBUG" in text and fn == "MainActivity.java":
            return "ui_debug_only"
        return "ui_regular"
    if method == "startOverlay":
        return "onboarding"
    if method == "flashSettings":
        return "consent_dialog"
    if method == "settings":
        return "ui_regular"
    if method in ("supportSettings", "diaryPage", "memories", "narrativeWork"):
        return "ui_regular"
    if fn == "MuseOverlay.java":
        return "runtime_internal"
    return "ui_other"


def _flag_inventory(src: RefSources) -> dict:
    reads: dict[str, list[dict]] = {}
    for fn in sorted(src.files):
        if fn not in ("MainActivity.java", "MuseOverlay.java", "Store.java", "ScreenAccess.java", "PlaybackService.java",
                      "ChatPanel.java", "Ai.java", "AutonomyHost.java", "SettingsMigration.java", "Rules.java"):
            continue
        for i, line in enumerate(src.files[fn], 1):
            for key in re.findall(r"(?:store\.flag|flag)\(\"([A-Za-z0-9_]+)\"", line):
                reads.setdefault(key, []).append({"file": fn, "line": i, "snippet": _snippet(line)})
            for key in re.findall(r"prefs\.getBoolean\(\"([A-Za-z0-9_]+)\"", line):
                reads.setdefault(key, []).append({"file": fn, "line": i, "snippet": _snippet(line)})

    writers: dict[str, list[dict]] = {}

    def add_writer(key: str, fn: str, lineno: int, method: str, kind: str, snippet: str, extra: dict | None = None):
        rec = {"file": fn, "line": lineno, "method": method, "kind": kind, "snippet": _snippet(snippet)}
        if extra:
            rec.update(extra)
        writers.setdefault(key, []).append(rec)

    for fn in ("MainActivity.java", "MuseOverlay.java", "SettingsMigration.java"):
        if fn not in src.files:
            continue
        text = src.text[fn]
        for i, line in enumerate(src.files[fn], 1):
            for m in re.finditer(r"putBoolean\(\"([A-Za-z0-9_]+)\",\s*([^)]*)\)", line):
                key = m.group(1)
                method = src.method_at(fn, i)
                kind = _classify_method(fn, method, text)
                extra = {}
                if fn == "SettingsMigration.java":
                    kind = "migration"
                if key == "ordinaryApps" and fn == "MainActivity.java":
                    kind = "onboarding_wildcard_default_true" if "!legacy" in line and method == "startOverlay" else kind
                    extra["expression"] = m.group(2).strip()
                if fn == "MainActivity.java" and method == "startOverlay" and key != "joinedV1":
                    kind = "onboarding"
                add_writer(key, fn, i, method, kind, line, extra)
            for m in re.finditer(r"putString\(\"([A-Za-z0-9_]+)\"", line):
                key = m.group(1)
                method = src.method_at(fn, i)
                if key in ("mode", "provider", "workTitle", "asrLanguage"):
                    add_writer(key, fn, i, method, _classify_method(fn, method, text), line)
            if "SettingsMigration" in fn and "applyPreset" in text:
                pass
        # helper-based UI writers (addToggleTo/toggle/addFieldTo/addSliderTo/choice)
        for helper, keypos in (("addToggleTo", -1), ("addFieldTo", 0), ("addSliderTo", 0)):
            for m in re.finditer(helper + r"\(([^;]{0,500}?)\);", text, re.DOTALL):
                args = m.group(1)
                literals = re.findall(r'"((?:[^"\\]|\\.)*)"', args)
                if helper == "addToggleTo":
                    if not literals:
                        continue
                    key = literals[-1]
                else:
                    # second argument is key
                    lits = [x for x in literals if re.fullmatch(r"[A-Za-z0-9_]+", x)]
                    if not lits:
                        continue
                    key = lits[0]
                lineno = text[:m.start()].count("\n") + 1
                method = src.method_at(fn, lineno)
                kind = _classify_method(fn, method, text)
                if helper == "addToggleTo" and fn == "MainActivity.java" and method == "settings":
                    # conditional toggle observeVision is still regular UI (conditionally rendered)
                    pass
                if helper == "addToggleTo" and method == "developerSettings":
                    kind = "ui_debug_only" if "BuildConfig.DEBUG" in text else "ui_regular"
                add_writer(key, fn, lineno, method, kind, m.group(0).replace("\n", " ")[:180])
        # main's toggle() helper
        for m in re.finditer(r"^\s*toggle\(\"[^\"]*\",\s*\"([A-Za-z0-9_]+)\"\)", text, re.M):
            pass
        for m in re.finditer(r"toggle\(\"([^\"]*)\",\s*\"([A-Za-z0-9_]+)\"\)", text):
            key = m.group(2)
            lineno = text[:m.start()].count("\n") + 1
            method = src.method_at(fn, lineno)
            add_writer(key, fn, lineno, method, _classify_method(fn, method, text), m.group(0))
        # choice() fields: "key", new String[]{...}
        for m in re.finditer(r"choice\(\"[^\"]*\",\s*\"([A-Za-z0-9_]+)\"", text):
            key = m.group(1)
            lineno = text[:m.start()].count("\n") + 1
            method = src.method_at(fn, lineno)
            add_writer(key, fn, lineno, method, _classify_method(fn, method, text), m.group(0))
        # field(..., "key", "...")
        for m in re.finditer(r"field\(\"[^\"]*\",\s*\"([A-Za-z0-9_]+)\"", text):
            key = m.group(1)
            lineno = text[:m.start()].count("\n") + 1
            method = src.method_at(fn, lineno)
            add_writer(key, fn, lineno, method, _classify_method(fn, method, text), m.group(0))

    # onboarding extra defaults written in a loop over key names
    if "MainActivity.java" in src.files:
        t = src.text["MainActivity.java"]
        for m in re.finditer(r"new String\[\]\{\"sampleViewing\",\"observeVision\",\"yamnet\",\"playbackWords\"\}", t):
            lineno = t[:m.start()].count("\n") + 1
            method = src.method_at("MainActivity.java", lineno)
            for key in ("sampleViewing", "observeVision", "yamnet", "playbackWords"):
                add_writer(key, "MainActivity.java", lineno, method, "onboarding",
                           "onboarding initializes sampleViewing/observeVision/yamnet/playbackWords when absent")

    all_keys = sorted(set(reads) | set(writers))
    inventory = {}
    for key in all_keys:
        w = writers.get(key, [])
        kinds = sorted({x["kind"] for x in w})
        if not w:
            classification = "read_only_never_written_in_ui"
            if key in ("researchPerceptionModules",):
                classification = "research_unexposed_flag"
        elif kinds == ["ui_debug_only"]:
            classification = "ui_debug_only"
        elif "ui_debug_only" in kinds and not any(k in kinds for k in ("ui_regular", "onboarding", "consent_dialog")):
            classification = "ui_debug_only"
        elif "onboarding" in kinds and not any(k in kinds for k in ("ui_regular", "consent_dialog", "ui_debug_only")):
            classification = "ui_onboarding_only"
        elif any(k in kinds for k in ("ui_regular", "consent_dialog")):
            classification = "ui_reachable"
        else:
            classification = "other:" + ",".join(kinds)
        inventory[key] = {
            "classification": classification,
            "reader_files": sorted({r["file"] for r in reads.get(key, [])}),
            "read_count": len(reads.get(key, [])),
            "writers": w,
            "onboarding_sets": any(x["kind"] == "onboarding" for x in w),
            "debug_only_writers": [x for x in w if x["kind"] == "ui_debug_only"],
        }
    # default-on flags from onboarding dialog choices
    onboarding_defaults = {}
    if "MainActivity.java" in src.files:
        t = src.text["MainActivity.java"]
        m = re.search(r"boolean\[\]\s*choices\s*=\s*\{([^}]*)\}", t)
        if m:
            onboarding_defaults["choices_expression"] = m.group(1).strip()
            onboarding_defaults["observe_default_true"] = 'getBoolean("observe", true)' in m.group(1)
            onboarding_defaults["audioContext_default_true"] = 'getBoolean("audioContext", true)' in m.group(1)
            onboarding_defaults["tools_default_true"] = 'getBoolean("tools", true)' in m.group(1)
        onboarding_defaults["ordinaryApps_wildcard_default_true"] = bool(re.search(
            r"putBoolean\(\"ordinaryApps\",\s*store\.prefs\.getBoolean\(\"ordinaryApps\",\s*!legacy\)\)", t))
        onboarding_defaults["legacy_expression"] = bool(re.search(
            r"boolean\s+legacy\s*=\s*store\.prefs\.contains\(\"allow\"\)\s*\|\|\s*store\.prefs\.contains\(\"ordinaryApps\"\)", t))
        onboarding_defaults["sets_mode"] = bool(re.search(r"startOverlay[\s\S]{0,2500}?putString\(\"mode\"", t))
    return {
        "flags": inventory,
        "onboarding_defaults": onboarding_defaults,
        "read_only_flags": sorted(k for k, v in inventory.items() if v["classification"] in ("read_only_never_written_in_ui", "research_unexposed_flag")),
        "debug_only_flags": sorted(k for k, v in inventory.items() if v["classification"] == "ui_debug_only"),
        "onboarding_only_flags": sorted(k for k, v in inventory.items() if v["classification"] == "ui_onboarding_only"),
    }


def _call_graph(src: RefSources) -> dict:
    out: dict = {}
    # memory archive wiring
    ma_raw = src.lines_matching(r"[^A-Za-z0-9_]memoryArchive\s*\(", [f for f in src.files if f != "Store.java"])
    ma = [h for h in ma_raw if not h["snippet"].strip().startswith(("*", "//"))]
    ma_all = src.lines_matching(r"[^A-Za-z0-9_]memoryArchive\s*\(", None)
    out["memory_archive"] = {
        "callers_outside_store": ma,
        "all_references": ma_all,
        "connected": len(ma) > 0,
        "class_present": src.has("MemoryArchive"),
        "mark_deleted_fallback": src.lines_matching(r"MemoryArchive\.markDeleted", ["Store.java"])[:4],
    }
    # echo guard & mic
    echo = src.lines_matching(r"AudioEchoGuard|echoGuard|echoDecision|echoSummary", ["PlaybackService.java"])
    echo_decision_reads = [h for h in echo if re.search(r"echoDecision\(\)|echoSummary\(\)", h["snippet"])
                           and "return" in h["snippet"] and "{" not in h["snippet"]]
    out["audio_echo"] = {
        "present": src.has("AudioEchoGuard"),
        "playback_lines": echo[:20],
        "inputs_mic_false_call": src.lines_matching(r"new AudioEchoGuard\.Inputs\(\s*false\s*,", ["PlaybackService.java"]),
        "decision_consumed_outside_playback": src.lines_matching(r"echoDecision\(\)|echoSummary\(\)", None),
        "mic_capture_lines": src.lines_matching(r"AudioSource\.MIC|MediaRecorder|setAudioSource\(", None),
        "playback_capture_config": src.lines_matching(r"setAudioPlaybackCaptureConfig|AudioPlaybackCaptureConfiguration", ["PlaybackService.java"])[:4],
        "playback_service_present": src.has("PlaybackService"),
    }
    # uncertainty policy
    out["uncertainty"] = {
        "class_present": src.has("UncertaintyPolicy"),
        "refs_outside_self": src.lines_matching(r"UncertaintyPolicy", [f for f in src.files if f != "UncertaintyPolicy.java"]),
        "perception_uncertainty_calls": src.lines_matching(r"PerceptionIntegration\.uncertainty\s*\(|UncertaintyPolicy\.assess\s*\(", None),
        "perception_integration_uncertainty_def": src.lines_matching(r"static UncertaintyPolicy\.Assessment uncertainty\(", ["PerceptionIntegration.java"]),
    }
    # legacy-only evaluate() calls in MuseOverlay
    legacy: dict = {"present": "MuseOverlay.java" in src.files and "NarrativeMemory.java" in src.files}
    if legacy["present"]:
        lines = src.files["MuseOverlay.java"]
        autoline = None
        eval_line = None
        for i, line in enumerate(lines, 1):
            if re.search(r"private void evaluate\(", line):
                eval_line = i
            if eval_line and i > eval_line and re.search(r"if\s*\(\s*autonomous\(\)\s*\)", line):
                autoline = i
                break
        legacy["evaluate_line"] = eval_line
        legacy["autonomous_early_return_line"] = autoline
        for key, pat in (("takeResume_calls", r"\.takeResume\("), ("reappearance_calls", r"\.reappearance\("),
                         ("narrative_context_calls", r"narrative\.context\("),
                         ("observation_workTitle_calls", r"ObservationDecision\.workTitle\("),
                         ("presenceTick_calls", r"presenceTick\("),
                         ("autonomous_observe_call", r"autonomy\.observe\(")):
            hits = src.lines_matching(pat, ["MuseOverlay.java"])
            for h in hits:
                h["inside_legacy_after_autonomous_return"] = bool(autoline and h["line"] > autoline)
            legacy[key] = hits
        legacy["mem_archive_in_overlay"] = src.lines_matching(r"MemoryArchive|memoryArchive", ["MuseOverlay.java"])
    out["legacy_path"] = legacy
    # deletion order facts
    out["deletion_order"] = {
        "muse_overlay_on_destroy": src.lines_matching(r"autonomy\.close\(\)|LifeHost\.owns\(|saveNarrative\.run\(\)|store\.clearAll\(\)|LifeHost\.reset\(\)", ["MuseOverlay.java", "MainActivity.java"]),
        "autonomy_close": src.lines_matching(r"void close\(\)|worker\.execute\(this::save\)|worker\.shutdown\(\)|private void save\(\)", ["AutonomyHost.java"]),
        "clear_all": src.lines_matching(r"void clearAll\(\)|archive = null|prefs\.edit\(\)\.clear", ["Store.java"]),
        "store_delete": src.lines_matching(r"void delete\(long id\)|markDeleted", ["Store.java"]),
        "narrative_index_entries": src.lines_matching(r"void indexEntries\(|recall\.remove\(", ["NarrativeMemory.java"])[:8],
    }
    # privacy/rules
    out["privacy"] = {
        "rules_deny_line": src.first("Rules.java", r"permittedPackage\("),
        "rules_wildcard_line": src.first("Rules.java", r"\"\\*\"\.equals\(allow\)|\"\*\"\.equals\(allow\)"),
        "screen_target_permitted": src.lines_matching(r"store\.permitted\(pkg\)", ["ScreenAccess.java"]),
        "screen_ime_block": src.lines_matching(r"TYPE_INPUT_METHOD", ["ScreenAccess.java"]),
        "screen_confidential": src.lines_matching(r"Rules\.confidential", ["ScreenAccess.java"]),
        "cloud_consent": src.lines_matching(r"offline\(\)|shareContext\(\)|mock|deviceMode", ["CloudConsent.java"])[:8],
        "endpoint_check": src.lines_matching(r"requireLocal|https|local\(", ["Rules.java"])[:8],
    }
    # api/conversation wiring
    out["api"] = {
        "mock_default_reads": len(src.lines_matching(r'store\.text\("mode",\s*"mock"\)', None)),
        "mode_ui_lines": src.lines_matching(r"modeVals|modeLabels|choice\(\"モデル切替\"", ["MainActivity.java"]),
        "onboarding_sets_mode": src.lines_matching(r"startOverlay[\s\S]*putString\(\"mode\"", None) and False,
        "device_refusal": src.lines_matching(r"DEVICE_ONLY|端末内のみで過ごしています", ["Ai.java"])[:4],
        "mock_canned": src.lines_matching(r"private static String mock\(|【モック】", ["Ai.java"])[:6],
        "online_share_gate": src.lines_matching(r"shareContext|localMode|mock", ["Ai.java"])[:14],
        "embedded_engine_present": src.has("EmbeddedEngine"),
        "autonomy_host_present": src.has("AutonomyHost"),
        "autonomous_condition": src.lines_matching(r"private boolean autonomous\(\)", ["MuseOverlay.java"]),
        "work_title_writers": src.lines_matching(r"\"workTitle\"", None),
        "chat_speak": src.lines_matching(r"voice\.speak|Ai\.run\(", ["ChatPanel.java"])[:8],
        "speech_reader_wiring": src.lines_matching(r"overlay\.sharedComment|store\.flag\(\"extract\"\)|store\.flag\(\"screenCandidates\"\)", ["ChatPanel.java", "MuseOverlay.java"])[:10],
        "legacy_context_calls": src.lines_matching(r"narrative\.context\(|takeResume\(|reappearance\(", ["MuseOverlay.java"]),
    }
    # thermal / battery
    out["thermal_battery"] = {
        "conserve_lines": src.lines_matching(r"conserveObservationPower|isPowerSaveMode|BATTERY_PROPERTY_CAPACITY", ["MuseOverlay.java", "PlaybackService.java"]),
        "thermal_lines": src.lines_matching(r"getCurrentThermalStatus", ["MuseOverlay.java"]),
        "adaptive_turbo": src.has("AdaptiveTurbo"),
        "turbo_slow": src.lines_matching(r"mustSlow|SLOW_MS|thermalWarning", ["AdaptiveTurbo.java"])[:6],
        "playback_battery_drop": src.lines_matching(r"isPowerSaveMode", ["PlaybackService.java"]),
        "noop_text": src.lines_matching(r"conserveObservationPower\(\)\s*\{|eligible\(\)\s*\{", ["MuseOverlay.java"]),
    }
    # memory subsystem wiring
    out["memory"] = {
        "narrative_memory_present": src.has("NarrativeMemory"),
        "memory_archive_present": src.has("MemoryArchive"),
        "store_add_callers": src.lines_matching(r"\.add\(\"", None)[:40],
        "user_comment_callers": src.lines_matching(r"userComment\(", None),
        "extract_reader": src.lines_matching(r'flag\("extract"\)', None),
        "screen_candidates_reader": src.lines_matching(r'flag\("screenCandidates"\)', None),
        "work_title_reader": src.lines_matching(r'"workTitle"', ["MuseOverlay.java", "MainActivity.java", "Store.java"])[:20],
        "store_related_depth": src.lines_matching(r"List<JSONObject> related\(|MemoryRank\.score", ["Store.java", "ContextData.java"]),
    }
    # screen / ocr / audio features
    out["perception"] = {
        "screen_access_present": src.has("ScreenAccess.java"),
        "take_screenshot": src.lines_matching(r"takeScreenshotOfWindow", ["ScreenAccess.java"]),
        "mlkit_ocr": src.lines_matching(r"TextRecognition\.getClient|TextRecognizer", ["ScreenAccess.java"])[:6],
        "grid_analyzer": src.has("ScreenChangeAnalyzer"),
        "visual_stats": src.has("VisualStats"),
        "context_engine": src.has("ContextEngine"),
        "perception_packet": src.has("PerceptionPacket"),
        "screen_change_in_overlay": src.lines_matching(r"ScreenChangeAnalyzer", ["MuseOverlay.java", "ScreenAccess.java"])[:4],
        "playback_words": src.has("PlaybackWords"),
        "silero_vad": src.has("SileroVad") or src.has("SileroVadGate"),
        "yamnet": src.has("YamNet"),
        "sound_model": src.lines_matching(r"https://|SHA|sha", ["SoundModel.java"])[:10],
        "onboarding_observe_requires_a11y": src.lines_matching(r"ACTION_ACCESSIBILITY_SETTINGS", ["MainActivity.java"])[:4],
        "overlay_start_requires_draw": src.lines_matching(r"canDrawOverlays", ["MainActivity.java", "MuseOverlay.java"])[:6],
    }
    out["body_emotion"] = {
        "body_presence": src.has("BodyPresence"),
        "body_reflex": src.has("BodyReflex"),
        "emotion_continuity": src.has("EmotionContinuity"),
        "mood": src.has("Mood"),
        "presence_tick_calls": src.lines_matching(r"presenceTick\(", ["MuseOverlay.java"]),
    }
    return out


def analyze_ref(extracted: Path, role: str, label: str) -> dict:
    src = RefSources(extracted)
    classes = sorted(n[:-5] for n in src.files)
    loc = sum(len(v) for v in src.files.values())
    flags = _flag_inventory(src)
    cg = _call_graph(src)
    onboarding = flags["onboarding_defaults"]
    default_mode = "mock" if re.search(r'store\.text\("mode",\s*"mock"\)', src.text.get("MuseOverlay.java", "")) else "unknown"
    overlay_text = src.text.get("MuseOverlay.java", "")
    main_text = src.text.get("MainActivity.java", "")
    legacy = cg.get("legacy_path", {})
    presence_calls = cg["body_emotion"].get("presence_tick_calls", [])
    presence_requires_autonomous = bool(re.search(r"if\s*\(\s*autonomous\(\)\s*&&\s*eligible\(\)\s*\)", overlay_text))
    echo = cg["audio_echo"]
    echo_consumed = False
    for h in echo.get("decision_consumed_outside_playback", []):
        # method declarations getters are not consumption; only count references outside PlaybackService.java
        if h["file"] != "PlaybackService.java":
            echo_consumed = True
    mic_present = len(echo.get("mic_capture_lines", [])) > 0
    echo_call_false = len(echo.get("inputs_mic_false_call", [])) > 0
    memory_archive_connected = cg["memory_archive"]["connected"]
    uncertainty_connected = any(h["file"] not in ("UncertaintyPolicy.java", "PerceptionIntegration.java")
                                for h in cg["uncertainty"].get("refs_outside_self", [])) or any(
        h["file"] not in ("UncertaintyPolicy.java", "PerceptionIntegration.java")
        for h in cg["uncertainty"].get("perception_uncertainty_calls", []))
    # static facts used by feature status rules
    main = not (src.has("AutonomyHost") or src.has("PerceptionPacket"))
    facts = {
        "java_files": len(src.files),
        "loc": loc,
        "classes": classes,
        "default_mode": default_mode,
        "onboarding": onboarding,
        "flags_summary": {
            "read_only": flags["read_only_flags"],
            "debug_only": flags["debug_only_flags"],
            "onboarding_only": flags["onboarding_only_flags"],
        },
        "legacy_only_evaluate_calls": {
            "takeResume": any(h.get("inside_legacy_after_autonomous_return") for h in legacy.get("takeResume_calls", [])),
            "reappearance": any(h.get("inside_legacy_after_autonomous_return") for h in legacy.get("reappearance_calls", [])),
            "narrative_context": any(h.get("inside_legacy_after_autonomous_return") for h in legacy.get("narrative_context_calls", [])),
            "work_title_pending": any(h.get("inside_legacy_after_autonomous_return") for h in legacy.get("observation_workTitle_calls", [])),
        },
        "reappearance_v3_wired": (not main) and any(not h.get("inside_legacy_after_autonomous_return", False) for h in legacy.get("reappearance_calls", [])),
        "take_resume_v3_wired": (not main) and any(not h.get("inside_legacy_after_autonomous_return", False) for h in legacy.get("takeResume_calls", [])),
        "narrative_context_v3_wired": (not main) and any(not h.get("inside_legacy_after_autonomous_return", False) for h in legacy.get("narrative_context_calls", [])),
        "presence_requires_autonomous": presence_requires_autonomous,
        "echo_mic_false_constant": echo_call_false,
        "echo_decision_consumed": echo_consumed,
        "microphone_capture_present": mic_present,
        "memory_archive_connected": memory_archive_connected,
        "uncertainty_connected": uncertainty_connected,
        "work_title_debug_only": "workTitle" in flags["debug_only_flags"] or (
            "workTitle" in flags["flags"] and all(x["kind"] == "ui_debug_only" for x in flags["flags"]["workTitle"]["writers"])
        ) if "workTitle" in flags["flags"] else False,
        "extract_never_written": "extract" in flags["flags"] and not flags["flags"]["extract"]["writers"],
        "screen_candidates_debug_only": "screenCandidates" in flags["debug_only_flags"],
        "ordinary_apps_wildcard_default": onboarding.get("ordinaryApps_wildcard_default_true", False),
        "onboarding_sets_mode": onboarding.get("sets_mode", False),
        "embedded_engine_present": src.has("EmbeddedEngine"),
        "autonomy_host_present": src.has("AutonomyHost"),
        "perception_packet_present": src.has("PerceptionPacket"),
        "screen_change_present": src.has("ScreenChangeAnalyzer"),
        "body_presence_present": src.has("BodyPresence"),
        "memory_archive_present": src.has("MemoryArchive"),
        "nar_memory_present": src.has("NarrativeMemory"),
        "companion_memory_present": src.has("CompanionMemory"),
        "episodic_engine_present": (src.root / "engawa" / "app" / "src" / "main" / "java" / "dev" / "engawa" / "episodic" / "EpisodicMemoryEngine.java").exists(),
        "memory_search_default_legacy": bool(re.search(r"text\(PREF_MODE,\s*MODE_LEGACY\)|getString\(\"memorySearchMode\",\s*\"legacy\"\)", src.text.get("CompanionMemory.java", ""))),
        "memory_search_toggle_ui": bool(re.search(r"setSearchMode\(", src.text.get("MainActivity.java", ""))),
        "personality_layer_present": src.has("PersonalityLayer"),
        "personality_flags_default_on": bool(re.search(r"getBoolean\(\"personalityLabBudgets\",\s*true\)", src.text.get("AutonomyHost.java", ""))),
        "audio_pacing_present": src.has("AudioPacing"),
        "pending_speech_queue_present": src.has("PendingSpeechQueue"),
        "conversation_guard_present": src.has("ConversationGuard"),
        "playback_service_present": src.has("PlaybackService"),
        "playback_words_present": src.has("PlaybackWords"),
        "yamnet_present": src.has("YamNet"),
        "vad_present": src.has("SileroVad") or src.has("SileroVadGate"),
        "screen_access_present": src.has("ScreenAccess"),
        "mlkit_ocr": any("TextRecognition.getClient" in l for l in src.files.get("ScreenAccess.java", [])),
        "media_projection_lines": src.lines_matching(r"createScreenCaptureIntent|MediaProjection", ["MainActivity.java", "PlaybackService.java"])[:6],
        "stop_all_sets_observe_false": bool(re.search(r"private void stopAll\(\)\s*\{[\s\S]{0,900}?putBoolean\(\"observe\",\s*false\)", main_text)),
        "stop_all_present": bool(re.search(r"private void stopAll\(\)", main_text)),
        "build_debug_guard": "if (BuildConfig.DEBUG)" in main_text,
    }
    inventory = {
        "role": role, "label": label,
        "facts": facts,
        "flags": flags,
        "call_graph": cg,
        "feature_statuses": build_feature_statuses(src, facts, cg, flags),
    }
    return inventory


def _ev(hits: list[dict], limit: int = 4) -> list[dict]:
    return hits[:limit]


def build_feature_statuses(src: RefSources, f: dict, cg: dict, flags: dict) -> dict:
    p8plus = f["autonomy_host_present"] or f["perception_packet_present"]
    p9 = f["body_presence_present"] or f["screen_change_present"]
    main = not p8plus
    onboarding = f["onboarding"]
    flag = flags["flags"]

    def writers(key):
        return flag.get(key, {}).get("writers", [])

    def reader_files(key):
        return flag.get(key, {}).get("reader_files", [])

    status: dict[str, dict] = {}

    def put(name, st, note, evidence):
        status[name] = {"status": st, "notes": note, "evidence": evidence}

    # 1 screen recognition
    if main:
        put("screen_recognition", "reachable_if_enabled",
            "Accessibility service + takeScreenshotOfWindow + ML Kit OCR exist. observe flag and allow-list are manual settings; allow list defaults empty (no wildcard onboarding). Real device capture/OCR unverified (only pure-Java rules measured).",
            _ev(src.lines_matching(r"takeScreenshotOfWindow|store\.permitted\(pkg\)|toggle\(\"画面観察を有効にする\"", ["ScreenAccess.java", "MainActivity.java"])))
    else:
        put("screen_recognition", "reachable_if_enabled",
            "Onboarding defaults observe=true (with accessibility permission) and ordinaryApps wildcard=true; ScreenAccess captures via Accessibility takeScreenshotOfWindow; Phase 9 adds 32x18 grid ScreenChangeAnalyzer in the capture path."
            + (" Phase 10 Rules.permittedPackage filters sensitive package categories even under wildcard (REG-F007 behavior_ok); S6 real-media privacy checks pass." if f.get("companion_memory_present") else "")
            + " Real-device ML Kit/MediaProjection behavior unverified.",
            _ev(src.lines_matching(r"takeScreenshotOfWindow|grid|screenGrid|ordinaryApps", ["ScreenAccess.java", "MainActivity.java"])))
    # 2 OCR
    put("ocr", "reachable_if_enabled" if f["mlkit_ocr"] else "absent",
        ("ML Kit Japanese/Chinese TextRecognizer is called inside ScreenAccess.capture. OCR runs on device only when screen observation captures an allowed window. Real ML Kit accuracy is unverified (JVM uses authored OCR proxy text)."
         if f["mlkit_ocr"] else "No OCR implementation present."),
        _ev(src.lines_matching(r"TextRecognition\.getClient|ocr\.process", ["ScreenAccess.java"])))
    # 3 VAD
    if f["vad_present"]:
        put("vad", "reachable_if_enabled",
            "Silero VAD v5 (sherpa-onnx) runs on playback-audio capture blocks in PlaybackService (not on a microphone). Requires observe + audioContext + RECORD_AUDIO + MediaProjection; native model execution unverified on JVM.",
            _ev(cg["audio_echo"].get("playback_lines", [])[:2] + src.lines_matching(r"SileroVadGate\.of|vadGate\.accept", ["PlaybackService.java"])))
    else:
        put("vad", "absent", "No Silero VAD or playback-capture VAD in this ref.", [])
    # 4 ASR
    if f["playback_words_present"]:
        put("asr", "reachable_if_enabled",
            "PlaybackWords (SenseVoice via sherpa-onnx) decodes VAD-gated playback audio only (no microphone path). Requires audioContext/observe, RECORD_AUDIO, MediaProjection, model download (~240 MB) and hidden flag playbackWords (set true by fresh onboarding only). User voice input is a separate push-to-talk OS SpeechRecognizer in ChatPanel. Native decode unverified.",
            _ev(src.lines_matching(r"new PlaybackWords|words\.start|PlaybackWords", ["PlaybackService.java"])[:3] + src.lines_matching(r"createOnDeviceSpeechRecognizer|ACTION_RECOGNIZE_SPEECH", ["MainActivity.java"])[:2]))
    else:
        put("asr", "absent",
            "No playback ASR (PlaybackWords/SenseVoice). Only push-to-talk OS SpeechRecognizer for chat input exists (no continuous/real-time ASR).",
            _ev(src.lines_matching(r"createOnDeviceSpeechRecognizer|ACTION_RECOGNIZE_SPEECH", ["MainActivity.java"])[:3]))
    # 5 acoustic classification
    if f["yamnet_present"]:
        put("acoustic_classification", "reachable_if_enabled",
            "YamNet TFLite is wired in PlaybackService for playback audio blocks when the yamnet flag is on (fresh onboarding only sets it; flag has no UI toggle) and the 4.1 MB model is downloaded. Native inference unverified.",
            _ev(src.lines_matching(r"new YamNet|yamnet\.tflite|SoundModel\.yam|flag\(\"yamnet\"\)", ["PlaybackService.java", "SoundModel.java", "MuseOverlay.java"])))
    else:
        put("acoustic_classification", "absent", "No acoustic classifier present.", [])
    # 6 memory save - split sub features
    phase10_mem = bool(f.get("companion_memory_present"))
    if main:
        put("memory_save", "reachable_if_enabled",
            "Manual memory add + chat memory extraction (extract toggle in settings) + screen memory candidates (screenCandidates toggle) write Store entries. No NarrativeMemory/MemoryArchive.",
            _ev(src.lines_matching(r"toggle\(\"[^\"]*記憶オ[^\"]*保存|screenCandidates|extract|store\.add\(", ["MainActivity.java", "MuseOverlay.java"])[:4]))
    else:
        put("memory_save", "reachable_if_enabled",
            "Manual memory add, chat history storage and (with history) saved chat are reachable. BUT screen memory candidates and workTitle are in DEBUG-only developer settings; chat extraction flag `extract` is never writable from UI (dead); per-work NarrativeMemory needs workTitle (debug-only) -> effectively unreachable in release; "
            + ("Phase 10 adds CompanionMemory/EpisodicMemoryEngine writes on chat save, co-viewing observations and memory-sink mirroring (Android SQLite episodic DB; JVM unverified)." if phase10_mem
               else "Phase 9 MemoryArchive is unconnected."),
            _ev(src.lines_matching(r"flag\(\"screenCandidates\"\)|flag\(\"extract\"\)|\"workTitle\"|flag\(\"narrativeMemory\"\)|CompanionMemory\.get", ["ChatPanel.java", "MuseOverlay.java", "MainActivity.java", "AutonomyHost.java"])[:5]))
    # 7 memory recall
    if main:
        put("memory_recall", "reachable_if_enabled",
            "Store.related / MemoryRank retrieval is used by chat context; no NarrativeMemory/MemoryArchive. 1-kanji queries fail in Rules/MemoryRank (measured in regression).",
            _ev(src.lines_matching(r"related\(|MemoryRank\.score", ["Store.java", "ChatPanel.java", "ContextData.java"])))
    else:
        extra = []
        if f["legacy_only_evaluate_calls"]["narrative_context"]:
            extra.append("NarrativeMemory.context() is only called in legacy evaluate() after the autonomous() early return")
        if f["memory_archive_connected"]:
            extra.append("MemoryArchive is called" + (" via CompanionMemory" if phase10_mem else ""))
        else:
            extra.append("MemoryArchive.search has zero production callers (unconnected)")
        if phase10_mem:
            extra.append("Phase 10 CompanionMemory search (legacy default / episodic / shadow toggle in 記憶管理UI) + promptContext in cloud think only; EpisodicMemoryEngine over AndroidSqliteStore is not JVM-executed")
        put("memory_recall", "reachable_if_enabled",
            "Reachable retrieval is Store.related/MemoryRank (chat context) + Diary search; MemoryRank/Rules drop 1-kanji queries. " + "; ".join(extra) + ". The rich narrative recall/resume/reappearance pipeline is legacy-only (mock/legacyCompanion) and is NOT injected into the v3 device/cloud prompt.",
            _ev(src.lines_matching(r"narrative\.context\(|\.takeResume\(|\.reappearance\(|MemoryRank\.score|related\(|CompanionMemory\.get", ["MuseOverlay.java", "Store.java", "ChatPanel.java", "AutonomyHost.java"])[:5]))
    # 8 personality
    put("personality", "reachable_if_enabled",
        ("CharacterProfile/Prompts and AutonomyPersona/PersonaLines exist. In Phase 8/9 the v3 persona prompt is used for cloud think calls; device-only mode has local templates/body. Mock default shows canned lines."
         + (" Phase 10 adds PersonalityLayer/conversation guards and fixes the PersonaLines plain-mode leak (F-017 regression behavior_ok; personality_conversation_guard is static-only/unverified on device)." if f.get("personality_layer_present") else " PersonaLines plain-mode leak measured (F-017).")
         if not main else "CharacterProfile/Prompts reachable in chat/observe; embedded Qwen model requires download."),
        _ev(src.lines_matching(r"AutonomyPersona|PersonaLines|CharacterProfile\.configured|systemPrompt|Prompts\.common", ["Ai.java", "AutonomyHost.java", "MuseOverlay.java"])[:3]))
    # 9 emotion
    put("emotion", "reachable",
        "Mood/Miru/Appraisal/EmotionContinuity are updated by overlay events in every mode (mock included) once overlay permission is granted. Pure-Java expressions measured; rendering unverified.",
        _ev(src.lines_matching(r"mood\.event\(|EmotionContinuity|mood\.expression\(", ["MuseOverlay.java", "Mood.java"])[:3]))
    # 10 conversation
    if main:
        put("conversation", "reachable_if_enabled",
            "ChatPanel sends to Ai.run. Default mode is mock (canned replies). Real conversation needs embedded Qwen model download (local) or cloud/local API. UI offers mode selection in settings.",
            _ev(src.lines_matching(r"mode.*mock|chat", ["Ai.java", "ChatPanel.java", "MainActivity.java"])[:4]))
    else:
        put("conversation", "reachable_if_enabled",
            "Default fresh install is mode=mock (canned replies 【モック】). Real user conversation requires cloud AI + API key + shareContext (paid API) or external local URL (localhost). Device-only mode ('端末内のみ') refuses chat with DEVICE_ONLY. No on-device generative conversation is available in this ref.",
            _ev(src.lines_matching(r"DEVICE_ONLY|mock\(|modeVals|\"device\"|provider|encryptedKey", ["Ai.java", "MainActivity.java", "ChatPanel.java"])[:5]))
    # 11 api request
    put("api_request", "reachable_if_enabled",
        ("Ai.online calls cloud/local endpoints only outside mock; CloudConsent requires generative mode, shareContext consent, not offline and pinned DeepSeek key for Flash; external endpoints must be HTTPS, local mode loopback only; keys in Android Keystore. Default mock performs 0 network calls."
         if not main else "Ai.online supports cloud/local/embedded. Cloud/local HTTP gated by shareContext/offline/HTTPS/localhost; embedded Qwen runs locally after model download."),
        _ev(src.lines_matching(r"CloudConsent|Rules\.endpoint|store\.flag\(\"shareContext\"\)|mock\(request\)", ["Ai.java", "CloudConsent.java", "Rules.java"])[:4]))
    # 12 body reaction
    put("body_reaction", "reachable" if not p9 else "reachable_if_enabled",
        ("Mood-driven expressions/gestures + BodyReflex run on screen/audio events; Phase 9 BodyPresence is only invoked inside `if (autonomous() && eligible())` (requires mode != mock; default mock skips it). BodyPresence treats outcome boolean as 'win' for both win/loss (measured)."
         if not main else "Mood-driven expressions/gestures and LifeEngine are reachable in overlay."),
        _ev(src.lines_matching(r"presenceTick\(|fastBody\(|express\(|gesture\(", ["MuseOverlay.java"])[:4]))
    # 13 restart
    put("restart", "reachable",
        "SQLite (entries/narrative/api_usage) + SharedPreferences persist settings, conversation, diary, life/mood, NarrativeMemory and AutonomyHost state (autonomy:v3). Resume/consume details: NarrativeMemory resume is legacy-only; AutonomyHost saves every 60s and asynchronously in onDestroy.",
        _ev(src.lines_matching(r"onCreate|autonomy\.close\(|store\.narrative\(\)\.write|MemoryArchive|lifeState", ["MuseOverlay.java", "AutonomyHost.java", "Store.java"])[:4]))
    # 14 deletion
    stop_note = "stopAll sets observe=false." if f["stop_all_sets_observe_false"] else "stopAll does NOT clear observe/audioContext flags (consent toggle stays ON after '即時停止')."
    ma_delete_note = ("MemoryArchive is connected via CompanionMemory (Phase 10)." if f["memory_archive_connected"] and phase10_mem else "MemoryArchive is unconnected.")
    put("deletion", "reachable",
        "Memory edit dialog deletes single entries (Store.delete + Diary.forgetSource); work view deletes NarrativeMemory work + tagged entries + diary + AutonomyState.forgetWork; clear-all stops services, clears keystore/character pack/DB/prefs and LifeHost. Known defects: in-process NarrativeRecall retains deleted entry; AutonomyHost.close queues a worker save AFTER clearAll and rewrites autonomy:v3; " + ma_delete_note + " " + stop_note,
        _ev(cg["deletion_order"].get("muse_overlay_on_destroy", [])[:4] + cg["deletion_order"].get("autonomy_close", [])[:2]))
    # 15 battery control
    put("battery_control", "reachable",
        "Power-save/battery<=20 slows/limits observation, thermal>=MODERATE/SEVERE slows/pauses observation and PlaybackService drops ASR in power save. AdaptiveTurbo.slow mode is pure Java (measured); real-device thermal/battery values unverified.",
        _ev(src.lines_matching(r"conserveObservationPower|getCurrentThermalStatus|isPowerSaveMode|turboDelay", ["MuseOverlay.java", "PlaybackService.java", "AdaptiveTurbo.java"])[:4]))

    # supplementary features
    put("playback_audio_capture", "reachable_if_enabled" if f["playback_service_present"] else "absent",
        ("PlaybackService uses AudioPlaybackCaptureConfiguration (UID-filtered MEDIA/GAME) + MediaProjection consent + RECORD_AUDIO. DRM/opt-out apps may refuse; no microphone capture path exists." if f["playback_service_present"] else "No AudioPlaybackCapture/PlaybackService in this ref."),
        _ev(src.lines_matching(r"AudioPlaybackCaptureConfiguration|createScreenCaptureIntent|setAudioPlaybackCaptureConfig", ["PlaybackService.java", "MainActivity.java"])[:3]))
    put("user_voice_input", "reachable_if_enabled",
        "ChatPanel microphone button opens Android SpeechRecognizer (on-device if available, otherwise external consent dialog). It is push-to-talk into the chat field, not continuous user-speech VAD; no mic audio reaches ContextEngine/AudioEchoGuard.",
        _ev(src.lines_matching(r"startSpeech\(|createOnDeviceSpeechRecognizer|EXTRA_PREFER_OFFLINE", ["MainActivity.java"])[:3]))
    put("v3_autonomy_engine", "disabled" if main else "reachable_if_enabled",
        ("AutonomyHost is enabled unless legacyCompanion; however autonomous() requires mode != 'mock' (fresh install default mock), so v3 decisions only run after choosing device/cloud/local. Cloud think calls require CloudConsent/shareContext. 31-minute soak used offline counting mock and bypassed MuseOverlay/AdaptiveTurbo." if not main else "Not present in main (Phase 7/embedded Qwen path only)."),
        _ev(src.lines_matching(r"AutonomyHost\.enabled|private boolean autonomous|legacyCompanion|coViewingReview", ["MuseOverlay.java", "AutonomyHost.java", "MainActivity.java"])[:4]))
    put("memory_archive_phase9", "unconnected" if (f["memory_archive_present"] and not f["memory_archive_connected"]) else ("absent" if not f["memory_archive_present"] else "reachable_if_enabled"),
        ("MemoryArchive/MemorySalientIndex have zero production callers; only Store.delete writes a tombstone to narrative storage. F-002/F-011/F-018 remain class-level defects, not reachable UI behaviour."
         if f["memory_archive_present"] and not f["memory_archive_connected"]
         else ("Not present in this ref." if not f["memory_archive_present"]
               else ("Connected in Phase 10 via CompanionMemory (init + search/promptContext); search backend default is legacy with a UI toggle (legacy/episodic/shadow). F-002/F-011 fixed; F-018 archive path fixed, reachable Rules/MemoryRank still fail 1-kanji."
                     if phase10_mem else "Connected."))),
        _ev(cg["memory_archive"].get("callers_outside_store", [])[:3] + cg["memory_archive"].get("mark_deleted_fallback", [])[:1]))
    put("audio_echo_guard", "disabled" if f["echo_mic_false_constant"] else ("absent" if not src.has("AudioEchoGuard") else "reachable_if_enabled"),
        ("PlaybackService always constructs AudioEchoGuard.Inputs with micAvailable=false (no microphone path); the guard returns before the hysteresis branch and the Decision/echoDecision is never consumed by speech/body logic. F-001 is therefore a latent class bug, not a current user-visible path." if f["echo_mic_false_constant"] else ("Not present in this ref." if not src.has("AudioEchoGuard") else "Connected.")),
        _ev(cg["audio_echo"].get("inputs_mic_false_call", []) + cg["audio_echo"].get("playback_lines", [])[:2]))
    put("uncertainty_policy", "unconnected" if (src.has("UncertaintyPolicy") and not f["uncertainty_connected"]) else ("absent" if not src.has("UncertaintyPolicy") else "reachable_if_enabled"),
        ("UncertaintyPolicy is only referenced by an unused helper PerceptionIntegration.uncertainty(); PerceptionPacket.confidence/Packet does not call it. F-010 is class-level/unconnected." if src.has("UncertaintyPolicy") and not f["uncertainty_connected"] else ("Not present in this ref." if not src.has("UncertaintyPolicy") else "Used by product path.")),
        _ev(cg["uncertainty"].get("refs_outside_self", [])[:3] + cg["uncertainty"].get("perception_integration_uncertainty_def", [])[:1]))
    put("episodic_memory_engine", "reachable_if_enabled" if f.get("episodic_engine_present") and f.get("companion_memory_present") else "absent",
        ("Phase 10: EpisodicMemoryEngine over AndroidSqliteStore (CompanionMemory facade). Initialized on app/overlay start, mirrors Store entries and records chat/co-viewing memories; search mode default legacy and switchable (legacy/episodic/shadow) from 記憶管理 UI. Android SQLite backend/native migration not executed on JVM; device verification required."
         if f.get("episodic_engine_present") and f.get("companion_memory_present") else "Not present in this ref (Phase 9 and earlier)."),
        _ev(src.lines_matching(r"CompanionMemory\.get|setSearchMode|memorySearchMode|LegacyMemoryMigrator|AndroidSqliteStore", ["MainActivity.java", "MuseOverlay.java", "ChatPanel.java", "AutonomyHost.java", "CompanionMemory.java"])[:4]))
    put("personality_conversation_guard", "reachable" if f.get("personality_layer_present") and f.get("personality_flags_default_on") else ("absent" if not f.get("personality_layer_present") else "reachable_if_enabled"),
        ("Phase 10: PersonalityLayer (ConversationGuard question/praise/repetition budgets, dependency/sycophancy suppression, PendingSpeechQueue TTL, StanceLedger) is attached to AutonomyEngine in AutonomyHost with default-on flags personalityLabBudgets/PendingQueue/ChatGuard; hidden read-only flags (no UI toggle). PersonalityPromptAssembler used in Ai prompts. Pure-Java logic only partially probed; Android integration not device-tested."
         if f.get("personality_layer_present") else "Not present in this ref (Phase 9 and earlier)."),
        _ev(src.lines_matching(r"personalityLayer\(|PersonalityLayer|PersonalityPromptAssembler|guardChatAnswer", ["AutonomyHost.java", "Ai.java", "ChatPanel.java"])[:4]))
    put("audio_pacing", "reachable" if f.get("audio_pacing_present") else "absent",
        ("Phase 10 AudioPacing shared by legacy/v3 paths; marks salient audio for one observation." if f.get("audio_pacing_present") else "Not present in this ref."),
        _ev(src.lines_matching(r"AudioPacing", ["MuseOverlay.java"])[:2]))
    put("narrative_resume_reappearance_recall", "unconnected" if (not main and any(f["legacy_only_evaluate_calls"].values())) else ("absent" if main else "reachable_if_enabled"),
        ("NarrativeMemory.takeResume(), reappearance() and context() calls sit inside legacy evaluate() AFTER `if (autonomous()) ... return;` in MuseOverlay; the production v3 path (device/cloud) only runs NarrativeLink.frame()/modelReply() and never consumes them. Resume/reappearance/recall are reachable only in mock/legacyCompanion modes." if not main and any(f["legacy_only_evaluate_calls"].values()) else ("No NarrativeMemory pipeline in main." if main else "Reachable.")),
        _ev([h for k in ("takeResume_calls", "reappearance_calls", "narrative_context_calls", "autonomous_early_return_line")
             for h in (cg["legacy_path"].get(k, []) if isinstance(cg["legacy_path"].get(k), list) else [])][:5]))
    return status
