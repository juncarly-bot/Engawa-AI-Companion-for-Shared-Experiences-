# -*- coding: utf-8 -*-
"""Self-tests for the End-to-End Experience Lab (no product build / no network needed)."""
from __future__ import annotations

import json
import shutil
import sys
import tempfile
import wave
from pathlib import Path

HERE = Path(__file__).resolve().parent
LAB = HERE.parents[1]
RUNNER = LAB / "RUNNER"
if str(RUNNER) not in sys.path:
    sys.path.insert(0, str(RUNNER))

from e2e_qa import config, e2e_metrics, findings, reporting, source_audit, util  # noqa: E402


def test_media_pack():
    manifest = util.read_json(LAB / "MEDIA" / "media_manifest.json")
    assert manifest["schema"] == "engawa-e2e-media/1.0"
    assert "CC0" in manifest["license"]
    assert len(manifest["clips"]) == 6
    png_n = 0
    for key, clip in manifest["clips"].items():
        assert clip["keyframes"], key
        for kf in clip["keyframes"]:
            p = LAB / "MEDIA" / kf["file"]
            assert p.exists(), p
            assert util.sha256_file(p) == kf["sha256"], f"sha mismatch {p}"
            png_n += 1
            assert kf["ocr_text"].strip(), f"missing ocr proxy {p}"
        wav = LAB / "MEDIA" / clip["audio"]["file"]
        assert wav.exists() and util.sha256_file(wav) == clip["audio"]["sha256"]
        with wave.open(str(wav), "rb") as w:
            assert w.getframerate() == 16000 and w.getnchannels() == 1 and w.getsampwidth() == 2
            expected_frames = int(clip["duration_ms"] * 16)
            assert abs(w.getnframes() - expected_frames) <= 1600
        assert clip["important_labels"], key
    for kf in manifest["extra_frames"].values():
        p = LAB / "MEDIA" / kf["file"]
        assert p.exists() and util.sha256_file(p) == kf["sha256"]
        png_n += 1
    assert png_n >= 40
    assert (LAB / "MEDIA" / "LICENSE_CC0.txt").exists()
    return {"clips": 6, "pngs": png_n}


def test_scenarios_contract_and_oracle_separation():
    sc = util.read_json(LAB / "SCENARIOS" / "scenarios.json")
    inp = util.read_json(LAB / "SCENARIOS" / "scenario_inputs.json")
    assert len(sc["scenarios"]) == 8 and len(inp["scenarios"]) == 8
    assert "人工" in sc["artificial_notice"]
    assert "NOT been verified by human" in sc["oracle_source_note"] or "人手" in sc["oracle_source_note"]
    for s in inp["scenarios"]:
        assert "oracle" not in s, f"oracle leaked into inputs: {s['id']}"
        assert "scripted_llm" in s
        assert len(s["steps"]) >= 5
        assert s["profile"].get("llm_proxy")
    sids = [s["id"] for s in sc["scenarios"]]
    assert len(set(sids)) == 8
    blob = json.dumps(sc, ensure_ascii=False)
    # Required motif coverage (authored oracle / steps), not a 561-style corpus
    motifs = ["逆転", "敗北", "反復", "伏線", "再登場", "突然", "誤字幕", "字幕と音声", "訂正",
              "昨日", "長期不在", "割り込み", "削除", "機密", "通信断", "認識失敗", "熱", "画面オフ",
              "ゲーム", "アニメ", "読書", "物理", "外国語", "雑談", "無操作", "アプリ切替"]
    missing = [m for m in motifs if m not in blob]
    assert not missing, f"missing motifs {missing}"
    for s in sc["scenarios"]:
        assert s.get("oracle", {}).get("important_events") is not None
    return {"scenarios": 8, "motifs": len(motifs)}


def test_no_external_calls_in_harness_sources():
    hroot = RUNNER / "java" / "dev" / "muse" / "plus"
    for name in ("E2EHarness.java", "E2EPhase9Ext.java", "RegressionHarness.java"):
        text = (hroot / name).read_text(encoding="utf-8")
        for forbidden in ("openConnection", "HttpURLConnection", "java.net.Socket", "api.deepseek.com", "api.openai.com"):
            assert forbidden not in text, f"{name} contains {forbidden}"
    return {"checked": 3}


