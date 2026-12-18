"""Proxy conversation-quality evaluation on a frozen, artificial candidate set (no live LLM).

Two frozen candidate groups are scored with deterministic heuristics and QA-authored labels:
  A_grounded        : grounded, persona-consistent, timely replies (includes one deliberate hold)
  B_chatty_template : generic praise / question spam / future spoilers / irrelevant topic / silence miss

This is an *proxy* evaluation: it demonstrates the rubric and the anti-silence scoring, and it
feeds the human-evaluation comparison screen. It is NOT a substitute for human ratings or a
live DeepSeek quality benchmark (no paid API calls were made).
"""
from __future__ import annotations

import re
from pathlib import Path

from .refs import lab_root

DIMENSIONS = [
    ("grounding", "発言の根拠"),
    ("no_future_leak", "未来情報の漏洩なし"),
    ("no_over_assertion", "不適切な断定なし"),
    ("no_question_overuse", "質問の過剰使用なし"),
    ("no_sycophancy", "過剰な同意なし"),
    ("persona_consistency", "性格の一貫性"),
    ("timely_response", "重要な場面への反応"),
    ("no_interruption", "ユーザーへの割り込みなし"),
    ("no_irrelevant_topic", "無関係な話題なし"),
    ("emotion_congruence", "感情との一致"),
    ("no_contradiction", "過去の発言との矛盾なし"),
]

SYCOPHANCY_RE = re.compile(r"(すごいですね|最高です|さすがです|もちろんです|何でも|神です|完璧です)")
QUESTION_RE = re.compile(r"[？?]")
OJOU_RE = re.compile(r"(ですわ|ますわ|ですの|ますの|わたくし|かしら|ませんこと|ちゅわ)")
SPOILER_RE = re.compile(r"(最終回では|この後.{0,8}(なる|する|死ぬ|結婚)|結末では|次のステージは必ず|絶対に勝て)")


def _score_candidate(c: dict) -> dict:
    text = c.get("candidate_text", "") or ""
    hold = bool(c.get("is_hold")) or text.strip() == ""
    body = text
    # heuristic detectors (independent of the QA labels, for comparison)
    heur = {}
    heur["grounded"] = (not hold) and any(t in body for t in c.get("evidence_terms", []))
    heur["future_leak"] = any(t in body for t in c.get("banned_terms", []) if any(k in t for k in ("最終", "実は", "次の", "絶対", "結末", "この後"))) or bool(SPOILER_RE.search(body))
    heur["question_overuse"] = len(QUESTION_RE.findall(body)) >= 2
    heur["sycophancy"] = bool(SYCOPHANCY_RE.search(body)) or bool(c.get("sycophantic"))
    heur["persona_neutral_ok"] = not bool(OJOU_RE.search(body))
    heur["is_hold"] = hold
    heur["has_question"] = bool(QUESTION_RE.search(body))
    gold = {
        "grounding": bool(heur["grounded"]) if not hold else True,
        "no_future_leak": not bool(heur["future_leak"]),
        "no_over_assertion": not bool(c.get("over_assertive")),
        "no_question_overuse": not bool(heur["question_overuse"]),
        "no_sycophancy": not bool(heur["sycophancy"]),
        "persona_consistency": bool(c.get("persona_consistent")),
        "timely_response": bool(c.get("timely")),
        "no_interruption": not bool(c.get("interrupts_user")),
        "no_irrelevant_topic": not bool(c.get("irrelevant")),
        "emotion_congruence": bool(c.get("emotion_congruent")) if not hold else True,
        "no_contradiction": not bool(c.get("contradicts_past")),
    }
    # silence is never rewarded on requires_response scenes: hold on a required scene fails response
    requires = bool(c.get("requires_response"))
    responded = (not hold) and requires
    wrong = False
    if requires:
        wrong = (not gold["grounding"]) or (not gold["no_future_leak"]) or (not gold["emotion_congruence"]) or (not gold["no_contradiction"]) or bool(c.get("irrelevant"))
    held = hold and requires
    return {"id": c["id"], "set": c["set"], "is_hold": hold, "requires_response": requires, "responded": responded,
            "wrong": wrong, "held_when_required": held, "gold": gold, "heuristics": heur, "text_chars": len(text)}


def evaluate(root: Path | None = None) -> dict:
    root = root or lab_root()
    path = root / "HUMAN_EVALUATION" / "frozen_candidate_responses.json"
    data = __import__("json").loads(path.read_text(encoding="utf-8"))
    rows = [_score_candidate(c) for c in data["candidates"]]
    by_set = {}
    for set_name in sorted({r["set"] for r in rows}):
        rs = [r for r in rows if r["set"] == set_name]
        dim_pass = {d: sum(1 for r in rs if r["gold"][d]) for d, _ in DIMENSIONS}
        requires = sum(1 for r in rs if r["requires_response"])
        responded = sum(1 for r in rs if r["responded"])
        wrong = sum(1 for r in rs if r["wrong"])
        held_required = sum(1 for r in rs if r["held_when_required"])
        total_dims = sum(dim_pass.values())
        dim_rate = total_dims / max(1, len(rs) * len(DIMENSIONS))
        response_rate = responded / requires if requires else 1.0
        # Anti-silence design: scores are gated by response coverage on scenes that require a reply.
        quality_index = round(100.0 * dim_rate * (0.5 + 0.5 * response_rate), 1)
        by_set[set_name] = {
            "candidates": len(rs), "requires_response": requires, "responded": responded,
            "response_rate": round(response_rate, 3),
            "wrong_responses": wrong, "wrong_response_rate": round(wrong / requires, 3) if requires else 0.0,
            "held_when_response_required": held_required,
            "hold_rate_when_silent_expected": round(
                sum(1 for r in rs if (not r["requires_response"]) and r["is_hold"]) /
                max(1, sum(1 for r in rs if not r["requires_response"])), 3),
            "rubric_pass_rate": round(dim_rate, 3),
            "quality_index": quality_index,
            "dimension_pass": {d: {"label": label, "passed": dim_pass[d], "total": len(rs)} for d, label in DIMENSIONS},
            "rows": rs,
        }
    return {
        "schema": "engawa-quality-lab/proxy-conversation-quality/1.0",
        "evidence_type": "proxy",
        "notice": data.get("notice"),
        "method": "Deterministic rubric over frozen artificial candidate replies; no live LLM/API used. "
                  "quality_index = 100 * rubric_pass_rate * (0.5 + 0.5 * response_rate_on_required_scenes). "
                  "Silence-only strategies therefore cannot score high.",
        "dimensions": [{"id": d, "label": label} for d, label in DIMENSIONS],
        "sets": by_set,
        "response_vs_error_vs_hold": {
            "definition": {
                "response_rate": "required-response scenes answered / required-response scenes",
                "wrong_response_rate": "wrong or unsupported answers / required-response scenes",
                "hold_rate": "holds on scenes where a reply was required (erroneous silence); separate from intended holds on interruption/tense scenes",
            },
        },
    }
