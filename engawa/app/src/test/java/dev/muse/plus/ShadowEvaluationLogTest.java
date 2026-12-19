package dev.muse.plus;

import dev.engawa.policy.SpontaneousSpeechGate;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 14 privacy-minimized SHADOW numeric log tests (SHADOW_EVALUATION_SPEC.md, schema engawa-shadow-v1).
 * Validates the allowlisted 17-key minimal record, semantic consistency rules, caps (2,000 events / 1 MiB),
 * 7-day retention, clear/reset semantics and concurrent appends. Also leaves a sample JSONL under
 * app/build/phase14/shadow_sample.jsonl so the Python reference validator can cross-check the same bytes.
 */
public class ShadowEvaluationLogTest {
    private static final float[] TENSE = {
            0.88f, 0.6f, 0.85f, 1f, 0.65f, 0.85f, 0.92f, 0.8f, 0.45f, 0f, 0f, 0f,
            0f, 0.92f, 1f, 0f, 0f, 0.9f, 0.1f, 1f, 0f, 0.9f};
    private static final float[] PAYOFF = {
            0.25f, 0.2f, 0.15f, 1f, 0.05f, 0.80f, 0.55f, 0.75f, 0.85f, 1f, 0f, 0f,
            0f, 0.05f, 1f, 0f, 0f, 0.95f, 0.1f, 1f, 0f, 0.9f};
    private static final float[] GAME_SURPRISE = {
            0.85f, 0.75f, 0.8f, 1f, 0.1f, 0.9f, 0.8f, 0.8f, 0.5f, 0f, 0f, 0f,
            0f, 0.1f, 0f, 1f, 0f, 0.9f, 0.1f, 1f, 0f, 0.85f};
    private static final float[] DUP = {
            0.88f, 0.6f, 0.85f, 1f, 0.65f, 0.85f, 0.92f, 0.8f, 0.45f, 0f, 0f, 0f,
            0f, 0.92f, 1f, 0f, 0f, 0.9f, 0.1f, 1f, 1f, 0.9f};

    private static final Set<String> REQUIRED = Set.of(
            "schema_version", "gate_mode", "session_id", "seq", "t_bucket_5s", "activity_coarse",
            "legacy_decision", "distilled_decision", "legacy_call_api", "distilled_call_api", "avoided_api",
            "distilled_hint", "guard_triggered", "reason_category", "confidence_bin", "feature_presence_bits",
            "diagnostic_capture_level");
    private static final Set<String> DECISIONS = Set.of("IGNORE", "SILENT_EMBODIED", "SPEAK");
    private static final Set<String> HINTS = Set.of("NONE", "ATTENTIVE_TENSE", "NOD_LISTENING", "QUIET_EMPATHY",
            "SURPRISE_GLANCE", "COOLDOWN_PRESENCE");
    private static final Set<String> REASONS = Set.of(
            "legacy_mode", "ignore_low_salience_or_cooldown", "silent_tense_immersion",
            "silent_media_dialogue", "silent_reading_focus", "silent_pacing_presence",
            "silent_budget_or_quiet_pref", "speak_foreshadow_payoff", "speak_prediction_outcome",
            "speak_truth_correction", "speak_salient_clear_window", "guard_duplicate_evidence",
            "guard_user_speaking", "guard_budget_or_quiet");
    private static final Set<String> ACTIVITIES = Set.of("video", "game", "reading", "idle", "unknown");

    private final List<File> tempDirs = new ArrayList<>();

    @Before public void reset() {
        SpontaneousSpeechGate.resetShadowCounters();
    }

    @After public void cleanup() {
        for (File d : tempDirs) deleteTree(d);
    }

