package dev.muse.research.runtime;

import java.util.Locale;

/**
 * Standalone JVM proxy microbenchmarks for the candidate policies.
 * Output format: "JVM_PROXY <case> key=value ...".
 *
 * These numbers are a desktop JVM proxy (OpenJDK 17, Windows x64). They verify the policy
 * state machines and give a relative cost signal for pure-Java logic; they are NOT Android
 * ART / device measurements and must not be reported as battery, thermal or fps evidence.
 */
public final class PrototypeBench {
    private static final String[] PACKAGES = {
            "com.example.game", "com.example.video", "com.example.reader", "com.example.notes",
            "com.android.chrome", "com.spotify.music", "org.mozilla.firefox"
    };

    public static void main(String[] args) {
        benchRuntimeBudget();
        benchEventCoalescer();
        benchRenderCadence();
        benchAudioPool();
        benchOcrGate();
        benchVadGate();
        benchEngineRetention();
        benchPermitCheck();
    }

    private static void benchRuntimeBudget() {
        RuntimeBudget b = new RuntimeBudget(60_000);
        int steps = 0, tiers = 0;
        long t0 = System.nanoTime();
        for (int rep = 0; rep < 200; rep++) {
            for (int i = 0; i < 50_000; i++) {
                int thermal = (i / 5000) % 5;
                boolean save = (i % 17) == 0;
                var out = b.step(i * 100L, new RuntimeBudget.Inputs(thermal, save, 80 - (i % 70), true, false, false));
                steps++;
                if (out.tier() != null) tiers++;
            }
        }
        long ns = System.nanoTime() - t0;
        System.out.printf(Locale.ROOT, "JVM_PROXY runtime_budget steps=%d ns_per_step=%.1f checksum=%d%n",
                steps, (double) ns / steps, tiers);

        // transition trace assertion
        RuntimeBudget t = new RuntimeBudget(60_000);
        var iFull = new RuntimeBudget.Inputs(0, false, 80, true, false, false);
        StringBuilder sb = new StringBuilder();
        sb.append(t.step(0, iFull).tier()).append(',');
        sb.append(t.step(1, new RuntimeBudget.Inputs(1, false, 80, true, false, false)).tier()).append(',');
        sb.append(t.step(2, new RuntimeBudget.Inputs(2, false, 80, true, false, false)).tier()).append(',');
        sb.append(t.step(3, new RuntimeBudget.Inputs(3, false, 80, true, false, false)).tier()).append(',');
        sb.append(t.step(4_000, iFull).tier()).append(',');
        sb.append(t.step(63_000, iFull).tier()).append(',');
        sb.append(t.step(64_000, iFull).tier());
        System.out.println("JVM_PROXY runtime_budget_trace " + sb);
    }

    private static void benchEventCoalescer() {
        // 8 h equivalent at 60 events/s = 1,728,000 events
        int events = 1_728_000;
        long t0 = System.nanoTime();
        EventCoalescer c = new EventCoalescer(250);
        int fired = 0, baseline = 0;
        long now = 0;
        for (int i = 0; i < events; i++) {
            now = i * 1000L / 60L;
            if (c.onEvent(now, PACKAGES[i % PACKAGES.length])) fired++;
            baseline++;
        }
        long ns = System.nanoTime() - t0;
        // tiny sleep-free drain of trailing pending evaluation
        if (c.fireDue(now + 250)) fired++;
        System.out.printf(Locale.ROOT,
                "JVM_PROXY event_coalescer events=%d baseline_schedule_calls=%d coalesced_schedule_calls=%d reduction_pct=%.2f ns_per_event=%.1f%n",
                events, baseline, fired, 100.0 * (baseline - fired) / baseline, (double) ns / events);

        EventCoalescer e = new EventCoalescer(250);
        System.out.println("JVM_PROXY event_coalescer_trace "
                + e.onEvent(0, "a") + "," + e.onEvent(50, "a") + "," + e.onEvent(100, "a") + ","
                + e.onEvent(260, "a") + "," + e.fireDue(300));
    }

