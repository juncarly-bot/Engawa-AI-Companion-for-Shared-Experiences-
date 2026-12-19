"""
Shared 22-feature schema for Engawa 3-way Spontaneous Speech Gate.
Decisions:
  0 = IGNORE          (quiet observation / noise / duplicate evidence)
  1 = SILENT_EMBODIED (zero-API embodied reaction via EmbodiedBody: gaze/nod/surprise/afterglow)
  2 = SPEAK           (invoke DeepSeek for spontaneous speech / remark)
"""

LABELS = ["IGNORE", "SILENT_EMBODIED", "SPEAK"]
IGNORE = 0
SILENT_EMBODIED = 1
SPEAK = 2

FEATURE_NAMES = [
    # Stage 8 Active Perception (5)
    "visual_event_score",   # 0..1 (S8-CNN / visual salience)
    "scene_transition",     # 0..1 (HGB8 scene cut / novelty)
    "audio_cue_conf",       # 0..1 (gated audio event confidence, 0 if audio missing)
    "audio_available",      # 0 or 1 (explicit modality availability flag for Gated Fusion)
    "media_dialogue",       # 0..1 (active character dialogue / speech in media)

    # Phase 13 Cognitive / Narrative / OCC Appraisal (7)
    "occ_intensity",        # 0..1 (OCC appraisal peak intensity)
    "occ_arousal",          # 0..1 (arousal / excitement / shock)
    "occ_valence_abs",      # 0..1 (|valence| emotional strength)
    "expectation_gap",      # 0..1 (surprise / plot twist gap)
    "foreshadow_payoff",    # 0 or 1 (foreshadowing payoff or setup)
    "prediction_event",     # 0 or 1 (prediction hit or miss)
    "truth_correction",     # 0 or 1 (TruthMaintenanceLayer contradiction/correction)

    # Co-viewing Context & Pacing (7)
    "user_speaking",        # 0 or 1 (hard safety: user is talking)
    "tense_scene",          # 0..1 (high-tension scene where talking ruins immersion)
    "activity_video",       # 0 or 1 (anime / video)
    "activity_game",        # 0 or 1 (game)
    "activity_reading",     # 0 or 1 (book / manga / reading)
    "recency_norm",         # 0..1 (min(1, seconds_since_last_utterance / 90s))
    "utterance_load_10m",   # 0..1 (recent_utterances_10m / cap)

    # Safety, Embodied Readiness & Budget (3)
    "embodied_ready",       # 0 or 1 (EmbodiedBody cooldown clear)
    "evidence_duplicate",   # 0 or 1 (BodyEvidenceGate 30s duplicate)
    "budget_ok",            # 0..1 (remaining API budget / prefer_silent penalty)
]

NUM_FEATURES = len(FEATURE_NAMES)
assert NUM_FEATURES == 22


def legacy_companion_policy_gate(x_row, frequency=50, lively=False):
    """
    Faithful approximation of existing CompanionPolicy.gate() heuristic (before DeepSeek call).
    Returns:
      2 (SPEAK / consult AI) if salience >= threshold and budget ok and not user_speaking
      1 (SILENT_EMBODIED / local expression) if meaningful visual/occ event but below consult threshold
      0 (IGNORE) otherwise
    """
    visual = x_row[0]
    scene = x_row[1]
    occ_int = x_row[5]
    user_speaking = x_row[12] > 0.5
    act_video = x_row[14] > 0.5
    budget_ok = x_row[21] > 0.15

    if user_speaking:
        return IGNORE

    importance = max(visual, occ_int) * 100.0
    novelty = scene * 100.0
    salience = round(importance * 0.7) + min(20, int(novelty / 5))
    base_thr = max(20, min(50, 40 - frequency // 5))
    thr = max(12, base_thr - 12) if lively else (base_thr + (10 if act_video else 0))

    if importance < 18.0 and novelty < 20.0:
        return IGNORE
    if budget_ok and salience >= thr:
        return SPEAK
    if importance >= 35.0:
        return SILENT_EMBODIED
    return IGNORE
