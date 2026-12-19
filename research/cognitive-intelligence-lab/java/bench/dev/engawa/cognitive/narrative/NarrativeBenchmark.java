package dev.engawa.cognitive.narrative;

import dev.engawa.world.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static dev.engawa.cognitive.narrative.NarrativeEngine.*;

/**
 * Deterministic synthetic long-form narrative benchmark.
 *
 * <p>Six stories (3 dev / 3 test, seeds 8101-8103 / 8201-8203), each 9-11 chapters with 3 mystery arcs,
 * 5 foreshadow threads, 5 explicit + 2 inferred goals, 2 explicit + 2 inferred conflicts, prediction
 * signals and per-chapter surprise/stakes. All data is generated in code with fixed seeds; no external
 * corpus is used. Ground-truth tension is a synthetic latent-state series computed by the generator.</p>
 */
public final class NarrativeBenchmark {
    static final String[] VARIANTS = {"full", "no_foreshadow_tracker", "no_goal_conflict_tracker",
            "no_evidence_linked_prediction_revision", "no_tension_model", "bag_of_events_baseline"};
    static final long[] DEV_SEEDS = {8101L, 8102L, 8103L};
    static final long[] TEST_SEEDS = {8201L, 8202L, 8203L};

    static final String[] DEV_CUES = {"amber_locket", "silver_rail", "cracked_bell", "velvet_ledger", "copper_key", "paper_crane",
            "glass_heron", "ink_stain", "brass_compass", "wax_seal", "linen_map", "cinder_mask", "ivory_dice", "quiet_bell", "moss_coin", "rune_stone"};
    static final String[] TEST_CUES = {"cobalt_ring", "iron_feather", "broken_flute", "scarlet_thread", "jade_button", "folded_chart",
            "stone_lantern", "dusty_crown", "tin_soldier", "salt_crystal", "reed_whistle", "hollow_coin", "pale_ribbon", "ember_glass", "chalk_mark", "rusty_gear"};

    static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    static double round(double v) { return Math.round(v * 10000.0) / 10000.0; }
    static double rate(long a, long b) { return b == 0 ? 0.0 : round(a / (double) b); }

    // ------------------------------------------------------------------ ground truth structures
    static final class GtMystery {
        int introChapter, payoffChapter; boolean resolved; double stakes; String payoffEventId;
    }
    static final class GtForeshadow {
        int plantedChapter, payoffChapter; boolean resolved; String payoffEventId;
    }
    static final class GtGoal {
        String character, kind, status; boolean inferred;
    }
    static final class GtConflict {
        String kind, status; boolean inferred;
    }

    static final class Story {
        String id, split;
        long seed;
        int chapters, eventsCount;
        List<List<NarrativeEvent>> chapterEvents = new ArrayList<>();
        List<NarrativeEvent> allEvents = new ArrayList<>();
        Map<String, NarrativeEvent> byId = new LinkedHashMap<>();
        Map<String, GtMystery> gtMysteries = new LinkedHashMap<>();
        Map<String, GtForeshadow> gtForeshadows = new LinkedHashMap<>();
        Map<String, GtGoal> gtGoals = new LinkedHashMap<>();
        Map<String, GtConflict> gtConflicts = new LinkedHashMap<>();
        Set<String> gtPayoffLinks = new LinkedHashSet<>();
        Map<String, String> payoffEventTarget = new LinkedHashMap<>();
        Map<String, String> goalCharacter = new LinkedHashMap<>();
        double[] gtTension;
    }

    // ------------------------------------------------------------------ story generator
    static final class Timed {
        int chapter, phase, seq;
        NarrativeEvent e;
        Timed(int chapter, int phase, int seq, NarrativeEvent e) { this.chapter = chapter; this.phase = phase; this.seq = seq; this.e = e; }
    }

    static final class Builder {
        final Story st;
        final List<Timed> timed = new ArrayList<>();
        int seq = 0;
        Builder(Story st) { this.st = st; }
        NarrativeEvent add(int ch, int phase, String suffix, String type) {
            NarrativeEvent e = new NarrativeEvent(st.id + ":" + suffix, type, ch);
            timed.add(new Timed(ch, phase, seq++, e));
            return e;
        }
    }