    private static void benchRenderCadence() {
        // 8 h of idle screen-on with 2% motion time, static idle after 10 s without state changes
        long t0 = System.nanoTime();
        long totalMs = 8L * 3600 * 1000;
        long baseFrames = 0, candFrames = 0;
        long period = 3000; // state change every 3 s -> idle_static rarely true in active periods
        RuntimeBudget budget = new RuntimeBudget();
        RuntimeBudget.Outputs full = new RuntimeBudget().step(0, new RuntimeBudget.Inputs(0, false, 80, true, false, false));
        double baseAcc = 0, candAcc = 0;
        long lastChange = 0;
        for (long now = 0; now < totalMs; now += 100) {
            boolean motion = ((now / 1000) % 50) < 1; // 2 % motion
            if (now % period == 0) lastChange = now;
            boolean idleStatic = now - lastChange >= RenderCadence.STATIC_IDLE_MS;
            baseAcc += 100.0 / RenderCadence.baselineIntervalMs(motion);
            candAcc += 100.0 / RenderCadence.intervalMs(full, motion, idleStatic, false, 80, true);
            while (baseAcc >= 1) { baseFrames++; baseAcc -= 1; }
            while (candAcc >= 1) { candFrames++; candAcc -= 1; }
        }
        long ns = System.nanoTime() - t0;
        System.out.printf(Locale.ROOT,
                "JVM_PROXY render_cadence hours=8 active_period_3s baseline_draws=%d candidate_draws=%d reduction_pct=%.2f eval_ns_per_tick=%.1f%n",
                baseFrames, candFrames, 100.0 * (baseFrames - candFrames) / baseFrames, (double) ns / (totalMs / 100));

        // pure idle (no state change for 8 h) and staged thermal intervals
        double baseIdle = 0, candIdle = 0;
        for (long now = 0; now < 600_000; now += 100) {
            baseIdle += 0.1 / (RenderCadence.baselineIntervalMs(false) / 1000.0);
            candIdle += 0.1 / (RenderCadence.intervalMs(full, false, now >= 10_000, false, 80, true) / 1000.0);
        }
        StringBuilder iv = new StringBuilder();
        for (int thermal : new int[]{0, 1, 2, 3}) {
            RuntimeBudget.Outputs o = new RuntimeBudget().step(0, new RuntimeBudget.Inputs(thermal, false, 80, true, false, false));
            iv.append(thermal).append(':').append(RenderCadence.intervalMs(o, false, true, false, 80, true)).append(' ');
        }
        System.out.printf(Locale.ROOT,
                "JVM_PROXY render_idle_10min baseline_draws=%.0f candidate_draws=%.0f reduction_pct=%.2f thermal_idle_static_ms=[%s]%n",
                baseIdle, candIdle, 100.0 * (baseIdle - candIdle) / baseIdle, iv.toString().trim());
    }

    private static void benchAudioPool() {
        int cycles = 4_000_000;
        AudioBlockPool pool = new AudioBlockPool(24);
        long t0 = System.nanoTime();
        long sink = 0;
        for (int i = 0; i < cycles; i++) {
            short[] b = pool.acquire();
            b[0] = (short) i;
            sink += b[0];
            pool.release(b);
        }
        long ns = System.nanoTime() - t0;
        System.gc();
        long t1 = System.nanoTime();
        long sink2 = 0;
        for (int i = 0; i < 1_000_000; i++) {
            short[] b = new short[4000];
            b[0] = (short) i;
            sink2 += b[0];
        }
        long nsAlloc = System.nanoTime() - t1;
        System.out.printf(Locale.ROOT,
                "JVM_PROXY audio_pool pool_cycles=%d pool_ns_per_op=%.2f overflow_allocs=%d pool_bytes=%d baseline_alloc_cycles=1000000 baseline_alloc_ns_per_op=%.2f pool_8h_blocks=115200 baseline_8h_alloc_bytes=%d checksum=%d%n",
                cycles, (double) ns / cycles, pool.overflowAllocations(), pool.capacity() * 4000 * 2,
                (double) nsAlloc / 1_000_000, 115_200L * 4000 * 2, sink + sink2);
    }

