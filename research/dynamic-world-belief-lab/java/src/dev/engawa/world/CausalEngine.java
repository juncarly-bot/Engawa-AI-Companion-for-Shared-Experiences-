package dev.engawa.world;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Causal candidate graph.  Temporal precedence never becomes a causal claim; edges are always
 * candidate / supported / refuted / unknown / stated_goal and never "confirmed_fact".
 * Mirrors the Python CausalEngine for structured causal events (causal_goal / causal_claim / causal_evidence).
 */
public final class CausalEngine {
    public static final long INF = 1_000_000_000_000_000L;
    public boolean modeRule, decay, dedup, sourceReliability, guard = true;
    public double halfLifeMs = 600_000.0, assertThreshold = 0.72, candidateThreshold = 0.35, refuteThreshold = 0.20, priorImplicit = 0.12;

    public static CausalEngine forVariant(String variant, EvidenceGraph graph, BeliefEngine beliefs) {
        CausalEngine c = new CausalEngine(graph, beliefs);
        String v = variant.toLowerCase();
        c.modeRule = v.equals("rule") || v.equals("rule_graph") || v.equals("bm25") || v.equals("bm25_flat");
        c.decay = !(c.modeRule || v.equals("bayes"));
        c.dedup = !(c.modeRule || v.equals("bayes") || v.equals("bayes_decay") || v.equals("multi_hypothesis"));
        c.sourceReliability = c.dedup;
        c.guard = !c.modeRule;
        if (v.equals("full_without_causal_guard")) c.guard = false;
        if (!c.decay) c.halfLifeMs = 0.0;
        return c;
    }

    static final class Node { String id, label; Long timeMs; long firstAvailable; }
    static final class Contrib { String evidenceId, kind, root; int polarity; double llr; long availableMs; }
    static final class Edge {
        String causeId, effectId; List<Contrib> contribs = new ArrayList<>(); boolean goal, directClaim;
        List<String> goalEvidenceIds = new ArrayList<>(), necessaryClaimIds = new ArrayList<>(), sufficientClaimIds = new ArrayList<>();
        long firstAvailable;
    }

    public final EvidenceGraph graph;
    public final BeliefEngine beliefs;
    public final Map<String, Node> nodes = new LinkedHashMap<>();
    public final Map<String, Edge> edges = new LinkedHashMap<>();
    public final List<Map<String, Object>> goalRecords = new ArrayList<>();

    public CausalEngine(EvidenceGraph graph, BeliefEngine beliefs) { this.graph = graph; this.beliefs = beliefs; }

    static double logit(double p) { p = Math.max(0.001, Math.min(0.999, p)); return Math.log(p / (1 - p)); }
    static double sigmoid(double x) { return x >= 0 ? 1.0 / (1.0 + Math.exp(-x)) : Math.exp(x) / (1.0 + Math.exp(x)); }
    static String canon(String s) { return s == null ? "" : s.trim(); }

    Node resolveNode(String eventId, String label, Long timeMs, long available) {
        if (eventId != null && !eventId.isEmpty()) {
            String id = "event:" + eventId;
            Node n = nodes.get(id);
            if (n == null) { n = new Node(); n.id = id; n.label = !canon(label).isEmpty() ? canon(label) : eventId; n.timeMs = timeMs; n.firstAvailable = available; nodes.put(id, n); }
            if (n.timeMs == null && timeMs != null) n.timeMs = timeMs;
            if (label != null && !label.isEmpty() && (n.label.equals(eventId) || n.label.isEmpty())) n.label = canon(label);
            return n;
        }
        String lab = canon(label); String id = "concept:" + lab;
        Node n = nodes.get(id);
        if (n == null) { n = new Node(); n.id = id; n.label = lab; n.timeMs = timeMs; n.firstAvailable = available; nodes.put(id, n); }
        else if (n.timeMs == null && timeMs != null) n.timeMs = timeMs;
        return n;
    }

    Long eventTime(String eventId, Object explicit) {
        if (explicit instanceof Number num) return num.longValue();
        if (eventId != null) { EvidenceGraph.Node n = graph.nodes.get(eventId); if (n != null) return n.eventTime; }
        return null;
    }

    Edge edge(Node c, Node e, long available) {
        String key = c.id + "|" + e.id;
        Edge ed = edges.get(key);
        if (ed == null) { ed = new Edge(); ed.causeId = c.id; ed.effectId = e.id; ed.firstAvailable = available; edges.put(key, ed); }
        return ed;
    }

