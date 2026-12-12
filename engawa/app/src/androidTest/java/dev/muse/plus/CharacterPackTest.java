package dev.muse.plus;

import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class CharacterPackTest {
    private static void entry(ZipOutputStream zip, String name, byte[] bytes) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }

    @Test public void traversalAndMissingManifestCannotReplaceExistingSelection() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var store = Store.get(context);
        String original = store.text("characterPack", "");
        File zip = new File(context.getCacheDir(), "character-test.zip");
        for (String name : new String[]{"../escape.png", "/escape.png", "only.png"}) {
            try (var out = new ZipOutputStream(new FileOutputStream(zip))) {
                out.putNextEntry(new ZipEntry(name));
                out.write(new byte[]{1, 2, 3});
                out.closeEntry();
            }
            assertThrows(Exception.class, () -> CharacterPack.install(context, Uri.fromFile(zip)));
            assertEquals(original, store.text("characterPack", ""));
        }
        zip.delete();
    }

    @Test public void malformedAndOversizedPacksKeepExistingSelection() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var store = Store.get(context);
        String original = store.text("characterPack", "");
        File zip = new File(context.getCacheDir(), "character-invalid-test.zip");
        String[] manifests = {
                "{\"expressions\":{\"idle\":\"../escape.png\"}}",
                "{\"expressions\":{\"idle\":\"fake.png\"}}",
                "{\"expressions\":{\"idle\":\"fake.png\"},\"animations\":{\"pet\":[{\"expression\":\"idle\",\"ms\":1}]}}"
        };
        try {
            for (String manifest : manifests) {
                try (var out = new ZipOutputStream(new FileOutputStream(zip))) {
                    entry(out, "manifest.json", manifest.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    entry(out, "fake.png", new byte[]{1, 2, 3});
                }
                assertThrows(Exception.class, () -> CharacterPack.install(context, Uri.fromFile(zip)));
                assertEquals(original, store.text("characterPack", ""));
            }
            try (var out = new ZipOutputStream(new FileOutputStream(zip))) {
                entry(out, "manifest.json", new byte[65537]);
            }
            assertThrows(Exception.class, () -> CharacterPack.install(context, Uri.fromFile(zip)));
            assertEquals(original, store.text("characterPack", ""));
            var bitmap = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888);
            var jpeg = new java.io.ByteArrayOutputStream();
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, jpeg);
            bitmap.recycle();
            try (var out = new ZipOutputStream(new FileOutputStream(zip))) {
                entry(out, "manifest.json", "{\"expressions\":{\"idle\":\"fake.png\"}}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                entry(out, "fake.png", jpeg.toByteArray());
            }
            assertThrows(Exception.class, () -> CharacterPack.install(context, Uri.fromFile(zip)));
            assertEquals(original, store.text("characterPack", ""));
        } finally { zip.delete(); }
    }

    @Test public void validPackInstallsAndAnimationCanBeRead() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var store = Store.get(context);
        String original = store.text("characterPack", "");
        File zip = new File(context.getCacheDir(), "character-valid-test.zip");
        var bitmap = android.graphics.Bitmap.createBitmap(1024, 1024, android.graphics.Bitmap.Config.ARGB_8888);
        var image = new java.io.ByteArrayOutputStream();
        bitmap.eraseColor(android.graphics.Color.MAGENTA);
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, image);
        bitmap.recycle();
        try {
            try (var out = new ZipOutputStream(new FileOutputStream(zip))) {
                entry(out, "manifest.json", ("{\"expressions\":{\"idle\":\"idle.png\",\"happy\":\"idle.png\"},"
                        + "\"animations\":{\"pet\":[{\"expression\":\"happy\",\"ms\":400}]}}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                entry(out, "idle.png", image.toByteArray());
            }
            CharacterPack.install(context, Uri.fromFile(zip));
            assertNotEquals(original, store.text("characterPack", ""));
            var drawable = CharacterPack.expression(context, "happy");
            assertTrue(drawable instanceof android.graphics.drawable.BitmapDrawable);
            assertTrue(((android.graphics.drawable.BitmapDrawable) drawable).getBitmap().getWidth() <= 512);
            assertEquals("happy", CharacterPack.animation(context, "pet").frameAt(0));
        } finally {
            store.prefs.edit().putString("characterPack", original).commit();
            zip.delete();
        }
    }

    @Test public void overlaysBlinkAndMouthWithoutReplacingTheExpression() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var store = Store.get(context);
        String original = store.text("characterPack", "");
        File zip = new File(context.getCacheDir(), "character-layers-test.zip");
        String manifest = "{\"expressions\":{\"idle\":\"idle.png\",\"happy\":\"happy.png\"},"
                + "\"layers\":{\"cup\":\"cup.png\",\"blink\":\"eyes.png\",\"talk_small\":\"mouth.png\"}}";
        try {
            try (var out = new ZipOutputStream(new FileOutputStream(zip))) {
                entry(out, "manifest.json", manifest.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                entry(out, "idle.png", patch(8, 0, 0, 8, android.graphics.Color.BLACK));
                entry(out, "happy.png", patch(8, 0, 0, 8, android.graphics.Color.GREEN));
                entry(out, "eyes.png", patch(8, 1, 1, 2, android.graphics.Color.RED));
                entry(out, "cup.png", patch(8, 3, 3, 2, android.graphics.Color.WHITE));
                entry(out, "mouth.png", patch(8, 5, 5, 2, android.graphics.Color.BLUE));
            }
            CharacterPack.install(context, Uri.fromFile(zip));
            var layers = CharacterPack.frame(context, "happy", true, "talk_small");
            assertTrue(layers instanceof android.graphics.drawable.LayerDrawable);
            assertEquals(3, ((android.graphics.drawable.LayerDrawable) layers).getNumberOfLayers());
            var sip = CharacterPack.frame(context, "happy", true, "talk_small", "sip");
            assertEquals(4, ((android.graphics.drawable.LayerDrawable) sip).getNumberOfLayers());
            var rendered = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888);
            try {
                layers.setBounds(0, 0, 8, 8);
                layers.draw(new android.graphics.Canvas(rendered));
                assertEquals(android.graphics.Color.GREEN, rendered.getPixel(4, 4));
                assertEquals(android.graphics.Color.RED, rendered.getPixel(1, 1));
                assertEquals(android.graphics.Color.BLUE, rendered.getPixel(5, 5));
            } finally { rendered.recycle(); }
            String loaded = store.text("characterPack", "");
            try (var out = new ZipOutputStream(new FileOutputStream(zip))) {
                entry(out, "manifest.json", manifest.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                entry(out, "idle.png", patch(8, 0, 0, 8, android.graphics.Color.BLACK));
                entry(out, "happy.png", patch(8, 0, 0, 8, android.graphics.Color.GREEN));
                entry(out, "eyes.png", patch(4, 1, 1, 2, android.graphics.Color.RED));
                entry(out, "mouth.png", patch(8, 5, 5, 2, android.graphics.Color.BLUE));
            }
            assertThrows(Exception.class, () -> CharacterPack.install(context, Uri.fromFile(zip)));
            assertEquals(loaded, store.text("characterPack", ""));
        } finally {
            store.prefs.edit().putString("characterPack", original).commit();
            zip.delete();
        }
    }

    private static byte[] patch(int size, int x, int y, int width, int color) {
        var image = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888);
        try {
            var paint = new android.graphics.Paint();
            paint.setColor(color);
            new android.graphics.Canvas(image).drawRect(x, y, x + width, y + width, paint);
            var png = new java.io.ByteArrayOutputStream();
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png);
            return png.toByteArray();
        } finally { image.recycle(); }
    }
}
