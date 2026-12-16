"""Multi-candidate non-verbal persona expression selector using all 53 real Engawa animations (Section 5).

Generates multiple candidate behavioral expressions per tick (speech, silent smile, curious lean,
startled glance, boredom shift, moved silence, think-then-speak defer, quiet focus companionship)
and selects according to persona, emotion, focus, and context.
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Any

from .animations import ALL_ANIMATION_IDS, select_animation
from .types import DriveAndMoodState, PerceptionPacket, clamp


@dataclass(frozen=True)
class ExpressionCandidate:
    kind: str  # SPEAK | SILENT_SMILE | CURIOUS_LEAN | STARTLED_GLANCE | BORED_SHIFT | MOVED_SILENCE | THINK_DEFER | QUIET_FOCUS
    action: str
    animation_id: str
    emotion: str
    score: float
    rationale: str


def build_expression_candidates(
    *,
    packet: PerceptionPacket,
    emotion_state: DriveAndMoodState,
    top_speech_score: float,
    speech_allowed: bool,
    speak_threshold: float,
    defer_threshold: float,
    user_focus_level: float,
    boredom_streak: int,
    opinion_revised: bool,
    fallback_emotion: str,
) -> list[ExpressionCandidate]:
    """Generate and rank multiple expressive candidates for the same scene event."""
    cands: list[ExpressionCandidate] = []
    cue = packet.dominant_cue
    emo = fallback_emotion or "none"

    # 1. Overt speech candidate (when permitted and strong enough)
    if speech_allowed and top_speech_score >= speak_threshold:
        anim = select_animation(
            action="SPEAK",
            emotion=emo,
            intent="react",
            activity=packet.activity,
            arousal=emotion_state.arousal,
            opinion_revised=opinion_revised,
            silent=False,
        )
        cands.append(
            ExpressionCandidate(
                kind="SPEAK",
                action="SPEAK",
                animation_id=anim,
                emotion=emo,
                score=round(clamp(top_speech_score), 4),
                rationale="十分な情報価値と自然な発話タイミングが揃ったため声に出して共有",
            )
        )

    # 2. Moved / sad silent gaze (感動して静かに見つめる)
    if cue in ("moved", "sad") or emo in ("moved", "sad"):
        s = clamp(0.68 + 0.25 * packet.importance - (0.15 if speech_allowed and top_speech_score >= speak_threshold + 0.12 else 0.0))
        anim = "book_sad" if (cue == "sad" and packet.activity == "読書") else "emotional_silence"
        cands.append(
            ExpressionCandidate(
                kind="MOVED_SILENCE",
                action="BODY_GESTURE",
                animation_id=anim,
                emotion=cue if cue in ("moved", "sad") else emo,
                score=round(s, 4),
                rationale="感動・切なさの余韻を邪魔せず静かに見つめて共鳴する",
            )
        )

    # 3. Startled glance toward user (驚いてユーザーの方を向く)
    if cue in ("surprise", "scared") or packet.surprise >= 0.48 or opinion_revised:
        s = clamp(0.62 + 0.28 * max(packet.surprise, packet.importance))
        anim = "realization" if opinion_revised else ("startled" if emotion_state.arousal >= 0.68 else "surprise")
        cands.append(
            ExpressionCandidate(
                kind="STARTLED_GLANCE",
                action="BODY_GESTURE",
                animation_id=anim,
                emotion="surprise",
                score=round(s, 4),
                rationale="予想外の展開に驚き、言葉を遮らず視線と動作で反応する",
            )
        )

    # 4. Curious lean into screen (気になる場面で画面を覗き込む)
    if cue in ("interesting", "tense") or packet.salience >= 0.42 or emotion_state.curiosity >= 0.60:
        s = clamp(0.52 + 0.28 * packet.salience + 0.12 * emotion_state.curiosity)
        anim = "book_react" if packet.activity == "読書" else ("tense" if packet.tense else "curious_lean")
        cands.append(
            ExpressionCandidate(
                kind="CURIOUS_LEAN",
                action="BODY_GESTURE",
                animation_id=anim,
                emotion="worry" if packet.tense else "curious",
                score=round(s, 4),
                rationale="気になる変化や伏線に気づき、画面をそっと覗き込む",
            )
        )

    # 5. Silent warm smile (言葉にせず微笑む)
    if cue in ("win", "funny", "music") or emotion_state.valence >= 0.28:
        s = clamp(0.46 + 0.24 * max(0.0, emotion_state.valence) + (0.18 if cue in ("funny", "music") else 0.0))
        anim = "laugh_shoulder" if cue == "funny" else ("head_bob" if cue == "music" else "nod")
        cands.append(
            ExpressionCandidate(
                kind="SILENT_SMILE",
                action="BODY_GESTURE",
                animation_id=anim,
                emotion="funny" if cue == "funny" else ("music" if cue == "music" else "happy"),
                score=round(s, 4),
                rationale="言葉を重ねず穏やかな微笑み・うなずきで空気を共有する",
            )
        )

    # 6. Think-then-speak deferral (考え事をしてから話しかける)
    if top_speech_score >= defer_threshold and not (speech_allowed and top_speech_score >= speak_threshold):
        cands.append(
            ExpressionCandidate(
                kind="THINK_DEFER",
                action="DEFER",
                animation_id="curious_lean" if packet.salience >= 0.35 else "idle_alive",
                emotion="curious",
                score=round(clamp(top_speech_score + 0.06), 4),
                rationale="心の中で思考を熟成させ、落ち着いた区切りで自然に切り出す",
            )
        )

    # 7. Boredom autonomous shift (退屈した際に別の行動を取る: お茶・伸び・辺りを見回す)
    if boredom_streak >= 3 and not packet.privacy_blocked and user_focus_level < 0.72:
        cycle = ("tea", "stretch", "look_around", "rest")
        anim = cycle[boredom_streak % len(cycle)]
        cands.append(
            ExpressionCandidate(
                kind="BORED_SHIFT",
                action="BODY_GESTURE",
                animation_id=anim,
                emotion="none",
                score=round(clamp(0.56 + 0.06 * min(5, boredom_streak)), 4),
                rationale="変化の少ない時間が続いたため、お茶や伸びなど自律的な別行動をとる",
            )
        )

    # 8. Quiet focus companionship (ユーザーが集中している間は静かに過ごす)
    quiet_s = clamp(0.42 + 0.45 * user_focus_level + (0.25 if (packet.activity in ("勉強", "読書") or packet.media_dialogue or packet.tense) else 0.0))
    quiet_anim = "read" if packet.activity in ("読書", "勉強") else "idle_alive"
    cands.append(
        ExpressionCandidate(
            kind="QUIET_FOCUS",
            action="SILENCE",
            animation_id=quiet_anim if quiet_anim in ALL_ANIMATION_IDS else "idle_alive",
            emotion="none",
            score=round(quiet_s, 4),
            rationale="利用者の集中や静かな空気を尊重して傍らで静かに過ごす",
        )
    )

    cands.sort(key=lambda c: c.score, reverse=True)
    return cands


def serialize_expression_candidates(cands: list[ExpressionCandidate], limit: int = 4) -> list[dict[str, Any]]:
    return [
        {
            "kind": c.kind,
            "action": c.action,
            "animation_id": c.animation_id,
            "emotion": c.emotion,
            "score": c.score,
            "rationale": c.rationale,
        }
        for c in cands[:limit]
    ]
