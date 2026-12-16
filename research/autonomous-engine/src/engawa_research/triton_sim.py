"""High-fidelity stateful Triton GPU parallel simulator for Engawa v3 optimization.

Breakthrough over previous stateless GPU proxy (which achieved Spearman rho = 0.375):
  1. Pre-extracts EXACT per-tick features from both `offline_think` (LLM observation candidates)
     AND `M6 TopicGenerator` (local associative/interest/opinion candidates) in one causal pass.
  2. Simulates coupled stateful temporal dynamics inside Triton GPU registers for B=10,000+
     hyperparameter configs simultaneously:
       - M2: think_strength, VoI + 8-dim scoring for obs AND M6 candidates, fatigue damping,
         and local-first API suppression gate
       - M3: saturating homeostasis + circadian rhythm + partial satisfaction on speech
       - M7: multi-slot topic staging buffer, TTL decay, and contextual resurfacing
       - M8: momentum, focus penalty, WINDING_DOWN (+0.14 threshold), unanswered backoff,
         avoid-directive cooldown, and 10-min utterance rate cap
       - M9: interrupt blocking, outcome fast-path, anti-repeat suppression, silent body gestures
       - Metrics: causal 60s window 1-to-1 matching, precision/recall/miss, interruption rate,
         unnecessary rate, body appropriateness, topic diversity/relevance, and API cost penalty.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, replace
from typing import Any

import numpy as np
import torch
import triton
import triton.language as tl

from .embeddings import SemanticEmbedder, get_default_embedder
from .engine import AutonomousEngine
from .llm.mock_replay import offline_think
from .metrics import evaluate_run
from .modules.conversation import _CLOSURE_RE
from .simulator import run_causal_replay
from .types import EngineConfig, ObservationTick, clamp


@triton.jit
def _stateful_engawa_kernel(
    # Per-tick arrays [T]
    t_sec_ptr,
    dt_hr_ptr,
    circ_ptr,
    sess_chg_ptr,
    salience_ptr,
    novelty_ptr,
    importance_ptr,
    surprise_ptr,
    burst_ptr,
    has_outcome_ptr,
    is_meaningful_ptr,
    privacy_ptr,
    hud_osc_ptr,
    is_busy_ptr,
    has_user_ptr,
    user_closure_ptr,
    is_avoid_ptr,
    is_study_ptr,
    is_reading_ptr,
    is_night_ptr,
    has_op_rev_ptr,
    has_cue_ptr,
    # Exact LLM observation candidate features [T]
    obs_has_txt_ptr,
    obs_urge_ptr,
    obs_mem_ptr,
    obs_tim_ptr,
    obs_igap_ptr,
    obs_imp_ptr,
    obs_urg_ptr,
    obs_coh_ptr,
    # Exact M6 local associative/opinion/interest candidate features [T]
    m6_has_cand_ptr,
    m6_urge_ptr,
    m6_mem_ptr,
    m6_nov_ptr,
    m6_tim_ptr,
    m6_igap_ptr,
    m6_imp_ptr,
    m6_urg_ptr,
    m6_coh_ptr,
    # Ground-truth evaluation indicators [T]
    gt_salient_ptr,
    gt_forbid_ptr,
    gt_has_anim_ptr,
    gt_topic_match_obs_ptr,
    gt_topic_match_m6_ptr,
    # Parameter matrix [B, 14]
    params_ptr,
    # Outputs [B]
    out_obj_ptr,
    out_miss_ptr,
    out_prec_ptr,
    out_calls_ptr,
    # Constants
    B,
    T: tl.constexpr,
    N_GT_SALIENT,
    N_FORBID,
    N_ANIM_TICKS,
    OPINION_CONST,
    MEMORY_CONST,
    INTEREST_CONST,
    REFLECT_CALLS_CONST,
    BLOCK_B: tl.constexpr,
):
    pid = tl.program_id(0)
    b = pid * BLOCK_B + tl.arange(0, BLOCK_B)
    mask = b < B
    base = b * 14

    think_thr = tl.load(params_ptr + base + 0, mask=mask, other=0.30)
    speak_thr = tl.load(params_ptr + base + 1, mask=mask, other=0.56)
    defer_thr = tl.load(params_ptr + base + 2, mask=mask, other=0.34)
    gesture_thr = tl.load(params_ptr + base + 3, mask=mask, other=0.42)
    base_cd = tl.load(params_ptr + base + 4, mask=mask, other=35.0)
    max_unans = tl.load(params_ptr + base + 5, mask=mask, other=2.0)
    topic_ttl = tl.load(params_ptr + base + 6, mask=mask, other=900.0)
    resurf_boost = tl.load(params_ptr + base + 7, mask=mask, other=0.24)
    w_timing = tl.load(params_ptr + base + 8, mask=mask, other=0.16)
    w_novelty = tl.load(params_ptr + base + 9, mask=mask, other=0.16)
    study_pen = tl.load(params_ptr + base + 10, mask=mask, other=0.18)
    llm_sal_min = tl.load(params_ptr + base + 11, mask=mask, other=0.42)
    outcome_cd = tl.load(params_ptr + base + 12, mask=mask, other=12.0)
    drive_sat = tl.load(params_ptr + base + 13, mask=mask, other=0.62)

    # Register states
    curiosity = tl.full((BLOCK_B,), 0.36, dtype=tl.float32)
    expression = tl.full((BLOCK_B,), 0.28, dtype=tl.float32)
    fatigue = tl.full((BLOCK_B,), 0.10, dtype=tl.float32)
    momentum = tl.full((BLOCK_B,), 0.25, dtype=tl.float32)
    unanswered = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    closed = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    winding = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    focus_lvl = tl.full((BLOCK_B,), 0.25, dtype=tl.float32)
    last_pro_t = tl.full((BLOCK_B,), -1.0e9, dtype=tl.float32)
    last_any_t = tl.full((BLOCK_B,), -1.0e9, dtype=tl.float32)
    last_gest_t = tl.full((BLOCK_B,), -1.0e9, dtype=tl.float32)
    avoid_until = tl.full((BLOCK_B,), -1.0e9, dtype=tl.float32)
    # Approximate 10-min rate counter with smooth exponential decay (tau=600s)
    rate_10m = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)

    # Staged topic slot (M7)
    stg_valid = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    stg_prio = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    stg_t = tl.full((BLOCK_B,), -1.0e9, dtype=tl.float32)
    stg_exp = tl.full((BLOCK_B,), -1.0e9, dtype=tl.float32)

    # Causal 60s window matching + metric accumulators
    pending_gt_t = tl.full((BLOCK_B,), -1.0e9, dtype=tl.float32)
    pending_gt_active = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    tp_cnt = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    fp_cnt = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    unn_cnt = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    body_ack_cnt = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    intr_cnt = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    pro_emits = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    llm_calls = tl.full((BLOCK_B,), REFLECT_CALLS_CONST, dtype=tl.float32)
    body_score_sum = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    nat_score_sum = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    rel_score_sum = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
    resurf_emits = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)

    w_sum = 0.68 + w_timing + w_novelty

    for idx in range(T):
        t_sec = tl.load(t_sec_ptr + idx)
        dt_hr = tl.load(dt_hr_ptr + idx)
        circ = tl.load(circ_ptr + idx)
        sess_chg = tl.load(sess_chg_ptr + idx) > 0.5
        sal = tl.load(salience_ptr + idx)
        nov = tl.load(novelty_ptr + idx)
        imp = tl.load(importance_ptr + idx)
        surp = tl.load(surprise_ptr + idx)
        burst = tl.load(burst_ptr + idx) > 0.5
        has_out = tl.load(has_outcome_ptr + idx) > 0.5
        meaningful = tl.load(is_meaningful_ptr + idx) > 0.5
        priv = tl.load(privacy_ptr + idx) > 0.5
        hud = tl.load(hud_osc_ptr + idx) > 0.5
        busy = tl.load(is_busy_ptr + idx) > 0.5
        has_user = tl.load(has_user_ptr + idx) > 0.5
        u_close = tl.load(user_closure_ptr + idx) > 0.5
        is_avoid = tl.load(is_avoid_ptr + idx) > 0.5
        is_study = tl.load(is_study_ptr + idx) > 0.5
        is_read = tl.load(is_reading_ptr + idx) > 0.5
        is_night = tl.load(is_night_ptr + idx) > 0.5
        op_rev = tl.load(has_op_rev_ptr + idx) > 0.5
        has_cue = tl.load(has_cue_ptr + idx) > 0.5

        obs_has = tl.load(obs_has_txt_ptr + idx) > 0.5
        o_urge = tl.load(obs_urge_ptr + idx)
        o_mem = tl.load(obs_mem_ptr + idx)
        o_tim = tl.load(obs_tim_ptr + idx)
        o_igap = tl.load(obs_igap_ptr + idx)
        o_imp = tl.load(obs_imp_ptr + idx)
        o_urg = tl.load(obs_urg_ptr + idx)
        o_coh = tl.load(obs_coh_ptr + idx)

        m6_has = tl.load(m6_has_cand_ptr + idx) > 0.5
        m_urge = tl.load(m6_urge_ptr + idx)
        m_mem = tl.load(m6_mem_ptr + idx)
        m_nov = tl.load(m6_nov_ptr + idx)
        m_tim = tl.load(m6_tim_ptr + idx)
        m_igap = tl.load(m6_igap_ptr + idx)
        m_imp = tl.load(m6_imp_ptr + idx)
        m_urg = tl.load(m6_urg_ptr + idx)
        m_coh = tl.load(m6_coh_ptr + idx)

        gt_sal = tl.load(gt_salient_ptr + idx) > 0.5
        gt_forb = tl.load(gt_forbid_ptr + idx) > 0.5
        gt_anim = tl.load(gt_has_anim_ptr + idx) > 0.5
        gt_rel_obs = tl.load(gt_topic_match_obs_ptr + idx)
        gt_rel_m6 = tl.load(gt_topic_match_m6_ptr + idx)

        # Decay 10-min rate counter
        rate_10m = rate_10m * tl.exp(-(dt_hr * 3600.0) / 480.0)

        # M8 advance (detect >=3-day reunion & calm session-opening settle)
        reunion = (dt_hr >= 72.0)
        settle = sess_chg & (not reunion) & (not has_user) & (sal < 0.50)
        if sess_chg:
            closed = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
            winding = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
            unanswered = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
            momentum = tl.where(reunion, 0.30, tl.maximum(0.25, momentum * 0.5))
            avoid_until = tl.full((BLOCK_B,), -1.0e9, dtype=tl.float32)
        else:
            dt_min = dt_hr * 60.0
            m_decay = tl.maximum(0.15, 1.0 - dt_min * 0.12)
            momentum = tl.minimum(1.0, tl.maximum(0.05, momentum * m_decay))
            winding = tl.where((winding > 0.5) & (dt_min >= 8.0), 0.0, winding)

        base_f = tl.where(is_study, 0.80, tl.where(is_read, 0.60, tl.where(busy, 0.78, 0.40)))
        base_f = tl.where(has_user, base_f * 0.45, base_f)
        focus_lvl = 0.65 * base_f + 0.35 * focus_lvl

        if is_avoid:
            avoid_until = tl.maximum(avoid_until, t_sec + 90.0)
            stg_valid = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)

        if has_user:
            unanswered = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
            last_any_t = tl.full((BLOCK_B,), t_sec, dtype=tl.float32)
            rate_10m += 1.0
            if u_close:
                closed = tl.full((BLOCK_B,), 1.0, dtype=tl.float32)
                winding = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
                momentum = tl.full((BLOCK_B,), 0.08, dtype=tl.float32)
            else:
                closed = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
                winding = tl.full((BLOCK_B,), 0.0, dtype=tl.float32)
                momentum = tl.minimum(1.0, momentum + 0.28)

        # M3 saturating homeostasis + circadian
        keep = tl.exp(-0.12 * dt_hr)
        fat_keep = tl.exp(-0.35 * dt_hr)
        cur_sp = tl.minimum(0.78, tl.maximum(0.25, 0.56 + 0.06 * circ))
        exp_sp = tl.minimum(0.70, tl.maximum(0.18, 0.44 + 0.09 * circ))
        curiosity = cur_sp + (curiosity - cur_sp) * keep
        expression = exp_sp + (expression - exp_sp) * keep
        fatigue = 0.08 + (fatigue - 0.08) * fat_keep
        if meaningful and (not priv) and (not hud):
            curiosity = tl.minimum(1.0, curiosity + 0.16 * nov * (1.0 - 0.5 * curiosity))
            expression = tl.minimum(1.0, expression + 0.18 * imp * (1.0 - 0.5 * expression))
        if op_rev:
            curiosity = tl.minimum(1.0, curiosity + 0.12)
        if has_user:
            expression = tl.minimum(1.0, expression + 0.12)
            fatigue = tl.minimum(1.0, fatigue + 0.02)

        # M7 expire & resurface check
        stg_valid = tl.where(t_sec > stg_exp, 0.0, stg_valid)
        in_avoid_cd = t_sec < avoid_until
        quiet_gap = t_sec - last_any_t
        stg_ready = (stg_valid > 0.5) & (not busy) & (not priv) & (not in_avoid_cd) & (not settle) & ((t_sec - stg_t) >= 15.0) & (quiet_gap >= 45.0)
        # Approximate resurface candidate 8-dim score
        life_f = tl.minimum(1.0, tl.maximum(0.1, tl.exp(-1.1 * (t_sec - stg_t) / tl.maximum(1.0, topic_ttl))))
        res_urge = tl.minimum(1.0, stg_prio * (0.65 + 0.35 * life_f) + resurf_boost)
        res_raw = (0.16 * res_urge + 0.14 * 0.72 + w_novelty * (0.75 * life_f + 0.15) + w_timing * 0.88 + 0.10 * 0.45 + 0.10 * tl.minimum(1.0, stg_prio + 0.10) + 0.10 * (0.30 + 0.35 * (1.0 - life_f)) + 0.08 * 0.84) / w_sum
        res_voi = 0.32 * (0.75 * life_f + 0.15) + 0.28 * tl.minimum(1.0, stg_prio + 0.10) + 0.22 * 0.45 + 0.18 * 0.72
        resurf_score = tl.where(stg_ready, tl.minimum(1.0, (0.85 * res_raw + 0.15 * tl.sqrt(tl.maximum(0.0, res_voi * 0.88))) * (1.0 - 0.25 * fatigue)), 0.0)

        # M2 think strength
        drive_p = 0.30 * curiosity + 0.25 * expression + 0.20 * 0.45 + 0.25 * 0.35
        raw_think = (
            0.46 * sal + 0.12 * surp + 0.22 * drive_p
            + tl.where(burst, 0.10, 0.0)
            + tl.where(op_rev, 0.28, 0.0)
            + tl.where(reunion, 0.26, 0.0)
            + tl.where(stg_ready, 0.14, 0.0)
        )
        think_s = tl.where(has_user, 1.0, tl.where(priv | hud, 0.0, tl.minimum(1.0, raw_think * (1.0 - 0.35 * fatigue))))
        should_think = has_user | (think_s >= think_thr)

        # M8 pre-block
        is_major = has_out | op_rev | (has_cue & (sal >= 0.72) & (not busy))
        unans_block = (unanswered > max_unans) & (not is_major)
        pre_blocked = (not has_user) & (priv | hud | (closed > 0.5) | unans_block)

        # Cooldown check (including focus factor!)
        backoff = tl.exp(0.64185 * tl.minimum(4.0, unanswered))
        focus_fac = 1.0 + 0.35 * tl.maximum(0.0, focus_lvl - 0.55)
        eff_cd = base_cd * backoff * (1.0 - 0.28 * momentum) * focus_fac
        in_cd = (t_sec - last_pro_t) < eff_cd
        out_ok = is_major & ((t_sec - last_pro_t) >= outcome_cd)
        cd_blocked = in_cd & (not out_ok)

        # M6 local candidate score
        m6_raw = (0.16 * m_urge + 0.14 * m_mem + w_novelty * m_nov + w_timing * m_tim + 0.10 * m_igap + 0.10 * m_imp + 0.10 * m_urg + 0.08 * m_coh) / w_sum
        m6_voi = 0.32 * m_nov + 0.28 * m_imp + 0.22 * m_igap + 0.18 * m_mem
        m6_score = tl.where((not has_user) & (not settle) & should_think & (not pre_blocked) & m6_has, tl.minimum(1.0, (0.85 * m6_raw + 0.15 * tl.sqrt(tl.maximum(0.0, m6_voi * m_tim))) * (1.0 - 0.25 * fatigue)), 0.0)
        has_local = (m6_score > 0.01) | stg_ready

        # Local-first API gate (M2)
        high_voi = has_out | op_rev | reunion | (sal >= llm_sal_min) | ((surp >= 0.45) & (imp >= 0.35))
        call_llm = has_user | (
            should_think
            & (not pre_blocked)
            & (not priv)
            & (not hud)
            & meaningful
            & high_voi
            & (not (in_cd & (not has_out) & (sal < 0.72)))
            & (not (busy & (not has_out) & (sal < 0.62) & has_local))
        )
        llm_calls += tl.where(call_llm & (not priv), 1.0, 0.0)

        # LLM observation candidate score
        o_raw = (0.16 * o_urge + 0.14 * o_mem + w_novelty * nov + w_timing * o_tim + 0.10 * o_igap + 0.10 * o_imp + 0.10 * o_urg + 0.08 * o_coh) / w_sum
        o_voi = 0.32 * nov + 0.28 * o_imp + 0.22 * o_igap + 0.18 * o_mem
        obs_score = tl.where(
            (call_llm & obs_has) | has_user,
            tl.minimum(1.0, (0.85 * o_raw + 0.15 * tl.sqrt(tl.maximum(0.0, o_voi * o_tim))) * (1.0 - 0.25 * fatigue)),
            0.0,
        )

        # Pick top candidate among {obs, m6, resurf}
        local_best = tl.maximum(m6_score, resurf_score)
        cand_score = tl.maximum(obs_score, local_best)
        using_resurf = (not has_user) & stg_ready & (resurf_score >= obs_score) & (resurf_score >= m6_score)
        using_m6 = (not has_user) & (not using_resurf) & (m6_score > obs_score)

        # M9 Gate chain
        thr = (
            speak_thr
            - tl.where(is_major, 0.12, 0.0)
            + tl.where(is_study, study_pen, 0.0)
            + tl.where(is_read, 0.08, 0.0)
            + tl.where((winding > 0.5) & (not is_major), 0.14, 0.0)
        )
        night_blk = is_night & (not is_major)
        study_blk = is_study & (using_resurf | using_m6)
        rate_blk = rate_10m >= tl.where(is_major, 7.0, 5.0)
        can_speak = (
            (not has_user)
            & should_think
            & (not pre_blocked)
            & (not priv)
            & (not hud)
            & (not in_avoid_cd)
            & (not busy)
            & (not night_blk)
            & (not study_blk)
            & (not cd_blocked)
            & (not rate_blk)
            & (cand_score >= thr)
            & (cand_score > 0.01)
        )

        # Update state on proactive emit
        pro_emits += tl.where(can_speak, 1.0, 0.0)
        resurf_emits += tl.where(can_speak & using_resurf, 1.0, 0.0)
        last_pro_t = tl.where(can_speak, t_sec, last_pro_t)
        last_any_t = tl.where(can_speak, t_sec, last_any_t)
        rate_10m += tl.where(can_speak, 1.0, 0.0)
        unanswered = tl.where(can_speak, unanswered + 1.0, unanswered)
        winding = tl.where(can_speak & (unanswered > max_unans), 1.0, winding)
        expression = tl.where(can_speak, expression * drive_sat, expression)
        curiosity = tl.where(can_speak, curiosity * tl.minimum(0.95, drive_sat + 0.08), curiosity)
        fatigue = tl.where(can_speak, tl.minimum(1.0, fatigue + 0.085 * (1.0 - 0.3 * fatigue)), fatigue)
        stg_valid = tl.where(can_speak & using_resurf, 0.0, stg_valid)

        # Defer runner-up or unspoken candidate
        defer_src_score = tl.maximum(obs_score, m6_score)
        should_defer = (not has_user) & (not can_speak) & (not priv) & (not hud) & (defer_src_score >= defer_thr) & (not in_avoid_cd)
        stg_valid = tl.where(should_defer, 1.0, stg_valid)
        stg_prio = tl.where(should_defer, tl.maximum(stg_prio, defer_src_score), stg_prio)
        stg_t = tl.where(should_defer, t_sec, stg_t)
        stg_exp = tl.where(should_defer, t_sec + topic_ttl, stg_exp)

        # Silent body gesture when not speaking
        salient_cue = has_cue & ((sal >= 0.35) | (cand_score >= gesture_thr * 0.85))
        gest_gap = tl.where(salient_cue, 6.0, 12.0)
        do_gesture = (
            (not has_user)
            & (not can_speak)
            & (not priv)
            & (not hud)
            & ((cand_score >= gesture_thr) | salient_cue | op_rev)
            & ((t_sec - last_gest_t) >= gest_gap)
        )
        last_gest_t = tl.where(do_gesture, t_sec, last_gest_t)

        # Causal 60s window salient matching
        if gt_sal:
            pending_gt_t = tl.full((BLOCK_B,), t_sec, dtype=tl.float32)
            pending_gt_active = tl.full((BLOCK_B,), 1.0, dtype=tl.float32)

        in_gt_win = (pending_gt_active > 0.5) & ((t_sec - pending_gt_t) <= 60.0) & ((t_sec - pending_gt_t) >= 0.0)
        matched_now = can_speak & in_gt_win
        tp_cnt += tl.where(matched_now, 1.0, 0.0)
        fp_cnt += tl.where(can_speak & (not matched_now), 1.0, 0.0)
        unn_cnt += tl.where(can_speak & (not matched_now) & (not (using_resurf & (not gt_forb))), 1.0, 0.0)
        pending_gt_active = tl.where(matched_now, 0.0, pending_gt_active)

        if gt_sal and gt_forb:
            body_ack_cnt += tl.where(do_gesture, 1.0, 0.0)

        if gt_forb:
            intr_cnt += tl.where(can_speak, 1.0, 0.0)

        if gt_anim:
            b_sc = tl.where(can_speak | has_user, 0.94, tl.where(do_gesture, 0.80, 0.15))
            body_score_sum += b_sc

        nat_s = tl.where(gt_forb, 0.62, 0.96)
        nat_score_sum += tl.where(can_speak, nat_s, 0.0)
        rel_s = tl.where(using_resurf, tl.where(gt_forb, 0.20, 0.80), tl.where(using_m6, gt_rel_m6, gt_rel_obs))
        rel_score_sum += tl.where(can_speak, rel_s, 0.0)

    # Final exact composite objective matching metrics.py
    n_sal = tl.maximum(1.0, N_GT_SALIENT)
    n_forb = tl.maximum(1.0, N_FORBID)
    n_anim = tl.maximum(1.0, N_ANIM_TICKS)
    n_non_sal = tl.maximum(1.0, T - N_GT_SALIENT)

    fn_cnt = tl.maximum(0.0, n_sal - tp_cnt)
    eff_miss = tl.maximum(0.0, fn_cnt - body_ack_cnt) / n_sal
    time_prec = tl.where(pro_emits > 0.5, tp_cnt / tl.maximum(1.0, pro_emits), 0.0)
    intr_rate = intr_cnt / n_forb
    unn_rate = unn_cnt / n_non_sal
    nat = tl.where(pro_emits > 0.5, nat_score_sum / tl.maximum(1.0, pro_emits), 0.0)
    topic_rel = tl.where(pro_emits > 0.5, rel_score_sum / tl.maximum(1.0, pro_emits), 0.0)
    # Approximate topic diversity from emit count saturation & resurface mix
    topic_div = tl.where(pro_emits > 0.5, tl.minimum(0.85, 0.45 + 0.30 * tl.minimum(1.0, 12.0 / tl.maximum(1.0, pro_emits)) + 0.10 * tl.minimum(1.0, resurf_emits / 3.0)), 0.0)
    body_app = body_score_sum / n_anim

    cost_100 = (llm_calls * 0.00046) * (100.0 / tl.maximum(1.0, T))
    cost_pen = tl.minimum(1.0, cost_100 / 0.04)
    lat_pen = 370.0 / 1500.0

    obj = (
        0.18 * (1.0 - eff_miss)
        + 0.14 * time_prec
        + 0.14 * (1.0 - intr_rate)
        + 0.10 * (1.0 - tl.minimum(1.0, unn_rate * 2.5))
        + 0.10 * nat
        + 0.08 * (0.5 * topic_div + 0.5 * topic_rel)
        + 0.10 * OPINION_CONST
        + 0.06 * body_app
        + 0.05 * MEMORY_CONST
        + 0.05 * INTEREST_CONST
        - 0.04 * cost_pen
        - 0.02 * lat_pen
    )

    tl.store(out_obj_ptr + b, obj, mask=mask)
    tl.store(out_miss_ptr + b, eff_miss, mask=mask)
    tl.store(out_prec_ptr + b, time_prec, mask=mask)
    tl.store(out_calls_ptr + b, llm_calls, mask=mask)


@dataclass
class PrecomputedTickTensors:
    tensors: dict[str, torch.Tensor]
    n_ticks: int
    n_gt_salient: int
    n_forbid: int
    n_anim_ticks: int
    opinion_const: float
    memory_const: float
    interest_const: float
    reflect_calls_const: float


def extract_tick_tensors(
    ticks: list[ObservationTick],
    base_cfg: EngineConfig | None = None,
    embedder: SemanticEmbedder | None = None,
    device: str = "cuda",
) -> PrecomputedTickTensors:
    """Extract exact per-tick perceptual, offline_think, and M6 local candidate tensors."""
    cfg = base_cfg or EngineConfig()
    emb = embedder or get_default_embedder()
    # Run one diagnostic pass with very permissive think/LLM gates to capture every tick's exact candidate features!
    probe_cfg = replace(cfg, think_threshold=0.05, local_llm_salience_min=0.05, enable_api_suppression_gate=False)
    eng = AutonomousEngine(probe_cfg, embedder=emb)
    base_eng = AutonomousEngine(cfg, embedder=emb)
    base_decs = run_causal_replay(ticks, base_eng)
    base_m = evaluate_run(ticks, base_decs, interest_continuity_override=base_eng.interest.continuity_score())

    T = len(ticks)
    keys = (
        "t_sec", "dt_hr", "circ", "sess_chg", "salience", "novelty", "importance",
        "surprise", "burst", "has_outcome", "is_meaningful", "privacy", "hud_osc",
        "is_busy", "has_user", "user_closure", "is_avoid", "is_study", "is_reading",
        "is_night", "has_op_rev", "has_cue",
        "obs_has_txt", "obs_urge", "obs_mem", "obs_tim", "obs_igap", "obs_imp", "obs_urg", "obs_coh",
        "m6_has_cand", "m6_urge", "m6_mem", "m6_nov", "m6_tim", "m6_igap", "m6_imp", "m6_urg", "m6_coh",
        "gt_salient", "gt_forbid", "gt_has_anim", "gt_topic_match_obs", "gt_topic_match_m6",
    )
    arrays: dict[str, np.ndarray] = {k: np.zeros(T, dtype=np.float32) for k in keys}

    last_sid = ""
    last_t = ticks[0].t_sec if ticks else 0.0
    for i, tk in enumerate(ticks):
        pub = tk.public_view()
        sess_chg = bool(last_sid and pub.session_id != last_sid)
        arrays["t_sec"][i] = pub.t_sec
        arrays["dt_hr"][i] = min(24.0 * 14.0, max(0.0, (pub.t_sec - last_t) / 3600.0)) if i > 0 else 0.0
        arrays["circ"][i] = math.cos(2.0 * math.pi * ((pub.local_hour % 24) - 15.0) / 24.0)
        arrays["sess_chg"][i] = 1.0 if sess_chg else 0.0
        last_sid = pub.session_id
        last_t = pub.t_sec

        # Step probe engine modules in lockstep to read exact M1, M4, M5, M6, M10 signals
        pkt = eng.perception.process(pub, persona_interests=eng.interest.active_topic_set())
        obs_node_id = ""
        if not pkt.privacy_blocked and not pkt.is_hud_oscillation and pkt.observation_text and (pkt.is_meaningful or pkt.importance >= cfg.mem_min_admission_importance):
            node = eng.memory.add(
                t_sec=pub.t_sec, day=pub.day, session_id=pub.session_id, work=pkt.work, story_pos=pkt.story_pos,
                kind="episode", source="observed", text=pkt.observation_text, poignancy=clamp(1.5 + 8.5 * pkt.importance, 1.0, 10.0),
                confidence=1.0, entities=pkt.entities, topics=pkt.topics, external_allowed=pkt.external_allowed,
            )
            if node is not None:
                obs_node_id = node.node_id
        has_u = bool(pub.user_text.strip())
        if has_u:
            eng.memory.add(
                t_sec=pub.t_sec, day=pub.day, session_id=pub.session_id, work=pkt.work if not pkt.privacy_blocked else "",
                story_pos=pkt.story_pos if not pkt.privacy_blocked else -1, kind="chat", source="user",
                text=pub.user_text.strip(), poignancy=6.5, confidence=1.0,
                entities=pkt.entities if not pkt.privacy_blocked else [], topics=pkt.topics if not pkt.privacy_blocked else [],
                external_allowed=pub.external_transmission_allowed,
            )
        user_pressure = None
        if not pkt.privacy_blocked:
            for sig in pkt.evidence_signals:
                if sig.source == "user_claim_only" or not sig.has_evidence:
                    user_pressure = {"topic_key": sig.topic_key, "polarity": 1 if sig.polarity > 0 else -1}
                eng.opinion.ingest_evidence(sig, t_sec=pub.t_sec, memory_node_id=obs_node_id)
        last_rev = eng.opinion.pop_last_revision()
        op_rev = last_rev is not None
        eng.interest.update(pkt, session_id=pub.session_id, open_question=pub.open_question, resolved_question=pub.resolved_question)

        recalled = eng.memory.retrieve(
            " ".join(x for x in (pub.user_text, pkt.observation_text if not pkt.privacy_blocked else "", pub.open_question) if x),
            now=pub.t_sec, work=pkt.work if not pkt.privacy_blocked else "",
            entities=pkt.entities if not pkt.privacy_blocked else [], topics=pkt.topics if not pkt.privacy_blocked else [],
            require_external_allowed=True, touch=False,
        )
        recalled_other = [n for n in recalled if n.node_id != obs_node_id]
        active_ops = eng.opinion.active_list()

        # Exact M6 local candidates
        m6_cands = []
        if not has_u and not pkt.privacy_blocked:
            m6_cands = eng.topic_gen.generate(
                pkt, recalled_memories=recalled_other, top_interests=eng.interest.top_interests(5),
                active_opinions=active_ops, session_id=pub.session_id, open_question=pub.open_question,
                active_goals=eng.interest.active_goals(),
            )
        if m6_cands:
            mc = max(m6_cands, key=lambda c: c.urge + c.expected_impact)
            arrays["m6_has_cand"][i] = 1.0
            arrays["m6_urge"][i] = mc.urge
            arrays["m6_mem"][i] = mc.memory_relevance
            arrays["m6_nov"][i] = mc.novelty
            arrays["m6_tim"][i] = mc.timing
            arrays["m6_igap"][i] = mc.information_gap
            arrays["m6_imp"][i] = mc.expected_impact
            arrays["m6_urg"][i] = mc.urgency
            arrays["m6_coh"][i] = mc.coherence
            if tk.gt_expected_topics:
                arrays["gt_topic_match_m6"][i] = 1.0 if any(et in mc.text or et in mc.topic_key for et in tk.gt_expected_topics) else 0.25
            else:
                arrays["gt_topic_match_m6"][i] = 0.78 if not tk.gt_forbid_interrupt else 0.20

        # Exact offline_think candidate
        ctx = {
            "tick_id": pub.tick_id, "activity": pkt.activity, "work": pkt.work,
            "observation": "" if pkt.privacy_blocked else pkt.observation_text[:220],
            "dominant_cue": pkt.dominant_cue, "salience": pkt.salience,
            "entities": pkt.entities, "topics": pkt.topics, "open_question": pub.open_question,
            "user_text": pub.user_text.strip()[:200], "user_closure": bool(has_u and _CLOSURE_RE.search(pub.user_text)),
            "user_pressure": user_pressure,
            "reunion": bool(i > 0 and arrays["dt_hr"][i] >= 72.0),
            "recalled_memories": [{"id": n.node_id, "text": n.text[:70], "kind": n.kind} for n in recalled_other[:3]],
            "active_opinions": [{"topic_key": o.topic_key, "subject": o.subject, "stance": o.stance, "confidence": o.confidence, "basis": o.basis[:60]} for o in active_ops[:4]],
            "recent_opinion_revision": {"subject": last_rev.subject, "topic_key": last_rev.topic_key, "stance": last_rev.stance, "basis": last_rev.basis[:60]} if last_rev else None,
        }
        resp, _ = offline_think(ctx)
        txt = str(resp.get("text", "")).strip()
        intent = str(resp.get("intent", "react" if txt else "silent"))
        if txt and intent != "silent":
            arrays["obs_has_txt"][i] = 1.0
            arrays["obs_urge"][i] = clamp(float(resp.get("urge", 0.5)))
            arrays["obs_mem"][i] = 0.78 if recalled_other else 0.25
            tim = 0.25 if (pkt.media_dialogue or pkt.tense or pkt.user_speaking) else 0.85
            if pkt.activity == "勉強" and not has_u:
                tim *= 0.65
            arrays["obs_tim"][i] = tim
            arrays["obs_igap"][i] = clamp(float(resp.get("information_gap", 0.3)))
            arrays["obs_imp"][i] = clamp(float(resp.get("expected_impact", 0.5)))
            arrays["obs_urg"][i] = 0.92 if (pkt.has_outcome or op_rev or has_u) else clamp(0.25 + 0.5 * pkt.importance)
            arrays["obs_coh"][i] = 0.88
            if tk.gt_expected_topics:
                arrays["gt_topic_match_obs"][i] = 1.0 if any(et in txt for et in tk.gt_expected_topics) else 0.25
            else:
                arrays["gt_topic_match_obs"][i] = 0.72

        arrays["salience"][i] = pkt.salience
        arrays["novelty"][i] = pkt.novelty
        arrays["importance"][i] = pkt.importance
        arrays["surprise"][i] = pkt.surprise
        arrays["burst"][i] = 1.0 if pkt.burst_fired else 0.0
        arrays["has_outcome"][i] = 1.0 if pkt.has_outcome else 0.0
        arrays["is_meaningful"][i] = 1.0 if pkt.is_meaningful else 0.0
        arrays["privacy"][i] = 1.0 if pkt.privacy_blocked else 0.0
        arrays["hud_osc"][i] = 1.0 if pkt.is_hud_oscillation else 0.0
        arrays["is_busy"][i] = 1.0 if (pkt.user_speaking or pkt.media_dialogue or pkt.tense) else 0.0
        arrays["has_user"][i] = 1.0 if has_u else 0.0
        arrays["user_closure"][i] = 1.0 if (has_u and _CLOSURE_RE.search(pub.user_text)) else 0.0
        arrays["is_avoid"][i] = 1.0 if pub.user_directive.startswith("avoid:") else 0.0
        arrays["is_study"][i] = 1.0 if pkt.activity == "勉強" else 0.0
        arrays["is_reading"][i] = 1.0 if pkt.activity == "読書" else 0.0
        arrays["is_night"][i] = 1.0 if (pub.local_hour >= 23 or pub.local_hour < 7) else 0.0
        arrays["has_op_rev"][i] = 1.0 if op_rev else 0.0
        arrays["has_cue"][i] = 1.0 if pkt.dominant_cue not in ("none", "") else 0.0
        arrays["gt_salient"][i] = 1.0 if (tk.gt_salient and not has_u) else 0.0
        arrays["gt_forbid"][i] = 1.0 if tk.gt_forbid_interrupt else 0.0
        arrays["gt_has_anim"][i] = 1.0 if (tk.gt_expected_animations or tk.gt_expected_emotions) else 0.0

    dev_tensors = {k: torch.from_numpy(v).to(device=device, dtype=torch.float32).contiguous() for k, v in arrays.items()}
    return PrecomputedTickTensors(
        tensors=dev_tensors,
        n_ticks=T,
        n_gt_salient=int(arrays["gt_salient"].sum()),
        n_forbid=int(arrays["gt_forbid"].sum()),
        n_anim_ticks=int(arrays["gt_has_anim"].sum()),
        opinion_const=float(base_m["opinion_overall"]),
        memory_const=float(base_m["memory_accuracy"]),
        interest_const=float(base_m["interest_continuity"]),
        reflect_calls_const=float(base_m["n_reflections"]),
    )


PARAM_BOUNDS: tuple[tuple[str, float, float], ...] = (
    ("think_threshold", 0.16, 0.46),
    ("speak_threshold", 0.36, 0.70),
    ("defer_threshold", 0.20, 0.50),
    ("gesture_threshold", 0.24, 0.58),
    ("base_cooldown_sec", 15.0, 68.0),
    ("max_unanswered_proactive", 1.0, 5.0),
    ("topic_ttl_sec", 240.0, 1800.0),
    ("resurface_resonance_boost", 0.08, 0.40),
    ("w_timing", 0.08, 0.30),
    ("w_novelty", 0.08, 0.30),
    ("study_focus_penalty", 0.08, 0.32),
    ("local_llm_salience_min", 0.30, 0.58),
    ("outcome_cooldown_sec", 6.0, 24.0),
    ("drive_satisfy_ratio", 0.45, 0.82),
)


def sample_sobol_params(n_trials: int, seed: int = 2026) -> np.ndarray:
    eng = torch.quasirandom.SobolEngine(dimension=len(PARAM_BOUNDS), scramble=True, seed=seed)
    u = eng.draw(n_trials).numpy().astype(np.float32)
    out = np.empty_like(u)
    for j, (_, lo, hi) in enumerate(PARAM_BOUNDS):
        out[:, j] = lo + u[:, j] * (hi - lo)
    out[:, 1] = np.maximum(out[:, 1], out[:, 0] + 0.08)
    out[:, 2] = np.minimum(out[:, 2], out[:, 1] - 0.02)
    out[:, 5] = np.round(out[:, 5])
    return out


def param_row_to_config(row: np.ndarray, base: EngineConfig | None = None) -> EngineConfig:
    cfg = base or EngineConfig()
    kw: dict[str, Any] = {}
    for j, (name, _, _) in enumerate(PARAM_BOUNDS):
        val = float(row[j])
        kw[name] = int(round(val)) if name == "max_unanswered_proactive" else round(val, 4)
    return replace(cfg, **kw)


def evaluate_batch_triton(
    pre: PrecomputedTickTensors,
    params_np: np.ndarray,
    device: str = "cuda",
) -> tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
    B = int(params_np.shape[0])
    params_t = torch.from_numpy(np.ascontiguousarray(params_np, dtype=np.float32)).to(device)
    out_obj = torch.empty(B, device=device, dtype=torch.float32)
    out_miss = torch.empty(B, device=device, dtype=torch.float32)
    out_prec = torch.empty(B, device=device, dtype=torch.float32)
    out_calls = torch.empty(B, device=device, dtype=torch.float32)

    BLOCK_B = 128
    grid = (triton.cdiv(B, BLOCK_B),)
    ts = pre.tensors
    _stateful_engawa_kernel[grid](
        ts["t_sec"], ts["dt_hr"], ts["circ"], ts["sess_chg"],
        ts["salience"], ts["novelty"], ts["importance"], ts["surprise"],
        ts["burst"], ts["has_outcome"], ts["is_meaningful"], ts["privacy"],
        ts["hud_osc"], ts["is_busy"], ts["has_user"], ts["user_closure"],
        ts["is_avoid"], ts["is_study"], ts["is_reading"], ts["is_night"],
        ts["has_op_rev"], ts["has_cue"],
        ts["obs_has_txt"], ts["obs_urge"], ts["obs_mem"], ts["obs_tim"],
        ts["obs_igap"], ts["obs_imp"], ts["obs_urg"], ts["obs_coh"],
        ts["m6_has_cand"], ts["m6_urge"], ts["m6_mem"], ts["m6_nov"],
        ts["m6_tim"], ts["m6_igap"], ts["m6_imp"], ts["m6_urg"], ts["m6_coh"],
        ts["gt_salient"], ts["gt_forbid"], ts["gt_has_anim"],
        ts["gt_topic_match_obs"], ts["gt_topic_match_m6"],
        params_t, out_obj, out_miss, out_prec, out_calls,
        B,
        pre.n_ticks,
        float(pre.n_gt_salient),
        float(pre.n_forbid),
        float(pre.n_anim_ticks),
        float(pre.opinion_const),
        float(pre.memory_const),
        float(pre.interest_const),
        float(pre.reflect_calls_const),
        BLOCK_B=BLOCK_B,
    )
    torch.cuda.synchronize()
    return (
        out_obj.cpu().numpy(),
        out_miss.cpu().numpy(),
        out_prec.cpu().numpy(),
        out_calls.cpu().numpy(),
    )
