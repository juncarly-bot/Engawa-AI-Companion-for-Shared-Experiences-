package dev.muse.plus;

import dev.engawa.policy.HybridSpontaneousSpeechPolicy;
import dev.engawa.policy.SpontaneousSpeechGate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 14 natural-switching embodied reactions (EMBODIED_DIVERSITY_REPORT.md, Phase 4).
 * Verifies: hint v2 context order, per-activity cooldowns matching the frozen tuned intervals,
 * rotation through existing compatible clips, COOLDOWN_PRESENCE generating no visible clip,
 * DISTILLED-only delivery and preservation of the 53 existing EmbodiedBody ids (blink/breath/gaze
 * remain owned by the existing idle path).
 */
public class EmbodiedReactionSchedulerTest {
    private static SpontaneousSpeechGate.Features vector(float[] x) {
        return SpontaneousSpeechGate.Features.fromVector(x);
    }

    private static SpontaneousSpeechGate.Features tense() {
        // Same vector as SpontaneousSpeechIntegrationTest.TENSE: distilled -> SILENT_EMBODIED / ATTENTIVE_TENSE.
        return vector(new float[]{0.88f, 0.6f, 0.85f, 1f, 0.65f, 0.85f, 0.92f, 0.8f, 0.45f, 0f, 0f, 0f,
                0f, 0.92f, 1f, 0f, 0f, 0.9f, 0.1f, 1f, 0f, 0.9f});
    }

    private static SpontaneousSpeechGate.Features dialogue() {
        float[] x = new float[22];
        x[4] = 0.8f; x[5] = 0.5f; x[19] = 1f; x[21] = 0.9f;
        return vector(x);
    }

    private static SpontaneousSpeechGate.Features reading() {
        float[] x = new float[22];
        x[16] = 1f; x[5] = 0.6f; x[7] = 0.5f; x[19] = 1f; x[21] = 0.9f;
        return vector(x);
    }

    private static SpontaneousSpeechGate.Features surpriseHigh() {
        float[] x = new float[22];
        x[5] = 0.9f; x[6] = 0.8f; x[7] = 0.8f; x[8] = 0.8f; x[19] = 1f; x[21] = 0.9f;
        // intensity = .4*.9 + .3*.8 + .3*max(.8,.8) = .84 >= .65
        return vector(x);
    }

    private static SpontaneousSpeechGate.Features surpriseLow() {
        float[] x = new float[22];
        x[6] = 0.8f; x[5] = 0.1f; x[7] = 0.1f; x[8] = 0.2f; x[19] = 1f; x[21] = 0.9f;
        // intensity = .04+.24+.06 = .34 < .65; arousal .8 > .70 triggers SURPRISE_GLANCE
        return vector(x);
    }

