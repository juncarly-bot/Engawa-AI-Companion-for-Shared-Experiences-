package dev.engawa.world;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Episode-based Bayesian belief store with duplicate-evidence removal, multi-hypothesis retention,
 * contradiction logging and time-aware retraction.  JDK standard library only (Android/Kotlin-portable).
 */
public final class BeliefEngine {
    public static final String CONFIRMED_FACT = "confirmed_fact", OBSERVED = "observed", INFERRED = "inferred",
            PREDICTED = "predicted", MISRECOGNITION = "misrecognition", UNRESOLVED = "unresolved", RETRACTED = "retracted";
    public static final String UNKNOWN_VALUE = "__unknown__";
    public static final long INF = 1_000_000_000_000_000L;

    public boolean modeRule, decay, multiHypothesis, evidenceDedup, sourceReliability, contradiction;
    public double halfLifeMs = 600_000.0, assertThreshold = 0.62, confirmThreshold = 0.90, minMargin = 0.10, depthDiscount = 0.6;
    public int maxHypotheses = 4;

    public static BeliefEngine forVariant(String variant) {
        BeliefEngine b = new BeliefEngine();
        String v = variant.toLowerCase();
        b.modeRule = v.equals("rule") || v.equals("rule_graph") || v.equals("bm25") || v.equals("bm25_flat");
        b.decay = !(b.modeRule || v.equals("bayes"));
        b.multiHypothesis = !(b.modeRule || v.equals("bayes") || v.equals("bayes_decay"));
        b.evidenceDedup = !(b.modeRule || v.equals("bayes") || v.equals("bayes_decay") || v.equals("multi_hypothesis"));
        b.sourceReliability = b.evidenceDedup;
        b.contradiction = !(b.modeRule || v.equals("bayes") || v.equals("bayes_decay") || v.equals("multi_hypothesis") || v.equals("evidence_graph"));
        if (!b.decay) b.halfLifeMs = 0.0;
        return b;
    }

    public static final class Item {
        public String evidenceId, variable, value, source, sourceType, state, kind;
        public long eventTime, availableTime;
        public double claimedConf;
        public boolean transition;
        public Long expiresAt;
        public String supersedes;
        public int depth;
        public Set<String> roots;
    }

    public static final class Result {
        public String variable = "", kind = "", subject = "", value, mapValue, status = UNRESOLVED, reason = "";
        public double confidence = 0.0;
        public LinkedHashMap<String, Double> posterior = new LinkedHashMap<>();
        public List<double[]> dummy = new ArrayList<>();
        public List<String> hypothesisValues = new ArrayList<>();
        public List<Double> hypothesisProbs = new ArrayList<>();
        public List<String> evidenceIds = new ArrayList<>(), independentIds = new ArrayList<>(), duplicateIds = new ArrayList<>();
        public int rootCount = 0;
        public Long transitionTime;
        public boolean contested;
        public List<String> conflictValues = new ArrayList<>();
    }

    public final BeliefEngineConfig cfgView = null;
    public final EvidenceGraph graph;
    public final Map<String, List<Item>> items = new LinkedHashMap<>();
    public final Map<String, String> metaKind = new LinkedHashMap<>();
    public final Map<String, Long> retractedAt = new LinkedHashMap<>();
    public final Map<String, List<double[]>> sourcePenalties = new LinkedHashMap<>(); // source -> [[at_ms, amount], ...]
    public final List<Map<String, Object>> revisions = new ArrayList<>();
    public final List<Map<String, Object>> contradictions = new ArrayList<>();
    private int contradictionSeq = 0;

    public static final class BeliefEngineConfig {}

    public BeliefEngine() { this(new EvidenceGraph()); }
    public BeliefEngine(EvidenceGraph graph) { this.graph = graph; }

    static String canon(String s) { return s == null ? "" : s.trim(); }
    static String varOf(String prefix, String subject) { return prefix + ":" + subject; }

