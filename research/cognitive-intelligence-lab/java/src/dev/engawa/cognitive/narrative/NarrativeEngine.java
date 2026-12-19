package dev.engawa.cognitive.narrative;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Causal narrative-understanding engine for observed chapter/scene facts only (JDK/Android-portable).
 *
 * <p>Mechanisms: (1) foreshadowing / open-mystery tracker with explicit or cue-overlap payoff linking,
 * (2) explicit and inferred character goals plus explicit/inferred conflict pairs with evidence ids,
 * (3) per-chapter narrative tension computed causally at each chapter end from the state available at
 * that point, (4) a past-prediction ledger with immutable history, evidence-linked revisions and
 * Brier/hit scoring. Every public state transition depends only on events already observed, so a
 * prefix of k chapters produces the same state as processing the full story and truncating.</p>
 */
public final class NarrativeEngine {
    public static final String ACTIVE = "active", BLOCKED = "blocked", ACHIEVED = "achieved", ABANDONED = "abandoned";
    public static final String CONFLICT_ACTIVE = "active", CONFLICT_RESOLVED = "resolved";
    public static final String OPEN = "open", HIT = "hit", MISS = "miss";

    public static final String MYSTERY_INTRODUCED = "mystery_introduced", MYSTERY_CUE = "mystery_cue", MYSTERY_PAYOFF = "mystery_payoff";
    public static final String FORESHADOW_PLANTED = "foreshadow_planted", FORESHADOW_ECHO = "foreshadow_echo", FORESHADOW_PAYOFF = "foreshadow_payoff";
    public static final String GOAL_STATED = "goal_stated", ACTION = "action", GOAL_BLOCKED = "goal_blocked",
            GOAL_UNBLOCKED = "goal_unblocked", GOAL_ACHIEVED = "goal_achieved", GOAL_ABANDONED = "goal_abandoned";
    public static final String CONFLICT_START = "conflict_start", CONFLICT_ESCALATE = "conflict_escalate",
            CONFLICT_RESOLVED_EVENT = "conflict_resolved";
    public static final String SURPRISE = "surprise";

    public final NarrativeConfig config;

    public static final class Mystery {
        public String id, label;
        public int introducedChapter;
        public double stakes = 1.0;
        public final List<String> cues = new ArrayList<>();
        public final List<String> cueEventIds = new ArrayList<>();
        public boolean resolved;
        public int resolvedChapter = -1;
        public String payoffEventId, matchedBy = "";
    }

    public static final class Foreshadow {
        public String id, label, linkedMysteryId;
        public int plantedChapter;
        public final List<String> cues = new ArrayList<>();
        public final List<String> eventIds = new ArrayList<>();
        public int echoes;
        public boolean resolved;
        public int resolvedChapter = -1;
        public String payoffEventId, matchedBy = "";
    }

    public static final class Goal {
        public String id, character, target, actionType, kind;
        public double priority;
        public String status = ACTIVE;
        public int introducedChapter, blockedCount = 0;
        public final List<String> evidenceIds = new ArrayList<>();
    }

    public static final class Conflict {
        public String key, a, b, issue, kind, resolution = "";
        public String status = CONFLICT_ACTIVE;
        public double intensity;
        public int startChapter, resolvedChapter = -1;
        public final List<String> evidenceIds = new ArrayList<>();
    }

    public static final class PayoffLink {
        public final String kind, targetId, payoffEventId, matchedBy;
        public final int chapter;
        public final double score;

        PayoffLink(String kind, String targetId, String payoffEventId, String matchedBy, int chapter, double score) {
            this.kind = kind; this.targetId = targetId; this.payoffEventId = payoffEventId;
            this.matchedBy = matchedBy; this.chapter = chapter; this.score = score;
        }
    }

    public static final class PredictionRevision {
        public final int chapter;
        public final double before, after;
        public final String reason;
        public final List<String> evidenceIds;

        PredictionRevision(int chapter, double before, double after, String reason, List<String> evidenceIds) {
            this.chapter = chapter; this.before = before; this.after = after; this.reason = reason; this.evidenceIds = evidenceIds;
        }
    }

