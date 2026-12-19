package dev.muse.plus;

import dev.engawa.world.Ev;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;

/**
 * Phase 13 opt-in evidence-maintaining layer (Priority 1). It is deliberately an adapter over the
 * existing {@link dev.engawa.world.WorldModel} / {@link WorldModelSession} event log and uses the
 * same {@link Ev} ids as evidence ids; it does not create a second world model or separate
 * observation pipeline. It adds JTMS/ATMS-lite justification revision, basic Event Calculus
 * as-of truth, and an immutable prediction ledger. Fail-closed: unknown or future events are
 * never asserted, and retraction re-evaluates all claims derived from the retracted evidence.
 */
final class TruthMaintenanceLayer {
    static final String UNRESOLVED = "UNRESOLVED", CONFIRMED = "confirmed", DERIVED = "derived";

    static final class Claim {
        final String id, variable, value, evidenceId, source, work;
        final double confidence;
        final long eventTime, availableMs, seq;
        final boolean observed;
        Claim(String id, String variable, String value, String evidenceId, String source, String work,
              double confidence, long eventTime, long availableMs, long seq, boolean observed) {
            this.id = id; this.variable = variable; this.value = value; this.evidenceId = evidenceId;
            this.source = source; this.work = work; this.confidence = confidence; this.eventTime = eventTime;
            this.availableMs = availableMs; this.seq = seq; this.observed = observed;
        }
    }

    static final class State {
        final String variable, value, status;
        final double confidence;
        final List<String> alternatives, evidenceIds;
        final boolean contested;
        State(String variable, String value, String status, double confidence, List<String> alternatives,
              List<String> evidenceIds, boolean contested) {
            this.variable = variable; this.value = value; this.status = status; this.confidence = confidence;
            this.alternatives = Collections.unmodifiableList(alternatives);
            this.evidenceIds = Collections.unmodifiableList(evidenceIds); this.contested = contested;
        }
    }

    static final class Prediction {
        final String id, predictor, proposition, work;
        final double probability;
        final long createdAt, targetMs;
        String outcome = "open"; // open | hit | miss
        String outcomeEvidence = "";
        long resolvedAt;
        Prediction(String id, String predictor, String proposition, String work, double probability,
                   long createdAt, long targetMs) {
            this.id = id; this.predictor = predictor; this.proposition = proposition; this.work = work;
            this.probability = probability; this.createdAt = createdAt; this.targetMs = targetMs;
        }
        double brier() { return "open".equals(outcome) ? Double.NaN : Math.pow(probability - ("hit".equals(outcome) ? 1 : 0), 2); }
    }

    static final class Revision {
        final String type, target, summary, evidenceId;
        final double priority;
        final long at;
        Revision(String type, String target, String summary, double priority, String evidenceId, long at) {
            this.type = type; this.target = target == null ? "" : target; this.summary = summary == null ? "" : summary;
            this.priority = priority; this.evidenceId = evidenceId == null ? "" : evidenceId; this.at = at;
        }
    }

    static final class Justification {
        final String derivedId, variable, value, source, work;
        final Set<String> antecedents = new LinkedHashSet<>();
        final double confidence;
        Justification(String id, String variable, String value, Collection<String> ants, double confidence, String source, String work) {
            this.derivedId = id; this.variable = variable; this.value = value; this.confidence = confidence;
            this.source = source == null ? "" : source; this.work = work == null ? "" : work;
            if (ants != null) for (String a : ants) if (a != null && !a.isBlank()) antecedents.add(a);
        }
    }

    private final LinkedHashMap<String, Ev> relevant = new LinkedHashMap<>();
    private final List<Justification> justifications = new ArrayList<>();
    private final List<Revision> pending = new ArrayList<>();
    private final List<Revision> history = new ArrayList<>();
    private final Map<String, Claim> claims = new LinkedHashMap<>();
    private final Map<String, State> states = new LinkedHashMap<>();
    private final Map<String, Prediction> predictions = new LinkedHashMap<>();
    private final Set<String> retracted = new LinkedHashSet<>();
    private Map<String, String> lastWinner = new LinkedHashMap<>();
    private Map<String, Boolean> lastContested = new LinkedHashMap<>();
    private final Map<String, String> lastPredictionOutcome = new LinkedHashMap<>();
    private long seq;

