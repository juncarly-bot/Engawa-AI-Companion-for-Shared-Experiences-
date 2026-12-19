#!/usr/bin/env python3
"""Python reference for the canonical Phase 14 Java 22-feature mapping (features.py schema).

Generates engawa/app/src/test/resources/phase14/feature_parity_vectors.json consumed by
FeatureParityTest.java. The Python function below mirrors SpontaneousSpeechIntegration.features.
"""
from __future__ import annotations

import json
import math
import pathlib

HERE = pathlib.Path(__file__).resolve().parent
OUT = HERE.parents[1] / "app" / "src" / "test" / "resources" / "phase14" / "feature_parity_vectors.json"


def clamp01(v):
    if v is None or isinstance(v, bool):
        return 1.0 if v is True else 0.0
    try:
        f = float(v)
    except (TypeError, ValueError):
        return 0.0
    if not math.isfinite(f):
        return 0.0
    return max(0.0, min(1.0, f))


def compute(inp):
    s = inp.get("situation")
    if s is None:
        return [0.0] * 22
    sig = inp.get("stage8") or {}
    visual = clamp01(sig.get("visual_event_score", 0.0))
    scene = clamp01(sig.get("scene_transition", 0.0))
    audio_avail_in = clamp01(sig.get("audio_available", 0.0))
    audio_avail = 1.0 if audio_avail_in >= 0.5 else 0.0
    audio_conf = 0.0 if audio_avail < 0.5 else clamp01(sig.get("audio_cue_conf", 0.0))
    if audio_avail >= 0.5 and audio_conf < 0.20:
        audio_conf = 0.0
    media_dialogue = 0.0 if audio_avail < 0.5 else clamp01(sig.get("media_dialogue", 0.0))

    occ = inp.get("occ")
    if occ is None:
        occ_int = occ_ar = occ_val = exp_gap = payoff = pred = corr = 0.0
    else:
        occ_int = clamp01(occ.get("intensity", 0.0))
        occ_ar = clamp01(occ.get("arousal", 0.0))
        occ_val = clamp01(abs(float(occ.get("valence", 0.0))))
        exp_gap = clamp01(abs(float(occ.get("expectation_gap", 0.0))))
        payoff = 1.0 if occ.get("foreshadow_payoff") else 0.0
        pred = 1.0 if (occ.get("prediction_hit") or occ.get("prediction_miss")) else 0.0
        corr = 1.0 if occ.get("correction") else 0.0

    activity = s.get("activity", "")
    video = 1.0 if activity == "動画" else 0.0
    game = 1.0 if activity == "ゲーム" else 0.0
    reading = 1.0 if activity in ("読書", "勉強") else 0.0
    since = int(s.get("since_utterance", -1))
    recency = 1.0 if since < 0 else clamp01(since / 90000.0)
    load = clamp01(int(s.get("recent_utterances", 0)) / 8.0)
    emb = 1.0 if inp.get("embodied_ready") else 0.0
    dup = 1.0 if inp.get("duplicate_evidence") else 0.0
    if not inp.get("budget_available"):
        budget = 0.0
    else:
        frac = float(inp.get("remaining_budget_fraction", -1.0))
        if math.isnan(frac):
            base = 0.0
        elif frac < 0.0:
            base = 1.0
        else:
            base = clamp01(frac)
        if inp.get("prefer_silent"):
            base = min(base, 0.1)
        budget = base

    return [round(v, 6) for v in [
        visual, scene, audio_conf, audio_avail, media_dialogue,
        occ_int, occ_ar, occ_val, exp_gap, payoff, pred, corr,
        1.0 if s.get("user_speaking") else 0.0,
        1.0 if s.get("tense") else 0.0,
        video, game, reading, recency, load, emb, dup, budget,
    ]]


def base_case():
    return {
        "situation": {"activity": "動画", "user_speaking": False, "tense": False,
                      "since_utterance": 45000, "recent_utterances": 4},
        "stage8": {"visual_event_score": 0.80, "scene_transition": 0.40, "audio_cue_conf": 0.70,
                   "audio_available": 1.0, "media_dialogue": 0.90,
                   "visual_source": "s8_cnn_fp32", "scene_source": "s8_hgb8", "audio_source": "yamnet_v1"},
        "occ": {"intensity": 0.75, "arousal": 0.55, "valence": -0.80, "expectation_gap": 1.20,
                "foreshadow_payoff": True, "prediction_hit": False, "prediction_miss": True, "correction": False},
        "budget_available": True, "remaining_budget_fraction": 0.80, "prefer_silent": False,
        "embodied_ready": True, "duplicate_evidence": False,
    }


