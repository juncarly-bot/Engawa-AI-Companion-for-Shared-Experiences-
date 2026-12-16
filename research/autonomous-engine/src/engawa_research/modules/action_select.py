"""M9 (v2): Action selection with hybrid BM25 + semantic anti-repeat (FG-TTL),
outcome/major-event fast-path, post-avoid directive respect, and emotion-faithful bodily micro-expressions.

Clean-room design references:
  - N.E.K.O `gate-chain.md` & `decisions.py` (Apache-2.0, c16203a3): ordered gate chain with
    explicit reason codes; user directives checked BEFORE writing to anti-repeat logs.
  - N.E.K.O `anti-repeat.md` (Apache-2.0, c16203a3): foreground-window TTL BM25 to prevent
    idle deadlock.
  - AIRI `spark-notify/schema.ts` (MIT, 1dc68377): explicit interrupt level (`force|soft|false`).
"""
from __future__ import annotations

import math
from collections import Counter, deque
from dataclasses import dataclass

import numpy as np

from ..animations import select_animation
from ..embeddings import SemanticEmbedder, get_default_embedder
from ..types import (
    ActionKind,
    DriveAndMoodState,
    EngineConfig,
    PerceptionPacket,
    ThoughtCandidate,
    jaccard_similarity,
    token_list,
)
from .conversation import ConversationModule


class FgTtlAntiRepeatCorpus:
    """Hybrid CJK bigram BM25 + Jaccard + Semantic Cosine anti-repeat corpus with FG-TTL."""

    def __init__(
        self,
        fg_ttl_sec: float,
        bg_capacity: int = 80,
        use_fg_ttl: bool = True,
        embedder: SemanticEmbedder | None = None,
    ) -> None:
        self.fg_ttl_sec = fg_ttl_sec
        self.use_fg_ttl = use_fg_ttl
        self.embedder = embedder or get_default_embedder()
        self._entries: deque[tuple[float, str, list[str], np.ndarray]] = deque(maxlen=bg_capacity)

    def add_committed(self, t_sec: float, text: str) -> None:
        """Call ONLY when a proactive utterance is actually emitted (and never banned)."""
        toks = token_list(text)
        if toks:
            emb = self.embedder.encode_one(text)
            self._entries.append((t_sec, text, toks, emb))

    def score_bm25(self, draft: str, now: float, k1: float = 1.2, b: float = 0.75) -> float:
        q_toks = token_list(draft)
        if not q_toks or not self._entries:
            return 0.0
        bg_docs = [toks for _, _, toks, _ in self._entries]
        if self.use_fg_ttl:
            fg_docs = [toks for ts, _, toks, _ in self._entries if now - ts <= self.fg_ttl_sec]
        else:
            fg_docs = [toks for _, _, toks, _ in list(self._entries)[-6:]]
        if not fg_docs:
            return 0.0

        n_bg = len(bg_docs)
        df: Counter[str] = Counter()
        for doc in bg_docs:
            df.update(set(doc))
        avgdl = sum(len(d) for d in fg_docs) / max(1, len(fg_docs))

        best = 0.0
        q_set = set(q_toks)
        for doc in fg_docs:
            tf = Counter(doc)
            dl = len(doc)
            score = 0.0
            for term in q_set:
                f = tf.get(term, 0)
                if f == 0:
                    continue
                idf = math.log((n_bg - df[term] + 0.5) / (df[term] + 0.5) + 1.0)
                score += idf * (f * (k1 + 1.0)) / (f + k1 * (1.0 - b + b * dl / max(1.0, avgdl)))
            if score > best:
                best = score
        return best

    def max_jaccard(self, draft: str, now: float, window_sec: float = 3600.0) -> float:
        return max(
            (jaccard_similarity(draft, text) for ts, text, _, _ in self._entries if (not self.use_fg_ttl) or (now - ts <= window_sec)),
            default=0.0,
        )

    def max_semantic(self, draft: str, now: float) -> float:
        if not self._entries or not draft.strip():
            return 0.0
        q_emb = self.embedder.encode_one(draft)
        if self.use_fg_ttl:
            fg_embs = [emb for ts, _, _, emb in self._entries if now - ts <= self.fg_ttl_sec]
        else:
            fg_embs = [emb for _, _, _, emb in list(self._entries)[-6:]]
        if not fg_embs:
            return 0.0
        return max((float(np.dot(q_emb, emb)) for emb in fg_embs), default=0.0)


