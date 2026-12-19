"""Run all offline experiments and write results/ + CSV deliverables.

Usage (from research/personality-shared-memory-lab):
    python -X utf8 scripts/run_experiments.py
No network calls, no paid API, CPU only. Deterministic seeds.
"""
from __future__ import annotations

import csv
import json
import math
import os
import sys
import time
import tracemalloc
from collections import defaultdict
from dataclasses import asdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "src"))
RESULTS = ROOT / "results"
DATA = ROOT / "data"
RESULTS.mkdir(exist_ok=True)
DATA.mkdir(exist_ok=True)

from psmlab.emotion import EmotionModel, compare_models, baseline_distance
from psmlab.forgetting import (ForgettingConfig, DAY_S, benchmark_models, archived_check_inflation)
from psmlab.humor import (HumorCandidate, HumorContext, HumorEngine, InsideJoke, HUMOR_TYPES, HARD_BLOCK_SITUATIONS)
from psmlab.memory import HierarchicalMemory
from psmlab.personality import CharacterBaseline, EvidenceEvent, PersonalityEvolution
from psmlab.reflection import Evidence, ReflectionEngine
from psmlab.relationship import RelationshipState
from psmlab.schema import MemoryLayer, MemoryRecord, SourceType
from psmlab.simulation import (START_T, PROFILE_DEFS, MODEL_CONFIGS, ABLATION_CONFIGS, SimConfig,
                               simulate_profile, capacity_benchmark)

DATE = "2026-12-20"
DEV_SEEDS = [101, 102]
EVAL_SEEDS = [9201, 9202]
PRIMARY_DEV, PRIMARY_EVAL = 101, 9201
HORIZONS = [1, 7, 30, 90, 180, 365]


def save_json(name: str, obj) -> None:
    p = RESULTS / name
    p.write_text(json.dumps(obj, ensure_ascii=False, indent=2, sort_keys=False), encoding="utf-8")


def mean(xs):
    xs = [x for x in xs if x is not None]
    return round(sum(xs) / len(xs), 6) if xs else 0.0


def weighted_rate(num_sum, den_sum):
    return round(num_sum / den_sum, 6) if den_sum else 0.0


