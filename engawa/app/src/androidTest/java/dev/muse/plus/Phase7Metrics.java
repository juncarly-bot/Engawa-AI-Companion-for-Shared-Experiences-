package dev.muse.plus;

import android.os.ParcelFileDescriptor;
import android.util.Log;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Device-side helpers for the Phase 7 measurements: read verified fixtures pushed by CI to /data/local/tmp,
 * copy them where the app expects them, and write measurement lines to a shell-readable folder so the workflow can
 * pull them as an artifact (app data is removed when connectedAndroidTest uninstalls the APK).
 */
final class Phase7Metrics {
    static final String DIR = "/data/local/tmp/engawa-phase7";
    static final String PCM_DIR = "/data/local/tmp/engawa-pcm";
    static final String VAD_MODEL = PCM_DIR + "/silero_vad.onnx";

    /** Never suppresses other accessibility services (ScreenAccess must stay connected during measurements). */
    private static android.app.UiAutomation ui() {
        return InstrumentationRegistry.getInstrumentation()
                .getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
    }

    static byte[] read(String path) throws Exception {
        try (var pipe = new ParcelFileDescriptor.AutoCloseInputStream(ui().executeShellCommand("cat " + path));
             var out = new java.io.ByteArrayOutputStream()) {
            pipe.transferTo(out);
            return out.toByteArray();
        }
    }

    static boolean exists(String path) {
        try { return read(path).length > 0; } catch (Exception missing) { return false; }
    }

    /** Writes one measurement line (append) to /data/local/tmp/engawa-phase7/{name}.txt through the shell. */
    /**
     * Writes one measurement line to Download/engawa-phase7 through MediaStore (scoped storage safe, visible to
     * adb pull while the app is installed, never placed in app-private data that Gradle removes on uninstall).
     * UiAutomation.executeShellCommand does not interpret shell redirection, so shell writes are not used.
     */
    static void write(String name, String line) {
        Log.i("EngawaPhase7", name + " " + line);
        try {
            var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            var values = new android.content.ContentValues();
            values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name + "-" + android.os.SystemClock.uptimeMillis() + ".txt");
            values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            values.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    android.os.Environment.DIRECTORY_DOWNLOADS + "/engawa-phase7");
            var uri = context.getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new java.io.IOException("MediaStore insert returned null");
            try (var out = context.getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new java.io.IOException("openOutputStream returned null");
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception failed) {
            Log.w("EngawaPhase7", "could not write measurement " + name, failed);
        }
    }

    static void shell(String command) {
        try (var pipe = new ParcelFileDescriptor.AutoCloseInputStream(ui().executeShellCommand(command))) {
            pipe.transferTo(java.io.OutputStream.nullOutputStream());
        } catch (Exception ignored) { }
    }

    /** Copies the verified Silero model from /data/local/tmp into SoundModel.folder(context). */
    static boolean installVad(android.content.Context context) throws Exception {
        byte[] model = read(VAD_MODEL);
        if (model.length != SoundModel.VAD_SIZE) return false;
        File folder = SoundModel.folder(context);
        if (!folder.exists() && !folder.mkdirs()) return false;
        try (var out = new FileOutputStream(new File(folder, SoundModel.VAD_NAME))) { out.write(model); }
        return SoundModel.vadReady(context);
    }

    /** Removes only the files this helper created, keeping PlaybackTest's own fixtures intact. */
    static void removeVad(android.content.Context context) {
        File folder = SoundModel.folder(context);
        File model = new File(folder, SoundModel.VAD_NAME);
        if (model.exists()) model.delete();
        String[] rest = folder.list();
        if (rest != null && rest.length == 0) folder.delete();
    }

    /** 16 kHz mono PCM16 from a WAV file (finds the data chunk; ja.wav from sherpa-onnx is 44-byte header). */
    static short[] pcm16(byte[] wav) {
        int offset = 44;
        for (int i = 12; i + 8 <= wav.length; i++) {
            if (wav[i] == 'd' && wav[i + 1] == 'a' && wav[i + 2] == 't' && wav[i + 3] == 'a') {
                offset = i + 8;
                break;
            }
        }
        int samples = (wav.length - offset) / 2;
        short[] pcm = new short[samples];
        ByteBuffer.wrap(wav, offset, samples * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm);
        return pcm;
    }

    static short[] wavFromDevice() throws Exception {
        return pcm16(read(PCM_DIR + "/ja.wav"));
    }

    private Phase7Metrics() {}
}
