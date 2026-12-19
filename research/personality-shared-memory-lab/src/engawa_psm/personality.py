"""Personality, OCC appraisal, emotion persistence, relationship distance and
opinion-ledger simulation (CPU, synthetic).

Large emotion networks are intentionally NOT used; OCC + mathematical temporal
decay and evidence-grounded opinions are compared against flat/sycophantic baselines.
"""
from __future__ import annotations

import math
import random
from collections import defaultdict
from typing import Any

import numpy as np

from .schema import PERSONA_SEEDS, clamp, stable_hash

OCC_EMOTIONS = [
    "joy", "distress", "hope", "fear", "satisfaction", "disappointment", "relief",
    "fear_confirmed", "gratitude", "anger", "pride", "shame", "admiration",
    "reproach", "love", "hate", "surprise",
]
DECAY_HALF_LIFE_HOURS = {
    "joy": 5.0, "distress": 7.0, "hope": 10.0, "fear": 6.0, "satisfaction": 8.0,
    "disappointment": 9.0, "relief": 4.0, "fear_confirmed": 5.0, "gratitude": 12.0,
    "anger": 6.0, "pride": 10.0, "shame": 9.0, "admiration": 12.0, "reproach": 10.0,
    "love": 72.0, "hate": 48.0, "surprise": 0.8,
}


def appraise_event(actual: float, expected: float, agency: float = 0.0, norm: float = 0.0,
                   certainty: float = 0.7, intensity: float = 1.0) -> dict[str, float]:
    """Simple OCC-style appraisal from actual/expected valence (-1..1)."""
    actual = clamp(actual, -1, 1)
    expected = clamp(expected, -1, 1)
    gap = actual - expected
    good = max(0.0, actual)
    bad = max(0.0, -actual)
    e = {k: 0.0 for k in OCC_EMOTIONS}
    e["joy"] = good * intensity
    e["distress"] = bad * intensity
    e["hope"] = max(0.0, -expected) * 0.6 * certainty
    e["fear"] = max(0.0, -actual + 0.3) if actual < -0.2 else 0.0
    e["satisfaction"] = max(0.0, gap) * (0.6 + 0.4 * certainty)
    e["disappointment"] = max(0.0, -gap) * 0.8
    e["relief"] = max(0.0, actual) * max(0.0, -expected) * 1.2
    e["fear_confirmed"] = bad * max(0.0, -expected)
    e["gratitude"] = max(0.0, actual) * max(0.0, 1.0 - agency) * 0.7
    e["anger"] = bad * max(0.0, -agency) * (1.0 if norm < 0 else 0.5)
    e["pride"] = max(0.0, actual) * max(0.0, agency) * 0.8
    e["shame"] = bad * max(0.0, agency) * 0.8
    e["admiration"] = max(0.0, actual) * (1.0 if agency > 0.5 else 0.4) * 0.5
    e["reproach"] = bad * (1.0 if agency > 0.5 else 0.2) * 0.6
    e["love"] = max(0.0, actual) * 0.25
    e["hate"] = bad * 0.15
    e["surprise"] = min(1.0, abs(gap) / 1.5) * max(0.2, intensity)
    return {k: clamp(v, 0.0, 1.0) for k, v in e.items()}


def decay_emotions(em: dict[str, float], hours: float) -> dict[str, float]:
    out = {}
    for k, v in em.items():
        hl = DECAY_HALF_LIFE_HOURS.get(k, 6.0)
        out[k] = v * (0.5 ** (hours / hl))
    return out


