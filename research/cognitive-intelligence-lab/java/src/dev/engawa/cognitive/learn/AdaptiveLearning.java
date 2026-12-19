package dev.engawa.cognitive.learn;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Optional adaptive learning companion module. Subject-agnostic: concepts are arbitrary strings and
 * can represent physics, mathematics, languages or any other domain. Includes BKT, IRT, SM-2, a
 * FSRS-inspired stability/difficulty scheduler, a prerequisite concept graph, misconception memory,
 * staged hint escalation and a review planner. User direct-answer requests always take priority.
 */
public final class AdaptiveLearning {
    public static final long DAY_MS = 86_400_000L;
    private AdaptiveLearning() {}

    private static double sigmoid(double x) { return 1.0 / (1.0 + Math.exp(-Math.max(-40, Math.min(40, x)))); }
    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    private static double round(double v) { return Math.round(v * 10000.0) / 10000.0; }

    // ------------------------------------------------------------------ concept dependency graph

    public static final class ConceptGraph {
        private final Map<String, Set<String>> prereqs = new LinkedHashMap<>();
        private final Map<String, Set<String>> dependents = new LinkedHashMap<>();
        public void addConcept(String id, String... prerequisites) {
            prereqs.computeIfAbsent(id, k -> new LinkedHashSet<>());
            dependents.computeIfAbsent(id, k -> new LinkedHashSet<>());
            for (String p : prerequisites) {
                prereqs.get(id).add(p);
                dependents.computeIfAbsent(p, k -> new LinkedHashSet<>()).add(id);
                prereqs.computeIfAbsent(p, k -> new LinkedHashSet<>());
            }
        }
        public Set<String> concepts() { return prereqs.keySet(); }
        public Set<String> prerequisitesOf(String concept) { return prereqs.getOrDefault(concept, Set.of()); }
        public Set<String> dependentsOf(String concept) { return dependents.getOrDefault(concept, Set.of()); }
        public boolean hasCycle() {
            Map<String, Integer> indeg = new HashMap<>();
            for (String c : concepts()) indeg.put(c, 0);
            for (String c : concepts()) for (String p : prereqs.get(c)) indeg.merge(c, 1, Integer::sum);
            Deque<String> q = new ArrayDeque<>();
            for (String c : concepts()) if (indeg.get(c) == 0) q.add(c);
            int seen = 0;
            while (!q.isEmpty()) {
                String c = q.poll(); seen++;
                for (String d : dependents.getOrDefault(c, Set.of())) {
                    int v = indeg.merge(d, -1, Integer::sum);
                    if (v == 0) q.add(d);
                }
            }
            return seen != concepts().size();
        }
        public List<String> topologicalOrder() {
            Map<String, Integer> indeg = new HashMap<>();
            for (String c : concepts()) indeg.put(c, prereqs.get(c).size());
            List<String> ready = new ArrayList<>();
            for (String c : concepts()) if (indeg.get(c) == 0) ready.add(c);
            List<String> out = new ArrayList<>();
            while (!ready.isEmpty()) {
                ready.sort(String::compareTo);
                String c = ready.remove(0); out.add(c);
                for (String d : dependents.getOrDefault(c, Set.of())) {
                    int v = indeg.merge(d, -1, Integer::sum);
                    if (v == 0) ready.add(d);
                }
            }
            return out;
        }
        public boolean prerequisitesMet(String concept, Map<String, Double> mastery, double threshold) {
            for (String p : prereqs.getOrDefault(concept, Set.of())) if (mastery.getOrDefault(p, 0.0) < threshold) return false;
            return true;
        }
        public List<String> availableConcepts(Map<String, Double> mastery, double masteryThreshold, double masteredThreshold) {
            List<String> out = new ArrayList<>();
            for (String c : concepts()) {
                if (mastery.getOrDefault(c, 0.0) >= masteredThreshold) continue;
                if (prerequisitesMet(c, mastery, masteryThreshold)) out.add(c);
            }
            out.sort(Comparator.comparingDouble((String c) -> mastery.getOrDefault(c, 0.0)).thenComparing(c -> c));
            return out;
        }
        public Map<String, List<String>> weakPrerequisiteDiagnosis(Map<String, Double> mastery, double threshold) {
            Map<String, List<String>> out = new LinkedHashMap<>();
            for (String c : concepts()) {
                if (mastery.getOrDefault(c, 0.0) >= threshold) continue;
                List<String> gaps = new ArrayList<>();
                for (String p : prereqs.getOrDefault(c, Set.of())) if (mastery.getOrDefault(p, 0.0) < threshold) gaps.add(p);
                if (!gaps.isEmpty()) out.put(c, gaps);
            }
            return out;
        }
    }