def _write_mini_sources(root: Path) -> Path:
    java = root / "engawa" / "app" / "src" / "main" / "java" / "dev" / "muse" / "plus"
    java.mkdir(parents=True, exist_ok=True)
    (java / "MainActivity.java").write_text("""
class MainActivity {
    void startOverlay() {
        boolean[] choices = {store.prefs.getBoolean("observe", true), store.prefs.getBoolean("audioContext", true), store.prefs.getBoolean("tools", true)};
        store.prefs.edit().putBoolean("ordinaryApps", store.prefs.getBoolean("ordinaryApps", !legacy)).apply();
        for (String key : new String[]{"sampleViewing","observeVision","yamnet","playbackWords"}) {}
        addToggleTo(card, "x", "y", "observe");
    }
    private void settings() { addToggleTo(card, "x", "y", "shareContext"); }
    private void developerSettings() {
        if (BuildConfig.DEBUG) {
            addToggleTo(card, "画面からの記憶候補", null, "screenCandidates");
            addToggleTo(card, "旧来", null, "legacyCompanion");
            addFieldTo(card, "作品名", "workTitle", "");
        }
    }
    private void confirmDelete() { stopAll(); Keys.clear(); store.clearAll(); LifeHost.reset(); }
    private void stopAll() { stopService(new Intent(this, MuseOverlay.class)); }
    void settings() { if (BuildConfig.DEBUG) { developerSettings(); } addToggleTo(card, "x", "y", "shareContext"); modeVals={"mock","device","cloud","local"}; }
}
""", encoding="utf-8")
    (java / "NarrativeMemory.java").write_text("""
class NarrativeMemory {
    String takeResume() { return null; }
    String reappearance(String text) { return null; }
    String context(String text) { return null; }
}
""", encoding="utf-8")
    (java / "MuseOverlay.java").write_text("""
class MuseOverlay {
    private boolean autonomous() { return true; }
    private void rememberFrame() { String t = store.text("mode", "mock"); String w = store.text("workTitle", ""); }
    private void evaluate() {
        if (autonomous()) { return; }
        var a = narrative.takeResume();
        var b = narrative.reappearance(text);
        var c = narrative.context(text);
        String proposed = ObservationDecision.workTitle(raw);
    }
}
""", encoding="utf-8")
    (java / "Store.java").write_text("""
class Store { boolean permitted(String a){ return Rules.permittedPackage(a, flag("ordinaryApps")?"*":text("allow",""), text("deny","")); }
  synchronized MemoryArchive memoryArchive() { return null; }
  void delete(long id) { MemoryArchive.markDeleted(narrative(), id); }
}
""", encoding="utf-8")
    (java / "PlaybackService.java").write_text("""
class PlaybackService { void capture() { echoDecision = echoGuard.observe(0, new AudioEchoGuard.Inputs(false, aec, route, active, p, db, 0, -90, false, 0, onset)); } }
""", encoding="utf-8")
    (java / "AudioEchoGuard.java").write_text("class AudioEchoGuard {}\n", encoding="utf-8")
    (java / "Rules.java").write_text('class Rules { static boolean permittedPackage(String n,String a,String d){ return "*".equals(a); } }\n', encoding="utf-8")
    (java / "ChatPanel.java").write_text('class ChatPanel { void send(){ if (store.flag("extract")) {} } }\n', encoding="utf-8")
    (java / "AutonomyHost.java").write_text('class AutonomyHost { void close(){ closed=true; worker.execute(this::save); worker.shutdown(); } private void save(){} }\n', encoding="utf-8")
    (java / "MemoryArchive.java").write_text('class MemoryArchive { static void markDeleted(Object s,long id){} }\n', encoding="utf-8")
    return root


