package dev.muse.plus;

import dev.engawa.policy.DeepSeekContextBridge;
import dev.engawa.policy.SpontaneousSpeechGate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 13/14 integration tests for the spontaneous-speech policy in the Android app module.
 * Covers developer-only mode resolution, canonical 22-feature mapping, LEGACY/SHADOW isolation,
 * sealed DISTILLED projection/hint delivery to existing EmbodiedBody ids, and DeepSeek wire contract.
 */
public class SpontaneousSpeechIntegrationTest {
    private static final long T = 1_800_000_000_000L;

    private static final float[] TENSE = {
            0.88f, 0.6f, 0.85f, 1f, 0.65f,
            0.85f, 0.92f, 0.8f, 0.45f, 0f, 0f, 0f,
            0f, 0.92f, 1f, 0f, 0f, 0.9f, 0.1f,
            1f, 0f, 0.9f};
    private static final float[] PAYOFF = {
            0.25f, 0.2f, 0.15f, 1f, 0.05f,
            0.80f, 0.55f, 0.75f, 0.85f, 1f, 0f, 0f,
            0f, 0.05f, 1f, 0f, 0f, 0.95f, 0.1f,
            1f, 0f, 0.9f};
    private static final float[] QUIET = {
            0.1f, 0.05f, 0.0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 1f, 0f,
            1f, 0f, 0.85f};
    private static final float[] GAME_SURPRISE = {
            0.85f, 0.75f, 0.8f, 1f, 0.1f,
            0.9f, 0.8f, 0.8f, 0.5f, 0f, 0f, 0f,
            0f, 0.1f, 0f, 1f, 0f, 0.9f, 0.1f,
            1f, 0f, 0.85f};
    private static final float[] READING = {
            0.72f, 0.5f, 0f, 0f, 0f,
            0.62f, 0.45f, 0.5f, 0.3f, 0f, 0f, 0f,
            0f, 0.2f, 0f, 0f, 1f, 0.5f, 0.1f,
            1f, 0f, 0.85f};
    private static final float[] MEDIA_DIALOGUE = {
            0.7f, 0.55f, 0.1f, 1f, 0.9f,
            0.55f, 0.45f, 0.45f, 0.25f, 0f, 0f, 0f,
            0f, 0.15f, 1f, 0f, 0f, 0.8f, 0.1f,
            1f, 0f, 0.85f};

    private static SpontaneousSpeechGate.Features feat(float[] v) {
        return SpontaneousSpeechGate.Features.fromVector(v);
    }

    private static ContextEngine.Situation situation(String activity, List<SceneEvent> fresh, int importance, int novelty,
                                                     boolean userSpeaking, boolean mediaDialogue, boolean tense,
                                                     long sinceUtterance, int recentUtterances,
                                                     Map<String, String> sensors) {
        return new ContextEngine.Situation(1_000L, "sample.app", activity, 100, true, fresh, importance, novelty,
                userSpeaking, mediaDialogue, tense, false, sinceUtterance, 5_000L, -1L, recentUtterances,
                sensors == null ? Map.of() : sensors, List.of());
    }

    private static Stage8GateSignals signals(float visual, float scene, float audioConf, float audioAvail,
                                             float mediaDialogue) {
        return new Stage8GateSignals(visual, scene, audioConf, audioAvail, mediaDialogue,
                visual > 0f ? "s8_cnn_fp32" : "none", scene > 0f ? "s8_hgb8" : "none",
                audioAvail >= 0.5f ? "yamnet_v1" : "none", T, T, false);
    }

    private static SceneEvent event(SceneEvent.Kind kind, String detail, int importance, int confidence, boolean observed) {
        return new SceneEvent(900L, kind, detail, importance, confidence, observed, kind + ":" + detail);
    }

    private static CompanionPolicy.Gate speakGate() {
        return new CompanionPolicy.Gate(true, CompanionPolicy.Action.NONE, 80, 40, List.of("legacy consult"));
    }

    private static CompanionPolicy.Gate silentGate() {
        return new CompanionPolicy.Gate(false, CompanionPolicy.Action.EXPRESSION, 62, 40, List.of("legacy expression"));
    }

    private static CompanionPolicy.Gate noneGate() {
        return new CompanionPolicy.Gate(false, CompanionPolicy.Action.NONE, 10, 40, List.of("legacy quiet"));
    }

    private static final class RecordingPresenter implements EmbodiedBody.Presenter {
        final List<String> animations = new ArrayList<>();
        final List<String> evidenceIds = new ArrayList<>();
        int cancels;
        @Override public boolean present(String animation, String evidenceId, long atMs, float strength, boolean interrupting) {
            animations.add(animation);
            evidenceIds.add(evidenceId);
            return true;
        }
        @Override public void cancel() { cancels++; }
    }

    // ---- developer-only mode resolution -------------------------------------------------------------

