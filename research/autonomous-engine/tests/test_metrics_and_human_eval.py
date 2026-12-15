"""Tests for OmniPro-inspired causal matching and blinded human-eval tooling."""
from __future__ import annotations

from engawa_research.human_eval import unblind_and_summarize
from engawa_research.metrics import match_causal_emits


def test_causal_matching_rejects_pre_trigger_and_is_one_to_one():
    # Emit at t=5 must NOT match GT at t=10 (pre-trigger / future)
    matches, un_e, un_g = match_causal_emits([5.0, 12.0, 15.0, 100.0], [10.0, 50.0], tolerance_sec=20.0)
    assert matches == [(1, 0, 2.0)]
    assert un_e == [0, 2, 3]
    assert un_g == [1]


def test_human_eval_unblinding_and_cohens_kappa():
    key = {
        "eval_001": {"A": "calm", "B": "auto"},
        "eval_002": {"A": "auto", "B": "calm"},
    }
    ratings = [
        {"item_id": "eval_001", "rater_id": "r1", "preferred": "B", "A_naturalness": 3, "B_naturalness": 5},
        {"item_id": "eval_002", "rater_id": "r1", "preferred": "A", "A_naturalness": 4, "B_naturalness": 2},
        {"item_id": "eval_001", "rater_id": "r2", "preferred": "B", "A_naturalness": 3, "B_naturalness": 4},
        {"item_id": "eval_002", "rater_id": "r2", "preferred": "A", "A_naturalness": 5, "B_naturalness": 3},
    ]
    res = unblind_and_summarize(ratings, key)
    assert res["completed_ratings"] == 4
    assert res["cohens_kappa_2raters"] == 1.0
    assert res["models"]["auto"]["wins"] == 4
    assert res["models"]["auto"]["win_rate"] == 1.0
    assert res["models"]["calm"]["losses"] == 4
