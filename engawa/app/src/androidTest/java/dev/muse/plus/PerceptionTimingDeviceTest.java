package dev.muse.plus;

import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 7 item 4 + Phase 8 item 2: parallel audio pipeline latency, frame drops and audio/video time skew on Android
 * 15. Capture thread -> Silero VAD (inline) + bounded YAMNet channel (fast consumer) + bounded ASR channel with a
 * SYNTHETIC slow consumer (~2 s sleep, not SenseVoice) for 30 s of real-time 250 ms blocks. The metric line is marked
 * evidence=pseudo_load so it is never confused with the real-decode test (AsrRealDecodeDeviceTest). Video observation
 * stamps use the 3 s Turbo base; skew is reported for point stamps (old) and utterance spans (Phase 8).
 */
@RunWith(AndroidJUnit4.class)
public class PerceptionTimingDeviceTest {
    private record Timed(short[] pcm, long start, long end) {}

    @Test public void parallelAudioLatencyDropsAndAvSkew() throws Exception {
        var args = InstrumentationRegistry.getArguments();
        boolean model = "true".equals(args.getString("engawaVad")) && "true".equals(args.getString("engawaPcm"));
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SileroVadGate gate = null;
        short[] pcm = null;
        try {
            if (model && Phase7Metrics.installVad(context)) {
                var provider = SileroVad.open(context);
                if (provider != null) { gate = new SileroVadGate(provider); pcm = Phase7Metrics.wavFromDevice(); }
            }
            boolean realModel = gate != null && pcm != null && pcm.length > 16000;
            if (!realModel) {
                pcm = new short[48000];
                for (int i = 0; i < pcm.length; i++) pcm[i] = (short) (Math.sin(2 * Math.PI * 440 * i / 16000.0) * 6000);
            }
            final int blocks = 120, simulatedDecodeMs = 2000;
            var pseudoStats = new AudioPipelineStats(AudioPipelineStats.Evidence.PSEUDO_LOAD, simulatedDecodeMs);
            var yamQ = new AudioFanout<Timed>().channel("yamnet", 8);
            var asrQ = new AudioFanout<Timed>().channel("asr", 2);
            long[] yamLatency = new long[blocks];
            int yamCount = 0, yamMaxDepth = 0;
            List<Long> asrLatency = Collections.synchronizedList(new ArrayList<>());
            var done = new AtomicBoolean();
            var worker = new Thread(() -> {
                try {
                    while (!done.get() || asrQ.depth() > 0) {
                        Timed p = asrQ.poll();
                        if (p == null) { Thread.sleep(40); continue; }
                        Thread.sleep(simulatedDecodeMs); // synthetic slow decode (pseudo load, not SenseVoice)
                        long latency = SystemClock.uptimeMillis() - p.end();
                        asrLatency.add(latency);
                        pseudoStats.delivered(latency, simulatedDecodeMs);
                    }
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }, "phase8-pseudo-asr");
            worker.start();
            long[] video = new long[32];
            long[] blockStarts = new long[blocks], blockEnds = new long[blocks];
            int videoCount = 0;
            long vadTotalNs = 0, vadMaxNs = 0;
            int vadBlocks = 0;
            long start = SystemClock.uptimeMillis(), nextSlot = start, lastVideo = 0;
            for (int i = 0; i < blocks; i++) {
                long now = SystemClock.uptimeMillis();
                if (now < nextSlot) SystemClock.sleep(nextSlot - now);
                nextSlot += 250;
                long blockStart = SystemClock.uptimeMillis();
                if (blockStart - lastVideo >= 3000) { lastVideo = blockStart; if (videoCount < video.length) video[videoCount++] = blockStart; }
                short[] block = new short[4000];
                int from = (i * 4000) % pcm.length;
                for (int k = 0; k < 4000; k++) block[k] = pcm[(from + k) % pcm.length];
                if (gate != null) {
                    long t0 = System.nanoTime();
                    gate.accept(block);
                    long ns = System.nanoTime() - t0;
                    vadTotalNs += ns;
                    vadMaxNs = Math.max(vadMaxNs, ns);
                    vadBlocks++;
                }
                long blockEnd = SystemClock.uptimeMillis();
                blockStarts[i] = blockStart;
                blockEnds[i] = blockEnd;
                yamMaxDepth = Math.max(yamMaxDepth, yamQ.depth() + 1);
                AudioFanout.offer(yamQ, new Timed(block, blockStart, blockEnd), blockEnd);
                Timed y;
                while ((y = yamQ.poll()) != null) yamLatency[yamCount++] = SystemClock.uptimeMillis() - y.end();
                if (i % 6 == 5) {
                    int lostBefore = asrQ.dropped();
                    AudioFanout.offer(asrQ, new Timed(block.clone(), blockStart, blockEnd), blockEnd); // 1.5 s utterances
                    pseudoStats.offered(asrQ.depth());
                    int lost = asrQ.dropped() - lostBefore;
                    if (lost > 0) pseudoStats.dropped(lost);
                }
            }
            long elapsed = SystemClock.uptimeMillis() - start;
            done.set(true);
            worker.join(10_000);
            Timed leftover;
            while ((leftover = asrQ.poll()) != null) {
                long latency = SystemClock.uptimeMillis() - leftover.end();
                asrLatency.add(latency);
                pseudoStats.delivered(latency, simulatedDecodeMs);
            }
            long[] yam = java.util.Arrays.copyOf(yamLatency, yamCount);
            java.util.Arrays.sort(yam);
            double yamMean = java.util.Arrays.stream(yam).average().orElse(0);
            long yamMax = yam.length == 0 ? 0 : yam[yam.length - 1];
            long asrMax = 0;
            synchronized (asrLatency) { for (long l : asrLatency) asrMax = Math.max(asrMax, l); }
            double vadMeanMs = vadBlocks == 0 ? 0 : vadTotalNs / 1e6 / vadBlocks, vadMaxMs = vadMaxNs / 1e6;
            long[] stamps = java.util.Arrays.copyOf(video, videoCount);
            long pointTotal = 0, pointMax = 0, spanTotal = 0, spanMax = 0;
            if (videoCount > 0) {
                for (int i = 0; i < blocks; i++) {
                    long point = AudioVideoClock.nearestPoint(blockStarts[i], stamps);
                    pointTotal += point;
                    pointMax = Math.max(pointMax, point);
                    long span = AudioVideoClock.nearestSpan(blockStarts[i], blockEnds[i], stamps).distanceMs();
                    spanTotal += span;
                    spanMax = Math.max(spanMax, span);
                }
            }
            double pointMean = videoCount == 0 ? 0 : pointTotal / (double) blocks;
            double spanMean = videoCount == 0 ? 0 : spanTotal / (double) blocks;
            long maxVideoGap = 0;
            for (int v = 1; v < videoCount; v++) maxVideoGap = Math.max(maxVideoGap, stamps[v] - stamps[v - 1]);
            String line = String.format(Locale.ROOT,
                    "device=%s sdk=%d evidence=pseudo_load simulatedDecodeMs=%d realModel=%s elapsedMs=%d yamMeanMs=%.2f yamMaxMs=%d yamMaxDepth=%d yamDrops=%d asrOffered=%d asrDelivered=%d asrDrops=%d asrMaxLatencyMs=%d asrQueueDepth=%d vadBlocks=%d vadMeanMs=%.2f vadMaxMs=%.2f videoStamps=%d maxVideoGapMs=%d skewMeanMs=%.1f skewMaxMs=%d pointSkewMeanMs=%.1f pointSkewMaxMs=%d spanSkewMeanMs=%.1f spanSkewMaxMs=%d",
                    android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT, simulatedDecodeMs, realModel, elapsed, yamMean, yamMax,
                    yamMaxDepth, yamQ.dropped(), asrQ.published(), asrLatency.size(), asrQ.dropped(), asrMax, asrQ.depth(), vadBlocks,
                    vadMeanMs, vadMaxMs, videoCount, maxVideoGap, pointMean, pointMax, pointMean, pointMax, spanMean, spanMax);
            Phase7Metrics.write("audio_pipeline", line);
            Phase7Metrics.write("asr_pseudo", pseudoStats.snapshot().line("asr_pseudo"));
            System.out.println("EngawaPhase7 audio_pipeline " + line);
            assertEquals(blocks, yamCount);
            assertTrue("YAMNet queue depth " + yamMaxDepth, yamMaxDepth <= 8);
            assertEquals("fast YAMNet consumer must not drop", 0, yamQ.dropped());
            assertTrue("YAMNet mean latency " + yamMean, yamMean < 250);
            assertTrue("YAMNet max latency " + yamMax, yamMax < 1000);
            assertTrue("ASR offered " + asrQ.published(), asrQ.published() >= 19);
            assertTrue("ASR queue bounded by capacity", asrQ.depth() <= 2);
            assertTrue("slow ASR drops oldest instead of growing (drops " + asrQ.dropped() + ")", asrQ.dropped() > 0);
            assertTrue("pseudo stats drop accounting", pseudoStats.snapshot().dropped() > 0);
            assertTrue("pseudo stats max depth " + pseudoStats.snapshot().maxDepth(), pseudoStats.snapshot().maxDepth() <= 2);
            assertTrue("pseudo measured decode " + pseudoStats.snapshot().decodeMeanMs(),
                    pseudoStats.snapshot().decodeMeanMs() >= simulatedDecodeMs - 50);
            // Slow consumer: 2 s simulated decode + bounded 2-slot queue (drop-oldest). The completion latency of a
            // retained utterance is bounded by queue wait + decode; measured on the emulator at ~5.5 s.
            assertTrue("retained ASR latency " + asrMax, asrMax <= 7000);
            assertTrue("real-time elapsed " + elapsed + " ms", elapsed >= 29_000);
            // Nearest-sample skew is bounded by the actual video cadence observed during this run: on average about
            // half the cadence, and at most one full cadence after the last video stamp (normally ~3 s).
            assertTrue("mean point A/V skew " + pointMean + " ms (video max gap " + maxVideoGap + " ms)",
                    pointMean <= maxVideoGap / 2 + 500);
            assertTrue("max point A/V skew " + pointMax + " ms (video max gap " + maxVideoGap + " ms)",
                    pointMax <= maxVideoGap + 1000);
            assertTrue("mean span A/V skew " + spanMean + " ms", spanMean <= maxVideoGap / 2 + 500);
            assertTrue("max span A/V skew " + spanMax + " ms", spanMax <= maxVideoGap + 1000);
            if (realModel) {
                assertTrue("VAD mean block latency " + vadMeanMs + " ms", vadMeanMs < 200);
                assertTrue("VAD max block latency " + vadMaxMs + " ms", vadMaxMs < 1000);
            }
        } finally {
            if (gate != null) gate.close();
            if (model) Phase7Metrics.removeVad(context);
        }
    }
}
