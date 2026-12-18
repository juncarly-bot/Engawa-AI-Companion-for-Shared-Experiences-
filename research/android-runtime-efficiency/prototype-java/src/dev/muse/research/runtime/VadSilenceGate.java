package dev.muse.research.runtime;

/** Energy pre-gate before Silero VAD: only digital-silence blocks bypass the model. */
public final class VadSilenceGate {
    public static final int BYPASS_BLOCKS = 2;
    public static final float SILENCE_PEAK = 0.002f; // -54 dBFS
    private int quietBlocks;
    private boolean bypassed;

    public boolean onBlock(float peakAmplitude) {
        if (peakAmplitude < SILENCE_PEAK) quietBlocks++;
        else { quietBlocks = 0; bypassed = false; }
        bypassed = quietBlocks >= BYPASS_BLOCKS;
        return bypassed;
    }

    public boolean bypassed() { return bypassed; }
}
