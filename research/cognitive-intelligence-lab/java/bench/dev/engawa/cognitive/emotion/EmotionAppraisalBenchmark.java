package dev.engawa.cognitive.emotion;

import dev.engawa.cognitive.emotion.OccAppraisalEngine.Config;
import dev.engawa.world.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Synthetic evaluation of the OCC / appraisal emotion engine against the research
 * re-implementation of the legacy Engawa cue baseline and four ablations.
 *
 * <p>Everything here is controlled synthetic scenario data (no human ratings, no user data).
 * Target dominant emotions and target intensities are ordinal design labels derived from OCC
 * predictions, not ground-truth measurements of people's feelings. The benchmark writes
 * {@code results/emotion/emotion_eval.json} and {@code results/emotion/android_mapping.json}.</p>
 */
public final class EmotionAppraisalBenchmark {
    static final long T0 = 1_700_000_000_000L;
    static final long MIN = 60_000L;

    record Scenario(String id, String category, AppraisalInput input, String expectedDominant, double targetIntensity) {}

    // ------------------------------------------------------------------ scenario suite (30)

    static List<Scenario> suite() {
        List<Scenario> s = new ArrayList<>();
        // well-being (4)
        s.add(new Scenario("joy_positive", "well_being",
                new AppraisalInput().id("joy_positive").goal(0.9).desire(0.8).control(0.5, 0.6), "joy", 0.55));
        s.add(new Scenario("distress_negative", "well_being",
                new AppraisalInput().id("distress_negative").goal(0.9).desire(-0.8).control(0.5, 0.3), "distress", 0.65));
        s.add(new Scenario("joy_mild_desirability", "well_being",
                new AppraisalInput().id("joy_mild_desirability").goal(0.8).desire(0.4).control(0.5, 0.6), "joy", 0.25));
        s.add(new Scenario("neutral_no_signal", "well_being",
                new AppraisalInput().id("neutral_no_signal").goal(0.5), "neutral", 0.05));
        // prospect (2)
        s.add(new Scenario("hope_prospect", "prospect",
                new AppraisalInput().id("hope_prospect").goal(0.9).prospective().expect(0.8, 0.8).control(0.5, 0.6), "hope", 0.40));
        s.add(new Scenario("fear_prospect", "prospect",
                new AppraisalInput().id("fear_prospect").goal(0.9).prospective().expect(-0.8, 0.8).control(0.2, 0.3), "fear", 0.55));
        // expectation contrast (6)
        s.add(new Scenario("satisfaction_hoped_confirmed", "expectation_contrast",
                new AppraisalInput().id("satisfaction_hoped_confirmed").goal(0.9).desire(0.8).expect(0.8, 0.8).control(0.5, 0.5), "satisfaction", 0.45));
        s.add(new Scenario("disappointment_hoped_fails", "expectation_contrast",
                new AppraisalInput().id("disappointment_hoped_fails").goal(0.9).desire(-0.4).expect(0.8, 0.8).control(0.5, 0.5), "disappointment", 0.55));
        s.add(new Scenario("relief_feared_avoided", "expectation_contrast",
                new AppraisalInput().id("relief_feared_avoided").goal(0.9).desire(0.4).expect(-0.8, 0.8).control(0.5, 0.5), "relief", 0.52));
        s.add(new Scenario("fear_confirmed_feared_occurs", "expectation_contrast",
                new AppraisalInput().id("fear_confirmed_feared_occurs").goal(0.9).desire(-0.8).expect(-0.8, 0.8).control(0.5, 0.5), "fear_confirmed", 0.58));
        s.add(new Scenario("surprise_goal_irrelevant_bad", "expectation_contrast",
                new AppraisalInput().id("surprise_goal_irrelevant_bad").goal(0.25).desire(-0.8).expect(0.8, 0.8).control(0.5, 0.5), "surprise", 0.32));
        s.add(new Scenario("surprise_goal_irrelevant_good", "expectation_contrast",
                new AppraisalInput().id("surprise_goal_irrelevant_good").goal(0.25).desire(0.8).expect(-0.8, 0.8).control(0.5, 0.5), "surprise", 0.32));
        // attribution (8)
        s.add(new Scenario("gratitude_other_praiseworthy", "attribution",
                new AppraisalInput().id("gratitude_other_praiseworthy").goal(0.9).desire(0.7)
                        .otherAction("Aoi", "user", 0.9, 0.9), "gratitude", 0.54));
        s.add(new Scenario("anger_other_blameworthy", "attribution",
                new AppraisalInput().id("anger_other_blameworthy").goal(0.9).desire(-0.7)
                        .otherAction("Stranger", "user", -0.9, -0.9), "anger", 0.56));
        s.add(new Scenario("pride_self_praiseworthy", "attribution",
                new AppraisalInput().id("pride_self_praiseworthy").goal(0.9).desire(0.2)
                        .selfAction(0.9, 0.9).control(0.7, 0.7), "pride", 0.66));
        s.add(new Scenario("shame_self_blameworthy", "attribution",
                new AppraisalInput().id("shame_self_blameworthy").goal(0.9).desire(-0.2)
                        .selfAction(-0.9, -0.9).control(0.5, 0.3), "shame", 0.70));
        s.add(new Scenario("admiration_disliked_agent_good_deed", "attribution",
                new AppraisalInput().id("admiration_disliked_agent_good_deed").goal(0.9).desire(0.2).novelty(0.3)
                        .otherAction("Kuro", "user", 0.95, 0.95).relation(-0.6, -0.4, 0.6, 0.0)
                        .history("old grudge", -0.7, 1.0), "admiration", 0.50));
        s.add(new Scenario("reproach_trusted_agent_bad_deed", "attribution",
                new AppraisalInput().id("reproach_trusted_agent_bad_deed").goal(0.9).desire(-0.2).novelty(0.2)
                        .otherAction("Aoi", "user", -0.9, -0.9).relation(0.8, 0.8, 0.0, 0.0), "reproach", 0.46));
        s.add(new Scenario("love_positive_relationship", "attribution",
                new AppraisalInput().id("love_positive_relationship").goal(0.7).objectSalience(1.0)
                        .relation(0.85, 0.8, 0.0, 0.0).history("trip", 1.0, 0.8).history("talk", 0.9, 0.7), "love", 0.72));
        s.add(new Scenario("hate_negative_relationship", "attribution",
                new AppraisalInput().id("hate_negative_relationship").goal(0.7).objectSalience(1.0)
                        .relation(-0.8, -0.6, 0.7, 0.5).history("betrayal", -0.7, 0.8).history("lie", -0.5, 0.6), "hate", 0.70));
        // foreshadow (6)
        s.add(new Scenario("foreshadow_positive_payoff", "foreshadow",
                new AppraisalInput().id("foreshadow_positive_payoff").goal(0.9).foreshadowPayoff(0.8, 0.8), "satisfaction", 0.40));
        s.add(new Scenario("foreshadow_positive_subverted", "foreshadow",
                new AppraisalInput().id("foreshadow_positive_subverted").goal(0.9).foreshadowPayoff(0.8, -0.8), "disappointment", 0.40));
        s.add(new Scenario("foreshadow_foreboding_confirmed", "foreshadow",
                new AppraisalInput().id("foreshadow_foreboding_confirmed").goal(0.9).foreshadowPayoff(-0.8, -0.8), "fear_confirmed", 0.40));
        s.add(new Scenario("foreshadow_foreboding_averted", "foreshadow",
                new AppraisalInput().id("foreshadow_foreboding_averted").goal(0.9).foreshadowPayoff(-0.8, 0.7), "relief", 0.40));
        s.add(new Scenario("foreshadow_unresolved_dread", "foreshadow",
                new AppraisalInput().id("foreshadow_unresolved_dread").goal(0.9).foreshadowOpen(-0.8), "fear", 0.32));
        s.add(new Scenario("foreshadow_unresolved_hope", "foreshadow",
                new AppraisalInput().id("foreshadow_unresolved_hope").goal(0.9).foreshadowOpen(0.8), "hope", 0.32));
        // prediction (4)
        s.add(new Scenario("prediction_hit_positive", "prediction",
                new AppraisalInput().id("prediction_hit_positive").goal(0.85).desire(0.1).prediction("hit", 0.8, 0.9), "satisfaction", 0.25));
        s.add(new Scenario("prediction_miss_positive", "prediction",
                new AppraisalInput().id("prediction_miss_positive").goal(0.85).prediction("miss", 0.8, 0.9), "disappointment", 0.25));
        s.add(new Scenario("prediction_hit_negative", "prediction",
                new AppraisalInput().id("prediction_hit_negative").goal(0.85).desire(-0.1).prediction("hit", -0.8, 0.9), "fear_confirmed", 0.25));
        s.add(new Scenario("prediction_miss_negative", "prediction",
                new AppraisalInput().id("prediction_miss_negative").goal(0.85).prediction("miss", -0.8, 0.9), "relief", 0.25));
        return s;
    }

