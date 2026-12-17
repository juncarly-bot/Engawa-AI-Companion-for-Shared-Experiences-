package dev.muse.plus;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Iterator;
import org.json.JSONObject;

/**
 * All parameters of the autonomous persona engine (research EngineConfig). Field names keep the research
 * snake_case names so that results/v3_optimized_config.json maps one to one. Defaults are the research
 * defaults; {@link #v3(String)} applies the adopted, optimised v3 values (assets/autonomy/v3_optimized_config.json).
 */
@SuppressWarnings("unused") // read by name through reflection and by the modules
final class AutonomyConfig {
    // M1 perception
    double burst_window_sec = 8.0; int burst_threshold = 2; double dedup_window_sec = 300.0;
    double user_hold_sec = 12.0, dialogue_hold_sec = 4.0, tense_hold_sec = 5.0, attention_decay_per_min = 0.08;
    // M2 thought and speech
    double think_threshold = 0.30, speak_threshold = 0.56, defer_threshold = 0.34, gesture_threshold = 0.42;
    double fatigue_think_damp = 0.35, fatigue_speak_damp = 0.25;
    double w_urge = 0.16, w_memory = 0.14, w_novelty = 0.16, w_timing = 0.16, w_info_gap = 0.10, w_impact = 0.10,
            w_urgency = 0.10, w_coherence = 0.08;
    // M3 emotion
    double affect_new_weight = 0.55, mood_alpha = 0.18, affect_half_life_min = 18.0, mood_half_life_min = 90.0,
            drive_satisfy_ratio = 0.62;
    // M4 opinion
    double user_pressure_weight = 0.08, evidence_weight = 0.72, revision_delta_threshold = 0.38,
            evidence_revision_min_strength = 0.45;
    // M5 interest
    double interest_decay_per_hour = 0.025, interest_boost = 0.18;
    // M7 topic buffer
    double topic_ttl_sec = 900.0, topic_cross_session_ttl_sec = 86400.0 * 3; int max_staged_topics = 12;
    double resurface_quiet_gap_sec = 45.0, resurface_resonance_boost = 0.24;
    // M8 conversation
    double momentum_decay_per_min = 0.12; int max_unanswered_proactive = 2; double base_cooldown_sec = 35.0;
    int utterances_per_10min_cap = 5;
    // M9 action selection
    double anti_repeat_fg_ttl_sec = 420.0, anti_repeat_jaccard_max = 0.60, anti_repeat_bm25_max = 3.2;
    boolean allow_bubble_during_dialogue = false; double study_focus_penalty = 0.18, reading_focus_penalty = 0.08;
    int quiet_hour_start = 23, quiet_hour_end = 7;
    // M10 memory
    double mem_w_recency = 0.8, mem_w_importance = 1.4, mem_w_relevance = 2.6, mem_recency_decay = 0.96,
            reflection_importance_threshold = 26.0; int reflection_min_nodes = 4, recall_top_k = 5;
    // Module switches
    boolean enable_perception_window = true, enable_thought_separation = true, enable_emotion_dynamics = true,
            enable_opinion_module = true, enable_interest_module = true, enable_topic_generation = true,
            enable_topic_buffer = true, enable_conversation_momentum = true, enable_action_gate_chain = true,
            enable_memory_reflection = true, enable_anti_repeat_fg_ttl = true;
    // Model
    String model_fast = "deepseek-flash", model_deep = "deepseek-v4-pro"; boolean use_deep_for_reflection = false;
    String pricing_tier = "off_peak";
    // Perception hygiene (feature/perception-integration): extended outcome rules, dHash >= 20 hard cuts with
    // corroborated soft cuts and visual/audio conflict abstention. Off by default so the 1,676-tick parity fixture
    // stays bit-identical; AutonomyHost enables it for the Android app after loading v3_optimized_config.json.
    boolean perception_hygiene = false;
    // v2 parameters
    int novelty_window_ticks = 6; double predictive_surprise_weight = 0.22, hud_oscillation_damp = 0.16;
    boolean enable_injection_defense = true; double incubation_boost = 0.14, local_llm_salience_min = 0.42;
    boolean enable_api_suppression_gate = true; double circadian_amplitude = 0.09, homeostasis_rate_per_hr = 0.12,
            bayesian_prior_precision = 1.6, rumor_reliability = 0.20, evidence_dup_decay = 0.15, ebbinghaus_alpha = 0.08,
            ebbinghaus_beta = 0.42, satiation_gain = 0.26, satiation_half_life_hr = 6.0, semantic_assoc_min_sim = 0.34,
            m5_m6_synergy_weight = 0.24, avoid_directive_cooldown_sec = 90.0, semantic_ban_sim_max = 0.70,
            reunion_gap_sec = 86400.0 * 3; int topic_fatigue_turns = 4; double anti_repeat_semantic_max = 0.82,
            outcome_cooldown_sec = 12.0, micro_gesture_cooldown_sec = 6.0, mem_w_semantic = 1.8,
            mem_min_admission_importance = 0.22, mem_dup_merge_sim = 0.86; boolean reflection_on_session_end = true;
    double reflection_min_interval_sec = 600.0;

    /** Applies research JSON values by name; unknown keys are rejected so that a typo cannot pass silently. */
    static AutonomyConfig fromJson(JSONObject json) {
        AutonomyConfig c = new AutonomyConfig();
        try {
            for (Iterator<String> it = json.keys(); it.hasNext(); ) {
                String key = it.next();
                Field f = AutonomyConfig.class.getDeclaredField(key);
                if (Modifier.isStatic(f.getModifiers())) throw new IllegalArgumentException(key);
                Class<?> t = f.getType();
                if (t == double.class) f.setDouble(c, json.getDouble(key));
                else if (t == int.class) f.setInt(c, json.getInt(key));
                else if (t == boolean.class) f.setBoolean(c, json.getBoolean(key));
                else f.set(c, json.getString(key));
            }
        } catch (NoSuchFieldException unknown) {
            throw new IllegalArgumentException("unknown parameter " + unknown.getMessage());
        } catch (IllegalAccessException | org.json.JSONException bad) {
            throw new IllegalArgumentException(bad);
        }
        return c;
    }

    static AutonomyConfig v3(String json) {
        try { return fromJson(new JSONObject(json)); }
        catch (org.json.JSONException bad) { throw new IllegalArgumentException(bad); }
    }
}
