package dev.muse.plus;

import dev.engawa.policy.SpontaneousSpeechGate;
import java.util.List;
import java.util.Map;

/**
 * Phase 13 integration glue for the distilled spontaneous-speech policy
 * (feature/spontaneous-speech-policy-distillation). It is a strict, opt-in developer switch:
 *
 * <ul>
 *   <li>{@link SpontaneousSpeechGate.Mode#LEGACY} is the default and the only mode reachable in release builds.
 *       Nothing is inferred and no counters move; the existing {@link CompanionPolicy.Gate} is untouched.</li>
 *   <li>{@link SpontaneousSpeechGate.Mode#SHADOW} is reachable only from debug builds via the developer
 *       preference {@code spontaneousSpeechGateMode=shadow}. It evaluates the 627-parameter distilled gate for
 *       telemetry and increments only the numeric counters {@code shadowCalls}, {@code shadowAgree} and
 *       {@code shadowAvoidedApi}; the returned {@link SpontaneousSpeechGate.Outcome} and the existing gate are
 *       authoritative legacy decisions and must never feed the pipeline or {@link SpontaneousEmbodiedBridge}.</li>
 *   <li>{@code DISTILLED} is deliberately unreachable from preferences; an unknown or unsupported value fails
 *       closed to LEGACY.</li>
 * </ul>
 *
 * <p>Inputs: only on-device numeric situation, sensor-availability, budget/pacing, EmbodiedBody readiness and
 * (when the opt-in Phase 13 companion exists) decayed OCC appraisal values. No screen text, OCR text, memory
 * text, audio transcripts, package names or credentials are read or forwarded. Outputs: a telemetry outcome
 * only (in SHADOW); counters are static atomics in {@link SpontaneousSpeechGate}. State: the only state read is
 * the developer preference and the read-only {@link OccAppraisal#peek(long)} view; evaluation never mutates
 * situation, budget, companion, EmbodiedBody or the legacy gate. Thread safety: the preference read and the
 * counters are thread-safe; evaluation is stateless and allocation-bounded (no Android services). Missing
 * data: null situation/companion/mood degrade to zero-valued/clamped features; any evaluation error fails
 * closed to the legacy decision. Shutdown: nothing to release; counters reset via
 * {@link #setDeveloperMode(Store, SpontaneousSpeechGate.Mode)} or {@link SpontaneousSpeechGate#resetShadowCounters()}.
 * Costs: at most ~2.5 KB weights already loaded as constants, a 22x24x3 float/double forward pass on CPU, no
 * network or paid API calls.</p>
 */
final class SpontaneousSpeechIntegration {
    static final String PREF_MODE = "spontaneousSpeechGateMode";
    static final String LEGACY = "legacy", SHADOW = "shadow";

    private SpontaneousSpeechIntegration() {}

    /** Pure mode resolver (also used by JVM tests without Android). Release always fails closed to LEGACY. */
    static SpontaneousSpeechGate.Mode resolveMode(String raw, boolean debugBuild) {
        if (!debugBuild || raw == null) return SpontaneousSpeechGate.Mode.LEGACY;
        return SHADOW.equalsIgnoreCase(raw.strip()) ? SpontaneousSpeechGate.Mode.SHADOW
                : SpontaneousSpeechGate.Mode.LEGACY;
    }

    static SpontaneousSpeechGate.Mode mode(Store store) {
        if (store == null) return SpontaneousSpeechGate.Mode.LEGACY;
        String raw = null;
        try { raw = store.prefs.getString(PREF_MODE, LEGACY); } catch (RuntimeException ignored) {}
        return resolveMode(raw, BuildConfig.DEBUG);
    }

    /** Developer-only switch: debug builds may opt into SHADOW; release builds remain LEGACY. */
    static boolean setDeveloperMode(Store store, SpontaneousSpeechGate.Mode mode) {
        if (store == null || !BuildConfig.DEBUG) return false;
        SpontaneousSpeechGate.Mode next = mode == SpontaneousSpeechGate.Mode.SHADOW
                ? SpontaneousSpeechGate.Mode.SHADOW : SpontaneousSpeechGate.Mode.LEGACY;
        store.prefs.edit().putString(PREF_MODE, next == SpontaneousSpeechGate.Mode.SHADOW ? SHADOW : LEGACY).apply();
        SpontaneousSpeechGate.resetShadowCounters();
        return true;
    }

