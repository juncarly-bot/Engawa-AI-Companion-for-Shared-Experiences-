package dev.engawa.episodic;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Grounding / answerability verifier, separate from retrieval relevance.
 *
 * <p>It receives the reranked top candidates and the {@link QueryAnalysis}; it decides whether the retrieved
 * evidence actually supports answering the question (anchors, numbers/counters, subject binding, provenance,
 * negation, answer-type evidence, alternatives, ambiguity and contradiction), or whether the engine must abstain.
 * Retrieval relevance alone never authorises an answer.</p>
 */
public final class GroundingVerifier {
    private GroundingVerifier() {}

    public static final class Candidate {
        public MemoryRecord rec;
        public Set<String> keys = new HashSet<>();
        public double rankScore;
        public double coverage;
        public boolean valid;
        public boolean numericEvidence;
        public boolean durationEvidence;
        public boolean negated;
        public String sessionKey = "";
        public String subjectKey = ""; // normalized speaker/person for entity-ambiguity checks
        public Set<String> numericKeys = new HashSet<>();
        public Set<String> eids = new HashSet<>();
        public String textNorm = "";
    }

    public static final class Context {
        public EngineConfig cfg;
        public Stage2Text.Config tc;
        public long now;
        public String explicitWork = "";
        public String explicitPersonId = "";
        public Map<String, Set<String>> personIdsByName = new HashMap<>();
        public boolean spontaneous;
    }

    public static final class Decision {
        public boolean abstain;
        public String reason = "grounded";
        public double coverage;
        public double bestSingleCoverage;
        public double unionCoverage;
        public int supportCount;
        public int matchedHard;
        public int totalHard;
        public List<String> missingHard = new ArrayList<>();
        public List<Long> supportingIds = new ArrayList<>();
    }

    public static Candidate candidate(MemoryRecord rec, Set<String> keys, double rankScore, Stage2Text.Config tc) {
        Candidate c = new Candidate();
        c.rec = rec;
        c.keys = keys;
        c.rankScore = rankScore;
        c.negated = Tokens.hasNegation(rec.text);
        c.sessionKey = sessionKeyOf(rec);
        c.subjectKey = Stage2Text.normalizeBase(rec.person == null ? "" : rec.person).strip();
        c.textNorm = Stage2Text.normalizeIndex(rec.text, tc);
        for (String k : keys) {
            if (k.startsWith("num:") || k.startsWith("counter:")) c.numericKeys.add(k);
        }
        if (rec.tags != null) for (String t : rec.tags) if (t.startsWith("eid:")) c.eids.add(t);
        c.numericEvidence = !c.numericKeys.isEmpty() || containsEnglishNumberWord(keys);
        boolean timeUnit = false;
        for (String k : keys) {
            if (k.startsWith("counter:")) {
                String low = k.toLowerCase(Locale.ROOT);
                for (String u : new String[]{"|year", "|month", "|week", "|day", "|hour", "|minute", "|second", "|?", "|?", "|?", "|??", "|?", "|?", "|?"}) {
                    if (low.endsWith(u)) { timeUnit = true; break; }
                }
            }
            if (timeUnit) break;
            if (k.equals("year") || k.equals("years") || k.equals("month") || k.equals("months") || k.equals("week") || k.equals("weeks")
                    || k.equals("day") || k.equals("days") || k.equals("hour") || k.equals("hours") || k.equals("minute") || k.equals("minutes")
                    || k.equals("second") || k.equals("seconds") || k.equals("?") || k.equals("?") || k.equals("?") || k.equals("??")
                    || k.equals("?") || k.equals("?") || k.equals("?")) timeUnit = true;
        }
        c.durationEvidence = c.numericEvidence && timeUnit;
        return c;
    }

    private static boolean containsEnglishNumberWord(Set<String> keys) {
        for (String w : new String[]{"zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
                "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty",
                "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety", "hundred", "thousand", "dozen",
                "double", "triple", "twice", "thrice", "half", "quarter", "several", "couple", "few", "percent"}) {
            if (keys.contains(w)) return true;
        }
        return false;
    }

    public static String sessionKeyOf(MemoryRecord rec) {
        if (rec == null) return "";
        if (rec.sourceRef != null && !rec.sourceRef.isEmpty()) {
            int i = rec.sourceRef.indexOf('|');
            return i > 0 ? rec.sourceRef.substring(0, i) : rec.sourceRef;
        }
        if (rec.tags != null) for (String t : rec.tags) if (t.startsWith("sess:")) return t.substring(5);
        return "";
    }