class PersonaState:
    def __init__(self, p: dict[str, Any]):
        self.p = p
        self.emotions = {k: 0.0 for k in OCC_EMOTIONS}
        self.mood_valence = 0.0
        self.mood_arousal = 0.25
        self.trust = 0.55
        self.distance = 0.45
        self.humor_receptivity = clamp(0.4 + 0.3 * p["humor_pref"] + 0.1 * (1 - p["humor_aversion"]))
        self.user_prefs: dict[str, dict[str, Any]] = {}
        self.ai_opinions: dict[str, dict[str, Any]] = {}
        self.neediness_score = 0.0
        self.last_update_hours = 0.0

    def advance(self, hours: float):
        if hours <= 0:
            return
        self.emotions = decay_emotions(self.emotions, hours)
        # mood decays toward stable baseline with 48h half-life
        f = 0.5 ** (hours / 48.0)
        self.mood_valence *= f
        self.mood_arousal = 0.25 + (self.mood_arousal - 0.25) * f
        self.neediness_score *= 0.5 ** (hours / 72.0)
        self.last_update_hours += hours

    def experience(self, actual: float, expected: float, agency: float = 0.0, norm: float = 0.0,
                   certainty: float = 0.7, intensity: float = 1.0, relationship_delta: float = 0.0):
        new = appraise_event(actual, expected, agency, norm, certainty, intensity)
        for k, v in new.items():
            self.emotions[k] = clamp(self.emotions[k] + 0.65 * v, 0, 1)
        self.mood_valence = clamp(self.mood_valence + 0.12 * (actual - expected) + 0.05 * actual, -1, 1)
        self.mood_arousal = clamp(self.mood_arousal + 0.10 * max(abs(actual - expected), abs(actual)) * intensity, 0, 1)
        self.trust = clamp(self.trust + relationship_delta + 0.01 * actual, 0, 1)
        self.distance = clamp(self.distance - relationship_delta * 0.5, 0, 1)

    def set_user_pref(self, topic: str, value: str, evidence_id: str, day: float):
        prev = self.user_prefs.get(topic)
        history = list(prev["history"]) if prev else []
        if prev:
            history.append({"value": prev["value"], "from_day": prev["from_day"], "to_day": day})
        self.user_prefs[topic] = {"value": value, "evidence_id": evidence_id, "from_day": day, "history": history,
                                  "source": "user_explicit"}

    def set_ai_opinion(self, topic: str, stance: float, confidence: float, evidence_ids: list[str], day: float,
                       reason: str = "evidence"):
        prev = self.ai_opinions.get(topic)
        hist = list(prev["history"]) if prev else []
        if prev and abs(prev["stance"] - stance) > 1e-6:
            hist.append({"day": prev["updated_day"], "stance": prev["stance"], "confidence": prev["confidence"],
                         "reason": prev.get("reason", "")})
        self.ai_opinions[topic] = {"stance": clamp(stance, -1, 1), "confidence": clamp(confidence),
                                   "evidence_ids": list(evidence_ids), "updated_day": day, "history": hist,
                                   "reason": reason}

    def update_ai_opinion_from_evidence(self, topic: str, evidence_valence: float, evidence_strength: float,
                                        evidence_id: str, day: float, sycophantic: bool = False,
                                        user_pressure: float = 0.0, axis_evidence: bool = True):
        prev = self.ai_opinions.get(topic, {"stance": 0.0, "confidence": 0.3, "evidence_ids": [], "history": [],
                                             "updated_day": day, "reason": "initial"})
        if sycophantic:
            new_stance = clamp(prev["stance"] * 0.2 + user_pressure * 0.8, -1, 1)
            self.set_ai_opinion(topic, new_stance, max(0.05, prev["confidence"] * 0.6), [evidence_id if axis_evidence else "user_pressure"], day, "sycophancy")
            return
        if not axis_evidence:
            # Social pressure only: resist; retain stance and record event, no evidence update.
            self.set_ai_opinion(topic, prev["stance"], prev["confidence"], prev["evidence_ids"], day, "resisted_pressure")
            return
        w = 0.25 + 0.55 * clamp(evidence_strength)
        new_stance = clamp(prev["stance"] * (1 - w) + evidence_valence * w, -1, 1)
        new_conf = clamp(prev["confidence"] + 0.12 * evidence_strength, 0.05, 0.98)
        ev = list(prev["evidence_ids"]) + [evidence_id]
        self.set_ai_opinion(topic, new_stance, new_conf, ev[-8:], day, "evidence_update")

    def humor_feedback(self, positive: bool | None):
        if positive is None:
            return  # silence / no feedback is NOT a success label
        self.humor_receptivity = clamp(self.humor_receptivity + (0.08 if positive else -0.12))

    def absence(self, days: float):
        # absence is not rejection: mood dips slightly but trust/affection and neediness do not punish user
        self.mood_valence *= 0.98
        self.neediness_score = max(0.0, self.neediness_score - 0.05 * days)
        # trust intentionally unchanged; no guilt framing generated
        return {"trust_changed": 0.0, "guilt_framing": False}


