package dev.muse.plus;

import dev.engawa.policy.SpontaneousSpeechGate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 14 Stage 8 integration tests: signal state/TTL/fusion (STAGE8_ANDROID_INTEGRATION_SPEC.md §6, §8).
 * Maps to UT-03, UT-05, UT-06, UT-07 (feature boundaries/guards), UT-08, UT-09, UT-10, UT-11.
 * UT-01/UT-02/UT-04 (model inference / preprocessing / 200-feature tree parity) are NOT implemented here
 * because S8-CNN/HGB8 weights and feature extractors are intentionally not bundled (see report).
 */
public class Stage8GateSignalStateTest {
    // ---- fixtures -----------------------------------------------------------------------------------

    private static RuntimeBudget.Outputs full() {
        return new RuntimeBudget.Outputs(RuntimeBudget.Tier.FULL, false, true, 1000, "all", true, true, false, "full");
    }

    private static RuntimeBudget.Outputs fullConserve() {
        return new RuntimeBudget.Outputs(RuntimeBudget.Tier.FULL, false, true, 1000, "all", true, true, true, "full-conserve");
    }

    private static RuntimeBudget.Outputs light() {
        return new RuntimeBudget.Outputs(RuntimeBudget.Tier.LIGHT, false, true, 2000, "all", true, true, true, "light");
    }

    private static RuntimeBudget.Outputs moderate() {
        return new RuntimeBudget.Outputs(RuntimeBudget.Tier.MODERATE, false, true, 2500, "priority", true, true, false, "moderate");
    }

    private static RuntimeBudget.Outputs severe() {
        return new RuntimeBudget.Outputs(RuntimeBudget.Tier.SEVERE, true, false, 0, "off", true, true, false, "severe");
    }

    private static RuntimeBudget.Outputs screenOff() {
        return new RuntimeBudget.Outputs(RuntimeBudget.Tier.SEVERE, true, false, 0, "off", false, false, true, "screen-off");
    }

    private static ContextEngine.Situation situation(String activity) {
        return new ContextEngine.Situation(0L, "sample.app", activity, 100, false, List.of(), 0, 0,
                false, false, false, false, 10_000L, 0L, -1L, 0, Map.of(), List.of());
    }

    private static Stage8GateSignals snap(Stage8GateSignalState st, long now, RuntimeBudget.Outputs budget,
                                         boolean optCnn, boolean optHgb8, String activity) {
        return st.snapshot(now, budget, true, true, false, false, optCnn, optHgb8, activity, false);
    }

    private static void assertAudioZero(Stage8GateSignals s) {
        assertEquals(0f, s.audioAvailable(), 0f);
        assertEquals(0f, s.audioCueConf(), 0f);
        assertEquals(0f, s.mediaDialogue(), 0f);
    }

    private static void assertAllZero(Stage8GateSignals s) {
        assertEquals(0f, s.visualEventScore(), 0f);
        assertEquals(0f, s.sceneTransition(), 0f);
        assertAudioZero(s);
        assertEquals("none", s.visualSource());
        assertEquals("none", s.sceneSource());
        assertEquals("none", s.audioSource());
        assertTrue(s.degraded());
    }

    // ---- UT-03: visual_event_score 1500 ms window, TTL, NaN, disabled -> 0 --------------------------

    @Test public void ut03VisualWindowAggregatesMaxIn1500msAndExpiresAtTtl() {
        Stage8GateSignalState st = new Stage8GateSignalState();
        st.acceptVisual(0.60f, 10_000L);
        st.acceptVisual(0.90f, 11_000L);

        var s = snap(st, 11_500L, full(), true, false, "動画");
        assertEquals(0.90f, s.visualEventScore(), 1e-6f);
        assertEquals("s8_cnn_fp32", s.visualSource());

        // 1500 ms boundary: sample at 11000 is exactly 1500 ms old at 12500 -> still fresh (max .90).
        s = snap(st, 12_500L, full(), true, false, "動画");
        assertEquals(0.90f, s.visualEventScore(), 1e-6f);
        assertEquals("s8_cnn_fp32", s.visualSource());

        // One ms later everything is stale -> 0, source none, degraded true.
        s = snap(st, 12_501L, full(), true, false, "動画");
        assertEquals(0f, s.visualEventScore(), 0f);
        assertEquals("none", s.visualSource());
        assertTrue(s.degraded());
        assertTrue(s.capturedAtMs() <= 12_501L && s.sampledAtMs() == 12_501L);

        // Old sample alone expires 1500 ms after its own timestamp.
        Stage8GateSignalState st2 = new Stage8GateSignalState();
        st2.acceptVisual(0.55f, 1_000L);
        assertEquals(0.55f, snap(st2, 2_500L, full(), true, false, "動画").visualEventScore(), 1e-6f);
        assertEquals(0f, snap(st2, 2_501L, full(), true, false, "動画").visualEventScore(), 0f);
    }

