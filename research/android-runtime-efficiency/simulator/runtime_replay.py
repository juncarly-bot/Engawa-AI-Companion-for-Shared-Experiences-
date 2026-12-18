"""Deterministic virtual-time replay of the Engawa Phase 9 runtime.

This is NOT a device measurement. It replays the documented Phase 9 control flow
(AdaptiveTurbo, MuseOverlay observation loop, PlaybackService audio pipeline,
WebpMascot render cadence) against synthetic activity profiles and counts operations
using the analytical cost model in `cost_model.py`.

The simulation advances in 100 ms ticks; handler delays below one tick are rounded up.
CADENCE-SENSITIVE loops (mascot draws, expression ticks, poll, audio blocks, VAD windows,
YAMNet inferences) are scheduled on a millisecond clock so that 38/72/160/750 ms periods
are represented accurately (the outer loop only samples the clock every 100 ms).

Baseline semantics of note (evidence: source lines in reports/01_STATIC_ANALYSIS.md):
  * `salientAudio` is only cleared in clearAudio()/resetScene()/legacy evaluate(); the v3
    autonomous `evaluate()` returns before the legacy reset, so after the first salient
    audio / transcribed speech in an app session, `turboDelay` sees audio=true forever and
    locks observation into the 1.2 s burst until the app changes or the screen turns off.
    The baseline model reproduces this ("sticky salient").
  * `observeScreen()` calls `turboDelay()` on every invocation, including reschedule-only
    wakes, mutating unchangedStreak / decision counters. The baseline reproduces this.
  * Each accessibility event calls `schedule()`, which re-posts the observe runnable; on a
    continuous-change stream the 12 s debounce expires and `settle` becomes 0, so
    observeScreen runs again. Baseline counts schedule() and observe wakes per event.
  * `scheduleReplay()` after a v3 evaluation uses AdaptiveTurbo for ゲーム/動画 but the
    fixed 15 s fallback for 読書/勉強/自動 (autonomous path).
"""
from __future__ import annotations

import math
import random
from dataclasses import dataclass, field
from typing import Dict, List

import cost_model as cm
import policies as pol


def _ticks(ms: float) -> int:
    return int(math.ceil(ms / cm.TICK_MS - 1e-9))


INF = 10**15
INF_MS = 10**15

BUNDLE_FLAGS = {
    "baseline":           dict(a11y=False, turbo_fix=False, render=False, budget=False, audio=False),
    "A_a11y_turbo":       dict(a11y=True,  turbo_fix=True,  render=False, budget=False, audio=False),
    "B_render":           dict(a11y=False, turbo_fix=False, render=True,  budget=False, audio=False),
    "C_thermal_ocr":      dict(a11y=False, turbo_fix=False, render=False, budget=True,  audio=False),
    "D_audio_lifecycle":  dict(a11y=False, turbo_fix=False, render=False, budget=False, audio=True),
    "ALL":                dict(a11y=True,  turbo_fix=True,  render=True,  budget=True,  audio=True),
}


# ---------------------------------------------------------------------------
# Scenario generation
# ---------------------------------------------------------------------------
@dataclass
class Scenario:
    name: str
    minutes: int
    n: int
    interactive: List[int]
    app: List[int]                 # 0 target permitted, 1 other permitted, 2 home, 3 excluded, 4 none
    a11y: List[int]                # accessibility events per tick (non-excluded packages)
    content: List[int]             # visible text/content change
    visual: List[int]              # visual change / cut / pan
    important: List[int]           # start tick of a short-lived important event
    important_vis_ticks: int
    salient: List[int]             # salient audio cue
    audio_busy: List[int]          # playback audio above -49 dB
    speech: List[int]              # VAD speech active
    phrase_end: List[int]          # speech phrase closes
    silence: List[int]             # near-digital-silence blocks
    motion: List[int]              # a mascot action clip is playing
    speaking: List[int]            # TTS speaking
    thermal: List[int]
    battery: List[int]
    power_save: List[int]
    permission_ok: List[int]       # overlay + accessibility + observe consent
    record_ok: List[int]           # RECORD_AUDIO permission
    alive: List[int]               # process alive / service available
    vision: List[int]              # cloud vision image path eligible
    rotate: List[int]
    activity: List[int]            # 0 game, 1 video, 2 study, 3 idle
    logs_enabled: bool = False
    life_support: bool = False
    phrase_seconds: float = 1.5
    meta: Dict[str, object] = field(default_factory=dict)


def _activity_events(rng: random.Random, rate_per_tick: float) -> int:
    """Integer event count with mean rate_per_tick (deterministic given rng)."""
    base = int(rate_per_tick)
    frac = rate_per_tick - base
    return base + (1 if rng.random() < frac else 0)