    static double priorFor(String sourceType) {
        switch (sourceType) {
            case "sensor": case "direct": return 0.92;
            case "document": return 0.86;
            case "teacher": return 0.80;
            case "testimony": case "witness": return 0.72;
            case "rumor": return 0.55;
            case "inference": return 0.70;
            case "system": return 0.95;
            default: return 0.70;
        }
    }

    public double reliability(String source, String sourceType) { return reliability(source, sourceType, Long.MAX_VALUE); }

    /** Time-aware source reliability: penalties dated after ``now`` are not applied. */
    public double reliability(String source, String sourceType, long now) {
        if (!sourceReliability) return 0.85;
        double prior = priorFor(sourceType);
        double pen = 0.0;
        for (double[] p : sourcePenalties.getOrDefault(source, new ArrayList<>())) if (p[0] <= now) pen += p[1];
        return (prior * 6.0) / (6.0 + pen);
    }

    void penalize(String source, long at, double amount) {
        sourcePenalties.computeIfAbsent(source, k -> new ArrayList<>()).add(new double[]{at, amount});
    }

    public boolean isRetracted(String eid, long now) {
        Long t = retractedAt.get(eid);
        return t != null && t <= now;
    }

    public Set<String> retractedIdsAt(long now) {
        Set<String> s = new LinkedHashSet<>();
        for (Map.Entry<String, Long> e : retractedAt.entrySet()) if (e.getValue() <= now) s.add(e.getKey());
        return s;
    }

    private List<Item> itemsForEvent(Ev ev, EvidenceGraph.Node node) {
        List<Item> out = new ArrayList<>();
        boolean strong = (ev.state.equals("observed") || ev.state.equals("confirmed")) && !ev.state.equals("uncertain");
        String et = ev.eventType;
        String var = null, val = null, kind = null; boolean trans = false;
        if (et.equals("location") && ev.has("person") && ev.has("place")) {
            var = varOf("location", canon(ev.a("person"))); val = canon(ev.a("place")); kind = "location"; trans = strong;
        } else if (et.equals("possession") && ev.has("owner") && ev.has("object")) {
            var = varOf("possession", canon(ev.a("object"))); val = canon(ev.a("owner")); kind = "possession"; trans = strong;
        } else if (et.equals("emotion") && ev.has("person") && ev.has("emotion")) {
            var = varOf("emotion", canon(ev.a("person"))); val = canon(ev.a("emotion")); kind = "emotion"; trans = strong;
        } else if (et.equals("relation") && ev.has("a") && ev.has("b") && ev.has("relation")) {
            String a = canon(ev.a("a")), b = canon(ev.a("b"));
            if (a.compareTo(b) > 0) { String t = a; a = b; b = t; }
            var = "relation:" + a + "|" + b; val = canon(ev.a("relation")); kind = "relation"; trans = strong;
        } else if (et.equals("member_of") && ev.has("person") && ev.has("organization")) {
            var = varOf("member_of", canon(ev.a("person"))); val = canon(ev.a("organization")); kind = "member_of"; trans = strong;
        } else if ((et.equals("statement") || et.equals("claim") || et.equals("observation") || et.equals("confirmation"))
                && ev.has("topic") && ev.has("value")) {
            trans = et.equals("confirmation") || (et.equals("observation") && strong);
            var = varOf("topic", canon(ev.a("topic"))); val = canon(ev.a("value")); kind = "topic";
        } else if (et.equals("action") && ev.has("topic") && ev.has("value")) {
            var = varOf("topic", canon(ev.a("topic"))); val = canon(ev.a("value")); kind = "topic"; trans = strong;
        }
        if (var == null) return out;
        Item it = new Item();
        it.evidenceId = ev.eventId; it.variable = var; it.value = val; it.eventTime = ev.mediaMs; it.availableTime = ev.availableMs;
        it.claimedConf = ev.confidence; it.source = ev.source; it.sourceType = ev.sourceType; it.state = ev.state;
        it.transition = trans; it.expiresAt = ev.expiresAt; it.supersedes = ev.supersedesEventId; it.depth = node.depth;
        it.roots = node.roots; it.kind = kind;
        metaKind.putIfAbsent(var, kind);
        out.add(it);
        return out;
    }

