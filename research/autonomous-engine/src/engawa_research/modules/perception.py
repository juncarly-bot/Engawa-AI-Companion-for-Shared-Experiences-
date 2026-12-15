"""M1: Persistent perception & attention.

Clean-room design references:
  - AIRI `temporal-detector.ts` (MIT, 1dc68377): pure sliding/tumbling window counters.
  - AIRI `attention-handler.ts` (MIT, 1dc68377): decaying attention + trigger-word boost (deterministic).
  - Existing Engawa `Cognition.java` / `ContextEngine.java` / `MiruAttentionSignals.java`.
  - N.E.K.O `gate-chain.md` (Apache-2.0, c16203a3): fail-closed privacy screen gate.
"""
from __future__ import annotations

import hashlib
import re
from dataclasses import dataclass

from ..types import (
    PROTECTED_APP_RE,
    EngineConfig,
    ObservationTick,
    PerceptionPacket,
    clamp,
    cjk_tokens,
)

_OUTCOME_WIN_RE = re.compile(r"勝利|クリア|撃破|優勝|達成|合格|取り戻した|和解|\bvictory\b|\bwin\b", re.I)
_OUTCOME_LOSS_RE = re.compile(r"敗北|ゲームオーバー|GAME OVER|失敗|やられた|全滅|裏切|連行|\bdefeat\b|\blose\b", re.I)
_SURPRISE_RE = re.compile(r"！？|!?\?|人質|脅されて|いない|正体|消えた|真犯人|実は|密会|秘密|なんと|逆転")
_FUNNY_RE = re.compile(r"ふふ|笑|爆笑|焦げ|うっかり|まさかの|チョコを投入|ハプニング|ギャグ")
_SAD_RE = re.compile(r"泣いて|涙|悲し|別れ|寂し|切な|どうして|失った|ひとり")
_MOVED_RE = re.compile(r"ありがとう|約束する|再び灯|和解|救われた|感動|よかった|届いた|誇り")
_ANGRY_RE = re.compile(r"許せない|売れば金|俺のもの|最低|甘え|黙れ|怒り|理不尽")
_SCARED_RE = re.compile(r"怖い|足音|暗闇|ホラー|震え|悲鳴|不気味|物音")
_SCORE_RE = re.compile(r"(?:score|スコア|得点|コンボ|hp|記録)\s*[:：x×]?\s*(\d+)", re.I)