def _fill_activity(s: Scenario, start: int, end: int, activity: str, rng: random.Random,
                   app_id: int) -> None:
    n = end - start
    if n <= 0:
        return
    act_code = {"game": 0, "video": 1, "study": 2, "idle": 3}[activity]
    for i in range(n):
        t = start + i
        s.app[t] = app_id
        s.interactive[t] = 1
        s.activity[t] = act_code
        if activity == "game":
            storm = (i % 180) < 35            # HUD/animation burst every 18 s (3.5 s)
            # SurfaceView games emit few accessibility events; UI-heavy titles emit more.
            rate = 8.0 if storm else 0.6
            s.a11y[t] = int(rate * 0.1) + (1 if rng.random() < (rate * 0.1 - int(rate * 0.1)) else 0)
            if i % 7 == 3:
                s.content[t] = 1
            if i % 300 == 270 or i % 370 == 0:
                s.visual[t] = 1
            if i % 450 == 0:                  # important outcome every 45 s, visible 2.5 s
                for k in range(t, min(end, t + 25)):
                    s.content[k] = 1
                    s.app[k] = app_id
                    s.interactive[k] = 1
                s.important[t] = 1
                s.salient[t] = 1
            s.audio_busy[t] = 1 if ((i % 500) < 420 or rng.random() < 0.3) else 0
            # 8 s dialogue every 60 s (speech onset is also a VAD / salient cue)
            if (i % 600) < 80:
                s.speech[t] = 1 if rng.random() < 0.75 else 0
                if (i % 600) % 18 == 17:
                    s.phrase_end[t] = 1
                if (i % 600) == 0:
                    s.salient[t] = 1
            if i % 150 == 0 and (i % 600) >= 200:
                s.salient[t] = 1
            s.silence[t] = 0 if s.audio_busy[t] else 1
            if (i % 450) < 30 or (i % 95) < 12:
                s.motion[t] = 1
            if (i % 900) < 25:
                s.speaking[t] = 1
        elif activity == "video":
            # fullscreen players rarely emit accessibility events; occasional skip/controls burst
            s.a11y[t] = 1 if rng.random() < 0.03 else 0
            if (i % 300) < 10:
                s.a11y[t] += 5
            if (i % 400) < 280:               # 28 s subtitles + 12 s quiet in a 40 s cycle
                if i % 25 == 5:
                    s.content[t] = 1
                s.speech[t] = 1 if rng.random() < 0.7 else 0
                if i % 20 == 19:
                    s.phrase_end[t] = 1
            if i % 300 == 0 or i % 410 == 0:
                s.visual[t] = 1
            if i % 900 == 0:                  # important reveal every 90 s, visible 3 s
                for k in range(t, min(end, t + 30)):
                    s.content[k] = 1
                    s.app[k] = app_id
                    s.interactive[k] = 1
                s.important[t] = 1
                s.salient[t] = 1
            if i % 450 == 225:
                s.salient[t] = 1
            s.audio_busy[t] = 1 if (i % 100) < 90 else 0
            s.silence[t] = 0 if s.audio_busy[t] else 1
            if (i % 900) < 30 or (i % 120) < 8:
                s.motion[t] = 1
            if (i % 1500) < 20:
                s.speaking[t] = 1
        elif activity == "study":
            s.a11y[t] = 1 if rng.random() < 0.05 else 0
            if (i % 600) < 25:                # swipe every 60 s
                s.a11y[t] += 12
            if i % 300 == 150:                # page turn every 30 s
                s.content[t] = 1
                s.visual[t] = 1
            s.audio_busy[t] = 1 if (i % 700) < 100 else 0
            s.silence[t] = 0 if s.audio_busy[t] else 1
            if (i % 250) < 10:
                s.motion[t] = 1
            if (i % 2400) < 15:
                s.speaking[t] = 1
        elif activity == "idle":
            s.audio_busy[t] = 1 if (i % 2000) < 40 else 0
            s.silence[t] = 0 if s.audio_busy[t] else 1
            if (i % 500) < 8:
                s.motion[t] = 1
    return


def _common_defaults(n: int):
    return dict(
        interactive=[1] * n, app=[0] * n, a11y=[0] * n, content=[0] * n, visual=[0] * n,
        important=[0] * n, salient=[0] * n, audio_busy=[0] * n, speech=[0] * n,
        phrase_end=[0] * n, silence=[1] * n, motion=[0] * n, speaking=[0] * n,
        thermal=[0] * n, battery=[100] * n, power_save=[0] * n, permission_ok=[1] * n,
        record_ok=[1] * n, alive=[1] * n, vision=[0] * n, rotate=[0] * n,
        activity=[0] * n,
    )


def _profile_seed(profile: str, seed: int) -> int:
    return seed + sum((i + 1) * ord(c) for i, c in enumerate(profile)) % 100003


def build_scenario(profile: str, minutes: int, seed: int = 20261219) -> Scenario:
    n = minutes * 600  # 10 ticks/s * 60 s
    rng = random.Random(_profile_seed(profile, seed))
    s = Scenario(name=profile, minutes=minutes, n=n, important_vis_ticks=25, **_common_defaults(n))
    # gentle default drain: 100 -> 94 over the run (mixed overrides)
    for t in range(n):
        s.battery[t] = max(20, 100 - int(6 * t / max(1, n - 1)))
    if profile in ("game", "video", "study", "idle"):
        _fill_activity(s, 0, n, profile, rng, 0)
    elif profile == "thermal_ramp":
        _fill_activity(s, 0, n, "game", rng, 0)
        schedule = [(0, 10, 0), (10, 18, 1), (18, 30, 2), (30, 36, 3), (36, 40, 4),
                    (40, 48, 3), (48, 56, 2), (56, 60, 1), (60, 10**9, 0)]
        for t in range(n):
            mnt = t / 600.0
            for a, b, val in schedule:
                if a <= mnt < b:
                    s.thermal[t] = val
                    break
            s.battery[t] = max(20, 100 - int(mnt * 0.25))
        s.meta["thermal_schedule_minutes"] = schedule
    elif profile == "mixed_8h":
        if minutes != 480:
            raise ValueError("mixed_8h is defined for 480 minutes")
        s.logs_enabled = True
        s.life_support = True
        s.phrase_seconds = 1.6
        s.meta["vision_enabled"] = True
        hour = 36_000  # ticks per hour
        activities = ["study", "game", "video", "game", "study", "video", "game", "study"]
        for h in range(8):
            base = h * hour
            act = activities[h]
            _fill_activity(s, base, base + 20 * 600, act, rng, 0)
            _fill_activity(s, base + 32 * 600, base + 42 * 600, act, rng, 0)
            _fill_activity(s, base + 44 * 600, base + 58 * 600,
                           "video" if act == "game" else act, rng, 0)
            for t in range(base + 42 * 600, base + 44 * 600):
                s.app[t] = 1
                s.interactive[t] = 1
            for t in range(base + 58 * 600, base + 60 * 600):
                s.app[t] = 2
                s.interactive[t] = 1
            # screen off 20-32 min
            for t in range(base + 20 * 600, base + 32 * 600):
                s.interactive[t] = 0; s.a11y[t] = 0; s.content[t] = 0; s.visual[t] = 0
                s.important[t] = 0; s.salient[t] = 0; s.audio_busy[t] = 0; s.speech[t] = 0
                s.phrase_end[t] = 0; s.silence[t] = 1; s.motion[t] = 0; s.speaking[t] = 0
        # excluded app (bank) 10-11 min in hours 3 and 5
        for h in (3, 5):
            for t in range(h * hour + 10 * 600, h * hour + 11 * 600):
                s.app[t] = 3; s.content[t] = 0; s.visual[t] = 0; s.important[t] = 0
                s.salient[t] = 0; s.a11y[t] = 2; s.audio_busy[t] = 0; s.speech[t] = 0
                s.phrase_end[t] = 0; s.silence[t] = 1; s.motion[t] = 0; s.speaking[t] = 0
        # thermal episodes (hours 2 and 6)
        for t in range(2 * hour + 34 * 600, 2 * hour + 48 * 600):
            s.thermal[t] = 2
        for t in range(2 * hour + 48 * 600, 2 * hour + 50 * 600):
            s.thermal[t] = 3
        for t in range(2 * hour + 50 * 600, 2 * hour + 52 * 600):
            s.thermal[t] = 4
        for t in range(2 * hour + 52 * 600, 2 * hour + 56 * 600):
            s.thermal[t] = 1
        for t in range(6 * hour + 5 * 600, 6 * hour + 15 * 600):
            s.thermal[t] = 2
        for t in range(6 * hour + 15 * 600, 6 * hour + 19 * 600):
            s.thermal[t] = 3
        # battery 70% -> 18% over 8 h, power save at <= 20
        for t in range(n):
            pct = int(round(70 - 52 * t / max(1, n - 1)))
            s.battery[t] = pct
            s.power_save[t] = 1 if pct <= 20 else 0
        # network failures (3 x 2 min) recorded for the narrative/checklist
        s.meta["network_fail_windows_ticks"] = [(h * hour + 25 * 600, h * hour + 27 * 600) for h in (1, 4, 7)]
        # observe/permission revoke in hour 4 minutes 5-6
        for t in range(4 * hour + 5 * 600, 4 * hour + 6 * 600):
            s.permission_ok[t] = 0
        # RECORD_AUDIO revoked in hour 5 minutes 30-32
        for t in range(5 * hour + 30 * 600, 5 * hour + 32 * 600):
            s.record_ok[t] = 0
        # process death 3h30m for 30 s, then user reopens
        for t in range(3 * hour + 30 * 600, 3 * hour + 30 * 600 + 300):
            s.alive[t] = 0
        # rotation events
        for h, m in ((1, 10), (3, 15), (5, 10), (6, 40)):
            s.rotate[h * hour + m * 600] = 1
        for t in range(n):
            s.vision[t] = 1 if (s.interactive[t] and s.app[t] in (0, 1)) else 0
    else:
        raise ValueError(f"unknown profile {profile}")
    return s