    private static SpontaneousSpeechGate.Features presence() {
        float[] x = new float[22];
        x[5] = 0.2f; x[6] = 0.5f; x[7] = 0.5f; x[8] = 0.4f; x[19] = 1f; x[21] = 0.9f;
        return vector(x);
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

    @Test public void tunedIntervalsAndCooldownConstantsMatchPhase14Metrics() {
        assertEquals(5_000L, EmbodiedReactionScheduler.COOLDOWN_GAME_MS);
        assertEquals(5_000L, EmbodiedReactionScheduler.COOLDOWN_VIDEO_MS);
        assertEquals(30_000L, EmbodiedReactionScheduler.COOLDOWN_READING_MS);
        assertEquals(45_000L, EmbodiedReactionScheduler.COOLDOWN_STUDY_MS);
        assertEquals(15_000L, EmbodiedReactionScheduler.COOLDOWN_IDLE_MS);
        assertEquals(30_000L, EmbodiedReactionScheduler.COOLDOWN_UNKNOWN_MS);
        assertEquals(5_000L, EmbodiedReactionScheduler.cooldownMs(EmbodiedReactionScheduler.activityKey("ゲーム")));
        assertEquals(5_000L, EmbodiedReactionScheduler.cooldownMs(EmbodiedReactionScheduler.activityKey("動画")));
        assertEquals(30_000L, EmbodiedReactionScheduler.cooldownMs(EmbodiedReactionScheduler.activityKey("読書")));
        assertEquals(45_000L, EmbodiedReactionScheduler.cooldownMs(EmbodiedReactionScheduler.activityKey("勉強")));
        assertEquals(15_000L, EmbodiedReactionScheduler.cooldownMs(EmbodiedReactionScheduler.activityKey("待機")));
        assertEquals(30_000L, EmbodiedReactionScheduler.cooldownMs(EmbodiedReactionScheduler.activityKey("other.app")));
    }

    @Test public void activityKeyMappingCoversJapaneseEnglishAndUnknown() {
        assertEquals("game", EmbodiedReactionScheduler.activityKey("ゲーム"));
        assertEquals("game", EmbodiedReactionScheduler.activityKey("game"));
        assertEquals("video", EmbodiedReactionScheduler.activityKey("動画"));
        assertEquals("video", EmbodiedReactionScheduler.activityKey("video"));
        assertEquals("video", EmbodiedReactionScheduler.activityKey("アニメ"));
        assertEquals("video", EmbodiedReactionScheduler.activityKey("anime"));
        assertEquals("reading", EmbodiedReactionScheduler.activityKey("読書"));
        assertEquals("reading", EmbodiedReactionScheduler.activityKey("reading"));
        assertEquals("study", EmbodiedReactionScheduler.activityKey("勉強"));
        assertEquals("study", EmbodiedReactionScheduler.activityKey("study"));
        assertEquals("idle", EmbodiedReactionScheduler.activityKey("待機"));
        assertEquals("idle", EmbodiedReactionScheduler.activityKey("idle"));
        assertEquals("idle", EmbodiedReactionScheduler.activityKey("自動"));
        assertEquals("idle", EmbodiedReactionScheduler.activityKey(""));
        assertEquals("unknown", EmbodiedReactionScheduler.activityKey(null));
        assertEquals("unknown", EmbodiedReactionScheduler.activityKey("secret.package.name"));
    }

    @Test public void allClipOptionsAreExistingEmbodiedBodyIdsAndPreserveCatalogSize() {
        List<String> all = new ArrayList<>();
        for (var hint : List.of(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE,
                SpontaneousSpeechGate.EmbodiedHint.NOD_LISTENING, SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY,
                SpontaneousSpeechGate.EmbodiedHint.SURPRISE_GLANCE)) {
            for (String act : List.of("game", "video", "reading", "study", "idle", "unknown")) {
                for (float intensity : new float[]{0.2f, 0.9f}) {
                    var options = EmbodiedReactionScheduler.clipOptions(hint, act, intensity);
                    assertFalse("mapped hints must have at least one clip option", options.isEmpty());
                    Set<String> unique = new HashSet<>();
                    for (String id : options) {
                        assertTrue("existing EmbodiedBody id: " + id, EmbodiedBody.known(id));
                        assertTrue("shipped animation list: " + id, AutonomyPersona.ALL_ANIMATIONS.contains(id));
                        assertFalse("no scheduler clip is idle_alive", "idle_alive".equals(id));
                        assertTrue("no duplicate option within a hint", unique.add(id));
                        all.add(id);
                        assertTrue("clip is registered in EmbodiedBody catalog only", EmbodiedBody.catalog().containsKey(id));
                    }
                }
            }
        }
        assertTrue(all.contains("tense") && all.contains("nervous"));
        assertTrue(all.contains("nod") && all.contains("curious_lean"));
        assertTrue(all.contains("book_react") && all.contains("book_sad") && all.contains("emotional_silence"));
        assertTrue(all.contains("read") && all.contains("moved"));
        assertTrue(all.contains("surprise") && all.contains("look_around"));
        assertTrue("COOLDOWN_PRESENCE must not schedule any visible clip",
                EmbodiedReactionScheduler.clipOptions(SpontaneousSpeechGate.EmbodiedHint.COOLDOWN_PRESENCE, "game", 0.9f).isEmpty());
        assertTrue(EmbodiedReactionScheduler.clipOptions(SpontaneousSpeechGate.EmbodiedHint.NONE, "game", 0.9f).isEmpty());
        assertTrue(EmbodiedReactionScheduler.clipOptions(null, "game", 0.9f).isEmpty());
        // Phase 12 shipped catalog is unchanged: 53 existing ids, incl. idle_alive for blink/breath/gaze.
        assertEquals("no new animation ids/assets were introduced", 53, EmbodiedBody.catalog().size());
        assertTrue("idle presence path remains separate", EmbodiedBody.known("idle_alive"));
        assertEquals(2, EmbodiedReactionScheduler.clipOptions(SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY, "study", 0.5f).size());
        assertEquals(List.of("read", "book_react"),
                EmbodiedReactionScheduler.clipOptions(SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY, "study", 0.5f));
        assertEquals(List.of("tense", "nervous"),
                EmbodiedReactionScheduler.clipOptions(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE, "game", 0.5f));
        assertEquals(List.of("surprise", "curious_lean", "look_around"),
                EmbodiedReactionScheduler.clipOptions(SpontaneousSpeechGate.EmbodiedHint.SURPRISE_GLANCE, "game", 0.65f));
        assertEquals(List.of("curious_lean", "look_around", "surprise"),
                EmbodiedReactionScheduler.clipOptions(SpontaneousSpeechGate.EmbodiedHint.SURPRISE_GLANCE, "game", 0.64f));
    }

    @Test public void perActivityCooldownBlocksUntilElapsedAndIsIndependentPerActivity() {
        long t = 1_000_000L;
        record Case(String activity, String key, SpontaneousSpeechGate.Features features) {}
        List<Case> cases = List.of(
                new Case("ゲーム", "game", tense()),
                new Case("動画", "video", dialogue()),
                new Case("読書", "reading", reading()),
                new Case("勉強", "study", reading()),
                new Case("待機", "idle", tense()),
                new Case("unknown.pkg", "unknown", tense()));
        for (var c : cases) {
            var scheduler = new EmbodiedReactionScheduler();
            long cooldown = EmbodiedReactionScheduler.cooldownMs(c.key());
            var first = scheduler.offer(c.features(), c.activity(), t);
            assertNotNull(c.activity() + " first offer", first);
            assertEquals(c.key(), first.activityKey());
            assertNull(c.activity() + " blocked 1 ms before cooldown", scheduler.offer(c.features(), c.activity(), t + cooldown - 1));
            var accepted = scheduler.offer(c.features(), c.activity(), t + cooldown);
            assertNotNull(c.activity() + " accepted at cooldown boundary", accepted);
            assertEquals(c.key(), accepted.activityKey());
        }
        // One activity's cooldown does not block another activity.
        var shared = new EmbodiedReactionScheduler();
        assertNotNull(shared.offer(tense(), "ゲーム", t));
        assertNotNull("different activity cooldown is independent", shared.offer(dialogue(), "動画", t + 100));
        assertNull(shared.offer(tense(), "ゲーム", t + 4_999));
        assertNotNull(shared.offer(tense(), "ゲーム", t + 5_000));
        // COOLDOWN_PRESENCE never consumes a cooldown and never returns a clip.
        var presenceScheduler = new EmbodiedReactionScheduler();
        assertNull(presenceScheduler.offer(presence(), "ゲーム", t));
        assertNotNull("presence-only scene must not consume the game cooldown", presenceScheduler.offer(tense(), "ゲーム", t));
        assertNull(presenceScheduler.offer(null, "ゲーム", t));
        assertNull(presenceScheduler.offer(tense(), "ゲーム", -1L));
    }

    @Test public void rotationCyclesCompatibleClipsAndAvoidsConsecutiveRepeatsWithinHint() {
        long step = 60_000L;
        long t = 10_000_000L;
        record RotCase(String activity, SpontaneousSpeechGate.Features features, List<String> expected, SpontaneousSpeechGate.EmbodiedHint hint) {}
        List<RotCase> cases = List.of(
                new RotCase("ゲーム", tense(), List.of("tense", "nervous"), SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE),
                new RotCase("動画", dialogue(), List.of("nod", "curious_lean"), SpontaneousSpeechGate.EmbodiedHint.NOD_LISTENING),
                new RotCase("読書", reading(), List.of("book_react", "book_sad", "emotional_silence"), SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY),
                new RotCase("勉強", reading(), List.of("read", "book_react"), SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY),
                new RotCase("待機", presenceAwareEmpathy(), List.of("emotional_silence", "moved", "book_sad"), SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY),
                new RotCase("ゲーム", surpriseHigh(), List.of("surprise", "curious_lean", "look_around"), SpontaneousSpeechGate.EmbodiedHint.SURPRISE_GLANCE),
                new RotCase("ゲーム", surpriseLow(), List.of("curious_lean", "look_around", "surprise"), SpontaneousSpeechGate.EmbodiedHint.SURPRISE_GLANCE));
        for (var c : cases) {
            var scheduler = new EmbodiedReactionScheduler();
            List<String> got = new ArrayList<>();
            String prev = null;
            for (int i = 0; i < c.expected().size() * 4; i++) {
                var s = scheduler.offer(c.features(), c.activity(), t + i * step);
                assertNotNull(c.activity() + "/" + c.hint() + " #" + i, s);
                assertEquals(c.hint(), s.hint());
                assertTrue("clip must be an existing EmbodiedBody id: " + s.clip(), EmbodiedBody.known(s.clip()));
                assertNotEquals("same clip must not repeat back-to-back for the same hint", prev, s.clip());
                prev = s.clip();
                got.add(s.clip());
            }
            for (int i = 0; i < got.size(); i++) {
                assertEquals("rotation order for " + c.hint(), c.expected().get(i % c.expected().size()), got.get(i));
            }
        }
    }

    private static SpontaneousSpeechGate.Features presenceAwareEmpathy() {
        // Non-reading context: intensity >= .55 and val_abs >= .55 triggers QUIET_EMPATHY (not reading),
        // while gap <= .55 and arousal <= .70 avoid SURPRISE_GLANCE.
        float[] x = new float[22];
        x[5] = 0.7f; x[6] = 0.4f; x[7] = 0.7f; x[8] = 0.3f; x[19] = 1f; x[21] = 0.9f;
        return vector(x);
    }

    @Test public void longRunNeverRepeatsTheSameClipConsecutivelyForRepeatedReadingPrompt() {
        var scheduler = new EmbodiedReactionScheduler();
        long t = 50_000_000L;
        String prev = null;
        int changes = 0;
        Set<String> distinct = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            var s = scheduler.offer(reading(), "読書", t + i * 30_000L);
            assertNotNull("offer " + i, s);
            distinct.add(s.clip());
            if (prev != null) {
                assertNotEquals("no consecutive identical clip (was 181x repeat before Phase 14)", prev, s.clip());
                if (!prev.equals(s.clip())) changes++;
            }
            prev = s.clip();
        }
        assertEquals(3, distinct.size());
        assertEquals(199, changes);
    }