    static AppraisalInput inputById(String id) {
        for (Scenario sc : suite()) if (sc.id().equals(id)) return sc.input();
        throw new IllegalArgumentException("unknown scenario " + id);
    }

    static String band(double target) { return target < 0.30 ? "low" : (target < 0.60 ? "medium" : "high"); }
    static boolean inBand(double intensity, String band) {
        if ("low".equals(band)) return intensity < 0.30;
        if ("medium".equals(band)) return intensity >= 0.30 && intensity < 0.60;
        return intensity >= 0.60;
    }

    static EmotionReading run(EmotionModel model, AppraisalInput in, long now) {
        model.reset();
        return model.appraise(in, now);
    }

    // ------------------------------------------------------------------ probe definitions

    static final String[] EXPECTATION_PROBES = {
            "prospective_hope_dominant", "prospective_fear_dominant", "satisfaction_over_joy", "disappointment_over_distress",
            "relief_over_joy_and_fear_confirmed", "fear_confirmed_over_distress", "same_outcome_relief_vs_joy",
            "expected_good_attenuates_raw_joy", "no_expectation_no_contrast_emotions"
    };

    static Map<String, Boolean> expectationProbes(EmotionModel m) {
        LinkedHashMap<String, Boolean> out = new LinkedHashMap<>();
        EmotionReading hope = run(m, inputById("hope_prospect"), T0);
        EmotionReading fear = run(m, inputById("fear_prospect"), T0);
        EmotionReading sat = run(m, inputById("satisfaction_hoped_confirmed"), T0);
        EmotionReading dis = run(m, inputById("disappointment_hoped_fails"), T0);
        EmotionReading relief = run(m, inputById("relief_feared_avoided"), T0);
        EmotionReading fconf = run(m, inputById("fear_confirmed_feared_occurs"), T0);
        EmotionReading reliefNoExp = run(m, new AppraisalInput().goal(0.9).desire(0.4).control(0.5, 0.5), T0);
        EmotionReading joyExp = run(m, new AppraisalInput().goal(0.9).desire(0.8).expect(0.8, 0.8).control(0.5, 0.5), T0);
        EmotionReading joyNoExp = run(m, new AppraisalInput().goal(0.9).desire(0.8).control(0.5, 0.5), T0);
        EmotionReading plain = run(m, new AppraisalInput().goal(0.9).desire(0.5), T0);
        out.put("prospective_hope_dominant", "hope".equals(hope.dominant));
        out.put("prospective_fear_dominant", "fear".equals(fear.dominant));
        out.put("satisfaction_over_joy", sat.emotion("satisfaction") > sat.emotion("joy") + 0.02);
        out.put("disappointment_over_distress", dis.emotion("disappointment") > dis.emotion("distress") + 0.02);
        out.put("relief_over_joy_and_fear_confirmed", relief.emotion("relief") > relief.emotion("joy") + 0.02
                && relief.emotion("relief") > relief.emotion("fear_confirmed") + 0.02 && "relief".equals(relief.dominant));
        out.put("fear_confirmed_over_distress", fconf.emotion("fear_confirmed") > fconf.emotion("distress") + 0.02);
        out.put("same_outcome_relief_vs_joy", "relief".equals(relief.dominant) && "joy".equals(reliefNoExp.dominant));
        out.put("expected_good_attenuates_raw_joy", joyExp.emotion("joy") < joyNoExp.emotion("joy") * 0.85);
        out.put("no_expectation_no_contrast_emotions", plain.emotion("satisfaction") == 0 && plain.emotion("disappointment") == 0
                && plain.emotion("relief") == 0 && plain.emotion("fear_confirmed") == 0);
        return out;
    }