    private File tempDir() throws Exception {
        File dir = Files.createTempDirectory("engawa-shadow-test-").toFile();
        tempDirs.add(dir);
        return dir;
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteTree(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private record Pair(SpontaneousSpeechGate.Outcome shadow, SpontaneousSpeechGate.Outcome distilled) {}

    private static Pair pair(float[] vector, SpontaneousSpeechGate.Decision legacy) {
        var f = SpontaneousSpeechGate.Features.fromVector(vector);
        var shadow = SpontaneousSpeechGate.evaluate(f, SpontaneousSpeechGate.Mode.SHADOW, legacy);
        var distilled = SpontaneousSpeechGate.inferDistilled(f);
        return new Pair(shadow, distilled);
    }

    private static List<String> readLines(File dir) throws Exception {
        File file = new File(dir, ShadowEvaluationLog.FILE_NAME);
        if (!file.isFile()) return List.of();
        List<String> lines = new ArrayList<>();
        for (String s : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
            if (!s.isBlank()) lines.add(s);
        }
        return lines;
    }

    /** Java mirror of spontaneous-speech-gate/evaluation/shadow_spec_validate.py (subset used by the app). */
    private static void validate(JSONObject ev) throws Exception {
        Set<String> keys = new HashSet<>();
        for (var it = ev.keys(); it.hasNext(); ) keys.add(it.next());
        assertEquals("allowlisted minimal keys only", REQUIRED, keys);
        assertEquals("engawa-shadow-v1", ev.getString("schema_version"));
        assertEquals("SHADOW", ev.getString("gate_mode"));
        assertTrue("16-hex session id", ev.getString("session_id").matches("^[a-f0-9]{16}$"));
        int seq = ev.getInt("seq");
        assertTrue(seq >= 0 && seq <= 1_000_000_000);
        int bucket = ev.getInt("t_bucket_5s");
        assertTrue(bucket >= 0 && bucket <= 2_000_000_000);
        assertTrue(ACTIVITIES.contains(ev.getString("activity_coarse")));
        String legacy = ev.getString("legacy_decision");
        String distilled = ev.getString("distilled_decision");
        assertTrue(DECISIONS.contains(legacy));
        assertTrue(DECISIONS.contains(distilled));
        boolean legacyCall = ev.getBoolean("legacy_call_api");
        boolean distilledCall = ev.getBoolean("distilled_call_api");
        boolean avoided = ev.getBoolean("avoided_api");
        assertEquals("legacy_call_api == (legacy_decision == SPEAK)", legacy.equals("SPEAK"), legacyCall);
        assertEquals("distilled_call_api == (distilled_decision == SPEAK)", distilled.equals("SPEAK"), distilledCall);
        assertEquals("avoided_api == legacy && !distilled", legacyCall && !distilledCall, avoided);
        String hint = ev.getString("distilled_hint");
        assertTrue(HINTS.contains(hint));
        if (distilled.equals("SILENT_EMBODIED")) assertNotEquals("SILENT must carry a hint", "NONE", hint);
        else assertEquals("non-SILENT hint must be NONE", "NONE", hint);
        ev.getBoolean("guard_triggered");
        assertTrue(REASONS.contains(ev.getString("reason_category")));
        int conf = ev.getInt("confidence_bin");
        assertTrue(conf >= 0 && conf <= 10);
        int bits = ev.getInt("feature_presence_bits");
        assertTrue(bits >= 0 && bits <= 31);
        assertEquals("minimal", ev.getString("diagnostic_capture_level"));
    }

    private static int expectedConfidenceBin(SpontaneousSpeechGate.Outcome distilled) {
        float max = 0f;
        for (float p : distilled.probs()) if (Float.isFinite(p)) max = Math.max(max, p);
        return Math.max(0, Math.min(10, (int) Math.round(Math.max(0f, Math.min(1f, max)) * 10.0)));
    }

    @Test public void eventsMatchEngawaShadowV1AllowlistAndSemanticRules() throws Exception {
        File dir = tempDir();
        long start = 100_000L;
        ShadowEvaluationLog log = new ShadowEvaluationLog(dir, start, "0f1e2d3c4b5a6978", System::currentTimeMillis);

        var p1 = pair(TENSE, SpontaneousSpeechGate.Decision.SPEAK);
        var p2 = pair(PAYOFF, SpontaneousSpeechGate.Decision.IGNORE);
        var p3 = pair(DUP, SpontaneousSpeechGate.Decision.IGNORE);
        var p4 = pair(GAME_SURPRISE, SpontaneousSpeechGate.Decision.SPEAK);
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, p1.distilled().decision());
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, p2.distilled().decision());
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, p3.distilled().decision());
        assertTrue(p3.distilled().guardTriggered());
        assertEquals("guard_duplicate_evidence", p3.distilled().reasonCode());
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, p4.distilled().decision());

        assertTrue(log.append(p1.shadow(), p1.distilled(), 31, "video", start + 12_345L));
        assertTrue(log.append(p2.shadow(), p2.distilled(), 21, "reading", start + 60_001L));
        assertTrue(log.append(p3.shadow(), p3.distilled(), 7, "game", start + 120_000L));
        assertTrue(log.append(p4.shadow(), p4.distilled(), 31, "game", start + 125_000L));
        // Unknown/free-form activity is mapped to "unknown"; malicious text is never written.
        assertTrue(log.append(p1.shadow(), p1.distilled(), 0, "com.secret.package/raw text", start + 130_000L));

        List<String> lines = readLines(dir);
        assertEquals(5, lines.size());
        JSONObject e0 = new JSONObject(lines.get(0));
        validate(e0);
        assertEquals("0f1e2d3c4b5a6978", e0.getString("session_id"));
        assertEquals(0, e0.getInt("seq"));
        assertEquals(2, e0.getInt("t_bucket_5s")); // (12345) / 5000 = 2
        assertEquals("SPEAK", e0.getString("legacy_decision"));
        assertEquals("SILENT_EMBODIED", e0.getString("distilled_decision"));
        assertTrue(e0.getBoolean("legacy_call_api"));
        assertFalse(e0.getBoolean("distilled_call_api"));
        assertTrue(e0.getBoolean("avoided_api"));
        assertEquals("ATTENTIVE_TENSE", e0.getString("distilled_hint"));
        assertFalse(e0.getBoolean("guard_triggered"));
        assertEquals("silent_tense_immersion", e0.getString("reason_category"));
        assertEquals(expectedConfidenceBin(p1.distilled()), e0.getInt("confidence_bin"));
        assertEquals(31, e0.getInt("feature_presence_bits"));
        assertEquals("minimal", e0.getString("diagnostic_capture_level"));

        JSONObject e1 = new JSONObject(lines.get(1));
        validate(e1);
        assertEquals(1, e1.getInt("seq"));
        assertEquals(12, e1.getInt("t_bucket_5s")); // 60001 / 5000 = 12
        assertEquals("IGNORE", e1.getString("legacy_decision"));
        assertEquals("SPEAK", e1.getString("distilled_decision"));
        assertFalse(e1.getBoolean("legacy_call_api"));
        assertTrue(e1.getBoolean("distilled_call_api"));
        assertFalse(e1.getBoolean("avoided_api"));
        assertEquals("NONE", e1.getString("distilled_hint"));
        assertEquals("speak_foreshadow_payoff", e1.getString("reason_category"));
        assertEquals(21, e1.getInt("feature_presence_bits"));

        JSONObject e2 = new JSONObject(lines.get(2));
        validate(e2);
        assertEquals(2, e2.getInt("seq"));
        assertEquals("IGNORE", e2.getString("distilled_decision"));
        assertEquals("NONE", e2.getString("distilled_hint"));
        assertTrue(e2.getBoolean("guard_triggered"));
        assertEquals("guard_duplicate_evidence", e2.getString("reason_category"));
        assertEquals(7, e2.getInt("feature_presence_bits"));

        JSONObject e3 = new JSONObject(lines.get(3));
        validate(e3);
        assertEquals(3, e3.getInt("seq"));
        assertEquals(25, e3.getInt("t_bucket_5s"));
        assertEquals("SPEAK", e3.getString("legacy_decision"));
        assertEquals("SILENT_EMBODIED", e3.getString("distilled_decision"));
        assertTrue(e3.getBoolean("avoided_api"));
        assertEquals("SURPRISE_GLANCE", e3.getString("distilled_hint"));
        assertEquals("silent_pacing_presence", e3.getString("reason_category"));

        JSONObject e4 = new JSONObject(lines.get(4));
        validate(e4);
        assertEquals("unknown", e4.getString("activity_coarse"));
        String raw = String.join("\n", lines);
        for (String forbidden : List.of("com.secret.package", "raw text", "features_q", "本人確認", "123456",
                "@example.com", "ocr_text", "speech_text", "sample.app")) {
            assertFalse("raw log must not contain " + forbidden, raw.contains(forbidden));
        }

        // Non-SHADOW diagnostics are rejected before touching the file.
        assertFalse(log.append(p1.distilled(), p1.distilled(), 0, "video", start));
        assertFalse(log.append(null, p1.distilled(), 0, "video", start));
        assertFalse(log.append(p1.shadow(), null, 0, "video", start));
        assertEquals(5, readLines(dir).size());

        // Copy the validated sample so the Python schema validator can check the same JSONL bytes.
        File sample = new File("build/phase14/shadow_sample.jsonl");
        assertTrue(sample.getParentFile().isDirectory() || sample.getParentFile().mkdirs());
        Files.copy(new File(dir, ShadowEvaluationLog.FILE_NAME).toPath(), sample.toPath(),
                StandardCopyOption.REPLACE_EXISTING);
    }

    @Test public void enabledOnlyForDebugShadowAndExplicitOptIn() {
        assertTrue(ShadowEvaluationLog.enabled(true, SpontaneousSpeechGate.Mode.SHADOW, true));
        assertFalse(ShadowEvaluationLog.enabled(false, SpontaneousSpeechGate.Mode.SHADOW, true));
        assertFalse(ShadowEvaluationLog.enabled(true, SpontaneousSpeechGate.Mode.SHADOW, false));
        assertFalse(ShadowEvaluationLog.enabled(true, SpontaneousSpeechGate.Mode.LEGACY, true));
        assertFalse(ShadowEvaluationLog.enabled(true, SpontaneousSpeechGate.Mode.DISTILLED, true));
        assertFalse(ShadowEvaluationLog.enabled(true, null, true));
        assertFalse(ShadowEvaluationLog.enabled(false, SpontaneousSpeechGate.Mode.LEGACY, false));
        // Store-less JVM guard path fails closed (no logging without a valid debug SHADOW Store).
        assertFalse(SpontaneousSpeechIntegration.numericLogEnabled(null));
        assertFalse(SpontaneousSpeechIntegration.setDeveloperMode(null, SpontaneousSpeechGate.Mode.SHADOW));
        assertEquals("spontaneousSpeechGateNumericLog", ShadowEvaluationLog.PREF_ENABLED);
        assertEquals("shadow-eval", ShadowEvaluationLog.DIR_NAME);
        assertEquals("shadow_events.jsonl", ShadowEvaluationLog.FILE_NAME);
    }

    @Test public void ringBufferCapsAt2000EventsAndOneMiBWhileDroppingOldest() throws Exception {
        File dir = tempDir();
        long start = 1_000_000L;
        ShadowEvaluationLog log = new ShadowEvaluationLog(dir, start, "fedcba9876543210", System::currentTimeMillis);
        var p = pair(TENSE, SpontaneousSpeechGate.Decision.SPEAK);
        for (int i = 0; i < 2200; i++) {
            assertTrue("append " + i, log.append(p.shadow(), p.distilled(), 31, "video", start + i * 1000L));
        }
        assertEquals(2200, log.pendingSequence());
        File file = new File(dir, ShadowEvaluationLog.FILE_NAME);
        long bytes = Files.size(file.toPath());
        assertTrue("file must stay <= 1 MiB, was " + bytes, bytes <= ShadowEvaluationLog.MAX_BYTES);
        List<String> lines = readLines(dir);
        assertEquals("file must keep at most 2000 events", ShadowEvaluationLog.MAX_EVENTS, lines.size());
        JSONObject first = new JSONObject(lines.get(0));
        JSONObject last = new JSONObject(lines.get(lines.size() - 1));
        validate(first);
        validate(last);
        assertTrue("oldest events must be dropped", first.getInt("seq") > 0);
        assertEquals(2199, last.getInt("seq"));
        assertEquals("seq must stay contiguous after batch trimming", last.getInt("seq") - first.getInt("seq") + 1, lines.size());
        int prev = -1;
        for (String line : lines) {
            int seq = new JSONObject(line).getInt("seq");
            assertTrue("seq strictly increasing", seq > prev);
            prev = seq;
        }
    }

    @Test public void clearResetSessionAndExternalClearNeverResurrectData() throws Exception {
        File dir = tempDir();
        long start = 50_000L;
        ShadowEvaluationLog log = new ShadowEvaluationLog(dir, start, "aaaaaaaaaaaaaaaa", System::currentTimeMillis);
        var p = pair(TENSE, SpontaneousSpeechGate.Decision.SPEAK);
        assertTrue(log.append(p.shadow(), p.distilled(), 31, "video", start + 1_000L));
        assertTrue(log.append(p.shadow(), p.distilled(), 31, "video", start + 6_000L));
        assertEquals("aaaaaaaaaaaaaaaa", log.sessionId());
        assertEquals(2, readLines(dir).size());

        log.clear();
        String afterClear = log.sessionId();
        assertNotEquals("clear must rotate session_id", "aaaaaaaaaaaaaaaa", afterClear);
        assertTrue(afterClear.matches("^[a-f0-9]{16}$"));
        assertEquals(0, log.pendingSequence());
        assertFalse("clear must delete the file", new File(dir, ShadowEvaluationLog.FILE_NAME).exists());
        assertTrue(log.append(p.shadow(), p.distilled(), 31, "video", start + 10_000L));
        List<String> afterAppend = readLines(dir);
        assertEquals(1, afterAppend.size());
        JSONObject e = new JSONObject(afterAppend.get(0));
        validate(e);
        assertEquals(0, e.getInt("seq"));
        assertEquals(afterClear, e.getString("session_id"));

        log.resetSession(200_000L);
        assertNotEquals(afterClear, log.sessionId());
        assertEquals(0, log.pendingSequence());
        assertTrue(log.append(p.shadow(), p.distilled(), 5, "reading", 200_000L + 7_000L));
        List<String> twoSessions = readLines(dir);
        assertEquals(2, twoSessions.size());
        JSONObject second = new JSONObject(twoSessions.get(1));
        validate(second);
        assertEquals(0, second.getInt("seq"));
        assertEquals(1, second.getInt("t_bucket_5s"));
        assertEquals(log.sessionId(), second.getString("session_id"));

        // External clearAll followed by an append on the old instance must not resurrect cached lines.
        ShadowEvaluationLog.clearAll(dir);
        assertFalse(new File(dir, ShadowEvaluationLog.FILE_NAME).exists());
        assertTrue(log.append(p.shadow(), p.distilled(), 1, "game", 200_000L + 12_000L));
        List<String> afterExternal = readLines(dir);
        assertEquals("stale cache must be discarded after external delete", 1, afterExternal.size());
        validate(new JSONObject(afterExternal.get(0)));
        // static clearAll is null-safe and idempotent.
        ShadowEvaluationLog.clearAll(null);
        ShadowEvaluationLog.clearAll(dir);
        ShadowEvaluationLog.clearAll(dir);
        assertFalse(new File(dir, ShadowEvaluationLog.FILE_NAME).exists());
    }

    @Test public void sevenDayRetentionDeletesExpiredLogOnConstructionAndAppend() throws Exception {
        File dir = tempDir();
        AtomicLong wall = new AtomicLong(1_800_000_000_000L);
        long start = 10_000L;
        var p = pair(TENSE, SpontaneousSpeechGate.Decision.SPEAK);
        ShadowEvaluationLog log = new ShadowEvaluationLog(dir, start, null, wall::get);
        assertTrue(log.append(p.shadow(), p.distilled(), 31, "video", start));
        File file = new File(dir, ShadowEvaluationLog.FILE_NAME);
        assertTrue(file.isFile());

        // Exactly 7 days old is still retained (strictly greater than retention expires).
        assertTrue(file.setLastModified(wall.get() - ShadowEvaluationLog.RETENTION_MS));
        new ShadowEvaluationLog(dir, start, null, wall::get);
        assertTrue("boundary 7 days is retained", file.isFile());

        // 1 ms past 7 days: constructor cleanup deletes the file.
        assertTrue(file.setLastModified(wall.get() - ShadowEvaluationLog.RETENTION_MS - 1L));
        ShadowEvaluationLog fresh = new ShadowEvaluationLog(dir, start, null, wall::get);
        assertFalse("expired file must be deleted on startup", file.exists());
        assertEquals(0, fresh.pendingSequence());

        // Append path also enforces retention: old file is deleted before the new record is written.
        assertTrue(fresh.append(p.shadow(), p.distilled(), 31, "video", start + 5_000L));
        assertEquals(1, readLines(dir).size());
        assertTrue(file.setLastModified(wall.get() - ShadowEvaluationLog.RETENTION_MS - 1L));
        assertTrue(fresh.append(p.shadow(), p.distilled(), 31, "video", start + 10_000L));
        List<String> lines = readLines(dir);
        assertEquals("expired record removed before append", 1, lines.size());
        JSONObject only = new JSONObject(lines.get(0));
        validate(only);
        assertEquals(1, only.getInt("seq"));
    }

    @Test public void invalidForcedSessionIdIsReplacedWithRandom16HexAndDenylistTextNeverLogged() throws Exception {
        File dir = tempDir();
        ShadowEvaluationLog log = new ShadowEvaluationLog(dir, 1_000L, "user@example.com/secret", System::currentTimeMillis);
        assertTrue(log.sessionId().matches("^[a-f0-9]{16}$"));
        assertNotEquals("user@example.com/secret", log.sessionId());
        var p = pair(PAYOFF, SpontaneousSpeechGate.Decision.SPEAK);
        assertTrue(log.append(p.shadow(), p.distilled(), 31, "video", 2_000L));
        String raw = String.join("\n", readLines(dir));
        assertFalse(raw.contains("user@example.com"));
        assertFalse(raw.contains("secret"));
        assertTrue(raw.startsWith("{\"schema_version\":\"engawa-shadow-v1\",\"gate_mode\":\"SHADOW\""));
    }

    @Test public void concurrentAppendsAreSynchronizedAndProduceWellFormedJsonl() throws Exception {
        File dir = tempDir();
        long start = 500_000L;
        ShadowEvaluationLog log = new ShadowEvaluationLog(dir, start, null, System::currentTimeMillis);
        var p = pair(TENSE, SpontaneousSpeechGate.Decision.SPEAK);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch go = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            Future<?>[] futures = new Future<?>[4];
            for (int t = 0; t < 4; t++) {
                final int thread = t;
                futures[t] = pool.submit(() -> {
                    try {
                        go.await();
                        for (int i = 0; i < 50; i++) {
                            long now = start + (thread * 100L + i) * 100L;
                            if (!log.append(p.shadow(), p.distilled(), 31, "video", now)) {
                                throw new AssertionError("append failed");
                            }
                        }
                    } catch (Throwable e) { failure.compareAndSet(null, e); }
                });
            }
            go.countDown();
            for (Future<?> f : futures) f.get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertNull("concurrent append failure: " + failure.get(), failure.get());
        List<String> lines = readLines(dir);
        assertEquals(200, lines.size());
        Set<Integer> seqs = new HashSet<>();
        for (String line : lines) {
            JSONObject ev = new JSONObject(line);
            validate(ev);
            assertTrue("seq unique", seqs.add(ev.getInt("seq")));
        }
        assertEquals(200, seqs.size());
        assertTrue(seqs.contains(0) && seqs.contains(199));
    }

    @Test public void wipedEpochFailsClosedAndOldInstanceNeverAppendsAgain() throws Exception {
        File dir = tempDir();
        long start = 80_000L;
        ShadowEvaluationLog log = new ShadowEvaluationLog(dir, start, "bbbbbbbbbbbbbbbb", System::currentTimeMillis);
        var p = pair(TENSE, SpontaneousSpeechGate.Decision.SPEAK);
        assertTrue(log.append(p.shadow(), p.distilled(), 31, "video", start + 1_000L));
        // PS-03: delete-all bumps the SHADOW epoch and clears files; a surviving async writer must fail closed.
        ShadowEvaluationLog.bumpEpoch();
        ShadowEvaluationLog.clearAll(dir);
        assertFalse("old generation writer must not append", log.append(p.shadow(), p.distilled(), 31, "video", start + 6_000L));
        assertFalse("no file is recreated by a stale writer", new File(dir, ShadowEvaluationLog.FILE_NAME).exists());
        assertEquals(1, log.pendingSequence());
        // A writer constructed for the new generation is unaffected.
        ShadowEvaluationLog fresh = new ShadowEvaluationLog(dir, start, "cccccccccccccccc", System::currentTimeMillis);
        assertTrue(fresh.append(p.shadow(), p.distilled(), 31, "video", start + 7_000L));
        assertEquals(1, readLines(dir).size());
    }
}