    private static boolean containsSubjectName(Candidate c, String name) {
        String nn = Stage2Text.normalizeBase(name).strip();
        if (nn.isEmpty()) return true;
        if (!c.subjectKey.isEmpty() && (c.subjectKey.equals(nn) || c.subjectKey.contains(nn) || nn.contains(c.subjectKey))) return true;
        String tn = Stage2Text.normalizeIndex(c.rec.text + " " + c.rec.work + " " + c.rec.person, Stage2Text.Config.full());
        return tn.contains(nn);
    }

    private static boolean subjectValid(Candidate c, QueryAnalysis qa, Stage2Text.Config tc) {
        // Named speaker binding (e.g., LoCoMo adversarial subject swap)
        if (qa.subjectNames != null && !qa.subjectNames.isEmpty()) {
            boolean ok = false;
            if (c.subjectKey.isEmpty()) ok = true; // dataset without speaker labels (e.g., LongMemEval)
            else {
                for (String s : qa.subjectNames) if (containsSubjectName(c, s)) { ok = true; break; }
            }
            if (!ok) return false;
        }
        return true;
    }

    private static boolean evidenceAllowed(Candidate c, QueryAnalysis qa, Context ctx) {
        MemoryRecord r = c.rec;
        if (r.status == MemoryRecord.Status.RETRACTED) return false;
        boolean uncertainAllowed = qa.asksUncertain || qa.asksPrediction || qa.intent == QueryAnalysis.Intent.PREDICTION_QUERY
                || qa.intent == QueryAnalysis.Intent.OPEN_ITEM || qa.intent == QueryAnalysis.Intent.ASSISTANT_CONTENT || qa.assistantContentCue;
        if (qa.userSubject && !uncertainAllowed && qa.intent != QueryAnalysis.Intent.PREFERENCE) {
            if (r.provenance == MemoryRecord.Provenance.AI_INFERRED) return false;
        }
        boolean allowAI = uncertainAllowed
                || (r.layer == MemoryRecord.Layer.PREDICTION && qa.asksPrediction)
                || (!qa.userSubject && qa.topicCue && qa.intent == QueryAnalysis.Intent.FACT
                    && qa.answerType == QueryAnalysis.AnswerType.NONE && !qa.negation);
        if (qa.intent == QueryAnalysis.Intent.PREFERENCE && r.provenance == MemoryRecord.Provenance.AI_INFERRED) allowAI = false;
        if (!allowAI && r.provenance == MemoryRecord.Provenance.AI_INFERRED) {
            // AI guesses/suggestions are not factual user evidence. They are allowed only for questions explicitly
            // about assistant content/predictions/uncertainty, or open topical exploration (and then labelled).
            return false;
        }
        if (!uncertainAllowed && r.confidence < ctx.cfg.groundingLowConfidence) return false;
        // current questions should not be supported by expired state rows
        long now = ctx.now;
        if (!qa.pastCue && r.status == MemoryRecord.Status.ACTIVE && r.validTo > 0 && r.validTo <= now) return false;
        return true;
    }

    private static double termIdf(QueryAnalysis.Term t, int n) {
        // df is filled by caller into t.idf temporarily as weight after computing df; here kept for standalone use.
        return t.idf;
    }

    private static boolean matchesAny(Candidate c, List<QueryAnalysis.Term> terms) {
        for (QueryAnalysis.Term t : terms) if (t.matches(c.keys::contains)) return true;
        return false;
    }

    private static double coverageOf(Set<QueryAnalysis.Term> terms, Set<String> matchedIds, double totalWeight) {
        if (totalWeight <= 1e-9) return 1.0;
        double w = 0;
        for (QueryAnalysis.Term t : terms) if (matchedIds.contains(t.id())) w += t.weight;
        return w / totalWeight;
    }

    private static double coverageFor(Candidate c, List<QueryAnalysis.Term> terms, double totalWeight, Set<String> matchedOut) {
        if (totalWeight <= 1e-9) return 1.0;
        double w = 0;
        for (QueryAnalysis.Term t : terms) {
            if (t.matches(c.keys::contains)) {
                w += t.weight;
                if (matchedOut != null) matchedOut.add(t.id());
            }
        }
        return w / totalWeight;
    }

