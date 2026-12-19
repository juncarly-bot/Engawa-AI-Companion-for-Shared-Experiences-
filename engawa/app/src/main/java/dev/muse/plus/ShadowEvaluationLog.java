package dev.muse.plus;

import android.content.Context;
import dev.engawa.policy.SpontaneousSpeechGate;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Privacy-minimized numeric JSONL log for real-device SHADOW evaluation (Phase 14, SHADOW_EVALUATION_SPEC.md).
 *
 * <p>Allowlist only: schema version, mode SHADOW, random 16-hex session id, sequence, 5-second relative
 * bucket, coarse activity, legacy/distilled decisions + API flags, avoided flag, hint, guard flag, reason
 * category, confidence bin, feature-presence bits, capture level. No raw screen/OCR/ASR/memory text, no app
 * package names, no device/account identifiers, no API payloads, no free-form strings are accepted by this
 * class or its schema. {@code features_q} (extended) is intentionally not written here (minimal level only).</p>
 *
 * <p>Storage contract: app-private directory only; rolling limits 2,000 events or 1 MiB (oldest trimmed in
 * batches); max retention 7 days (checked on construction and before every append); clear on stop/delete/
 * consent withdrawal/mode change; never auto-upload. All methods are synchronized, keep a bounded in-memory
 * mirror of the current file to avoid re-reading it on every append, and swallow I/O errors as fail-safe false
 * so SHADOW logging can never affect the product path.</p>
 */
final class ShadowEvaluationLog {
    static final String PREF_ENABLED = "spontaneousSpeechGateNumericLog";
    static final String DIR_NAME = "shadow-eval";
    static final String FILE_NAME = "shadow_events.jsonl";
    static final String SCHEMA_VERSION = "engawa-shadow-v1";
    static final int MAX_EVENTS = 2000;
    static final long MAX_BYTES = 1024L * 1024L;
    static final long RETENTION_MS = 7L * 24L * 3600L * 1000L;
    static final String DIAGNOSTIC_LEVEL = "minimal";
    private static final int TRIM_BATCH = 100;
    private static final AtomicLong EPOCH = new AtomicLong();

    private static final Set<String> REASONS = Set.of(
            "legacy_mode", "ignore_low_salience_or_cooldown", "silent_tense_immersion",
            "silent_media_dialogue", "silent_reading_focus", "silent_pacing_presence",
            "silent_budget_or_quiet_pref", "speak_foreshadow_payoff", "speak_prediction_outcome",
            "speak_truth_correction", "speak_salient_clear_window", "guard_duplicate_evidence",
            "guard_user_speaking", "guard_budget_or_quiet");
    private static final Set<String> ACTIVITIES = Set.of("video", "game", "reading", "idle", "unknown");

    private final File dir;
    private final File file;
    private final SecureRandom random = new SecureRandom();
    private final LongSupplier wallClock;
    private List<String> cachedLines;
    private long cachedBytes;
    private String sessionId;
    private long sessionStartMs;
    private long seq = 0L;
    /** PS-03: generation at construction. A wipe/mode change bumps EPOCH so surviving writers fail closed. */
    private final long openedEpoch;

    ShadowEvaluationLog(File dir, long sessionStartUptimeMs) {
        this(dir, sessionStartUptimeMs, null, System::currentTimeMillis);
    }

    ShadowEvaluationLog(File dir, long sessionStartUptimeMs, String forcedSessionId, LongSupplier wallClock) {
        this.dir = dir;
        this.file = new File(dir, FILE_NAME);
        this.wallClock = wallClock == null ? System::currentTimeMillis : wallClock;
        this.openedEpoch = EPOCH.get();
        this.sessionStartMs = sessionStartUptimeMs;
        this.sessionId = forcedSessionId != null && forcedSessionId.matches("[a-f0-9]{16}")
                ? forcedSessionId : randomSessionId();
        cleanupExpired();
    }

    static File dirFor(Context context) {
        return new File(context.getFilesDir(), DIR_NAME);
    }