    @Test public void ut03VisualHandlesNaNInfinityNegativeTimeAndDisabledOptIn() {
        Stage8GateSignalState st = new Stage8GateSignalState();
        st.acceptVisual(Float.NaN, 1_000L);
        st.acceptVisual(Float.POSITIVE_INFINITY, 1_100L);
        st.acceptVisual(0.8f, -5L); // invalid timestamp ignored
        var s = snap(st, 1_200L, full(), true, false, "動画");
        for (float v : new float[]{s.visualEventScore(), s.sceneTransition(), s.audioCueConf(), s.audioAvailable(),
                s.mediaDialogue()}) {
            assertTrue(Float.isFinite(v) && v >= 0f && v <= 1f);
        }
        assertEquals(0f, s.visualEventScore(), 0f);

        Stage8GateSignalState stFresh = new Stage8GateSignalState();
        stFresh.acceptVisual(0.95f, 1_000L);
        // Opt-in OFF -> never reported even when samples exist (non-inference fallback = 0).
        s = snap(stFresh, 1_100L, full(), false, false, "動画");
        assertEquals(0f, s.visualEventScore(), 0f);
        assertEquals("none", s.visualSource());
        assertTrue(s.degraded());
        // LIGHT still allows opt-in CNN.
        s = snap(stFresh, 1_100L, light(), true, false, "動画");
        assertEquals(0.95f, s.visualEventScore(), 1e-6f);
        // MODERATE disables CNN -> 0.
        s = snap(stFresh, 1_100L, moderate(), true, false, "動画");
        assertEquals(0f, s.visualEventScore(), 0f);
    }

    // ---- UT-05: audio_cue_conf mapping + audio_available + TTL + tau -------------------------------

    @Test public void ut05AudioSalientStrongHitsMapToMaxScoreAndOtherCategoriesAreIgnored() {
        Stage8GateSignalState st = new Stage8GateSignalState();
        long t = 1_000L;
        st.acceptYamnet(t, List.of(
                new AcousticEvents.Hit("拍手", t, 500L, 0.82f),       // strong salient -> max .82
                new AcousticEvents.Hit("会話", t, 500L, 0.99f),       // dialogue category, NOT cue
                new AcousticEvents.Hit("音楽", t, 500L, 0.95f),       // non-salient
                new AcousticEvents.Hit("歓声", t, 200L, 0.30f),       // weak (score<.56, dur<=975) -> ignored
                new AcousticEvents.Hit("泣き声", t, 1200L, 0.31f)));  // strong via duration>975 && score>=.29
        var s = snap(st, 1_500L, full(), false, false, "動画");
        assertEquals(1f, s.audioAvailable(), 0f);
        assertEquals(0.82f, s.audioCueConf(), 1e-6f);
        assertEquals("yamnet_v1", s.audioSource());
        assertEquals("0.82 is not raised by 会話/音楽 and 0.31 long hit is lower", 0.82f, s.audioCueConf(), 1e-6f);

        // Only a long-duration strong hit -> .31 (>= tau .20).
        Stage8GateSignalState st2 = new Stage8GateSignalState();
        st2.acceptYamnet(t, List.of(new AcousticEvents.Hit("泣き声", t, 1200L, 0.31f)));
        assertEquals(0.31f, snap(st2, 1_100L, full(), false, false, "動画").audioCueConf(), 1e-6f);

        // Only non-salient / dialogue / weak hits: audio evidence still exists (availability=1) but cue = 0.
        Stage8GateSignalState st3 = new Stage8GateSignalState();
        st3.acceptYamnet(t, List.of(
                new AcousticEvents.Hit("会話", t, 500L, 0.99f),
                new AcousticEvents.Hit("音楽", t, 500L, 0.95f),
                new AcousticEvents.Hit("歓声", t, 200L, 0.30f)));
        var s3 = snap(st3, 1_100L, full(), false, false, "動画");
        assertEquals(1f, s3.audioAvailable(), 0f);
        assertEquals(0f, s3.audioCueConf(), 0f);
        assertEquals(0f, s3.mediaDialogue(), 0f);
        assertEquals("yamnet_v1", s3.audioSource());
    }

