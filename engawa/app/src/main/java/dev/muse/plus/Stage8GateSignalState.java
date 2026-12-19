package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Pure-Java stateful aggregator for Stage 8 gate signals (TTL, time windows, Gated Fusion,
 * generation reset) per STAGE8_ANDROID_INTEGRATION_SPEC.md §6.3/§6.6. No Android dependencies
 * (besides the package's existing pure records) so all timings are testable on the JVM.
 *
 * <p>Thread safety: all mutating and snapshot methods are synchronized; callers may read a fresh
 * immutable {@link Stage8GateSignals} snapshot. No text, image or audio is stored: ASR text is only
 * checked for blank/confidential status and immediately discarded.</p>
 */
final class Stage8GateSignalState {
    static final long VISUAL_WINDOW_MS = 1500L;
    static final long HGB8_WINDOW_MS = 2500L;
    static final long LEGACY_SCENE_TTL_MS = 1500L;
    static final long AUDIO_HIT_WINDOW_MS = 2500L;
    static final long AUDIO_EVIDENCE_TTL_MS = 5000L;
    static final long ASR_DIALOGUE_HOLD_MS = 3500L;
    static final float AUDIO_TAU = 0.20f;
    static final long MIN = Long.MIN_VALUE / 4;

    // The six SALIENT_AUDIO categories (matches AutonomyPerception.SALIENT_AUDIO).
    static final Set<String> SALIENT_AUDIO = Set.of("歓声", "拍手", "警報音", "爆発音", "笑い声", "泣き声");

    private record Sample(long atMs, float value) {}
    private record AudioHit(String category, long atMs, float score) {}

    private long generation = 0L;
    private final ArrayDeque<Sample> visual = new ArrayDeque<>();
    private final ArrayDeque<Sample> hgb8 = new ArrayDeque<>();
    private float legacyConfidence = 0f;
    private long legacyAtMs = MIN;
    private long lastYamnetEvalAt = MIN;
    private final List<AudioHit> recentHits = new ArrayList<>();
    private long lastAudioEvidenceAt = MIN;
    private boolean asrDialogueUsable = false;
    private long asrDialogueStart = MIN;
    private long asrDialogueEnd = MIN;
    private long asrDialogueAt = MIN;

    synchronized long generation() { return generation; }

    /** Clear all windows, TTLs and evidence; invalidates in-flight results from older generations. */
    synchronized long reset() {
        generation++;
        visual.clear();
        hgb8.clear();
        legacyConfidence = 0f;
        legacyAtMs = MIN;
        lastYamnetEvalAt = MIN;
        recentHits.clear();
        lastAudioEvidenceAt = MIN;
        asrDialogueUsable = false;
        asrDialogueStart = asrDialogueEnd = asrDialogueAt = MIN;
        return generation;
    }

    synchronized void acceptVisual(float prob, long atMs) { acceptVisual(prob, atMs, generation); }

    synchronized void acceptVisual(float prob, long atMs, long gen) {
        if (gen != generation) return;
        float v = clamp01(prob);
        if (atMs < 0) return;
        prune(visual, atMs, VISUAL_WINDOW_MS);
        visual.addLast(new Sample(atMs, v));
    }

    synchronized void acceptHgb8(float prob, long atMs) { acceptHgb8(prob, atMs, generation); }

    synchronized void acceptHgb8(float prob, long atMs, long gen) {
        if (gen != generation) return;
        float v = clamp01(prob);
        if (atMs < 0) return;
        prune(hgb8, atMs, HGB8_WINDOW_MS);
        hgb8.addLast(new Sample(atMs, v));
    }

    synchronized void acceptLegacySceneCut(float confidence, long atMs) {
        float c = clamp01(confidence);
        legacyConfidence = c;
        legacyAtMs = atMs >= 0 ? atMs : MIN;
    }

    /** Accept one YAMNet evaluation batch. Only strong hits in the six SALIENT_AUDIO classes are kept. */
    synchronized void acceptYamnet(long evaluatedAtMs, List<AcousticEvents.Hit> hits) {
        if (evaluatedAtMs < 0) return;
        lastYamnetEvalAt = evaluatedAtMs;
        lastAudioEvidenceAt = Math.max(lastAudioEvidenceAt, evaluatedAtMs);
        // Keep the 2500 ms rolling hit history across batches (do not drop an older hit because the
        // latest batch happened to contain none); prune anything already outside the window.
        long cutoff = evaluatedAtMs - AUDIO_HIT_WINDOW_MS;
        recentHits.removeIf(h -> h.atMs() < cutoff);
        if (hits != null) {
            for (AcousticEvents.Hit h : hits) {
                if (h == null || h.category() == null || !SALIENT_AUDIO.contains(h.category())) continue;
                if (!h.strong()) continue;
                if (h.at() < cutoff) continue;
                float s = clamp01(h.score());
                if (s <= 0f) continue;
                recentHits.add(new AudioHit(h.category(), h.at(), s));
            }
        }
    }

    synchronized void recordVadEvidence(long atMs) {
        if (atMs >= 0) lastAudioEvidenceAt = Math.max(lastAudioEvidenceAt, atMs);
    }

    synchronized void recordAsrEvidence(long atMs) {
        if (atMs >= 0) lastAudioEvidenceAt = Math.max(lastAudioEvidenceAt, atMs);
    }

    /**
     * Record an ASR utterance span if and only if the text is non-blank and not confidential.
     * The text itself is never stored or logged (privacy UT-11).
     */
    synchronized void recordAsrDialogue(String text, long startMs, long endMs, long nowMs) {
        if (nowMs >= 0) lastAudioEvidenceAt = Math.max(lastAudioEvidenceAt, nowMs);
        if (text == null || text.isBlank() || Rules.confidential(text)) return;
        if (startMs < 0 || endMs < startMs) return;
        asrDialogueUsable = true;
        asrDialogueStart = startMs;
        asrDialogueEnd = endMs;
        asrDialogueAt = nowMs;
    }

    /** Convenience for callers that already performed non-blank/non-confidential classification. */
    synchronized void recordAsrDialogue(boolean usable, long startMs, long endMs, long nowMs) {
        if (nowMs >= 0) lastAudioEvidenceAt = Math.max(lastAudioEvidenceAt, nowMs);
        if (!usable || startMs < 0 || endMs < startMs) return;
        asrDialogueUsable = true;
        asrDialogueStart = startMs;
        asrDialogueEnd = endMs;
        asrDialogueAt = nowMs;
    }

    private void prune(ArrayDeque<Sample> q, long nowMs, long windowMs) {
        while (!q.isEmpty() && (q.peekFirst().atMs() > nowMs || nowMs - q.peekFirst().atMs() > windowMs)) {
            q.removeFirst();
        }
    }

    private float windowMax(ArrayDeque<Sample> q, long nowMs, long ttlMs) {
        prune(q, nowMs, ttlMs);
        float max = 0f;
        boolean any = false;
        for (Sample s : q) {
            if (s.atMs() <= nowMs && nowMs - s.atMs() <= ttlMs) {
                any = true;
                if (s.value() > max) max = s.value();
            }
        }
        return any ? max : 0f;
    }

    /**
     * Snapshot at nowMs under the given runtime budget/flags/privacy context.
     * SEVERE/observationPaused/completely unavailable privacy clears windows and returns all-zero signals.
     */
    synchronized Stage8GateSignals snapshot(long nowMs, RuntimeBudget.Outputs budget,
                                           boolean playbackRouteAlive, boolean privacySafe, boolean abstain,
                                           boolean dialogueHold, boolean optInCnn, boolean optInHgb8,
                                           String activity, boolean backpressure) {
        Stage8RuntimePolicy.Enablement en = Stage8RuntimePolicy.evaluate(
                budget, optInCnn, optInHgb8, activity, privacySafe, backpressure);
        if (!privacySafe || budget == null || budget.observationPaused()
                || budget.tier() == RuntimeBudget.Tier.SEVERE) {
            visual.clear();
            hgb8.clear();
            recentHits.clear();
            legacyAtMs = MIN;
            lastYamnetEvalAt = MIN;
            lastAudioEvidenceAt = MIN;
            asrDialogueUsable = false;
            return Stage8GateSignals.empty(nowMs);
        }
        boolean degraded = false;
        long latestCaptured = 0L;

        // visual event score: S8-CNN max in 1500 ms window
        float visualScore = 0f;
        String visualSource = Stage8GateSignals.SRC_NONE;
        if (en.cnnEnabled()) {
            prune(visual, nowMs, VISUAL_WINDOW_MS);
            if (!visual.isEmpty()) {
                visualScore = windowMax(visual, nowMs, VISUAL_WINDOW_MS);
                visualSource = Stage8GateSignals.SRC_VISUAL_CNN;
                latestCaptured = Math.max(latestCaptured, visual.peekLast().atMs());
            } else degraded = true;
        } else degraded = true;

        // scene transition: HGB8 (video/FULL only), else legacy SCENE_CUT fallback
        float sceneScore = 0f;
        String sceneSource = Stage8GateSignals.SRC_NONE;
        if (en.hgb8Enabled()) {
            prune(hgb8, nowMs, HGB8_WINDOW_MS);
            if (!hgb8.isEmpty()) {
                sceneScore = windowMax(hgb8, nowMs, HGB8_WINDOW_MS);
                sceneSource = Stage8GateSignals.SRC_SCENE_HGB8;
                latestCaptured = Math.max(latestCaptured, hgb8.peekLast().atMs());
            }
        }
        if (Stage8GateSignals.SRC_NONE.equals(sceneSource) && en.gateEvaluationAllowed()
                && legacyAtMs != MIN && nowMs >= legacyAtMs && nowMs - legacyAtMs <= LEGACY_SCENE_TTL_MS) {
            sceneScore = clamp01(legacyConfidence);
            sceneSource = Stage8GateSignals.SRC_SCENE_LEGACY;
            latestCaptured = Math.max(latestCaptured, legacyAtMs);
        }
        if (Stage8GateSignals.SRC_NONE.equals(sceneSource)) degraded = true;

        // audio evidence availability + gated audio cue/dialogue
        float audioAvailable = 0f;
        float audioCue = 0f;
        float mediaDialogue = 0f;
        String audioSource = Stage8GateSignals.SRC_NONE;
        if (en.audioEvidenceAllowed() && !abstain && playbackRouteAlive
                && lastAudioEvidenceAt != MIN && nowMs >= lastAudioEvidenceAt
                && nowMs - lastAudioEvidenceAt <= AUDIO_EVIDENCE_TTL_MS) {
            audioAvailable = 1f;
            // YAMNet cue only when YAMNet is enabled/fresh and normalized interval > 0
            long yamnetTtl = Math.max(3000L, 2L * Math.max(0, budget.yamnetIntervalMs()) + 975L);
            if (budget.yamnetIntervalMs() > 0 && lastYamnetEvalAt != MIN && nowMs >= lastYamnetEvalAt
                    && nowMs - lastYamnetEvalAt <= yamnetTtl) {
                audioSource = Stage8GateSignals.SRC_AUDIO_YAMNET;
                float raw = 0f;
                for (AudioHit h : recentHits) {
                    if (h.atMs() <= nowMs && nowMs - h.atMs() <= AUDIO_HIT_WINDOW_MS) raw = Math.max(raw, h.score());
                }
                audioCue = raw < AUDIO_TAU ? 0f : clamp01(raw);
            }
            // media dialogue: fresh usable ASR interval (0.90) else existing dialogue hold (0.85)
            boolean asr = asrDialogueUsable && nowMs >= asrDialogueStart && nowMs - asrDialogueEnd <= ASR_DIALOGUE_HOLD_MS;
            if (asr) mediaDialogue = 0.90f;
            else if (dialogueHold) mediaDialogue = 0.85f;
        }
        if (audioAvailable < 0.5f) {
            audioCue = 0f;
            mediaDialogue = 0f;
        }
        if (Stage8GateSignals.SRC_NONE.equals(audioSource) || audioAvailable < 0.5f) degraded = true;

        // capturedAtMs: latest capture evidence time not in the future; nowMs if none fresh
        long captured = latestCaptured > 0 ? Math.min(nowMs, latestCaptured) : nowMs;
        return new Stage8GateSignals(visualScore, sceneScore, audioCue, audioAvailable, mediaDialogue,
                visualSource, sceneSource, audioSource, captured, nowMs, degraded);
    }

    private static float clamp01(float v) {
        return Float.isFinite(v) ? Math.max(0f, Math.min(1f, v)) : 0f;
    }
}
