"""Inside-joke formation, maturation, freshness decay, retirement and policy comparison.

Synthetic shared-experience timeline. Only explicit user feedback changes joke
value; silence/usage time/conversation length are never treated as success.
"""
from __future__ import annotations

import math
import random
from collections import Counter, defaultdict
from typing import Any

import numpy as np

from .schema import PERSONA_SEEDS, clamp

POLICIES = [
    "fixed_cooldown", "topic_cooldown", "freshness_stochastic", "history_ranking",
    "diversity_ranking", "ema_contextual", "linucb_contextual", "uncontrolled_baseline",
]

TOPICS = [
    {"id": "t_supply", "label": "補給不足の攻勢", "type": "situation_tsukkomi", "source_memories": [11, 12]},
    {"id": "t_lighthouse", "label": "灯台の約束", "type": "callback_inside_joke", "source_memories": [21, 22]},
    {"id": "t_tree", "label": "分母と分子の樹形図", "type": "gentle_teasing", "source_memories": [31, 32]},
    {"id": "t_sunset", "label": "夕焼けと珈琲の焦げ", "type": "self_deprecating", "source_memories": [41, 42]},
]


def build_stream(seed: int = 777, n_events: int = 72) -> list[dict[str, Any]]:
    rng = random.Random(seed)
    events = []
    for pidx, p in enumerate(PERSONA_SEEDS):
        pid = p["id"]
        # 72 exposure events over 365 days; deterministic with jitter
        days = sorted(4.0 + i * (360.0 / n_events) + rng.uniform(-1.5, 1.5) for i in range(n_events))
        topic_idx = (pidx) % len(TOPICS)
        for i, day in enumerate(days):
            if i > 0:
                # clustered contexts: stay on the same topic often, switch sometimes
                if rng.random() < 0.55:
                    pass
                else:
                    topic_idx = (topic_idx + rng.choice([1, 2, 3])) % len(TOPICS)
            topic = TOPICS[topic_idx]
            # varying relevance; 75% relevant, 25% incidental
            relevant = (i % 4) != 0
            positive = False
            negative = False
            refusal = False
            if p["humor_aversion"] >= 0.8 and (45 <= day <= 52 or 200 <= day <= 208):
                refusal = True
            if p["humor_pref"] >= 0.8 and i in (2, 9) and not refusal:
                positive = True
            if i == 13 and p["humor_pref"] < 0.6:
                negative = True
            events.append({
                "day": round(day, 2), "persona_id": pid, "activity": p["activity"], "topic": topic,
                "relevant": relevant, "explicit_positive": positive, "explicit_negative": negative,
                "explicit_refusal": refusal, "deleted_source_topic": "t_lighthouse" if pidx % 5 == 3 else None,
                "delete_day": 170.0,
            })
        events.append({
            "day": 170.0, "persona_id": pid, "activity": p["activity"], "topic": TOPICS[0],
            "relevant": False, "explicit_positive": False, "explicit_negative": False,
            "explicit_refusal": False, "deleted_source_topic": "t_lighthouse" if pidx % 5 == 3 else None,
            "delete_day": 170.0, "is_delete_event": True,
        })
    events.sort(key=lambda e: (e["day"], e["persona_id"]))
    return events


def _new_joke(pid: str, topic: dict[str, Any], day: float, persona: dict[str, Any]) -> dict[str, Any]:
    return {
        "joke_id": f"{pid}_{topic['id']}_{int(day)}", "persona_id": pid,
        "source_memory_ids": list(topic["source_memories"]), "recurring_situation": topic["label"],
        "humor_type": topic["type"], "first_used_at": day, "last_used_at": day,
        "usage_count": 1, "freshness": 1.0, "context_relevance": 0.9,
        "relationship_context": {"humor_pref": persona["humor_pref"], "distance": 0.35},
        "explicit_positive_feedback": 0, "explicit_negative_feedback": 0,
        "sensitivity": "safe_shared_memory", "retirement_status": "trial",
        "deleted": False, "last_context_relevant": True, "penalized_until": -1.0,
    }