    static final String[] RELATIONSHIP_PROBES = {
            "gratitude_liked_gt_disliked", "gratitude_liked_gt_neutral", "anger_disliked_gt_liked",
            "anger_disliked_gt_neutral", "relief_liked_gt_disliked", "love_positive_and_hate_negative"
    };

    static AppraisalInput grat(double l, double t, double w, double a) {
        return new AppraisalInput().goal(0.9).desire(0.6).otherAction("Aoi", "user", 0.9, 0.9).relation(l, t, w, a);
    }
    static AppraisalInput ang(double l, double t, double w, double a) {
        return new AppraisalInput().goal(0.9).desire(-0.6).otherAction("Aoi", "user", -0.9, -0.9).relation(l, t, w, a);
    }
    static AppraisalInput relAgent(double l, double t, double w, double a) {
        return new AppraisalInput().goal(0.9).desire(0.4).expect(-0.8, 0.8).control(0.5, 0.5)
                .otherAction("Aoi", "user", 0.9, 0.9).relation(l, t, w, a);
    }
    static AppraisalInput loveIn() {
        return new AppraisalInput().goal(0.7).objectSalience(1.0).relation(0.85, 0.8, 0.0, 0.0)
                .history("trip", 1.0, 0.8).history("talk", 0.9, 0.7);
    }
    static AppraisalInput hateIn() {
        return new AppraisalInput().goal(0.7).objectSalience(1.0).relation(-0.8, -0.6, 0.7, 0.5)
                .history("betrayal", -0.7, 0.8).history("lie", -0.5, 0.6);
    }

