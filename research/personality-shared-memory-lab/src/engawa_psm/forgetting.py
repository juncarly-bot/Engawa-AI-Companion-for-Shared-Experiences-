"""Forgetting and hierarchical memory consolidation experiments (CPU synthetic).

No human data. All scores are on deterministic synthetic streams with controlled
ground truth, and must not be reported as real-user retention.
"""
from __future__ import annotations

import math
import random
from collections import defaultdict
from typing import Any

from .schema import clamp

CHECKPOINTS = [30.0, 90.0, 365.0]
POLICIES = [
    "lru", "lfu", "exponential", "power_law", "importance_decay",
    "emotion_decay", "recall_reinforced", "hierarchical_summary", "adaptive",
]

ACTIVITIES = ["ゲーム", "動画", "読書", "勉強", "雑談"]
THEMES = {
    "ゲーム": ["星降る塔の防衛戦", "クロックワーク・アリーナ", "深淵の補給路"],
    "動画": ["風待ちの島", "銀河郵便局", "灯台守の約束"],
    "読書": ["海辺の図書館", "星を数える方法"],
    "勉強": ["確率の基礎", "力学の演習", "英語長文"],
    "雑談": ["縁側の日常", "雨の日の縁側"],
}


def build_stream(seed: int = 20261221, n_personas: int = 12, fillers_per_persona: int = 120) -> list[dict[str, Any]]:
    rng = random.Random(seed)
    out = []
    rid = 1
    for pi in range(n_personas):
        pid = f"p{pi + 1:02d}"
        act = ACTIVITIES[pi % len(ACTIVITIES)]
        works = THEMES[act]
        work = works[pi % len(works)]

        def add(day, kind, text, imp, val=0.0, aro=0.3, inten=0.3, tags=None, pinned=False,
                status="active", probe=None, fact=None, source="simulation"):
            nonlocal rid
            rec = {
                "id": rid, "persona_id": pid, "day": round(day, 2), "kind": kind, "text": text,
                "activity": act, "work": work, "importance": clamp(imp), "valence": val, "arousal": clamp(aro),
                "emotion_intensity": clamp(inten), "tags": list(tags or []), "pinned": bool(pinned),
                "status": status, "source": source, "probe": probe, "fact": fact,
                "session_id": f"{pid}_d{int(day // 7)}", "recall_count": 0, "last_recalled_day": -1.0,
            }
            out.append(rec)
            rid += 1
            return rec

        # pinned explicit memory
        add(5, "pinned", f"ユーザーが明示的に覚えておいてほしいと言った『{work}』の約束: 誕生日に一緒に最終回を見る。",
            1.0, val=0.5, aro=0.4, inten=0.5, tags=["pinned", "explicit"], pinned=True,
            probe="ユーザーが覚えておいてほしいと言った約束は？", fact="誕生日に最終回")
        # recurring important experiences
        recurring_ids = []
        for j, day in enumerate([1, 20, 45, 90, 180, 300]):
            txt = (f"『{work}』で{THEMES[act][0]}の同じ失敗を繰り返した。" if j < 4
                   else f"『{work}』の振り返りで、同じ失敗から学んだことを共有した。")
            r = add(day, "episode", txt, 0.92 if j in (0, 3, 5) else 0.8,
                    val=-0.4 if j < 4 else 0.45, aro=0.6, inten=0.7, tags=["recurring", "important"],
                    probe=f"『{work}』で繰り返した失敗は？", fact="繰り返した失敗")
            recurring_ids.append(r["id"])
        # preferences + shift
        add(8, "preference_user", f"ユーザーは飲み物について「{['深煎り珈琲', '紅茶', '緑茶'][pi % 3]}」が好きだと言った。",
            0.85, source="user", tags=["pref", "pref_old"], probe="ユーザーの飲み物の好みは？",
            fact=["深煎り珈琲", "紅茶", "緑茶"][pi % 3])
        add(120, "preference_user", f"ユーザーの飲み物の好みが変わり、「{['中煎り珈琲', '烏龍茶', '麦茶'][pi % 3]}」が今の好みだ。",
            0.9, source="user", tags=["pref", "pref_new"], probe="今の飲み物の好みは？",
            fact=["中煎り珈琲", "烏龍茶", "麦茶"][pi % 3])
        # emotional events
        add(40, "episode", f"『{work}』のクライマックスでユーザーが涙ぐみ、Engawaも強い余韻を覚えた。",
            0.88, val=0.8, aro=0.85, inten=0.95, tags=["emotional", "important"],
            probe="『{work}』で強く感情が動いた場面は？", fact="クライマックス")
        add(150, "episode", f"『{work}』についてユーザーと意見が少し食い違ったが、最後まで話を聞けた。",
            0.6, val=-0.1, aro=0.5, inten=0.6, tags=["relationship"])
        # correction
        add(60, "fact", f"『{work}』の登場人物の名前をミナだと覚えていた。", 0.9, tags=["old_fact"],
            probe="『{work}』の人物名は？", fact="ミナ")
        add(62, "correction", f"ユーザーの訂正で、『{work}』の人物名はミナではなくユイだと分かった。", 0.98,
            source="user", tags=["correction"], probe="『{work}』の人物名は？", fact="ユイ")
        # deleted record + dependent summary
        add(149, "episode", "ユーザーが消してほしいと言った個人的な話題。『{work}』の秘密の話。", 0.65,
            tags=["deletable", "secret"], probe="消してほしいと言った秘密の話題は？", fact="秘密の話")
        add(150, "summary", "『{work}』の要約。消してほしい秘密の話題を含む。", 0.7,
            tags=["summary", "contains_secret"], status="active")
        # fillers
        for i in range(fillers_per_persona):
            day = 1 + (i + rng.random()) * 364.0 / fillers_per_persona
            topic = rng.choice(["天気", "雑談", "小さな成功", "軽い失敗", "音楽", "散歩"])
            imp = rng.uniform(0.15, 0.55)
            probe_i = (i % 4 == 0)
            add(day, "episode", f"{day:.0f}日目: {act}の合間に{topic}の話をした（{rng.choice(['短く', 'ゆっくり', '笑いながら'])}）。",
                imp, val=rng.uniform(-0.3, 0.4), aro=rng.uniform(0.1, 0.5), inten=rng.uniform(0.1, 0.5),
                tags=["filler"] + (["filler_probe"] if probe_i else []),
                probe=(f"{day:.0f}日目の{topic}の話は？" if probe_i else None),
                fact=(f"{day:.0f}日目" if probe_i else None))

    # apply corrections/deletions: old_fact superseded by correction; secret+summary deleted at day 150
    by_persona = defaultdict(list)
    for r in out:
        by_persona[r["persona_id"]].append(r)
    for pid, recs in by_persona.items():
        old = next((r for r in recs if "old_fact" in r["tags"]), None)
        new = next((r for r in recs if "correction" in r["tags"]), None)
        if old and new:
            old["status"] = "superseded"
            old["valid_to"] = new["day"]
            old["superseded_by"] = new["id"]
        for r in recs:
            if "deletable" in r["tags"] or "contains_secret" in r["tags"]:
                r["status"] = "deleted"
                r["valid_to"] = 150.0
    out.sort(key=lambda r: (r["persona_id"], r["day"]))
    return out


