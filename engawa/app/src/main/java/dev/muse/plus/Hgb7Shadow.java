package dev.muse.plus;

/**
 * Runtime shadow evaluator for the Stage 7 HGB7 screen-change model. It computes an approximate 80-feature Stage 7
 * vector from consecutive 160x90 ARGB captures (structure/region/pan/dHash/SSIM/histogram/edge/change signals; the
 * MobileNet embedding distance is unavailable on-device without bundling that model and stays 0). Shadow only: the
 * authoritative decision remains ScreenChangeAnalyzer; predictions are only compared and counted.
 */
final class Hgb7Shadow {
    static final int W = 160, H = 90;
    private final HgbScreenChangeModel model;
    private int[] prev;
    private double[][] history = new double[2][22]; // last two signal vectors (22 signals)

    Hgb7Shadow(HgbScreenChangeModel model) { this.model = model; }

    void reset() {
        prev = null;
        history = new double[2][22];
    }

    /** Returns probability in [0,1] or NaN while warming up. */
    double feed(int[] argb, int width, int height) {
        if (model == null || argb == null || width <= 0 || height <= 0 || argb.length < width * height) return Double.NaN;
        if (prev == null || prev.length != argb.length) {
            prev = argb.clone();
            history[1] = new double[22];
            return Double.NaN;
        }
        double[] sig = signals(prev, argb, width, height);
        prev = argb.clone();
        double[] prev1 = history[0], prev2 = history[1];
        double[] x = new double[80];
        int k = 0;
        for (int s = 0; s < 14; s++) {
            double v = sig[s], p1 = prev1[s], p2 = prev2[s];
            x[k++] = v; x[k++] = Math.max(v, p1); x[k++] = Math.max(v, Math.max(p1, p2)); x[k++] = v - p1;
        }
        for (int s = 14; s < 22; s++) {
            double v = sig[s], p1 = prev1[s];
            x[k++] = v; x[k++] = Math.max(v, p1); x[k++] = v - p1;
        }
        history[1] = history[0];
        history[0] = sig;
        double p = model.predict(x);
        return Double.isFinite(p) ? p : Double.NaN;
    }

