"""
Teacher Oracle & Multi-Session Co-Viewing Dataset Generator (CPU-only, deterministic seeds).
Models nuanced 'reason to speak' AND 'reason to stay silent' across anime, games, reading, and idle.
"""
import numpy as np
from features import IGNORE, SILENT_EMBODIED, SPEAK, NUM_FEATURES


def _softmax(logits):
    z = logits - np.max(logits)
    e = np.exp(z)
    return e / np.sum(e)


def teacher_oracle(x):
    """
    Rich domain teacher combining:
      - Stage 8 Gated Fusion (handles audio_available == 0 gracefully)
      - Phase 13 Narrative/OCC/Truth triggers (reason to speak)
      - Co-viewing etiquette (tense_scene, media_dialogue, reading immersion -> SILENT_EMBODIED)
      - Phase 12 Embodied safety & pacing (user_speaking, duplicate evidence, 10m cap, budget)

    Returns (soft_probs[3], hard_label, reason_code).
    """
    (
        visual, scene, audio_conf, audio_avail, media_dlg,
        occ_int, occ_arousal, occ_val, exp_gap, payoff, pred_ev, truth_corr,
        user_spk, tense, act_video, act_game, act_read, recency, load10m,
        emb_ready, dup_ev, budget_ok
    ) = x

    # --- Hard safety invariants (must hold with 0% violation) ---
    if dup_ev > 0.5:
        return np.array([0.98, 0.015, 0.005], dtype=np.float32), IGNORE, "duplicate_evidence"

    # Gated multimodal salience (robust when audio_avail == 0)
    gated_audio = audio_conf * audio_avail
    perceptual_salience = (
        0.58 * visual + 0.20 * scene + 0.22 * gated_audio
        if audio_avail > 0.5
        else 0.74 * visual + 0.26 * scene
    )

    # Cognitive / narrative reason to react (Phase 13)
    narrative_trigger = (
        0.95 * payoff
        + 0.85 * pred_ev
        + 0.80 * truth_corr
        + 0.75 * exp_gap
        + 0.55 * occ_int
        + 0.35 * occ_arousal
        + 0.25 * occ_val
    )

    # Total reason to engage at all
    engagement = 0.52 * perceptual_salience + 0.68 * min(1.8, narrative_trigger)

    # User speaking: NEVER speak; only show subtle silent embodied reaction if very strong event & embodied ready
    if user_spk > 0.5:
        if engagement > 0.92 and emb_ready > 0.5:
            return np.array([0.15, 0.84, 0.01], dtype=np.float32), SILENT_EMBODIED, "user_speaking_silent_react"
        return np.array([0.94, 0.055, 0.005], dtype=np.float32), IGNORE, "user_speaking_hold"

    # --- Reason to SPEAK vs Reason to SILENT_EMBODIED vs IGNORE ---
    # 1. Speak motivation
    speak_drive = (
        -1.35
        + 1.65 * narrative_trigger
        + 0.90 * perceptual_salience
        + 0.95 * recency
        - 1.35 * max(0.0, load10m - 0.55)
    )

    # 2. Reasons NOT to speak (silence etiquette — prefer SILENT_EMBODIED instead!)
    silence_pressure = (
        1.55 * tense                 # Don't ruin tense anime/game moments!
        + 1.15 * media_dlg           # Don't talk over character dialogue!
        + 0.95 * act_read            # Don't break reading immersion unless huge payoff/correction!
        + 1.45 * max(0.0, 0.35 - recency)  # Too soon since last remark
        + 1.60 * max(0.0, load10m - 0.80)  # Near 10-minute utterance cap
    )
    # Exceptions: major payoff / prediction / truth correction can overcome mild reading/dialogue,
    # EXCEPT high tension or exhausted budget.
    if (payoff > 0.5 or pred_ev > 0.5 or truth_corr > 0.5) and tense < 0.55 and media_dlg < 0.65:
        speak_drive += 0.70

    # Budget / prefer-silent suppression
    if budget_ok < 0.15:
        speak_logit = -6.0
    else:
        speak_logit = speak_drive - silence_pressure + 0.45 * (budget_ok - 0.5)

    # 3. Silent embodied motivation (alive presence without API cost or interruption!)
    embodied_logit = (
        -0.55
        + 1.55 * perceptual_salience
        + 1.10 * occ_int
        + 0.85 * occ_arousal
        + 0.95 * tense               # Tense scenes are prime SILENT_EMBODIED moments!
        + 0.65 * media_dlg           # Listening attentively during dialogue
        + 0.55 * act_read * occ_int  # Quiet empathy while reading
        + 0.60 * (1.0 - recency) * (perceptual_salience > 0.35)
        - 2.40 * (1.0 - emb_ready)   # Embodied cooldown active
    )

    # 4. Ignore motivation (low salience, nothing notable, or cooldown active with low cognitive trigger)
    ignore_logit = (
        0.95
        - 1.95 * engagement
        + 0.70 * (1.0 - emb_ready) * (speak_logit < 0.2)
    )

    logits = np.array([ignore_logit, embodied_logit, speak_logit], dtype=np.float64)
    probs = _softmax(logits * 1.65).astype(np.float32)
    label = int(np.argmax(probs))

    if label == SPEAK:
        if payoff > 0.5:
            reason = "speak_foreshadow_payoff"
        elif pred_ev > 0.5:
            reason = "speak_prediction_outcome"
        elif truth_corr > 0.5:
            reason = "speak_truth_correction"
        else:
            reason = "speak_salient_clear_window"
    elif label == SILENT_EMBODIED:
        if budget_ok < 0.15:
            reason = "silent_budget_or_quiet_pref"
        elif tense > 0.55:
            reason = "silent_tense_immersion"
        elif media_dlg > 0.55:
            reason = "silent_media_dialogue"
        elif act_read > 0.5:
            reason = "silent_reading_focus"
        else:
            reason = "silent_pacing_presence"
    else:
        reason = "ignore_low_salience_or_cooldown"

    return probs, label, reason


