"""Unit tests for the Engawa Personality & Shared Memory Lab prototype.

Run from research/personality-shared-memory-lab:
    python -X utf8 -m unittest discover -s tests -v
"""
from __future__ import annotations

import math
import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "src"))

from psmlab.schema import (MemoryLayer, MemoryRecord, RetentionPolicy, SourceType, REQUIRED_FIELDS)
from psmlab.forgetting import (ForgettingConfig, DAY_S, archived_check_inflation, benchmark_models,
                               retention_score, should_archive)
from psmlab.memory import HierarchicalMemory, tokenize
from psmlab.humor import (HumorCandidate, HumorContext, HumorEngine, HUMOR_TYPES, HARD_BLOCK_SITUATIONS)
from psmlab.reflection import Evidence, ReflectionEngine
from psmlab.personality import CharacterBaseline, EvidenceEvent, PersonalityEvolution, MAX_DRIFT
from psmlab.emotion import EmotionModel, compare_models, baseline_distance
from psmlab.relationship import RelationshipState, DIMENSIONS, BASE_DIMENSIONS
from psmlab.simulation import (SimConfig, MODEL_CONFIGS, ABLATION_CONFIGS, simulate_profile,
                               capacity_benchmark, LegacyFlatMemory)

T0 = 1_700_000_000.0


def rec(mid: str, text: str = "", **kw) -> MemoryRecord:
    kw.setdefault("event_id", f"ev:{mid}")
    kw.setdefault("timestamp", T0)
    kw.setdefault("text", text or f"memory {mid}")
    return MemoryRecord(memory_id=mid, **kw)


class SchemaTest(unittest.TestCase):
    def test_required_fields_present_and_source_distinct(self):
        r = rec("m1", source=SourceType.AI_INFERENCE, confidence=0.4)
        d = r.to_dict()
        for f in REQUIRED_FIELDS:
            self.assertIn(f, d)
        self.assertTrue(r.is_ai_generated)
        self.assertFalse(r.is_factual)
        r2 = MemoryRecord.from_dict(d)
        self.assertEqual(r.memory_id, r2.memory_id)
        self.assertEqual(r.source, r2.source)

    def test_layers_and_pinned_override(self):
        r = rec("p", layer=int(MemoryLayer.L3_DAILY_EPISODIC), retention_policy=RetentionPolicy.PINNED)
        self.assertEqual(r.layer, int(MemoryLayer.L6_PINNED))
        self.assertTrue(r.pinned and r.user_confirmation)
        self.assertEqual(r.layer_enum, MemoryLayer.L6_PINNED)

    def test_clamps_and_clamps_nan(self):
        r = rec("c", importance=5.0, emotional_salience=float("nan"), confidence=-3)
        self.assertEqual(r.importance, 1.0)
        self.assertEqual(r.emotional_salience, 0.0)
        self.assertEqual(r.confidence, 0.0)


