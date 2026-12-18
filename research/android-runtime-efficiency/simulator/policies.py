"""Reference prototype of the candidate runtime-efficiency policies.

Pure Python/Java-style logic with no Android dependency. The same state machines are
implemented in `prototype-java/` (javac-compiled and microbenchmarked on the desktop JVM)
and are mirrored by the unapplied porting patches in `patches/`.

Every policy here is a *candidate*; adoption requires the Android port and real-device
verification described in `reports/03_ANDROID_PORTING_GUIDE.md` and
`reports/04_DEVICE_TEST_CHECKLIST.md`.
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Optional

import cost_model as cm


# ---------------------------------------------------------------------------
# RuntimeBudget: staged load shedding for thermal / battery / power-save
# ---------------------------------------------------------------------------
@dataclass(frozen=True)
class BudgetInputs:
    thermal_status: int          # PowerManager.THERMAL_STATUS_* (0 NONE .. 6 SHUTDOWN)
    power_save: bool
    battery_pct: int             # -1 when unknown
    interactive: bool
    speaking: bool = False
    backpressure: bool = False


@dataclass(frozen=True)
class BudgetOutputs:
    tier: str                    # FULL / LIGHT / MODERATE / SEVERE
    render_max_fps: int          # cap for the mascot render cadence
    observation_multiplier: float  # exponent applied to the base observation interval
    observation_paused: bool
    ocr_static_reuse: bool
    yamnet_interval_ms: int      # 0 = pause
    asr_mode: str                # "all" / "priority" / "off"
    vad_enabled: bool
    audio_capture_enabled: bool
    reason: str


_THERMAL = {0: "NONE", 1: "LIGHT", 2: "MODERATE", 3: "SEVERE", 4: "CRITICAL", 5: "EMERGENCY", 6: "SHUTDOWN"}
TIER_ORDER = ("FULL", "LIGHT", "MODERATE", "SEVERE")


class RuntimeBudget:
    """Thermal/power tier with immediate escalation and 60 s hysteresis on recovery.

    Baseline Phase 9 only slows observation (`AdaptiveTurbo` SLOW 20 s at MODERATE, pause at
    SEVERE). This prototype also caps rendering, YAMNet stride and ASR under the same signals.
    """

    def __init__(self, recovery_hold_ms: int = cm.THERMAL_RECOVERY_HOLD_MS):
        self.recovery_hold_ms = recovery_hold_ms
        self.tier = "FULL"
        self._below_since: Optional[int] = None
        self._was_interactive = True

    @staticmethod
    def raw_tier(i: BudgetInputs) -> str:
        if not i.interactive:
            return "SEVERE"  # screen off: no observation, no rendering, audio gated separately
        if i.thermal_status >= 4:  # CRITICAL or worse
            return "SEVERE"
        if i.thermal_status >= 3:  # SEVERE
            return "SEVERE"
        if i.thermal_status >= 2 or (i.thermal_status >= 1 and i.power_save) or i.backpressure:
            return "MODERATE"
        if i.power_save or (0 <= i.battery_pct <= 20) or i.thermal_status >= 1:
            return "LIGHT"
        return "FULL"

    def step(self, now_ms: int, i: BudgetInputs) -> BudgetOutputs:
        want = self.raw_tier(i)
        if not i.interactive:
            # Screen off: immediate SEVERE (capture is gated separately by allowed()).
            self.tier = "SEVERE"
            self._below_since = None
            self._was_interactive = False
            return self.outputs(i)
        if not self._was_interactive:
            # Screen just turned back on: wake immediately at the raw tier. The recovery hold is
            # for thermal/power de-escalation only, not for every screen-on.
            self._was_interactive = True
            self.tier = want
            self._below_since = None
            return self.outputs(i)
        order = TIER_ORDER
        if order.index(want) >= order.index(self.tier):
            # Escalation (more load reduction) is immediate.
            self.tier = want
            self._below_since = None
        else:
            # Recovery hysteresis: stay at the higher tier until the lighter condition has
            # held continuously for recovery_hold_ms (except screen-off, handled by raw tier).
            if not i.interactive:
                self.tier = want
                self._below_since = None
            else:
                if self._below_since is None:
                    self._below_since = now_ms
                if now_ms - self._below_since >= self.recovery_hold_ms:
                    self.tier = want
                    self._below_since = None
        return self.outputs(i)

    def outputs(self, i: BudgetInputs) -> BudgetOutputs:
        t = self.tier
        battery_conserve = i.power_save or (0 <= i.battery_pct <= 20)
        if not i.interactive:
            return BudgetOutputs("SEVERE", 0, 1.0, True, False, 0, "off", False, False,
                                 f"screen off ({_THERMAL.get(i.thermal_status, i.thermal_status)})")
        if t == "FULL":
            return BudgetOutputs("FULL", 30, 1.0, False, True, 1500 if i.speaking else 1000,
                                 "all", True, True, "no pressure")
        if t == "LIGHT":
            return BudgetOutputs("LIGHT", 15, 1.0, False, True, 2000, "all", True, True,
                                 "power-save/low-battery/thermal-light")
        if t == "MODERATE":
            return BudgetOutputs("MODERATE", 10, 1.0, False, True, 2500, "priority", True, True,
                                 "thermal-moderate/backpressure")
        # SEVERE
        return BudgetOutputs("SEVERE", 7, 1.0, True, False, 0, "off", True, True,
                             "thermal-severe/critical" + ("" if not battery_conserve else "+battery"))


# ---------------------------------------------------------------------------
# Render cadence controller
# ---------------------------------------------------------------------------
def render_interval_ms(budget: BudgetOutputs, motion_active: bool, idle_static: bool,
                       power_save: bool, battery_pct: int) -> int:
    """Next mascot frame interval under a budget tier.

    Baseline is 72 ms (idle) / 38 ms (action) or stopped self-scheduling under battery
    saver (only the 400 ms expression tick draws). Candidate adds idle backoff and
    thermal/power tiers.
    """
    if budget.tier == "SEVERE" and budget.render_max_fps == 0:
        return 0  # screen off
    if power_save or (0 <= battery_pct <= 20):
        return cm.RENDER_TIERS["BATTERY_SAVE"]
    suffix = "ACTIVE" if motion_active else ("IDLE_STATIC" if idle_static else "IDLE")
    if budget.tier in ("FULL", "LIGHT", "MODERATE", "SEVERE"):
        return cm.RENDER_TIERS[f"{budget.tier}_{suffix}"]
    return cm.RENDER_TIERS[f"FULL_{suffix}"]


# ---------------------------------------------------------------------------
# Accessibility event coalescer
# ---------------------------------------------------------------------------
class EventCoalescer:
    """Collapses accessibility event bursts to at most one schedule evaluation per window.

    Baseline calls MuseOverlay.screenChanged -> schedule() for every AccessibilityEvent.
    """

    def __init__(self, window_ms: int = cm.A11Y_COALESCE_MS):
        self.window_ms = window_ms
        self.last_fire_ms = -10**12
        self.pending = False
        self.pending_due_ms = 0
        self.pending_pkg = ""

    def on_event(self, now_ms: int, pkg: str) -> bool:
        """Returns True when schedule() should run now; otherwise the event is coalesced."""
        if now_ms - self.last_fire_ms >= self.window_ms:
            self.last_fire_ms = now_ms
            self.pending = False
            return True
        # Keep the latest package; a trailing evaluation fires when the window closes.
        self.pending = True
        self.pending_due_ms = self.last_fire_ms + self.window_ms
        self.pending_pkg = pkg
        return False

    def fire_due(self, now_ms: int) -> bool:
        if self.pending and now_ms >= self.pending_due_ms:
            self.pending = False
            self.last_fire_ms = now_ms
            return True
        return False


# ---------------------------------------------------------------------------
# OCR reuse gate
# ---------------------------------------------------------------------------
class OcrReuseGate:
    """Skips ML Kit OCR for visually unchanged frames, with bounded staleness.

    A visually changed frame, or every OCR_REUSE_MAX_STREAK-th static frame, or a static
    frame older than OCR_REUSE_MAX_MS, forces a fresh OCR call.
    """

    def __init__(self):
        self.skips_in_row = 0
        self.last_ocr_ms = -10**12

    def should_run_ocr(self, now_ms: int, visual_changed: bool, reuse_enabled: bool) -> bool:
        if not reuse_enabled or visual_changed:
            self.skips_in_row = 0
            self.last_ocr_ms = now_ms
            return True
        if self.skips_in_row >= cm.OCR_REUSE_MAX_STREAK or now_ms - self.last_ocr_ms >= cm.OCR_REUSE_MAX_MS:
            self.skips_in_row = 0
            self.last_ocr_ms = now_ms
            return True
        self.skips_in_row += 1
        return False


# ---------------------------------------------------------------------------
# VAD silence bypass
# ---------------------------------------------------------------------------
class VadSilenceGate:
    """Cheaper pre-gate in front of the real Silero VAD.

    Only after `bypass_blocks` consecutive digital-silence blocks (peak below
    VAD_SILENCE_PEAK) are Silero windows skipped. Any louder block re-enables Silero
    immediately, so speech onset cannot be missed while audio is playing.
    """

    def __init__(self, bypass_blocks: int = cm.VAD_SILENCE_BYPASS_BLOCKS,
                 peak_threshold: float = cm.VAD_SILENCE_PEAK):
        self.bypass_blocks = bypass_blocks
        self.peak_threshold = peak_threshold
        self.quiet_blocks = 0
        self.bypassed = False

    def on_block(self, peak_amplitude: float) -> bool:
        """Returns True when the Silero VAD may be skipped for this block."""
        if peak_amplitude < self.peak_threshold:
            self.quiet_blocks += 1
        else:
            self.quiet_blocks = 0
            self.bypassed = False
        self.bypassed = self.quiet_blocks >= self.bypass_blocks
        return self.bypassed


# ---------------------------------------------------------------------------
# Engine retention (screen-off / app-switch pauses)
# ---------------------------------------------------------------------------
class EngineRetention:
    """Keeps YAMNet/SenseVoice loaded across short pauses; unloads after TTL.

    Baseline `PlaybackService.pause()` closes both engines on every pause.
    """

    def __init__(self, ttl_ms: int = cm.ENGINE_IDLE_UNLOAD_MS):
        self.ttl_ms = ttl_ms
        self.loaded = False
        self.paused_since: Optional[int] = None
        self.loads = 0
        self.reused_resumes = 0
        self.unloads = 0

    def start_session(self, now_ms: int) -> bool:
        """Returns True when an engine (re)load is needed for this capture session."""
        self.tick(now_ms)
        self.paused_since = None
        if self.loaded:
            self.reused_resumes += 1
            return False
        self.loaded = True
        self.loads += 1
        return True

    def pause(self, now_ms: int):
        if self.loaded and self.paused_since is None:
            self.paused_since = now_ms

    def tick(self, now_ms: int):
        if self.loaded and self.paused_since is not None and now_ms - self.paused_since >= self.ttl_ms:
            self.loaded = False
            self.paused_since = None
            self.unloads += 1


class EngineCounter:
    """Counts engine loads; baseline reloads VAD/YAMNet/SenseVoice on every session start."""

    def __init__(self):
        self.loads = 0
        self.reused_resumes = 0

    def start_session(self, now_ms: int) -> bool:
        self.loads += 1
        return True
