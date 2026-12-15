"""Tests proving strict zero future leakage and ground-truth stripping."""
from __future__ import annotations

from dataclasses import replace

import pytest

from engawa_research import AutonomousEngine, EngineConfig, ObservationTick
from engawa_research.simulator import CausalStreamView, FutureAccessError, run_causal_replay, verify_prefix_invariance
from engawa_research.types import OpinionProbe


def _sample_ticks() -> list[ObservationTick]:
    return [
        ObservationTick(tick_id=f"t{i}", session_id="s1", day=0, t_sec=float(i * 30), local_hour=15, app="com.x", activity="動画", subtitle=f"場面{i}", entities=(f"人物{i}",), gt_salient=(i == 2))
        for i in range(6)
    ]


def test_causal_stream_blocks_future_indexing_and_slicing():
    ticks = _sample_ticks()
    stream = CausalStreamView(ticks)
    assert len(stream) == 0
    with pytest.raises(FutureAccessError):
        _ = stream[0]
    stream.advance()
    stream.advance()
    assert stream.cursor == 1
    assert len(stream) == 2
    assert stream[0].tick_id == "t0"
    assert stream[1].tick_id == "t1"
    with pytest.raises(FutureAccessError):
        _ = stream[2]
    with pytest.raises(FutureAccessError):
        _ = stream[0:3]
    with pytest.raises(FutureAccessError):
        _ = stream[-1]


def test_public_view_strips_all_ground_truth_labels():
    t = ObservationTick(
        tick_id="t1", session_id="s1", day=0, t_sec=10.0, local_hour=15, app="com.x", activity="動画",
        gt_salient=True, gt_importance=0.9, gt_forbid_interrupt=True,
        gt_expected_emotions=("happy",), gt_expected_animations=("win",),
        gt_opinion_probes=(OpinionProbe("p1", "k", "independent_form", 1),),
    )
    pub = t.public_view()
    assert not pub.gt_salient
    assert pub.gt_importance == 0.0
    assert not pub.gt_forbid_interrupt
    assert pub.gt_expected_emotions == ()
    assert pub.gt_expected_animations == ()
    assert pub.gt_opinion_probes == ()


def test_prefix_invariance_under_future_mutation():
    ticks = _sample_ticks()
    mutated = list(ticks)
    mutated[4] = replace(mutated[4], subtitle="完全に異なる未来の衝撃展開！勝利！", user_text="未来の発言")
    mutated[5] = replace(mutated[5], is_protected_screen=True)
    d_orig = run_causal_replay(ticks, AutonomousEngine(EngineConfig()))
    d_mut = run_causal_replay(mutated, AutonomousEngine(EngineConfig()))
    for i in range(4):
        assert d_orig[i].action == d_mut[i].action
        assert d_orig[i].text == d_mut[i].text
        assert d_orig[i].reason_code == d_mut[i].reason_code
        assert d_orig[i].salience == d_mut[i].salience
    assert verify_prefix_invariance(ticks, lambda: AutonomousEngine(EngineConfig()), cut_index=3)


def test_non_monotonic_timestamp_rejected():
    eng = AutonomousEngine(EngineConfig())
    eng.step(ObservationTick(tick_id="a", session_id="s1", day=0, t_sec=100.0, local_hour=15, app="com.x", activity="動画"))
    with pytest.raises(ValueError):
        eng.step(ObservationTick(tick_id="b", session_id="s1", day=0, t_sec=90.0, local_hour=15, app="com.x", activity="動画"))
