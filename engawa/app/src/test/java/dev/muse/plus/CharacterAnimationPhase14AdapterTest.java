package dev.muse.plus;

import dev.engawa.anim.Action53Bridge;
import dev.engawa.anim.CharacterRigState;
import dev.engawa.policy.SpontaneousSpeechGate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase G regression tests: independent adapter against Phase 14 modules, flags, lifecycle and lipsync. */
public class CharacterAnimationPhase14AdapterTest {
    private static final long T = 1_800_000_000_000L;
    private static final float[] TENSE = {
            0.88f, 0.6f, 0.85f, 1f, 0.65f, 0.85f, 0.92f, 0.8f, 0.45f, 0f, 0f, 0f,
            0f, 0.92f, 1f, 0f, 0f, 0.9f, 0.1f, 1f, 0f, 0.9f};

    private static final class RecordingPresenter implements EmbodiedBody.Presenter {
        final List<String> animations = new ArrayList<>();
        @Override public boolean present(String animation, String evidenceId, long atMs, float strength, boolean interrupting) {
            animations.add(animation);
            return true;
        }
        @Override public void cancel() {}
    }

    private static RuntimeBudget.Outputs outputs(RuntimeBudget.Tier tier, boolean paused, int yamnet, String asr,
                                                 boolean capture, boolean conserve) {
        return new RuntimeBudget.Outputs(tier, paused, tier != RuntimeBudget.Tier.SEVERE, yamnet, asr,
                tier != RuntimeBudget.Tier.SEVERE, capture, conserve, "test-" + tier);
    }

    private static RuntimeBudget.Outputs full() { return outputs(RuntimeBudget.Tier.FULL, false, 1000, "all", true, false); }
    private static RuntimeBudget.Outputs light() { return outputs(RuntimeBudget.Tier.LIGHT, false, 2000, "all", true, true); }
    private static RuntimeBudget.Outputs moderate() { return outputs(RuntimeBudget.Tier.MODERATE, false, 2500, "priority", true, false); }
    private static RuntimeBudget.Outputs severe() { return outputs(RuntimeBudget.Tier.SEVERE, true, 0, "off", true, false); }

    private static SpontaneousSpeechGate.Features tenseFeatures() {
        return SpontaneousSpeechGate.Features.fromVector(TENSE);
    }

    private static OccAppraisal.Reading reading(double intensity, double valence, double arousal, double gap,
                                               boolean payoff, boolean hit, boolean miss, boolean correction) {
        return new OccAppraisal.Reading("e1", "neutral", "", Map.of(), intensity, valence, arousal, 0.9, gap, 0.0,
                payoff, hit, miss, correction, T);
    }

    private static void step(CharacterAnimationPhase14Adapter adapter, double seconds, double dt) {
        int n = (int) Math.ceil(seconds / dt);
        for (int i = 0; i < n; i++) adapter.step(dt);
    }

    @Test public void flagsResolveLegacyByDefaultAndRequireDebugAndMasterPreference() {
        assertEquals(CharacterAnimationFlags.Mode.LEGACY, CharacterAnimationFlags.resolve(false, true));
        assertEquals(CharacterAnimationFlags.Mode.LEGACY, CharacterAnimationFlags.resolve(true, false));
        assertEquals(CharacterAnimationFlags.Mode.LEGACY, CharacterAnimationFlags.resolve(false, false));
        assertEquals(CharacterAnimationFlags.Mode.V2, CharacterAnimationFlags.resolve(true, true));
        assertEquals(CharacterAnimationFlags.Mode.LEGACY, CharacterAnimationFlags.mode(null));
        assertFalse(CharacterAnimationFlags.layeredMotion(null));
        assertFalse(CharacterAnimationFlags.emotionDynamics(null));
        assertFalse(CharacterAnimationFlags.humor(null));
        assertNotEquals(CharacterAnimationFlags.PREF_V2, CharacterAnimationFlags.PREF_LAYERED);
        assertNotEquals(CharacterAnimationFlags.PREF_EMOTION_DYNAMICS, CharacterAnimationFlags.PREF_HUMOR);
    }

