package dev.muse.plus;

import android.content.Context;
import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;

/**
 * Silero VAD v5 through the sherpa-onnx AAR that already ships with Engawa (no new ONNX Runtime or native library).
 * The model file is downloaded with a pinned SHA-256 by {@link SoundModel#installVad(Context)} only after the user
 * asks for the sound models (the existing FunASR/SenseVoice consent flow).
 *
 * Any load or inference failure returns null / throws once and the gate falls back to the existing -49 dB energy
 * window (see {@link SileroVadGate}).
 */
final class SileroVad implements SileroVadGate.Provider {
    private Vad vad;

    private SileroVad(Vad vad) { this.vad = vad; }

    /** Null when silero_vad.onnx is not installed, corrupt or cannot be opened (runtime, linkage or memory error). */
    static SileroVadGate.Provider open(Context context) {
        try {
            if (!SoundModel.vadReady(context)) return null;
            var silero = new SileroVadModelConfig();
            silero.setModel(SoundModel.vad(context).getAbsolutePath());
            silero.setThreshold(SileroVadGate.THRESHOLD);
            // PhraseBuffer closes a phrase after a half-second quiet tail; match the model to it.
            silero.setMinSilenceDuration(SileroVadGate.MIN_SILENCE_MS / 1000f);
            silero.setMinSpeechDuration(SileroVadGate.MIN_SPEECH_MS / 1000f);
            silero.setWindowSize(SileroVadGate.WINDOW);
            silero.setMaxSpeechDuration(8f);
            var config = new VadModelConfig();
            config.setSileroVadModelConfig(silero);
            config.setSampleRate(SileroVadGate.RATE);
            config.setNumThreads(1);
            config.setProvider("cpu");
            config.setDebug(false);
            return new SileroVad(new Vad(null, config));
        } catch (RuntimeException | LinkageError | OutOfMemoryError unavailable) {
            return null;
        }
    }

    @Override public float probability(float[] window) {
        Vad handle = vad;
        if (handle == null) throw new IllegalStateException("Silero VAD is closed");
        return handle.compute(window);
    }

    @Override public void close() {
        Vad handle = vad;
        vad = null;
        if (handle != null) handle.release();
    }
}