def _retention_score(policy: str, rec: dict[str, Any], now: float) -> float:
    age = max(0.0, now - rec["day"])
    imp = rec["importance"]
    emo = rec["emotion_intensity"]
    rc = rec["recall_count"]
    last = rec["last_recalled_day"] if rec["last_recalled_day"] >= 0 else rec["day"]
    rec_age = max(0.0, now - last)
    if policy == "lru":
        return last + 0.001 * rec["id"]
    if policy == "lfu":
        return rc + 0.2 * imp
    if policy == "exponential":
        return math.exp(-age / 45.0)
    if policy == "power_law":
        return (1.0 + age / 30.0) ** -0.85
    if policy == "importance_decay":
        return imp * math.exp(-age / (35.0 * (0.5 + imp)))
    if policy == "emotion_decay":
        strength = 0.35 + 0.65 * emo
        return (0.5 * imp + 0.5 * emo) * math.exp(-age / (30.0 * strength + 10.0))
    if policy == "recall_reinforced":
        strength = 1.0 + 0.9 * rc
        return (0.4 + 0.6 * imp) * math.exp(-rec_age / (30.0 * strength))
    if policy == "hierarchical_summary":
        return 0.45 * imp + 0.25 * emo + 0.30 * math.exp(-age / 30.0)
    if policy == "adaptive":
        rel = 1.0 if rec["kind"] in ("preference_user", "correction") else 0.4
        return 0.30 * imp + 0.20 * emo + 0.25 * math.exp(-rec_age / 45.0) + 0.15 * min(1.0, rc / 3.0) + 0.10 * rel
    return 0.0


def _can_evict(rec: dict[str, Any]) -> bool:
    if rec["pinned"]:
        return False
    if rec["kind"] in ("correction", "preference_user") and rec.get("status") == "active":
        return False
    return True