    void addContrib(Edge ed, Ev ev, String kind, int polarity, double llr) {
        Contrib c = new Contrib();
        c.evidenceId = ev.eventId; c.kind = kind; c.polarity = polarity; c.llr = llr; c.availableMs = ev.availableMs;
        Set<String> roots = graph.roots(ev.eventId);
        c.root = roots.isEmpty() ? "evt:" + ev.eventId : roots.iterator().next();
        ed.contribs.add(c);
    }

    double srcRel(Ev ev) { return sourceReliability ? beliefs.reliability(ev.source, ev.sourceType, ev.availableMs) : 0.80; }

    public void observe(Ev ev) {
        if (ev.state.equals("retracted") || ev.state.equals("misrecognition")) return;
        if (ev.eventType.equals("causal_goal")) {
            String causeLabel = canon(ev.has("cause") ? ev.a("cause") : ev.a("reason"));
            if (causeLabel.isEmpty()) return;
            String effectEventId = ev.a("effect_event_id");
            String effectLabel = ev.has("effect") ? canon(ev.a("effect")) : "";
            if (effectLabel.isEmpty()) {
                if (ev.has("person") && ev.has("place")) effectLabel = ev.a("person") + "が" + ev.a("place") + "へ向かった";
                else effectLabel = ev.text.isEmpty() ? ev.eventId : ev.text;
            }
            Node cause = resolveNode(ev.a("cause_event_id"), causeLabel, eventTime(ev.a("cause_event_id"), ev.attrs.get("cause_time_ms")), ev.availableMs);
            Node effect = resolveNode(effectEventId, effectLabel, eventTime(effectEventId, ev.attrs.get("effect_time_ms")), ev.availableMs);
            Edge ed = edge(cause, effect, ev.availableMs);
            ed.goal = true; ed.directClaim = true; ed.goalEvidenceIds.add(ev.eventId);
            addContrib(ed, ev, "goal", 1, 1.45);
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("goal_event_id", ev.eventId); g.put("person", ev.a("person")); g.put("cause_id", cause.id); g.put("cause", causeLabel);
            g.put("effect_id", effect.id); g.put("effect", effectLabel); g.put("available_ms", ev.availableMs); g.put("media_ms", ev.mediaMs);
            goalRecords.add(g);
            return;
        }
        if (ev.eventType.equals("causal_claim")) {
            String causeLabel = canon(ev.a("cause")), effectLabel = canon(ev.a("effect"));
            String ceid = ev.a("cause_event_id"), eeid = ev.a("effect_event_id");
            if (causeLabel.isEmpty() || effectLabel.isEmpty()) return;
            Node cause = resolveNode(ceid, causeLabel, eventTime(ceid, ev.attrs.get("cause_time_ms")), ev.availableMs);
            Node effect = resolveNode(eeid, effectLabel, eventTime(eeid, ev.attrs.get("effect_time_ms")), ev.availableMs);
            Edge ed = edge(cause, effect, ev.availableMs);
            ed.directClaim = true;
            String pol = ev.has("polarity") ? ev.a("polarity").toLowerCase() : "support";
            int polarity = (pol.startsWith("refut") || pol.equals("oppose") || pol.equals("-1") || pol.equals("negative")) ? -1 : 1;
            String ct = (ev.has("claim_type") ? ev.a("claim_type") : ev.has("kind") ? ev.a("kind") : "cause").toLowerCase();
            double rel = srcRel(ev);
            double strength; String kind;
            if (ct.equals("mechanism")) { strength = 1.15; kind = "mechanism"; }
            else if (ct.equals("sufficiency") || ct.equals("sufficient")) { strength = 0.95; kind = "sufficiency_claim"; }
            else if (ct.equals("necessity") || ct.equals("necessary")) { strength = 0.95; kind = "necessity_claim"; }
            else {
                boolean implicit = (ev.ab("implicit", false) || ev.sourceType.equals("teacher"));
                strength = implicit ? 0.55 : 0.95; kind = implicit ? "claim_implicit" : "claim";
            }
            double base = logit(Math.max(0.25, Math.min(0.95, rel))) * strength;
            double llr = polarity * Math.max(-2.2, Math.min(2.2, base));
            addContrib(ed, ev, kind, polarity, llr);
            if (polarity > 0 && (ct.equals("necessity") || ct.equals("necessary"))) ed.necessaryClaimIds.add(ev.eventId);
            if (polarity > 0 && (ct.equals("sufficiency") || ct.equals("sufficient"))) ed.sufficientClaimIds.add(ev.eventId);
            return;
        }
        if (ev.eventType.equals("causal_evidence")) {
            String causeLabel = canon(ev.a("cause")), effectLabel = canon(ev.a("effect"));
            if (causeLabel.isEmpty() || effectLabel.isEmpty()) return;
            String ceid = ev.a("cause_event_id"), eeid = ev.a("effect_event_id");
            Node cause = resolveNode(ceid, causeLabel, eventTime(ceid, ev.attrs.get("cause_time_ms")), ev.availableMs);
            Node effect = resolveNode(eeid, effectLabel, eventTime(eeid, ev.attrs.get("effect_time_ms")), ev.availableMs);
            Edge ed = edge(cause, effect, ev.availableMs);
            String kind = ev.has("kind") ? ev.a("kind").toLowerCase() : "observation";
            if (kind.equals("covariation")) {
                double n11 = ev.ad("n11", 0), n10 = ev.ad("n10", 0), n01 = ev.ad("n01", 0), n00 = ev.ad("n00", 0);
                double p1 = (n11 + 0.5) / (n11 + n10 + 1.0), p0 = (n01 + 0.5) / (n01 + n00 + 1.0);
                double raw = Math.log(p1 / p0), n = n11 + n10 + n01 + n00;
                double llr = Math.max(-2.5, Math.min(2.5, raw * (n / (n + 4.0))));
                addContrib(ed, ev, "covariation", llr >= 0 ? 1 : -1, llr);
            } else if (kind.equals("counterevidence") || kind.equals("cause_without_effect") || kind.equals("effect_without_cause")) {
                boolean blocked = ev.ab("blocking", false) || ev.ab("blocked", false);
                Boolean cp = ev.attrs.get("cause_present") instanceof Boolean b ? b : null;
                Boolean ep = ev.attrs.get("effect_present") instanceof Boolean b ? b : null;
                boolean causeP = kind.equals("cause_without_effect") || Boolean.TRUE.equals(cp);
                boolean effectP = kind.equals("effect_without_cause") ? false : (!kind.equals("cause_without_effect") && Boolean.TRUE.equals(ep));
                if (kind.equals("cause_without_effect")) { causeP = true; effectP = false; }
                if (kind.equals("effect_without_cause")) { causeP = false; effectP = true; }
                if (causeP && !effectP) {
                    if (!blocked) addContrib(ed, ev, "counter_sufficiency", -1, -1.15);
                    else addContrib(ed, ev, "counterevidence_blocked", 1, -0.10);
                } else if (effectP && !causeP) addContrib(ed, ev, "counter_cause", -1, -0.55);
                else if (!causeP && !effectP) addContrib(ed, ev, "absence", 1, 0.35);
                else addContrib(ed, ev, "cooccurrence", 1, 0.65);
            } else if (kind.equals("absence")) addContrib(ed, ev, "absence", 1, 0.35);
            else if (kind.equals("mechanism")) {
                double llr = logit(Math.max(0.25, Math.min(0.95, srcRel(ev)))) * 1.15;
                addContrib(ed, ev, "mechanism", 1, Math.max(-2.0, Math.min(2.0, llr)));
            } else if (kind.equals("temporal") || kind.equals("precedence")) addContrib(ed, ev, "temporal_only", 1, 0.0);
            else addContrib(ed, ev, "claim", 1, logit(Math.max(0.25, Math.min(0.95, srcRel(ev)))) * 0.8);
        }
    }

