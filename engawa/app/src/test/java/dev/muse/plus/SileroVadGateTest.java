package dev.muse.plus;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Silero VAD v5 gate (research Phase 3). The ONNX model is scripted through a Provider so these tests check 512-sample
 * windowing, the 0.45 threshold, 250 ms minimum speech, 500 ms phrase close, turn-gap detection under BGM and the
 * transparent fallback when the model is missing or fails. Real ONNX inference on Android is not covered here.
 */
public class SileroVadGateTest {
    private static final int WINDOW = SileroVadGate.WINDOW;

    private static final class Scripted implements SileroVadGate.Provider {
        final AtomicReference<Float> next;
        int calls;
        boolean closed;
        Scripted(float value) { next = new AtomicReference<>(value); }
        @Override public float probability(float[] window) {
            if (window.length != WINDOW) throw new AssertionError("window " + window.length);
            calls++;
            return next.get();
        }
        @Override public void close() { closed = true; }
    }

    private static short[] block() { return new short[WINDOW]; }

    private static SileroVadGate.State feed(SileroVadGate gate, int blocks) {
        SileroVadGate.State state = SileroVadGate.State.unavailable();
        for (int i = 0; i < blocks; i++) state = gate.accept(block());
        return state;
    }

    @Test public void cleanSpeechTurnGapIsDetectedAtTheConfiguredTimes() {
        var provider = new Scripted(0.05f);
        var gate = new SileroVadGate(provider);
        assertEquals(0.05f, feed(gate, 5).probability(), 1e-6);
        provider.next.set(0.90f);
        assertFalse("7 windows is below minSpeechDuration", feed(gate, 7).speech());
        SileroVadGate.State onset = feed(gate, 1);
        assertTrue(onset.onset());
        assertTrue(onset.speech() && onset.active());
        feed(gate, 30);
        provider.next.set(0.05f);
        SileroVadGate.State pause = feed(gate, 10); // 320 ms: bridged for PhraseBuffer
        assertTrue("short pause is bridged", pause.speech());
        assertFalse(pause.offset());
        feed(gate, 9);
        SileroVadGate.State off = gate.accept(block()); // >= 500 ms: phrase closed
        assertFalse(off.speech());
        assertFalse(off.active());
        boolean gap = off.turnGap();
        for (int i = 0; i < 14 && !gap; i++) gap = gate.accept(block()).turnGap();
        assertTrue("turn gap 350 ms after the close", gap);
        assertFalse(gate.accept(block()).speech());
    }

    @Test public void speechUnderBgmStillClosesAndMarksTurnGapWhenModelRejectsBgm() {
        // +3 dB BGM keeps SoundWindow busy, while Silero VAD probability drops between turns.
        var provider = new Scripted(0.90f);
        var gate = new SileroVadGate(provider);
        feed(gate, 12);
        provider.next.set(0.20f);
        boolean gap = false, closed = false;
        SileroVadGate.State state = null;
        for (int i = 0; i < 40; i++) {
            state = gate.accept(block());
            if (state.offset()) closed = true;
            if (state.turnGap()) gap = true;
        }
        assertTrue(closed);
        assertTrue("speaker turn gap detected under BGM", gap);
        assertFalse(state.speech());
    }

    @Test public void digitalSilenceAndNoiseNeverOpenSpeech() {
        for (float prob : new float[]{0f, 0.10f, 0.449f, Float.NaN}) {
            var provider = new Scripted(prob);
            var gate = new SileroVadGate(provider);
            for (int i = 0; i < 100; i++) {
                var s = gate.accept(block());
                assertFalse("prob " + prob, s.speech());
                assertFalse("prob " + prob, s.active());
                assertFalse("prob " + prob, s.onset());
                assertFalse("prob " + prob, s.turnGap());
            }
        }
        var gate = new SileroVadGate(new Scripted(0.44f));
        assertFalse(feed(gate, 100).speech());
    }

    @Test public void shortBlipsBelowMinSpeechDoNotOpenAPhrase() {
        var provider = new Scripted(0.90f);
        var gate = new SileroVadGate(provider);
        assertFalse(feed(gate, 7).speech());
        provider.next.set(0.0f);
        assertFalse(feed(gate, 1).speech());
        provider.next.set(0.90f);
        assertFalse("counter restarted after the gap", feed(gate, 7).speech());
        assertTrue(feed(gate, 1).onset());
    }

    @Test public void missingModelAndRuntimeFailureFallBackTransparently() {
        var absent = SileroVadGate.of(null);
        assertEquals(SileroVadGate.State.unavailable(), absent.accept(block()));
        assertFalse(absent.accept(block()).available());
        var broken = new SileroVadGate(new SileroVadGate.Provider() {
            @Override public float probability(float[] window) { throw new RuntimeException("onnx load failed"); }
            @Override public void close() { }
        });
        assertFalse(broken.accept(block()).available());
        assertFalse(broken.available());
        assertFalse(broken.accept(block()).available());
    }

    @Test public void closeReleasesTheProviderAndIsIdempotent() {
        var provider = new Scripted(0.9f);
        var gate = new SileroVadGate(provider);
        feed(gate, 9);
        gate.close();
        assertTrue(provider.closed);
        gate.close();
        assertFalse(gate.available());
        assertEquals(SileroVadGate.State.unavailable(), gate.accept(block()));
    }

    @Test public void blocksAreReassembledInto512SampleWindows() {
        var provider = new Scripted(0.9f);
        var gate = new SileroVadGate(provider);
        gate.accept(new short[WINDOW * 2]);
        assertEquals(2, provider.calls);
        gate.accept(new short[WINDOW - 1]);
        assertEquals(2, provider.calls);
        gate.accept(new short[1]);
        assertEquals(3, provider.calls);
    }
}
