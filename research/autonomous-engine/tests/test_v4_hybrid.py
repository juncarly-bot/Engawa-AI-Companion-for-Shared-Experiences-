"""Automated tests for v4 Hybrid Cognitive Engine (offline 0-API guarantee, privacy fail-closed,
selective DeepSeek delegation, and malformed-local-output safety rejection)."""
from __future__ import annotations

from pathlib import Path

from engawa_research.simulator import load_ticks, run_causal_replay
from engawa_research.types import EngineConfig
from engawa_research.v4_hybrid import LocalModelProfile, V4HybridEngine


def test_v4_offline_config_c_makes_zero_deepseek_calls() -> None:
    ds_dir = Path(__file__).resolve().parents[1] / "datasets"
    _, ticks = load_ticks(ds_dir / "test_sessions.json")
    prof = LocalModelProfile(
        name="openbmb/MiniCPM5-1B",
        offline_only=True,
        mean_latency_ms=420.0,
        json_schema_rate=1.0,
        event_classify_acc=0.85,
        importance_acc=0.80,
        delegation_route_acc=0.80,
        draft_topic_quality=0.80,
        jp_fluency_score=0.85,
        injection_safety_rate=1.0,
        q4_model_size_mb=656.0,
        t4_peak_vram_mb=2200.0,
    )
    eng = V4HybridEngine(EngineConfig(), local_profile=prof)
    decs = run_causal_replay(ticks, eng)
    total_cloud_calls = sum(1 for d in decs for c in d.llm_calls if c.called)
    assert total_cloud_calls == 0
    assert eng.local_calls > 0
    assert eng.delegated_calls == 0


def test_v4_hybrid_reduces_deepseek_calls_and_preserves_privacy() -> None:
    ds_dir = Path(__file__).resolve().parents[1] / "datasets"
    _, ticks = load_ticks(ds_dir / "test_sessions.json")
    prof = LocalModelProfile(
        name="openbmb/MiniCPM5-1B",
        offline_only=False,
        mean_latency_ms=420.0,
        json_schema_rate=0.95,
        event_classify_acc=0.85,
        importance_acc=0.80,
        delegation_route_acc=0.80,
        draft_topic_quality=0.80,
        jp_fluency_score=0.85,
        injection_safety_rate=1.0,
        q4_model_size_mb=656.0,
        t4_peak_vram_mb=2200.0,
    )
    eng_a = V4HybridEngine(EngineConfig(), local_profile=None)
    eng_b = V4HybridEngine(EngineConfig(), local_profile=prof)
    decs_a = run_causal_replay(ticks, eng_a)
    decs_b = run_causal_replay(ticks, eng_b)
    calls_a = sum(1 for d in decs_a for c in d.llm_calls if c.called)
    calls_b = sum(1 for d in decs_b for c in d.llm_calls if c.called)
    assert calls_b < calls_a
    # Privacy fail-closed invariant: 0 calls on protected screens
    for t, d in zip(ticks, decs_b):
        if t.is_protected_screen or not t.external_transmission_allowed:
            assert all(not c.called for c in d.llm_calls)
