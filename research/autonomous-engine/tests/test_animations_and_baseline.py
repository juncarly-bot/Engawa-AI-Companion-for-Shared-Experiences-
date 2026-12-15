"""Verify animation catalog matches real Engawa manifests and baseline matches Java CompanionPolicy."""
from __future__ import annotations

import json
from pathlib import Path

from engawa_research.animations import (
    ALL_ANIMATION_IDS,
    BASE_ANIMATIONS,
    BASE_COUNT,
    EXPANSION_ANIMATIONS,
    EXPANSION_COUNT,
)
from engawa_research.baseline import java_focus_penalty, java_gate_threshold, java_speech_threshold, java_utterance_cap


def test_animation_catalog_matches_real_engawa_manifests():
    repo_root = Path(__file__).resolve().parents[3]
    m1_path = repo_root / "engawa/app/src/main/assets/engawa/manifest-light.json"
    m2_path = repo_root / "engawa/app/src/main/assets/engawa/expansion/manifest-expansion.json"
    m1 = set(json.loads(m1_path.read_text(encoding="utf-8"))["sourceManifest"]["animations"].keys())
    m2 = set(json.loads(m2_path.read_text(encoding="utf-8"))["animations"].keys())
    assert BASE_COUNT == 16 and set(BASE_ANIMATIONS) == m1
    assert EXPANSION_COUNT == 37 and set(EXPANSION_ANIMATIONS) == m2
    assert BASE_COUNT + EXPANSION_COUNT == 53
    assert ALL_ANIMATION_IDS == (m1 | m2)


def test_baseline_matches_java_companion_policy_formulas():
    # CompanionPolicy.gateThreshold(50) = 40 - 10 = 30; 動画 +10 = 40; lively = 30 - 12 = 18
    assert java_gate_threshold(50, "ゲーム", False) == 30
    assert java_gate_threshold(50, "動画", False) == 40
    assert java_gate_threshold(50, "動画", True) == 18
    # CompanionPolicy.speechThreshold(50, 0, 0.5, false) = 88 - 25 = 63; lively = 41
    assert java_speech_threshold(50, 0, 0.5, False) == 63
    assert java_speech_threshold(50, 0, 0.5, True) == 41
    assert java_focus_penalty("勉強", False) == 10
    assert java_focus_penalty("勉強", True) == 8
    assert java_utterance_cap("動画", False) == 2
    assert java_utterance_cap("動画", True) == 6


def test_calm_baseline_fairly_emits_on_high_salience_victory():
    from engawa_research import ObservationTick
    from engawa_research.baseline import EngawaBaselineAgent
    from engawa_research.types import AudioEvent

    ag = EngawaBaselineAgent(lively=False, frequency=50)
    d = ag.step(
        ObservationTick(
            tick_id="v1", session_id="s1", day=0, t_sec=120.0, local_hour=16,
            app="com.example.game", activity="ゲーム", work="G",
            screen_text="VICTORY! ボス撃破！新記録",
            audio_events=(AudioEvent("歓声", 0.95),),
            entities=("ボス",), topics=("ゲーム",),
        )
    )
    assert d.emits_text