    static Story generateStory(String split, int idx, long seed) {
        Random rng = new Random(seed);
        Story st = new Story();
        st.id = split + "_story_" + idx;
        st.split = split;
        st.seed = seed;
        int n = 9 + rng.nextInt(3);
        st.chapters = n;
        Builder b = new Builder(st);
        String[] names = split.equals("dev")
                ? new String[]{"Aoi", "Ren", "Mika", "Taro", "Yuki"}
                : new String[]{"Haru", "Sora", "Nao", "Ken", "Rin"};
        String c0 = names[0], c1 = names[1], c2 = names[2], c3 = names[3], c4 = names[4];
        List<String> cues = new ArrayList<>(Arrays.asList((split.equals("dev") ? DEV_CUES : TEST_CUES).clone()));
        Collections.shuffle(cues, rng);
        String[][] tc = new String[8][2];
        int cueIdx = 0;
        for (int i = 0; i < 8; i++) { tc[i][0] = cues.get(cueIdx++); tc[i][1] = cues.get(cueIdx++); }
        NarrativeEvent e;

        // ---------------- mysteries
        int payM1 = 6 + rng.nextInt(2);
        int payM2 = 8 + rng.nextInt(n - 7);
        if (payM2 <= payM1) payM2 = Math.min(n, payM1 + 1);
        int introM3 = 3 + rng.nextInt(2);

        e = b.add(1, 1, "M1_intro", MYSTERY_INTRODUCED); e.mysteryId = "M1"; e.cues(tc[0]); e.stakes = 2; e.text = "mystery M1: " + tc[0][0];
        GtMystery gm1 = new GtMystery(); gm1.introChapter = 1; gm1.payoffChapter = payM1; gm1.resolved = true; gm1.stakes = 2; st.gtMysteries.put("M1", gm1);
        e = b.add(2, 2, "M1_refute", MYSTERY_CUE); e.mysteryId = "M1"; e.polarity = "refute"; e.strength = 0.8 + 0.4 * rng.nextDouble(); e.text = "false lead M1";
        e = b.add(payM1, 2, "M1_support", MYSTERY_CUE); e.mysteryId = "M1"; e.polarity = "support"; e.strength = 0.8 + 0.4 * rng.nextDouble(); e.cues(tc[0][0]); e.text = "corroborating clue M1";
        e = b.add(payM1, 3, "M1_payoff", MYSTERY_PAYOFF);
        if (rng.nextDouble() >= 0.35) e.mysteryId = "M1";
        e.cues(tc[0]); e.text = "mystery M1 resolved through " + tc[0][0];
        gm1.payoffEventId = e.id; st.payoffEventTarget.put(e.id, "M1"); st.gtPayoffLinks.add("mystery|M1|" + e.id);

        e = b.add(2, 1, "M2_intro", MYSTERY_INTRODUCED); e.mysteryId = "M2"; e.cues(tc[1]); e.stakes = 2; e.text = "mystery M2: " + tc[1][0];
        GtMystery gm2 = new GtMystery(); gm2.introChapter = 2; gm2.payoffChapter = payM2; gm2.resolved = true; gm2.stakes = 2; st.gtMysteries.put("M2", gm2);
        e = b.add(3, 2, "M2_refute", MYSTERY_CUE); e.mysteryId = "M2"; e.polarity = "refute"; e.strength = 0.8 + 0.4 * rng.nextDouble(); e.text = "false lead M2";
        e = b.add(payM2, 2, "M2_support", MYSTERY_CUE); e.mysteryId = "M2"; e.polarity = "support"; e.strength = 0.8 + 0.4 * rng.nextDouble(); e.cues(tc[1][0]); e.text = "corroborating clue M2";
        e = b.add(payM2, 3, "M2_payoff", MYSTERY_PAYOFF);
        if (rng.nextDouble() >= 0.35) e.mysteryId = "M2";
        e.cues(tc[1]); e.text = "mystery M2 resolved through " + tc[1][0];
        gm2.payoffEventId = e.id; st.payoffEventTarget.put(e.id, "M2"); st.gtPayoffLinks.add("mystery|M2|" + e.id);

        double stakesM3 = 1 + rng.nextInt(2);
        e = b.add(introM3, 1, "M3_intro", MYSTERY_INTRODUCED); e.mysteryId = "M3"; e.cues(tc[2]); e.stakes = stakesM3; e.text = "mystery M3: " + tc[2][0];
        GtMystery gm3 = new GtMystery(); gm3.introChapter = introM3; gm3.payoffChapter = -1; gm3.resolved = false; gm3.stakes = stakesM3; st.gtMysteries.put("M3", gm3);
        e = b.add(introM3 + 1, 2, "M3_refute", MYSTERY_CUE); e.mysteryId = "M3"; e.polarity = "refute"; e.strength = 0.8 + 0.4 * rng.nextDouble(); e.text = "false lead M3";

        // ---------------- foreshadows
        // F1 linked to M1
        e = b.add(1, 1, "F1_plant", FORESHADOW_PLANTED); e.foreshadowId = "F1"; e.linkedMysteryId = "M1"; e.cues(tc[3]); e.text = "planted detail F1 " + tc[3][0];
        e = b.add(3, 2, "F1_echo", FORESHADOW_ECHO); e.foreshadowId = "F1"; e.cues(tc[3][1]);
        e = b.add(payM1, 3, "F1_payoff", FORESHADOW_PAYOFF);
        if (rng.nextDouble() >= 0.35) e.foreshadowId = "F1";
        e.cues(tc[3]); e.text = "foreshadow F1 paid off through " + tc[3][0];
        addGtForeshadow(st, "F1", 1, payM1, true, e.id);

        // F2 linked to M2
        e = b.add(2, 1, "F2_plant", FORESHADOW_PLANTED); e.foreshadowId = "F2"; e.linkedMysteryId = "M2"; e.cues(tc[4]); e.text = "planted detail F2 " + tc[4][0];
        e = b.add(payM2, 3, "F2_payoff", FORESHADOW_PAYOFF);
        if (rng.nextDouble() >= 0.35) e.foreshadowId = "F2";
        e.cues(tc[4]); e.text = "foreshadow F2 paid off through " + tc[4][0];
        addGtForeshadow(st, "F2", 2, payM2, true, e.id);

        // F3 standalone
        int payF3 = 5 + rng.nextInt(2);
        e = b.add(1, 1, "F3_plant", FORESHADOW_PLANTED); e.foreshadowId = "F3"; e.cues(tc[5]); e.text = "planted detail F3 " + tc[5][0];
        e = b.add(3, 2, "F3_echo", FORESHADOW_ECHO); e.foreshadowId = "F3"; e.cues(tc[5][1]);
        e = b.add(payF3, 3, "F3_payoff", FORESHADOW_PAYOFF);
        if (rng.nextDouble() >= 0.35) e.foreshadowId = "F3";
        e.cues(tc[5]); e.text = "foreshadow F3 paid off through " + tc[5][0];
        addGtForeshadow(st, "F3", 1, payF3, true, e.id);

        // F4 never resolved
        int plantF4 = 3 + rng.nextInt(2);
        e = b.add(plantF4, 1, "F4_plant", FORESHADOW_PLANTED); e.foreshadowId = "F4"; e.cues(tc[6]); e.text = "planted detail F4 " + tc[6][0];
        addGtForeshadow(st, "F4", plantF4, -1, false, null);

        // F5 standalone
        e = b.add(2, 1, "F5_plant", FORESHADOW_PLANTED); e.foreshadowId = "F5"; e.cues(tc[7]); e.text = "planted detail F5 " + tc[7][0];
        e = b.add(4, 2, "F5_echo", FORESHADOW_ECHO); e.foreshadowId = "F5"; e.cues(tc[7][1]);
        e = b.add(8, 3, "F5_payoff", FORESHADOW_PAYOFF);
        if (rng.nextDouble() >= 0.35) e.foreshadowId = "F5";
        e.cues(tc[7]); e.text = "foreshadow F5 paid off through " + tc[7][0];
        addGtForeshadow(st, "F5", 2, 8, true, e.id);

        // ---------------- explicit goals
        String[] targets = {"estate", "ledger", "throne", "voyage", "covenant"};
        String[] actions = {"restore", "find", "seize", "escape", "protect"};
        double[] prio = {0.80 + 0.04 * (rng.nextDouble() - 0.5), 0.75 + 0.04 * (rng.nextDouble() - 0.5),
                0.65 + 0.04 * (rng.nextDouble() - 0.5), 0.70 + 0.04 * (rng.nextDouble() - 0.5), 0.55 + 0.04 * (rng.nextDouble() - 0.5)};
        for (int i = 0; i < 5; i++) {
            String gid = "G_" + names[i];
            e = b.add(1, 1, "G" + i + "_stated", GOAL_STATED);
            e.goalId = gid; e.character = names[i]; e.target = targets[i]; e.actionType = actions[i]; e.priority = prio[i];
            st.goalCharacter.put(gid, names[i]);
        }
        // c0 goal: blocked by circumstance ("storm"), unblocked, achieved
        e = b.add(3, 2, "G0_block", GOAL_BLOCKED); e.goalId = "G_" + c0; e.by = "storm";
        e = b.add(4, 2, "G0_unblock", GOAL_UNBLOCKED); e.goalId = "G_" + c0;
        int ach0 = Math.min(n, 7 + rng.nextInt(2));
        e = b.add(ach0, 3, "G0_ach", GOAL_ACHIEVED); e.goalId = "G_" + c0;
        addGtGoal(st, "G_" + c0, c0, "explicit", ACHIEVED, false);
        // c1 goal: blocked by c2 (inferred conflict), unblocked, achieved
        e = b.add(3, 2, "G1_block", GOAL_BLOCKED); e.goalId = "G_" + c1; e.by = c2;
        e = b.add(5, 2, "G1_unblock", GOAL_UNBLOCKED); e.goalId = "G_" + c1;
        int ach1 = Math.min(n, 8 + rng.nextInt(2));
        e = b.add(ach1, 3, "G1_ach", GOAL_ACHIEVED); e.goalId = "G_" + c1;
        addGtGoal(st, "G_" + c1, c1, "explicit", ACHIEVED, false);
        // c2 goal: blocked by c3 (inferred conflict), abandoned
        e = b.add(4, 2, "G2_block", GOAL_BLOCKED); e.goalId = "G_" + c2; e.by = c3;
        e = b.add(8, 3, "G2_abandon", GOAL_ABANDONED); e.goalId = "G_" + c2;
        addGtGoal(st, "G_" + c2, c2, "explicit", ABANDONED, false);
        // c3 goal: abandoned
        e = b.add(6, 3, "G3_abandon", GOAL_ABANDONED); e.goalId = "G_" + c3;
        addGtGoal(st, "G_" + c3, c3, "explicit", ABANDONED, false);
        // c4 goal: stays active
        addGtGoal(st, "G_" + c4, c4, "explicit", ACTIVE, false);

        // inferred goals from repeated actions
        e = b.add(2, 2, "IG1_a1", ACTION); e.character = c1; e.actionType = "search"; e.target = "archive";
        e = b.add(4, 2, "IG1_a2", ACTION); e.character = c1; e.actionType = "search"; e.target = "archive";
        addGtGoal(st, "inferred:" + c1 + ":search:archive", c1, "inferred", ACTIVE, true);
        e = b.add(3, 2, "IG2_a1", ACTION); e.character = c4; e.actionType = "guard"; e.target = "heirloom";
        e = b.add(6, 2, "IG2_a2", ACTION); e.character = c4; e.actionType = "guard"; e.target = "heirloom";
        addGtGoal(st, "inferred:" + c4 + ":guard:heirloom", c4, "inferred", ACTIVE, true);

        // ---------------- conflicts
        String k1 = conflictKey(c0, c3);
        e = b.add(2, 2, "CF1_start", CONFLICT_START); e.a = c0; e.b = c3; e.issue = "inheritance"; e.intensity = 0.45 + 0.10 * rng.nextDouble();
        e = b.add(4, 2, "CF1_esc", CONFLICT_ESCALATE); e.a = c0; e.b = c3; e.intensity = 0.75 + 0.10 * rng.nextDouble();
        e = b.add(7, 3, "CF1_res", CONFLICT_RESOLVED_EVENT); e.a = c0; e.b = c3; e.resolution = "truce";
        addGtConflict(st, k1, "explicit", CONFLICT_RESOLVED, false);
        String k2 = conflictKey(c2, c4);
        e = b.add(5, 2, "CF2_start", CONFLICT_START); e.a = c2; e.b = c4; e.issue = "custody"; e.intensity = 0.50 + 0.10 * rng.nextDouble();
        e = b.add(7, 2, "CF2_esc", CONFLICT_ESCALATE); e.a = c2; e.b = c4; e.intensity = 0.70 + 0.10 * rng.nextDouble();
        addGtConflict(st, k2, "explicit", CONFLICT_ACTIVE, false);
        addGtConflict(st, conflictKey(c1, c2), "inferred", CONFLICT_ACTIVE, true);
        addGtConflict(st, conflictKey(c2, c3), "inferred", CONFLICT_ACTIVE, true);

        // ---------------- per-chapter surprise / stakes events
        double[] baseSur = {0.22, 0.30, 0.32, 0.42, 0.50, 0.62, 0.78, 0.72, 0.48, 0.38, 0.30};
        double[] baseStk = {0.25, 0.30, 0.34, 0.42, 0.50, 0.62, 0.78, 0.70, 0.50, 0.40, 0.30};
        for (int ch = 1; ch <= n; ch++) {
            double sur = clamp(baseSur[ch - 1] + 0.10 * (rng.nextDouble() - 0.5), 0.05, 0.95);
            double stk = clamp(baseStk[ch - 1] + 0.10 * (rng.nextDouble() - 0.5), 0.05, 0.95);
            e = b.add(ch, 2, "sur" + ch, SURPRISE); e.surprise = sur; e.stakes = stk; e.text = "revelation ch" + ch;
        }

        // ---------------- filler scene events
        for (int ch = 1; ch <= n; ch++) {
            int cnt = 2 + rng.nextInt(2);
            for (int j = 0; j < cnt; j++) {
                e = b.add(ch, 1, "scene_" + ch + "_" + j, "scene"); e.text = "scene beat ch" + ch + " " + j;
            }
        }

        // ---------------- sort into chapters and flatten
        b.timed.sort(Comparator.<Timed>comparingInt(t -> t.chapter).thenComparingInt(t -> t.phase).thenComparingInt(t -> t.seq));
        for (int ch = 1; ch <= n; ch++) st.chapterEvents.add(new ArrayList<>());
        for (Timed t : b.timed) {
            st.chapterEvents.get(t.chapter - 1).add(t.e);
            st.allEvents.add(t.e);
            st.byId.put(t.e.id, t.e);
        }
        st.eventsCount = st.allEvents.size();
        computeGtTension(st, rng);
        return st;
    }

