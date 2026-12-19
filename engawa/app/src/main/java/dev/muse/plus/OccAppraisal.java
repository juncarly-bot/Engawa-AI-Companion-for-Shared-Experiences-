package dev.muse.plus;

import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Phase 13 opt-in OCC/Appraisal research model (Priority 3). It turns appraisal variables of an
 * observed event into Engawa's own emotion reading. It never edits facts, confidence or beliefs.
 * The model is only used behind {@code cognitiveCompanion} (default off); existing
 * {@link Appraisal} and {@link Mood} remain authoritative when the flag is off.
 */
final class OccAppraisal {
    static final String[] EMOTIONS = {"joy", "distress", "hope", "fear", "satisfaction",
            "disappointment", "relief", "fear_confirmed", "gratitude", "anger", "pride", "shame",
            "admiration", "reproach", "love", "hate", "surprise"};
    static final long HALF_LIFE_MS = 45L * 60000L;

    static final class Input {
        String evidenceId = "", person = "", text = "";
        double desirability = 0;      // actual outcome valence -1..1
        double expected = 0;          // expected outcome valence -1..1
        double certainty = .6;        // expectation certainty 0..1
        double agency = -.5;          // +1 self, -1 other person, 0 circumstance
        double personEvaluation = 0;  // -1..1 how Engawa feels about the agent
        double sharedHistory = 0;     // -1..1 shared-history valence with the person
        double norm = 0;              // -1..1 social norm compatibility
        double intensity = 1;
        boolean foreshadowPayoff, foreshadowSetup, predictionHit, predictionMiss, correction, surprise;

        Input evidence(String id) { evidenceId = id == null ? "" : id; return this; }
        Input person(String name) { person = name == null ? "" : name; return this; }
        Input text(String s) { text = s == null ? "" : s; return this; }
        Input actual(double v) { desirability = clamp(v); return this; }
        Input expected(double v) { expected = clamp(v); return this; }
        Input agency(double v) { agency = clamp(v); return this; }
        Input personEval(double v) { personEvaluation = clamp(v); return this; }
        Input history(double v) { sharedHistory = clamp(v); return this; }
        Input norm(double v) { norm = clamp(v); return this; }
        Input intensity(double v) { intensity = Math.max(0, Math.min(1.5, v)); return this; }
        Input certainty(double v) { certainty = clamp(v); return this; }
        Input payoff() { foreshadowPayoff = true; return this; }
        Input setup() { foreshadowSetup = true; return this; }
        Input hit() { predictionHit = true; return this; }
        Input miss() { predictionMiss = true; return this; }
        Input correction() { correction = true; return this; }
        Input surprised() { surprise = true; return this; }
    }

    /** One OCC reading. Fields are immutable copies; intensity decays by {@link #decayed(long, long)}. */
    static final class Reading {
        final String evidenceId, dominant, person;
        final Map<String, Double> emotions;
        final double intensity, valence, arousal, confidence, expectationGap, surprise;
        final boolean foreshadowPayoff, predictionHit, predictionMiss, correction;
        final long at;

        Reading(String evidenceId, String dominant, String person, Map<String, Double> emotions,
                double intensity, double valence, double arousal, double confidence, double expectationGap,
                double surprise, boolean payoff, boolean hit, boolean miss, boolean correction, long at) {
            this.evidenceId = evidenceId; this.dominant = dominant; this.person = person;
            this.emotions = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(emotions));
            this.intensity = intensity; this.valence = valence; this.arousal = arousal;
            this.confidence = confidence; this.expectationGap = expectationGap; this.surprise = surprise;
            this.foreshadowPayoff = payoff; this.predictionHit = hit; this.predictionMiss = miss;
            this.correction = correction; this.at = at;
        }

        double emotion(String name) { return emotions.getOrDefault(name, 0.0); }

        Reading decayed(long now, long halfLifeMs) {
            long elapsed = Math.max(0, now - at);
            if (elapsed == 0 || halfLifeMs <= 0) return this;
            double f = Math.pow(.5, elapsed / (double) halfLifeMs);
            Map<String, Double> scaled = new LinkedHashMap<>();
            for (var e : emotions.entrySet()) scaled.put(e.getKey(), round(e.getValue() * f));
            String dom = dominant; double top = 0;
            for (var e : scaled.entrySet()) if (e.getValue() > top) { top = e.getValue(); dom = e.getKey(); }
            return new Reading(evidenceId, top < .08 ? "neutral" : dom, person, scaled, round(top),
                    round(valence * f), round(.2 + (arousal - .2) * f), round(confidence), expectationGap,
                    round(surprise * f), foreshadowPayoff, predictionHit, predictionMiss, correction, now);
        }

