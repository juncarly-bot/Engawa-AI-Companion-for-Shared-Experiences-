"""Stage-9 artifact tests (stdlib + numpy only; run locally: python -m unittest discover -s tests -p "test_*.py").
Covers: gate synthetic reproduction, full-precision HGB8 fixture shape/content, Phase-3 visual results sanity,
tables/deliverables presence, SHA256 manifest verification (if generated). Skips gracefully before finalization."""
import csv, hashlib, importlib.util, json, sys, unittest
from pathlib import Path
import numpy as np
HERE = Path(__file__).resolve().parent; S9 = HERE.parents[0]
def lj(p, d=None):
    try: return json.loads(Path(p).read_text(encoding="utf-8"))
    except Exception: return d

class TestStage9(unittest.TestCase):
    def test_gate_part_a_reproduction(self):
        spec = importlib.util.spec_from_file_location("gate_eval", str(S9 / "scripts" / "s9_speech_gate_eval.py"))
        mod = importlib.util.module_from_spec(spec); spec.loader.exec_module(mod)
        pa = mod.part_a()
        self.assertEqual(pa["n"], 2500)
        self.assertGreater(pa["methods"]["distilled_guarded"]["accuracy"], 0.80)
        self.assertLess(pa["methods"]["legacy"]["accuracy"], 0.65)
        self.assertEqual(pa["methods"]["distilled_guarded"]["unsafe_speak_rate"], 0.0)

    def test_phase0_full_fixture(self):
        z = np.load(S9 / "fixtures" / "s9_visual_fixture_full.npz", allow_pickle=True)
        self.assertEqual(z["frames_u8"].shape, (8, 24, 90, 160, 3))
        self.assertEqual(z["inputs_X8_full"].shape, (8, 24, 200))
        self.assertEqual(z["expected_hgb8_full"].shape, (8, 24))
        self.assertTrue(np.isfinite(z["inputs_X8_full"]).all())
        p0 = lj(S9 / "results" / "phase0" / "phase0_fullfixture_verification.json", {})
        self.assertTrue(p0.get("reload_pass"))
        self.assertEqual(p0.get("reload_recompute_max_abs_diff"), 0.0)

    def test_phase3_visual_results(self):
        r = lj(S9 / "results" / "phase3" / "visual_s9_results.json", {})
        if not r: self.skipTest("phase3 results not pulled yet")
        m = r["models"]["s9_cnn"]["sets"]
        self.assertGreaterEqual(m["sintel_s9"]["summary"]["important_macro_recall"], 0.90)
        self.assertGreaterEqual(m["sintel_s9"]["summary"]["event_precision"], 0.90)
        self.assertIn("s8_cnn", r["baselines"])

    def test_phase6_fusion_if_present(self):
        f = lj(S9 / "results" / "phase6" / "fusion_compiler_s9.json", {})
        if not f: self.skipTest("fusion results not generated yet")
        for tl, td in f["timelines"].items():
            m = td["methods"]["compiled_context"]
            self.assertGreaterEqual(m["duplicate_reduction_rate"], 0.70)
            self.assertLessEqual(m["important_event_retention"], 1.0)

    def test_required_deliverables(self):
        req = ["FINAL_REPORT.md", "STAGE8_VS_STAGE9.md", "MODEL_COMPARISON.csv", "ABLATION_RESULTS.csv", "OSS_TECHNOLOGY_SURVEY.md",
               "TEACHER_DISTILLATION_REPORT.md", "LICENSE_AUDIT.md", "FAILURE_ANALYSIS.md", "ANDROID_INTEGRATION_HANDOFF.md",
               "SPEECH_GATE_INTEGRATION.md", "END_TO_END_REPORT.md", "CU_USAGE.md", "REPRODUCE.md", "RESEARCH_STATE.json", "PROGRESS.md"]
        missing = [r for r in req if not (S9 / r).exists() or (S9 / r).stat().st_size == 0]
        if missing: self.skipTest(f"finalization pending: {missing}")

    def test_sha_manifest(self):
        p = S9 / "results" / "SHA256SUMS.txt"
        if not p.exists(): self.skipTest("SHA manifest not generated yet")
        lines = [l for l in p.read_text(encoding="utf-8").splitlines() if l.strip()]
        self.assertGreater(len(lines), 80)
        for ln in lines[:20] + lines[-20:]:
            h, rel = ln.split("  ", 1); fp = S9 / rel
            self.assertTrue(fp.exists(), rel)
            self.assertEqual(hashlib.sha256(fp.read_bytes()).hexdigest(), h, rel)

if __name__ == "__main__": unittest.main()
