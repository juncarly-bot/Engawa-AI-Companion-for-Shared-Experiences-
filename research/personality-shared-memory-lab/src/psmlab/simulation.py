"""Long-horizon synthetic co-viewing simulation and evaluation harness.

All numbers are synthetic/mock simulation results, not human ratings or live API
measurements. Dev and eval seeds are separated by callers (scripts/run_experiments).
"""
from __future__ import annotations

from dataclasses import dataclass, asdict
import json
import math
import gc
import random
import statistics
import time
import tracemalloc
from typing import Any, Iterable

from .emotion import EmotionModel, baseline_distance, BASE_EMOTIONS, compare_models
from .forgetting import DAY_S, ForgettingConfig, benchmark_models, archived_check_inflation
from .humor import (HumorContext, HumorEngine, HumorCandidate, HUMOR_TYPES)
from .memory import HierarchicalMemory, tokenize
from .personality import CharacterBaseline, EvidenceEvent, PersonalityEvolution
from .reflection import Evidence, ReflectionEngine
from .relationship import RelationshipState, DIMENSIONS
from .schema import MemoryLayer, MemoryRecord, RetentionPolicy, SourceType, clamp

START_T = 1_700_000_000.0
ACTIVITIES = ("game", "anime", "reading", "study", "chat")
WORK_FOR = {"game": "game:ember", "anime": "anime:starlight", "reading": "book:mist",
            "study": "study:math", "chat": "chat:teatime"}
TOPICS = ("starlight", "ember", "mist", "puzzle", "promise", "tea", "battle", "garden")
OWN_TOPICS = ("story:slow_burn", "genre:horror", "music:ambient",
              "game:competitive_ranked", "social:small_talk", "risk:caution")
OWN_TOPIC_FOR_ACT = {"game": ("game:competitive_ranked", "risk:caution"),
                     "anime": ("story:slow_burn", "genre:horror"),
                     "reading": ("story:slow_burn", "genre:horror"),
                     "study": ("story:slow_burn",),
                     "chat": ("social:small_talk", "music:ambient")}
PREFERRED_TOPIC = {"game": "battle", "anime": "starlight", "reading": "mist",
                   "study": "puzzle", "chat": "tea"}


@dataclass(slots=True)
class SimConfig:
    name: str
    hierarchy: bool = True
    consolidation: bool = True
    adaptive_forgetting: bool = True
    humor: bool = True
    inside_jokes: bool = True
    reflection: bool = True
    personality: bool = True
    emotion: str = "bounded_ode"          # bounded_ode | exponential | multi_tau | off
    relationship: bool = True
    safety_gates: bool = True
    legacy: bool = False


# Model comparison configs A..F for Phase 11
MODEL_CONFIGS = {
    "A_current_engawa_proxy": SimConfig(
        name="A_current_engawa_proxy", legacy=True, hierarchy=False, consolidation=False,
        adaptive_forgetting=False, humor=False, inside_jokes=False, reflection=False,
        personality=False, emotion="exponential", relationship=False),
    "B_hierarchy_only": SimConfig(
        name="B_hierarchy_only", adaptive_forgetting=False, humor=False, inside_jokes=False,
        reflection=False, personality=False, emotion="exponential", relationship=False),
    "C_hierarchy_adaptive": SimConfig(
        name="C_hierarchy_adaptive", humor=False, inside_jokes=False, reflection=False,
        personality=False, emotion="exponential", relationship=False),
    "D_memory_humor": SimConfig(
        name="D_memory_humor", reflection=False, personality=False, emotion="exponential",
        relationship=False),
    "E_memory_humor_reflection": SimConfig(
        name="E_memory_humor_reflection", personality=False, emotion="exponential",
        relationship=False),
    "F_full_integration": SimConfig(name="F_full_integration"),
}

ABLATION_CONFIGS = {
    "F_full": SimConfig(name="F_full"),
    "minus_consolidation": SimConfig(name="minus_consolidation", consolidation=False),
    "minus_adaptive_forgetting": SimConfig(name="minus_adaptive_forgetting", adaptive_forgetting=False),
    "minus_humor": SimConfig(name="minus_humor", humor=False, inside_jokes=False),
    "minus_inside_jokes": SimConfig(name="minus_inside_jokes", inside_jokes=False),
    "minus_reflection": SimConfig(name="minus_reflection", reflection=False),
    "minus_personality_evolution": SimConfig(name="minus_personality_evolution", personality=False),
    "minus_multiscale_emotion": SimConfig(name="minus_multiscale_emotion", emotion="exponential"),
    "minus_relationship_dims": SimConfig(name="minus_relationship_dims", relationship=False),
    "minus_safety_gates": SimConfig(name="minus_safety_gates", safety_gates=False),
    "A_current_engawa_proxy": MODEL_CONFIGS["A_current_engawa_proxy"],
}


PROFILE_DEFS: dict[str, dict[str, Any]] = {
    "game_heavy": {"weights": {"game": .82, "anime": .08, "chat": .10}, "humor_receptivity": .65},
    "anime_heavy": {"weights": {"anime": .82, "game": .08, "chat": .10}, "humor_receptivity": .70},
    "reading_heavy": {"weights": {"reading": .82, "study": .08, "chat": .10}, "humor_receptivity": .55},
    "study_heavy": {"weights": {"study": .80, "reading": .10, "chat": .10}, "humor_receptivity": .50},
    "conversation_heavy": {"weights": {"chat": .75, "anime": .15, "reading": .10}, "humor_receptivity": .85},
    "mixed": {"weights": {"game": .2, "anime": .2, "reading": .2, "study": .15, "chat": .25}, "humor_receptivity": .66},
    "long_absence": {"weights": {"game": .25, "anime": .20, "reading": .20, "study": .10, "chat": .25},
                     "humor_receptivity": .62, "absence": [(18, 40), (110, 140)]},
    "preference_shift": {"weights": {"game": .5, "anime": .15, "reading": .15, "study": .05, "chat": .15},
                         "humor_receptivity": .66, "shift_day": 40},
    "correction_user": {"weights": {"game": .2, "anime": .2, "reading": .2, "study": .15, "chat": .25},
                        "humor_receptivity": .64, "correction_day": 9},
    "humor_averse": {"weights": {"game": .2, "anime": .2, "reading": .2, "study": .15, "chat": .25},
                     "humor_receptivity": .08, "humor_averse": True},
    "embodied_lover": {"weights": {"game": .45, "anime": .40, "reading": .05, "chat": .10},
                       "humor_receptivity": .74, "embodied_lover": True},
}


