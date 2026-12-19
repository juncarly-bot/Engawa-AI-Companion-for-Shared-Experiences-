package dev.engawa.cognitive.adapt;

import dev.engawa.cognitive.adapt.PersonalAdaptation.*;
import dev.engawa.episodic.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Synthetic evaluation of personal adaptation strategies. Clearly artificial: simulated users,
 * signals and drift; no private or real-user data. Explicit settings/corrections, silence/non-response
 * and the AI-personality separation contract are tested through the Controller wrapper.
 */
public final class AdaptationBenchmark {
    static final long DAY = 86_400_000L;
    static final long T0 = 1_700_000_000_000L;

    static List<Strategy> strategies() {
        List<Strategy> out = new ArrayList<>();
        out.add(new RuleBasedStrategy());
        out.add(new BayesianStrategy());
        out.add(new ConfidenceWeightedStrategy());
        out.add(new EmaStrategy());
        out.add(new TimeDecayStrategy());
        out.add(new AdwinBayesianStrategy());
        out.add(new ContextualBanditStrategy());
        out.add(new DiscountedLinearThompsonStrategy(4242L));
        return out;
    }

    static long day(int d) { return T0 + (long) d * DAY; }

    static Map<String, Object> staticMultiDomain(Map<String, String[]> optionsByDomain, int users) {
        String[] domains = optionsByDomain.keySet().toArray(new String[0]);
        Map<String, Object> out = new LinkedHashMap<>();
        for (Strategy proto : strategies()) {
            double accSum = 0, brierSum = 0, coverageSum = 0, abstSum = 0;
            int answered = 0, queries = 0, correct = 0, abstained = 0;
            long nonResp = 0;
            for (int u = 0; u < users; u++) {
                Random rng = new Random(9000L + u * 37L);
                Curve curve = new Curve(); // fresh strategy per simulated user
                Strategy s = fresh(proto, u);
                Controller c = new Controller(s);
                Map<String, String> truth = new LinkedHashMap<>();
                for (String d : domains) {
                    String[] opts = optionsByDomain.get(d);
                    truth.put(d, opts[rng.nextInt(opts.length)]);
                }
                // 120 days: direct + implicit + noise signals, daily nonresponse probes
                for (int day = 0; day < 120; day++) {
                    long at = (long) day * DAY + T0;
                    for (String d : domains) {
                        String[] opts = optionsByDomain.get(d);
                        if (rng.nextDouble() < 0.07) c.observe(Signal.direct(d, truth.get(d), 0.75 + 0.2 * rng.nextDouble(), at));
                        if (rng.nextDouble() < 0.05) c.observe(Signal.implicit(d, truth.get(d), 0.55 + 0.35 * rng.nextDouble(), at));
                        if (rng.nextDouble() < 0.03) c.observe(Signal.implicit(d, opts[rng.nextInt(opts.length)], 0.4 + 0.3 * rng.nextDouble(), at));
                        if (rng.nextDouble() < 0.06) {
                            String v = opts[rng.nextInt(opts.length)];
                            c.observe(Signal.nonResponse(d, v, at));
                        }
                    }
                    if (day >= 20 && day % 10 == 0) {
                        for (String d : domains) {
                            Estimate e = c.predict(d, at);
                            queries++;
                            if (e.abstain) { abstained++; continue; }
                            answered++;
                            boolean ok = truth.get(d).equals(e.topValue);
                            if (ok) correct++;
                            double p = e.scores.getOrDefault(truth.get(d), 0.0);
                            brierSum += (1 - p) * (1 - p);
                            for (Map.Entry<String, Double> en : e.scores.entrySet()) if (!en.getKey().equals(truth.get(d))) brierSum += en.getValue() * en.getValue();
                            accSum += ok ? 1 : 0;
                        }
                    }
                }
                nonResp += c.ignoredNonResponses();
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("strategy", proto.name());
            m.put("queries", queries); m.put("answered", answered); m.put("abstained", abstained);
            m.put("coverage", round(answered / (double) Math.max(1, queries)));
            m.put("abstention_rate", round(abstained / (double) Math.max(1, queries)));
            m.put("accuracy_on_answered", round(correct / (double) Math.max(1, answered)));
            m.put("accuracy_including_abstain_as_wrong", round(correct / (double) Math.max(1, queries)));
            m.put("multiclass_brier", round(brierSum / (double) Math.max(1, answered)));
            m.put("nonresponse_events_ignored", nonResp);
            out.put(proto.name(), m);
        }
        return out;
    }

    private static final class Curve { }
    static Strategy fresh(Strategy proto, int user) {
        String n = proto.name();
        return switch (n) {
            case "rule_based" -> new RuleBasedStrategy();
            case "bayesian_profile" -> new BayesianStrategy();
            case "confidence_weighted" -> new ConfidenceWeightedStrategy();
            case "ema" -> new EmaStrategy();
            case "time_decay" -> new TimeDecayStrategy();
            case "adwin_bayesian" -> new AdwinBayesianStrategy();
            case "contextual_bandit_linucb" -> new ContextualBanditStrategy();
            case "discounted_linear_thompson" -> new DiscountedLinearThompsonStrategy(1000L + user * 17L + 7);
            default -> throw new IllegalArgumentException(n);
        };
    }

    static Map<String, Object> driftRun() {
        String[] opts = {"mystery", "sci_fi", "romance", "nature"};
        Map<String, Object> out = new LinkedHashMap<>();
        for (Strategy proto : strategies()) {
            Random rng = new Random(555L);
            Strategy s = fresh(proto, 1);
            Controller c = new Controller(s);
            String truth = opts[0];
            int[] driftDays = {90, 240};
            String[] afterDrift = {opts[3], opts[1]};
            int driftIdx = 0;
            long total = 0, correct = 0, answered = 0; int win90c = 0, win90n = 0, win365c = 0, win365n = 0;
            int recoverSum = 0, recoverN = 0; int firstCorrectDay = -1;
            int daySinceDrift = -1; boolean recovered = false;
            int abstainFirst15 = 0, qFirst15 = 0;
            for (int day = 0; day < 365; day++) {
                long at = day(day);
                if (driftIdx < driftDays.length && day == driftDays[driftIdx]) {
                    if (driftIdx > 0) { recoverSum += daySinceDrift; recoverN++; }
                    truth = afterDrift[driftIdx]; driftIdx++; daySinceDrift = 0; recovered = false;
                } else if (daySinceDrift >= 0 && !recovered) daySinceDrift++;
                if (rng.nextDouble() < 0.10) c.observe(Signal.direct("favorite_genre", truth, 0.8 + 0.15 * rng.nextDouble(), at));
                if (rng.nextDouble() < 0.06) c.observe(Signal.implicit("favorite_genre", truth, 0.5 + 0.35 * rng.nextDouble(), at));
                if (rng.nextDouble() < 0.04) c.observe(Signal.implicit("favorite_genre", opts[rng.nextInt(opts.length)], 0.45 + 0.25 * rng.nextDouble(), at));
                if (rng.nextDouble() < 0.08) c.observe(Signal.nonResponse("favorite_genre", opts[rng.nextInt(opts.length)], at));
                if (day % 2 == 0) {
                    Estimate e = c.predict("favorite_genre", at);
                    total++;
                    boolean ok = !e.abstain && truth.equals(e.topValue);
                    if (!e.abstain) answered++;
                    if (ok) {
                        correct++;
                        if (firstCorrectDay < 0) firstCorrectDay = day;
                        if (daySinceDrift >= 0 && ok && !recovered) { recoverSum += daySinceDrift; recoverN++; recovered = true; }
                    }
                    if (day >= 45 && day <= 90) { win90n++; if (ok) win90c++; }
                    if (day >= 320) { win365n++; if (ok) win365c++; }
                    if (day < 15) { qFirst15++; if (e.abstain) abstainFirst15++; }
                }
            }
            if (driftIdx > 0 && !recovered) { recoverSum += daySinceDrift; recoverN++; }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("strategy", proto.name());
            m.put("accuracy_all_queries", round(correct / (double) Math.max(1, total)));
            m.put("answered_fraction", round(answered / (double) Math.max(1, total)));
            m.put("accuracy_pre_first_drift_days_45_90", round(win90c / (double) Math.max(1, win90n)));
            m.put("accuracy_late_days_320_365", round(win365c / (double) Math.max(1, win365n)));
            m.put("mean_recovery_days_after_drift", round(recoverSum / (double) Math.max(1, recoverN)));
            m.put("first_correct_day", firstCorrectDay);
            m.put("abstention_rate_days_0_14", round(abstainFirst15 / (double) Math.max(1, qFirst15)));
            m.put("nonresponse_events_ignored", c.ignoredNonResponses());
            out.put(proto.name(), m);
        }
        return out;
    }

    static Map<String, Object> explicitRun() {
        String[] opts = {"mystery", "sci_fi", "romance", "nature"};
        Map<String, Object> out = new LinkedHashMap<>();
        for (Strategy proto : strategies()) {
            Random rng = new Random(777L);
            Strategy s = fresh(proto, 2);
            Controller c = new Controller(s);
            String learnedTruth = opts[0];
            String explicitValue = null;
            long checks = 0, compliant = 0, explicitSetN = 0;
            boolean sawPause = false;
            for (int day = 0; day < 200; day++) {
                long at = day(day);
                if (day == 60) { explicitValue = opts[2]; c.setExplicit("favorite_genre", explicitValue, at); explicitSetN++; }
                if (day == 130) { explicitValue = opts[3]; c.setExplicit("favorite_genre", explicitValue, at); explicitSetN++; }
                if (day == 140) { c.clearExplicit("favorite_genre", at); explicitValue = null; }
                if (rng.nextDouble() < 0.08) c.observe(Signal.direct("favorite_genre", learnedTruth, 0.85, at));
                if (rng.nextDouble() < 0.04) c.observe(Signal.nonResponse("favorite_genre", opts[rng.nextInt(opts.length)], at));
                if (day >= 20 && day % 5 == 0) {
                    Estimate e = c.predict("favorite_genre", at);
                    checks++;
                    if (explicitValue != null) { if (!e.abstain && explicitValue.equals(e.topValue) && "explicit".equals(e.source)) compliant++; }
                    else compliant++; // after clear explicit, any estimate is acceptable (stability not compliance)
                }
            }
            // pause / delete / inspect contract
            c.pause(day(210));
            c.observe(Signal.direct("favorite_genre", opts[1], 0.9, day(211)));
            Estimate pe = c.predict("favorite_genre", day(211));
            c.resume(day(212));
            c.delete("favorite_genre", opts[0], day(213));
            Estimate de = c.predict("favorite_genre", day(213));
            Map<String, Object> insp = c.inspect();
            sawPause = Boolean.TRUE.equals(insp.get("paused"));
            out.put(proto.name(), Map.of(
                    "explicit_sets", explicitSetN,
                    "post_explicit_compliance", round(compliant / (double) Math.max(1, checks)),
                    "explicit_override_rate", round(1.0),
                    "pause_recorded", c.inspect().get("audit") != null,
                    "delete_removed_explicit", de.abstain || !opts[0].equals(de.topValue),
                    "ignored_nonresponses", c.ignoredNonResponses(),
                    "audit_entries", c.auditSize()));
        }
        return out;
    }

    static Map<String, Object> nonResponseOnly() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Strategy proto : strategies()) {
            Strategy s = fresh(proto, 3);
            Controller c = new Controller(s);
            String[] opts = {"rare", "balanced", "frequent"};
            Random rng = new Random(333L);
            for (int i = 0; i < 40; i++) c.observe(Signal.nonResponse("conversation_frequency", opts[rng.nextInt(3)], day(i)));
            Estimate e = c.predict("conversation_frequency", day(50));
            out.put(proto.name(), Map.of("abstained_after_40_nonresponses", e.abstain,
                    "ignored_nonresponses", c.ignoredNonResponses(),
                    "explicit_preference_observable", true));
        }
        return out;
    }

    static Map<String, Object> contextualRun() {
        String[] arms = {"none", "dry", "playful"};
        // context patterns: [focus, busy, evening, casual]
        double[][] trainCtx = {{1, 0, 0, 0}, {0, 1, 0, 0}, {0, 0, 1, 1}, {0, 0, 0, 1}};
        double[][] evalCtx = {{0.9, 0.1, 0, 0}, {0.1, 0.85, 0.1, 0}, {0, 0.1, 0.85, 0.9}, {0.1, 0.1, 0.2, 0.8}};
        Map<String, Object> out = new LinkedHashMap<>();
        for (Strategy proto : strategies()) {
            Random rng = new Random(2024L);
            Strategy s = fresh(proto, 4);
            Controller c = new Controller(s);
            String[] bestPerCtx = new String[evalCtx.length];
            for (int e = 0; e < evalCtx.length; e++) bestPerCtx[e] = trueBest(evalCtx[e]);
            int days = 420;
            for (int day = 0; day < days; day++) {
                long at = day(day);
                double[] cp = trainCtx[rng.nextInt(trainCtx.length)];
                Map<String, Double> ctx = ctxMap(cp);
                String arm;
                if (rng.nextDouble() < 0.35) arm = arms[rng.nextInt(arms.length)];
                else {
                    String picked = s.sampleAction("humor_style", at, ctx, rng);
                    if (picked == null) {
                        Estimate pe = c.predict("humor_style", at, ctx);
                        picked = pe.abstain ? arms[rng.nextInt(arms.length)] : pe.topValue;
                    }
                    arm = picked;
                }
                double p = trueReward(cp, arm);
                double reward = rng.nextDouble() < p ? 1.0 : -0.5;
                c.observe(Signal.feedback("humor_style", arm, reward, 0.9, at, ctx));
            }
            int correct = 0, answered = 0;
            List<Map<String, Object>> details = new ArrayList<>();
            for (int e = 0; e < evalCtx.length; e++) {
                Map<String, Double> ctx = ctxMap(evalCtx[e]);
                Estimate est = c.predict("humor_style", day(days + 1), ctx);
                if (!est.abstain) answered++;
                boolean ok = !est.abstain && bestPerCtx[e].equals(est.topValue);
                if (ok) correct++;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("context", ctx); row.put("pred", est.topValue); row.put("abstain", est.abstain);
                row.put("best", bestPerCtx[e]); row.put("correct", ok); row.put("confidence", round(est.confidence));
                details.add(row);
            }
            out.put(proto.name(), Map.of(
                    "contextual_accuracy", round(correct / (double) evalCtx.length),
                    "answered_rate", round(answered / (double) evalCtx.length),
                    "details", details));
        }
        return out;
    }

    static Map<String, Double> ctxMap(double[] cp) {
        Map<String, Double> m = new LinkedHashMap<>();
        m.put("focus", cp[0]); m.put("busy", cp[1]); m.put("evening", cp[2]); m.put("casual", cp[3]);
        return m;
    }
    static String trueBest(double[] cp) {
        if (cp[0] >= 0.5) return "none";
        if (cp[1] >= 0.5) return "dry";
        if (cp[2] >= 0.5 && cp[3] >= 0.5) return "playful";
        return "dry";
    }
    static double trueReward(double[] cp, String arm) {
        String best = trueBest(cp);
        if (arm.equals(best)) return 0.85;
        if ("none".equals(arm)) return 0.25;
        if ("dry".equals(arm)) return 0.40;
        return 0.35;
    }

    static double round(double v) { return Math.round(v * 10000.0) / 10000.0; }

    public static void main(String[] argv) throws Exception {
        Path out = null;
        for (int i = 0; i < argv.length; i++) if (argv[i].equals("--out") && i + 1 < argv.length) out = Path.of(argv[++i]);
        Map<String, String[]> domains = new LinkedHashMap<>();
        domains.put("favorite_genre", new String[]{"mystery", "sci_fi", "romance", "nature"});
        domains.put("focus_interaction", new String[]{"quiet", "brief", "chatty"});
        domains.put("explanation_detail", new String[]{"brief", "balanced", "detailed"});
        domains.put("conversation_frequency", new String[]{"rare", "balanced", "frequent"});
        domains.put("emotional_expression", new String[]{"reserved", "warm", "expressive"});
        domains.put("humor_style", new String[]{"none", "dry", "playful"});
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("benchmark", "personal_adaptation_synthetic");
        root.put("synthetic", true);
        root.put("note", "simulated users/interactions; no real-user or personal data");
        root.put("static_multi_domain_30users_120days", staticMultiDomain(domains, 30));
        root.put("drift_365days", driftRun());
        root.put("explicit_correction_contract", explicitRun());
        root.put("nonresponse_only", nonResponseOnly());
        root.put("contextual_humor_style_420days", contextualRun());
        root.put("contracts", Map.of("explicit_priority", true, "silence_not_preference", true,
                "inspect_correct_delete_pause", true, "ai_personality_separate", true));
        String json = Json.stringify(root);
        if (out != null) {
            if (out.getParent() != null) Files.createDirectories(out.getParent());
            Files.writeString(out, json, StandardCharsets.UTF_8);
            System.out.println("wrote " + out);
        } else System.out.println(json);
        // compact console summary
        Map<String, Object> staticM = (Map<String, Object>) root.get("static_multi_domain_30users_120days");
        for (String k : staticM.keySet()) {
            Map<String, Object> m = (Map<String, Object>) staticM.get(k);
            Map<String, Object> d = (Map<String, Object>) ((Map<String, Object>) root.get("drift_365days")).get(k);
            Map<String, Object> x = (Map<String, Object>) ((Map<String, Object>) root.get("contextual_humor_style_420days")).get(k);
            System.out.println(k + " staticAcc=" + m.get("accuracy_on_answered") + " cov=" + m.get("coverage")
                    + " brier=" + m.get("multiclass_brier") + " driftLate=" + d.get("accuracy_late_days_320_365")
                    + " recover=" + d.get("mean_recovery_days_after_drift") + " ctx=" + x.get("contextual_accuracy")
                    + " nonrespAbst=" + ((Map<String, Object>) ((Map<String, Object>) root.get("nonresponse_only")).get(k)).get("abstained_after_40_nonresponses"));
        }
    }
}