    private static void assignWeights(QueryAnalysis qa, List<Candidate> candidates) {
        int n = Math.max(1, candidates.size());
        Set<QueryAnalysis.Term> all = new LinkedHashSet<>();
        all.addAll(qa.terms);
        for (QueryAnalysis.Alternative a : qa.alternatives) all.addAll(a.terms);
        for (QueryAnalysis.Term t : all) {
            int df = 0;
            for (Candidate c : candidates) if (t.matches(c.keys::contains)) df++;
            t.df = df;
            t.rare = df == 0 && !t.hard && t.kind.equals("focus") && t.channelWeight >= 0.9;
            t.idf = Math.log(1.0 + (n - df + 0.5) / (df + 0.5));
            t.weight = Math.max(0.05, t.idf) * Math.max(0.1, t.channelWeight);
        }
    }

    private static double sumWeights(List<QueryAnalysis.Term> terms) {
        double s = 0; for (QueryAnalysis.Term t : terms) s += t.weight; return s;
    }

    private static double bestUnionCoverage(List<Candidate> valid, List<QueryAnalysis.Term> terms, double totalWeight, double minMemberCoverage) {
        if (terms.isEmpty() || totalWeight <= 1e-9) return 1.0;
        // single records
        double best = 0;
        for (Candidate c : valid) best = Math.max(best, coverageFor(c, terms, totalWeight, null));
        // same-session clusters of contributing records
        Map<String, List<Candidate>> groups = new LinkedHashMap<>();
        for (Candidate c : valid) {
            String k = c.sessionKey.isEmpty() ? "#" + c.rec.id : c.sessionKey;
            groups.computeIfAbsent(k, x -> new ArrayList<>()).add(c);
        }
        for (List<Candidate> g : groups.values()) {
            if (g.size() < 2) continue;
            Set<String> union = new LinkedHashSet<>();
            int contributors = 0;
            for (Candidate c : g) {
                double cov = coverageFor(c, terms, totalWeight, null);
                if (cov >= minMemberCoverage || cov > 0) {
                    // only records with meaningful individual overlap can contribute
                    if (cov >= minMemberCoverage) { contributors++; coverageFor(c, terms, totalWeight, union); }
                }
            }
            if (contributors >= 2) {
                best = Math.max(best, coverageOf(new LinkedHashSet<>(terms), union, totalWeight));
            }
        }
        return best;
    }

