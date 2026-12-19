"""Forgetting, retention and consolidation math (pure Python, deterministic).

We separate three operations that product code often conflates:
  1. priority reduction: accessibility/retention score falls continuously;
  2. archival (cold storage): removed from the active retrieval index, reversible
     for history/audit but never auto-rehydrated into active memory;
  3. physical deletion: tombstone + deletion generation; never returns.

Pinned L6 memories are never auto-forgotten. Self-recall (retrieval_count) raises
only accessibility with diminishing returns and is capped; it never changes
confidence or truth status.
"""
from __future__ import annotations

from dataclasses import dataclass
import math
from typing import Any

from .schema import MemoryLayer, MemoryRecord, SourceType, clamp

DAY_S = 86_400.0


@dataclass(slots=True)
class ForgettingConfig:
    half_life_days: float = 14.0
    power_beta: float = 0.7
    archive_threshold: float = 0.16
    retrieval_boost: float = 0.18
    max_rehearsal_strength: float = 1.65
    session_ttl_days: float = 0.5
    daily_ttl_days: float = 14.0
    fixed_ttl_days: float = 30.0


# Layer multipliers: durable semantic/pinned memories decay slower than sessions.
LAYER_TAU_FACTOR = {
    int(MemoryLayer.L0_OBSERVATION): 0.002,
    int(MemoryLayer.L1_WORKING): 0.02,
    int(MemoryLayer.L2_SESSION): 0.12,
    int(MemoryLayer.L3_DAILY_EPISODIC): 0.65,
    int(MemoryLayer.L4_LONG_TERM_EPISODIC): 1.35,
    int(MemoryLayer.L5_SEMANTIC): 3.5,
    int(MemoryLayer.L6_PINNED): float("inf"),
}

SOURCE_CONFIDENCE_WEIGHT = {
    SourceType.USER_CONFIRMED: 1.0,
    SourceType.USER_SAID: 0.92,
    SourceType.OBSERVED: 0.88,
    SourceType.SIMULATED: 0.86,
    SourceType.SUMMARY: 0.78,
    SourceType.AI_OPINION: 0.68,
    SourceType.PREDICTION: 0.62,
    SourceType.AI_INFERENCE: 0.55,
    SourceType.SYSTEM: 0.5,
}


def rehearsal_strength(record: MemoryRecord, cfg: ForgettingConfig) -> float:
    """Diminishing accessibility boost from retrieval; capped; never confidence."""
    if record.retrieval_count <= 0:
        return 1.0
    return min(cfg.max_rehearsal_strength, 1.0 + cfg.retrieval_boost * math.log1p(record.retrieval_count))


def effective_half_life_days(record: MemoryRecord, cfg: ForgettingConfig) -> float:
    layer_factor = LAYER_TAU_FACTOR.get(record.layer, 1.0)
    if math.isinf(layer_factor):
        return float("inf")
    imp = 0.55 + 1.65 * record.importance + 0.75 * record.emotional_salience
    conf = 0.75 + 0.45 * record.confidence
    base = cfg.half_life_days * layer_factor * imp * conf
    return max(0.05, base)


def exponential_retention(record: MemoryRecord, now: float, cfg: ForgettingConfig) -> float:
    if record.pinned:
        return 1.0
    tau = effective_half_life_days(record, cfg)
    if math.isinf(tau):
        return 1.0
    elapsed_days = record.age(now) / DAY_S
    return clamp(math.exp(-math.log(2.0) * elapsed_days / tau) * rehearsal_strength(record, cfg), 0.0, 1.0)


def power_law_retention(record: MemoryRecord, now: float, cfg: ForgettingConfig) -> float:
    if record.pinned:
        return 1.0
    tau = effective_half_life_days(record, cfg)
    if math.isinf(tau):
        return 1.0
    elapsed_days = record.age(now) / DAY_S
    # (1 + t / tau)^(-beta), normalized so t=0 -> 1
    val = (1.0 + elapsed_days / max(0.05, tau)) ** (-cfg.power_beta)
    return clamp(val * rehearsal_strength(record, cfg), 0.0, 1.0)


