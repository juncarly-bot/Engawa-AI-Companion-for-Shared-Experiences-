package dev.engawa.world;

import org.junit.Test;

/**
 * Phase 11: Dynamic World Model Java core suite (9 test groups ported from the research branch TestSuite).
 * Covers entity/state continuity, fact vs inference, belief revision, contradiction/retraction, multiple
 * hypotheses, causal candidates with confounding guard, open foreshadowing, predictive ledger + scoring, and
 * deliberation candidates (conversation/nonverbal/memory) with spoiler safety.
 */
public class WorldModelJVMTest {
    @Test public void episodesAndAvailability() { WorldModelSuite.testEpisodesAndAvailability(); }

    @Test public void epistemicStatuses() { WorldModelSuite.testEpistemicStatuses(); }

    @Test public void lineageDedup() { WorldModelSuite.testLineageDedup(); }

    @Test public void retractionTimeAwareness() { WorldModelSuite.testRetractionTimeAwareness(); }

    @Test public void multiHypothesisTie() { WorldModelSuite.testMultiHypothesisTie(); }

    @Test public void causalGuardDecoyAndRefutation() { WorldModelSuite.testCausalGuardDecoyAndRefutation(); }

    @Test public void forecastDedupDecayAndLedger() { WorldModelSuite.testForecastDedupDecayAndLedger(); }

    @Test public void foresightAndSpoilerGuard() { WorldModelSuite.testForesightAndSpoilerGuard(); }

    @Test public void deliberationChannels() { WorldModelSuite.testDeliberationChannels(); }
}