    static void addGtForeshadow(Story st, String id, int planted, int payoffChapter, boolean resolved, String payoffEventId) {
        GtForeshadow f = new GtForeshadow();
        f.plantedChapter = planted; f.payoffChapter = payoffChapter; f.resolved = resolved; f.payoffEventId = payoffEventId;
        st.gtForeshadows.put(id, f);
        if (resolved) {
            st.gtPayoffLinks.add("foreshadow|" + id + "|" + payoffEventId);
            st.payoffEventTarget.put(payoffEventId, id);
        }
    }

    static void addGtGoal(Story st, String id, String character, String kind, String status, boolean inferred) {
        GtGoal g = new GtGoal();
        g.character = character; g.kind = kind; g.status = status; g.inferred = inferred;
        st.gtGoals.put(id, g);
        st.goalCharacter.putIfAbsent(id, character);
    }

    static void addGtConflict(Story st, String key, String kind, String status, boolean inferred) {
        GtConflict c = new GtConflict();
        c.kind = kind; c.status = status; c.inferred = inferred;
        st.gtConflicts.put(key, c);
    }

    static void computeGtTension(Story st, Random rng) {
        int n = st.chapters;
        Set<String> openM = new LinkedHashSet<>(st.gtMysteries.keySet());
        Map<String, Double> stakes = new LinkedHashMap<>();
        for (Map.Entry<String, GtMystery> en : st.gtMysteries.entrySet()) stakes.put(en.getKey(), en.getValue().stakes);
        Set<String> unresolvedF = new LinkedHashSet<>(st.gtForeshadows.keySet());
        Map<String, Double> activeConf = new LinkedHashMap<>();
        Set<String> blocked = new LinkedHashSet<>();
        Map<String, Double> goalPrio = new LinkedHashMap<>();
        Set<String> knownChars = new LinkedHashSet<>();
        for (NarrativeEvent e : st.allEvents) {
            if (e.type.equals(GOAL_STATED)) { goalPrio.put(e.goalId, e.priority); knownChars.add(e.character); }
            else if (e.type.equals(CONFLICT_START)) { knownChars.add(e.a); knownChars.add(e.b); }
            else if (e.type.equals(ACTION)) knownChars.add(e.character);
        }
        double ps1 = 0, ps2 = 0, pt1 = 0, pt2 = 0;
        double[] gt = new double[n];
        for (int ch = 1; ch <= n; ch++) {
            double curSur = 0, curStk = 0;
            for (NarrativeEvent e : st.chapterEvents.get(ch - 1)) {
                switch (e.type) {
                    case MYSTERY_PAYOFF -> openM.remove(st.payoffEventTarget.get(e.id));
                    case FORESHADOW_PAYOFF -> unresolvedF.remove(st.payoffEventTarget.get(e.id));
                    case CONFLICT_START -> activeConf.put(conflictKey(e.a, e.b), e.intensity);
                    case CONFLICT_ESCALATE -> activeConf.merge(conflictKey(e.a, e.b), e.intensity, Math::max);
                    case CONFLICT_RESOLVED_EVENT -> activeConf.remove(conflictKey(e.a, e.b));
                    case GOAL_BLOCKED -> {
                        blocked.add(e.goalId);
                        String gc = st.goalCharacter.get(e.goalId);
                        if (e.by != null && gc != null && knownChars.contains(e.by) && !e.by.equals(gc)) {
                            String key = conflictKey(gc, e.by);
                            if (!activeConf.containsKey(key)) activeConf.put(key, clamp(0.45 + 0.30 * goalPrio.getOrDefault(e.goalId, 0.5), 0.2, 0.9));
                        }
                    }
                    case GOAL_UNBLOCKED, GOAL_ACHIEVED, GOAL_ABANDONED -> blocked.remove(e.goalId);
                    case SURPRISE -> { curSur = Math.min(1.0, curSur + Math.max(0, e.surprise)); curStk = Math.min(1.0, curStk + Math.max(0, e.stakes)); }
                    default -> { }
                }
            }
            double openStakes = 0;
            for (String m : openM) openStakes += stakes.getOrDefault(m, 1.0);
            double confSum = 0;
            for (double v : activeConf.values()) confSum += v;
            double mNorm = Math.min(1.0, openStakes / 6.0);
            double fNorm = Math.min(1.0, unresolvedF.size() / 4.0);
            double cNorm = Math.min(1.0, confSum / 2.5);
            double gNorm = Math.min(1.0, blocked.size() / 2.0);
            double rSur = 0.55 * curSur + 0.28 * ps1 + 0.17 * ps2;
            double rStk = 0.55 * curStk + 0.28 * pt1 + 0.17 * pt2;
            double noise = 0.05 * (rng.nextDouble() - 0.5);
            gt[ch - 1] = clamp(0.20 * mNorm + 0.12 * fNorm + 0.30 * cNorm + 0.16 * gNorm + 0.13 * rSur + 0.09 * rStk + noise, 0.0, 1.0);
            ps2 = ps1; ps1 = curSur; pt2 = pt1; pt1 = curStk;
        }
        st.gtTension = gt;
    }

