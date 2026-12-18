package dev.muse.research.runtime;

/**
 * Fixed-size pool of 4000-sample PCM blocks (PlaybackService.java:151 allocates
 * `new short[4000]` every 250 ms). Queue capacity bound: YamNet 8 + ASR 2 + UI pending 8 +
 * current/consumer = 24 blocks (192 KB) covers the bounded fan-out channels.
 */
public final class AudioBlockPool {
    public static final int BLOCK_SAMPLES = 4000;
    private final short[][] free;
    private int top;
    private int allocated;

    public AudioBlockPool(int capacity) {
        if (capacity < 4) throw new IllegalArgumentException("capacity");
        free = new short[capacity][];
        for (int i = 0; i < capacity; i++) free[i] = new short[BLOCK_SAMPLES];
        top = capacity;
    }

    public short[] acquire() {
        if (top == 0) {
            // Never block the capture thread: caller falls back to a fresh block only on overflow.
            allocated++;
            return new short[BLOCK_SAMPLES];
        }
        return free[--top];
    }

    public void release(short[] block) {
        if (block == null || block.length != BLOCK_SAMPLES) return;
        if (top < free.length) free[top++] = block;
    }

    public int available() { return top; }
    public int overflowAllocations() { return allocated; }
    public int capacity() { return free.length; }
}