    @Test public void ut05AudioHitWindowAndYamnetTtlExpireIndependentlyFromAudioAvailability() {
        Stage8GateSignalState st = new Stage8GateSignalState();
        long t = 1_000L; // yamnetIntervalMs=1000 -> TTL max(3000, 2*1000+975) = 3000; hit window 2500; evidence TTL 5000
        st.acceptYamnet(t, List.of(new AcousticEvents.Hit("拍手", t, 500L, 0.82f)));

        // Hit window 2500 ms: at 3500 the hit at 1000 is exactly 2500 ms old -> still valid (.82).
        var s = snap(st, 3_500L, full(), false, false, "動画");
        assertEquals(1f, s.audioAvailable(), 0f);
        assertEquals(0.82f, s.audioCueConf(), 1e-6f);
        assertEquals("yamnet_v1", s.audioSource());

        // 1 ms later: YAMNet eval still fresh (age 2501 <= 3000) but the hit left the 2500 ms window -> cue 0.
        s = snap(st, 3_501L, full(), false, false, "動画");
        assertEquals(1f, s.audioAvailable(), 0f);
        assertEquals(0f, s.audioCueConf(), 0f);
        assertEquals("yamnet_v1", s.audioSource());

        // Exactly at yamnet TTL (age 3000): fresh; hit still stale -> cue 0.
        s = snap(st, 4_000L, full(), false, false, "動画");
        assertEquals(1f, s.audioAvailable(), 0f);
        assertEquals(0f, s.audioCueConf(), 0f);

        // 1 ms past YAMNet TTL: source none, availability still 1 (evidence age 3001 <= 5000).
        s = snap(st, 4_001L, full(), false, false, "動画");
        assertEquals(1f, s.audioAvailable(), 0f);
        assertEquals(0f, s.audioCueConf(), 0f);
        assertEquals("none", s.audioSource());
        assertTrue("missing cue modality is degraded", s.degraded());

        // Exactly at evidence TTL (age 5000): available; 1 ms later -> all audio zero.
        s = snap(st, 6_000L, full(), false, false, "動画");
        assertEquals(1f, s.audioAvailable(), 0f);
        s = snap(st, 6_001L, full(), false, false, "動画");
        assertAudioZero(s);
    }

    @Test public void ut05RollingHitHistoryAcrossYamnetBatchesAndAudioRequirementMatrix() {
        Stage8GateSignalState st = new Stage8GateSignalState();
        st.acceptYamnet(1_000L, List.of(new AcousticEvents.Hit("拍手", 1_000L, 500L, 0.80f)));
        // Next batch has no strong hit; the 0.80 hit from 1000 is still within 2500 ms at 2000.
        st.acceptYamnet(2_000L, List.of());
        var s = snap(st, 2_100L, full(), false, false, "動画");
        assertEquals(0.80f, s.audioCueConf(), 1e-6f);
        // After the hit's own 2500 ms window it expires even though YAMNet batch at 2000 is fresh.
        s = snap(st, 3_501L, full(), false, false, "動画");
        assertEquals(0f, s.audioCueConf(), 0f);

        Stage8GateSignalState audio = new Stage8GateSignalState();
        audio.acceptYamnet(1_000L, List.of(new AcousticEvents.Hit("拍手", 1_000L, 500L, 0.80f)));
        audio.recordAsrDialogue("こんにちは", 1_000L, 1_200L, 1_200L);

        // Playback route not alive -> all audio 0.
        assertAudioZero(audio.snapshot(1_300L, full(), false, true, false, false, false, false, "動画", false));
        // Privacy unsafe -> snapshot zeros every modality.
        assertAllZero(audio.snapshot(1_300L, full(), true, false, false, false, false, false, "動画", false));
        // New state required because privacy-unsafe snapshot clears windows (verified by next assertion).
        assertAudioZero(snap(audio, 1_400L, full(), false, false, "動画"));

        // jamnetIntervalMs=0 + ASR mode alive: availability=1 via ASR/VAD, but cue must be 0 (no YAMNet source).
        Stage8GateSignalState asrOnly = new Stage8GateSignalState();
        RuntimeBudget.Outputs asrOnlyBudget = new RuntimeBudget.Outputs(RuntimeBudget.Tier.FULL, false, true,
                0, "all", true, true, false, "asr-only");
        asrOnly.acceptYamnet(1_000L, List.of(new AcousticEvents.Hit("拍手", 1_000L, 500L, 0.90f)));
        asrOnly.recordVadEvidence(2_000L);
        s = snap(asrOnly, 2_100L, asrOnlyBudget, false, false, "動画");
        assertEquals(1f, s.audioAvailable(), 0f);
        assertEquals("yamnetIntervalMs=0 must not expose YAMNet cue", 0f, s.audioCueConf(), 0f);
        assertEquals("none", s.audioSource());

        // Capture disabled -> audio evidence not allowed.
        RuntimeBudget.Outputs noCapture = new RuntimeBudget.Outputs(RuntimeBudget.Tier.FULL, false, true, 1000,
                "all", false, false, false, "no-capture");
        Stage8GateSignalState cap = new Stage8GateSignalState();
        cap.acceptYamnet(1_000L, List.of(new AcousticEvents.Hit("拍手", 1_000L, 500L, 0.80f)));
        assertAudioZero(snap(cap, 1_100L, noCapture, false, false, "動画"));

        // Low-trust tau in canonical feature mapping: < .20 -> 0; availability=0 -> all 0.
        var low = SpontaneousSpeechIntegration.features(situation("動画"),
                new Stage8GateSignals(0f, 0f, 0.19f, 1f, 0.7f, "none", "none", "yamnet_v1", 1_000L, 1_000L, false),
                true, -1f, false, true, false, (OccAppraisal.Reading) null, 1_000L);
        assertEquals(0f, low.audioCueConf(), 0f);
        assertEquals(0.70f, low.mediaDialogue(), 1e-6f);
        var unavail = SpontaneousSpeechIntegration.features(situation("動画"),
                new Stage8GateSignals(0.5f, 0.5f, 0.9f, 0f, 0.9f, "none", "none", "none", 1_000L, 1_000L, false),
                true, -1f, false, true, false, (OccAppraisal.Reading) null, 1_000L);
        assertEquals(0f, unavail.audioAvailable(), 0f);
        assertEquals(0f, unavail.audioCueConf(), 0f);
        assertEquals(0f, unavail.mediaDialogue(), 0f);
    }