    private boolean excluded(Item it, long now) {
        Long t = retractedAt.get(it.evidenceId);
        return t != null && t <= now;
    }

    private List<Item> visible(String variable, long now, long cap, boolean includeSuperseded, boolean includeExpired) {
        List<Item> all = items.getOrDefault(variable, new ArrayList<>());
        Map<String, String> supersededBy = new LinkedHashMap<>();
        for (Item it : all) {
            if (it.supersedes != null && !excluded(it, now) && it.availableTime <= now && it.eventTime <= cap) supersededBy.put(it.supersedes, it.evidenceId);
        }
        List<Item> out = new ArrayList<>();
        for (Item it : all) {
            if (excluded(it, now)) continue;
            if (it.availableTime > now || it.eventTime > cap) continue;
            if (!includeSuperseded && supersededBy.containsKey(it.evidenceId)) continue;
            if (!includeExpired && it.expiresAt != null && now > it.expiresAt) continue;
            out.add(it);
        }
        return out;
    }

    private double effAcc(Item it, long now) {
        double rel = sourceReliability ? reliability(it.source, it.sourceType, now) : 0.85;
        return Math.max(0.03, Math.min(0.995, it.claimedConf * (0.4 + 0.6 * rel)));
    }

    private double decayWeight(Item it, long now) {
        if (!decay || halfLifeMs <= 0) return 1.0;
        double age = Math.max(0, now - it.eventTime);
        return Math.pow(0.5, age / halfLifeMs);
    }

    private double llrMagnitude(Item it, int k, long now) {
        double a = effAcc(it, now);
        double llr = Math.log(a / ((1.0 - a) / Math.max(1, k - 1)));
        double df = evidenceDedup ? Math.pow(depthDiscount, it.depth) : 1.0;
        return Math.abs(llr) * decayWeight(it, now) * df;
    }

