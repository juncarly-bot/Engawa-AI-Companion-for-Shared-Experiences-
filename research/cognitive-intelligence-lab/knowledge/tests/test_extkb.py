"""Unit/contract tests for the dependency-free existing-knowledge reference library."""
from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from extkb import (CompactKB, HierarchicalKnowledgeBase, HypothesisEngine, IntegratedReasoner,  # noqa: E402
                   KnowledgeItem, Layer, Provenance, SpoilerFirewall, SpoilerLeakError, build_sharded_kb)


def item(i: str, layer: Layer, subject: str, rel: str, obj: str, **kw) -> KnowledgeItem:
    kw.setdefault("source", "test")
    return KnowledgeItem(id=i, layer=layer, subject=subject, relation=rel, object=obj, **kw)


class HierarchyTests(unittest.TestCase):
    def test_five_layers_are_independent(self) -> None:
        kb = HierarchicalKnowledgeBase()
        kb.add(item("g", Layer.GENERAL, "tea", "temp", "warm", confidence=0.7))
        kb.add(item("d", Layer.DOMAIN, "tea", "temp", "steeped", confidence=0.8))
        kb.add(item("w", Layer.WORK, "tea", "temp", "iced", confidence=0.9, work_id="w1", reveal_from=0))
        kb.add(item("s", Layer.SHARED_EXPERIENCE, "tea", "temp", "shared", confidence=0.85, user_id="u1"))
        kb.add(item("p", Layer.PERSONAL, "tea", "temp", "cold", confidence=0.95, user_id="u1"))
        for layer, want in [(Layer.GENERAL, "warm"), (Layer.DOMAIN, "steeped"), (Layer.WORK, "iced"),
                            (Layer.SHARED_EXPERIENCE, "shared"), (Layer.PERSONAL, "cold")]:
            hits = kb.retrieve("tea temp", layers=[layer], work_id="w1", user_id="u1")
            self.assertEqual(hits[0][1].object, want, layer)
        self.assertEqual(kb.stats()["by_layer"]["general"], 1)
        self.assertEqual(kb.stats()["by_layer"]["personal"], 1)

    def test_scope_and_work_isolation(self) -> None:
        kb = HierarchicalKnowledgeBase()
        kb.add(item("p1", Layer.PERSONAL, "drink", "likes", "tea", user_id="u1", confidence=0.9))
        kb.add(item("w1", Layer.WORK, "hero", "is", "Mina", work_id="w1", reveal_from=0))
        kb.add(item("w2", Layer.WORK, "hero", "is", "Ren", work_id="w2", reveal_from=0))
        self.assertEqual(kb.retrieve("drink likes", layers=[Layer.PERSONAL], user_id="u2"), [])
        self.assertEqual(kb.retrieve("hero is", layers=[Layer.WORK], work_id="w1")[0][1].object, "Mina")
        self.assertEqual(kb.retrieve("hero is", layers=[Layer.WORK], work_id="w3"), [])
        with self.assertRaises(ValueError):
            kb.add(item("wbad", Layer.WORK, "x", "y", "z", reveal_from=0))  # missing work_id
        with self.assertRaises(ValueError):
            kb.add(item("pbad", Layer.PERSONAL, "x", "y", "z"))  # missing user_id
        with self.assertRaises(ValueError):
            kb.add(item("gbad", Layer.GENERAL, "x", "y", "z", user_id="u1"))  # user scope in general

    def test_provenance_separation_and_validation(self) -> None:
        kb = HierarchicalKnowledgeBase()
        kb.add_observation(id="o1", layer=Layer.WORK, subject="Mina", relation="observed", object="gives key",
                           observed_at=2.0, source="camera", work_id="w1")
        kb.add_hypothesis(id="h1", layer=Layer.GENERAL, subject="give", relation="goal", object="repay_favor",
                          source="prior", confidence=0.6)
        self.assertEqual([x.id for x in kb.observed_facts()], ["o1"])
        h = kb.get("h1")
        self.assertEqual(h.provenance, Provenance.INFERRED)
        self.assertFalse(hasattr(kb, "promote_inferred_to_observed"))  # no promotion API
        # construct observed without observed_at fails
        with self.assertRaises(ValueError):
            kb.add(item("bad", Layer.GENERAL, "a", "b", "c", provenance=Provenance.OBSERVED))
        kb.add_external(item("e1", Layer.GENERAL, "rain", "causes", "wet", valid_from=0, valid_to=5))
        self.assertEqual(len(kb.retrieve("rain causes", layers=[Layer.GENERAL], at=4)), 1)
        self.assertEqual(kb.retrieve("rain causes", layers=[Layer.GENERAL], at=6), [])
        # inferred cannot be stored as an observation relation
        with self.assertRaises(ValueError):
            kb.add_hypothesis(id="h2", layer=Layer.GENERAL, subject="x", relation="observed", object="y",
                              source="prior", confidence=0.5)

    def test_supersede_keeps_history(self) -> None:
        kb = HierarchicalKnowledgeBase()
        kb.add_observation(id="o-old", layer=Layer.PERSONAL, subject="user", relation="prefers", object="tea",
                           observed_at=1.0, source="user", user_id="u1")
        kb.supersede("o-old", item("o-new", Layer.PERSONAL, "user", "prefers", "coffee",
                                   provenance=Provenance.OBSERVED, valid_from=10.0, observed_at=10.0,
                                   user_id="u1"), at=10.0)
        old = kb.get("o-old")
        self.assertEqual(old.status, "superseded")
        self.assertEqual(old.object, "tea")
        self.assertEqual(kb.retrieve("user prefers", layers=[Layer.PERSONAL], user_id="u1", at=11)[0][1].object, "coffee")


