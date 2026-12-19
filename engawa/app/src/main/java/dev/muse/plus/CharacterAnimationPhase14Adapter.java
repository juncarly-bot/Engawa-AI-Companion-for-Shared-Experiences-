package dev.muse.plus;

import dev.engawa.anim.Action53Bridge;
import dev.engawa.anim.CharacterRigState;
import dev.engawa.anim.HumorRoutines;
import dev.engawa.policy.SpontaneousSpeechGate;

/**
 * Phase G independent adapter connecting the Phase 2 character animation rig to existing Phase 14 modules:
 * EmbodiedBody, EmbodiedReactionScheduler, BodyEvidenceGate, SpontaneousEmbodiedBridge, RuntimeBudget,
 * OccAppraisal (numeric emotion interface), existing lipsync (Voice.mouth talk_small/talk_large) and the 53
 * animation IDs. Default OFF / debug-gated; does not modify MuseOverlay, WebpMascot or CharacterPack, so the
 * shipped renderer stays in place and rollback is simply LEGACY (master pref off).
 *
 * <p>All methods validate IDs and lifecycle state; unknown IDs, duplicate evidence, non-DISTILLED outcomes,
 * paused/stopped sessions and off-flag calls are rejected without changing the rig.</p>
 */
final class CharacterAnimationPhase14Adapter {
    enum Lifecycle { ACTIVE, LOW_POWER, PAUSED, STOPPED }

    static final class Stats {
        int actionsAccepted, actionsRejected, duplicates, routines, emergencies, occUpdates, lipsyncFrames,
                pauses, resumes, stops, legacyBridgeActions;

        Stats copy() {
            Stats s = new Stats();
            s.actionsAccepted = actionsAccepted; s.actionsRejected = actionsRejected; s.duplicates = duplicates;
            s.routines = routines; s.emergencies = emergencies; s.occUpdates = occUpdates;
            s.lipsyncFrames = lipsyncFrames; s.pauses = pauses; s.resumes = resumes; s.stops = stops;
            s.legacyBridgeActions = legacyBridgeActions;
            return s;
        }
    }

    private final boolean enabled;
    private final boolean layeredEnabled;
    private final boolean emotionEnabled;
    private final boolean humorEnabled;
    private final CharacterRigState rig = new CharacterRigState();
    private final Stats stats = new Stats();
    private Lifecycle lifecycle = Lifecycle.ACTIVE;
    private String lastEmbodiedAction = "";

    CharacterAnimationPhase14Adapter(boolean enabled, boolean layeredEnabled, boolean emotionEnabled, boolean humorEnabled) {
        this.enabled = enabled;
        this.layeredEnabled = layeredEnabled;
        this.emotionEnabled = emotionEnabled;
        this.humorEnabled = humorEnabled;
        if (!enabled) lifecycle = Lifecycle.STOPPED; // legacy fallback: adapter is inert
    }

    static CharacterAnimationPhase14Adapter forStore(Store store) {
        CharacterAnimationFlags.Mode m = CharacterAnimationFlags.mode(store);
        return new CharacterAnimationPhase14Adapter(m == CharacterAnimationFlags.Mode.V2,
                CharacterAnimationFlags.layeredMotion(store), CharacterAnimationFlags.emotionDynamics(store),
                CharacterAnimationFlags.humor(store));
    }

    boolean enabled() { return enabled; }
    boolean legacyFallback() { return !enabled; }
    boolean layeredEnabled() { return layeredEnabled; }
    boolean emotionEnabled() { return emotionEnabled; }
    boolean humorEnabled() { return humorEnabled; }
    CharacterRigState rig() { return rig; }
    Lifecycle lifecycle() { return lifecycle; }
    Stats stats() { return stats.copy(); }
    String lastEmbodiedAction() { return lastEmbodiedAction; }

    private boolean acceptsNewMotion() { return enabled && (lifecycle == Lifecycle.ACTIVE || lifecycle == Lifecycle.LOW_POWER); }

    /** Plays one of the 54 action definitions (53 unique IDs) either through the layered rig or the Phase 1 bridge. */
    boolean onEmbodiedAction(String actionId, long nowMs, Integer variation) {
        if (!acceptsNewMotion() || actionId == null || !Action53Bridge.ACTIONS.containsKey(actionId)) {
            stats.actionsRejected++;
            return false;
        }
        if (layeredEnabled) {
            var def = rig.triggerAction53(actionId, variation);
            if (def == null) { stats.actionsRejected++; return false; }
        } else {
            var def = Action53Bridge.apply(actionId, rig);
            if (def == null) { stats.actionsRejected++; return false; }
            rig.activeAction = def.id();
            rig.activeActionMode = def.mode() == Action53Bridge.Mode.RIG_CONTINUOUS ? "rig" : "passthrough_fallback";
            stats.legacyBridgeActions++;
        }
        stats.actionsAccepted++;
        return true;
    }

    /** Observes the actual EmbodiedBody active clip and mirrors newly started clips into the rig. */
    void syncEmbodiedBody(EmbodiedBody body, long nowMs) {
        if (!enabled || body == null || lifecycle == Lifecycle.STOPPED) return;
        var snap = body.snapshot(nowMs);
        String id = snap.activeId();
        if (id != null && !id.isEmpty() && !id.equals(lastEmbodiedAction)) {
            if (onEmbodiedAction(id, nowMs, null)) lastEmbodiedAction = id;
        }
    }