    private static void benchOcrGate() {
        OcrReuseGate g = new OcrReuseGate();
        int decisions = 2_000_000, runs = 0;
        long t0 = System.nanoTime();
        for (int i = 0; i < decisions; i++) {
            boolean changed = (i % 5) == 0;      // 1 in 5 captures has a visual change
            if (g.shouldRunOcr(i * 1000L, changed, true)) runs++;
        }
        long ns = System.nanoTime() - t0;
        System.out.printf(Locale.ROOT,
                "JVM_PROXY ocr_gate decisions=%d ocr_runs=%d skip_pct=%.2f ns_per_decision=%.2f%n",
                decisions, runs, 100.0 * (decisions - runs) / decisions, (double) ns / decisions);
    }

    private static void benchVadGate() {
        VadSilenceGate g = new VadSilenceGate();
        int blocks = 4_000_000, bypassed = 0, skippedWindows = 0;
        long t0 = System.nanoTime();
        for (int i = 0; i < blocks; i++) {
            float peak = (i % 10 == 0) ? 0.2f : 0.0002f; // 90 % digital-silence blocks
            if (g.onBlock(peak)) {
                bypassed++;
                skippedWindows += 8; // ~7.8 Silero windows per 250 ms block
            }
        }
        long ns = System.nanoTime() - t0;
        System.out.printf(Locale.ROOT,
                "JVM_PROXY vad_gate blocks=%d silence_bypass_blocks=%d (%.1f%%) silero_windows_skipped=%d ns_per_block=%.2f%n",
                blocks, bypassed, 100.0 * bypassed / blocks, skippedWindows, (double) ns / blocks);
    }

    private static void benchEngineRetention() {
        EngineRetention r = new EngineRetention(300_000);
        long now = 0;
        int sessions = 0;
        // 8 h mixed life: 19 sessions, half short pauses (< 5 min), half long (screen off > 5 min)
        r.startSession(now);
        for (int s = 1; s < 19; s++) {
            long pause = (s % 2 == 0) ? 90_000 : 900_000;
            now += 120_000 + pause;
            r.pause(now - pause);
            r.tick(now - pause + Math.min(pause, 300_000) + 1);
            boolean needLoad = r.startSession(now);
            if (needLoad) sessions++;
        }
        System.out.printf(Locale.ROOT,
                "JVM_PROXY engine_retention sessions=19 baseline_loads=19 retention_loads=%d reused_resumes=%d unloads=%d%n",
                r.loads(), r.reusedResumes(), r.unloads());
    }

    private static void benchPermitCheck() {
        PermitCheck pc = new PermitCheck("com.example.game,com.example.video,com.example.reader,com.example.notes");
        int n = 1_000_000;
        // warm up
        for (int i = 0; i < 50_000; i++) {
            pc.baseline(PACKAGES[i % PACKAGES.length], "com.example.game,com.example.video,com.example.reader,com.example.notes", "");
            pc.cached(PACKAGES[i % PACKAGES.length]);
        }
        long t0 = System.nanoTime();
        int hits = 0;
        for (int i = 0; i < n; i++) {
            if (pc.baseline(PACKAGES[i % PACKAGES.length], "com.example.game,com.example.video,com.example.reader,com.example.notes", "")) hits++;
        }
        long nsBase = System.nanoTime() - t0;
        long t1 = System.nanoTime();
        int hits2 = 0;
        for (int i = 0; i < n; i++) {
            if (pc.cached(PACKAGES[i % PACKAGES.length])) hits2++;
        }
        long nsCached = System.nanoTime() - t1;
        long t2 = System.nanoTime();
        int hits3 = 0;
        for (int i = 0; i < n; i++) {
            if (pc.memoized(PACKAGES[i % PACKAGES.length])) hits3++;
        }
        long nsMemo = System.nanoTime() - t2;
        System.out.printf(Locale.ROOT,
                "JVM_PROXY permit_check calls=%d baseline_ns_per_call=%.1f regex_cache_ns_per_call=%.1f memoized_ns_per_call=%.1f speedup_memoized=%.1fx hits=%d/%d/%d%n",
                n, (double) nsBase / n, (double) nsCached / n, (double) nsMemo / n,
                (double) nsBase / nsMemo, hits, hits2, hits3);
    }
}