    public static final class NarrativePrediction {
        public final String id, kind, targetId, proposition;
        public final int madeChapter, deadlineChapter;
        public final double originalConfidence;
        public double currentConfidence;
        public String status = OPEN;
        public int resolvedChapter = -1;
        public final List<String> supportingEvidence = new ArrayList<>(), refutingEvidence = new ArrayList<>();
        public final List<PredictionRevision> revisions = new ArrayList<>();
        public double finalBrier = Double.NaN, originalBrier = Double.NaN;

        NarrativePrediction(String id, String kind, String targetId, String proposition, int madeChapter, int deadlineChapter, double confidence) {
            this.id = id; this.kind = kind; this.targetId = targetId; this.proposition = proposition;
            this.madeChapter = madeChapter; this.deadlineChapter = deadlineChapter;
            this.originalConfidence = confidence; this.currentConfidence = confidence;
        }
    }

    private final Map<String, Mystery> mysteries = new LinkedHashMap<>();
    private final Map<String, Foreshadow> foreshadows = new LinkedHashMap<>();
    private final Map<String, Goal> goals = new LinkedHashMap<>();
    private final Map<String, Conflict> conflicts = new LinkedHashMap<>();
    private final Map<String, List<String>> actionHistory = new LinkedHashMap<>();
    private final Set<String> knownCharacters = new LinkedHashSet<>();
    private final Map<String, NarrativePrediction> predictions = new LinkedHashMap<>();
    private final List<String> predictionOrder = new ArrayList<>();
    private final List<PayoffLink> payoffLinks = new ArrayList<>();
    private final Map<String, NarrativeEvent> observedEvents = new LinkedHashMap<>();
    private final List<Double> tensionSeries = new ArrayList<>();
    private final List<Map<String, Object>> chapterSnapshots = new ArrayList<>();

    private int chapter = 0;
    private double surprisePrev1 = 0.0, surprisePrev2 = 0.0, stakesPrev1 = 0.0, stakesPrev2 = 0.0;
    private double curSurprise = 0.0, curStakes = 0.0;
    private int totalRevisions = 0;

    public NarrativeEngine(NarrativeConfig config) { this.config = config == null ? new NarrativeConfig() : config; }
    public NarrativeEngine() { this(new NarrativeConfig()); }
    public NarrativeEngine(String variant) { this(NarrativeConfig.forVariant(variant)); }