    private Result posteriorOver(List<Item> its, long now, long decayNow, String variable) {
        Result r = new Result();
        r.variable = variable;
        if (variable.contains(":")) { r.kind = variable.substring(0, variable.indexOf(':')); r.subject = variable.substring(variable.indexOf(':') + 1); }
        if (its.isEmpty()) { r.status = UNRESOLVED; r.reason = "no_visible_evidence"; return r; }
        List<String> observed = new ArrayList<>();
        for (Item it : its) if (!observed.contains(it.value)) observed.add(it.value);
        List<String> candidates = new ArrayList<>(observed);
        if (observed.size() < 2) candidates.add(UNKNOWN_VALUE);
        int k = candidates.size();
        if (modeRule) {
            List<Item> trans = new ArrayList<>(), pool;
            for (Item it : its) if (it.transition) trans.add(it);
            pool = trans.isEmpty() ? its : trans;
            Item latest = pool.get(0);
            for (Item it : pool) {
                int c = Long.compare(it.eventTime, latest.eventTime);
                if (c == 0) c = Long.compare(it.availableTime, latest.availableTime);
                if (c == 0) c = it.evidenceId.compareTo(latest.evidenceId);
                if (c > 0) latest = it;
            }
            r.value = latest.value; r.mapValue = latest.value; r.confidence = latest.claimedConf;
            r.status = (latest.depth > 0 || latest.state.equals("inferred")) ? INFERRED : OBSERVED;
            r.posterior.put(latest.value, latest.claimedConf); r.posterior.put("__rest__", Math.max(0.0, 1.0 - latest.claimedConf));
            r.hypothesisValues.add(latest.value); r.hypothesisProbs.add(latest.claimedConf);
            r.evidenceIds.add(latest.evidenceId); r.independentIds.add(latest.evidenceId); r.rootCount = 1;
            if (latest.transition) r.transitionTime = latest.eventTime;
            r.reason = "rule_latest";
            return r;
        }
        List<String> ids = new ArrayList<>();
        for (Item it : its) ids.add(it.evidenceId);
        List<Item> accepted = new ArrayList<>();
        if (evidenceDedup) {
            EvidenceGraph.Selection sel = graph.selectIndependent(ids, eid -> {
                for (Item it : its) if (it.evidenceId.equals(eid)) return llrMagnitude(it, k, decayNow);
                return 0.0;
            });
            Set<String> acc = new LinkedHashSet<>(sel.accepted);
            for (Item it : its) if (acc.contains(it.evidenceId)) accepted.add(it);
            for (String rej : sel.rejected.keySet()) r.duplicateIds.add(rej);
            java.util.Collections.sort(r.duplicateIds);
        } else accepted.addAll(its);
        Map<String, Double> logp = new LinkedHashMap<>();
        for (String c : candidates) logp.put(c, -Math.log(k));
        for (Item it : accepted) {
            double a = effAcc(it, now);
            double w = decayWeight(it, decayNow);
            if (evidenceDedup) w *= Math.pow(depthDiscount, it.depth);
            double lvTrue = w * Math.log(a), lvFalse = w * Math.log((1.0 - a) / Math.max(1, k - 1));
            for (String c : candidates) logp.put(c, logp.get(c) + (c.equals(it.value) ? lvTrue : lvFalse));
        }
        double maxL = Double.NEGATIVE_INFINITY;
        for (double v : logp.values()) maxL = Math.max(maxL, v);
        double z = 0.0;
        for (double v : logp.values()) z += Math.exp(v - maxL);
        for (String c : candidates) r.posterior.put(c, Math.exp(logp.get(c) - maxL) / z);
        List<Map.Entry<String, Double>> ordered = new ArrayList<>(r.posterior.entrySet());
        ordered.sort((x, y) -> { int c = Double.compare(y.getValue(), x.getValue()); return c != 0 ? c : x.getKey().compareTo(y.getKey()); });
        String mapVal = ordered.get(0).getKey(); double top = ordered.get(0).getValue();
        double second = ordered.size() > 1 ? ordered.get(1).getValue() : 0.0;
        r.mapValue = mapVal; r.confidence = top;
        int keep = Math.min(ordered.size(), Math.max(2, maxHypotheses));
        for (int i = 0; i < keep; i++) { r.hypothesisValues.add(ordered.get(i).getKey()); r.hypothesisProbs.add(ordered.get(i).getValue()); }
        for (Item it : its) r.evidenceIds.add(it.evidenceId);
        int support = 0; boolean derivedOnly = !accepted.isEmpty();
        for (Item it : accepted) {
            r.independentIds.add(it.evidenceId);
            if (it.value.equals(mapVal)) support++;
            if (!(it.depth > 0 || it.state.equals("inferred"))) derivedOnly = false;
        }
        r.rootCount = accepted.size();
        for (Item it : accepted) {
            if (!it.value.equals(mapVal) && effAcc(it, now) * decayWeight(it, now) >= 0.62) {
                r.contested = true; if (!r.conflictValues.contains(it.value)) r.conflictValues.add(it.value);
            }
        }
        java.util.Collections.sort(r.conflictValues);
        if (mapVal.equals(UNKNOWN_VALUE)) { r.value = null; r.status = UNRESOLVED; r.reason = "unknown_dominates"; }
        else if (multiHypothesis && (top < assertThreshold || (top - second) < minMargin)) { r.value = null; r.status = UNRESOLVED; r.reason = "low_confidence_or_margin"; }
        else if (derivedOnly && !(top >= confirmThreshold && support >= 2)) { r.value = mapVal; r.status = INFERRED; r.reason = "derived_evidence_only"; }
        else if (top >= confirmThreshold && support >= 2) { r.value = mapVal; r.status = CONFIRMED_FACT; r.reason = "independent_corroboration"; }
        else { r.value = mapVal; r.status = OBSERVED; r.reason = "single_or_uncorroborated"; }
        return r;
    }

