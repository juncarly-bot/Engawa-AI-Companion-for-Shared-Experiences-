package dev.muse.plus;

/**
 * Phase 14 Stage 8 placement policy: derives opt-in enablement from the existing RuntimeBudget
 * outputs without changing the four-tier budget or any legacy behaviour (spec §5.2-5.3).
 */
final class Stage8RuntimePolicy {
    record Enablement(boolean gateEvaluationAllowed, boolean cnnEnabled, boolean hgb8Enabled,
                      boolean audioEvidenceAllowed) {}

    private Stage8RuntimePolicy() {}

    static Enablement evaluate(RuntimeBudget.Outputs budget, boolean optInCnn, boolean optInHgb8,
                               String activity, boolean privacySafe, boolean backpressure) {
        if (budget == null) return new Enablement(false, false, false, false);
        RuntimeBudget.Tier tier = budget.tier();
        boolean paused = budget.observationPaused() || tier == RuntimeBudget.Tier.SEVERE;
        boolean gate = !paused && privacySafe;
        boolean cnn = gate && optInCnn && !backpressure
                && (tier == RuntimeBudget.Tier.FULL || tier == RuntimeBudget.Tier.LIGHT);
        boolean video = "動画".equals(activity == null ? "" : activity);
        boolean hgb8 = gate && optInHgb8 && !backpressure && !budget.conserveBattery()
                && tier == RuntimeBudget.Tier.FULL && video;
        boolean audio = gate && budget.audioCaptureEnabled()
                && (budget.yamnetIntervalMs() > 0 || !"off".equals(budget.asrMode()));
        return new Enablement(gate, cnn, hgb8, audio);
    }
}