    @Test public void ut05DialogueUsesAsrSpan90ThenExistingHold85AndConfidentialTextIsNeverUsed() {
        Stage8GateSignalState st = new Stage8GateSignalState();
        st.recordVadEvidence(1_000L);
        // Existing dialogue hold (awareness.mediaDialogue) -> .85.
        var s = st.snapshot(1_500L, full(), true, true, false, true, false, false, "動画", false);
        assertEquals(1f, s.audioAvailable(), 0f);
        assertEquals(0.85f, s.mediaDialogue(), 1e-6f);

        // Fresh non-confidential ASR span wins over hold -> .90.
        st.recordAsrDialogue("こんにちは、今日はいい天気ですね", 2_000L, 2_500L, 2_500L);
        s = st.snapshot(2_600L, full(), true, true, false, true, false, false, "動画", false);
        assertEquals(0.90f, s.mediaDialogue(), 1e-6f);
        // Exactly 3500 ms after end still fresh; 1 ms later falls back to hold (.85).
        s = st.snapshot(6_000L, full(), true, true, false, true, false, false, "動画", false);
        assertEquals(0.90f, s.mediaDialogue(), 1e-6f);
        s = st.snapshot(6_001L, full(), true, true, false, true, false, false, "動画", false);
        assertEquals(0.85f, s.mediaDialogue(), 1e-6f);
        // Without hold, expired ASR -> 0 (audio evidence must be refreshed within 5 s of VAD/ASR).
        s = st.snapshot(6_001L, full(), true, true, false, false, false, false, "動画", false);
        assertEquals(0f, s.mediaDialogue(), 0f);

        // Confidential ASR text must never produce dialogue or be retained.
        Stage8GateSignalState secret = new Stage8GateSignalState();
        String confidential = "本人確認コード 123456";
        assertTrue("fixture must be classified confidential", Rules.confidential(confidential));
        secret.recordAsrDialogue(confidential, 2_000L, 2_500L, 2_500L);
        s = secret.snapshot(2_600L, full(), true, true, false, false, false, false, "動画", false);
        assertEquals(1f, s.audioAvailable(), 0f);
        assertEquals(0f, s.mediaDialogue(), 0f);
        assertFalse("confidential text must not be stored in any field", s.toString().contains("123456"));
        // Blank text is not dialogue either.
        Stage8GateSignalState blank = new Stage8GateSignalState();
        blank.recordAsrDialogue("   ", 2_000L, 2_500L, 2_500L);
        assertEquals(0f, blank.snapshot(2_600L, full(), true, true, false, false, false, false, "動画", false)
                .mediaDialogue(), 0f);
    }

    // ---- scene_transition: HGB8 slot (video+FULL only) with legacy SCENE_CUT fallback ---------------

    @Test public void sceneTransitionUsesHgb8OnlyForFullVideoAndFallsBackToLegacySceneCut() {
        Stage8GateSignalState st = new Stage8GateSignalState();
        st.acceptLegacySceneCut(0.77f, 5_000L);
        var s = st.snapshot(5_100L, full(), true, true, false, false, false, false, "動画", false);
        assertEquals(0.77f, s.sceneTransition(), 1e-6f);
        assertEquals("legacy_screen_change", s.sceneSource());
        // Legacy TTL 1500 ms.
        s = st.snapshot(6_500L, full(), true, true, false, false, false, false, "動画", false);
        assertEquals(0.77f, s.sceneTransition(), 1e-6f);
        s = st.snapshot(6_501L, full(), true, true, false, false, false, false, "動画", false);
        assertEquals(0f, s.sceneTransition(), 0f);
        assertEquals("none", s.sceneSource());

        Stage8GateSignalState hgb = new Stage8GateSignalState();
        hgb.acceptHgb8(0.42f, 5_000L);
        hgb.acceptLegacySceneCut(0.60f, 5_000L);
        // FULL + video + opt-in -> HGB8 source (takes precedence over legacy).
        s = hgb.snapshot(5_100L, full(), true, true, false, false, false, true, "動画", false);
        assertEquals(0.42f, s.sceneTransition(), 1e-6f);
        assertEquals("s8_hgb8", s.sceneSource());
        // Game: HGB8 is forbidden (game UI zero-shot is unusable) -> legacy fallback only.
        s = hgb.snapshot(5_100L, full(), true, true, false, false, false, true, "ゲーム", false);
        assertEquals(0.60f, s.sceneTransition(), 1e-6f);
        assertEquals("legacy_screen_change", s.sceneSource());
        // LIGHT/MODERATE: HGB8 disabled -> legacy fallback.
        s = hgb.snapshot(5_100L, light(), true, true, false, false, false, true, "動画", false);
        assertEquals("legacy_screen_change", s.sceneSource());
        s = hgb.snapshot(5_100L, moderate(), true, true, false, false, false, true, "動画", false);
        assertEquals("legacy_screen_change", s.sceneSource());
        // HGB8 TTL 2500 ms: fresh at 7500, stale at 7501 (legacy already expired -> 0).
        s = hgb.snapshot(7_500L, full(), true, true, false, false, false, true, "動画", false);
        assertEquals(0.42f, s.sceneTransition(), 1e-6f);
        assertEquals("s8_hgb8", s.sceneSource());
        s = hgb.snapshot(7_501L, full(), true, true, false, false, false, true, "動画", false);
        assertEquals(0f, s.sceneTransition(), 0f);
        assertEquals("none", s.sceneSource());

        // HGB8 enabled + video but no sample yet -> legacy fallback (never zero when legacy is fresh).
        Stage8GateSignalState fallback = new Stage8GateSignalState();
        fallback.acceptLegacySceneCut(0.66f, 5_000L);
        s = fallback.snapshot(5_200L, full(), true, true, false, false, false, true, "動画", false);
        assertEquals(0.66f, s.sceneTransition(), 1e-6f);
        assertEquals("legacy_screen_change", s.sceneSource());
    }

