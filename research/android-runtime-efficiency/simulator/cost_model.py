"""Analytical cost model for the Engawa Android runtime replay simulator.

All constants are derived from the Phase 9 source code on
`feature/phase9-cognition` @ 19bef46 (file/line references in comments) or are explicitly
labelled modelling assumptions. Nothing in this module is a measurement on a phone.

Evidence classes used throughout the research artifacts:
  * source-derived constant  : read directly from Phase 9 code
  * modelling assumption     : chosen for the replay, stated inline
  * JVM proxy measurement    : measured on the desktop JVM (see prototype-java/)
  * emulator reference       : quoted from Phase 7/8/9 reports (x86_64 Android 15 emulator)
  * device measurement       : NONE (Motorola edge 40 is not connected)
"""
from __future__ import annotations

TICK_MS = 100  # simulation resolution (10 Hz); handler delays are rounded up to ticks

# ---------------------------------------------------------------------------
# Display / capture assumptions (source-derived dimensions, assumed device size)
# ---------------------------------------------------------------------------
# Motorola edge 40 display is 1080 x 2400 (assumption for the cost model).
SCREEN_W = 1080
SCREEN_H = 2400
# ScreenAccess.java:222 copies the hardware buffer to ARGB_8888 (4 bytes / px).
FULL_FRAME_BYTES = SCREEN_W * SCREEN_H * 4
# ScreenAccess.java:232-235 scales the longer edge to <= 1280 px.
SCALED_W = SCREEN_W * 1280 // SCREEN_H  # 576
SCALED_H = 1280
SCALED_FRAME_BYTES = SCALED_W * SCALED_H * 4
# ScreenAccess.java:285-313: visualStats 64x36, screenGrid 32x18 bitmaps, differenceHash 9x8.
STAT_BITMAP_BYTES = 64 * 36 * 4
GRID_BITMAP_BYTES = 32 * 18 * 4
HASH_BITMAP_BYTES = 9 * 8 * 4
# getPixels int[] buffers (visualStats w*h ints; screenGrid w*h ints).
STAT_ARRAY_BYTES = 64 * 36 * 4
GRID_ARRAY_BYTES = 32 * 18 * 4
BASELINE_BITMAP_BYTES_PER_CAPTURE = (
    FULL_FRAME_BYTES + SCALED_FRAME_BYTES + STAT_BITMAP_BYTES + GRID_BITMAP_BYTES
    + HASH_BITMAP_BYTES + STAT_ARRAY_BYTES + GRID_ARRAY_BYTES
)
# Candidate: draw the hardware buffer straight into one reusable scaled software bitmap
# (and reuse the small arrays). Steady-state native allocation ~0; the JPEG/Base64 path
# is still counted separately when cloud vision is requested.
CANDIDATE_BITMAP_BYTES_PER_CAPTURE = 0
# ScreenAccess.java:373-377 jpeg(): JPEG q72 of the 576x1280 scaled frame then Base64 (x4/3).
# Assumption: ~120 KB JPEG -> ~160 KB Base64 string per included image (depends on content).
JPEG_ESTIMATED_BYTES = 120_000
BASE64_ESTIMATED_BYTES = JPEG_ESTIMATED_BYTES * 4 // 3

# ---------------------------------------------------------------------------
# Audio constants (source-derived)
# ---------------------------------------------------------------------------
# PlaybackService.java:126-128: 16 kHz mono PCM16, 250 ms block = 4000 samples; :151 new short[4000].
AUDIO_BLOCK_SAMPLES = 4000
AUDIO_BLOCK_BYTES = AUDIO_BLOCK_SAMPLES * 2 + 16
AUDIO_BLOCKS_PER_SEC = 4.0
# SileroVadGate.java:17: 512-sample windows at 16 kHz -> 7.8125 model calls per 250 ms block.
VAD_WINDOW = 512
VAD_WINDOWS_PER_BLOCK = AUDIO_BLOCK_SAMPLES / VAD_WINDOW
VAD_WINDOWS_PER_SEC = VAD_WINDOWS_PER_BLOCK * AUDIO_BLOCKS_PER_SEC  # 31.25 / s
# YamNet.java:17,32: 15600-sample float window cloned for each inference; scores float[1][521].
YAMNET_WINDOW_BYTES = 15600 * 4 + 16
YAMNET_SCORES_BYTES = 521 * 4 + 24
# Emulator reference (Phase 7 verification report, x86_64 Android 15, NOT a phone):
# VAD mean per 250 ms block = 1.03-2.89 ms; YAMNet mean ~0.00-0.03 ms (async worker).
EMULATOR_VAD_MS_PER_BLOCK = 1.03

