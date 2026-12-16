package dev.muse.plus;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.View;
import java.io.IOException;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Painted Japanese veranda (縁側) scene with composition-locked time-of-day and rain crossfades,
 * plus subtle, contextual foreground ambient animations (sakura petals, komorebi, teacup steam,
 * pond ripples, wind chime shimmer, night fireflies & shoji glow, rain drops).
 *
 * Keeps at most 3 decoded scene bitmaps cached to stay RAM-friendly on Motorola edge 40,
 * and stops all drawing/timers whenever hidden or screen-off.
 */
final class VerandaScene extends View {
    enum Phase {
        MORNING("veranda/veranda_morning.webp"),
        DAY("veranda/veranda_day.webp"),
        EVENING("veranda/veranda_evening.webp"),
        NIGHT("veranda/veranda_night.webp"),
        RAIN("veranda/veranda_rain.webp");

        final String assetPath;
        Phase(String assetPath) { this.assetPath = assetPath; }
    }

    /** Pure blend descriptor testable on JVM without Android bitmaps. */
    record Blend(Phase primary, Phase secondary, float secondaryAlpha, float daylight, boolean rain) {}

    // Normalized UV coordinates calibrated directly to the composition-locked 756x1344 master illustration.
    static final float ZABUTON_UV_X = 0.520f;
    static final float FLOOR_UV_Y = 0.838f;
    private static final float TEACUP_UV_X = 0.828f;
    private static final float TEACUP_UV_Y = 0.728f;
    private static final float POND_UV_X = 0.695f;
    private static final float POND_UV_Y = 0.652f;
    private static final float FURIN_UV_X = 0.878f;
    private static final float FURIN_UV_Y = 0.215f;
    private static final float SHOJI_UV_X = 0.055f;
    private static final float SHOJI_UV_Y = 0.460f;