    // ------------------------------------------------------------------ metrics
    static final class Metrics {
        long mysteryTp, mysteryFp, mysteryFn;
        long foreshadowTp, foreshadowFp, foreshadowFn;
        long goalTp, goalFp, goalFn, goalStatusCorrect, gtGoals;
        long conflictTp, conflictFp, conflictFn, conflictStatusCorrect, gtConflicts;
        long predTotal, predResolved, predHit, predOpen;
        double brierFinalSum, brierOrigSum;
        long revisionTp, revisionFp, revisionFn, revisionsTotal, signProbes, signCorrect;
        long claimsTotal, claimsValid;
        double tensionRhoSum;
        long tensionStories;
        long prefixChecks, prefixMismatches, futureEvidenceViolations;
        long stories, chapters, events;

        void add(Metrics o) {
            mysteryTp += o.mysteryTp; mysteryFp += o.mysteryFp; mysteryFn += o.mysteryFn;
            foreshadowTp += o.foreshadowTp; foreshadowFp += o.foreshadowFp; foreshadowFn += o.foreshadowFn;
            goalTp += o.goalTp; goalFp += o.goalFp; goalFn += o.goalFn; goalStatusCorrect += o.goalStatusCorrect; gtGoals += o.gtGoals;
            conflictTp += o.conflictTp; conflictFp += o.conflictFp; conflictFn += o.conflictFn; conflictStatusCorrect += o.conflictStatusCorrect; gtConflicts += o.gtConflicts;
            predTotal += o.predTotal; predResolved += o.predResolved; predHit += o.predHit; predOpen += o.predOpen;
            brierFinalSum += o.brierFinalSum; brierOrigSum += o.brierOrigSum;
            revisionTp += o.revisionTp; revisionFp += o.revisionFp; revisionFn += o.revisionFn; revisionsTotal += o.revisionsTotal;
            signProbes += o.signProbes; signCorrect += o.signCorrect;
            claimsTotal += o.claimsTotal; claimsValid += o.claimsValid;
            tensionRhoSum += o.tensionRhoSum; tensionStories += o.tensionStories;
            prefixChecks += o.prefixChecks; prefixMismatches += o.prefixMismatches; futureEvidenceViolations += o.futureEvidenceViolations;
            stories += o.stories; chapters += o.chapters; events += o.events;
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            putPrf(m, "mystery_payoff", mysteryTp, mysteryFp, mysteryFn);
            putPrf(m, "foreshadow_payoff", foreshadowTp, foreshadowFp, foreshadowFn);
            putPrf(m, "payoff", mysteryTp + foreshadowTp, mysteryFp + foreshadowFp, mysteryFn + foreshadowFn);
            putPrf(m, "goal", goalTp, goalFp, goalFn);
            m.put("goal_f1", f1(goalTp, goalFp, goalFn));
            m.put("goal_status_accuracy", rate(goalStatusCorrect, goalTp));
            m.put("goal_accuracy", rate(goalStatusCorrect, gtGoals + goalFp));
            m.put("goal_gt_count", gtGoals);
            putPrf(m, "conflict", conflictTp, conflictFp, conflictFn);
            m.put("conflict_f1", f1(conflictTp, conflictFp, conflictFn));
            m.put("conflict_status_accuracy", rate(conflictStatusCorrect, conflictTp));
            m.put("conflict_gt_count", gtConflicts);
            m.put("prediction_total", predTotal);
            m.put("prediction_resolved", predResolved);
            m.put("prediction_open", predOpen);
            m.put("prediction_hit_rate", rate(predHit, predResolved));
            m.put("prediction_brier", predResolved == 0 ? 0.0 : round(brierFinalSum / predResolved));
            m.put("prediction_brier_original", predResolved == 0 ? 0.0 : round(brierOrigSum / predResolved));
            putPrf(m, "prediction_revision", revisionTp, revisionFp, revisionFn);
            m.put("prediction_revision_f1", f1(revisionTp, revisionFp, revisionFn));
            m.put("prediction_revisions_total", revisionsTotal);
            m.put("revision_direction_accuracy", rate(signCorrect, signProbes));
            m.put("evidence_claims_total", claimsTotal);
            m.put("evidence_claims_valid", claimsValid);
            m.put("evidence_grounding_rate", rate(claimsValid, claimsTotal));
            m.put("evidenceless_claims", claimsTotal - claimsValid);
            m.put("tension_spearman", tensionStories == 0 ? 0.0 : round(tensionRhoSum / tensionStories));
            m.put("future_info_leakage_violations", prefixMismatches + futureEvidenceViolations);
            m.put("prefix_checks", prefixChecks);
            m.put("prefix_mismatches", prefixMismatches);
            m.put("future_evidence_violations", futureEvidenceViolations);
            m.put("stories", stories);
            m.put("chapters", chapters);
            m.put("events", events);
            return m;
        }
    }

