package dev.engawa.cognitive.emotion;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Android connection SPEC (research only; Android is NOT modified and nothing here is wired into
 * the app). Maps an OCC {@link EmotionReading} (emotion intensities + valence/arousal/confidence)
 * to one of eight body-reaction / animation categories with explicit thresholds, strict
 * precedence, per-category cooldowns and a safe low-confidence fallback.
 *
 * <p>The mapping is intentionally conservative: feelings may shape expression/motion, but they
 * never write facts or confidences. In Android the mapper would sit between an appraisal reading
 * and the existing {@code Mood.event(...)} / {@code EmotionContinuity} / {@code MiruEmotionDynamics}
 * inputs, behind a feature flag and with the legacy path as fallback.</p>
 */
public final class AndroidExpressionMapper {
    public static final String SCHEMA = "engawa.emotion.android_mapping.v1";
    public static final double MIN_CONFIDENCE = 0.35;
    public static final double MIN_INTENSITY = 0.12;

    public static final String IDLE = "idle";
    public static final String BRIGHTEN = "brighten";
    public static final String TENSE_HOLD = "tense_hold";
    public static final String RELIEVED_SOFT = "relieved_soft";
    public static final String SURPRISED_FLINCH = "surprised_flinch";
    public static final String ATTENTIVE_LEAN = "attentive_lean";
    public static final String WITHDRAW = "withdraw";
    public static final String COMFORT = "comfort";

    /** Result of mapping one reading. */
    public static final class Reaction {
        public final String category;
        public final String ruleId;
        public final boolean fallback;
        public final double confidence;
        public final String dominant;
        public final double cooldownMs;
        public final String androidCue;
        public final String continuityExpression;
        public final long at;

        Reaction(String category, String ruleId, boolean fallback, double confidence, String dominant,
                 double cooldownMs, String androidCue, String continuityExpression, long at) {
            this.category = category; this.ruleId = ruleId; this.fallback = fallback; this.confidence = confidence;
            this.dominant = dominant; this.cooldownMs = cooldownMs; this.androidCue = androidCue;
            this.continuityExpression = continuityExpression; this.at = at;
        }

        public Map<String, Object> toJson() {
            LinkedHashMap<String, Object> m = new LinkedHashMap<>();
            m.put("category", category); m.put("rule_id", ruleId); m.put("fallback", fallback);
            m.put("confidence", confidence); m.put("dominant", dominant); m.put("cooldown_ms", cooldownMs);
            m.put("android_cue", androidCue); m.put("continuity_expression", continuityExpression); m.put("at", at);
            return m;
        }
    }

    /** One precedence rule: predicate and machine-readable condition share the same definition site. */
    public record Rule(int order, String id, String category, double cooldownMs, Map<String, Object> condition, Predicate<EmotionReading> predicate) {}

    private static final List<Rule> RULES = buildRules();
    private static final Map<String, Map<String, Object>> CATEGORIES = buildCategories();

    private final Map<String, Long> cooldownUntil = new LinkedHashMap<>();
    private String lastCategory = IDLE;
    private long lastAcceptedAt = Long.MIN_VALUE;
    private int suppressedByCooldown = 0;

    // ------------------------------------------------------------------ rules (single source of truth)