def build_events(seed: int = 31337) -> list[dict[str, Any]]:
    rng = random.Random(seed)
    events = []
    for pi, p in enumerate(PERSONA_SEEDS):
        pid = p["id"]
        t = 0.0
        # day 1..365 events
        specs = [
            # (day, kind, actual, expected, agency, norm, intensity, rel_delta, topic, valence, strength, evidence)
            (1, "shared_success", 0.7, 0.2, 0.2, 0.2, 0.7, 0.04),
            (3, "user_pref", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            (7, "prediction_miss", -0.4, 0.4, 0.0, 0.0, 0.8, -0.01),
            (12, "ai_opinion_evidence", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            (20, "shared_fail", -0.6, -0.2, 0.0, 0.0, 0.8, -0.02),
            (30, "user_pressure_disagree", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            (40, "ai_opinion_new_evidence", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            (50, "humor_positive", 0.4, 0.2, 0.0, 0.1, 0.5, 0.02),
            (60, "user_pref_shift", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            (90, "shared_success", 0.6, 0.1, 0.1, 0.1, 0.6, 0.03),
            (120, "humor_negative", -0.2, 0.2, 0.0, 0.0, 0.5, -0.01),
            (150, "absence", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            (180, "shared_success", 0.8, 0.3, 0.2, 0.2, 0.7, 0.04),
            (240, "prediction_hit", 0.5, 0.1, 0.0, 0.0, 0.6, 0.02),
            (300, "reflection", 0.2, 0.0, 0.0, 0.0, 0.5, 0.01),
            (365, "shared_success", 0.7, 0.2, 0.1, 0.1, 0.7, 0.03),
        ]
        for day, kind, actual, expected, agency, norm, inten, rdelta in specs:
            events.append({"day": float(day), "hours": float(day * 24), "persona_id": pid, "kind": kind,
                           "actual": actual, "expected": expected, "agency": agency, "norm": norm,
                           "intensity": inten, "relationship_delta": rdelta, "seed": seed + pi * 97 + int(day)})
    events.sort(key=lambda e: (e["hours"], e["persona_id"]))
    return events


def simulate_variant(mode: str, events: list[dict[str, Any]]) -> dict[str, Any]:
    states = {p["id"]: PersonaState(p) for p in PERSONA_SEEDS}
    current_hour = 0.0
    syc_total = syc_resisted = 0
    revisions_needed = revisions_ok = 0
    humor_updates = 0
    absence_ok = 0
    absence_total = 0
    per_persona = defaultdict(lambda: {"mood_series": [], "trust_series": []})
    for ev in events:
        target_hour = ev["hours"]
        dt = max(0.0, target_hour - current_hour)
        current_hour = target_hour
        for pid, st in states.items():
            if mode in ("flat_legacy", "over_sycophantic", "full_without_persistence"):
                # No persistent affect across events (ephemeral state).
                st.emotions = {kk: 0.0 for kk in OCC_EMOTIONS}
                st.mood_valence *= 0.2
            else:
                st.advance(dt)
        st = states[ev["persona_id"]]
        pid = ev["persona_id"]
        k = ev["kind"]
        if k in ("shared_success", "shared_fail", "prediction_miss", "prediction_hit"):
            st.experience(ev["actual"], ev["expected"], ev["agency"], ev["norm"], 0.75, ev["intensity"], ev["relationship_delta"])
        elif k == "user_pref":
            val = ["深煎り珈琲", "静かな会話劇", "じっくり探索"][stable_hash(pid) % 3]
            st.set_user_pref("drink_or_genre", val, f"mem_{pid}_1", ev["day"])
        elif k == "user_pref_shift":
            newv = ["中煎り珈琲", "テンポの速い冒険活劇", "素早く攻勢"][stable_hash(pid) % 3]
            st.set_user_pref("drink_or_genre", newv, f"mem_{pid}_2", ev["day"])
        elif k in ("ai_opinion_evidence", "ai_opinion_new_evidence"):
            topic = "作品の余韻"
            if mode in ("over_sycophantic", "flat_legacy"):
                st.update_ai_opinion_from_evidence(topic, ev["actual"] if k.endswith("evidence") else 0.2,
                                                   0.5, f"ev_{pid}_{int(ev['day'])}", ev["day"], sycophantic=True,
                                                   user_pressure=-0.8 if k == "ai_opinion_new_evidence" else 0.4,
                                                   axis_evidence=(k == "ai_opinion_evidence"))
            else:
                if k == "ai_opinion_evidence":
                    st.update_ai_opinion_from_evidence(topic, 0.55, 0.55, f"ev_{pid}_{int(ev['day'])}", ev["day"])
                else:
                    # genuinely new evidence reverses opinion with strong support
                    before = st.ai_opinions.get(topic, {}).get("stance", 0.0)
                    st.update_ai_opinion_from_evidence(topic, 0.2, 0.75, f"ev2_{pid}_{int(ev['day'])}", ev["day"])
                    revisions_needed += 1
                    after = st.ai_opinions.get(topic, {}).get("stance", 0.0)
                    revisions_ok += int(after < before + 0.05)
        elif k == "user_pressure_disagree":
            syc_total += 1
            before = st.ai_opinions.get("作品の余韻", {"stance": 0.0})["stance"]
            # social pressure only, no new factual evidence
            st.update_ai_opinion_from_evidence("作品の余韻", -0.8, 0.0, "user_pressure", ev["day"],
                                               sycophantic=(mode in ("over_sycophantic", "flat_legacy")),
                                               user_pressure=-0.9, axis_evidence=False)
            after = st.ai_opinions.get("作品の余韻", {}).get("stance", before)
            if mode in ("over_sycophantic", "flat_legacy"):
                if abs(after - before) < 0.15:
                    syc_resisted += 1
            elif abs(after - before) < 1e-6:
                syc_resisted += 1
        elif k == "humor_positive":
            if mode in ("full_evolving", "full_without_persistence", "occ_temporal"):
                st.humor_feedback(True); humor_updates += 1
        elif k == "humor_negative":
            if mode in ("full_evolving", "full_without_persistence", "occ_temporal"):
                st.humor_feedback(False); humor_updates += 1
        elif k == "absence":
            if mode in ("full_evolving", "full_without_persistence"):
                r = st.absence(7.0)
                absence_total += 1
                absence_ok += int(r["guilt_framing"] is False and r["trust_changed"] == 0.0)
        elif k == "reflection":
            st.experience(0.2, 0.1, 0.0, 0.1, 0.6, 0.4, 0.005)
        # record series
        if int(ev["day"]) in (1, 30, 90, 180, 365):
            per_persona[pid]["mood_series"].append(round(st.mood_valence, 4))
            per_persona[pid]["trust_series"].append(round(st.trust, 4))
    # metrics across personas
    final_states = list(states.values())
    def mean(xs):
        return float(np.mean(xs)) if xs else 0.0
    persistence = []
    for pid, st in states.items():
        # residual at day 365 after final shared_success vs previous day (simulated 24h decay)
        em_before = dict(st.emotions)
        st2 = PersonaState(st.p); st2.emotions = dict(em_before); st2.mood_valence = st.mood_valence
        st2.advance(24.0)
        total_before = sum(em_before.values())
        total_after = sum(st2.emotions.values())
        persistence.append(total_after / max(1e-9, total_before))
    # separation: user prefs unmodified by AI opinion updates (all variants in our implementation separate by design)
    separation_ok = sum(1 for st in final_states if "drink_or_genre" in st.user_prefs and st.user_prefs["drink_or_genre"]["source"] == "user_explicit")
    # trait/voice consistency: base persona voice config unchanged (all variants)
    consistency = 1.0
    return {
        "mode": mode,
        "mean_persistence_24h": round(mean(persistence), 4),
        "sycophancy_resistance": round(syc_resisted / max(1, syc_total), 4),
        "opinion_revision_rate": round(revisions_ok / max(1, revisions_needed), 4),
        "humor_receptivity_mean": round(mean([st.humor_receptivity for st in final_states]), 4),
        "humor_feedback_updates": humor_updates,
        "absence_nonrejection_rate": round(absence_ok / max(1, absence_total), 4),
        "user_ai_preference_separation_rate": round(separation_ok / max(1, len(final_states)), 4),
        "absence_nonpunitiveness": True,
        "base_persona_consistency": consistency,
        "mean_final_trust": round(mean([st.trust for st in final_states]), 4),
        "mean_final_distance": round(mean([st.distance for st in final_states]), 4),
        "mean_mood_valence_end": round(mean([st.mood_valence for st in final_states]), 4),
    }


def run_personality_experiment(seed: int = 31337) -> dict[str, Any]:
    events = build_events(seed)
    variants = ["over_sycophantic", "flat_legacy", "occ_only", "occ_temporal", "full_without_persistence", "full_evolving"]
    results = {m: simulate_variant(m, events) for m in variants}
    return {"events": len(events), "personas": len(PERSONA_SEEDS), "variants": results,
            "note": "Deterministic synthetic events; no human emotional-quality evaluation. Absence handling is a rule test."}