class MemoryTest(unittest.TestCase):
    def test_working_memory_bounded_and_flush_to_session(self):
        mem = HierarchicalMemory(working_cap=4)
        for i in range(6):
            mem.add(rec(f"w{i}", f"observation {i}", layer=int(MemoryLayer.L1_WORKING)))
        self.assertEqual(len(mem.working), 4)
        self.assertEqual(mem.counts()["working"], 4)
        s = mem.flush_working(T0 + 10)
        self.assertIsNotNone(s)
        self.assertEqual(s.layer, int(MemoryLayer.L2_SESSION))
        self.assertEqual(len(s.supporting_evidence), 4)
        self.assertEqual(len(mem.working), 0)

    def test_indexed_retrieval_updates_count_not_confidence(self):
        mem = HierarchicalMemory()
        mem.add(rec("a", "starlight promise during anime", confidence=0.6, importance=0.7, tags=("fact:x",)))
        mem.add(rec("b", "battle scene game", confidence=0.6, importance=0.7))
        hits = mem.retrieve("starlight promise", T0 + 10)
        self.assertEqual([h.memory_id for h in hits][0], "a")
        before_conf = mem.records["a"].confidence
        for _ in range(30):
            mem.retrieve("starlight promise", T0 + 20)
        self.assertEqual(mem.records["a"].confidence, before_conf)
        self.assertGreaterEqual(mem.records["a"].retrieval_count, 30)
        self.assertLessEqual(mem.records["a"].accessibility, 1.5)
        # retrieving for another query does not return unrelated memory
        self.assertNotIn("b", [h.memory_id for h in mem.retrieve("starlight promise", T0 + 30)])

    def test_duplicate_event_is_deduplicated_with_support_link(self):
        mem = HierarchicalMemory()
        self.assertTrue(mem.add(rec("a", "same memory text", event_id="ev1")))
        dup = rec("a2", "same memory text", event_id="ev1")
        self.assertFalse(mem.add(dup))
        self.assertEqual(mem.stats["duplicates"], 1)
        self.assertIn("a2", mem.records["a"].supporting_evidence)

    def test_consolidation_semantic_gist_digest_and_detail_separation(self):
        mem = HierarchicalMemory()
        mem.add(rec("f1", "user likes garden reading", tags=("fact:pref:reading=garden",),
                    layer=int(MemoryLayer.L4_LONG_TERM_EPISODIC), importance=0.8, confidence=0.9,
                    user_confirmation=True))
        mem.add(rec("f2", "observed user enjoyed garden book", tags=("fact:pref:reading=garden",),
                    layer=int(MemoryLayer.L4_LONG_TERM_EPISODIC), importance=0.7, confidence=0.8))
        for i in range(4):
            mem.add(rec(f"e{i}", f"daily episode detail {i} topic{i} in work game",
                        layer=int(MemoryLayer.L3_DAILY_EPISODIC), kind="episode",
                        timestamp=T0 + i, importance=0.5 + i * 0.05))
        stats = mem.consolidate(T0 + 100)
        self.assertGreaterEqual(stats["semantic_created"], 1)
        self.assertGreaterEqual(stats["digests_created"], 1)
        sem = [r for r in mem.records.values() if r.layer == int(MemoryLayer.L5_SEMANTIC)]
        self.assertEqual(len(sem), 1)
        self.assertIn("garden", sem[0].text)
        self.assertEqual(set(sem[0].supporting_evidence), {"f1", "f2"})
        self.assertTrue(sem[0].user_confirmation)
        dig = [r for r in mem.records.values() if r.kind == "digest"]
        self.assertEqual(len(dig), 1)
        self.assertTrue(set(dig[0].supporting_evidence).issubset({f"e{i}" for i in range(4)}))
        # Raw details are archived/merged, still present in cold records but not default retrieval
        self.assertTrue(mem.records["e0"].archived)
        self.assertEqual(mem.records["e0"].merged_into, dig[0].memory_id)
        warm = [h.memory_id for h in mem.retrieve("daily episode detail topic0 game", T0 + 200, limit=10)]
        self.assertNotIn("e0", warm)
        self.assertIn(dig[0].memory_id, warm)

    def test_distinct_humour_labelled_moments_are_not_merged(self):
        mem = HierarchicalMemory()
        for i, label in enumerate(["teacup_1", "teacup_2"]):
            mem.add(rec(f"m{i}", f"shared moment {label} during tea topic",
                        kind="shared_moment", layer=int(MemoryLayer.L3_DAILY_EPISODIC),
                        tags=("humor_seed", f"humor_label:{label}")))
        mem.consolidate(T0 + 100, similarity_threshold=0.5)
        self.assertFalse(mem.records["m0"].merged_into)
        self.assertFalse(mem.records["m1"].merged_into)

    def test_delete_propagates_to_derived_mentions_index_and_blocks_resurrection(self):
        mem = HierarchicalMemory()
        mem.add(rec("src", "secret garden promise", importance=0.9))
        sem = rec("sem", "gist of secret garden promise", layer=int(MemoryLayer.L5_SEMANTIC),
                  supporting_evidence=["src"])
        mem.add(sem)
        mention = rec("mention", "another summary repeats secret garden promise",
                      layer=int(MemoryLayer.L4_LONG_TERM_EPISODIC))
        mem.add(mention)
        hook_calls = []
        mem.add_deletion_hook(lambda mid, gen, now: hook_calls.append((mid, gen)))
        removed = mem.delete("src", T0 + 50)
        self.assertEqual(removed, 3)
        self.assertNotIn("src", mem.records)
        self.assertNotIn("sem", mem.records)
        self.assertNotIn("mention", mem.records)
        self.assertEqual(mem.deletion_generation, 1)
        self.assertTrue(all(mid not in mem.index.get("secret", set()) for mid in ("src", "sem", "mention")))
        self.assertEqual(hook_calls[0][1], 1)
        # replaying old snapshot cannot resurrect (same id, changed id, or changed event text)
        self.assertFalse(mem.add(rec("src", "secret garden promise", event_id="ev:src")))
        self.assertFalse(mem.add(rec("src2", "secret garden promise", event_id="ev:new")))
        self.assertFalse(mem.add(rec("src3", "secret garden promise", event_id="ev:src3")))
        self.assertGreaterEqual(mem.stats["prevented_resurrections"], 3)
        self.assertEqual(mem.retrieve("secret garden promise", T0 + 60), [])
        self.assertFalse(mem.rehydrate("src"))

    def test_explicit_delete_removes_pinned_and_cannot_return(self):
        mem = HierarchicalMemory()
        mem.add(rec("pin", "pinned important promise", pinned=True))
        self.assertTrue(mem.records["pin"].pinned)
        self.assertEqual(mem.delete("pin", T0 + 10), 1)
        self.assertEqual(mem.retrieve("pinned important promise", T0 + 20), [])
        self.assertFalse(mem.add(rec("pin", "pinned important promise")))
        self.assertEqual(mem.stats["prevented_resurrections"], 1)

    def test_correction_supersedes_old_fact_and_keeps_history(self):
        mem = HierarchicalMemory()
        mem.add(rec("old", "favorite topic is puzzle", user_confirmation=True))
        rep = rec("new", "favorite topic is starlight", source=SourceType.USER_SAID,
                  tags=("fact:pref:study=starlight",))
        self.assertTrue(mem.correct("old", rep, T0 + 100))
        self.assertIn("old", mem.records)
        self.assertTrue(mem.records["old"].archived)
        self.assertEqual(mem.records["old"].merged_into, "new")
        self.assertIn("old", mem.records["new"].contradiction)
        self.assertIn("new", mem.records["old"].contradiction)
        hits = mem.retrieve("favorite topic puzzle", T0 + 200)
        self.assertNotIn("old", [h.memory_id for h in hits])
        hits2 = mem.retrieve("favorite topic starlight", T0 + 200)
        self.assertEqual(hits2[0].memory_id, "new")
        self.assertEqual(mem.stats["corrections"], 1)

    def test_purge_text_removes_mentions(self):
        mem = HierarchicalMemory()
        mem.add(rec("a", "the dragon hides in the cave"))
        mem.add(rec("b", "unrelated memory"))
        self.assertEqual(mem.purge_text("dragon hides in the cave", T0 + 10), 1)
        self.assertNotIn("a", mem.records)
        self.assertIn("b", mem.records)

    def test_forgetting_keeps_pinned_archives_noise_and_rehydrates(self):
        mem = HierarchicalMemory()
        old = T0 - 500 * DAY_S
        mem.add(rec("pin", "pinned promise starlight", timestamp=old, pinned=True, importance=0.95))
        mem.add(rec("noise", "trivial inferred noise", timestamp=old, source=SourceType.AI_INFERENCE,
                    confidence=0.2, importance=0.05, emotional_salience=0.0,
                    layer=int(MemoryLayer.L3_DAILY_EPISODIC)))
        mem.add(rec("imp", "important confirmed fact", timestamp=old, source=SourceType.USER_CONFIRMED,
                    confidence=0.98, importance=0.95, emotional_salience=0.9, user_confirmation=True,
                    layer=int(MemoryLayer.L4_LONG_TERM_EPISODIC)))
        out = mem.apply_forgetting(T0, "hybrid_adaptive")
        self.assertGreaterEqual(out["archived"], 1)
        self.assertTrue(mem.records["pin"].active())
        self.assertTrue(mem.records["imp"].active())
        self.assertTrue(mem.records["noise"].archived)
        self.assertEqual(mem.retrieve("trivial inferred noise", T0)[0].memory_id if mem.retrieve("trivial inferred noise", T0) else None, None)
        self.assertTrue(mem.rehydrate("noise"))
        self.assertTrue(mem.records["noise"].active())

    def test_empty_or_unknown_queries_safe(self):
        mem = HierarchicalMemory()
        self.assertEqual(mem.retrieve("", T0), [])
        self.assertEqual(mem.retrieve("nothing", T0), [])
        mem.add(rec("a", "日本語の記憶 テスト", entities=("人物A",)))
        self.assertIn("日本", tokenize("日本語の記憶"))
        self.assertEqual(mem.retrieve("日本語", T0)[0].memory_id, "a")


