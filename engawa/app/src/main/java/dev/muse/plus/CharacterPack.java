package dev.muse.plus;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONObject;

final class CharacterPack {
    private static final long MAX_TOTAL = 32L * 1024 * 1024;
    private static final int MAX_FILE = 8 * 1024 * 1024;
    private static final String[] EXPRESSIONS = {"idle", "happy", "laugh", "surprise", "think",
            "worry", "sad", "serious", "sleepy", "sleep", "blink", "talk_small", "talk_large", "relaxed", "tea", "read"};
    private static final Set<String> LAYERS = Set.of("blink", "talk_small", "talk_large", "body", "face", "eyes", "hair", "ears", "hands", "cup", "book", "accessory");
    private static android.util.LruCache<String, Bitmap> cacheInstance;
    private static synchronized android.util.LruCache<String, Bitmap> cache() {
        if (cacheInstance == null) {
            cacheInstance = new android.util.LruCache<>(24576) {
                @Override protected int sizeOf(String key, Bitmap value) { return Math.max(1, value.getAllocationByteCount() / 1024); }
            };
        }
        return cacheInstance;
    }
    static boolean isExpression(String name) { return java.util.Arrays.asList(EXPRESSIONS).contains(name); }
    private static File root(Context c) { return new File(c.getNoBackupFilesDir(), "character-packs"); }