    @Test public void modeIsLegacyByDefaultShadowOnlyInDebugAndUnknownFailsClosed() {
        assertEquals(SpontaneousSpeechGate.Mode.LEGACY, SpontaneousSpeechIntegration.resolveMode(null, true));
        assertEquals(SpontaneousSpeechGate.Mode.LEGACY, SpontaneousSpeechIntegration.resolveMode("legacy", true));
        assertEquals(SpontaneousSpeechGate.Mode.LEGACY, SpontaneousSpeechIntegration.resolveMode("", true));
        assertEquals(SpontaneousSpeechGate.Mode.SHADOW, SpontaneousSpeechIntegration.resolveMode("shadow", true));
        assertEquals(SpontaneousSpeechGate.Mode.SHADOW, SpontaneousSpeechIntegration.resolveMode(" SHADOW ", true));
        assertEquals("DISTILLED is deliberately unreachable from preferences",
                SpontaneousSpeechGate.Mode.LEGACY, SpontaneousSpeechIntegration.resolveMode("distilled", true));
        assertEquals("unknown value fails closed", SpontaneousSpeechGate.Mode.LEGACY,
                SpontaneousSpeechIntegration.resolveMode("experimental", true));
        assertEquals("release builds never leave LEGACY (lowercase)", SpontaneousSpeechGate.Mode.LEGACY,
                SpontaneousSpeechIntegration.resolveMode("shadow", false));
        assertEquals("release builds never leave LEGACY (uppercase)", SpontaneousSpeechGate.Mode.LEGACY,
                SpontaneousSpeechIntegration.resolveMode("SHADOW", false));
        assertEquals(SpontaneousSpeechGate.Mode.LEGACY, SpontaneousSpeechIntegration.mode(null));
    }