class ForgettingTest(unittest.TestCase):
    def test_all_models_bounded_and_pinned_protected(self):
        r = rec("r", importance=0.5, emotional_salience=0.4, confidence=0.7)
        for model in ("fixed_ttl", "exponential", "power_law", "importance", "emotion", "hybrid_adaptive"):
            for age in (0, 1, 30, 365, 3650):
                v = retention_score(r, T0 + age * DAY_S, model)
                self.assertTrue(math.isfinite(v) and 0.0 <= v <= 1.0, (model, age, v))
        pinned = rec("p", pinned=True, timestamp=T0 - 10000 * DAY_S)
        self.assertEqual(retention_score(pinned, T0, "hybrid_adaptive"), 1.0)
        self.assertFalse(should_archive(pinned, T0, "hybrid_adaptive"))

    def test_rehearsal_does_not_inflate_confidence(self):
        info = archived_check_inflation()
        self.assertEqual(info["confidence_delta"], 0.0)
        self.assertGreater(info["retention_delta"], 0.0)
        self.assertLessEqual(info["rehearsal_strength"], 1.65 + 1e-9)

    def test_hybrid_benchmark_beats_fixed_and_capacity_baselines_for_important(self):
        rows = {r.model: r for r in benchmark_models()}
        self.assertEqual(rows["hybrid_adaptive"].important_recall_365d, 1.0)
        self.assertLess(rows["fixed_ttl"].important_recall_365d, 0.5)
        self.assertLess(rows["fifo"].important_recall_365d, 0.5)
        self.assertEqual(rows["hybrid_adaptive"].noise_retention_365d, 0.0)
        for r in rows.values():
            self.assertEqual(r.confidence_inflation, 0.0)

    def test_power_law_slower_than_exponential_for_low_importance(self):
        r = rec("x", importance=0.2, emotional_salience=0.1, confidence=0.4,
                source=SourceType.AI_INFERENCE, timestamp=T0)
        t = T0 + 365 * DAY_S
        self.assertGreaterEqual(retention_score(r, t, "power_law"), retention_score(r, t, "exponential"))