    void clear() {
        relevant.clear(); justifications.clear(); pending.clear(); history.clear();
        claims.clear(); states.clear(); predictions.clear(); retracted.clear();
        lastWinner.clear(); lastContested.clear(); lastPredictionOutcome.clear(); seq = 0;
    }

    void ingest(Ev e) {
        if (e == null) return;
        String type = low(e.eventType);
        boolean relevantEvent = e.retractsEventId != null || !blank(e.supersedesEventId) || type.equals("retract")
                || type.equals("prediction") || type.equals("payoff") || type.equals("resolution")
                || type.equals("confirmation") || type.equals("statement") || type.equals("claim")
                || type.equals("goal") || type.equals("conflict") || hasClaimAttrs(e)
                || (type.equals("observation") && (e.a("desirability") != null || e.a("topic") != null));
        if (!relevantEvent) return;
        if (relevant.size() > WorldModelSession.MAX_EVENTS) {
            String first = relevant.keySet().iterator().next();
            relevant.remove(first);
        }
        relevant.put(e.eventId, e);
        recompute(Math.max(e.availableMs, e.mediaMs), true);
    }

    void rebuild(Collection<Ev> events) {
        relevant.clear(); justifications.clear(); pending.clear(); history.clear();
        claims.clear(); states.clear(); predictions.clear(); retracted.clear();
        lastWinner.clear(); lastContested.clear(); lastPredictionOutcome.clear(); seq = 0;
        if (events != null) for (Ev e : events) {
            if (e == null) continue;
            String type = low(e.eventType);
            if (e.retractsEventId != null || !blank(e.supersedesEventId) || type.equals("retract")
                    || type.equals("prediction") || type.equals("payoff") || type.equals("resolution")
                    || type.equals("confirmation") || type.equals("statement") || type.equals("claim")
                    || type.equals("goal") || type.equals("conflict") || hasClaimAttrs(e)
                    || (type.equals("observation") && (e.a("desirability") != null || e.a("topic") != null))) {
                relevant.put(e.eventId, e);
            }
        }
        recompute(System.currentTimeMillis(), false);
    }

    /** Registers a derived node with one or more supports; all supports are kept for re-evaluation. */
    void derive(String id, String variable, String value, Collection<String> antecedentEvidenceIds,
                double confidence, String source, String work) {
        if (blank(id) || blank(variable)) return;
        justifications.add(new Justification(id, variable, value == null ? "" : value, antecedentEvidenceIds,
                confidence, source, work));
        recompute(System.currentTimeMillis(), true);
    }

    /** Records an explicit evidence retraction event by adding it to the shared log (existing event ids stay). */
    Ev retractionEvent(String targetEvidenceId, String reason, long nowMs) {
        if (blank(targetEvidenceId)) return null;
        Ev e = new Ev();
        e.eventId = "retract:" + (++seq) + ":" + System.nanoTime();
        e.eventType = "retract"; e.text = reason == null ? "retracted" : reason;
        e.mediaMs = Math.max(0, nowMs); e.availableMs = Math.max(0, nowMs);
        e.source = "user:correction"; e.sourceType = "direct"; e.confidence = .95; e.state = "observed";
        e.retractsEventId = targetEvidenceId; e.attrs.put("retracts_event_id", targetEvidenceId);
        if (reason != null) e.attrs.put("reason", reason);
        ingest(e);
        return e;
    }

    void retract(String targetEvidenceId) {
        if (blank(targetEvidenceId)) return;
        retracted.add(targetEvidenceId);
        recompute(System.currentTimeMillis(), true);
    }

