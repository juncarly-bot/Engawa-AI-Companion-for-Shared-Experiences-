package dev.engawa.anim;

/**
 * Minimal Android android.graphics.Canvas-compatible drawing interface.
 * Implement with a thin wrapper around android.graphics.Canvas on Android,
 * or with a test/mock recorder on JVM.
 */
public interface CanvasAdapter {
    void save();
    void restore();
    void translate(float dx, float dy);
    void rotate(float degrees);
    void scale(float sx, float sy);
    void drawBitmapRegion(String assetKey, float srcX, float srcY, float srcW, float srcH,
                          float dstX, float dstY, float dstW, float dstH);
    void fillOval(float cx, float cy, float rx, float ry, int argb);
    void strokeQuad(float x0, float y0, float cx, float cy, float x1, float y1, float width, int argb);
}