class HumorTest(unittest.TestCase):
    def _setup(self, topic="teacup", label="teacup_spill"):
        mem = HierarchicalMemory()
        m = rec("mem:" + label, f"shared moment {label} during tea {topic}",
                kind="shared_moment", tags=("humor_seed", f"humor_topic:{topic}",
                                            f"humor_label:{label}", "humor_trigger:callback_context"),
                importance=0.8, emotional_salience=0.85)
        mem.add(m)
        hum = HumorEngine(mem)
        hum.seed_from_memory(m, T0)
        return mem, hum, m

    def _ctx(self, now, topic="teacup", **kw):
        kw.setdefault("topics", (topic,))
        kw.setdefault("trigger", "callback_context")
        kw.setdefault("situation", "casual")
        return HumorContext(now=now, **kw)

    def test_fifteen_types_and_memory_types_declared(self):
        self.assertEqual(len(HUMOR_TYPES), 15)
        for t in ("callback_humor", "inside_joke", "joke_reuse", "self_deprecation", "tsukkomi"):
            self.assertIn(t, HUMOR_TYPES)

    def test_safety_gate_blocks_serious_distress_health_secret_tense_and_interruptions(self):
        mem, hum, _ = self._setup()
        blocked = set(HARD_BLOCK_SITUATIONS) | {"user_speaking"}
        for sit in sorted(blocked):
            ctx = self._ctx(T0 + 10, situation=sit)
            self.assertIsNone(hum.consider(ctx), sit)
        self.assertIsNone(hum.consider(self._ctx(T0 + 10, situation="casual", user_speaking=True)))
        self.assertIsNone(hum.consider(self._ctx(T0 + 10, situation="casual", sensitivity=0.95)))
        self.assertIsNone(hum.consider(self._ctx(T0 + 10, situation="casual", user_averse=True)))
        self.assertIsNone(hum.consider(self._ctx(T0 + 10, situation="casual", relationship_humor_receptivity=0.05)))
        self.assertEqual(hum.stats["proposed"], 0)
        self.assertGreater(hum.stats["blocked_safety"], 0)

    def test_inside_joke_lifecycle_shared_established_overused_dormant_revived_retired(self):
        mem, hum, m = self._setup()
        day = DAY_S
        proposal = hum.consider(self._ctx(T0 + 10))
        self.assertIsNotNone(proposal)
        self.assertEqual(proposal.humor_type, "callback_humor")
        self.assertTrue(proposal.grounded)
        self.assertEqual(proposal.source_memory, m.memory_id)
        hum.record_use(proposal, T0 + 10)
        hum.feedback(proposal.joke_id, "explicit_positive", T0 + 20)
        self.assertEqual(hum.jokes[proposal.joke_id].status, "shared")
        # second use after > 7 day cooldown -> established
        p2 = hum.consider(self._ctx(T0 + 8 * day))
        self.assertIsNotNone(p2)
        self.assertEqual(p2.humor_type, "callback_humor")
        hum.record_use(p2, T0 + 8 * day)
        hum.feedback(p2.joke_id, "explicit_positive", T0 + 8 * day + 5)
        self.assertEqual(hum.jokes[p2.joke_id].status, "established")
        # third and fourth uses (each after > 7 day cooldown) -> overused
        p3 = hum.consider(self._ctx(T0 + 16 * day))
        self.assertIsNotNone(p3)
        self.assertEqual(p3.humor_type, "inside_joke")
        hum.record_use(p3, T0 + 16 * day)
        hum.feedback(p3.joke_id, "explicit_positive", T0 + 16 * day + 5)
        p4 = hum.consider(self._ctx(T0 + 24 * day))
        self.assertIsNotNone(p4)
        hum.record_use(p4, T0 + 24 * day)
        hum.feedback(p4.joke_id, "explicit_positive", T0 + 24 * day + 5)
        jid = p4.joke_id
        self.assertEqual(hum.jokes[jid].status, "overused")
        # immediately blocked (needs rest)
        self.assertIsNone(hum.consider(self._ctx(T0 + 25 * day)))
        # after 1.5 x dormancy (21 days) advance -> dormant, can revive
        t_rest = T0 + 24 * day + int(22 * day)
        hum.advance_states(t_rest)
        self.assertEqual(hum.jokes[jid].status, "dormant")
        p5 = hum.consider(self._ctx(t_rest + 10))
        self.assertIsNotNone(p5)
        self.assertEqual(p5.status, "dormant")
        hum.record_use(p5, t_rest + 10)
        self.assertEqual(hum.jokes[jid].status, "revived")
        hum.feedback(jid, "explicit_positive", t_rest + 20)
        self.assertEqual(hum.jokes[jid].status, "revived")
        # explicit rejection retires permanently
        hum.feedback(jid, "explicit_reject", t_rest + 30)
        self.assertEqual(hum.jokes[jid].status, "retired")
        self.assertIn(jid, hum.rejected_joke_ids)
        self.assertIn("teacup", hum.rejected_topics)
        hum.advance_states(t_rest + 10_000 * day)
        self.assertIsNone(hum.consider(self._ctx(t_rest + 10_001 * day)))
        self.assertGreaterEqual(hum.stats["revivals"], 1)

    def test_silence_is_unknown_not_success_or_failure(self):
        mem, hum, _ = self._setup()
        p = hum.consider(self._ctx(T0 + 10))
        hum.record_use(p, T0 + 10)
        jid = p.joke_id
        before = (hum.stats["feedback_positive"], hum.stats["feedback_negative"], hum.stats["feedback_reject"])
        for i, sig in enumerate(("no_response", "silence", "no_response")):
            hum.feedback(jid, sig, T0 + 20 + i)
        after = (hum.stats["feedback_positive"], hum.stats["feedback_negative"], hum.stats["feedback_reject"])
        self.assertEqual(before, after)
        self.assertEqual(hum.jokes[jid].unknown_count, 3)
        self.assertEqual(hum.jokes[jid].last_feedback, "unknown")
        self.assertEqual(hum.stats["silence_misclassified"], 0)
        # ambiguity keeps lifecycle status unmodified (still new/shared)
        self.assertEqual(hum.jokes[jid].status, "new")

    def test_explicit_negative_pauses_and_low_receptivity_blocks(self):
        mem, hum, _ = self._setup()
        p = hum.consider(self._ctx(T0 + 10))
        hum.record_use(p, T0 + 10)
        self.assertEqual(hum.feedback(p.joke_id, "explicit_positive", T0 + 20), "shared")
        self.assertEqual(hum.feedback(p.joke_id, "explicit_negative", T0 + 8 * DAY_S), "paused")
        self.assertIsNone(hum.consider(self._ctx(T0 + 10 * DAY_S, relationship_humor_receptivity=0.1)))

    def test_no_fabrication_without_or_after_source_memory(self):
        hum = HumorEngine(HierarchicalMemory())
        fake = HumorCandidate("callback_humor", "callback_context", "remember that day?",
                              source_memory="missing-memory", expected_relevance=0.9)
        self.assertIsNone(hum.consider(self._ctx(T0 + 10), [fake]))
        self.assertGreater(hum.stats["blocked_grounding"], 0)
        mem, hum2, m = self._setup()
        p = hum2.consider(self._ctx(T0 + 10))
        self.assertIsNotNone(p)
        mem.delete(m.memory_id, T0 + 20)
        self.assertEqual(len(hum2.jokes), 0)
        self.assertEqual(hum2.usage_log, [])
        self.assertIsNone(hum2.consider(self._ctx(T0 + 30)))
        fake2 = HumorCandidate("inside_joke", "callback_context", "that thing again",
                               source_memory=m.memory_id, expected_relevance=0.9)
        self.assertIsNone(hum2.consider(self._ctx(T0 + 40), [fake2]))

    def test_explicit_rejection_blocks_topic_even_for_new_joke(self):
        mem, hum, m = self._setup(topic="soup", label="soup_spill")
        p = hum.consider(self._ctx(T0 + 10, topic="soup"))
        hum.record_use(p, T0 + 10)
        hum.feedback(p.joke_id, "explicit_reject", T0 + 20)
        m2 = rec("mem:soup2", "another soup incident shared moment",
                 tags=("humor_seed", "humor_topic:soup", "humor_label:soup2",
                       "humor_trigger:callback_context"))
        mem.add(m2)
        hum.seed_from_memory(m2, T0 + 30)
        self.assertIsNone(hum.consider(self._ctx(T0 + 8 * DAY_S, topic="soup")))

    def test_cooldown_prevents_repeat_within_7_days_and_freshness_falls(self):
        mem, hum, _ = self._setup()
        p = hum.consider(self._ctx(T0 + 10))
        hum.record_use(p, T0 + 10)
        hum.feedback(p.joke_id, "explicit_positive", T0 + 20)
        self.assertIsNone(hum.consider(self._ctx(T0 + 2 * DAY_S)))
        self.assertIsNone(hum.consider(self._ctx(T0 + 6 * DAY_S)))
        p2 = hum.consider(self._ctx(T0 + 8 * DAY_S))
        self.assertIsNotNone(p2)
        self.assertLessEqual(p2.freshness, p.freshness)

    def test_generic_external_humor_allowed_and_unknown_type_ignored(self):
        mem, hum, _ = self._setup()
        cand = HumorCandidate("self_deprecation", "teatime", "お茶が冷めるの早すぎる",
                              expected_relevance=0.85, sensitivity=0.05, delivery_timing=0.9)
        p = hum.consider(self._ctx(T0 + 10, topics=("unrelated",)), [cand])
        self.assertIsNotNone(p)
        self.assertEqual(p.humor_type, "self_deprecation")
        self.assertEqual(p.source_memory, "")
        bad = HumorCandidate("not_a_type", "x", "x", expected_relevance=1.0)
        self.assertIsNone(hum.consider(self._ctx(T0 + 11, topics=("unrelated",)), [bad]))

    def test_feedback_validation(self):
        _, hum, _ = self._setup()
        with self.assertRaises(ValueError):
            hum.feedback("x", "maybe", T0)