# ---------------------------------------------------------------------------
# Simulation
# ---------------------------------------------------------------------------
def simulate(scenario: Scenario, bundle: str, trace: list | None = None) -> Dict[str, float]:
    flags = BUNDLE_FLAGS[bundle]
    use_a11y = flags["a11y"]
    turbo_fix = flags["turbo_fix"]
    use_render = flags["render"]
    use_budget = flags["budget"]
    use_audio = flags["audio"]

    n = scenario.n
    inter = scenario.interactive; app = scenario.app; a11y = scenario.a11y
    content = scenario.content; visual = scenario.visual; important = scenario.important
    salient = scenario.salient; audio_busy = scenario.audio_busy; speech = scenario.speech
    phrase_end = scenario.phrase_end; silence = scenario.silence; motion = scenario.motion
    speaking = scenario.speaking; thermal = scenario.thermal; battery = scenario.battery
    power_save = scenario.power_save; perm_ok = scenario.permission_ok; rec_ok = scenario.record_ok
    alive = scenario.alive; vision = scenario.vision; rotate = scenario.rotate

    m: Dict[str, float] = {k: 0.0 for k in cm.PROXY_WEIGHTS}
    m.update(
        ticks=0, important_total=0, important_detected=0, important_total_thermal=0,
        important_detected_thermal=0, ocr_skips=0, audio_block_alloc_bytes=0,
        yamnet_window_bytes=0, phrase_copy_bytes=0, phrase_float_bytes=0, bitmap_bytes=0,
        jpeg_bytes=0, audio_sessions=0, engine_reused=0, audio_gate_checks=0,
        audio_ui_posts=0, asr_offers=0, asr_drops_power=0, asr_drops_thermal=0,
        asr_queue_drops=0, thermal_ticks_0=0, thermal_ticks_1=0, thermal_ticks_2=0,
        thermal_ticks_3=0, thermal_ticks_4plus=0, tier_FULL=0, tier_LIGHT=0,
        tier_MODERATE=0, tier_SEVERE=0, screen_off_ticks=0, recover_ticks=0,
        daily_ticks=0, expression_ticks=0, speech_phrase_count=0, engine_steps=0,
        notification_updates_throttled=0, yamnet_paused_by_tier=0, asr_blocked_by_tier=0,
        vad_bypassed_blocks=0, process_restarts=0, permission_revocations=0,
        record_revocations=0, app_switches=0, audio_blocks=0, audio_active_ticks=0,
        light_scans=0, playback_poll_ticks=0, renders_rebuild=0, a11y_events_total=0,
        audio_resume_events=0, observe_captures_from_a11y=0,
    )

    budget = pol.RuntimeBudget()
    coalescer = pol.EventCoalescer()
    ocr_gate = pol.OcrReuseGate()
    vad_gate = pol.VadSilenceGate()
    retention = pol.EngineRetention()

    TURBO_BASE = cm.TURBO_BASE_MS
    TURBO_BURST = cm.TURBO_BURST_MS

    # overlay / turbo
    observe_due = INF
    first_change_at = -1
    change_at = -1
    last_screen_sample = -1
    package_hint = -1
    window_retries = 0
    salient_sticky = False
    salient_until = -1
    speech_until = -1
    turbo_burst_until = -1
    turbo_unchanged_streak = 0
    last_capture_unchanged = False
    last_capture_visual = False
    last_important_capture = -INF
    last_visual_capture_tick = -INF
    content_version = 0
    last_capture_version = -1

    capture_pending = 0
    capture_meta = None

    # ms-clock schedulers
    expr_due_ms = INF_MS
    render_due_ms = INF_MS
    render_interval_ms = cm.MASCOT_IDLE_FRAME_MS
    poll_due_ms = INF_MS
    block_due_ms = INF_MS
    recover_due = 15          # onStartCommand posts recover at 1500 ms
    daily_due = INF

    last_state_change_tick = 0
    last_notify_tick = -100
    last_notify_text = ""
    speaking_prev = 0
    motion_prev = 0
    expr_interval_ms = cm.EXPRESSION_TICK_MS
    overlay_visible_prev = False

    # audio state
    audio_active = False
    last_yam_ms = -INF_MS
    yamnet_ready = False
    yam_warm = 0
    phrase_close_pending = False
    vad_carry = 0
    phrase_samples = 0
    phrase_counter = 0
    gate_cache_tick = -100
    audio_event_pending = False
    engine_busy_until = -1
    pending_a11y_due = INF
    pending_a11y_pkg = -1

    important_pending: List[int] = []

    tier_name = "FULL"
    bo = None

    # fast local bindings for policy objects
    for t in range(n):
        m["ticks"] = t + 1
        now_ms = t * cm.TICK_MS + cm.TICK_MS - 1  # end of this tick's 100 ms window
        tick_start_ms = t * cm.TICK_MS
        interactive = inter[t]
        cur_app = app[t]
        thermal_now = thermal[t]
        pct = battery[t]
        psave = power_save[t]
        conserve = bool(psave or (0 <= pct <= 20))
        alive_now = alive[t]
        obs_perm = bool(perm_ok[t] and alive_now)
        rec_perm = bool(rec_ok[t] and alive_now)
        permitted_app = cur_app in (0, 1, 2)
        score_eligible = bool(obs_perm and interactive and permitted_app and thermal_now < 3)

        # thermal tallies
        if thermal_now == 0: m["thermal_ticks_0"] += 1
        elif thermal_now == 1: m["thermal_ticks_1"] += 1
        elif thermal_now == 2: m["thermal_ticks_2"] += 1
        elif thermal_now == 3: m["thermal_ticks_3"] += 1
        else: m["thermal_ticks_4plus"] += 1
        if not interactive:
            m["screen_off_ticks"] += 1

        # ---- budget ----
        bi = pol.BudgetInputs(thermal_now, bool(psave), pct, bool(interactive), bool(speaking[t]), False)
        if use_budget:
            bo = budget.step(now_ms, bi)
        else:
            raw = budget.raw_tier(bi)
            bo = pol.BudgetOutputs(raw, 0, 1.0, False, False, 0, "all", True, True, raw)
        tier_name = bo.tier
        m["tier_" + tier_name] += 1

        # ---- content version / important events ----
        if content[t] or visual[t] or important[t]:
            content_version += 1
            last_state_change_tick = t
        if important[t]:
            important_pending.append(t + scenario.important_vis_ticks)
            m["important_total"] += 1
            if thermal_now >= 2:
                m["important_total_thermal"] += 1
        while important_pending and important_pending[0] <= t:
            important_pending.pop(0)

        # ---- transitions (process death/restart, permissions, app switch, rotation) ----
        if t > 0:
            if alive[t - 1] and not alive_now:
                m["process_restarts"] += 1
                observe_due = INF; capture_pending = 0
                expr_due_ms = INF_MS; render_due_ms = INF_MS
                audio_active = False; block_due_ms = INF_MS; poll_due_ms = INF_MS
                package_hint = -1; first_change_at = -1; salient_sticky = False
                salient_until = -1; speech_until = -1
                last_screen_sample = -1; turbo_burst_until = -1; turbo_unchanged_streak = 0
                last_capture_version = -1
                if use_audio:
                    retention.pause(tick_start_ms)
                recover_due = INF; daily_due = INF
            elif (not alive[t - 1]) and alive_now:
                recover_due = t + 15
                expr_due_ms = tick_start_ms
                poll_due_ms = tick_start_ms
                daily_due = t + 200
            if perm_ok[t - 1] and not perm_ok[t]:
                m["permission_revocations"] += 1
            if rec_ok[t - 1] and not rec_ok[t]:
                m["record_revocations"] += 1
            if app[t - 1] != app[t]:
                m["app_switches"] += 1
                salient_sticky = False
                salient_until = -1
                speech_until = -1
                last_capture_unchanged = False
                last_capture_visual = False
                last_capture_version = -1
                content_version += 1
                last_important_capture = -INF
        if rotate[t]:
            m["renders_rebuild"] += 1
            render_due_ms = INF_MS

        # ---- observation prerequisites ----
        if not score_eligible:
            observe_due = INF
            package_hint = -1
            first_change_at = -1
            salient_sticky = False
            last_screen_sample = -1

        # ---- audio trigger windows ----
        is_salient_trigger = bool(salient[t]) or bool(phrase_end[t]) or (speech[t] and (t % 20 == 19))
        if is_salient_trigger:
            salient_until = max(salient_until, t + 25)
            if not turbo_fix:
                salient_sticky = True
        if speech[t]:
            speech_until = t + 10

        # ---- candidate trailing coalesced a11y evaluation ----
        if pending_a11y_due <= t:
            pending_a11y_due = INF
            m["a11y_schedule_calls"] += 1
            m["main_wakeups"] += 1
            if score_eligible and cur_app in (0, 1):
                if cur_app != package_hint:
                    m["light_scans"] += 1
                    package_hint = cur_app
                    last_capture_unchanged = False
                    last_capture_version = -1
                    content_version += 1
                    window_retries = 0
                if first_change_at < 0:
                    first_change_at = t
                change_at = t
                elapsed_ms = (t - first_change_at) * cm.TICK_MS
                settle = max(0, min(3500, 12000 - elapsed_ms))
                settle = min(settle, max(0, min(1500, 5000 - elapsed_ms)))
                observe_due = min(observe_due, t + _ticks(settle))

        # ---- audio service poll & event-driven wake (candidate) ----
        if alive_now:
            if poll_due_ms == INF_MS:
                poll_due_ms = tick_start_ms
            if use_audio and audio_event_pending:
                poll_due_ms = min(poll_due_ms, tick_start_ms)
                audio_event_pending = False
            if t > 0 and (
                app[t - 1] != cur_app
                or (not perm_ok[t - 1] and perm_ok[t])
                or (not rec_ok[t - 1] and rec_ok[t])
                or (not inter[t - 1] and interactive)
                or (inter[t - 1] and not interactive)
            ):
                audio_event_pending = True

        audio_allowed_condition = bool(obs_perm and rec_perm and interactive and cur_app in (0, 1))

        # gate cache for candidate D (1 s light check)
        if use_audio:
            if audio_allowed_condition and (t - gate_cache_tick >= 10):
                gate_cache_tick = t
                m["light_scans"] += 1
                m["audio_gate_checks"] += 1
        # baseline gate check helper cost model:
        #   every allowed() call -> playbackSafe() -> full treeText BFS when eligible
        def baseline_gate() -> bool:
            if audio_allowed_condition:
                m["tree_scans"] += 1
                m["audio_gate_checks"] += 1
            return audio_allowed_condition

        # ---- poll tick(s) ----
        poll_cadence = float(cm.CANDIDATE_PLAYBACK_POLL_MS if use_audio else cm.PLAYBACK_POLL_MS)
        if alive_now and poll_due_ms <= now_ms:
            while poll_due_ms <= now_ms:
                poll_due_ms += poll_cadence
                m["main_wakeups"] += 1
                m["playback_poll_ticks"] += 1
                if not use_audio:
                    baseline_gate()

        # session start/stop (deterministic per tick using current condition or poll result)
        session_allowed = audio_allowed_condition
        if alive_now and session_allowed and not audio_active:
            audio_active = True
            m["audio_sessions"] += 1
            m["audio_resume_events"] += 1
            block_due_ms = tick_start_ms
            last_yam_ms = -INF_MS
            yamnet_ready = False
            yam_warm = 0
            vad_carry = 0
            phrase_samples = 0
            if use_audio:
                retention.start_session(tick_start_ms)
                m["engine_loads"] = retention.loads
                m["engine_reused"] = retention.reused_resumes
            else:
                m["engine_loads"] += 1
        elif (not alive_now or not session_allowed) and audio_active:
            audio_active = False
            block_due_ms = INF_MS
            phrase_samples = 0
            if not alive_now:
                if use_audio:
                    retention.pause(tick_start_ms)
            else:
                if use_audio:
                    retention.pause(tick_start_ms)
        if use_audio:
            retention.tick(tick_start_ms)
            m["engine_loads"] = retention.loads
            m["engine_reused"] = retention.reused_resumes

        # ---- accessibility events -> schedule() ----
        n_ev = a11y[t]
        force_observe = 0
        if n_ev > 0 and obs_perm and interactive and permitted_app:
            m["a11y_events_total"] += n_ev
            if use_a11y:
                if coalescer.on_event(now_ms, str(cur_app)):
                    m["a11y_schedule_calls"] += 1
                    m["main_wakeups"] += 1
                    if cur_app != package_hint:
                        m["light_scans"] += 1
                        package_hint = cur_app
                        last_capture_unchanged = False
                        last_capture_version = -1
                        content_version += 1
                        window_retries = 0
                    if first_change_at < 0:
                        first_change_at = t
                    change_at = t
                    elapsed_ms = (t - first_change_at) * cm.TICK_MS
                    settle = max(0, min(3500, 12000 - elapsed_ms))
                    settle = min(settle, max(0, min(1500, 5000 - elapsed_ms)))
                    # Candidate A: leading-edge schedule (never postpone a pending observe)
                    observe_due = min(observe_due, t + _ticks(settle))
                elif coalescer.fire_due(now_ms):
                    pending_a11y_due = t + 1
                    pending_a11y_pkg = cur_app
            else:
                m["a11y_schedule_calls"] += n_ev
                m["main_wakeups"] += n_ev
                if cur_app != package_hint:
                    m["light_scans"] += 1
                    package_hint = cur_app
                    last_capture_unchanged = False
                    last_capture_version = -1
                    content_version += 1
                    window_retries = 0
                if first_change_at < 0:
                    first_change_at = t
                change_at = t
                elapsed_ms = (t - first_change_at) * cm.TICK_MS
                settle = max(0, min(3500, 12000 - elapsed_ms))
                settle = min(settle, max(0, min(1500, 5000 - elapsed_ms)))
                if settle <= 0:
                    force_observe = n_ev
                    observe_due = t
                else:
                    observe_due = t + _ticks(settle)

        # ---- recover runnable ----
        if alive_now and recover_due <= t:
            m["main_wakeups"] += 1
            m["recover_ticks"] += 1
            # recover only schedules when no observe runnable is pending (MuseOverlay.recover)
            if score_eligible and observe_due == INF:
                if package_hint != cur_app:
                    m["light_scans"] += 1
                    package_hint = cur_app
                    last_capture_unchanged = False
                    last_capture_version = -1
                    window_retries = 0
                if first_change_at < 0:
                    first_change_at = t
                change_at = t
                settle = 1500
                observe_due = t + _ticks(settle)
            if use_audio:
                recover_due = t + _ticks(cm.CANDIDATE_RECOVER_POLL_MS)
            else:
                recover_due = t + (_ticks(cm.RECOVER_POLL_CONSERVE_MS) if conserve else _ticks(cm.RECOVER_POLL_MS))
        if use_audio and alive_now and t > 0 and (not inter[t - 1] and interactive) and obs_perm and score_eligible:
            # screen on: event-driven resume instead of waiting for the 10 s poll
            if package_hint < 0:
                package_hint = cur_app
                first_change_at = t
                change_at = t
                observe_due = min(observe_due, t + _ticks(1500))

        # ---- daily tick ----
        if scenario.life_support:
            if daily_due == INF:
                daily_due = t + 200
            if alive_now and interactive and daily_due <= t:
                m["main_wakeups"] += 1
                m["daily_ticks"] += 1
                daily_due = t + (_ticks(6 * 60000) if conserve else _ticks(cm.DAILY_TICK_MS))
        elif daily_due != INF:
            daily_due = INF

        # ---- observe runnable ----
        runs = 0
        max_runs = 1 + force_observe
        while observe_due <= t and runs < max_runs and alive_now:
            runs += 1
            observe_due = INF
            if not score_eligible:
                break
            m["light_scans"] += 1
            m["observe_wakes"] += 1
            m["main_wakeups"] += 1
            m["sensor_reads"] += 3   # conserveObservationPower() + turboDelay() battery/thermal reads
            first_change_at = -1     # MuseOverlay.observeScreen(): firstChangeAt = 0 at entry
            if package_hint != cur_app or cur_app not in (0, 1, 2):
                window_retries += 1
                if window_retries <= 2:
                    observe_due = t + 45 * window_retries
                else:
                    window_retries = 0
                break
            window_retries = 0

            observed_unchanged = last_capture_unchanged
            audio_sig = (salient_until >= t) or (speech_until >= t) or ((not turbo_fix) and salient_sticky)
            visual_sig = bool(last_capture_visual and (t - last_screen_sample) * cm.TICK_MS < 2500)
            important_sig = (t - last_important_capture) * cm.TICK_MS < 15000
            backpressure = engine_busy_until >= t
            slow = bool(conserve or thermal_now >= 2 or backpressure)

            if slow:
                if not turbo_fix:
                    turbo_burst_until = -1
                    turbo_unchanged_streak = 0
                normal_ms = cm.TURBO_SLOW_MS
            else:
                trig = audio_sig or visual_sig or important_sig
                streak = turbo_unchanged_streak + (1 if observed_unchanged else 0)
                bu = turbo_burst_until
                if trig:
                    bu = max(bu, t + _ticks(cm.TURBO_BURST_HOLD_MS))
                if t < bu:
                    normal_ms = cm.TURBO_BURST_MS
                elif streak >= cm.TURBO_STATIC_MAX_AFTER_FRAMES:
                    normal_ms = cm.TURBO_STATIC_MAX_MS
                elif streak >= cm.TURBO_STATIC_AFTER_FRAMES:
                    normal_ms = cm.TURBO_STATIC_FIRST_MS
                else:
                    normal_ms = cm.TURBO_BASE_MS
                normal_ms = max(cm.TURBO_MIN_GAP_MS, normal_ms)
                if not turbo_fix:
                    turbo_burst_until = bu
                    turbo_unchanged_streak = streak

            sample_interval_ms = normal_ms
            if not conserve and normal_ms > 0 and change_at > last_screen_sample:
                sample_interval_ms = min(normal_ms, 4000)
            if last_screen_sample < 0:
                wait_ms = 0
            else:
                wait_ms = max(0, sample_interval_ms - (t - last_screen_sample) * cm.TICK_MS)
            if wait_ms > 0:
                observe_due = t + _ticks(wait_ms)
                if force_observe > 0 and runs < max_runs:
                    # next accessibility event immediately re-posts observe(0) and wakes again
                    observe_due = t
                    continue
                break

            # capture (only one capture per tick is possible)
            if turbo_fix:
                # commit the capture decision: one unchanged increment / trigger hold per capture
                trig = audio_sig or visual_sig or important_sig
                if trig:
                    turbo_burst_until = max(turbo_burst_until, t + _ticks(cm.TURBO_BURST_HOLD_MS))
                turbo_unchanged_streak = turbo_unchanged_streak + (1 if observed_unchanged else 0)
            last_screen_sample = t
            capture_pending = 1
            if trace is not None:
                trace.append((t, normal_ms, sample_interval_ms, slow, audio_sig, visual_sig, important_sig))
            include_image = bool(vision[t] and not conserve and
                                 (last_visual_capture_tick == -INF or (t - last_visual_capture_tick) * cm.TICK_MS >= 30000))
            capture_meta = (t, include_image, content_version, bool(visual[t]))
            if force_observe > 0 and runs < max_runs:
                # further events in the same tick wake observe again; with lastScreenSample=t
                # they can only reschedule (wait > 0)
                continue
            break

        # turbo_preview for scheduleReplay uses current signals at capture completion

        # ---- capture completion ----
        if capture_pending == 1:
            capture_pending = 0
            if capture_meta is not None:
                c_t, include_image, cap_version, cap_visual = capture_meta
                capture_meta = None
                m["captures"] += 1
                # Candidate B/C reuse the full-res→scaled target buffers; baseline allocates per capture
                m["bitmap_bytes"] += (cm.CANDIDATE_BITMAP_BYTES_PER_CAPTURE if (use_budget or use_render)
                                      else cm.BASELINE_BITMAP_BYTES_PER_CAPTURE)
                m["tree_scans"] += 2   # ScreenAccess.capture treeText + completeFrame treeText
                visual_changed = (cap_version != last_capture_version)
                reuse_ocr_enabled = bool(use_budget and bo.ocr_static_reuse)
                if reuse_ocr_enabled:
                    run_ocr = ocr_gate.should_run_ocr(c_t * cm.TICK_MS, visual_changed, True)
                else:
                    run_ocr = True
                    ocr_gate.skips_in_row = 0
                    ocr_gate.last_ocr_ms = c_t * cm.TICK_MS
                if run_ocr:
                    m["ocr_calls"] += 1
                else:
                    m["ocr_skips"] += 1
                if include_image:
                    m["jpeg_calls"] += 1
                    m["jpeg_bytes"] += cm.BASE64_ESTIMATED_BYTES
                    last_visual_capture_tick = c_t
                unchanged = (cap_version == last_capture_version) and (last_capture_version >= 0)
                last_capture_version = cap_version
                last_capture_unchanged = unchanged
                last_capture_visual = cap_visual
                # important events visible at capture time
                if important_pending:
                    remaining = []
                    for end_t in important_pending:
                        if c_t < end_t:
                            m["important_detected"] += 1
                            if thermal[c_t] >= 2:
                                m["important_detected_thermal"] += 1
                            last_important_capture = c_t
                        else:
                            remaining.append(end_t)
                    important_pending = remaining
                m["engine_steps"] += 1
                engine_busy_until = c_t + 1
                if turbo_fix:
                    salient_sticky = False

                # scheduleReplay(viewingStatus(), 15000) after v3 evaluate
                if observe_due > c_t + 1 or observe_due == INF:
                    # Phase 9 autonomous scheduleReplay: ゲーム/動画 -> AdaptiveTurbo, otherwise 15 s
                    is_av = scenario.activity[c_t] in (0, 1)
                    if is_av and not conserve:
                        # second turboDelay(0) call at capture end
                        if slow:
                            delay_ms = cm.TURBO_SLOW_MS
                            if not turbo_fix:
                                turbo_burst_until = -1
                                turbo_unchanged_streak = 0
                        else:
                            trig2 = audio_sig or visual_sig or important_sig or (
                                (t < turbo_burst_until))
                            if turbo_fix:
                                # pure preview based on already-updated post-capture state
                                bu = turbo_burst_until
                                if audio_sig or visual_sig or important_sig:
                                    bu = max(bu, c_t + _ticks(cm.TURBO_BURST_HOLD_MS))
                                stre = turbo_unchanged_streak
                                if c_t < bu:
                                    delay_ms = cm.TURBO_BURST_MS
                                elif stre >= cm.TURBO_STATIC_MAX_AFTER_FRAMES:
                                    delay_ms = cm.TURBO_STATIC_MAX_MS
                                elif stre >= cm.TURBO_STATIC_AFTER_FRAMES:
                                    delay_ms = cm.TURBO_STATIC_FIRST_MS
                                else:
                                    delay_ms = cm.TURBO_BASE_MS
                                turbo_burst_until = bu
                            else:
                                bu = turbo_burst_until
                                if trig2:
                                    bu = max(bu, c_t + _ticks(cm.TURBO_BURST_HOLD_MS))
                                if c_t < bu:
                                    delay_ms = cm.TURBO_BURST_MS
                                elif turbo_unchanged_streak >= cm.TURBO_STATIC_MAX_AFTER_FRAMES:
                                    delay_ms = cm.TURBO_STATIC_MAX_MS
                                elif turbo_unchanged_streak >= cm.TURBO_STATIC_AFTER_FRAMES:
                                    delay_ms = cm.TURBO_STATIC_FIRST_MS
                                else:
                                    delay_ms = cm.TURBO_BASE_MS
                                turbo_burst_until = bu
                            delay_ms = max(cm.TURBO_MIN_GAP_MS, delay_ms)
                    else:
                        delay_ms = cm.SCHEDULE_REPLAY_FALLBACK_MS
                    # scheduleReplay(): conserveObservationPower() (+1) + turboDelay() (+2) for AV
                    m["sensor_reads"] += 3 if (is_av and not conserve) else 1
                    observe_due = c_t + _ticks(delay_ms)
                # notifications (baseline: state("画面を観察中") + state("観察待機中"))
                if use_render:
                    if c_t - last_notify_tick >= 10:
                        m["notification_updates"] += 1
                        last_notify_tick = c_t
                    else:
                        m["notification_updates_throttled"] += 1
                else:
                    m["notification_updates"] += 2
                    last_notify_tick = c_t

        # ---- expression update loop ----
        overlay_visible = bool(alive_now and perm_ok[t] and interactive)
        saving = conserve
        spk = bool(speaking[t])
        if overlay_visible:
            if use_render:
                if spk:
                    expr_interval_ms = cm.EXPRESSION_TICK_SPEAKING_MS
                elif saving:
                    expr_interval_ms = cm.EXPRESSION_TICK_SAVING_MS
                else:
                    expr_interval_ms = 300.0   # idle backoff from 160 ms
            else:
                if spk:
                    expr_interval_ms = cm.EXPRESSION_TICK_SPEAKING_MS
                elif saving:
                    expr_interval_ms = cm.EXPRESSION_TICK_SAVING_MS
                else:
                    expr_interval_ms = cm.EXPRESSION_TICK_MS
            if not overlay_visible_prev or expr_due_ms == INF_MS:
                expr_due_ms = tick_start_ms
            while expr_due_ms <= now_ms:
                m["expression_ticks"] += 1
                m["main_wakeups"] += 1
                expr_due_ms += expr_interval_ms
                if expr_due_ms < tick_start_ms - 2000:
                    expr_due_ms = tick_start_ms + expr_interval_ms
                if t % 300 == 0:
                    m["sensor_reads"] += 1   # conserveObservationPower() powerCheck every 30 s
                if use_render:
                    if (spk != bool(speaking_prev) or bool(motion[t]) != bool(motion_prev)
                            or content[t] or visual[t] or important[t] or (t % 36 == 0)):
                        m["overlay_invalidations"] += 1
                else:
                    m["overlay_invalidations"] += 1
        else:
            expr_due_ms = INF_MS
            render_due_ms = INF_MS

        # ---- mascot render (ms clock) ----
        if overlay_visible: 
            active_motion = bool(motion[t])
            idle_static = (t - last_state_change_tick) >= 100
            if saving:
                interval = 400.0
                if render_due_ms == INF_MS:
                    render_due_ms = tick_start_ms
                while render_due_ms <= now_ms:
                    m["mascot_draws"] += 1
                    render_due_ms += interval
            else:
                if use_budget:
                    if use_render:
                        suffix = "ACTIVE" if active_motion else ("IDLE_STATIC" if idle_static else "IDLE")
                        interval = float(cm.RENDER_TIERS[f"{bo.tier}_{suffix}"])
                    else:
                        if bo.tier == "FULL":
                            interval = 38.0 if active_motion else 72.0
                        else:
                            suffix = "ACTIVE" if active_motion else ("IDLE_STATIC" if idle_static else "IDLE")
                            interval = float(cm.RENDER_TIERS[f"{bo.tier}_{suffix}"])
                elif use_render:
                    if active_motion:
                        interval = float(cm.RENDER_TIERS["FULL_ACTIVE"])
                    elif idle_static:
                        interval = float(cm.RENDER_TIERS["FULL_IDLE_STATIC"])
                    else:
                        interval = float(cm.RENDER_TIERS["FULL_IDLE"])
                else:
                    interval = 38.0 if active_motion else 72.0
                if render_due_ms == INF_MS:
                    render_due_ms = tick_start_ms
                # cap catch-up if the interval changed upward/downward
                while render_due_ms <= now_ms:
                    m["mascot_draws"] += 1
                    render_due_ms += interval
                    if render_due_ms < tick_start_ms - 500:
                        render_due_ms = tick_start_ms + interval
        else:
            render_due_ms = INF_MS
        if (spk != bool(speaking_prev)) or (bool(motion[t]) != bool(motion_prev)):
            last_state_change_tick = t
        overlay_visible_prev = overlay_visible
        speaking_prev = speaking[t]
        motion_prev = motion[t]

        # ---- audio pipeline while active ----
        if phrase_end[t]:
            phrase_close_pending = True
        if audio_active:
            m["audio_active_ticks"] += 1
            # audio block cadence 250 ms
            if block_due_ms == INF_MS:
                block_due_ms = tick_start_ms
            while block_due_ms <= now_ms:
                block_due_ms += 250.0
                m["audio_blocks"] += 1
                # allocation (baseline short[4000], candidate pooled)
                if not use_audio:
                    m["audio_block_allocs"] += 1
                    m["audio_block_alloc_bytes"] += cm.AUDIO_BLOCK_BYTES
                # main.post per 250 ms block (uiPending<8; UI stays responsive in replay)
                m["audio_ui_posts"] += 1
                m["main_wakeups"] += 1
                if not use_audio:
                    baseline_gate()   # allowed() inside posted runnable
                # VAD windows
                if use_audio:
                    peak = 0.0005 if silence[t] else 0.25
                    bypass = vad_gate.on_block(peak)
                else:
                    bypass = False
                if bypass:
                    m["vad_bypassed_blocks"] += 1
                else:
                    m["vad_windows"] += cm.VAD_WINDOWS_PER_BLOCK
                # phrase buffer accumulation
                if speech[t]:
                    phrase_samples += cm.AUDIO_BLOCK_SAMPLES
                if phrase_close_pending and phrase_samples > 0:
                    phrase_close_pending = False
                    m["speech_phrase_count"] += 1
                    phrase_counter += 1
                    n_samples = phrase_samples
                    if not use_audio:
                        m["phrase_copy_bytes"] += n_samples * 2 + 16
                    m["asr_offers"] += 1
                    # ASR gating
                    run_asr = True
                    if use_budget or not use_audio:
                        pass
                    if conserve:
                        run_asr = False
                        m["asr_drops_power"] += 1
                    if use_audio:
                        m["sensor_reads"] += 1   # isPowerSaveMode() check inside drainAsr (candidate keeps it)
                    if use_budget:
                        if bo.asr_mode == "off":
                            run_asr = False
                            m["asr_drops_thermal"] += 1
                            m["asr_blocked_by_tier"] += 1
                        elif bo.asr_mode == "priority":
                            priority = bool(salient[t]) or (phrase_counter % 10) < 3
                            if not priority:
                                run_asr = False
                                m["asr_drops_thermal"] += 1
                                m["asr_blocked_by_tier"] += 1
                    if run_asr:
                        m["asr_decodes"] += 1
                        if not use_audio:
                            m["phrase_float_bytes"] += n_samples * 4 + 16
                            baseline_gate()   # words callback allowed() check
                        m["main_wakeups"] += 1
                    # phrase buffer keeps a 0.4 s overlap on hard cuts only; approximate 0
                    phrase_samples = 0
                # YamNet
                if not use_audio:
                    baseline_gate()   # drainYam per drained block allowed() check
                yam_warm = min(15600, yam_warm + 4000)
                active_audio = bool(audio_busy[t] or speech[t])
                if active_audio:
                    yamnet_ready = True
                interval_y = 1500 if scenario.activity[t] == 0 else 1000
                if use_budget:
                    if bo.yamnet_interval_ms == 0:
                        interval_y = -1
                    else:
                        interval_y = max(interval_y, bo.yamnet_interval_ms)
                yam_paused = bool(conserve and not use_audio)   # baseline drain skips while conserving
                if yam_paused or (use_budget and bo.yamnet_interval_ms == 0):
                    if active_audio and use_budget and bo.yamnet_interval_ms == 0:
                        m["yamnet_paused_by_tier"] += 1
                elif (yamnet_ready and active_audio and interval_y > 0 and yam_warm >= 15600
                      and (last_yam_ms <= -INF_MS / 2 or (block_due_ms - 250.0) - last_yam_ms >= interval_y - 1e-6)):
                    m["yamnet_inferences"] += 1
                    last_yam_ms = block_due_ms - 250.0
                    if not use_audio:
                        m["yamnet_window_bytes"] += cm.YAMNET_WINDOW_BYTES + cm.YAMNET_SCORES_BYTES
                    # yamnet callback -> acoustic() -> main thread
                    m["main_wakeups"] += 1
                    if not use_audio:
                        baseline_gate()

    # end tick loop

    if use_audio:
        m["engine_loads"] = retention.loads
        m["engine_reused"] = retention.reused_resumes

    # derived
    m["duration_s"] = scenario.minutes * 60.0
    m["bitmap_mb"] = m["bitmap_bytes"] / 1_048_576.0
    m["audio_block_mb"] = m["audio_block_alloc_bytes"] / 1_048_576.0
    m["yamnet_mb"] = m["yamnet_window_bytes"] / 1_048_576.0
    m["phrase_mb"] = (m["phrase_copy_bytes"] + m["phrase_float_bytes"]) / 1_048_576.0
    m["jpeg_mb"] = m["jpeg_bytes"] / 1_048_576.0
    m["alloc_mb_total"] = m["bitmap_mb"] + m["audio_block_mb"] + m["yamnet_mb"] + m["phrase_mb"] + m["jpeg_mb"]
    idx = 0.0
    for k, w in cm.PROXY_WEIGHTS.items():
        idx += w * float(m.get(k, 0))
    # allocation bytes folded into proxy as MB-equivalents (bitmap_mb weight already in PROXY_WEIGHTS)
    idx += cm.PROXY_WEIGHTS.get("bitmap_mb", 0.0) * m["bitmap_mb"]
    m["proxy_index"] = idx
    m["important_detect_rate"] = (m["important_detected"] / m["important_total"]) if m["important_total"] > 0 else 1.0
    m["important_detect_rate_thermal"] = (
        m["important_detected_thermal"] / m["important_total_thermal"]) if m["important_total_thermal"] > 0 else 1.0
    return m