    private void recompute(long now, boolean trackDiff) {
        Map<String, Claim> newClaims = new LinkedHashMap<>();
        Map<String, Prediction> newPreds = new LinkedHashMap<>();
        Set<String> retractedIds = new LinkedHashSet<>(retracted);
        List<Ev> ordered = new ArrayList<>(relevant.values());
        ordered.sort((a, b) -> {
            int c = Long.compare(a.availableMs, b.availableMs);
            if (c != 0) return c;
            c = Long.compare(a.mediaMs, b.mediaMs); if (c != 0) return c;
            return String.valueOf(a.eventId).compareTo(String.valueOf(b.eventId));
        });
        for (Ev e : ordered) {
            String target = e.retractsEventId != null ? e.retractsEventId : e.a("retracts_event_id");
            if (!blank(target) || low(e.eventType).equals("retract") || "retracted".equals(low(e.state))) {
                if (!blank(target)) retractedIds.add(target);
                if (!blank(e.supersedesEventId)) retractedIds.add(e.supersedesEventId);
            }
        }
        for (Ev e : ordered) {
            if (retractedIds.contains(e.eventId) || !low(e.eventType).equals("prediction")) continue;
            String prop = e.a("proposition");
            if (prop == null) prop = e.text;
            double p = e.ad("probability", .7);
            Prediction pred = new Prediction(e.eventId, e.a("predictor") == null ? "engawa" : e.a("predictor"),
                    prop == null ? "" : prop, e.a("work") == null ? "" : e.a("work"), p, e.availableMs, (long) e.ad("target_ms", 0));
            newPreds.put(pred.id, pred);
        }
        for (Ev e : ordered) {
            String target = e.retractsEventId != null ? e.retractsEventId : e.a("retracts_event_id");
            if (!blank(target) || low(e.eventType).equals("retract") || "retracted".equals(low(e.state))) continue;
            if (retractedIds.contains(e.eventId)) continue;
            String type = low(e.eventType);
            if (type.equals("prediction")) continue;
            if (isOutcome(e)) {
                String pid = e.a("resolves_prediction");
                String prop = e.a("proposition");
                Prediction p = !blank(pid) ? newPreds.get(pid) : null;
                if (p == null && !blank(prop)) for (Prediction q : newPreds.values())
                    if (prop.equals(q.proposition)) { p = q; break; }
                if (p != null) {
                    boolean hit = e.ab("occurs", true);
                    String k = low(e.a("kind"));
                    if (k.contains("miss")) hit = false;
                    if (e.a("hit") != null) hit = e.ab("hit", hit);
                    p.outcome = hit ? "hit" : "miss"; p.outcomeEvidence = e.eventId; p.resolvedAt = e.availableMs;
                }
                continue;
            }
            Claim c = claimOf(e);
            if (c != null) newClaims.put(c.id, c);
        }
        // Derived nodes: a node is IN when at least one complete justification has all antecedents active.
        Map<String, List<Justification>> byNode = new LinkedHashMap<>();
        for (Justification j : justifications) byNode.computeIfAbsent(j.derivedId, k -> new ArrayList<>()).add(j);
        Set<String> activeEvidence = new LinkedHashSet<>(newClaims.keySet());
        for (Claim c : newClaims.values()) activeEvidence.add(c.evidenceId);
        Map<String, Claim> derived = new LinkedHashMap<>();
        boolean changed = true; int pass = 0;
        while (changed && pass++ < 16) {
            changed = false;
            for (var en : byNode.entrySet()) {
                if (derived.containsKey(en.getKey())) continue;
                for (Justification j : en.getValue()) {
                    boolean ok = !j.antecedents.isEmpty();
                    for (String a : j.antecedents) {
                        boolean found = activeEvidence.contains(a);
                        if (!found) for (Claim ac : newClaims.values())
                            if (a.equals(ac.id) || a.equals(ac.evidenceId)) { found = true; break; }
                        if (!found) { ok = false; break; }
                    }
                    if (!ok) continue;
                    derived.put(j.derivedId, new Claim(j.derivedId, j.variable, j.value, j.derivedId, j.source, j.work,
                            j.confidence, now, now, ++seq, false));
                    activeEvidence.add(j.derivedId); changed = true; break;
                }
            }
        }
        Map<String, Claim> allClaims = new LinkedHashMap<>(newClaims);
        allClaims.putAll(derived);
        // Group by variable and compute winner/alternatives at the evaluation time.
        Map<String, List<Claim>> grouped = new LinkedHashMap<>();
        for (Claim c : allClaims.values()) grouped.computeIfAbsent(c.variable, k -> new ArrayList<>()).add(c);
        Map<String, State> newStates = new LinkedHashMap<>();
        for (var en : grouped.entrySet()) {
            List<Claim> list = en.getValue();
            list.sort((a, b) -> {
                int c = Long.compare(b.eventTime, a.eventTime); if (c != 0) return c;
                c = Long.compare(b.availableMs, a.availableMs); if (c != 0) return c;
                c = Double.compare(b.confidence, a.confidence); if (c != 0) return c;
                return b.seq == a.seq ? 0 : b.seq < a.seq ? -1 : 1;
            });
            Claim w = list.get(0);
            Set<String> vals = new LinkedHashSet<>();
            List<String> alts = new ArrayList<>(), evIds = new ArrayList<>();
            for (Claim c : list) {
                vals.add(c.value);
                if (!c.value.equals(w.value) && !alts.contains(c.value)) alts.add(c.value);
                if (!evIds.contains(c.evidenceId)) evIds.add(c.evidenceId);
                if (evIds.size() >= 8) break;
            }
            boolean contested = vals.size() > 1;
            String status = w.observed ? CONFIRMED : DERIVED;
            if (contested) status = "contested";
            newStates.put(en.getKey(), new State(en.getKey(), w.value, status, w.confidence, alts, evIds, contested));
        }
        if (trackDiff) {
            for (var en : newStates.entrySet()) {
                String var = en.getKey(); State s = en.getValue();
                String old = lastWinner.get(var); boolean had = lastWinner.containsKey(var);
                boolean oldContested = Boolean.TRUE.equals(lastContested.get(var));
                if (had && old != null && !old.equals(s.value)) {
                    Revision r = new Revision("belief_revised", var, clip(var, 40) + ": " + clip(old, 24) + " → " + clip(s.value, 24),
                            .76, s.evidenceIds.isEmpty() ? "" : s.evidenceIds.get(0), now);
                    pending.add(r); history.add(r);
                } else if (!had && !s.contested && s.value != null && !s.value.isBlank()) {
                    // Initial acquisition is not a revision (Phase 11/12 safety rule).
                }
                if (oldContested && !s.contested) {
                    Revision r = new Revision("contradiction_resolved", var, "対立解消: " + clip(var, 40) + " = " + clip(s.value, 24),
                            .72, s.evidenceIds.isEmpty() ? "" : s.evidenceIds.get(0), now);
                    pending.add(r); history.add(r);
                }
                lastWinner.put(var, s.value); lastContested.put(var, s.contested);
            }
            for (var en : newStates.entrySet()) if (en.getValue().contested && !Boolean.TRUE.equals(lastContested.get(en.getKey()))) {
                Revision r = new Revision("contradiction", en.getKey(), "観測の対立: " + clip(en.getKey(), 40),
                        .74, en.getValue().evidenceIds.isEmpty() ? "" : en.getValue().evidenceIds.get(0), now);
                pending.add(r); history.add(r);
            }
            for (String var : new ArrayList<>(lastWinner.keySet())) if (!newStates.containsKey(var)) {
                String old = lastWinner.remove(var); lastContested.remove(var);
                Revision r = new Revision("evidence_retracted", var, "根拠撤回により未確定: " + clip(var, 40),
                        .72, "", now);
                pending.add(r); history.add(r);
            }
            for (Prediction p : newPreds.values()) {
                String old = lastPredictionOutcome.get(p.id);
                if ("open".equals(p.outcome)) { lastPredictionOutcome.putIfAbsent(p.id, "open"); continue; }
                if (old == null) { lastPredictionOutcome.putIfAbsent(p.id, "open"); old = "open"; }
                if (!p.outcome.equals(old)) {
                    Revision r = new Revision("hit".equals(p.outcome) ? "prediction_hit" : "prediction_miss", p.proposition,
                            ("hit".equals(p.outcome) ? "予測的中: " : "予測外れ: ") + clip(p.proposition, 56),
                            "hit".equals(p.outcome) ? .80 : .76, p.outcomeEvidence, now);
                    pending.add(r); history.add(r);
                    lastPredictionOutcome.put(p.id, p.outcome);
                }
            }
        } else {
            for (var en : newStates.entrySet()) { lastWinner.put(en.getKey(), en.getValue().value); lastContested.put(en.getKey(), en.getValue().contested); }
            for (Prediction p : newPreds.values()) lastPredictionOutcome.put(p.id, p.outcome);
        }
        claims.clear(); claims.putAll(allClaims); states.clear(); states.putAll(newStates);
        predictions.clear(); predictions.putAll(newPreds); retracted.clear(); retracted.addAll(retractedIds);
    }

