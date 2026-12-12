package dev.muse.plus;

import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.os.SystemClock;

/** All offsets use the same canvas. The body and feet remain anchored. */
final class MovingLayer extends DrawableWrapper {
    private final String part, stage, expression;
    private final float strength;
    private final long origin;
    private BodyMotion.Pose pose;
    void pose(BodyMotion.Pose next){pose=next;}

    MovingLayer(Drawable image, String part, String stage, String expression, float strength, long elapsed) {
        super(image);
        origin = SystemClock.uptimeMillis() - elapsed;
        this.part = part;
        this.stage = stage;
        this.expression = expression;
        this.strength = strength;
    }

    private static float ease(long time, int start, int end) {
        float t = Math.max(0, Math.min(1, (time - start) / (float) (end - start)));
        return t * t * (3 - 2 * t);
    }

    @Override public void draw(Canvas canvas) {
        long time = SystemClock.uptimeMillis() - origin;
        float size = getBounds().height();
        float wave = (float) Math.sin(SystemClock.uptimeMillis() / 1150.0);
        float x = 0, y = 0, angle = 0;
        switch (part) {
            case "eyes" -> x = wave * .009f;
            case "ears" -> angle = expression.equals("sad") ? -5 : wave * 2;
            case "hair" -> angle = wave * 1.4f;
            case "cup", "hands" -> y = switch (stage) {
                case "hold", "aroma", "lift", "sip", "satisfied", "lower" ->
                        -.04f * ease(time, 400, 1400) - .06f * ease(time, 2200, 3200)
                        + .10f * ease(time, 5200, 7100);
                case "stretch" -> -.05f * (float) Math.sin(Math.PI * Math.min(1800, time) / 1800);
                default -> 0;
            };
            case "book" -> angle = stage.equals("page") ? 5 : stage.equals("bookmark") ? -4 : 0;
        }
        if(pose!=null)switch(part){
            case "eyes" -> x+=pose.gaze();
            case "ears" -> angle+=pose.ear();
            case "hair" -> angle+=pose.hair();
        }
        int saved = canvas.save();
        canvas.translate(x * size * strength, y * size * strength);
        canvas.rotate(angle * strength, getBounds().exactCenterX(), getBounds().top + size * .35f);
        super.draw(canvas);
        canvas.restoreToCount(saved);
    }
}