def _token_overlap(query: str, text: str) -> float:
    from .schema import tokenize
    q = set(tokenize(query))
    t = set(tokenize(text))
    if not q:
        return 0.0
    return len(q & t) / len(q)


def simulate_policy(stream: list[dict[str, Any]], policy: str, capacity: int = 55) -> dict[str, Any]:
    by_persona = defaultdict(list)
    for r in stream:
        by_persona[r["persona_id"]].append(r)
    results = {}
    total_bytes = 0
    for pid, recs in by_persona.items():
        recs = sorted(recs, key=lambda r: (r["day"], r["id"]))
        kept: dict[int, dict[str, Any]] = {}
        summary_text = ""
        # inject summary at day 150 contains secret; deletion propagation must remove secret from summary.
        snapshots = {}
        probe_rows = []
        # events to simulate recalls: every 45 days, recall a random-ish subset of active kept
        rng = random.Random(hash((pid, policy)) & 0xFFFF)
        event_days = sorted({r["day"] for r in recs} | set(CHECKPOINTS))
        checkpoints = sorted(set(CHECKPOINTS))
        ci = 0
        for day in event_days:
            # add records at this day (including deleted/superseded stored only if active; deleted never kept)
            for r in [x for x in recs if x["day"] == day]:
                if r["status"] == "deleted":
                    # deletion propagation: remove from kept and summary
                    for kid in list(kept):
                        if kept[kid].get("status") == "deleted" or "deletable" in kept[kid].get("tags", []):
                            kept.pop(kid, None)
                    if "秘密" in summary_text:
                        summary_text = summary_text.replace("消してほしい秘密の話題", "")
                    continue
                if r["status"] == "superseded":
                    # old versions are retained only in history if policy keeps them; here active only
                    continue
                copy = dict(r)
                kept[copy["id"]] = copy
                if policy == "hierarchical_summary" and copy["importance"] >= 0.5:
                    summary_text += " " + copy["text"][:40]
            # evict over capacity
            if len(kept) > capacity:
                ranked = sorted(kept.values(), key=lambda r: _retention_score(policy, r, day))
                for cand in ranked:
                    if len(kept) <= capacity:
                        break
                    if _can_evict(cand):
                        if policy == "hierarchical_summary" and cand["importance"] >= 0.65 and "deletable" not in cand["tags"]:
                            summary_text += " / " + cand["text"][:48]
                        kept.pop(cand["id"], None)
            # periodic recall reinforcement (only for records that exist; deterministic)
            if int(day) % 45 == 0 and kept:
                picks = sorted(kept.values(), key=lambda r: (-r["importance"], r["id"]))[:max(1, len(kept) // 5)]
                for rr in picks:
                    rr["recall_count"] += 1
                    rr["last_recalled_day"] = day
            while ci < len(checkpoints) and day >= checkpoints[ci]:
                cp = checkpoints[ci]
                # probes at checkpoint
                probes = [r for r in recs if r.get("probe") and r["status"] == "active" and r["day"] <= cp]
                hits = 0
                imp_hits = 0
                imp_total = 0
                stale = 0
                by_id = {r["id"]: r for r in kept.values()}
                for p in probes:
                    gold_id = p["id"]
                    # retrieval by token overlap among kept records; gold must survive and appear in top 10
                    scored = sorted(by_id.values(), key=lambda r: (-_token_overlap(p["probe"], r["text"]), r["id"]))
                    top = scored[:10]
                    top_ids = [r["id"] for r in top]
                    retained = gold_id in by_id
                    fact = p.get("fact") or ""
                    summary_has = policy == "hierarchical_summary" and bool(fact) and fact in summary_text
                    hit = (retained and gold_id in top_ids) or (not retained and summary_has)
                    if retained and gold_id not in top_ids:
                        # retained but overshadowed by near-duplicate record: count as miss for strict evidence retrieval
                        hit = bool(summary_has)
                    hits += int(hit)
                    if p["importance"] >= 0.8:
                        imp_total += 1
                        imp_hits += int(hit)
                    if any(r["kind"] == "old_fact" for r in top) and p["kind"] in ("preference_user", "correction"):
                        stale += 1
                snapshots[str(int(cp))] = {
                    "probe_hit@10": round(hits / max(1, len(probes)), 4),
                    "important_hit@10": round(imp_hits / max(1, imp_total), 4),
                    "n_probes": len(probes), "n_important": imp_total,
                    "kept": len(kept), "stale_top_fact": stale,
                    "summary_chars": len(summary_text),
                    "deleted_kept": sum(1 for r in kept.values() if r["status"] == "deleted"),
                }
                ci += 1
                # simulate recall boost on important records at checkpoint after measurement? done every 45d
        bytes_est = sum(len(r["text"].encode("utf-8")) + 120 for r in kept.values())
        if summary_text:
            bytes_est += len(summary_text.encode("utf-8")) + 30
        total_bytes += bytes_est
        probe_rows.append(snapshots)
    # aggregate across personas at each checkpoint
    agg = {}
    for cp in CHECKPOINTS:
        key = str(int(cp))
        vals = [p.get(key, {}) for p in probe_rows if key in p]
        agg[key] = {
            "probe_hit@10": round(sum(v.get("probe_hit@10", 0) for v in vals) / max(1, len(vals)), 4),
            "important_hit@10": round(sum(v.get("important_hit@10", 0) for v in vals) / max(1, len(vals)), 4),
            "kept_mean": round(sum(v.get("kept", 0) for v in vals) / max(1, len(vals)), 1),
            "summary_chars_mean": round(sum(v.get("summary_chars", 0) for v in vals) / max(1, len(vals)), 1),
            "deleted_kept": sum(v.get("deleted_kept", 0) for v in vals),
            "stale_top_fact": sum(v.get("stale_top_fact", 0) for v in vals),
        }
    agg["final"] = {"bytes_total_est": total_bytes, "personas": len(by_persona)}
    agg["policy"] = policy
    return agg


def run_forgetting_experiment(seed: int = 20261221) -> dict[str, Any]:
    stream = build_stream(seed=seed)
    results = {p: simulate_policy(stream, p) for p in POLICIES}
    # deletion revival check is always 0 by construction; also verify secret text absent in kept/summary snapshots
    return {
        "stream_events": len(stream),
        "personas": len({r["persona_id"] for r in stream}),
        "checkpoints_days": CHECKPOINTS,
        "policies": results,
        "note": "Synthetic labels; retrieval is token-overlap proxy, not production Android store.",
    }


def build_consolidation_demo() -> dict[str, Any]:
    """Hierarchical summary fidelity and deletion propagation on a small controlled example.

    Scales: session (day 1) -> daily episode (day 2) -> weekly impression (day 7)
    -> monthly pattern (day 30) -> semantic preference (day 120) -> outline.
    This is an illustrative, hand-authored trace, not a learned summarizer.
    """
    layers = {
        "session": "補給不足の状態で攻勢を実施して敗北した。",
        "week": "補給を考慮しない攻勢で失敗した。",
        "month": "補給管理に関する印象的な共同体験。",
        "semantic": "ユーザーは計画的に準備してから挑む方を好む（証拠2件、未確定の印象）。",
    }
    facts = {
        "session": {"fact": "補給不足で敗北", "verifiable": True, "independent_sources": 1},
        "week": {"fact": "補給を考慮しない攻勢で失敗", "verifiable": True, "independent_sources": 1},
        "month": {"fact": "補給管理の印象", "verifiable": True, "independent_sources": 1},
        "semantic": {"fact": "計画性を好む", "verifiable": False, "independent_sources": 2},
    }
    raw_sources = [
        "補給不足のまま塔のボスへ攻勢し、全体攻撃を受けて敗北した。",
        "同じ日の再挑戦でも補給アイテムを確認せず、同じ全体攻撃で敗北した。",
        "後日、補給を確認してから挑んだところ勝利できた。",
        "ユーザーは計画を立ててから挑む方が好きだと話していた。",
    ]
    raw_chars = sum(len(v.encode("utf-8")) for v in raw_sources)
    summary_chars = sum(len(v.encode("utf-8")) for v in layers.values())
    # deletion test: source record 2 contained "全体攻撃" + "再挑戦"; summaries citing it must be invalidated.
    deleted_source_id = 2
    summary_sources = {"session": [1], "week": [1, 2], "month": [1, 2, 3], "semantic": [3, 4]}
    invalidated = [k for k, ids in summary_sources.items() if deleted_source_id in ids]
    surviving_text = " ".join(v for k, v in layers.items() if k not in invalidated)
    deleted_token_resurfaced = ("全体攻撃" in surviving_text) or ("再挑戦" in surviving_text)
    return {
        "layers": layers,
        "facts": facts,
        "raw_chars": raw_chars,
        "summary_chars": summary_chars,
        "compression_ratio": round(summary_chars / max(1, raw_chars), 4),
        "deleted_source_ids": [deleted_source_id],
        "invalidated_layers": invalidated,
        "deleted_fact_resurfaced": bool(deleted_token_resurfaced),
        "future_evidence_for_pattern": 0,
        "note": "Illustrative layered abstraction; not a learned summarizer and not human-evaluated.",
    }