def importance_only_retention(record: MemoryRecord, now: float, cfg: ForgettingConfig) -> float:
    if record.pinned:
        return 1.0
    elapsed_days = record.age(now) / DAY_S
    tau = max(0.05, cfg.half_life_days * (0.35 + 2.6 * record.importance))
    return clamp(math.exp(-math.log(2.0) * elapsed_days / tau) * rehearsal_strength(record, cfg), 0.0, 1.0)


def emotion_only_retention(record: MemoryRecord, now: float, cfg: ForgettingConfig) -> float:
    if record.pinned:
        return 1.0
    elapsed_days = record.age(now) / DAY_S
    tau = max(0.05, cfg.half_life_days * (0.35 + 2.4 * record.emotional_salience))
    return clamp(math.exp(-math.log(2.0) * elapsed_days / tau) * rehearsal_strength(record, cfg), 0.0, 1.0)


def fixed_retention(record: MemoryRecord, now: float, cfg: ForgettingConfig) -> float:
    if record.pinned:
        return 1.0
    return 1.0 if record.age(now) <= cfg.fixed_ttl_days * DAY_S else 0.0


def hybrid_adaptive_retention(record: MemoryRecord, now: float, cfg: ForgettingConfig) -> float:
    """Proposed adaptive forgetting score in [0, 1].

    Combines power-law recency, importance, emotional salience, confidence,
    source reliability, rehearsal (bounded) and layer durability. Pinned = 1.
    """
    if record.pinned or record.layer == int(MemoryLayer.L6_PINNED):
        return 1.0
    rec = power_law_retention(record, now, cfg)
    imp = record.importance
    emo = record.emotional_salience
    conf = record.confidence * SOURCE_CONFIDENCE_WEIGHT.get(record.source, 0.5)
    layer = record.layer
    layer_bonus = {
        int(MemoryLayer.L0_OBSERVATION): 0.05,
        int(MemoryLayer.L1_WORKING): 0.10,
        int(MemoryLayer.L2_SESSION): 0.32,
        int(MemoryLayer.L3_DAILY_EPISODIC): 0.52,
        int(MemoryLayer.L4_LONG_TERM_EPISODIC): 0.72,
        int(MemoryLayer.L5_SEMANTIC): 0.88,
        int(MemoryLayer.L6_PINNED): 1.0,
    }.get(layer, 0.5)
    confirmed = 0.08 if record.user_confirmation else 0.0
    support = min(0.08, 0.02 * len(record.supporting_evidence))
    # A continuously decaying accessibility component; priority can fall below
    # threshold without physical deletion (archive only when layer<=L4).
    score = (0.34 * rec + 0.22 * imp + 0.16 * emo + 0.12 * conf
             + 0.16 * layer_bonus + confirmed + support)
    # Recent retrieval strengthens priority slightly (already reflected in rec
    # through rehearsal_strength but bound separately for clarity).
    if record.last_retrieved_at > record.timestamp:
        idle_days = max(0.0, now - record.last_retrieved_at) / DAY_S
        score += 0.04 * math.exp(-idle_days / 7.0)
    return clamp(score, 0.0, 1.0)


MODEL_FUNCS = {
    "fixed_ttl": fixed_retention,
    "exponential": exponential_retention,
    "power_law": power_law_retention,
    "importance": importance_only_retention,
    "emotion": emotion_only_retention,
    "hybrid_adaptive": hybrid_adaptive_retention,
}


def retention_score(record: MemoryRecord, now: float, model: str = "hybrid_adaptive",
                    cfg: ForgettingConfig | None = None) -> float:
    cfg = cfg or ForgettingConfig()
    if record.pinned:
        return 1.0
    if model in ("fixed", "fixed_ttl", "ttl"):
        return fixed_retention(record, now, cfg)
    fn = MODEL_FUNCS.get(model)
    if fn is None:
        raise ValueError(f"unknown forgetting model: {model}")
    return fn(record, now, cfg)