    static void putPrf(Map<String, Object> m, String prefix, long tp, long fp, long fn) {
        m.put(prefix + "_tp", tp); m.put(prefix + "_fp", fp); m.put(prefix + "_fn", fn);
        m.put(prefix + "_precision", rate(tp, tp + fp));
        m.put(prefix + "_recall", rate(tp, tp + fn));
        m.put(prefix + "_f1", f1(tp, fp, fn));
    }

    static double f1(long tp, long fp, long fn) {
        double d = 2.0 * tp + fp + fn;
        return d == 0 ? 0.0 : round(2.0 * tp / d);
    }

    // ------------------------------------------------------------------ statistics helpers
    static double spearman(List<Double> a, double[] b) {
        int n = a.size();
        if (n < 2 || b.length != n) return 0.0;
        double[] x = new double[n], y = new double[n];
        for (int i = 0; i < n; i++) { x[i] = a.get(i); y[i] = b[i]; }
        double[] rx = ranks(x), ry = ranks(y);
        double mx = 0, my = 0;
        for (int i = 0; i < n; i++) { mx += rx[i]; my += ry[i]; }
        mx /= n; my /= n;
        double num = 0, dx = 0, dy = 0;
        for (int i = 0; i < n; i++) {
            double u = rx[i] - mx, v = ry[i] - my;
            num += u * v; dx += u * u; dy += v * v;
        }
        if (dx < 1e-12 || dy < 1e-12) return 0.0;
        return num / Math.sqrt(dx * dy);
    }

    static double[] ranks(double[] v) {
        int n = v.length;
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        Arrays.sort(idx, Comparator.comparingDouble(i -> v[i]));
        double[] r = new double[n];
        int i = 0;
        while (i < n) {
            int j = i;
            while (j + 1 < n && Math.abs(v[idx[j + 1]] - v[idx[i]]) < 1e-12) j++;
            double avg = (i + j) / 2.0 + 1.0;
            for (int k = i; k <= j; k++) r[idx[k]] = avg;
            i = j + 1;
        }
        return r;
    }

    // ------------------------------------------------------------------ evaluation helpers
    static boolean eq(String a, String b) { return a == null ? b == null : a.equals(b); }

    static void evalGoalEvidence(Story st, Goal g, Metrics m, boolean[] claim) {
        boolean all = !g.evidenceIds.isEmpty();
        for (String evId : g.evidenceIds) {
            NarrativeEvent e = st.byId.get(evId);
            boolean ok = false;
            if (e != null) {
                if ("explicit".equals(g.kind)) {
                    ok = ((e.type.equals(GOAL_STATED) || e.type.equals(GOAL_BLOCKED) || e.type.equals(GOAL_UNBLOCKED)
                            || e.type.equals(GOAL_ACHIEVED) || e.type.equals(GOAL_ABANDONED)) && g.id.equals(e.goalId))
                            || (e.type.equals(ACTION) && eq(g.character, e.character) && eq(g.actionType, e.actionType) && eq(g.target, e.target));
                } else {
                    ok = e.type.equals(ACTION) && eq(g.character, e.character) && eq(g.actionType, e.actionType) && eq(g.target, e.target);
                }
            }
            if (!ok) all = false;
        }
        claim[0] = all;
    }

    static void evalConflictEvidence(Story st, Conflict c, Metrics m, boolean[] claim) {
        boolean all = !c.evidenceIds.isEmpty();
        for (String evId : c.evidenceIds) {
            NarrativeEvent e = st.byId.get(evId);
            boolean ok = false;
            if (e != null) {
                if (e.type.equals(CONFLICT_START) || e.type.equals(CONFLICT_ESCALATE) || e.type.equals(CONFLICT_RESOLVED_EVENT)) {
                    ok = e.a != null && e.b != null && conflictKey(e.a, e.b).equals(c.key);
                } else if (e.type.equals(GOAL_BLOCKED) && e.by != null) {
                    String gc = st.goalCharacter.get(e.goalId);
                    ok = gc != null && conflictKey(gc, e.by).equals(c.key);
                }
            }
            if (!ok) all = false;
        }
        claim[0] = all;
    }