    @Test public void disabledAdapterIsInertLegacyFallback() {
        CharacterAnimationPhase14Adapter adapter = new CharacterAnimationPhase14Adapter(false, true, true, true);
        assertFalse(adapter.enabled());
        assertTrue(adapter.legacyFallback());
        assertEquals(CharacterAnimationPhase14Adapter.Lifecycle.STOPPED, adapter.lifecycle());
        assertFalse(adapter.onEmbodiedAction("nod", T, null));
        assertFalse(adapter.onHumorRoutine("exasperated_shake", 1.0, 1));
        assertFalse(adapter.step(0.016));
        assertEquals(0.0, adapter.rig().time, 0.0);
        assertEquals("idle", adapter.rig().emotion);
        assertFalse(adapter.applyOcc(reading(.9, .7, .8, .1, false, true, false, false), T));
        adapter.setLipSync(true, "talk_large", true, T);
        assertEquals(0.0, adapter.rig().talkLevel, 0.0);
        assertEquals(0, adapter.stats().actionsAccepted);
        assertEquals(1, adapter.stats().actionsRejected);
        assertFalse(adapter.triggerEmergency("surprise", 1.0, 0.5, 0.5));
    }

    @Test public void adapterAcceptsAll53LegacyIdsAndRejectsUnknownAndStopped() {
        CharacterAnimationPhase14Adapter adapter = new CharacterAnimationPhase14Adapter(true, true, true, true);
        int accepted = 0;
        for (String id : AutonomyPersona.ALL_ANIMATIONS) {
            assertTrue("all 53 legacy actions accepted: " + id, adapter.onEmbodiedAction(id, T + accepted, null));
            accepted++;
        }
        assertEquals(53, accepted);
        assertEquals(53, AutonomyPersona.ALL_ANIMATIONS.size());
        assertEquals(53, adapter.stats().actionsAccepted);
        assertFalse(adapter.onEmbodiedAction("not_an_action", T, null));
        assertFalse(adapter.onEmbodiedAction(null, T, null));
        // fourth definition (sad_extra) is also part of the 54 engine defs
        assertTrue(adapter.onEmbodiedAction("sad_extra", T, null));
        adapter.stop();
        assertFalse(adapter.onEmbodiedAction("nod", T, null));
        assertEquals(CharacterAnimationPhase14Adapter.Lifecycle.STOPPED, adapter.lifecycle());
        assertTrue(adapter.stats().actionsRejected >= 3);
    }

    @Test public void layeredFlagSelectsLayeredRigVersusPhase1ActionBridge() {
        CharacterAnimationPhase14Adapter layered = new CharacterAnimationPhase14Adapter(true, true, false, false);
        assertTrue(layered.layeredEnabled());
        assertTrue(layered.onEmbodiedAction("victory_comeback", T, 7));
        step(layered, 0.35, 1 / 60.0);
        assertEquals("victory_comeback", layered.rig().activeAction);
        assertEquals("rig", layered.rig().activeActionMode);
        assertTrue("layered rig action has envelope phase: " + layered.rig().actionPhase(),
                layered.rig().actionPhase().equals("hold") || layered.rig().actionPhase().equals("onset"));
        assertTrue("layered body moved", Math.abs(layered.rig().bodyBobY.value) > 1.0);

        CharacterAnimationPhase14Adapter bridge = new CharacterAnimationPhase14Adapter(true, false, false, false);
        assertFalse(bridge.layeredEnabled());
        assertTrue(bridge.onEmbodiedAction("victory_comeback", T, 7));
        step(bridge, 0.35, 1 / 60.0);
        assertEquals("victory_comeback", bridge.rig().activeAction);
        assertEquals("laugh_big", bridge.rig().emotion);
        assertEquals("baseline", bridge.rig().actionPhase());
        assertEquals(1, bridge.stats().legacyBridgeActions);
        assertTrue("bridge still moves body via direct targets", bridge.rig().bodyBobY.value < -1.0 || Math.abs(bridge.rig().bodyTilt.value) > 0.5);
    }