    // ---- UT-06: Gated Fusion (audio unavailable == zero audio) --------------------------------------

    @Test public void ut06UnavailableAudioProducesIdenticalFeaturesToZeroAudioAndNeverAddsSpeak() {
        var s = situation("動画");
        var noAvail = new Stage8GateSignals(0.20f, 0.10f, 0.90f, 0f, 0.90f, "none", "none", "none", 1_000L, 1_000L, true);
        var zeroAudio = new Stage8GateSignals(0.20f, 0.10f, 0f, 0f, 0f, "none", "none", "none", 1_000L, 1_000L, true);
        var a = SpontaneousSpeechIntegration.features(s, noAvail, true, 0.80f, false, true, false,
                (OccAppraisal.Reading) null, 1_000L);
        var b = SpontaneousSpeechIntegration.features(s, zeroAudio, true, 0.80f, false, true, false,
                (OccAppraisal.Reading) null, 1_000L);
        assertArrayEquals("audio_available=0 must be identical to zeroed audio features", b.toVector(), a.toVector(), 0f);
        assertEquals(0f, a.audioAvailable(), 0f);
        assertEquals(0f, a.audioCueConf(), 0f);
        assertEquals(0f, a.mediaDialogue(), 0f);

        var oa = SpontaneousSpeechGate.inferDistilled(a);
        var ob = SpontaneousSpeechGate.inferDistilled(b);
        assertEquals(ob.decision(), oa.decision());
        assertArrayEquals(ob.probs(), oa.probs(), 0f);

        // Context with zero perceptual evidence and no audio stays IGNORE (audio-derived SPEAK impossible when unavailable).
        var quiet = SpontaneousSpeechIntegration.features(situation("読書"), noAvail, true, -1f, true, true, false,
                (OccAppraisal.Reading) null, 1_000L);
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, SpontaneousSpeechGate.inferDistilled(quiet).decision());
    }

    // ---- UT-08: RuntimeBudget placement table and SEVERE fail-closed clearing -----------------------

    @Test public void ut08RuntimePlacementMatchesTierTable() {
        // FULL + opt-in + video: everything allowed.
        var e = Stage8RuntimePolicy.evaluate(full(), true, true, "動画", true, false);
        assertTrue(e.gateEvaluationAllowed());
        assertTrue(e.cnnEnabled());
        assertTrue(e.hgb8Enabled());
        assertTrue(e.audioEvidenceAllowed());

        // FULL + game: HGB8 forbidden.
        e = Stage8RuntimePolicy.evaluate(full(), true, true, "ゲーム", true, false);
        assertTrue(e.cnnEnabled());
        assertFalse(e.hgb8Enabled());
        assertTrue(e.audioEvidenceAllowed());

        // Missing activity -> HGB8 forbidden.
        assertFalse(Stage8RuntimePolicy.evaluate(full(), true, true, null, true, false).hgb8Enabled());

        // Backpressure: new inference (CNN/HGB8) skipped; audio/capture policy unchanged.
        e = Stage8RuntimePolicy.evaluate(full(), true, true, "動画", true, true);
        assertTrue(e.gateEvaluationAllowed());
        assertFalse(e.cnnEnabled());
        assertFalse(e.hgb8Enabled());
        assertTrue(e.audioEvidenceAllowed());

        // Conserve battery disables HGB8 even on FULL.
        e = Stage8RuntimePolicy.evaluate(fullConserve(), true, true, "動画", true, false);
        assertTrue(e.cnnEnabled());
        assertFalse(e.hgb8Enabled());

        // LIGHT: CNN allowed, HGB8 off, audio allowed.
        e = Stage8RuntimePolicy.evaluate(light(), true, true, "動画", true, false);
        assertTrue(e.gateEvaluationAllowed());
        assertTrue(e.cnnEnabled());
        assertFalse(e.hgb8Enabled());
        assertTrue(e.audioEvidenceAllowed());

        // MODERATE: CNN off, HGB8 off, audio evidence still allowed (yamnet 2500 ms).
        e = Stage8RuntimePolicy.evaluate(moderate(), true, true, "動画", true, false);
        assertTrue(e.gateEvaluationAllowed());
        assertFalse(e.cnnEnabled());
        assertFalse(e.hgb8Enabled());
        assertTrue(e.audioEvidenceAllowed());

        // Opt-in OFF: no CNN/HGB8.
        e = Stage8RuntimePolicy.evaluate(full(), false, false, "動画", true, false);
        assertTrue(e.gateEvaluationAllowed());
        assertFalse(e.cnnEnabled());
        assertFalse(e.hgb8Enabled());
        assertTrue(e.audioEvidenceAllowed());

        // SEVERE (observationPaused) and screen off: everything disabled.
        for (var out : List.of(severe(), screenOff())) {
            e = Stage8RuntimePolicy.evaluate(out, true, true, "動画", true, false);
            assertFalse(out.tier() + " gate", e.gateEvaluationAllowed());
            assertFalse(out.tier() + " cnn", e.cnnEnabled());
            assertFalse(out.tier() + " hgb8", e.hgb8Enabled());
            assertFalse(out.tier() + " audio", e.audioEvidenceAllowed());
        }
        // Privacy unsafe: fail-closed everything.
        e = Stage8RuntimePolicy.evaluate(full(), true, true, "動画", false, false);
        assertFalse(e.gateEvaluationAllowed());
        assertFalse(e.cnnEnabled());
        assertFalse(e.hgb8Enabled());
        assertFalse(e.audioEvidenceAllowed());
        // Null budget.
        e = Stage8RuntimePolicy.evaluate(null, true, true, "動画", true, false);
        assertFalse(e.gateEvaluationAllowed() || e.cnnEnabled() || e.hgb8Enabled() || e.audioEvidenceAllowed());
    }

    @Test public void ut08SevereAndScreenOffSnapshotsAreAllZeroAndClearPriorEvidence() {
        Stage8GateSignalState st = new Stage8GateSignalState();
        st.acceptVisual(0.90f, 1_000L);
        st.acceptHgb8(0.80f, 1_000L);
        st.acceptLegacySceneCut(0.70f, 1_000L);
        st.acceptYamnet(1_000L, List.of(new AcousticEvents.Hit("拍手", 1_000L, 500L, 0.91f)));
        st.recordAsrDialogue("こんにちは", 900L, 1_000L, 1_000L);

        // Sanity: FULL+video snapshot before SEVERE would expose the data.
        var before = st.snapshot(1_100L, full(), true, true, false, false, true, true, "動画", false);
        assertTrue(before.visualEventScore() > 0f && before.sceneTransition() > 0f && before.audioAvailable() >= 0.5f);

        for (var tier : List.of(severe(), screenOff())) {
            Stage8GateSignalState fresh = new Stage8GateSignalState();
            fresh.acceptVisual(0.90f, 1_000L);
            fresh.acceptYamnet(1_000L, List.of(new AcousticEvents.Hit("拍手", 1_000L, 500L, 0.91f)));
            var sev = fresh.snapshot(1_100L, tier, true, true, false, false, true, true, "動画", false);
            assertAllZero(sev);
            // Previously accepted evidence must be gone, not resurrected after returning to FULL.
            var after = fresh.snapshot(1_200L, full(), true, true, false, false, true, true, "動画", false);
            assertAllZero(after);
        }
        // The state used for the sanity check is cleared by a SEVERE snapshot too.
        assertAllZero(st.snapshot(1_150L, severe(), true, true, false, false, true, true, "動画", false));
        assertAllZero(st.snapshot(1_200L, full(), true, true, false, false, true, true, "動画", false));
    }

    // ---- UT-09: reset / generation drops late results ----------------------------------------------

    @Test public void ut09ResetIncrementsGenerationClearsWindowsAndDropsLateResults() {
        Stage8GateSignalState st = new Stage8GateSignalState();
        long gen0 = st.generation();
        st.acceptVisual(0.90f, 1_000L, gen0);
        st.acceptHgb8(0.80f, 1_000L, gen0);
        st.acceptLegacySceneCut(0.70f, 1_000L);
        st.acceptYamnet(1_000L, List.of(new AcousticEvents.Hit("拍手", 1_000L, 500L, 0.88f)));
        st.recordAsrDialogue("こんにちは", 900L, 1_000L, 1_000L);
        var before = st.snapshot(1_100L, full(), true, true, false, false, true, true, "動画", false);
        assertTrue(before.visualEventScore() > 0.8f);
        assertTrue(before.audioAvailable() >= 0.5f);

        long gen1 = st.reset();
        assertEquals("reset must bump generation", gen0 + 1, gen1);
        // Late inference result from the previous generation must be rejected.
        st.acceptVisual(0.99f, 1_150L, gen0);
        st.acceptHgb8(0.99f, 1_150L, gen0);

        var after = st.snapshot(1_200L, full(), true, true, false, false, true, true, "動画", false);
        assertAllZero(after);
        // Fresh results under the new generation are accepted normally.
        st.acceptVisual(0.50f, 1_300L, gen1);
        assertEquals(0.50f, st.snapshot(1_350L, full(), true, true, false, false, true, true, "動画", false)
                .visualEventScore(), 1e-6f);
    }

    @Test public void ut09ThreadSafetyConcurrentUpdatesSnapshotsAndResetsNeverThrowOrEscapeRange() throws Exception {
        Stage8GateSignalState st = new Stage8GateSignalState();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            Future<?>[] futures = new Future<?>[4];
            futures[0] = pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 400; i++) {
                        long now = 10_000L + i * 10L;
                        st.acceptVisual((i % 10) / 10f, now);
                        st.acceptHgb8((i % 7) / 7f, now);
                    }
                } catch (Throwable t) { failure.compareAndSet(null, t); }
            });
            futures[1] = pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 400; i++) {
                        long now = 10_000L + i * 10L;
                        st.acceptYamnet(now, List.of(new AcousticEvents.Hit("拍手", now, 500L, (i % 10) / 10f)));
                        st.recordVadEvidence(now);
                    }
                } catch (Throwable t) { failure.compareAndSet(null, t); }
            });
            futures[2] = pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 50; i++) {
                        st.reset();
                        Thread.sleep(2L);
                    }
                } catch (Throwable t) { failure.compareAndSet(null, t); }
            });
            futures[3] = pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 400; i++) {
                        var s = st.snapshot(10_000L + i * 10L, full(), true, true, false, false, true, true, "動画", false);
                        for (float v : new float[]{s.visualEventScore(), s.sceneTransition(), s.audioCueConf(),
                                s.audioAvailable(), s.mediaDialogue(), s.capturedAtMs(), s.sampledAtMs()}) {
                            if (!Float.isFinite(v) || v < 0f) throw new AssertionError("non-finite/negative: " + v);
                        }
                        if (s.visualEventScore() > 1f || s.sceneTransition() > 1f || s.audioCueConf() > 1f
                                || s.audioAvailable() > 1f || s.mediaDialogue() > 1f) {
                            throw new AssertionError("out of range snapshot: " + s);
                        }
                    }
                } catch (Throwable t) { failure.compareAndSet(null, t); }
            });
            start.countDown();
            for (Future<?> f : futures) f.get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertNull("concurrent access failure: " + failure.get(), failure.get());
    }

    // ---- UT-10: conflict abstention forces API off and audio zero ----------------------------------

    @Test public void ut10ConflictAbstentionForcesAudioZeroAndNoApiConsult() {
        SileroVadGate.State vad = SileroVadGate.State.unavailable();
        var conflict = PerceptionPacket.build(1_000_000, "game", "ゲーム", "STAGE CLEAR! WINNER / GAME OVER", null,
                0, 0, VisualStats.Stats.EMPTY, List.of(new AutonomyTypes.AudioEvent("泣き声", 0.85, 1.2)), vad,
                "", List.of(), "win", -40, false);
        assertTrue("fixture must abstain", PerceptionIntegration.abstains(conflict));
        var calm = PerceptionPacket.build(1_000_000, "game", "ゲーム", "STAGE CLEAR! WINNER", null,
                0, 0, VisualStats.Stats.EMPTY, List.of(new AutonomyTypes.AudioEvent("歓声", 0.85, 1.2)), vad,
                "", List.of(), "win", -40, false);
        assertFalse(PerceptionIntegration.abstains(calm));

        Stage8GateSignalState st = new Stage8GateSignalState();
        st.acceptYamnet(1_000L, List.of(new AcousticEvents.Hit("拍手", 1_000L, 500L, 0.90f)));
        st.recordAsrDialogue("がんばれ", 900L, 1_000L, 1_000L);
        // Non-abstaining snapshot exposes audio.
        var normal = st.snapshot(1_100L, full(), true, true, false, false, false, false, "動画", false);
        assertEquals(1f, normal.audioAvailable(), 0f);
        // Abstaining snapshot zeroes all audio features.
        var abstained = st.snapshot(1_100L, full(), true, true, true, false, false, false, "動画", false);
        assertAudioZero(abstained);
        assertEquals("none", abstained.audioSource());

        var speak = new SpontaneousSpeechGate.Outcome(SpontaneousSpeechGate.Decision.SPEAK, new float[]{0f, 0f, 1f},
                "speak_salient_clear_window", SpontaneousSpeechGate.EmbodiedHint.NONE,
                SpontaneousSpeechGate.Mode.DISTILLED, false);
        assertTrue(speak.shouldCallApi());
        assertTrue("non-conflict frame may continue", SpontaneousSpeechIntegration.apiAllowed(speak, calm));
        assertFalse("conflict frame must force shouldCallApi false", SpontaneousSpeechIntegration.apiAllowed(speak, conflict));
        assertFalse(SpontaneousSpeechIntegration.apiAllowed(speak, null));
        var ignore = new SpontaneousSpeechGate.Outcome(SpontaneousSpeechGate.Decision.IGNORE, new float[]{1f, 0f, 0f},
                "ignore_low_salience_or_cooldown", SpontaneousSpeechGate.EmbodiedHint.NONE,
                SpontaneousSpeechGate.Mode.DISTILLED, false);
        assertFalse(SpontaneousSpeechIntegration.apiAllowed(ignore, calm));
        assertFalse(SpontaneousSpeechIntegration.apiAllowed(ignore, conflict));
        assertFalse(SpontaneousSpeechIntegration.apiAllowed(null, calm));
    }

    // ---- UT-11: privacy (confidential text, protected screens, allowlisted numeric sources) -------

    @Test public void ut11ConfidentialAsrAndProtectedScreensNeverLeakIntoFeaturesOrLogs() {
        String secret = "本人確認コード 123456";
        assertTrue(Rules.confidential(secret));
        Stage8GateSignalState st = new Stage8GateSignalState();
        st.recordAsrDialogue(secret, 1_000L, 1_500L, 1_500L);
        st.acceptYamnet(1_500L, List.of(new AcousticEvents.Hit("拍手", 1_500L, 500L, 0.88f)));
        var s = st.snapshot(1_600L, full(), true, true, false, false, false, false, "動画", false);
        assertEquals("confidential ASR cannot set media_dialogue", 0f, s.mediaDialogue(), 0f);
        assertFalse("snapshot must stay numeric-only", s.toString().contains("123456") || s.toString().contains("本人確認"));
        assertFalse(s.toString().contains("拍手"));

        // Protected screen / privacy restriction: all features zero and windows cleared.
        var protectedSnap = st.snapshot(1_600L, full(), true, false, false, false, false, false, "動画", false);
        assertAllZero(protectedSnap);
        var after = st.snapshot(1_700L, full(), true, true, false, false, false, false, "動画", false);
        assertAllZero(after);

        // Stage8GateSignals allowlists sources; raw text supplied as a source is discarded.
        var tampered = new Stage8GateSignals(0.5f, 0.5f, 0.5f, 1f, 0.5f, secret, "screen text", "raw asr text",
                1_000L, 1_000L, false);
        assertEquals("none", tampered.visualSource());
        assertEquals("none", tampered.sceneSource());
        assertEquals("none", tampered.audioSource());
        assertFalse(tampered.toString().contains("123456") || tampered.toString().contains("screen text")
                || tampered.toString().contains("raw asr"));

        // Feature presence bits / coarse activity never include text or app identifiers.
        var present = new Stage8GateSignals(0.5f, 0.5f, 0.5f, 1f, 0.5f, "s8_cnn_fp32", "s8_hgb8", "yamnet_v1",
                1_000L, 1_000L, false);
        var occ = new OccAppraisal.Reading("e", "neutral", "", Map.of(), 0.1, 0.1, 0.2, 0.9, 0.1, 0.1,
                false, false, false, false, 1_000L);
        int bits = SpontaneousSpeechIntegration.featurePresenceBits(situation("動画"), present, occ, true, true, false);
        assertEquals(1 | 2 | 4 | 8 | 16, bits);
        assertEquals(0, SpontaneousSpeechIntegration.featurePresenceBits(null, null, null, false, false, false));
        assertEquals("video", SpontaneousSpeechIntegration.activityCoarse(situation("動画")));
        assertEquals("game", SpontaneousSpeechIntegration.activityCoarse(situation("ゲーム")));
        assertEquals("reading", SpontaneousSpeechIntegration.activityCoarse(situation("読書")));
        assertEquals("reading", SpontaneousSpeechIntegration.activityCoarse(situation("勉強")));
        assertEquals("idle", SpontaneousSpeechIntegration.activityCoarse(situation("待機")));
        assertEquals("idle", SpontaneousSpeechIntegration.activityCoarse(situation("自動")));
        assertEquals("unknown", SpontaneousSpeechIntegration.activityCoarse(situation("secret.package.name")));
    }

    // ---- UT-07 (part): all-zero features and hard guards stay fail-closed --------------------------

    @Test public void ut07AllZeroFeaturesAndHardGuardsFailClosed() {
        var zero = SpontaneousSpeechGate.Features.fromVector(new float[22]);
        var z = SpontaneousSpeechGate.inferDistilled(zero);
        assertEquals("all-zero vector must be IGNORE", SpontaneousSpeechGate.Decision.IGNORE, z.decision());
        assertFalse(z.shouldCallApi());
        assertFalse(z.shouldEmbodySilently());

        // Canonical mapper with null situation is all-zero as well.
        var nullS = SpontaneousSpeechIntegration.features(null, null, true, 1f, false, true, false,
                (OccAppraisal.Reading) null, 1_000L);
        assertArrayEquals(new float[22], nullS.toVector(), 0f);
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, SpontaneousSpeechGate.inferDistilled(nullS).decision());

        // Hybrid candidate also keeps all-zero IGNORE.
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE,
                dev.engawa.policy.HybridSpontaneousSpeechPolicy.infer(zero).decision());
    }
}