    public Result current(String variable, long now, long cap) {
        List<Item> vis = visible(variable, now, cap, false, false);
        if (vis.isEmpty()) { Result r = new Result(); r.variable = variable; r.kind = variable.contains(":") ? variable.substring(0, variable.indexOf(':')) : ""; r.subject = variable.contains(":") ? variable.substring(variable.indexOf(':') + 1) : variable; r.reason = "no_visible_evidence"; return r; }
        List<Long> transTimes = new ArrayList<>();
        for (Item it : vis) if (it.transition) transTimes.add(it.eventTime);
        Long tLast = null; List<Item> episode = new ArrayList<>();
        if (!transTimes.isEmpty()) {
            tLast = java.util.Collections.max(transTimes);
            for (Item it : vis) if (it.eventTime >= tLast) episode.add(it);
        } else episode.addAll(vis);
        Result r = posteriorOver(episode, now, now, variable);
        r.transitionTime = tLast;
        return r;
    }

    public Result initial(String variable, long now, long cap) {
        List<Item> vis = visible(variable, now, cap, true, true);
        if (vis.isEmpty()) { Result r = new Result(); r.variable = variable; r.reason = "no_visible_evidence"; return r; }
        List<Item> trans = new ArrayList<>();
        for (Item it : vis) if (it.transition) trans.add(it);
        List<Item> pool = trans.isEmpty() ? vis : trans;
        long t0 = Long.MAX_VALUE;
        for (Item it : pool) t0 = Math.min(t0, it.eventTime);
        List<Item> episode = new ArrayList<>();
        for (Item it : pool) if (it.eventTime == t0) episode.add(it);
        Result r = posteriorOver(episode, Math.min(now, t0), t0, variable);
        r.transitionTime = t0; r.reason = "initial:" + r.reason;
        return r;
    }

    public Result previous(String variable, long now, long cap) {
        List<Item> vis = visible(variable, now, cap, false, false);
        List<Long> times = new ArrayList<>();
        for (Item it : vis) if (it.transition && !times.contains(it.eventTime)) times.add(it.eventTime);
        java.util.Collections.sort(times);
        Result r = new Result(); r.variable = variable;
        if (times.size() < 2) { r.reason = "no_previous_episode"; return r; }
        long prevStart = times.get(times.size() - 2), cutoff = times.get(times.size() - 1);
        List<Item> episode = new ArrayList<>();
        for (Item it : vis) if (it.eventTime >= prevStart && it.eventTime < cutoff) episode.add(it);
        r = posteriorOver(episode, Math.min(now, cutoff), prevStart, variable);
        r.transitionTime = prevStart;
        return r;
    }