    static Map<String, Boolean> relationshipProbes(EmotionModel m) {
        LinkedHashMap<String, Boolean> out = new LinkedHashMap<>();
        EmotionReading gLiked = run(m, grat(0.8, 0.8, 0.0, 0.0), T0);
        EmotionReading gNeutral = run(m, grat(0.0, 0.0, 0.0, 0.0), T0);
        EmotionReading gDisliked = run(m, grat(-0.6, -0.4, 0.6, 0.0), T0);
        EmotionReading aLiked = run(m, ang(0.8, 0.8, 0.0, 0.0), T0);
        EmotionReading aNeutral = run(m, ang(0.0, 0.0, 0.0, 0.0), T0);
        EmotionReading aDisliked = run(m, ang(-0.6, -0.4, 0.6, 0.3), T0);
        EmotionReading rLiked = run(m, relAgent(0.8, 0.8, 0.0, 0.0), T0);
        EmotionReading rDisliked = run(m, relAgent(-0.6, -0.4, 0.6, 0.0), T0);
        EmotionReading love = run(m, loveIn(), T0);
        EmotionReading hate = run(m, hateIn(), T0);
        out.put("gratitude_liked_gt_disliked", gLiked.emotion("gratitude") > gDisliked.emotion("gratitude") + 0.05);
        out.put("gratitude_liked_gt_neutral", gLiked.emotion("gratitude") > gNeutral.emotion("gratitude") + 0.03);
        out.put("anger_disliked_gt_liked", aDisliked.emotion("anger") > aLiked.emotion("anger") + 0.05);
        out.put("anger_disliked_gt_neutral", aDisliked.emotion("anger") > aNeutral.emotion("anger") + 0.03);
        out.put("relief_liked_gt_disliked", rLiked.emotion("relief") > rDisliked.emotion("relief") + 0.03);
        out.put("love_positive_and_hate_negative", "love".equals(love.dominant) && "hate".equals(hate.dominant));
        return out;
    }

    static final String[] HISTORY_PROBES = {
            "positive_history_boosts_gratitude", "negative_history_boosts_anger",
            "positive_history_boosts_love", "history_resonance_adds_joy"
    };

    static Map<String, Boolean> historyProbes(EmotionModel m) {
        LinkedHashMap<String, Boolean> out = new LinkedHashMap<>();
        AppraisalInput g0 = grat(0.0, 0.0, 0.0, 0.0);
        AppraisalInput gPos = grat(0.0, 0.0, 0.0, 0.0).history("helped me", 1.0, 1.0).history("shared win", 0.8, 0.8);
        AppraisalInput a0 = ang(0.0, 0.0, 0.0, 0.0);
        AppraisalInput aNeg = ang(0.0, 0.0, 0.0, 0.0).history("betrayal", -1.0, 1.0).history("sabotage", -0.8, 0.8);
        AppraisalInput loveNoHist = new AppraisalInput().goal(0.7).objectSalience(1.0).relation(0.5, 0.5, 0.0, 0.0);
        AppraisalInput histOnly = new AppraisalInput().goal(0.7).history("good memory", 1.0, 1.0);
        EmotionReading rG0 = run(m, g0, T0), rGPos = run(m, gPos, T0);
        EmotionReading rA0 = run(m, a0, T0), rANeg = run(m, aNeg, T0);
        EmotionReading loveH = run(m, loveIn(), T0), loveNH = run(m, loveNoHist, T0);
        EmotionReading rHistJoy = run(m, histOnly, T0), rNoHist = run(m, new AppraisalInput().goal(0.7), T0);
        out.put("positive_history_boosts_gratitude", rGPos.emotion("gratitude") > rG0.emotion("gratitude") + 0.04);
        out.put("negative_history_boosts_anger", rANeg.emotion("anger") > rA0.emotion("anger") + 0.04);
        out.put("positive_history_boosts_love", loveH.emotion("love") > loveNH.emotion("love") + 0.02);
        out.put("history_resonance_adds_joy", rHistJoy.emotion("joy") > 0.05 && rHistJoy.emotion("joy") > rNoHist.emotion("joy") + 0.03);
        return out;
    }

    static final String[] FP_PROBES = {
            "foreshadow_positive_payoff_satisfaction", "foreshadow_positive_subverted_disappointment",
            "foreshadow_foreboding_confirmed_fear_confirmed", "foreshadow_foreboding_averted_relief",
            "foreshadow_unresolved_dread_fear", "prediction_hit_positive_satisfaction",
            "prediction_miss_positive_disappointment", "prediction_hit_negative_fear_confirmed", "prediction_miss_negative_relief"
    };

    static Map<String, Boolean> fpProbes(EmotionModel m) {
        LinkedHashMap<String, Boolean> out = new LinkedHashMap<>();
        out.put("foreshadow_positive_payoff_satisfaction", "satisfaction".equals(run(m, inputById("foreshadow_positive_payoff"), T0).dominant));
        out.put("foreshadow_positive_subverted_disappointment", "disappointment".equals(run(m, inputById("foreshadow_positive_subverted"), T0).dominant));
        out.put("foreshadow_foreboding_confirmed_fear_confirmed", "fear_confirmed".equals(run(m, inputById("foreshadow_foreboding_confirmed"), T0).dominant));
        out.put("foreshadow_foreboding_averted_relief", "relief".equals(run(m, inputById("foreshadow_foreboding_averted"), T0).dominant));
        out.put("foreshadow_unresolved_dread_fear", "fear".equals(run(m, inputById("foreshadow_unresolved_dread"), T0).dominant));
        out.put("prediction_hit_positive_satisfaction", "satisfaction".equals(run(m, inputById("prediction_hit_positive"), T0).dominant));
        out.put("prediction_miss_positive_disappointment", "disappointment".equals(run(m, inputById("prediction_miss_positive"), T0).dominant));
        out.put("prediction_hit_negative_fear_confirmed", "fear_confirmed".equals(run(m, inputById("prediction_hit_negative"), T0).dominant));
        out.put("prediction_miss_negative_relief", "relief".equals(run(m, inputById("prediction_miss_negative"), T0).dominant));
        return out;
    }