    /** Existing gate decision mapped to the distilled gate's three-way vocabulary. */
    static SpontaneousSpeechGate.Decision legacyDecision(CompanionPolicy.Gate gate) {
        if (gate == null) return SpontaneousSpeechGate.Decision.IGNORE;
        if (gate.consult()) return SpontaneousSpeechGate.Decision.SPEAK;
        if (gate.local() == CompanionPolicy.Action.EXPRESSION) return SpontaneousSpeechGate.Decision.SILENT_EMBODIED;
        return SpontaneousSpeechGate.Decision.IGNORE;
    }

    /** Read-only readiness input for the distilled gate's {@code embodied_ready} feature. */
    static boolean embodiedReady(boolean embodiedEnabled, EmbodiedBody engine) {
        if (!embodiedEnabled) return false;
        return engine == null || (!engine.isStopped() && !engine.isPaused() && !engine.isHot());
    }

    /**
     * Read-only feature mapping for shadow telemetry. Every numeric feature is clamped to [0,1].
     * OCC fields are zero when the opt-in Phase 13 companion is absent (never fabricated).
     *
     * <p>Mapping notes: {@code visual_event_score} = Situation.importance/100; {@code scene_transition} =
     * novelty/100 raised to 1 on a fresh scene/text/app event; {@code audio_available} = a fresh audio event or
     * an available playback/recognition/microphone sensor; {@code audio_cue_conf} = strongest fresh audio event
     * confidence; {@code recency_norm} = seconds since the last companion remark / 90 s (1.0 when none yet);
     * {@code utterance_load_10m} = recent utterances / 8; {@code evidence_duplicate} = 1 only when no fresh
     * meaningful event exists; {@code budget_ok} = 0.85 when budget is available and neither the quiet cache nor
     * the prefer-silent preference applies, else 0.05 (the safety guard treats &lt;0.15 as exhausted/quiet).</p>
     */
    static SpontaneousSpeechGate.Features features(ContextEngine.Situation s, boolean budgetAvailable,
                                                   boolean quietCached, boolean quietPreferred, boolean embodiedReady,
                                                   Mood mood, CognitiveCompanion companion, long nowMs) {
        float visual = 0f, transition = 0f, audioConf = 0f, audioAvailable = 0f;
        boolean meaningful = false;
        if (s != null) {
            visual = clamp01(s.importance() / 100f);
            transition = clamp01(s.novelty() / 100f);
            List<SceneEvent> fresh = s.fresh();
            if (fresh != null) {
                for (SceneEvent e : fresh) {
                    if (e == null) continue;
                    if (e.kind() != SceneEvent.Kind.STATIC && e.kind() != SceneEvent.Kind.USER_SPEECH
                            && e.kind() != SceneEvent.Kind.USER_CHAT) meaningful = true;
                    if (e.kind() == SceneEvent.Kind.SCENE_CHANGE || e.kind() == SceneEvent.Kind.TEXT_CHANGE
                            || e.kind() == SceneEvent.Kind.APP_ENTER) transition = 1f;
                    if (e.audio()) {
                        audioAvailable = 1f;
                        audioConf = Math.max(audioConf, clamp01(e.confidence() / 100f));
                    }
                }
            }
            Map<String, String> sensors = s.sensors();
            if (sensors != null && ("利用可".equals(sensors.get("再生音"))
                    || "利用可".equals(sensors.get("再生音の認識"))
                    || "利用可".equals(sensors.get("マイク")))) {
                audioAvailable = 1f;
            }
        }
        String activity = s == null || s.activity() == null ? "" : s.activity();
        float video = "動画".equals(activity) ? 1f : 0f;
        float game = "ゲーム".equals(activity) ? 1f : 0f;
        float reading = "読書".equals(activity) ? 1f : 0f;
        // No prior companion remark is an open window (1.0); otherwise the trainer's min(1, seconds/90).
        float recency = s == null || s.sinceUtterance() < 0 ? 1f : clamp01(s.sinceUtterance() / 90_000f);
        float load = s == null ? 0f : clamp01(s.recentUtterances() / 8f);

        OccAppraisal.Reading r = null;
        if (companion != null) {
            try { r = companion.appraisal().peek(nowMs); } catch (RuntimeException ignored) {}
        }
        float occIntensity = r == null ? 0f : clamp01(r.intensity);
        float occArousal = r == null ? (mood == null ? 0f : clamp01(mood.activation())) : clamp01(r.arousal);
        float occValenceAbs = r == null ? 0f : clamp01(Math.abs(r.valence));
        float expectationGap = r == null ? 0f : clamp01(Math.abs(r.expectationGap) / 2f);
        float foreshadowPayoff = r != null && r.foreshadowPayoff ? 1f : 0f;
        float predictionEvent = r != null && (r.predictionHit || r.predictionMiss) ? 1f : 0f;
        float truthCorrection = r != null && r.correction ? 1f : 0f;

        float budgetOk = budgetAvailable && !quietCached && !quietPreferred ? 0.85f : 0.05f;

        return new SpontaneousSpeechGate.Features(
                visual, transition, audioConf, audioAvailable,
                s != null && s.mediaDialogue() ? 1f : 0f,
                occIntensity, occArousal, occValenceAbs, expectationGap,
                foreshadowPayoff, predictionEvent, truthCorrection,
                s != null && s.userSpeaking() ? 1f : 0f,
                s != null && s.tense() ? 1f : 0f,
                video, game, reading, recency, load,
                embodiedReady ? 1f : 0f,
                meaningful ? 0f : 1f,
                budgetOk
        );
    }