    public static Decision verify(QueryAnalysis qa, List<Candidate> candidates, Context ctx) {
        Decision d = new Decision();
        EngineConfig cfg = ctx.cfg;
        if (!cfg.enableAbstention) return d;
        if (candidates == null || candidates.isEmpty()) {
            d.abstain = true; d.reason = "no_candidates"; return d;
        }
        if (qa.speculationDemand) {
            d.abstain = true; d.reason = "unsupported_speculation"; return d;
        }
        assignWeights(qa, candidates);
        Set<QueryAnalysis.Term> allTerms = new LinkedHashSet<>(qa.terms);
        double totalWeight = sumWeights(qa.terms);
        d.totalHard = 0;
        for (QueryAnalysis.Term t : qa.terms) if (t.hard) d.totalHard++;

        List<Candidate> valid = new ArrayList<>();
        for (Candidate c : candidates) {
            c.valid = evidenceAllowed(c, qa, ctx) && subjectValid(c, qa, ctx.tc);
            if (c.valid) valid.add(c);
        }
        if (valid.isEmpty()) {
            d.abstain = true; d.reason = "no_valid_evidence"; return d;
        }

        // unmatched rare focus terms (df == 0 in the candidate pool) indicate a substituted/missing entity
        for (QueryAnalysis.Term t : qa.terms) {
            if (false && t.rare) {
                boolean any = false;
                for (Candidate c : valid) if (t.matches(c.keys::contains)) { any = true; break; }
                if (!any) {
                    d.abstain = true; d.reason = "missing_rare_focus:" + t.surface; d.supportCount = 0;
                    d.coverage = 0; d.bestSingleCoverage = 0; d.unionCoverage = 0;
                    return d;
                }
            }
        }

        // preference / recommendation requests: partial memory is useful; do not demand direct coverage of the
        // request wording or proper-name anchors (which usually do not overlap with the preference statement).
        if (qa.intent == QueryAnalysis.Intent.PREFERENCE) {
            d.abstain = false; d.reason = "preference_partial_memory"; d.supportCount = valid.size();
            d.coverage = 1.0; d.bestSingleCoverage = 1.0; d.unionCoverage = 1.0;
            for (Candidate c : valid) d.supportingIds.add(c.rec.id);
            return d;
        }

        // global hard-anchor support (quoted terms, numbers, counters, named entities, people)
        for (QueryAnalysis.Term t : qa.terms) {
            if (!t.hard) continue;
            boolean any = false;
            for (Candidate c : valid) if (t.matches(c.keys::contains)) { any = true; break; }
            if (any) d.matchedHard++;
            else {
                d.missingHard.add(t.kind + ":" + t.display);
            }
        }
        if (!d.missingHard.isEmpty()) {
            d.abstain = true;
            d.reason = "missing_anchor:" + d.missingHard.get(0);
            d.coverage = 0; d.bestSingleCoverage = 0; d.unionCoverage = 0;
            return d;
        }

        // individual coverage
        double bestSingle = 0;
        for (Candidate c : valid) {
            Set<String> m = new LinkedHashSet<>();
            c.coverage = coverageFor(c, qa.terms, totalWeight, m);
            if (c.coverage > bestSingle) bestSingle = c.coverage;
        }
        double bestCluster = bestUnionCoverage(valid, qa.terms, totalWeight, Math.min(0.25, cfg.groundingMinSoftCoverage * 0.6));
        Set<String> unionMatched = new LinkedHashSet<>();
        List<Candidate> contributors = new ArrayList<>();
        double memberMin = Math.min(0.28, Math.max(0.19, cfg.groundingMinSoftCoverage * 0.68));
        for (Candidate c : valid) {
            double cov = coverageFor(c, qa.terms, totalWeight, null);
            if (cov >= memberMin || matchesAny(c, hardTerms(qa))) {
                contributors.add(c);
                coverageFor(c, qa.terms, totalWeight, unionMatched);
            }
        }
        double unionCov = coverageOf(allTerms, unionMatched, totalWeight);
        d.bestSingleCoverage = bestSingle;
        d.unionCoverage = unionCov;
        d.coverage = Math.max(bestCluster, qa.multiSessionIntent ? unionCov : 0);

        // alternatives (question decomposition): ALL requires each alternative to be supported; ANY requires one.
        if (qa.alternatives.size() >= 2 && !"NONE".equals(qa.alternativeMode)) {
            boolean allOk = "ALL".equals(qa.alternativeMode);
            int solid = 0;
            boolean anyOk = false;
            for (QueryAnalysis.Alternative a : qa.alternatives) {
                if (a.terms.isEmpty()) { solid++; anyOk = true; continue; }
                double aw = sumWeights(a.terms);
                double aBest = 0;
                for (Candidate c : valid) {
                    double cov = coverageFor(c, a.terms, aw, null);
                    if (cov > aBest) aBest = cov;
                }
                // allow alternative support across multiple sessions when the question asks for a total/order
                if (qa.multiSessionIntent) {
                    Set<String> u = new LinkedHashSet<>();
                    for (Candidate c : valid) coverageFor(c, a.terms, aw, u);
                    aBest = Math.max(aBest, coverageOf(new LinkedHashSet<>(a.terms), u, aw));
                }
                boolean ok = aBest >= Math.min(cfg.groundingMinCoverage, Math.max(0.24, cfg.groundingMinSoftCoverage));
                if (ok) { solid++; anyOk = true; }
                a.supported = ok;
            }
            if (allOk && solid < qa.alternatives.size()) {
                d.abstain = true; d.reason = "unsupported_alternative"; d.supportCount = contributors.size();
                d.supportingIds = ids(contributors); return d;
            }
            if (!allOk && !anyOk) {
                d.abstain = true; d.reason = "no_supported_alternative"; d.supportCount = contributors.size();
                d.supportingIds = ids(contributors); return d;
            }
        }

        double threshold = ctx.spontaneous
                ? Math.min(cfg.groundingMinCoverage, cfg.groundingMinCoverageSpontaneous)
                : cfg.groundingMinCoverage;
        if (qa.topicCue || qa.intent == QueryAnalysis.Intent.OPEN_ITEM) threshold = Math.min(threshold, cfg.groundingMinSoftCoverage);
        if (qa.assistantContentCue || qa.intent == QueryAnalysis.Intent.ASSISTANT_CONTENT) threshold = Math.min(threshold, cfg.groundingMinCoverageAssistant);
        if (qa.multiSessionIntent || qa.alternatives.size() >= 2) threshold = Math.min(threshold, cfg.groundingMinCoverageMulti);
        boolean coveragePass = bestCluster >= threshold;
        if (!coveragePass && (qa.multiSessionIntent || qa.alternativeMode.equals("ALL") || qa.alternativeMode.equals("ANY"))) {
            coveragePass = unionCov >= threshold;
        }
        if (!coveragePass) {
            d.abstain = true; d.reason = "insufficient_focus_coverage"; d.supportCount = contributors.size();
            d.supportingIds = ids(contributors); return d;
        }

        // single-fact queries: all hard anchors must be supported coherently by the same evidence record (or a
        // same-session cluster), not merely by unrelated records somewhere in the candidate pool.
        if (!qa.multiSessionIntent && qa.alternatives.size() < 2 && d.totalHard > 0) {
            boolean coherent = false;
            for (Candidate c : valid) {
                boolean allHard = true;
                for (QueryAnalysis.Term t : qa.terms) {
                    if (t.hard && !t.matches(c.keys::contains)) { allHard = false; break; }
                }
                if (!allHard) continue;
                boolean anySoft = false; boolean hasSoft = false;
                for (QueryAnalysis.Term t : qa.terms) {
                    if (t.hard) continue;
                    hasSoft = true;
                    if (t.matches(c.keys::contains)) anySoft = true;
                }
                if (hasSoft && !anySoft) continue;
                double cov = coverageFor(c, qa.terms, totalWeight, null);
                if (cov >= threshold * 0.80) { coherent = true; break; }
            }
            if (!coherent) {
                Map<String, List<Candidate>> bySess = new LinkedHashMap<>();
                for (Candidate c : valid) {
                    String sk = c.sessionKey.isEmpty() ? "" : c.sessionKey;
                    if (!sk.isEmpty()) bySess.computeIfAbsent(sk, k -> new ArrayList<>()).add(c);
                }
                outer:
                for (List<Candidate> grp : bySess.values()) {
                    LinkedHashSet<String> matched = new LinkedHashSet<>();
                    for (Candidate c : grp) for (QueryAnalysis.Term t : qa.terms) if (t.hard && t.matches(c.keys::contains)) matched.add(t.id());
                    int need = 0; for (QueryAnalysis.Term t : qa.terms) if (t.hard) need++;
                    if (matched.size() >= need) {
                        double sum = 0; for (Candidate c : grp) sum = Math.max(sum, coverageFor(c, qa.terms, totalWeight, null));
                        if (sum >= threshold * 0.70) { coherent = true; break outer; }
                    }
                }
            }
            if (!coherent) {
                d.abstain = true; d.reason = "incoherent_hard_anchors"; d.supportCount = contributors.size();
                d.supportingIds = ids(contributors); return d;
            }
        }

        // ambiguous "which did I finish first?" without explicit alternatives: two or more well-supported distinct
        // events cannot be ordered from the question alone
        if (qa.intent == QueryAnalysis.Intent.TEMPORAL_ORDER
                && (qa.alternatives.size() < 2 || ("ANY".equals(qa.alternativeMode) && qa.alternatives.size() == 1))) {
            int distinct = 0;
            for (Candidate c : contributors) {
                if (coverageFor(c, qa.terms, totalWeight, null) >= Math.min(0.75, Math.max(0.45, threshold * 0.8))) distinct++;
            }
            if (distinct >= 2) {
                d.abstain = true; d.reason = "ambiguous_comparison_event"; d.supportCount = contributors.size();
                d.supportingIds = ids(contributors); return d;
            }
        }

        // answer-type support
        if ((qa.answerType == QueryAnalysis.AnswerType.NUMBER || qa.answerType == QueryAnalysis.AnswerType.DURATION)
                && qa.intent != QueryAnalysis.Intent.PREFERENCE) {
            boolean numeric = false;
            boolean duration = false;
            for (Candidate c : valid) {
                double cov = coverageFor(c, qa.terms, totalWeight, null);
                if (cov < memberMin) continue;
                if (c.numericEvidence) numeric = true;
                if (c.durationEvidence) duration = true;
            }
            boolean ok = (qa.answerType == QueryAnalysis.AnswerType.DURATION || qa.intent == QueryAnalysis.Intent.DURATION) ? duration : numeric;
            if (!ok) {
                d.abstain = true; d.reason = "missing_numeric_evidence"; d.supportCount = contributors.size();
                d.supportingIds = ids(contributors); return d;
            }
        }

        // negation polarity preservation for explicit negative questions
        if (qa.negation) {
            boolean neg = false;
            for (Candidate c : contributors) if (c.negated) { neg = true; break; }
            if (!neg) {
                d.abstain = true; d.reason = "polarity_mismatch"; d.supportCount = contributors.size();
                d.supportingIds = ids(contributors); return d;
            }
        }

        // explicit future / prediction evidence gates
        boolean futureLike = qa.intent == QueryAnalysis.Intent.FUTURE || (qa.futureCue && qa.intent != QueryAnalysis.Intent.PREFERENCE
                && qa.intent != QueryAnalysis.Intent.PREDICTION_QUERY && qa.answerType != QueryAnalysis.AnswerType.TIME);
        if (futureLike) {
            boolean plan = false;
            for (Candidate c : contributors) {
                if (c.rec.layer == MemoryRecord.Layer.PREDICTION || c.rec.layer == MemoryRecord.Layer.UNRESOLVED) { plan = true; break; }
                if (PatternMatches.futureEvidence(c.rec.text)) { plan = true; break; }
            }
            if (!plan) {
                d.abstain = true; d.reason = "future_without_prediction_evidence"; d.supportCount = contributors.size();
                d.supportingIds = ids(contributors); return d;
            }
        }
        if (qa.intent == QueryAnalysis.Intent.PREDICTION_QUERY) {
            boolean pred = false;
            for (Candidate c : contributors) {
                if (c.rec.layer == MemoryRecord.Layer.PREDICTION || PatternMatches.predictionEvidence(c.rec.text)) { pred = true; break; }
            }
            if (!pred) {
                d.abstain = true; d.reason = "missing_prediction_evidence"; d.supportCount = contributors.size();
                d.supportingIds = ids(contributors); return d;
            }
        }

        // named person / work ambiguity (same display name across scopes)
        if (ctx.personIdsByName != null && (ctx.explicitWork == null || ctx.explicitWork.isBlank()) && qa.workNames.isEmpty()) {
            for (String name : qa.subjectNames) {
                Set<String> idset = ctx.personIdsByName.get(Stage2Text.normalizeBase(name));
                if (idset == null || idset.size() < 2) continue;
                Map<String, Double> bestByPid = new LinkedHashMap<>();
                for (Candidate c : valid) {
                    if (c.rec.personId == null || c.rec.personId.isBlank()) continue;
                    if (!idset.contains(c.rec.personId)) continue;
                    double cov = coverageFor(c, qa.terms, totalWeight, null);
                    bestByPid.merge(c.rec.personId, cov, Math::max);
                }
                int near = 0; double top = 0;
                for (double v : bestByPid.values()) { if (v > top) top = v; }
                for (double v : bestByPid.values()) if (v > 0 && v >= top - cfg.groundingAmbiguityMargin) near++;
                if (near >= 2 && top >= Math.min(cfg.groundingMinSoftCoverage, threshold * 0.8)) {
                    d.abstain = true; d.reason = "ambiguous_person_scope"; d.supportCount = contributors.size();
                    d.supportingIds = ids(contributors); return d;
                }
            }
        }

        // similar-event ambiguity with explicit entity ids: two top-contributing records cover the question equally
        // well but carry different entity ids (e.g., same person reading the same book at two different places)
        if (contributors.size() >= 2 && !qa.multiSessionIntent && qa.alternatives.size() < 2) {
            double hi = Math.max(threshold, bestSingle - cfg.groundingAmbiguityMargin);
            List<Candidate> tops = new ArrayList<>();
            for (Candidate c : contributors) {
                if (c.eids.isEmpty()) continue;
                if (coverageFor(c, qa.terms, totalWeight, null) >= hi) tops.add(c);
            }
            for (int i = 0; i < tops.size(); i++) for (int j = i + 1; j < tops.size(); j++) {
                if (!tops.get(i).eids.equals(tops.get(j).eids)) {
                    d.abstain = true; d.reason = "ambiguous_entity_evidence"; d.supportCount = contributors.size();
                    d.supportingIds = ids(contributors); return d;
                }
            }
        }

        // numeric contradiction among highly-supported, short current fact records of a NUMBER question
        // (not duration/time questions, where multiple numeric details are ordinary)
        if (qa.answerType == QueryAnalysis.AnswerType.NUMBER && qa.intent != QueryAnalysis.Intent.TIME
                && qa.intent != QueryAnalysis.Intent.DURATION && !qa.aggregationCue && !qa.pastCue) {
            List<Candidate> top = new ArrayList<>();
            double cutoff = Math.max(0.82, Math.max(threshold, bestSingle - 0.02));
            for (Candidate c : valid) {
                if (c.rec.text != null && c.rec.text.length() > 200) continue;
                if (c.numericKeys.isEmpty() || c.numericKeys.size() > 3) continue;
                if (coverageFor(c, qa.terms, totalWeight, null) >= cutoff) top.add(c);
            }
            for (int i = 0; i < top.size(); i++) for (int j = i + 1; j < top.size(); j++) {
                Set<String> a = top.get(i).numericKeys, b = top.get(j).numericKeys;
                Set<String> inter = new HashSet<>(a); inter.retainAll(b);
                if (inter.isEmpty() && !a.isEmpty() && !b.isEmpty()) {
                    d.abstain = true; d.reason = "contradictory_numeric_evidence"; d.supportCount = contributors.size();
                    d.supportingIds = ids(contributors); return d;
                }
            }
        }

        d.supportCount = contributors.size();
        d.supportingIds = ids(contributors);
        if (contributors.isEmpty()) {
            // coverage passed via one candidate but contributor filter excluded it (should be rare)
            for (Candidate c : valid) if (coverageFor(c, qa.terms, totalWeight, null) >= memberMin) d.supportingIds.add(c.rec.id);
        }
        return d;
    }

