package dev.muse.plus;

import org.json.JSONObject;

/**
 * Phase-9-only extensions for the End-to-End harness.
 * Compiled only for refs that contain ScreenChangeAnalyzer / BodyPresence (Phase 9 and later).
 * Loaded reflectively by E2EHarness so the base harness also compiles against Phase 8.
 *
 * Measured product code on real media pixels:
 *  - ScreenChangeAnalyzer.Grid.fromArgb + analyze on decoded PNG ARGB pixels (32x18 grid)
 *  - BodyPresence.tick (Phase 9 three-tier nonverbal presence) driven by the same boolean outcome
 *    flag that MuseOverlay.presenceTick passes (outcome != NONE).
 */
public final class E2EPhase9Ext {
    private E2EPhase9Ext() {}

    public static final class PixelTracker {
        ScreenChangeAnalyzer.Grid prev = ScreenChangeAnalyzer.Grid.EMPTY;
        boolean first = true;
    }

    public static Object newPixelTracker() {
        return new PixelTracker();
    }

    /** Decode-time / capture-time equivalent: 32x18 luminance grid from real frame pixels. */
    public static JSONObject pixelFrame(Object trackerObj, int[] argb, int w, int h) throws Exception {
        PixelTracker tracker = (PixelTracker) trackerObj;
        JSONObject out = new JSONObject();
        ScreenChangeAnalyzer.Grid grid = ScreenChangeAnalyzer.Grid.fromArgb(argb, w, h, 32, 18);
        if (!grid.usable()) {
            out.put("usable", false);
            return out;
        }
        ScreenChangeAnalyzer.Change change;
        if (tracker.first || !tracker.prev.usable()) {
            change = ScreenChangeAnalyzer.Change.NONE;
            out.put("first_frame", true);
        } else {
            change = ScreenChangeAnalyzer.analyze(tracker.prev, grid);
            out.put("first_frame", false);
        }
        tracker.prev = grid;
        tracker.first = false;
        out.put("usable", true);
        out.put("kind", change.kind().name());
        out.put("global_diff", round4(change.globalDiff()));
        out.put("region_max_diff", round4(change.regionMaxDiff()));
        out.put("subtitle_diff", round4(change.subtitleDiff()));
        out.put("hud_diff", round4(change.hudDiff()));
        out.put("center_diff", round4(change.centerDiff()));
        out.put("confidence", round4(change.confidence()));
        out.put("important", change.important());
        out.put("visual_trigger", change.visualTrigger());
        out.put("changed", change.changed());
        out.put("reason", change.reason());
        out.put("suggested_interval_ms", ScreenChangeAnalyzer.suggestedInterval(change, AdaptiveTurbo.BASE_MS));
        return out;
    }

    public static void resetPixel(Object trackerObj) {
        PixelTracker tracker = (PixelTracker) trackerObj;
        tracker.prev = ScreenChangeAnalyzer.Grid.EMPTY;
        tracker.first = true;
    }

    public static final class PresenceTracker {
        final BodyPresence presence = new BodyPresence();
    }

    public static Object newPresence() { return new PresenceTracker(); }

    public static void resetPresence(Object trackerObj) {
        if (trackerObj instanceof PresenceTracker p) p.presence.reset();
    }

    /**
     * Same call shape as MuseOverlay.presenceTick. Note that {@code outcome} is a boolean: the
     * production caller passes {@code outcome != PerceptionRules.Outcome.NONE}, collapsing win and loss.
     */
    public static JSONObject presenceTick(Object trackerObj, long nowMs, String activity, String emotion,
                                           boolean speaking, boolean sleeping, boolean conserving, boolean coViewing,
                                           boolean staticScreen, boolean dialogue, boolean tense, boolean userSpeaking,
                                           boolean outcome, boolean audioSalient, boolean sceneChanged,
                                           boolean textChanged, boolean numberChanged) throws Exception {
        PresenceTracker tracker = (PresenceTracker) trackerObj;
        BodyPresence.Motion m = tracker.presence.tick(new BodyPresence.Inputs(nowMs, activity, emotion, speaking,
                sleeping, conserving, coViewing, staticScreen, dialogue, tense, userSpeaking, outcome,
                audioSalient, sceneChanged, textChanged, numberChanged));
        JSONObject out = new JSONObject();
        if (m == null) {
            out.put("motion", "");
        } else {
            out.put("motion", m.animation());
            out.put("tier", m.tier().name());
            out.put("hold_ms", m.holdMs());
            out.put("peek", m.peek());
            out.put("intensity", round4(m.intensity()));
            out.put("reason", m.reason());
        }
        int[] c = tracker.presence.counts();
        out.put("counts", new org.json.JSONArray(new int[]{c[0], c[1], c[2]}));
        return out;
    }

    private static double round4(double v) { return Math.rint(v * 10000.0) / 10000.0; }
}
