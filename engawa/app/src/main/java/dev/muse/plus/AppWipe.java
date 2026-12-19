package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;

/**
 * PS-04: "delete all app data" step isolation. Each destructive step runs in its own try/catch so an earlier
 * failure (Keystore/provider error, locked asset file, SQLite failure) can never skip the remaining steps, and the
 * caller only reports success when every step completed. The Store data wipe runs first; its durable deletion
 * marker is committed synchronously before rows are touched. Pure Java so fault injection is JVM-testable.
 */
final class AppWipe {
    static final String DATA = "data";
    static final String LIFE = "life";
    static final String PACKS = "packs";
    static final String KEYS = "keys";

    interface Steps {
        void clearData() throws Exception;
        void resetLife() throws Exception;
        void clearPacks() throws Exception;
        void clearKeys() throws Exception;
    }

    record Result(List<String> failedSteps) {
        boolean complete() { return failedSteps.isEmpty(); }
    }

    private AppWipe() {}

    static Result execute(Steps steps) {
        List<String> failed = new ArrayList<>();
        try { steps.clearData(); } catch (Exception error) { failed.add(DATA); }
        try { steps.resetLife(); } catch (Exception error) { failed.add(LIFE); }
        try { steps.clearPacks(); } catch (Exception error) { failed.add(PACKS); }
        try { steps.clearKeys(); } catch (Exception error) { failed.add(KEYS); }
        return new Result(List.copyOf(failed));
    }
}