    private static boolean isOutcome(Ev e) {
        String t = low(e.eventType);
        if (t.equals("payoff") || t.equals("resolution")) return true;
        return "prediction_outcome".equals(low(e.a("kind"))) || e.a("resolves_prediction") != null || e.a("hit") != null;
    }

    private static boolean hasClaimAttrs(Ev e) {
        return e.a("topic") != null && e.a("value") != null || e.a("person") != null && e.a("place") != null
                || e.a("owner") != null && e.a("object") != null || e.a("a") != null && e.a("b") != null
                || e.a("goal") != null || e.a("goal_text") != null || e.a("conflict") != null;
    }

    /** Maps the shared Ev schema to a claim variable. Never changes the source event or its confidence. */
    static Claim claimOf(Ev e) {
        if (e == null) return null;
        String t = low(e.eventType), var = null, val = null;
        boolean obs = !"inferred".equals(low(e.state)) && !"predicted".equals(low(e.state));
        if (e.a("topic") != null && e.a("value") != null && (t.equals("confirmation") || t.equals("observation") || t.equals("statement") || t.equals("claim"))) {
            var = "topic:" + e.a("topic"); val = e.a("value");
        } else if (t.equals("location") && e.a("person") != null && e.a("place") != null) {
            var = "location:" + e.a("person"); val = e.a("place");
        } else if (t.equals("possession") && e.a("object") != null && e.a("owner") != null) {
            var = "possession:" + e.a("object"); val = e.a("owner");
        } else if (t.equals("emotion") && e.a("person") != null && e.a("emotion") != null) {
            var = "emotion:" + e.a("person"); val = e.a("emotion");
        } else if (t.equals("relation") && e.a("a") != null && e.a("b") != null && e.a("relation") != null) {
            String a = e.a("a"), b = e.a("b"); if (a.compareTo(b) > 0) { String x = a; a = b; b = x; }
            var = "relation:" + a + "|" + b; val = e.a("relation");
        } else if (t.equals("member_of") && e.a("person") != null && e.a("organization") != null) {
            var = "member_of:" + e.a("person"); val = e.a("organization");
        } else if (e.a("goal") != null && e.a("person") != null) {
            var = "goal:" + e.a("person"); val = e.a("goal");
        } else if (e.a("conflict") != null) {
            var = "conflict:" + (e.a("a") == null ? "" : e.a("a")) + "|" + (e.a("b") == null ? "" : e.a("b")); val = e.a("conflict");
        }
        if (var == null || val == null) return null;
        return new Claim("claim:" + e.eventId, var, val, e.eventId, e.source == null ? "" : e.source,
                e.a("work") == null ? "" : e.a("work"), e.confidence, e.mediaMs, e.availableMs, System.nanoTime(),
                "confirmed_fact".equals(low(e.state)) || obs);
    }

