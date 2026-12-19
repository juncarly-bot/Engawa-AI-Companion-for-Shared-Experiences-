package dev.muse.plus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 12 embodied-intelligence virtual-time load / richness comparison (JVM only; real-device PSS/FPS/battery
 * come from the Android emulator trial and remain unverified on hardware).
 *
 * Virtual 24 h at 60 Hz for B and HYBRID: event handling p50/p95/p99, accepted starts / sequence beats / idle,
 * bounded queue (<=4) and evidence gate (<=64), bounded internal log, and no stop/resume delayed firing.
 */
public class EmbodiedBodyPerformanceTest {
    static final class Counter implements EmbodiedBody.Presenter {
        int starts, interruptions;
        long lastStart = -1;
        @Override public boolean present(String animation, String evidenceId, long atMs, float strength, boolean interrupting) {
            starts++;
            if (interrupting) interruptions++;
            lastStart = atMs;
            return true;
        }
    }

    record Template(String kind, String semantic, String emotion, String activity) {}

    static List<Template> templates() {
        return List.of(
                new Template("win", "win", "win", "ゲーム"),
                new Template("tense", "tense", "tense", "ゲーム"),
                new Template("win", "win", "win", "ゲーム"),
                new Template("loss", "lose", "loss", "ゲーム"),
                new Template("flash", "curious_lean", "interesting", "動画"),
                new Template("reveal", "realization", "interesting", "動画"),
                new Template("right", "nod", "win", "ゲーム"),
                new Template("wrong", "surprise", "confused", "動画"),
                new Template("checked", "realization", "relief", "勉強"),
                new Template("sad", "sad", "sad", "映画"),
                new Template("reunion", "moved", "moved", "映画"),
                new Template("funny", "laugh_shoulder", "funny", "映画"),
                new Template("sound", "startled", "surprise", "ホラー"),
                new Template("line", "nod", "talk", "映画"),
                new Template("music", "head_bob", "music", "音楽"),
                new Template("flash", "book_react", "interesting", "読書"),
                new Template("flash", "curious_lean", "interesting", "読書"),
                new Template("prepare", "", "", "動画"),
                new Template("speak", "", "talk", "動画"),
                new Template("urgent", "startled", "surprise", "動画"),
                new Template("return", "", "", "動画"),
                new Template("flash", "explain", "interesting", "勉強"),
                new Template("unknown", "", "", "鑑賞"),
                new Template("flash", "debate", "interesting", "読書")
        );
    }

    static final class Run {
        long ticks, starts, sequenceClips, idleStarts, duplicates, conflicts, blocked, earlyCuts, lipProtected,
                deferred, invalidId, attemptsAfterStop, maxQueue, maxGate, wallMs;
        double p50Ns, p95Ns, p99Ns, meanNs, peakResidual;
        long eventSamples;
        String summary() {
            return String.format(Locale.ROOT,
                    "ticks=%d events=%d p50ns=%.0f p95ns=%.0f p99ns=%.0f meanNs=%.0f starts=%d seq=%d idle=%d "
                            + "duplicates=%d conflicts=%d blocked=%d earlyCuts=%d lipProtected=%d deferred=%d "
                            + "invalid=%d maxQueue=%d maxGate=%d residual=%.3f wallMs=%d",
                    ticks, eventSamples, p50Ns, p95Ns, p99Ns, meanNs, starts, sequenceClips, idleStarts, duplicates,
                    conflicts, blocked, earlyCuts, lipProtected, deferred, invalidId, maxQueue, maxGate, peakResidual, wallMs);
        }
    }