    static boolean enabled(boolean debugBuild, SpontaneousSpeechGate.Mode mode, boolean pref) {
        return debugBuild && mode == SpontaneousSpeechGate.Mode.SHADOW && pref;
    }

    /** Incremented when the gate mode/opt-in/wipe changes so surviving in-memory writers are discarded. */
    static long epoch() { return EPOCH.get(); }

    static void bumpEpoch() { EPOCH.incrementAndGet(); }

    private String randomSessionId() {
        byte[] b = new byte[8];
        random.nextBytes(b);
        StringBuilder sb = new StringBuilder(16);
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02x", x & 0xff));
        return sb.toString();
    }

    private void ensureCache() {
        if (cachedLines != null) return;
        cachedLines = new ArrayList<>();
        cachedBytes = 0L;
        if (!file.isFile()) return;
        try {
            for (String s : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                if (s.isEmpty()) continue;
                cachedLines.add(s);
                cachedBytes += s.getBytes(StandardCharsets.UTF_8).length + 1L;
            }
        } catch (IOException | RuntimeException ignored) {
            cachedLines = new ArrayList<>();
            cachedBytes = 0L;
        }
    }

    /** Starts a new local session id/sequence; counters are reset separately by the caller. */
    synchronized void resetSession(long sessionStartUptimeMs) {
        this.sessionId = randomSessionId();
        this.sessionStartMs = sessionStartUptimeMs;
        this.seq = 0L;
    }

    synchronized int pendingSequence() { return (int) seq; }

    synchronized String sessionId() { return sessionId; }