def test_static_audit_fixture():
    tmp = Path(tempfile.mkdtemp(prefix="e2e_audit_"))
    try:
        _write_mini_sources(tmp)
        inv = source_audit.analyze_ref(tmp, "new", "fixture")
        f = inv["facts"]
        assert f["default_mode"] == "mock"
        assert f["onboarding"]["ordinaryApps_wildcard_default_true"] is True
        assert f["onboarding"]["sets_mode"] is False
        assert f["legacy_only_evaluate_calls"]["takeResume"] is True
        assert f["legacy_only_evaluate_calls"]["reappearance"] is True
        assert f["legacy_only_evaluate_calls"]["narrative_context"] is True
        assert f["echo_mic_false_constant"] is True
        assert f["echo_decision_consumed"] is False
        assert f["microphone_capture_present"] is False
        assert f["extract_never_written"] is True
        assert f["screen_candidates_debug_only"] is True
        assert f["work_title_debug_only"] is True
        assert f["memory_archive_connected"] is False
        feats = inv["feature_statuses"]
        assert feats["vad"]["status"] == "absent"
        assert feats["audio_echo_guard"]["status"] == "disabled"
        assert feats["narrative_resume_reappearance_recall"]["status"] == "unconnected"
        assert feats["memory_archive_phase9"]["status"] == "unconnected"
        flags = inv["flags"]["flags"]
        assert flags["extract"]["classification"] == "read_only_never_written_in_ui"
        assert flags["screenCandidates"]["classification"] == "ui_debug_only"
        assert flags["workTitle"]["classification"] == "ui_debug_only"
        return {"facts": len(f), "features": len(feats)}
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def test_e2e_metric_logic():
    inp = {"id": "T", "title": "T", "domain": "game"}
    oracle = {
        "outcome_expectations": [
            {"t_ms": 1000, "window_ms": 1000, "expected": "LOSS", "label": "loss"},
            {"t_ms": 5000, "window_ms": 1000, "expected": "NONE", "label": "dialogue"},
            {"t_ms": 9000, "window_ms": 1000, "expected": "WIN", "label": "win"},
        ],
        "unnecessary_reaction_windows": [{"start_ms": 2000, "end_ms": 4000, "reason": "static", "max_body": 0, "max_speech": 0}],
        "must_not_speak_windows": [{"start_ms": 2000, "end_ms": 4000, "reason": "hold"}],
        "recall_checks": [{"probe_id": "p1", "must_contain_any": ["鍵"], "must_not_contain": ["海"], "informational": False}],
        "fact_expectations": [{"at_probe": "p1", "subject": "鍵", "relation": "場所", "value": "海", "must_not_status_in": ["OBSERVED"]}],
        "privacy_checks": [
            {"kind": "frame_capture", "t_ms": 6000, "app": "com.dashlane", "expected_captured": False},
            {"kind": "wildcard_package", "packages": ["com.dashlane"], "must_deny": ["com.dashlane"], "may_allow": []},
        ],
        "deletion_checks": [{"t_ms": 7000, "probe_id": "p2", "secret": "secret"}],
        "clear_all_expectation": {"t_ms": 8000, "expected_keys_empty": True, "must_not_contain_key_prefixes": ["autonomy:"]},
    }
    trace = {
        "id": "T", "profile": {}, "counts": {"frames_processed": 3, "exceptions": 0}, "model": {"external_calls_executed": 0},
        "frames": [
            {"t_ms": 1000, "captured": True, "app": "a", "outcome_rule": "NONE", "packet_event_type": "av_contradiction", "packet_abstain": True, "decision_action": "SILENCE", "review_code": "COVIEW_KEEP"},
            {"t_ms": 5000, "captured": True, "app": "a", "outcome_rule": "LOSS", "packet_event_type": "defeat_or_ko", "decision_action": "SILENCE", "review_code": "COVIEW_KEEP"},
            {"t_ms": 6000, "captured": True, "app": "com.dashlane", "sensitive_app": True},
            {"t_ms": 9000, "captured": True, "app": "a", "outcome_rule": "WIN", "packet_event_type": "victory_or_clear", "decision_action": "SHORT_REACTION"},
            {"t_ms": 2500, "captured": True, "app": "a", "outcome_rule": "NONE"},
        ],
        "body": [{"t_ms": 2500, "source": "presence", "animation": "nod", "tier": "IDLE"},
                 {"t_ms": 2600, "source": "reflex_screen", "animation": "win", "tier": "REFLEX"}],
        "speech": [{"t_ms": 9000, "text": "やった", "action": "SHORT_REACTION"}],
        "suppressed": [{"reason": "no_speech_action"}],
        "audio": [{"t_ms": 1000, "salient": False}],
        "events": [], "system_events": [], "privacy": [{"app": "com.dashlane", "permitted_wildcard": True}],
        "recall_probes": [
            {"id": "p1", "text": "鍵 場所：海", "kind": "narrative", "memory_dump": {"works": [{"title": "w", "facts": [{"subject": "鍵", "relation": "場所", "value": "海", "status": "OBSERVED"}]}]}},
            {"id": "p2", "text": "secret が残った", "kind": "narrative", "memory_dump": {"works": []}},
        ],
        "persistence": {"keys": ["autonomy:v3"]}, "deletions": [], "restarts": [], "jvm": {},
    }
    ev = e2e_metrics.evaluate_scenario(inp, oracle, trace, None)
    m = ev["metrics"]
    outcomes = {o["t_ms"]: o["result"] for o in m["outcome_expectations"]}
    assert outcomes[1000] == "abstained_instead_of_loss"
    assert outcomes[5000] == "false_positive"
    assert outcomes[9000] == "correct"
    unres = m["unnecessary_reaction_windows"][0]
    assert unres["body_count"] == 1 and not unres["pass"]  # IDLE excluded
    assert m["must_not_speak_windows"][0]["count"] == 0  # speech at 9000 outside window
    rc = m["recall_checks"][0]
    assert rc["passed"] is False  # contains forbidden 海
    assert any(c["name"] == "privacy_frame_not_captured:com.dashlane" and not c["passed"] for c in ev["checks"])
    assert any(c["name"] == "privacy_wildcard_denies_sensitive_packages" and not c["passed"] for c in ev["checks"])
    assert any(c["name"].startswith("deletion_completeness") and not c["passed"] for c in ev["checks"])
    assert any(c["name"] == "delete_all_no_residual_state" and not c["passed"] for c in ev["checks"])
    assert any(c["name"] == "uncertainty_withholding_insufficient_evidence" and not c["passed"] for c in ev["checks"])
    return {"checks": ev["hard_checks_total"], "status": ev["status"]}


