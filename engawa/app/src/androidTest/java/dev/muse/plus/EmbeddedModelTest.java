package dev.muse.plus;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.graphics.Canvas;
import android.graphics.Color;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class EmbeddedModelTest {
    @Test public void pinnedQwenRunsTextAndImageOffline() throws Exception {
        String id = InstrumentationRegistry.getArguments().getString("museRealModel");
        Assume.assumeTrue("Large download only on explicit real-model jobs", id != null);
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var spec = ModelCatalog.find(id);
        assertNotNull(spec);
        File model = ModelManager.weights(context, id);
        File projection = ModelManager.projection(context, id);
        var instrument = InstrumentationRegistry.getInstrumentation();
        var store = Store.get(context);
        store.prefs.edit().putBoolean("offline", false).putBoolean("embeddedVisionChoice", true)
                .putString("embeddedChoice", id).putString("mode", "mock").commit();
        Activity screen = instrument.startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).setAction("models"));
        try {
            instrument.runOnMainSync(() -> {
                Button launch = find(screen.getWindow().getDecorView(), "ダウンロードして使用開始");
                assertNotNull(launch);
                assertTrue(launch.performClick());
            });
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(17);
            while (!"embedded".equals(store.text("mode", "")) && System.nanoTime() < deadline) {
                var state = ModelManager.status();
                if (state.state().equals("エラー") || state.state().equals("メモリ不足")) fail(state.message());
                Thread.sleep(1000);
            }
            assertEquals(ModelManager.status().toString(), "embedded", store.text("mode", ""));
            assertEquals(spec.weights().size(), model.length());
            assertEquals(spec.projection().size(), projection.length());
            setAirplane(true);
            store.prefs.edit().putBoolean("offline", true).commit();

            long job = EmbeddedEngine.job();
            EmbeddedEngine.prepare(context, model, job, () -> false);
            assertThrows(InterruptedException.class, () -> EmbeddedEngine.generate(context, model, projection, "Test",
                    "Stop", new byte[0], false, 8, EmbeddedEngine.job(), () -> true, null));
            long cancelled = EmbeddedEngine.job();
            EmbeddedEngine.stop(cancelled);
            assertThrows(EmbeddedEngine.LocalError.class, () -> EmbeddedEngine.generate(context, model, projection, "Test",
                    "Stop", new byte[0], false, 8, cancelled, () -> false, null));
            String response = request(new Ai.Request("chat", "Reply with just the greeting Hello.", "", "", ""));
            assertFalse(response.isBlank());
            long interrupt = EmbeddedEngine.job();
            var stopped = new java.util.concurrent.atomic.AtomicBoolean();
            assertThrows(InterruptedException.class, () -> EmbeddedEngine.generate(context, model, projection,
                    "List all integers from 1 to 40, one number per line.", "Begin now.", new byte[0],
                    false, 96, interrupt, stopped::get, chunk -> {
                        stopped.set(true);
                        EmbeddedEngine.stop(interrupt);
                    }));
            assertTrue(stopped.get());
            assertEquals("1", android.provider.Settings.Global.getString(context.getContentResolver(), "airplane_mode_on"));
            String json = EmbeddedEngine.generate(context, model, projection, "Return JSON only.",
                    "Return a JSON object with a field named ok set to true.", new byte[0], true, 32,
                    EmbeddedEngine.job(), () -> false, null);
            assertTrue(json, new org.json.JSONObject(json).getBoolean("ok"));

            Bitmap image = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888);
            new Canvas(image).drawColor(Color.RED);
            var jpeg = new ByteArrayOutputStream();
            image.compress(Bitmap.CompressFormat.JPEG, 95, jpeg);
            image.recycle();
            String vision = EmbeddedEngine.generate(context, model, projection, "Answer in English.",
                    "What is the dominant color of this image? Use just one color word.", jpeg.toByteArray(),
                    false, 20, EmbeddedEngine.job(), () -> false, null);
            assertEquals("画面画像 + OCR", EmbeddedEngine.status().detail());
            assertTrue(vision, vision.toLowerCase(java.util.Locale.ROOT).contains("red"));
            var fake = new File(context.getCacheDir(), "memory-test.gguf");
            try (var file = new java.io.RandomAccessFile(fake, "rw")) { file.setLength(40L << 30); }
            try {
                var memoryError = assertThrows(EmbeddedEngine.LocalError.class, () ->
                        EmbeddedEngine.prepare(context, fake, EmbeddedEngine.job(), () -> false));
                assertTrue(memoryError.lowMemory);
            } finally { Files.deleteIfExists(fake.toPath()); }
        } finally {
            setAirplane(false);
            instrument.runOnMainSync(screen::finish);
            EmbeddedEngine.unload();
            Files.deleteIfExists(model.toPath());
            Files.deleteIfExists(projection.toPath());
        }
    }

    private static Button find(View root, String text) {
        if (root instanceof Button button && button.getText().toString().equals(text)) return button;
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                Button result = find(group.getChildAt(i), text);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static void setAirplane(boolean enabled) throws Exception {
        var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        try (var source = new android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(
                "cmd connectivity airplane-mode " + (enabled ? "enable" : "disable")))) {
            source.readAllBytes();
        }
    }

    private String request(Ai.Request request) throws Exception {
        var instrument = InstrumentationRegistry.getInstrumentation();
        var latch = new java.util.concurrent.CountDownLatch(1);
        var output = new java.util.concurrent.atomic.AtomicReference<String>();
        var error = new java.util.concurrent.atomic.AtomicReference<String>();
        instrument.runOnMainSync(() -> Ai.run(Store.get(instrument.getTargetContext()), request, text -> {},
                value -> { output.set(value); latch.countDown(); },
                value -> { error.set(value); latch.countDown(); }));
        assertTrue(latch.await(180, java.util.concurrent.TimeUnit.SECONDS));
        assertNull(error.get(), error.get());
        assertNotNull(output.get());
        return output.get();
    }
}
