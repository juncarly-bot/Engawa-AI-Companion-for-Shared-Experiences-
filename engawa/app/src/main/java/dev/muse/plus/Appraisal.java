package dev.muse.plus;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns an observed story event into Engawa's own feeling, using what Engawa already feels about the
 * people involved. The same scene therefore produces a different kind and strength of emotion
 * depending on the shared history: a betrayal by someone Engawa trusted is a strong disappointment,
 * the same act by a stranger is mild anger. Feelings only feed Mood (Miru dynamics), motion and the
 * prompt; they never change facts or their confidence.
 */
final class Appraisal {
    /** event is a Mood event name; intensity 0..1. */
    record Feeling(String event, String label, double intensity, long target, String targetName, String reason) {
        static final Feeling NONE = new Feeling("", "", 0, 0, "", "");
        boolean present() { return intensity > 0 && !event.isEmpty(); }
        double valence() {
            double sign = switch (event) {
                case "win", "relief", "funny" -> 1;
                case "interesting", "surprise" -> .2;
                default -> -1;
            };
            return Math.max(-1, Math.min(1, sign * (.25 + .7 * intensity)));
        }
        double arousal() {
            return switch (event) {
                case "angry", "surprise" -> .55 + .4 * intensity;
                case "win" -> .45 + .4 * intensity;
                case "disappointed", "sad" -> .2 + .2 * intensity;
                case "relief" -> .25;
                default -> .35 + .3 * intensity;
            };
        }
    }

    static final int LIKE = 0, WARY = 1, TRUST = 2, SYMPATHY = 3, INTEREST = 4, ANGER = 5, DISAPPOINT = 6;
    private static final Pattern ACT = Pattern.compile(
            "([^、。\\s]{1,12}?)が([^、。\\s]{1,12}?)を(裏切|騙|見捨て|攻撃|襲|殴|刺|撃|傷つけ|陥れ|助け|救|守|かば|庇|許|抱きしめ)");
    static final Pattern BETRAY = Pattern.compile("裏切|騙|見捨て|陥れ|嘘をつ|寝返");
    static final Pattern HARM = Pattern.compile("攻撃|襲|殴|刺|撃|傷つけ");
    static final Pattern KIND = Pattern.compile("助け|救|守|かば|庇|抱きしめ|許");
    static final Pattern BAD = Pattern.compile("死|倒れ|負傷|傷つ|負け|敗北|失っ|泣|捕ま|奪われ|追放|危機|ピンチ|追われ|病");
    static final Pattern GOOD = Pattern.compile("勝利|勝っ|助か|再会|成功|救われ|笑顔|和解|優勝|合格|生還|仲直り");
    static final Pattern RECONCILE = Pattern.compile("和解|仲直り|許し|謝っ|謝り");
    static final Pattern DANGER = Pattern.compile("危機|ピンチ|捕ま|追われ|病|迷子|包囲");

    /** Read-only view of Engawa's impressions before this event. */
    interface Feelings { double get(long entity, int dimension); }