    static final class EvalEdge {
        String candidateId, causeId, effectId, causeLabel, effectLabel, status; double posterior; long availableMs;
        Long causeTime, effectTime; int rootCount; boolean goal; String necessary = "unknown", sufficient = "unknown";
        List<String> evidenceIds = new ArrayList<>(), independentIds = new ArrayList<>(), duplicateIds = new ArrayList<>(), confoundedBy = new ArrayList<>();
        Map<String, Object> features = new LinkedHashMap<>();
    }

    EvalEdge evaluateEdge(Edge ed, long now, long cap, Set<String> retracted) {
        Node cause = nodes.get(ed.causeId), effect = nodes.get(ed.effectId);
        List<Contrib> active = new ArrayList<>();
        for (Contrib c : ed.contribs) {
            if (c.availableMs > now || retracted.contains(c.evidenceId)) continue;
            EvidenceGraph.Node n = graph.nodes.get(c.evidenceId);
            if (n != null && n.eventTime > cap) continue;
            active.add(c);
        }
        List<Contrib> accepted = new ArrayList<>(), rejected = new ArrayList<>();
        if (dedup) {
            List<String> ids = new ArrayList<>();
            for (Contrib c : active) ids.add(c.evidenceId);
            EvidenceGraph.Selection sel = graph.selectIndependent(ids, eid -> {
                for (Contrib c : active) if (c.evidenceId.equals(eid)) {
                    double w = Math.abs(c.llr);
                    if (decay && halfLifeMs > 0) w *= Math.pow(0.5, Math.max(0, now - c.availableMs) / halfLifeMs);
                    return w;
                }
                return 0.0;
            });
            Set<String> acc = new LinkedHashSet<>(sel.accepted);
            for (Contrib c : active) { if (acc.contains(c.evidenceId)) accepted.add(c); else if (sel.rejected.containsKey(c.evidenceId)) rejected.add(c); }
        } else accepted.addAll(active);
        EvalEdge e = new EvalEdge();
        e.candidateId = "causal-" + Integer.toHexString((ed.causeId + "|" + ed.effectId).hashCode());
        e.causeId = ed.causeId; e.effectId = ed.effectId; e.causeLabel = cause.label; e.effectLabel = effect.label;
        e.causeTime = cause.timeMs; e.effectTime = effect.timeMs; e.goal = ed.goal;
        for (Contrib c : active) if (!e.evidenceIds.contains(c.evidenceId)) e.evidenceIds.add(c.evidenceId);
        for (Contrib c : accepted) if (!e.independentIds.contains(c.evidenceId)) e.independentIds.add(c.evidenceId);
        for (Contrib c : rejected) if (!e.duplicateIds.contains(c.evidenceId)) e.duplicateIds.add(c.evidenceId);
        e.rootCount = accepted.size();
        for (Contrib c : accepted) if (c.availableMs > e.availableMs) e.availableMs = c.availableMs;
        if (modeRule) {
            boolean sup = false, ref = false, strong = false;
            for (Contrib c : active) {
                if (c.llr > 0) { sup = true; if (c.kind.equals("mechanism") || c.kind.equals("claim") || c.kind.equals("goal")) strong = true; }
                if (c.llr < 0) ref = true;
            }
            if (sup && !ref) {
                e.posterior = strong ? 0.85 : 0.6;
                e.status = (ed.goal && !strong) ? "stated_goal" : "supported";
            } else if (sup && ref) { e.posterior = 0.55; e.status = "candidate"; }
            else if (ref) { e.posterior = 0.2; e.status = "refuted"; }
            else { e.posterior = priorImplicit; e.status = "unknown"; }
            return e;
        }
        double llrTotal = ed.goal ? logit(0.55) : logit(priorImplicit);
        boolean temporalOk = false, temporalViolation = false;
        if (cause.timeMs != null && effect.timeMs != null) { temporalOk = cause.timeMs <= effect.timeMs; temporalViolation = cause.timeMs > effect.timeMs; }
        Map<String, Double> perKind = new LinkedHashMap<>();
        Map<String, Integer> perKindCount = new LinkedHashMap<>();
        for (Contrib c : accepted) {
            double w = 1.0;
            if (decay && halfLifeMs > 0) {
                w *= Math.pow(0.5, Math.max(0, now - c.availableMs) / halfLifeMs);
                if (cause.timeMs != null && effect.timeMs != null && !c.kind.startsWith("counter") && !c.kind.equals("absence") && !c.kind.equals("cooccurrence")) {
                    long lag = Math.max(0, effect.timeMs - cause.timeMs);
                    w *= Math.pow(0.5, lag / (4.0 * halfLifeMs));
                }
            }
            double contrib = c.llr * w;
            int capCount;
            switch (c.kind) { case "mechanism": capCount = 2; break; case "claim": capCount = 3; break; case "claim_implicit": capCount = 2; break; case "goal": capCount = 1; break; case "covariation": capCount = 1; break; default: capCount = 2; }
            int used = perKindCount.getOrDefault(c.kind, 0);
            if (used >= capCount && contrib > 0) continue;
            perKind.put(c.kind, perKind.getOrDefault(c.kind, 0.0) + contrib);
            perKindCount.put(c.kind, used + 1);
        }
        for (Map.Entry<String, Double> en : perKind.entrySet()) { e.features.put(en.getKey(), en.getValue()); llrTotal += en.getValue(); }
        if (temporalViolation) { llrTotal -= 3.0; e.features.put("temporal_violation", -3.0); }
        else if (temporalOk) { llrTotal += 0.15; e.features.put("temporal_ok", 0.15); }
        e.posterior = sigmoid(llrTotal);
        boolean hasSupport = false, hasRefute = false;
        for (Contrib c : accepted) { if (c.llr > 0 && !c.kind.equals("temporal_only")) hasSupport = true; if (c.llr < 0) hasRefute = true; }
        if (temporalViolation || (hasRefute && e.posterior < refuteThreshold)) e.status = "refuted";
        else if (e.posterior >= assertThreshold && hasSupport && !temporalViolation) e.status = "supported";
        else if (e.posterior >= candidateThreshold) e.status = "candidate";
        else if (hasRefute && e.posterior < candidateThreshold) e.status = e.posterior < refuteThreshold ? "refuted" : "unknown";
        else e.status = "unknown";
        if (ed.goal && e.status.equals("supported")) e.status = "stated_goal";
        boolean negSuf = false, negCause = false, negSuffClaim = false, posNec = false, negEffectWithoutCause = false;
        int absences = 0, cooc = 0;
        for (Contrib c : accepted) {
            if (c.llr < 0 && c.kind.equals("counter_sufficiency")) negSuf = true;
            if (c.llr < 0 && c.kind.equals("counter_cause")) negCause = true;
            if (c.kind.equals("necessity_claim") && c.llr > 0) posNec = true;
            if (c.kind.equals("absence") && c.llr > 0) absences++;
            if (c.kind.equals("sufficiency_claim") && c.llr > 0) negSuffClaim = true;
            if (c.kind.equals("cooccurrence") && c.llr > 0) cooc++;
        }
        if (negCause) e.necessary = "refuted";
        else if (!ed.necessaryClaimIds.isEmpty() && posNec) e.necessary = "supported_candidate";
        else if (absences >= 2) e.necessary = "supported_candidate";
        if (negSuf) e.sufficient = "refuted";
        else if (!ed.sufficientClaimIds.isEmpty() && negSuffClaim && !negSuf) e.sufficient = "supported_candidate";
        else if (cooc >= 2) e.sufficient = "supported_candidate";
        return e;
    }