@dataclass(frozen=True)
class TemporalWindowState:
    """Immutable sliding/tumbling counter state (AIRI temporal-detector concept)."""
    slot_sec: float
    window_sec: float
    counts: tuple[int, ...]
    head: int
    total: int
    last_slot: int
    last_fire_window: int | None = None

    @classmethod
    def create(cls, window_sec: float, slot_sec: float = 1.0) -> "TemporalWindowState":
        n = max(1, int(round(window_sec / max(0.1, slot_sec))))
        return cls(slot_sec=slot_sec, window_sec=window_sec, counts=(0,) * n, head=0, total=0, last_slot=-1)

    def advance_and_add(self, t_sec: float, threshold: int, tumbling: bool = True) -> tuple[bool, "TemporalWindowState"]:
        cur_slot = int(t_sec // self.slot_sec)
        n = len(self.counts)
        if self.last_slot < 0 or cur_slot - self.last_slot >= n:
            counts = [0] * n
            head = 0
            total = 0
        elif cur_slot > self.last_slot:
            counts = list(self.counts)
            head = self.head
            total = self.total
            for _ in range(cur_slot - self.last_slot):
                head = (head + 1) % n
                total = max(0, total - counts[head])
                counts[head] = 0
        else:
            counts = list(self.counts)
            head = self.head
            total = self.total

        counts[head] += 1
        total += 1
        win_idx = int(t_sec // self.window_sec)
        if tumbling:
            fired = total >= threshold and self.last_fire_window != win_idx
            next_fire = win_idx if fired else self.last_fire_window
        else:
            fired = total >= threshold
            next_fire = win_idx if fired else self.last_fire_window
        return fired, TemporalWindowState(
            slot_sec=self.slot_sec,
            window_sec=self.window_sec,
            counts=tuple(counts),
            head=head,
            total=total,
            last_slot=max(self.last_slot, cur_slot),
            last_fire_window=next_fire,
        )


def _hamming_hex(a: str, b: str) -> int:
    if not a or not b:
        return 0
    try:
        return (int(a, 16) ^ int(b, 16)).bit_count()
    except ValueError:
        return 0 if a == b else 16


def _infer_cue(text: str, audio_cats: set[str], activity: str, tense: bool) -> str:
    if _OUTCOME_WIN_RE.search(text) and "裏切" not in text:
        if "和解" in text or "再び灯" in text:
            return "moved"
        return "win"
    if _OUTCOME_LOSS_RE.search(text):
        return "loss"
    if _MOVED_RE.search(text):
        return "moved"
    if _SAD_RE.search(text) or "泣き声" in audio_cats:
        return "sad"
    if _ANGRY_RE.search(text):
        return "angry"
    if _SCARED_RE.search(text):
        return "scared"
    if _FUNNY_RE.search(text) or "笑い声" in audio_cats:
        return "funny"
    if _SURPRISE_RE.search(text) or "爆発音" in audio_cats or "警報音" in audio_cats:
        return "surprise"
    if "歓声" in audio_cats or "拍手" in audio_cats:
        return "win"
    if tense:
        return "tense"
    if "音楽" in audio_cats or activity == "音楽":
        return "music"
    if "？" in text or "?" in text or "鍵" in text or "伏線" in text or "理由" in text:
        return "interesting"
    return "none"


class PerceptionModule:
    """M1: Fuses screen/frame/subtitle/audio/user cues with strict privacy gating."""

    def __init__(self, config: EngineConfig) -> None:
        self.config = config
        self._window = TemporalWindowState.create(config.burst_window_sec, slot_sec=1.0)
        self._last_frame_hash = ""
        self._last_obs_text = ""
        self._last_score = ""
        self._last_t: float | None = None
        self._user_until = -1e9
        self._dialogue_until = -1e9
        self._tense_until = -1e9
        self._seen_fingerprints: dict[str, tuple[float, int]] = {}
        self._attention = 0.45

    def process(self, tick: ObservationTick, persona_interests: set[str] | None = None) -> PerceptionPacket:
        t = tick.t_sec
        dt = 0.0 if self._last_t is None else max(0.0, t - self._last_t)
        self._last_t = t

        privacy_blocked = bool(
            tick.is_protected_screen
            or not tick.external_transmission_allowed
            or PROTECTED_APP_RE.search(tick.app or "")
        )
        external_allowed = not privacy_blocked

        # Decay attention deterministically
        self._attention = clamp(
            self._attention * max(0.2, 1.0 - (dt / 60.0) * self.config.attention_decay_per_min),
            0.20,
            1.0,
        )

        # User speaking hold
        if tick.user_speaking:
            self._user_until = max(self._user_until, t + self.config.user_hold_sec)
        user_speaking = tick.user_speaking or (t < self._user_until)

        if privacy_blocked:
            # Fail-closed: strip screen/subtitle/frame/audio observation completely
            return PerceptionPacket(
                tick_id=tick.tick_id,
                t_sec=t,
                activity="自動",
                work="",
                story_pos=-1,
                privacy_blocked=True,
                external_allowed=False,
                salience=0.0,
                novelty=0.0,
                importance=0.0,
                burst_fired=False,
                is_meaningful=False,
                is_scene_cut=False,
                has_outcome=False,
                has_audio_visual=False,
                user_speaking=user_speaking,
                media_dialogue=False,
                tense=False,
                attention_level=self._attention,
                entities=[],
                topics=[],
                observation_text="",
                audio_summary="",
                scene_description="",
                dominant_cue="none",
                evidence_signals=[],
            )

        audio_cats = {a.category for a in tick.audio_events if a.score >= 0.4}
        salient_audio = bool(audio_cats & {"歓声", "拍手", "警報音", "爆発音", "笑い声", "泣き声"})
        audio_summary = "・".join(sorted(audio_cats)) if audio_cats else ""

        if tick.media_dialogue or "会話" in audio_cats:
            self._dialogue_until = max(self._dialogue_until, t + self.config.dialogue_hold_sec)
        if tick.tense or ("警報音" in audio_cats) or ("爆発音" in audio_cats):
            self._tense_until = max(self._tense_until, t + self.config.tense_hold_sec)

        media_dialogue = tick.media_dialogue or (t < self._dialogue_until)
        tense = tick.tense or (t < self._tense_until)

        frame_hash = tick.frame.frame_hash if tick.frame else ""
        scene_desc = tick.frame.scene_description if tick.frame else ""
        is_scene_cut = bool(frame_hash and self._last_frame_hash and _hamming_hex(frame_hash, self._last_frame_hash) >= 6)
        if frame_hash:
            self._last_frame_hash = frame_hash

        parts = [p.strip() for p in (tick.subtitle, tick.screen_text, scene_desc) if p and p.strip()]
        obs_text = " / ".join(parts)

        # Fingerprint deduplication (MiruAttentionSignals style)
        fp = hashlib.md5(f"{tick.app}|{tick.work}|{obs_text[:120]}".encode("utf-8")).hexdigest()[:12]
        expired = [k for k, (ts, _) in self._seen_fingerprints.items() if t - ts > self.config.dedup_window_sec]
        for k in expired:
            del self._seen_fingerprints[k]

        repeat_count = 0
        if obs_text:
            prev = self._seen_fingerprints.get(fp)
            if prev is not None:
                repeat_count = prev[1] + 1
            self._seen_fingerprints[fp] = (t, repeat_count)

        # Novelty from token overlap vs immediately previous tick
        if not obs_text:
            novelty = 0.0
        elif not self._last_obs_text:
            novelty = 0.85
        else:
            prev_tok = cjk_tokens(self._last_obs_text)
            cur_tok = cjk_tokens(obs_text)
            overlap = len(prev_tok & cur_tok) / max(1, len(prev_tok | cur_tok))
            novelty = clamp(1.0 - overlap, 0.0, 1.0)
        if repeat_count > 0:
            novelty *= 0.25 ** min(3, repeat_count)
        if obs_text:
            self._last_obs_text = obs_text

        score_changed = False
        m_score = _SCORE_RE.search(obs_text)
        if m_score:
            if self._last_score and self._last_score != m_score.group(1):
                score_changed = True
            self._last_score = m_score.group(1)

        has_win = bool(_OUTCOME_WIN_RE.search(obs_text))
        has_loss = bool(_OUTCOME_LOSS_RE.search(obs_text))
        has_outcome = has_win or has_loss
        cue = _infer_cue(obs_text, audio_cats, tick.activity, tense)
        has_audio_visual = bool((is_scene_cut or has_outcome or novelty >= 0.45) and salient_audio)

        # Temporal window burst check
        burst_fired = False
        if self.config.enable_perception_window:
            if salient_audio or is_scene_cut or has_outcome or tick.evidence_signals or tick.open_question:
                burst_fired, self._window = self._window.advance_and_add(
                    t, self.config.burst_threshold, tumbling=True
                )

        # Compute base importance from multimodal content
        importance = 0.08 if obs_text else 0.0
        if has_outcome:
            importance += 0.50
        if cue in ("surprise", "moved", "angry", "sad", "scared", "funny"):
            importance += 0.34
        elif cue in ("interesting", "tense"):
            importance += 0.22
        elif cue == "music":
            importance += 0.16
        if salient_audio:
            importance += 0.18
        if has_audio_visual:
            importance += 0.12
        if score_changed:
            importance += 0.14
        if is_scene_cut and novelty >= 0.5:
            importance += 0.10
        if tick.evidence_signals:
            max_ev = max(e.strength for e in tick.evidence_signals if e.has_evidence) if any(e.has_evidence for e in tick.evidence_signals) else 0.0
            importance += 0.28 * max_ev
        if tick.open_question or tick.resolved_question:
            importance += 0.24
        if persona_interests:
            if any(it in obs_text or it in tick.topics for it in persona_interests):
                importance += 0.12
                self._attention = clamp(self._attention + 0.15)
        if tick.user_text:
            self._attention = clamp(self._attention + 0.30)
        importance = clamp(importance, 0.0, 1.0)

        # Combine into salience
        salience = 0.62 * importance + 0.24 * novelty + (0.14 if burst_fired else 0.0)
        if repeat_count > 0 and not has_outcome and not tick.evidence_signals:
            salience *= 0.35
        if not self.config.enable_perception_window:
            # Ablated perception: ignore temporal burst, novelty dedup, and multimodal fusion bonus
            salience = clamp(0.45 * importance + 0.35 * (0.6 if obs_text else 0.0), 0.0, 1.0)
        else:
            salience = clamp(salience, 0.0, 1.0)

        is_meaningful = bool(
            (obs_text and repeat_count == 0)
            or has_outcome
            or salient_audio
            or tick.evidence_signals
            or tick.open_question
            or tick.resolved_question
        )

        return PerceptionPacket(
            tick_id=tick.tick_id,
            t_sec=t,
            activity=tick.activity,
            work=tick.work,
            story_pos=tick.story_pos,
            privacy_blocked=False,
            external_allowed=external_allowed,
            salience=round(salience, 4),
            novelty=round(novelty, 4),
            importance=round(importance, 4),
            burst_fired=burst_fired,
            is_meaningful=is_meaningful,
            is_scene_cut=is_scene_cut,
            has_outcome=has_outcome,
            has_audio_visual=has_audio_visual,
            user_speaking=user_speaking,
            media_dialogue=media_dialogue,
            tense=tense,
            attention_level=round(self._attention, 4),
            entities=list(tick.entities),
            topics=list(tick.topics),
            observation_text=obs_text,
            audio_summary=audio_summary,
            scene_description=scene_desc,
            dominant_cue=cue,
            evidence_signals=list(tick.evidence_signals),
        )
