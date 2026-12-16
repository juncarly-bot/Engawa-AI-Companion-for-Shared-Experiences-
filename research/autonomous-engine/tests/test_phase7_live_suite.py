"""Phase 7 regression tests: non-verbal multi-candidate selection, cost-free quality metric, blinded dashboard, and JSON fallback resilience."""
from __future__ import annotations

import json
from pathlib import Path

from engawa_research.animations import ALL_ANIMATION_IDS
from engawa_research.dashboard_phase7 import render_tick_html
from engawa_research.llm.cache import DeepSeekCache
from engawa_research.llm.client import DeepSeekClient, DeepSeekClientConfig
from engawa_research.nonverbal import build_expression_candidates
from engawa_research.types import DriveAndMoodState, PerceptionPacket


def _make_pkt(tick_id: str, activity: str, salience: float, cue: str, text: str) -> PerceptionPacket:
    return PerceptionPacket(
        tick_id=tick_id,
        t_sec=100.0,
        activity=activity,
        work="『テスト』",
        story_pos=1,
        privacy_blocked=False,
        external_allowed=True,
        salience=salience,
        novelty=salience,
        importance=salience,
        burst_fired=salience > 0.6,
        is_meaningful=salience > 0.3,
        is_scene_cut=False,
        has_outcome=False,
        has_audio_visual=True,
        user_speaking=False,
        media_dialogue=False,
        tense=False,
        attention_level=0.5,
        entities=[],
        topics=[],
        observation_text=text,
        audio_summary="",
        scene_description=text,
        dominant_cue=cue,
        evidence_signals=[],
        surprise=0.2,
    )


def test_nonverbal_candidates_cover_core_behaviors_and_valid_catalog() -> None:
    pkt_sad = _make_pkt("sad_1", "映画", 0.72, "sad", "涙をこらえて静かに別れを告げる")
    mood = DriveAndMoodState(valence=-0.25, arousal=0.45)
    cands_sad = build_expression_candidates(
        packet=pkt_sad,
        emotion_state=mood,
        top_speech_score=0.35,
        speech_allowed=True,
        speak_threshold=0.6,
        defer_threshold=0.4,
        user_focus_level=0.5,
        boredom_streak=0,
        opinion_revised=False,
        fallback_emotion="sad",
    )
    assert any(c.kind == "MOVED_SILENCE" and c.animation_id == "emotional_silence" for c in cands_sad)

    pkt_bored = _make_pkt("bored_3", "ゲーム", 0.05, "none", "広場をぼんやり眺めている")
    cands_bored = build_expression_candidates(
        packet=pkt_bored,
        emotion_state=DriveAndMoodState(valence=0.05, arousal=0.35),
        top_speech_score=0.0,
        speech_allowed=True,
        speak_threshold=0.6,
        defer_threshold=0.4,
        user_focus_level=0.1,
        boredom_streak=3,
        opinion_revised=False,
        fallback_emotion="none",
    )
    assert any(c.kind == "BORED_SHIFT" for c in cands_bored)
    for c in cands_sad + cands_bored:
        assert c.animation_id in ALL_ANIMATION_IDS


def test_dashboard_blind_mode_hides_model_names() -> None:
    timelines = {
        "v3_engine_deepseek": [
            {
                "tick_id": "t0",
                "day": 0,
                "time_str": "20:00",
                "activity": "anime",
                "screen_event": "ノアが羅針盤を隠す",
                "user_text": "",
                "action": "SPEAK",
                "animation_id": "interesting",
                "actual_speech": "あら、何か意味がありそうですわね。",
                "silent_reason": "",
                "internal_state_summary": "arc=ENGAGING",
                "topic_candidates": ["羅針盤の伏線"],
                "expression_candidates": [{"kind": "CURIOUS_LEAN", "animation_id": "curious_lean", "score": 0.8, "rationale": "注目"}],
                "recalled_memories": ["過去の羅針盤"],
                "model_used": "deepseek-flash",
                "api_cost_usd": 0.0002,
                "latency_ms": 1500.0,
            }
        ],
        "v4_qwen3_offline": [
            {
                "tick_id": "t0",
                "day": 0,
                "time_str": "20:00",
                "activity": "anime",
                "screen_event": "ノアが羅針盤を隠す",
                "user_text": "",
                "action": "SILENCE",
                "animation_id": "idle_alive",
                "actual_speech": "",
                "silent_reason": "PASS_NO_CANDIDATE",
                "internal_state_summary": "arc=IDLE",
                "topic_candidates": [],
                "expression_candidates": [],
                "recalled_memories": [],
                "model_used": "Qwen/Qwen3-1.7B",
                "api_cost_usd": 0.0,
                "latency_ms": 0.0,
            }
        ],
    }
    html_blind, bmap = render_tick_html("unit_test", timelines, 0, blind_mode=True)
    assert "v3_engine_deepseek" not in html_blind
    assert "v4_qwen3_offline" not in html_blind
    assert "deepseek-flash" not in html_blind
    assert "Model A" in html_blind and "Model B" in html_blind
    assert set(bmap.keys()) == {"v3_engine_deepseek", "v4_qwen3_offline"}

    html_open, _ = render_tick_html("unit_test", timelines, 0, blind_mode=False)
    assert "v3_engine_deepseek" in html_open
    assert "deepseek-flash" in html_open


def test_deepseek_client_graceful_fallback_on_truncated_json(tmp_path: Path) -> None:
    cache = DeepSeekCache(tmp_path / "c.sqlite")

    def fake_transport(url, headers, body, timeout):
        # Always return truncated invalid JSON
        return {
            "choices": [{"message": {"content": '{"insights": [{"summary": "truncated...'}}],
            "usage": {"prompt_tokens": 100, "completion_tokens": 200, "prompt_cache_hit_tokens": 50},
        }

    client = DeepSeekClient(
        config=DeepSeekClientConfig(mode="live_deepseek", api_key="sk-test-dummy", max_retries=1, max_budget_usd=1.0),
        cache=cache,
        transport=fake_transport,
    )
    res, usage = client.reflect(nodes=[{"summary": "test"}], active_opinions=[], model="deepseek-flash", external_allowed=True)
    assert res == {"insights": []}
    assert usage.called is True
    assert client.live_spend_usd > 0.0
    assert client.network_calls == 2
