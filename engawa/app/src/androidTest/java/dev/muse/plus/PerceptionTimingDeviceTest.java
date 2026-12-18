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
 * Phase 7 item 4: parallel audio pipeline latency, frame drops and audio/video time skew on Android 15.
 * Capture thread -> Silero VAD (inline) + bounded YAMNet channel (fast consumer) + bounded ASR channel (slow ~2 s
 * decode) for 30 s of real-time 250 ms blocks. Video observation stamps use the 3 s Turbo base.
 */
@RunWith(AndroidJUnit4.class)
public class PerceptionTimingDeviceTest {
    private record Timed(short[] pcm, long at) {}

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
            final int blocks = 120;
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
                        Thread.sleep(2000); // slow SenseVoice decode
                        asrLatency.add(SystemClock.uptimeMillis() - p.at());
                    }
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }, "phase7-slow-asr");
            worker.start();
            long[] video = new long[32];
            int videoCount = 0;
            long vadTotalNs = 0, vadMaxNs = 0, skewTotal = 0, skewMax = 0, skewSamples = 0;
            int vadBlocks = 0;
            long start = SystemClock.uptimeMillis(), nextSlot = start, lastVideo = 0;
            for (int i = 0; i < blocks; i++) {
                long now = SystemClock.uptimeMillis();
                if (now < nextSlot) SystemClock.sleep(nextSlot - now);
                nextSlot += 250;
                now = SystemClock.uptimeMillis();
                if (now - lastVideo >= 3000) { lastVideo = now; if (videoCount < video.length) video[videoCount++] = now; }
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
                long at = SystemClock.uptimeMillis();
                yamMaxDepth = Math.max(yamMaxDepth, yamQ.depth() + 1);
                AudioFanout.offer(yamQ, new Timed(block, at), at);
                Timed y;
                while ((y = yamQ.poll()) != null) yamLatency[yamCount++] = SystemClock.uptimeMillis() - y.at();
                if (i % 6 == 5) AudioFanout.offer(asrQ, new Timed(block.clone(), at), at); // 1.5 s utterances
                if (videoCount > 0) {
                    long nearest = Long.MAX_VALUE;
                    for (int v = 0; v < videoCount; v++) nearest = Math.min(nearest, Math.abs(at - video[v]));
                    skewTotal += nearest;
                    skewMax = Math.max(skewMax, nearest);
                    skewSamples++;
                }
            }
            long elapsed = SystemClock.uptimeMillis() - start;
            done.set(true);
            worker.join(10_000);
            Timed leftover;
            while ((leftover = asrQ.poll()) != null) asrLatency.add(SystemClock.uptimeMillis() - leftover.at());
            long[] yam = java.util.Arrays.copyOf(yamLatency, yamCount);
            java.util.Arrays.sort(yam);
            double yamMean = java.util.Arrays.stream(yam).average().orElse(0);
            long yamMax = yam.length == 0 ? 0 : yam[yam.length - 1];
            long asrMax = 0;
            synchronized (asrLatency) { for (long l : asrLatency) asrMax = Math.max(asrMax, l); }
            double vadMeanMs = vadBlocks == 0 ? 0 : vadTotalNs / 1e6 / vadBlocks, vadMaxMs = vadMaxNs / 1e6;
            double skewMean = skewSamples == 0 ? 0 : skewTotal / (double) skewSamples;
            long maxVideoGap = 0;
            for (int v = 1; v < videoCount; v++) maxVideoGap = Math.max(maxVideoGap, video[v] - video[v - 1]);
            String line = String.format(Locale.ROOT,
                    "device=%s sdk=%d realModel=%s elapsedMs=%d yamMeanMs=%.2f yamMaxMs=%d yamMaxDepth=%d yamDrops=%d asrOffered=%d asrDelivered=%d asrDrops=%d asrMaxLatencyMs=%d asrQueueDepth=%d vadBlocks=%d vadMeanMs=%.2f vadMaxMs=%.2f videoStamps=%d maxVideoGapMs=%d skewMeanMs=%.1f skewMaxMs=%d",
                    android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT, realModel, elapsed, yamMean, yamMax, yamMaxDepth,
                    yamQ.dropped(), asrQ.published(), asrLatency.size(), asrQ.dropped(), asrMax, asrQ.depth(), vadBlocks,
                    vadMeanMs, vadMaxMs, videoCount, maxVideoGap, skewMean, skewMax);
            Phase7Metrics.write("audio_pipeline", line);
            System.out.println("EngawaPhase7 audio_pipeline " + line);
            assertEquals(blocks, yamCount);
            assertTrue("YAMNet queue depth " + yamMaxDepth, yamMaxDepth <= 8);
            assertEquals("fast YAMNet consumer must not drop", 0, yamQ.dropped());
            assertTrue("YAMNet mean latency " + yamMean, yamMean < 250);
            assertTrue("YAMNet max latency " + yamMax, yamMax < 1000);
            assertTrue("ASR offered " + asrQ.published(), asrQ.published() >= 19);
            assertTrue("ASR queue bounded by capacity", asrQ.depth() <= 2);
            assertTrue("slow ASR drops oldest instead of growing (drops " + asrQ.dropped() + ")", asrQ.dropped() > 0);
            // Slow consumer: 2 s simulated decode + bounded 2-slot queue (drop-oldest). The completion latency of a
            // retained utterance is bounded by queue wait + decode; measured on the emulator at ~5.5 s.
            assertTrue("retained ASR latency " + asrMax, asrMax <= 7000);
            assertTrue("real-time elapsed " + elapsed + " ms", elapsed >= 29_000);
            // Nearest-sample skew is bounded by the actual video cadence observed during this run: on average about
            // half the cadence, and at most one full cadence after the last video stamp (normally ~3 s).
            assertTrue("mean A/V skew " + skewMean + " ms (video max gap " + maxVideoGap + " ms)",
                    skewMean <= maxVideoGap / 2 + 500);
            assertTrue("max A/V skew " + skewMax + " ms (video max gap " + maxVideoGap + " ms)",
                    skewMax <= maxVideoGap + 1000);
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