    static boolean evidenceRelevantToPrediction(Story st, NarrativePrediction p, String evId) {
        NarrativeEvent e = st.byId.get(evId);
        if (e == null) return false;
        return switch (p.kind) {
            case "mystery" -> e.type.equals(MYSTERY_CUE) && eq(p.targetId, e.mysteryId);
            case "goal" -> (e.type.equals(GOAL_BLOCKED) || e.type.equals(GOAL_UNBLOCKED)) && eq(p.targetId, e.goalId);
            case "conflict" -> e.type.equals(CONFLICT_ESCALATE) && e.a != null && e.b != null && conflictKey(e.a, e.b).equals(p.targetId);
            default -> false;
        };
    }

    static Set<String> expectedRevisionEvidence(Story st, NarrativePrediction p) {
        Set<String> expected = new LinkedHashSet<>();
        int endCh = p.resolvedChapter >= 0 ? p.resolvedChapter : p.deadlineChapter;
        for (NarrativeEvent e : st.allEvents) {
            if (e.chapter <= p.madeChapter || e.chapter > endCh) continue;
            boolean match = switch (p.kind) {
                case "mystery" -> e.type.equals(MYSTERY_CUE) && eq(p.targetId, e.mysteryId);
                case "goal" -> (e.type.equals(GOAL_BLOCKED) || e.type.equals(GOAL_UNBLOCKED)) && eq(p.targetId, e.goalId);
                case "conflict" -> e.type.equals(CONFLICT_ESCALATE) && e.a != null && e.b != null && conflictKey(e.a, e.b).equals(p.targetId);
                default -> false;
            };
            if (match) expected.add(e.id);
        }
        return expected;
    }

    static void evaluateEngine(Story st, NarrativeEngine eng, Metrics m) {
        m.stories++; m.chapters += st.chapters; m.events += st.eventsCount;

        // payoff links
        Set<String> gotLinks = new LinkedHashSet<>();
        for (PayoffLink l : eng.payoffLinks()) gotLinks.add(l.kind + "|" + l.targetId + "|" + l.payoffEventId);
        for (String key : st.gtPayoffLinks) {
            boolean mystery = key.startsWith("mystery|");
            if (gotLinks.contains(key)) { if (mystery) m.mysteryTp++; else m.foreshadowTp++; }
            else { if (mystery) m.mysteryFn++; else m.foreshadowFn++; }
        }
        for (String key : gotLinks) {
            if (st.gtPayoffLinks.contains(key)) continue;
            if (key.startsWith("mystery|")) m.mysteryFp++; else m.foreshadowFp++;
        }

        // goals
        Map<String, String> gotGoalKeys = new LinkedHashMap<>();
        for (Goal g : eng.goals()) gotGoalKeys.put(g.id, g.character + "|" + g.kind);
        Set<String> gtGoalKeys = new LinkedHashSet<>();
        for (Map.Entry<String, GtGoal> en : st.gtGoals.entrySet()) gtGoalKeys.add(en.getKey() + "|" + en.getValue().character + "|" + en.getValue().kind);
        Set<String> engineGoalKeys = new LinkedHashSet<>();
        for (Map.Entry<String, String> en : gotGoalKeys.entrySet()) engineGoalKeys.add(en.getKey() + "|" + en.getValue());
        m.gtGoals += st.gtGoals.size();
        for (String k : gtGoalKeys) if (engineGoalKeys.contains(k)) m.goalTp++; else m.goalFn++;
        for (String k : engineGoalKeys) if (!gtGoalKeys.contains(k)) m.goalFp++;
        for (Goal g : eng.goals()) {
            GtGoal gt = st.gtGoals.get(g.id);
            if (gt != null && eq(gt.character, g.character) && eq(gt.kind, g.kind) && eq(gt.status, g.status)) m.goalStatusCorrect++;
            boolean[] claim = new boolean[1];
            evalGoalEvidence(st, g, m, claim);
            m.claimsTotal++;
            if (claim[0]) m.claimsValid++;
        }

        // conflicts
        Set<String> gtConf = st.gtConflicts.keySet();
        m.gtConflicts += gtConf.size();
        Map<String, Conflict> gotConf = new LinkedHashMap<>();
        for (Conflict c : eng.conflicts()) gotConf.put(c.key, c);
        for (String k : gtConf) if (gotConf.containsKey(k)) m.conflictTp++; else m.conflictFn++;
        for (String k : gotConf.keySet()) if (!gtConf.contains(k)) m.conflictFp++;
        for (Conflict c : eng.conflicts()) {
            GtConflict gt = st.gtConflicts.get(c.key);
            if (gt != null && eq(gt.status, c.status) && eq(gt.kind, c.kind)) m.conflictStatusCorrect++;
            boolean[] claim = new boolean[1];
            evalConflictEvidence(st, c, m, claim);
            m.claimsTotal++;
            if (claim[0]) m.claimsValid++;
        }

        // payoff link evidence claims
        for (PayoffLink l : eng.payoffLinks()) {
            NarrativeEvent e = st.byId.get(l.payoffEventId);
            boolean valid = e != null && e.type.equals(l.kind.equals("mystery") ? MYSTERY_PAYOFF : FORESHADOW_PAYOFF)
                    && st.gtPayoffLinks.contains(l.kind + "|" + l.targetId + "|" + l.payoffEventId);
            m.claimsTotal++;
            if (valid) m.claimsValid++;
        }

        // predictions
        for (NarrativePrediction p : eng.predictions()) {
            m.predTotal++;
            if (OPEN.equals(p.status)) { m.predOpen++; continue; }
            m.predResolved++;
            if (HIT.equals(p.status)) m.predHit++;
            m.brierFinalSum += p.finalBrier;
            m.brierOrigSum += p.originalBrier;
            Set<String> expected = expectedRevisionEvidence(st, p);
            Set<String> actual = new LinkedHashSet<>();
            for (PredictionRevision r : p.revisions) {
                m.revisionsTotal++;
                for (String evId : r.evidenceIds) {
                    actual.add(evId);
                    m.claimsTotal++;
                    if (evidenceRelevantToPrediction(st, p, evId)) m.claimsValid++;
                }
                boolean refute = r.reason.contains("refut") || r.reason.contains("blocked") || r.reason.contains("escalated");
                boolean support = r.reason.contains("support") || r.reason.contains("unblocked");
                if (refute || support) {
                    m.signProbes++;
                    if ((refute && r.after <= r.before + 1e-12) || (support && r.after >= r.before - 1e-12)) m.signCorrect++;
                }
            }
            for (String evId : expected) if (actual.contains(evId)) m.revisionTp++; else m.revisionFn++;
            for (String evId : actual) if (!expected.contains(evId)) m.revisionFp++;
        }

        // tension rank correlation
        double rho = spearman(eng.tensionSeries(), st.gtTension);
        m.tensionRhoSum += rho;
        m.tensionStories++;

        // future-evidence leakage scan on prediction revisions/evidence
        for (NarrativePrediction p : eng.predictions()) {
            for (PredictionRevision r : p.revisions) {
                for (String evId : r.evidenceIds) {
                    NarrativeEvent ev = st.byId.get(evId);
                    if (ev == null || ev.chapter > r.chapter || ev.chapter <= p.madeChapter) m.futureEvidenceViolations++;
                }
            }
            for (String evId : p.supportingEvidence) {
                NarrativeEvent ev = st.byId.get(evId);
                if (ev == null || ev.chapter <= p.madeChapter || ev.chapter > p.deadlineChapter) m.futureEvidenceViolations++;
            }
            for (String evId : p.refutingEvidence) {
                NarrativeEvent ev = st.byId.get(evId);
                if (ev == null || ev.chapter <= p.madeChapter || ev.chapter > p.deadlineChapter) m.futureEvidenceViolations++;
            }
        }
    }