    /**
     * Evaluates the gate in the requested mode without ever changing the supplied legacy gate.
     * In LEGACY it returns a diagnostic outcome carrying the legacy decision with no counters and no
     * inference; in SHADOW it increments only the numeric comparison counters. Never throws.
     */
    static SpontaneousSpeechGate.Outcome observe(SpontaneousSpeechGate.Mode mode, SpontaneousSpeechGate.Features features,
                                                 CompanionPolicy.Gate legacyGate) {
        SpontaneousSpeechGate.Mode m = mode == null ? SpontaneousSpeechGate.Mode.LEGACY : mode;
        SpontaneousSpeechGate.Decision legacy = legacyDecision(legacyGate);
        if (m == SpontaneousSpeechGate.Mode.LEGACY || features == null) {
            return new SpontaneousSpeechGate.Outcome(legacy, new float[]{0f, 0f, 0f}, "legacy_mode",
                    legacy == SpontaneousSpeechGate.Decision.SILENT_EMBODIED
                            ? SpontaneousSpeechGate.EmbodiedHint.COOLDOWN_PRESENCE : SpontaneousSpeechGate.EmbodiedHint.NONE,
                    SpontaneousSpeechGate.Mode.LEGACY, false);
        }
        try {
            return SpontaneousSpeechGate.evaluate(features, m, legacy);
        } catch (RuntimeException ignored) {
            // Fail closed: the caller's legacy gate is never derived from this diagnostic result.
            return new SpontaneousSpeechGate.Outcome(legacy, new float[]{0f, 0f, 0f}, "observe_failed",
                    SpontaneousSpeechGate.EmbodiedHint.NONE, m, false);
        }
    }

    /**
     * Production hook: reads the developer-only mode, derives read-only features only when SHADOW is active,
     * and records counters against the already-computed legacy gate. Returns a diagnostic outcome only.
     */
    static SpontaneousSpeechGate.Outcome observe(Store store, ContextEngine.Situation s,
                                                 CompanionPolicy.Gate legacyGate, boolean budgetAvailable,
                                                 boolean quietCached, boolean quietPreferred, boolean embodiedReady,
                                                 Mood mood, CognitiveCompanion companion, long nowMs) {
        SpontaneousSpeechGate.Mode m = mode(store);
        if (m == SpontaneousSpeechGate.Mode.LEGACY) return observe(m, null, legacyGate);
        SpontaneousSpeechGate.Features f = null;
        try {
            f = features(s, budgetAvailable, quietCached, quietPreferred, embodiedReady, mood, companion, nowMs);
        } catch (RuntimeException ignored) {}
        return observe(m, f, legacyGate);
    }

    /** Numbers only; safe for developer diagnostics. */
    static String shadowSummary() {
        return "calls=" + SpontaneousSpeechGate.shadowCalls()
                + " agree=" + SpontaneousSpeechGate.shadowAgree()
                + " avoidedApi=" + SpontaneousSpeechGate.shadowAvoidedApi();
    }

    private static float clamp01(float v) { return !Float.isFinite(v) ? 0f : Math.max(0f, Math.min(1f, v)); }
    private static float clamp01(double v) { return !Double.isFinite(v) ? 0f : (float) Math.max(0.0, Math.min(1.0, v)); }
}