    static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }

    public static String conflictKey(String a, String b) {
        return a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
    }

    // ------------------------------------------------------------------ accessors
    public int currentChapter() { return chapter; }
    public Collection<Mystery> mysteries() { return mysteries.values(); }
    public Collection<Foreshadow> foreshadows() { return foreshadows.values(); }
    public Collection<Goal> goals() { return goals.values(); }
    public Collection<Conflict> conflicts() { return conflicts.values(); }
    public List<PayoffLink> payoffLinks() { return new ArrayList<>(payoffLinks); }
    public List<NarrativePrediction> predictions() {
        List<NarrativePrediction> out = new ArrayList<>();
        for (String id : predictionOrder) out.add(predictions.get(id));
        return out;
    }
    public NarrativePrediction prediction(String id) { return predictions.get(id); }
    public List<Double> tensionSeries() { return new ArrayList<>(tensionSeries); }
    public double tensionAt(int chapterNo) { return tensionSeries.get(chapterNo - 1); }
    public int revisionCount() { return totalRevisions; }
    public Collection<NarrativeEvent> observedEvents() { return observedEvents.values(); }
    public Map<String, Object> chapterSnapshot(int chapterNo) { return chapterSnapshots.get(chapterNo - 1); }
    public List<Map<String, Object>> chapterSnapshots() { return new ArrayList<>(chapterSnapshots); }

    // ------------------------------------------------------------------ chapter lifecycle
    public void beginChapter(int chapterNo) {
        if (chapterNo != chapter + 1) throw new IllegalArgumentException("chapters must be processed in order: expected " + (chapter + 1) + " got " + chapterNo);
        chapter = chapterNo;
        curSurprise = 0.0;
        curStakes = 0.0;
    }

    public void observe(NarrativeEvent e) {
        if (e == null || e.id == null) return;
        if (e.chapter == 0) e.chapter = chapter;
        if (e.chapter != chapter) throw new IllegalArgumentException("event " + e.id + " belongs to chapter " + e.chapter + " but current chapter is " + chapter);
        if (observedEvents.containsKey(e.id)) return;
        observedEvents.put(e.id, e);
        switch (e.type) {
            case MYSTERY_INTRODUCED -> onMysteryIntroduced(e);
            case MYSTERY_CUE -> onMysteryCue(e);
            case MYSTERY_PAYOFF -> onMysteryPayoff(e);
            case FORESHADOW_PLANTED -> onForeshadowPlanted(e);
            case FORESHADOW_ECHO -> onForeshadowEcho(e);
            case FORESHADOW_PAYOFF -> onForeshadowPayoff(e);
            case GOAL_STATED -> onGoalStated(e);
            case ACTION -> onAction(e);
            case GOAL_BLOCKED -> onGoalBlocked(e);
            case GOAL_UNBLOCKED -> onGoalUnblocked(e);
            case GOAL_ACHIEVED -> onGoalAchieved(e);
            case GOAL_ABANDONED -> onGoalAbandoned(e);
            case CONFLICT_START -> onConflictStart(e);
            case CONFLICT_ESCALATE -> onConflictEscalate(e);
            case CONFLICT_RESOLVED_EVENT -> onConflictResolved(e);
            case SURPRISE -> onSurprise(e);
            default -> { /* scene filler or unknown observed fact: no structural effect */ }
        }
    }

    /** Finalizes deadline misses, registers new predictions, computes this chapter's tension and snapshots state. */
    public void endChapter() {
        if (chapter <= 0) throw new IllegalStateException("beginChapter must be called first");
        // 1) deadline misses for still-open predictions
        for (String id : predictionOrder) {
            NarrativePrediction p = predictions.get(id);
            if (OPEN.equals(p.status) && p.deadlineChapter <= chapter) {
                p.status = MISS;
                p.resolvedChapter = chapter;
                p.finalBrier = p.currentConfidence * p.currentConfidence;
                p.originalBrier = p.originalConfidence * p.originalConfidence;
            }
        }
        // 2) new predictions for threads without an open prediction
        if (config.trackForeshadow) {
            for (Mystery m : mysteries.values()) {
                if (m.resolved || openPrediction("mystery", m.id) != null) continue;
                double p = clamp(0.14 + 0.035 * (chapter - m.introducedChapter) + 0.04 * Math.min(2, m.cues.size()) + 0.02 * m.stakes, 0.04, 0.88);
                addPrediction("mystery", m.id, "resolve:" + m.id, p);
            }
        }
        if (config.trackGoalConflict) {
            for (Goal g : goals.values()) {
                if ((!ACTIVE.equals(g.status) && !BLOCKED.equals(g.status)) || openPrediction("goal", g.id) != null) continue;
                double p = clamp(0.06 + 0.18 * g.priority + ("explicit".equals(g.kind) ? 0.04 : 0.0)
                        - 0.12 * g.blockedCount + (BLOCKED.equals(g.status) ? -0.03 : 0.02), 0.03, 0.90);
                addPrediction("goal", g.id, "achieve:" + g.id, p);
            }
            for (Conflict c : conflicts.values()) {
                if (!CONFLICT_ACTIVE.equals(c.status) || openPrediction("conflict", c.key) != null) continue;
                double p = clamp(0.10 + ("explicit".equals(c.kind) ? 0.10 : 0.0) - 0.08 * c.intensity, 0.03, 0.90);
                addPrediction("conflict", c.key, "resolve:" + c.key, p);
            }
        }
        // 3) causal tension from state available up to this chapter only
        double t = 0.0;
        if (config.modelTension) {
            double openStakes = 0.0;
            for (Mystery m : mysteries.values()) if (!m.resolved) openStakes += m.stakes;
            int unresolvedF = 0;
            for (Foreshadow f : foreshadows.values()) if (!f.resolved) unresolvedF++;
            double confSum = 0.0;
            for (Conflict c : conflicts.values()) if (CONFLICT_ACTIVE.equals(c.status)) confSum += c.intensity;
            int blocked = 0;
            for (Goal g : goals.values()) if (BLOCKED.equals(g.status)) blocked++;
            double mNorm = Math.min(1.0, openStakes / 6.0);
            double fNorm = Math.min(1.0, unresolvedF / 4.0);
            double cNorm = Math.min(1.0, confSum / 2.5);
            double gNorm = Math.min(1.0, blocked / 2.0);
            double rSurprise = 0.55 * curSurprise + 0.28 * surprisePrev1 + 0.17 * surprisePrev2;
            double rStakes = 0.55 * curStakes + 0.28 * stakesPrev1 + 0.17 * stakesPrev2;
            t = clamp(0.24 * mNorm + 0.14 * fNorm + 0.26 * cNorm + 0.14 * gNorm + 0.12 * rSurprise + 0.10 * rStakes, 0.0, 1.0);
        }
        tensionSeries.add(t);
        surprisePrev2 = surprisePrev1;
        surprisePrev1 = curSurprise;
        stakesPrev2 = stakesPrev1;
        stakesPrev1 = curStakes;
        chapterSnapshots.add(snapshotMap());
    }

    /** Processes a full observed story (list of chapters, each an ordered event list), returning this engine. */
    public NarrativeEngine process(List<List<NarrativeEvent>> chapters) {
        for (int i = 0; i < chapters.size(); i++) {
            beginChapter(i + 1);
            for (NarrativeEvent e : chapters.get(i)) observe(e);
            endChapter();
        }
        return this;
    }

    // ------------------------------------------------------------------ mystery / foreshadow handlers
    private static void addCue(List<String> cues, String c) {
        if (c == null) return;
        String n = c.trim().toLowerCase();
        if (!n.isEmpty() && !cues.contains(n)) cues.add(n);
    }

    private static Set<String> tokensOf(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) return out;
        for (String t : text.toLowerCase().split("[^\\p{L}\\p{N}_]+")) if (!t.isEmpty()) out.add(t);
        return out;
    }

    private static Set<String> cueSet(NarrativeEvent e) {
        Set<String> out = new LinkedHashSet<>();
        for (String c : e.cues) if (c != null && !c.trim().isEmpty()) out.add(c.trim().toLowerCase());
        out.addAll(tokensOf(e.text));
        return out;
    }

    private Mystery resolveOpenMystery(NarrativeEvent e, String explicitId) {
        if (explicitId != null && !explicitId.isEmpty()) {
            Mystery m = mysteries.get(explicitId);
            return (m != null && !m.resolved) ? m : null;
        }
        Set<String> evCues = cueSet(e);
        Mystery best = null;
        int bestScore = 0;
        for (Mystery m : mysteries.values()) {
            if (m.resolved) continue;
            int score = 0;
            for (String c : evCues) if (m.cues.contains(c)) score++;
            if (score > bestScore) { bestScore = score; best = m; }
        }
        return best;
    }

    private Foreshadow resolveOpenForeshadow(NarrativeEvent e, String explicitId) {
        if (explicitId != null && !explicitId.isEmpty()) {
            Foreshadow f = foreshadows.get(explicitId);
            return (f != null && !f.resolved) ? f : null;
        }
        Set<String> evCues = cueSet(e);
        Foreshadow best = null;
        int bestScore = 0;
        for (Foreshadow f : foreshadows.values()) {
            if (f.resolved) continue;
            int score = 0;
            for (String c : evCues) if (f.cues.contains(c)) score++;
            if (score > bestScore) { bestScore = score; best = f; }
        }
        return best;
    }

    private void onMysteryIntroduced(NarrativeEvent e) {
        if (!config.trackForeshadow || e.mysteryId == null || mysteries.containsKey(e.mysteryId)) return;
        Mystery m = new Mystery();
        m.id = e.mysteryId;
        m.label = e.text == null ? e.mysteryId : e.text;
        m.introducedChapter = chapter;
        m.stakes = e.stakes > 0 ? e.stakes : 1.0;
        for (String c : e.cues) addCue(m.cues, c);
        m.cueEventIds.add(e.id);
        mysteries.put(m.id, m);
    }

    private void onMysteryCue(NarrativeEvent e) {
        if (!config.trackForeshadow) return;
        Mystery m = resolveOpenMystery(e, e.mysteryId);
        if (m == null) return;
        boolean refute = "refute".equalsIgnoreCase(e.polarity) || "red_herring".equalsIgnoreCase(e.polarity);
        if (!m.cueEventIds.contains(e.id)) m.cueEventIds.add(e.id);
        if (!refute) for (String c : e.cues) addCue(m.cues, c);
        NarrativePrediction p = openPrediction("mystery", m.id);
        if (p != null && config.revisePredictions) {
            double strength = Math.max(0.3, e.strength);
            if (refute) {
                p.refutingEvidence.add(e.id);
                revise(p, -0.12 * strength, "refuting_cue:" + e.id, e.id);
            } else {
                p.supportingEvidence.add(e.id);
                revise(p, +0.07 * strength, "supporting_cue:" + e.id, e.id);
            }
        }
    }

    private void onMysteryPayoff(NarrativeEvent e) {
        if (!config.trackForeshadow) return;
        Mystery m = resolveOpenMystery(e, e.mysteryId);
        if (m == null) return;
        boolean explicit = e.mysteryId != null && !e.mysteryId.isEmpty();
        m.resolved = true;
        m.resolvedChapter = chapter;
        m.payoffEventId = e.id;
        m.matchedBy = explicit ? "explicit" : "cue_overlap";
        if (!m.cueEventIds.contains(e.id)) m.cueEventIds.add(e.id);
        payoffLinks.add(new PayoffLink("mystery", m.id, e.id, m.matchedBy, chapter, 1.0));
        resolvePrediction("mystery", m.id, true);
    }

    private void onForeshadowPlanted(NarrativeEvent e) {
        if (!config.trackForeshadow || e.foreshadowId == null || foreshadows.containsKey(e.foreshadowId)) return;
        Foreshadow f = new Foreshadow();
        f.id = e.foreshadowId;
        f.label = e.text == null ? e.foreshadowId : e.text;
        f.linkedMysteryId = e.linkedMysteryId;
        f.plantedChapter = chapter;
        for (String c : e.cues) addCue(f.cues, c);
        f.eventIds.add(e.id);
        foreshadows.put(f.id, f);
    }

    private void onForeshadowEcho(NarrativeEvent e) {
        if (!config.trackForeshadow) return;
        Foreshadow f = resolveOpenForeshadow(e, e.foreshadowId);
        if (f == null) return;
        f.echoes++;
        f.eventIds.add(e.id);
        for (String c : e.cues) addCue(f.cues, c);
    }

    private void onForeshadowPayoff(NarrativeEvent e) {
        if (!config.trackForeshadow) return;
        Foreshadow f = resolveOpenForeshadow(e, e.foreshadowId);
        if (f == null) return;
        boolean explicit = e.foreshadowId != null && !e.foreshadowId.isEmpty();
        f.resolved = true;
        f.resolvedChapter = chapter;
        f.payoffEventId = e.id;
        f.matchedBy = explicit ? "explicit" : "cue_overlap";
        f.eventIds.add(e.id);
        payoffLinks.add(new PayoffLink("foreshadow", f.id, e.id, f.matchedBy, chapter, 1.0));
    }

    // ------------------------------------------------------------------ goal / conflict handlers
    private Goal findExplicitGoal(String character, String actionType, String target) {
        for (Goal g : goals.values()) {
            if ("explicit".equals(g.kind) && eq(g.character, character) && eq(g.actionType, actionType) && eq(g.target, target)) return g;
        }
        return null;
    }

    private static boolean eq(String a, String b) { return a == null ? b == null : a.equals(b); }

    private void onGoalStated(NarrativeEvent e) {
        if (!config.trackGoalConflict || e.goalId == null || goals.containsKey(e.goalId)) return;
        Goal g = new Goal();
        g.id = e.goalId;
        g.character = e.character;
        g.target = e.target;
        g.actionType = e.actionType;
        g.kind = "explicit";
        g.priority = e.priority > 0 ? e.priority : 0.5;
        g.introducedChapter = chapter;
        g.status = ACTIVE;
        g.evidenceIds.add(e.id);
        goals.put(g.id, g);
        if (e.character != null) knownCharacters.add(e.character);
    }

    private void onAction(NarrativeEvent e) {
        if (!config.trackGoalConflict || e.character == null || e.actionType == null || e.target == null) return;
        knownCharacters.add(e.character);
        Goal explicit = findExplicitGoal(e.character, e.actionType, e.target);
        if (explicit != null) {
            if (!explicit.evidenceIds.contains(e.id)) explicit.evidenceIds.add(e.id);
            return;
        }
        String key = e.character + "|" + e.actionType + "|" + e.target;
        List<String> acts = actionHistory.computeIfAbsent(key, k -> new ArrayList<>());
        acts.add(e.id);
        if (acts.size() >= 2) {
            String igid = "inferred:" + e.character + ":" + e.actionType + ":" + e.target;
            Goal g = goals.get(igid);
            if (g == null) {
                g = new Goal();
                g.id = igid;
                g.character = e.character;
                g.target = e.target;
                g.actionType = e.actionType;
                g.kind = "inferred";
                g.priority = Math.min(0.65, 0.45 + 0.05 * acts.size());
                g.introducedChapter = chapter;
                g.status = ACTIVE;
                for (String a : acts) if (!g.evidenceIds.contains(a)) g.evidenceIds.add(a);
                goals.put(igid, g);
            } else if (!g.evidenceIds.contains(e.id)) {
                g.evidenceIds.add(e.id);
            }
        }
    }

    private void onGoalBlocked(NarrativeEvent e) {
        if (!config.trackGoalConflict) return;
        Goal g = goals.get(e.goalId);
        if (g == null || ACHIEVED.equals(g.status) || ABANDONED.equals(g.status)) return;
        g.status = BLOCKED;
        g.blockedCount++;
        if (!g.evidenceIds.contains(e.id)) g.evidenceIds.add(e.id);
        NarrativePrediction p = openPrediction("goal", g.id);
        if (p != null && config.revisePredictions) {
            p.refutingEvidence.add(e.id);
            revise(p, -0.12 * Math.max(0.3, e.strength), "goal_blocked:" + e.id, e.id);
        }
        String by = e.by;
        if (by != null && !by.isEmpty() && knownCharacters.contains(by) && g.character != null && !by.equals(g.character)) {
            String key = conflictKey(g.character, by);
            Conflict c = conflicts.get(key);
            if (c == null) {
                int idx = key.indexOf('|');
                c = new Conflict();
                c.key = key;
                c.a = key.substring(0, idx);
                c.b = key.substring(idx + 1);
                c.issue = g.target;
                c.kind = "inferred";
                c.status = CONFLICT_ACTIVE;
                c.startChapter = chapter;
                c.intensity = clamp(0.45 + 0.30 * g.priority, 0.2, 0.9);
                c.evidenceIds.add(e.id);
                conflicts.put(key, c);
            } else if (!c.evidenceIds.contains(e.id)) {
                c.evidenceIds.add(e.id);
            }
        }
    }

    private void onGoalUnblocked(NarrativeEvent e) {
        if (!config.trackGoalConflict) return;
        Goal g = goals.get(e.goalId);
        if (g == null || !BLOCKED.equals(g.status)) return;
        g.status = ACTIVE;
        g.blockedCount = Math.max(0, g.blockedCount - 1);
        if (!g.evidenceIds.contains(e.id)) g.evidenceIds.add(e.id);
        NarrativePrediction p = openPrediction("goal", g.id);
        if (p != null && config.revisePredictions) {
            p.supportingEvidence.add(e.id);
            revise(p, +0.07 * Math.max(0.3, e.strength), "goal_unblocked:" + e.id, e.id);
        }
    }

    private void onGoalAchieved(NarrativeEvent e) {
        if (!config.trackGoalConflict) return;
        Goal g = goals.get(e.goalId);
        if (g == null) return;
        g.status = ACHIEVED;
        if (!g.evidenceIds.contains(e.id)) g.evidenceIds.add(e.id);
        resolvePrediction("goal", g.id, true);
    }

    private void onGoalAbandoned(NarrativeEvent e) {
        if (!config.trackGoalConflict) return;
        Goal g = goals.get(e.goalId);
        if (g == null) return;
        g.status = ABANDONED;
        if (!g.evidenceIds.contains(e.id)) g.evidenceIds.add(e.id);
        resolvePrediction("goal", g.id, false);
    }

    private void onConflictStart(NarrativeEvent e) {
        if (!config.trackGoalConflict || e.a == null || e.b == null || e.a.equals(e.b)) return;
        knownCharacters.add(e.a);
        knownCharacters.add(e.b);
        String key = conflictKey(e.a, e.b);
        int idx = key.indexOf('|');
        Conflict c = conflicts.get(key);
        if (c == null) {
            c = new Conflict();
            c.key = key;
            c.a = key.substring(0, idx);
            c.b = key.substring(idx + 1);
            c.issue = e.issue;
            c.kind = "explicit";
            c.status = CONFLICT_ACTIVE;
            c.startChapter = chapter;
            c.intensity = clamp(e.intensity > 0 ? e.intensity : 0.5, 0.05, 1.0);
            c.evidenceIds.add(e.id);
            conflicts.put(key, c);
        } else {
            c.kind = "explicit";
            if (e.intensity > c.intensity) c.intensity = clamp(e.intensity, 0.05, 1.0);
            if (!c.evidenceIds.contains(e.id)) c.evidenceIds.add(e.id);
            if (CONFLICT_RESOLVED.equals(c.status)) { c.status = CONFLICT_ACTIVE; c.resolvedChapter = -1; }
        }
    }

    private void onConflictEscalate(NarrativeEvent e) {
        if (!config.trackGoalConflict || e.a == null || e.b == null) return;
        String key = conflictKey(e.a, e.b);
        Conflict c = conflicts.get(key);
        if (c == null) return;
        c.intensity = clamp(e.intensity > 0 ? Math.max(c.intensity, e.intensity) : Math.min(1.0, c.intensity + 0.1), 0.05, 1.0);
        if (!c.evidenceIds.contains(e.id)) c.evidenceIds.add(e.id);
        NarrativePrediction p = openPrediction("conflict", c.key);
        if (p != null && config.revisePredictions) {
            p.refutingEvidence.add(e.id);
            revise(p, -0.10 * Math.max(0.3, e.strength), "conflict_escalated:" + e.id, e.id);
        }
    }

    private void onConflictResolved(NarrativeEvent e) {
        if (!config.trackGoalConflict || e.a == null || e.b == null) return;
        String key = conflictKey(e.a, e.b);
        Conflict c = conflicts.get(key);
        if (c == null) return;
        c.status = CONFLICT_RESOLVED;
        c.resolvedChapter = chapter;
        c.resolution = e.resolution == null ? "" : e.resolution;
        if (!c.evidenceIds.contains(e.id)) c.evidenceIds.add(e.id);
        resolvePrediction("conflict", c.key, true);
    }

    private void onSurprise(NarrativeEvent e) {
        double s = e.surprise > 0 ? e.surprise : e.magnitude;
        curSurprise = Math.min(1.0, curSurprise + Math.max(0.0, s));
        curStakes = Math.min(1.0, curStakes + Math.max(0.0, e.stakes));
    }

    // ------------------------------------------------------------------ predictions
    private NarrativePrediction openPrediction(String kind, String targetId) {
        for (String id : predictionOrder) {
            NarrativePrediction p = predictions.get(id);
            if (OPEN.equals(p.status) && p.kind.equals(kind) && p.targetId.equals(targetId)) return p;
        }
        return null;
    }

    private void addPrediction(String kind, String targetId, String proposition, double probability) {
        String id = "pred|" + kind + "|" + targetId + "|" + chapter;
        NarrativePrediction p = new NarrativePrediction(id, kind, targetId, proposition, chapter, chapter + 2, probability);
        predictions.put(id, p);
        predictionOrder.add(id);
    }

    private void revise(NarrativePrediction p, double delta, String reason, String evidenceId) {
        double before = p.currentConfidence;
        double after = clamp(before + delta, 0.03, 0.97);
        p.currentConfidence = after;
        p.revisions.add(new PredictionRevision(chapter, before, after, reason, List.of(evidenceId)));
        totalRevisions++;
    }

    private void resolvePrediction(String kind, String targetId, boolean occurred) {
        NarrativePrediction p = openPrediction(kind, targetId);
        if (p == null) return;
        p.status = occurred ? HIT : MISS;
        p.resolvedChapter = chapter;
        double y = occurred ? 1.0 : 0.0;
        p.finalBrier = (p.currentConfidence - y) * (p.currentConfidence - y);
        p.originalBrier = (p.originalConfidence - y) * (p.originalConfidence - y);
    }

    // ------------------------------------------------------------------ snapshots
    public Map<String, Object> snapshot() { return snapshotMap(); }

    private Map<String, Object> snapshotMap() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("chapter", chapter);
        Map<String, Object> ms = new LinkedHashMap<>();
        for (Mystery m : mysteries.values()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("resolved", m.resolved);
            x.put("resolved_chapter", m.resolvedChapter);
            x.put("payoff_event_id", m.payoffEventId);
            x.put("matched_by", m.matchedBy);
            x.put("cues", new ArrayList<>(m.cues));
            x.put("cue_event_ids", new ArrayList<>(m.cueEventIds));
            ms.put(m.id, x);
        }
        s.put("mysteries", ms);
        Map<String, Object> fs = new LinkedHashMap<>();
        for (Foreshadow f : foreshadows.values()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("resolved", f.resolved);
            x.put("resolved_chapter", f.resolvedChapter);
            x.put("payoff_event_id", f.payoffEventId);
            x.put("matched_by", f.matchedBy);
            x.put("echoes", f.echoes);
            x.put("cues", new ArrayList<>(f.cues));
            x.put("event_ids", new ArrayList<>(f.eventIds));
            fs.put(f.id, x);
        }
        s.put("foreshadows", fs);
        Map<String, Object> gs = new LinkedHashMap<>();
        for (Goal g : goals.values()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("character", g.character);
            x.put("target", g.target);
            x.put("action_type", g.actionType);
            x.put("kind", g.kind);
            x.put("status", g.status);
            x.put("priority", g.priority);
            x.put("blocked_count", g.blockedCount);
            x.put("introduced_chapter", g.introducedChapter);
            x.put("evidence_ids", new ArrayList<>(g.evidenceIds));
            gs.put(g.id, x);
        }
        s.put("goals", gs);
        Map<String, Object> cs = new LinkedHashMap<>();
        for (Conflict c : conflicts.values()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("key", c.key);
            x.put("kind", c.kind);
            x.put("status", c.status);
            x.put("intensity", c.intensity);
            x.put("start_chapter", c.startChapter);
            x.put("resolved_chapter", c.resolvedChapter);
            x.put("resolution", c.resolution);
            x.put("evidence_ids", new ArrayList<>(c.evidenceIds));
            cs.put(c.key, x);
        }
        s.put("conflicts", cs);
        List<Object> links = new ArrayList<>();
        for (PayoffLink l : payoffLinks) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("kind", l.kind); x.put("target_id", l.targetId); x.put("payoff_event_id", l.payoffEventId);
            x.put("matched_by", l.matchedBy); x.put("chapter", l.chapter);
            links.add(x);
        }
        s.put("payoff_links", links);
        Map<String, Object> ps = new LinkedHashMap<>();
        for (String id : predictionOrder) {
            NarrativePrediction p = predictions.get(id);
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("kind", p.kind);
            x.put("target_id", p.targetId);
            x.put("proposition", p.proposition);
            x.put("made_chapter", p.madeChapter);
            x.put("deadline_chapter", p.deadlineChapter);
            x.put("original_confidence", p.originalConfidence);
            x.put("current_confidence", p.currentConfidence);
            x.put("status", p.status);
            x.put("resolved_chapter", p.resolvedChapter);
            List<Object> revs = new ArrayList<>();
            for (PredictionRevision r : p.revisions) {
                Map<String, Object> rm = new LinkedHashMap<>();
                rm.put("chapter", r.chapter); rm.put("before", r.before); rm.put("after", r.after);
                rm.put("reason", r.reason); rm.put("evidence_ids", new ArrayList<>(r.evidenceIds));
                revs.add(rm);
            }
            x.put("revisions", revs);
            x.put("supporting_evidence", new ArrayList<>(p.supportingEvidence));
            x.put("refuting_evidence", new ArrayList<>(p.refutingEvidence));
            x.put("final_brier", p.finalBrier);
            x.put("original_brier", p.originalBrier);
            ps.put(p.id, x);
        }
        s.put("predictions", ps);
        s.put("tension", new ArrayList<>(tensionSeries));
        s.put("revision_count", totalRevisions);
        return s;
    }
}
