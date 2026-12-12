package dev.muse.plus;

/** Distinguishes short horizontal strokes from moving the overlay to another location. */
final class PetStroke {
    private final float step;
    private final float limit;
    private float sample;
    private int direction;
    private int reversals;
    private boolean exceeded;

    PetStroke(float step, float limit) {
        this.step = step;
        this.limit = limit;
    }

    void move(float x, float y) {
        exceeded |= Math.abs(x) > limit || Math.abs(y) > step * 1.5f;
        float delta = x - sample;
        if (Math.abs(delta) < step) return;
        int sign = delta > 0 ? 1 : -1;
        if (direction != 0 && sign != direction) reversals++;
        sample = x;
        direction = sign;
    }

    boolean finishesAt(float x, float y, long elapsed) {
        move(x, y);
        return !exceeded && reversals >= 2 && Math.abs(x) <= step && elapsed <= 1600;
    }
}
