package dev.muse.plus;

import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 8 item 2: real on-device SenseVoice decoding (distinct from the synthetic slow consumer in
 * PerceptionTimingDeviceTest). Offers short utterances from the verified ja.wav fixture through the same bounded
 * AudioFanout channel and PlaybackWords decoder used by PlaybackService, records real decode latency, delivery
 * latency, backlog depth and drops, and verifies the utterance span attached to every Result. Skipped without the
 * pinned PCM fixture and the engawaAsrReal runner argument. Its metrics line evidence=real_decode is never mixed
 * with asr_pseudo.
 */
@RunWith(AndroidJUnit4.class)
public class AsrRealDecodeDeviceTest {
    private record Timed(short[] pcm, long end) {}

    @Test public void realSenseVoiceDecodeLatencyAndDrops() throws Exception {
        var args = InstrumentationRegistry.getArguments();
        Assume.assumeTrue("engawaPcm fixture", "true".equals(args.getString("engawaPcm")));
        Assume.assumeTrue("engawaAsrReal runner argument", "true".equals(args.getString("engawaAsrReal")));
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        File folder = SoundModel.folder(context);
        boolean folderExisted = folder.exists();
        String[] files = {"model.int8.onnx", "tokens.txt", "ja.wav"};
        boolean[] copied = new boolean[files.length];
        PlaybackWords words = null;
        try {
            if (!folder.exists()) assertTrue(folder.mkdirs());
            for (int i = 0; i < files.length; i++) {
                File out = new File(folder, files[i]);
                if (out.isFile() && out.length() > 0) continue;
                try (var pipe = new ParcelFileDescriptor.AutoCloseInputStream(instrumentation.getUiAutomation()
                        .executeShellCommand("cat /data/local/tmp/engawa-pcm/" + files[i]));
                     var destination = new FileOutputStream(out)) {
                    pipe.transferTo(destination);
                }
                copied[i] = out.length() > 0;
            }
            assertTrue("SenseVoice model fixture ready", SoundModel.ready(context));
            var wav = java.nio.file.Files.readAllBytes(new File(folder, "ja.wav").toPath());
            var full = new short[(wav.length - 44) / 2];
            ByteBuffer.wrap(wav, 44, wav.length - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(full);
            int length = Math.min(24000, full.length); // 1.5 s utterances from the verified Japanese fixture
            short[][] phrases = new short[8][];
            for (int i = 0; i < phrases.length; i++) {
                phrases[i] = new short[length];
                int offset = (i * 4000) % Math.max(1, full.length - length);
                System.arraycopy(full, offset, phrases[i], 0, length);
            }
            var stats = new AudioPipelineStats(AudioPipelineStats.Evidence.REAL_DECODE);
            words = new PlaybackWords(stats);
            var fan = new AudioFanout<Timed>();
            var queue = fan.channel("asr", 2);
            var delivered = new AtomicInteger();
            var spansOk = new AtomicInteger();
            var textReturned = new AtomicInteger();

            // Warm-up decode so model load is not part of the measured decode latency; counters start clean afterwards.
            var warm = new CountDownLatch(1);
            words.start(context, phrases[0], SystemClock.uptimeMillis(), true, result -> warm.countDown());
            assertTrue("warm-up decode finished", warm.await(60, TimeUnit.SECONDS));
            stats.reset();

            long startedAt = SystemClock.uptimeMillis();
            for (int i = 0; i < phrases.length; i++) {
                long end = SystemClock.uptimeMillis();
                int lostBefore = queue.dropped();
                AudioFanout.offer(queue, new Timed(phrases[i], end), end);
                stats.offered(queue.depth());
                int lost = queue.dropped() - lostBefore;
                if (lost > 0) stats.dropped(lost);
                Timed item;
                while ((item = queue.poll()) != null) {
                    final short[] pcm = item.pcm();
                    final long offerEnd = item.end();
                    words.start(context, pcm, offerEnd, false, result -> {
                        delivered.incrementAndGet();
                        if (result.endMs() >= result.startMs()
                                && result.endMs() - result.startMs() == length * 1000L / 16000L) spansOk.incrementAndGet();
                        if (!result.text().isBlank()) textReturned.incrementAndGet();
                    });
                }
                Thread.sleep(500);
            }
            long deadline = SystemClock.uptimeMillis() + 20_000;
            while (SystemClock.uptimeMillis() < deadline) {
                var snap = stats.snapshot();
                if (snap.offered() > 0 && snap.delivered() + snap.dropped() >= snap.offered() && words.pending() == 0) break;
                Thread.sleep(100);
            }
            long elapsed = SystemClock.uptimeMillis() - startedAt;
            var snapshot = stats.snapshot();
            String line = snapshot.line("asr_real");
            Phase7Metrics.write("asr_real", line);
            String meta = String.format(Locale.ROOT,
                    "asr_real_meta device=%s sdk=%d realModel=true modelBytes=%d utterances=%d elapsedMs=%d delivered=%d spansOk=%d textReturned=%d pending=%d",
                    android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT,
                    new File(folder, "model.int8.onnx").length(), phrases.length, elapsed, delivered.get(),
                    spansOk.get(), textReturned.get(), words.pending());
            Phase7Metrics.write("asr_real_meta", meta);
            System.out.println("EngawaPhase7 " + line + " | " + meta);
            assertTrue("at least one real decode delivered", snapshot.delivered() >= 1);
            assertTrue("real decode evidence", snapshot.evidence() == AudioPipelineStats.Evidence.REAL_DECODE);
            assertTrue("decode mean " + snapshot.decodeMeanMs() + " ms",
                    snapshot.decodeMeanMs() > 0 && snapshot.decodeMeanMs() < 8000);
            assertTrue("decode max " + snapshot.decodeMaxMs() + " ms", snapshot.decodeMaxMs() < 15000);
            assertTrue("max delivery latency " + snapshot.latencyMaxMs() + " ms", snapshot.latencyMaxMs() <= 20000);
            assertTrue("bounded queue max depth " + snapshot.maxDepth(), snapshot.maxDepth() <= 4);
            assertTrue("span attached to results", spansOk.get() >= snapshot.delivered());
            assertTrue("text returned by SenseVoice", textReturned.get() >= 1);
            assertTrue("offered " + snapshot.offered(), snapshot.offered() >= 6);
        } finally {
            if (words != null) words.close();
            for (int i = 0; i < files.length; i++) {
                if (copied[i]) { File f = new File(folder, files[i]); if (f.exists()) f.delete(); }
            }
            if (!folderExisted) {
                File[] left = folder.listFiles();
                if (left != null && left.length == 0) folder.delete();
            }
        }
    }
}
