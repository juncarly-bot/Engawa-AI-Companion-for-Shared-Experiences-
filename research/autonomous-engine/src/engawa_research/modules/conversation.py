"""M8: Conversation momentum, unanswered backoff, natural closure, and turn ownership.

Clean-room design references:
  - N.E.K.O `gate-chain.md` (Apache-2.0, c16203a3): 3-key turn ownership preemption guard
    (`speech_id`, `round_id`, `last_user_engagement_ts`), user-directive enforcement.
  - kairos-agent `heartbeat.py` (MIT, 9cbf47b8): pre-send user return check & quiet-night short-circuit.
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


@dataclass
class ConversationState:
    momentum: float = 0.25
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
    banned_keywords: set[str] = field(default_factory=set)
    recent_utterance_ts: deque[float] = field(default_factory=lambda: deque(maxlen=64))
    recent_spoken_texts: deque[str] = field(default_factory=lambda: deque(maxlen=32))


class ConversationModule:
    """M8: Tracks conversational energy, natural wind-down, user directives, and preemption."""

    def __init__(self, config: EngineConfig) -> None:
        self.config = config
        self.state = ConversationState()

    def advance(self, t_sec: float, *, user_text: str, user_directive: str, session_changed: bool) -> bool:
        """Advance momentum & apply user directives. Returns True if user signaled closure."""
        s = self.state
        if session_changed:
            # New session clears prior wind-down/closure and unanswered streak, preserving explicit topic bans
            s.closure_state = "OPEN"
            s.consecutive_unanswered = 0
            s.momentum = max(0.25, s.momentum * 0.5)
            s.quiet_until_ts = -1e9

        dt_min = max(0.0, (t_sec - s.last_t) / 60.0) if s.last_t > 0 else 0.0
        s.last_t = t_sec
        if self.config.enable_conversation_momentum:
            s.momentum = clamp(s.momentum * max(0.15, 1.0 - dt_min * self.config.momentum_decay_per_min), 0.05, 1.0)
            if s.closure_state == "WINDING_DOWN" and dt_min >= 8.0:
                s.closure_state = "OPEN"

        # Prune utterances older than 10 minutes
        while s.recent_utterance_ts and t_sec - s.recent_utterance_ts[0] > 600.0:
            s.recent_utterance_ts.popleft()

        # Apply explicit user directives
        if user_directive:
            d = user_directive.strip()
            if d == "quiet":
                s.quiet_until_ts = max(s.quiet_until_ts, t_sec + 1800.0)
                s.closure_state = "CLOSED"
            elif d.startswith("avoid:"):
                kw = d.split(":", 1)[1].strip()
                if kw:
                    s.banned_keywords.add(kw)
            elif d == "resume":
                s.quiet_until_ts = -1e9
                s.closure_state = "OPEN"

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
                    s.momentum = 0.08
                    if "静かにして" in txt or "集中" in txt:
                        s.quiet_until_ts = max(s.quiet_until_ts, t_sec + 1200.0)
            elif _SHORT_DISENGAGE_RE.match(txt) and self.config.enable_conversation_momentum:
                s.momentum = clamp(s.momentum * 0.45, 0.05, 1.0)
                s.closure_state = "WINDING_DOWN"
            elif _ENGAGED_RE.search(txt):
                s.momentum = clamp(s.momentum + 0.38, 0.05, 1.0)
                s.closure_state = "OPEN"
            else:
                s.momentum = clamp(s.momentum + 0.22, 0.05, 1.0)
                s.closure_state = "OPEN"

        return is_closure

    def claim_proactive_round(self) -> tuple[int, int, float]:
        """Snapshot 3-key turn ownership before running thought generation."""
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

    def effective_cooldown_sec(self) -> float:
        base = self.config.base_cooldown_sec
        if not self.config.enable_conversation_momentum:
            return base
        # Exponential backoff when proactive remarks go unanswered; slightly shorter when highly engaged
        backoff = 1.9 ** min(4, self.state.consecutive_unanswered)
        momentum_factor = 1.0 - 0.28 * self.state.momentum
        return base * backoff * momentum_factor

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