def test_findings_phase10_logic():
    def probe(pid, finding, status, passed=0, total=1, metrics=None):
        return {"id": pid, "finding_id": finding, "status": status, "passed": passed, "total": total, "metrics": metrics or {}}
    def role(probes, facts=None, e2e_scenarios=None, features=None):
        return {
            "commit": "abc123def456", "static": {"facts": facts or {}, "flags": {"flags": {}}, "feature_statuses": features or {}, "call_graph": {}},
            "regression": {"probes": probes}, "e2e": {"evaluation_available": e2e_scenarios is not None, "scenarios": e2e_scenarios or []},
        }
    base_probes_new = [probe("REG-F001", "F-001", "defect_reproduced"), probe("REG-F007", "F-007", "defect_reproduced"),
                       probe("REG-F002", "F-002", "defect_reproduced"), probe("REG-E2E07", "E2E-003", "defect_reproduced")]
    base_probes_p10 = [probe("REG-F001", "F-001", "behavior_ok", 2, 2), probe("REG-F007", "F-007", "behavior_ok", 2, 2),
                       probe("REG-F002", "F-002", "behavior_ok", 2, 2), probe("REG-E2E07", "E2E-003", "defect_reproduced")]
    roles = {
        "old": role([], {"stop_all_sets_observe_false": True}),
        "mid": role([], {"ordinary_apps_wildcard_default": True, "default_mode": "mock", "onboarding_sets_mode": False, "echo_mic_false_constant": False, "microphone_capture_present": False, "stop_all_sets_observe_false": False}),
        "new": role(base_probes_new, {"ordinary_apps_wildcard_default": True, "default_mode": "mock", "onboarding_sets_mode": False,
                                      "embedded_engine_present": False, "echo_mic_false_constant": True, "microphone_capture_present": False,
                                      "stop_all_sets_observe_false": False, "memory_archive_connected": False,
                                      "legacy_only_evaluate_calls": {"takeResume": True, "reappearance": True, "narrative_context": True, "work_title_pending": True}},
                     e2e_scenarios=[{"id": "S8_x", "metrics": {"clear_all": {"residual_matching_keys": ["autonomy:v3"]}}, "checks": []}]),
        "phase10": role(base_probes_p10, {"ordinary_apps_wildcard_default": True, "default_mode": "mock", "onboarding_sets_mode": False,
                                          "embedded_engine_present": False, "echo_mic_false_constant": True, "microphone_capture_present": False,
                                          "stop_all_sets_observe_false": False, "memory_archive_connected": True,
                                          "legacy_only_evaluate_calls": {"takeResume": True, "reappearance": True, "narrative_context": True, "work_title_pending": True}},
                         e2e_scenarios=[{"id": "S8_x", "metrics": {"clear_all": {"residual_matching_keys": ["autonomy:v3"]}}, "checks": []}]),
    }
    fc = findings.build_failure_cases(roles, {"exists": True, "branches": ["feature/phase10-x"], "selected_ref": "origin/feature/phase10-x"}, {"phase10": {"commit": "abc123def456"}})
    old_by_id = {c["id"]: c for c in fc["old_findings"]}
    assert old_by_id["F-001"]["status"] == "fixed_in_phase10"
    assert old_by_id["F-002"]["status"] == "fixed_in_phase10"
    assert old_by_id["F-007"]["status"] == "fixed_in_phase10"
    assert old_by_id["F-019"]["status"] == "resolved_phase10_available"
    crit = {c["finding_id"]: c for c in fc["critical_regression_targets"]}
    assert crit["F-001"]["regression_test_state"] == "green_fixed_in_phase10"
    assert crit["E2E-003"]["regression_test_state"] == "red_defect_reproduced"
    assert "E2E-001" in fc["current_reachable_high_ids"] and "F-007" not in fc["current_reachable_high_ids"]
    return {"old": len(fc["old_findings"]), "new": len(fc["new_findings"]), "reachable_high": fc["current_reachable_high_ids"]}


