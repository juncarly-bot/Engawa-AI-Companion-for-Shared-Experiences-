package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;

/**
 * Phase 9 item 8: distinguishes missing evidence from a fact. Unknown identity/speaker, unavailable screen/audio,
 * stale API replies, contradictory subtitles and unknown future developments are reported separately; observed,
 * inferred and user-stated information stay separated; guesses never become confirmed long-term memories; natural
 * expressions and body observation stay allowed while speech/fact assertions may be withheld. Pure Java.
 */
final class UncertaintyPolicy {
    enum Level { CERTAIN, UNCERTAIN, ABSTAIN }
    enum Truth { OBSERVED, INFERRED, USER_STATED, UNKNOWN }

    record Signals(boolean identityUnknown, boolean speakerUnknown, boolean screenUnavailable, boolean audioUnavailable,
                   boolean apiStale, boolean subtitleContradiction, boolean futureUnknown, boolean unverifiedModel,
                   boolean lowConfidence, boolean heuristicInference, Truth truth) {
        static Signals none(Truth truth) {
            return new Signals(false, false, false, false, false, false, false, false, false, false, truth);
        }
        Signals state(boolean id, boolean sp, boolean scr, boolean aud, boolean api, boolean sub, boolean fut,
                      boolean model, boolean low) {
            return new Signals(id, sp, scr, aud, api, sub, fut, model, low, heuristicInference, truth);
        }
        Signals withHeuristicInference() {
            return new Signals(identityUnknown, speakerUnknown, screenUnavailable, audioUnavailable, apiStale,
                    subtitleContradiction, futureUnknown, unverifiedModel, lowConfidence, true, truth);
        }
        Signals withScreenUnavailable() { return state(identityUnknown, speakerUnknown, true, audioUnavailable, apiStale, subtitleContradiction, futureUnknown, unverifiedModel, lowConfidence); }
        Signals withAudioUnavailable() { return state(identityUnknown, speakerUnknown, screenUnavailable, true, apiStale, subtitleContradiction, futureUnknown, unverifiedModel, lowConfidence); }
        Signals withIdentityUnknown() { return state(true, speakerUnknown, screenUnavailable, audioUnavailable, apiStale, subtitleContradiction, futureUnknown, unverifiedModel, lowConfidence); }
        Signals withSpeakerUnknown() { return state(identityUnknown, true, screenUnavailable, audioUnavailable, apiStale, subtitleContradiction, futureUnknown, unverifiedModel, lowConfidence); }
        Signals withSubtitleContradiction() { return state(identityUnknown, speakerUnknown, screenUnavailable, audioUnavailable, apiStale, true, futureUnknown, unverifiedModel, lowConfidence); }
        Signals withApiStale() { return state(identityUnknown, speakerUnknown, screenUnavailable, audioUnavailable, true, subtitleContradiction, futureUnknown, unverifiedModel, lowConfidence); }
        Signals withFutureUnknown() { return state(identityUnknown, speakerUnknown, screenUnavailable, audioUnavailable, apiStale, subtitleContradiction, true, unverifiedModel, lowConfidence); }
        Signals withUnverifiedModel() { return state(identityUnknown, speakerUnknown, screenUnavailable, audioUnavailable, apiStale, subtitleContradiction, futureUnknown, true, lowConfidence); }
        Signals withLowConfidence() { return state(identityUnknown, speakerUnknown, screenUnavailable, audioUnavailable, apiStale, subtitleContradiction, futureUnknown, unverifiedModel, true); }
    }

    record Assessment(Level level, boolean abstainSpeech, boolean allowBody, boolean allowExpression,
                      boolean allowFactAssertion, boolean allowMemoryWrite, boolean allowConfirmedMemory,
                      List<String> reasons) {
        boolean present() { return !reasons.isEmpty(); }
        String summary() {
            return level + " abstainSpeech=" + abstainSpeech + " body=" + allowBody + " expr=" + allowExpression
                    + " fact=" + allowFactAssertion + " memory=" + allowMemoryWrite + " confirmedMemory="
                    + allowConfirmedMemory + " reasons=" + String.join(",", reasons);
        }
    }
    static Assessment assess(Signals s) {
        if (s == null) s = Signals.none(Truth.UNKNOWN);
        List<String> reasons = new ArrayList<>();
        if (s.screenUnavailable()) reasons.add("screen_unavailable");
        if (s.audioUnavailable()) reasons.add("audio_unavailable");
        if (s.identityUnknown()) reasons.add("identity_unknown");
        if (s.speakerUnknown()) reasons.add("speaker_unknown");
        if (s.subtitleContradiction()) reasons.add("subtitle_contradiction");
        if (s.apiStale()) reasons.add("api_reply_stale");
        if (s.futureUnknown()) reasons.add("future_unknown");
        if (s.unverifiedModel()) reasons.add("unverified_model");
        if (s.lowConfidence()) reasons.add("low_confidence");
        if (s.heuristicInference()) reasons.add("heuristic_inference");
        boolean hard = s.screenUnavailable() || s.subtitleContradiction() || s.apiStale() || s.futureUnknown()
                || s.unverifiedModel();
        // F-010: rule-derived packet interpretations (eventType/outcome/emotion) are heuristic even when confidence is
        // high; they may never become confirmed memory on their own.
        boolean soft = s.audioUnavailable() || s.identityUnknown() || s.speakerUnknown() || s.lowConfidence()
                || s.heuristicInference();
        Level level = hard ? Level.ABSTAIN : soft ? Level.UNCERTAIN : Level.CERTAIN;
        boolean abstainSpeech = hard || s.identityUnknown() || s.speakerUnknown();
        boolean allowFact = !hard && !soft && (s.truth() == Truth.OBSERVED || s.truth() == Truth.USER_STATED);
        boolean allowMemory = !hard && !soft && s.truth() != Truth.UNKNOWN;
        boolean allowConfirmed = allowFact && s.truth() == Truth.OBSERVED;
        // A body/expression reaction is always allowed even when the situation itself is uncertain.
        return new Assessment(level, abstainSpeech, true, true, allowFact, allowMemory, allowConfirmed,
                List.copyOf(reasons));
    }

    static Signals fromPacket(PerceptionPacket.Packet packet, boolean screenAvailable, boolean audioAvailable,
                              boolean apiStale) {
        Truth truth = packet == null || packet.abstainDueToConflict() ? Truth.UNKNOWN
                : packet.confidence() >= .35 ? Truth.OBSERVED : Truth.INFERRED;
        Signals s = Signals.none(truth);
        if (!screenAvailable) s = s.withScreenUnavailable();
        if (!audioAvailable) s = s.withAudioUnavailable();
        if (apiStale) s = s.withApiStale();
        if (packet != null && packet.abstainDueToConflict()) s = s.withSubtitleContradiction();
        if (packet != null && packet.uncertainty() >= .75) s = s.withLowConfidence();
        // Every packet event/outcome/emotion is computed by on-device heuristics (OCR rules etc.). Its raw facts are
        // observations, but its interpretation must stay unconfirmed: allowConfirmedMemory() is blocked below.
        if (packet != null && !packet.abstainDueToConflict()) s = s.withHeuristicInference();
        return s;
    }

    /** True only for directly observed, non-contradictory, sufficiently confident facts. */
    static boolean mayStoreAsConfirmed(Signals s) { return assess(s).allowConfirmedMemory(); }
    static boolean mayStoreAsGuess(Signals s) { return assess(s).allowMemoryWrite(); }

    private UncertaintyPolicy() {}
}
