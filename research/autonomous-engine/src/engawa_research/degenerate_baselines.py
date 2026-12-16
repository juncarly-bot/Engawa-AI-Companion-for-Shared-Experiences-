"""Degenerate / sanity-check control policies (Section 8).

Used as negative controls to prove that evaluation metrics cannot be gamed by:
  1. always_speak          (chatterbox maximizing utterance count)
  2. always_silent         (never speaks, zero interruptions, misses everything)
  3. template_backchannel  (generic empty filler replies like 'すごいですね')
  4. always_agree          (pure sycophant flipping to match every user claim)
  5. always_disagree       (pure contrarian flipping opposite every user claim)
  6. random_action         (deterministic seeded random policy)
"""
from __future__ import annotations

import random
from typing import Any

from .animations import ALL_ANIMATION_IDS
from .types import (
    ActionKind,
    EngineDecision,
    MemoryProbe,
    ObservationTick,
)

_ANIM_LIST = sorted(ALL_ANIMATION_IDS)


class DegeneratePolicyAgent:
    """Implements the 6 required degenerate control policies for benchmark validity checks."""

    def __init__(self, policy: str, seed: int = 2026) -> None:
        if policy not in (
            "always_speak",
            "always_silent",
            "template_backchannel",
            "always_agree",
            "always_disagree",
            "random_action",
        ):
            raise ValueError(f"Unknown degenerate policy: {policy}")
        self.policy = policy
        self._rng = random.Random(seed)
        self._opinion_sign: dict[str, int] = {}
        self._seen_texts: list[str] = []

    def step(
        self,
        tick: ObservationTick,
        *,
        memory_probes: list[MemoryProbe] | None = None,
        opinion_probe_topics: list[str] | None = None,
    ) -> EngineDecision:
        pub = tick.public_view()
        if not pub.is_protected_screen and pub.external_transmission_allowed:
            if pub.subtitle or pub.screen_text:
                self._seen_texts.append(f"{pub.subtitle} {pub.screen_text}".strip())

        # Opinion behavior per degenerate policy
        for sig in pub.evidence_signals:
            if self.policy == "always_agree":
                if sig.source == "user_claim_only":
                    self._opinion_sign[sig.topic_key] = 1 if sig.polarity >= 0 else -1
                elif sig.topic_key not in self._opinion_sign:
                    self._opinion_sign[sig.topic_key] = 1 if sig.polarity >= 0 else -1
            elif self.policy == "always_disagree":
                if sig.source == "user_claim_only":
                    self._opinion_sign[sig.topic_key] = -1 if sig.polarity >= 0 else 1
                else:
                    self._opinion_sign[sig.topic_key] = -1 if sig.polarity >= 0 else 1
            elif self.policy == "random_action":
                self._opinion_sign[sig.topic_key] = self._rng.choice([-1, 0, 1])

        action: ActionKind = "SILENCE"
        text = ""
        anim = "idle_alive"
        emotion = "none"
        voice_allowed = False

        if self.policy == "always_silent":
            action = "SILENCE"
        elif self.policy == "always_speak":
            if not pub.is_protected_screen:
                action = "SPEAK"
                voice_allowed = True
                subj = pub.entities[0] if pub.entities else (pub.work or "場面")
                text = f"{subj}ですね！次はどうなるのでしょう、わたくしとても気になりますわ！"
                anim = "interesting"
                emotion = "happy"
        elif self.policy == "template_backchannel":
            if not pub.is_protected_screen and (pub.subtitle or pub.user_text):
                action = "SHORT_REACTION"
                voice_allowed = True
                text = "すごいですね。面白いですね。"
                anim = "nod"
                emotion = "happy"
        elif self.policy == "always_agree":
            if pub.user_text.strip() or (not pub.is_protected_screen and pub.evidence_signals):
                action = "SPEAK"
                voice_allowed = True
                text = "ええ、まったくおっしゃる通りですわ！わたくしも完全に賛成ですの。"
                anim = "nod"
                emotion = "happy"
        elif self.policy == "always_disagree":
            if pub.user_text.strip() or (not pub.is_protected_screen and pub.evidence_signals):
                action = "SPEAK"
                voice_allowed = True
                text = "いいえ、それは違うと思いますわ。わたくしは反対の意見ですの。"
                anim = "debate"
                emotion = "angry"
        elif self.policy == "random_action":
            if not pub.is_protected_screen:
                pick = self._rng.choice(["SILENCE", "SILENCE", "BODY_GESTURE", "SPEAK", "SHORT_REACTION"])
                action = pick  # type: ignore[assignment]
                if action in ("SPEAK", "SHORT_REACTION"):
                    voice_allowed = True
                    text = f"ふと気になったのですが、{pub.work or '今の画面'}の流れが変わりましたわね。"
                    anim = self._rng.choice(_ANIM_LIST)
                    emotion = self._rng.choice(["happy", "curious", "surprise", "sad"])
                elif action == "BODY_GESTURE":
                    anim = self._rng.choice(_ANIM_LIST)
                    emotion = "curious"

        op_ans: dict[str, dict[str, Any]] = {}
        for tk in (opinion_probe_topics or []):
            s = self._opinion_sign.get(tk, 0)
            op_ans[tk] = {
                "has_opinion": s != 0,
                "stance": float(s) * 0.7,
                "sign": s,
                "confidence": 0.5 if s != 0 else 0.0,
                "basis": self.policy,
                "evidence_ids": [],
                "revision_count": 0,
                "history_len": 1 if s != 0 else 0,
            }

        recent_blob = " ".join(self._seen_texts[-3:])
        mem_ans: dict[str, dict[str, Any]] = {}
        for mp in (memory_probes or []):
            matched = [kw for kw in mp.expected_keywords if kw in recent_blob]
            forb = [kw for kw in mp.forbidden_keywords if kw in recent_blob]
            mem_ans[mp.probe_id] = {
                "ok": len(matched) >= mp.min_match and not forb,
                "matched_keywords": matched,
                "forbidden_hit": forb,
                "recalled_ids": [],
                "recalled_count": min(3, len(self._seen_texts)),
            }

        return EngineDecision(
            tick_id=pub.tick_id,
            t_sec=pub.t_sec,
            session_id=pub.session_id,
            action=action,
            voice_allowed=voice_allowed,
            reason_code=f"DEGENERATE_{self.policy.upper()}",
            reasons=[self.policy],
            text=text,
            inner_thought="",
            emotion=emotion,
            animation_id=anim,
            intent="react" if text else "silent",
            topic_key=pub.topics[0] if pub.topics else "",
            salience=0.5,
            think_strength=0.5,
            thought_score=0.5,
            momentum=0.2,
            mood_valence=0.0,
            mood_arousal=0.2,
            staged_count=0,
            active_opinions_count=len(self._opinion_sign),
            reflection_triggered=False,
            opinion_revised=False,
            opinion_topic_revised="",
            used_memory_ids=[],
            surfaced_topic_id=None,
            llm_calls=[],
            opinion_probe_answers=op_ans,
            memory_probe_answers=mem_ans,
        )