    private static boolean isNumericQuestion(QueryAnalysis qa) {
        if (qa.answerType == QueryAnalysis.AnswerType.NUMBER || qa.answerType == QueryAnalysis.AnswerType.DURATION) return true;
        String q = qa.normalized;
        return q.contains("how many") || q.contains("how much") || q.contains("how old") || q.contains("how long")
                || q.contains("what number") || q.contains("which number") || q.contains("age") || q.contains("price")
                || q.contains("cost") || q.contains("数値") || q.contains("番号") || q.contains("何歳") || q.contains("何円")
                || q.contains("いくつ") || q.contains("何回") || q.contains("何個") || q.contains("何人");
    }

    private static List<QueryAnalysis.Term> hardTerms(QueryAnalysis qa) {
        List<QueryAnalysis.Term> out = new ArrayList<>();
        for (QueryAnalysis.Term t : qa.terms) if (t.hard) out.add(t);
        return out;
    }

    private static List<Long> ids(List<Candidate> cs) {
        List<Long> out = new ArrayList<>();
        for (Candidate c : cs) out.add(c.rec.id);
        return out;
    }

    private static final class PatternMatches {
        static boolean futureEvidence(String text) {
            if (text == null) return false;
            String s = Stage2Text.normalizeBase(text);
            return java.util.regex.Pattern.compile("(\\bwill\\b|\\bwon't\\b|\\bgoing to\\b|\\bgonna\\b|\\bplan(?:s|ned|ning)?\\b|\\bplanning\\b|\\bschedule[ds]?\\b|\\bnext (?:week|month|year|sunday|monday|tuesday|wednesday|thursday|friday|saturday)\\b|\\btomorrow\\b|\\bthis weekend\\b|\\bintend\\b|\\bhope to\\b|\\bexpect to\\b|予定|つもり|予想|見込み|来週|来月|来年|明日|今度|するつもり|行く予定)").matcher(s).find();
        }
        static boolean predictionEvidence(String text) {
            if (text == null) return false;
            String s = Stage2Text.normalizeBase(text);
            return java.util.regex.Pattern.compile("(\\bpredict|\\bprediction|\\bforecast|\\bexpect|\\bguess|\\bwill\\b|予想|予測|見込み|推測|だろう|かもしれない)").matcher(s).find();
        }
    }
}