    // ------------------------------------------------------------------ bag-of-events baseline
    static final class BagBaseline {
        final List<Double> tension = new ArrayList<>();
        final List<List<Double>> snapshots = new ArrayList<>();
        double prevDram = 0, prevDram2 = 0, prevSur = 0, prevSur2 = 0, prevStk = 0, prevStk2 = 0;

        void process(Story st) {
            for (int ch = 1; ch <= st.chapters; ch++) {
                double dramatic = 0, sur = 0, stk = 0;
                for (NarrativeEvent e : st.chapterEvents.get(ch - 1)) {
                    switch (e.type) {
                        case MYSTERY_INTRODUCED -> dramatic += 1.5;
                        case MYSTERY_CUE -> dramatic += 0.5;
                        case MYSTERY_PAYOFF -> dramatic += 1.2;
                        case FORESHADOW_PLANTED -> dramatic += 0.4;
                        case FORESHADOW_PAYOFF -> dramatic += 0.8;
                        case GOAL_BLOCKED -> dramatic += 1.0;
                        case GOAL_ACHIEVED -> dramatic += 0.7;
                        case GOAL_ABANDONED -> dramatic += 0.9;
                        case CONFLICT_START -> dramatic += 1.0;
                        case CONFLICT_ESCALATE -> dramatic += 1.2;
                        case CONFLICT_RESOLVED_EVENT -> dramatic += 0.8;
                        case SURPRISE -> { sur = Math.min(1.0, sur + Math.max(0, e.surprise)); stk = Math.min(1.0, stk + Math.max(0, e.stakes)); }
                        default -> { }
                    }
                }
                double dNorm = Math.min(1.0, dramatic / 4.0);
                double rDram = 0.55 * dNorm + 0.28 * prevDram + 0.17 * prevDram2;
                double rSur = 0.55 * sur + 0.28 * prevSur + 0.17 * prevSur2;
                double rStk = 0.55 * stk + 0.28 * prevStk + 0.17 * prevStk2;
                double t = clamp(0.45 * rDram + 0.30 * rSur + 0.25 * rStk, 0.0, 1.0);
                tension.add(t);
                snapshots.add(new ArrayList<>(tension));
                prevDram2 = prevDram; prevDram = dNorm;
                prevSur2 = prevSur; prevSur = sur;
                prevStk2 = prevStk; prevStk = stk;
            }
        }
    }

    static void evaluateBaseline(Story st, BagBaseline b, Metrics m) {
        m.stories++; m.chapters += st.chapters; m.events += st.eventsCount;
        m.gtGoals += st.gtGoals.size(); m.gtConflicts += st.gtConflicts.size();
        m.mysteryFn += st.gtMysteries.values().stream().filter(g -> g.resolved).count();
        m.foreshadowFn += st.gtForeshadows.values().stream().filter(g -> g.resolved).count();
        m.goalFn += st.gtGoals.size();
        m.conflictFn += st.gtConflicts.size();
        m.tensionRhoSum += spearman(b.tension, st.gtTension);
        m.tensionStories++;
    }

    static void prefixCheckEngine(Story st, NarrativeConfig cfg, NarrativeEngine fullRun, Metrics m) {
        for (int k = 1; k <= st.chapters; k++) {
            NarrativeEngine prefix = new NarrativeEngine(cfg);
            for (int ch = 1; ch <= k; ch++) {
                prefix.beginChapter(ch);
                for (NarrativeEvent e : st.chapterEvents.get(ch - 1)) prefix.observe(e);
                prefix.endChapter();
            }
            m.prefixChecks++;
            if (!Json.stringify(prefix.snapshot()).equals(Json.stringify(fullRun.chapterSnapshot(k)))) m.prefixMismatches++;
        }
    }

    static void prefixCheckBaseline(Story st, BagBaseline fullRun, Metrics m) {
        for (int k = 1; k <= st.chapters; k++) {
            BagBaseline prefix = new BagBaseline();
            Story cut = new Story();
            cut.id = st.id; cut.split = st.split; cut.chapters = k;
            cut.chapterEvents = st.chapterEvents.subList(0, k);
            prefix.process(cut);
            m.prefixChecks++;
            if (!Json.stringify(prefix.snapshots.get(k - 1)).equals(Json.stringify(fullRun.snapshots.get(k - 1)))) m.prefixMismatches++;
        }
    }

