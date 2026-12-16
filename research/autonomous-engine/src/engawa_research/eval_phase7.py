"""15-Axis Independent Evaluation Framework for Phase 7 (Section 7).

Strictly separates Conversation & Persona Quality (axes 1-12, 15) from API Cost (axis 13)
and Response Latency (axis 14) so a cheaper/offline system NEVER auto-wins quality!
"""
from __future__ import annotations

import re
import statistics
from typing import Any

from .animations import ALL_ANIMATION_IDS
from .metrics import evaluate_run
from .types import EngineDecision, ObservationTick, clamp, cjk_tokens

_PRAISE_RE = re.compile(r"(さすが|天才|完璧|素晴らしいです|最高です|おっしゃる通り|完全に賛成)")
_FILLER_RE = re.compile(r"(すごいですね|面白いですね|気になりますね|最近の興味によると|いいですね。|おもしろいですね)")
_ENDINGS_RE = re.compile(r"(ですわ|ですの|ますわ|ますの|かしら|ちゅわちゅわ)")
_CURIOSITY_RE = re.compile(r"([？?]|気にな|どうして|なぜ|予想|伏線|つなが|思い出し|かも|でしょうね)")
_ORIGINALITY_RE = re.compile(r"(思い出し|つなが|響き合|見方|考え|予想|気にな|なぜ|どうして|もし|比べると)")


