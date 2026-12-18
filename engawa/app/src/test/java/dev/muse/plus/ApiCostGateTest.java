package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 9 item 7: local-first gating for simple/repeated moments while keeping important moments on the API. */
public class ApiCostGateTest {
    private static ApiCostGate.Inputs in(long now, String event, String screen, long hash, List<String> entities,
                                         double novelty, double importance, boolean screenChanged, boolean contradiction,
                                         boolean complex, boolean userQuestion, boolean memoryLink, boolean uncertain,
                                         boolean clearNonverbal, boolean audioHighlight) {
        return new ApiCostGate.Inputs(now, event, screen, hash, entities, novelty, importance, screenChanged,
                contradiction, complex, userQuestion, memoryLink, uncertain, clearNonverbal, audioHighlight);
    }

    @Test public void importantScenesAndNewContextAlwaysAskTheApi() {
        var g = new ApiCostGate();
        long t = 100_000;
        assertEquals(ApiCostGate.Decision.ASK_API, g.decide(in(t, "victory_or_clear", "WIN", 1, List.of(), .2, .2,
                true, false, false, false, false, false, false, false)).decision());
        assertEquals(ApiCostGate.Decision.ASK_API, g.decide(in(t + 10, "active_gameplay", "new face", 2, List.of("ミナ"), .2, .2,
                true, false, false, false, false, false, false, false)).decision());
        for (int i = 0; i < 4; i++) {
            boolean[] flags = new boolean[6];
            flags[i] = true;
            var r = g.decide(in(t + 100 + i * 10_000, "menu_or_loading", "q" + i, 10 + i, List.of("ミナ"), .2, .2,
                    true, flags[0], flags[1], flags[2], flags[3], flags[4], false, false));
            assertEquals("flag " + i, ApiCostGate.Decision.ASK_API, r.decision());
        }
        assertEquals(ApiCostGate.Decision.ASK_API, g.decide(in(t + 60_000, "active_gameplay", "long caption",
                50, List.of("ミナ"), .2, .2, true, false, false, false, false, true, false, false)).decision());
    }

    @Test public void simpleDuplicatesCaptionsKnownEventsAndNonverbalMomentsStayLocal() {
        var g = new ApiCostGate();
        long t = 200_000;
        // Same frame hash as the previous frame.
        assertEquals(ApiCostGate.Decision.ASK_API, g.decide(in(t, "active_gameplay", "a", 123, List.of(), .4, .2,
                false, false, false, false, false, false, false, false)).decision());
        var dup = g.decide(in(t + 10_000, "active_gameplay", "a", 123, List.of(), .4, .2, false, false, false, false, false, false, false, false));
        assertEquals(ApiCostGate.Decision.LOCAL_ONLY, dup.decision());
        assertEquals("duplicate_image", dup.reason());
        // Same caption, different frame.
        var cap = g.decide(in(t + 20_000, "active_gameplay", "a", 124, List.of(), .4, .2, false, false, false, false, false, false, false, false));
        assertEquals(ApiCostGate.Decision.LOCAL_ONLY, cap.decision());
        assertEquals("same_caption", cap.reason());
        // Already-seen event with new screen.
        var known = g.decide(in(t + 30_000, "active_gameplay", "c", 125, List.of(), .4, .2, true, false, false, false, false, false, false, false));
        assertEquals(ApiCostGate.Decision.LOCAL_ONLY, known.decision());
        assertEquals("known_event", known.reason());
        // Clear nonverbal audio highlight.
        var sound = g.decide(in(t + 40_000, "audio_only_highlight", "d", 126, List.of(), .4, .2, true, false, false, false, false, false, false, true));
        assertEquals(ApiCostGate.Decision.LOCAL_ONLY, sound.decision());
        // Simple screen change.
        var simple = g.decide(in(t + 50_000, "scene_cut", "e", 127, List.of(), .15, .2, true, false, false, false, false, false, false, false));
        assertEquals(ApiCostGate.Decision.LOCAL_ONLY, simple.decision());
        assertEquals("simple_screen_change", simple.reason());
        var stats = g.stats();
        assertEquals(1, stats.duplicates());
        assertEquals(1, stats.repeatedCaptions());
        assertEquals(1, stats.knownEvents());
        assertEquals(1, stats.simpleChanges());
        assertTrue(stats.summary(), stats.summary().contains("apiGate frames="));
        assertTrue(stats.savedTokens() > 0);
        g.reset();
        assertEquals(0, g.stats().frames());
    }

    @Test public void periodicOpportunityPreventsOverSuppression() {
        var g = new ApiCostGate();
        long t = 300_000;
        g.decide(in(t, "victory_or_clear", "WIN", 1, List.of(), .2, .2, true, false, false, false, false, false, false, false));
        // Five local clear-nonverbal moments, then a sixth after 60 s becomes a periodic ask.
        for (int i = 1; i <= 5; i++) {
            var r = g.decide(in(t + i * 10_000, "audio_only_highlight", "s" + i, 10 + i, List.of(), .3, .2,
                    true, false, false, false, false, false, false, true));
            assertEquals(ApiCostGate.Decision.LOCAL_ONLY, r.decision());
        }
        var periodic = g.decide(in(t + 60_000, "audio_only_highlight", "s6", 16, List.of(), .3, .2,
                true, false, false, false, false, false, false, true));
        assertEquals(ApiCostGate.Decision.ASK_API, periodic.decision());
        assertEquals("periodic_shared_experience", periodic.reason());
        assertEquals(1, g.stats().periodicAsks());
    }
}