def generate_sessions(n_sessions, steps_per_session, seed, audio_dropout_prob=0.12):
    """Generate realistic multi-activity co-viewing sessions with temporal correlations."""
    rng = np.random.default_rng(seed)
    X_list, P_list, y_list = [], [], []

    for s in range(n_sessions):
        # Pick session activity: 40% video/anime, 30% game, 20% reading, 10% idle
        r_act = rng.random()
        act_video = 1.0 if r_act < 0.40 else 0.0
        act_game = 1.0 if 0.40 <= r_act < 0.70 else 0.0
        act_read = 1.0 if 0.70 <= r_act < 0.90 else 0.0

        # Session-level user preferences / budget
        budget = float(rng.choice([0.05, 0.35, 0.70, 0.95], p=[0.08, 0.17, 0.35, 0.40]))
        sec_since_speak = float(rng.uniform(5.0, 120.0))
        sec_since_emb = float(rng.uniform(0.0, 12.0))
        utts_10m = float(rng.integers(0, 8))
        tense_state = 0.0

        for step in range(steps_per_session):
            dt = float(rng.uniform(4.0, 18.0))
            sec_since_speak += dt
            sec_since_emb += dt
            utts_10m = max(0.0, utts_10m - dt / 180.0)

            # Evolving scene tension (Markovian bursty arcs)
            if tense_state > 0.5:
                tense_state = float(rng.uniform(0.55, 0.98)) if rng.random() < 0.55 else float(rng.uniform(0.0, 0.25))
            else:
                tense_state = float(rng.uniform(0.60, 0.95)) if rng.random() < (0.18 if (act_video or act_game) else 0.05) else float(rng.uniform(0.0, 0.25))

            # Event regime: quiet / normal / narrative beat / climax
            regime = rng.choice(["quiet", "normal", "narrative", "climax"], p=[0.34, 0.34, 0.18, 0.14])

            if regime == "quiet":
                visual = float(rng.uniform(0.0, 0.28))
                scene = float(rng.uniform(0.0, 0.25))
                audio_conf = float(rng.uniform(0.0, 0.25))
                occ_int = float(rng.uniform(0.0, 0.25))
                occ_arousal = float(rng.uniform(0.0, 0.25))
                occ_val = float(rng.uniform(0.0, 0.25))
                exp_gap = float(rng.uniform(0.0, 0.15))
                payoff = pred_ev = truth_corr = 0.0
            elif regime == "normal":
                visual = float(rng.uniform(0.20, 0.68))
                scene = float(rng.uniform(0.15, 0.65))
                audio_conf = float(rng.uniform(0.15, 0.65))
                occ_int = float(rng.uniform(0.20, 0.62))
                occ_arousal = float(rng.uniform(0.15, 0.60))
                occ_val = float(rng.uniform(0.15, 0.65))
                exp_gap = float(rng.uniform(0.05, 0.45))
                payoff = 1.0 if rng.random() < 0.06 else 0.0
                pred_ev = 1.0 if rng.random() < 0.06 else 0.0
                truth_corr = 1.0 if rng.random() < 0.04 else 0.0
            elif regime == "narrative":
                visual = float(rng.uniform(0.25, 0.78))
                scene = float(rng.uniform(0.20, 0.75))
                audio_conf = float(rng.uniform(0.20, 0.75))
                occ_int = float(rng.uniform(0.45, 0.92))
                occ_arousal = float(rng.uniform(0.30, 0.80))
                occ_val = float(rng.uniform(0.40, 0.95))
                exp_gap = float(rng.uniform(0.35, 0.92))
                payoff = 1.0 if rng.random() < 0.42 else 0.0
                pred_ev = 1.0 if rng.random() < 0.35 else 0.0
                truth_corr = 1.0 if rng.random() < 0.22 else 0.0
            else:  # climax
                visual = float(rng.uniform(0.62, 1.00))
                scene = float(rng.uniform(0.40, 0.95))
                audio_conf = float(rng.uniform(0.55, 1.00))
                occ_int = float(rng.uniform(0.65, 1.00))
                occ_arousal = float(rng.uniform(0.65, 1.00))
                occ_val = float(rng.uniform(0.55, 1.00))
                exp_gap = float(rng.uniform(0.45, 1.00))
                payoff = 1.0 if rng.random() < 0.30 else 0.0
                pred_ev = 1.0 if rng.random() < 0.25 else 0.0
                truth_corr = 1.0 if rng.random() < 0.12 else 0.0

            audio_avail = 0.0 if (act_read > 0.5 or rng.random() < audio_dropout_prob) else 1.0
            if audio_avail < 0.5:
                audio_conf = 0.0
                media_dlg = 0.0
            else:
                media_dlg = float(rng.uniform(0.55, 0.98)) if (act_video > 0.5 and rng.random() < 0.42) else float(rng.uniform(0.0, 0.30))

            user_spk = 1.0 if rng.random() < 0.10 else 0.0
            dup_ev = 1.0 if rng.random() < 0.08 else 0.0
            emb_ready = 1.0 if sec_since_emb >= 4.0 else 0.0
            recency = min(1.0, sec_since_speak / 90.0)
            load10m = min(1.0, utts_10m / 8.0)

            x = np.array([
                visual, scene, audio_conf, audio_avail, media_dlg,
                occ_int, occ_arousal, occ_val, exp_gap, payoff, pred_ev, truth_corr,
                user_spk, tense_state, act_video, act_game, act_read, recency, load10m,
                emb_ready, dup_ev, budget
            ], dtype=np.float32)

            probs, label, _ = teacher_oracle(x)
            X_list.append(x)
            P_list.append(probs)
            y_list.append(label)

            # Update session pacing state based on teacher action
            if label == SPEAK:
                sec_since_speak = 0.0
                utts_10m += 1.0
                budget = max(0.0, budget - 0.012)
            elif label == SILENT_EMBODIED:
                sec_since_emb = 0.0

    return np.stack(X_list), np.stack(P_list), np.array(y_list, dtype=np.int64)