@dataclass(frozen=True)
class SelectionResult:
    action: ActionKind
    voice_allowed: bool
    reason_code: str
    reasons: list[str]
    text: str
    emotion: str
    animation_id: str
    should_defer: bool
    chosen_candidate: ThoughtCandidate | None
    chosen_score: float


def _is_quiet_hour(hour: int, start: int, end: int) -> bool:
    if start == end:
        return False
    return (start <= hour < end) if start < end else (hour >= start or hour < end)


class ActionSelectionModule:
    """M9 (v2): Ordered gate chain with semantic+BM25 anti-repeat, outcome exception,
    and emotion-faithful bodily micro-expressions."""

    def __init__(self, config: EngineConfig, embedder: SemanticEmbedder | None = None) -> None:
        self.config = config
        self.anti_repeat = FgTtlAntiRepeatCorpus(
            fg_ttl_sec=config.anti_repeat_fg_ttl_sec,
            use_fg_ttl=config.enable_anti_repeat_fg_ttl,
            embedder=embedder,
        )
        self._last_gesture_ts = -1e9
        self._last_gesture_id = ""

    def _gesture_ready(self, now: float, anim_id: str, salient_cue: bool = False) -> bool:
        min_gap = self.config.micro_gesture_cooldown_sec if salient_cue else 12.0
        if now - self._last_gesture_ts < min_gap:
            return False
        same_gap = 18.0 if salient_cue else 42.0
        if anim_id == self._last_gesture_id and now - self._last_gesture_ts < same_gap:
            return False
        return True

    def _pick_silent_gesture(
        self,
        *,
        now: float,
        emotion: str,
        intent: str,
        activity: str,
        arousal: float,
        score: float,
        opinion_revised: bool,
        dominant_cue: str = "none",
        salience: float = 0.0,
    ) -> str:
        salient_cue = dominant_cue not in ("none", "") and (salience >= 0.35 or score >= self.config.gesture_threshold * 0.85)
        if score < self.config.gesture_threshold and not opinion_revised and not salient_cue:
            return "idle_alive"
        # Emotion-faithful bodily expression: when deferring/blocking speech on a clear emotional cue,
        # express the actual cue emotion (surprise/victory/sad/moved/funny/scared/tense) rather than generic nod!
        effective_intent = "react" if (dominant_cue in ("win", "loss", "surprise", "funny", "sad", "moved", "angry", "scared", "tense", "music")) else intent
        anim = select_animation(
            action="BODY_GESTURE",
            emotion=emotion,
            intent=effective_intent,
            activity=activity,
            arousal=max(arousal, 0.60 if dominant_cue in ("win", "surprise", "funny", "angry") else arousal),
            opinion_revised=opinion_revised,
            silent=True,
        )
        if anim == "idle_alive" or not self._gesture_ready(now, anim, salient_cue=salient_cue):
            return "idle_alive"
        self._last_gesture_ts = now
        self._last_gesture_id = anim
        return anim

    def select(
        self,
        *,
        packet: PerceptionPacket,
        emotion_state: DriveAndMoodState,
        conversation: ConversationModule,
        ranked_candidates: list[tuple[ThoughtCandidate, float]],
        local_hour: int,
        has_user_text: bool,
        preempted: bool,
        opinion_revised: bool,
        fallback_emotion: str,
    ) -> SelectionResult:
        now = packet.t_sec
        c = self.config

        # Direct user reply path
        if has_user_text and ranked_candidates:
            cand, score = ranked_candidates[0]
            anim = select_animation(
                action="SPEAK",
                emotion=cand.emotion or fallback_emotion,
                intent=cand.intent,
                activity=packet.activity,
                arousal=emotion_state.arousal,
                opinion_revised=opinion_revised,
                silent=False,
                hint=cand.animation_hint,
            )
            return SelectionResult(
                action="SPEAK",
                voice_allowed=not packet.media_dialogue,
                reason_code="USER_REPLY_DELIVERED",
                reasons=["利用者の直接発言に応答"],
                text=cand.text,
                emotion=cand.emotion or fallback_emotion,
                animation_id=anim,
                should_defer=False,
                chosen_candidate=cand,
                chosen_score=score,
            )

        # Gate 1: Privacy fail-closed (proactive)
        if packet.privacy_blocked:
            return SelectionResult(
                action="SILENCE",
                voice_allowed=False,
                reason_code="PASS_PRIVACY",
                reasons=["保護画面または外部送信不可のため静観"],
                text="",
                emotion="none",
                animation_id="idle_alive",
                should_defer=False,
                chosen_candidate=None,
                chosen_score=0.0,
            )

        if packet.is_hud_oscillation:
            return SelectionResult(
                action="SILENCE",
                voice_allowed=False,
                reason_code="PASS_HUD_OSCILLATION",
                reasons=["HUD交互変化/数値揺れのため静観"],
                text="",
                emotion="none",
                animation_id="idle_alive",
                should_defer=False,
                chosen_candidate=None,
                chosen_score=0.0,
            )

        if not ranked_candidates:
            anim = self._pick_silent_gesture(
                now=now,
                emotion=fallback_emotion,
                intent="react",
                activity=packet.activity,
                arousal=emotion_state.arousal,
                score=packet.salience,
                opinion_revised=opinion_revised,
                dominant_cue=packet.dominant_cue,
                salience=packet.salience,
            )
            return SelectionResult(
                action="BODY_GESTURE" if anim != "idle_alive" else "SILENCE",
                voice_allowed=False,
                reason_code="PASS_NO_CANDIDATE",
                reasons=["発話候補なし"],
                text="",
                emotion=fallback_emotion,
                animation_id=anim,
                should_defer=False,
                chosen_candidate=None,
                chosen_score=0.0,
            )

        cand, score = ranked_candidates[0]
        emo = cand.emotion if (cand.emotion and cand.emotion != "none") else fallback_emotion

        # Gate 2: User directive / quiet-directive / post-avoid quiet beat (MUST precede anti-repeat!)
        if conversation.matches_user_ban(cand.text, cand.topic_key):
            return SelectionResult(
                action="SILENCE",
                voice_allowed=False,
                reason_code="PASS_USER_DIRECTIVE",
                reasons=["利用者の話題回避指定に一致"],
                text="",
                emotion="none",
                animation_id="idle_alive",
                should_defer=False,
                chosen_candidate=cand,
                chosen_score=score,
            )
        if conversation.in_quiet_directive(now):
            return SelectionResult(
                action="SILENCE",
                voice_allowed=False,
                reason_code="PASS_QUIET_DIRECTIVE",
                reasons=["静観リクエスト中"],
                text="",
                emotion="none",
                animation_id="idle_alive",
                should_defer=score >= c.defer_threshold,
                chosen_candidate=cand,
                chosen_score=score,
            )
        if conversation.in_avoid_cooldown(now) and not packet.has_outcome:
            return SelectionResult(
                action="DEFER" if score >= c.defer_threshold else "SILENCE",
                voice_allowed=False,
                reason_code="PASS_AVOID_COOLDOWN",
                reasons=["話題回避指定直後のクールダウン中"],
                text="",
                emotion="none",
                animation_id="idle_alive",
                should_defer=score >= c.defer_threshold,
                chosen_candidate=cand,
                chosen_score=score,
            )

        # Gate 3: Preemption / user speaking
        if preempted or packet.user_speaking:
            anim = self._pick_silent_gesture(
                now=now, emotion=emo, intent=cand.intent, activity=packet.activity,
                arousal=emotion_state.arousal, score=score, opinion_revised=opinion_revised,
                dominant_cue=packet.dominant_cue, salience=packet.salience,
            )
            return SelectionResult(
                action="BODY_GESTURE" if anim != "idle_alive" else "DEFER",
                voice_allowed=False,
                reason_code="DELIVERY_PREEMPTED" if preempted else "PASS_USER_BUSY",
                reasons=["生成中に利用者が介入" if preempted else "利用者が発話中"],
                text="",
                emotion=emo,
                animation_id=anim,
                should_defer=score >= c.defer_threshold and not preempted,
                chosen_candidate=cand,
                chosen_score=score,
            )

        # Ablation: when gate chain is disabled
        if not c.enable_action_gate_chain:
            if score >= c.speak_threshold:
                anim = select_animation(
                    action="SPEAK", emotion=emo, intent=cand.intent, activity=packet.activity,
                    arousal=emotion_state.arousal, opinion_revised=opinion_revised, hint=cand.animation_hint,
                )
                return SelectionResult(
                    action="QUESTION" if cand.intent == "question" else "SPEAK",
                    voice_allowed=True,
                    reason_code="CHAT_DELIVERED_UNGATED",
                    reasons=["ゲートチェーン無効"],
                    text=cand.text,
                    emotion=emo,
                    animation_id=anim,
                    should_defer=False,
                    chosen_candidate=cand,
                    chosen_score=score,
                )
            return SelectionResult(
                action="SILENCE", voice_allowed=False, reason_code="PASS_BELOW_SPEAK_THRESHOLD",
                reasons=["閾値未満"], text="", emotion="none", animation_id="idle_alive",
                should_defer=score >= c.defer_threshold, chosen_candidate=cand, chosen_score=score,
            )

        is_major_event = bool(
            packet.has_outcome
            or opinion_revised
            or (
                packet.dominant_cue in ("surprise", "moved", "funny")
                and packet.salience >= 0.72
                and not packet.media_dialogue
                and not packet.tense
            )
        )

        # Gate 4: Media dialogue / tense climax / quiet hours / user distress
        if _is_quiet_hour(local_hour, c.quiet_hour_start, c.quiet_hour_end) and not is_major_event and cand.priority != "critical":
            anim = self._pick_silent_gesture(
                now=now, emotion=emo, intent=cand.intent, activity=packet.activity,
                arousal=emotion_state.arousal, score=score, opinion_revised=opinion_revised,
                dominant_cue=packet.dominant_cue, salience=packet.salience,
            )
            return SelectionResult(
                action="BODY_GESTURE" if anim != "idle_alive" else "SILENCE",
                voice_allowed=False, reason_code="PASS_NIGHT_QUIET",
                reasons=["夜間静黙帯"], text="", emotion=emo, animation_id=anim,
                should_defer=score >= c.defer_threshold, chosen_candidate=cand, chosen_score=score,
            )

        if emotion_state.user_distress >= 0.55 and cand.source == "staged_resurface":
            return SelectionResult(
                action="SILENCE", voice_allowed=False, reason_code="PASS_USER_DISTRESS",
                reasons=["利用者の緊張/負担が高いため雑談再提起を控える"], text="", emotion="worry",
                animation_id="idle_alive", should_defer=True, chosen_candidate=cand, chosen_score=score,
            )

        interrupt_block: str | None = None
        if packet.media_dialogue and not (packet.has_outcome and cand.priority == "critical"):
            interrupt_block = "PASS_MEDIA_DIALOGUE"
        elif packet.tense and not packet.has_outcome:
            interrupt_block = "PASS_TENSE_MOMENT"
        elif packet.activity == "勉強" and cand.source in ("association", "staged_resurface"):
            interrupt_block = "PASS_STUDY_FOCUS"

        if interrupt_block is not None:
            if interrupt_block == "PASS_MEDIA_DIALOGUE" and c.allow_bubble_during_dialogue and score >= c.speak_threshold + 0.14:
                anim = select_animation(
                    action="BUBBLE_ONLY", emotion=emo, intent=cand.intent, activity=packet.activity,
                    arousal=emotion_state.arousal, opinion_revised=opinion_revised, hint=cand.animation_hint,
                )
                return SelectionResult(
                    action="BUBBLE_ONLY", voice_allowed=False, reason_code="BUBBLE_DELIVERED_DIALOGUE",
                    reasons=["台詞中のため吹き出しのみ"], text=cand.text, emotion=emo,
                    animation_id=anim, should_defer=False, chosen_candidate=cand, chosen_score=score,
                )
            anim = self._pick_silent_gesture(
                now=now, emotion=emo, intent=cand.intent, activity=packet.activity,
                arousal=emotion_state.arousal, score=score, opinion_revised=opinion_revised,
                dominant_cue=packet.dominant_cue, salience=packet.salience,
            )
            should_defer = score >= c.defer_threshold
            action: ActionKind = "BODY_GESTURE" if anim != "idle_alive" else ("DEFER" if should_defer else "SILENCE")
            return SelectionResult(
                action=action, voice_allowed=False, reason_code=interrupt_block,
                reasons=["割り込み回避のため感情連動の無言表現または保留"], text="", emotion=emo,
                animation_id=anim, should_defer=should_defer, chosen_candidate=cand, chosen_score=score,
            )

        # Gate 5: Closure / unanswered backoff / topic fatigue / cooldown / 10-min rate cap
        if conversation.state.closure_state == "CLOSED":
            return SelectionResult(
                action="SILENCE", voice_allowed=False, reason_code="PASS_CLOSED",
                reasons=["会話収束済み"], text="", emotion="none", animation_id="idle_alive",
                should_defer=score >= c.defer_threshold, chosen_candidate=cand, chosen_score=score,
            )
        if (
            c.enable_conversation_momentum
            and conversation.state.consecutive_unanswered > c.max_unanswered_proactive
            and not is_major_event
        ):
            return SelectionResult(
                action="DEFER" if score >= c.defer_threshold else "SILENCE",
                voice_allowed=False,
                reason_code="PASS_UNANSWERED_BACKOFF",
                reasons=["連続未応答のため自発発話を控え保留"],
                text="",
                emotion=emo,
                animation_id="idle_alive",
                should_defer=score >= c.defer_threshold,
                chosen_candidate=cand,
                chosen_score=score,
            )
        if conversation.is_topic_fatigued(cand.topic_key) and not is_major_event:
            return SelectionResult(
                action="SILENCE",
                voice_allowed=False,
                reason_code="PASS_TOPIC_FATIGUE",
                reasons=["同一話題の連続発話を抑制"],
                text="",
                emotion=emo,
                animation_id="idle_alive",
                should_defer=False,
                chosen_candidate=cand,
                chosen_score=score,
            )

        cooldown = conversation.effective_cooldown_sec()
        outcome_ok = is_major_event and (now - conversation.state.last_proactive_ts >= c.outcome_cooldown_sec)
        if now - conversation.state.last_proactive_ts < cooldown and not outcome_ok:
            anim = self._pick_silent_gesture(
                now=now, emotion=emo, intent=cand.intent, activity=packet.activity,
                arousal=emotion_state.arousal, score=score, opinion_revised=opinion_revised,
                dominant_cue=packet.dominant_cue, salience=packet.salience,
            )
            return SelectionResult(
                action="BODY_GESTURE" if anim != "idle_alive" else ("DEFER" if score >= c.defer_threshold else "SILENCE"),
                voice_allowed=False, reason_code="PASS_COOLDOWN",
                reasons=[f"クールダウン中({cooldown:.0f}s)"], text="", emotion=emo,
                animation_id=anim, should_defer=score >= c.defer_threshold,
                chosen_candidate=cand, chosen_score=score,
            )
        cap = c.utterances_per_10min_cap + (2 if is_major_event else 0)
        if conversation.recent_utterance_count() >= cap:
            return SelectionResult(
                action="DEFER" if score >= c.defer_threshold else "SILENCE",
                voice_allowed=False, reason_code="PASS_RATE_CAP",
                reasons=["10分間の上限到達"], text="", emotion=emo, animation_id="idle_alive",
                should_defer=score >= c.defer_threshold, chosen_candidate=cand, chosen_score=score,
            )

        # Gate 6: Hybrid Anti-repeat (FG-TTL BM25 + Jaccard + Semantic Cosine; outcome exception)
        if not is_major_event:
            jacc = self.anti_repeat.max_jaccard(cand.text, now)
            bm25 = self.anti_repeat.score_bm25(cand.text, now)
            sem = self.anti_repeat.max_semantic(cand.text, now)
            if (
                jacc >= c.anti_repeat_jaccard_max
                or bm25 >= c.anti_repeat_bm25_max
                or sem >= c.anti_repeat_semantic_max
            ):
                return SelectionResult(
                    action="SILENCE", voice_allowed=False, reason_code="PASS_DUPLICATE_FG_TTL",
                    reasons=[f"重複抑制(jaccard={jacc:.2f}, bm25={bm25:.2f}, sem={sem:.2f})"], text="",
                    emotion="none", animation_id="idle_alive", should_defer=False,
                    chosen_candidate=cand, chosen_score=score,
                )

        # Gate 7: Speak threshold (with activity focus & outcome fast-path adjustment)
        threshold = c.speak_threshold
        if is_major_event:
            threshold = max(0.32, threshold - 0.12)
        if packet.activity == "勉強":
            threshold += c.study_focus_penalty
        elif packet.activity == "読書":
            threshold += c.reading_focus_penalty
        if c.enable_conversation_momentum and conversation.state.closure_state == "WINDING_DOWN" and not is_major_event:
            threshold += 0.14
        if not c.enable_thought_separation:
            threshold = 0.22

        if score < threshold:
            anim = self._pick_silent_gesture(
                now=now, emotion=emo, intent=cand.intent, activity=packet.activity,
                arousal=emotion_state.arousal, score=score, opinion_revised=opinion_revised,
                dominant_cue=packet.dominant_cue, salience=packet.salience,
            )
            should_defer = score >= c.defer_threshold
            action = "BODY_GESTURE" if anim != "idle_alive" else ("DEFER" if should_defer else "SILENCE")
            return SelectionResult(
                action=action, voice_allowed=False, reason_code="PASS_BELOW_SPEAK_THRESHOLD",
                reasons=[f"スコア{score:.2f}<閾値{threshold:.2f}"], text="", emotion=emo,
                animation_id=anim, should_defer=should_defer, chosen_candidate=cand, chosen_score=score,
            )

        # Emit!
        if cand.intent == "question":
            action = "QUESTION"
        elif len(cand.text) <= 18:
            action = "SHORT_REACTION"
        else:
            action = "SPEAK"
        anim = select_animation(
            action=action, emotion=emo, intent=cand.intent, activity=packet.activity,
            arousal=emotion_state.arousal, opinion_revised=opinion_revised, hint=cand.animation_hint,
        )
        return SelectionResult(
            action=action,
            voice_allowed=True,
            reason_code="CHAT_DELIVERED",
            reasons=[f"スコア{score:.2f}>=閾値{threshold:.2f}"],
            text=cand.text,
            emotion=emo,
            animation_id=anim,
            should_defer=False,
            chosen_candidate=cand,
            chosen_score=score,
        )