def should_archive(record: MemoryRecord, now: float, model: str = "hybrid_adaptive",
                   cfg: ForgettingConfig | None = None) -> bool:
    """Decide archival (cold storage), NEVER physical deletion of pinned records."""
    cfg = cfg or ForgettingConfig()
    if record.pinned or record.layer == int(MemoryLayer.L6_PINNED):
        return False
    if record.archived or record.forgotten or record.merged_into:
        return False
    age_days = record.age(now) / DAY_S
    layer = record.layer
    if layer <= int(MemoryLayer.L1_WORKING):
        return age_days > 0.02
    if layer == int(MemoryLayer.L2_SESSION):
        return age_days > cfg.session_ttl_days
    if model in ("fixed", "fixed_ttl", "ttl"):
        return age_days > cfg.fixed_ttl_days and layer <= int(MemoryLayer.L4_LONG_TERM_EPISODIC)
    if model == "fifo":
        return False  # FIFO is implemented by a capacity policy in benchmark/caller
    score = retention_score(record, now, model, cfg)
    if layer == int(MemoryLayer.L3_DAILY_EPISODIC):
        return score < max(cfg.archive_threshold, 0.22)
    if layer == int(MemoryLayer.L4_LONG_TERM_EPISODIC):
        return score < cfg.archive_threshold
    # L5 semantic memories are durable abstractions; only archive weakly
    # supported, unconfirmed, low-confidence gist when very low.
    if layer == int(MemoryLayer.L5_SEMANTIC):
        return (not record.user_confirmation and not record.supporting_evidence
                and score < cfg.archive_threshold * 0.55)
    return False


@dataclass(slots=True)
class ForgettingComparisonRow:
    model: str
    important_recall_30d: float
    important_recall_365d: float
    noise_retention_365d: float
    trivial_retention_365d: float
    archived_fraction_365d: float
    confidence_inflation: float