    static Run run24h(EmbodiedBody.Mode mode, boolean injectStopEachHour) {
        Run run = new Run();
        Counter counter = new Counter();
        EmbodiedBody engine = new EmbodiedBody(mode, EmbodiedBody.Preference.NORMAL, counter);
        List<Template> templates = templates();
        long[] samples = new long[100_000];
        int sampleCount = 0;
        long nextEvent = 1500, t0 = System.nanoTime();
        int cycle = 0, eventSeq = 0;
        boolean stoppedHour = false;
        long stoppedUntil = -1;
        final long ticks = 24L * 3600 * 60;
        for (long f = 0; f < ticks; f++) {
            long t = f * 1000L / 60; // virtual ms
            // Every hour: stop, wait 10 virtual seconds during which no presentation may start, then resume.
            if (injectStopEachHour && t > 0 && t % 3_600_000L == 0 && !stoppedHour) {
                engine.event(new EmbodiedBody.Event(t, "stop-" + (t / 3_600_000L), "stop", "鑑賞", "", "", 0, 0, 0,
                        false, false, false, true));
                stoppedHour = true;
                stoppedUntil = t + 10_000;
            }
            if (t >= nextEvent) {
                if (stoppedHour && t >= stoppedUntil) {
                    engine.event(new EmbodiedBody.Event(t, "resume-" + (t / 3_600_000L), "resume", "鑑賞", "", "", 0, 0,
                            0, false, false, false, true));
                    stoppedHour = false;
                }
                Template tp = templates.get(cycle % templates.size());
                String evidence = "p" + mode.ordinal() + "-" + (eventSeq++);
                long start = System.nanoTime();
                engine.event(new EmbodiedBody.Event(t, evidence, tp.kind(), tp.activity(), tp.semantic(), tp.emotion(),
                        1, 0, 0, false, false, false, true));
                long ns = System.nanoTime() - start;
                if (sampleCount < samples.length) samples[sampleCount++] = ns;
                // Deliberate duplicate of the same common event ID 500 ms later: must never present again.
                if (eventSeq % 11 == 0) {
                    engine.event(new EmbodiedBody.Event(t + 500, evidence, tp.kind(), tp.activity(), tp.semantic(),
                            tp.emotion(), 1, 0, 0, false, false, false, true));
                }
                nextEvent = t + 3000 + (eventSeq % 5) * 700;
                cycle++;
            }
            if (injectStopEachHour && stoppedHour && t >= stoppedUntil) {
                engine.event(new EmbodiedBody.Event(t, "resume-" + (t / 3_600_000L), "resume", "鑑賞", "", "", 0, 0,
                        0, false, false, false, true));
                stoppedHour = false;
            }
            engine.frame(t);
            run.ticks++;
        }
        run.wallMs = (System.nanoTime() - t0) / 1_000_000L;
        Arrays.sort(samples, 0, sampleCount);
        run.eventSamples = sampleCount;
        if (sampleCount > 0) {
            run.p50Ns = samples[(int) (sampleCount * .50)];
            run.p95Ns = samples[Math.min(sampleCount - 1, (int) Math.ceil(sampleCount * .95))];
            run.p99Ns = samples[Math.min(sampleCount - 1, (int) Math.ceil(sampleCount * .99))];
            long sum = 0;
            for (int i = 0; i < sampleCount; i++) sum += samples[i];
            run.meanNs = sum / (double) sampleCount;
        }
        EmbodiedBody.Stats st = engine.stats();
        run.starts = counter.starts;
        run.sequenceClips = st.sequenceClips;
        run.idleStarts = st.idleStarts;
        run.duplicates = st.duplicates;
        run.conflicts = st.conflicts;
        run.blocked = st.blocked;
        run.earlyCuts = st.earlyCuts;
        run.lipProtected = st.lipProtected;
        run.deferred = st.deferred;
        run.invalidId = st.invalidId;
        run.attemptsAfterStop = st.attemptsAfterStop;
        run.maxQueue = st.maxQueue;
        run.maxGate = st.maxGate;
        run.peakResidual = st.peakResidual;
        return run;
    }