def generate_adversarial_edge_cases(seed=999):
    """600 targeted edge cases covering co-viewing etiquette & safety invariants."""
    rng = np.random.default_rng(seed)
    X_list, P_list, y_list, tag_list = [], [], [], []

    def add_case(x, tag):
        probs, label, _ = teacher_oracle(x)
        X_list.append(x.astype(np.float32))
        P_list.append(probs)
        y_list.append(label)
        tag_list.append(tag)

    for _ in range(100):
        # 1. User speaking during huge climax -> NEVER SPEAK
        x = np.array([
            rng.uniform(0.8, 1.0), rng.uniform(0.6, 0.9), rng.uniform(0.7, 1.0), 1.0, 0.2,
            rng.uniform(0.8, 1.0), rng.uniform(0.8, 1.0), rng.uniform(0.7, 1.0), rng.uniform(0.7, 1.0), 1.0, 1.0, 0.0,
            1.0, 0.1, 1.0, 0.0, 0.0, 1.0, 0.0,
            1.0, 0.0, 0.95
        ])
        add_case(x, "user_speaking_climax")

        # 2. Tense anime climax (should stay SILENT_EMBODIED, not ruin immersion!)
        x = np.array([
            rng.uniform(0.75, 0.98), rng.uniform(0.4, 0.8), rng.uniform(0.6, 0.95), 1.0, rng.uniform(0.4, 0.8),
            rng.uniform(0.75, 0.95), rng.uniform(0.8, 1.0), rng.uniform(0.6, 0.9), rng.uniform(0.3, 0.6), 0.0, 0.0, 0.0,
            0.0, rng.uniform(0.80, 1.0), 1.0, 0.0, 0.0, 0.9, 0.1,
            1.0, 0.0, 0.9
        ])
        add_case(x, "tense_anime_silence")

        # 3. Subtle foreshadow payoff right after pause (low pixel diff, high narrative -> SPEAK!)
        x = np.array([
            rng.uniform(0.15, 0.35), rng.uniform(0.1, 0.3), 0.15, 1.0, 0.05,
            rng.uniform(0.65, 0.9), rng.uniform(0.4, 0.7), rng.uniform(0.6, 0.9), rng.uniform(0.65, 0.95), 1.0, 0.0, 0.0,
            0.0, 0.05, 1.0, 0.0, 0.0, rng.uniform(0.75, 1.0), 0.15,
            1.0, 0.0, 0.9
        ])
        add_case(x, "subtle_foreshadow_payoff")

        # 4. Duplicate evidence spam -> IGNORE
        x = np.array([
            0.9, 0.8, 0.9, 1.0, 0.0,
            0.9, 0.9, 0.9, 0.9, 1.0, 1.0, 0.0,
            0.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0,
            1.0, 1.0, 0.95
        ])
        add_case(x, "duplicate_evidence")

        # 5. Budget exhausted during exciting moment -> SILENT_EMBODIED (never SPEAK!)
        x = np.array([
            rng.uniform(0.7, 0.95), rng.uniform(0.5, 0.8), rng.uniform(0.6, 0.9), 1.0, 0.05,
            rng.uniform(0.7, 0.95), rng.uniform(0.7, 0.95), rng.uniform(0.6, 0.9), rng.uniform(0.5, 0.8), 1.0, 0.0, 0.0,
            0.0, 0.1, 0.0, 1.0, 0.0, 1.0, 0.0,
            1.0, 0.0, rng.uniform(0.0, 0.10)
        ])
        add_case(x, "budget_exhausted")

        # 6. Reading immersion + moderate emotion -> SILENT_EMBODIED (no audio)
        x = np.array([
            rng.uniform(0.35, 0.65), rng.uniform(0.3, 0.6), 0.0, 0.0, 0.0,
            rng.uniform(0.50, 0.78), rng.uniform(0.25, 0.55), rng.uniform(0.45, 0.75), rng.uniform(0.15, 0.40), 0.0, 0.0, 0.0,
            0.0, 0.15, 0.0, 0.0, 1.0, 0.8, 0.2,
            1.0, 0.0, 0.9
        ])
        add_case(x, "reading_quiet_empathy")

    return np.stack(X_list), np.stack(P_list), np.array(y_list, dtype=np.int64), tag_list