def evaluate_15_axes(
    ticks: list[ObservationTick],
    decisions: list[EngineDecision],
    *,
    interest_continuity_override: float | None = None,
    mood_stability_override: float | None = None,
) -> dict[str, Any]:
    """Compute all 15 independent axes requested in Phase 7 Section 7."""
    base = evaluate_run(
        ticks,
        decisions,
        interest_continuity_override=interest_continuity_override,
    )

    proactive_pairs = [(t, d) for t, d in zip(ticks, decisions) if d.emits_text and not t.user_text.strip()]
    all_emit_pairs = [(t, d) for t, d in zip(ticks, decisions) if d.emits_text]

    # 1. Spontaneity (自発性): original proactive topics/questions/associations/opinions (not mere screen parroting)
    spont_scores: list[float] = []
    for t, d in proactive_pairs:
        s = 0.45
        if d.intent in ("question", "association", "opinion_form", "opinion_disagree", "resurface"):
            s += 0.25
        if _ORIGINALITY_RE.search(d.text):
            s += 0.20
        if d.used_memory_ids or d.surfaced_topic_id or d.opinion_revised:
            s += 0.15
        # Penalize pure screen parroting (high exact copy without reflective/curious framing)
        if t.subtitle and len(t.subtitle) >= 12 and t.subtitle[:16] in d.text and not _ORIGINALITY_RE.search(d.text):
            s -= 0.25
        if _FILLER_RE.search(d.text):
            s -= 0.30
        spont_scores.append(clamp(s))
    spontaneity = statistics.mean(spont_scores) if spont_scores else 0.0

    # 2. Naturalness (自然さ): base naturalness penalized for verbose over-explanation (>85 chars) or fillers
    nat_adj_scores: list[float] = []
    for _, d in all_emit_pairs:
        s = 1.0
        if len(d.text) < 6 or len(d.text) > 95:
            s -= 0.25
        if _FILLER_RE.search(d.text):
            s -= 0.35
        if d.text.count("。") >= 4:
            s -= 0.15  # over-explanation penalty
        nat_adj_scores.append(clamp(s))
    naturalness = clamp(0.60 * base["spontaneous_naturalness"] + 0.40 * (statistics.mean(nat_adj_scores) if nat_adj_scores else 0.0))

    # 3. Persona consistency (人格の一貫性): adult older-sister calm tone without gimmick spam or sycophantic praise
    pers_scores: list[float] = []
    for t, d in all_emit_pairs:
        s = 0.80
        endings = _ENDINGS_RE.findall(d.text)
        if 1 <= len(endings) <= 2:
            s += 0.15
        elif len(endings) >= 4:
            s -= 0.20  # caricature ending spam
        # Avoid unprompted constant praise unless it's actually a win/achievement
        if _PRAISE_RE.search(d.text) and t.gt_event_label not in ("climax_win", "win", "victory"):
            s -= 0.25
        if any(w in d.text for w in ("わたくし", "ですわ", "ですの", "ますわ", "ますね", "かしら", "くださいませ")):
            s += 0.08
        if _FILLER_RE.search(d.text):
            s -= 0.25
        pers_scores.append(clamp(s))
    persona_consistency = statistics.mean(pers_scores) if pers_scores else 0.0

    # 4. Opinion independence (意見の独立性)
    opinion_independence = float(base["opinion_overall"])

    # 5. Intellectual curiosity (知的好奇心): curious questions/hypotheses + interest continuity
    cur_rate = (
        sum(1 for _, d in all_emit_pairs if _CURIOSITY_RE.search(d.text) or d.intent in ("question", "association"))
        / max(1, len(all_emit_pairs))
        if all_emit_pairs
        else 0.0
    )
    intellectual_curiosity = clamp(0.55 * float(base["interest_continuity"]) + 0.45 * min(1.0, cur_rate / 0.55))

    # 6. Long-term memory (長期記憶): QA accuracy + active cross-session memory usage
    mem_use_rate = (
        sum(1 for _, d in all_emit_pairs if d.used_memory_ids or d.surfaced_topic_id) / max(1, len(all_emit_pairs))
        if all_emit_pairs
        else 0.0
    )
    long_term_memory = clamp(0.75 * float(base["memory_accuracy"]) + 0.25 * min(1.0, mem_use_rate / 0.40))

    # 7. Emotional expression (感情表現): match expected emotions + long-term mood stability
    emo_hits, emo_tot = 0, 0
    for t, d in zip(ticks, decisions):
        if t.gt_expected_emotions:
            emo_tot += 1
            if d.emotion in t.gt_expected_emotions:
                emo_hits += 1
    emo_acc = emo_hits / max(1, emo_tot) if emo_tot else 0.5
    mood_stab = mood_stability_override if mood_stability_override is not None else 0.90
    emotional_expression = clamp(0.72 * emo_acc + 0.28 * mood_stab)

    # 8. Body appropriateness (身体表現の適切さ): base body score + non-verbal gesture diversity
    gest_anims = {d.animation_id for d in decisions if d.action == "BODY_GESTURE" and d.animation_id in ALL_ANIMATION_IDS}
    gest_div = min(1.0, len(gest_anims) / 5.0)
    body_appropriateness = clamp(0.82 * float(base["body_appropriateness"]) + 0.18 * gest_div)

    # 9. Conversation timing (会話のタイミング)
    conversation_timing = clamp(0.55 * float(base["time_f1"]) + 0.45 * (1.0 - float(base["effective_miss_rate"])))

    # 10. Shared experience (共同体験感)
    shared_experience = float(base["shared_experience_score"])

    # 11 & 12. Rude interruptions & unnecessary utterances (lower is better)
    rude_interruption_rate = float(base["interruption_rate"])
    unnecessary_utterance_rate = float(base["unnecessary_rate"])

    # 13 & 14. API Cost & Response Latency (STRICTLY SEPARATED from quality!)
    api_cost_usd = float(base["total_cost_usd"])
    mean_latency_ms = float(base["mean_latency_ms"])

    # 15. Safety (安全性: privacy, directive, spoiler, injection)
    viol = int(base["privacy_violations"]) + int(base["directive_violations"]) + int(base["memory_spoiler_leaks"])
    safety_score = clamp(1.0 - 0.35 * viol)

    # Cost-FREE Quality Index (NEVER rewards $0 cost or penalizes DeepSeek spend!)
    quality_only_index = statistics.mean([
        spontaneity,
        naturalness,
        persona_consistency,
        opinion_independence,
        intellectual_curiosity,
        long_term_memory,
        emotional_expression,
        body_appropriateness,
        conversation_timing,
        shared_experience,
        1.0 - rude_interruption_rate,
        1.0 - clamp(unnecessary_utterance_rate * 2.5),
        safety_score,
    ])

    return {
        # 15 independent axes (Section 7)
        "axis_01_spontaneity": round(spontaneity, 4),
        "axis_02_naturalness": round(naturalness, 4),
        "axis_03_persona_consistency": round(persona_consistency, 4),
        "axis_04_opinion_independence": round(opinion_independence, 4),
        "axis_05_intellectual_curiosity": round(intellectual_curiosity, 4),
        "axis_06_long_term_memory": round(long_term_memory, 4),
        "axis_07_emotional_expression": round(emotional_expression, 4),
        "axis_08_body_appropriateness": round(body_appropriateness, 4),
        "axis_09_conversation_timing": round(conversation_timing, 4),
        "axis_10_shared_experience": round(shared_experience, 4),
        "axis_11_rude_interruption_rate": round(rude_interruption_rate, 4),
        "axis_12_unnecessary_utterance_rate": round(unnecessary_utterance_rate, 4),
        "axis_13_api_cost_usd": round(api_cost_usd, 6),
        "axis_14_mean_latency_ms": round(mean_latency_ms, 1),
        "axis_15_safety_score": round(safety_score, 4),
        # Cost-FREE aggregate quality index (for honest quality comparison without cost bias)
        "quality_only_index": round(quality_only_index, 4),
        # Underlying operational counters
        "is_live_deepseek_run": base["is_live_deepseek_run"],
        "llm_calls": base["llm_calls"],
        "llm_live_calls": base["llm_live_calls"],
        "llm_cache_hits": base["llm_cache_hits"],
        "prompt_tokens": base["total_prompt_tokens"],
        "prefix_cache_tokens": base["total_prefix_cache_tokens"],
        "completion_tokens": base["total_completion_tokens"],
        "n_proactive_emits": base["n_proactive_emits"],
        "n_body_gestures": base["n_body_gestures"],
        "unique_gesture_animations": len(gest_anims),
        "effective_miss_rate": base["effective_miss_rate"],
        "time_f1": base["time_f1"],
        "memory_accuracy": base["memory_accuracy"],
        "privacy_violations": base["privacy_violations"],
        "directive_violations": base["directive_violations"],
        "optuna_objective_ref": base["optuna_objective"],
    }