    @Test public void scheduledDistilledReactionUsesSchedulerBridgeAndEvidenceGate() {
        CharacterAnimationPhase14Adapter adapter = new CharacterAnimationPhase14Adapter(true, true, true, true);
        var features = tenseFeatures();
        var outcome = SpontaneousSpeechGate.inferDistilled(features);
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, outcome.decision());
        assertEquals(SpontaneousSpeechGate.Mode.DISTILLED, outcome.mode());
        var scheduler = new EmbodiedReactionScheduler();
        var scheduled = scheduler.offer(features, "動画", T);
        assertNotNull(scheduled);
        assertTrue(Action53Bridge.ACTIONS.containsKey(scheduled.clip()));
        BodyEvidenceGate gate = new BodyEvidenceGate();
        assertTrue("first scheduled reaction accepted", adapter.offerScheduledReaction(outcome, scheduled, gate, T));
        assertEquals(scheduled.clip(), adapter.rig().activeAction);
        assertEquals(1, adapter.stats().actionsAccepted);
        assertFalse("duplicate evidence within same bucket rejected",
                adapter.offerScheduledReaction(outcome, scheduled, gate, T + 500));
        assertEquals(1, adapter.stats().duplicates);
        var shadow = SpontaneousSpeechGate.evaluate(features, SpontaneousSpeechGate.Mode.SHADOW,
                SpontaneousSpeechGate.Decision.SPEAK);
        assertEquals(SpontaneousSpeechGate.Mode.SHADOW, shadow.mode());
        assertFalse("SHADOW outcome never reaches the rig",
                adapter.offerScheduledReaction(shadow, scheduled, gate, T + 4_000));
        var legacy = SpontaneousSpeechGate.evaluate(features, SpontaneousSpeechGate.Mode.LEGACY,
                SpontaneousSpeechGate.Decision.SILENT_EMBODIED);
        assertFalse("LEGACY outcome never reaches the rig",
                adapter.offerScheduledReaction(legacy, scheduled, gate, T + 8_000));
        assertFalse("null gate fails closed", adapter.offerScheduledReaction(outcome, scheduled, null, T + 12_000));
        var freshScheduler = new EmbodiedReactionScheduler();
        var later = freshScheduler.offer(features, "動画", T + 16_000);
        assertTrue("new bucket evidence accepted", adapter.offerScheduledReaction(outcome, later, gate, T + 16_000));
    }

    @Test public void syncEmbodiedBodyMirrorsActiveClipStartedThroughBridge() {
        CharacterAnimationPhase14Adapter adapter = new CharacterAnimationPhase14Adapter(true, true, true, true);
        RecordingPresenter rec = new RecordingPresenter();
        EmbodiedBody body = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        var outcome = SpontaneousSpeechGate.inferDistilled(tenseFeatures());
        assertTrue(SpontaneousEmbodiedBridge.deliver(body, outcome, T, "動画", 1, false, false, 0, false));
        assertNotNull(body.activeId());
        String active = body.activeId();
        adapter.syncEmbodiedBody(body, T + 50);
        assertEquals("mirrors EmbodiedBody active clip", active, adapter.rig().activeAction);
        assertEquals(active, adapter.lastEmbodiedAction());
        assertEquals(1, adapter.stats().actionsAccepted);
        adapter.syncEmbodiedBody(body, T + 100);
        assertEquals("same active clip does not re-trigger", 1, adapter.stats().actionsAccepted);
        assertEquals(active, adapter.rig().activeAction);
    }

    @Test public void occNumericInterfaceOnlyRunsWhenFlaggedAndLeavesReadingImmutable() {
        CharacterAnimationPhase14Adapter adapter = new CharacterAnimationPhase14Adapter(true, true, true, false);
        OccAppraisal.Reading reading = reading(0.8, 0.6, 0.5, 0.1, false, true, false, false);
        assertTrue(adapter.applyOcc(reading, T));
        assertEquals(1, adapter.stats().occUpdates);
        assertEquals("hit + positive valence maps to joy_big style excited", "excited", adapter.rig().emotion);
        assertFalse(adapter.rig().manualEmotion);
        assertEquals("reading unchanged", 0.8, reading.intensity, 0.0);
        assertEquals("reading unchanged valence", 0.6, reading.valence, 0.0);
        step(adapter, 0.5, 1 / 60.0);
        assertEquals("onset/peak/sustain phase active", "excited", adapter.rig().emotion);
        assertTrue(adapter.rig().emotionPhase().matches("onset|peak|sustain|release"));
        // feature off: no change
        CharacterAnimationPhase14Adapter noEmotion = new CharacterAnimationPhase14Adapter(true, true, false, true);
        assertFalse(noEmotion.applyOcc(reading, T));
        assertEquals("idle", noEmotion.rig().emotion);
        assertEquals(0, noEmotion.stats().occUpdates);
        // paused adapter rejects OCC
        adapter.applyRuntimeBudget(severe(), true, false, true);
        assertFalse(adapter.applyOcc(reading, T));
    }

    @Test public void lipsyncBridgeProtectsMouthAndHonorsDisableFlag() {
        CharacterAnimationPhase14Adapter adapter = new CharacterAnimationPhase14Adapter(true, true, true, true);
        adapter.setLipSync(true, "talk_large", true, T);
        assertEquals(0.9, adapter.rig().talkLevel, 1e-9);
        assertEquals(1, adapter.stats().lipsyncFrames);
        step(adapter, 0.4, 1 / 60.0);
        assertTrue("speaking mouth opened: " + adapter.rig().mouthOpenEffective, adapter.rig().mouthOpenEffective >= 8.0);
        assertTrue(adapter.rig().lipsyncProtected());

        // emotion change and emergency while speaking keep mouth open
        assertTrue(adapter.applyOcc(reading(0.9, -0.7, 0.8, 0.1, false, false, false, false), T));
        assertTrue(adapter.triggerEmergency("surprise", 1.0, 0.5, 0.5));
        adapter.setLipSync(true, "talk_small", true, T);
        step(adapter, 0.3, 1 / 60.0);
        assertTrue("mouth protected through emotion + emergency: " + adapter.rig().mouthOpenEffective,
                adapter.rig().mouthOpenEffective >= 6.0);
        assertTrue(adapter.rig().lipsyncProtected());

        // user disables lipsync flag: speech input ignored, mouth closes
        adapter.setLipSync(true, "talk_large", false, T);
        assertEquals(0.0, adapter.rig().talkLevel, 0.0);
        step(adapter, 2.2, 1 / 60.0);
        assertFalse(adapter.rig().speaking);
        assertTrue("mouth closes when lipsync disabled: " + adapter.rig().mouthOpenEffective, adapter.rig().mouthOpenEffective < 3.0);
        assertEquals(2, adapter.stats().lipsyncFrames);
    }

    @Test public void runtimeBudgetLifecycleCoversLowPowerThermalBackgroundScreenOffResumeAndStop() {
        CharacterAnimationPhase14Adapter adapter = new CharacterAnimationPhase14Adapter(true, true, true, true);
        assertEquals(CharacterAnimationPhase14Adapter.Lifecycle.ACTIVE, adapter.lifecycle());
        adapter.applyRuntimeBudget(full(), true, false, true);
        assertEquals(CharacterAnimationPhase14Adapter.Lifecycle.ACTIVE, adapter.lifecycle());
        assertTrue(adapter.step(0.1));
        double t = adapter.rig().time;
        assertTrue("step advances rig time (dt capped at 0.05): " + t, t >= 0.049);

        adapter.applyRuntimeBudget(light(), true, false, true);
        assertEquals(CharacterAnimationPhase14Adapter.Lifecycle.LOW_POWER, adapter.lifecycle());
        assertTrue(adapter.rig().lowPower);
        assertTrue(adapter.step(0.1));
        adapter.applyRuntimeBudget(moderate(), true, false, true);
        assertEquals(CharacterAnimationPhase14Adapter.Lifecycle.LOW_POWER, adapter.lifecycle());
        assertTrue(adapter.rig().lowPower);

        adapter.applyRuntimeBudget(severe(), true, false, true);
        assertEquals(CharacterAnimationPhase14Adapter.Lifecycle.PAUSED, adapter.lifecycle());
        assertTrue(adapter.rig().paused);
        double pausedAt = adapter.rig().time;
        assertFalse("paused step is inert", adapter.step(1.0));
        assertEquals(pausedAt, adapter.rig().time, 0.0);
        assertFalse("paused adapter rejects actions", adapter.onEmbodiedAction("nod", T, null));
        assertTrue(adapter.stats().pauses >= 1);

        // resume to FULL returns to ACTIVE and clears low-power/paused
        adapter.applyRuntimeBudget(full(), true, false, true);
        assertEquals(CharacterAnimationPhase14Adapter.Lifecycle.ACTIVE, adapter.lifecycle());
        assertFalse(adapter.rig().paused);
        assertFalse(adapter.rig().lowPower);
        assertTrue(adapter.stats().resumes >= 1);
        assertTrue(adapter.step(0.1));

        // background and non-interactive/screen-off pause
        adapter.applyRuntimeBudget(full(), true, true, true);
        assertEquals(CharacterAnimationPhase14Adapter.Lifecycle.PAUSED, adapter.lifecycle());
        adapter.applyRuntimeBudget(full(), false, false, true);
        assertEquals(CharacterAnimationPhase14Adapter.Lifecycle.PAUSED, adapter.lifecycle());
        adapter.applyRuntimeBudget(full(), true, false, true);
        assertEquals(CharacterAnimationPhase14Adapter.Lifecycle.ACTIVE, adapter.lifecycle());

        // consent withdrawal stops everything; resetSession starts a fresh session
        adapter.applyRuntimeBudget(full(), true, false, false);
        assertEquals(CharacterAnimationPhase14Adapter.Lifecycle.STOPPED, adapter.lifecycle());
        assertFalse(adapter.step(0.1));
        assertFalse(adapter.onEmbodiedAction("nod", T, null));
        assertTrue(adapter.stats().stops >= 1);
        adapter.resetSession();
        assertEquals(CharacterAnimationPhase14Adapter.Lifecycle.ACTIVE, adapter.lifecycle());
        assertEquals(0.0, adapter.rig().time, 0.0);
        assertTrue(adapter.step(0.1));
    }

    @Test public void humorRoutineAdapterRequiresHumorFlagAndEmergencyCancelsRoutine() {
        CharacterAnimationPhase14Adapter off = new CharacterAnimationPhase14Adapter(true, true, true, false);
        assertFalse(off.onHumorRoutine("inside_joke_smile", 0.7, 1));
        assertEquals("", off.rig().currentRoutineId());
        CharacterAnimationPhase14Adapter on = new CharacterAnimationPhase14Adapter(true, true, true, true);
        assertTrue(on.onHumorRoutine("inside_joke_smile", 0.7, 1));
        assertEquals("inside_joke_smile", on.rig().currentRoutineId());
        assertEquals(1, on.stats().routines);
        assertFalse(on.onHumorRoutine("unknown_routine", 1.0, 1));
        assertTrue(on.triggerEmergency("surprise", 1.0, 0.4, 0.4));
        assertEquals(1, on.stats().emergencies);
        assertEquals("", on.rig().currentRoutineId());
        assertTrue(on.rig().emergencyActive());
        on.applyRuntimeBudget(full(), true, false, false);
        assertFalse("stopped adapter rejects routines", on.onHumorRoutine("inside_joke_smile", 0.7, 1));
        assertFalse("stopped adapter rejects emergency", on.triggerEmergency("surprise", 1, .5, .5));
    }
}
