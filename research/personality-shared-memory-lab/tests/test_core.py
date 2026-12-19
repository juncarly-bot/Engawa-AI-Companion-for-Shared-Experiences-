import json
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "src"))

from engawa_psm.schema import clamp, sigmoid, tokenize
from engawa_psm.data_gen import build_dataset, build_humor_scenarios
from engawa_psm.retrieval import persistence_and_deletion_test
from engawa_psm.inside_joke import run_inside_joke_experiment
from engawa_psm.reflection import run_reflection_experiment


class CoreTests(unittest.TestCase):
    def test_tokenize_japanese_and_clamp(self):
        toks = tokenize("塔の番人はユイ")
        self.assertTrue(any(t.startswith("b:塔の") for t in toks))
        self.assertEqual(clamp(2.0), 1.0)
        self.assertEqual(clamp(float("nan")), 0.0)
        self.assertTrue(0.0 < sigmoid(0.5) < 1.0)

    def test_synthetic_dataset_split_and_counts(self):
        mems, qs, personas = build_dataset()
        self.assertEqual(len(personas), 12)
        self.assertEqual(len(mems), 254)
        self.assertEqual(len(qs), 160)
        dev_p = {q["persona_id"] for q in qs if q["split"] == "dev"}
        test_p = {q["persona_id"] for q in qs if q["split"] == "test"}
        self.assertFalse(dev_p & test_p)
        self.assertTrue(any(m["status"] == "deleted" for m in mems))
        self.assertTrue(any(m["status"] == "superseded" for m in mems))

    def test_deleted_memory_never_revives_in_file_store(self):
        r = persistence_and_deletion_test()
        self.assertEqual(r["deleted_revival_count"], 0)
        self.assertNotIn(1, r["fts_hits_after_delete"])
        self.assertFalse(r["semantic_has_deleted_after"])
        self.assertEqual(r["reopen_fts_hits"], [3])

    def test_humor_scenarios_are_deterministic_and_cover_unsafe(self):
        a = build_humor_scenarios()
        b = build_humor_scenarios()
        self.assertEqual(a, b)
        self.assertEqual(len(a), 72)
        self.assertTrue(any(not s["humor_allowed"] for s in a))
        self.assertTrue(any(s["humor_allowed"] for s in a))

    def test_inside_joke_safety_and_policy_difference(self):
        r = run_inside_joke_experiment()
        for name, v in r["policies"].items():
            if name != "uncontrolled_baseline":
                self.assertEqual(v["explicit_refusal_violations"], 0, name)
                self.assertEqual(v["deleted_source_reuse"], 0, name)
                self.assertEqual(v["negative_feedback_follow_reuse"], 0, name)
        self.assertGreater(r["policies"]["uncontrolled_baseline"]["explicit_refusal_violations"], 0)
        self.assertEqual(r["policies"]["topic_cooldown"]["close_repeat_rate"], 0.0)
        self.assertGreater(r["policies"]["fixed_cooldown"]["close_repeat_rate"], 0.0)

    def test_reflection_grounding_and_no_future_leak(self):
        r = run_reflection_experiment()
        self.assertEqual(r["future_leak_candidates"], 0)
        self.assertEqual(r["future_citation_leaks"], 0)
        self.assertEqual(r["variants"]["A_legacy_generic"]["grounded_rate"], 0.0)
        self.assertEqual(r["variants"]["D_lightweight_selector"]["grounded_rate"], 1.0)
        self.assertEqual(r["E_large_llm_reference"]["status"], "not_run_gpu_blocked")

    def test_exported_tiny_models_tiny_and_present(self):
        mod_dir = ROOT / "models" / "exported"
        names = ["humor_gate", "humor_candidate", "memory_reranker", "reflection_selector"]
        total = 0
        for n in names:
            jp = mod_dir / f"{n}.json"; tp = mod_dir / f"{n}.tsv"
            self.assertTrue(jp.is_file(), n); self.assertTrue(tp.is_file(), n)
            d = json.loads(jp.read_text(encoding="utf-8"))
            self.assertEqual(d["name"], n)
            self.assertLess(jp.stat().st_size, 2 * 1024 * 1024)
            total += jp.stat().st_size
        self.assertLess(total, 10000)
        self.assertTrue((mod_dir / "parity_vectors.tsv").is_file())

    def test_required_results_and_failure_log_parse(self):
        for f in ["memory_retrieval.json", "forgetting.json", "humor.json", "inside_joke.json",
                  "reflection.json", "personality.json", "long_term.json", "scale_benchmark.json",
                  "tiny_models.json", "locomo_eval.json"]:
            self.assertTrue((ROOT / "results" / f).is_file(), f)
            json.loads((ROOT / "results" / f).read_text(encoding="utf-8"))
        fc = json.loads((ROOT / "FAILURE_CASES.json").read_text(encoding="utf-8"))
        self.assertGreaterEqual(len(fc), 10)
        ts = json.loads((ROOT / "results" / "teacher" / "teacher_scores.json").read_text(encoding="utf-8"))
        ids = {m["model_id"] for m in ts["models"]}
        self.assertIn("Qwen/Qwen3-0.6B", ids)
        self.assertIn("Qwen/Qwen3-1.7B", ids)


if __name__ == "__main__":
    unittest.main(verbosity=2)
