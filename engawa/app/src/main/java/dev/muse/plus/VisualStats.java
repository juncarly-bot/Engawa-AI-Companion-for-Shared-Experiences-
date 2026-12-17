package dev.muse.plus;

/**
 * Lightweight pure-Java visual statistics for one already-captured frame (research Tier 1C, ~1 ms, 0 MB extra model).
 * Values follow the PerceptionPacket v1 visual_evidence contract (0..1) and feed frame.motionScore, which the
 * Phase 8 bridge had hardcoded to 0.0. No Android types: the pixels are plain ARGB ints, so the arithmetic is tested
 * on the JVM with synthetic images.
 */
final class VisualStats {
    record Stats(double borderRedRatio, double centerGoldRatio, double laplacianMotionVar, double brightness,
                 double motionScore) {
        static final Stats EMPTY = new Stats(0, 0, 0, 0, 0);
    }

    /** Pixels are ARGB_8888 ints in row-major order. Returns zeroed stats for unusable input. */
    static Stats analyze(int[] argb, int w, int h) {
        if (argb == null || w < 4 || h < 4 || argb.length < w * h) return Stats.EMPTY;
        double[] luma = new double[w * h];
        double brightness = 0;
        for (int i = 0; i < w * h; i++) {
            int p = argb[i];
            int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
            double y = 0.299 * r + 0.587 * g + 0.114 * b;
            luma[i] = y;
            brightness += y;
        }
        brightness /= (w * h * 255.0);

        int borderX = Math.max(1, (int) Math.ceil(w * 0.12)), borderY = Math.max(1, (int) Math.ceil(h * 0.12));
        int borderTotal = 0, borderRed = 0;
        int cx0 = w / 4, cx1 = w - w / 4, cy0 = h / 4, cy1 = h - h / 4;
        int centerTotal = 0, centerGold = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = argb[y * w + x];
                int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
                boolean border = x < borderX || x >= w - borderX || y < borderY || y >= h - borderY;
                if (border) {
                    borderTotal++;
                    if (r >= 120 && r > g * 1.6 && r > b * 1.6) borderRed++;
                } else if (x >= cx0 && x < cx1 && y >= cy0 && y < cy1) {
                    centerTotal++;
                    if (r >= 150 && g >= 110 && b <= 100 && r - b >= 60 && g - b >= 30) centerGold++;
                }
            }
        }
        double borderRedRatio = borderTotal == 0 ? 0 : borderRed / (double) borderTotal;
        double centerGoldRatio = centerTotal == 0 ? 0 : centerGold / (double) centerTotal;

        // Variance of the 4-neighbour Laplacian: rises with fine motion / edges, flat on a static uniform screen.
        double sum = 0, sumSq = 0;
        int count = 0;
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                int i = y * w + x;
                double lap = 4 * luma[i] - luma[i - 1] - luma[i + 1] - luma[i - w] - luma[i + w];
                sum += lap;
                sumSq += lap * lap;
                count++;
            }
        }
        double mean = count == 0 ? 0 : sum / count;
        double variance = count == 0 ? 0 : Math.max(0, sumSq / count - mean * mean);
        double laplacian = clamp(Math.sqrt(variance) / 64.0);
        double motion = clamp(0.6 * laplacian + 0.4 * borderRedRatio);
        return new Stats(round(borderRedRatio), round(centerGoldRatio), round(laplacian), round(clamp(brightness)), round(motion));
    }

    static int hamming(long a, long b) { return Long.bitCount(a ^ b); }

    private static double clamp(double v) { return Double.isFinite(v) ? Math.max(0, Math.min(1, v)) : 0; }
    private static double round(double v) { return Math.rint(clamp(v) * 10000.0) / 10000.0; }

    private VisualStats() {}
}