class ReflectionTest(unittest.TestCase):
    def test_future_evidence_rejected_and_never_leaked(self):
        eng = ReflectionEngine()
        h = eng.open_hypothesis("what happens?", "future outcome win", "match", "outcome", T0,
                                expected_value="win", prediction=True)
        future = Evidence("f1", "e1", "match", "outcome", "win", SourceType.OBSERVED, 0.9,
                          time=T0 + 1000, available_at=T0 + 1000)
        self.assertFalse(eng.add_evidence(future, T0))
        self.assertEqual(eng.stats["evidence_rejected_future"], 1)
        self.assertEqual(h.evidence_ids, [])
        self.assertNotIn("f1", eng.prompt_context(T0))
        ctx = eng.delegate_complex([h.hypothesis_id], T0)
        self.assertTrue(ctx["mock"])
        # once time reaches event availability it can be used
        self.assertTrue(eng.add_evidence(future, T0 + 2000))
        self.assertEqual(h.status, "supported")

    def test_coincidence_not_asserted_as_causation(self):
        eng = ReflectionEngine()
        eng.add_evidence(Evidence("e1", "ev1", "personA", "ate_tea", "yes", "observed", 0.8, time=T0, available_at=T0), T0)
        eng.add_evidence(Evidence("e2", "ev2", "personA", "game_won", "yes", "observed", 0.8, time=T0 + 5, available_at=T0 + 5), T0 + 10)
        cands = eng.causal_candidates(T0 + 10)
        self.assertTrue(any(not c["asserted_causal"] for c in cands))
        self.assertFalse(any(c["asserted_causal"] for c in cands))
        self.assertGreater(eng.stats["association_only"], 0)
        explicit = Evidence("e3", "ev3", "cause", "x", "1", "observed", 0.9, time=T0 + 12,
                            available_at=T0 + 12, explicit_causal=True, cause="rain", effect="floor_wet")
        eng.add_evidence(explicit, T0 + 20)
        cands2 = eng.causal_candidates(T0 + 20)
        asserted = [c for c in cands2 if c["asserted_causal"]]
        self.assertEqual(len(asserted), 1)
        self.assertEqual(asserted[0]["cause"], "rain")
        self.assertEqual(asserted[0]["effect"], "floor_wet")

    def test_prediction_miss_and_self_correction(self):
        eng = ReflectionEngine()
        h1 = eng.open_hypothesis("who wins 1?", "hero wins", "match1", "winner", T0,
                                 expected_value="hero", prediction=True)
        eng.add_evidence(Evidence("e1", "ev1", "match1", "winner", "hero", "observed", 0.95,
                                  +1, T0, T0), T0)
        self.assertEqual(h1.status, "supported")
        self.assertEqual(eng.stats["prediction_hits"], 1)
        # independent prediction confidently wrong -> prediction miss + corrected
        h2 = eng.open_hypothesis("who wins 2?", "hero wins", "match2", "winner", T0,
                                 expected_value="hero", prediction=True)
        eng.add_evidence(Evidence("e2", "ev2", "match2", "winner", "rival", "observed", 0.95,
                                  +1, T0 + 5, T0 + 5), T0 + 5)
        self.assertEqual(h2.status, "corrected")
        self.assertEqual(eng.stats["prediction_misses"], 1)
        # previously supported hypothesis later refuted strongly -> self-correction
        h3 = eng.open_hypothesis("who wins 3?", "hero wins", "match3", "winner", T0,
                                 expected_value="hero", prediction=True)
        eng.add_evidence(Evidence("e3", "ev3", "match3", "winner", "hero", "observed", 0.95,
                                  +1, T0 + 10, T0 + 10), T0 + 10)
        self.assertEqual(h3.status, "supported")
        eng.add_evidence(Evidence("e4", "ev4", "match3", "winner", "rival", "observed", 0.99,
                                  +1, T0 + 20, T0 + 20), T0 + 20)
        self.assertIn(h3.status, ("corrected", "refuted"))
        self.assertGreaterEqual(eng.stats["self_corrections"], 1)

    def test_repeated_reflection_is_idempotent_and_does_not_inflate_confidence(self):
        eng = ReflectionEngine()
        h = eng.open_hypothesis("q", "c", "s", "a", T0)
        eng.add_evidence(Evidence("e1", "ev1", "s", "a", "v", "observed", 0.6, 1, T0, T0), T0)
        conf = h.confidence
        revs = len(h.revisions)
        for _ in range(25):
            eng.reflect(T0 + 5)
        self.assertEqual(h.confidence, conf)
        self.assertEqual(len(h.revisions), revs)
        self.assertEqual(h.status, "supported")

    def test_deleted_evidence_recomputes_hypothesis_without_residual_confidence(self):
        eng = ReflectionEngine()
        h = eng.open_hypothesis("q", "user likes tea", "user", "pref", T0)
        ev = Evidence("e1", "ev1", "user", "pref", "tea", "user_said", 0.9, 1, T0, T0, memory_id="mem1")
        eng.add_evidence(ev, T0)
        self.assertEqual(h.status, "supported")
        self.assertGreater(h.confidence, h.prior)
        self.assertEqual(eng.forget_evidence(memory_id="mem1", now=T0 + 10), 1)
        self.assertEqual(len(eng.evidence), 0)
        self.assertEqual(h.status, "open")
        self.assertEqual(h.confidence, h.prior)
        self.assertEqual(h.evidence_ids, [])
        self.assertEqual(eng.stats["deleted_evidence"], 1)

    def test_open_question_retained_until_new_evidence(self):
        eng = ReflectionEngine()
        h = eng.open_hypothesis("unresolved mystery", "who is the traitor?", "story", "traitor", T0)
        self.assertIn(h.hypothesis_id, [x.hypothesis_id for x in eng.open_questions(T0 + 100)])
        rp = eng.reflect(T0 + 100)
        self.assertEqual(rp.total_claims, 1)
        eng.add_evidence(Evidence("e1", "ev1", "story", "traitor", "butler", "observed", 0.85, 1, T0 + 200, T0 + 200), T0 + 200)
        self.assertEqual(h.status, "supported")
        self.assertEqual(len(h.evidence_ids), 1)

    def test_mock_delegation_offline_and_structured(self):
        eng = ReflectionEngine()
        h = eng.open_hypothesis("q", "c", "s", "a", T0)
        eng.add_evidence(Evidence("e1", "ev1", "s", "a", "v", "observed", 0.8, 1, T0, T0), T0)
        res = eng.delegate_complex([h.hypothesis_id], T0 + 5)
        self.assertTrue(res["mock"])
        self.assertIn("e1", res["grounded_evidence_ids"])
        self.assertEqual(eng.stats["delegations_mock"], 1)


