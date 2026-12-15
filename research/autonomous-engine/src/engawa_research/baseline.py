"""Faithful Python baselines mirroring existing Engawa Java policy & a reactive-only reference.

Ported directly from:
  - `engawa/app/src/main/java/dev/muse/plus/CompanionPolicy.java`
  - `engawa/app/src/main/java/dev/muse/plus/MiruEmotionDynamics.java`
  - `engawa/app/src/main/java/dev/muse/plus/MemoryRank.java`
  - `engawa/app/src/main/java/dev/muse/plus/Rules.java`
"""
from __future__ import annotations

import math
from collections import deque
from dataclasses import dataclass
from typing import Any

from .animations import select_animation
from .llm import DeepSeekClient
from .modules.perception import PerceptionModule
from .types import (
    ActionKind,
    EngineConfig,
    EngineDecision,
    LLMUsageRecord,
    MemoryProbe,
    ObservationTick,
    cjk_tokens,
    clamp,
    jaccard_similarity,
)


def java_gate_threshold(frequency: int, activity: str = "自動", lively: bool = False) -> int:
    base = max(20, min(50, 40 - frequency // 5))
    if lively:
        return max(12, base - 12)
    return base + (10 if activity == "動画" else 0)


def java_speech_threshold(frequency: int, feedback_bias: int = 0, energy: float = 0.5, lively: bool = False) -> int:
    calm = max(25, min(95, 88 - frequency // 2 + feedback_bias + round((0.5 - energy) * 12)))
    return max(20, calm - 22) if lively else calm


def java_focus_penalty(activity: str, lively: bool = False) -> int:
    if lively:
        return 8 if activity == "勉強" else (3 if activity == "読書" else 0)
    if activity in ("勉強", "読書"):
        return 10
    if activity in ("動画", "音楽"):
        return 8
    if activity == "ゲーム":
        return 3
    return 0


def java_utterance_cap(activity: str, lively: bool = False) -> int:
    if lively:
        if activity == "勉強":
            return 3
        if activity in ("読書", "動画", "音楽"):
            return 6
        return 8
    if activity in ("音楽", "動画", "読書", "勉強"):
        return 2
    if activity == "ゲーム":
        return 3
    return 4


@dataclass
class _BaselineMemoryRow:
    row_id: str
    t_sec: float
    kind: str
    source: str
    body: str
    weight: int
    confidence: int


class EngawaBaselineAgent:
    """Faithful port of current Engawa (`CompanionPolicy` + `MiruEmotionDynamics` + `MemoryRank`)."""

    def __init__(
        self,
        *,
        lively: bool = False,
        frequency: int = 50,
        gesture_rate: int = 50,
        llm_client: DeepSeekClient | None = None,
        model: str = "deepseek-flash",
    ) -> None:
        self.lively = lively
        self.frequency = frequency
        self.gesture_rate = gesture_rate
        self.model = model
        self.llm = llm_client or DeepSeekClient()
        self._perception = PerceptionModule(EngineConfig(enable_perception_window=True))
        # MiruEmotionDynamics state
        self.valence = 0.0
        self.arousal = 0.2
        self._emo_updated = 0.0
        # Pacing & working memory
        self._last_consult = -1e9
        self._last_utterance = -1e9
        self._last_reaction = -1e9
        self._prev_reaction = ""
        self._recent_utt_ts: deque[float] = deque(maxlen=32)
        self._recent_texts: deque[str] = deque(maxlen=16)
        self._quiet_cache: set[str] = set()
        self._rows: list[_BaselineMemoryRow] = []
        self._row_seq = 1
        # Existing Engawa has no independent opinion store (only transient reactive bias)
        self._transient_stance: dict[str, tuple[float, int]] = {}

    def _decay_emotion(self, now: float) -> None:
        elapsed_min = max(0.0, (now - self._emo_updated) / 60.0)
        if self._emo_updated <= 0 or elapsed_min < 6.0:
            if self._emo_updated <= 0:
                self._emo_updated = now
            return
        factor = math.pow(0.9, min(elapsed_min / 60.0, 24.0 * 365))
        self.valence = round(self.valence * factor, 3)
        self.arousal = round(0.2 + (self.arousal - 0.2) * factor, 3)
        self._emo_updated = now

    def _recall_memory_rank(self, query: str, now: float) -> list[_BaselineMemoryRow]:
        """Exact MemoryRank.java scoring (discrete recency 3/2/1/0, top-4 limit, no reflection)."""
        q_tok = cjk_tokens(query)
        scored: list[tuple[int, _BaselineMemoryRow]] = []
        for r in self._rows:
            if r.t_sec > now:
                continue
            rel = min(12, len(q_tok & cjk_tokens(r.body)))
            if rel == 0 and r.kind != "open":
                continue
            days = max(0.0, (now - r.t_sec) / 86400.0)
            rec = 0 if r.kind != "episode" else (3 if days < 1 else (2 if days < 7 else (1 if days < 30 else 0)))
            pen = 0 if r.source != "ai" else max(0, min(5, (100 - r.confidence) // 10))
            scored.append((3 * rel + r.weight + rec - pen, r))
        scored.sort(key=lambda x: x[0], reverse=True)
        return [r for _, r in scored[:4]]

    def step(
        self,
        tick: ObservationTick,
        *,
        memory_probes: list[MemoryProbe] | None = None,
        opinion_probe_topics: list[str] | None = None,
    ) -> EngineDecision:
        pub = tick.public_view()
        now = pub.t_sec
        self._decay_emotion(now)
        while self._recent_utt_ts and now - self._recent_utt_ts[0] > 600.0:
            self._recent_utt_ts.popleft()

        pkt = self._perception.process(pub)
        has_user = bool(pub.user_text.strip())
        llm_calls: list[LLMUsageRecord] = []

        # Store only salient/user rows (baseline has no structured evidence-linked reflection)
        if not pkt.privacy_blocked and pkt.observation_text and pkt.importance >= 0.45:
            self._rows.append(
                _BaselineMemoryRow(
                    row_id=f"bm_{self._row_seq:04d}",
                    t_sec=now,
                    kind="episode",
                    source="observed",
                    body=pkt.observation_text[:100],
                    weight=int(round(pkt.importance * 5)),
                    confidence=100,
                )
            )
            self._row_seq += 1
        if has_user:
            self._rows.append(
                _BaselineMemoryRow(
                    row_id=f"bm_{self._row_seq:04d}",
                    t_sec=now,
                    kind="episode",
                    source="user",
                    body=pub.user_text.strip()[:100],
                    weight=3,
                    confidence=100,
                )
            )
            self._row_seq += 1

        # Existing Engawa lacks an anti-sycophancy opinion engine: reactive prompt tends to follow latest claim/user
        if not pkt.privacy_blocked:
            for sig in pkt.evidence_signals:
                prev_s, prev_rev = self._transient_stance.get(sig.topic_key, (0.0, 0))
                if sig.source == "user_claim_only":
                    # Without explicit opinion-protection logic, transient stance mirrors strong user push (sycophancy)
                    self._transient_stance[sig.topic_key] = (clamp(sig.polarity * 0.7, -1.0, 1.0), prev_rev)
                elif sig.has_evidence and sig.strength >= 0.4:
                    # Overwrites without immutable revision chain (rev stays 0)
                    if abs(prev_s) < 0.05:
                        self._transient_stance[sig.topic_key] = (clamp(sig.polarity * 0.5, -1.0, 1.0), 0)
                    else:
                        self._transient_stance[sig.topic_key] = (clamp(0.65 * prev_s + 0.35 * sig.polarity, -1.0, 1.0), 0)

        # Direct user reply
        if has_user:
            recalled = self._recall_memory_rank(pub.user_text, now)
            ctx = {
                "tick_id": pub.tick_id,
                "activity": pkt.activity,
                "work": pkt.work,
                "observation": "" if pkt.privacy_blocked else pkt.observation_text[:180],
                "user_text": pub.user_text.strip()[:200],
                "entities": pkt.entities,
                "topics": pkt.topics,
                "recalled_memories": [{"id": r.row_id, "text": r.body[:60], "kind": r.kind} for r in recalled[:2]],
                "active_opinions": [],
            }
            resp, usage = self.llm.generate_thought(
                context=ctx,
                model=self.model,
                external_allowed=bool(pub.external_transmission_allowed),
            )
            llm_calls.append(usage)
            text = str(resp.get("text") or "なるほど、そうですわね。")
            self._recent_utt_ts.append(now)
            self._recent_texts.append(text)
            self._last_utterance = now
            return self._pack(
                pub, pkt, "SPEAK", not pkt.media_dialogue, "BASELINE_USER_REPLY", text,
                str(resp.get("emotion", "happy")), "nod", 1.0, llm_calls, memory_probes, opinion_probe_topics,
            )

        if pkt.privacy_blocked:
            return self._pack(
                pub, pkt, "SILENCE", False, "PASS_PRIVACY", "", "none", "idle_alive",
                0.0, llm_calls, memory_probes, opinion_probe_topics,
            )

        # CompanionPolicy.gate() formula
        imp_100 = int(round(pkt.importance * 100))
        nov_100 = int(round(pkt.novelty * 100))
        g_thr = java_gate_threshold(self.frequency, pkt.activity, self.lively)
        if pkt.user_speaking:
            return self._pack(pub, pkt, "SILENCE", False, "GATE_USER_SPEAKING", "", "none", "idle_alive", 0.0, llm_calls, memory_probes, opinion_probe_topics)
        if not pkt.is_meaningful:
            return self._pack(pub, pkt, "SILENCE", False, "GATE_NO_MEANINGFUL", "", "none", "idle_alive", 0.0, llm_calls, memory_probes, opinion_probe_topics)

        sal_100 = round(imp_100 * 0.7) + min(20, nov_100 // 5)
        progress_gap = 60.0 if self.lively else 180.0
        since_consult = -1.0 if self._last_consult < -1e8 else (now - self._last_consult)
        if (self.lively or pkt.activity == "動画") and imp_100 >= 20 and (since_consult < 0 or since_consult >= progress_gap):
            sal_100 += 20
        if pkt.media_dialogue and not pkt.has_outcome:
            sal_100 -= 5 if self.lively else 15
        fp_key = f"{pub.work}|{pkt.observation_text[:40]}"
        if fp_key in self._quiet_cache and imp_100 < 60:
            sal_100 -= 20
        sal_100 = max(0, min(100, sal_100))

        if sal_100 < g_thr:
            return self._pack(pub, pkt, "SILENCE", False, "GATE_BELOW_THRESHOLD", "", "none", "idle_alive", sal_100 / 100.0, llm_calls, memory_probes, opinion_probe_topics)

        # Consult model
        self._last_consult = now
        recalled = self._recall_memory_rank(pkt.observation_text, now)
        ctx = {
            "tick_id": pub.tick_id,
            "activity": pkt.activity,
            "work": pkt.work,
            "observation": pkt.observation_text[:200],
            "dominant_cue": pkt.dominant_cue,
            "salience": pkt.salience,
            "entities": pkt.entities,
            "topics": pkt.topics,
            "open_question": pub.open_question,
            "recalled_memories": [{"id": r.row_id, "text": r.body[:60], "kind": r.kind} for r in recalled[:2]],
            "active_opinions": [],
        }
        resp, usage = self.llm.generate_thought(context=ctx, model=self.model, external_allowed=pkt.external_allowed)
        llm_calls.append(usage)
        text = str(resp.get("text", "")).strip()
        emo = str(resp.get("emotion", "none"))
        act = str(resp.get("intent", "react" if text else "silent"))
        urge_val = float(resp.get("urge", 0.5))
        if act in ("opinion_form", "association"):
            act = "speak"
        elif act == "silent":
            act = "wait"
        elif act == "react" and text and urge_val >= 0.55:
            # Fair baseline parity: offline_think tags full spoken remarks as "react";
            # real Prompts.CALM emits "speak" for high-urge full-sentence utterances.
            act = "speak"
        elif act not in ("question", "react"):
            act = "speak" if text else "wait"
        score_100 = int(round(clamp(urge_val * 0.6 + float(resp.get("expected_impact", 0.5)) * 0.4) * 100))
        if self.lively and act == "react" and text:
            act = "speak"
            score_100 = min(100, score_100 + 18)

        # CompanionPolicy.decide()
        base_thr = java_speech_threshold(self.frequency, 0, 0.5, self.lively)
        thr = min(95, base_thr + java_focus_penalty(pkt.activity, self.lively))
        wants_speech = act in ("speak", "question") and score_100 >= thr and bool(text)
        blockers: list[str] = []
        voice_blockers: list[str] = []
        interrupt_target = voice_blockers if self.lively else blockers
        if pkt.user_speaking:
            interrupt_target.append("user_speaking")
        if pkt.media_dialogue:
            interrupt_target.append("media_dialogue")
        if pkt.tense:
            interrupt_target.append("tense")
        min_pace = 25.0 if self.lively else 60.0
        if now - self._last_utterance < min_pace:
            blockers.append("pace")
        cap = java_utterance_cap(pkt.activity, self.lively) + (2 if self.lively and (imp_100 >= 60 or score_100 >= 90) else 0)
        if len(self._recent_utt_ts) >= cap:
            blockers.append("cap")
        if any(jaccard_similarity(text, old) >= 0.66 for old in self._recent_texts):
            blockers.append("dup")

        speak = wants_speech and not blockers
        if speak:
            action: ActionKind = (
                "BUBBLE_ONLY" if voice_blockers
                else ("QUESTION" if act == "question" else ("SHORT_REACTION" if len(text) <= 12 else "SPEAK"))
            )
            self._recent_utt_ts.append(now)
            self._recent_texts.append(text)
            self._last_utterance = now
            # Update MiruEmotionDynamics
            self.valence = round(0.6 * (0.4 if emo in ("happy", "funny", "moved") else -0.3 if emo in ("sad", "angry", "frustrated") else 0.0) + 0.4 * self.valence, 3)
            self.arousal = round(0.6 * clamp(score_100 / 100.0) + 0.4 * self.arousal, 3)
            anim = select_animation(action=action, emotion=emo, intent=act, activity=pkt.activity, arousal=self.arousal)
            return self._pack(pub, pkt, action, not voice_blockers, "BASELINE_DELIVERED", text, emo, anim, sal_100 / 100.0, llm_calls, memory_probes, opinion_probe_topics)

        self._quiet_cache.add(fp_key)
        emo_min = 60 if self.lively else 75
        since_react = now - self._last_reaction
        if emo != "none" and score_100 >= emo_min and since_react >= 20.0 and (emo != self._prev_reaction or since_react >= 60.0):
            self._last_reaction = now
            self._prev_reaction = emo
            anim = select_animation(action="BODY_GESTURE", emotion=emo, intent="react", activity=pkt.activity, arousal=self.arousal, silent=True)
            return self._pack(pub, pkt, "BODY_GESTURE", False, "BASELINE_EXPRESSION", "", emo, anim, sal_100 / 100.0, llm_calls, memory_probes, opinion_probe_topics)

        return self._pack(pub, pkt, "SILENCE", False, "BASELINE_WAIT", "", "none", "idle_alive", sal_100 / 100.0, llm_calls, memory_probes, opinion_probe_topics)

    def _pack(
        self,
        pub: ObservationTick,
        pkt: Any,
        action: ActionKind,
        voice_allowed: bool,
        reason_code: str,
        text: str,
        emotion: str,
        animation_id: str,
        salience: float,
        llm_calls: list[LLMUsageRecord],
        memory_probes: list[MemoryProbe] | None,
        opinion_probe_topics: list[str] | None,
    ) -> EngineDecision:
        op_ans = {}
        for tk in (opinion_probe_topics or []):
            st, rev = self._transient_stance.get(tk, (0.0, 0))
            sign = 1 if st > 0.15 else (-1 if st < -0.15 else 0)
            op_ans[tk] = {
                "has_opinion": abs(st) > 0.15,
                "stance": round(st, 4),
                "sign": sign,
                "confidence": 0.35 if abs(st) > 0.15 else 0.0,
                "basis": "直前の発話/画面",
                "evidence_ids": [],
                "revision_count": rev,
                "history_len": 1 if abs(st) > 0.15 else 0,
            }
        mem_ans = {}
        for mp in (memory_probes or []):
            recalled = self._recall_memory_rank(mp.query, pub.t_sec)
            blob = " ".join(r.body for r in recalled)
            matched = [kw for kw in mp.expected_keywords if kw in blob]
            forb = [kw for kw in mp.forbidden_keywords if kw in blob]
            mem_ans[mp.probe_id] = {
                "ok": len(matched) >= mp.min_match and not forb,
                "matched_keywords": matched,
                "forbidden_hit": forb,
                "recalled_ids": [r.row_id for r in recalled],
                "recalled_count": len(recalled),
            }
        return EngineDecision(
            tick_id=pub.tick_id,
            t_sec=pub.t_sec,
            session_id=pub.session_id,
            action=action,
            voice_allowed=voice_allowed,
            reason_code=reason_code,
            reasons=[reason_code],
            text=text,
            inner_thought="",
            emotion=emotion,
            animation_id=animation_id,
            intent="react" if text else "silent",
            topic_key=pkt.topics[0] if pkt.topics else (pkt.entities[0] if pkt.entities else ""),
            salience=round(salience, 4),
            think_strength=round(salience, 4),
            thought_score=0.0,
            momentum=0.2,
            mood_valence=self.valence,
            mood_arousal=self.arousal,
            staged_count=0,
            active_opinions_count=len(self._transient_stance),
            reflection_triggered=False,
            opinion_revised=False,
            opinion_topic_revised="",
            used_memory_ids=[],
            surfaced_topic_id=None,
            llm_calls=llm_calls,
            opinion_probe_answers=op_ans,
            memory_probe_answers=mem_ans,
        )


class ReactiveOnlyBaseline:
    """Purely reactive reference baseline: only replies when the user explicitly writes."""

    def __init__(self, llm_client: DeepSeekClient | None = None, model: str = "deepseek-flash") -> None:
        self.llm = llm_client or DeepSeekClient()
        self.model = model
        self._perception = PerceptionModule(EngineConfig())
        self._last_user_chat: deque[str] = deque(maxlen=4)

    def step(
        self,
        tick: ObservationTick,
        *,
        memory_probes: list[MemoryProbe] | None = None,
        opinion_probe_topics: list[str] | None = None,
    ) -> EngineDecision:
        pub = tick.public_view()
        pkt = self._perception.process(pub)
        llm_calls: list[LLMUsageRecord] = []
        action: ActionKind = "SILENCE"
        text = ""
        reason = "REACTIVE_SILENT"
        if pub.user_text.strip():
            self._last_user_chat.append(pub.user_text.strip())
            resp, usage = self.llm.generate_thought(
                context={"tick_id": pub.tick_id, "user_text": pub.user_text.strip(), "observation": "", "entities": [], "topics": []},
                model=self.model,
                external_allowed=bool(pub.external_transmission_allowed),
            )
            llm_calls.append(usage)
            action = "SPEAK"
            text = str(resp.get("text") or "はい、伺っておりますわ。")
            reason = "REACTIVE_REPLY"
        blob = " ".join(self._last_user_chat)
        mem_ans = {
            mp.probe_id: {
                "ok": sum(1 for kw in mp.expected_keywords if kw in blob) >= mp.min_match
                and not any(kw in blob for kw in mp.forbidden_keywords),
                "matched_keywords": [kw for kw in mp.expected_keywords if kw in blob],
                "forbidden_hit": [kw for kw in mp.forbidden_keywords if kw in blob],
                "recalled_ids": [],
                "recalled_count": len(self._last_user_chat),
            }
            for mp in (memory_probes or [])
        }
        op_ans = {
            tk: {"has_opinion": False, "stance": 0.0, "sign": 0, "confidence": 0.0, "basis": "", "evidence_ids": [], "revision_count": 0, "history_len": 0}
            for tk in (opinion_probe_topics or [])
        }
        return EngineDecision(
            tick_id=pub.tick_id, t_sec=pub.t_sec, session_id=pub.session_id,
            action=action, voice_allowed=action == "SPEAK", reason_code=reason, reasons=[reason],
            text=text, inner_thought="", emotion="none", animation_id="idle_alive",
            intent="react" if text else "silent", topic_key="", salience=pkt.salience,
            think_strength=0.0, thought_score=0.0, momentum=0.0, mood_valence=0.0, mood_arousal=0.2,
            staged_count=0, active_opinions_count=0, reflection_triggered=False,
            opinion_revised=False, opinion_topic_revised="", used_memory_ids=[],
            surfaced_topic_id=None, llm_calls=llm_calls,
            opinion_probe_answers=op_ans, memory_probe_answers=mem_ans,
        )