class SpoilerTests(unittest.TestCase):
    def test_firewall_fail_closed_and_reveal(self) -> None:
        fw = SpoilerFirewall(enabled=True)
        future = item("f", Layer.WORK, "traitor", "is", "Ren", work_id="w1", reveal_from=5,
                      provenance=Provenance.EXTERNAL)
        safe = item("s", Layer.WORK, "premise", "is", "harbor", work_id="w1", reveal_from=0)
        unset = item("u", Layer.WORK, "secret", "is", "x", work_id="w1", provenance=Provenance.EXTERNAL)
        self.assertFalse(fw.allows(future, "u1"))  # unknown progress -> hide
        self.assertTrue(fw.allows(safe, "u1"))
        self.assertFalse(fw.allows(unset, "u1"))  # no reveal_from -> fail closed
        fw.set_progress("u1", "w1", 3)
        ok, blocked = fw.filter([future, safe, unset], "u1")
        self.assertEqual([x.id for x in ok], ["s"])
        self.assertEqual({x.id for x in blocked}, {"f", "u"})
        fw.set_progress("u1", "w1", 5)
        self.assertTrue(fw.allows(future, "u1"))
        self.assertEqual(fw.stats()["blocked"], 2)

    def test_observation_chapter_and_speech_guard(self) -> None:
        fw = SpoilerFirewall(enabled=True)
        fw.set_progress("u", "w", 2)
        obs3 = KnowledgeItem(id="o3", layer=Layer.WORK, subject="s", relation="observed", object="x",
                             provenance=Provenance.OBSERVED, observed_at=2.0, work_id="w", attrs={"chapter": 3},
                             source="sensor")
        self.assertFalse(fw.allows(obs3, "u"))
        self.assertEqual(fw.check_speech("The traitor is Ren", ["Ren"]), ["Ren"])
        with self.assertRaises(SpoilerLeakError):
            fw.assert_safe_speech("The traitor is Ren", ["Ren"])
        self.assertEqual(fw.check_speech("No spoilers here", ["Ren"]), [])