    State truthOf(String variable) { return states.get(variable); }
    Map<String, State> states() { return Collections.unmodifiableMap(states); }
    List<Claim> claims() { return Collections.unmodifiableList(new ArrayList<>(claims.values())); }
    Collection<Prediction> predictions() { return Collections.unmodifiableCollection(new ArrayList<>(predictions.values())); }

    /** Event Calculus / bi-temporal query: holdsAt(variable, eventTime, asKnownAt) over the shared log. */
    State holdsAt(String variable, long eventTimeMs, long asKnownAtMs) {
        Set<String> retractedByThen = new LinkedHashSet<>();
        for (Ev e : relevant.values()) {
            if (e.availableMs > asKnownAtMs) continue;
            String t = e.retractsEventId != null ? e.retractsEventId : e.a("retracts_event_id");
            if (!blank(t)) retractedByThen.add(t);
            if (!blank(e.supersedesEventId)) retractedByThen.add(e.supersedesEventId);
        }
        List<Claim> visible = new ArrayList<>();
        for (Ev e : relevant.values()) {
            if (e.mediaMs > eventTimeMs || e.availableMs > asKnownAtMs) continue;
            if (retractedByThen.contains(e.eventId)) continue;
            String t = low(e.eventType);
            if (t.equals("retract") || t.equals("prediction")) continue;
            Claim c = claimOf(e);
            if (c != null && c.variable.equals(variable)) visible.add(c);
        }
        if (visible.isEmpty()) return new State(variable, null, UNRESOLVED, 0, List.of(), List.of(), false);
        visible.sort((a, b) -> {
            int c = Long.compare(b.eventTime, a.eventTime); if (c != 0) return c;
            c = Long.compare(b.availableMs, a.availableMs); if (c != 0) return c;
            return Double.compare(b.confidence, a.confidence);
        });
        Claim best = visible.get(0);
        List<String> alts = new ArrayList<>();
        for (Claim c : visible) if (!c.value.equals(best.value) && !alts.contains(c.value)) alts.add(c.value);
        return new State(variable, best.value, best.observed ? CONFIRMED : DERIVED, best.confidence, alts,
                List.of(best.evidenceId), !alts.isEmpty());
    }

