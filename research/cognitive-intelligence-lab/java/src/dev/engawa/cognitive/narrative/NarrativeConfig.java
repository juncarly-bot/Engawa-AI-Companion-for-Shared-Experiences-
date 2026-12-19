package dev.engawa.cognitive.narrative;

/** Feature switches for the narrative engine (full = all mechanisms on; others are ablations). */
public final class NarrativeConfig {
    /** Track mysteries/foreshadowing, resolve payoffs and link payoff evidence. */
    public boolean trackForeshadow = true;
    /** Track explicit/inferred goals, conflicts and goal/conflict predictions. */
    public boolean trackGoalConflict = true;
    /** Revise prediction confidence from later supporting/refuting evidence (never rewrites history). */
    public boolean revisePredictions = true;
    /** Compute causal per-chapter narrative tension. */
    public boolean modelTension = true;

    public static NarrativeConfig full() { return new NarrativeConfig(); }

    public static NarrativeConfig forVariant(String variant) {
        NarrativeConfig c = new NarrativeConfig();
        switch (variant) {
            case "full" -> { }
            case "no_foreshadow_tracker" -> c.trackForeshadow = false;
            case "no_goal_conflict_tracker" -> c.trackGoalConflict = false;
            case "no_evidence_linked_prediction_revision" -> c.revisePredictions = false;
            case "no_tension_model" -> c.modelTension = false;
            default -> throw new IllegalArgumentException("unknown narrative variant: " + variant);
        }
        return c;
    }
}