    // ------------------------------------------------------------------ decay check

    static Map<String, Object> decayCheck(EmotionModel m) {
        LinkedHashMap<String, Object> out = new LinkedHashMap<>();
        if (m instanceof OccAppraisalEngine) {
            OccAppraisalEngine e = (OccAppraisalEngine) m;
            e.reset();
            AppraisalInput joyIn = new AppraisalInput().goal(0.9).desire(0.8).control(0.5, 0.6);
            double j0 = e.appraise(joyIn, T0).emotion("joy");
            double j20s = e.snapshot(T0 + 20_000L).emotion("joy");
            double jHalf = e.snapshot(T0 + 20 * MIN).emotion("joy");
            double jFull = e.snapshot(T0 + 20 * 2 * MIN).emotion("joy");
            e.reset();
            AppraisalInput surIn = new AppraisalInput().goal(0.25).desire(-0.8).expect(0.8, 0.8).control(0.5, 0.5);
            double s0 = e.appraise(surIn, T0).emotion("surprise");
            double s20s = e.snapshot(T0 + 20_000L).emotion("surprise");
            double s2m = e.snapshot(T0 + 2 * MIN).emotion("surprise");
            e.reset();
            e.appraise(new AppraisalInput().goal(0.9).desire(0.8).control(0.5, 0.6), T0);
            EmotionReading composed = e.appraise(new AppraisalInput().goal(0.9).desire(-0.8).control(0.5, 0.3), T0 + 5 * MIN);
            boolean joyHalf = Math.abs(jHalf - 0.5 * j0) <= 0.01;
            boolean joyQuarter = Math.abs(jFull - 0.25 * j0) <= 0.01;
            boolean surpriseHalf = Math.abs(s20s - 0.5 * s0) <= 0.01;
            boolean surpriseFast = s2m < 0.01 && j20s > 0.97 * j0;
            boolean continuity = composed.emotion("joy") > 0.1 && composed.emotion("distress") > 0.4 && "distress".equals(composed.dominant);
            out.put("kind", "occ_half_life_decay");
            out.put("half_life_ms_joy", OccAppraisalEngine.HALF_LIFE_MS[EmotionReading.idx("joy")]);
            out.put("half_life_ms_surprise", OccAppraisalEngine.HALF_LIFE_MS[EmotionReading.idx("surprise")]);
            out.put("joy_initial", round4(j0)); out.put("joy_after_20s", round4(j20s)); out.put("joy_after_20min", round4(jHalf)); out.put("joy_after_40min", round4(jFull));
            out.put("surprise_initial", round4(s0)); out.put("surprise_after_20s", round4(s20s)); out.put("surprise_after_2min", round4(s2m));
            out.put("continuity_joy_residue_after_5min", composed.emotion("joy")); out.put("continuity_distress_dominant", "distress".equals(composed.dominant));
            out.put("continuity_composed_reading", "joy_then_distress_5min_later");
            out.put("joy_halves_at_half_life", joyHalf); out.put("joy_quarters_at_2x_half_life", joyQuarter);
            out.put("surprise_halves_at_20s", surpriseHalf); out.put("surprise_brief_vs_joy", surpriseFast);
            out.put("continuity_composes", continuity);
            out.put("pass", joyHalf && joyQuarter && surpriseHalf && surpriseFast && continuity);
        } else {
            LegacyMiruBaseline l = new LegacyMiruBaseline();
            l.reset();
            l.appraise(new AppraisalInput().goal(0.9).desire(0.8), T0);
            double v0 = l.state().valence(), a0 = l.state().arousal();
            l.appraise(new AppraisalInput().goal(0.5), T0 + 5 * MIN);
            double v5 = l.state().valence();
            l.appraise(new AppraisalInput().goal(0.5), T0 + 70 * MIN);
            double v70 = l.state().valence(), a70 = l.state().arousal();
            l.appraise(new AppraisalInput().goal(0.5), T0 + 130 * MIN);
            double v130 = l.state().valence();
            double expectedV70 = Math.rint(v0 * Math.pow(0.9, 70.0 / 60.0) * 1000) / 1000.0;
            double expectedV130 = Math.rint(v70 * Math.pow(0.9, 60.0 / 60.0) * 1000) / 1000.0;
            boolean noChangeUnder6 = Math.abs(v5 - v0) < 1e-9;
            boolean decayRule = Math.abs(v70 - expectedV70) < 1e-9 && Math.abs(v130 - expectedV130) < 1e-9;
            out.put("kind", "legacy_miru_0.9_per_hour_after_6min");
            out.put("valence_initial", v0); out.put("arousal_initial", a0);
            out.put("valence_after_5min", v5); out.put("valence_after_70min", v70); out.put("expected_70min", expectedV70);
            out.put("arousal_after_70min", a70); out.put("valence_after_130min", v130); out.put("expected_130min", expectedV130);
            out.put("no_change_under_6min", noChangeUnder6); out.put("hourly_factor_rule_matches", decayRule);
            out.put("pass", noChangeUnder6 && decayRule);
        }
        return out;
    }

