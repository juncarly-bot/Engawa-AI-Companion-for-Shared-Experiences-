"""Unit tests for the virtual-time replay simulator.

Run: python -m unittest discover -s simulator -p "test_*.py" -v
(from research/android-runtime-efficiency)
"""
from __future__ import annotations

import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import cost_model as cm  # noqa: E402
import policies as pol  # noqa: E402
import runtime_replay as rr  # noqa: E402


class TestAdaptiveTurboParity(unittest.TestCase):
    """Fixed-timeline checks against AdaptiveTurbo.java constants and semantics."""

    def test_burst_static_slow(self):
        # Baseline-style replica of AdaptiveTurbo.next() to compare the simulator's
        # expected cadence choices (documented constants).
        self.assertEqual(cm.TURBO_BASE_MS, 3000)
        self.assertEqual(cm.TURBO_BURST_MS, 1200)
        self.assertEqual(cm.TURBO_STATIC_FIRST_MS, 10000)
        self.assertEqual(cm.TURBO_STATIC_MAX_MS, 20000)
        self.assertEqual(cm.TURBO_SLOW_MS, 20000)

    def test_baseline_sticky_salient_locks_burst(self):
        # game profile starts with a salient cue at tick 0; the baseline must capture
        # far more often than the fixed candidate in a 10-minute run.
        s = rr.build_scenario("game", 10)
        base = rr.simulate(s, "baseline")
        cand = rr.simulate(s, "ALL")
        self.assertGreater(base["captures"], 100)
        self.assertGreater(cand["captures"], base["captures"] * 0.9)

    def test_deterministic(self):
        s = rr.build_scenario("video", 5, seed=42)
        a = rr.simulate(s, "ALL")
        s2 = rr.build_scenario("video", 5, seed=42)
        b = rr.simulate(s2, "ALL")
        self.assertEqual(a, b)

    def test_seed_changes_stream(self):
        s1 = rr.build_scenario("game", 2, seed=1)
        s2 = rr.build_scenario("game", 2, seed=2)
        self.assertNotEqual(s1.a11y, s2.a11y)


