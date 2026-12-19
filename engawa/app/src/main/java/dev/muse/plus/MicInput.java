package dev.muse.plus;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;

/**
 * E2E-005: a short-lived microphone probe that exists ONLY while the user is holding the push-to-talk voice button.
 * It never runs in the background and is never opened by {@link PlaybackService} (playback capture is a different
 * AudioRecord with an AudioPlaybackCaptureConfiguration). The playback thread feeds {@link #probability()},
 * {@link #rmsDb()} and {@link #consumeOnset()} into {@link AudioEchoGuard}, which separates USER_MIC speech from
 * PLAYBACK audio and echo; the resulting decision is consulted before showing a bubble or speaking.
 */
final class MicInput {
    private static final Object LOCK = new Object();
    private static final int RATE = 16000;
    private static volatile boolean active, speech, onset, aec;
    private static volatile double probability, rmsDb = -90;
    private static volatile long lastVoiceAt = Long.MIN_VALUE;
    private static AudioRecord record;
    private static Thread worker;

    private MicInput() {}

    static boolean active() { return active; }
    static boolean speech() { return active && speech && System.currentTimeMillis() - lastVoiceAt < 1500; }
    static double probability() { return active ? probability : 0; }
    static double rmsDb() { return active ? rmsDb : -90; }
    static boolean aecAvailable() { return aec; }

    /** One-shot onset flag for AudioEchoGuard.Inputs.micOnset. */
    static boolean consumeOnset() {
        boolean value = onset;
        onset = false;
        return value;
    }

    /** Starts microphone capture for the current push-to-talk session. Fails closed (no-op) if permission/device denies. */
    static void start(Context context) {
        synchronized (LOCK) {
            if (active) return;
            // Fail closed before touching AudioRecord unless RECORD_AUDIO is actually granted to this app.
            if (context == null || context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
            AudioRecord created = null;
            try {
                int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                int buffer = Math.max(4096, min * 2);
                AudioFormat format = new AudioFormat.Builder().setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
                try {
                    created = new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                            .setAudioFormat(format).setBufferSizeInBytes(buffer).build();
                } catch (RuntimeException unsupportedVoiceSource) {
                    created = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT, buffer);
                }
                if (created.getState() != AudioRecord.STATE_INITIALIZED) {
                    try { created.release(); } catch (RuntimeException ignored) {}
                    return;
                }
                boolean aecOn = false;
                try {
                    if (AcousticEchoCanceler.isAvailable()) {
                        AcousticEchoCanceler effect = AcousticEchoCanceler.create(created.getAudioSessionId());
                        if (effect != null) { effect.setEnabled(true); aecOn = true; }
                    }
                } catch (RuntimeException ignored) {}
                created.startRecording();
                record = created;
                aec = aecOn;
                active = true;
                speech = false;
                onset = false;
                probability = 0;
                rmsDb = -90;
                lastVoiceAt = Long.MIN_VALUE;
                final AudioRecord reading = created;
                Thread thread = new Thread(() -> loop(reading), "engawa-mic-ptt");
                thread.setDaemon(true);
                worker = thread;
                thread.start();
            } catch (RuntimeException denied) {
                active = false;
                if (created != null) { try { created.release(); } catch (RuntimeException ignored) {} }
            }
        }
    }

    private static void loop(AudioRecord reading) {
        short[] block = new short[RATE / 4]; // 250 ms
        while (active && record == reading) {
            int n;
            try { n = reading.read(block, 0, block.length); }
            catch (RuntimeException broken) { break; }
            if (n <= 0) { if (n < 0) break; continue; }
            double sum = 0;
            for (int i = 0; i < n; i++) { double v = block[i] / 32768.0; sum += v * v; }
            double db = 20.0 * Math.log10(Math.max(1e-6, Math.sqrt(sum / Math.max(1, n))));
            rmsDb = db;
            double p = Math.max(0, Math.min(1, (db + 55.0) / 30.0));
            probability = p;
            boolean now = p >= 0.55 && db > -42.0;
            if (now && !speech) onset = true;
            speech = now;
            if (now) lastVoiceAt = System.currentTimeMillis();
        }
    }

    static void stop() {
        synchronized (LOCK) {
            active = false;
            speech = false;
            onset = false;
            probability = 0;
            rmsDb = -90;
            AudioRecord reading = record;
            record = null;
            if (reading != null) {
                try { reading.stop(); } catch (RuntimeException ignored) {}
                try { reading.release(); } catch (RuntimeException ignored) {}
            }
            worker = null;
        }
    }
}