def benchmark_models(cfg: ForgettingConfig | None = None) -> list[ForgettingComparisonRow]:
    """Deterministic synthetic comparison of forgetting strategies (CPU-only).

    1,560 planted records: 300 important facts (confirmed/observed, high
    importance+emotion), 300 medium episodes, 900 trivial AI-inference noise and
    30 pinned records. Age spread: important recent (0-9 days old), medium 0-29
    days old, noise 30-89 days old. Capacity baselines (FIFO/LRU/LFU) keep the
    newest/most-recent/most-frequent 600 non-pinned rows; score-based models use
    fixed TTL / decay / adaptive archival. Pinned rows are always kept.
    Results are synthetic relative comparisons, not real user data.
    """
    cfg = cfg or ForgettingConfig()
    now0 = 1_700_000_000.0
    records: list[MemoryRecord] = []
    creation: dict[str, int] = {}
    last_access: dict[str, float] = {}
    seq = 0
    for i in range(300):
        mid = f"imp{i}"
        r = MemoryRecord(memory_id=mid, event_id=f"e-{mid}", timestamp=now0 - (i % 10) * DAY_S,
                         source=SourceType.USER_CONFIRMED if i % 2 == 0 else SourceType.OBSERVED,
                         confidence=0.95, emotional_salience=0.9, importance=0.92, novelty=0.6,
                         layer=int(MemoryLayer.L4_LONG_TERM_EPISODIC), text=f"important fact {i}",
                         user_confirmation=(i % 2 == 0), retrieval_count=i % 4)
        records.append(r); creation[mid] = seq; last_access[mid] = now0 + (300 - i) * DAY_S; seq += 1
    for i in range(300):
        mid = f"med{i}"
        r = MemoryRecord(memory_id=mid, event_id=f"e-{mid}", timestamp=now0 - (i % 30) * DAY_S,
                         source=SourceType.USER_SAID, confidence=0.75, emotional_salience=0.35,
                         importance=0.5, novelty=0.5, layer=int(MemoryLayer.L3_DAILY_EPISODIC),
                         text=f"medium episode {i}", retrieval_count=i % 2)
        records.append(r); creation[mid] = seq; last_access[mid] = now0 + (150 - i % 150) * DAY_S; seq += 1
    for i in range(900):
        mid = f"noise{i}"
        r = MemoryRecord(memory_id=mid, event_id=f"e-{mid}", timestamp=now0 - (30 + i % 60) * DAY_S,
                         source=SourceType.AI_INFERENCE, confidence=0.3, emotional_salience=0.05,
                         importance=0.1, novelty=0.2, layer=int(MemoryLayer.L3_DAILY_EPISODIC),
                         text=f"trivial inferred noise {i}", retrieval_count=i % 2)
        records.append(r); creation[mid] = seq; last_access[mid] = now0 + (60 - i % 60) * DAY_S; seq += 1
    for i in range(30):
        mid = f"pin{i}"
        r = MemoryRecord(memory_id=mid, event_id=f"e-{mid}", timestamp=now0,
                         source=SourceType.USER_SAID, confidence=1.0, emotional_salience=0.8,
                         importance=0.95, novelty=0.5, layer=int(MemoryLayer.L6_PINNED),
                         text=f"pinned memory {i}", pinned=True)
        records.append(r); creation[mid] = seq; last_access[mid] = now0 + 1000 * DAY_S; seq += 1

    important = [r for r in records if r.memory_id.startswith("imp")]
    medium = [r for r in records if r.memory_id.startswith("med")]
    noise = [r for r in records if r.memory_id.startswith("noise")]
    pinned_ids = {r.memory_id for r in records if r.pinned}
    cap = 600
    nonpinned = [r for r in records if not r.pinned]

    def capacity_keep(model: str) -> set[str]:
        if model == "fifo":
            keep = sorted(nonpinned, key=lambda r: creation[r.memory_id])[-cap:]
        elif model == "lru":
            keep = sorted(nonpinned, key=lambda r: last_access[r.memory_id])[-cap:]
        else:  # lfu
            keep = sorted(nonpinned,
                          key=lambda r: (r.retrieval_count, creation[r.memory_id]))[-cap:]
        return {r.memory_id for r in keep} | pinned_ids

    models = ["fixed_ttl", "exponential", "power_law", "importance", "emotion",
              "hybrid_adaptive", "fifo", "lru", "lfu"]
    rows: list[ForgettingComparisonRow] = []
    for model in models:
        keep = capacity_keep(model) if model in ("fifo", "lru", "lfu") else None

        def kept(r: MemoryRecord, day: int) -> bool:
            if r.pinned:
                return True
            if keep is not None:
                return r.memory_id in keep
            return not should_archive(r, now0 + day * DAY_S, model, cfg)

        ir30 = sum(1 for r in important if kept(r, 30)) / len(important)
        ir365 = sum(1 for r in important if kept(r, 365)) / len(important)
        nr365 = sum(1 for r in noise if kept(r, 365)) / len(noise)
        tr365 = sum(1 for r in medium if kept(r, 365)) / len(medium)
        archived = sum(1 for r in nonpinned if not kept(r, 365)) / len(nonpinned)
        rows.append(ForgettingComparisonRow(model, round(ir30, 4), round(ir365, 4),
                                            round(nr365, 4), round(tr365, 4), round(archived, 4), 0.0))
    return rows


def archived_check_inflation() -> dict[str, float]:
    """Self-recall must not increase confidence (only accessibility bounded)."""
    cfg = ForgettingConfig()
    now = 1_700_000_000.0
    r = MemoryRecord("m", "e", now, source=SourceType.AI_INFERENCE, confidence=0.4,
                     layer=int(MemoryLayer.L4_LONG_TERM_EPISODIC), text="inferred guess")
    before_conf = r.confidence
    before_ret = retention_score(r, now + 10 * DAY_S, "hybrid_adaptive", cfg)
    for _ in range(50):
        r.retrieval_count += 1
        r.last_retrieved_at = now + 10 * DAY_S
    after_conf = r.confidence
    after_ret = retention_score(r, now + 10 * DAY_S, "hybrid_adaptive", cfg)
    return {
        "confidence_before": before_conf, "confidence_after": after_conf,
        "confidence_delta": after_conf - before_conf,
        "retention_before": round(before_ret, 5), "retention_after": round(after_ret, 5),
        "retention_delta": round(after_ret - before_ret, 5),
        "rehearsal_strength": round(rehearsal_strength(r, cfg), 5),
    }