    static Feeling appraise(StoryGraph g, String scene, long[] people, List<StoryGraph.Outcome> outcomes, Feelings before,
                            boolean resolvedQuestion, String resolved) {
        Feeling best = Feeling.NONE;
        String text = scene == null ? "" : scene;
        Matcher act = ACT.matcher(text);
        if (act.find()) {
            var agent = g.lookup(act.group(1));
            var patient = g.lookup(act.group(2));
            String verb = act.group(3);
            if (agent != null) {
                double trust = Math.max(0, before.get(agent.id, TRUST) + before.get(agent.id, LIKE));
                double care = patient == null ? 0 : Math.max(0, before.get(patient.id, LIKE) + before.get(patient.id, SYMPATHY));
                if (BETRAY.matcher(verb).find() || HARM.matcher(verb).find()) {
                    if (trust > .25) best = stronger(best, new Feeling("disappointed", "失望", clamp(.35 + .6 * trust + .2 * care), agent.id, agent.label(),
                            "信じていた" + agent.label() + "が" + (patient == null ? "" : patient.label() + "を") + verb + "た"));
                    best = stronger(best, new Feeling("angry", "怒り", clamp(.3 + .45 * care + .3 * before.get(agent.id, ANGER) + .15 * trust),
                            agent.id, agent.label(), agent.label() + "が" + (patient == null ? "" : patient.label() + "を") + verb + "た"));
                } else if (KIND.matcher(verb).find()) {
                    double grudge = Math.max(0, before.get(agent.id, ANGER) + before.get(agent.id, WARY));
                    if (grudge > .3) best = stronger(best, new Feeling("surprise", "驚き", clamp(.35 + .5 * grudge), agent.id, agent.label(),
                            "あの" + agent.label() + "が" + verb + "た"));
                    else best = stronger(best, new Feeling("win", "喜び", clamp(.25 + .5 * care + .3 * Math.max(0, before.get(agent.id, LIKE))),
                            agent.id, agent.label(), agent.label() + "が" + verb + "た"));
                }
            }
        }
        boolean bad = BAD.matcher(text).find(), good = GOOD.matcher(text).find();
        boolean reconciled = RECONCILE.matcher(text).find();
        for (long id : people) {
            var e = g.find(id);
            if (e == null || e.provisional) continue;
            double like = before.get(id, LIKE), anger = before.get(id, ANGER), wary = before.get(id, WARY);
            double care = Math.max(0, like + .5 * before.get(id, SYMPATHY));
            if (bad && care > .15) {
                boolean danger = DANGER.matcher(text).find();
                best = stronger(best, new Feeling(danger ? "worry" : "sad", danger ? "心配" : "悲しみ", clamp(.3 + .7 * care), id, e.label(),
                        e.label() + "が" + (danger ? "危ない" : "つらい目にあった")));
            }
            if (bad && anger + wary > .4) best = stronger(best, new Feeling("win", "痛快", clamp(.2 + .5 * (anger + wary)), id, e.label(),
                    "あの" + e.label() + "に報いがあった"));
            if (good && !reconciled && care > .15) best = stronger(best, new Feeling("win", "喜び", clamp(.3 + .7 * care), id, e.label(), e.label() + "が報われた"));
            if (reconciled && (anger + before.get(id, DISAPPOINT) > .2 || care > .15))
                best = stronger(best, new Feeling("relief", "安堵", clamp(.35 + .4 * care + .3 * (anger + before.get(id, DISAPPOINT))), id, e.label(),
                        e.label() + "とのわだかまりが解けた"));
            if (good && !reconciled && anger + wary > .4) best = stronger(best, new Feeling("angry", "悔しさ", clamp(.2 + .5 * (anger + wary)), id, e.label(), e.label() + "がまた得をした"));
        }
        for (StoryGraph.Outcome o : outcomes) {
            if (o.previous() == null || o.fact() == null) continue;
            if (o.op() != StoryGraph.Op.RETRACT && o.op() != StoryGraph.Op.INVALIDATE) continue;
            double held = Math.min(1, (o.fact().validFrom - o.previous().validFrom) / (double) (3 * StoryGraph.EPISODE));
            double belief = o.previous().confidence / 100.0;
            var subject = g.find(o.fact().subject);
            String who = subject == null ? "" : subject.label();
            best = stronger(best, new Feeling("surprise", "驚き", clamp(.4 + .35 * held + .25 * belief), o.fact().subject, who,
                    who + "の" + o.fact().relation + "が「" + o.previous().value + "」ではなく「" + o.fact().value + "」だった"));
        }
        // Kept below the 0.45 memo threshold: models often mark questions as resolved (tools/eval).
        if (resolvedQuestion) best = stronger(best, new Feeling("relief", "納得", .4, 0, "", "疑問が解けた: " + resolved));
        return best;
    }

    /** Engawa's lasting attitude toward a character, in words for the prompt and the trace. */
    static String stance(StoryGraph.Impression im) {
        double[] v = im.values;
        String best = "";
        double strength = .25;
        String[] names = {"応援している", "警戒している", "信頼している", "気の毒に思っている", "気になっている", "怒っている", "失望している"};
        for (int i = 0; i < Math.min(v.length, names.length); i++) {
            double value = i == TRUST ? v[i] : Math.abs(v[i]);
            if (i == LIKE && v[i] < 0) { if (-v[i] > strength) { strength = -v[i]; best = "好きになれない"; } continue; }
            if (i == TRUST && v[i] < 0) { if (-v[i] > strength) { strength = -v[i]; best = "信用していない"; } continue; }
            if (value > strength) { strength = value; best = names[i]; }
        }
        return best;
    }

    private static Feeling stronger(Feeling a, Feeling b) { return b.intensity > a.intensity ? b : a; }
    private static double clamp(double v) { return Math.max(0, Math.min(1, v)); }
}