    static void install(Context context, Uri uri) throws Exception {
        File root = root(context);
        if (!root.exists() && !root.mkdirs()) throw new IOException("保存先を作成できません");
        File staging = new File(root, UUID.randomUUID().toString());
        if (!staging.mkdir()) throw new IOException("保存先を作成できません");
        boolean committed = false;
        try {
            Map<String, File> entries = new HashMap<>();
            long total = 0;
            int count = 0;
            try (var raw = context.getContentResolver().openInputStream(uri)) {
                if (raw == null) throw new IOException("ZIP を開けません");
                try (var zip = new ZipInputStream(raw)) {
                    for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                        if (++count > 100) throw new IOException("ZIP 内のファイルが多すぎます");
                        String name = entry.getName();
                        if (!name.matches("[A-Za-z0-9_-]+\\.(png|json)") || entry.isDirectory()
                                || entries.containsKey(name)) throw new IOException("ZIP 内のファイル名が不正です");
                        int limit = name.equals("manifest.json") ? 65536 : MAX_FILE;
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        byte[] buffer = new byte[16384];
                        for (int n; (n = zip.read(buffer)) != -1;) {
                            total += n;
                            if (total > MAX_TOTAL || bytes.size() + n > limit) throw new IOException("ZIP の展開容量が上限を超えています");
                            bytes.write(buffer, 0, n);
                        }
                        File output = new File(staging, name);
                        try (var stream = new FileOutputStream(output)) {
                            bytes.writeTo(stream);
                            stream.getFD().sync();
                        }
                        entries.put(name, output);
                    }
                }
            }
            File manifest = entries.get("manifest.json");
            if (manifest == null) throw new IOException("manifest.json がありません");
            JSONObject data = new JSONObject(new String(java.nio.file.Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8));
            JSONObject expressions = data.getJSONObject("expressions");
            if (!expressions.has("idle")) throw new IOException("idle 表情が必要です");
            AnimationSpec.validate(data);
            JSONObject layers = data.optJSONObject("layers");
            if (data.has("layers") && layers == null) throw new IOException("layers の形式が不正です");
            long canvas = validateImage(entries, expressions.getString("idle"));
            for (String key : EXPRESSIONS) {
                if (!expressions.has(key) || "idle".equals(key)) continue;
                if (validateImage(entries, expressions.getString(key)) != canvas && layers != null && layers.length() > 0)
                    throw new IOException("レイヤー素材では全表情のキャンバスを揃えてください");
            }
            if (layers != null) {
                for (var keys = layers.keys(); keys.hasNext();) {
                    String key = keys.next();
                    if (!LAYERS.contains(key) || validateImage(entries, layers.getString(key)) != canvas)
                        throw new IOException("レイヤー名またはキャンバスが不正です");
                }
            }
            if (!Store.get(context).prefs.edit().putString("characterPack", staging.getName()).commit()) {
                throw new IOException("素材を保存できません");
            }
            committed = true;
        } finally {
            if (!committed) deleteTree(staging);
        }
    }

    private static long validateImage(Map<String, File> entries, String name) throws IOException {
        File image = entries.get(name);
        if (image == null || !name.endsWith(".png")) throw new IOException("表情ファイルがありません");
        var options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(image.getPath(), options);
        if (!"image/png".equals(options.outMimeType) || options.outWidth <= 0 || options.outHeight <= 0
                || options.outWidth > 2048 || options.outHeight > 2048) throw new IOException("PNG のサイズが不正です");
        long canvas = ((long) options.outWidth << 32) | options.outHeight;
        options.inJustDecodeBounds = false;
        options.inSampleSize = 4;
        var bitmap = BitmapFactory.decodeFile(image.getPath(), options);
        if (bitmap == null) throw new IOException("PNG を読み込めません");
        bitmap.recycle();
        return canvas;
    }

    static AnimationSpec animation(Context context, String name) {
        String id = Store.get(context).text("characterPack", "");
        if (!id.matches("[a-f0-9-]{36}")) return null;
        try {
            File manifest = new File(new File(root(context), id), "manifest.json");
            JSONObject data = new JSONObject(new String(java.nio.file.Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8));
            return AnimationSpec.parse(data, name);
        } catch (Exception error) { return null; }
    }

    static Drawable expression(Context context, String name) {
        return frame(context, name, false, "");
    }

    static Drawable frame(Context context, String name, boolean blink, String mouth) {
        return frame(context, name, blink, mouth, "idle");
    }

    static Drawable frame(Context context, String name, boolean blink, String mouth, String stage) {
        return frame(context, name, blink, mouth, stage, 0);
    }

    static Drawable frame(Context context, String name, boolean blink, String mouth, String stage, long elapsed) {
        String id = Store.get(context).text("characterPack", "");
        if (!id.matches("[a-f0-9-]{36}")) return null;
        File directory = new File(root(context), id);
        try {
            File manifest = new File(directory, "manifest.json");
            JSONObject data = new JSONObject(new String(java.nio.file.Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8));
            JSONObject expressions = data.getJSONObject("expressions");
            JSONObject layers = data.optJSONObject("layers");
            String eyeFile = blink && layers != null ? layers.optString("blink") : "";
            String mouthFile = !mouth.isEmpty() && layers != null ? layers.optString(mouth) : "";
            if (blink && eyeFile.isEmpty() && expressions.has("blink")) {
                return drawable(context, directory, expressions.getString("blink"));
            }
            if (!mouth.isEmpty() && mouthFile.isEmpty() && eyeFile.isEmpty() && expressions.has(mouth)) {
                return drawable(context, directory, expressions.getString(mouth));
            }
            Drawable base = drawable(context, directory, expressions.optString(name, expressions.getString("idle")));
            if (base == null || layers == null) return base;
            float strength = Store.get(context).number("expressionStrength", 60) / 100f;
            var parts = new java.util.ArrayList<Drawable>(3);
            String[] order = {"body", "face", "eyes", "hair", "ears", "book", "cup", "hands", "accessory"};
            for (String part : order) {
                if (part.equals("face")) parts.add(base);
                if (part.equals("eyes") && !eyeFile.isEmpty()) continue;
                if (part.equals("book") && !Set.of("open_book","read","page","ponder","bookmark","watch_book").contains(stage)) continue;
                if (part.equals("cup") && !Set.of("hold","aroma","lift","sip","satisfied","lower","watch_cup").contains(stage)) continue;
                Drawable item = drawable(context, directory, layers.optString(part));
                if (item != null) parts.add(new MovingLayer(item, part, stage, name, strength, elapsed));
            }
            Drawable eyes = drawable(context, directory, eyeFile);
            Drawable lips = drawable(context, directory, mouthFile);
            if (eyes != null) parts.add(eyes);
            if (lips != null) parts.add(lips);
            return parts.size() == 1 ? base : new LayerDrawable(parts.toArray(Drawable[]::new));
        } catch (Exception error) { return null; }
    }

    private static Drawable drawable(Context context, File directory, String file) {
        if (!file.matches("[A-Za-z0-9_-]+\\.png")) return null;
        String key = directory.getName() + "/" + file;
        Bitmap bitmap = cache().get(key);
        if (bitmap == null) {
            File image = new File(directory, file);
            var options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(image.getPath(), options);
            options.inJustDecodeBounds = false;
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 1024) options.inSampleSize *= 2;
            bitmap = BitmapFactory.decodeFile(image.getPath(), options);
            if (bitmap == null) return null;
            cache().put(key, bitmap);
        }
        return new BitmapDrawable(context.getResources(), bitmap);
    }

    static void clear(Context context) throws IOException {
        if (cacheInstance != null) cacheInstance.evictAll();
        File directory = root(context);
        if (!directory.exists()) return;
        try (var paths = java.nio.file.Files.walk(directory.toPath())) {
            for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                java.nio.file.Files.delete(path);
            }
        }
    }

    private static void deleteTree(File dir) {
        File[] files = dir.listFiles();
        if (files != null) for (File file : files) file.delete();
        dir.delete();
    }
}