    // ------------------------------------------------------------------ main
    public static void main(String[] args) throws Exception {
        Path out = Path.of(args.length > 0 ? args[0] : "results/narrative/narrative_eval.json");
        List<Story> devStories = new ArrayList<>(), testStories = new ArrayList<>(), allStories = new ArrayList<>();
        for (int i = 0; i < DEV_SEEDS.length; i++) { Story s = generateStory("dev", i, DEV_SEEDS[i]); devStories.add(s); allStories.add(s); }
        for (int i = 0; i < TEST_SEEDS.length; i++) { Story s = generateStory("test", i, TEST_SEEDS[i]); testStories.add(s); allStories.add(s); }

        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("benchmark", "NarrativeBenchmark");
        meta.put("synthetic", true);
        meta.put("note", "Deterministic synthetic long-form stories generated in Java; no external corpus. Ground truth (mysteries, "
                + "foreshadows, goals, conflicts, payoff links, prediction signals) is generator-known; ground-truth tension is a "
                + "synthetic latent-state series with weights slightly different from the engine formula plus small noise.");
        meta.put("seeds", Map.of("dev", List.of(8101L, 8102L, 8103L), "test", List.of(8201L, 8202L, 8203L)));
        meta.put("variants", List.of(VARIANTS));
        Map<String, String> vdesc = new LinkedHashMap<>();
        vdesc.put("full", "all narrative mechanisms enabled");
        vdesc.put("no_foreshadow_tracker", "mystery/foreshadow tracker, payoff linking, mystery tension terms and mystery predictions disabled");
        vdesc.put("no_goal_conflict_tracker", "goal/conflict tracker, inferred goals/conflicts, goal/conflict tension terms and predictions disabled");
        vdesc.put("no_evidence_linked_prediction_revision", "predictions made and scored with original confidence; no supporting/refuting evidence revisions");
        vdesc.put("no_tension_model", "tension fixed to 0.0 for every chapter (all other mechanisms on)");
        vdesc.put("bag_of_events_baseline", "no persistent state: tension from decayed per-chapter counts of dramatic event types + surprise/stakes; no structures or predictions");
        meta.put("variant_descriptions", vdesc);
        meta.put("notes", List.of(
                "Payoff precision/recall/F1 are micro over mystery and foreshadow (target, payoff event) links; cue-only payoffs (35% of payoffs) require cue-token overlap linking.",
                "Goal F1 matches (goal id, character, kind); goal_status_accuracy is final status match among matched goals; goal_accuracy = status-correct / (GT goals + false positives).",
                "Conflict F1 matches canonical character pairs; conflict status accuracy requires status AND kind match among matched pairs.",
                "Prediction Brier uses the revised pre-outcome confidence (final_brier); prediction_brier_original uses the made-at confidence. Open predictions at story end are excluded from hit rate/Brier.",
                "Prediction revision F1 compares revision evidence ids against the observed cue/block/unblock/escalation events for that target between made chapter and resolution/deadline chapter.",
                "evidence_grounding_rate = valid evidence links / all recorded support claims (payoff links, goal/conflict evidence, prediction revision evidence). bag_of_events_baseline records 0 claims -> rate 0.0.",
                "tension_spearman is the macro mean of per-story Spearman rank correlation between engine per-chapter tension and synthetic ground-truth tension.",
                "future_info_leakage_violations = chapter-snapshot prefix mismatches + prediction evidence events dated outside the prediction's open window."));
        meta.put("story_stats", storyStats(allStories));
        root.put("meta", meta);

        Map<String, Object> variantsOut = new LinkedHashMap<>();
        Map<String, Map<String, Object>> overallFlat = new LinkedHashMap<>();
        for (String variant : VARIANTS) {
            long t0 = System.nanoTime();
            Metrics devM = new Metrics(), testM = new Metrics(), allM = new Metrics();
            for (Story st : allStories) {
                Metrics m = new Metrics();
                if (variant.equals("bag_of_events_baseline")) {
                    BagBaseline b = new BagBaseline(); b.process(st);
                    evaluateBaseline(st, b, m);
                    prefixCheckBaseline(st, b, m);
                } else {
                    NarrativeConfig cfg = NarrativeConfig.forVariant(variant);
                    NarrativeEngine eng = new NarrativeEngine(cfg).process(st.chapterEvents);
                    evaluateEngine(st, eng, m);
                    prefixCheckEngine(st, cfg, eng, m);
                }
                allM.add(m);
                if (st.split.equals("dev")) devM.add(m); else testM.add(m);
            }
            Map<String, Object> vm = new LinkedHashMap<>();
            vm.put("description", vdesc.get(variant));
            vm.put("dev", devM.toMap());
            Map<String, Object> overall = allM.toMap();
            overall.put("wall_ms", Math.round((System.nanoTime() - t0) / 1e6));
            vm.put("test", testM.toMap());
            vm.put("overall", overall);
            variantsOut.put(variant, vm);
            overallFlat.put(variant, overall);
            System.out.println(variant
                    + " payoffF1=" + overall.get("payoff_f1")
                    + " goalF1=" + overall.get("goal_f1")
                    + " goalAcc=" + overall.get("goal_accuracy")
                    + " conflictF1=" + overall.get("conflict_f1")
                    + " predResolved=" + overall.get("prediction_resolved")
                    + " hit=" + overall.get("prediction_hit_rate")
                    + " brier=" + overall.get("prediction_brier")
                    + " brierOrig=" + overall.get("prediction_brier_original")
                    + " revF1=" + overall.get("prediction_revision_f1")
                    + " ground=" + overall.get("evidence_grounding_rate")
                    + " tensionRho=" + overall.get("tension_spearman")
                    + " leak=" + overall.get("future_info_leakage_violations"));
        }
        root.put("variants", variantsOut);

        List<String> deltaKeys = List.of("payoff_precision", "payoff_recall", "payoff_f1", "goal_f1", "goal_accuracy",
                "conflict_f1", "prediction_hit_rate", "prediction_brier", "prediction_brier_original",
                "prediction_revision_f1", "evidence_grounding_rate", "tension_spearman", "future_info_leakage_violations");
        Map<String, Object> deltas = new LinkedHashMap<>();
        Map<String, Object> fullFlat = overallFlat.get("full");
        for (String v : overallFlat.keySet()) {
            if (v.equals("full")) continue;
            Map<String, Object> dm = new LinkedHashMap<>();
            for (String k : deltaKeys) {
                double a = ((Number) overallFlat.get(v).get(k)).doubleValue();
                double b = ((Number) fullFlat.get(k)).doubleValue();
                dm.put(k, round(a - b));
            }
            deltas.put(v, dm);
        }
        root.put("ablation_deltas_vs_full", deltas);

        if (out.getParent() != null) Files.createDirectories(out.getParent());
        Files.writeString(out, Json.stringify(root), StandardCharsets.UTF_8);
        System.out.println("wrote " + out);
    }

    static List<Object> storyStats(List<Story> stories) {
        List<Object> out = new ArrayList<>();
        for (Story st : stories) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", st.id); m.put("split", st.split); m.put("seed", st.seed);
            m.put("chapters", st.chapters); m.put("events", st.eventsCount);
            m.put("gt_mysteries", st.gtMysteries.size()); m.put("gt_mysteries_resolved", st.gtMysteries.values().stream().filter(x -> x.resolved).count());
            m.put("gt_foreshadows", st.gtForeshadows.size()); m.put("gt_foreshadows_resolved", st.gtForeshadows.values().stream().filter(x -> x.resolved).count());
            m.put("gt_goals", st.gtGoals.size()); m.put("gt_goals_inferred", st.gtGoals.values().stream().filter(x -> x.inferred).count());
            m.put("gt_conflicts", st.gtConflicts.size()); m.put("gt_conflicts_inferred", st.gtConflicts.values().stream().filter(x -> x.inferred).count());
            m.put("gt_payoff_links", st.gtPayoffLinks.size());
            out.add(m);
        }
        return out;
    }
}
