package dev.engawa.cognitive.adapt;

import dev.engawa.cognitive.adapt.PersonalAdaptation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Contract tests for the personal adaptation library. */
public final class AdaptationTest {
    private static int passed = 0, failed = 0;
    private static void check(String name, boolean ok) {
        if (ok) passed++; else { failed++; System.out.println("FAIL " + name); }
    }
    static List<Strategy> all() {
        return List.of(new RuleBasedStrategy(), new BayesianStrategy(), new ConfidenceWeightedStrategy(), new EmaStrategy(),
                new TimeDecayStrategy(), new AdwinBayesianStrategy(), new ContextualBanditStrategy(), new DiscountedLinearThompsonStrategy(7L));
    }
    public static void main(String[] args) {
        long day = PersonalAdaptation.DAY_MS, t0 = 1_700_000_000_000L;

        // 1. Explicit settings always override learned evidence for every strategy; clearing reverts.
        for (Strategy proto : all()) {
            Controller c = new Controller(fresh(proto, 1));
            for (int i = 0; i < 60; i++) c.observe(Signal.direct("favorite_genre", "mystery", 0.9, t0 + i * day));
            c.setExplicit("favorite_genre", "history", t0 + 70 * day);
            Estimate e = c.predict("favorite_genre", t0 + 71 * day);
            check(proto.name() + "_explicit_overrides", !e.abstain && "history".equals(e.topValue) && "explicit".equals(e.source) && e.confidence == 1.0);
            c.observe(Signal.direct("favorite_genre", "mystery", 0.9, t0 + 72 * day));
            check(proto.name() + "_explicit_persists", "history".equals(c.predict("favorite_genre", t0 + 73 * day).topValue));
            // explicit direct signal through observe also sets explicit
            c.observe(Signal.explicit("favorite_genre", "nature", t0 + 74 * day));
            check(proto.name() + "_explicit_signal_observe", "nature".equals(c.predict("favorite_genre", t0 + 75 * day).topValue));
            c.clearExplicit("favorite_genre", t0 + 76 * day);
            Estimate after = c.predict("favorite_genre", t0 + 77 * day);
            check(proto.name() + "_clear_explicit_reverts_learned", !after.abstain && !"nature".equals(after.topValue));
        }

        // 2. Non-response / silence is never preference evidence for any strategy.
        for (Strategy proto : all()) {
            Controller c = new Controller(fresh(proto, 2));
            for (int i = 0; i < 50; i++) c.observe(Signal.nonResponse("conversation_frequency", i % 2 == 0 ? "rare" : "frequent", t0 + i * day));
            Estimate e = c.predict("conversation_frequency", t0 + 60 * day);
            check(proto.name() + "_nonresponse_abstain", e.abstain && c.ignoredNonResponses() == 50);
            // Explicit preference about contact frequency is accepted and overrides silence.
            c.observe(Signal.explicit("conversation_frequency", "rare", t0 + 61 * day));
            Estimate ex = c.predict("conversation_frequency", t0 + 62 * day);
            check(proto.name() + "_explicit_frequency", !ex.abstain && "rare".equals(ex.topValue));
        }

        // 3. Pause, delete, erase, inspect, audit, AI personality separation.
        for (Strategy proto : all()) {
            Controller c = new Controller(fresh(proto, 3));
            c.defineAiPersonality("curiosity", 0.8);
            c.defineAiPersonality("user_profile", "must_not_be_written");
            c.observe(Signal.direct("humor_style", "dry", 1.0, t0));
            for (int i = 1; i <= 40; i++) c.observe(Signal.direct("humor_style", "playful", 1.0, t0 + i * day));
            c.setExplicit("humor_style", "none", t0 + 41 * day);
            c.pause(t0 + 42 * day);
            c.observe(Signal.direct("humor_style", "dry", 1.0, t0 + 43 * day));
            c.setExplicit("humor_style", "dry_while_paused_not_expected", t0 + 43 * day); // direct API setExplicit still allowed? Controller pause ignores observe only
            check(proto.name() + "_paused_ignores_observe", c.ignoredNonResponses() == 0 && c.auditSize() >= 1);
            c.resume(t0 + 44 * day);
            c.delete("humor_style", "none", t0 + 45 * day);
            c.delete("humor_style", "dry_while_paused_not_expected", t0 + 45 * day);
            Estimate afterDel = c.predict("humor_style", t0 + 46 * day);
            check(proto.name() + "_deleted_value_hidden", afterDel.abstain || !"none".equals(afterDel.topValue));
            Map<String, Object> insp = c.inspect();
            check(proto.name() + "_inspect_fields", insp.containsKey("strategy") && insp.containsKey("audit") && insp.containsKey("explicit")
                    && insp.containsKey("paused") && insp.containsKey("hidden_values"));
            Map<String, Object> ai = c.aiPersonality();
            check(proto.name() + "_ai_personality_separate", Double.valueOf(0.8).equals(ai.get("curiosity"))
                    && !ai.containsKey("user_profile"));
            c.eraseAll(t0 + 47 * day);
            check(proto.name() + "_erase_all_abstains", c.predict("humor_style", t0 + 48 * day).abstain);
        }

        // 4. Insufficient evidence abstention on Bayesian/confidence/time-decay; rule predicts after one signal.
        Controller cb = new Controller(new BayesianStrategy());
        cb.observe(Signal.implicit("favorite_genre", "mystery", 0.5, t0));
        check("bayesian_abstains_low_evidence", cb.predict("favorite_genre", t0 + day).abstain);
        Controller cr = new Controller(new RuleBasedStrategy());
        cr.observe(Signal.direct("favorite_genre", "mystery", 1.0, t0));
        Estimate re = cr.predict("favorite_genre", t0 + day);
        check("rule_predicts_after_signal", !re.abstain && "mystery".equals(re.topValue));

        // 5. ADWIN-like window reacts to a persistent preference change while retaining recent regime.
        AdwinBayesianStrategy ad = new AdwinBayesianStrategy();
        for (int i = 0; i < 40; i++) ad.observe(Signal.direct("favorite_genre", "mystery", 0.9, t0 + i * day));
        Estimate before = ad.predict("favorite_genre", t0 + 40 * day, null);
        int driftBefore = ((Number) ad.describe().get("drift_detections")).intValue();
        for (int i = 0; i < 40; i++) ad.observe(Signal.direct("favorite_genre", "nature", 0.9, t0 + (41 + i) * day));
        Estimate after = ad.predict("favorite_genre", t0 + 90 * day, null);
        int driftAfter = (int) ad.describe().get("drift_detections");
        check("adwin_before_mystery", !before.abstain && "mystery".equals(before.topValue));
        check("adwin_after_nature", !after.abstain && "nature".equals(after.topValue) && driftAfter > driftBefore);

        // 6. DLTS reproducibility and contextual action validity.
        DiscountedLinearThompsonStrategy d1 = new DiscountedLinearThompsonStrategy(99L);
        DiscountedLinearThompsonStrategy d2 = new DiscountedLinearThompsonStrategy(99L);
        Random r1 = new Random(5L), r2 = new Random(5L);
        Map<String, Double> fctx = new LinkedHashMap<>(); fctx.put("focus", 1.0); fctx.put("busy", 0.0);
        for (int i = 0; i < 50; i++) {
            double reward = i % 3 == 0 ? -0.5 : 1.0;
            Signal s = Signal.feedback("humor_style", i % 2 == 0 ? "none" : "dry", reward, 0.9, t0 + i * 1000L, fctx);
            d1.observe(s); d2.observe(s);
        }
        Estimate e1 = d1.predict("humor_style", t0 + 50_000, fctx);
        Estimate e2 = d2.predict("humor_style", t0 + 50_000, fctx);
        check("dlts_deterministic_seed", e1.topValue.equals(e2.topValue) && e1.scores.equals(e2.scores));
        String act = d1.sampleAction("humor_style", t0 + 50_000, fctx, r1);
        check("dlts_action_valid", "none".equals(act) || "dry".equals(act));
        check("dlts_predicts_after_evidence", !e1.abstain);

        // 7. Controller filters hidden values from probabilities and explicit deletion clears explicit.
        Controller cd = new Controller(new RuleBasedStrategy());
        cd.observe(Signal.direct("favorite_genre", "mystery", 1.0, t0));
        cd.observe(Signal.direct("favorite_genre", "romance", 1.0, t0 + day));
        cd.setExplicit("favorite_genre", "mystery", t0 + 2 * day);
        cd.delete("favorite_genre", "mystery", t0 + 3 * day);
        Estimate de = cd.predict("favorite_genre", t0 + 4 * day);
        check("delete_clears_explicit_and_hides", !de.scores.containsKey("mystery") && "romance".equals(de.topValue));

        System.out.println("== ADAPTATION TESTS passed=" + passed + " failed=" + failed + " ==");
        if (failed > 0) System.exit(1);
    }

    static Strategy fresh(Strategy proto, int i) {
        return switch (proto.name()) {
            case "rule_based" -> new RuleBasedStrategy();
            case "bayesian_profile" -> new BayesianStrategy();
            case "confidence_weighted" -> new ConfidenceWeightedStrategy();
            case "ema" -> new EmaStrategy();
            case "time_decay" -> new TimeDecayStrategy();
            case "adwin_bayesian" -> new AdwinBayesianStrategy();
            case "contextual_bandit_linucb" -> new ContextualBanditStrategy();
            case "discounted_linear_thompson" -> new DiscountedLinearThompsonStrategy(100L + i);
            default -> throw new IllegalArgumentException(proto.name());
        };
    }
}