# ---------------------------------------------------------------------------
# Cadence constants (source-derived)
# ---------------------------------------------------------------------------
# AdaptiveTurbo.java:14-22
TURBO_BASE_MS = 3000
TURBO_BURST_MS = 1200
TURBO_BURST_HOLD_MS = 5000
TURBO_STATIC_FIRST_MS = 10000
TURBO_STATIC_MAX_MS = 20000
TURBO_SLOW_MS = 20000
TURBO_MIN_GAP_MS = 1100
TURBO_STATIC_AFTER_FRAMES = 3
TURBO_STATIC_MAX_AFTER_FRAMES = 6
# MuseOverlay.java:1599 configured default observeSeconds=35 s (min 20 s)
DEFAULT_OBSERVE_SECONDS = 35
# MuseOverlay.java:1777-1782 scheduleReplay: reading/study/auto autonomous fallback 15 s
SCHEDULE_REPLAY_FALLBACK_MS = 15000
# MuseOverlay.java:1463 recover poll: 10 s (30 s under conserve)
RECOVER_POLL_MS = 10000
RECOVER_POLL_CONSERVE_MS = 30000
# MuseOverlay.java:264 expressionUpdate cadence
EXPRESSION_TICK_MS = 160
EXPRESSION_TICK_SPEAKING_MS = 120
EXPRESSION_TICK_SAVING_MS = 400
EXPRESSION_TICK_VERANDA_MS = 400
# WebpMascot.java:416-418 self-scheduled draw cadence (action empty/sleep vs other)
MASCOT_IDLE_FRAME_MS = 72
MASCOT_ACTION_FRAME_MS = 38
# PlaybackService.java:113 poll cadence
PLAYBACK_POLL_MS = 750
# MuseOverlay.java:316 dailyTick cadence (life support enabled)
DAILY_TICK_MS = 3 * 60_000
# MuseOverlay.java:1224/1226-1229 timeVoice retry / Rules.quiet etc.
TIME_VOICE_RETRY_MS = 350

# ---------------------------------------------------------------------------
# Relative proxy weights (NOT physical energy; used only for ranking)
# ---------------------------------------------------------------------------
# The raw counters are always reported alongside so the weighting can be replaced.
PROXY_WEIGHTS = {
    "main_wakeups": 1.0,          # Handler messages / callbacks on the main looper
    "observe_wakes": 3.0,         # each observeScreen() invocation (beyond the base wakeup)
    "a11y_schedule_calls": 1.0,   # schedule() calls from accessibility events
    "sensor_reads": 1.0,          # BatteryManager / PowerManager IPC-style property reads
    "tree_scans": 5.0,            # target()/treeText() accessibility tree enumeration
    "captures": 40.0,             # one takeScreenshotOfWindow capture cycle
    "ocr_calls": 120.0,           # one ML Kit OCR request
    "bitmap_mb": 2.0,             # per MB of transient bitmap buffers allocated
    "jpeg_calls": 30.0,           # one JPEG + Base64 encode
    "mascot_draws": 1.0,          # one WebpMascot.draw() pass
    "overlay_invalidations": 0.2, # Mascot update/invalidate calls
    "vad_windows": 0.15,          # one 512-sample Silero window
    "yamnet_inferences": 30.0,    # one YAMNet inference
    "asr_decodes": 150.0,         # one SenseVoice decode
    "audio_block_allocs": 0.5,    # one 4000-sample block allocation
    "notification_updates": 8.0,  # one NotificationManager.notify()
    "store_writes": 6.0,          # one SQLite log/row write
    "engine_loads": 100.0,        # one audio engine (re)load after a pause
}

# ---------------------------------------------------------------------------
# Candidate policy parameters (prototype, see policies.py)
# ---------------------------------------------------------------------------
# Render cadence tiers (interval between draws, ms). 60 fps is reserved for an explicit
# high-motion clip (not used by default); active gestures keep the Phase 9 26 fps cadence,
# idle breathing backs off from ~14 fps to ~12 fps, static idle to ~6 fps; thermal/power
# tiers step down further. Baseline (no bundle) is 72 ms idle / 38 ms action.
RENDER_TIERS = {
    "FULL_ACTIVE": 38,
    "FULL_IDLE": 84,
    "FULL_IDLE_STATIC": 160,
    "LIGHT_ACTIVE": 66,      # 15 fps
    "LIGHT_IDLE": 132,       # 7.5 fps
    "LIGHT_IDLE_STATIC": 250,  # 4 fps
    "MODERATE_ACTIVE": 100,  # 10 fps
    "MODERATE_IDLE": 200,    # 5 fps
    "MODERATE_IDLE_STATIC": 333,  # 3 fps
    "SEVERE_ACTIVE": 132,    # 7.5 fps
    "SEVERE_IDLE": 333,      # 3 fps
    "SEVERE_IDLE_STATIC": 500,    # 2 fps
    "BATTERY_SAVE": 400,     # 2.5 fps (same as baseline when power save / battery <= 20)
    "CRITICAL": 500,         # 2 fps
    # Bounded 60 fps when a high-motion clip is explicitly requested (theme item; not default)
    "ACTIVE_60FPS": 16,
}
STATIC_IDLE_MS = 10_000
# Thermal hysteresis before lowering the load tier (escalation is immediate).
THERMAL_RECOVERY_HOLD_MS = 60_000
# OCR reuse on visually unchanged frames.
OCR_REUSE_MAX_STREAK = 4
OCR_REUSE_MAX_MS = 60_000
# Audio engine retention after a pause (screen off / app switch) before unloading.
ENGINE_IDLE_UNLOAD_MS = 300_000
# VAD energy pre-gate: skip Silero windows after N silent blocks (peak below threshold).
VAD_SILENCE_BYPASS_BLOCKS = 2
VAD_SILENCE_PEAK = 0.002  # -54 dBFS peak
# Candidate poll cadence (event-driven foreground/app notifications + safety poll).
CANDIDATE_PLAYBACK_POLL_MS = 3000
CANDIDATE_RECOVER_POLL_MS = 20000
# Accessibility event coalescing: at most one schedule() evaluation per window.
A11Y_COALESCE_MS = 250
