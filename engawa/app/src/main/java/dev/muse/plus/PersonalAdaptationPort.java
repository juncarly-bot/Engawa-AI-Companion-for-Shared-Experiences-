package dev.muse.plus;

/**
 * Phase 11 extension point for a future personal-adaptation module (user-specific pacing, salience weighting,
 * tone hints). The app never depends on a concrete implementation: the default {@link #NEUTRAL} port keeps the
 * v3 parity path and Phase 10 personality budgets byte-for-byte unchanged. An implementation must stay on-device,
 * use no raw screen/memory text, and remain fail-safe (conservative when uncertain).
 */
public interface PersonalAdaptationPort {
    /** Multiplier for spontaneous speech / reflection cooldowns (1.0 = neutral). Clamped by callers to 0.5..2.0. */
    default double timingScale() { return 1.0; }

    /** Weight applied to candidate salience/priority when ranking spontaneous speech (1.0 = neutral). */
    default double priorityWeight(String intent, double salience) { return 1.0; }

    /** Whether a spontaneous candidate of this intent/confidence may be considered at all. */
    default boolean allowSpontaneous(String intent, double confidence) { return true; }

    /**
     * Whether a spontaneous candidate of this intent may be shown while the user is in a focused activity
     * (reading/studying; {@code focus} >= 0.72). Neutral default allows everything (Phase 10/11 behaviour).
     */
    default boolean allowDuringFocus(String intent, double focus) { return true; }

    /** Optional short, already-sanitised speaking-style hint (never raw user data). Empty = none. */
    default String toneHint() { return ""; }

    /** Schema version of persisted adaptation state (0 = none yet). */
    default int version() { return 0; }

    /** No-op implementation used until a user opts into an adaptation module. */
    PersonalAdaptationPort NEUTRAL = new PersonalAdaptationPort() {};
}
