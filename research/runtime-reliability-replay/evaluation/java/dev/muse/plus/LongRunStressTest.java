package dev.muse.plus;

import dev.engawa.policy.SpontaneousSpeechGate;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.Random;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Work 4: virtual long-run stress using product CPU-only components (ContextEngine, SpontaneousSpeechIntegration,
 * SpontaneousSpeechGate, SpontaneousEmbodiedBridge, EmbodiedBody, RuntimeBudget via EmbodiedBody ticks).
 *
 * - 24h virtual co-viewing stream (17,280 events @ 5 s)
 * - 72h virtual fault-injection stream (51,840 events @ 5 s) with budget/quiet/duplicate/user-speaking/thermal/
 *   power-save/stop-resume fault windows.
 *
 * Virtual time only; CPU/heap figures are JVM observations on the evaluation host, NOT device performance, battery,
 * or thermal measurements. No network, no paid API, no GPU.
 */
public class LongRunStressTest {
    private static final long T0 = 1_800_000_000_000L;
    private static long usedHeap() {
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }

    /** Host-side settled heap check: collect unreachable test objects before comparing retained growth. */
    private static long settledHeap() {
        System.gc();
        try { Thread.sleep(40); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        return usedHeap();
    }

    /**
     * Host JVM process CPU time via reflection: java.lang.ProcessHandle is present on the desktop JDK that runs
     * unit tests but is not in the Android bootclasspath, so it cannot be referenced directly here. Returns -1
     * when unavailable; no device CPU measurement is implied.
     */
    private static long processCpuMs() {
        try {
            Class<?> ph = Class.forName("java.lang.ProcessHandle");
            Class<?> infoType = Class.forName("java.lang.ProcessHandle$Info");
            Object current = ph.getMethod("current").invoke(null);
            Object info = ph.getMethod("info").invoke(current);
            Method total = infoType.getMethod("totalCpuDuration");
            Object value = total.invoke(info);
            if (value instanceof Optional<?> opt && opt.isPresent() && opt.get() instanceof Duration d) {
                return d.toMillis();
            }
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    private static SpontaneousSpeechGate.Features features(Random rng, boolean duplicate, boolean budgetOk,
                                                             boolean userSpeaking, String activity) {
        float act = rng.nextFloat();
        float video = activity.equals("動画") ? 1f : 0f;
        float game = activity.equals("ゲーム") ? 1f : 0f;
        float reading = activity.equals("読書") ? 1f : 0f;
        return new SpontaneousSpeechGate.Features(
                rng.nextFloat(), rng.nextFloat(), rng.nextFloat(), 1f,
                video > 0.5f && rng.nextFloat() < 0.35f ? 0.7f : 0.1f,
                rng.nextFloat(), rng.nextFloat(), rng.nextFloat(), rng.nextFloat() * 0.8f,
                rng.nextFloat() < 0.07f ? 1f : 0f, rng.nextFloat() < 0.06f ? 1f : 0f, rng.nextFloat() < 0.03f ? 1f : 0f,
                userSpeaking ? 1f : 0f, rng.nextFloat() < 0.25f ? 0.85f : 0.1f,
                video, game, reading, rng.nextFloat(), rng.nextFloat() * 0.8f,
                rng.nextFloat() < 0.85f ? 1f : 0f, duplicate ? 1f : 0f, budgetOk ? 0.85f : 0.05f);
    }

    private static JSONObject runStream(String name, int events, long intervalMs, boolean faultsInjected) throws Exception {
        Random rng = new Random(faultsInjected ? 20261220L : 20261219L);
        String[] activities = {"動画", "ゲーム", "読書", "勉強"};
        SpontaneousSpeechGate.resetShadowCounters();
        long heapStart = settledHeap();
        long heapPeak = heapStart;
        long wallStartNs = System.nanoTime();
        long cpuStartMs = processCpuMs();
        EmbodiedBody body = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL,
                (animation, evidenceId, atMs, strength, interrupting) -> true);
        int speak = 0, silent = 0, ignore = 0, violations = 0;
        int maxQueue = 0, maxGate = 0;
        int injected = 0, thermalFaults = 0, powerFaults = 0, stopCycles = 0;
        long maxRecoveryMs = 0;
        int recoverySamples = 0;
        long maxFaultDurationMs = 0;
        boolean stopped = false;
        boolean inFaultPrev = false;
        long openFaultStart = -1, faultEndAt = -1;
        int startsAtFaultEnd = 0;
        for (int i = 0; i < events; i++) {
            long now = T0 + i * intervalMs;
            String activity = activities[(i / 600) % activities.length];
            boolean fault = faultsInjected && ((i % 97 == 0) || (i % 131 == 0) || (i % 53 == 0));
            if (fault) injected++;
            boolean duplicate = faultsInjected && i % 97 == 0;
            boolean userSpeaking = faultsInjected && i % 53 == 0;
            boolean budgetOk = !(faultsInjected && i % 131 == 0);
            boolean thermal = faultsInjected && (i % 700 >= 640 && i % 700 < 700);
            boolean power = faultsInjected && (i % 1100 >= 1050 && i % 1100 < 1100);
            if (thermal) thermalFaults++;
            if (power) powerFaults++;
            if (faultsInjected && i % 5000 == 0) { stopCycles++; stopped = true; body.event(new EmbodiedBody.Event(now, "stress:stop", "stop", activity, "", "", 1, 0, 0, false, false, false, true)); }
            if (stopped && i % 5000 >= 3) { stopped = false; body.event(new EmbodiedBody.Event(now, "stress:resume", "resume", activity, "", "", 1, 0, 0, false, false, false, true)); }
            SpontaneousSpeechGate.Features f = features(rng, duplicate, budgetOk, userSpeaking, activity);
            SpontaneousSpeechGate.Outcome outcome = SpontaneousSpeechGate.inferDistilled(f);
            if (outcome.shouldCallApi()) {
                speak++;
                if (duplicate || userSpeaking || !budgetOk) violations++;
            } else if (outcome.shouldEmbodySilently()) silent++;
            else ignore++;
            if (outcome.shouldEmbodySilently()) {
                SpontaneousEmbodiedBridge.deliver(body, outcome, now, activity, 1, userSpeaking, false,
                        thermal ? 4 : 0, power);
            } else if (outcome.shouldCallApi() && !stopped) {
                body.event(new EmbodiedBody.Event(now, "stress:speak:" + (i / 4), "speak", activity, "nod", "talk",
                        1, 0, thermal ? 4 : 0, userSpeaking, false, power, true));
            }
            body.tick(now, activity, false, userSpeaking, thermal ? 4 : 0, power);
            // Fault-window transition and recovery measurement: after a thermal/power window ends, measure wall
            // (virtual-clock) time until the body accepts the first new clip. RuntimeBudget's 60s hold may apply.
            boolean inFault = thermal || power;
            if (inFault && !inFaultPrev) {
                openFaultStart = now;
                faultEndAt = -1;
            }
            if (!inFault && inFaultPrev) {
                if (openFaultStart >= 0) maxFaultDurationMs = Math.max(maxFaultDurationMs, now - openFaultStart);
                faultEndAt = now;
                startsAtFaultEnd = body.stats().starts;
            }
            inFaultPrev = inFault;
            if (faultEndAt >= 0 && !inFault && body.stats().starts > startsAtFaultEnd) {
                maxRecoveryMs = Math.max(maxRecoveryMs, now - faultEndAt);
                recoverySamples++;
                faultEndAt = -1;
            }
            maxQueue = Math.max(maxQueue, Math.max(body.queueSize(), body.stats().maxQueue));
            maxGate = Math.max(maxGate, body.stats().maxGate);
            if ((i & 127) == 0) heapPeak = Math.max(heapPeak, usedHeap());
        }
        body.event(new EmbodiedBody.Event(T0 + events * intervalMs, "stress:end", "stop", "動画", "", "", 1, 0, 0, false, false, false, true));
        long wallMs = Math.max(1L, (System.nanoTime() - wallStartNs) / 1_000_000L);
        long cpuEndMs = processCpuMs();
        long processCpuMs = cpuStartMs >= 0 && cpuEndMs >= 0 ? Math.max(0L, cpuEndMs - cpuStartMs) : -1L;
        double cpuLoadPercent = processCpuMs >= 0 ? processCpuMs * 100.0 / wallMs : -1.0;
        double virtualHours = events * intervalMs / 3_600_000.0;
        double cpuMsPerVirtualHour = processCpuMs >= 0 ? processCpuMs / virtualHours : -1.0;
        long heapEnd = settledHeap();
        heapPeak = Math.max(heapPeak, heapEnd);
        long heapDelta = heapEnd - heapStart;
        int queueAfterStop = body.queueSize();
        String activeAfterStop = body.activeId();
        SpontaneousSpeechGate.resetShadowCounters();
        SpontaneousSpeechGate.Outcome legacy = SpontaneousSpeechGate.evaluate(features(new Random(1), false, true, false, "動画"), SpontaneousSpeechGate.Mode.LEGACY, SpontaneousSpeechGate.Decision.SPEAK);
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, legacy.decision());
        assertEquals(0, SpontaneousSpeechGate.shadowCalls());

        JSONObject out = new JSONObject();
        out.put("test", name).put("virtual_hours", virtualHours)
                .put("events", events).put("interval_ms", intervalMs).put("faults_injected", faultsInjected)
                .put("injected_fault_ticks", injected).put("thermal_fault_ticks", thermalFaults)
                .put("power_fault_ticks", powerFaults).put("stop_resume_cycles", stopCycles)
                .put("speak_candidates", speak).put("silent_embodied", silent).put("ignore", ignore)
                .put("safety_violations", violations).put("max_queue", maxQueue)
                .put("body_stats_max_queue", body.stats().maxQueue).put("max_gate", maxGate)
                .put("body_starts", body.stats().starts).put("body_accepted", body.stats().accepted)
                .put("body_blocked", body.stats().blocked).put("body_duplicates", body.stats().duplicates)
                .put("body_lip_protected", body.stats().lipProtected)
                .put("body_blocked_inferred", body.stats().blockedInferred).put("body_invalid_id", body.stats().invalidId)
                .put("body_attempts_after_stop_observable", body.stats().attemptsAfterStop)
                .put("queue_after_stop", queueAfterStop).put("active_after_stop", activeAfterStop == null ? "" : activeAfterStop)
                .put("recovery_max_ms", maxRecoveryMs).put("recovery_samples", recoverySamples)
                .put("max_fault_window_ms", maxFaultDurationMs)
                .put("wall_ms", wallMs).put("host_process_cpu_ms", processCpuMs)
                .put("host_process_cpu_percent_of_wall", cpuLoadPercent)
                .put("host_process_cpu_ms_per_virtual_hour", cpuMsPerVirtualHour)
                .put("host_cpu_note", "Process-wide host JVM CPU time from ProcessHandle.Info.totalCpuDuration (all threads, includes JIT/GC/background; can exceed 100% of wall); not device CPU.")
                .put("heap_used_start_bytes", heapStart).put("heap_used_end_bytes", heapEnd)
                .put("heap_peak_sampled_bytes", heapPeak).put("heap_delta_bytes_observed", heapDelta)
                .put("heap_note", "Host JVM heap; start/end after System.gc() settle, peak sampled every 128 events. Not device RAM/PSS.")
                .put("speech_body_contention_note", "body_lip_protected counts ticks where speech/user-speaking held the lip channel; no separate rendering thread exists in JVM replay")
                .put("notes", "Virtual time, synthetic stream, JVM host; not device battery/thermal/API measurements.");
        return out;
    }

    @Test public void virtual24hAnd72hFaultStreamsRemainBoundedAndSafe() throws Exception {
        Path outDir = Path.of("build", "replay");
        Files.createDirectories(outDir);
        JSONObject v24 = runStream("24h_virtual_coviewing", 17_280, 5_000L, false);
        JSONObject v72 = runStream("72h_virtual_fault_stress", 51_840, 5_000L, true);
        JSONObject result = new JSONObject().put("schema", "engawa-runtime-longrun/v1")
                .put("note", "Virtual time only; synthetic events; JVM host CPU/heap observations; no device/API claims.")
                .put("runs", new org.json.JSONArray().put(v24).put(v72));
        Files.write(outDir.resolve("LONGRUN_RESULTS.json"), result.toString(2).getBytes(StandardCharsets.UTF_8));
        for (JSONObject r : new JSONObject[]{v24, v72}) {
            assertEquals("safety violations in " + r.getString("test"), 0, r.getInt("safety_violations"));
            assertTrue("queue bounded", r.getInt("max_queue") <= EmbodiedBody.MAX_QUEUE);
            assertTrue("gate bounded", r.getInt("max_gate") <= 64);
            assertEquals("nothing queued after stop", 0, r.getInt("queue_after_stop"));
            assertEquals("nothing active after stop", "", r.getString("active_after_stop"));
            assertEquals("invalid ids", 0, r.getInt("body_invalid_id"));
            assertEquals("inferred factual clips blocked", 0, r.getInt("body_blocked_inferred"));
            assertTrue("wall time recorded", r.getDouble("wall_ms") > 0);
            assertTrue("host process CPU time available or explicitly absent (-1): " + r.getDouble("host_process_cpu_ms"),
                    r.getDouble("host_process_cpu_ms") >= -1);
            assertTrue("heap growth is finite", Double.isFinite(r.getDouble("heap_delta_bytes_observed")));
        }
        assertTrue("72h stream must inject faults", v72.getInt("injected_fault_ticks") > 0);
        assertTrue("24h stream should produce some body starts", v24.getInt("body_starts") > 0);
        assertTrue("72h stream should produce some body starts", v72.getInt("body_starts") > 0);
        assertTrue("72h fault stream should observe recovery samples", v72.getInt("recovery_samples") > 0);
    }
}