        /** Maps the reading to an existing Mood/Appraisal.Feeling event only (never a fact). */
        Appraisal.Feeling feeling() {
            if (intensity < .10 || "neutral".equals(dominant)) return Appraisal.Feeling.NONE;
            String ev, label;
            switch (dominant) {
                case "joy", "satisfaction", "pride", "gratitude", "love", "admiration", "hope" -> { ev = "win"; label = "喜び"; }
                case "relief" -> { ev = "relief"; label = "安堵"; }
                case "surprise" -> { ev = "surprise"; label = "驚き"; }
                case "disappointment", "sadness" -> { ev = "disappointed"; label = "失望"; }
                case "distress", "fear", "fear_confirmed", "shame" -> { ev = intensity >= .55 ? "sad" : "worry"; label = intensity >= .55 ? "悲しみ" : "不安"; }
                case "anger", "reproach", "hate" -> { ev = "angry"; label = "怒り"; }
                default -> { ev = "win"; label = "喜び"; }
            }
            if (foreshadowPayoff && "disappointed".equals(ev)) { ev = "relief"; label = "伏線回収の安堵"; }
            if (predictionMiss) { ev = "surprise"; label = "予想外"; }
            if (correction && valence >= 0) { ev = "relief"; label = "訂正の安堵"; }
            String reason = person.isBlank() ? label : label + " (" + person + ")";
            return new Appraisal.Feeling(ev, label, Math.max(.12, Math.min(.98, intensity)), 0L, person, reason);
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("evidence_id", evidenceId); o.put("dominant", dominant); o.put("intensity", intensity);
                o.put("valence", valence); o.put("arousal", arousal); o.put("confidence", confidence);
                o.put("expectation_gap", expectationGap); o.put("surprise", surprise);
                JSONObject em = new JSONObject();
                for (var e : emotions.entrySet()) em.put(e.getKey(), e.getValue());
                o.put("occ", em); o.put("foreshadow_payoff", foreshadowPayoff);
                o.put("prediction_hit", predictionHit); o.put("prediction_miss", predictionMiss);
                o.put("correction", correction); o.put("at", at);
            } catch (Exception ignored) {}
            return o;
        }
    }

    private Reading current = new Reading("", "neutral", "", Map.of(), 0, 0, .2, 0, 0, 0,
            false, false, false, false, 0);
    private Reading previous;

    Reading current(long now) {
        current = current.decayed(now, HALF_LIFE_MS);
        return current;
    }

    /** Read-only decayed view (does not mutate state; used by shadow telemetry/features). */
    Reading peek(long now) { return current.decayed(now, HALF_LIFE_MS); }

    Reading previous() { return previous; }

    Reading appraise(Input in, long now) {
        if (in == null) return current(now);
        double actual = clamp(in.desirability), exp = clamp(in.expected), cert = clamp(in.certainty);
        double pos = Math.max(0, actual), neg = Math.max(0, -actual), i = Math.max(.05, in.intensity);
        double gap = actual - exp;
        double surprise = clamp(Math.abs(gap) * (0.55 + 0.45 * cert) + (in.surprise ? .35 : 0));
        double trust = Math.max(0, in.personEvaluation), dislike = Math.max(0, -in.personEvaluation);
        double histPos = Math.max(0, in.sharedHistory), histNeg = Math.max(0, -in.sharedHistory);
        double other = Math.max(0, -in.agency), self = Math.max(0, in.agency);
        Map<String, Double> e = new LinkedHashMap<>();
        for (String name : EMOTIONS) e.put(name, 0.0);
        e.put("joy", pos * (.55 + .35 * Math.max(0, exp)) * i);
        e.put("distress", neg * (.55 + .35 * Math.max(0, -exp)) * i);
        e.put("hope", Math.max(0, exp) * pos * .35 * i);
        e.put("fear", Math.max(0, -exp) * .35 * i);
        e.put("satisfaction", pos * Math.max(0, exp) * (1 - .35 * Math.abs(gap)) * i);
        e.put("disappointment", neg * Math.max(0, exp) * (0.75 + .35 * Math.max(0, gap)) * (1 + .35 * trust) * i);
        e.put("relief", Math.max(0, actual) * Math.max(0, -exp) * (.55 + .45 * cert) * i);
        e.put("fear_confirmed", neg * Math.max(0, -exp) * (.55 + .45 * cert) * i);
        e.put("gratitude", pos * other * (.55 + .35 * trust + .25 * histPos) * (1 + .25 * Math.max(0, in.norm)) * i);
        e.put("anger", neg * other * (.45 + .55 * dislike + .20 * histNeg) * (1 + .25 * Math.max(0, -in.norm)) * i);
        e.put("pride", pos * self * (.6 + .35 * Math.max(0, in.norm)) * i);
        e.put("shame", neg * self * (.6 + .35 * Math.max(0, -in.norm)) * i);
        e.put("admiration", pos * other * (.45 * Math.max(0, in.norm) + .2 * trust) * i);
        e.put("reproach", neg * other * (.45 * Math.max(0, -in.norm) + .2 * dislike) * i);
        e.put("love", Math.max(0, trust) * (.25 + .45 * histPos) * (pos + .2) * i);
        e.put("hate", Math.max(0, dislike) * (.25 + .45 * histNeg) * (neg + .2) * i);
        // Surprise is a metacognitive amplifier, not a substitute for outcome emotions (OCC).
        e.put("surprise", surprise * (.30 + .10 * Math.max(0, Math.abs(actual) + Math.abs(exp)) / 2) * i);
        if (in.foreshadowPayoff) {
            add(e, "relief", .30 * i); add(e, "surprise", .22 * i);
            add(e, "joy", actual >= 0 ? .18 * i : .04 * i); add(e, "satisfaction", .12 * i);
            if (actual < 0) add(e, "distress", .22 * i);
        }
        if (in.predictionHit) { add(e, "satisfaction", .28 * i); add(e, "relief", .16 * i); add(e, "joy", .12 * i); }
        if (in.predictionMiss) { add(e, "surprise", .32 * i); add(e, "disappointment", .24 * i); add(e, "distress", .10 * i); }
        if (in.correction) {
            add(e, "surprise", .18 * i);
            if (actual >= 0) { add(e, "relief", .24 * i); add(e, "joy", .10 * i); }
            else { add(e, "distress", .16 * i); add(e, "disappointment", .12 * i); }
        }
        String dom = "neutral"; double top = 0;
        double vPos = 0, vNeg = 0;
        for (var en : e.entrySet()) {
            double val = round(Math.max(0, Math.min(1.25, en.getValue())));
            en.setValue(val);
            if (val > top) { top = val; dom = en.getKey(); }
            if (isPositive(en.getKey())) vPos += val; else vNeg += val;
        }
        if (top < .08) dom = "neutral";
        double valence = clamp(pos - neg + .2 * (vPos - vNeg) / Math.max(1, vPos + vNeg) + .08 * trust * Math.signum(actual));
        double arousal = clamp(.2 + .52 * top + .30 * surprise + .12 * Math.max(Math.abs(in.personEvaluation), Math.abs(in.sharedHistory)));
        double confidence = clamp(.35 + .55 * top + .10 * Math.abs(in.agency));
        previous = current;
        current = new Reading(in.evidenceId, top < .08 ? "neutral" : dom, in.person, e, round(top), round(valence),
                round(arousal), round(confidence), round(gap), round(surprise), in.foreshadowPayoff,
                in.predictionHit, in.predictionMiss, in.correction, now);
        return current;
    }

    /** Applies an existing world highlight to the OCC model (so Phase 11/12 reactions gain a feeling). */
    Reading appraiseWorldHighlight(String type, String target, String summary, double priority, long now) {
        Input in = new Input().evidence("highlight:" + (target == null ? "" : target)).text(summary);
        in.intensity = Math.max(.35, Math.min(.95, priority));
        switch (type == null ? "" : type) {
            case "prediction_hit" -> { in.actual(.55); in.expected(.35); in.hit(); }
            case "prediction_miss" -> { in.actual(-.5); in.expected(.35); in.miss(); }
            case "foreshadow_payoff", "issue_resolved" -> { in.actual(.35); in.expected(.55); in.payoff(); }
            case "belief_revised" -> { in.actual(.35); in.expected(-.15); in.correction(); }
            case "contradiction" -> { in.actual(-.25); in.expected(.15); in.personEval(-.2); in.surprised(); }
            case "evidence_retracted" -> { in.actual(.30); in.expected(.05); in.correction(); }
            default -> { in.actual(0); in.expected(0); in.intensity = .4; }
        }
        return appraise(in, now);
    }

    private static boolean isPositive(String name) {
        return switch (name) {
            case "joy", "hope", "satisfaction", "relief", "gratitude", "pride", "admiration", "love" -> true;
            default -> false;
        };
    }
    private static void add(Map<String, Double> m, String k, double v) { m.put(k, m.getOrDefault(k, 0.0) + v); }
    static double clamp(double v) { return !Double.isFinite(v) ? 0 : Math.max(-1, Math.min(1, v)); }
    private static double round(double v) { return Math.round(v * 10000.0) / 10000.0; }
    private static String clip(String s, int max) { return s == null ? "" : s.length() <= max ? s : s.substring(0, max); }
}