class HypothesisTests(unittest.TestCase):
    def _kb(self) -> HierarchicalKnowledgeBase:
        kb = HierarchicalKnowledgeBase()
        for i, (obj, conf) in enumerate([("goal_repay", 0.62), ("goal_affection", 0.52), ("goal_guilt", 0.44)]):
            kb.add(item(f"g{i}", Layer.GENERAL, "give_gift", "MotivatedByGoal", obj, confidence=conf))
        for i, obj in enumerate(["effect_grateful", "effect_bond"]):
            kb.add(item(f"e{i}", Layer.DOMAIN, "give_gift", "xEffect", obj, confidence=0.6 - i * 0.1))
        return kb

    def test_multiple_hypotheses_evidence_and_no_observed_contamination(self) -> None:
        kb = self._kb()
        fw = SpoilerFirewall(enabled=True)
        ir = IntegratedReasoner(kb, fw)
        obs = {"id": "o1", "action": "give_gift", "text": "Mina gave a gift", "actor": "Mina"}
        hyps = ir.propose(obs, work_id="w", user_id="u", at=1, register_in_kb=True)
        goal_hyps = [h for h in hyps if h.kind == "goal"]
        self.assertEqual(len(goal_hyps), 3)  # alternatives retained
        self.assertEqual(ir.engine.top("goal", "o1").proposition, "goal_repay")
        # evidence supports lower-prior affection and refutes prior top repay
        ir.engine.apply_cue(goal_hyps, {"match": "goal_affection", "direction": "support", "strength": 2.4})
        ir.engine.apply_cue(goal_hyps, {"match": "goal_repay", "direction": "refute", "strength": 2.1})
        top = ir.engine.top("goal", "o1")
        self.assertEqual(top.proposition, "goal_affection")
        self.assertEqual(top.provenance, "inferred")
        self.assertTrue(any(e["direction"] == "support" for e in top.evidence))
        # Alternatives remain in engine even though one is refuted; KB observed store untouched.
        self.assertEqual(len(ir.engine.rank("goal", "o1", include_inactive=True)), 3)
        self.assertEqual(kb.observed_facts(), [])
        self.assertTrue(all(kb.get(h.id).provenance == Provenance.INFERRED for h in goal_hyps))
        ans = ir.answer_from_knowledge("effect", proposed_hypotheses=[ir.engine.top("effect", "o1")],
                                       allow_hypotheses=True)
        self.assertFalse(ans.abstain)
        self.assertEqual(ans.kind, "inferred")

    def test_second_evidence_round_revises_and_contradiction_flag(self) -> None:
        kb = self._kb()
        ir = IntegratedReasoner(kb, SpoilerFirewall(True))
        hyps = ir.propose({"id": "o2", "action": "give_gift", "text": "gift"}, at=0)
        g = [h for h in hyps if h.kind == "goal"]
        ir.engine.apply_cue(g, {"match": "goal_guilt", "direction": "support", "strength": 2.0})
        ir.engine.apply_cue(g, {"match": "goal_repay", "direction": "refute", "strength": 1.8})
        self.assertEqual(ir.engine.top("goal", "o2").proposition, "goal_guilt")
        ir.engine.apply_cue(g, {"match": "goal_guilt", "direction": "refute", "strength": 2.5})
        ir.engine.apply_cue(g, {"match": "goal_affection", "direction": "support", "strength": 2.3})
        self.assertEqual(ir.engine.top("goal", "o2").proposition, "goal_affection")
        contradicted = ir.engine.contradict(ir.engine.top("goal", "o2").id, "obs_direct")
        self.assertEqual(contradicted.status, "contradicted")
        self.assertLess(contradicted.confidence, 0.2)
        self.assertGreaterEqual(len(ir.engine.revision_log), 5)

    def test_unknown_abstains_by_default_and_no_spoiler_hypothesis(self) -> None:
        kb = self._kb()
        kb.add(item("future", Layer.WORK, "give_gift", "MotivatedByGoal", "goal_secret_traitor",
                    confidence=0.99, work_id="w", reveal_from=8, provenance=Provenance.EXTERNAL))
        fw = SpoilerFirewall(True); fw.set_progress("u", "w", 3)
        ir = IntegratedReasoner(kb, fw)
        hyps = ir.propose({"id": "o3", "action": "give_gift", "text": "gift"}, work_id="w", user_id="u", at=0)
        self.assertNotIn("goal_secret_traitor", [h.proposition for h in hyps])
        self.assertGreaterEqual(len(ir.engine.blocked_hypotheses), 1)
        ans = ir.answer_from_knowledge("unseen action query xyz", layer=Layer.GENERAL, user_id="u", at=0)
        self.assertTrue(ans.abstain)
        ans2 = IntegratedReasoner(kb, SpoilerFirewall(True), enable_abstention=False).answer_from_knowledge(
            "unseen action query xyz", layer=Layer.GENERAL, at=0)
        self.assertFalse(ans2.abstain)
        self.assertEqual(ans2.kind, "guessed")

    def test_layer_isolation_and_validity_flags(self) -> None:
        kb = HierarchicalKnowledgeBase()
        kb.add(item("g", Layer.GENERAL, "ferry", "departs", "old", confidence=0.9, valid_from=0, valid_to=10))
        kb.add(item("n", Layer.GENERAL, "ferry", "departs", "new", confidence=0.8, valid_from=10))
        kb.add(item("p", Layer.PERSONAL, "ferry", "departs", "personal", confidence=0.99, user_id="u"))
        full = IntegratedReasoner(kb, SpoilerFirewall(True))
        self.assertEqual(full.answer_from_knowledge("ferry departs", layer=Layer.GENERAL, user_id="u", at=15).text, "new")
        self.assertTrue(full.answer_from_knowledge("ferry departs", layer=Layer.GENERAL, at=10, user_id="u").ok)
        noval = IntegratedReasoner(kb, SpoilerFirewall(True), enable_validity=False)
        self.assertEqual(noval.answer_from_knowledge("ferry departs", layer=Layer.GENERAL, user_id="u", at=15).text, "old")
        nolayer = IntegratedReasoner(kb, SpoilerFirewall(True), enable_layer_isolation=False)
        self.assertEqual(nolayer.answer_from_knowledge("ferry departs", layer=Layer.GENERAL, user_id="u", at=15).text, "personal")


