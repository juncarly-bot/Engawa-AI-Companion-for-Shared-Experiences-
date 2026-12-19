package dev.muse.plus;

import dev.engawa.policy.SpontaneousSpeechGate;

/**
 * Phase 13 connection from a distilled-gate {@link SpontaneousSpeechGate.EmbodiedHint} to the existing
 * {@link EmbodiedBody} catalog. Only shipped, already-existing animation ids are used; no assets are added,
 * no API is called and no screen/memory text is involved.
 *
 * <p>Inputs: a {@link SpontaneousSpeechGate.Outcome} produced by {@link SpontaneousSpeechGate#inferDistilled}
 * (mode {@code DISTILLED}) plus numeric position/thermal/power state. Outputs: one {@link EmbodiedBody.Event}
 * submitted to the existing engine; returns true only when the event was submitted. State: none besides the
 * caller-owned engine. Thread safety: delegates to EmbodiedBody (display thread only). Missing data: null
 * engine/outcome, non-DISTILLED (LEGACY/SHADOW diagnostic) outcomes, IGNORE/SPEAK decisions and unshipped hints
 * are rejected without side effects. Shutdown: nothing held; engine lifecycle belongs to MuseOverlay.</p>
 *
 * <p>The mapping is intentionally explicit and deterministic (all ids are in {@link EmbodiedBody#catalog()}
 * and {@code AutonomyPersona.ALL_ANIMATIONS}): ATTENTIVE_TENSE→tense, NOD_LISTENING→nod,
 * QUIET_EMPATHY→emotional_silence, SURPRISE_GLANCE→surprise. COOLDOWN_PRESENCE/NONE have no mapped clip so the
 * existing generic idle/attention paths remain responsible for them.</p>
 */
final class SpontaneousEmbodiedBridge {
    private SpontaneousEmbodiedBridge() {}

    /** Existing EmbodiedBody animation id for each silent hint; empty when no specific reaction is mapped. */
    static String animationFor(SpontaneousSpeechGate.EmbodiedHint hint) {
        if (hint == null) return "";
        return switch (hint) {
            case ATTENTIVE_TENSE -> "tense";
            case NOD_LISTENING -> "nod";
            case QUIET_EMPATHY -> "emotional_silence";
            case SURPRISE_GLANCE -> "surprise";
            default -> "";
        };
    }

    /** Event kind for EmbodiedBody arbitration; quiet presence uses a non-factual flash, never win/loss. */
    static String eventKindFor(SpontaneousSpeechGate.EmbodiedHint hint) {
        return animationFor(hint).isEmpty() ? "" : "flash";
    }

    /** Emotion label attached to the clip; inferred presence, never a factual outcome. */
    static String emotionFor(SpontaneousSpeechGate.EmbodiedHint hint) {
        if (hint == null) return "";
        return switch (hint) {
            case ATTENTIVE_TENSE -> "tense";
            case NOD_LISTENING -> "interest";
            case QUIET_EMPATHY -> "sad";
            case SURPRISE_GLANCE -> "surprise";
            default -> "";
        };
    }

    /** Opaque bounded evidence id; never contains screen, memory or user text. 4 s buckets throttle replays. */
    static String evidenceId(SpontaneousSpeechGate.EmbodiedHint hint, long atMs) {
        String h = hint == null ? "NONE" : hint.name();
        return "speech-gate:" + h + ":" + Math.max(0, atMs / 4000L);
    }

    /**
     * Delivers a DISTILLED {@code SILENT_EMBODIED} outcome to the existing EmbodiedBody engine. Returns false
     * for null/non-distilled outcomes (LEGACY/SHADOW outcomes are diagnostic only), non-silent decisions,
     * unmapped hints, unknown animation ids or an unavailable engine; never throws.
     */
    static boolean deliver(EmbodiedBody engine, SpontaneousSpeechGate.Outcome outcome, long atMs, String activity,
                           int side, boolean userSpeaking, boolean speaking, int thermal, boolean powerSave) {
        if (engine == null || outcome == null || outcome.mode() != SpontaneousSpeechGate.Mode.DISTILLED
                || !outcome.shouldEmbodySilently()) return false;
        SpontaneousSpeechGate.EmbodiedHint hint = outcome.embodiedHint();
        String semantic = animationFor(hint);
        if (semantic.isEmpty() || !EmbodiedBody.known(semantic)) return false;
        try {
            engine.event(new EmbodiedBody.Event(atMs, evidenceId(hint, atMs), eventKindFor(hint),
                    activity == null || activity.isBlank() ? "鑑賞" : activity, semantic, emotionFor(hint),
                    side, 0, thermal, userSpeaking, speaking, powerSave, false));
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /**
     * Phase 14 delivery of an already-scheduled reaction (natural-switching scheduler). Still rejects
     * non-DISTILLED outcomes, so LEGACY/SHADOW can never reach EmbodiedBody.
     */
    static boolean deliverScheduled(EmbodiedBody engine, SpontaneousSpeechGate.Outcome outcome,
                                    EmbodiedReactionScheduler.Scheduled scheduled, long atMs, String activity,
                                    int side, boolean userSpeaking, boolean speaking, int thermal, boolean powerSave) {
        if (engine == null || outcome == null || scheduled == null
                || outcome.mode() != SpontaneousSpeechGate.Mode.DISTILLED
                || !outcome.shouldEmbodySilently()) return false;
        String clip = scheduled.clip();
        if (clip == null || clip.isEmpty() || !EmbodiedBody.known(clip)) return false;
        try {
            engine.event(new EmbodiedBody.Event(atMs, evidenceId(scheduled.hint(), atMs), scheduled.kind(),
                    activity == null || activity.isBlank() ? "鑑賞" : activity, clip, scheduled.emotion(),
                    side, 0, thermal, userSpeaking, speaking, powerSave, false));
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /**
     * Phase 14 natural-switching path for a DISTILLED SILENT_EMBODIED outcome: asks the scheduler for the next
     * compatible existing clip (per-activity cooldown, rotation) and delivers it when accepted. Returns the
     * scheduled reaction or null. Never throws; non-DISTILLED/LEGACY/SHADOW outcomes never reach EmbodiedBody.
     */
    static EmbodiedReactionScheduler.Scheduled deliverNaturally(EmbodiedBody engine, SpontaneousSpeechGate.Outcome outcome,
                                                                SpontaneousSpeechGate.Features features,
                                                                EmbodiedReactionScheduler scheduler, long atMs,
                                                                String activity, int side, boolean userSpeaking,
                                                                boolean speaking, int thermal, boolean powerSave) {
        if (engine == null || outcome == null || features == null || scheduler == null
                || outcome.mode() != SpontaneousSpeechGate.Mode.DISTILLED || !outcome.shouldEmbodySilently()) {
            return null;
        }
        EmbodiedReactionScheduler.Scheduled scheduled = scheduler.offer(features, activity, atMs);
        if (scheduled == null) return null;
        return deliverScheduled(engine, outcome, scheduled, atMs, activity, side, userSpeaking, speaking,
                thermal, powerSave) ? scheduled : null;
    }
}