    private static LinkedHashMap<String, Object> cond(Object... kv) {
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    private static List<Rule> buildRules() {
        List<Rule> r = new ArrayList<>();
        r.add(new Rule(1, "surprised_flinch_high_surprise", SURPRISED_FLINCH, 1800,
                cond("any", List.of(cond("all", List.of(cond("surprise", ">= 0.50"), cond("arousal", ">= 0.28"))),
                        cond("dominant == surprise AND intensity >= 0.40", true))),
                e -> (e.emotion(EmotionReading.SURPRISE) >= 0.50 && e.arousal >= 0.28)
                        || ("surprise".equals(e.dominant) && e.intensity >= 0.40)));
        r.add(new Rule(2, "withdraw_hate_shame_or_reproach", WITHDRAW, 5000,
                cond("any", List.of(cond("hate", ">= 0.40"), cond("shame", ">= 0.40"),
                        cond("dominant_in", List.of("hate", "shame", "reproach"), "AND intensity >= 0.35"))),
                e -> e.emotion(EmotionReading.HATE) >= 0.40 || e.emotion(EmotionReading.SHAME) >= 0.40
                        || (("hate".equals(e.dominant) || "shame".equals(e.dominant) || "reproach".equals(e.dominant)) && e.intensity >= 0.35)));
        r.add(new Rule(3, "tense_hold_fear_anger_or_fear_confirmed", TENSE_HOLD, 3000,
                cond("any", List.of(cond("fear", ">= 0.35"), cond("anger", ">= 0.40"),
                        cond("dominant_in", List.of("anger", "fear")),
                        cond("dominant == fear_confirmed AND intensity >= 0.45", true))),
                e -> e.emotion(EmotionReading.FEAR) >= 0.35 || e.emotion(EmotionReading.ANGER) >= 0.40
                        || "anger".equals(e.dominant) || "fear".equals(e.dominant)
                        || ("fear_confirmed".equals(e.dominant) && e.intensity >= 0.45)));
        r.add(new Rule(4, "comfort_distress_disappointment_fear_confirmed", COMFORT, 4000,
                cond("all", List.of(cond("dominant_in", List.of("distress", "disappointment", "fear_confirmed")), cond("intensity", ">= 0.30"))),
                e -> ("distress".equals(e.dominant) || "disappointment".equals(e.dominant) || "fear_confirmed".equals(e.dominant)) && e.intensity >= 0.30));
        r.add(new Rule(5, "relieved_soft_relief_or_satisfaction", RELIEVED_SOFT, 2500,
                cond("all", List.of(cond("any", List.of(cond("relief", ">= 0.30"), cond("dominant", "== satisfaction"))), cond("valence", ">= 0.10"))),
                e -> (e.emotion(EmotionReading.RELIEF) >= 0.30 || "satisfaction".equals(e.dominant)) && e.valence >= 0.10));
        r.add(new Rule(6, "attentive_lean_hope_admiration_or_mild_surprise", ATTENTIVE_LEAN, 2000,
                cond("any", List.of(cond("hope", ">= 0.30"), cond("admiration", ">= 0.35"),
                        cond("dominant == surprise AND intensity < 0.45", true))),
                e -> e.emotion(EmotionReading.HOPE) >= 0.30 || e.emotion(EmotionReading.ADMIRATION) >= 0.35
                        || ("surprise".equals(e.dominant) && e.intensity < 0.45)));
        r.add(new Rule(7, "brighten_positive_emotion", BRIGHTEN, 2000,
                cond("any", List.of(cond("dominant_in", List.of("joy", "love", "pride", "gratitude", "admiration", "satisfaction", "hope"), "AND intensity >= 0.25 AND valence > 0.15"),
                        cond("joy", ">= 0.25"))),
                e -> ((List.of("joy", "love", "pride", "gratitude", "admiration", "satisfaction", "hope").contains(e.dominant))
                        && e.intensity >= 0.25 && e.valence > 0.15) || e.emotion(EmotionReading.JOY) >= 0.25));
        r.add(new Rule(8, "withdraw_negative_high_arousal_safety_net", WITHDRAW, 5000,
                cond("all", List.of(cond("valence", "<= -0.25"), cond("arousal", ">= 0.45"), cond("intensity", ">= 0.30"))),
                e -> e.valence <= -0.25 && e.arousal >= 0.45 && e.intensity >= 0.30));
        return List.copyOf(r);
    }

    private static Map<String, Map<String, Object>> buildCategories() {
        LinkedHashMap<String, Map<String, Object>> m = new LinkedHashMap<>();
        m.put(IDLE, cond("body_reaction", "resting posture, natural blink, no added gesture",
                "animation", "idle_loop", "android_mood_cue", "(none)", "android_continuity_expression", "idle",
                "min_hold_ms", 0));
        m.put(BRIGHTEN, cond("body_reaction", "chest lifts, eyes brighten, small smile, light bounce",
                "animation", "brighten_bounce", "android_mood_cue", "win / funny", "android_continuity_expression", "happy",
                "min_hold_ms", 1200));
        m.put(TENSE_HOLD, cond("body_reaction", "shoulders raise, posture freezes, guarded micro-pause before reply",
                "animation", "tense_hold_still", "android_mood_cue", "worry / angry", "android_continuity_expression", "worry",
                "min_hold_ms", 1500));
        m.put(RELIEVED_SOFT, cond("body_reaction", "exhale, shoulders drop, slow blink, softened smile",
                "animation", "relieved_exhale", "android_mood_cue", "relief", "android_continuity_expression", "relaxed",
                "min_hold_ms", 1400));
        m.put(SURPRISED_FLINCH, cond("body_reaction", "brief backward flinch, widened eyes, short freeze then re-orient",
                "animation", "surprised_flinch", "android_mood_cue", "surprise", "android_continuity_expression", "surprise",
                "min_hold_ms", 900));
        m.put(ATTENTIVE_LEAN, cond("body_reaction", "lean forward, head tilt, steady gaze, slower breathing",
                "animation", "attentive_lean_in", "android_mood_cue", "interesting", "android_continuity_expression", "think",
                "min_hold_ms", 1200));
        m.put(WITHDRAW, cond("body_reaction", "turn shoulders away, lower gaze, close posture, shorter reply",
                "animation", "withdraw_turn", "android_mood_cue", "sad / disappointed (or none)", "android_continuity_expression", "sad",
                "min_hold_ms", 1800));
        m.put(COMFORT, cond("body_reaction", "gentle self-soothing posture, soft gaze, slower breathing, warm low tone",
                "animation", "comfort_soften", "android_mood_cue", "moved / relief (soft)", "android_continuity_expression", "relaxed",
                "min_hold_ms", 1600));
        return java.util.Collections.unmodifiableMap(m);
    }

    // ------------------------------------------------------------------ mapping

    /**
     * Maps one reading at virtual time {@code now}. Rules are evaluated in strict order; a rule
     * whose category is still cooling down is suppressed and evaluation falls through to the next
     * rule. Low confidence / neutral / low intensity goes straight to idle (safe fallback).
     */
    public Reaction map(EmotionReading reading, long now) {
        if (reading == null || reading.neutral || reading.intensity < MIN_INTENSITY || reading.confidence < MIN_CONFIDENCE) {
            return accept(IDLE, "low_confidence_or_neutral_fallback", true, reading, now, 0);
        }
        for (Rule rule : RULES) {
            if (!rule.predicate().test(reading)) continue;
            long until = cooldownUntil.getOrDefault(rule.category(), Long.MIN_VALUE);
            if (now < until) { suppressedByCooldown++; continue; }
            return accept(rule.category(), rule.id(), false, reading, now, rule.cooldownMs());
        }
        return accept(IDLE, "no_rule_matched_idle", true, reading, now, 0);
    }

    private Reaction accept(String category, String ruleId, boolean fallback, EmotionReading reading, long now, double cooldownMs) {
        Map<String, Object> cat = CATEGORIES.get(category);
        if (!IDLE.equals(category)) cooldownUntil.put(category, now + (long) cooldownMs);
        lastCategory = category; lastAcceptedAt = now;
        return new Reaction(category, ruleId, fallback, reading == null ? 0.0 : reading.confidence,
                reading == null ? "none" : reading.dominant, cooldownMs,
                String.valueOf(cat.get("android_mood_cue")), String.valueOf(cat.get("android_continuity_expression")), now);
    }

    public String lastCategory() { return lastCategory; }
    public long lastAcceptedAt() { return lastAcceptedAt; }
    public int suppressedByCooldown() { return suppressedByCooldown; }
    public void reset() { cooldownUntil.clear(); lastCategory = IDLE; lastAcceptedAt = Long.MIN_VALUE; suppressedByCooldown = 0; }

    // ------------------------------------------------------------------ machine-readable spec

    /** Full mapping spec written to {@code results/emotion/android_mapping.json}. */
    public static Map<String, Object> describeMapping() {
        LinkedHashMap<String, Object> root = new LinkedHashMap<>();
        root.put("schema", SCHEMA);
        root.put("status", "research_spec_only_not_wired_into_android");
        root.put("synthetic_validation_only", true);
        root.put("note", "Android app is NOT modified. Mapping is a portability specification between the lab OCC reading and the existing Android expression inputs (Mood.event, EmotionContinuity, MiruEmotionDynamics).");
        root.put("inputs", cond(
                "emotion_intensities", "17 OCC intensities 0..1 from EmotionReading.emotions",
                "valence", "-1..+1 core affect valence",
                "arousal", "0..1 core affect arousal",
                "confidence", "0..1 reading confidence (evidence x margin x intensity)",
                "intensity", "0..1 max emotion intensity",
                "dominant", "emotion name or neutral"));
        root.put("fallback", cond(
                "condition", "reading == null OR neutral == true OR confidence < " + MIN_CONFIDENCE + " OR intensity < " + MIN_INTENSITY,
                "category", IDLE,
                "rule_id", "low_confidence_or_neutral_fallback",
                "secondary_fallback", "no_rule_matched_idle -> idle",
                "rationale", "never animate a strong reaction from a weak or ambiguous reading; facts and confidences are untouched"));
        root.put("tie_break", "strict lowest order number wins; if its category is cooling down the rule is suppressed and evaluation falls through to the next matching rule; otherwise idle");
        root.put("cooldown_scope", "per_category cooldown_until[category] = now + cooldown_ms; suppressed attempts increment suppressed_by_cooldown");
        root.put("categories", CATEGORIES);
        List<Map<String, Object>> rules = new ArrayList<>();
        for (Rule r : RULES) {
            LinkedHashMap<String, Object> m = new LinkedHashMap<>();
            m.put("order", r.order()); m.put("id", r.id()); m.put("category", r.category());
            m.put("cooldown_ms", r.cooldownMs()); m.put("when", r.condition());
            rules.add(m);
        }
        root.put("rules", rules);
        root.put("android_integration_points_read_only", cond(
                "MiruEmotionDynamics", "engawa/app/src/main/java/dev/muse/plus/MiruEmotionDynamics.java — existing valence/arousal EMA state; legacy path stays default",
                "Appraisal", "engawa/app/src/main/java/dev/muse/plus/Appraisal.java — existing edge-cue Feeling extraction; OCC reading can run alongside in shadow mode",
                "EmotionContinuity", "engawa/app/src/main/java/dev/muse/plus/EmotionContinuity.java — existing 10-dimension continuity and expression(); mapping suggests continuity_expression per category",
                "Mood", "engawa/app/src/main/java/dev/muse/plus/Mood.java — Mood.event(event, valence, arousal, intensity) call site; android_mood_cue lists candidate event names",
                "suggested_shadow_mode", "log mapped category vs legacy expression for offline comparison before enabling any animation"));
        root.put("safety", cond(
                "mutates_facts", false,
                "mutates_confidences", false,
                "direct_app_edits", false,
                "requires_feature_flag", true,
                "low_confidence_behavior", "idle fallback",
                "uses_only_observed_events", true));
        return root;
    }
}