    // ------------------------------------------------------------------ Bayesian Knowledge Tracing

    public static final class BktModel {
        public double pInit = 0.20, pLearn = 0.15, pGuess = 0.20, pSlip = 0.10;
        private final Map<String, Double> mastery = new LinkedHashMap<>();
        private final Map<String, Integer> attempts = new LinkedHashMap<>();
        public BktModel() {}
        public BktModel(double pInit, double pLearn, double pGuess, double pSlip) {
            this.pInit = pInit; this.pLearn = pLearn; this.pGuess = pGuess; this.pSlip = pSlip;
        }
        public double mastery(String concept) { return mastery.getOrDefault(concept, pInit); }
        public int attempts(String concept) { return attempts.getOrDefault(concept, 0); }
        public double predictCorrect(String concept) {
            double m = mastery(concept);
            return m * (1 - pSlip) + (1 - m) * pGuess;
        }
        public double observe(String concept, boolean correct) {
            double prior = mastery(concept);
            double num = correct ? prior * (1 - pSlip) : prior * pSlip;
            double den = correct ? prior * (1 - pSlip) + (1 - prior) * pGuess : prior * pSlip + (1 - prior) * (1 - pGuess);
            double posterior = den <= 1e-12 ? prior : num / den;
            double next = posterior + (1 - posterior) * pLearn;
            mastery.put(concept, clamp(next, 0.0, 1.0));
            attempts.merge(concept, 1, Integer::sum);
            return mastery.get(concept);
        }
        public Map<String, Double> masteryMap() { return mastery; }
    }

    // ------------------------------------------------------------------ Item Response Theory

    public static final class IrtModel {
        public static final class Item { public String id, concept; public double difficulty, discrimination; }
        public double theta = 0.0, learningRate = 0.35, priorShrink = 0.002;
        public final Map<String, Item> items = new LinkedHashMap<>();
        public void addItem(String id, String concept, double difficulty, double discrimination) {
            Item it = new Item(); it.id = id; it.concept = concept; it.difficulty = difficulty; it.discrimination = discrimination;
            items.put(id, it);
        }
        public double probCorrect(String itemId) {
            Item it = items.get(itemId); if (it == null) return 0.5;
            return sigmoid(it.discrimination * (theta - it.difficulty));
        }
        public double observe(String itemId, boolean correct) {
            Item it = items.get(itemId); if (it == null) return theta;
            double p = probCorrect(itemId);
            double y = correct ? 1.0 : 0.0;
            // stochastic gradient on log-likelihood with mild prior shrink toward 0
            theta = clamp(theta + learningRate * it.discrimination * (y - p) - priorShrink * theta, -6.0, 6.0);
            return theta;
        }
        public double expectedMastery(String concept) {
            double sum = 0; int n = 0;
            for (Item it : items.values()) if (it.concept.equals(concept)) { sum += sigmoid(it.discrimination * (theta - it.difficulty)); n++; }
            return n == 0 ? 0.5 : sum / n;
        }
    }

    // ------------------------------------------------------------------ SM-2 scheduler

    public static final class Sm2Scheduler {
        public static final class Card {
            public String concept; public double ease = 2.5, intervalDays = 0; public int repetitions = 0, lapses = 0;
            public long lastReviewedAt = 0, dueAt = 0;
            public Card(String concept) { this.concept = concept; }
        }
        public static double review(Card card, int quality, long now) {
            int q = Math.max(0, Math.min(5, quality));
            if (q < 3) {
                card.repetitions = 0; card.lapses++; card.intervalDays = 1.0;
            } else {
                card.repetitions++;
                if (card.repetitions == 1) card.intervalDays = 1.0;
                else if (card.repetitions == 2) card.intervalDays = 6.0;
                else card.intervalDays = Math.max(1.0, Math.round(card.intervalDays * card.ease * 10.0) / 10.0);
            }
            card.ease = clamp(card.ease + (0.1 - (5 - q) * (0.08 + (5 - q) * 0.02)), 1.3, 2.8);
            card.lastReviewedAt = now;
            card.dueAt = now + (long) Math.ceil(card.intervalDays) * DAY_MS;
            return card.intervalDays;
        }
    }

