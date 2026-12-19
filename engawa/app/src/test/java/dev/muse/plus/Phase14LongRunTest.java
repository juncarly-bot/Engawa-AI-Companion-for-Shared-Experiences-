package dev.muse.plus;

import dev.engawa.policy.SpontaneousSpeechGate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 14 virtual 72-hour run (5 s steps, 51,840 iterations; the 24 h mark is the 17,280th step).
 * Drives Stage8GateSignalState (tier changes, opt-in, audio/ASR/VAD, conflict abstain, backpressure,
 * privacy loss, periodic reset), canonical feature mapping, SHADOW gate evaluation, and the embodied
 * reaction scheduler. Pure JVM / CPU only, no API, no Android framework calls.
 */
public class Phase14LongRunTest {
    private static final float[] TENSE = {
            0.88f, 0.6f, 0.85f, 1f, 0.65f, 0.85f, 0.92f, 0.8f, 0.45f, 0f, 0f, 0f,
            0f, 0.92f, 1f, 0f, 0f, 0.9f, 0.1f, 1f, 0f, 0.9f};
    private static final float[] PAYOFF = {
            0.25f, 0.2f, 0.15f, 1f, 0.05f, 0.80f, 0.55f, 0.75f, 0.85f, 1f, 0f, 0f,
            0f, 0.05f, 1f, 0f, 0f, 0.95f, 0.1f, 1f, 0f, 0.9f};
    private static final float[] MEDIA_DIALOGUE = {
            0.7f, 0.55f, 0.1f, 1f, 0.9f, 0.55f, 0.45f, 0.45f, 0.25f, 0f, 0f, 0f,
            0f, 0.15f, 1f, 0f, 0f, 0.8f, 0.1f, 1f, 0f, 0.85f};
    private static final float[] READING = {
            0.72f, 0.5f, 0f, 0f, 0f, 0.62f, 0.45f, 0.5f, 0.3f, 0f, 0f, 0f,
            0f, 0.2f, 0f, 0f, 1f, 0.5f, 0.1f, 1f, 0f, 0.85f};
    private static final float[] GAME_SURPRISE = {
            0.85f, 0.75f, 0.8f, 1f, 0.1f, 0.9f, 0.8f, 0.8f, 0.5f, 0f, 0f, 0f,
            0f, 0.1f, 0f, 1f, 0f, 0.9f, 0.1f, 1f, 0f, 0.85f};
    private static final float[] QUIET = {
            0.1f, 0.05f, 0.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 1f, 0f, 1f, 0f, 0.85f};
    private static final float[][] FIXED_CONTEXTS = {TENSE, PAYOFF, MEDIA_DIALOGUE, READING, GAME_SURPRISE, QUIET};

    private static RuntimeBudget.Outputs budget(int hour) {
        RuntimeBudget.Tier tier = switch ((hour / 6) % 4) {
            case 0 -> RuntimeBudget.Tier.FULL;
            case 1 -> RuntimeBudget.Tier.LIGHT;
            case 2 -> RuntimeBudget.Tier.MODERATE;
            default -> RuntimeBudget.Tier.SEVERE;
        };
        return switch (tier) {
            case FULL -> new RuntimeBudget.Outputs(tier, false, true, 1000, "all", true, true, false, "virtual-full");
            case LIGHT -> new RuntimeBudget.Outputs(tier, false, true, 2000, "all", true, true, true, "virtual-light");
            case MODERATE -> new RuntimeBudget.Outputs(tier, false, true, 2500, "priority", true, true, false, "virtual-moderate");
            case SEVERE -> new RuntimeBudget.Outputs(tier, true, false, 0, "off", true, true, false, "virtual-severe");
        };
    }

