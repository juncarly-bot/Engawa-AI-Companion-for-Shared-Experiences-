package dev.engawa.cognitive.truth;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JTMS/ATMS-lite truth maintenance engine (dependency-free, JDK/Android-portable).
 *
 * <p>Nodes carry an immutable provenance label ({@code observed}, {@code derived} or {@code assumed}).
 * A derived node can never be promoted to observed. Support and out-justifications are evaluated to a
 * fixpoint whenever evidence is added, removed or retracted, so removing one justification recursively
 * invalidates every descendant that has no remaining valid support. Alternative supports and alternative
 * hypothesis groups are retained unless {@link #retainAlternatives} is disabled (used as an ablation).</p>
 */
public final class TruthMaintenanceEngine {
    public static final String OBSERVED = "observed", DERIVED = "derived", ASSUMED = "assumed";
    public static final String IN = "IN", OUT = "OUT", UNKNOWN = "UNKNOWN", CONTRADICTED = "CONTRADICTED";
    public static final String SUPPORT = "support", OUT_JUSTIFICATION = "out";
    public static final String CONFLICT_NODE = "node_conflict", CONFLICT_EXCLUSIVE = "exclusive_pair";

    /** Retain all alternative supports / hypotheses. Disable only for the no-alt-hypotheses ablation. */
    public boolean retainAlternatives = true;
    /** Re-evaluate derived nodes after evidence/justification removal. Disable only for the no-reeval ablation. */
    public boolean propagateRetraction = true;

    public static final class Node {
        public final String id, proposition, provenance;
        public String alternativeGroup;
        public String state = UNKNOWN;
        public double confidence = 0.0, inConfidence = 0.0, outConfidence = 0.0;
        public boolean everIn = false, hasInSupport = false, hasOutSupport = false;

        Node(String id, String proposition, String provenance) {
            this.id = id;
            this.proposition = proposition;
            this.provenance = provenance;
        }

        public boolean isIn() { return IN.equals(state); }
    }

    public static final class Justification {
        public final String id, conclusionId, kind, label;
        public final List<String> antecedentIds;
        public final boolean base;
        public double ruleConfidence;
        public boolean active = true;

        Justification(String id, String conclusionId, String kind, String label, List<String> antecedentIds,
                      double ruleConfidence, boolean base) {
            this.id = id;
            this.conclusionId = conclusionId;
            this.kind = kind;
            this.label = label;
            this.antecedentIds = antecedentIds;
            this.ruleConfidence = ruleConfidence;
            this.base = base;
        }
    }

    public static final class Contradiction {
        public final String id, type, nodeId, otherNodeId;
        public final long detectedAt;
        public String status = "open", resolution = "";
        public long resolvedAt = -1;

        Contradiction(String id, String type, String nodeId, String otherNodeId, long detectedAt) {
            this.id = id;
            this.type = type;
            this.nodeId = nodeId;
            this.otherNodeId = otherNodeId;
            this.detectedAt = detectedAt;
        }
    }

    private final Map<String, Node> nodes = new LinkedHashMap<>();
    private final Map<String, Justification> justifications = new LinkedHashMap<>();
    private final Map<String, String> baseJustification = new LinkedHashMap<>();
    private final List<Contradiction> contradictions = new ArrayList<>();
    private final List<Map<String, Object>> versions = new ArrayList<>();
    private final List<String[]> exclusivePairs = new ArrayList<>();
    private int contradictionSeq = 0;
    private int versionSeq = 0;
    private int promotionBlocked = 0;

    static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }

    static double combine(List<Double> strengths) {
        double prod = 1.0;
        for (double s : strengths) prod *= (1.0 - clamp(s, 0.0, 0.999));
        return 1.0 - prod;
    }

    // ------------------------------------------------------------------ queries
    public Node node(String id) { return nodes.get(id); }
    public Collection<Node> nodes() { return nodes.values(); }
    public List<Justification> justifications() { return new ArrayList<>(justifications.values()); }
    public Justification justification(String id) { return justifications.get(id); }
    public List<Contradiction> contradictions() { return new ArrayList<>(contradictions); }
    public List<Map<String, Object>> history() { return new ArrayList<>(versions); }
    public int versionCount() { return versions.size(); }
    public int promotionBlockedObservations() { return promotionBlocked; }

    public String stateOf(String id) { Node n = nodes.get(id); return n == null ? "MISSING" : n.state; }
    public String provenanceOf(String id) { Node n = nodes.get(id); return n == null ? "MISSING" : n.provenance; }
    public double confidenceOf(String id) { Node n = nodes.get(id); return n == null ? 0.0 : n.confidence; }
    public boolean isIn(String id) { Node n = nodes.get(id); return n != null && IN.equals(n.state); }

    public List<Contradiction> openContradictions() {
        List<Contradiction> out = new ArrayList<>();
        for (Contradiction c : contradictions) if ("open".equals(c.status)) out.add(c);
        return out;
    }

    public boolean hasOpenContradiction(String nodeId) {
        for (Contradiction c : contradictions) {
            if (!"open".equals(c.status)) continue;
            if (nodeId.equals(c.nodeId) || nodeId.equals(c.otherNodeId)) return true;
        }
        return false;
    }

    public List<Node> alternatives(String group) {
        List<Node> out = new ArrayList<>();
        for (Node n : nodes.values()) if (ASSUMED.equals(n.provenance) && group != null && group.equals(n.alternativeGroup)) out.add(n);
        return out;
    }

    public List<Map<String, Object>> nodeHistory(String id) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> v : versions) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> chs = (List<Map<String, Object>>) v.get("changes");
            for (Map<String, Object> c : chs) {
                if (!id.equals(c.get("node"))) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("version", v.get("version"));
                m.put("at", v.get("at"));
                m.put("cause", v.get("cause"));
                m.putAll(c);
                out.add(m);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ mutations
    public Node observe(String id, String proposition, double confidence, String evidenceId, long at) {
        Node existing = nodes.get(id);
        if (existing != null) {
            // Provenance is immutable: an observed claim can never be attached to a derived/assumed node.
            if (!OBSERVED.equals(existing.provenance)) { promotionBlocked++; return existing; }
            Justification base = justifications.get(baseJustification.get(id));
            if (base != null && !base.active) {
                base.active = true;
                base.ruleConfidence = clamp(confidence, 0.01, 0.999);
                evaluate(at, "reobserve:" + id);
            }
            return existing;
        }
        Node n = new Node(id, proposition == null || proposition.isEmpty() ? id : proposition, OBSERVED);
        nodes.put(id, n);
        Justification j = new Justification("base:" + id, id, SUPPORT,
                "observation:" + (evidenceId == null ? id : evidenceId), List.of(), clamp(confidence, 0.01, 0.999), true);
        justifications.put(j.id, j);
        baseJustification.put(id, j.id);
        evaluate(at, "observe:" + id);
        return n;
    }

    public Node assume(String id, String proposition, double confidence, long at) {
        return assume(id, proposition, confidence, null, at);
    }

    public Node assume(String id, String proposition, double confidence, String group, long at) {
        Node existing = nodes.get(id);
        if (existing != null) {
            if (ASSUMED.equals(existing.provenance)) {
                Justification base = justifications.get(baseJustification.get(id));
                if (base != null && !base.active) {
                    base.active = true;
                    evaluate(at, "reassume:" + id);
                }
            }
            return existing;
        }
        if (!retainAlternatives && group != null) {
            for (Node n : nodes.values()) {
                if (!ASSUMED.equals(n.provenance) || !group.equals(n.alternativeGroup)) continue;
                Justification base = justifications.get(baseJustification.get(n.id));
                if (base != null) base.active = false;
            }
        }
        Node n = new Node(id, proposition == null || proposition.isEmpty() ? id : proposition, ASSUMED);
        n.alternativeGroup = group;
        nodes.put(id, n);
        Justification j = new Justification("base:" + id, id, SUPPORT,
                "assumption:" + (group == null ? id : group), List.of(), clamp(confidence, 0.01, 0.999), true);
        justifications.put(j.id, j);
        baseJustification.put(id, j.id);
        evaluate(at, "assume:" + id);
        return n;
    }

    public Node addJustification(String justId, List<String> antecedentIds, String conclusionId,
                                 double ruleConfidence, long at) {
        return addJustification(justId, antecedentIds, conclusionId, SUPPORT, ruleConfidence, "rule:" + justId, at);
    }

    public Node addJustification(String justId, List<String> antecedentIds, String conclusionId,
                                 double ruleConfidence, String label, long at) {
        return addJustification(justId, antecedentIds, conclusionId, SUPPORT, ruleConfidence, label, at);
    }

    public Node addOutJustification(String justId, List<String> antecedentIds, String conclusionId,
                                    double ruleConfidence, String label, long at) {
        return addJustification(justId, antecedentIds, conclusionId, OUT_JUSTIFICATION, ruleConfidence, label, at);
    }

    public Node addJustification(String justId, List<String> antecedentIds, String conclusionId, String kind,
                                 double ruleConfidence, String label, long at) {
        if (justId == null || justifications.containsKey(justId)) {
            throw new IllegalArgumentException("duplicate or null justification id: " + justId);
        }
        List<String> ants = new ArrayList<>();
        if (antecedentIds != null) {
            for (String a : antecedentIds) {
                if (!nodes.containsKey(a)) {
                    // JTMS-style: nodes exist independently of justifications; a missing antecedent is an
                    // unfounded derived node (UNKNOWN until some valid support reaches it).
                    nodes.put(a, new Node(a, a, DERIVED));
                }
                if (!ants.contains(a)) ants.add(a);
            }
        }
        Node conc = nodes.get(conclusionId);
        if (conc == null) {
            conc = new Node(conclusionId, conclusionId, DERIVED);
            nodes.put(conclusionId, conc);
        }
        if (SUPPORT.equals(kind) && !retainAlternatives) {
            // Ablation: newest support replaces older alternative supports for the same conclusion.
            for (Justification j : justifications.values()) {
                if (j.active && !j.base && SUPPORT.equals(j.kind) && j.conclusionId.equals(conclusionId)) j.active = false;
            }
        }
        Justification j = new Justification(justId, conclusionId, kind, label == null ? kind : label, ants,
                clamp(ruleConfidence, 0.01, 0.999), false);
        justifications.put(justId, j);
        evaluate(at, (OUT_JUSTIFICATION.equals(kind) ? "out-justify:" : "justify:") + justId);
        return conc;
    }

    public boolean removeJustification(String justId, long at) {
        Justification j = justifications.get(justId);
        if (j == null || !j.active) return false;
        j.active = false;
        if (!propagateRetraction) {
            // Ablation: no recursive re-evaluation of descendants.
            recordVersion(at, "remove-justification:" + justId, new LinkedHashMap<>(), 0, 0);
            return true;
        }
        evaluate(at, "remove-justification:" + justId);
        return true;
    }

    /** Retracts the observation/assumption backing an observed or assumed node. */
    public boolean retractEvidence(String nodeId, long at) {
        Node n = nodes.get(nodeId);
        if (n == null) return false;
        String baseId = baseJustification.get(nodeId);
        Justification base = baseId == null ? null : justifications.get(baseId);
        if (base == null || !base.active) return false;
        base.active = false;
        if (!propagateRetraction) {
            // Ablation: mark only the directly retracted node; descendants keep stale IN states.
            String beforeState = n.state;
            double beforeConf = n.confidence;
            n.state = OUT;
            n.confidence = 0.0;
            n.inConfidence = 0.0;
            n.outConfidence = 0.0;
            n.hasInSupport = false;
            n.hasOutSupport = false;
            Map<String, String[]> changes = new LinkedHashMap<>();
            changes.put(nodeId, new String[]{beforeState, OUT, Double.toString(beforeConf), "0.0"});
            recordVersion(at, "retract-evidence:" + nodeId, changes, 0, 0);
            return true;
        }
        evaluate(at, "retract-evidence:" + nodeId);
        return true;
    }

    /** Declares two nodes mutually exclusive (an ATMS-style nogood); both IN is reported as a contradiction. */
    public void declareExclusive(String a, String b, long at) {
        if (!nodes.containsKey(a) || !nodes.containsKey(b)) throw new IllegalArgumentException("unknown node in exclusive pair");
        String x = a.compareTo(b) <= 0 ? a : b, y = a.compareTo(b) <= 0 ? b : a;
        for (String[] p : exclusivePairs) if (p[0].equals(x) && p[1].equals(y)) return;
        exclusivePairs.add(new String[]{x, y});
        evaluate(at, "exclusive:" + x + "|" + y);
    }

    // ------------------------------------------------------------------ fixpoint evaluation
    private void evaluate(long at, String cause) {
        Map<String, String> beforeState = new LinkedHashMap<>();
        Map<String, Double> beforeConf = new LinkedHashMap<>();
        for (Node n : nodes.values()) { beforeState.put(n.id, n.state); beforeConf.put(n.id, n.confidence); }

        Map<String, String> wState = new LinkedHashMap<>();
        Map<String, Double> wConf = new LinkedHashMap<>();
        for (String id : nodes.keySet()) { wState.put(id, UNKNOWN); wConf.put(id, 0.0); }
        Map<String, Double> wIn = new LinkedHashMap<>(), wOut = new LinkedHashMap<>();
        Map<String, Boolean> wHasIn = new LinkedHashMap<>(), wHasOut = new LinkedHashMap<>();

        int maxPasses = Math.max(24, nodes.size() * 4 + 12);
        for (int pass = 0; pass < maxPasses; pass++) {
            Map<String, String> nState = new LinkedHashMap<>();
            Map<String, Double> nConf = new LinkedHashMap<>(), nIn = new LinkedHashMap<>(), nOut = new LinkedHashMap<>();
            Map<String, Boolean> nHasIn = new LinkedHashMap<>(), nHasOut = new LinkedHashMap<>();
            boolean changed = false;
            for (Node node : nodes.values()) {
                List<Double> ins = new ArrayList<>(), outs = new ArrayList<>();
                for (Justification j : justifications.values()) {
                    if (!j.active || !j.conclusionId.equals(node.id)) continue;
                    boolean valid = true;
                    for (String a : j.antecedentIds) if (!IN.equals(wState.get(a))) { valid = false; break; }
                    if (!valid) continue;
                    double strength = j.ruleConfidence;
                    for (String a : j.antecedentIds) strength *= wConf.get(a);
                    if (SUPPORT.equals(j.kind)) ins.add(clamp(strength, 0.0, 0.999));
                    else outs.add(clamp(strength, 0.0, 0.999));
                }
                double inC = combine(ins), outC = combine(outs);
                boolean hasIn = !ins.isEmpty(), hasOut = !outs.isEmpty();
                String st;
                double conf;
                if (hasIn && hasOut) { st = CONTRADICTED; conf = inC * (1.0 - outC); }
                else if (hasIn) { st = IN; conf = inC; }
                else if (hasOut) { st = OUT; conf = 1.0 - outC; }
                else if (node.everIn) { st = OUT; conf = 0.0; }
                else { st = UNKNOWN; conf = 0.0; }
                nState.put(node.id, st);
                nConf.put(node.id, conf);
                nIn.put(node.id, inC);
                nOut.put(node.id, outC);
                nHasIn.put(node.id, hasIn);
                nHasOut.put(node.id, hasOut);
                if (!st.equals(wState.get(node.id)) || Math.abs(conf - wConf.get(node.id)) > 1e-12) changed = true;
            }
            wState = nState; wConf = nConf; wIn = nIn; wOut = nOut; wHasIn = nHasIn; wHasOut = nHasOut;
            if (!changed) break;
        }

        Map<String, String[]> changes = new LinkedHashMap<>();
        for (Node node : nodes.values()) {
            String st = wState.get(node.id);
            double cf = wConf.get(node.id);
            node.state = st;
            node.confidence = cf;
            node.inConfidence = wIn.get(node.id);
            node.outConfidence = wOut.get(node.id);
            node.hasInSupport = Boolean.TRUE.equals(wHasIn.get(node.id));
            node.hasOutSupport = Boolean.TRUE.equals(wHasOut.get(node.id));
            if (IN.equals(st)) node.everIn = true;
            double bc = beforeConf.get(node.id);
            String bs = beforeState.get(node.id);
            if (!st.equals(bs) || Math.abs(cf - bc) > 1e-12) {
                changes.put(node.id, new String[]{bs, st, Double.toString(bc), Double.toString(cf)});
            }
        }

        int opened = 0, resolved = 0;
        for (Node node : nodes.values()) {
            Contradiction open = findOpen(CONFLICT_NODE, node.id, null);
            boolean conflictNow = node.hasInSupport && node.hasOutSupport;
            if (conflictNow && open == null) {
                contradictions.add(new Contradiction(nextContradictionId(), CONFLICT_NODE, node.id, null, at));
                opened++;
            } else if (!conflictNow && open != null) {
                open.status = "resolved";
                open.resolvedAt = at;
                if (IN.equals(node.state)) open.resolution = "opposing_support_removed";
                else if (OUT.equals(node.state)) open.resolution = "support_removed_or_defeated";
                else open.resolution = "supports_removed";
                resolved++;
            }
        }
        for (String[] pair : exclusivePairs) {
            Node a = nodes.get(pair[0]), b = nodes.get(pair[1]);
            Contradiction open = findOpen(CONFLICT_EXCLUSIVE, pair[0], pair[1]);
            boolean both = a != null && b != null && IN.equals(a.state) && IN.equals(b.state);
            if (both && open == null) {
                contradictions.add(new Contradiction(nextContradictionId(), CONFLICT_EXCLUSIVE, pair[0], pair[1], at));
                opened++;
            } else if (!both && open != null) {
                open.status = "resolved";
                open.resolvedAt = at;
                if (a != null && IN.equals(a.state)) open.resolution = "kept:" + pair[0];
                else if (b != null && IN.equals(b.state)) open.resolution = "kept:" + pair[1];
                else open.resolution = "neither_supported";
                resolved++;
            }
        }
        if (!changes.isEmpty() || opened > 0 || resolved > 0) recordVersion(at, cause, changes, opened, resolved);
    }

    private Contradiction findOpen(String type, String nodeId, String otherNodeId) {
        for (Contradiction c : contradictions) {
            if (!"open".equals(c.status) || !c.type.equals(type) || !c.nodeId.equals(nodeId)) continue;
            if (CONFLICT_EXCLUSIVE.equals(type)) {
                if (otherNodeId == null || !otherNodeId.equals(c.otherNodeId)) continue;
            }
            return c;
        }
        return null;
    }

    private String nextContradictionId() { return String.format("ctr-%04d", ++contradictionSeq); }

    private void recordVersion(long at, String cause, Map<String, String[]> changes, int opened, int resolved) {
        versionSeq++;
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("version", versionSeq);
        v.put("at", at);
        v.put("cause", cause);
        v.put("opened_contradictions", opened);
        v.put("resolved_contradictions", resolved);
        List<Object> chs = new ArrayList<>();
        for (Map.Entry<String, String[]> e : changes.entrySet()) {
            String[] c = e.getValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("node", e.getKey());
            m.put("before_state", c[0]);
            m.put("after_state", c[1]);
            m.put("before_confidence", Double.parseDouble(c[2]));
            m.put("after_confidence", Double.parseDouble(c[3]));
            chs.add(m);
        }
        v.put("changes", chs);
        versions.add(v);
    }
}