    @Test public void silentlySelectedHintsMatchContextOrder() {
        var scheduler = new EmbodiedReactionScheduler();
        long t = 1_000L;
        // reading beats surprise (Phase 4 QUIET_EMPATHY / surprise bias fix)
        float[] both = new float[22];
        both[16] = 1f; both[8] = 0.9f; both[6] = 0.9f; both[5] = 0.9f; both[7] = 0.9f; both[19] = 1f; both[21] = 0.9f;
        var s = scheduler.offer(vector(both), "読書", t);
        assertNotNull(s);
        assertEquals("reading must win over surprise", SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY, s.hint());
        assertTrue(List.of("book_react", "book_sad", "emotional_silence").contains(s.clip()));

        // dialogue beats reading
        float[] dialogueAndReading = both.clone();
        dialogueAndReading[4] = 0.8f;
        var d = new EmbodiedReactionScheduler().offer(vector(dialogueAndReading), "読書", t);
        assertNotNull(d);
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.NOD_LISTENING, d.hint());
        assertTrue(List.of("nod", "curious_lean").contains(d.clip()));

        // tense beats dialogue
        float[] all = dialogueAndReading.clone();
        all[13] = 0.8f;
        var a = new EmbodiedReactionScheduler().offer(vector(all), "読書", t);
        assertNotNull(a);
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE, a.hint());
        assertTrue(List.of("tense", "nervous").contains(a.clip()));

        // Hybrid hint selection agrees with scheduler hints.
        assertEquals(HybridSpontaneousSpeechPolicy.selectHint(tense()),
                new EmbodiedReactionScheduler().offer(tense(), "ゲーム", t).hint());
        assertEquals(HybridSpontaneousSpeechPolicy.selectHint(presence()),
                SpontaneousSpeechGate.EmbodiedHint.COOLDOWN_PRESENCE);
    }

    @Test public void deliverNaturallyOnlyAcceptsDistilledSilentOutcomesAndRespectsCooldown() {
        long t = 9_000_000L;
        for (var mode : List.of(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Mode.B)) {
            RecordingPresenter rec = new RecordingPresenter();
            var engine = new EmbodiedBody(mode, EmbodiedBody.Preference.NORMAL, rec);
            var scheduler = new EmbodiedReactionScheduler();
            var features = tense();
            var distilled = SpontaneousSpeechGate.inferDistilled(features);
            assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, distilled.decision());
            assertEquals(SpontaneousSpeechGate.Mode.DISTILLED, distilled.mode());

            var first = SpontaneousEmbodiedBridge.deliverNaturally(engine, distilled, features, scheduler, t,
                    "動画", 1, false, false, 0, false);
            assertNotNull(mode + ": first scheduled delivery", first);
            assertEquals(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE, first.hint());
            assertEquals("tense", first.clip());
            assertEquals("flash", first.kind());
            assertEquals("tense", first.emotion());
            assertEquals("tense", engine.activeId());
            assertEquals(1, engine.stats().starts);
            assertEquals(1, rec.animations.size());
            assertEquals("tense", rec.animations.get(0));
            assertTrue(rec.evidenceIds.get(0).startsWith("speech-gate:ATTENTIVE_TENSE:"));

            // Within 5 s video cooldown: rejected, no engine or scheduler side effect.
            assertNull(SpontaneousEmbodiedBridge.deliverNaturally(engine, distilled, features, scheduler, t + 4_999,
                    "動画", 1, false, false, 0, false));
            assertEquals(1, rec.animations.size());
            // At cooldown boundary: next compatible clip (rotation) is delivered.
            var second = SpontaneousEmbodiedBridge.deliverNaturally(engine, distilled, features, scheduler, t + 5_000,
                    "動画", 1, false, false, 0, false);
            assertNotNull(second);
            assertEquals("nervous", second.clip());
            assertEquals(2, rec.animations.size());

            // SHADOW outcome (SILENT_EMBODIED but diagnostic) must never reach EmbodiedBody or advance the scheduler.
            var scheduler2 = new EmbodiedReactionScheduler();
            var shadow = SpontaneousSpeechGate.evaluate(features, SpontaneousSpeechGate.Mode.SHADOW,
                    SpontaneousSpeechGate.Decision.SILENT_EMBODIED);
            assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, shadow.decision());
            assertEquals(SpontaneousSpeechGate.Mode.SHADOW, shadow.mode());
            assertNull("SHADOW must not deliver", SpontaneousEmbodiedBridge.deliverNaturally(engine, shadow, features,
                    scheduler2, t, "動画", 1, false, false, 0, false));
            var legacy = SpontaneousSpeechGate.evaluate(features, SpontaneousSpeechGate.Mode.LEGACY,
                    SpontaneousSpeechGate.Decision.SILENT_EMBODIED);
            assertNull("LEGACY must not deliver", SpontaneousEmbodiedBridge.deliverNaturally(engine, legacy, features,
                    scheduler2, t, "動画", 1, false, false, 0, false));
            assertEquals("rejected outcomes must not consume cooldown", "tense",
                    SpontaneousEmbodiedBridge.deliverNaturally(engine, distilled, features, scheduler2, t, "動画",
                            1, false, false, 0, false).clip());
        }
    }

    @Test public void deliverNaturallyRejectsNonSilentNullAndPresenceOnly() {
        RecordingPresenter rec = new RecordingPresenter();
        var engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        var scheduler = new EmbodiedReactionScheduler();
        long t = 77_000L;

        // SPEAK outcome (payoff vector) -> never embodied.
        float[] payoff = new float[]{0.25f, 0.2f, 0.15f, 1f, 0.05f, 0.80f, 0.55f, 0.75f, 0.85f, 1f, 0f, 0f,
                0f, 0.05f, 1f, 0f, 0f, 0.95f, 0.1f, 1f, 0f, 0.9f};
        var speak = SpontaneousSpeechGate.inferDistilled(vector(payoff));
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, speak.decision());
        assertNull(SpontaneousEmbodiedBridge.deliverNaturally(engine, speak, vector(payoff), scheduler, t,
                "動画", 1, false, false, 0, false));

        // Synthetic DISTILLED SILENT outcome with presence-only features -> no visible clip.
        var presenceOutcome = new SpontaneousSpeechGate.Outcome(SpontaneousSpeechGate.Decision.SILENT_EMBODIED,
                new float[]{0f, 1f, 0f}, "silent_pacing_presence", SpontaneousSpeechGate.EmbodiedHint.COOLDOWN_PRESENCE,
                SpontaneousSpeechGate.Mode.DISTILLED, false);
        assertNull(SpontaneousEmbodiedBridge.deliverNaturally(engine, presenceOutcome, presence(), scheduler, t,
                "ゲーム", 1, false, false, 0, false));
        assertEquals(0, engine.stats().events);
        assertTrue(rec.animations.isEmpty());

        // Unknown clip in a scheduled record is rejected.
        var distilled = SpontaneousSpeechGate.inferDistilled(tense());
        var bogus = new EmbodiedReactionScheduler.Scheduled(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE,
                "not_a_real_clip", "flash", "tense", "game");
        assertFalse(SpontaneousEmbodiedBridge.deliverScheduled(engine, distilled, bogus, t, "ゲーム", 1, false, false, 0, false));
        // Null guards.
        var valid = new EmbodiedReactionScheduler.Scheduled(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE,
                "tense", "flash", "tense", "game");
        assertFalse(SpontaneousEmbodiedBridge.deliverScheduled(null, distilled, valid, t, "ゲーム", 1, false, false, 0, false));
        assertFalse(SpontaneousEmbodiedBridge.deliverScheduled(engine, null, valid, t, "ゲーム", 1, false, false, 0, false));
        assertFalse(SpontaneousEmbodiedBridge.deliverScheduled(engine, distilled, null, t, "ゲーム", 1, false, false, 0, false));
        assertNull(SpontaneousEmbodiedBridge.deliverNaturally(null, distilled, tense(), scheduler, t, "ゲーム", 1, false, false, 0, false));
        assertNull(SpontaneousEmbodiedBridge.deliverNaturally(engine, distilled, null, scheduler, t, "ゲーム", 1, false, false, 0, false));
        assertNull(SpontaneousEmbodiedBridge.deliverNaturally(engine, distilled, tense(), null, t, "ゲーム", 1, false, false, 0, false));
        assertEquals("rejected deliveries never reach EmbodiedBody", 0, engine.stats().events);
        assertTrue(rec.animations.isEmpty());
    }
}