    /**
     * Builds and appends one minimal record from the SHADOW outcome and the separately inferred distilled
     * outcome (same features snapshot). Returns false on rejection/IO error; never throws.
     */
    synchronized boolean append(SpontaneousSpeechGate.Outcome shadowOutcome,
                                SpontaneousSpeechGate.Outcome distilledOutcome,
                                int featurePresenceBits,
                                String activityCoarse,
                                long nowUptimeMs) {
        if (shadowOutcome == null || distilledOutcome == null) return false;
        if (shadowOutcome.mode() != SpontaneousSpeechGate.Mode.SHADOW) return false;
        if (EPOCH.get() != openedEpoch) return false; // cleared/wiped generation: never append or resurrect
        cleanupExpired();
        try {
            long tBucket = Math.max(0L, (nowUptimeMs - sessionStartMs) / 5000L);
            String legacyDecision = shadowOutcome.decision().name();
            String distilledDecision = distilledOutcome.decision().name();
            boolean legacyCall = shadowOutcome.decision() == SpontaneousSpeechGate.Decision.SPEAK;
            boolean distilledCall = distilledOutcome.decision() == SpontaneousSpeechGate.Decision.SPEAK;
            boolean avoided = legacyCall && !distilledCall;
            String hint = distilledOutcome.embodiedHint() == null
                    ? SpontaneousSpeechGate.EmbodiedHint.NONE.name() : distilledOutcome.embodiedHint().name();
            if (distilledOutcome.decision() != SpontaneousSpeechGate.Decision.SILENT_EMBODIED) {
                hint = SpontaneousSpeechGate.EmbodiedHint.NONE.name();
            } else if (SpontaneousSpeechGate.EmbodiedHint.NONE.name().equals(hint)) {
                // Cannot happen for a real inferDistilled SILENT outcome; skip rather than invent a hint.
                return false;
            }
            String reason = distilledOutcome.reasonCode() == null ? "legacy_mode" : distilledOutcome.reasonCode();
            if (!REASONS.contains(reason)) reason = "legacy_mode";
            String act = activityCoarse == null ? "unknown" : activityCoarse;
            if (!ACTIVITIES.contains(act)) act = "unknown";
            int bits = Math.max(0, Math.min(31, featurePresenceBits));
            float maxProb = 0f;
            float[] probs = distilledOutcome.probs();
            if (probs != null) for (float p : probs) if (Float.isFinite(p)) maxProb = Math.max(maxProb, p);
            int confidenceBin = Math.max(0, Math.min(10, (int) Math.round(Math.max(0f, Math.min(1f, maxProb)) * 10.0)));
            long thisSeq = seq++;
            String line = String.format(Locale.ROOT,
                    "{\"schema_version\":\"%s\",\"gate_mode\":\"SHADOW\",\"session_id\":\"%s\",\"seq\":%d,"
                            + "\"t_bucket_5s\":%d,\"activity_coarse\":\"%s\",\"legacy_decision\":\"%s\","
                            + "\"distilled_decision\":\"%s\",\"legacy_call_api\":%s,\"distilled_call_api\":%s,"
                            + "\"avoided_api\":%s,\"distilled_hint\":\"%s\",\"guard_triggered\":%s,"
                            + "\"reason_category\":\"%s\",\"confidence_bin\":%d,\"feature_presence_bits\":%d,"
                            + "\"diagnostic_capture_level\":\"minimal\"}",
                    SCHEMA_VERSION, sessionId, thisSeq, tBucket, act, legacyDecision, distilledDecision,
                    legacyCall, distilledCall, avoided, hint, distilledOutcome.guardTriggered(),
                    reason, confidenceBin, bits);
            byte[] lineBytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
            if (lineBytes.length > MAX_BYTES) return false;
            if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) return false;
            ensureCache();
            if (!cachedLines.isEmpty() && !file.isFile()) {
                // The file was removed externally (clear/clearAll): never resurrect stale cached lines.
                cachedLines = new ArrayList<>();
                cachedBytes = 0L;
            }
            // Respect both caps before appending: drop the oldest lines in small batches so the
            // rewrite cost is amortized (file stays <= 2000 events / 1 MiB at every point).
            boolean trimmed = false;
            while (!cachedLines.isEmpty()
                    && (cachedLines.size() >= MAX_EVENTS || cachedBytes + lineBytes.length > MAX_BYTES)) {
                int batch = Math.min(cachedLines.size(), TRIM_BATCH);
                for (int k = 0; k < batch; k++) {
                    cachedBytes -= cachedLines.get(k).getBytes(StandardCharsets.UTF_8).length + 1L;
                }
                cachedLines = new ArrayList<>(cachedLines.subList(batch, cachedLines.size()));
                trimmed = true;
            }
            if (cachedLines.size() >= MAX_EVENTS || cachedBytes + lineBytes.length > MAX_BYTES) {
                return false; // cannot even fit one new line under caps
            }
            if (trimmed) {
                writeAll(cachedLines, line);
            } else {
                Files.write(file.toPath(), lineBytes,
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            }
            cachedLines.add(line);
            cachedBytes += lineBytes.length;
            return true;
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    private void writeAll(List<String> oldLines, String newLine) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (String s : oldLines) sb.append(s).append('\n');
        sb.append(newLine).append('\n');
        Path tmp = new File(dir, FILE_NAME + ".tmp").toPath();
        Files.write(tmp, sb.toString().getBytes(StandardCharsets.UTF_8));
        try {
            Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    synchronized void clear() {
        try {
            if (file.exists()) file.delete();
            File tmp = new File(dir, FILE_NAME + ".tmp");
            if (tmp.exists()) tmp.delete();
        } catch (RuntimeException ignored) {}
        cachedLines = new ArrayList<>();
        cachedBytes = 0L;
        seq = 0L;
        sessionId = randomSessionId();
        sessionStartMs = 0L;
    }

    synchronized void cleanupExpired() {
        try {
            if (file.isFile() && wallClock.getAsLong() - file.lastModified() > RETENTION_MS) {
                file.delete();
                cachedLines = null;
                cachedBytes = 0L;
            }
        } catch (RuntimeException ignored) {}
    }

    static void clearAll(File dir) {
        if (dir == null) return;
        try {
            File f = new File(dir, FILE_NAME);
            if (f.exists()) f.delete();
            File tmp = new File(dir, FILE_NAME + ".tmp");
            if (tmp.exists()) tmp.delete();
        } catch (RuntimeException ignored) {}
    }
}
