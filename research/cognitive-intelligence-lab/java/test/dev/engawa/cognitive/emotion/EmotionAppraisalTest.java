package dev.engawa.cognitive.emotion;

import dev.engawa.cognitive.emotion.OccAppraisalEngine.Config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Contract tests for the OCC / appraisal emotion engine, the research re-implementation of the
 * legacy Miru/Appraisal baseline, and the Android expression mapping spec.
 */
public final class EmotionAppraisalTest {
    private static int passed = 0, failed = 0;
    private static void check(String name, boolean ok) {
        if (ok) passed++; else { failed++; System.out.println("FAIL " + name); }
    }

    static final long T0 = 1_700_000_000_000L;
    static final long MIN = 60_000L;

    static EmotionReading appraise(EmotionModel m, AppraisalInput in, long now) { m.reset(); return m.appraise(in, now); }
    static EmotionReading occ(AppraisalInput in) { return appraise(OccAppraisalEngine.full(), in, T0); }
    static EmotionReading occ(AppraisalInput in, long now) { return appraise(OccAppraisalEngine.full(), in, now); }

    static boolean near(double a, double b, double tol) { return Math.abs(a - b) <= tol; }
    static String digest(AppraisalInput in) {
        return in.facts.toString() + "|" + in.factConfidences.toString() + "|" + System.identityHashCode(in.facts) + "|" + System.identityHashCode(in.factConfidences);
    }

    static AppraisalInput gratitudeInput(double liking, double trust, double wary, double dislikeWary) {
        return new AppraisalInput().goal(0.9).desire(0.6)
                .otherAction("Aoi", "user", 0.9, 0.9).relation(liking, trust, wary, 0.0);
    }
    static AppraisalInput angerInput(double liking, double trust, double wary, double priorAnger) {
        return new AppraisalInput().goal(0.9).desire(-0.6)
                .otherAction("Aoi", "user", -0.9, -0.9).relation(liking, trust, wary, priorAnger);
    }
    static AppraisalInput reliefAgentInput(double liking, double trust, double wary) {
        return new AppraisalInput().goal(0.9).desire(0.4).expect(-0.8, 0.8).control(0.5, 0.5)
                .otherAction("Aoi", "user", 0.9, 0.9).relation(liking, trust, wary, 0.0);
    }

