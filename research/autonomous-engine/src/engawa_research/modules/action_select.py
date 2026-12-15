"""M9: Action selection (speak / short_reaction / question / bubble / body_gesture / defer / silence).

Clean-room design references:
  - N.E.K.O `gate-chain.md` & `decisions.py` (Apache-2.0, c16203a3): ordered gate chain with
    explicit reason codes; user directives checked BEFORE writing to anti-repeat logs.
  - N.E.K.O `anti-repeat.md` (Apache-2.0, c16203a3): foreground-window TTL BM25 to prevent
    idle deadlock (dropped drafts never advance corpus, so TTL expires old foreground entries).
  - AIRI `spark-notify/schema.ts` (MIT, 1dc68377): explicit interrupt level (`force|soft|false`).
"""
from __future__ import annotations

import math
from collections import Counter, deque
from dataclasses import dataclass

from ..animations import select_animation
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
    """CJK bigram BM25 anti-repeat corpus with foreground-window TTL (prevents idle deadlock)."""

    def __init__(self, fg_ttl_sec: float, bg_capacity: int = 80, use_fg_ttl: bool = True) -> None:
        self.fg_ttl_sec = fg_ttl_sec
        self.use_fg_ttl = use_fg_ttl
        self._entries: deque[tuple[float, str, list[str]]] = deque(maxlen=bg_capacity)

    def add_committed(self, t_sec: float, text: str) -> None:
        """Call ONLY when a proactive utterance is actually emitted (and never banned)."""
        toks = token_list(text)
        if toks:
            self._entries.append((t_sec, text, toks))

    def score_bm25(self, draft: str, now: float, k1: float = 1.2, b: float = 0.75) -> float:
        q_toks = token_list(draft)
        if not q_toks or not self._entries:
            return 0.0
        bg_docs = [toks for _, _, toks in self._entries]
        if self.use_fg_ttl:
            fg_docs = [toks for ts, _, toks in self._entries if now - ts <= self.fg_ttl_sec]
        else:
            # Ablated (no FG TTL): freeze on last 6 committed docs forever -> reproduces idle deadlock
            fg_docs = [toks for _, _, toks in list(self._entries)[-6:]]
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
            (jaccard_similarity(draft, text) for ts, text, _ in self._entries if (not self.use_fg_ttl) or (now - ts <= window_sec)),
            default=0.0,
        )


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
    """M9: Ordered gate chain balancing responsiveness, restraint, and bodily expression."""

    def __init__(self, config: EngineConfig) -> None:
        self.config = config
        self.anti_repeat = FgTtlAntiRepeatCorpus(
            fg_ttl_sec=config.anti_repeat_fg_ttl_sec,
            use_fg_ttl=config.enable_anti_repeat_fg_ttl,
        )
        self._last_gesture_ts = -1e9
        self._last_gesture_id = ""

    def _gesture_ready(self, now: float, anim_id: str) -> bool:
        if now - self._last_gesture_ts < 12.0:
            return False
        if anim_id == self._last_gesture_id and now - self._last_gesture_ts < 45.0:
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
    ) -> str:
        if score < self.config.gesture_threshold and not opinion_revised and emotion in ("none", ""):
            return "idle_alive"
        anim = select_animation(
            action="BODY_GESTURE",
            emotion=emotion,
            intent=intent,
            activity=activity,
            arousal=arousal,
            opinion_revised=opinion_revised,
            silent=True,
        )
        if anim == "idle_alive" or not self._gesture_ready(now, anim):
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

        # Direct user reply path (user explicitly spoke/typed to companion)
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

        if not ranked_candidates:
            anim = self._pick_silent_gesture(
                now=now,
                emotion=fallback_emotion,
                intent="react",
                activity=packet.activity,
                arousal=emotion_state.arousal,
                score=packet.salience,
                opinion_revised=opinion_revised,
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
        emo = cand.emotion or fallback_emotion

        # Gate 2: User directive / quiet-directive (MUST precede anti-repeat logging!)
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

        # Gate 3: Preemption / user speaking
        if preempted or packet.user_speaking:
            anim = self._pick_silent_gesture(
                now=now, emotion=emo, intent=cand.intent, activity=packet.activity,
                arousal=emotion_state.arousal, score=score, opinion_revised=opinion_revised,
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

        # Ablation: when gate chain is disabled, skip restraint/interrupt/cooldown/anti-repeat checks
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

        # Gate 4: Media dialogue / tense climax / quiet hours / user distress
        if _is_quiet_hour(local_hour, c.quiet_hour_start, c.quiet_hour_end) and not packet.has_outcome and cand.priority != "critical":
            return SelectionResult(
                action="SILENCE", voice_allowed=False, reason_code="PASS_NIGHT_QUIET",
                reasons=["夜間静黙帯"], text="", emotion="none", animation_id="idle_alive",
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
            )
            should_defer = score >= c.defer_threshold
            action: ActionKind = "BODY_GESTURE" if anim != "idle_alive" else ("DEFER" if should_defer else "SILENCE")
            return SelectionResult(
                action=action, voice_allowed=False, reason_code=interrupt_block,
                reasons=["割り込み回避のため無言反応または保留"], text="", emotion=emo,
                animation_id=anim, should_defer=should_defer, chosen_candidate=cand, chosen_score=score,
            )

        # Gate 5: Closure / unanswered backoff / cooldown / 10-min rate cap
        if conversation.state.closure_state == "CLOSED":
            return SelectionResult(
                action="SILENCE", voice_allowed=False, reason_code="PASS_CLOSED",
                reasons=["会話収束済み"], text="", emotion="none", animation_id="idle_alive",
                should_defer=score >= c.defer_threshold, chosen_candidate=cand, chosen_score=score,
            )
        if (
            c.enable_conversation_momentum
            and conversation.state.consecutive_unanswered > c.max_unanswered_proactive
            and not packet.has_outcome
            and not opinion_revised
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
        cooldown = conversation.effective_cooldown_sec()
        if (
            now - conversation.state.last_proactive_ts < cooldown
            and not (packet.has_outcome and now - conversation.state.last_proactive_ts >= 15.0)
            and not opinion_revised
        ):
            anim = self._pick_silent_gesture(
                now=now, emotion=emo, intent=cand.intent, activity=packet.activity,
                arousal=emotion_state.arousal, score=score, opinion_revised=opinion_revised,
            )
            return SelectionResult(
                action="BODY_GESTURE" if anim != "idle_alive" else ("DEFER" if score >= c.defer_threshold else "SILENCE"),
                voice_allowed=False, reason_code="PASS_COOLDOWN",
                reasons=[f"クールダウン中({cooldown:.0f}s)"], text="", emotion=emo,
                animation_id=anim, should_defer=score >= c.defer_threshold,
                chosen_candidate=cand, chosen_score=score,
            )
        cap = c.utterances_per_10min_cap + (1 if packet.has_outcome or opinion_revised else 0)
        if conversation.recent_utterance_count() >= cap:
            return SelectionResult(
                action="DEFER" if score >= c.defer_threshold else "SILENCE",
                voice_allowed=False, reason_code="PASS_RATE_CAP",
                reasons=["10分間の上限到達"], text="", emotion=emo, animation_id="idle_alive",
                should_defer=score >= c.defer_threshold, chosen_candidate=cand, chosen_score=score,
            )

        # Gate 6: Anti-repeat (FG-TTL BM25 + Jaccard)
        jacc = self.anti_repeat.max_jaccard(cand.text, now)
        bm25 = self.anti_repeat.score_bm25(cand.text, now)
        if jacc >= c.anti_repeat_jaccard_max or bm25 >= c.anti_repeat_bm25_max:
            return SelectionResult(
                action="SILENCE", voice_allowed=False, reason_code="PASS_DUPLICATE_FG_TTL",
                reasons=[f"重複抑制(jaccard={jacc:.2f}, bm25={bm25:.2f})"], text="",
                emotion="none", animation_id="idle_alive", should_defer=False,
                chosen_candidate=cand, chosen_score=score,
            )

        # Gate 7: Speak threshold (with activity focus adjustment)
        threshold = c.speak_threshold
        if packet.activity == "勉強":
            threshold += c.study_focus_penalty
        elif packet.activity == "読書":
            threshold += c.reading_focus_penalty
        if c.enable_conversation_momentum and conversation.state.closure_state == "WINDING_DOWN":
            threshold += 0.14
        if not c.enable_thought_separation:
            # Ablated: speak whenever think succeeded without separate speak threshold
            threshold = 0.22

        if score < threshold:
            anim = self._pick_silent_gesture(
                now=now, emotion=emo, intent=cand.intent, activity=packet.activity,
                arousal=emotion_state.arousal, score=score, opinion_revised=opinion_revised,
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