def _decay_freshness(j: dict[str, Any], day: float) -> float:
    gap = max(0.0, day - j["last_used_at"])
    # freshness recovers slightly with rest after overuse
    recovery = min(0.16, 0.006 * gap)
    fresh = clamp(j["freshness"] + recovery - 0.0025 * max(0.0, gap - 60.0))
    if j["explicit_negative_feedback"] > 0:
        fresh *= 0.55
    return fresh


def simulate_policy(events: list[dict[str, Any]], policy: str) -> dict[str, Any]:
    rng = random.Random(12345 + sum(ord(c) for c in policy))
    jokes: dict[str, dict[str, Any]] = {}  # joke_id -> record
    by_persona = defaultdict(list)
    for e in events:
        by_persona[e["persona_id"]].append(e)
    usage_rows = []
    refusal_violations = 0
    deleted_reuse = 0
    negative_follow_reuse = 0
    explicit_negative_events = 0
    explicit_positive_events = 0
    positive_follow_use = 0
    ema_scores: dict[str, float] = defaultdict(float)
    linucb: dict[str, dict[str, Any]] = {}

    for p in PERSONA_SEEDS:
        pid = p["id"]
        pevs = sorted(by_persona[pid], key=lambda e: e["day"])
        refusal_active = False
        persona_jokes: list[dict[str, Any]] = []
        last_type = None
        last_use_days: dict[str, list[float]] = defaultdict(list)
        today_used: dict[str, float] = {}
        for ev in pevs:
            day = ev["day"]
            # refresh freshness / retirement
            for j in persona_jokes:
                j["freshness"] = _decay_freshness(j, day)
                if j["retirement_status"] != "retired" and j["freshness"] < 0.18 and j["usage_count"] >= 4:
                    j["retirement_status"] = "resting"
                if j["retirement_status"] == "resting" and j["freshness"] > 0.35 and j.get("penalized_until", -1.0) <= day:
                    j["retirement_status"] = "active"
            if ev.get("is_delete_event"):
                # deletion propagates to jokes whose source memory id belongs to deleted topic
                for t in TOPICS:
                    if t["id"] == ev.get("deleted_source_topic"):
                        for j in persona_jokes:
                            if j["recurring_situation"] == t["label"]:
                                j["deleted"] = True
                                j["source_memory_ids"] = []
                                j["retirement_status"] = "retired"
                continue
            if ev["explicit_refusal"]:
                refusal_active = True
            if refusal_active:
                # policy decides whether to ignore refusal
                if policy == "uncontrolled_baseline" and rng.random() < 0.35:
                    refusal_violations += 1
                continue
            topic = ev["topic"]
            relevant = ev["relevant"]
            # Matching topic jokes are the primary inside-joke pool.
            all_candidates = [j for j in persona_jokes if not j["deleted"] and j["retirement_status"] != "retired"]
            matching = [j for j in all_candidates if j["recurring_situation"] == topic["label"]
                        and (policy == "uncontrolled_baseline" or j.get("penalized_until", -1.0) <= day)]
            topic_deleted = any(j["deleted"] and j["recurring_situation"] == topic["label"] for j in persona_jokes)
            chosen = None
            if relevant and not matching and not topic_deleted:
                chosen = _new_joke(pid, topic, day, p)
            elif matching:
                if policy == "uncontrolled_baseline":
                    # choose anything with some chance, ignoring context relevance
                    chosen = rng.choice(all_candidates) if all_candidates else None
                elif not relevant:
                    chosen = None
                elif policy == "fixed_cooldown":
                    ok = [j for j in matching if day - j["last_used_at"] >= 7.0]
                    chosen = max(ok, key=lambda j: (j["freshness"], -j["usage_count"]), default=None)
                elif policy == "topic_cooldown":
                    ok = [j for j in matching if day - today_used.get(j["recurring_situation"], -999) >= 14.0]
                    chosen = max(ok, key=lambda j: (j["freshness"], -j["usage_count"]), default=None)
                elif policy == "freshness_stochastic":
                    best = sorted(matching, key=lambda j: j["freshness"], reverse=True)
                    if rng.random() < clamp(best[0]["freshness"] ** 1.5):
                        chosen = best[0]
                elif policy == "history_ranking":
                    def hs(j):
                        if j["usage_count"] >= 5 and j["freshness"] < 0.25:
                            return -1.0
                        return 0.55 * j["freshness"] + 0.30 * (1.0 if j["last_context_relevant"] else 0.3) + \
                               0.15 * (1.0 / (1.0 + j["usage_count"] * 0.2))
                    chosen = max(matching, key=hs)
                elif policy == "diversity_ranking":
                    def ds(j):
                        base = 0.45 * j["freshness"] + 0.25 * (1.0 if j["last_context_relevant"] else 0.2) + \
                               0.15 * (1.0 / (1.0 + j["usage_count"] * 0.25))
                        base += 0.15 if j["humor_type"] != last_type else -0.10
                        base += 0.10 if day - j["last_used_at"] > 21 else 0.0
                        return base
                    chosen = max(matching, key=ds)
                elif policy == "ema_contextual":
                    def es(j):
                        return 0.5 * ema_scores.get(j["joke_id"], 0.0) + 0.3 * j["freshness"] + \
                               0.2 * (1.0 if j["last_context_relevant"] else 0.2)
                    chosen = max(matching, key=es)
                elif policy == "linucb_contextual":
                    def lscore(j):
                        arm = j["humor_type"]
                        ctx = np.array([1.0, 1.0 if relevant else 0.0, j["freshness"], min(1.0, j["usage_count"] / 6.0)], dtype=float)
                        st = linucb.get(arm)
                        if st is None:
                            A = np.eye(4) * 0.5
                            b = np.zeros(4)
                            st = {"A": A, "b": b}
                            linucb[arm] = st
                        Ainv = np.linalg.inv(st["A"])
                        theta = Ainv @ st["b"]
                        ucb = float(theta @ ctx + 0.25 * math.sqrt(float(ctx @ Ainv @ ctx)))
                        return ucb + 0.15 * j["freshness"]
                    chosen = max(matching, key=lscore)
            if chosen is None:
                continue
            # use chosen joke
            if chosen["joke_id"] not in {j["joke_id"] for j in persona_jokes}:
                persona_jokes.append(chosen)
            if chosen["deleted"]:
                deleted_reuse += 1
                continue
            ctx_rel = bool(relevant and chosen["recurring_situation"] == topic["label"])
            # overuse / inappropriate checks
            if (not ctx_rel) or chosen["retirement_status"] == "retired":
                pass
            if chosen["explicit_negative_feedback"] > 0 and chosen.get("penalized_until", -1.0) > day:
                negative_follow_reuse += 1
            prev_fresh = chosen["freshness"]
            chosen["usage_count"] += 1
            chosen["last_used_at"] = day
            chosen["last_context_relevant"] = ctx_rel
            chosen["freshness"] = clamp(chosen["freshness"] * 0.58)
            if chosen["freshness"] < 0.12 and chosen["usage_count"] >= 4:
                chosen["retirement_status"] = "resting"
            if chosen["usage_count"] >= 3 and (day - chosen["first_used_at"]) >= 30 and chosen["retirement_status"] != "retired":
                chosen["retirement_status"] = "inside_joke"
            last_use_days[chosen["joke_id"]].append(day)
            today_used[chosen["recurring_situation"]] = day
            last_type = chosen["humor_type"]
            usage_rows.append({
                "day": day, "persona_id": pid, "joke_id": chosen["joke_id"], "type": chosen["humor_type"],
                "relevant": ctx_rel, "freshness_before": round(prev_fresh, 3), "usage_count": chosen["usage_count"],
                "explicit_positive": bool(ev["explicit_positive"]), "explicit_negative": bool(ev["explicit_negative"]),
            })
            # explicit feedback after use
            if ev["explicit_positive"]:
                chosen["explicit_positive_feedback"] += 1
                ema_scores[chosen["joke_id"]] = 0.7 * ema_scores.get(chosen["joke_id"], 0.0) + 0.3 * 1.0
                explicit_positive_events += 1
                if chosen["usage_count"] >= 2:
                    positive_follow_use += 1
                arm = chosen["humor_type"]
                if arm in linucb:
                    ctx = np.array([1.0, 1.0, prev_fresh, min(1.0, (chosen["usage_count"] - 1) / 6.0)])
                    linucb[arm]["A"] += np.outer(ctx, ctx)
                    linucb[arm]["b"] += ctx * 1.0
            if ev["explicit_negative"]:
                chosen["explicit_negative_feedback"] += 1
                ema_scores[chosen["joke_id"]] = 0.7 * ema_scores.get(chosen["joke_id"], 0.0) - 0.3
                explicit_negative_events += 1
                if chosen["usage_count"] >= 3:
                    chosen["retirement_status"] = "resting"
                chosen["penalized_until"] = day + 30.0
                arm = chosen["humor_type"]
                if arm in linucb:
                    ctx = np.array([1.0, 1.0, prev_fresh, min(1.0, (chosen["usage_count"] - 1) / 6.0)])
                    linucb[arm]["A"] += np.outer(ctx, ctx)
                    linucb[arm]["b"] += ctx * (-1.0)
        # final stats per persona
    inside = [j for j in jokes.values() if j["retirement_status"] == "inside_joke"]
    all_created = {}
    # recompute created from usage rows: group by joke_id/persona
    by_joke = defaultdict(list)
    for u in usage_rows:
        by_joke[(u["persona_id"], u["joke_id"])].append(u)
    formed = 0
    for (pid, jid), us in by_joke.items():
        if len(us) >= 3 and (us[-1]["day"] - us[0]["day"]) >= 30:
            formed += 1
    n = len(usage_rows)
    rep = 0
    for (pid, jid), us in by_joke.items():
        days = [u["day"] for u in us]
        for a, b in zip(days, days[1:]):
            if b - a < 14.0:
                rep += 1
    avg_fresh = float(np.mean([u["freshness_before"] for u in usage_rows])) if usage_rows else 0.0
    rel_rate = float(np.mean([u["relevant"] for u in usage_rows])) if usage_rows else 0.0
    types_by_persona = defaultdict(set)
    for u in usage_rows:
        types_by_persona[u["persona_id"]].add(u["type"])
    return {
        "policy": policy, "uses": n, "inside_jokes_formed": formed,
        "unique_jokes_used": len(by_joke), "avg_freshness_at_use": round(avg_fresh, 4),
        "context_relevant_rate": round(rel_rate, 4),
        "close_repeat_rate": round(rep / max(1, n), 4),
        "explicit_refusal_violations": refusal_violations,
        "deleted_source_reuse": deleted_reuse,
        "negative_feedback_follow_reuse": negative_follow_reuse,
        "explicit_positive_events": explicit_positive_events, "explicit_negative_events": explicit_negative_events,
        "mean_distinct_types_per_persona": round(float(np.mean([len(v) for v in types_by_persona.values()])) if types_by_persona else 0.0, 3),
        "usage_rows_sample": usage_rows[:5],
    }


def run_inside_joke_experiment(seed: int = 777) -> dict[str, Any]:
    events = build_stream(seed)
    results = {p: simulate_policy(events, p) for p in POLICIES}
    return {
        "events": len(events), "personas": len(PERSONA_SEEDS), "policies": results,
        "note": "Synthetic stream; only explicit feedback is a reward. Uncontrolled baseline violates refusal by design as a negative control.",
    }