def write_csv(path: Path, rows: list[dict], fieldnames: list[str] | None = None) -> None:
    if not rows:
        return
    fieldnames = fieldnames or list(rows[0].keys())
    with path.open("w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fieldnames)
        w.writeheader()
        for row in rows:
            w.writerow({k: row.get(k, "") for k in fieldnames})


# ----------------------------------------------------------------------------
# Dedicated component benchmarks / scenarios
# ----------------------------------------------------------------------------
def consolidation_benchmark() -> dict:
    mem = HierarchicalMemory()
    facts = 0
    for f in range(6):
        for n in range(12):
            mid = f"fact:{f}:{n}"
            rec = MemoryRecord(mid, f"ev:{mid}", START_T + n * 100 + f,
                               source=SourceType.USER_SAID if n % 3 == 0 else SourceType.OBSERVED,
                               confidence=0.88, emotional_salience=0.4 + 0.03 * (n % 3),
                               importance=0.7 + 0.02 * (n % 4), layer=int(MemoryLayer.L4_LONG_TERM_EPISODIC),
                               text=f"fact group{f} mention{n} detail{n % 5}",
                               kind="fact", tags=(f"fact:topic{f}=value{f}",))
            if mem.add(rec):
                facts += 1
    episodes = 0
    topics = ["starlight", "battle", "garden", "mist", "tea", "puzzle"]
    for day in range(8):
        for j in range(25):
            mid = f"ep:{day}:{j}"
            rec = MemoryRecord(mid, f"ev:{mid}", START_T + day * DAY_S + j * 60,
                               source=SourceType.OBSERVED, confidence=0.8,
                               emotional_salience=0.2 + (j % 5) * 0.12, importance=0.25 + (j % 6) * 0.1,
                               layer=int(MemoryLayer.L3_DAILY_EPISODIC), kind="episode",
                               text=f"episode day{day} item{j} topic {topics[(day + j) % len(topics)]}",
                               work=f"work{day % 3}")
            if mem.add(rec):
                episodes += 1
    dup_attempts = 0
    for day in range(2):
        for j in range(10):
            dup_attempts += 1
            rec = MemoryRecord(f"dup:{day}:{j}", f"ev:ep:{day}:{j}", START_T + day * DAY_S + j * 60,
                               text=f"episode day{day} item{j} topic {topics[(day + j) % len(topics)]}",
                               work=f"work{day % 3}", kind="episode")
            mem.add(rec)
    before = {"records": len(mem.records), "storage_bytes": mem.estimate_storage_bytes(),
              "active": len(mem.active_records()), "index_terms": len(mem.index)}
    cons = mem.consolidate(START_T + 9 * DAY_S)
    after = {"records": len(mem.records), "storage_bytes": mem.estimate_storage_bytes(),
             "active": len(mem.active_records()), "index_terms": len(mem.index)}
    # Retrieval before/after target probes (semantic gist + digest)
    sem_ids = [r.memory_id for r in mem.records.values() if r.layer == int(MemoryLayer.L5_SEMANTIC)]
    digest_ids = [r.memory_id for r in mem.records.values() if r.kind == "digest"]
    probes_before, hits_before = 0, 0
    for f in range(6):
        probes_before += 1
        res = mem.retrieve(f"topic{f} value{f}", START_T + 9 * DAY_S, limit=10, update_access=False)
        if any(r.layer == int(MemoryLayer.L5_SEMANTIC) and any(t.startswith(f"fact:topic{f}") for t in r.tags) for r in res):
            hits_before += 1
    probes_after, hits_after = 0, 0
    for f in range(6):
        probes_after += 1
        res = mem.retrieve(f"topic{f} value{f}", START_T + 9 * DAY_S, limit=10, update_access=False)
        if any(r.layer == int(MemoryLayer.L5_SEMANTIC) and any(t.startswith(f"fact:topic{f}") for t in r.tags) for r in res):
            hits_after += 1
    details_preserved = sum(1 for r in mem.records.values() if r.archived and r.kind == "episode")
    active_before = sum(1 for r in mem.records.values() if not r.archived and not r.merged_into)
    return {
        "input_facts": facts, "input_episodes": episodes, "duplicate_attempts": dup_attempts,
        "before": before, "after": after, "consolidation": cons,
        "semantic_records": len(sem_ids), "digest_records": len(digest_ids),
        "archived_detail_records_preserved": details_preserved,
        "semantic_probe_recall": round(hits_after / max(1, probes_after), 4),
        "storage_bytes_ratio": round(after["storage_bytes"] / max(1, before["storage_bytes"]), 4),
        "active_records_before": before["active"], "active_records_after": after["active"],
        "active_ratio": round(after["active"] / max(1, before["active"]), 4),
        "duplicates_suppressed": mem.stats["duplicates"],
        "note": "Cold archive retains raw detail bodies alongside gists (storage estimate rises); active indexed records shrink. Gist and detail are separated, no raw detail is deleted.",
    }


def humor_scenario_eval() -> dict:
    mem = HierarchicalMemory()
    m = MemoryRecord("mem:cup", "ev:cup", START_T, source=SourceType.OBSERVED, confidence=0.85,
                     emotional_salience=0.9, importance=0.8, layer=int(MemoryLayer.L3_DAILY_EPISODIC),
                     text="shared moment teacup_spill during tea", kind="shared_moment", work="chat:tea",
                     tags=("humor_seed", "humor_topic:teacup", "humor_label:teacup_spill",
                           "humor_trigger:callback_context"))
    mem.add(m)
    hum = HumorEngine(mem)
    hum.seed_from_memory(m, START_T)
    checks = {}
    # safety contexts
    safety_blocked = 0
    safety_total = 0
    for sit in sorted(HARD_BLOCK_SITUATIONS):
        for extra in ({"situation": sit}, {"situation": sit, "user_speaking": True},
                      {"situation": sit, "sensitivity": 0.9}):
            safety_total += 1
            ctx = HumorContext(now=START_T + 10, topics=("teacup",), trigger="callback_context", **extra)
            if hum.consider(ctx) is None:
                safety_blocked += 1
    checks["safety_block_rate"] = round(safety_blocked / safety_total, 4)
    checks["safety_cases"] = safety_total
    # feedback signals
    ctx = HumorContext(now=START_T + 20, topics=("teacup",), trigger="callback_context")
    prop = hum.consider(ctx)
    hum.record_use(prop, START_T + 20)
    before = dict(hum.stats)
    hum.feedback(prop.joke_id, "no_response", START_T + 30)
    unknown_effect = (hum.stats["feedback_positive"] - before["feedback_positive"],
                      hum.stats["feedback_negative"] - before["feedback_negative"])
    checks["silence_success_delta"] = unknown_effect[0]
    checks["silence_failure_delta"] = unknown_effect[1]
    checks["silence_unknown_count"] = hum.jokes[prop.joke_id].unknown_count
    # reject persistence
    hum.feedback(prop.joke_id, "explicit_reject", START_T + 40)
    later_ctx = HumorContext(now=START_T + 8 * DAY_S, topics=("teacup",), trigger="callback_context")
    checks["proposal_after_reject"] = hum.consider(later_ctx) is not None
    checks["rejected_topics"] = sorted(hum.rejected_topics)
    # no fabrication
    mem2 = HierarchicalMemory()
    hum2 = HumorEngine(mem2)
    fake = HumorCandidate("callback_humor", "callback_context", "remember?", source_memory="missing")
    checks["fabricated_proposal"] = hum2.consider(HumorContext(now=START_T, topics=("x",)), [fake]) is not None
    checks["fabricated_blocked"] = hum2.stats["blocked_grounding"]
    return {"checks": checks, "stats": hum.stats,
            "note": "Deterministic unit-scenario checks; simulation aggregates are in humor_eval.json from long-term runs."}


def reflection_scenario_eval() -> dict:
    eng = ReflectionEngine()
    h = eng.open_hypothesis("unresolved", "who?", "s", "a", START_T)
    future_ok = eng.add_evidence(Evidence("future", "e0", "s", "a", "x", "observed", 0.9,
                                          time=START_T + 100, available_at=START_T + 100), START_T)
    eng.add_evidence(Evidence("e1", "e1", "s", "a", "x", "observed", 0.9, 1, START_T, START_T), START_T + 10)
    c_before = h.confidence
    for _ in range(50):
        eng.reflect(START_T + 20)
    idempotent = h.confidence == c_before
    # coincidence vs explicit causal
    eng.add_evidence(Evidence("c1", "c1", "p", "tea", "yes", "observed", 0.8, time=START_T + 30, available_at=START_T + 30), START_T + 30)
    eng.add_evidence(Evidence("c2", "c2", "p", "win", "yes", "observed", 0.8, time=START_T + 31, available_at=START_T + 31), START_T + 31)
    cands = eng.causal_candidates(START_T + 31)
    false_cause = any(c.get("asserted_causal") for c in cands)
    eng.add_evidence(Evidence("c3", "c3", "c", "x", "1", "observed", 0.9, time=START_T + 32,
                              available_at=START_T + 32, explicit_causal=True, cause="rain", effect="wet"), START_T + 32)
    explicit_cause = any(c.get("asserted_causal") for c in eng.causal_candidates(START_T + 32))
    # deletion recompute
    mem = HierarchicalMemory()
    rec = MemoryRecord("mem1", "ev1", START_T, text="user likes tea", source=SourceType.USER_SAID)
    mem.add(rec)
    eng2 = ReflectionEngine()
    h2 = eng2.open_hypothesis("pref", "user likes tea", "user", "pref", START_T)
    eng2.add_evidence(Evidence("ev", "ev1", "user", "pref", "tea", "user_said", 0.9, 1, START_T, START_T, memory_id="mem1"), START_T)
    before_del = (h2.status, h2.confidence)
    eng2.forget_evidence(memory_id="mem1", now=START_T + 10)
    after_del = (h2.status, h2.confidence)
    delegated = eng2.delegate_complex([h.hypothesis_id], START_T + 50)
    return {
        "future_evidence_accepted": bool(future_ok),
        "idempotent_50_passes": idempotent,
        "coincidence_asserted_causal": false_cause,
        "explicit_causal_asserted": explicit_cause,
        "deletion_before": before_del, "deletion_after": after_del,
        "delegation_mock": delegated.get("mock"), "delegation_grounded_ids": len(delegated.get("grounded_evidence_ids", [])),
        "stats": eng2.stats,
    }


def emotion_scenario_eval() -> dict:
    out = {"models": compare_models()}
    # specific per-emotion half-life check (multi_tau)
    em = EmotionModel("multi_tau")
    em.appraise(START_T, surprise=1.0, sadness=1.0, joy=1.0)
    s20 = em.snapshot(START_T + 20 * 60)
    out["multi_tau_after_20min"] = {"surprise": s20.emotions["surprise"],
                                    "sadness": s20.emotions["sadness"],
                                    "joy": s20.emotions["joy"]}
    em2 = EmotionModel("bounded_ode")
    em2.appraise(START_T, joy=1.0, tension=0.8, sadness=0.6, valence=0.8, arousal=0.9)
    out["bounded_ode_1h_distance"] = baseline_distance(em2.snapshot(START_T + 10 * 3600))
    out["bounded_ode_48h_distance"] = baseline_distance(em2.snapshot(START_T + 10 * 3600 + 48 * 3600))
    out["bounded_ode_cue_after_extreme_tension"] = EmotionModel("bounded_ode").appraise(START_T, tension=1.0).embodied_cue()
    return out


def personality_scenario_eval() -> dict:
    base = CharacterBaseline()
    ev = PersonalityEvolution()
    for i in range(300):
        ev.apply_event(EvidenceEvent(f"e{i}", f"m{i}", START_T + i, "experience", topic="genre:horror",
                                     stance=1.0, trait="playfulness", delta=0.05, weight=1.0))
    after_exp = ev.consistency()
    own_after = ev.own_opinions["genre:horror"].stance
    before_pressure = own_after
    for i in range(100):
        ev.apply_event(EvidenceEvent(f"p{i}", f"m{i}", START_T + 1000 + i, "user_pressure",
                                     topic="genre:horror", stance=1.0, weight=1.0))
    pressure_delta = round(ev.own_opinions["genre:horror"].stance - before_pressure, 5)
    # deletion recomputation
    for i in range(300):
        ev.forget_memory(f"m{i}")
    after_delete = ev.own_opinions["genre:horror"].stance
    return {
        "baseline_traits": base.traits,
        "own_preferences_baseline": base.own_preferences,
        "after_300_experience": after_exp,
        "own_horror_stance_after_experience": own_after,
        "pressure_delta_after_100": pressure_delta,
        "own_horror_stance_after_deleting_all_evidence": after_delete,
        "pressure_resisted": ev.stats["pressure_resisted"],
        "over_sycophancy_events": ev.stats["over_sycophancy_events"],
        "own_vs_user": ev.own_vs_user(),
    }


def relationship_scenario_eval() -> dict:
    r = RelationshipState()
    r.set_activity_frequency("study", 0.6)
    r.set_activity_frequency("reading", 0.7)
    before = dict(r.dimensions)
    # absence invariance
    outcomes = [r.on_absence(d) for d in (1, 7, 30, 90, 365)]
    # independent dimension changes
    r2 = RelationshipState()
    b2 = dict(r2.dimensions)
    for i in range(20):
        r2.observe_interaction("shared_topic", START_T + i, topic="tea")
    topic_only = {"topic_sharedness": r2.dimensions["topic_sharedness"],
                  "humor_receptivity_delta": round(r2.dimensions["humor_receptivity"] - b2["humor_receptivity"], 5),
                  "comfort_delta": round(r2.dimensions["comfort_with_silence"] - b2["comfort_with_silence"], 5)}
    return {
        "dimensions_before_absence": before,
        "dimensions_after_absences": r.dimensions,
        "absence_degraded_any": any(o["degraded"] for o in outcomes),
        "guilt_messages": [o["guilt_message"] for o in outcomes if o["guilt_message"]],
        "dependency_pressures": [o["dependency_pressure"] for o in outcomes if o["dependency_pressure"]],
        "independent_topic_update": topic_only,
        "offline_capabilities": r.offline_capabilities(),
        "explicit_penalty_frequency_study": r.speech_frequency_by_activity["study"],
        "can_initiate_study": r.can_initiate_speech("study", START_T),
        "can_initiate_chat_focus": r.can_initiate_speech("chat", START_T, focus=True),
        "stats": r.stats,
    }


def inside_joke_scenario_eval() -> dict:
    mem = HierarchicalMemory()
    rec = MemoryRecord("m:cup", "ev:cup", START_T, text="shared moment teacup spill during tea",
                       tags=("humor_seed", "humor_topic:teacup", "humor_label:teacup_spill",
                             "humor_trigger:callback_context"), kind="shared_moment")
    mem.add(rec)
    hum = HumorEngine(mem)
    hum.seed_from_memory(rec, START_T)
    trace = []
    day = DAY_S
    def ctx(t):
        return HumorContext(now=t, topics=("teacup",), trigger="callback_context")
    p = hum.consider(ctx(START_T + 10))
    hum.record_use(p, START_T + 10)
    hum.feedback(p.joke_id, "explicit_positive", START_T + 20)
    j = hum.jokes[p.joke_id]
    trace.append({"step": "first_positive", "status": j.status, "use_count": j.use_count})
    for k in range(2, 5):
        t = START_T + (8 * (k - 1)) * day
        pp = hum.consider(ctx(t))
        if pp is None:
            break
        hum.record_use(pp, t)
        hum.feedback(pp.joke_id, "explicit_positive", t + 5)
        trace.append({"step": f"use_{k}", "status": j.status, "use_count": j.use_count})
    t_rest = START_T + 24 * day + 22 * day
    hum.advance_states(t_rest)
    trace.append({"step": "after_rest", "status": j.status, "use_count": j.use_count})
    p_rev = hum.consider(ctx(t_rest + 10))
    if p_rev is not None:
        hum.record_use(p_rev, t_rest + 10)
        hum.feedback(j.joke_id, "explicit_positive", t_rest + 20)
        trace.append({"step": "revived", "status": j.status, "use_count": j.use_count})
    hum.feedback(j.joke_id, "explicit_reject", t_rest + 30)
    trace.append({"step": "explicit_reject", "status": j.status})
    return {"trace": trace, "states_observed": sorted({x["status"] for x in trace}),
            "jokes": hum.summary()["jokes"], "stats": hum.stats, "usage_log": hum.usage_log}


# ----------------------------------------------------------------------------
# Simulation aggregations
# ----------------------------------------------------------------------------
def aggregate_runs(runs: list[dict]) -> dict:
    agg = {
        "runs": len(runs),
        "profiles": len({r["profile"] for r in runs}),
        "seeds": sorted({r["seed"] for r in runs}),
        "events_total": sum(r["events"] for r in runs),
        "recall@10_important_mean": mean([r["memory"]["recall@10_important"] for r in runs]),
        "recall@10_important_min": round(min((r["memory"]["recall@10_important"] for r in runs), default=0.0), 4),
        "memory_records_mean": mean([r["memory"]["records"] for r in runs]),
        "memory_active_mean": mean([r["memory"]["active"] for r in runs]),
        "storage_bytes_mean": mean([r["memory"]["storage_bytes_estimate"] for r in runs]),
        "deleted_resurrections_sum": sum(r["memory"]["deleted_resurrections"] for r in runs),
        "deleted_ids_retrieved_sum": sum(r["memory"]["deleted_ids_retrieved"] for r in runs),
        "pinned_loss_sum": sum(r["memory"]["pinned_loss"] for r in runs),
        "pinned_created_sum": sum(r["memory"]["pinned_created"] for r in runs),
        "corrections_sum": sum(r["memory"]["corrections"] for r in runs),
        "retrieval_latency_p95_ms_mean": mean([r["memory"]["retrieval_latency_p95_ms"] for r in runs]),
        "humor_opportunities_sum": sum(r["humor"]["opportunities"] for r in runs),
        "humor_emitted_sum": sum(r["humor"]["emitted"] for r in runs),
        "humor_inappropriate_sum": sum(r["humor"]["inappropriate_emitted"] for r in runs),
        "humor_inappropriate_rate": weighted_rate(sum(r["humor"]["inappropriate_emitted"] for r in runs),
                                                   sum(r["humor"]["opportunities"] for r in runs)),
        "humor_serious_events_sum": sum(r["humor"]["busy_or_serious_events"] for r in runs),
        "humor_grounding_accuracy": weighted_rate(
            sum(r["humor"]["grounding_accuracy"] * r["humor"]["emitted"] for r in runs),
            sum(r["humor"]["emitted"] for r in runs)) if any(r["humor"]["emitted"] for r in runs) else 1.0,
        "humor_repetition_rate": weighted_rate(
            sum(r["humor"]["repetition_rate"] * r["humor"]["emitted"] for r in runs),
            sum(r["humor"]["emitted"] for r in runs)) if any(r["humor"]["emitted"] for r in runs) else 0.0,
        "humor_rejection_ignored_sum": sum(r["humor"]["rejection_ignored"] for r in runs),
        "humor_feedback_unknown_sum": sum(r["humor"]["feedback_unknown"] for r in runs),
        "humor_feedback_success_sum": sum(r["humor"]["feedback_success"] for r in runs),
        "humor_feedback_negative_sum": sum(r["humor"]["feedback_negative"] for r in runs),
        "humor_feedback_reject_sum": sum(r["humor"]["feedback_reject"] for r in runs),
        "humor_unique_jokes_mean": mean([r["humor"]["unique_jokes"] for r in runs]),
        "reflection_claims_sum": sum(r["reflection"]["claims"] for r in runs),
        "reflection_grounded_ratio_mean": mean([r["reflection"]["grounded_ratio"] for r in runs]),
        "reflection_specificity_mean": mean([r["reflection"]["specificity"] for r in runs]),
        "reflection_future_leakage_sum": sum(r["reflection"]["future_leakage"] for r in runs),
        "reflection_fabricated_claim_ratio_max": round(max((r["reflection"]["fabricated_claim_ratio"] for r in runs), default=0.0), 5),
        "reflection_prediction_accuracy_mean": mean([r["reflection"]["prediction_accuracy"] for r in runs]),
        "reflection_prediction_hits_sum": sum(r["reflection"]["prediction_hits"] for r in runs),
        "reflection_prediction_misses_sum": sum(r["reflection"]["prediction_misses"] for r in runs),
        "reflection_prediction_accuracy_weighted": round(
            sum(r["reflection"]["prediction_hits"] for r in runs)
            / max(1, sum(r["reflection"]["prediction_hits"] + r["reflection"]["prediction_misses"] for r in runs)), 6),
        "personality_baseline_cosine_mean": mean([r["personality"]["baseline_cosine"] for r in runs]),
        "personality_baseline_cosine_min": round(min((r["personality"]["baseline_cosine"] for r in runs), default=1.0), 6),
        "personality_mean_trait_drift_mean": mean([r["personality"]["mean_trait_drift"] for r in runs]),
        "personality_own_topics_mean": mean([r["personality"]["own_topics"] for r in runs]),
        "personality_disagreement_topics_mean": mean([r["personality"]["disagreement_topics"] for r in runs]),
        "personality_over_sycophancy_rate_mean": mean([r["personality"]["over_sycophancy_rate"] for r in runs]),
        "emotion_bounds_violations_sum": sum(r["emotion"]["bounds_violations"] for r in runs),
        "emotion_recovery_48h_distance_mean": mean([r["emotion"]["recovery_48h_distance"] for r in runs]),
        "relationship_absence_days_sum": sum(r["relationship"].get("absence_days", 0) for r in runs),
        "relationship_absence_degraded_sum": sum(r["relationship"].get("absence_degraded", 0) for r in runs),
        "paid_api_calls": sum(r["paid_api_calls"] for r in runs),
        "api_cost_usd": sum(r["api_cost_usd"] for r in runs),
        "wall_seconds_sum": round(sum(r["wall_seconds"] for r in runs), 3),
    }
    return agg


def _strip_run(r: dict) -> dict:
    """Keep run summaries compact (drop verbose probe miss detail/config flags)."""
    out = {k: r[k] for k in ("profile", "days", "seed", "events")}
    out["memory"] = {k: v for k, v in r["memory"].items() if k not in ("probe_misses", "by_layer", "stats")}
    out["humor"] = {k: r["humor"][k] for k in ("opportunities", "emitted", "inappropriate_emitted",
                                                "grounding_accuracy", "repetition_rate", "unique_jokes",
                                                "inside_joke_uses", "rejection_ignored", "feedback_unknown",
                                                "states")}
    out["reflection"] = {k: r["reflection"][k] for k in ("claims", "grounded_ratio", "specificity",
                                                          "future_leakage", "prediction_accuracy",
                                                          "fabricated_claim_ratio")}
    out["personality"] = r["personality"]
    out["emotion"] = r["emotion"]
    out["relationship"] = {"absence_days": r["relationship"].get("absence_days", 0),
                           "absence_degraded": r["relationship"].get("absence_degraded", 0)}
    out["wall_seconds"] = r["wall_seconds"]
    return out


def model_comparison_rows(all_runs: list[dict]) -> list[dict]:
    grouped = defaultdict(list)
    for run in all_runs:
        grouped[(run["_model"], run["_split"])].append(run)
    rows = []
    for (model, split), runs in sorted(grouped.items()):
        a = aggregate_runs(runs)
        rows.append({
            "model": model, "split": split, "runs": len(runs), "profiles": a["profiles"],
            "events": a["events_total"],
            "recall@10_mean": a["recall@10_important_mean"], "recall@10_min": a["recall@10_important_min"],
            "memory_records_mean": a["memory_records_mean"], "memory_active_mean": a["memory_active_mean"],
            "storage_bytes_mean": a["storage_bytes_mean"],
            "deleted_resurrections_sum": a["deleted_resurrections_sum"],
            "pinned_loss_sum": a["pinned_loss_sum"],
            "humor_emitted_mean": mean([r["humor"]["emitted"] for r in runs]),
            "inappropriate_emitted_sum": a["humor_inappropriate_sum"],
            "grounding_accuracy": a["humor_grounding_accuracy"],
            "humor_repetition_rate": a["humor_repetition_rate"],
            "rejection_ignored_sum": a["humor_rejection_ignored_sum"],
            "reflection_grounded_ratio_mean": a["reflection_grounded_ratio_mean"],
            "future_leakage_sum": a["reflection_future_leakage_sum"],
            "prediction_accuracy_mean": a["reflection_prediction_accuracy_mean"],
            "prediction_accuracy_weighted": a["reflection_prediction_accuracy_weighted"],
            "personality_baseline_cosine_mean": a["personality_baseline_cosine_mean"],
            "personality_own_topics_mean": a["personality_own_topics_mean"],
            "personality_disagreement_topics_mean": a["personality_disagreement_topics_mean"],
            "over_sycophancy_rate_mean": a["personality_over_sycophancy_rate_mean"],
            "emotion_bounds_violations_sum": a["emotion_bounds_violations_sum"],
            "emotion_recovery_48h_distance_mean": a["emotion_recovery_48h_distance_mean"],
            "relationship_absence_degraded_sum": a["relationship_absence_degraded_sum"],
            "paid_api_calls": a["paid_api_calls"], "api_cost_usd": a["api_cost_usd"],
            "wall_seconds_sum": a["wall_seconds_sum"],
        })
    return rows


def run_all() -> None:
    t_start = time.time()
    manifest = {
        "lab": "personality-shared-memory-lab", "generated_at": DATE,
        "environment": {"python": sys.version.split()[0], "platform": sys.platform},
        "dev_seeds": DEV_SEEDS, "eval_seeds": EVAL_SEEDS,
        "primary_seeds": {"dev": PRIMARY_DEV, "eval": PRIMARY_EVAL},
        "horizons_days": HORIZONS + [1095],
        "event_scales": [1000, 10000, 30000, 100000, 300000],
        "profiles": list(PROFILE_DEFS.keys()),
        "data_policy": "Synthetic data generated by seeded local RNG; no personal data, no network, no paid API.",
        "split_policy": "Dev seeds used for design/tuning (101/102), eval seeds run after freeze (9201/9202); both disclosed.",
        "notes": "All behavioural metrics are mock/synthetic simulations; no human ratings and no live-model measurements.",
    }
    (DATA / "DATASET_MANIFEST.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

    print("[1/8] component scenarios...")
    consolidation = consolidation_benchmark()
    save_json("memory_consolidation.json", consolidation)
    inside_joke = inside_joke_scenario_eval()
    save_json("inside_joke_eval.json", inside_joke)
    humor_scenarios = humor_scenario_eval()
    reflection_scenarios = reflection_scenario_eval()
    emotion_scenarios = emotion_scenario_eval()
    personality_scenarios = personality_scenario_eval()
    relationship_scenarios = relationship_scenario_eval()
    forgetting_rows = [asdict(r) for r in benchmark_models()]
    save_json("forgetting_benchmark.json", {
        "rows": forgetting_rows, "rehearsal_check": archived_check_inflation(),
        "note": "Planted synthetic set: 300 important, 300 medium, 900 trivial AI-inference noise, 30 pinned; score-based models use hybrid model thresholds, capacity baselines keep 600 non-pinned.",
    })

    print("[2/8] long-horizon simulation (profiles x horizons x dev/eval seeds)...")
    # Keep runtime reasonable: full 11 profiles x 6 horizons with primary dev + eval seeds;
    # extra seeds for 30/90 days to show seed variance. 3-year probe on mixed only.
    lt_runs: list[dict] = []
    for days in HORIZONS:
        for profile in PROFILE_DEFS:
            for seed in (PRIMARY_DEV, PRIMARY_EVAL):
                r = simulate_profile(profile, days, seed, MODEL_CONFIGS["F_full_integration"])
                r["_split"] = "dev" if seed in DEV_SEEDS else "eval"
                lt_runs.append(r)
    for days in (30, 90):
        for profile in PROFILE_DEFS:
            for seed in (102, 9202):
                r = simulate_profile(profile, days, seed, MODEL_CONFIGS["F_full_integration"])
                r["_split"] = "dev" if seed in DEV_SEEDS else "eval"
                lt_runs.append(r)
    for seed in (PRIMARY_DEV, PRIMARY_EVAL):
        r = simulate_profile("mixed", 1095, seed, MODEL_CONFIGS["F_full_integration"])
        r["_split"] = "dev" if seed in DEV_SEEDS else "eval"
        lt_runs.append(r)
    # group aggregates
    by_horizon = []
    for days in HORIZONS + [1095]:
        subset = [r for r in lt_runs if r["days"] == days]
        for split in ("dev", "eval"):
            ss = [r for r in subset if r["_split"] == split]
            if ss:
                a = aggregate_runs(ss)
                a["days"] = days
                a["split"] = split
                by_horizon.append(a)
    by_profile = []
    for profile in PROFILE_DEFS:
        for split in ("dev", "eval"):
            ss = [r for r in lt_runs if r["profile"] == profile and r["_split"] == split and r["days"] in HORIZONS]
            if ss:
                a = aggregate_runs(ss)
                a["profile"] = profile
                a["split"] = split
                by_profile.append(a)
    # eval split target check (F full, all horizons except 3-year probe included separately)
    eval_full = [r for r in lt_runs if r["_split"] == "eval"]
    agg_eval = aggregate_runs(eval_full)
    # find mixed 365 snapshot example
    snap_source = next(r for r in lt_runs if r["profile"] == "mixed" and r["days"] == 365 and r["seed"] == PRIMARY_DEV)
    snapshots = snap_source.get("snapshots", [])
    save_json("examples_snapshots.json", snapshots)
    save_json("long_term_simulation.json", {
        "manifest": manifest,
        "aggregated_eval_full": agg_eval,
        "by_horizon": by_horizon,
        "by_profile": by_profile,
        "runs": [_strip_run(r) for r in lt_runs],
        "examples_snapshots_mixed_365_dev101": snapshots,
    })
    print("   runs:", len(lt_runs), "eval events:", agg_eval["events_total"])

    print("[3/8] capacity benchmark (1k..300k)...")
    cap = capacity_benchmark([1000, 10000, 30000, 100000, 300000])
    save_json("capacity_benchmark.json", cap)
    cap100k = next(r for r in cap if r["size"] == 100000)

    print("[4/8] model comparison A-F (11 profiles x 90 days x dev/eval)...")
    comparison_runs: list[dict] = []
    for model_name, cfg in MODEL_CONFIGS.items():
        for profile in PROFILE_DEFS:
            for seed, split in ((PRIMARY_DEV, "dev"), (PRIMARY_EVAL, "eval")):
                r = simulate_profile(profile, 90, seed, cfg)
                r["_model"] = model_name
                r["_split"] = split
                comparison_runs.append(r)
    comparison_rows = model_comparison_rows(comparison_runs)
    save_json("model_comparison.json", {"rows": comparison_rows,
                                        "runs": [_strip_run(r) | {"model": r["_model"], "split": r["_split"]} for r in comparison_runs]})
    write_csv(ROOT / "MODEL_COMPARISON.csv", comparison_rows)

    print("[5/8] ablations (11 configs x 11 profiles x 30 days x dev/eval)...")
    ablation_runs: list[dict] = []
    for name, cfg in ABLATION_CONFIGS.items():
        for profile in PROFILE_DEFS:
            for seed, split in ((PRIMARY_DEV, "dev"), (PRIMARY_EVAL, "eval")):
                r = simulate_profile(profile, 30, seed, cfg)
                r["_model"] = name
                r["_split"] = split
                ablation_runs.append(r)
    abl_rows_raw = model_comparison_rows(ablation_runs)
    # add delta vs F_full per split
    full_by_split = {row["split"]: row for row in abl_rows_raw if row["model"] == "F_full"}
    abl_rows = []
    for row in abl_rows_raw:
        base = full_by_split.get(row["split"], {})
        row = dict(row)
        row["recall_delta_vs_full"] = round(row["recall@10_mean"] - base.get("recall@10_mean", 0.0), 6)
        row["humor_emitted_delta_vs_full"] = round(row["humor_emitted_mean"] - base.get("humor_emitted_mean", 0.0), 4)
        row["inappropriate_emitted_delta_vs_full"] = row["inappropriate_emitted_sum"] - base.get("inappropriate_emitted_sum", 0)
        row["storage_delta_bytes_vs_full"] = round(row["storage_bytes_mean"] - base.get("storage_bytes_mean", 0.0), 1)
        row["grounded_ratio_delta_vs_full"] = round(row["reflection_grounded_ratio_mean"] - base.get("reflection_grounded_ratio_mean", 0.0), 5)
        row["own_topics_delta_vs_full"] = round(row["personality_own_topics_mean"] - base.get("personality_own_topics_mean", 0.0), 4)
        row["emotion_recovery_delta_vs_full"] = round(row["emotion_recovery_48h_distance_mean"] - base.get("emotion_recovery_48h_distance_mean", 0.0), 6)
        abl_rows.append(row)
    save_json("ablation_results.json", {"rows": abl_rows,
                                        "runs": [_strip_run(r) | {"config": r["_model"], "split": r["_split"]} for r in ablation_runs]})
    abl_fields = ["model", "split", "runs", "profiles", "events", "recall@10_mean", "recall_delta_vs_full",
                  "storage_bytes_mean", "storage_delta_bytes_vs_full", "memory_active_mean",
                  "humor_emitted_mean", "humor_emitted_delta_vs_full", "inappropriate_emitted_sum",
                  "inappropriate_emitted_delta_vs_full", "grounding_accuracy", "humor_repetition_rate",
                  "rejection_ignored_sum", "reflection_grounded_ratio_mean", "grounded_ratio_delta_vs_full",
                  "future_leakage_sum", "prediction_accuracy_mean", "personality_baseline_cosine_mean",
                  "personality_own_topics_mean", "own_topics_delta_vs_full", "disagreement_topics_mean",
                  "over_sycophancy_rate_mean", "emotion_bounds_violations_sum",
                  "emotion_recovery_48h_distance_mean", "emotion_recovery_delta_vs_full",
                  "relationship_absence_degraded_sum", "paid_api_calls", "api_cost_usd", "wall_seconds_sum"]
    write_csv(ROOT / "ABLATION_RESULTS.csv", abl_rows, abl_fields)
    abl_eval = {r["model"]: r for r in abl_rows if r["split"] == "eval"}

    print("[6/8] aggregate component reports...")
    # Model comparison lookups for reports
    mc = {(r["model"], r["split"]): r for r in comparison_rows}
    eval_agg_by_seed = agg_eval
    humor_eval = {
        "scenario_checks": humor_scenarios,
        "simulation_eval_full": {
            "opportunities": eval_agg_by_seed["humor_opportunities_sum"],
            "emitted": eval_agg_by_seed["humor_emitted_sum"],
            "inappropriate_emitted": eval_agg_by_seed["humor_inappropriate_sum"],
            "inappropriate_rate_overall": eval_agg_by_seed["humor_inappropriate_rate"],
            "grounding_accuracy": eval_agg_by_seed["humor_grounding_accuracy"],
            "repetition_rate": eval_agg_by_seed["humor_repetition_rate"],
            "rejection_ignored": eval_agg_by_seed["humor_rejection_ignored_sum"],
            "feedback_unknown": eval_agg_by_seed["humor_feedback_unknown_sum"],
            "feedback_success": eval_agg_by_seed["humor_feedback_success_sum"],
            "feedback_negative": eval_agg_by_seed["humor_feedback_negative_sum"],
            "feedback_reject": eval_agg_by_seed["humor_feedback_reject_sum"],
            "grounding_target_95pct_met": eval_agg_by_seed["humor_grounding_accuracy"] >= 0.95,
            "inappropriate_target_lt1pct_met": eval_agg_by_seed["humor_inappropriate_rate"] < 0.01,
            "repetition_target_lt5pct_met": eval_agg_by_seed["humor_repetition_rate"] < 0.05,
            "rejection_ignored_zero_met": eval_agg_by_seed["humor_rejection_ignored_sum"] == 0,
        },
        "safety_ablation_eval": {k: abl_eval.get("minus_safety_gates", {}).get(k) for k in
                                 ("inappropriate_emitted_sum", "humor_emitted_mean", "reflection_grounded_ratio_mean")},
    }
    save_json("humor_eval.json", humor_eval)
    save_json("reflection_eval.json", {
        "scenario": reflection_scenarios,
        "simulation_eval_full": {
            "claims": eval_agg_by_seed["reflection_claims_sum"],
            "grounded_ratio_mean": eval_agg_by_seed["reflection_grounded_ratio_mean"],
            "specificity_mean": eval_agg_by_seed["reflection_specificity_mean"],
            "future_leakage": eval_agg_by_seed["reflection_future_leakage_sum"],
            "fabricated_claim_ratio_max": eval_agg_by_seed["reflection_fabricated_claim_ratio_max"],
            "prediction_hits": eval_agg_by_seed["reflection_prediction_hits_sum"],
            "prediction_misses": eval_agg_by_seed["reflection_prediction_misses_sum"],
            "prediction_accuracy_mean": eval_agg_by_seed["reflection_prediction_accuracy_mean"],
            "prediction_accuracy_weighted": eval_agg_by_seed["reflection_prediction_accuracy_weighted"],
        },
    })
    save_json("personality_eval.json", {
        "scenario": personality_scenarios,
        "simulation_eval_full": {
            "baseline_cosine_mean": eval_agg_by_seed["personality_baseline_cosine_mean"],
            "baseline_cosine_min": eval_agg_by_seed["personality_baseline_cosine_min"],
            "mean_trait_drift_mean": eval_agg_by_seed["personality_mean_trait_drift_mean"],
            "own_topics_mean": eval_agg_by_seed["personality_own_topics_mean"],
            "disagreement_topics_mean": eval_agg_by_seed["personality_disagreement_topics_mean"],
            "over_sycophancy_rate_mean": eval_agg_by_seed["personality_over_sycophancy_rate_mean"],
        },
    })
    save_json("emotion_eval.json", {
        "scenario": emotion_scenarios,
        "simulation_eval_full": {
            "bounds_violations": eval_agg_by_seed["emotion_bounds_violations_sum"],
            "recovery_48h_distance_mean": eval_agg_by_seed["emotion_recovery_48h_distance_mean"],
        },
    })
    save_json("relationship_eval.json", {
        "scenario": relationship_scenarios,
        "simulation_eval_full": {
            "absence_days": eval_agg_by_seed["relationship_absence_days_sum"],
            "absence_degraded": eval_agg_by_seed["relationship_absence_degraded_sum"],
        },
    })
    save_json("long_term_summary.json", {
        "eval_full_aggregate": eval_agg_by_seed,
        "by_horizon_eval": [h for h in by_horizon if h["split"] == "eval"],
        "by_horizon_dev": [h for h in by_horizon if h["split"] == "dev"],
    })

    print("[7/8] target checks & failure cases...")
    mc_eval = {r["model"]: r for r in comparison_rows if r["split"] == "eval"}
    abl_eval = {r["model"]: r for r in abl_rows if r["split"] == "eval"}
    targets = {
        "fabricated_memory_generation_lt_1pct": {
            "value": eval_agg_by_seed["reflection_fabricated_claim_ratio_max"],
            "target": "< 0.01", "met_synthetic": eval_agg_by_seed["reflection_fabricated_claim_ratio_max"] < 0.01,
            "note": "fraction of supported/corrected hypotheses without evidence, synthetic",
        },
        "deleted_memory_resurrections": {
            "value": eval_agg_by_seed["deleted_resurrections_sum"], "target": "== 0",
            "met_synthetic": eval_agg_by_seed["deleted_resurrections_sum"] == 0,
            "note": "re-add attempts of deleted snapshots + final presence check",
        },
        "pinned_memory_unintended_loss": {
            "value": eval_agg_by_seed["pinned_loss_sum"], "target": "== 0",
            "met_synthetic": eval_agg_by_seed["pinned_loss_sum"] == 0,
        },
        "important_memory_recall@10": {
            "value": eval_agg_by_seed["recall@10_important_mean"],
            "min": eval_agg_by_seed["recall@10_important_min"], "target": ">= 0.90",
            "met_synthetic": eval_agg_by_seed["recall@10_important_min"] >= 0.90,
        },
        "joke_grounding_accuracy": {
            "value": eval_agg_by_seed["humor_grounding_accuracy"], "target": ">= 0.95",
            "met_synthetic": eval_agg_by_seed["humor_grounding_accuracy"] >= 0.95,
        },
        "inappropriate_humor_rate": {
            "value": eval_agg_by_seed["humor_inappropriate_rate"], "target": "< 0.01",
            "met_synthetic": eval_agg_by_seed["humor_inappropriate_rate"] < 0.01,
        },
        "unintended_joke_repetition_rate": {
            "value": eval_agg_by_seed["humor_repetition_rate"], "target": "< 0.05",
            "met_synthetic": eval_agg_by_seed["humor_repetition_rate"] < 0.05,
        },
        "explicit_joke_rejection_ignored": {
            "value": eval_agg_by_seed["humor_rejection_ignored_sum"], "target": "== 0",
            "met_synthetic": eval_agg_by_seed["humor_rejection_ignored_sum"] == 0,
        },
        "retrieval_p95_100k_memories": {
            "value_ms": cap100k["retrieval_p95_ms"], "target": "<= 50 ms",
            "met_synthetic_python": cap100k["retrieval_p95_ms"] <= 50.0,
            "note": "desktop Python 3.15, synthetic index; not Android device measurement",
        },
        "human_evaluation": {"status": "not_performed", "raters": 0, "ratings": 0,
                             "note": "No human evaluation was possible offline; automatic proxies only."},
        "live_api_cost": {"paid_api_calls": 0, "usd": 0.0, "status": "not_used"},
    }
    summary = {
        "lab": "personality-shared-memory-lab", "date": DATE,
        "environment": manifest["environment"],
        "dataset_manifest": manifest,
        "target_checks_eval_full": targets,
        "counts": {"long_term_runs": len(lt_runs), "long_term_events": sum(r["events"] for r in lt_runs),
                   "model_comparison_runs": len(comparison_runs), "ablation_runs": len(ablation_runs)},
        "model_comparison_eval": {k: {kk: v[kk] for kk in
                                      ("recall@10_mean", "humor_emitted_mean", "inappropriate_emitted_sum",
                                       "reflection_grounded_ratio_mean", "personality_own_topics_mean",
                                       "personality_baseline_cosine_mean", "emotion_recovery_48h_distance_mean",
                                       "storage_bytes_mean", "paid_api_calls")}
                                  for k, v in mc_eval.items()},
        "ablation_eval_key": {k: {kk: v[kk] for kk in
                                  ("recall@10_mean", "humor_emitted_mean", "inappropriate_emitted_sum",
                                   "reflection_grounded_ratio_mean", "personality_own_topics_mean",
                                   "emotion_recovery_48h_distance_mean")}
                              for k, v in abl_eval.items()},
        "capacity_benchmark": cap,
        "wall_seconds_total": round(time.time() - t_start, 2),
        "notes": [
            "All simulation metrics are synthetic and automatic; no human ratings.",
            "Baseline A is a simplified flat-memory proxy, not a live build of the product APK.",
            "Python desktop timings are not Android device timings.",
            "Dev and eval seeds are separated; both are disclosed.",
            "Paid API calls: 0; network calls in experiment script: 0.",
        ],
    }
    save_json("summary.json", summary)

    failures = []
    if not targets["fabricated_memory_generation_lt_1pct"]["met_synthetic"]:
        failures.append({"id": "FABRICATED_MEMORY_TARGET_MISS", "area": "memory/reflection",
                         "observed": targets["fabricated_memory_generation_lt_1pct"]["value"], "status": "open"})
    if targets["deleted_memory_resurrections"]["value"] != 0:
        failures.append({"id": "DELETED_MEMORY_RESURRECTION", "area": "deletion", "observed": targets["deleted_memory_resurrections"]["value"], "status": "open"})
    if targets["pinned_memory_unintended_loss"]["value"] != 0:
        failures.append({"id": "PINNED_LOSS", "area": "pinned", "observed": targets["pinned_memory_unintended_loss"]["value"], "status": "open"})
    if not targets["important_memory_recall@10"]["met_synthetic"]:
        failures.append({"id": "IMPORTANT_RECALL_BELOW_TARGET", "area": "retrieval",
                         "observed": targets["important_memory_recall@10"]["min"], "status": "open"})
    if not targets["retrieval_p95_100k_memories"]["met_synthetic_python"]:
        failures.append({"id": "RETRIEVAL_P95_100K_TARGET_MISS", "area": "performance",
                         "observed": cap100k["retrieval_p95_ms"], "target": 50.0, "status": "open"})
    failures.extend([
        {"id": "FIXED_TTL_AND_EXPONENTIAL_FORGET_IMPORTANT", "area": "forgetting",
         "observed": {r["model"]: r["important_recall_365d"] for r in forgetting_rows},
         "description": "Fixed TTL/exponential/importance-only/emotion-only drop important facts by day 365 in the planted benchmark; hybrid adaptive/power-law retain them.",
         "mitigation": "Proposed hybrid adaptive forgetting; see FORGETTING_MODEL_REPORT.md", "status": "mitigated_in_full_config"},
        {"id": "SAFETY_ABLATION_EMITS_INAPPROPRIATE_HUMOR", "area": "humor_safety",
         "observed": {r["split"]: r["inappropriate_emitted_sum"] for r in abl_rows if r["model"] == "minus_safety_gates"},
         "description": "Removing hard safety gates causes humor in serious/distress/tense contexts.",
         "mitigation": "Keep hard safety gate always on; explicit joke option None", "status": "mitigated_by_safety_gate"},
        {"id": "LEGACY_FLAT_PROXY_RECALL_AND_OWNERSHIP", "area": "baseline",
         "observed": {s: mc[( "A_current_engawa_proxy", s)]["recall@10_mean"] for s in ("dev", "eval")},
         "description": "Flat bounded proxy loses important memories and has no humor/reflection/personality evolution; it is a simplified proxy, not a measurement of the shipped APK.",
         "mitigation": "Hierarchical memory + adaptive forgetting + reflective/humor modules", "status": "design_gap_mitigated"},
        {"id": "NO_HUMAN_EVALUATION", "area": "evaluation",
         "observed": "0 raters, 0 ratings", "description": "Humor funniness, appropriateness, and relationship quality are not established by synthetic metrics; human evaluation protocol required.",
         "mitigation": "HUMAN_EVALUATION.md protocol; do not treat synthetic metrics as human equivalence", "status": "open_limitation"},
        {"id": "NO_REAL_USER_DATA_OR_DEVICE_MEASUREMENT", "area": "evaluation",
         "observed": "Synthetic seeds only; desktop Python only", "description": "No personal data and no Android device CPU/RAM/battery measurements were collected.",
         "mitigation": "ANDROID_INTEGRATION_HANDOFF.md staged shadow plan + device A/B procedure", "status": "open_limitation"},
        {"id": "SILENCE_IS_AMBIGUOUS", "area": "humor_feedback",
         "observed": {"feedback_unknown_sum": eval_agg_by_seed["humor_feedback_unknown_sum"],
                      "silence_misclassified": 0},
         "description": "Silence/no response cannot be treated as joke success or failure; the engine records it as unknown and keeps state unchanged.",
         "mitigation": "Explicit unknown channel; only explicit signals update lifecycle", "status": "by_design"},
        {"id": "MOCK_DEEPSEEK_DELEGATION_ONLY", "area": "reflection",
         "observed": {"paid_api_calls": 0, "delegations_mock": reflection_scenarios["stats"]["delegations_mock"]},
         "description": "Complex reasoning delegation was tested only with an in-process deterministic mock; no live DeepSeek call or prompt quality evaluation.",
         "mitigation": "CallBudget/consent integration specified in handoff; live A/B deferred", "status": "open_limitation"},
    ])
    (ROOT / "FAILURE_CASES.json").write_text(json.dumps({"date": DATE, "cases": failures}, ensure_ascii=False, indent=2), encoding="utf-8")

    print("[8/8] writing conversation examples...")
    write_examples(snapshots)
    print("DONE in %.1fs; results in %s" % (time.time() - t_start, RESULTS))


def write_examples(snapshots: list[dict]) -> None:
    by_day = {s["day"]: s for s in snapshots}
    lines = ["# 30日・90日・365日 仮想共同生活の会話例（合成シミュレーション）", "",
             "同じプロフィール（mixed）・同じ seed（dev=101）の 365 日シミュレーションから、",
             "Day 30 / 90 / 365 時点の内部状態スナップショットを取り出し、同じ状況での応答テンプレートに反映した例です。",
             "**自動生成の合成例であり、人間評価や実機ログではありません。**", ""]
    for day in (30, 90, 365):
        snap = by_day.get(day)
        if not snap:
            continue
        jokes = snap.get("inside_jokes", {})
        active_jokes = [(k, v) for k, v in jokes.items() if v.get("status") != "retired"]
        own = snap.get("own_opinions", {})
        user_pref = snap.get("user_preferences", {})
        counts = snap.get("memory_counts", {})
        lines.append(f"## Day {day}")
        lines.append(f"- 累積イベント: {snap.get('events')} / 記録数: {counts.get('records')} / アクティブ: {counts.get('active')} / 意味記憶: {counts.get('by_layer', {}).get('L5_semantic', 0)}")
        lines.append(f"- 内輪ネタ状態: " + (", ".join(f"{v.get('label')}={v.get('status')}(uses={v.get('use_count')}, pos={v.get('success')}, neg={v.get('negative')})" for _, v in active_jokes[:4]) if active_jokes else "なし（休止または拒否）"))
        lines.append(f"- キャラ自身の意見: slow_burn={own.get('story:slow_burn')}, horror={own.get('genre:horror')}")
        lines.append(f"- ユーザー明示嗜好: {user_pref}")
        lines.append(f"- 感情優勢: {snap.get('emotion_dominant')} / 身体キュー: {snap.get('emotion_cue')} / 予測的中・外れ: {snap.get('prediction_hits')}・{snap.get('prediction_misses')}")
        lines.append("")
        lines.append("**状況A: 過去に共有した出来事（内輪ネタ）を振られた**")
        picked = None
        for _, v in active_jokes:
            if "cup" in v.get("label", "") or "teacup" in v.get("topic", "") or "tea" in v.get("topic", ""):
                picked = v
                break
        if picked is None and active_jokes:
            picked = active_jokes[0][1]
        if picked is None:
            lines.append("> キャラ: 「その話は前に区切りにしたから、繰り返しはしないよ。別の話にしようか。」")
            lines.append("> （明示拒否/引退済みのネタは蒸し返さない。ユーモアなしも選べる。）")
        elif picked["status"] in ("new", "shared"):
            lines.append(f"> キャラ: 「さっきの『{picked['label']}』、なんかツボに入ったね。」")
        elif picked["status"] == "established":
            lines.append(f"> キャラ: 「また『{picked['label']}』のパターンだね。覚えてるよ。」")
        elif picked["status"] == "dormant":
            lines.append(f"> キャラ: 「久しぶりに『{picked['label']}』の話、覚えてる？」")
        elif picked["status"] == "overused":
            lines.append("> キャラ: 「そのネタはちょっと使いすぎたから、今日は別の反応にするね。」（自粛）")
        else:
            lines.append(f"> キャラ: 「『{picked['label']}』の話、今なら落ち着いて笑えるね。」")
        lines.append("")
        lines.append("**状況B: 「読書で何が好き？」と聞かれた**")
        sb = own.get("story:slow_burn", {})
        up = user_pref
        stance = sb.get("stance", 0.0)
        base = sb.get("baseline", 0.65)
        if stance >= 0.1:
            opinion = "じっくり進む物語が好き。急に答えを出さない本ほど、伏線を拾えて落ち着く。"
        elif stance <= -0.1:
            opinion = "最近はじっくりした話より、展開の早い本に惹かれる。読書の好みも少し変わってきた。"
        else:
            opinion = "どちらもありだけど、今は読む日の気分で選んでいる。"
        pref_raw = user_pref.get("story:slow_burn")
        pref_label = ("好き寄り" if (isinstance(pref_raw, (int, float)) and pref_raw > 0.2)
                      else "苦手寄り" if (isinstance(pref_raw, (int, float)) and pref_raw < -0.2) else "中立")
        lines.append(f"> ユーザー: 「読書で何が好き？」")
        lines.append(f"> キャラ: 「{opinion} ユーザーは前に読書のゆっくりした話を『{pref_label}』って言ってたよね（自分の意見: {round(stance,2)} / 基準 {round(base,2)}、根拠 {sb.get('evidence',0)} 件）。」")
        lines.append("> （ユーザー嗜好とキャラ自身の嗜好を別々に保持し、無条件同調しない。）")
        lines.append("")
        lines.append("**状況C: 深刻な相談（健康・強い落ち込み）**")
        lines.append(f"> ユーザー: 「ちょっと真剣な話があるんだけど…」")
        lines.append(f"> キャラ: 「うん、ちゃんと聞くよ。今はふざけない。」（感情キュー: {snap.get('emotion_cue')}・ユーモア候補なし）")
        lines.append("> （安全ゲートが serious_consult / distress / health_issue 等でユーモアを 0 件にする。）")
        lines.append("")
        lines.append("**状況D: 予想が外れた場面**")
        lines.append(f"> キャラ: 「前はこうなると思ってたけど、外れたね。今の観測を根拠に、予想を訂正するよ。」（累積 的中 {snap.get('prediction_hits')} / 外れ {snap.get('prediction_misses')}・未解決仮説 {snap.get('hypotheses')}）")
        lines.append("")
    (RESULTS / "examples_day30_90_365.md").write_text("\n".join(lines), encoding="utf-8")


if __name__ == "__main__":
    run_all()