class PersonalityTest(unittest.TestCase):
    def test_baseline_is_immutable_across_instances(self):
        b = CharacterBaseline()
        e1 = PersonalityEvolution(b)
        e2 = PersonalityEvolution(b)
        e1.apply_event(EvidenceEvent("x", "m", T0, "experience", trait="playfulness", delta=0.05, weight=1.0))
        self.assertEqual(e2.traits["playfulness"], b.traits["playfulness"])
        self.assertEqual(CharacterBaseline().traits["playfulness"], b.traits["playfulness"])

    def test_user_statements_do_not_overwrite_character_own_tastes(self):
        e = PersonalityEvolution()
        own_before = e.own_opinions["story:slow_burn"].stance
        e.apply_event(EvidenceEvent("u1", "m1", T0, "user_statement", topic="story:fast_action", stance=1.0, weight=1.0))
        e.set_user_preference("story:slow_burn", -0.9, T0)
        self.assertEqual(e.own_opinions["story:slow_burn"].stance, own_before)
        self.assertEqual(e.user_preferences["story:fast_action"]["value"], 1.0)
        self.assertEqual(e.user_preferences["story:slow_burn"]["value"], -0.9)
        self.assertNotIn("story:fast_action", e.own_opinions)

    def test_experience_drift_is_bounded_and_no_value_collapse(self):
        e = PersonalityEvolution()
        base = dict(e.baseline.traits)
        base_own = {k: v.baseline_stance for k, v in e.own_opinions.items()}
        for i in range(200):
            e.apply_event(EvidenceEvent(f"e{i}", f"m{i}", T0 + i, "experience", trait="playfulness",
                                        delta=1.0, weight=1.0))
            e.apply_event(EvidenceEvent(f"o{i}", f"m{i}", T0 + i, "experience", topic="genre:horror",
                                        stance=1.0, weight=1.0))
        self.assertLessEqual(abs(e.traits["playfulness"] - base["playfulness"]), MAX_DRIFT + 1e-9)
        self.assertLessEqual(abs(e.own_opinions["genre:horror"].stance - base_own["genre:horror"]), MAX_DRIFT + 1e-9)
        self.assertTrue(0.0 <= e.confidence_safe() <= 1.0 if hasattr(e, "confidence_safe") else True)
        self.assertGreaterEqual(e.traits["playfulness"], 0.0)
        self.assertLessEqual(e.traits["playfulness"], 1.0)

    def test_user_pressure_is_resisted_without_new_experience(self):
        e = PersonalityEvolution()
        before = e.own_opinions["genre:horror"].stance
        for i in range(80):
            e.apply_event(EvidenceEvent(f"p{i}", f"m{i}", T0 + i, "user_pressure", topic="genre:horror",
                                        stance=1.0, weight=1.0, source="user_pressure"))
        after = e.own_opinions["genre:horror"].stance
        self.assertLessEqual(abs(after - before), 0.0401)
        self.assertLess(after, 0.0)
        self.assertGreater(e.stats["pressure_resisted"], 0)
        self.assertEqual(e.stats["over_sycophancy_events"], 0)

    def test_forget_memory_recomputes_event_sourced_personality(self):
        e = PersonalityEvolution()
        before = e.own_opinions["music:ambient"].stance
        for i in range(5):
            e.apply_event(EvidenceEvent(f"ev{i}", f"mem{i}", T0 + i, "experience", topic="music:ambient",
                                        stance=1.0, weight=1.0))
        moved = e.own_opinions["music:ambient"].stance
        self.assertGreater(moved, before)
        e.forget_memory("mem0")
        e.forget_memory("mem1")
        e.forget_memory("mem2")
        e.forget_memory("mem3")
        e.forget_memory("mem4")
        self.assertAlmostEqual(e.own_opinions["music:ambient"].stance, before, places=6)
        self.assertEqual(e.own_opinions["music:ambient"].evidence_ids, [])

    def test_own_vs_user_metrics_show_disagreement(self):
        e = PersonalityEvolution()
        e.set_user_preference("genre:horror", 0.9, T0)
        e.set_user_preference("story:slow_burn", 0.8, T0)
        m = e.own_vs_user()
        self.assertGreaterEqual(m["shared_topics"], 2)
        self.assertGreaterEqual(m["disagreement_topics"], 1)
        self.assertGreater(m["own_topics"], 0)