    // ------------------------------------------------------------------ FSRS-inspired stability scheduler

    public static final class FsrsScheduler {
        public static final class Card {
            public String concept; public double stability = 3.0, difficulty = 5.0;
            public long lastReviewedAt = 0, dueAt = 0; public int reviews = 0, lapses = 0;
            public Card(String concept) { this.concept = concept; }
        }
        public double desiredRetention = 0.90;
        public FsrsScheduler() {}
        public FsrsScheduler(double desiredRetention) { this.desiredRetention = desiredRetention; }
        /** Power-law forgetting curve used by FSRS: R(t) = (1 + t / (9S))^-1. */
        public static double retrievability(Card c, long now) {
            double elapsedDays = Math.max(0.0, (now - c.lastReviewedAt) / (double) DAY_MS);
            return 1.0 / (1.0 + elapsedDays / (9.0 * Math.max(0.2, c.stability)));
        }
        public double intervalDays(double stability) {
            double r = clamp(desiredRetention, 0.5, 0.99);
            return Math.max(1.0, 9.0 * stability * (1.0 / r - 1.0));
        }
        /** grade: 1=Again, 2=Hard, 3=Good, 4=Easy. Returns next interval in days. */
        public double review(Card c, int grade, long now) {
            int g = Math.max(1, Math.min(4, grade));
            double elapsed = c.lastReviewedAt == 0 ? 0 : Math.max(1.0, (now - c.lastReviewedAt) / (double) DAY_MS);
            double r = c.lastReviewedAt == 0 ? 0.9 : retrievability(c, now);
            double s = c.stability, d = c.difficulty;
            // difficulty: failure raises, easy lowers; mean reversion toward 5
            double dNext = d + (3 - g) * 0.85;
            dNext = clamp(0.9 * dNext + 0.1 * 5.0, 1.0, 10.0);
            double sNext;
            if (g == 1) {
                c.lapses++;
                sNext = Math.max(0.4, Math.min(s, 2.0) * (0.45 + 0.25 * (1 - r)));
            } else {
                double growth = switch (g) { case 2 -> 0.18; case 3 -> 0.65; default -> 1.05; };
                // larger gain when retrieval was hard (low R) and difficulty is lower
                sNext = s * (1.0 + growth * (1.0 + 1.3 * (1.0 - r)) * (1.0 - 0.04 * (dNext - 5.0)));
            }
            c.stability = clamp(sNext, 0.3, 3650.0);
            c.difficulty = dNext;
            c.lastReviewedAt = now; c.reviews++;
            double interval = intervalDays(c.stability);
            c.dueAt = now + (long) Math.ceil(interval) * DAY_MS;
            return interval;
        }
    }

    // ------------------------------------------------------------------ misconception memory

    public static final class MisconceptionMemory {
        private final Map<String, Map<String, Integer>> counts = new LinkedHashMap<>();
        public void record(String concept, String misconceptionTag) {
            if (concept == null || misconceptionTag == null) return;
            counts.computeIfAbsent(concept, k -> new LinkedHashMap<>()).merge(misconceptionTag, 1, Integer::sum);
        }
        public Map<String, Integer> misconceptions(String concept) {
            return new LinkedHashMap<>(counts.getOrDefault(concept, Map.of()));
        }
        public List<String> weakConcepts(int minCount) {
            List<String> out = new ArrayList<>();
            for (Map.Entry<String, Map<String, Integer>> e : counts.entrySet()) {
                int total = 0; for (int v : e.getValue().values()) total += v;
                if (total >= minCount) out.add(e.getKey());
            }
            out.sort(String::compareTo);
            return out;
        }
        public String topMisconception(String concept) {
            String best = ""; int n = -1;
            for (Map.Entry<String, Integer> e : counts.getOrDefault(concept, Map.of()).entrySet())
                if (e.getValue() > n) { n = e.getValue(); best = e.getKey(); }
            return best;
        }
        public void resolve(String concept, String misconceptionTag) {
            Map<String, Integer> m = counts.get(concept);
            if (m != null) { Integer c = m.get(misconceptionTag); if (c != null) { if (c <= 1) m.remove(misconceptionTag); else m.put(misconceptionTag, c - 1); } }
        }
        public void clear(String concept) { if (concept == null) counts.clear(); else counts.remove(concept); }
    }