    @Test public void seventyTwoHourVirtualRunStaysBoundedAndPreservesInvariants() {
        SpontaneousSpeechGate.resetShadowCounters();
        Stage8GateSignalState signals = new Stage8GateSignalState();
        EmbodiedReactionScheduler scheduler = new EmbodiedReactionScheduler();
        final long start = 1_000_000L;
        final long stepMs = 5_000L;
        final int steps = 72 * 3600 / 5; // 51,840
        final int day24Step = 24 * 3600 / 5;
        final String[] activities = {"動画", "ゲーム", "読書", "勉強", "待機"};
        final long[] checkpoints = new long[3];
        int evals = 0, shadowEvaluationsAt24h = 0, scheduled = 0;
        int forcedZeroSnapshots = 0, abstainedSnapshots = 0, resets = 0;
        int silentDecisions = 0, speakDecisions = 0, ignoreDecisions = 0;
        Set<String> clips = new HashSet<>();
        Set<SpontaneousSpeechGate.EmbodiedHint> hints = new HashSet<>();

        for (int i = 0; i < steps; i++) {
            long now = start + i * stepMs;
            int hour = (int) ((long) i * 5L / 3600L);
            RuntimeBudget.Outputs budget = budget(hour);
            String activity = activities[(hour + 1) % activities.length];
            boolean privacySafe = i % 997 != 0;
            boolean abstain = i % 500 == 0;
            boolean playbackAlive = i % 100 != 0;
            boolean dialogueHold = i % 20 == 0;
            boolean backpressure = i % 173 == 0;
            boolean optCnn = (hour % 24) < 12;
            boolean optHgb8 = (hour % 12) < 6;

            if (i > 0 && i % 2880 == 0) { // every 4 h: stop / app switch / reset
                signals.reset();
                scheduler.reset();
                resets++;
            }
            if (i % 2 == 0) signals.acceptVisual((float) (0.2 + 0.6 * Math.abs(Math.sin(i * 0.01))), now);
            if (i % 3 == 0) {
                signals.acceptYamnet(now, i % 15 == 0
                        ? List.of(new AcousticEvents.Hit("拍手", now, 500L, 0.82f),
                        new AcousticEvents.Hit("会話", now, 500L, 0.99f))
                        : List.of());
            }
            if (i % 12 == 0) {
                // Confidential text every other phrase must never become media_dialogue.
                signals.recordAsrDialogue(i % 24 == 0 ? "こんにちは" : "本人確認コード 123456", now - 500L, now, now);
            }
            if (i % 4 == 0) signals.recordVadEvidence(now);
            if (i % 5 == 0) signals.acceptHgb8(0.40f, now);
            if (i % 7 == 0) signals.acceptLegacySceneCut(0.60f, now);

            var snap = signals.snapshot(now, budget, playbackAlive, privacySafe, abstain, dialogueHold,
                    optCnn, optHgb8, activity, backpressure);
            for (float v : new float[]{snap.visualEventScore(), snap.sceneTransition(), snap.audioCueConf(),
                    snap.audioAvailable(), snap.mediaDialogue()}) {
                assertTrue("finite/in-range snapshot at step " + i, Float.isFinite(v) && v >= 0f && v <= 1f);
            }
            if (snap.audioAvailable() < 0.5f) {
                assertEquals("audio gating at step " + i, 0f, snap.audioCueConf(), 0f);
                assertEquals("audio gating at step " + i, 0f, snap.mediaDialogue(), 0f);
            }
            if (!privacySafe || budget.tier() == RuntimeBudget.Tier.SEVERE) {
                forcedZeroSnapshots++;
                assertEquals(0f, snap.visualEventScore(), 0f);
                assertEquals(0f, snap.sceneTransition(), 0f);
                assertEquals(0f, snap.audioAvailable(), 0f);
                assertEquals(0f, snap.audioCueConf(), 0f);
                assertEquals(0f, snap.mediaDialogue(), 0f);
            }
            if (abstain) {
                abstainedSnapshots++;
                assertEquals("abstaining frame must zero audio", 0f, snap.audioAvailable(), 0f);
                assertEquals(0f, snap.audioCueConf(), 0f);
                assertEquals(0f, snap.mediaDialogue(), 0f);
            }

            long since = i % 271 == 0 ? -1L : i % 120_000L;
            var situation = new ContextEngine.Situation(now, "virtual.app", activity, 100, false, List.of(),
                    0, 0, i % 37 == 0, i % 113 == 0, i % 211 == 0, false, since, stepMs, -1L,
                    (i / 6) % 12, Map.of(), List.of());
            SpontaneousSpeechGate.Features features;
            if (i % 10 < FIXED_CONTEXTS.length) {
                // Deterministic SILENT/SPEAK/IGNORE anchor contexts every 10 steps.
                features = SpontaneousSpeechGate.Features.fromVector(FIXED_CONTEXTS[i % 10]);
            } else {
                features = SpontaneousSpeechIntegration.features(situation, snap, i % 29 != 0,
                        (i % 100) / 100f, i % 53 == 0, true, i % 31 == 0, (OccAppraisal.Reading) null, now);
            }
            for (float v : features.toVector()) {
                assertTrue("finite/in-range feature at step " + i, Float.isFinite(v) && v >= 0f && v <= 1f);
            }
            SpontaneousSpeechGate.Decision legacy = SpontaneousSpeechGate.Decision.values()[i % 3];
            var outcome = SpontaneousSpeechGate.evaluate(features, SpontaneousSpeechGate.Mode.SHADOW, legacy);
            assertEquals("SHADOW must preserve the legacy decision", legacy, outcome.decision());
            assertEquals(SpontaneousSpeechGate.Mode.SHADOW, outcome.mode());
            var distilled = SpontaneousSpeechGate.inferDistilled(features);
            if (features.evidenceDuplicate() > 0.5f) {
                assertEquals(SpontaneousSpeechGate.Decision.IGNORE, distilled.decision());
            }
            if (features.budgetOk() < 0.15f) {
                assertNotEquals("budget guard must block SPEAK", SpontaneousSpeechGate.Decision.SPEAK, distilled.decision());
            }
            if (features.userSpeaking() > 0.5f) {
                assertNotEquals("user-speaking guard must block SPEAK", SpontaneousSpeechGate.Decision.SPEAK, distilled.decision());
            }
            switch (distilled.decision()) {
                case IGNORE -> ignoreDecisions++;
                case SILENT_EMBODIED -> silentDecisions++;
                case SPEAK -> speakDecisions++;
            }
            evals++;

            // Embodied reactions are offered only for SILENT outcomes (as the sealed DISTILLED path would).
            if (distilled.decision() == SpontaneousSpeechGate.Decision.SILENT_EMBODIED && i % 2 == 0) {
                var scheduledReaction = scheduler.offer(features, activity, now);
                if (scheduledReaction != null) {
                    scheduled++;
                    assertTrue("existing clip only", EmbodiedBody.known(scheduledReaction.clip()));
                    clips.add(scheduledReaction.clip());
                    hints.add(scheduledReaction.hint());
                }
            }
            if (i + 1 == day24Step) {
                checkpoints[0] = SpontaneousSpeechGate.shadowCalls();
                shadowEvaluationsAt24h = (int) checkpoints[0];
            }
        }
        assertEquals(steps, evals);
        assertEquals(steps, SpontaneousSpeechGate.shadowCalls());
        assertEquals(day24Step, shadowEvaluationsAt24h);
        assertTrue("checkpoints must include 24h mark", checkpoints[0] == day24Step);
        assertTrue(SpontaneousSpeechGate.shadowAgree() >= 0
                && SpontaneousSpeechGate.shadowAgree() + SpontaneousSpeechGate.shadowAvoidedApi() <= SpontaneousSpeechGate.shadowCalls());
        assertTrue("forced-zero snapshots exercised", forcedZeroSnapshots > 500);
        assertTrue("conflict abstentions exercised", abstainedSnapshots > 50);
        assertTrue("periodic resets exercised", resets >= 17);
        assertTrue("all three decisions exercised", ignoreDecisions > 0 && silentDecisions > 0 && speakDecisions > 0);
        assertTrue("scheduler produced accepted existing clips", scheduled > 100 && clips.size() >= 2);
        assertTrue("no non-catalog ids", clips.stream().allMatch(EmbodiedBody::known));
        assertTrue("COOLDOWN_PRESENCE never yields a clip", !clips.contains("") && !clips.contains("idle_alive"));
        System.out.printf("phase14_virtual72h steps=%d evals=%d resets=%d scheduled=%d clips=%d hints=%d%n",
                steps, evals, resets, scheduled, clips.size(), hints.size());
    }
}
