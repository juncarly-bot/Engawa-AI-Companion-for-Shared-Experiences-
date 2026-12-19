package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** PS-04: delete-all steps are isolated, data-first, and never report success after a step failure. */
public class AppWipeTest {
    private static final class Steps implements AppWipe.Steps {
        final List<String> order = new ArrayList<>();
        RuntimeException failData, failLife, failPacks, failKeys;
        @Override public void clearData() { order.add(AppWipe.DATA); if (failData != null) throw failData; }
        @Override public void resetLife() { order.add(AppWipe.LIFE); if (failLife != null) throw failLife; }
        @Override public void clearPacks() throws Exception { order.add(AppWipe.PACKS); if (failPacks != null) throw failPacks; }
        @Override public void clearKeys() throws Exception { order.add(AppWipe.KEYS); if (failKeys != null) throw failKeys; }
    }

    @Test public void runsDataFirstThenEveryOtherStepExactlyOnce() {
        Steps steps = new Steps();
        AppWipe.Result result = AppWipe.execute(steps);
        assertTrue(result.complete());
        assertTrue(result.failedSteps().isEmpty());
        assertEquals(List.of(AppWipe.DATA, AppWipe.LIFE, AppWipe.PACKS, AppWipe.KEYS), steps.order);
    }

    @Test public void keystoreFailureDoesNotSkipDataWipe() {
        Steps steps = new Steps();
        steps.failKeys = new IllegalStateException("keystore unavailable");
        AppWipe.Result result = AppWipe.execute(steps);
        assertFalse("must never report success when a step failed", result.complete());
        assertEquals(List.of(AppWipe.KEYS), result.failedSteps());
        assertTrue("data wipe ran before the failing key step", steps.order.indexOf(AppWipe.DATA) == 0);
        assertTrue(steps.order.contains(AppWipe.PACKS));
    }

    @Test public void dataFailureStillRunsIndependentCleanupAndIsReported() {
        Steps steps = new Steps();
        steps.failData = new IllegalStateException("sqlite commit failed");
        AppWipe.Result result = AppWipe.execute(steps);
        assertFalse(result.complete());
        assertEquals(List.of(AppWipe.DATA), result.failedSteps());
        assertEquals(List.of(AppWipe.DATA, AppWipe.LIFE, AppWipe.PACKS, AppWipe.KEYS), steps.order);
    }

    @Test public void everyFailingStepIsReportedForRetry() {
        Steps steps = new Steps();
        steps.failData = new RuntimeException("d");
        steps.failLife = new RuntimeException("l");
        steps.failPacks = new RuntimeException("p");
        steps.failKeys = new RuntimeException("k");
        AppWipe.Result result = AppWipe.execute(steps);
        assertEquals(List.of(AppWipe.DATA, AppWipe.LIFE, AppWipe.PACKS, AppWipe.KEYS), result.failedSteps());
        assertFalse(result.complete());
        // Retry after failures are repaired is idempotent and successful.
        steps.failData = steps.failLife = steps.failPacks = steps.failKeys = null;
        assertTrue(AppWipe.execute(steps).complete());
    }
}
