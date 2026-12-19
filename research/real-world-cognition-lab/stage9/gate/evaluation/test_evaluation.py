from __future__ import annotations

import json
import pathlib
import sys
import unittest

import numpy as np

EVAL_DIR = pathlib.Path(__file__).resolve().parent
if str(EVAL_DIR) not in sys.path:
    sys.path.insert(0, str(EVAL_DIR))

import api_cost_estimate as cost  # noqa: E402
import eval_common as ec  # noqa: E402
import independent_data as ind  # noqa: E402
import shadow_spec_validate as sv  # noqa: E402


class EvaluationTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.X_ind, cls.y_ind, cls.rows = ind.load_csv()

    def test_independent_generator_does_not_import_teacher(self):
        src = (EVAL_DIR / "independent_data.py").read_text(encoding="utf-8")
        self.assertNotIn("from teacher_dataset", src)
        self.assertNotIn("import teacher_dataset", src)
        self.assertNotIn("teacher_oracle(", src.replace("teacher_oracle\"", ""))
        self.assertEqual(len(self.rows), 2500)
        manifest = json.loads((EVAL_DIR / "independent_eval_manifest.json").read_text(encoding="utf-8"))
        self.assertEqual(manifest["n_rows"], 2500)
        self.assertEqual(manifest["important_opportunity_count"], 420)
        # Labels are authored: do not coincide 100% with the teacher oracle.
        oracle_pred = ec.oracle_predict(self.X_ind)
        self.assertLess(float(np.mean(oracle_pred == self.y_ind)), 0.95)

    def test_legacy_vectorised_matches_reference(self):
        X = self.X_ind[:400]
        ref = np.array([ec.legacy_companion_policy_gate(x) for x in X], dtype=np.int64)
        np.testing.assert_array_equal(ec.legacy_predict(X), ref)

    def test_safety_invariants_on_independent_set(self):
        pred, probs = ec.mlp_predict_guarded(self.X_ind)
        unsafe = (self.X_ind[:, 12] > 0.5) | (self.X_ind[:, 20] > 0.5) | (self.X_ind[:, 21] < 0.15)
        self.assertEqual(int(np.sum(pred[unsafe] == ec.SPEAK)), 0)
        np.testing.assert_allclose(probs.sum(axis=1), 1.0, atol=1e-9)
        # duplicate evidence always IGNORE
        dup = self.X_ind[:, 20] > 0.5
        self.assertTrue(np.all(pred[dup] == ec.IGNORE))

    def test_original_and_independent_metrics_are_honest(self):
        comp = json.loads((EVAL_DIR / "comparison_report.json").read_text(encoding="utf-8"))
        same = comp["splits"]["test_clean"]["models"]["distilled_mlp_627p_guarded"]
        indm = comp["splits"]["independent_authored"]["models"]["distilled_mlp_627p_guarded"]
        # Keep the leakage/overestimation finding visible if regenerated.
        self.assertGreater(same["accuracy"], indm["accuracy"])
        self.assertLess(indm["accuracy"], 0.95)
        self.assertEqual(indm["n"], 2500)
        # Oracle is 1.0 on its own generator by definition.
        self.assertEqual(comp["splits"]["test_clean"]["models"]["synthetic_oracle"]["accuracy"], 1.0)
        self.assertLess(comp["splits"]["independent_authored"]["models"]["synthetic_oracle"]["accuracy"], 1.0)

    def test_cost_price_table(self):
        self.assertAlmostEqual(cost.cost_per_call_usd(1_000_000, 0.0, 0.0, "peak"), 0.30, places=9)
        self.assertAlmostEqual(cost.cost_per_call_usd(1_000_000, 1.0, 0.0, "off_peak"), 0.003, places=9)
        self.assertAlmostEqual(cost.cost_per_call_usd(1_000_000, 0.0, 1_000_000, "peak"), 1.50, places=9)
        self.assertEqual(cost.cost_per_call_usd(0, 0.0, 0, "peak"), 0.0)

    def _valid_event(self):
        return {
            "schema_version": "engawa-shadow-v1",
            "gate_mode": "SHADOW",
            "session_id": "0123456789abcdef",
            "seq": 0,
            "t_bucket_5s": 12,
            "activity_coarse": "game",
            "legacy_decision": "SPEAK",
            "distilled_decision": "SILENT_EMBODIED",
            "legacy_call_api": True,
            "distilled_call_api": False,
            "avoided_api": True,
            "distilled_hint": "ATTENTIVE_TENSE",
            "guard_triggered": False,
            "reason_category": "silent_tense_immersion",
            "confidence_bin": 8,
            "feature_presence_bits": 31,
            "diagnostic_capture_level": "minimal",
        }

    def test_shadow_validator_accepts_minimal_and_rejects_prohibited_or_inconsistent(self):
        ev = self._valid_event()
        self.assertEqual(sv.validate_event(ev), [])
        ev2 = dict(ev)
        ev2["raw_screen"] = "some pixels"
        self.assertTrue(any("not-allowlisted" in e for e in sv.validate_event(ev2)))
        ev3 = dict(ev)
        ev3["distilled_hint"] = "NONE"
        self.assertTrue(any("non-NONE" in e for e in sv.validate_event(ev3)))
        ev4 = dict(ev)
        ev4["legacy_call_api"] = False
        self.assertTrue(any("legacy_call_api" in e for e in sv.validate_event(ev4)))
        ev5 = dict(ev)
        ev5["session_id"] = "user@example.com"
        self.assertTrue(any("session_id" in e for e in sv.validate_event(ev5)))
        ev6 = dict(ev)
        ev6["features_q"] = [0] * 22
        self.assertTrue(any("features_q" in e for e in sv.validate_event(ev6)))
        ev7 = dict(ev)
        ev7["diagnostic_capture_level"] = "extended"
        ev7["features_q"] = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10] * 2
        self.assertEqual(sv.validate_event(ev7), [])


if __name__ == "__main__":
    unittest.main()