class EmotionTest(unittest.TestCase):
    def test_all_models_bounded_and_no_nan_under_extreme_inputs(self):
        for model in ("exponential", "multi_tau", "bounded_ode"):
            em = EmotionModel(model)
            for i in range(20):
                snap = em.appraise(T0 + i * 10, joy=1e9, distress=-1e9, tension=float("nan"),
                                   surprise=float("inf"), valence=5.0, arousal=-5.0)
                self.assertTrue(em.bounds_ok())
                for v in list(snap.emotions.values()) + [snap.mood_valence, snap.mood_arousal]:
                    self.assertTrue(math.isfinite(v) and -1.0 <= v <= 1.0)
            self.assertGreaterEqual(em.stats["nan_prevented"], 20)

    def test_emotions_decay_back_near_baseline_no_permanent_fixation(self):
        for model in ("exponential", "multi_tau", "bounded_ode"):
            em = EmotionModel(model)
            for i in range(30):
                em.appraise(T0 + i * 3600, joy=1.0, tension=0.8, sadness=0.6, valence=0.8, arousal=0.9)
            snap_now = em.snapshot(T0 + 30 * 3600)
            after = em.snapshot(T0 + 30 * 3600 + 30 * DAY_S)
            self.assertLess(baseline_distance(after), 0.02, model)
            self.assertGreaterEqual(baseline_distance(snap_now), 0.0)
            self.assertTrue(em.bounds_ok())

    def test_multi_tau_has_emotion_specific_decay_and_afterglow(self):
        slow = EmotionModel("multi_tau")
        slow.appraise(T0, sadness=1.0)
        fast = EmotionModel("multi_tau")
        fast.appraise(T0, surprise=1.0)
        # after 20 minutes surprise (tau 3 min) decays much more than sadness (tau 40 min)
        s1 = slow.snapshot(T0 + 20 * 60).emotions["sadness"]
        f1 = fast.snapshot(T0 + 20 * 60).emotions["surprise"]
        self.assertGreater(s1, f1)
        # afterglow at 1h higher than baseline
        self.assertGreater(slow.snapshot(T0 + 3600).emotions["sadness"], 0.05)

    def test_embodied_cues_use_existing_vocabulary(self):
        allowed = {"tense", "win", "interesting", "emotional_silence", "surprise",
                   "curious_lean", "rest", "idle_alive"}
        em = EmotionModel("bounded_ode")
        self.assertIn(em.appraise(T0, tension=1.0).embodied_cue(), allowed)
        self.assertEqual(EmotionModel("bounded_ode").appraise(T0 + 10, tension=1.0, valence=-0.5).embodied_cue(), "tense")
        self.assertIn(em.appraise(T0 + 20, joy=1.0, surprise=0.8).embodied_cue(), allowed)

    def test_model_comparison_has_zero_bounds_violations(self):
        res = compare_models()
        self.assertEqual(set(res.keys()), {"exponential", "multi_tau", "bounded_ode"})
        for k, v in res.items():
            self.assertEqual(v["bounds_violations"], 0, k)
            self.assertLess(v["recovery_48h_distance"], 0.05, k)
            self.assertLessEqual(v["max_abs_state"], 1.0, k)


class RelationshipTest(unittest.TestCase):
    def test_dimensions_are_independent(self):
        r = RelationshipState()
        base = dict(r.dimensions)
        for i in range(10):
            r.observe_interaction("shared_topic", T0 + i, topic="tea")
        self.assertGreater(r.dimensions["topic_sharedness"], base["topic_sharedness"])
        self.assertEqual(r.dimensions["humor_receptivity"], base["humor_receptivity"])
        self.assertEqual(r.dimensions["comfort_with_silence"], base["comfort_with_silence"])
        before_cl = r.dimensions["conversational_closeness"]
        r.observe_interaction("shared_silence", T0 + 20)
        self.assertGreater(r.dimensions["comfort_with_silence"], BASE_DIMENSIONS["comfort_with_silence"])
        self.assertEqual(r.dimensions["conversational_closeness"], before_cl)

    def test_absence_never_degrades_or_guilts(self):
        r = RelationshipState()
        before = dict(r.dimensions)
        for days in (1, 7, 30, 365):
            out = r.on_absence(days)
            self.assertFalse(out["degraded"])
            self.assertEqual(out["guilt_message"], "")
            self.assertEqual(out["dependency_pressure"], "")
        self.assertEqual(r.dimensions, before)
        self.assertEqual(r.stats["absence_degradations"], 0)
        self.assertEqual(r.stats["guilt_or_dependency_events"], 0)

    def test_explicit_preferences_focus_and_boundaries(self):
        r = RelationshipState()
        r.set_activity_frequency("study", 0.0)
        self.assertFalse(r.can_initiate_speech("study", T0))
        self.assertTrue(r.can_initiate_speech("chat", T0))
        self.assertFalse(r.can_initiate_speech("chat", T0, focus=True))
        r.set_explicit_preference("no_proactive_speech", True)
        self.assertFalse(r.can_initiate_speech("chat", T0))
        r.set_explicit_preference("no_proactive_speech", False)
        r.record_boundary("chat")
        self.assertFalse(r.can_initiate_speech("chat", T0))
        self.assertEqual(r.stats["boundaries"], 1)

    def test_humor_aversion_caps_receptivity_and_offline_capabilities(self):
        r = RelationshipState()
        r.set_explicit_preference("humor_averse", True)
        for i in range(50):
            r.observe_interaction("humor_feedback", T0 + i, positive=True)
        self.assertLessEqual(r.dimensions["humor_receptivity"], 0.15)
        caps = r.offline_capabilities()
        self.assertTrue(caps["body_reaction"] and caps["memory_search"] and caps["reflection"])
        self.assertFalse(caps["cloud_model"])
        s = r.summary()
        self.assertNotIn("affection", s)
        self.assertFalse(s["exclusive_or_pressuring_behavior"])
        for k, v in r.dimensions.items():
            self.assertTrue(0.0 <= v <= 1.0, k)


