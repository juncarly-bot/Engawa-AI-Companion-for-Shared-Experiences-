package dev.muse.plus;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Arrays;
import java.util.Locale;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 7 item 3: Silero VAD v5 real ONNX model acquisition, load and inference on Android 15 (x86_64 emulator).
 * Requires CI to push the pinned silero_vad.onnx and ja.wav to /data/local/tmp/engawa-pcm and the runner arguments
 * engawaVad=true and engawaPcm=true. Measures per-250ms-block inference latency and confirms the model separates
 * speech (ja.wav) from digital silence, then verifies the missing-model fallback path.
 */
@RunWith(AndroidJUnit4.class)
public class SileroVadDeviceTest {
    @Test public void realModelLoadsInfersAndSeparatesSpeechFromSilence() throws Exception {
        var args = InstrumentationRegistry.getArguments();
        Assume.assumeTrue("engawaVad runner argument", "true".equals(args.getString("engawaVad")));
        Assume.assumeTrue("engawaPcm runner argument", "true".equals(args.getString("engawaPcm")));
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        short[] pcm;
        try {
            pcm = Phase7Metrics.wavFromDevice();
            assertTrue("ja.wav PCM length " + pcm.length, pcm.length > 16000);
            assertTrue("model copied from /data/local/tmp/engawa-pcm/silero_vad.onnx", Phase7Metrics.installVad(context));
            assertEquals(SoundModel.VAD_SIZE, SoundModel.vad(context).length());

            // 1) Digital silence must not open speech.
            var silentProvider = SileroVad.open(context);
            assertNotNull("SileroVad.open returned null", silentProvider);
            SileroVadGate silence = new SileroVadGate(silentProvider);
            float silentPeak = 0;
            boolean silentSpeech = false;
            short[] zero = new short[4000];
            for (int i = 0; i < 24; i++) {
                var s = silence.accept(zero);
                assertTrue(s.available());
                silentPeak = Math.max(silentPeak, s.probability());
                silentSpeech |= s.speech();
            }
            silence.close();

            // 2) Speech from ja.wav through the real model; measure per-block latency at the 250 ms capture cadence.
            var provider = SileroVad.open(context);
            assertNotNull("second SileroVad.open returned null", provider);
            var gate = new SileroVadGate(provider);
            int blocks = (pcm.length + 3999) / 4000;
            long[] nanos = new long[blocks];
            float peak = 0;
            boolean onset = false;
            int speechBlocks = 0;
            for (int b = 0; b < blocks; b++) {
                short[] block = new short[4000];
                System.arraycopy(pcm, b * 4000, block, 0, Math.min(4000, pcm.length - b * 4000));
                long t0 = System.nanoTime();
                var s = gate.accept(block);
                nanos[b] = System.nanoTime() - t0;
                assertTrue("VAD became unavailable mid-stream", s.available());
                peak = Math.max(peak, s.probability());
                onset |= s.onset();
                if (s.speech()) speechBlocks++;
            }
            gate.close();

            long[] sorted = nanos.clone();
            Arrays.sort(sorted);
            double meanMs = Arrays.stream(nanos).average().orElse(0) / 1e6;
            double p95Ms = sorted[(int) (sorted.length * 0.95)] / 1e6;
            double maxMs = sorted[sorted.length - 1] / 1e6;
            String line = String.format(Locale.ROOT,
                    "device=%s sdk=%d modelBytes=%d modelSha=%s blocks=%d meanMs=%.2f p95Ms=%.2f maxMs=%.2f speechBlocks=%d speechMsPeak=%.3f silentPeak=%.4f onset=%s",
                    android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT, SoundModel.vad(context).length(),
                    SoundModel.VAD_SHA.substring(0, 12), blocks, meanMs, p95Ms, maxMs, speechBlocks, peak, silentPeak, onset);
            Phase7Metrics.write("silero_vad", line);
            System.out.println("EngawaPhase7 silero_vad " + line);

            assertTrue("speech onset detected on ja.wav (peak " + peak + ")", onset && peak >= SileroVadGate.THRESHOLD);
            assertTrue("speech blocks " + speechBlocks, speechBlocks > 0);
            assertFalse("silence opened speech (peak " + silentPeak + ")", silentSpeech);
            assertTrue("silence probability peak " + silentPeak, silentPeak < 0.5f);
            assertTrue("mean VAD block latency " + meanMs + " ms, must stay well inside the 250 ms block budget", meanMs < 200);
        } finally {
            Phase7Metrics.removeVad(context);
        }
        // 3) Missing model keeps the transparent fallback.
        assertFalse(SoundModel.vadReady(context));
        assertNull("SileroVad.open must return null without the model", SileroVad.open(context));
        var unavailable = SileroVadGate.of(null).accept(new short[512]);
        assertFalse(unavailable.available());
        assertTrue("fallback flags unavailable so PlaybackService keeps the -49 dB gate", !unavailable.active());
    }
}
