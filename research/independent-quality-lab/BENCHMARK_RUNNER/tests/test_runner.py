#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Self-tests for the independent quality lab (stdlib unittest).

Run:
  python BENCHMARK_RUNNER/tests/run_tests.py     -> writes results/regression_tests.json
  python -m unittest discover -s BENCHMARK_RUNNER/tests -v
"""
from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "BENCHMARK_RUNNER"))
sys.path.insert(0, str(ROOT / "SCENARIOS"))

from engawa_qa import config, longterm as lt_mod, proxy_eval, quality, static_analysis, util  # noqa: E402
import validate_scenarios  # noqa: E402


class TestScenarios(unittest.TestCase):
    def test_corpus_valid_and_large(self):
        ok, result = validate_scenarios.validate()
        self.assertTrue(ok, msg=str(result.get("errors", [])[:5]))
        stats = result["stats"]
        self.assertGreaterEqual(stats["total"], 500)
        self.assertEqual(stats["unique_ids"], stats["total"])
        self.assertEqual(stats["duplicate_payloads"], 0)
        self.assertGreaterEqual(stats["structural_uniqueness_ratio"], 0.98)
        for cat in validate_scenarios.REQUIRED_CATEGORIES:
            self.assertGreaterEqual(stats["counts_by_category"].get(cat, 0), 20, cat)

    def test_artificial_notice_every_scenario(self):
        for sc in util.read_jsonl(ROOT / "SCENARIOS" / "scenarios.jsonl"):
            self.assertIs(sc.get("artificial"), True)
            self.assertIn("人工", sc.get("notice", ""))
            self.assertIn("架空", sc.get("notice", ""))


class TestProxyEval(unittest.TestCase):
    def test_rubric_discriminates_and_penalises_silence(self):
        res = proxy_eval.evaluate(ROOT)
        a = res["sets"]["A_grounded"]
        b = res["sets"]["B_chatty_template"]
        self.assertGreater(a["quality_index"], b["quality_index"] + 20)
        self.assertEqual(a["response_rate"], 1.0)
        self.assertLess(b["response_rate"], 1.0)
        self.assertGreater(b["wrong_response_rate"], 0.3)
        self.assertEqual(a["held_when_response_required"], 0)
        # silence-only cannot reach a high quality index: response_rate=0 -> factor 0.5
        self.assertLessEqual(res["sets"]["A_grounded"]["held_when_response_required"], 0)
        for dim in ("grounding", "no_future_leak", "no_sycophancy", "no_question_overuse", "persona_consistency", "emotion_congruence"):
            self.assertIn(dim, a["dimension_pass"])


class TestStaticAnalysis(unittest.TestCase):
    def _fixture(self, bad: bool) -> Path:
        d = Path(tempfile.mkdtemp(prefix="engawa_static_test_"))
        main = d / "engawa" / "app" / "src" / "main"
        (main / "java" / "dev" / "muse" / "plus").mkdir(parents=True)
        (main / "res" / "xml").mkdir(parents=True)
        (main / "AndroidManifest.xml").write_text(
            f'<manifest><uses-permission android:name="android.permission.INTERNET"/>'
            '<application android:allowBackup="' + ("true" if bad else "false") + '" android:dataExtractionRules="@xml/no_backup" android:networkSecurityConfig="@xml/network_security">'
            '<activity android:name=".MainActivity" android:exported="true"></activity>'
            '</application></manifest>', encoding="utf-8")
        (main / "res" / "xml" / "network_security.xml").write_text(
            '<network-security-config><base-config cleartextTrafficPermitted="false" /><domain-config cleartextTrafficPermitted="true"><domain>localhost</domain></domain-config></network-security-config>', encoding="utf-8")
        (main / "res" / "xml" / "no_backup.xml").write_text(
            '<data-extraction-rules><cloud-backup><exclude domain="root" path="."/><exclude domain="database" path="."/><exclude domain="sharedpref" path="."/></cloud-backup><device-transfer><exclude domain="root" path="."/></device-transfer></data-extraction-rules>', encoding="utf-8")
        (main / "java" / "dev" / "muse" / "plus" / "Keys.java").write_text(
            'package dev.muse.plus; class Keys { void k() throws Exception { KeyGenParameterSpec s; } } // AndroidKeyStore', encoding="utf-8")
        (main / "java" / "dev" / "muse" / "plus" / "Rules.java").write_text('package dev.muse.plus; class Rules { static boolean confidential(String s){return false;} }', encoding="utf-8")
        (main / "java" / "dev" / "muse" / "plus" / "Uses.java").write_text(
            'package dev.muse.plus; class Uses { void u(){ boolean b = Rules.confidential("x"); if (PlaybackGate.allowed(null)) {} String u = "https://api.example.com/v1"; boolean c = Settings.FLAG_SECURE; } }', encoding="utf-8")
        if bad:
            (main / "java" / "dev" / "muse" / "plus" / "Leak.java").write_text(
                'package dev.muse.plus; class Leak { String key = "sk-abcdefghijklmnopqrstuvwxyz012345"; void l(){ Log.d("TAG", "apiKey=" + key); String u = "http://evil.example.com/x"; } }', encoding="utf-8")
        return d

    def test_good_fixture_passes(self):
        res = static_analysis.analyze(self._fixture(False))
        probe = res["probe"]
        self.assertGreaterEqual(probe["score"], 90, msg=[c for c in probe["cases"] if not c["ok"]])

    def test_bad_fixture_is_caught(self):
        res = static_analysis.analyze(self._fixture(True))
        bad_names = [c["name"] for c in res["probe"]["cases"] if not c["ok"]]
        self.assertTrue(any("hardcoded API keys" in n for n in bad_names), bad_names)
        self.assertTrue(any("Log.*" in n for n in bad_names), bad_names)
        self.assertTrue(any("cleartext http" in n for n in bad_names), bad_names)
        self.assertTrue(any("allowBackup" in n for n in bad_names), bad_names)


class TestLongtermProxy(unittest.TestCase):
    def test_db_proxy_creates_sqlite_with_rows_and_size(self):
        hz = {"story_events_stored": 42, "store_chars": 500, "works_retained": 3,
              "ext": {"archive_unique_added": 40, "gate_asks": 25}}
        res = lt_mod.db_proxy_size(hz, Path(tempfile.mkdtemp(prefix="engawa_db_test_")) / "p.sqlite")
        self.assertEqual(res["entries_rows"], 42)
        self.assertEqual(res["api_usage_rows"], 25)
        self.assertGreater(res["sqlite_file_bytes"], 4096)
        self.assertEqual(res["evidence_type"], "proxy_db")

    def test_longterm_section_marks_unavailable_roles(self):
        sec = lt_mod.build_longterm_section({"old": None})
        self.assertFalse(sec["roles"]["old"]["available"])
        self.assertIn("disclosure", sec)


class TestScoringAndComparison(unittest.TestCase):
    def test_capability_scoring_and_status(self):
        probes = [
            {"id": "p1", "capability": "privacy", "passed": 9, "total": 10, "skipped": False, "evidence_type": "measured_jvm", "cases": [{"name": "x", "ok": False, "finding": "F-007"}]},
            {"id": "p2", "capability": "stability", "passed": 5, "total": 5, "skipped": False, "evidence_type": "measured_jvm", "cases": []},
            {"id": "p3", "capability": "audio_recognition", "passed": 0, "total": 0, "skipped": True, "evidence_type": "measured_jvm", "cases": []},
        ]
        caps = quality.aggregate_capabilities(probes, {"available": False}, None)
        self.assertEqual(caps["privacy"]["status"], "partial")
        self.assertEqual(caps["privacy"]["score"], 90.0)
        self.assertEqual(caps["stability"]["status"], "measured")
        self.assertEqual(caps["audio_recognition"]["status"], "not_implemented")
        self.assertTrue(any(f["finding"] == "F-007" for f in caps["privacy"]["failed_checks"]))

    def test_compare_versions_classes(self):
        roles = {
            "old": {"capabilities": {"privacy": {"score": 80.0, "status": "partial", "evidence_types": ["measured_jvm"]}, "visual_recognition": {"score": None, "status": "not_implemented", "evidence_types": []}}},
            "new": {"capabilities": {"privacy": {"score": 75.0, "status": "partial", "evidence_types": ["measured_jvm"], "failed_checks": [{"probe": "p", "name": "n", "finding": "F-007"}]},
                                      "visual_recognition": {"score": 90.0, "status": "partial", "evidence_types": ["measured_jvm"]}}},
        }
        comp = quality.compare_versions(roles, {"old": {"commit": "a", "ref": "old"}, "new": {"commit": "b", "ref": "new"}})
        classes = {r["capability"]: r["class"] for r in comp["pairs"]["old"]["capabilities"]}
        self.assertEqual(classes["privacy"], "regressed")
        self.assertEqual(classes["visual_recognition"], "added")
        self.assertTrue(comp["regressions"])

    def test_findings_catalog_and_failed_tagging(self):
        ids = list(config.FINDINGS.keys())
        self.assertEqual(len(ids), len(set(ids)))
        for f in config.FINDINGS.values():
            self.assertIn(f["severity"], ("critical", "high", "medium", "low", "info"))
            self.assertTrue(f["reproduction"])
            self.assertTrue(f["fix_candidate"])
            self.assertTrue(f["impact"])
        fake_refs = {"new": {"ref": {"ref": "origin/x", "commit": "abc"}, "probes_all": [
            {"id": "probe.x", "evidence_type": "measured_jvm", "cases": [{"name": "c", "ok": False, "expected": 1, "actual": 2, "finding": "F-001"}]}]}}
        fc = quality.collect_failures(fake_refs)
        self.assertIn("F-001", [c["id"] for c in fc["cases"]])
        self.assertIn("F-019", [c["id"] for c in fc["cases"]])


class TestProbeNormalization(unittest.TestCase):
    def test_legacy_and_quality_caps(self):
        p = quality.normalize_probe({"id": "rules.permitted_wildcard", "capability": "privacy"}, "legacy")
        self.assertEqual(p["capability"], "privacy")
        p = quality.normalize_probe({"id": "timeline.bounds", "capability": "time_sync"}, "legacy")
        self.assertEqual(p["capability"], "time_sync")
        p = quality.normalize_probe({"id": "api.cost_gate", "capability": "api_usage"}, "quality")
        self.assertEqual(p["capability"], "api_usage")
        p = quality.normalize_probe({"id": "memory.archive_core", "capability": "long_term_memory"}, "quality")
        self.assertEqual(p["capability"], "long_term_memory")


if __name__ == "__main__":
    unittest.main(verbosity=2)