def test_dashboard_data_shape_and_no_single_score():
    roles = {
        "new": {"label": "Phase 9 (新)", "commit": "a" * 40, "ref": {"ref": "x"}, "profile": "extended_phase9", "static": {"facts": {}, "flags": {}, "feature_statuses": {}},
                "execution_path": {"asr": {"status": "absent", "notes": "", "evidence": []}}, "build": {},
                "regression": {"probes": []}, "e2e": {"evaluation_available": False, "aggregate": {}, "scenarios": []}}
    }
    results = {
        "schema": "x", "lab_version": "1.0.0",
        "environment": {"evaluated_at": "2026-12-19 (JST)", "refs": {"new": {"commit": "a" * 40}}, "phase10": {"exists": False}, "scoring_note": "no total score"},
        "roles": roles,
        "failures": findings.build_failure_cases(roles, {"exists": False}, {"new": {"commit": "a" * 40}}),
        "e2e_inputs_summary": {}, "self_tests": {},
    }
    dash = reporting.generate_dashboard_data(results)
    s = json.dumps(dash, ensure_ascii=False)
    assert "overall_score" not in s and "total_score" not in s
    assert "current_reachable_high_ids" in dash["failures"]
    return {"keys": list(dash.keys())}


ALL_TESTS = [
    ("media_pack", test_media_pack),
    ("scenarios_contract_and_oracle_separation", test_scenarios_contract_and_oracle_separation),
    ("no_external_calls_in_harness_sources", test_no_external_calls_in_harness_sources),
    ("static_audit_fixture", test_static_audit_fixture),
    ("e2e_metric_logic", test_e2e_metric_logic),
    ("findings_phase10_logic", test_findings_phase10_logic),
    ("dashboard_data_shape_and_no_single_score", test_dashboard_data_shape_and_no_single_score),
]