    private boolean isRetractedAt(String evidenceId, long at) {
        if (!retracted.contains(evidenceId)) return false;
        for (Ev e : relevant.values()) {
            String t = e.retractsEventId != null ? e.retractsEventId : e.a("retracts_event_id");
            if (evidenceId.equals(t) && e.availableMs <= at) return true;
        }
        return false;
    }

    List<Revision> drainRevisions() { List<Revision> out = new ArrayList<>(pending); pending.clear(); return out; }
    List<Revision> history() { return Collections.unmodifiableList(history); }
    double brierScore() {
        double sum = 0; int n = 0;
        for (Prediction p : predictions.values()) if (!Double.isNaN(p.brier())) { sum += p.brier(); n++; }
        return n == 0 ? 0 : Math.round(sum / n * 10000.0) / 10000.0;
    }

    String summaryJson() {
        int contested = 0, open = 0; double b = brierScore();
        for (State s : states.values()) if (s.contested) contested++;
        for (Prediction p : predictions.values()) if ("open".equals(p.outcome)) open++;
        return "{\"claims\":" + claims.size() + ",\"variables\":" + states.size() + ",\"contested\":" + contested
                + ",\"predictions\":" + predictions.size() + ",\"open_predictions\":" + open + ",\"brier\":" + b + "}";
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }
    private static String low(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }
    private static String clip(String s, int max) { return s == null ? "" : s.length() <= max ? s : s.substring(0, max); }
}
