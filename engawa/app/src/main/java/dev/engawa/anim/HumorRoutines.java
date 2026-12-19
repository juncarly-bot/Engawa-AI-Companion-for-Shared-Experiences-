package dev.engawa.anim;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Phase D non-verbal humor / tsukkomi routines. Every routine is a reusable timed sequence with
 * pre / during / post phases relative to an imagined utterance, built solely from additive offsets on the
 * existing 8-channel rig (no new art assets). {@link Step#style()} may be null for pure posture offsets.
 * The {@code needsNewArt} note records which stronger gestures would require new original artwork.
 */
public final class HumorRoutines {
    public record Step(double t0, double t1, String style, double stylePower, double amplitude,
                       double sway, double bob, double tilt, double turn, double nod, double ear,
                       double gazeX, double gazeY, double browLift, double browAngle) {}

    public record Routine(String id, String label, double pre, double during, double post,
                          String styleNote, String needsNewArt, List<Step> steps) {
        public double total() { return pre + during + post; }
    }

    public static final Map<String, Routine> ROUTINES;
    static {
        Map<String, Routine> m = new LinkedHashMap<>();
        m.put("side_glance_pause", new Routine("side_glance_pause", "一瞬の沈黙からの横目", 0.45, 0.65, 0.55,
                "existing face/eyes/gaze/brow/ear/body only",
                "手を腰に当てる/人差し指を立てる等の腕ポーズや「…」吹き出しは新規原画が必要",
                List.of(
                        st(0.00, 0.34, "idle", 0.35, 0.45, 0, 0, 0, 0, 0, 0, 0, 0, -0.2, 0),
                        st(0.28, 1.08, "smug", 0.55, 1, 0, 0, 2.6, 1.2, 0, 0.25, -4.8, 0.4, 1.8, 0.8),
                        st(1.00, 1.65, "relaxed", 0.35, 1, 0, 0, 0.8, 0, 0, 0, -1.8, 0, 0.5, 0))));
        m.put("exasperated_shake", new Routine("exasperated_shake", "呆れた顔と小さな首振り", 0.20, 0.95, 0.75,
                "pout + head-shake oscillation + brow", "肩をすくめる/ため息マークは新規原画が必要",
                List.of(
                        st(0.12, 1.32, "pout", 0.85, 1, 0, 0, -2.0, 0, 0, -0.25, 0, 0, -0.5, 0.7),
                        st(0.16, 0.50, null, 0.6, 1, 0, 0, 0, -3.5, -0.4, 0, 0, 0, 0, 0),
                        st(0.40, 0.75, null, 0.6, 1, 0, 0, 0, 3.5, 0.3, 0, 0, 0, 0, 0),
                        st(0.65, 1.08, null, 0.6, 1, 0, 0, 0, -2.5, 0, 0, 0, 0, 0, 0),
                        st(1.00, 1.72, "relaxed", 0.35, 1, 0, 0, -0.8, 0, 0, 0, 0, 0, 0, 0))));
        m.put("frozen_fail", new Routine("frozen_fail", "予想外の失敗で固まる", 0.08, 0.62, 0.75,
                "surprise freeze -> worry recovery", "全身の硬直ポーズや漫画的「ガーン」背景は新規原画が必要",
                List.of(
                        st(0.00, 0.70, "surprise", 0.90, 1, 0, -2.5, -0.8, 0, 0, 0.6, 0, -0.7, 1.5, 0),
                        st(0.62, 1.40, "worry", 0.55, 1, 0, 0.5, 0.4, 0, 0, -0.2, 0, 0, 0.2, 0))));
        m.put("look_away_laugh", new Routine("look_away_laugh", "視線を外してから笑う", 0.35, 0.90, 0.75,
                "shy/smug gaze-away -> laugh bounce", "口元を隠す手や肩を揺らす腕の動きは新規原画が必要",
                List.of(
                        st(0.00, 0.55, "shy", 0.60, 1, 0, 0, -1.5, -0.8, 0, 0, -3.5, 0.6, 0, 0),
                        st(0.45, 0.98, "smug", 0.50, 1, 0, 0, -0.5, 0, 0, 0, -3.0, 0, 0, 0),
                        st(0.78, 1.68, "laugh", 0.95, 1, 1.2, -1.8, 1.4, 0, 0.4, 0.4, 0, 0, 0.8, 0),
                        st(1.50, 2.00, "happy", 0.50, 1, 0, 0, 0.6, 0, 0, 0, 0, 0, 0, 0))));
        m.put("idea_spark", new Routine("idea_spark", "思いついた瞬間に表情が変わる", 0.12, 0.40, 0.48,
                "surprise_mild brow lift -> small smile", "電球アイコンや指を鳴らす手の原画は新規が必要",
                List.of(
                        st(0.00, 0.48, "surprise_mild", 0.85, 1, 0, -2.4, 0.4, 0, 0, 0.55, 0, -1.0, 1.6, 0),
                        st(0.34, 0.98, "happy", 0.60, 1, 0, -0.6, 0.8, 0, 0, 0, 0, 0, 0.7, 0))));
        m.put("smug_pride", new Routine("smug_pride", "得意げな表情", 0.20, 0.85, 0.75,
                "smug + one-sided brow / tiny nod", "腕組みや胸を張る全身ポーズは新規原画が必要",
                List.of(
                        st(0.14, 1.36, "smug", 0.90, 1, 0, 0, 1.8, 0.8, -1.2, 0.35, 1.5, 0, 0.8, 0),
                        st(1.20, 1.80, "relaxed", 0.35, 1, 0, 0, 0.6, 0, 0, 0, 0, 0, 0, 0))));
        m.put("wry_chuckle", new Routine("wry_chuckle", "冗談を言った後の含み笑い", 0.15, 0.80, 0.65,
                "smug -> restrained laugh + shoulder bob", "肩を震わせる腕・口元を隠す手は新規原画が必要",
                List.of(
                        st(0.00, 0.52, "smug", 0.55, 1, 0, 0, 1.0, 0, 0, 0, 1.0, 0, 0, 0),
                        st(0.36, 1.16, "laugh", 0.65, 1, 1.0, -1.2, 0.8, 0, 1.2, 0.3, 0, 0, 0.6, 0),
                        st(1.05, 1.60, "happy", 0.40, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))));
        m.put("silent_tsukkomi", new Routine("silent_tsukkomi", "言葉を使わないツッコミ", 0.22, 0.78, 0.65,
                "pout + side gaze + small head shake (no speech required)",
                "手刀ツッコミ・指差し・呆れマークは新規原画が必要",
                List.of(
                        st(0.10, 1.35, "pout", 0.82, 1, 0, 0, -1.5, 0, 0, -0.3, -3.0, 0, -0.4, 0.8),
                        st(0.18, 0.52, null, 0.6, 1, 0, 0, 0, -2.8, -0.6, 0, 0, 0, 0, 0),
                        st(0.44, 0.78, null, 0.6, 1, 0, 0, 0, 2.8, 0.4, 0, 0, 0, 0, 0),
                        st(0.70, 1.02, null, 0.6, 1, 0, 0, 0, -2.0, 0, 0, 0, 0, 0, 0),
                        st(1.05, 1.65, "relaxed", 0.35, 1, 0, 0, -0.4, 0, 0, 0, 0, 0, 0, 0))));
        m.put("awkward_pause", new Routine("awkward_pause", "予想が外れた際の気まずさ", 0.25, 0.95, 0.80,
                "confused -> worry gaze-away + small shrink", "後ろ頭を掻く手・冷や汗マークは新規原画が必要",
                List.of(
                        st(0.00, 0.45, "confused", 0.60, 1, 0, 0, -0.8, 0, 0, 0, -1.5, 0, 0, 0),
                        st(0.30, 1.25, "worry", 0.80, 1, 0, 0.8, -1.8, 0, 0, -0.25, -2.2, 1.2, 0.6, -0.8),
                        st(1.10, 2.00, "shy", 0.35, 1, 0, 0, -0.6, 0, 0, 0, -1.0, 0, 0, 0))));
        m.put("inside_joke_smile", new Routine("inside_joke_smile", "内輪ネタを思い出したような微笑み", 0.30, 0.95, 0.85,
                "relaxed -> soft happy + gaze aside/up + gentle nod", "くすっと笑う口元を隠す手は新規原画が必要",
                List.of(
                        st(0.00, 0.40, "relaxed", 0.40, 1, 0, 0, 1.0, 0, 0, 0, 0, -0.8, 0, 0),
                        st(0.26, 1.52, "happy", 0.58, 1, 0, 0, 1.4, 0, 0.8, 0.25, 1.8, -0.8, 0.6, 0),
                        st(1.40, 2.10, "relaxed", 0.35, 1, 0, 0, 0.6, 0, 0, 0, 0, 0, 0, 0))));
        ROUTINES = Collections.unmodifiableMap(m);
    }

    private static Step st(double t0, double t1, String style, double stylePower, double amplitude,
                           double sway, double bob, double tilt, double turn, double nod, double ear,
                           double gazeX, double gazeY, double browLift, double browAngle) {
        return new Step(t0, t1, style, stylePower, amplitude, sway, bob, tilt, turn, nod, ear,
                gazeX, gazeY, browLift, browAngle);
    }

    private HumorRoutines() {}

    public static Routine routine(String id) { return id == null ? null : ROUTINES.get(id); }
    public static boolean known(String id) { return id != null && ROUTINES.containsKey(id); }
    public static Map<String, Routine> routines() { return ROUTINES; }
}