    /**
     * Accepts a Phase 14 DISTILLED SILENT_EMBODIED scheduled clip only if the shared BodyEvidenceGate has not seen
     * the opaque evidence ID, then marks/commits it and starts the matching action.
     */
    boolean offerScheduledReaction(SpontaneousSpeechGate.Outcome outcome, EmbodiedReactionScheduler.Scheduled scheduled,
                                    BodyEvidenceGate gate, long nowMs) {
        if (!acceptsNewMotion() || outcome == null || scheduled == null || gate == null) {
            stats.actionsRejected++;
            return false;
        }
        if (outcome.mode() != SpontaneousSpeechGate.Mode.DISTILLED || !outcome.shouldEmbodySilently()) {
            stats.actionsRejected++;
            return false;
        }
        String clip = scheduled.clip();
        if (clip == null || !Action53Bridge.ACTIONS.containsKey(clip)) {
            stats.actionsRejected++;
            return false;
        }
        String evidenceId = SpontaneousEmbodiedBridge.evidenceId(scheduled.hint(), nowMs);
        if (gate.contains(nowMs, evidenceId)) {
            stats.duplicates++;
            return false;
        }
        gate.markAttempt(nowMs, evidenceId);
        if (!onEmbodiedAction(clip, nowMs, null)) return false;
        gate.commit(nowMs, evidenceId);
        return true;
    }

    /** Numeric OCC interface: reads OccAppraisal numbers only (never mutates the reading) and starts an episode. */
    boolean applyOcc(OccAppraisal.Reading reading, long nowMs) {
        if (!acceptsNewMotion() || !emotionEnabled || reading == null) return false;
        var spec = rig.triggerEmotionFromOcc(reading.intensity, reading.valence, reading.arousal,
                Math.abs(reading.expectationGap), reading.foreshadowPayoff, reading.predictionHit,
                reading.predictionMiss, reading.correction);
        if (spec == null) return false;
        stats.occUpdates++;
        return true;
    }

    /**
     * Existing lipsync bridge: Voice/ItakoVoice emit talk_small / talk_large (or "" when silent). When lipsync is
     * disabled by user flag, speech mouth is cleared. The rig protects mouth openness during speech.
     */
    void setLipSync(boolean speaking, String mouthAsset, boolean lipSyncEnabled, long nowMs) {
        if (!enabled || lifecycle == Lifecycle.STOPPED || lifecycle == Lifecycle.PAUSED) {
            rig.setTalkLevel(0);
            return;
        }
        if (!speaking || !lipSyncEnabled || mouthAsset == null || mouthAsset.isBlank()) {
            rig.setTalkLevel(0);
            return;
        }
        double level = switch (mouthAsset) {
            case "talk_large" -> 0.9;
            case "talk_small" -> 0.55;
            default -> 0.75;
        };
        rig.setTalkLevel(level);
        stats.lipsyncFrames++;
    }

    boolean onHumorRoutine(String routineId, double amplitude, Integer variation) {
        if (!acceptsNewMotion() || !humorEnabled || !HumorRoutines.known(routineId)) return false;
        var routine = rig.playHumorRoutine(routineId, amplitude, variation);
        if (routine == null) return false;
        stats.routines++;
        return true;
    }

    boolean triggerEmergency(String style, double power, double durationSec, double recoverySec) {
        if (!acceptsNewMotion()) return false;
        rig.triggerEmergency(style, power, durationSec, recoverySec);
        stats.emergencies++;
        return true;
    }

    /** Applies RuntimeBudget outputs + visibility/background/consent state to the rig lifecycle. */
    void applyRuntimeBudget(RuntimeBudget.Outputs outputs, boolean interactive, boolean background, boolean consent) {
        if (!enabled) { stats.stops++; lifecycle = Lifecycle.STOPPED; return; }
        if (!consent) {
            stop();
            return;
        }
        Lifecycle prev = lifecycle;
        if (outputs == null || background || !interactive || outputs.observationPaused()
                || outputs.tier() == RuntimeBudget.Tier.SEVERE) {
            lifecycle = Lifecycle.PAUSED;
            rig.setPaused(true);
            rig.setTalkLevel(0);
            if (prev != Lifecycle.PAUSED) stats.pauses++;
            return;
        }
        boolean low = outputs.tier() == RuntimeBudget.Tier.LIGHT || outputs.tier() == RuntimeBudget.Tier.MODERATE
                || outputs.conserveBattery();
        rig.setPaused(false);
        if (low) {
            lifecycle = Lifecycle.LOW_POWER;
            rig.setLowPower(true);
        } else {
            lifecycle = Lifecycle.ACTIVE;
            rig.setLowPower(false);
            if (prev == Lifecycle.PAUSED || prev == Lifecycle.LOW_POWER) stats.resumes++;
        }
    }

    /** Explicit service stop / consent withdrawal / wipe: clear all pending motion and stop. */
    void stop() {
        if (!enabled) return;
        if (lifecycle != Lifecycle.STOPPED) stats.stops++;
        lifecycle = Lifecycle.STOPPED;
        rig.stop();
        lastEmbodiedAction = "";
    }

    /** Restart after stop (new session); resets rig state, counters of motion state remain diagnostic. */
    void resetSession() {
        if (!enabled) return;
        rig.resetAll();
        lifecycle = Lifecycle.ACTIVE;
        lastEmbodiedAction = "";
    }

    boolean step(double dtSec) {
        if (!acceptsNewMotion()) return false;
        rig.step(dtSec);
        return true;
    }
}