    // ------------------------------------------------------------------ model evaluation

    static Map<String, Object> evalModel(EmotionModel model, List<Scenario> suite) {
        LinkedHashMap<String, Object> out = new LinkedHashMap<>();
        LinkedHashMap<String, Object> cfg = new LinkedHashMap<>();
        if (model instanceof OccAppraisalEngine) cfg = new LinkedHashMap<>(((OccAppraisalEngine) model).config().toJson());
        else { cfg.put("legacy_baseline", true); cfg.put("reimplementation_of", "MiruEmotionDynamics.decay/update + Appraisal edge-cue mapping (Android read-only reference)"); }
        out.put("config", cfg);

        int correct = 0, top2 = 0, bandHit = 0, scored = 0;
        double maeSum = 0, confSum = 0, valenceAbsSum = 0;
        LinkedHashMap<String, int[]> byCat = new LinkedHashMap<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Scenario sc : suite) {
            EmotionReading r = run(model, sc.input(), T0);
            boolean hit = sc.expectedDominant().equals(r.dominant);
            List<String> ranked = new ArrayList<>(r.emotions.keySet());
            ranked.sort((a, b) -> {
                int c = Double.compare(r.emotion(b), r.emotion(a));
                return c != 0 ? c : Integer.compare(EmotionReading.idx(a), EmotionReading.idx(b));
            });
            boolean inTop2 = "neutral".equals(sc.expectedDominant()) ? r.neutral : ranked.subList(0, 2).contains(sc.expectedDominant());
            double err = Math.abs(r.intensity - sc.targetIntensity());
            String band = band(sc.targetIntensity());
            boolean bHit = inBand(r.intensity, band);
            if (hit) correct++;
            if (inTop2) top2++;
            if (bHit) bandHit++;
            maeSum += err; confSum += r.confidence; valenceAbsSum += Math.abs(r.valence); scored++;
            int[] c = byCat.computeIfAbsent(sc.category(), k -> new int[3]);
            c[0]++; if (hit) c[1]++; if (inTop2) c[2]++;

            List<Map<String, Object>> top3 = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                LinkedHashMap<String, Object> tm = new LinkedHashMap<>();
                tm.put("emotion", ranked.get(i)); tm.put("intensity", r.emotion(ranked.get(i)));
                top3.add(tm);
            }
            LinkedHashMap<String, Object> row = new LinkedHashMap<>();
            row.put("id", sc.id()); row.put("category", sc.category()); row.put("expected", sc.expectedDominant());
            row.put("predicted", r.dominant); row.put("hit", hit); row.put("expected_in_top2", inTop2);
            row.put("intensity", r.intensity); row.put("target_intensity", sc.targetIntensity()); row.put("abs_error", round4(err));
            row.put("target_band", band); row.put("band_hit", bHit);
            row.put("confidence", r.confidence); row.put("valence", r.valence); row.put("arousal", r.arousal);
            row.put("expected_intensity", r.emotion(sc.expectedDominant().equals("neutral") ? r.runnerUp : sc.expectedDominant()));
            row.put("top3", top3);
            rows.add(row);
        }
        LinkedHashMap<String, Object> overall = new LinkedHashMap<>();
        overall.put("scenarios", scored);
        overall.put("dominant_accuracy", round4(correct / (double) scored));
        overall.put("dominant_correct", correct);
        overall.put("expected_emotion_top2_recall", round4(top2 / (double) scored));
        overall.put("top2_correct", top2);
        overall.put("intensity_mae_vs_target", round4(maeSum / scored));
        overall.put("intensity_band_accuracy", round4(bandHit / (double) scored));
        overall.put("band_correct", bandHit);
        overall.put("mean_confidence", round4(confSum / scored));
        overall.put("mean_abs_valence", round4(valenceAbsSum / scored));
        out.put("overall", overall);
        LinkedHashMap<String, Object> cats = new LinkedHashMap<>();
        for (Map.Entry<String, int[]> e : byCat.entrySet()) {
            LinkedHashMap<String, Object> cm = new LinkedHashMap<>();
            cm.put("n", e.getValue()[0]); cm.put("dominant_correct", e.getValue()[1]); cm.put("top2_correct", e.getValue()[2]);
            cm.put("dominant_accuracy", round4(e.getValue()[1] / (double) e.getValue()[0]));
            cats.put(e.getKey(), cm);
        }
        out.put("by_category", cats);

        out.put("probes", probesBlock(expectationProbes(model), relationshipProbes(model),
                historyProbes(model), fpProbes(model)));
        out.put("decay_test", decayCheck(model));
        out.put("scenario_rows", rows);
        return out;
    }

    /** Fair latency measurement: all models are timed after the JVM has already run the suite. */
    static Map<String, Object> measureLatency(EmotionModel model, List<Scenario> suite, int iters) {
        List<AppraisalInput> inputs = new ArrayList<>();
        for (Scenario sc : suite) inputs.add(sc.input());
        for (int i = 0; i < 15000; i++) model.appraise(inputs.get(i % inputs.size()), T0 + (long) i * 1000L);
        model.reset();
        long start = System.nanoTime();
        int sink = 0;
        for (int i = 0; i < iters; i++) {
            EmotionReading r = model.appraise(inputs.get(i % inputs.size()), T0 + (long) i * 1000L);
            sink += r.dominant.hashCode();
        }
        long elapsed = System.nanoTime() - start;
        LinkedHashMap<String, Object> lat = new LinkedHashMap<>();
        lat.put("warmup_appraises", 15000); lat.put("appraises", iters); lat.put("total_ms", round4(elapsed / 1_000_000.0));
        lat.put("ns_per_appraise", round4(elapsed / (double) iters));
        lat.put("us_per_appraise", round4(elapsed / 1000.0 / iters));
        lat.put("sink", sink == 0 ? 0 : 1);
        return lat;
    }

    static Map<String, Object> probesBlock(Map<String, Boolean> expectation, Map<String, Boolean> relationship,
                                           Map<String, Boolean> history, Map<String, Boolean> fp) {
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        m.put("expectation_effect", probeGroup(expectation));
        m.put("relationship_sensitivity", probeGroup(relationship));
        m.put("shared_history", probeGroup(history));
        m.put("foreshadow_prediction", probeGroup(fp));
        return m;
    }

    static Map<String, Object> probeGroup(Map<String, Boolean> probes) {
        int pass = 0;
        LinkedHashMap<String, Object> details = new LinkedHashMap<>();
        for (Map.Entry<String, Boolean> e : probes.entrySet()) { details.put(e.getKey(), e.getValue()); if (e.getValue()) pass++; }
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        m.put("passed", pass); m.put("total", probes.size()); m.put("pass_rate", round4(pass / (double) Math.max(1, probes.size())));
        m.put("details", details);
        return m;
    }

    static double round4(double v) { return Math.round(v * 10000.0) / 10000.0; }

    // ------------------------------------------------------------------ main

    public static void main(String[] argv) throws Exception {
        Path out = Path.of("results/emotion/emotion_eval.json");
        Path mappingOut = Path.of("results/emotion/android_mapping.json");
        int latencyIters = 20000;
        for (int i = 0; i < argv.length; i++) {
            if (argv[i].equals("--out") && i + 1 < argv.length) out = Path.of(argv[++i]);
            else if (argv[i].equals("--mapping") && i + 1 < argv.length) mappingOut = Path.of(argv[++i]);
            else if (argv[i].equals("--latency-iters") && i + 1 < argv.length) latencyIters = Integer.parseInt(argv[++i]);
        }

        List<Scenario> suite = suite();
        LinkedHashMap<String, EmotionModel> models = new LinkedHashMap<>();
        models.put("occ_appraisal_full", OccAppraisalEngine.full("occ_appraisal_full"));
        models.put("ablate_no_expectation_contrast", OccAppraisalEngine.ablation("ablate_no_expectation_contrast", Config.noExpectationContrast()));
        models.put("ablate_no_relationship", OccAppraisalEngine.ablation("ablate_no_relationship", Config.noRelationship()));
        models.put("ablate_no_shared_history", OccAppraisalEngine.ablation("ablate_no_shared_history", Config.noSharedHistory()));
        models.put("ablate_no_foreshadow_prediction", OccAppraisalEngine.ablation("ablate_no_foreshadow_prediction", Config.noForeshadowPrediction()));
        models.put("legacy_miru_cue_baseline", new LegacyMiruBaseline());

        LinkedHashMap<String, Object> results = new LinkedHashMap<>();
        for (Map.Entry<String, EmotionModel> e : models.entrySet()) {
            results.put(e.getKey(), evalModel(e.getValue(), suite));
        }
        // second pass: latency after JIT warm-up, all models warmed on the full suite
        for (Map.Entry<String, EmotionModel> e : models.entrySet()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> rm = (Map<String, Object>) results.get(e.getKey());
            rm.put("latency", measureLatency(e.getValue(), suite, latencyIters));
        }

        // Android mapping evaluation on the full OCC model's readings
        AndroidExpressionMapper mapper = new AndroidExpressionMapper();
        LinkedHashMap<String, Object> mappingEval = new LinkedHashMap<>();
        LinkedHashMap<String, Object> categoriesByScenario = new LinkedHashMap<>();
        LinkedHashMap<String, Integer> counts = new LinkedHashMap<>();
        int fallbacks = 0;
        long tMap = T0;
        for (Scenario sc : suite) {
            EmotionReading r = run(models.get("occ_appraisal_full"), sc.input(), T0);
            AndroidExpressionMapper.Reaction reaction = mapper.map(r, tMap);
            tMap += 10_000L; // space scenario evaluations beyond cooldowns
            categoriesByScenario.put(sc.id(), reaction.category + " <- " + reaction.ruleId + (reaction.fallback ? " (fallback)" : ""));
            counts.merge(reaction.category, 1, Integer::sum);
            if (reaction.fallback) fallbacks++;
        }
        mappingEval.put("categories_by_scenario", categoriesByScenario);
        mappingEval.put("category_counts", counts);
        mappingEval.put("fallback_count", fallbacks);
        AndroidExpressionMapper cooldownMapper = new AndroidExpressionMapper();
        EmotionReading joyReading = run(models.get("occ_appraisal_full"), inputById("joy_positive"), T0);
        AndroidExpressionMapper.Reaction c0 = cooldownMapper.map(joyReading, T0);
        AndroidExpressionMapper.Reaction c1 = cooldownMapper.map(joyReading, T0 + 500L);
        AndroidExpressionMapper.Reaction c2 = cooldownMapper.map(joyReading, T0 + 2100L);
        LinkedHashMap<String, Object> cd = new LinkedHashMap<>();
        cd.put("t0_ms", c0.category + "/" + c0.ruleId); cd.put("t500_ms_within_cooldown", c1.category + "/" + c1.ruleId);
        cd.put("t2100_ms_after_cooldown", c2.category + "/" + c2.ruleId); cd.put("suppressed_by_cooldown", cooldownMapper.suppressedByCooldown());
        mappingEval.put("cooldown_probe", cd);
        mappingEval.put("mapping_spec_file", mappingOut.toString().replace('\\', '/'));

        LinkedHashMap<String, Object> root = new LinkedHashMap<>();
        root.put("benchmark", "emotion_appraisal_occ_synthetic");
        root.put("synthetic", true);
        root.put("note", "Controlled synthetic scenarios only; target dominant emotions and ordinal target intensities are design labels from OCC appraisal predictions, not human ground truth or real-user data.");
        root.put("suite_size", suite.size());
        root.put("categories", List.of("well_being", "prospect", "expectation_contrast", "attribution", "foreshadow", "prediction"));
        root.put("seeds", "none required: deterministic equations; scenario definitions are fixed in EmotionAppraisalBenchmark.java");
        root.put("engine_defaults", OccAppraisalEngine.describeDefaults());
        root.put("models", results);
        root.put("android_mapping_eval", mappingEval);
        LinkedHashMap<String, Object> limitations = new LinkedHashMap<>();
        limitations.put("synthetic_only", true);
        limitations.put("no_human_ratings", true);
        limitations.put("target_labels_from_model_design", "Dominant-emotion targets follow OCC/appraisal predictions chosen by the authors; high accuracy shows internal consistency, not psychological validity.");
        limitations.put("coefficients_hand_set", "Intensity coefficients and half-lives are hand-set research defaults, not fitted to participants.");
        limitations.put("legacy_baseline_is_reimplementation", "Legacy baseline is a research re-implementation of read-only Android MiruEmotionDynamics + Appraisal cue logic, not compiled Android code; Android was not modified.");
        root.put("limitations", limitations);

        String json = Json.stringify(root);
        if (out.getParent() != null) Files.createDirectories(out.getParent());
        Files.writeString(out, json, StandardCharsets.UTF_8);
        String mappingJson = Json.stringify(AndroidExpressionMapper.describeMapping());
        if (mappingOut.getParent() != null) Files.createDirectories(mappingOut.getParent());
        Files.writeString(mappingOut, mappingJson, StandardCharsets.UTF_8);
        System.out.println("wrote " + out + " (" + json.length() + " chars) and " + mappingOut + " (" + mappingJson.length() + " chars)");

        for (Map.Entry<String, Object> e : results.entrySet()) {
            Map<String, Object> m = (Map<String, Object>) e.getValue();
            Map<String, Object> ov = (Map<String, Object>) m.get("overall");
            Map<String, Object> pr = (Map<String, Object>) m.get("probes");
            Map<String, Object> dec = (Map<String, Object>) m.get("decay_test");
            Map<String, Object> lat = (Map<String, Object>) m.get("latency");
            System.out.println(String.format(Locale.ROOT,
                    "%-32s acc=%.4f top2=%.4f mae=%.4f band=%.4f | exp=%d/%d rel=%d/%d hist=%d/%d fp=%d/%d | decay=%s | %.1f ns/op",
                    e.getKey(), ov.get("dominant_accuracy"), ov.get("expected_emotion_top2_recall"), ov.get("intensity_mae_vs_target"),
                    ov.get("intensity_band_accuracy"),
                    ((Map<?, ?>) pr.get("expectation_effect")).get("passed"), ((Map<?, ?>) pr.get("expectation_effect")).get("total"),
                    ((Map<?, ?>) pr.get("relationship_sensitivity")).get("passed"), ((Map<?, ?>) pr.get("relationship_sensitivity")).get("total"),
                    ((Map<?, ?>) pr.get("shared_history")).get("passed"), ((Map<?, ?>) pr.get("shared_history")).get("total"),
                    ((Map<?, ?>) pr.get("foreshadow_prediction")).get("passed"), ((Map<?, ?>) pr.get("foreshadow_prediction")).get("total"),
                    dec.get("pass"), lat.get("ns_per_appraise")));
        }
        System.out.println("android mapping counts=" + counts + " fallbacks=" + fallbacks + " cooldown=" + cd);
    }
}