    // ------------------------------------------------------------------ staged hints & direct answer

    public static final class StagedHintPolicy {
        public static final class Decision {
            public boolean revealAnswer, refused, userRequestedAnswer;
            public int stage; public String text = "", reason = "";
        }
        private final int maxStages;
        public StagedHintPolicy(int maxStages) { this.maxStages = Math.max(1, maxStages); }
        /**
         * Staged hint escalation. If the user explicitly asks for the answer, the answer is always given
         * (never refused for "learning policy" reasons); the policy only explains the option afterwards.
         */
        public Decision respond(List<String> hintStages, String directAnswer, int attemptCount, boolean userAsksDirectAnswer,
                                MisconceptionMemory misconceptions, String concept) {
            Decision d = new Decision();
            d.userRequestedAnswer = userAsksDirectAnswer;
            if (userAsksDirectAnswer) {
                d.revealAnswer = true; d.refused = false; d.reason = "direct_user_request_overrides_hint_policy";
                d.text = directAnswer == null ? "" : directAnswer;
                d.stage = Math.max(0, hintStages == null ? 0 : hintStages.size());
                return d;
            }
            d.revealAnswer = false; d.refused = false; d.reason = "staged_hint";
            List<String> hs = hintStages == null ? List.of() : hintStages;
            if (hs.isEmpty()) {
                d.stage = 0;
                d.text = "Try identifying the relevant concept before calculating."; d.reason = "no_hint_available_generic_nudge";
                return d;
            }
            int stage = Math.min(hs.size() - 1, Math.max(0, attemptCount) + Math.max(0, 0));
            // misconception-aware nudge placed first when known
            String mis = misconceptions == null || concept == null ? "" : misconceptions.topMisconception(concept);
            d.stage = stage;
            d.text = hs.get(Math.min(stage, maxStages - 1));
            if (!mis.isEmpty() && stage == 0) d.text = "Common pitfall to avoid: " + mis + ". " + d.text;
            return d;
        }
    }

    // ------------------------------------------------------------------ review planner

    public static final class ReviewPlanner {
        public static final class Suggestion {
            public String concept; public double priority; public String reason = ""; public double retrievability;
        }
        /** Combines FSRS due/retrievability with BKT mastery and prerequisite readiness. */
        public List<Suggestion> suggest(Collection<FsrsScheduler.Card> cards, BktModel bkt, ConceptGraph graph,
                                        long now, int limit, double masteryThreshold) {
            List<Suggestion> out = new ArrayList<>();
            for (FsrsScheduler.Card card : cards) {
                double r = FsrsScheduler.retrievability(card, now);
                boolean due = card.dueAt <= now;
                double mastery = bkt.mastery(card.concept);
                boolean prereqOk = graph == null || graph.prerequisitesMet(card.concept, bkt.masteryMap(), masteryThreshold);
                if (!due && r > 0.85 && mastery >= 0.8) continue;
                Suggestion s = new Suggestion(); s.concept = card.concept; s.retrievability = r;
                double overdue = Math.max(0, (now - card.dueAt) / (double) DAY_MS);
                s.priority = (1 - r) * 2.0 + Math.min(2.0, overdue * 0.15) + Math.max(0, 1 - mastery) * 1.2 + (prereqOk ? 0.15 : -0.3);
                s.reason = !due ? "early_forgetting_risk" : (r < 0.7 ? "overdue_low_retrievability" : (prereqOk ? "scheduled_due" : "prerequisite_gap"));
                out.add(s);
            }
            out.sort((a, b) -> { int c = Double.compare(b.priority, a.priority); return c != 0 ? c : a.concept.compareTo(b.concept); });
            return out.subList(0, Math.min(limit, out.size()));
        }
    }
}