    @Test public void virtual24HoursLatencyRichnessAndBoundsForBAndHybrid() {
        // Warm up the JIT with a short run (not included in reported numbers).
        run24h(EmbodiedBody.Mode.HYBRID, false);
        Run b = run24h(EmbodiedBody.Mode.B, false);
        Run h = run24h(EmbodiedBody.Mode.HYBRID, false);
        System.out.println("EngawaEmbodied perf24h B " + b.summary());
        System.out.println("EngawaEmbodied perf24h HYBRID " + h.summary());
        assertEquals("B has no compound tails", 0, b.sequenceClips);
        assertTrue("HYBRID adds compound/afterglow beats: " + h.sequenceClips, h.sequenceClips > 1000);
        assertTrue("HYBRID has more presentations than B: " + h.starts + " vs " + b.starts, h.starts > b.starts);
        assertTrue("HYBRID accepted reactions", h.starts > 5000);
        // Dense event traffic keeps the following-afterglow sequences busy, so idle fills fewer free gaps than B;
        // total expression richness is still higher (starts + sequence beats). Idle must remain alive and bounded.
        assertTrue("idle remains alive (H=" + h.idleStarts + ", B=" + b.idleStarts + ")",
                h.idleStarts > 20 && b.idleStarts > 20);
        assertTrue("duplicate deliveries were blocked", h.duplicates > 100 && b.duplicates > 100);
        assertTrue("queue bounded to 4: " + h.maxQueue, h.maxQueue <= EmbodiedBody.MAX_QUEUE);
        assertTrue("queue bounded to 4", b.maxQueue <= EmbodiedBody.MAX_QUEUE);
        assertTrue("gate bounded to 64: " + h.maxGate, h.maxGate <= BodyEvidenceGate.CAPACITY);
        assertTrue("gate bounded to 64", b.maxGate <= BodyEvidenceGate.CAPACITY);
        assertEquals("no invalid animation ids", 0, h.invalidId);
        assertEquals("no invalid animation ids", 0, b.invalidId);
        assertEquals("no presenter attempts after stop", 0, h.attemptsAfterStop);
        assertTrue("event handling stays well below a frame budget (p95 HYBRID=" + h.p95Ns + " ns)", h.p95Ns < 1_000_000L);
        assertTrue("event handling p95 B=" + b.p95Ns + " ns", b.p95Ns < 1_000_000L);
        assertTrue("virtual run completes promptly", h.wallMs < 30_000L && b.wallMs < 30_000L);
    }

    @Test public void stopAndResumeDuringLongVirtualRunNeverFireWhileStopped() {
        Run run = run24h(EmbodiedBody.Mode.HYBRID, true);
        System.out.println("EngawaEmbodied perf24h-stop HYBRID " + run.summary());
        assertEquals("no presentation attempt while stopped", 0, run.attemptsAfterStop);
        assertTrue("still produces reactions around stop/resume cycles", run.starts > 1000);
        assertTrue("queue bounded", run.maxQueue <= EmbodiedBody.MAX_QUEUE);
        assertTrue("gate bounded", run.maxGate <= BodyEvidenceGate.CAPACITY);
    }

    static int idleStarts(float rate, long ticks) {
        int[] starts = {0};
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID,
                new EmbodiedBody.Preference(true, 1, 1, rate),
                (animation, evidenceId, atMs, strength, interrupting) -> { starts[0]++; return true; });
        engine.tick(0, "鑑賞", false, false, 0, false);
        for (long f = 1; f <= ticks; f++) engine.frame(f * 1000L / 60);
        return starts[0];
    }

    @Test public void idleCadenceFollowsConfirmedFrequencyPreference() {
        long hour = 3600L * 60;
        int zero = idleStarts(0f, hour);
        int low = idleStarts(.45f, 6 * hour);
        int normal = idleStarts(1f, 6 * hour);
        int high = idleStarts(1.45f, 6 * hour);
        System.out.println("EngawaEmbodied idleCadence zero=" + zero + " low(6h)=" + low + " normal=" + normal + " high=" + high);
        assertEquals("explicit frequency 0 disables idle", 0, zero);
        assertTrue("low frequency fewer idle starts: " + low, low >= 1);
        assertTrue("higher frequency increases idle starts: " + low + " < " + normal + " < " + high,
                low < normal && normal < high);
    }
}