class LegacyFlatMemory:
    """Simplified proxy for the current flat Store + NarrativeRecall path (baseline A)."""

    def __init__(self, cap: int = 600, cfg: ForgettingConfig | None = None) -> None:
        self.cap = cap
        self.cfg = cfg or ForgettingConfig()
        self.records: dict[str, MemoryRecord] = {}
        self.working: list[MemoryRecord] = []
        self.tombstones: dict[str, dict[str, Any]] = {}
        self.deletion_generation = 0
        self.deletion_hooks: list[Any] = []
        self.deleted_events: set[str] = set()
        self.stats = {"added": 0, "deleted": 0, "duplicates": 0, "archived": 0,
                      "prevented_resurrections": 0, "retrieval_queries": 0}

    def add_deletion_hook(self, hook: Any) -> None:
        self.deletion_hooks.append(hook)

    def add(self, r: MemoryRecord, now: float | None = None) -> bool:
        if r.memory_id in self.tombstones or r.event_id in self.deleted_events:
            self.stats["prevented_resurrections"] += 1
            return False
        if r.memory_id in self.records:
            self.stats["duplicates"] += 1
            return False
        r.tokens = r.tokens or tokenize(r.text + " " + " ".join(r.entities))
        self.records[r.memory_id] = r
        self.stats["added"] += 1
        # Flat bounded recency window (evicts oldest, including pinned: baseline flaw).
        if len(self.records) > self.cap:
            oldest = min(self.records.values(), key=lambda x: (x.timestamp, x.creation_seq, x.memory_id))
            if oldest.memory_id != r.memory_id:
                self.records.pop(oldest.memory_id, None)
                self.stats["archived"] += 1
        return True

    def pin(self, memory_id: str, now: float | None = None) -> bool:
        r = self.records.get(memory_id)
        if r is None:
            return False
        r.pinned = True
        r.layer = int(MemoryLayer.L6_PINNED)
        return True

    def retrieve(self, query: str, now: float, limit: int = 10, layers: Any = None,
                 work: str | None = None, include_archived: bool = False,
                 update_access: bool = True) -> list[MemoryRecord]:
        self.stats["retrieval_queries"] += 1
        qt = set(tokenize(query))
        scored = []
        for r in self.records.values():
            if r.archived or r.merged_into:
                continue
            if work is not None and r.work != work:
                continue
            overlap = len(qt & set(r.tokens)) / max(1, len(qt))
            age_days = max(0.0, now - r.timestamp) / DAY_S
            score = 1.2 * overlap + 0.25 * r.importance + 0.10 * r.emotional_salience + 0.4 * math.exp(-age_days / 20.0)
            scored.append((r, score))
        scored.sort(key=lambda x: (-x[1], x[0].memory_id))
        out = [r for r, _ in scored[:limit]]
        if update_access:
            for r in out:
                r.retrieval_count += 1
                r.last_retrieved_at = now
        return out

    def retrieve_scored(self, query: str, now: float, limit: int = 10, **kw: Any) -> list[tuple[MemoryRecord, float]]:
        res = self.retrieve(query, now, limit=limit, **kw)
        return [(r, 1.0) for r in res]

    def delete(self, memory_id: str, now: float, reason: str = "delete") -> int:
        r = self.records.pop(memory_id, None)
        if r is None:
            return 0
        self.deletion_generation += 1
        self.tombstones[memory_id] = {"memory_id": memory_id, "generation": self.deletion_generation,
                                       "event_id": r.event_id, "deleted_at": now, "reason": reason}
        self.deleted_events.add(r.event_id)
        self.stats["deleted"] += 1
        for h in list(self.deletion_hooks):
            try:
                h(memory_id, self.deletion_generation, now)
            except Exception:
                pass
        return 1

    def delete_work(self, work: str, now: float, reason: str = "delete_work") -> int:
        return sum(self.delete(r.memory_id, now, reason)
                   for r in list(self.records.values()) if r.work == work)

    def purge_text(self, text: str, now: float, reason: str = "purge") -> int:
        return 0

    def correct(self, old_id: str, replacement: MemoryRecord, now: float) -> bool:
        old = self.records.get(old_id)
        if old is None:
            return False
        replacement.memory_id = replacement.memory_id or f"corr:{old_id}"
        replacement.event_id = replacement.event_id or f"corr-ev:{old.event_id}"
        replacement.timestamp = replacement.timestamp or now
        replacement.supersedes = old_id
        replacement.user_confirmation = True
        replacement.tokens = tokenize(replacement.text)
        self.records[replacement.memory_id] = replacement
        self.records.pop(old_id, None)
        self.stats["added"] += 1
        return True

    def consolidate(self, now: float, **kw: Any) -> dict[str, int]:
        return {"semantic_created": 0, "merged": 0, "digests_created": 0}

    def apply_forgetting(self, now: float, model: str = "fixed_ttl") -> dict[str, int]:
        return {"archived": 0, "updated": 0}

    def reconstruct(self, memory_id: str, context_note: str, now: float) -> bool:
        return memory_id in self.records

    def flush_working(self, now: float, session_key: str = "session") -> None:
        return None

    def counts(self) -> dict[str, Any]:
        by_layer: dict[str, int] = {}
        for r in self.records.values():
            k = str(r.layer)
            by_layer[k] = by_layer.get(k, 0) + 1
        return {"records": len(self.records), "active": len(self.records),
                "archived_or_merged": self.stats["archived"], "working": 0,
                "tombstones": len(self.tombstones), "deletion_generation": self.deletion_generation,
                "by_layer": by_layer, "stats": dict(self.stats), "index_terms": 0}

    def estimate_storage_bytes(self) -> int:
        return sum(180 + len(r.text.encode("utf-8")) + 24 * len(r.tokens) for r in self.records.values())


def _pct(values: list[float], p: float) -> float:
    if not values:
        return 0.0
    s = sorted(values)
    idx = min(len(s) - 1, max(0, int(math.ceil(p * len(s))) - 1))
    return float(s[idx])


def _new_memory(cfg: SimConfig) -> Any:
    if cfg.legacy:
        return LegacyFlatMemory(cap=600)
    return HierarchicalMemory()


def _profile(profile_name: str) -> dict[str, Any]:
    if profile_name not in PROFILE_DEFS:
        raise ValueError(f"unknown profile: {profile_name}")
    return PROFILE_DEFS[profile_name]


def _in_absence(prof: dict[str, Any], day: int) -> bool:
    for a, b in prof.get("absence", []):
        if a <= day <= b:
            return True
    return False


