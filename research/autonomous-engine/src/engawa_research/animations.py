"""Exact catalog of the 53 restored Engawa animations (16 base + 37 expansion).

Verified against:
  - engawa/app/src/main/assets/engawa/manifest-light.json
  - engawa/app/src/main/assets/engawa/expansion/manifest-expansion.json
"""
from __future__ import annotations

BASE_ANIMATIONS: tuple[str, ...] = (
    "idle_alive",
    "interesting",
    "laugh",
    "lose",
    "music",
    "pet",
    "read",
    "rest",
    "sad",
    "sleep",
    "stretch",
    "surprise",
    "tea",
    "tense",
    "walk",
    "win",
)

EXPANSION_ANIMATIONS: tuple[str, ...] = (
    "angry",
    "angry_big",
    "book_react",
    "book_sad",
    "cry",
    "curious_lean",
    "dance",
    "dance_excited",
    "debate",
    "emotional_silence",
    "explain",
    "frustrated",
    "head_bob",
    "head_shake",
    "hide_peek",
    "laugh_hard",
    "laugh_shoulder",
    "lifted",
    "look_around",
    "moved",
    "music_end",
    "nervous",
    "nod",
    "pet_shy",
    "realization",
    "sad",  # present in both base & expansion manifests; expansion key count is 37
    "scared_watch",
    "sit_down",
    "stand_up",
    "startled",
    "tea_hot",
    "ticklish",
    "trembling",
    "victory",
    "victory_comeback",
    "victory_double_jump",
    "walk_left",
)

ALL_ANIMATION_IDS: frozenset[str] = frozenset(BASE_ANIMATIONS) | frozenset(EXPANSION_ANIMATIONS)
BASE_COUNT = len(BASE_ANIMATIONS)  # 16
EXPANSION_COUNT = len(EXPANSION_ANIMATIONS)  # 37 (total clip definitions = 53)


def select_animation(
    *,
    action: str,
    emotion: str,
    intent: str,
    activity: str,
    arousal: float,
    opinion_revised: bool = False,
    silent: bool = False,
    hint: str = "",
) -> str:
    """Map semantic decision + emotion + context to a real Engawa animation ID."""
    if hint in ALL_ANIMATION_IDS and not silent:
        return hint

    if opinion_revised:
        return "realization"

    if intent == "opinion_disagree":
        return "head_shake" if silent else "debate"
    if intent in ("opinion_form", "opinion_hold"):
        return "curious_lean" if silent else "explain"
    if intent == "question":
        return "curious_lean" if silent else "interesting"
    if intent == "resurface":
        return "nod" if silent else "explain"
    if intent == "closure":
        return "nod" if activity != "自動" else "rest"
    if intent == "reflection":
        return "realization" if arousal > 0.45 else "emotional_silence"

    emo = (emotion or "none").lower()
    if silent or action == "BODY_GESTURE":
        if emo in ("happy", "joy", "win"):
            return "nod" if arousal < 0.55 else "victory"
        if emo == "funny":
            return "laugh_shoulder"
        if emo == "surprise":
            return "startled" if arousal > 0.72 else "surprise"
        if emo == "sad":
            return "book_sad" if activity == "読書" else "emotional_silence"
        if emo == "moved":
            return "emotional_silence"
        if emo == "angry":
            return "head_shake"
        if emo == "scared":
            return "scared_watch"
        if emo in ("tense", "worry"):
            return "tense" if arousal > 0.5 else "nervous"
        if emo == "frustrated":
            return "frustrated"
        if emo == "curious":
            return "book_react" if activity == "読書" else "curious_lean"
        if emo == "music" or activity == "音楽":
            return "head_bob"
        if activity == "読書":
            return "read"
        return "idle_alive"

    if emo in ("happy", "joy", "win"):
        if activity == "ゲーム" and arousal >= 0.75:
            return "victory_comeback"
        if arousal >= 0.62:
            return "victory"
        return "win"
    if emo == "funny":
        return "laugh_hard" if arousal >= 0.65 else "laugh"
    if emo == "surprise":
        return "startled" if arousal >= 0.78 else "surprise"
    if emo == "sad":
        return "book_sad" if activity == "読書" else ("cry" if arousal >= 0.7 else "sad")
    if emo == "moved":
        return "moved"
    if emo == "angry":
        return "angry_big" if arousal >= 0.78 else "angry"
    if emo == "disappointed":
        return "head_shake"
    if emo == "scared":
        return "scared_watch"
    if emo == "worry":
        return "nervous"
    if emo == "frustrated":
        return "frustrated"
    if emo == "shy":
        return "pet_shy"
    if emo == "curious":
        return "interesting"
    if emo == "music" or activity == "音楽":
        return "dance" if arousal >= 0.65 else "music"
    return "idle_alive"
