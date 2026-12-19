package dev.muse.plus;

/**
 * Energy pre-gate in front of Silero VAD: only after two consecutive near-digital-silence blocks (peak below
 * -54 dBFS) are the Silero windows skipped; any louder block immediately re-enables the model.
 */
final class VadSilenceGate {
    static final int BYPASS_BLOCKS = 2;
    static final float SILENCE_PEAK = 0.002f;
    private int quietBlocks;
    private boolean bypassed;

    boolean onBlock(float peakAmplitude) {
        if (peakAmplitude < SILENCE_PEAK) quietBlocks++;
        else { quietBlocks = 0; bypassed = false; }
        bypassed = quietBlocks >= BYPASS_BLOCKS;
        return bypassed;
    }

    void reset() { quietBlocks = 0; bypassed = false; }
}
