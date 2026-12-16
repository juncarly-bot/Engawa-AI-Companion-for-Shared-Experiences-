"""M8 (v2): Conversation arc (IDLE/OPENING/ENGAGED/CLIMAX/WINDING_DOWN/CLOSED),
continuous user focus estimation, topic fatigue, long-absence reunion, and preemption.

Clean-room design references:
  - N.E.K.O `gate-chain.md` (Apache-2.0, c16203a3): 3-key turn ownership preemption guard,
    user-directive enforcement.
  - kairos-agent `heartbeat.py` (MIT, 9cbf47b8): pre-send user return check & quiet-night short-circuit.
  - Engawa v2 original: 6-stage conversation arc, continuous user focus tracker,
    post-avoid brief quiet guard, topic fatigue shift, and multi-day absence reunion handling.
"""
from __future__ import annotations

import re
from collections import deque
from dataclasses import dataclass, field
from typing import Literal

from ..types import EngineConfig, clamp

_CLOSURE_RE = re.compile(r"おやすみ|またあとで|また明日|じゃあね|バイバイ|休憩する|そろそろ寝|もう終わ|集中するね|静かにして")
_SHORT_DISENGAGE_RE = re.compile(r"^(ふーん|へー|そうなんだ|うん|了解|ok|りょ|あー|なるほど)[。！!？?]*$", re.I)
_ENGAGED_RE = re.compile(r"[？?]|どう思う|なんで|わかる|好き|すごい|もっと|本当|確かに|面白い|ありがとう|ね！|よな|だね")

ArcStage = Literal["IDLE", "OPENING", "ENGAGED", "CLIMAX", "WINDING_DOWN", "CLOSED"]


@dataclass
class ConversationState:
    momentum: float = 0.25
    arc_stage: ArcStage = "IDLE"
    user_focus_level: float = 0.25
    reunion_detected: bool = False
    consecutive_unanswered: int = 0
    closure_state: Literal["OPEN", "WINDING_DOWN", "CLOSED"] = "OPEN"
    active_topic_key: str = ""
    topic_turns: int = 0
    last_user_engagement_ts: float = -1e9
    last_proactive_ts: float = -1e9
    last_any_speech_ts: float = -1e9
    last_t: float = 0.0
    speech_id: int = 0
    round_id: int = 0
    quiet_until_ts: float = -1e9
    avoid_quiet_until_ts: float = -1e9
    banned_keywords: set[str] = field(default_factory=set)
    recent_utterance_ts: deque[float] = field(default_factory=lambda: deque(maxlen=64))
    recent_spoken_texts: deque[str] = field(default_factory=lambda: deque(maxlen=32))