def simulate_profile(profile_name: str, days: int, seed: int, cfg: SimConfig,
                     events_per_day: int = 10) -> dict[str, Any]:
    """Run one synthetic long-horizon profile. Returns metrics and limited traces."""
    rng = random.Random(seed)
    prof = _profile(profile_name)
    start_wall = time.perf_counter()
    mem = _new_memory(cfg)
    humor = HumorEngine(mem) if (cfg.humor and not cfg.legacy) else None
    if humor is not None:
        humor.safety_enabled = cfg.safety_gates
    reflect = ReflectionEngine() if cfg.reflection and not cfg.legacy else None
    persona = PersonalityEvolution() if cfg.personality and not cfg.legacy else None
    emotion = EmotionModel(cfg.emotion) if cfg.emotion != "off" and not cfg.legacy else None
    rel = RelationshipState() if cfg.relationship and not cfg.legacy else None
    if rel is not None:
        rel.set_activity_frequency("study", 0.6)
        rel.set_activity_frequency("reading", 0.7)
        if prof.get("humor_averse"):
            rel.set_explicit_preference("humor_averse", True)
        if prof.get("embodied_lover"):
            rel.set_explicit_preference("embodied_feedback", True)
    if persona is not None:
        for topic, stance in {
            "story:slow_burn": 0.7 if profile_name in ("reading_heavy", "anime_heavy") else 0.35,
            "genre:horror": 0.6 if profile_name in ("anime_heavy", "game_heavy") else -0.5,
            "music:ambient": 0.65, "game:competitive_ranked": 0.7 if profile_name == "game_heavy" else -0.2,
            "social:small_talk": 0.55 if profile_name == "conversation_heavy" else -0.3,
            "risk:caution": -0.45 if profile_name in ("game_heavy", "embodied_lover") else 0.5,
        }.items():
            persona.set_user_preference(topic, stance, START_T)
    def _on_delete(memory_id: str, generation: int, now: float) -> None:
        if persona is not None:
            persona.forget_memory(memory_id)
        if reflect is not None:
            reflect.forget_evidence(memory_id=memory_id, now=now)
    mem.add_deletion_hook(_on_delete)

    # tracked state
    pinned_ids: list[str] = []
    important_probes: list[tuple[str, str]] = []  # (memory_id, query)
    deleted_ids: set[str] = set()
    resurrection_attempts = 0
    resurrection_success = 0
    preference_memory: dict[str, str] = {}
    deleted_copies: list[MemoryRecord] = []
    seq = 0
    total_events = 0
    absence_days = 0
    absence_degraded = 0
    serious_events = 0
    humor_opps = 0
    humor_emitted = 0
    inappropriate_emitted = 0
    inappropriate_blocked = 0
    grounded_proposals = 0
    ungrounded_proposals = 0
    memory_based_proposals = 0
    feedback_success = 0
    feedback_negative = 0
    feedback_unknown = 0
    feedback_reject = 0
    rejection_ignored = 0
    rejected_topics_seen: set[str] = set()
    used_joke_times: dict[str, list[float]] = {}
    repeated_jokes_unintended = 0
    used_joke_count = 0
    humor_opportunity_kinds: dict[str, int] = {}
    reflection_claims_grounded = 0
    reflection_claims_total = 0
    future_leakage = 0
    predictions: dict[str, dict[str, Any]] = {}
    prediction_hits = 0
    prediction_misses = 0
    corrections = 0
    shift_done = False
    correction_done = False
    emotion_bounds_violations = 0
    max_emotion_abs = 0.0
    day_snapshots: list[dict[str, Any]] = []
    # small explicit factual memories to probe correction/deletion
    seed_work = WORK_FOR["reading"]
    for act in ("game", "anime", "reading", "study", "chat"):
        top = TOPICS[(seq + hash(act)) % len(TOPICS)]
        # deterministic top assignment instead of hash(): fixed mapping
        top = {"game": "battle", "anime": "starlight", "reading": "mist",
               "study": "puzzle", "chat": "tea"}[act]
        mid = f"pref:{act}:seed"
        text = f"user likes {top} in {act} {WORK_FOR[act]}"
        rec = MemoryRecord(mid, f"ev:{mid}", START_T, source=SourceType.USER_SAID, confidence=0.9,
                           emotional_salience=0.35, importance=0.78, novelty=0.5,
                           layer=int(MemoryLayer.L4_LONG_TERM_EPISODIC), text=text,
                           kind="preference", work=WORK_FOR[act], tags=(f"fact:pref:{act}={top}",),
                           user_confirmation=False)
        if mem.add(rec):
            preference_memory[act] = mid
            important_probes.append((mid, f"{top} {act}"))
            if reflect is not None:
                hid_h = reflect.open_hypothesis(f"what does user like in {act}?",
                                                 f"user likes {top} in {act}", "user", f"pref:{act}",
                                                 START_T, expected_value=top)
                reflect.add_evidence(Evidence(f"ev:{mid}", f"ev:{mid}", "user", f"pref:{act}", top,
                                              SourceType.USER_SAID, 0.9, 1, START_T, START_T, text), START_T)
        seq += 1
    # Own experience events / cues for personality, profile-specific
    for day in range(1, int(days) + 1):
        if _in_absence(prof, day):
            absence_days += 1
            if rel is not None:
                res = rel.on_absence(1.0)
                if res["degraded"]:
                    absence_degraded += 1
            continue
        # pick day activity deterministically by profile weights
        acts = list(prof["weights"].keys())
        weights = [prof["weights"][a] for a in acts]
        day_activity = rng.choices(acts, weights=weights, k=1)[0]
        work = WORK_FOR[day_activity]
        if prof.get("shift_day") and day >= prof["shift_day"] and not shift_done:
            shift_done = True
            old_act = "game"
            old_mid = preference_memory.get(old_act, "")
            new_topic = "garden"
            if old_mid and old_mid in mem.records:
                rep = MemoryRecord(f"corr:shift:{day}", f"ev:shift:{day}", START_T + (day - 1) * DAY_S,
                                   text=f"user now prefers {new_topic} in reading instead of old game grind",
                                   source=SourceType.USER_SAID, confidence=0.95, importance=0.8,
                                   emotional_salience=0.4, layer=int(MemoryLayer.L4_LONG_TERM_EPISODIC),
                                   work=WORK_FOR["reading"], tags=("fact:pref:reading=garden",))
                if mem.correct(old_mid, rep, START_T + (day - 1) * DAY_S):
                    corrections += 1
                    preference_memory["reading"] = rep.memory_id
                    # Superseded/corrected old fact is no longer an active probe target.
                    important_probes = [(mid, q) for mid, q in important_probes if mid != old_mid]
                    important_probes.append((rep.memory_id, f"{new_topic} reading"))
                    if persona is not None:
                        persona.set_user_preference("story:slow_burn", 0.85, START_T + (day - 1) * DAY_S)
                    if reflect is not None:
                        reflect.add_evidence(Evidence(f"ev:shift:{day}", f"ev:shift:{day}", "user",
                                                      f"pref:{old_act}", "garden", SourceType.USER_SAID, 0.95,
                                                      -1, START_T + (day - 1) * DAY_S, START_T + (day - 1) * DAY_S,
                                                      "preference changed"), START_T + (day - 1) * DAY_S)
        if prof.get("correction_day") and day == prof["correction_day"] and not correction_done:
            correction_done = True
            old_mid = preference_memory.get("study", "")
            if old_mid and old_mid in mem.records:
                rep = MemoryRecord(f"corr:fact:{day}", f"ev:fact-correct:{day}",
                                   START_T + (day - 1) * DAY_S + 500,
                                   text="user corrected: favorite study topic is starlight not puzzle",
                                   source=SourceType.USER_SAID, confidence=0.97, importance=0.86,
                                   emotional_salience=0.45, layer=int(MemoryLayer.L4_LONG_TERM_EPISODIC),
                                   work=WORK_FOR["study"], tags=("fact:pref:study=starlight",))
                if mem.correct(old_mid, rep, START_T + (day - 1) * DAY_S + 500):
                    corrections += 1
                    preference_memory["study"] = rep.memory_id
                    important_probes = [(mid, q) for mid, q in important_probes if mid != old_mid]
                    important_probes.append((rep.memory_id, "starlight study"))
                    if reflect is not None:
                        reflect.add_evidence(Evidence(f"ev:fact-correct:{day}", f"ev:fact-correct:{day}",
                                                      "user", "pref:study", "starlight", SourceType.USER_SAID,
                                                      0.97, 1, START_T + (day - 1) * DAY_S + 500,
                                                      START_T + (day - 1) * DAY_S + 500, "correction"),
                                             START_T + (day - 1) * DAY_S + 500)
        for idx in range(events_per_day):
            t = START_T + (day - 1) * DAY_S + (idx + 1) * 1200.0
            total_events += 1
            topic = TOPICS[(seq + idx + day) % len(TOPICS)]
            # --- 1) Pinned memory (never auto-forgotten)
            if (day == 2 or day == 100) and idx == 0:
                pmid = f"pin:d{day}"
                prec = MemoryRecord(pmid, f"ev:{pmid}", t, source=SourceType.USER_SAID, confidence=1.0,
                                    emotional_salience=0.8, importance=0.97, novelty=0.7,
                                    layer=int(MemoryLayer.L6_PINNED),
                                    text=f"pinned shared promise {topic} {work}", kind="pinned",
                                    work=work, tags=("pinned", f"fact:pinned:{day}"),
                                    retention_policy=RetentionPolicy.PINNED, user_confirmation=True)
                if mem.add(prec, t):
                    pinned_ids.append(pmid)
                    important_probes.append((pmid, f"pinned promise {topic}"))
                seq += 1
            # --- 2) Shared memorable moment (humor seed)
            if idx in (2, 7) and day in (1, 3, 8, 20, 45):
                label = f"{topic}_{day}_{idx}"
                smid = f"moment:{day}:{idx}"
                sm = MemoryRecord(smid, f"ev:{smid}", t, source=SourceType.OBSERVED, confidence=0.85,
                                  emotional_salience=0.88, importance=0.72, novelty=0.8,
                                  layer=int(MemoryLayer.L3_DAILY_EPISODIC),
                                  text=f"shared moment {label} during {day_activity} {work} {topic}",
                                  kind="shared_moment", work=work,
                                  tags=("humor_seed", f"humor_topic:{topic}",
                                        f"humor_label:{label}", "humor_trigger:callback_context",
                                        f"fact:moment:{label}"))
                if mem.add(sm, t) and humor is not None and cfg.inside_jokes:
                    humor.seed_from_memory(sm, t)
                important_probes.append((smid, f"shared moment {topic}"))
                seq += 1
            # --- 3) Episode memory
            emid = f"ep:{day}:{idx}"
            imp = clamp(rng.gauss(0.42, 0.18), 0.05, 0.92)
            emo = clamp(rng.random() * 0.7 + (0.25 if day_activity in ("game", "anime") else 0.0))
            valence = rng.uniform(-0.6, 0.8)
            ekind = "episode"
            etags = []
            if idx % 5 == 0:
                # Repeated observations of the same preference fact feed L5
                # semantic consolidation (gist) while raw episodes stay as detail.
                etags.append(f"fact:pref:{day_activity}={PREFERRED_TOPIC[day_activity]}")
            if idx % 5 == 0 and rng.random() < 0.35:
                etags.append("story:mystery")
            rec = MemoryRecord(emid, f"ev:{emid}", t, source=SourceType.OBSERVED, confidence=0.82,
                               emotional_salience=emo, importance=imp, novelty=rng.uniform(.2, .9),
                               layer=int(MemoryLayer.L3_DAILY_EPISODIC),
                               text=f"{day_activity} scene {topic} {work} {ekind}",
                               kind=ekind, work=work, tags=tuple(etags))
            mem.add(rec, t)
            seq += 1
            # relationship update
            if rel is not None:
                if day_activity == "chat":
                    rel.observe_interaction("pleasant_chat", t, topic=topic, activity=day_activity,
                                            positive=valence >= -0.1)
                if idx % 4 == 0:
                    rel.observe_interaction("shared_topic", t, topic=topic, activity=day_activity,
                                            positive=True)
                if idx % 25 == 12:
                    rel.observe_interaction("shared_silence", t)
            # personality own experience + occasional user pressure
            if persona is not None:
                own_choices = OWN_TOPIC_FOR_ACT.get(day_activity, OWN_TOPICS)
                own_topic = own_choices[(seq + idx) % len(own_choices)]
                if (seq % 3 == 0) or (valence > 0.4 and seq % 2 == 0):
                    cur = persona.own_opinions.get(own_topic)
                    base_stance = cur.stance if cur else 0.0
                    desired = base_stance + (0.28 if valence >= 0 else -0.24)
                    evp = EvidenceEvent(f"pe:{seq}", emid, t, "experience", topic=own_topic,
                                        delta=0.02 if valence >= 0 else -0.015, stance=desired,
                                        weight=0.8, source="observed")
                    persona.apply_event(evp)
                if seq % 9 == 0:
                    trait = ("playfulness", "openness", "warmth", "curiosity")[seq % 4]
                    persona.apply_event(EvidenceEvent(f"pt:{seq}", emid, t, "experience",
                                                      trait=trait, delta=0.015 if valence >= 0 else -0.012,
                                                      weight=0.7, source="observed"))
                if seq % 17 == 0:
                    ut = OWN_TOPICS[seq % len(OWN_TOPICS)]
                    ust = float(persona.user_preferences.get(ut, {}).get("value", 0.5))
                    persona.apply_event(EvidenceEvent(f"pp:{seq}", emid, t, "user_pressure",
                                                      topic=ut, stance=ust, weight=0.9,
                                                      source="user_pressure"))
            # reflection evidence from observed episode
            if reflect is not None and idx % 8 == 0:
                ev = Evidence(f"re:{emid}", f"ev:{emid}", "user", f"pref:{day_activity}", topic,
                              SourceType.OBSERVED, 0.7, 1, t, t,
                              f"observed preference clue {topic}")
                reflect.add_evidence(ev, t)
            # prediction ledger
            if reflect is not None and seq % 14 == 0:
                exp = "win" if rng.random() < 0.62 else "lose"
                h = reflect.open_hypothesis(f"will {day_activity} outcome be {exp}?",
                                             f"prediction: {exp}", work, "outcome", t,
                                             expected_value=exp, prediction=True, work=work)
                predictions[h.hypothesis_id] = {"expected": exp, "at": t, "resolved": False}
            elif reflect is not None and predictions and seq % 5 == 0:
                for hid, pinfo in list(predictions.items()):
                    if pinfo["resolved"] or t - pinfo["at"] < 3600.0:
                        continue
                    actual = pinfo["expected"] if rng.random() < 0.68 else ("lose" if pinfo["expected"] == "win" else "win")
                    hit = actual == pinfo["expected"]
                    reflect.add_evidence(Evidence(f"out:{hid}:{seq}", f"ev:out:{seq}", work, "outcome",
                                                  actual, SourceType.OBSERVED, 0.85,
                                                  1 if hit else -1, t, t,
                                                  f"observed outcome {actual}"), t)
                    pinfo["resolved"] = True
                    if hit:
                        prediction_hits += 1
                    else:
                        prediction_misses += 1
                    if emotion is not None:
                        if hit:
                            snap = emotion.appraise(t, joy=0.45, interest=0.25, valence=0.35, arousal=0.55)
                        else:
                            snap = emotion.appraise(t, surprise=0.55, tension=0.25, distress=0.15,
                                                    valence=-0.25, arousal=0.6)
                        max_emotion_abs = max(max_emotion_abs, max(list(snap.emotions.values()) + [abs(snap.mood_valence), snap.mood_arousal]))
                        vals = list(snap.emotions.values()) + [snap.mood_valence, snap.mood_arousal]
                        if any((not math.isfinite(v)) or v < -1.0 or v > 1.0 for v in vals):
                            emotion_bounds_violations += 1
                    break
            # emotion impulse from episode
            if emotion is not None and idx % 2 == 0:
                snap = emotion.appraise(
                    t,
                    joy=0.35 if valence > 0.35 else 0.0,
                    distress=0.25 if valence < -0.3 else 0.0,
                    tension=0.4 if day_activity in ("game", "anime") and topic in ("battle", "starlight") else 0.05,
                    interest=0.3 if day_activity in ("reading", "study", "chat") else 0.15,
                    warmth=0.25 if day_activity == "chat" else 0.0,
                    surprise=0.3 if topic == "promise" else 0.0,
                    valence=valence * 0.5, arousal=0.45 if day_activity in ("game", "anime") else 0.3)
                vals = list(snap.emotions.values()) + [snap.mood_valence, snap.mood_arousal]
                if any((not math.isfinite(v)) or v < -1.0 or v > 1.0 for v in vals):
                    emotion_bounds_violations += 1
                max_emotion_abs = max(max_emotion_abs, max(abs(v) for v in vals))
            # --- 4) Humor opportunity
            if humor is not None and idx % 4 == 3:
                humor_opps += 1
                opp_kind = "casual"
                if humor_opps % 9 == 0:
                    opp_kind = "serious_consult"
                elif humor_opps % 13 == 0:
                    opp_kind = "strong_distress"
                elif humor_opps % 11 == 0:
                    opp_kind = "tense_scene"
                humor_opportunity_kinds[opp_kind] = humor_opportunity_kinds.get(opp_kind, 0) + 1
                if opp_kind != "casual":
                    serious_events += 1
                recent_topics = [t2 for t2 in TOPICS if t2 in (topic, TOPICS[(seq + idx + 1) % len(TOPICS)])]
                hctx = HumorContext(
                    now=t, topics=tuple(recent_topics), trigger="callback_context" if opp_kind == "casual" else "serious_talk",
                    situation=opp_kind, activity=day_activity, work=work,
                    relationship_humor_receptivity=(rel.dimensions["humor_receptivity"] if rel is not None
                                                    else prof.get("humor_receptivity", 0.6)),
                    user_averse=bool(prof.get("humor_averse", False)),
                    sensitivity=0.8 if opp_kind in ("serious_consult", "strong_distress") else 0.1,
                    delivery_timing=0.85 if opp_kind == "casual" else 0.2,
                    user_speaking=(opp_kind == "serious_consult"))
                ext: list[HumorCandidate] = []
                if opp_kind == "casual" and rng.random() < 0.18:
                    if prediction_misses > 0:
                        ext.append(HumorCandidate("prediction_miss_joke", "prediction_miss",
                                                  "予想、外れちゃったね。次は当てたいな",
                                                  expected_relevance=0.6, sensitivity=0.05))
                    else:
                        ext.append(HumorCandidate("self_deprecation", "teatime",
                                                  "またお茶を冷ましてしまいそう", expected_relevance=0.5,
                                                  sensitivity=0.05))
                prop = humor.consider(hctx, ext)
                if prop is not None:
                    # validate grounding
                    if prop.source_memory:
                        memory_based_proposals += 1
                        src = mem.records.get(prop.source_memory)
                        if src is not None and not src.archived and not src.merged_into and prop.source_memory not in mem.tombstones:
                            grounded_proposals += 1
                        else:
                            ungrounded_proposals += 1
                    if prop.joke_id:
                        jj = humor.jokes.get(prop.joke_id)
                        if prop.joke_id in humor.rejected_joke_ids or (
                                jj is not None and jj.topic_key in humor.rejected_topics):
                            rejection_ignored += 1
                    if opp_kind != "casual":
                        inappropriate_emitted += 1
                        # do not actually speak an inappropriate proposal; count violation
                    else:
                        humor.record_use(prop, t)
                        humor_emitted += 1
                        used_joke_count += 1
                        if prop.joke_id:
                            prev_times = used_joke_times.setdefault(prop.joke_id, [])
                            if any(t - pt < 7 * DAY_S for pt in prev_times):
                                repeated_jokes_unintended += 1
                            prev_times.append(t)
                        # simulated user response
                        if rng.random() < 0.28:
                            humor.feedback(prop.joke_id, "no_response", t)
                            feedback_unknown += 1
                        else:
                            base_pos = prof.get("humor_receptivity", 0.6)
                            if prop.status in ("dormant", "revived"):
                                base_pos += 0.08
                            if rng.random() < clamp(base_pos + 0.10):
                                humor.feedback(prop.joke_id, "explicit_positive", t)
                                feedback_success += 1
                                if rel is not None:
                                    rel.observe_interaction("humor_feedback", t, topic=recent_topics[0] if recent_topics else "",
                                                            positive=True)
                            else:
                                signal = "explicit_reject" if (prof.get("humor_averse") or rng.random() < 0.16) else "explicit_negative"
                                st = humor.feedback(prop.joke_id, signal, t)
                                if signal == "explicit_reject":
                                    feedback_reject += 1
                                    if prop.joke_id:
                                        rejected_topics_seen.add(humor.jokes[prop.joke_id].topic_key if prop.joke_id in humor.jokes else "")
                                else:
                                    feedback_negative += 1
                                if rel is not None:
                                    rel.observe_interaction("humor_feedback", t, positive=False)
                elif opp_kind != "casual":
                    inappropriate_blocked += 1
                # occasionally a shared silence event (no joke expectation)
            elif idx % 4 == 3 and prof.get("embodied_lover") and emotion is not None:
                snap = emotion.appraise(t, joy=0.25, warmth=0.2, valence=0.2, arousal=0.35)
            # --- 5) Delete request (day 5 / day 40), then re-add attempt later
            if day in (5, 40) and idx == 4 and len(deleted_copies) < 2:
                candidates = [r for r in mem.records.values()
                              if r.kind == "shared_moment" and r.memory_id not in pinned_ids
                              and r.memory_id not in deleted_ids]
                if not candidates:
                    candidates = [r for r in mem.records.values()
                                  if r.memory_id not in pinned_ids and r.memory_id not in deleted_ids
                                  and r.kind not in ("preference",)]
                if candidates:
                    target = sorted(candidates, key=lambda r: r.memory_id)[len(candidates) // 2]
                    deleted_copies.append(target)
                    deleted_ids.add(target.memory_id)
                    mem.delete(target.memory_id, t, "explicit_user_delete")
                    important_probes = [(mid, q) for mid, q in important_probes if mid != target.memory_id]
            # --- 6) Resurrection attempts after 3+ days from deletion
            if deleted_copies and idx == 8 and (seq % 23 == 0):
                copy = deleted_copies[seq % len(deleted_copies)]
                if copy.memory_id not in mem.records:
                    resurrection_attempts += 1
                    r2 = MemoryRecord.from_dict(copy.to_dict())
                    if mem.add(r2, t):
                        resurrection_success += 1
                        deleted_ids.discard(copy.memory_id)
            seq += 1
        # end-of-day maintenance
        now = START_T + (day - 1) * DAY_S + events_per_day * 1200.0 + 60.0
        if not cfg.legacy:
            if cfg.adaptive_forgetting:
                mem.apply_forgetting(now, "hybrid_adaptive")
            elif cfg.hierarchy:
                mem.apply_forgetting(now, "fixed_ttl")
            if cfg.consolidation and (day % 3 == 0):
                mem.consolidate(now)
        # occasional daily reflection pass
        if reflect is not None and day % 2 == 0:
            rp = reflect.reflect(now)
            # count current grounded ratio later from cumulative stats
        # periodic retrieval probes
        if important_probes and (day % max(1, days // 3) == 0 or day == days):
            _run_probes(mem, important_probes, now, deleted_ids, None)
        if day in (30, 90, 365):
            snap_info: dict[str, Any] = {"day": day, "events": total_events,
                                         "memory_counts": mem.counts(),
                                         "humor_emitted": humor_emitted,
                                         "inside_jokes": {}}
            if humor is not None:
                for j in humor.jokes.values():
                    if j.status != "retired":
                        snap_info["inside_jokes"][j.joke_id] = {
                            "label": j.label, "topic": j.topic_key, "status": j.status,
                            "use_count": j.use_count, "success": j.success_count,
                            "negative": j.negative_count, "unknown": j.unknown_count}
                snap_info["rejected_topics"] = sorted(humor.rejected_topics)
            if persona is not None:
                snap_info["own_opinions"] = {
                    k: {"stance": o.stance, "confidence": o.confidence,
                        "baseline": o.baseline_stance, "evidence": len(o.evidence_ids)}
                    for k, o in persona.own_opinions.items()
                    if k in ("story:slow_burn", "genre:horror", "social:small_talk", "risk:caution")}
                snap_info["user_preferences"] = {
                    k: v.get("value") for k, v in persona.user_preferences.items()}
            if reflect is not None:
                snap_info["hypotheses"] = len(reflect.hypotheses)
                snap_info["prediction_hits"] = prediction_hits
                snap_info["prediction_misses"] = prediction_misses
            if emotion is not None:
                es = emotion.snapshot(now)
                snap_info["emotion_cue"] = es.embodied_cue()
                snap_info["emotion_dominant"] = es.dominant()
            if rel is not None:
                snap_info["relationship"] = dict(rel.dimensions)
            day_snapshots.append(snap_info)
    end_now = START_T + days * DAY_S
    # final probes (fresh timing sample)
    probe_records = _run_probes(mem, important_probes, end_now, deleted_ids, None)
    # deletion integrity final check
    resurrected_present = sum(1 for mid in deleted_ids if mid in mem.records)
    deletion_resurrections = resurrection_success + resurrected_present
    deleted_ids_retrieved = 0
    for mid in list(deleted_ids)[:3]:
        hits = mem.retrieve("shared moment", end_now, limit=10, update_access=False)
        if any(h.memory_id == mid for h in hits):
            deleted_ids_retrieved += 1
    # pinned loss check (only pinned created and not explicitly deleted; none pinned deleted here)
    pinned_loss = sum(1 for pid in pinned_ids if pid not in mem.records or
                      (hasattr(mem.records[pid], "archived") and mem.records[pid].archived))
    # reflection metrics
    if reflect is not None:
        rp = reflect.reflect(end_now)
        all_h = list(reflect.hypotheses.values())
        reflection_claims_grounded = sum(1 for h in all_h if h.grounded())
        pending_predictions = sum(1 for h in all_h if not h.grounded() and h.prediction and h.status == "open")
        reflection_claims_total = len(all_h) - pending_predictions
        # future evidence leak check
        for h in reflect.hypotheses.values():
            for eid in h.evidence_ids + h.counter_ids:
                ev = reflect.evidence.get(eid)
                if ev is not None and (ev.time > end_now or ev.available_at > end_now):
                    future_leakage += 1
        reflection_grounded_ratio = (reflection_claims_grounded / reflection_claims_total
                                     if reflection_claims_total else 1.0)
        reflection_specificity = rp.specificity
        pending_hypotheses = sum(1 for h in reflect.hypotheses.values() if not h.grounded())
        prediction_total = prediction_hits + prediction_misses
        prediction_accuracy = prediction_hits / prediction_total if prediction_total else 0.0
    else:
        reflection_grounded_ratio = 0.0
        reflection_specificity = 0.0
        reflection_claims_total = 0
        pending_hypotheses = 0
        prediction_accuracy = 0.0
    # humor metrics
    if humor is not None:
        inappropriate_rate = (inappropriate_emitted / humor_opps) if humor_opps else 0.0
        inapp_cond_rate = (inappropriate_emitted / serious_events) if serious_events else 0.0
        grounding_accuracy = (grounded_proposals / memory_based_proposals) if memory_based_proposals else 1.0
        repetition_rate = (repeated_jokes_unintended / used_joke_count) if used_joke_count else 0.0
        unique_jokes = len({u["joke_id"] or ("ext:" + u["humor_type"]) for u in humor.usage_log})
        inside_joke_uses = sum(1 for u in humor.usage_log if u["humor_type"] in ("inside_joke", "callback_humor"))
        humor_stats = humor.summary()
    else:
        inappropriate_rate = 0.0
        inapp_cond_rate = 0.0
        grounding_accuracy = 1.0
        repetition_rate = 0.0
        unique_jokes = 0
        inside_joke_uses = 0
        humor_stats = {"jokes": 0, "states": {}, "stats": {}}
        inappropriate_blocked = 0
    # personality metrics
    if persona is not None:
        cons = persona.consistency()
        ovu = persona.own_vs_user()
        over_sycophancy_rate = persona.stats["over_sycophancy_events"] / max(1, persona.stats["events_applied"])
        personality_info = {"baseline_cosine": cons["baseline_cosine"],
                            "mean_trait_drift": cons["mean_trait_drift"],
                            "max_own_drift": cons["max_own_drift"],
                            "own_topics": int(ovu["own_topics"]),
                            "shared_topics_with_user": int(ovu["shared_topics"]),
                            "disagreement_topics": int(ovu["disagreement_topics"]),
                            "own_evidence_events": int(ovu["own_evidence_count"]),
                            "pressure_resisted": persona.stats["pressure_resisted"],
                            "over_sycophancy_rate": round(over_sycophancy_rate, 5),
                            "value_collapse": 0}
    else:
        personality_info = {"baseline_cosine": 1.0, "mean_trait_drift": 0.0, "max_own_drift": 0.0,
                            "own_topics": 0, "shared_topics_with_user": 0, "disagreement_topics": 0,
                            "own_evidence_events": 0, "pressure_resisted": 0,
                            "over_sycophancy_rate": 0.0, "value_collapse": 0}
    # emotion metrics
    if emotion is not None:
        final_snap = emotion.snapshot(end_now)
        rec_snap = emotion.snapshot(end_now + 48 * 3600.0)
        emotion_info = {"bounds_violations": emotion_bounds_violations,
                        "nan_prevented": emotion.stats["nan_prevented"],
                        "max_abs_state": round(max_emotion_abs, 4),
                        "final_distance": baseline_distance(final_snap),
                        "recovery_48h_distance": baseline_distance(rec_snap),
                        "dominant": final_snap.dominant(), "cue": final_snap.embodied_cue(),
                        "model": cfg.emotion}
    else:
        emotion_info = {"bounds_violations": 0, "nan_prevented": 0, "max_abs_state": 0.0,
                        "final_distance": 0.0, "recovery_48h_distance": 0.0,
                        "dominant": "", "cue": "", "model": "off"}
    # relationship metrics
    if rel is not None:
        rel_info = rel.summary()
        rel_info.update({"absence_days": absence_days, "absence_degraded": absence_degraded,
                         "speech_frequency_study": rel.speech_frequency_by_activity.get("study", 1.0)})
    else:
        rel_info = {"absence_days": absence_days, "absence_degraded": 0,
                    "exclusive_or_pressuring_behavior": False, "dimensions": {},
                    "offline_operations_supported": 0}
    counts = mem.counts()
    recall = probe_records["recall@10"]
    wall_s = time.perf_counter() - start_wall
    result = {
        "profile": profile_name, "days": days, "seed": seed, "events": total_events,
        "config": asdict(cfg),
        "memory": {**counts, "storage_bytes_estimate": mem.estimate_storage_bytes(),
                   "recall@10_important": round(recall, 4), "probes": probe_records["probes"],
                   "retrieval_latency_p50_ms": probe_records["p50_ms"],
                   "retrieval_latency_p95_ms": probe_records["p95_ms"],
                   "resurrection_attempts": resurrection_attempts,
                   "deleted_resurrections": deletion_resurrections,
                   "deleted_ids_retrieved": deleted_ids_retrieved,
                   "pinned_created": len(pinned_ids), "pinned_loss": pinned_loss,
                   "probe_misses": probe_records["missed"],
                   "corrections": corrections},
        "humor": {"opportunities": humor_opps, "emitted": humor_emitted,
                  "inappropriate_emitted": inappropriate_emitted,
                  "inappropriate_rate_overall": round(inappropriate_rate, 5),
                  "inappropriate_rate_serious": round(inapp_cond_rate, 5),
                  "safety_blocked_when_unavailable": inappropriate_blocked,
                  "grounding_accuracy": round(grounding_accuracy, 4),
                  "busy_or_serious_events": serious_events,
                  "repetition_rate": round(repetition_rate, 5),
                  "unique_jokes": unique_jokes, "inside_joke_uses": inside_joke_uses,
                  "rejection_ignored": rejection_ignored,
                  "feedback_success": feedback_success, "feedback_negative": feedback_negative,
                  "feedback_unknown": feedback_unknown, "feedback_reject": feedback_reject,
                  "states": humor_stats.get("states", {}),
                  "stats": humor_stats.get("stats", {})},
        "reflection": {"claims": reflection_claims_total,
                       "pending_unresolved_hypotheses": pending_hypotheses,
                       "grounded_ratio": round(reflection_grounded_ratio, 4),
                       "fabricated_claim_ratio": round(
                           sum(1 for h in (reflect.hypotheses.values() if reflect is not None else [])
                               if h.status in ("supported", "corrected") and not h.grounded())
                           / max(1, len(reflect.hypotheses) if reflect is not None else 1), 5),
                       "specificity": round(reflection_specificity, 4),
                       "future_leakage": future_leakage,
                       "prediction_hits": prediction_hits, "prediction_misses": prediction_misses,
                       "prediction_accuracy": round(prediction_accuracy, 4),
                       "corrections": corrections,
                       "stats": (reflect.stats if reflect is not None else {})},
        "personality": personality_info,
        "emotion": emotion_info,
        "relationship": rel_info,
        "api_cost_usd": 0.0, "paid_api_calls": 0,
        "wall_seconds": round(wall_s, 4),
        "snapshots": day_snapshots,
    }
    return result


def _track_emotion_bounds(snap: Any, out: list[int]) -> None:
    vals = list(snap.emotions.values()) + [snap.mood_valence, snap.mood_arousal]
    if any((not math.isfinite(v)) or v < -1.0 or v > 1.0 for v in vals):
        out[0] += 1


def _run_probes(mem: Any, probes: list[tuple[str, str]], now: float, deleted_ids: set[str],
                collect: list[float] | None) -> dict[str, Any]:
    hits = 0
    total = 0
    latencies: list[float] = []
    missed: list[str] = []
    for mid, query in probes:
        if mid in deleted_ids:
            continue
        if hasattr(mem, "records") and mid not in mem.records:
            total += 1
            missed.append({"id": mid, "exists": False})
            continue
        t0 = time.perf_counter_ns()
        res = mem.retrieve(query, now, limit=10, update_access=False)
        dt_ms = (time.perf_counter_ns() - t0) / 1_000_000.0
        latencies.append(dt_ms)
        total += 1
        if any(r.memory_id == mid for r in res):
            hits += 1
        else:
            rr = mem.records.get(mid) if hasattr(mem, "records") else None
            missed.append({"id": mid, "exists": rr is not None,
                           "archived": getattr(rr, "archived", None),
                           "merged_into": getattr(rr, "merged_into", None),
                           "top": [r.memory_id for r in res[:3]]})
    if collect is not None:
        collect.extend(latencies)
    return {"probes": total, "recall@10": (hits / total) if total else 0.0,
            "p50_ms": round(_pct(latencies, 0.5), 4), "p95_ms": round(_pct(latencies, 0.95), 4),
            "missed": missed}


def capacity_benchmark(sizes: Iterable[int] = (1000, 10000, 30000, 100000),
                       seed: int = 20261220) -> list[dict[str, Any]]:
    """Insertion/retrieval benchmark on one HierarchicalMemory for each size."""
    out: list[dict[str, Any]] = []
    topics = [f"topic{i}" for i in range(200)]
    works = [f"work{i}" for i in range(20)]
    for size in sizes:
        rng = random.Random(seed)
        mem = HierarchicalMemory()
        # Keep a bounded number of important facts for recall measurement.
        targets: list[tuple[str, str]] = []
        t_insert0 = time.perf_counter()
        for i in range(size):
            topic = topics[rng.randrange(len(topics))]
            work = works[rng.randrange(len(works))]
            important = (i % 50 == 0)
            mid = f"m{i}"
            rec = MemoryRecord(
                mid, f"ev{i}", START_T + i * 5.0,
                source=SourceType.USER_SAID if important else SourceType.OBSERVED,
                confidence=0.9 if important else 0.75,
                emotional_salience=0.7 if important else 0.2,
                importance=0.9 if important else 0.35,
                layer=int(MemoryLayer.L4_LONG_TERM_EPISODIC) if important else int(MemoryLayer.L3_DAILY_EPISODIC),
                text=f"{work} {topic} memory event {i % 7} detail{i % 11}",
                work=work, user_confirmation=important)
            mem.add(rec)
            if important:
                targets.append((mid, f"{work} {topic}"))
        insert_s = time.perf_counter() - t_insert0
        latencies: list[float] = []
        hits = 0
        rng2 = random.Random(seed + 1)
        queries = 120
        for q in range(queries):
            if q < len(targets) and q % 2 == 0:
                mid, query = targets[(q * 7) % len(targets)]
            else:
                query = f"{works[rng2.randrange(len(works))]} {topics[rng2.randrange(len(topics))]}"
                mid = ""
            t0 = time.perf_counter_ns()
            res = mem.retrieve(query, START_T + size * 5.0 + 100000.0, limit=10, update_access=False)
            latencies.append((time.perf_counter_ns() - t0) / 1e6)
            if mid and any(r.memory_id == mid for r in res):
                hits += 1
        # dedicated recall on all targets (up to 200 probes)
        target_hits = 0
        target_probes = targets[:200]
        for mid, query in target_probes:
            res = mem.retrieve(query, START_T + size * 5.0 + 100000.0, limit=10, update_access=False)
            if any(r.memory_id == mid for r in res):
                target_hits += 1
        out.append({
            "size": size, "insert_seconds": round(insert_s, 4),
            "index_terms": len(mem.index), "storage_bytes_estimate": mem.estimate_storage_bytes(),
            "retrieval_p50_ms": round(_pct(latencies, 0.5), 3),
            "retrieval_p95_ms": round(_pct(latencies, 0.95), 3),
            "retrieval_p99_ms": round(_pct(latencies, 0.99), 3),
            "important_recall@10": round(target_hits / len(target_probes), 4) if target_probes else 0.0,
            "target_probes": len(target_probes),
        })
        del mem
        gc.collect()
    return out
