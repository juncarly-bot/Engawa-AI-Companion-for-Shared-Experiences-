package dev.muse.plus;

/**
 * Phase 9 item 3: dynamic screen recognition independent of fixed cadence. Works on a small luminance grid
 * (the existing capture already scaled frames to <= 64x36) and separates static screens, subtitle updates, HUD
 * updates, vertical scroll, camera pan (shift compensated) and scene cuts. It is pure Java and cheap (one pass over
 * a few hundred cells); Stage 5 showed global/region diffs beat dHash on real video, so hash is not used here.
 */
final class ScreenChangeAnalyzer {
    enum Kind { STATIC, SUBTITLE, HUD, SCROLL, CAMERA_PAN, SCENE_CUT, MOTION }

    record Grid(int w, int h, float[] luma) {
        static final Grid EMPTY = new Grid(0, 0, new float[0]);
        boolean usable() { return w >= 4 && h >= 4 && luma != null && luma.length >= w * h; }
        float at(int x, int y) { return luma[Math.max(0, Math.min(h - 1, y)) * w + Math.max(0, Math.min(w - 1, x))]; }

        /** Block-average ARGB pixels into a small luminance grid (gw x gh). */
        static Grid fromArgb(int[] argb, int width, int height, int gw, int gh) {
            if (argb == null || width < 4 || height < 4 || argb.length < width * height || gw < 4 || gh < 4) return EMPTY;
            float[] out = new float[gw * gh];
            for (int gy = 0; gy < gh; gy++) {
                int y0 = gy * height / gh, y1 = Math.max(y0 + 1, (gy + 1) * height / gh);
                for (int gx = 0; gx < gw; gx++) {
                    int x0 = gx * width / gw, x1 = Math.max(x0 + 1, (gx + 1) * width / gw);
                    double sum = 0;
                    int count = 0;
                    for (int y = y0; y < Math.min(height, y1); y++) for (int x = x0; x < Math.min(width, x1); x++) {
                        int p = argb[y * width + x];
                        sum += 0.299 * ((p >> 16) & 255) + 0.587 * ((p >> 8) & 255) + 0.114 * (p & 255);
                        count++;
                    }
                    out[gy * gw + gx] = count == 0 ? 0 : (float) (sum / count);
                }
            }
            return new Grid(gw, gh, out);
        }

        static Grid fromLuma(float[] luma, int w, int h) {
            if (luma == null || w < 4 || h < 4 || luma.length < w * h) return EMPTY;
            return new Grid(w, h, java.util.Arrays.copyOf(luma, w * h));
        }
    }