class ConversationModule:
    """M8 (v2): Tracks conversation arc, user focus, natural closure, topic fatigue, and preemption."""

    def __init__(self, config: EngineConfig) -> None:
        self.config = config
        self.state = ConversationState()

    def advance(
        self,
        t_sec: float,
        *,
        user_text: str,
        user_directive: str,
        session_changed: bool,
        activity: str = "自動",
        media_dialogue: bool = False,
        tense: bool = False,
    ) -> bool:
        """Advance conversation arc, focus tracker & directives. Returns True on user closure."""
        s = self.state
        dt_sec = max(0.0, t_sec - s.last_t) if s.last_t > 0 else 0.0
        dt_min = dt_sec / 60.0
        s.reunion_detected = bool(s.last_t > 0 and dt_sec >= self.config.reunion_gap_sec)

        if session_changed or s.reunion_detected:
            s.closure_state = "OPEN"
            s.consecutive_unanswered = 0
            s.momentum = 0.30 if s.reunion_detected else max(0.25, s.momentum * 0.5)
            s.quiet_until_ts = -1e9
            s.avoid_quiet_until_ts = -1e9
            s.topic_turns = 0
            s.arc_stage = "OPENING" if s.reunion_detected else "IDLE"

        s.last_t = t_sec
        if self.config.enable_conversation_momentum and not (session_changed or s.reunion_detected):
            s.momentum = clamp(s.momentum * max(0.15, 1.0 - dt_min * self.config.momentum_decay_per_min), 0.05, 1.0)
            if s.closure_state == "WINDING_DOWN" and dt_min >= 8.0:
                s.closure_state = "OPEN"
                s.arc_stage = "IDLE"

        # Continuous user focus estimation
        base_focus = {"勉強": 0.80, "読書": 0.60, "ゲーム": 0.50, "動画": 0.40, "音楽": 0.30, "雑談": 0.15}.get(activity, 0.25)
        if media_dialogue:
            base_focus = max(base_focus, 0.72)
        if tense:
            base_focus = max(base_focus, 0.82)
        if user_text and user_text.strip():
            base_focus *= 0.45
        s.user_focus_level = round(clamp(0.65 * base_focus + 0.35 * s.user_focus_level), 4)

        # Prune utterances older than 10 minutes
        while s.recent_utterance_ts and t_sec - s.recent_utterance_ts[0] > 600.0:
            s.recent_utterance_ts.popleft()

        # Apply explicit user directives
        if user_directive:
            d = user_directive.strip()
            if d == "quiet":
                s.quiet_until_ts = max(s.quiet_until_ts, t_sec + 1800.0)
                s.closure_state = "CLOSED"
                s.arc_stage = "CLOSED"
            elif d.startswith("avoid:"):
                kw = d.split(":", 1)[1].strip()
                if kw:
                    s.banned_keywords.add(kw)
                # Brief respectful beat right after a topic-avoid directive (fixes v1 test_054)
                s.avoid_quiet_until_ts = max(s.avoid_quiet_until_ts, t_sec + self.config.avoid_directive_cooldown_sec)
            elif d == "resume":
                s.quiet_until_ts = -1e9
                s.avoid_quiet_until_ts = -1e9
                s.closure_state = "OPEN"
                s.arc_stage = "OPENING"

        is_closure = False
        if user_text and user_text.strip():
            txt = user_text.strip()
            s.speech_id += 1
            s.last_user_engagement_ts = t_sec
            s.consecutive_unanswered = 0
            if _CLOSURE_RE.search(txt):
                is_closure = True
                if self.config.enable_conversation_momentum:
                    s.closure_state = "CLOSED"
                    s.arc_stage = "CLOSED"
                    s.momentum = 0.08
                    if "静かにして" in txt or "集中" in txt:
                        s.quiet_until_ts = max(s.quiet_until_ts, t_sec + 1200.0)
            elif _SHORT_DISENGAGE_RE.match(txt) and self.config.enable_conversation_momentum:
                s.momentum = clamp(s.momentum * 0.45, 0.05, 1.0)
                s.closure_state = "WINDING_DOWN"
                s.arc_stage = "WINDING_DOWN"
            elif _ENGAGED_RE.search(txt):
                s.momentum = clamp(s.momentum + 0.38, 0.05, 1.0)
                s.closure_state = "OPEN"
                s.arc_stage = "CLIMAX" if s.momentum >= 0.72 else "ENGAGED"
            else:
                s.momentum = clamp(s.momentum + 0.22, 0.05, 1.0)
                s.closure_state = "OPEN"
                s.arc_stage = "ENGAGED" if s.momentum >= 0.38 else "OPENING"
        else:
            self._sync_arc_stage()

        return is_closure

    def _sync_arc_stage(self) -> None:
        s = self.state
        if s.closure_state == "CLOSED":
            s.arc_stage = "CLOSED"
        elif s.closure_state == "WINDING_DOWN":
            s.arc_stage = "WINDING_DOWN"
        elif s.momentum >= 0.74:
            s.arc_stage = "CLIMAX"
        elif s.momentum >= 0.42:
            s.arc_stage = "ENGAGED"
        elif s.momentum >= 0.22:
            s.arc_stage = "OPENING"
        else:
            s.arc_stage = "IDLE"

    def claim_proactive_round(self) -> tuple[int, int, float]:
        self.state.round_id += 1
        return (self.state.speech_id, self.state.round_id, self.state.last_user_engagement_ts)

    def is_preempted(self, claim: tuple[int, int, float], *, simulated_preempt: bool) -> bool:
        if simulated_preempt:
            return True
        return claim != (self.state.speech_id, self.state.round_id, self.state.last_user_engagement_ts)

    def matches_user_ban(self, text: str, topic_key: str) -> bool:
        for kw in self.state.banned_keywords:
            if kw in text or kw in topic_key:
                return True
        return False

    def in_avoid_cooldown(self, t_sec: float) -> bool:
        return t_sec < self.state.avoid_quiet_until_ts

    def is_topic_fatigued(self, topic_key: str) -> bool:
        return bool(
            self.config.enable_conversation_momentum
            and topic_key
            and topic_key == self.state.active_topic_key
            and self.state.topic_turns >= self.config.topic_fatigue_turns
        )

    def effective_cooldown_sec(self) -> float:
        base = self.config.base_cooldown_sec
        if not self.config.enable_conversation_momentum:
            return base
        backoff = 1.9 ** min(4, self.state.consecutive_unanswered)
        momentum_factor = 1.0 - 0.28 * self.state.momentum
        focus_factor = 1.0 + 0.35 * max(0.0, self.state.user_focus_level - 0.55)
        return base * backoff * momentum_factor * focus_factor

    def in_quiet_directive(self, t_sec: float) -> bool:
        return t_sec < self.state.quiet_until_ts

    def quiet_gap_sec(self, t_sec: float) -> float:
        last = max(self.state.last_user_engagement_ts, self.state.last_any_speech_ts)
        if last < -1e8:
            return 999.0
        return max(0.0, t_sec - last)

    def recent_utterance_count(self) -> int:
        return len(self.state.recent_utterance_ts)

    def record_emitted(self, t_sec: float, text: str, topic_key: str, *, proactive: bool) -> None:
        s = self.state
        s.last_any_speech_ts = t_sec
        s.recent_utterance_ts.append(t_sec)
        s.recent_spoken_texts.append(text)
        if topic_key and topic_key == s.active_topic_key:
            s.topic_turns += 1
        else:
            s.active_topic_key = topic_key
            s.topic_turns = 1
        if proactive:
            s.last_proactive_ts = t_sec
            s.consecutive_unanswered += 1
            if self.config.enable_conversation_momentum and s.consecutive_unanswered > self.config.max_unanswered_proactive:
                s.closure_state = "WINDING_DOWN"
                s.arc_stage = "WINDING_DOWN"
        self._sync_arc_stage()