    private static double[] signals(int[] a, int[] b, int w, int h) {
        double[] out = new double[22];
        double[] diff = new double[w * h];
        double sumDiff = 0;
        for (int i = 0; i < diff.length; i++) {
            int ca = a[i], cb = b[i];
            double d = (Math.abs(((ca >> 16) & 255) - ((cb >> 16) & 255)) + Math.abs(((ca >> 8) & 255) - ((cb >> 8) & 255))
                    + Math.abs((ca & 255) - (cb & 255))) / (3.0 * 255.0);
            diff[i] = d; sumDiff += d;
        }
        double mae = sumDiff / diff.length;
        out[0] = mae; // global_mae
        out[1] = regionMax(diff, w, h, 8, 8);
        out[2] = regionMax(diff, w, h, 4, 4);
        out[3] = regionMax(diff, w, h, 16, 16);
        // pan_comp_mae: best horizontal shift in [-3,3] on luminance
        double best = Double.MAX_VALUE; int bestShift = 0;
        double[] la = lum(a), lb = lum(b);
        for (int sh = -3; sh <= 3; sh++) {
            double sum = 0; int n = 0;
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                int xa = x + sh; if (xa < 0 || xa >= w) continue;
                sum += Math.abs(lb[y * w + xa] - la[y * w + x]); n++;
            }
            if (n > 0) { double m = sum / n; if (m < best) { best = m; bestShift = sh; } }
        }
        out[4] = best; // pan_comp_mae
        out[5] = Long.bitCount(dhash(la, w, h) ^ dhash(lb, w, h)); // dhash bit distance
        out[6] = 1.0 - globalSsim(la, lb); // ssim (1-ssim)
        double mag = Math.abs(bestShift) / 3.0;
        out[7] = mag; out[8] = mag; out[9] = mag; out[10] = 0.0; // flow approximations (dx only, dy 0)
        out[11] = histL1(a, b); // hist_l1
        out[12] = edgeChange(a, b, w, h); // edge_change
        out[13] = 0.0; // emb_cos_dist unavailable without MobileNet embedding
        int changed = 0; double top = 0, bottom = 0, corner = 0; int topN = 0, bottomN = 0, cornerN = 0;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            double d = diff[y * w + x];
            if (d > 0.08) changed++;
            if (y < h * 22 / 90) { top += d; topN++; }
            if (y >= h * 68 / 90) { bottom += d; bottomN++; }
            if (y < h * 30 / 90 && x >= w * 90 / 160) { corner += d; cornerN++; }
        }
        out[14] = changed / (double) diff.length;
        out[15] = top / Math.max(1, topN);
        out[16] = bottom / Math.max(1, bottomN);
        out[17] = edgeRegionChange(a, b, w, h, 0, h * 22 / 90);
        out[18] = edgeRegionChange(a, b, w, h, h * 68 / 90, h);
        out[19] = corner / Math.max(1, cornerN);
        out[20] = best / (mae + 1e-6);
        out[21] = mag > 0.01 ? 1.0 : 0.0;
        return out;
    }

    private static double[] lum(int[] p) {
        double[] l = new double[p.length];
        for (int i = 0; i < p.length; i++) {
            int c = p[i];
            l[i] = (0.2126 * ((c >> 16) & 255) + 0.7152 * ((c >> 8) & 255) + 0.0722 * (c & 255)) / 255.0;
        }
        return l;
    }

    private static double regionMax(double[] diff, int w, int h, int gy, int gx) {
        double max = 0;
        for (int iy = 0; iy < gy; iy++) for (int ix = 0; ix < gx; ix++) {
            int y0 = iy * h / gy, y1 = (iy + 1) * h / gy, x0 = ix * w / gx, x1 = (ix + 1) * w / gx;
            double s = 0; int n = 0;
            for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) { s += diff[y * w + x]; n++; }
            if (n > 0) max = Math.max(max, s / n);
        }
        return max;
    }

    private static long dhash(double[] lum, int w, int h) {
        double[] g = new double[9 * 8];
        for (int y = 0; y < 8; y++) for (int x = 0; x < 9; x++) {
            int sx = Math.min(w - 1, x * w / 9), sy = Math.min(h - 1, y * h / 8);
            g[y * 9 + x] = lum[sy * w + sx];
        }
        long hash = 0;
        for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) hash = (hash << 1) | (g[y * 9 + x] > g[y * 9 + x + 1] ? 1 : 0);
        return hash;
    }

    private static double globalSsim(double[] a, double[] b) {
        double ma = 0, mb = 0;
        for (int i = 0; i < a.length; i++) { ma += a[i]; mb += b[i]; }
        ma /= a.length; mb /= b.length;
        double va = 0, vb = 0, cov = 0;
        for (int i = 0; i < a.length; i++) { double da = a[i] - ma, db = b[i] - mb; va += da * da; vb += db * db; cov += da * db; }
        int n = Math.max(1, a.length - 1);
        va /= n; vb /= n; cov /= n;
        double c1 = 0.01 * 0.01, c2 = 0.03 * 0.03;
        return ((2 * ma * mb + c1) * (2 * cov + c2)) / ((ma * ma + mb * mb + c1) * (va + vb + c2));
    }

    private static double histL1(int[] a, int[] b) {
        double[] ha = new double[64], hb = new double[64];
        for (int i = 0; i < a.length; i++) {
            ha[bucket(a[i])]++; hb[bucket(b[i])]++;
        }
        double l1 = 0; int n = Math.max(1, a.length);
        for (int i = 0; i < 64; i++) l1 += Math.abs(ha[i] / n - hb[i] / n);
        return l1 / 2.0;
    }

    private static int bucket(int argb) {
        int r = (argb >> 16) & 255, g = (argb >> 8) & 255, b = argb & 255;
        int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        int hue = 0;
        if (max != min) {
            if (max == r) hue = ((g - b) * 60 / (max - min) + 360) % 360;
            else if (max == g) hue = ((b - r) * 60 / (max - min) + 120) % 360;
            else hue = ((r - g) * 60 / (max - min) + 240) % 360;
        }
        int hb = Math.min(7, hue * 8 / 360);
        int sat = max == 0 ? 0 : (max - min) * 255 / max;
        int sb = Math.min(7, sat * 8 / 256);
        return hb * 8 + sb;
    }

    private static boolean[] edges(int[] p, int w, int h) {
        double[] l = lum(p);
        boolean[] e = new boolean[w * h];
        for (int y = 1; y < h - 1; y++) for (int x = 1; x < w - 1; x++) {
            int i = y * w + x;
            double gx = Math.abs(l[i + 1] - l[i - 1]), gy = Math.abs(l[i + w] - l[i - w]);
            e[i] = gx * 255 > 0.16 || gy * 255 > 0.16;
        }
        return e;
    }

    private static double edgeChange(int[] a, int[] b, int w, int h) {
        boolean[] ea = edges(a, w, h), eb = edges(b, w, h);
        int n = 0;
        for (int i = 0; i < ea.length; i++) if (ea[i] != eb[i]) n++;
        return n / (double) ea.length;
    }

    private static double edgeRegionChange(int[] a, int[] b, int w, int h, int y0, int y1) {
        boolean[] ea = edges(a, w, h), eb = edges(b, w, h);
        int n = 0, total = 0;
        for (int y = Math.max(0, y0); y < Math.min(h, y1); y++) for (int x = 0; x < w; x++) {
            int i = y * w + x; total++; if (ea[i] != eb[i]) n++;
        }
        return n / (double) Math.max(1, total);
    }
}
