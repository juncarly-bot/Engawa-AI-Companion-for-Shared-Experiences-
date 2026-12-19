package dev.muse.plus;

/** Bounded pool of 4000-sample mono PCM blocks (24 blocks = 192 KB) for PlaybackService capture. */
final class AudioBlockPool {
    static final int BLOCK_SAMPLES = 4000;
    private final short[][] free;
    private int top;
    private int overflow;

    AudioBlockPool(int capacity) {
        if (capacity < 4) throw new IllegalArgumentException("capacity");
        free = new short[capacity][];
        for (int i = 0; i < capacity; i++) free[i] = new short[BLOCK_SAMPLES];
        top = capacity;
    }

    synchronized short[] acquire() {
        if (top == 0) {
            overflow++;
            return new short[BLOCK_SAMPLES];
        }
        return free[--top];
    }

    synchronized void release(short[] block) {
        if (block == null || block.length != BLOCK_SAMPLES) return;
        if (top < free.length) free[top++] = block;
    }

    synchronized int overflow() { return overflow; }
    synchronized int capacity() { return free.length; }
}