    record Change(Kind kind, double globalDiff, double regionMaxDiff, double subtitleDiff, double hudDiff,
                  double centerDiff, double panResidual, int panDx, int panDy, double confidence, boolean important,
                  String reason) {
        static final Change NONE = new Change(Kind.STATIC, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, "変化なし");
        boolean changed() { return kind != Kind.STATIC; }
        boolean visualTrigger() {
            return kind == Kind.SCENE_CUT || kind == Kind.HUD || kind == Kind.SUBTITLE || kind == Kind.SCROLL
                    || kind == Kind.CAMERA_PAN;
        }
        String describe() {
            return kind + String.format(java.util.Locale.ROOT, " global=%.3f max=%.3f sub=%.3f hud=%.3f panRes=%.3f shift=%d,%d conf=%.2f",
                    globalDiff, regionMaxDiff, subtitleDiff, hudDiff, panResidual, panDx, panDy, confidence);
        }
    }
    static Change analyze(Grid prev, Grid curr) {
        if (prev == null || curr == null || !prev.usable() || !curr.usable()) return Change.NONE;
        if (prev.w() != curr.w() || prev.h() != curr.h()) return new Change(Kind.MOTION, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                false, "グリッド寸法不一致");
        int w = prev.w(), h = prev.h();
        int hudEnd = Math.max(1, h / 4), subStart = Math.min(h - 1, (h * 7) / 10);
        double total = 0, max = 0, hud = 0, sub = 0, center = 0;
        int hudN = 0, subN = 0, centerN = 0, allN = w * h;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            double d = Math.abs(prev.at(x, y) - curr.at(x, y)) / 255.0;
            total += d;
            if (d > max) max = d;
            if (y < hudEnd) { hud += d; hudN++; }
            else if (y >= subStart) { sub += d; subN++; }
            else { center += d; centerN++; }
        }
        double global = total / allN;
        double hudDiff = hudN == 0 ? 0 : hud / hudN, subDiff = subN == 0 ? 0 : sub / subN;
        double centerDiff = centerN == 0 ? 0 : center / centerN;
        // Pan/scroll compensation: find a small integer cell shift that explains most of the change.
        int bestDx = 0, bestDy = 0;
        double bestResidual = global;
        int marginX = Math.max(1, w / 8), marginY = Math.max(1, h / 8);
        int range = Math.max(1, Math.min(3, Math.min(w, h) / 6));
        for (int dy = -range; dy <= range; dy++) for (int dx = -range; dx <= range; dx++) {
            if (dx == 0 && dy == 0) continue;
            int x0 = Math.max(0, -dx) + (dx == 0 ? marginX : 0), x1 = Math.min(w, w - dx);
            int y0 = Math.max(0, -dy) + (dy == 0 ? marginY : 0), y1 = Math.min(h, h - dy);
            if (x1 - x0 < Math.max(4, w / 3) || y1 - y0 < Math.max(3, h / 3)) continue;
            double sum = 0;
            int count = 0;
            for (int y = y0; y < y1; y += 2) for (int x = x0; x < x1; x += 2) {
                sum += Math.abs(prev.at(x, y) - curr.at(x + dx, y + dy)) / 255.0;
                count++;
            }
            double residual = count == 0 ? global : sum / count;
            if (residual < bestResidual - 0.005) { bestResidual = residual; bestDx = dx; bestDy = dy; }
        }
        double confidence = clamp(Math.max(global * 1.4, Math.max(hudDiff, Math.max(subDiff, 1 - bestResidual))));
        if (global < .012 && max < .035) {
            return new Change(Kind.STATIC, global, max, subDiff, hudDiff, centerDiff, bestResidual, 0, 0,
                    clamp(1 - global * 10), false, "静止画");
        }
        if ((bestDx != 0 || bestDy != 0) && bestResidual < .06 && bestResidual < global * .68) {
            boolean vertical = Math.abs(bestDy) > Math.abs(bestDx);
            Kind kind = vertical && subDiff > .015 ? Kind.SCROLL : Kind.CAMERA_PAN;
            return new Change(kind, global, max, subDiff, hudDiff, centerDiff, bestResidual, bestDx, bestDy,
                    clamp(1 - bestResidual * 4), false, kind == Kind.SCROLL ? "スクロール補正後も変化が小さい" : "カメラ移動を補正");
        }
        if (global > .42 || (max > .62 && global > .26)) {
            return new Change(Kind.SCENE_CUT, global, max, subDiff, hudDiff, centerDiff, bestResidual, 0, 0,
                    clamp(.5 + global), true, "画面全体の急変");
        }
        if (hudDiff > .045 && hudDiff > subDiff * 1.35 && hudDiff > centerDiff * 1.35) {
            return new Change(Kind.HUD, global, max, subDiff, hudDiff, centerDiff, bestResidual, 0, 0,
                    clamp(.45 + hudDiff * 2), true, "HUD領域の更新");
        }
        if (subDiff > .055 && subDiff > hudDiff * 1.4 && subDiff > centerDiff * 1.25 && global < .30) {
            return new Change(Kind.SUBTITLE, global, max, subDiff, hudDiff, centerDiff, bestResidual, 0, 0,
                    clamp(.4 + subDiff * 2), false, "字幕領域の更新");
        }
        if (max > .40 && centerDiff < .08) {
            return new Change(Kind.HUD, global, max, subDiff, hudDiff, centerDiff, bestResidual, 0, 0,
                    clamp(.35 + max), false, "局所的なUI更新の可能性");
        }
        return new Change(Kind.MOTION, global, max, subDiff, hudDiff, centerDiff, bestResidual, bestDx, bestDy,
                clamp(.25 + global * 1.5), false, "緩やかな画面変化");
    }

    /** Dynamic cadence: important events burst, subtitle updates stay shorter than normal, static screens back off. */
    static long suggestedInterval(Change change, long baseMs) {
        long base = baseMs <= 0 ? AdaptiveTurbo.BASE_MS : Math.max(AdaptiveTurbo.MIN_GAP_MS, Math.min(AdaptiveTurbo.BASE_MS, baseMs));
        if (change == null) return base;
        return switch (change.kind()) {
            case SCENE_CUT, HUD -> AdaptiveTurbo.BURST_MS;
            case SCROLL, CAMERA_PAN -> Math.max(AdaptiveTurbo.BURST_MS, 1600);
            case SUBTITLE -> Math.min(base, 2500);
            case STATIC -> Math.min(AdaptiveTurbo.STATIC_MAX_MS, Math.max(AdaptiveTurbo.STATIC_FIRST_MS, base * 3));
            default -> base;
        };
    }

    private static double clamp(double v) { return Double.isFinite(v) ? Math.max(0, Math.min(1, v)) : 0; }
}
