package dev.muse.plus;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * High-resolution private WebP character renderer with RAM-capped LRU caching,
 * smooth spring-damped motion transitions, blink/lip-sync arbitration, and
 * dedicated oblique three-quarter co-viewing pose support.
 */
final class WebpMascot extends Drawable {
    private static final String ROOT = "engawa/webp512/";
    private static final float PIVOT_X = 512f;
    private static final float PIVOT_Y = 972f;

    // Safe motion clamps inside the 1024x1024 coordinate space so head/ears never clip and feet stay grounded.
    static final float MAX_DX = 26f;
    static final float MIN_DY = -38f;
    static final float MAX_DY = 5f;
    static final float MAX_ANGLE = 5.0f;
    static final float MIN_ZOOM = -0.015f;
    static final float MAX_ZOOM = 0.020f;

    private static final ExecutorService DECODER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "WebpMascotDecode");
        t.setDaemon(true);
        return t;
    });

    // Shared memory-bounded LRU cache (~48 MB max) keeps 1024px retina quality without evicting pre-warmed core sprites.
    private static LruCache<String, Bitmap> bitmapCache;
    private static synchronized LruCache<String, Bitmap> cache() {
        if (bitmapCache == null) {
            bitmapCache = new LruCache<>(48 * 1024) {
                @Override protected int sizeOf(String key, Bitmap value) {
                    return Math.max(1, value.getAllocationByteCount() / 1024);
                }
            };
        }
        return bitmapCache;
    }

    /** Releases non-essential decoded sprites under background/low-memory pressure. */
    static synchronized void trimCache() {
        if (bitmapCache != null) bitmapCache.evictAll();
    }

    final MascotTrack track;
    private final AssetManager assets;
    private final Map<String, String> assetPaths = new HashMap<>();
    private final Set<String> pending = Collections.synchronizedSet(new HashSet<>());
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Rect canvasRect = new Rect(0, 0, 1024, 1024);
    private final java.util.function.BooleanSupplier interactive;
    private final int maxDecodeDim;

    private String face = "idle", stage = "idle", mouth = "", facing = "front";
    private float facingAngle = 0f;
    private long lifeStart;
    private boolean speaking, walking, blink, breathing = true, saving;
    private float amplitude = 1f;
    private float afterglow;
    private String lastDrawnAssetKey = "", lastRequestedAssetKey = "";
    private int drawnFrames;
    private String lastValidKey = "expressions/idle";
    private Bitmap idleBitmap;
    // Runtime optimization: only invalidate on input change, cadence caps from RuntimeBudget; flag can restore legacy.
    private String lastUpdateKey = "";
    private String lastContentKey = "";
    private long stateChangedAt = SystemClock.elapsedRealtime();
    private int activeCapMs = 38, idleCapMs = 84, idleStaticCapMs = 160;
    private boolean cadenceEnabled = true;

    void setCadenceEnabled(boolean enabled) { this.cadenceEnabled = enabled; }

    /** Phase 12 embodied D afterglow (0..0.38): a subtle additive residual, never touching the sprite path or lips. */
    void setAfterglow(float value) {
        float next = clamp(value, 0f, 1f);
        if (Math.abs(next - afterglow) > 0.0005f) {
            afterglow = next;
            invalidateSelf();
        }
    }

    String lastDrawnAssetKeyForTest() { return lastDrawnAssetKey; }
    String lastRequestedAssetKeyForTest() { return lastRequestedAssetKey; }
    int drawnFramesForTest() { return drawnFrames; }

    /** Thermal / power render caps from RuntimeBudget (defaults 38/84/160 ms). */
    void setRenderCaps(int activeMs, int idleMs, int idleStaticMs) {
        activeCapMs = Math.max(16, activeMs);
        idleCapMs = Math.max(16, idleMs);
        idleStaticCapMs = Math.max(idleCapMs, idleStaticMs);
    }

    // Smoothly damped transform state to eliminate sudden start/end snaps and breathing collisions.
    private float curX, curY, curAngle, curZoom;
    private long lastDrawAt = -1;
    private String lastAction = "";
    private long actionChangedAt = 0;

    private final Runnable tick = this::invalidateSelf;
    private static final Set<String> GAZE = Set.of("expressions/idle", "expressions/curious", "expressions/relaxed");
    private static final Set<String> BLINK_BLOCKED_FACES = Set.of(
            "expressions/sleep", "expressions/happy", "expressions/laugh", "expressions/laugh_big",
            "expressions/surprise", "expressions/blink", "poses/tea_sip", "poses/doze_sway", "poses/sleep_deep"
    );

    WebpMascot(AssetManager assets, java.util.function.BooleanSupplier interactive) throws Exception {
        this(assets, interactive, 1024);
    }

    WebpMascot(AssetManager assets, java.util.function.BooleanSupplier interactive, int maxDecodeDim) throws Exception {
        this.assets = assets;
        this.interactive = interactive;
        this.maxDecodeDim = Math.max(256, maxDecodeDim);
        JSONObject source;
        try (var stream = assets.open("engawa/manifest-light.json")) {
            source = new JSONObject(new String(stream.readAllBytes(), StandardCharsets.UTF_8))
                    .getJSONObject("sourceManifest");
        }
        track = new MascotTrack(source.getJSONObject("animations"));
        var folders = new ArrayList<>(List.of("expressions", "poses", "layers"));
        try (var stream = assets.open("engawa/expansion/manifest-expansion.json")) {
            track.expansion = new Expansion(new JSONObject(new String(stream.readAllBytes(), StandardCharsets.UTF_8)));
            folders.add("expansion/poses");
            folders.add("expansion/layers");
        } catch (java.io.FileNotFoundException absent) { /* Base pack only. */ }

        for (String folder : folders) {
            String base = folder.startsWith("expansion/") ? "engawa/" : ROOT;
            String[] entries = assets.list(base + folder);
            if (entries == null) continue;
            for (String path : entries) {
                if (!path.endsWith(".webp")) continue;
                String key = folder + "/" + path.replace(".webp", "");
                assetPaths.put(key, base + folder + "/" + path);
            }
        }
        if (track.expansion != null) {
            for (var clip : track.expansion.clips.values()) {
                for (var phase : clip.phases()) {
                    if (!assetPaths.containsKey(phase.path()) || !assetPaths.keySet().containsAll(phase.layers())) {
                        throw new IOException(phase.path());
                    }
                }
            }
        }
        for (var clip : track.sequences.values()) {
            for (var path : clip.paths()) {
                if (!assetPaths.containsKey(path)) throw new IOException(path);
            }
        }

        // Pre-warm the most frequent core frames synchronously on the caller's background loader thread
        // so the very first rendered frame is instant and razor-sharp.
        for (String hot : new String[]{
                "expressions/idle", "expressions/blink", "layers/blink_overlay",
                "layers/eyes_normal", "layers/pupil_left", "layers/pupil_right",
                "expressions/talk_small", "expressions/talk_large", "expressions/happy",
                "poses/coview_left", "poses/coview_right"
        }) {
            if (assetPaths.containsKey(hot)) {
                Bitmap b = decodeAndCache(hot);
                if ("expressions/idle".equals(hot)) idleBitmap = b;
            }
        }
    }

    boolean hasObliquePoses() {
        return assetPaths.containsKey("poses/coview_left") && assetPaths.containsKey("poses/coview_right");
    }

    void setFacing(String facing, float angle) {
        this.facing = facing == null ? "front" : facing;
        this.facingAngle = angle;
    }

    void update(String expression, String stage, long life, boolean walk, boolean speaking, String mouth,
                boolean blink, boolean breathing, boolean saving, float amplitude) {
        long now = SystemClock.elapsedRealtime();
        if (cadenceEnabled) {
            String contentKey = expression + "/" + stage + "/" + walk + "/" + speaking + "/" + mouth + "/"
                    + breathing + "/" + saving + "/" + amplitude + "/" + Math.round(afterglow * 1000f) + "/"
                    + facing + "/" + Math.round(facingAngle);
            String fullKey = contentKey + "/" + blink;
            boolean contentChanged = !contentKey.equals(lastContentKey);
            if (!fullKey.equals(lastUpdateKey)) {
                lastUpdateKey = fullKey;
                invalidateSelf();
            }
            if (contentChanged) {
                lastContentKey = contentKey;
                stateChangedAt = now;
                invalidateSelf();
            }
        }
        face = expression;
        this.stage = stage;
        lifeStart = now - life;
        this.walking = walk;
        this.speaking = speaking;
        this.mouth = mouth;
        this.blink = blink;
        this.breathing = breathing;
        this.saving = saving;
        this.amplitude = amplitude;
        if (!cadenceEnabled) invalidateSelf();
    }

    private String cacheKey(String key) { return maxDecodeDim + ":" + key; }

    private Bitmap decodeAndCache(String key) {
        String rel = assetPaths.get(key);
        if (rel == null) return null;
        String ck = cacheKey(key);
        Bitmap existing = cache().get(ck);
        if (existing != null && !existing.isRecycled()) return existing;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (var in = assets.open(rel)) { BitmapFactory.decodeStream(in, null, bounds); }
            int sample = 1;
            int longest = Math.max(bounds.outWidth, bounds.outHeight);
            while (longest / (sample * 2) >= maxDecodeDim) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp;
            try (var in = assets.open(rel)) { bmp = BitmapFactory.decodeStream(in, null, opts); }
            if (bmp != null) cache().put(ck, bmp);
            return bmp;
        } catch (IOException | OutOfMemoryError error) {
            return null;
        }
    }

    private Bitmap getBitmapAsync(String key) {
        if (!assetPaths.containsKey(key)) return null;
        Bitmap cached = cache().get(cacheKey(key));
        if (cached != null && !cached.isRecycled()) return cached;
        if (pending.add(key)) {
            DECODER.execute(() -> {
                decodeAndCache(key);
                pending.remove(key);
                mainHandler.post(this::invalidateSelf);
            });
        }
        return null;
    }

    private boolean render(Canvas c, String key) {
        Bitmap bitmap = getBitmapAsync(key);
        if (bitmap != null) {
            c.drawBitmap(bitmap, null, canvasRect, paint);
            return true;
        }
        return false;
    }

    private static float wave(long t, int period) {
        return (float) Math.sin(2.0 * Math.PI * (t % period) / period);
    }

    static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    @Override public void draw(Canvas c) {
        unscheduleSelf(tick);
        if (!interactive.getAsBoolean()) return;
        long now = SystemClock.elapsedRealtime();
        var frame = track.choose(now, face, stage, now - lifeStart, walking, speaking, mouth);
        long t = frame.elapsed();
        float power = clamp(amplitude * frame.strength(), 0f, 1.15f);

        String action = frame.action();
        if (!action.equals(lastAction)) {
            lastAction = action;
            actionChangedAt = now;
        }
        // Smooth ease-in envelope over 150ms when starting any new action so transitions never jerk.
        float actionEnv = Math.min(1f, Math.max(0f, (now - actionChangedAt) / 150f));
        actionEnv = actionEnv * actionEnv * (3f - 2f * actionEnv);

        // Breathing stays gentle, chest-anchored, and yields smoothly when active gestures/sleep take over.
        float w = wave(now, 3400);
        float breath = breathing ? (1f + w) * 0.5f : 0f;
        boolean majorAction = !action.isEmpty() && !action.equals("rest") && !action.equals("read") && !action.equals("tea");
        float breathWeight = action.equals("sleep") ? 0.35f : majorAction ? 0.25f : 1.0f;

        float tx = 0f;
        float ty = -3.2f * breath * breathWeight;
        float tangle = 0.55f * w * breathWeight;
        float tzoom = 0.007f * breath * breathWeight;

        switch (action) {
            case "pet" -> { tangle += 2.2f * wave(t, 1800) * actionEnv; ty += -3.5f * (1f + wave(t, 900)) * actionEnv; }
            case "win" -> ty += -28f * Math.abs(wave(t, 760)) * actionEnv;
            case "surprise" -> ty += -20f * (float) Math.exp(-t / 350.0) * Math.max(0f, wave(t, 320)) * actionEnv;
            case "sad", "lose" -> { float p = Math.min(1f, t / 2400f) * actionEnv; ty += 4f * p; tzoom -= 0.008f * p; }
            case "sleep" -> { tzoom = breathing ? 0.005f * (1f + wave(t, 4600)) : 0f; ty = 0f; tangle = 0.6f * wave(t, 4600); }
            case "read" -> {
                tangle += 0.7f * wave(t, 2800);
                // A small lean into the next page, without moving the feet.
                if (stage.equals("page") || stage.equals("bookmark")) {
                    long start = stage.equals("page") ? t / 6000 * 6000 : t < 1000 ? 0 : 17000;
                    float turn = (float)Math.sin(Math.PI * clamp((t-start)/900f,0,1));
                    tangle += 2.1f * turn;
                    tzoom += .012f * turn;
                }
            }
            case "wave", "greeting" -> {
                float arc = (float)Math.sin(Math.PI * clamp(t/1450f,0,1));
                tangle += action.equals("wave") ? 3.5f * wave(t,700)*arc : -2.5f*arc;
                ty += (action.equals("wave") ? -6f : 5f)*arc;
            }
            case "tea" -> {
                float savor = (float)Math.sin(Math.PI * clamp((t-800)/1400f,0,1));
                tangle -= 2.4f * savor;
                tzoom += .012f * savor;
                ty += 4f * (float)Math.sin(Math.PI * clamp((t-5200)/2000f,0,1));
            }
            case "rest" -> { tzoom = 0.006f * breath; ty = -2.5f * breath; }
            case "angry", "pout" -> { tx += 4.5f * wave(t, 220) * actionEnv; tangle -= 2.2f * actionEnv; tzoom += 0.010f * actionEnv; }
            case "shy", "blush", "tear" -> { tangle += 2.8f * wave(t, 2400) * actionEnv; ty += 3f * wave(t, 2300) * actionEnv; }
            case "worry" -> { tx += 3.5f * wave(t, 210) * actionEnv; tzoom -= 0.010f * actionEnv; }
            case "curious", "interesting" -> { tangle += 3.0f * wave(t, 2900) * actionEnv; tzoom += 0.010f * actionEnv; }
            case "laugh", "laugh_big" -> { tangle += 2.8f * wave(t, 640) * actionEnv; ty += -10f * Math.abs(wave(t, 640)) * actionEnv; }
            case "music" -> { tangle += 3.6f * wave(t, 1140) * actionEnv; ty += -11f * Math.abs(wave(t, 1140)) * actionEnv; }
            case "tense" -> tx += 2.5f * wave(t, 170) * actionEnv;
            case "walk" -> ty += -10f * Math.abs(wave(t, 420)) * actionEnv;
        }

        var extra = track.expansion == null ? null : track.expansion.clips.get(action);
        var sample = extra == null ? null : extra.at(t);
        if (sample != null) {
            var m = sample.phase().motion();
            float arc = (float) Math.sin(Math.PI * sample.progress()) * actionEnv;
            float beat = wave(t, 580);
            if (m.contains("dy -") || m.contains("sink") || m.contains("bob")) {
                // Normalized natural amplitudes (preventing the old 60*1.65=99px out-of-bounds head clipping!)
                int size = m.contains("60px") || m.contains("55px") || m.contains("50px") ? 28
                        : m.contains("40px") || m.contains("35px") || m.contains("30px") ? 22
                        : m.contains("20px") ? 18 : m.contains("14px") ? 13 : m.contains("10px") ? 9 : 6;
                float pulse = m.contains("x2") ? Math.abs(wave(t, Math.max(1, sample.phase().ms()))) : arc;
                if (m.contains("beat")) pulse = Math.abs(beat) * actionEnv;
                if (m.contains("stomp")) pulse = Math.abs(wave(t, Math.max(1, sample.phase().ms() / 3))) * actionEnv;
                boolean sink = m.contains("sink") || m.contains("+8px");
                ty += (sink ? Math.min(4f, size * 0.45f) : -size) * pulse;
            }
            if (m.contains("rotate") || m.contains("sway")) {
                float degrees = m.contains("6deg") ? 4.2f : m.contains("5deg") ? 3.8f
                        : m.contains("2deg") ? 1.8f : m.contains("3deg") ? 2.6f : 3.2f;
                tangle += degrees * wave(t, m.contains("0.27") ? 320 : m.contains("fast") ? 380 : m.contains("beat") ? 580 : 820) * actionEnv;
            }
            if (m.contains("dx")) tx += wave(t, m.contains("slow") ? 1600 : 190) * (m.contains("4px") ? 5f : 3f) * actionEnv;
            if (m.contains("scale")) tzoom += arc * (m.contains("0.9") ? -0.014f : m.contains("breathing") ? 0f : 0.015f);
            if (m.contains("gaze")) tangle += 2.2f * wave(t, 1800) * actionEnv;
            if (m.contains("translate") || m.contains("screen edge")) tx += 14f * arc;
        }

        // Clamp targets strictly inside safe margins
        tx = clamp(tx * power, -MAX_DX, MAX_DX);
        ty = clamp(ty * power, MIN_DY, MAX_DY);
        tangle = clamp(tangle * power, -MAX_ANGLE, MAX_ANGLE);
        tzoom = clamp(tzoom * power, MIN_ZOOM, MAX_ZOOM);
        if (afterglow > 0f && !saving) {
            // Lingering emotion after a sequence: additive sway/breath scale only; sprite/lips stay untouched.
            tangle = clamp(tangle + 0.9f * afterglow * wave(now, 2900), -MAX_ANGLE, MAX_ANGLE);
            tzoom = clamp(tzoom + 0.006f * afterglow * wave(now, 4100), MIN_ZOOM, MAX_ZOOM);
        }

        // Exponential damping between frames for silky smooth transitions
        float dt = lastDrawAt < 0 ? 1f : Math.min(0.25f, Math.max(0.016f, (now - lastDrawAt) / 1000f));
        lastDrawAt = now;
        float alpha = lastDrawAt == now && dt >= 0.24f ? 1f : 1f - (float) Math.exp(-12.0 * dt);
        curX += (tx - curX) * alpha;
        curY += (ty - curY) * alpha;
        curAngle += (tangle - curAngle) * alpha;
        curZoom += (tzoom - curZoom) * alpha;

        // Resolve sprite key, using dedicated oblique co-viewing art when facing the watched screen!
        String key = assetPaths.containsKey(frame.path()) ? frame.path() : "expressions/idle";
        boolean useOblique = "screen".equals(facing) && !speaking && action.isEmpty() && hasObliquePoses()
                && (key.equals("expressions/idle") || key.equals("expressions/curious") || key.equals("expressions/relaxed"));
        if (useOblique) {
            key = facingAngle < 0 ? "poses/coview_left" : "poses/coview_right";
        }

        boolean canBlink = blink && !speaking && !BLINK_BLOCKED_FACES.contains(key);
        boolean overlayBlink = canBlink && assetPaths.containsKey("layers/blink_overlay")
                && (key.equals("expressions/idle") || key.equals("expressions/curious") || key.equals("expressions/think")
                || key.equals("expressions/serious") || key.equals("expressions/worry") || key.equals("expressions/shy")
                || key.equals("poses/tea") || key.equals("poses/read"));
        if (canBlink && !overlayBlink && (GAZE.contains(key) || key.equals("expressions/sleepy"))) {
            key = "expressions/blink";
        }
        lastRequestedAssetKey = key;

        int saved = c.save();
        var bounds = getBounds();
        c.translate(bounds.left, bounds.top);
        c.scale(bounds.width() / 1024f, bounds.height() / 1024f);
        c.translate(curX, curY);
        c.rotate(curAngle, PIVOT_X, PIVOT_Y);
        c.scale(1f + curZoom, 1f + curZoom, PIVOT_X, PIVOT_Y);

        // Phase 8: short cross-fade when MascotTrack switched sprite paths, so a new pose/expression does not snap.
        String blendPath = track.previousPath(now);
        float blend = track.transitionBlend(now);
        boolean crossfade = blend < .999f && !blendPath.isEmpty() && !blendPath.equals(key)
                && assetPaths.containsKey(blendPath);
        int savedPaintAlpha = paint.getAlpha();
        if (crossfade) render(c, blendPath);
        if (crossfade) paint.setAlpha(Math.round(savedPaintAlpha * blend));
        boolean drewBase = render(c, key);
        if (crossfade) paint.setAlpha(savedPaintAlpha);
        if (drewBase) {
            lastValidKey = key;
            lastDrawnAssetKey = key;
            drawnFrames++;
        } else {
            drewBase = render(c, lastValidKey);
            if (!drewBase && idleBitmap != null && !idleBitmap.isRecycled()) {
                c.drawBitmap(idleBitmap, null, canvasRect, paint);
                drewBase = true;
                lastDrawnAssetKey = "expressions/idle";
                drawnFrames++;
            }
        }
        if (overlayBlink && drewBase) {
            render(c, "layers/blink_overlay");
        }
        if (sample != null) {
            for (String layer : sample.phase().layers()) render(c, layer);
        }
        if (GAZE.contains(key) && !canBlink && !speaking && !useOblique) {
            // Subtle eye micro-gaze clamped safely inside eye bounds (<= 4px X, <= 2.5px Y)
            if (assetPaths.containsKey("layers/pupil_left") && assetPaths.containsKey("layers/pupil_right")) {
                render(c, "layers/eyes_normal");
                int eyes = c.save();
                c.translate(4.0f * wave(now, 5100) * power, 2.5f * wave(now, 7200) * power);
                render(c, "layers/pupil_left");
                render(c, "layers/pupil_right");
                c.restoreToCount(eyes);
            }
        }
        c.restoreToCount(saved);

        if (!saving && amplitude > 0) {
            int intervalMs;
            if (!cadenceEnabled) {
                intervalMs = action.isEmpty() || action.equals("sleep") ? 72 : 38;
            } else if (action.isEmpty() || action.equals("sleep")) {
                intervalMs = now - stateChangedAt >= 10_000L ? idleStaticCapMs : idleCapMs;
            } else {
                intervalMs = activeCapMs;
            }
            scheduleSelf(tick, SystemClock.uptimeMillis() + intervalMs);
        }
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