    public static void main(String[] args) {
        OccAppraisalEngine full = OccAppraisalEngine.full();

        // ---------------------------------------------------------------- 1. well-being & appraisal variables
        EmotionReading joy = occ(new AppraisalInput().id("joy").goal(0.9).desire(0.8).control(0.5, 0.6));
        check("joy_positive_event", "joy".equals(joy.dominant) && joy.valence > 0.2 && joy.intensity > 0.4 && !joy.legacyBaseline);
        EmotionReading dis = occ(new AppraisalInput().id("distress").goal(0.9).desire(-0.8).control(0.5, 0.3));
        check("distress_negative_event", "distress".equals(dis.dominant) && dis.valence < -0.2 && dis.intensity > 0.4);
        EmotionReading neutral = occ(new AppraisalInput().id("neutral"));
        check("neutral_and_low_confidence", neutral.neutral && "neutral".equals(neutral.dominant) && neutral.confidence < 0.35);

        check("desirability_monotonic_joy",
                occ(new AppraisalInput().goal(0.9).desire(0.9)).emotion("joy") > occ(new AppraisalInput().goal(0.9).desire(0.4)).emotion("joy")
                        && occ(new AppraisalInput().goal(0.9).desire(0.4)).emotion("joy") > occ(new AppraisalInput().goal(0.9).desire(0.0)).emotion("joy"));
        check("desirability_monotonic_distress",
                occ(new AppraisalInput().goal(0.9).desire(-0.9)).emotion("distress") > occ(new AppraisalInput().goal(0.9).desire(-0.4)).emotion("distress"));
        check("goal_relevance_scales_emotion",
                occ(new AppraisalInput().goal(1.0).desire(0.8)).emotion("joy") > occ(new AppraisalInput().goal(0.3).desire(0.8)).emotion("joy"));
        check("coping_buffers_distress",
                occ(new AppraisalInput().goal(0.9).desire(-0.7).control(0.5, 0.9)).emotion("distress")
                        < occ(new AppraisalInput().goal(0.9).desire(-0.7).control(0.5, 0.1)).emotion("distress"));

        // ---------------------------------------------------------------- 2. prospect: hope / fear / control
        AppraisalInput hopeIn = new AppraisalInput().goal(0.9).prospective().expect(0.8, 0.8).control(0.5, 0.6);
        EmotionReading hope = occ(hopeIn);
        check("hope_prospective", "hope".equals(hope.dominant) && hope.valence > 0.2 && hope.emotion("fear") == 0.0);
        AppraisalInput fearIn = new AppraisalInput().goal(0.9).prospective().expect(-0.8, 0.8).control(0.2, 0.3);
        EmotionReading fear = occ(fearIn);
        check("fear_prospective", "fear".equals(fear.dominant) && fear.valence < -0.2 && fear.emotion("hope") == 0.0);
        AppraisalInput fearLowCtrl = new AppraisalInput().goal(0.9).prospective().expect(-0.8, 0.8).control(0.1, 0.5);
        AppraisalInput fearHighCtrl = new AppraisalInput().goal(0.9).prospective().expect(-0.8, 0.8).control(0.95, 0.5);
        check("controllability_reduces_fear",
                occ(fearLowCtrl).emotion("fear") > occ(fearHighCtrl).emotion("fear") * 1.3 && occ(fearHighCtrl).dominant.equals("fear"));

        // ---------------------------------------------------------------- 3. expectation contrast
        AppraisalInput satIn = new AppraisalInput().goal(0.9).desire(0.8).expect(0.8, 0.8).control(0.5, 0.5);
        EmotionReading sat = occ(satIn);
        check("expectation_satisfaction_dominant", "satisfaction".equals(sat.dominant) && sat.emotion("satisfaction") > sat.emotion("joy"));
        AppraisalInput disIn = new AppraisalInput().goal(0.9).desire(-0.4).expect(0.8, 0.8).control(0.5, 0.5);
        EmotionReading disapp = occ(disIn);
        check("expectation_disappointment_dominant", "disappointment".equals(disapp.dominant) && disapp.emotion("disappointment") > disapp.emotion("distress"));
        AppraisalInput reliefIn = new AppraisalInput().goal(0.9).desire(0.4).expect(-0.8, 0.8).control(0.5, 0.5);
        EmotionReading relief = occ(reliefIn);
        check("expectation_relief_dominant", "relief".equals(relief.dominant) && relief.emotion("relief") > relief.emotion("joy")
                && relief.emotion("relief") > relief.emotion("fear_confirmed"));
        AppraisalInput fconfIn = new AppraisalInput().goal(0.9).desire(-0.8).expect(-0.8, 0.8).control(0.5, 0.5);
        EmotionReading fconf = occ(fconfIn);
        check("expectation_fear_confirmed_dominant", "fear_confirmed".equals(fconf.dominant) && fconf.emotion("fear_confirmed") > fconf.emotion("distress"));
        EmotionReading noExpSame = occ(new AppraisalInput().goal(0.9).desire(0.4).control(0.5, 0.5));
        check("expectation_changes_dominant_same_outcome", "joy".equals(noExpSame.dominant) && "relief".equals(relief.dominant));
        EmotionReading joyExpected = occ(new AppraisalInput().goal(0.9).desire(0.8).expect(0.8, 0.8).control(0.5, 0.5));
        EmotionReading joyUnexpected = occ(new AppraisalInput().goal(0.9).desire(0.8).control(0.5, 0.5));
        check("expectation_attenuates_expected_joy", joyExpected.emotion("joy") < joyUnexpected.emotion("joy") * 0.8);
        EmotionReading plain = occ(new AppraisalInput().goal(0.9).desire(0.5));
        check("no_expectation_no_contrast_emotions", plain.emotion("satisfaction") == 0 && plain.emotion("disappointment") == 0
                && plain.emotion("relief") == 0 && plain.emotion("fear_confirmed") == 0);

        OccAppraisalEngine noExp = OccAppraisalEngine.ablation("ablate_no_expectation_contrast", Config.noExpectationContrast());
        EmotionReading reliefAbl = appraise(noExp, reliefIn, T0);
        check("ablation_no_expectation_removes_contrast", reliefAbl.emotion("relief") == 0 && reliefAbl.emotion("satisfaction") == 0
                && reliefAbl.emotion("fear_confirmed") == 0 && "joy".equals(reliefAbl.dominant));
        EmotionReading satAbl = appraise(noExp, satIn, T0);
        check("ablation_no_expectation_no_joy_attenuation", near(satAbl.emotion("joy"), joyUnexpected.emotion("joy"), 1e-9) && satAbl.emotion("satisfaction") == 0);
        EmotionReading hopeAbl = appraise(noExp, hopeIn, T0);
        check("ablation_no_expectation_no_hope_fear", hopeAbl.neutral && hopeAbl.emotion("hope") == 0 && hopeAbl.emotion("fear") == 0);

        // ---------------------------------------------------------------- 4. surprise & disconfirmation
        AppraisalInput surpriseIn = new AppraisalInput().goal(0.25).desire(-0.8).expect(0.8, 0.8).control(0.5, 0.5);
        EmotionReading surprise = occ(surpriseIn);
        check("surprise_from_disconfirmation", "surprise".equals(surprise.dominant) && surprise.emotion("surprise") > 0.25);
        EmotionReading surpriseNovel = occ(new AppraisalInput().goal(0.9).novelty(1.0));
        check("surprise_from_novelty", surpriseNovel.emotion("surprise") > 0.4 && near(surpriseNovel.emotion("surprise"), 0.45 * 0.96, 1e-6));

        OccAppraisalEngine decayEngine = OccAppraisalEngine.full();
        double j0 = decayEngine.appraise(new AppraisalInput().goal(0.9).desire(0.8).control(0.5, 0.6), T0).emotion("joy");
        EmotionReading after20s = decayEngine.snapshot(T0 + 20_000L);
        EmotionReading afterJoyHalfLife = decayEngine.snapshot(T0 + 20 * MIN);
        check("decay_joy_half_life", near(j0, joy.emotion("joy"), 1e-9)
                && near(afterJoyHalfLife.emotion("joy"), 0.5 * j0, 0.01));
        check("surprise_decays_faster_than_joy", after20s.emotion("joy") > 0.97 * j0
                && after20s.emotion("surprise") < 0.01);

        OccAppraisalEngine surpriseEngine = OccAppraisalEngine.full();
        double s0 = surpriseEngine.appraise(surpriseIn, T0).emotion("surprise");
        double sHalf = surpriseEngine.snapshot(T0 + 20_000L).emotion("surprise");
        double sGone = surpriseEngine.snapshot(T0 + 10 * MIN).emotion("surprise");
        check("surprise_half_life_20s", s0 > 0.25 && near(sHalf, s0 * 0.5, 0.01) && sGone < 0.01);

        // ---------------------------------------------------------------- 5. continuity / decay state
        OccAppraisalEngine cont = OccAppraisalEngine.full();
        EmotionReading first = cont.appraise(fearIn, T0);
        EmotionReading second = cont.appraise(reliefIn, T0 + 5 * MIN);
        check("continuity_residue_composes", first.emotion("fear") > 0.4 && second.emotion("relief") > 0.2 && second.emotion("fear") > 0.1
                && "relief".equals(second.dominant));
        EmotionReading later = cont.snapshot(T0 + 180 * MIN);
        check("continuity_long_decay", later.emotion("fear") < 0.01 && later.emotion("surprise") == 0);
        cont.reset();
        check("reset_clears_state", cont.snapshot(T0 + 200 * MIN).neutral && cont.eventsObserved() == 0);

        // ---------------------------------------------------------------- 6. relationship sensitivity
        EmotionReading gLiked = occ(gratitudeInput(0.8, 0.8, 0.0, 0.0));
        EmotionReading gNeutral = occ(gratitudeInput(0.0, 0.0, 0.0, 0.0));
        EmotionReading gDisliked = occ(gratitudeInput(-0.6, -0.4, 0.6, 0.0));
        check("relationship_gratitude_liked_gt_disliked", gLiked.emotion("gratitude") > gDisliked.emotion("gratitude") + 0.05
                && gLiked.emotion("gratitude") > gNeutral.emotion("gratitude") && "gratitude".equals(gLiked.dominant));
        EmotionReading aLiked = occ(angerInput(0.8, 0.8, 0.0, 0.0));
        EmotionReading aNeutral = occ(angerInput(0.0, 0.0, 0.0, 0.0));
        EmotionReading aDisliked = occ(angerInput(-0.6, -0.4, 0.6, 0.3));
        check("relationship_anger_disliked_gt_liked", aDisliked.emotion("anger") > aLiked.emotion("anger") + 0.05
                && aDisliked.emotion("anger") > aNeutral.emotion("anger") && "anger".equals(aDisliked.dominant));
        EmotionReading rLiked = occ(reliefAgentInput(0.8, 0.8, 0.0));
        EmotionReading rDisliked = occ(reliefAgentInput(-0.6, -0.4, 0.6));
        check("relationship_relief_liked_gt_disliked", rLiked.emotion("relief") > rDisliked.emotion("relief") + 0.03
                && "relief".equals(rLiked.dominant) && "relief".equals(rDisliked.dominant));

        OccAppraisalEngine noRel = OccAppraisalEngine.ablation("ablate_no_relationship", Config.noRelationship());
        check("ablation_no_relationship_equalizes_agents",
                near(appraise(noRel, gratitudeInput(0.8, 0.8, 0.0, 0.0), T0).emotion("gratitude"), appraise(noRel, gratitudeInput(-0.6, -0.4, 0.6, 0.0), T0).emotion("gratitude"), 1e-9)
                        && near(appraise(noRel, angerInput(0.8, 0.8, 0.0, 0.0), T0).emotion("anger"), appraise(noRel, angerInput(-0.6, -0.4, 0.6, 0.3), T0).emotion("anger"), 1e-9)
                        && near(appraise(noRel, reliefAgentInput(0.8, 0.8, 0.0), T0).emotion("relief"), appraise(noRel, reliefAgentInput(-0.6, -0.4, 0.6), T0).emotion("relief"), 1e-9));
        AppraisalInput loveIn = new AppraisalInput().goal(0.7).objectSalience(1.0).relation(0.85, 0.8, 0.0, 0.0)
                .history("trip", 1.0, 0.8).history("talk", 0.9, 0.7);
        AppraisalInput hateIn = new AppraisalInput().goal(0.7).objectSalience(1.0).relation(-0.8, -0.6, 0.7, 0.5)
                .history("betrayal", -0.7, 0.8).history("lie", -0.5, 0.6);
        EmotionReading love = occ(loveIn);
        EmotionReading hate = occ(hateIn);
        check("relationship_love_vs_hate", "love".equals(love.dominant) && "hate".equals(hate.dominant)
                && love.valence > 0.5 && hate.valence < -0.5);
        check("ablation_no_relationship_no_love_hate", appraise(noRel, loveIn, T0).emotion("love") == 0 && appraise(noRel, hateIn, T0).emotion("hate") == 0);

        // ---------------------------------------------------------------- 7. shared history
        AppraisalInput gh0 = gratitudeInput(0.0, 0.0, 0.0, 0.0);
        AppraisalInput ghPos = gratitudeInput(0.0, 0.0, 0.0, 0.0).history("helped me", 1.0, 1.0).history("shared win", 0.8, 0.8);
        EmotionReading gHist = occ(ghPos);
        check("shared_history_boosts_gratitude", gHist.emotion("gratitude") > gNeutral.emotion("gratitude") + 0.04);
        AppraisalInput ahNeg = angerInput(0.0, 0.0, 0.0, 0.0).history("betrayal", -1.0, 1.0).history("sabotage", -0.8, 0.8);
        EmotionReading aHist = occ(ahNeg);
        check("shared_history_boosts_anger", aHist.emotion("anger") > aNeutral.emotion("anger") + 0.04);
        AppraisalInput loveNoHist = new AppraisalInput().goal(0.7).objectSalience(1.0).relation(0.5, 0.5, 0.0, 0.0);
        EmotionReading loveH = occ(loveIn);
        EmotionReading loveNH = occ(loveNoHist);
        check("shared_history_boosts_love", loveH.emotion("love") > loveNH.emotion("love") + 0.02);
        AppraisalInput histOnlyPos = new AppraisalInput().goal(0.7).history("good memory", 1.0, 1.0);
        EmotionReading histJoy = occ(histOnlyPos);
        check("shared_history_resonance_adds_joy", histJoy.emotion("joy") > 0.05 && histJoy.emotion("joy") > occ(new AppraisalInput().goal(0.7)).emotion("joy"));

        OccAppraisalEngine noHist = OccAppraisalEngine.ablation("ablate_no_shared_history", Config.noSharedHistory());
        check("ablation_no_shared_history_removes_effects",
                near(appraise(noHist, ghPos, T0).emotion("gratitude"), appraise(noHist, gh0, T0).emotion("gratitude"), 1e-9)
                        && near(appraise(noHist, ahNeg, T0).emotion("anger"), appraise(noHist, angerInput(0.0, 0.0, 0.0, 0.0), T0).emotion("anger"), 1e-9)
                        && near(appraise(noHist, histOnlyPos, T0).emotion("joy"), 0.0, 1e-9)
                        && near(appraise(noHist, loveIn, T0).emotion("love"),
                        appraise(noHist, new AppraisalInput().goal(0.7).objectSalience(1.0).relation(0.85, 0.8, 0.0, 0.0), T0).emotion("love"), 1e-9));

        // ---------------------------------------------------------------- 8. attribution: pride/shame/admiration/reproach
        EmotionReading pride = occ(new AppraisalInput().goal(0.9).desire(0.2).selfAction(0.9, 0.9).control(0.7, 0.7));
        EmotionReading shame = occ(new AppraisalInput().goal(0.9).desire(-0.2).selfAction(-0.9, -0.9).control(0.5, 0.3));
        check("pride_self_praiseworthy", "pride".equals(pride.dominant) && pride.emotion("pride") > 0.5);
        check("shame_self_blameworthy", "shame".equals(shame.dominant) && shame.emotion("shame") > 0.5);
        AppraisalInput admireIn = new AppraisalInput().goal(0.9).desire(0.2).novelty(0.3)
                .otherAction("Kuro", "user", 0.95, 0.95).relation(-0.6, -0.4, 0.6, 0.0)
                .history("old grudge", -0.7, 1.0);
        EmotionReading admire = occ(admireIn);
        check("admiration_disliked_agent_good_deed", "admiration".equals(admire.dominant) && admire.emotion("admiration") > admire.emotion("gratitude"));
        AppraisalInput reproachIn = new AppraisalInput().goal(0.9).desire(-0.2).novelty(0.2)
                .otherAction("Aoi", "user", -0.9, -0.9).relation(0.8, 0.8, 0.0, 0.0);
        EmotionReading reproach = occ(reproachIn);
        check("reproach_trusted_agent_bad_deed", "reproach".equals(reproach.dominant) && reproach.emotion("reproach") > reproach.emotion("anger"));
        EmotionReading angerNeutral = occ(new AppraisalInput().goal(0.9).desire(-0.7).otherAction("Stranger", "user", -0.9, -0.9));
        check("anger_neutral_other_blameworthy", "anger".equals(angerNeutral.dominant) && angerNeutral.emotion("anger") > angerNeutral.emotion("distress"));

        // ---------------------------------------------------------------- 9. foreshadow & prediction signals
        AppraisalInput fPosPay = new AppraisalInput().goal(0.9).foreshadowPayoff(0.8, 0.8);
        EmotionReading fSat = occ(fPosPay);
        check("foreshadow_positive_payoff_satisfaction", "satisfaction".equals(fSat.dominant) && fSat.emotion("satisfaction") > 0.35);
        EmotionReading fDis = occ(new AppraisalInput().goal(0.9).foreshadowPayoff(0.8, -0.8));
        check("foreshadow_positive_subverted_disappointment", "disappointment".equals(fDis.dominant));
        EmotionReading fFc = occ(new AppraisalInput().goal(0.9).foreshadowPayoff(-0.8, -0.8));
        EmotionReading fRel = occ(new AppraisalInput().goal(0.9).foreshadowPayoff(-0.8, 0.7));
        check("foreshadow_foreboding_resolution", "fear_confirmed".equals(fFc.dominant) && "relief".equals(fRel.dominant));
        EmotionReading fOpenFear = occ(new AppraisalInput().goal(0.9).foreshadowOpen(-0.8));
        EmotionReading fOpenHope = occ(new AppraisalInput().goal(0.9).foreshadowOpen(0.8));
        check("foreshadow_unresolved_fear_and_hope", "fear".equals(fOpenFear.dominant) && "hope".equals(fOpenHope.dominant));

        EmotionReading pHitPos = occ(new AppraisalInput().goal(0.85).desire(0.1).prediction("hit", 0.8, 0.9));
        EmotionReading pMissPos = occ(new AppraisalInput().goal(0.85).prediction("miss", 0.8, 0.9));
        EmotionReading pHitNeg = occ(new AppraisalInput().goal(0.85).desire(-0.1).prediction("hit", -0.8, 0.9));
        EmotionReading pMissNeg = occ(new AppraisalInput().goal(0.85).prediction("miss", -0.8, 0.9));
        check("prediction_hit_positive_satisfaction", "satisfaction".equals(pHitPos.dominant));
        check("prediction_miss_positive_disappointment", "disappointment".equals(pMissPos.dominant));
        check("prediction_hit_negative_fear_confirmed", "fear_confirmed".equals(pHitNeg.dominant));
        check("prediction_miss_negative_relief", "relief".equals(pMissNeg.dominant));

        OccAppraisalEngine noFp = OccAppraisalEngine.ablation("ablate_no_foreshadow_prediction", Config.noForeshadowPrediction());
        check("ablation_no_foreshadow_prediction_removes_signals",
                appraise(noFp, fPosPay, T0).neutral && appraise(noFp, fPosPay, T0).emotion("satisfaction") == 0
                        && appraise(noFp, new AppraisalInput().goal(0.85).prediction("hit", 0.8, 0.9), T0).emotion("satisfaction") == 0
                        && appraise(noFp, new AppraisalInput().goal(0.85).prediction("miss", -0.8, 0.9), T0).emotion("relief") == 0
                        && appraise(noFp, new AppraisalInput().goal(0.9).foreshadowOpen(-0.8), T0).neutral);

        // ---------------------------------------------------------------- 10. output shape, explanations, determinism, immutability
        AppraisalInput factInput = new AppraisalInput().id("fact-check").goal(0.9).desire(0.7).otherAction("Aoi", "user", 1.0, 1.0);
        factInput.fact("weather", "rain", 0.83).fact("train_delayed", true, 0.61);
        String before = digest(factInput);
        EmotionReading factRead = occ(factInput);
        occ(new AppraisalInput().goal(0.9).desire(-0.8).expect(-0.8, 0.8).foreshadowPayoff(-0.8, 0.7));
        check("facts_and_confidences_never_mutated", before.equals(digest(factInput)) && factInput.factConfidences.get("weather") == 0.83
                && "rain".equals(factInput.facts.get("weather")) && factInput.facts.size() == 2);

        check("reading_schema_bounds", factRead.emotions.size() == EmotionReading.DIM
                && factRead.valence >= -1 && factRead.valence <= 1 && factRead.arousal >= 0 && factRead.arousal <= 1
                && factRead.confidence >= 0 && factRead.confidence <= 1 && factRead.intensity >= 0 && factRead.intensity <= 1
                && factRead.emotion(factRead.dominant) >= factRead.emotion(factRead.runnerUp) - 1e-12
                && !factRead.explanation.isEmpty() && !factRead.contributingFactors.isEmpty());
        check("explanation_contains_factors_and_event", factRead.explanation.contains("dominant=gratitude") && factRead.explanation.contains("event=fact-check")
                && factRead.contributingFactors.stream().anyMatch(s -> s.contains("gratitude")));
        check("core_affect_mapping", EmotionReading.coreAffect(0.6, 0.7).equals("pleasant_activated")
                && EmotionReading.coreAffect(-0.6, 0.7).equals("unpleasant_activated")
                && EmotionReading.coreAffect(-0.6, 0.2).equals("unpleasant_deactivated")
                && EmotionReading.coreAffect(0.02, 0.3).equals("neutral"));
        EmotionReading same1 = occ(factInput);
        EmotionReading same2 = occ(factInput);
        check("deterministic_output", same1.emotions.equals(same2.emotions) && same1.dominant.equals(same2.dominant) && same1.confidence == same2.confidence);
        check("low_evidence_reduces_confidence", occ(new AppraisalInput().goal(0.9).desire(0.8).evidence(0.25)).confidence
                < occ(new AppraisalInput().goal(0.9).desire(0.8).evidence(0.95)).confidence);

        // ---------------------------------------------------------------- 11. legacy Miru baseline research re-implementation
        LegacyMiruBaseline.State st0 = new LegacyMiruBaseline.State(0.8, 0.6, T0);
        LegacyMiruBaseline.State d5 = LegacyMiruBaseline.decay(st0, T0 + 5 * MIN);
        LegacyMiruBaseline.State d60 = LegacyMiruBaseline.decay(st0, T0 + 60 * MIN);
        LegacyMiruBaseline.State d120 = LegacyMiruBaseline.decay(st0, T0 + 120 * MIN);
        check("legacy_miru_decay_no_change_under_6min", d5.valence() == 0.8 && d5.arousal() == 0.6 && d5.updatedAt() == T0);
        check("legacy_miru_decay_hour_factor_0_9", near(d60.valence(), 0.72, 1e-9) && near(d60.arousal(), 0.56, 1e-9) && d60.updatedAt() == T0 + 60 * MIN);
        check("legacy_miru_decay_two_hours", near(d120.valence(), 0.8 * 0.81, 1e-3) && near(d120.arousal(), 0.2 + 0.4 * 0.81, 1e-3));
        LegacyMiruBaseline.State u = LegacyMiruBaseline.update(new LegacyMiruBaseline.State(0.4, 0.5, T0), 0.9, 0.8, T0 + 60 * MIN);
        check("legacy_miru_update_weights_0_6_0_4", near(u.valence(), 0.6 * 0.9 + 0.4 * 0.36, 1e-3) && near(u.arousal(), 0.6 * 0.8 + 0.4 * 0.47, 1e-3)
                && u.updatedAt() == T0 + 60 * MIN);

        LegacyMiruBaseline legacy = new LegacyMiruBaseline();
        EmotionReading lJoy = appraise(legacy, new AppraisalInput().goal(0.9).desire(0.8), T0);
        check("legacy_positive_event_joy", "joy".equals(lJoy.dominant) && lJoy.legacyBaseline && lJoy.valence > 0 && lJoy.arousal >= 0.2);
        EmotionReading lDis = appraise(legacy, new AppraisalInput().goal(0.9).desire(-0.8), T0);
        check("legacy_negative_event_distress", "distress".equals(lDis.dominant) && lDis.valence < 0);
        EmotionReading lReliefInput = appraise(legacy, reliefIn, T0);
        check("legacy_lacks_expectation_contrast", "joy".equals(lReliefInput.dominant) && lReliefInput.emotion("relief") == 0 && lReliefInput.emotion("satisfaction") == 0);
        EmotionReading lGrat = appraise(legacy, gratitudeInput(0.8, 0.8, 0.0, 0.0), T0);
        check("legacy_lacks_gratitude_concept", lGrat.emotion("gratitude") == 0 && lGrat.emotion("admiration") == 0);
        EmotionReading lForeshadow = appraise(legacy, fPosPay, T0);
        check("legacy_ignores_foreshadow", lForeshadow.neutral && lForeshadow.emotion("satisfaction") == 0);
        LegacyMiruBaseline legacyDecay = new LegacyMiruBaseline();
        legacyDecay.appraise(new AppraisalInput().goal(0.9).desire(0.8), T0);
        double vAfter = legacyDecay.state().valence();
        legacyDecay.appraise(new AppraisalInput().goal(0.5), T0 + 70 * MIN);
        double expectedV = Math.rint(vAfter * Math.pow(0.9, 70.0 / 60.0) * 1000) / 1000.0;
        check("legacy_state_decays_with_virtual_time", near(legacyDecay.state().valence(), expectedV, 1e-9));

        // ---------------------------------------------------------------- 12. Android expression mapping spec
        AndroidExpressionMapper mapper = new AndroidExpressionMapper();
        EmotionReading strongSurprise = occ(new AppraisalInput().goal(0.9).novelty(1.0));
        AndroidExpressionMapper.Reaction surpReaction = mapper.map(strongSurprise, T0);
        check("mapper_surprised_flinch", "surprised_flinch".equals(surpReaction.category) && !surpReaction.fallback);
        mapper.reset();
        check("mapper_brighten", "brighten".equals(mapper.map(joy, T0).category));
        mapper.reset();
        check("mapper_tense_hold_anger", "tense_hold".equals(mapper.map(aDisliked, T0).category));
        mapper.reset();
        check("mapper_tense_hold_fear", "tense_hold".equals(mapper.map(fear, T0).category));
        mapper.reset();
        check("mapper_withdraw_hate", "withdraw".equals(mapper.map(hate, T0).category));
        mapper.reset();
        check("mapper_withdraw_shame", "withdraw".equals(mapper.map(shame, T0).category));
        mapper.reset();
        check("mapper_comfort_distress", "comfort".equals(mapper.map(dis, T0).category));
        mapper.reset();
        check("mapper_comfort_disappointment", "comfort".equals(mapper.map(disapp, T0).category));
        mapper.reset();
        check("mapper_tense_hold_fear_confirmed", "tense_hold".equals(mapper.map(fconf, T0).category));
        mapper.reset();
        check("mapper_comfort_foreshadow_fear_confirmed_moderate", "comfort".equals(mapper.map(fFc, T0).category));
        mapper.reset();
        AndroidExpressionMapper.Reaction mildSurpriseMap = mapper.map(surprise, T0);
        check("mapper_mild_surprise_attentive_lean", "attentive_lean".equals(mildSurpriseMap.category));
        mapper.reset();
        check("mapper_relieved_soft", "relieved_soft".equals(mapper.map(relief, T0).category));
        mapper.reset();
        check("mapper_satisfaction_relieved_soft", "relieved_soft".equals(mapper.map(sat, T0).category));
        mapper.reset();
        check("mapper_attentive_lean_hope", "attentive_lean".equals(mapper.map(hope, T0).category));
        mapper.reset();
        check("mapper_attentive_lean_admiration", "attentive_lean".equals(mapper.map(admire, T0).category));
        mapper.reset();
        check("mapper_brighten_pride", "brighten".equals(mapper.map(pride, T0).category));
        mapper.reset();
        check("mapper_brighten_love", "brighten".equals(mapper.map(love, T0).category));
        mapper.reset();
        EmotionReading lowIntensityNoRule = occ(new AppraisalInput().goal(0.85).desire(-0.1).prediction("hit", -0.8, 0.9).evidence(1.0));
        AndroidExpressionMapper.Reaction noRuleReaction = mapper.map(lowIntensityNoRule, T0);
        check("mapper_no_rule_matched_idle", lowIntensityNoRule.confidence >= AndroidExpressionMapper.MIN_CONFIDENCE
                && "idle".equals(noRuleReaction.category) && "no_rule_matched_idle".equals(noRuleReaction.ruleId) && noRuleReaction.fallback);
        mapper.reset();
        EmotionReading lowConf = occ(new AppraisalInput().goal(0.9).desire(0.8).evidence(0.2));
        AndroidExpressionMapper.Reaction fallback = mapper.map(lowConf, T0);
        check("mapper_low_confidence_falls_back_idle", "idle".equals(fallback.category) && fallback.fallback && "low_confidence_or_neutral_fallback".equals(fallback.ruleId)
                && lowConf.confidence < AndroidExpressionMapper.MIN_CONFIDENCE);
        AndroidExpressionMapper.Reaction neutralMap = mapper.map(neutral, T0);
        check("mapper_neutral_falls_back_idle", "idle".equals(neutralMap.category) && neutralMap.fallback);

        AndroidExpressionMapper cooldown = new AndroidExpressionMapper();
        AndroidExpressionMapper.Reaction firstM = cooldown.map(joy, 1_000L);
        AndroidExpressionMapper.Reaction secondM = cooldown.map(joy, 1_500L);
        AndroidExpressionMapper.Reaction thirdM = cooldown.map(joy, 3_100L);
        check("mapper_cooldown_suppresses_repeat", "brighten".equals(firstM.category) && "idle".equals(secondM.category) && secondM.fallback
                && "brighten".equals(thirdM.category) && cooldown.suppressedByCooldown() == 1);
        Map<String, Object> spec = AndroidExpressionMapper.describeMapping();
        Map<?, ?> cats = (Map<?, ?>) spec.get("categories");
        List<?> rules = (List<?>) spec.get("rules");
        Map<?, ?> fb = (Map<?, ?>) spec.get("fallback");
        check("mapper_spec_schema", "engawa.emotion.android_mapping.v1".equals(spec.get("schema")) && Boolean.FALSE.equals(((Map<?, ?>) spec.get("safety")).get("mutates_facts"))
                && Boolean.FALSE.equals(((Map<?, ?>) spec.get("safety")).get("direct_app_edits")) && Boolean.TRUE.equals(spec.get("synthetic_validation_only")));
        check("mapper_spec_categories_and_rules", cats != null && cats.size() == 8 && cats.containsKey("idle") && cats.containsKey("brighten") && cats.containsKey("tense_hold")
                && cats.containsKey("relieved_soft") && cats.containsKey("surprised_flinch") && cats.containsKey("attentive_lean") && cats.containsKey("withdraw") && cats.containsKey("comfort")
                && rules != null && rules.size() == 8 && fb != null && fb.containsKey("condition") && spec.containsKey("tie_break") && spec.containsKey("cooldown_scope")
                && spec.containsKey("android_integration_points_read_only"));

        System.out.println("== EMOTION TESTS passed=" + passed + " failed=" + failed + " ==");
        if (failed > 0) System.exit(1);
    }
}
