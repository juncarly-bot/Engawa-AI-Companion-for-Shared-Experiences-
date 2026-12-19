package dev.engawa.world;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.ToDoubleFunction;

/** Source-lineage graph with greedy weighted independent-set selection over root-observation sets. */
public final class EvidenceGraph {
    public static final class Node {
        public final String eventId;
        public final String eventType;
        public final String source;
        public final String sourceType;
        public final String state;
        public final long eventTime;
        public final long availableTime;
        public final double claimedConfidence;
        public final Set<String> roots;
        public final int depth;
        Node(String id, String type, String source, String sourceType, String state, long et, long at, double conf, Set<String> roots, int depth) {
            this.eventId = id; this.eventType = type; this.source = source; this.sourceType = sourceType; this.state = state;
            this.eventTime = et; this.availableTime = at; this.claimedConfidence = conf; this.roots = roots; this.depth = depth;
        }
    }

    public final Map<String, Node> nodes = new LinkedHashMap<>();
    public final List<String> order = new ArrayList<>();
    public final Map<String, Long> retractedAt = new LinkedHashMap<>();

    private static String canonical(String s) { return s == null ? "" : s.trim(); }

    private String topicKey(Ev ev) {
        for (String k : new String[]{"claim_key", "topic", "proposition", "hint", "issue"}) {
            if (ev.has(k)) return canonical(ev.a(k));
        }
        if (ev.has("cause") || ev.has("effect")) return canonical(ev.a("cause")) + "->" + canonical(ev.a("effect"));
        return ev.eventId;
    }

    public Node add(Ev ev) {
        Set<String> roots = new TreeSet<>();
        int depth = 0;
        if (!ev.lineageRoots.isEmpty()) {
            roots.addAll(ev.lineageRoots);
            depth = (ev.state.equals("inferred") || !ev.derivedFrom.isEmpty()) ? 1 : 0;
        } else if (ev.independenceKey != null) {
            roots.add("key:" + ev.independenceKey);
            depth = ev.state.equals("inferred") ? 1 : 0;
        } else if (!ev.derivedFrom.isEmpty()) {
            int maxDepth = 0;
            for (String ref : ev.derivedFrom) {
                Node n = nodes.get(ref);
                if (n != null) { roots.addAll(n.roots); maxDepth = Math.max(maxDepth, n.depth); }
                else roots.add("evt:" + ref);
            }
            if (roots.isEmpty()) roots.add("evt:" + ev.eventId);
            depth = maxDepth + 1;
        } else if ((ev.eventType.equals("statement") || ev.eventType.equals("claim") || ev.eventType.equals("causal_claim"))
                && (ev.sourceType.equals("testimony") || ev.sourceType.equals("witness") || ev.sourceType.equals("rumor"))) {
            roots.add("src:" + ev.source + ":" + topicKey(ev));
            depth = 0;
        } else if (!ev.eventType.equals("retraction") && ev.attrs.get("source_event_id") != null) {
            String ref = String.valueOf(ev.attrs.get("source_event_id"));
            Node n = nodes.get(ref);
            if (n != null) { roots.addAll(n.roots); depth = n.depth + 1; }
            else { roots.add("evt:" + ref); depth = 1; }
        } else {
            roots.add("evt:" + ev.eventId);
            depth = ev.state.equals("inferred") ? 1 : 0;
        }
        Node node = new Node(ev.eventId, ev.eventType, ev.source, ev.sourceType, ev.state, ev.mediaMs, ev.availableMs, ev.confidence, roots, depth);
        nodes.put(ev.eventId, node);
        order.add(ev.eventId);
        return node;
    }

    public Set<String> roots(String eventId) {
        Node n = nodes.get(eventId);
        if (n != null) return n.roots;
        Set<String> s = new TreeSet<>(); s.add("evt:" + eventId); return s;
    }

    public int depth(String eventId) {
        Node n = nodes.get(eventId);
        return n == null ? 0 : n.depth;
    }

    public static final class Selection {
        public final List<String> accepted = new ArrayList<>();
        public final Map<String, List<String>> rejected = new LinkedHashMap<>();
    }

    /** Greedy weighted independent set: an evidence item is rejected when its roots overlap an accepted item. */
    public Selection selectIndependent(List<String> ids, ToDoubleFunction<String> score) {
        List<String> uniq = new ArrayList<>(new LinkedHashSet<>(ids));
        uniq.sort((a, b) -> {
            int c = Double.compare(score.applyAsDouble(b), score.applyAsDouble(a));
            return c != 0 ? c : a.compareTo(b);
        });
        Selection sel = new Selection();
        Map<String, String> usedRoots = new LinkedHashMap<>();
        for (String eid : uniq) {
            List<String> overlaps = new ArrayList<>();
            for (String r : roots(eid)) {
                String owner = usedRoots.get(r);
                if (owner != null && !overlaps.contains(owner)) overlaps.add(owner);
            }
            if (!overlaps.isEmpty()) { sel.rejected.put(eid, overlaps); continue; }
            sel.accepted.add(eid);
            for (String r : roots(eid)) usedRoots.put(r, eid);
        }
        return sel;
    }
}