    public List<Map<String, Object>> observe(Ev ev, EvidenceGraph.Node node) {
        List<Map<String, Object>> emitted = new ArrayList<>();
        long now = ev.availableMs;
        if (ev.retractsEventId != null && contradiction && (ev.state.equals("retracted") || ev.state.equals("misrecognition") || ev.eventType.equals("retraction") || true)) {
            retract(ev.retractsEventId, ev, now, emitted);
        }
        if (ev.state.equals("retracted") || ev.state.equals("misrecognition")) return emitted;
        List<Item> newItems = itemsForEvent(ev, node);
        if (newItems.isEmpty()) return emitted;
        Map<String, Result> before = new LinkedHashMap<>();
        for (Item it : newItems) before.put(it.variable, current(it.variable, now, INF));
        for (Item it : newItems) {
            if (contradiction) {
                Result prev = before.get(it.variable);
                boolean sameTime = it.transition && prev != null && prev.transitionTime != null && prev.transitionTime == it.eventTime;
                if ((!it.transition || sameTime) && prev != null && prev.value != null && !prev.value.equals(it.value) && prev.confidence >= Math.max(0.6, assertThreshold)) {
                    double eff = effAcc(it, now);
                    if (eff >= 0.55 || it.claimedConf >= 0.5) {
                        contradictionSeq++;
                        Map<String, Object> c = new LinkedHashMap<>();
                        c.put("contradiction_id", String.format("ctr-%04d", contradictionSeq));
                        c.put("variable", it.variable); c.put("existing_value", prev.value); c.put("existing_confidence", prev.confidence);
                        c.put("new_value", it.value); c.put("new_evidence_id", it.evidenceId); c.put("new_source", it.source);
                        c.put("detected_ms", now); c.put("resolution", "pending"); c.put("resolved_ms", null);
                        contradictions.add(c);
                        Map<String, Object> em = new LinkedHashMap<>(); em.put("type", "contradiction"); em.put("record", c); emitted.add(em);
                    }
                }
            }
            items.computeIfAbsent(it.variable, k -> new ArrayList<>()).add(it);
        }
        for (Item it : newItems) {
            Result after = current(it.variable, now, INF);
            Result prev = before.get(it.variable);
            boolean changed = (prev.value == null ? after.value != null : !prev.value.equals(after.value)) || !prev.status.equals(after.status);
            if (changed && contradiction) {
                Map<String, Object> rec = new LinkedHashMap<>();
                rec.put("variable", it.variable); rec.put("prev_value", prev.value); rec.put("new_value", after.value);
                rec.put("prev_status", prev.status); rec.put("new_status", after.status); rec.put("cause_event_id", it.evidenceId); rec.put("at_ms", now);
                revisions.add(rec);
            }
            if (contradiction) {
                for (Map<String, Object> c : contradictions) {
                    if (c.get("variable").equals(it.variable) && "pending".equals(c.get("resolution"))) {
                        String res;
                        if (isRetracted(it.evidenceId, now)) res = "retracted_claim";
                        else if (after.value == null) res = "unresolved_hold";
                        else if (after.value.equals(c.get("existing_value"))) res = "kept_existing_rejected_new";
                        else if (after.value.equals(c.get("new_value"))) res = "revised_to_new";
                        else res = "third_value";
                        if (!res.equals("pending")) { c.put("resolution", res); c.put("resolved_ms", now); }
                    }
                }
            }
        }
        return emitted;
    }

    private void retract(String targetId, Ev retraction, long now, List<Map<String, Object>> emitted) {
        List<String> vars = new ArrayList<>();
        List<Item> targets = new ArrayList<>();
        for (Map.Entry<String, List<Item>> e : items.entrySet()) {
            for (Item it : e.getValue()) if (it.evidenceId.equals(targetId)) { if (!vars.contains(e.getKey())) vars.add(e.getKey()); targets.add(it); }
        }
        Map<String, Result> before = new LinkedHashMap<>();
        for (String v : vars) before.put(v, current(v, now, INF));
        retractedAt.put(targetId, now);
        for (Item it : targets) penalize(it.source, now, 1.0);
        for (String v : vars) {
            Result after = current(v, now, INF), prev = before.get(v);
            boolean changed = (prev.value == null ? after.value != null : !prev.value.equals(after.value)) || !prev.status.equals(after.status);
            if (changed) {
                Map<String, Object> rec = new LinkedHashMap<>();
                rec.put("variable", v); rec.put("prev_value", prev.value); rec.put("new_value", after.value);
                rec.put("prev_status", prev.status); rec.put("new_status", after.status); rec.put("cause_event_id", retraction.eventId);
                rec.put("at_ms", now); rec.put("revision_kind", "retraction"); rec.put("retracted_event_id", targetId);
                revisions.add(rec);
            }
            for (Map<String, Object> c : contradictions) {
                if (c.get("variable").equals(v) && "pending".equals(c.get("resolution")) && targetId.equals(c.get("new_evidence_id"))) {
                    c.put("resolution", "retracted_claim"); c.put("resolved_ms", now);
                }
            }
        }
    }

    public Set<String> variables() { return items.keySet(); }
}