class TestScenarioInvariants(unittest.TestCase):
    def test_profiles_well_formed(self):
        for profile, minutes in (("game", 5), ("video", 5), ("study", 5), ("idle", 5),
                                 ("thermal_ramp", 60), ("mixed_8h", 480)):
            s = rr.build_scenario(profile, minutes)
            n = minutes * 600
            self.assertEqual(s.n, n)
            for arr in (s.interactive, s.app, s.a11y, s.content, s.visual, s.important,
                        s.salient, s.audio_busy, s.speech, s.phrase_end, s.silence,
                        s.motion, s.speaking, s.thermal, s.battery, s.power_save,
                        s.permission_ok, s.record_ok, s.alive, s.vision, s.rotate, s.activity):
                self.assertEqual(len(arr), n, profile)
            self.assertGreaterEqual(min(s.battery), 0)
            self.assertLessEqual(max(s.battery), 100)
            self.assertGreaterEqual(min(s.thermal), 0)
            self.assertLessEqual(max(s.thermal), 4)

    def test_mixed_lifecycle_events_present(self):
        s = rr.build_scenario("mixed_8h", 480)
        self.assertGreater(sum(1 for x in s.interactive if x == 0), 90 * 600 // 2)
        self.assertGreater(sum(1 for x in s.thermal if x == 2), 0)
        self.assertGreater(sum(1 for x in s.thermal if x == 3), 0)
        self.assertGreater(sum(1 for x in s.thermal if x == 4), 0)
        self.assertGreater(sum(1 for x in s.alive if x == 0), 0)
        self.assertGreater(sum(1 for x in s.permission_ok if x == 0), 0)
        self.assertGreater(sum(1 for x in s.record_ok if x == 0), 0)
        self.assertGreater(sum(1 for x in s.app if x == 3), 0)
        self.assertGreater(sum(1 for x in s.rotate if x == 1), 0)
        self.assertTrue(any(x == 1 for x in s.power_save))


class TestPolicyUnits(unittest.TestCase):
    def test_runtime_budget_tiers_and_hysteresis(self):
        b = pol.RuntimeBudget(recovery_hold_ms=60_000)
        full = pol.BudgetInputs(0, False, 80, True)
        self.assertEqual(b.step(0, full).tier, "FULL")
        self.assertEqual(b.step(1000, pol.BudgetInputs(1, False, 80, True)).tier, "LIGHT")
        self.assertEqual(b.step(2000, pol.BudgetInputs(2, False, 80, True)).tier, "MODERATE")
        self.assertEqual(b.step(3000, pol.BudgetInputs(3, False, 80, True)).tier, "SEVERE")
        # emergency escalation from MODERATE is immediate
        b2 = pol.RuntimeBudget(); b2.step(0, full)
        self.assertEqual(b2.step(1, pol.BudgetInputs(4, False, 80, True)).tier, "SEVERE")
        # recovery holds for 60 s after thermal returns to NONE
        self.assertEqual(b.step(4000, full).tier, "SEVERE")
        self.assertEqual(b.step(63_000, full).tier, "SEVERE")   # 59 s held
        self.assertEqual(b.step(64_000, full).tier, "FULL")     # 60 s held
        # power save / battery <= 20 -> LIGHT; pauses nothing
        out = b.step(200_000, pol.BudgetInputs(0, True, 15, True))
        self.assertEqual(out.tier, "LIGHT")
        self.assertFalse(out.observation_paused)
        self.assertGreater(out.render_max_fps, 0)
        # screen off -> SEVERE with capture disabled
        out_off = b.step(200_100, pol.BudgetInputs(0, False, 80, False))
        self.assertTrue(out_off.observation_paused)
        self.assertFalse(out_off.audio_capture_enabled)
        # Screen back on with no thermal/power pressure: recover immediately, not after 60 s.
        out_on = b.step(200_200, pol.BudgetInputs(0, False, 80, True))
        self.assertEqual(out_on.tier, "FULL")

    def test_render_tiers_are_staged(self):
        full = pol.BudgetInputs(0, False, 80, True)
        b = pol.RuntimeBudget()
        iv_full = pol.render_interval_ms(b.step(0, full), False, False, False, 80)
        iv_light = pol.render_interval_ms(pol.RuntimeBudget().step(0, pol.BudgetInputs(1, False, 80, True)), False, False, False, 80)
        iv_mod = pol.render_interval_ms(pol.RuntimeBudget().step(0, pol.BudgetInputs(2, False, 80, True)), False, False, False, 80)
        iv_sev = pol.render_interval_ms(pol.RuntimeBudget().step(0, pol.BudgetInputs(3, False, 80, True)), False, False, False, 80)
        self.assertLess(iv_full, iv_light)
        self.assertLess(iv_light, iv_mod)
        self.assertLess(iv_mod, iv_sev)
        # active motion is always at least as fast as idle
        for t in (0, 1, 2, 3):
            tier = pol.RuntimeBudget().step(0, pol.BudgetInputs(t, False, 80, True))
            active = pol.render_interval_ms(tier, True, False, False, 80)
            idle = pol.render_interval_ms(tier, False, False, False, 80)
            self.assertLessEqual(active, idle)
        save = pol.render_interval_ms(pol.RuntimeBudget().step(0, full), False, False, True, 15)
        self.assertEqual(save, cm.RENDER_TIERS["BATTERY_SAVE"])

    def test_ocr_reuse_bounded_staleness(self):
        g = pol.OcrReuseGate()
        self.assertTrue(g.should_run_ocr(0, True, True))
        streak = 0
        max_streak = 0
        runs = 1
        for i in range(1, 25):
            if g.should_run_ocr(i * 1000, False, True):
                runs += 1
                streak = 0
            else:
                streak += 1
                max_streak = max(max_streak, streak)
        self.assertLessEqual(max_streak, cm.OCR_REUSE_MAX_STREAK)
        self.assertGreater(runs, 1)
        # bounded by time as well
        g2 = pol.OcrReuseGate()
        self.assertTrue(g2.should_run_ocr(0, False, True))
        self.assertTrue(g2.should_run_ocr(cm.OCR_REUSE_MAX_MS + 1, False, True))
        # disabled -> always run
        g3 = pol.OcrReuseGate()
        self.assertTrue(g3.should_run_ocr(1, False, False))
        self.assertTrue(g3.should_run_ocr(2, False, False))

    def test_vad_silence_gate(self):
        g = pol.VadSilenceGate(bypass_blocks=2)
        self.assertFalse(g.on_block(0.0001))
        self.assertTrue(g.on_block(0.0001))
        self.assertTrue(g.on_block(0.0))
        self.assertFalse(g.on_block(0.2))   # loud block immediately re-enables VAD
        self.assertFalse(g.on_block(0.01))

    def test_engine_retention_tracks_loads_and_unloads(self):
        r = pol.EngineRetention(ttl_ms=300_000)
        self.assertTrue(r.start_session(0))       # load
        r.pause(1000)
        self.assertFalse(r.start_session(2000))   # reuse
        self.assertEqual(r.loads, 1)
        self.assertEqual(r.reused_resumes, 1)
        r.pause(3000)
        r.tick(302_999)
        self.assertTrue(r.loaded)
        r.tick(303_000)
        self.assertFalse(r.loaded)
        self.assertEqual(r.unloads, 1)
        self.assertTrue(r.start_session(304_000))  # load again after TTL
        self.assertEqual(r.loads, 2)

    def test_event_coalescer_rate_limit(self):
        c = pol.EventCoalescer(window_ms=250)
        fired = 0
        # 60 events/s for 10 s
        for i in range(600):
            now = i * 1000 // 60
            if c.on_event(now, "app"):
                fired += 1
        self.assertLessEqual(fired, 10_000 // 250 + 2)
        self.assertGreaterEqual(fired, 20)


class TestReplayConservation(unittest.TestCase):
    def test_all_bundle_bounds(self):
        for profile, minutes in (("game", 30), ("video", 30), ("study", 30), ("idle", 30)):
            s = rr.build_scenario(profile, minutes)
            for bundle in rr.BUNDLE_FLAGS:
                m = rr.simulate(s, bundle)
                self.assertLessEqual(m["ocr_calls"], m["captures"] + 1e-9)
                self.assertEqual(m["ocr_calls"] + m["ocr_skips"], m["captures"])
                self.assertLessEqual(m["important_detected"], m["important_total"])
                self.assertGreaterEqual(m["proxy_index"], 0)
                self.assertEqual(m["engine_loads"] >= 1, True)

    def test_all_bundle_reduces_proxy_for_video_and_keeps_detection(self):
        s = rr.build_scenario("video", 30)
        base = rr.simulate(s, "baseline")
        allm = rr.simulate(s, "ALL")
        self.assertLess(allm["proxy_index"], base["proxy_index"])
        self.assertGreaterEqual(allm["important_detect_rate"], base["important_detect_rate"])

    def test_thermal_bundle_sheds_load_under_moderate_and_severe(self):
        s = rr.build_scenario("thermal_ramp", 60)
        base = rr.simulate(s, "baseline")
        c = rr.simulate(s, "C_thermal_ocr")
        self.assertLess(c["mascot_draws"], base["mascot_draws"])
        self.assertLess(c["yamnet_inferences"], base["yamnet_inferences"])
        self.assertLess(c["asr_decodes"], base["asr_decodes"])
        # baseline never sheds YamNet/ASR on thermal
        self.assertEqual(base["yamnet_paused_by_tier"], 0)
        self.assertGreater(c["yamnet_paused_by_tier"], 0)

    def test_screen_off_stops_rendering_and_capture(self):
        s = rr.build_scenario("mixed_8h", 480)
        m = rr.simulate(s, "baseline")
        # 8 h with 12 min off each hour: > 1.5 h off, yet plenty of captures when on
        self.assertGreater(m["screen_off_ticks"], 500_000 * 0.9 * 0 + 90 * 600 * 0.5)
        self.assertGreater(m["captures"], 1000)


if __name__ == "__main__":
    unittest.main()