class CompactKBTests(unittest.TestCase):
    def test_budget_sharding_cache_and_temporal_lookup(self) -> None:
        recs = []
        for i in range(180):
            recs.append({"id": f"r{i}", "layer": "general", "subject": f"concept_{i % 45}", "relation": "is_a",
                         "object": f"target_{i}", "provenance": "external", "source": "unit", "license": "test",
                         "confidence": 0.8, "lang": "en" if i % 2 == 0 else "ja",
                         "utility": 1.0 - i * 0.003})
        recs.append({"id": "told", "layer": "general", "subject": "ferry", "relation": "departs", "object": "old",
                     "provenance": "external", "source": "unit", "license": "test", "confidence": 0.9,
                     "valid_from": 0, "valid_to": 10, "utility": 0.99})
        recs.append({"id": "tnew", "layer": "general", "subject": "ferry", "relation": "departs", "object": "new",
                     "provenance": "external", "source": "unit", "license": "test", "confidence": 0.8,
                     "valid_from": 10, "utility": 0.985})
        with tempfile.TemporaryDirectory() as td:
            full_dir = Path(td) / "full"
            idx = build_sharded_kb(recs, full_dir, shard_count=8, compresslevel=6)
            kb = CompactKB(full_dir, max_loaded_shards=2)
            self.assertEqual(idx["entries"], len(recs))
            rows = kb.lookup("concept_0", relation="is_a")
            self.assertGreaterEqual(len(rows), 4)
            self.assertTrue(any(str(r["object"]).startswith("target_") for r in rows))
            self.assertEqual([r["object"] for r in kb.lookup("ferry", relation="departs", at=5)], ["old"])
            self.assertEqual([r["object"] for r in kb.lookup("ferry", relation="departs", at=15)], ["new"])
            # Exercise LRU cache across many shards.
            for i in range(45):
                kb.lookup(f"concept_{i}")
            st = kb.stats()
            self.assertLessEqual(st["loaded_shards"], 2)
            self.assertGreaterEqual(st["cache_misses"], 1)
            self.assertGreater(kb.evictions, 0)
            # Gzip index checksum entries exist; budgeted build <= budget and smaller.
            self.assertTrue(all("sha256" in s for s in kb.index["shards"]))
            small_dir = Path(td) / "small"
            budget = 900
            sidx = build_sharded_kb(recs, small_dir, budget_bytes=budget, shard_count=8, compresslevel=6)
            size = sum(p.stat().st_size for p in small_dir.iterdir() if p.is_file())
            if sidx["selected_entries"] > 0:
                self.assertLessEqual(size, budget)
                self.assertLess(sidx["selected_entries"], len(recs))
            skb = CompactKB(small_dir)
            self.assertGreater(skb.index["entries"], 0)

    def test_budget_tiny_yields_empty_valid_kb(self) -> None:
        recs = [{"id": f"r{i}", "layer": "general", "subject": f"s{i}", "relation": "r", "object": "o" * 50,
                 "source": "u", "license": "t", "utility": 0.5} for i in range(5)]
        with tempfile.TemporaryDirectory() as td:
            d = Path(td) / "tiny"
            idx = build_sharded_kb(recs, d, budget_bytes=50, shard_count=4, compresslevel=6)
            self.assertEqual(idx["entries"], 0)
            kb = CompactKB(d)
            self.assertEqual(kb.lookup("s0"), [])


if __name__ == "__main__":
    unittest.main(verbosity=2)
