package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 9 item 6: idle/observe/major tiers, anti-repeat, afterglow and shipped-animation safety. */
public class BodyPresenceTest {
    private static BodyPresence.Inputs in(long now, String activity, String emotion, boolean speaking, boolean sleeping,
                                          boolean conserving, boolean staticScreen, boolean dialogue, boolean tense,
                                          boolean userSpeaking, boolean outcome, boolean audio, boolean screen,
                                          boolean text, boolean number) {
        return new BodyPresence.Inputs(now, activity, emotion, speaking, sleeping, conserving, true, staticScreen,
                dialogue, tense, userSpeaking, outcome, audio, screen, text, number);
    }

    @Test public void majorObserveAndIdleTiersUseOnlyShippedAnimations() {
        var p = new BodyPresence();
        var major = p.tick(in(0, "ゲーム", "", false, false, false, false, false, false, false, true, false, false, false, false),
                BodyPresence.Result.WIN);
        assertNotNull(major);
        assertEquals(BodyPresence.Tier.MAJOR, major.tier());
        assertEquals("win", major.animation());
        assertTrue(AutonomyPersona.ALL_ANIMATIONS.contains(major.animation()));
        assertNull("speaking stops body cues", p.tick(in(1000, "ゲーム", "", true, false, false, false, false, false, false, true, false, false, false, false),
                BodyPresence.Result.WIN));
        assertNull("sleeping stops body cues", p.tick(in(1000, "ゲーム", "", false, true, false, false, false, false, false, true, false, false, false, false),
                BodyPresence.Result.WIN));
        var reading = new BodyPresence();
        var book = reading.tick(in(0, "読書", "", false, false, false, false, false, false, false, true, false, false, false, false),
                BodyPresence.Result.WIN);
        assertEquals("book_react", book.animation());
        var observe = new BodyPresence();
        var obs = observe.tick(in(1000, "ゲーム", "", false, false, false, false, false, false, false, false, false, false, false, true));
        assertNotNull(obs);
        assertEquals(BodyPresence.Tier.OBSERVE, obs.tier());
        assertEquals("nod", obs.animation());
        assertTrue(AutonomyPersona.ALL_ANIMATIONS.contains(obs.animation()));
        var quiet = new BodyPresence();
        assertNull(quiet.tick(in(1000, "ゲーム", "surprise", false, false, false, false, true, true, false, false, true, true, false, false)));
    }

    @Test public void idleLifeIsVariedHasAfterglowAndNeverRepeatsTheRecentAnimation() {
        var p = new BodyPresence();
        var times = new ArrayList<Long>();
        var animations = new ArrayList<String>();
        for (long t = 0; t <= 160_000; t += 500) {
            var m = p.tick(in(t, "動画", "", false, false, false, true, false, false, false, false, false, false, false, false));
            if (m != null) {
                assertTrue(m.animation(), AutonomyPersona.ALL_ANIMATIONS.contains(m.animation()));
                assertEquals(BodyPresence.Tier.IDLE, m.tier());
                assertFalse("same animation must not repeat immediately", !animations.isEmpty() && animations.get(animations.size() - 1).equals(m.animation()));
                if (!animations.isEmpty()) times.add(t);
                animations.add(m.animation());
            }
        }
        assertTrue("idle should trigger several times: " + animations, animations.size() >= 8);
        assertTrue(new java.util.HashSet<>(animations).size() >= 2);
        long minGap = Long.MAX_VALUE;
        for (int i = 1; i < times.size(); i++) minGap = Math.min(minGap, times.get(i) - times.get(i - 1));
        assertTrue("idle gap must respect the minimum " + minGap, minGap >= BodyPresence.IDLE_MIN_MS);

        var glow = new BodyPresence();
        glow.tick(in(0, "動画", "", false, false, false, false, false, false, false, true, false, false, false, false),
                BodyPresence.Result.WIN);
        BodyPresence.Motion idle = null;
        for (long t = 1000; t <= 12000; t += 500) {
            idle = glow.tick(in(t, "動画", "", false, false, false, true, false, false, false, false, false, false, false, false));
            if (idle != null && idle.tier() == BodyPresence.Tier.IDLE) break;
        }
        assertNotNull(idle);
        assertTrue(idle.reason(), idle.reason().contains("余韻"));
        var c = glow.counts();
        assertEquals(1, c[2]);
        assertTrue(glow.summary().contains("presence"));
    }

    @Test public void explicitLossAndLegacyBooleanNeverPlayVictoryAndConservingStaysCalm() {
        // E2E-002: defeat must play a loss reaction, never win.
        var loss = new BodyPresence().tick(in(0, "ゲーム", "", false, false, false, false, false, false, false, true,
                false, false, false, false), BodyPresence.Result.LOSS);
        assertNotNull(loss);
        assertEquals("lose", loss.animation());
        assertNotEquals("win", loss.animation());
        // Legacy boolean-only caller (e.g. E2E extension/host with outcome boolean) cannot distinguish win/loss: no win.
        var legacy = new BodyPresence().tick(in(0, "ゲーム", "", false, false, false, false, false, false, false, true,
                false, false, false, false));
        assertTrue("ambiguous boolean outcome must not guess win", legacy == null || !"win".equals(legacy.animation()));
        // Conserving/power-save/thermal: no large win/lose animation even for a concrete result.
        var conserving = new BodyPresence();
        var calmWin = conserving.tick(in(0, "ゲーム", "", false, false, true, false, false, false, false, true, false,
                false, false, false), BodyPresence.Result.WIN);
        assertTrue("conserving suppresses win", calmWin == null || !"win".equals(calmWin.animation()));
        var calmLoss = new BodyPresence().tick(in(0, "ゲーム", "", false, false, true, false, false, false, false, true,
                false, false, false, false), BodyPresence.Result.LOSS);
        assertTrue("conserving suppresses lose", calmLoss == null || !"lose".equals(calmLoss.animation()));
    }
}