    private static final ExecutorService DECODER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "VerandaSceneDecode");
        t.setDaemon(true);
        return t;
    });
    private static final Map<Phase, Bitmap> CACHE = new LinkedHashMap<>(4, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Phase, Bitmap> eldest) {
            return size() > 3;
        }
    };
    private static final java.util.Set<Phase> LOADING = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    /** Releases cached scene bitmaps when the app moves to background under memory pressure. */
    static void trimCache() {
        synchronized (CACHE) { CACHE.clear(); }
    }

    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint fxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path petalPath = new Path();
    private final Matrix drawMatrix = new Matrix();
    private final float[] mappedPoint = new float[2];
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final PowerManager power;
    private final AssetManager assets;

    private boolean active;
    private boolean rain;
    private double overrideHour = -1;
    private Boolean overrideRain = null;
    private float anchorX;
    private float anchorFloorY;
    private int sourceW = 756;
    private int sourceH = 1344;

    VerandaScene(Context c, boolean rain) {
        super(c);
        this.rain = rain;
        this.power = c.getSystemService(PowerManager.class);
        this.assets = c.getAssets();
        setWillNotDraw(false);
    }

    void setRain(boolean value) {
        if (this.rain != value) {
            this.rain = value;
            invalidate();
        }
    }

    /** Deterministic time/weather override for previews and automated visual tests. Pass -1 to restore live clock. */
    void setPreviewOverride(double hour, Boolean rainMode) {
        this.overrideHour = hour;
        this.overrideRain = rainMode;
        if (hour >= 0) {
            Blend b = computeBlend(hour, rainMode != null ? rainMode : rain);
            loadSyncForPreview(b.primary());
            if (b.secondaryAlpha() > 0.01f) loadSyncForPreview(b.secondary());
        }
        invalidate();
    }

    void running(boolean on) {
        active = on;
        if (on) invalidate();
    }

    float anchorX() { return anchorX > 0 ? anchorX : getWidth() * ZABUTON_UV_X; }
    float anchorFloorY() { return anchorFloorY > 0 ? anchorFloorY : getHeight() * FLOOR_UV_Y; }

    /** Subtle environmental color harmony for the character so she feels lit by the veranda. */
    int ambientTintColor() {
        Blend b = currentBlend();
        if (b.rain()) return Color.argb(18, 175, 195, 220);
        if (b.primary() == Phase.NIGHT || (b.secondary() == Phase.NIGHT && b.secondaryAlpha() > 0.55f)) {
            return Color.argb(26, 232, 198, 176); // cozy indoor shoji warmth balanced against moonlit night
        }
        if (b.primary() == Phase.EVENING || (b.secondary() == Phase.EVENING && b.secondaryAlpha() > 0.45f)) {
            return Color.argb(24, 255, 188, 140); // soft sunset peach-gold kiss
        }
        if (b.primary() == Phase.MORNING) {
            return Color.argb(14, 255, 224, 210); // gentle rose-gold morning light
        }
        return Color.TRANSPARENT;
    }

    /** Pure civil-time -> scene phase blend function. */
    static Blend computeBlend(double hour, boolean rainMode) {
        double h = ((hour % 24.0) + 24.0) % 24.0;
        if (rainMode) {
            float dayFactor = (h >= 6.0 && h <= 19.0) ? 0.85f : 0.30f;
            return new Blend(Phase.RAIN, Phase.RAIN, 0f, dayFactor, true);
        }
        if (h < 5.0) {
            return new Blend(Phase.NIGHT, Phase.NIGHT, 0f, 0.0f, false);
        } else if (h < 6.5) {
            float f = smoothstep((float) ((h - 5.0) / 1.5));
            return new Blend(Phase.NIGHT, Phase.MORNING, f, f * 0.65f, false);
        } else if (h < 8.5) {
            return new Blend(Phase.MORNING, Phase.MORNING, 0f, 0.80f, false);
        } else if (h < 10.0) {
            float f = smoothstep((float) ((h - 8.5) / 1.5));
            return new Blend(Phase.MORNING, Phase.DAY, f, 0.80f + 0.20f * f, false);
        } else if (h < 16.0) {
            return new Blend(Phase.DAY, Phase.DAY, 0f, 1.0f, false);
        } else if (h < 17.3) {
            float f = smoothstep((float) ((h - 16.0) / 1.3));
            return new Blend(Phase.DAY, Phase.EVENING, f, 1.0f - 0.30f * f, false);
        } else if (h < 18.6) {
            return new Blend(Phase.EVENING, Phase.EVENING, 0f, 0.65f, false);
        } else if (h < 20.0) {
            float f = smoothstep((float) ((h - 18.6) / 1.4));
            return new Blend(Phase.EVENING, Phase.NIGHT, f, 0.65f * (1f - f), false);
        }
        return new Blend(Phase.NIGHT, Phase.NIGHT, 0f, 0.0f, false);
    }

    private static float smoothstep(float x) {
        float t = Math.max(0f, Math.min(1f, x));
        return t * t * (3f - 2f * t);
    }

    private Blend currentBlend() {
        double hour;
        if (overrideHour >= 0) {
            hour = overrideHour;
        } else {
            ZonedDateTime local = ZonedDateTime.now();
            hour = local.getHour() + local.getMinute() / 60.0;
        }
        boolean r = overrideRain != null ? overrideRain : rain;
        return computeBlend(hour, r);
    }

    private Bitmap getSceneBitmap(Phase phase) {
        synchronized (CACHE) {
            Bitmap cached = CACHE.get(phase);
            if (cached != null && !cached.isRecycled()) return cached;
        }
        if (LOADING.add(phase)) {
            DECODER.execute(() -> {
                Bitmap decoded = decodePhase(phase);
                LOADING.remove(phase);
                if (decoded != null) {
                    synchronized (CACHE) { CACHE.put(phase, decoded); }
                    mainHandler.post(this::invalidate);
                }
            });
        }
        return null;
    }

    private void loadSyncForPreview(Phase phase) {
        synchronized (CACHE) {
            if (CACHE.containsKey(phase)) return;
        }
        Bitmap decoded = decodePhase(phase);
        if (decoded != null) {
            synchronized (CACHE) { CACHE.put(phase, decoded); }
        }
    }

    private Bitmap decodePhase(Phase phase) {
        try (var input = assets.open(phase.assetPath)) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565; // Opaque background: 2 bytes/px = ~2 MB per full-res illustration!
            return BitmapFactory.decodeStream(input, null, opts);
        } catch (IOException | OutOfMemoryError error) {
            return null;
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        updateProjection(w, h);
    }

    private void updateProjection(int viewW, int viewH) {
        if (viewW <= 0 || viewH <= 0) return;
        float sx = viewW / (float) sourceW;
        float sy = viewH / (float) sourceH;
        float scale = Math.max(sx, sy);
        float drawnW = sourceW * scale;
        float drawnH = sourceH * scale;
        float dx = (viewW - drawnW) * 0.5f;
        // Anchor vertical crop toward the veranda floor whenever viewport is wider/shorter than 9:16
        // (covers both landscape mode and portrait mode when the IME keyboard is open!).
        float dy;
        float viewRatio = viewW / (float) viewH;
        float srcRatio = sourceW / (float) sourceH;
        if (viewRatio > srcRatio + 0.05f) {
            float targetFloorFrac = viewW > viewH ? 0.85f : 0.86f;
            float desiredDy = viewH * targetFloorFrac - sourceH * FLOOR_UV_Y * scale;
            dy = Math.min(0f, Math.max(viewH - drawnH, desiredDy));
        } else {
            dy = (viewH - drawnH) * 0.5f;
        }
        drawMatrix.reset();
        drawMatrix.postScale(scale, scale);
        drawMatrix.postTranslate(dx, dy);

        mapUv(ZABUTON_UV_X, FLOOR_UV_Y);
        anchorX = mappedPoint[0];
        anchorFloorY = mappedPoint[1];
    }

    private void mapUv(float u, float v) {
        mappedPoint[0] = u * sourceW;
        mappedPoint[1] = v * sourceH;
        drawMatrix.mapPoints(mappedPoint);
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible && active) invalidate();
    }

    private static float sin(double x) { return (float) Math.sin(x); }
    private static float cos(double x) { return (float) Math.cos(x); }

    @Override protected void onDraw(Canvas c) {
        if (getWidth() <= 0 || getHeight() <= 0) return;
        if (!active && overrideHour < 0) return;
        if (overrideHour < 0 && (!isShown() || (power != null && !power.isInteractive()))) return;

        Blend blend = currentBlend();
        Bitmap primary = getSceneBitmap(blend.primary());
        Bitmap secondary = blend.secondaryAlpha() > 0.01f ? getSceneBitmap(blend.secondary()) : null;
        if (primary != null && (primary.getWidth() != sourceW || primary.getHeight() != sourceH)) {
            sourceW = primary.getWidth();
            sourceH = primary.getHeight();
        }
        updateProjection(getWidth(), getHeight());

        if (primary != null) {
            bitmapPaint.setAlpha(255);
            c.drawBitmap(primary, drawMatrix, bitmapPaint);
            if (secondary != null && blend.secondaryAlpha() > 0.01f) {
                bitmapPaint.setAlpha(Math.round(255 * blend.secondaryAlpha()));
                c.drawBitmap(secondary, drawMatrix, bitmapPaint);
                bitmapPaint.setAlpha(255);
            }
        } else {
            drawWarmFallbackBackdrop(c, blend);
        }

        // Subtle, contextual foreground motion (never all effects at once!)
        float t = overrideHour >= 0 ? 12.5f : (SystemClock.elapsedRealtime() % 86400000L) / 1000f;
        float w = getWidth(), h = getHeight();

        // 1. Delicate teacup steam rising above the painted green teacup
        drawTeaSteam(c, t, blend.daylight());

        // 2. Subtle pond water ripples in the garden pond
        drawPondRipples(c, t, blend.rain());

        // 3. Delicate wind-chime (furin) sunlight glint / gentle highlight
        drawFurinGlint(c, t, blend.daylight(), blend.rain());

        if (blend.rain()) {
            // 4A. Tranquil spring raindrops + eaves droplets
            drawRain(c, w, h, t);
        } else if (blend.daylight() < 0.25f) {
            // 4B. Serene night: warm shoji indoor glow breathing softly + gentle fireflies over the garden
            drawNightGlowAndFireflies(c, w, h, t, 1f - blend.daylight() * 4f);
        } else {
            // 4C. Morning / Day / Evening: drifting translucent sakura petals + subtle komorebi light motes
            drawKomorebiAndPetals(c, w, h, t, blend.daylight(), blend.primary() == Phase.EVENING || blend.secondary() == Phase.EVENING);
        }

        if (active && overrideHour < 0) {
            boolean saving = power != null && power.isPowerSaveMode();
            postInvalidateDelayed(saving ? 240 : 48);
        }
    }

    private void drawWarmFallbackBackdrop(Canvas c, Blend blend) {
        int top = blend.daylight() < 0.25f ? 0xFF282E4E : blend.rain() ? 0xFFC8D3DF : 0xFFFCE2E8;
        int bot = blend.daylight() < 0.25f ? 0xFF4B3D52 : 0xFFFDF5EE;
        fxPaint.setShader(new LinearGradient(0, 0, 0, getHeight(), top, bot, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, getWidth(), getHeight(), fxPaint);
        fxPaint.setShader(null);
    }

    private void drawTeaSteam(Canvas c, float t, float daylight) {
        mapUv(TEACUP_UV_X, TEACUP_UV_Y);
        float baseX = mappedPoint[0], baseY = mappedPoint[1];
        float unit = getWidth() / 412f;
        fxPaint.setStyle(Paint.Style.STROKE);
        fxPaint.setStrokeCap(Paint.Cap.ROUND);
        int baseAlpha = daylight < 0.25f ? 32 : 46;
        for (int i = 0; i < 3; i++) {
            float cycle = (t * 0.26f + i * 0.33f) % 1f;
            float fade = (float) Math.sin(cycle * Math.PI);
            fxPaint.setColor(Color.argb(Math.round(baseAlpha * fade), 255, 250, 244));
            fxPaint.setStrokeWidth((2.4f + cycle * 2.5f) * unit);
            float sx = baseX + (i - 1) * 5.5f * unit + sin(t * 1.4 + i * 2.1 + cycle * 4.0) * 4.5f * unit;
            float sy = baseY - cycle * 38f * unit;
            c.drawLine(sx, sy, sx + sin(t * 1.1 + i) * 3.5f * unit, sy - 11f * unit, fxPaint);
        }
        fxPaint.setStyle(Paint.Style.FILL);
    }

    private void drawPondRipples(Canvas c, float t, boolean rainy) {
        mapUv(POND_UV_X, POND_UV_Y);
        float cx = mappedPoint[0], cy = mappedPoint[1];
        float unit = getWidth() / 412f;
        fxPaint.setStyle(Paint.Style.STROKE);
        fxPaint.setStrokeWidth(Math.max(1f, 1.1f * unit));
        int count = rainy ? 4 : 2;
        for (int i = 0; i < count; i++) {
            float p = (t * (rainy ? 0.55f : 0.28f) + i * (1f / count)) % 1f;
            float alpha = (1f - p) * (rainy ? 72f : 42f);
            float rx = (6f + p * (rainy ? 26f : 22f)) * unit;
            float ry = rx * 0.30f;
            float ox = ((i * 37) % 44 - 22) * unit;
            float oy = ((i * 23) % 16 - 8) * unit;
            fxPaint.setColor(Color.argb(Math.round(alpha), 255, 250, 244));
            c.drawOval(cx + ox - rx, cy + oy - ry, cx + ox + rx, cy + oy + ry, fxPaint);
        }
        fxPaint.setStyle(Paint.Style.FILL);
    }

    private void drawFurinGlint(Canvas c, float t, float daylight, boolean rainy) {
        if (rainy) return;
        mapUv(FURIN_UV_X, FURIN_UV_Y);
        float x = mappedPoint[0], y = mappedPoint[1];
        float unit = getWidth() / 412f;
        float sway = sin(t * 1.25) * 3.5f * unit;
        float pulse = 0.5f + 0.5f * sin(t * 2.1 + 0.8);
        int alpha = Math.round((daylight > 0.3f ? 58 : 38) * pulse);
        fxPaint.setColor(Color.argb(alpha, 255, 252, 242));
        c.drawCircle(x + sway * 0.4f, y, (4.5f + 2f * pulse) * unit, fxPaint);
    }

    private void drawKomorebiAndPetals(Canvas c, float w, float h, float t, float daylight, boolean warmSunset) {
        float unit = w / 412f;
        // Soft sunlit komorebi motes drifting gently
        for (int i = 0; i < 10; i++) {
            float px = w * (0.14f + ((i * 73) % 78) / 100f) + sin(t * 0.45 + i * 1.7) * 14f * unit;
            float py = h * (0.10f + ((i * 59) % 58) / 100f) + cos(t * 0.35 + i * 1.3) * 10f * unit;
            float pulse = 0.45f + 0.55f * sin(t * 1.1 + i * 2.3);
            float r = (3.5f + (i % 3) * 2.4f) * unit;
            fxPaint.setColor(Color.argb(Math.round(36 * daylight * pulse),
                    255, warmSunset ? 228 : 246, warmSunset ? 186 : 225));
            c.drawCircle(px, py, r, fxPaint);
        }

        // 12 gentle sakura petals tumbling slowly on the breeze
        for (int i = 0; i < 12; i++) {
            float speedY = (14f + (i % 4) * 5.5f) * unit;
            float speedX = (9f + (i % 3) * 4.5f) * unit;
            float startX = ((i * 113) % 100) / 100f * w;
            float startY = ((i * 89) % 100) / 100f * h;
            float x = (startX + t * speedX + sin(t * 0.9 + i * 1.9) * 24f * unit) % (w + 40f * unit) - 20f * unit;
            float y = (startY + t * speedY) % (h * 0.88f);
            float scale = (0.75f + (i % 3) * 0.32f) * unit;
            float rot = (t * (28f + (i % 4) * 11f) + i * 47f) % 360f;
            float flutter = 0.45f + 0.55f * Math.abs(cos(t * 1.5 + i));
            int alpha = Math.round((135 + (i % 3) * 28) * Math.min(1f, y / (h * 0.12f)) * Math.min(1f, (h * 0.88f - y) / (h * 0.14f)));
            if (alpha <= 8) continue;

            int saved = c.save();
            c.translate(x, y);
            c.rotate(rot);
            c.scale(scale, scale * flutter);
            petalPath.reset();
            petalPath.moveTo(0, -5.5f);
            petalPath.cubicTo(4.5f, -4.5f, 5.2f, 2.2f, 0, 5.5f);
            petalPath.cubicTo(-5.2f, 2.2f, -4.5f, -4.5f, 0, -5.5f);
            petalPath.close();
            fxPaint.setColor(Color.argb(alpha, 255, warmSunset ? 196 : 206, warmSunset ? 204 : 220));
            c.drawPath(petalPath, fxPaint);
            c.restoreToCount(saved);
        }
    }

    private void drawNightGlowAndFireflies(Canvas c, float w, float h, float t, float nightStrength) {
        float unit = w / 412f;
        // Cozy warm indoor shoji lamp glow gently breathing across the veranda
        mapUv(SHOJI_UV_X, SHOJI_UV_Y);
        float glowPulse = 0.88f + 0.12f * sin(t * 0.85);
        float glowRadius = w * 0.62f;
        fxPaint.setShader(new RadialGradient(
                mappedPoint[0], mappedPoint[1], glowRadius,
                Color.argb(Math.round(38 * nightStrength * glowPulse), 255, 198, 122),
                Color.TRANSPARENT, Shader.TileMode.CLAMP));
        c.drawCircle(mappedPoint[0], mappedPoint[1], glowRadius, fxPaint);
        fxPaint.setShader(null);

        // 8 serene fireflies (hotaru) drifting slowly over the garden & pond
        for (int i = 0; i < 8; i++) {
            float fx = w * (0.20f + ((i * 67) % 68) / 100f) + sin(t * 0.55 + i * 2.1) * 18f * unit;
            float fy = h * (0.40f + ((i * 43) % 34) / 100f) + cos(t * 0.48 + i * 1.6) * 14f * unit;
            float blink = (float) Math.pow(0.5 + 0.5 * sin(t * (1.2 + (i % 3) * 0.35) + i * 1.9), 2.2);
            int glowA = Math.round(78 * nightStrength * blink);
            int coreA = Math.round(215 * nightStrength * blink);
            if (coreA < 10) continue;
            fxPaint.setColor(Color.argb(glowA, 224, 248, 160));
            c.drawCircle(fx, fy, 7.5f * unit, fxPaint);
            fxPaint.setColor(Color.argb(coreA, 255, 254, 214));
            c.drawCircle(fx, fy, 2.2f * unit, fxPaint);
        }
    }

    private void drawRain(Canvas c, float w, float h, float t) {
        float unit = w / 412f;
        fxPaint.setStyle(Paint.Style.STROKE);
        fxPaint.setStrokeCap(Paint.Cap.ROUND);
        // Subtle delicate rain streaks across the garden opening (not covering the sheltered veranda deck heavily)
        float rainBottom = anchorFloorY() - 18f * unit;
        for (int i = 0; i < 42; i++) {
            float speed = (280f + (i % 4) * 65f) * unit;
            float rx = w * (0.14f + ((i * 79) % 84) / 100f);
            float ry = ((i * 97f * unit) + t * speed) % Math.max(120f, rainBottom);
            float len = (12f + (i % 3) * 5f) * unit;
            fxPaint.setStrokeWidth((0.9f + (i % 2) * 0.35f) * unit);
            fxPaint.setColor(Color.argb(46 + (i % 3) * 14, 232, 242, 252));
            c.drawLine(rx, ry, rx - 2.6f * unit, ry + len, fxPaint);
        }
        fxPaint.setStyle(Paint.Style.FILL);
    }
}
