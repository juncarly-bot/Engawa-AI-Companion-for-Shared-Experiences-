package dev.muse.plus;

import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.os.SystemClock;

/** All offsets use the same canvas. The body and feet remain anchored. */
final class MovingLayer extends DrawableWrapper {
    private final String part, stage, expression;
    private final float strength;

    MovingLayer(Drawable image, String part, String stage, String expression, float strength) {
        super(image);
        this.part = part;
        this.stage = stage;
        this.expression = expression;
        this.strength = strength;
    }

    @Override public void draw(Canvas canvas) {
        float size = getBounds().height();
        float wave = (float) Math.sin(SystemClock.uptimeMillis() / 1150.0);
        float x = 0, y = 0, angle = 0;
        switch (part) {
            case "eyes" -> x = wave * .009f;
            case "ears" -> angle = expression.equals("sad") ? -5 : wave * 2;
            case "hair" -> angle = wave * 1.4f;
            case "cup", "hands" -> y = switch (stage) {
                case "aroma", "lower" -> -.035f;
                case "lift" -> -.065f;
                case "sip" -> -.10f;
                case "stretch" -> -.05f;
                default -> 0;
            };
            case "book" -> angle = stage.equals("page") ? 5 : stage.equals("bookmark") ? -4 : 0;
        }
        int saved = canvas.save();
        canvas.translate(x * size * strength, y * size * strength);
        canvas.rotate(angle * strength, getBounds().exactCenterX(), getBounds().top + size * .35f);
        super.draw(canvas);
        canvas.restoreToCount(saved);
    }
}