def main():
    import copy
    cases = []

    def add(name, mutate=None, replace=None):
        inp = copy.deepcopy(base_case())
        if replace is not None:
            inp = replace
        if mutate:
            mutate(inp)
        cases.append({"name": name, "input": inp, "expected": compute(inp)})

    add("basic_video")
    add("audio_missing_forces_audio_fields_zero",
        lambda i: i["stage8"].update({"audio_available": 0.0, "audio_cue_conf": 0.7, "media_dialogue": 0.9}))
    add("low_audio_cue_below_tau_zeroed_media_preserved",
        lambda i: i["stage8"].update({"audio_available": 1.0, "audio_cue_conf": 0.12, "media_dialogue": 0.7}))
    add("missing_stage8_signals_default_zero", lambda i: i.update({"stage8": None}))
    add("missing_occ_reading_default_zero_no_mood_fallback", lambda i: i.update({"occ": None}))
    add("null_situation_returns_all_zero", replace={"situation": None, "stage8": base_case()["stage8"],
                                                   "occ": base_case()["occ"], "budget_available": True,
                                                   "remaining_budget_fraction": 0.9, "embodied_ready": True})
    add("study_maps_to_reading", lambda i: i["situation"].update({"activity": "勉強"}))
    add("reading_maps_to_reading", lambda i: i["situation"].update({"activity": "読書"}))
    add("game_maps_to_game", lambda i: i["situation"].update({"activity": "ゲーム", "user_speaking": True, "tense": True}))
    add("never_spoken_recency_is_one", lambda i: i["situation"].update({"since_utterance": -1}))
    add("recency_zero", lambda i: i["situation"].update({"since_utterance": 0}))
    add("recency_clamped_above_90s", lambda i: i["situation"].update({"since_utterance": 120000}))
    add("load_clamped_to_one", lambda i: i["situation"].update({"recent_utterances": 12}))
    add("budget_unavailable_zero", lambda i: i.update({"budget_available": False, "remaining_budget_fraction": 0.9}))
    add("prefer_silent_caps_budget_to_point_one", lambda i: i.update({"prefer_silent": True, "remaining_budget_fraction": 0.8}))
    add("prefer_silent_keeps_lower_fraction", lambda i: i.update({"prefer_silent": True, "remaining_budget_fraction": 0.08}))
    add("budget_fraction_continuous", lambda i: i.update({"remaining_budget_fraction": 0.33}))
    add("budget_fraction_unknown_defaults_one", lambda i: i.update({"remaining_budget_fraction": -1.0}))
    add("duplicate_evidence_flag", lambda i: i.update({"duplicate_evidence": True}))
    add("out_of_range_values_clamped",
        lambda i: (i["stage8"].update({"visual_event_score": 2.5, "scene_transition": -1.0,
                                        "audio_cue_conf": 1.7, "media_dialogue": -0.2}),
                   i["occ"].update({"intensity": 1.5, "arousal": -0.5, "valence": -1.3, "expectation_gap": 2.4}),
                   i["situation"].update({"recent_utterances": -3, "since_utterance": -9})))
    add("extreme_occ_abs_and_flags",
        lambda i: i["occ"].update({"valence": -0.99, "expectation_gap": -0.8, "foreshadow_payoff": False,
                                   "prediction_hit": False, "prediction_miss": False, "correction": True}))

    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps({"schema": "engawa-phase14-feature-parity-v1",
                               "feature_names": ["visual_event_score", "scene_transition", "audio_cue_conf",
                                                 "audio_available", "media_dialogue", "occ_intensity", "occ_arousal",
                                                 "occ_valence_abs", "expectation_gap", "foreshadow_payoff",
                                                 "prediction_event", "truth_correction", "user_speaking", "tense_scene",
                                                 "activity_video", "activity_game", "activity_reading", "recency_norm",
                                                 "utterance_load_10m", "embodied_ready", "evidence_duplicate", "budget_ok"],
                               "cases": cases}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("Wrote", OUT, "cases", len(cases))


if __name__ == "__main__":
    main()