    public List<EvalEdge> evaluate(long now, long cap, Set<String> retracted) {
        List<EvalEdge> list = new ArrayList<>();
        Map<String, EvalEdge> byPair = new LinkedHashMap<>();
        for (Edge ed : edges.values()) { EvalEdge e = evaluateEdge(ed, now, cap, retracted); list.add(e); byPair.put(e.causeId + "|" + e.effectId, e); }
        // confounder pass
        for (EvalEdge e : list) {
            List<String> confs = new ArrayList<>();
            for (EvalEdge a : list) {
                if (!a.effectId.equals(e.causeId) || !(a.status.equals("supported") || a.status.equals("stated_goal") || a.status.equals("candidate")) || a.posterior < 0.45) continue;
                String cid = a.causeId;
                if (cid.equals(e.causeId) || cid.equals(e.effectId)) continue;
                EvalEdge cb = byPair.get(cid + "|" + e.effectId);
                if (cb != null && (cb.status.equals("supported") || cb.status.equals("stated_goal") || cb.status.equals("candidate")) && cb.posterior >= 0.45) confs.add(cid);
            }
            if (!confs.isEmpty()) {
                java.util.Collections.sort(confs);
                e.confoundedBy.addAll(new LinkedHashSet<>(confs));
                if (!modeRule && guard && (e.status.equals("supported") || e.status.equals("stated_goal"))) {
                    double pen = 1.4 * Math.min(2, e.confoundedBy.size());
                    e.posterior = sigmoid(logit(e.posterior) - pen);
                    e.features.put("confounded_discount", -pen);
                    if (e.posterior < assertThreshold && e.status.equals("supported")) e.status = "candidate";
                }
            }
        }
        list.sort(Comparator.comparing((EvalEdge x) -> x.causeId).thenComparing(x -> x.effectId));
        return list;
    }

    public List<Map<String, Object>> toMaps(long now, long cap, Set<String> retracted) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (EvalEdge e : evaluate(now, cap, retracted)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("candidate_id", e.candidateId); m.put("cause_id", e.causeId); m.put("effect_id", e.effectId);
            m.put("cause_label", e.causeLabel); m.put("effect_label", e.effectLabel);
            m.put("status", e.status); m.put("posterior", e.posterior); m.put("asserted", (e.status.equals("supported") || e.status.equals("stated_goal")) && e.posterior >= assertThreshold);
            m.put("confounded_by", e.confoundedBy); m.put("necessary", e.necessary); m.put("sufficient", e.sufficient);
            m.put("evidence_ids", e.evidenceIds); m.put("independent_evidence_ids", e.independentIds); m.put("duplicate_evidence_ids", e.duplicateIds);
            m.put("root_count", e.rootCount); m.put("features", e.features); m.put("available_ms", e.availableMs);
            out.add(m);
        }
        return out;
    }
}