    @Test public void legacyGateMapsToThreeWayVocabularyAndNullIsIgnore() {
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, SpontaneousSpeechIntegration.legacyDecision(speakGate()));
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, SpontaneousSpeechIntegration.legacyDecision(silentGate()));
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, SpontaneousSpeechIntegration.legacyDecision(noneGate()));
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE,
                SpontaneousSpeechIntegration.legacyDecision(new CompanionPolicy.Gate(false, CompanionPolicy.Action.WAIT, 0, 40, List.of())));
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, SpontaneousSpeechIntegration.legacyDecision(null));
    }

    // ---- feature extraction (Phase 14 canonical mapping) ---------------------------------------------

    @Test public void featuresMapSituationNumericallyAndNeverExceedUnitRange() {
        var fresh = List.of(
                event(SceneEvent.Kind.TEXT_CHANGE, "visible text", 80, 90, true),
                event(SceneEvent.Kind.MEDIA_DIALOGUE, "audio dialogue", 30, 70, false));
        var s = situation("動画", fresh, 80, 60, true, true, true, 45_000L, 4,
                Map.of("再生音", "利用可"));
        var sig = signals(0.80f, 0.40f, 0.70f, 1f, 0.90f);
        var f = SpontaneousSpeechIntegration.features(s, sig, true, 0.80f, false, true, false, (OccAppraisal.Reading) null, T);
        assertEquals("stage 8 visual", 0.80f, f.visualEventScore(), 1e-6f);
        assertEquals("stage 8 scene", 0.40f, f.sceneTransition(), 1e-6f);
        assertEquals(0.70f, f.audioCueConf(), 1e-6f);
        assertEquals(1f, f.audioAvailable(), 0f);
        assertEquals(0.90f, f.mediaDialogue(), 1e-6f);
        assertEquals(1f, f.userSpeaking(), 0f);
        assertEquals(1f, f.tenseScene(), 0f);
        assertEquals(1f, f.activityVideo(), 0f);
        assertEquals(0f, f.activityGame(), 0f);
        assertEquals(0f, f.activityReading(), 0f);
        assertEquals("45 s / 90 s recency", 0.50f, f.recencyNorm(), 1e-6f);
        assertEquals("4 utterances / 8 cap", 0.50f, f.utteranceLoad10m(), 1e-6f);
        assertEquals(1f, f.embodiedReady(), 0f);
        assertEquals(0f, f.evidenceDuplicate(), 0f);
        assertEquals(0.80f, f.budgetOk(), 1e-6f);
        assertTrue("OCC fields are zero without a Phase 13 companion", f.occIntensity() == 0f && f.occArousal() == 0f
                && f.occValenceAbs() == 0f && f.expectationGap() == 0f && f.foreshadowPayoff() == 0f
                && f.predictionEvent() == 0f && f.truthCorrection() == 0f);
        for (float v : f.toVector()) assertTrue("feature out of range: " + v, Float.isFinite(v) && v >= 0f && v <= 1f);

        // Audio unavailable forces audioConf and mediaDialogue to zero even if signals carried values.
        var noAudio = signals(0.5f, 0.3f, 0.8f, 0f, 0.9f);
        var fa = SpontaneousSpeechIntegration.features(s, noAudio, true, -1f, false, true, false, (OccAppraisal.Reading) null, T);
        assertEquals(0f, fa.audioAvailable(), 0f);
        assertEquals(0f, fa.audioCueConf(), 0f);
        assertEquals(0f, fa.mediaDialogue(), 0f);
        // Low-trust audio cue below tau 0.20 is zeroed; dialogue value stays (availability is still 1).
        var lowAudio = signals(0.5f, 0.3f, 0.12f, 1f, 0.7f);
        var fl = SpontaneousSpeechIntegration.features(s, lowAudio, true, -1f, false, true, false, (OccAppraisal.Reading) null, T);
        assertEquals(0f, fl.audioCueConf(), 0f);
        assertEquals(0.70f, fl.mediaDialogue(), 1e-6f);
    }

    @Test public void featuresHandleMissingMeaningfulEvidenceRecencyLoadAndBudgetMatrix() {
        var noFresh = List.of(event(SceneEvent.Kind.STATIC, "same frame", 0, 100, true));
        var quiet = situation("読書", noFresh, 0, 0, false, false, false, -1L, 0, Map.of("再生音", "未使用"));
        var q = SpontaneousSpeechIntegration.features(quiet, null, true, -1f, false, false, false, (OccAppraisal.Reading) null, T);
        assertEquals("no Stage 8 signals -> visual zero", 0f, q.visualEventScore(), 0f);
        assertEquals(0f, q.sceneTransition(), 0f);
        assertEquals(0f, q.audioAvailable(), 0f);
        assertEquals(0f, q.audioCueConf(), 0f);
        assertEquals(1f, q.activityReading(), 0f);
        assertEquals("never spoken is an open window", 1f, q.recencyNorm(), 0f);
        assertEquals(0f, q.utteranceLoad10m(), 0f);
        assertEquals(0f, q.embodiedReady(), 0f);
        assertEquals("duplicate evidence defaults false", 0f, q.evidenceDuplicate(), 0f);
        assertEquals("unknown budget fraction defaults to 1.0 when available", 1f, q.budgetOk(), 0f);

        // Budget matrix: API budget + preferSilent penalty; quiet cache is NOT folded into the feature.
        assertEquals(0f, SpontaneousSpeechIntegration.features(quiet, null, false, -1f, false, true, false, (OccAppraisal.Reading) null, T).budgetOk(), 0f);
        assertEquals(0.1f, SpontaneousSpeechIntegration.features(quiet, null, true, -1f, true, true, false, (OccAppraisal.Reading) null, T).budgetOk(), 1e-6f);
        assertEquals(0.33f, SpontaneousSpeechIntegration.features(quiet, null, true, 0.33f, false, true, false, (OccAppraisal.Reading) null, T).budgetOk(), 1e-6f);
        assertEquals(0.08f, SpontaneousSpeechIntegration.features(quiet, null, true, 0.08f, true, true, false, (OccAppraisal.Reading) null, T).budgetOk(), 1e-6f);
        assertEquals("legacy overload ignores quietCached in canonical budget_ok", 1f,
                SpontaneousSpeechIntegration.features(quiet, true, true, false, true, null, null, T).budgetOk(), 0f);

        // Study and reading both map to activity_reading; never-spoken / duplicate flags propagate.
        var study = situation("勉強", noFresh, 0, 0, false, false, false, 120_000L, 12, Map.of());
        var fs = SpontaneousSpeechIntegration.features(study, null, true, -1f, false, true, true,
                (OccAppraisal.Reading) null, T);
        assertEquals(1f, fs.activityReading(), 0f);
        assertEquals(0f, fs.activityVideo(), 0f);
        assertEquals(1f, fs.recencyNorm(), 1e-6f);
        assertEquals(1f, fs.utteranceLoad10m(), 0f);
        assertEquals(1f, fs.evidenceDuplicate(), 0f);

        // Null situation degrades fail-closed to all-zero features (guard -> IGNORE).
        var nullS = SpontaneousSpeechIntegration.features(null, signals(0.9f, 0.9f, 0.9f, 1f, 0.9f),
                true, 0.9f, false, true, false, (OccAppraisal.Reading) null, T);
        for (float v : nullS.toVector()) assertEquals(0f, v, 0f);
    }

    @Test public void featuresPropagateDecayedOccAppraisalReadOnly() {
        CognitiveCompanion comp = new CognitiveCompanion();
        OccAppraisal.Reading reading = comp.appraisal().appraise(new OccAppraisal.Input()
                .evidence("e1").person("Mina").text("payoff")
                .actual(.6).expected(-.1).intensity(1.0).payoff().hit().correction(), T);
        assertTrue(reading.intensity > 0);
        var s = situation("動画", List.of(), 0, 0, false, false, true, 10_000L, 1, Map.of());
        var sig = signals(0.33f, 0.20f, 0.1f, 1f, 0.2f);
        var f = SpontaneousSpeechIntegration.features(s, sig, true, -1f, false, true, false, comp, T);
        assertEquals((float) reading.intensity, f.occIntensity(), 1e-6f);
        assertEquals((float) reading.arousal, f.occArousal(), 1e-6f);
        assertEquals((float) Math.abs(reading.valence), f.occValenceAbs(), 1e-6f);
        assertEquals("canonical clamp01(|expectationGap|) without /2", (float) Math.min(1.0, Math.abs(reading.expectationGap)),
                f.expectationGap(), 1e-6f);
        assertEquals(1f, f.foreshadowPayoff(), 0f);
        assertEquals(1f, f.predictionEvent(), 0f);
        assertEquals(1f, f.truthCorrection(), 0f);
        for (float v : f.toVector()) assertTrue(Float.isFinite(v) && v >= 0f && v <= 1f);

        // Reading the OCC view for telemetry must not advance/decay or otherwise mutate stored Appraisal state.
        var before = comp.appraisal().peek(T);
        SpontaneousSpeechIntegration.features(s, sig, true, -1f, false, true, false, comp, T + 60_000L);
        var after = comp.appraisal().peek(T);
        assertEquals(before.intensity, after.intensity, 0.0);
        assertEquals(before.valence, after.valence, 0.0);
        assertEquals(before.arousal, after.arousal, 0.0);

        // No companion -> all OCC zeros (mood is never used as a fabricated fallback).
        var noOcc = SpontaneousSpeechIntegration.features(s, sig, true, -1f, false, true, false, (CognitiveCompanion) null, T);
        assertTrue(noOcc.occIntensity() == 0f && noOcc.occArousal() == 0f && noOcc.occValenceAbs() == 0f
                && noOcc.expectationGap() == 0f);
    }

    @Test public void featuresDeriveFromRealContextEngineSnapshots() {
        ContextEngine engine = new ContextEngine();
        engine.frame(1_000L, "dev.muse.plus", "happy victory screen", 1234L);
        engine.sound(1_500L, "歓声", false, true);
        engine.userSpeech(2_000L);
        engine.spoke(2_050L);
        engine.activity("ゲーム", 100, true, 2_100L);
        var s = engine.snapshot(2_200L);
        assertNotNull(s);
        var f = SpontaneousSpeechIntegration.features(s, null, true, -1f, false, true, false,
                (OccAppraisal.Reading) null, 2_200L);
        assertEquals("no Stage 8 provider -> Stage 8 features remain zero", 0f, f.visualEventScore(), 0f);
        assertEquals(1f, f.userSpeaking(), 0f);
        assertEquals("150 ms since the last companion remark out of 90 s", 0.001667f, f.recencyNorm(), 1e-4f);
        assertEquals(1f, f.activityGame(), 0f);
        assertEquals(0f, f.activityVideo(), 0f);
        assertEquals(0f, f.evidenceDuplicate(), 0f);
        for (float v : f.toVector()) assertTrue(Float.isFinite(v) && v >= 0f && v <= 1f);
    }

    @Test public void embodiedReadyRequiresEnabledLiveEngineAndFailsClosedAtUnknownOrStopped() {
        assertFalse("disabled with unknown engine", SpontaneousSpeechIntegration.embodiedReady(false, null));
        assertFalse("unknown engine with feature enabled must fail closed", SpontaneousSpeechIntegration.embodiedReady(true, null));
        var engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, new RecordingPresenter());
        assertFalse("feature disabled", SpontaneousSpeechIntegration.embodiedReady(false, engine));
        assertTrue(SpontaneousSpeechIntegration.embodiedReady(true, engine));
        engine.event(new EmbodiedBody.Event(1_000L, "test:stop", "stop", "動画", "", "", 1, 0, 0,
                false, false, false, false));
        assertFalse("stopped engine is not ready", SpontaneousSpeechIntegration.embodiedReady(true, engine));
        engine.event(new EmbodiedBody.Event(2_000L, "test:resume", "resume", "動画", "", "", 1, 0, 0,
                false, false, false, false));
        assertTrue("resumed engine is ready again", SpontaneousSpeechIntegration.embodiedReady(true, engine));
        // MODERATE thermal status (3) marks the engine hot -> not ready.
        engine.tick(4_000L, "動画", false, false, 3, false);
        assertTrue("fixture must make the engine hot", engine.isHot());
        assertFalse("hot engine is not ready", SpontaneousSpeechIntegration.embodiedReady(true, engine));
    }

    // ---- LEGACY / SHADOW isolation around CompanionPolicy.gate -------------------------------------

    @Test public void legacyModeDoesNoInferenceAndShadowOnlyMovesCountersWhilePreservingGate() {
        SpontaneousSpeechGate.resetShadowCounters();
        var legacySpeak = speakGate();
        var legacySilent = silentGate();
        var legacyNone = noneGate();

        // LEGACY: decision mirrors the legacy gate in the distilled vocabulary, no counters, no inference.
        var legacyOut = SpontaneousSpeechIntegration.observe(SpontaneousSpeechGate.Mode.LEGACY, feat(TENSE), legacySpeak);
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, legacyOut.decision());
        assertEquals(SpontaneousSpeechGate.Mode.LEGACY, legacyOut.mode());
        assertEquals("legacy_mode", legacyOut.reasonCode());
        assertArrayEquals(new float[]{0f, 0f, 0f}, legacyOut.probs(), 0f);
        assertEquals(0, SpontaneousSpeechGate.shadowCalls());
        assertEquals(0, SpontaneousSpeechGate.shadowAgree());
        assertEquals(0, SpontaneousSpeechGate.shadowAvoidedApi());
        assertEquals("calls=0 agree=0 avoidedApi=0", SpontaneousSpeechIntegration.shadowSummary());

        // Store == null resolves to LEGACY and leaves counters untouched.
        var nullStoreOut = SpontaneousSpeechIntegration.observe(null, null, legacySpeak, true, false, false, true,
                null, null, T);
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, nullStoreOut.decision());
        assertEquals(0, SpontaneousSpeechGate.shadowCalls());

        // SHADOW 1: distilled SILENT_EMBODIED vs legacy SPEAK -> legacy decision returned, avoidedApi+1.
        var shadow1 = SpontaneousSpeechIntegration.observe(SpontaneousSpeechGate.Mode.SHADOW, feat(TENSE), legacySpeak);
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, shadow1.decision());
        assertEquals(SpontaneousSpeechGate.Mode.SHADOW, shadow1.mode());
        assertTrue(shadow1.reasonCode().startsWith("shadow:"));
        assertEquals(1, SpontaneousSpeechGate.shadowCalls());
        assertEquals(0, SpontaneousSpeechGate.shadowAgree());
        assertEquals(1, SpontaneousSpeechGate.shadowAvoidedApi());
        assertEquals(80, legacySpeak.salience());
        assertEquals(1, legacySpeak.reasons().size());

        // SHADOW 2: distilled SPEAK vs legacy SPEAK -> agreement, no avoided API.
        var shadow2 = SpontaneousSpeechIntegration.observe(SpontaneousSpeechGate.Mode.SHADOW, feat(PAYOFF), legacySpeak);
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, shadow2.decision());
        assertEquals(2, SpontaneousSpeechGate.shadowCalls());
        assertEquals(1, SpontaneousSpeechGate.shadowAgree());
        assertEquals(1, SpontaneousSpeechGate.shadowAvoidedApi());

        // SHADOW 3: legacy EXPRESSION (SILENT_EMBODIED) with distilled SILENT_EMBODIED -> agreement only.
        var shadow3 = SpontaneousSpeechIntegration.observe(SpontaneousSpeechGate.Mode.SHADOW, feat(TENSE), legacySilent);
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, shadow3.decision());
        assertEquals(3, SpontaneousSpeechGate.shadowCalls());
        assertEquals(2, SpontaneousSpeechGate.shadowAgree());
        assertEquals(1, SpontaneousSpeechGate.shadowAvoidedApi());

        // SHADOW 4: both IGNORE -> agreement; legacy IGNORE can never count as avoided API.
        var shadow4 = SpontaneousSpeechIntegration.observe(SpontaneousSpeechGate.Mode.SHADOW, feat(QUIET), legacyNone);
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, shadow4.decision());
        assertEquals(4, SpontaneousSpeechGate.shadowCalls());
        assertEquals(3, SpontaneousSpeechGate.shadowAgree());
        assertEquals(1, SpontaneousSpeechGate.shadowAvoidedApi());

        // SHADOW 5: game surprise vector -> distilled SILENT_EMBODIED vs legacy SPEAK -> avoidedApi+1.
        var shadow5 = SpontaneousSpeechIntegration.observe(SpontaneousSpeechGate.Mode.SHADOW, feat(GAME_SURPRISE), legacySpeak);
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, shadow5.decision());
        assertEquals(5, SpontaneousSpeechGate.shadowCalls());
        assertEquals(3, SpontaneousSpeechGate.shadowAgree());
        assertEquals(2, SpontaneousSpeechGate.shadowAvoidedApi());
        assertEquals("calls=5 agree=3 avoidedApi=2", SpontaneousSpeechIntegration.shadowSummary());

        // Missing features fail closed: no counters move and the legacy decision is returned.
        var missing = SpontaneousSpeechIntegration.observe(SpontaneousSpeechGate.Mode.SHADOW, null, legacySpeak);
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, missing.decision());
        assertEquals(5, SpontaneousSpeechGate.shadowCalls());
        assertEquals(3, SpontaneousSpeechGate.shadowAgree());
        assertEquals(2, SpontaneousSpeechGate.shadowAvoidedApi());
    }

    @Test public void shadowOutcomeDecisionAlwaysEqualsLegacyDecisionForAllModesOfLegacyGate() {
        SpontaneousSpeechGate.resetShadowCounters();
        List<CompanionPolicy.Gate> gates = List.of(
                speakGate(), silentGate(), noneGate(),
                new CompanionPolicy.Gate(false, CompanionPolicy.Action.WAIT, 20, 40, List.of("wait")),
                new CompanionPolicy.Gate(false, CompanionPolicy.Action.SHORT_REACTION, 55, 40, List.of("short")),
                new CompanionPolicy.Gate(true, CompanionPolicy.Action.EXPRESSION, 90, 40, List.of("mixed")));
        for (var gate : gates) {
            var legacyDecision = SpontaneousSpeechIntegration.legacyDecision(gate);
            for (var f : List.of(feat(TENSE), feat(PAYOFF), feat(QUIET), feat(GAME_SURPRISE))) {
                var out = SpontaneousSpeechIntegration.observe(SpontaneousSpeechGate.Mode.SHADOW, f, gate);
                assertEquals("SHADOW must always return the legacy decision", legacyDecision, out.decision());
                assertNotNull(out.probs());
                assertEquals(3, out.probs().length);
                assertEquals(SpontaneousSpeechGate.Mode.SHADOW, out.mode());
                assertTrue(out.reasonCode().startsWith("shadow:"));
            }
        }
        assertEquals(6 * 4, SpontaneousSpeechGate.shadowCalls());
        SpontaneousSpeechIntegration.resetSession();
        assertEquals("session reset clears SHADOW counters", 0, SpontaneousSpeechGate.shadowCalls());
        assertEquals(0, SpontaneousSpeechGate.shadowAgree());
        assertEquals(0, SpontaneousSpeechGate.shadowAvoidedApi());
    }

    @Test public void distilledOnlyMappingProjectsGateAndMapsToEmbodiedBody() {
        SpontaneousSpeechGate.Outcome speak = new SpontaneousSpeechGate.Outcome(
                SpontaneousSpeechGate.Decision.SPEAK, new float[]{0.1f, 0.1f, 0.8f}, "speak_salient_clear_window",
                SpontaneousSpeechGate.EmbodiedHint.NONE, SpontaneousSpeechGate.Mode.DISTILLED, false);
        SpontaneousSpeechGate.Outcome silent = new SpontaneousSpeechGate.Outcome(
                SpontaneousSpeechGate.Decision.SILENT_EMBODIED, new float[]{0.1f, 0.8f, 0.1f}, "silent_tense_immersion",
                SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE, SpontaneousSpeechGate.Mode.DISTILLED, false);
        SpontaneousSpeechGate.Outcome ignore = new SpontaneousSpeechGate.Outcome(
                SpontaneousSpeechGate.Decision.IGNORE, new float[]{0.8f, 0.1f, 0.1f}, "ignore_low_salience_or_cooldown",
                SpontaneousSpeechGate.EmbodiedHint.NONE, SpontaneousSpeechGate.Mode.DISTILLED, false);
        var projectedSpeak = SpontaneousSpeechIntegration.projectForDistilled(speakGate(), speak);
        assertTrue(projectedSpeak.consult());
        assertEquals(CompanionPolicy.Action.NONE, projectedSpeak.local());
        assertTrue(projectedSpeak.reasons().stream().anyMatch(r -> r.contains("SPEAK")));
        var projectedSilent = SpontaneousSpeechIntegration.projectForDistilled(speakGate(), silent);
        assertFalse(projectedSilent.consult());
        assertEquals(CompanionPolicy.Action.EXPRESSION, projectedSilent.local());
        var projectedIgnore = SpontaneousSpeechIntegration.projectForDistilled(silentGate(), ignore);
        assertFalse(projectedIgnore.consult());
        assertEquals(CompanionPolicy.Action.NONE, projectedIgnore.local());
        assertSame("null legacy gate stays null", null, SpontaneousSpeechIntegration.projectForDistilled(null, speak));

        RecordingPresenter rec = new RecordingPresenter();
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        assertTrue(SpontaneousEmbodiedBridge.deliver(engine, silent, 10_000L, "動画", 1, false, false, 0, false));
        assertEquals("tense", engine.activeId());
        assertEquals(1, rec.animations.size());
    }

    // ---- SILENT_EMBODIED hints -> existing EmbodiedBody clips ---------------------------------------

    @Test public void silentEmbodiedHintsMapToExistingEmbodiedBodyAnimationsOnly() {
        Map<SpontaneousSpeechGate.EmbodiedHint, String> expected = new LinkedHashMap<>();
        expected.put(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE, "tense");
        expected.put(SpontaneousSpeechGate.EmbodiedHint.NOD_LISTENING, "nod");
        expected.put(SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY, "emotional_silence");
        expected.put(SpontaneousSpeechGate.EmbodiedHint.SURPRISE_GLANCE, "surprise");
        for (var entry : expected.entrySet()) {
            String id = SpontaneousEmbodiedBridge.animationFor(entry.getKey());
            assertEquals(entry.getValue(), id);
            assertTrue("animation must already be in EmbodiedBody catalog: " + id, EmbodiedBody.known(id));
            assertTrue(EmbodiedBody.catalog().containsKey(id));
            assertTrue(AutonomyPersona.ALL_ANIMATIONS.contains(id));
            assertEquals("flash", SpontaneousEmbodiedBridge.eventKindFor(entry.getKey()));
            assertFalse(SpontaneousEmbodiedBridge.emotionFor(entry.getKey()).isEmpty());
            assertTrue(SpontaneousEmbodiedBridge.evidenceId(entry.getKey(), 10_000L).startsWith("speech-gate:"));
            assertFalse(SpontaneousEmbodiedBridge.evidenceId(entry.getKey(), 10_000L).contains("sample"));
        }
        assertEquals("", SpontaneousEmbodiedBridge.animationFor(SpontaneousSpeechGate.EmbodiedHint.NONE));
        assertEquals("", SpontaneousEmbodiedBridge.animationFor(SpontaneousSpeechGate.EmbodiedHint.COOLDOWN_PRESENCE));
        assertEquals("", SpontaneousEmbodiedBridge.animationFor(null));
        assertEquals("", SpontaneousEmbodiedBridge.eventKindFor(SpontaneousSpeechGate.EmbodiedHint.NONE));
        assertEquals("", SpontaneousEmbodiedBridge.emotionFor(null));
        assertTrue(SpontaneousEmbodiedBridge.evidenceId(null, -5).startsWith("speech-gate:NONE:0"));
    }

    @Test public void distilledSilentEmbodiedOutcomesDeliverToEmbodiedBodyWithMappedClip() {
        Map<SpontaneousSpeechGate.EmbodiedHint, float[]> vectors = new LinkedHashMap<>();
        vectors.put(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE, TENSE);
        vectors.put(SpontaneousSpeechGate.EmbodiedHint.NOD_LISTENING, MEDIA_DIALOGUE);
        vectors.put(SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY, READING);
        vectors.put(SpontaneousSpeechGate.EmbodiedHint.SURPRISE_GLANCE, GAME_SURPRISE);
        long at = 10_000L;
        for (var entry : vectors.entrySet()) {
            var outcome = SpontaneousSpeechGate.inferDistilled(feat(entry.getValue()));
            assertEquals("vector must be SILENT_EMBODIED for " + entry.getKey(),
                    SpontaneousSpeechGate.Decision.SILENT_EMBODIED, outcome.decision());
            assertEquals(entry.getKey(), outcome.embodiedHint());
            assertEquals(SpontaneousSpeechGate.Mode.DISTILLED, outcome.mode());
            String expectedAnimation = SpontaneousEmbodiedBridge.animationFor(entry.getKey());
            for (var mode : List.of(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Mode.B)) {
                RecordingPresenter rec = new RecordingPresenter();
                EmbodiedBody engine = new EmbodiedBody(mode, EmbodiedBody.Preference.NORMAL, rec);
                assertTrue(mode + "/" + entry.getKey(), SpontaneousEmbodiedBridge.deliver(engine, outcome, at,
                        "動画", 1, false, false, 0, false));
                assertEquals("active clip", expectedAnimation, engine.activeId());
                assertEquals(1, rec.animations.size());
                assertEquals(expectedAnimation, rec.animations.get(0));
                assertTrue(rec.evidenceIds.get(0).startsWith("speech-gate:" + entry.getKey().name() + ":"));
                assertFalse(rec.evidenceIds.get(0).contains("sample"));
                assertEquals(1, engine.stats().starts);
                assertEquals("observed=false keeps it a non-factual presence reaction", 0, engine.stats().blockedInferred);
                at += 10_000L;
            }
        }
    }

    @Test public void shadowLegacyAndNonSilentOutcomesNeverDeliverToEmbodiedBody() {
        RecordingPresenter rec = new RecordingPresenter();
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        var shadowOutcome = SpontaneousSpeechIntegration.observe(SpontaneousSpeechGate.Mode.SHADOW, feat(TENSE), silentGate());
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, shadowOutcome.decision());
        assertEquals("carries the distilled hint for diagnostics only", SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE,
                shadowOutcome.embodiedHint());
        assertEquals(SpontaneousSpeechGate.Mode.SHADOW, shadowOutcome.mode());
        assertFalse(SpontaneousEmbodiedBridge.deliver(engine, shadowOutcome, 1_000L, "動画", 1, false, false, 0, false));

        var legacyOutcome = SpontaneousSpeechIntegration.observe(SpontaneousSpeechGate.Mode.LEGACY, feat(TENSE), silentGate());
        assertFalse(SpontaneousEmbodiedBridge.deliver(engine, legacyOutcome, 2_000L, "動画", 1, false, false, 0, false));

        var speakOutcome = SpontaneousSpeechGate.inferDistilled(feat(PAYOFF));
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, speakOutcome.decision());
        assertFalse(SpontaneousEmbodiedBridge.deliver(engine, speakOutcome, 3_000L, "動画", 1, false, false, 0, false));

        var ignoreOutcome = SpontaneousSpeechGate.inferDistilled(feat(QUIET));
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, ignoreOutcome.decision());
        assertFalse(SpontaneousEmbodiedBridge.deliver(engine, ignoreOutcome, 4_000L, "動画", 1, false, false, 0, false));

        for (var hint : List.of(SpontaneousSpeechGate.EmbodiedHint.NONE, SpontaneousSpeechGate.EmbodiedHint.COOLDOWN_PRESENCE)) {
            var unmapped = new SpontaneousSpeechGate.Outcome(SpontaneousSpeechGate.Decision.SILENT_EMBODIED,
                    new float[]{0f, 1f, 0f}, "test", hint, SpontaneousSpeechGate.Mode.DISTILLED, false);
            assertFalse(SpontaneousEmbodiedBridge.deliver(engine, unmapped, 5_000L, "動画", 1, false, false, 0, false));
        }
        assertFalse(SpontaneousEmbodiedBridge.deliver(null, speakOutcome, 6_000L, "動画", 1, false, false, 0, false));
        assertFalse(SpontaneousEmbodiedBridge.deliver(engine, null, 7_000L, "動画", 1, false, false, 0, false));
        assertEquals("rejected outcomes must not reach EmbodiedBody at all", 0, engine.stats().events);
        assertTrue(rec.animations.isEmpty());
        assertNull(engine.activeId());
    }

    // ---- DeepSeekContextBridge canonical JSON vs Ai.java deepseek-flash contract --------------------

    @Test public void canonicalJsonAndPrefixMatchAiDeepSeekFlashRequestContract() throws Exception {
        var payoff = SpontaneousSpeechGate.inferDistilled(feat(PAYOFF));
        var salient = SpontaneousSpeechGate.inferDistilled(feat(new float[]{
                0.90f, 0.8f, 0.85f, 1f, 0.05f, 0.85f, 0.85f, 0.85f, 0.65f, 0f, 0f, 0f,
                0f, 0.05f, 0f, 1f, 0f, 0.95f, 0.1f, 1f, 0f, 0.95f}));
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, payoff.decision());
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, salient.decision());
        var deliberate = DeepSeekContextBridge.buildPlan(payoff, new DeepSeekContextBridge.SceneContext(
                "動画", "第1話の鍵が再登場 認証コード: 839201 電話090-1234-5678", "surprise", 0.85f,
                "第1話の伏線回収候補", List.of("1話で鍵を拾っていた", "カード 4532-1234-5678-9012 user@example.com", "3件目は切り捨て")));
        var fast = DeepSeekContextBridge.buildPlan(salient, new DeepSeekContextBridge.SceneContext(
                "ゲーム", "ボス撃破で勝利画面", "joy", 0.9f, "", List.of("前回は惜敗")));
        assertEquals(DeepSeekContextBridge.Route.DELIBERATE, deliberate.route());
        assertEquals(DeepSeekContextBridge.Route.FAST, fast.route());

        for (var plan : List.of(deliberate, fast)) {
            JSONObject request = DeepSeekProtocol.request("deepseek-flash", plan.systemPrompt(),
                    plan.canonicalUserJson(), "", false, false);
            assertEquals("deepseek-flash", request.getString("model"));
            assertEquals("disabled", request.getJSONObject("thinking").getString("type"));
            assertEquals("json_object", request.getJSONObject("response_format").getString("type"));
            JSONArray messages = request.getJSONArray("messages");
            assertEquals(2, messages.length());
            assertEquals("system", messages.getJSONObject(0).getString("role"));
            assertEquals(DeepSeekContextBridge.STABLE_SYSTEM_PREFIX, messages.getJSONObject(0).getString("content"));
            assertEquals(plan.systemPrompt(), messages.getJSONObject(0).getString("content"));
            assertEquals("user", messages.getJSONObject(1).getString("role"));
            assertEquals(plan.canonicalUserJson(), messages.getJSONObject(1).getString("content"));
            assertEquals(550, request.getInt("max_tokens"));
            assertTrue(plan.maxOutputTokens() > 0 && plan.maxOutputTokens() <= 550);
        }
        assertEquals(40_000, deliberate.readTimeoutMs());
        assertEquals(20_000, fast.readTimeoutMs());
        assertTrue(DeepSeekProtocol.deliberate("chat", "じっくり考えて答えを出して"));
        assertFalse(DeepSeekProtocol.deliberate("observe", "じっくり考えて答えを出して"));
        assertFalse(DeepSeekProtocol.deliberate("chat", "こんにちは"));

        JSONObject reqA = DeepSeekProtocol.request("deepseek-flash", deliberate.systemPrompt(), deliberate.canonicalUserJson(), "", false, false);
        JSONObject reqB = DeepSeekProtocol.request("deepseek-flash", fast.systemPrompt(), fast.canonicalUserJson(), "", false, false);
        assertEquals(reqA.getJSONArray("messages").getJSONObject(0).toString(),
                reqB.getJSONArray("messages").getJSONObject(0).toString());
        assertNotEquals(reqA.getJSONArray("messages").getJSONObject(1).toString(),
                reqB.getJSONArray("messages").getJSONObject(1).toString());

        for (var plan : List.of(deliberate, fast)) {
            String json = plan.canonicalUserJson();
            assertFalse(json.contains("\n") || json.contains("\r"));
            assertTrue(json.length() <= 420);
            assertFalse(json.contains("839201"));
            assertFalse(json.contains("090-1234-5678"));
            assertFalse(json.contains("4532-1234-5678-9012"));
            assertFalse(json.contains("user@example.com"));
            assertFalse(json.contains("3件目は切り捨て"));
            JSONObject parsed = new JSONObject(json);
            assertEquals(plan.route().name(), parsed.getString("mode"));
        }
        assertTrue(deliberate.canonicalUserJson().contains("[REDACTED"));
    }
}