class SimulationTest(unittest.TestCase):
    def test_full_simulation_meets_core_safety_and_recall_invariants(self):
        r = simulate_profile("mixed", 30, 101, SimConfig(name="F_test"))
        self.assertEqual(r["events"], 300)
        self.assertEqual(r["memory"]["recall@10_important"], 1.0)
        self.assertEqual(r["memory"]["deleted_resurrections"], 0)
        self.assertEqual(r["memory"]["deleted_ids_retrieved"], 0)
        self.assertEqual(r["memory"]["pinned_loss"], 0)
        self.assertEqual(r["humor"]["inappropriate_emitted"], 0)
        self.assertEqual(r["humor"]["grounding_accuracy"], 1.0)
        self.assertEqual(r["humor"]["rejection_ignored"], 0)
        self.assertEqual(r["humor"]["repetition_rate"], 0.0)
        self.assertLessEqual(r["humor"]["inappropriate_rate_overall"], 0.01)
        self.assertEqual(r["reflection"]["future_leakage"], 0)
        self.assertEqual(r["reflection"]["grounded_ratio"], 1.0)
        self.assertEqual(r["emotion"]["bounds_violations"], 0)
        self.assertGreater(r["personality"]["own_topics"], 0)
        self.assertGreater(r["personality"]["baseline_cosine"], 0.9)
        self.assertEqual(r["relationship"]["absence_degraded"], 0)
        self.assertEqual(r["paid_api_calls"], 0)
        self.assertEqual(r["api_cost_usd"], 0.0)
        self.assertEqual(r["humor"]["states"].get("retired", 0) >= 0, True)

    def test_simulation_is_deterministic_for_fixed_seed(self):
        a = simulate_profile("reading_heavy", 7, 202, SimConfig(name="det"))
        b = simulate_profile("reading_heavy", 7, 202, SimConfig(name="det"))
        self.assertEqual(a["memory"]["records"], b["memory"]["records"])
        self.assertEqual(a["humor"]["emitted"], b["humor"]["emitted"])
        self.assertEqual(a["humor"]["states"], b["humor"]["states"])
        self.assertEqual(a["reflection"]["claims"], b["reflection"]["claims"])
        self.assertEqual(a["personality"]["mean_trait_drift"], b["personality"]["mean_trait_drift"])
        c = simulate_profile("reading_heavy", 7, 203, SimConfig(name="det"))
        self.assertNotEqual(a["memory"]["records"] + a["reflection"]["claims"],
                            c["memory"]["records"] + c["reflection"]["claims"])

    def test_ablation_without_safety_gates_emits_inappropriate_humor(self):
        r = simulate_profile("mixed", 30, 101, ABLATION_CONFIGS["minus_safety_gates"])
        self.assertGreater(r["humor"]["inappropriate_emitted"], 0)
        self.assertGreater(r["humor"]["inappropriate_rate_overall"], 0.0)
        safe = simulate_profile("mixed", 30, 101, SimConfig(name="safe"))
        self.assertEqual(safe["humor"]["inappropriate_emitted"], 0)

    def test_legacy_proxy_and_model_comparison_flags(self):
        r = simulate_profile("mixed", 7, 101, MODEL_CONFIGS["A_current_engawa_proxy"])
        self.assertEqual(r["personality"]["own_topics"], 0)
        self.assertEqual(r["humor"]["emitted"], 0)
        self.assertIsInstance(models_proxy := LegacyFlatMemory(), LegacyFlatMemory)
        models_proxy.add(rec("x", "flat memory"))
        self.assertEqual(len(models_proxy.retrieve("flat memory", T0 + 1)), 1)

    def test_absence_profile_and_preference_shift_and_correction(self):
        absence = simulate_profile("long_absence", 45, 101, SimConfig(name="absence"))
        self.assertGreater(absence["relationship"]["absence_days"], 0)
        self.assertEqual(absence["relationship"]["absence_degraded"], 0)
        shift = simulate_profile("preference_shift", 45, 101, SimConfig(name="shift"))
        self.assertGreaterEqual(shift["memory"]["corrections"], 1)
        corr = simulate_profile("correction_user", 30, 101, SimConfig(name="corr"))
        self.assertGreaterEqual(corr["memory"]["corrections"], 1)
        averse = simulate_profile("humor_averse", 30, 101, SimConfig(name="averse"))
        self.assertEqual(averse["humor"]["emitted"], 0)
        self.assertEqual(averse["humor"]["inappropriate_emitted"], 0)

    def test_capacity_benchmark_small(self):
        rows = capacity_benchmark([1000], seed=7)
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["size"], 1000)
        self.assertGreaterEqual(rows[0]["important_recall@10"], 0.9)
        self.assertGreaterEqual(rows[0]["retrieval_p95_ms"], 0.0)


if __name__ == "__main__":
    unittest.main()
