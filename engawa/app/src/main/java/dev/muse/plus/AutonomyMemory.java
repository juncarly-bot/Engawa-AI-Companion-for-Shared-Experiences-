package dev.muse.plus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import static dev.muse.plus.AutonomyText.clamp;

/**
 * M10 shared-experience memory and reflection (research modules/memory.py, after Generative Agents): hybrid lexical
 * and hashed-semantic retrieval with robust normalisation, a spoiler guard per work, admission and merge rules against
 * memory pollution, insights only with real evidence ids, and utility-based forgetting. This is the engine's own
 * working memory; the user-visible memories stay in {@link Store} and {@link NarrativeMemory}.
 */
final class AutonomyMemory {
    private final AutonomyConfig c;
    private final AutonomyEmbedder embedder;
    final int maxNodes;
    final List<AutonomyTypes.MemoryNode> nodes = new ArrayList<>();
    final Map<String, AutonomyTypes.MemoryNode> byId = new HashMap<>();
    final Map<String, Set<String>> tokens = new HashMap<>();
    final Map<String, float[]> embeddings = new HashMap<>();
    final Map<String, Integer> access = new HashMap<>();
    int nextId = 1;
    double importanceAccum, lastReflectTs = -1e9;
    int sinceReflect;
    final Map<String, Integer> viewingCap = new LinkedHashMap<>();
    /**
     * Android deviation from the research M10 (Phase 8, tools/eval/phase8 reunion with Qwen): a reflection insight drawn
     * from several works was filed under the current work and outranked the shared experience itself. When true, an
     * insight belongs to a work only if all its evidence does, and AI-made memories (thoughts, insights) of another work
     * or of no work are not recalled for a work-scoped query. The parity tests switch it off to compare with research.
     */
    boolean grounded = true;

    AutonomyMemory(AutonomyConfig config, AutonomyEmbedder embedder, int maxNodes) {
        c = config; this.embedder = embedder; this.maxNodes = maxNodes;
    }

    private String newId() { return String.format(Locale.ROOT, "mem_%05d", nextId++); }

    /** Re-adds a restored node with its original index (no admission, merge or accounting). */
    void restore(AutonomyTypes.MemoryNode node, int accessCount) {
        nodes.add(node);
        byId.put(node.id, node);
        tokens.put(node.id, AutonomyText.tokens(node.indexText));
        embeddings.put(node.id, embedder.encode(node.indexText));
        access.put(node.id, accessCount);
    }

    void updateCap(String work, int pos) {
        if (!work.isEmpty() && pos >= 0 && pos > viewingCap.getOrDefault(work, -1)) viewingCap.put(work, pos);
    }

    private static double median(List<Double> v) {
        List<Double> s = new ArrayList<>(v);
        s.sort(null);
        int n = s.size();
        return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2.0;
    }

    static Map<String, Double> robust(Map<String, Double> values) {
        Map<String, Double> out = new LinkedHashMap<>();
        if (values.isEmpty()) return out;
        List<Double> vals = new ArrayList<>(values.values());
        if (vals.size() == 1) { for (String k : values.keySet()) out.put(k, .5); return out; }
        double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
        for (double v : vals) { lo = Math.min(lo, v); hi = Math.max(hi, v); }
        if (hi - lo < 1e-9) { for (String k : values.keySet()) out.put(k, .5); return out; }
        double med = median(vals);
        List<Double> sorted = new ArrayList<>(vals);
        sorted.sort(null);
        double q1 = sorted.get(sorted.size() / 4), q3 = sorted.get(3 * sorted.size() / 4);
        double scale = Math.max(Math.max(q3 - q1, (hi - lo) * .25), 1e-6);
        for (var e : values.entrySet()) {
            double z = clamp((e.getValue() - med) / scale, -4, 4);
            out.put(e.getKey(), 1.0 / (1.0 + Math.exp(-1.2 * z)));
        }
        return out;
    }

    private void evict(double now) {
        if (nodes.size() <= maxNodes) return;
        int worst = 0; double worstVal = Double.POSITIVE_INFINITY;
        for (int i = 0; i < nodes.size(); i++) {
            var n = nodes.get(i);
            double age = Math.max(0.0, (now - n.lastAccessedTs) / 86400.0);
            double util = n.poignancy + 1.5 * Math.log1p(access.getOrDefault(n.id, 0))
                    + ("insight".equals(n.kind) ? 3.0 : "chat".equals(n.kind) ? 1.5 : 0.0)
                    + (n.evidenceIds.isEmpty() ? 0.0 : 1.2) - .12 * Math.log1p(age);
            if (util < worstVal) { worstVal = util; worst = i; }
        }
        var old = nodes.remove(worst);
        byId.remove(old.id); tokens.remove(old.id); embeddings.remove(old.id); access.remove(old.id);
    }

    AutonomyTypes.MemoryNode add(double t, int day, String session, String work, int pos, String kind, String source, String text,
                                 double poignancy, double confidence, List<String> entities, List<String> topics,
                                 List<String> evidence, boolean external) {
        String clean = text == null ? "" : text.strip();
        if (clean.isEmpty()) return null;
        if (!work.isEmpty() && pos >= 0) updateCap(work, pos);
        double minPoig = 1.5 + 8.5 * c.mem_min_admission_importance;
        if ("episode".equals(kind) && poignancy < minPoig && entities.isEmpty() && topics.isEmpty()) return null;
        List<String> ents = new ArrayList<>(entities), tops = new ArrayList<>(topics);
        List<String> both = new ArrayList<>(ents);
        both.addAll(tops);
        String full = clean + " " + work + " " + String.join(" ", both);
        Set<String> toks = AutonomyText.tokens(full);
        float[] emb = embedder.encode(full);
        if ("episode".equals(kind) && !nodes.isEmpty()) {
            int from = Math.max(0, nodes.size() - 8);
            for (int i = nodes.size() - 1; i >= from; i--) {
                var prev = nodes.get(i);
                if (!"episode".equals(prev.kind) || !prev.sessionId.equals(session)) continue;
                if (t - prev.tSec > 120.0) break;
                float[] pe = embeddings.get(prev.id);
                if (pe != null && AutonomyEmbedder.dot(emb, pe) >= c.mem_dup_merge_sim) {
                    prev.poignancy = Math.max(prev.poignancy, clamp(poignancy, 1, 10));
                    prev.lastAccessedTs = t;
                    for (String e : ents) if (!prev.entities.contains(e)) prev.entities.add(e);
                    for (String tp : tops) if (!prev.topics.contains(tp)) prev.topics.add(tp);
                    return prev;
                }
            }
        }
        var node = new AutonomyTypes.MemoryNode();
        node.id = newId(); node.tSec = t; node.day = day; node.sessionId = session; node.work = work; node.storyPos = pos;
        node.kind = kind; node.source = source; node.text = clean; node.poignancy = clamp(poignancy, 1, 10);
        node.confidence = clamp(confidence, 0, 1); node.entities = ents; node.topics = tops;
        node.evidenceIds = new ArrayList<>(evidence); node.lastAccessedTs = t; node.externalAllowed = external; node.indexText = full;
        nodes.add(node);
        byId.put(node.id, node); tokens.put(node.id, toks); embeddings.put(node.id, emb); access.put(node.id, 0);
        if (("episode".equals(kind) || "chat".equals(kind)) && external) { importanceAccum += node.poignancy; sinceReflect++; }
        while (nodes.size() > maxNodes) evict(t);
        return node;
    }

    boolean shouldReflect(double now, boolean sessionChanged) {
        if (!c.enable_memory_reflection || sinceReflect < c.reflection_min_nodes) return false;
        if (sessionChanged && importanceAccum >= c.reflection_importance_threshold * .72) return true;
        if (importanceAccum < c.reflection_importance_threshold) return false;
        return !(c.reflection_on_session_end && now - lastReflectTs < c.reflection_min_interval_sec);
    }

    JSONArray recentForReflection(int limit) {
        List<AutonomyTypes.MemoryNode> eligible = new ArrayList<>();
        for (var n : nodes) if (n.externalAllowed && ("episode".equals(n.kind) || "chat".equals(n.kind))) eligible.add(n);
        JSONArray out = new JSONArray();
        try {
            for (var n : eligible.subList(Math.max(0, eligible.size() - limit), eligible.size()))
                out.put(new JSONObject().put("node_id", n.id).put("work", n.work).put("session_id", n.sessionId)
                        .put("text", AutonomyText.head(n.text, 90)).put("entities", new JSONArray(n.entities))
                        .put("topics", new JSONArray(n.topics)).put("poignancy", AutonomyText.round(n.poignancy, 2)));
        } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
        return out;
    }

    List<AutonomyTypes.MemoryNode> commitReflection(JSONArray insights, double t, int day, String session, String work) {
        List<AutonomyTypes.MemoryNode> created = new ArrayList<>();
        for (int i = 0; insights != null && i < insights.length(); i++) {
            JSONObject ins = insights.optJSONObject(i);
            if (ins == null) continue;
            String text = ins.optString("text", "").strip();
            List<String> ev = new ArrayList<>();
            JSONArray ids = ins.optJSONArray("evidence_ids");
            for (int j = 0; ids != null && j < ids.length(); j++) {
                String id = String.valueOf(ids.opt(j));
                if (byId.containsKey(id)) ev.add(id);
            }
            if (text.isEmpty() || ev.isEmpty()) continue;
            var topicSet = new LinkedHashSet<String>();
            String tk = ins.optString("topic_key", "").strip(), it = ins.optString("interest_topic", "").strip();
            if (!tk.isEmpty()) topicSet.add(tk);
            if (!it.isEmpty()) topicSet.add(it);
            var ents = new LinkedHashSet<String>();
            for (String id : ev) ents.addAll(byId.get(id).entities);
            List<String> entList = new ArrayList<>(ents);
            double poig = ins.optDouble("poignancy", 6.5);
            if (!Double.isFinite(poig)) poig = 6.5;
            String home = work;
            int pos = viewingCap.getOrDefault(work, -1);
            if (grounded) {
                var works = new LinkedHashSet<String>();
                int last = -1;
                for (String id : ev) { var e = byId.get(id); works.add(e.work); last = Math.max(last, e.storyPos); }
                home = works.size() == 1 ? works.iterator().next() : "";
                pos = home.isEmpty() ? -1 : last;
            }
            var node = add(t, day, session, home, pos, "insight", "ai", text, poig, .80,
                    entList.subList(0, Math.min(6, entList.size())), new ArrayList<>(topicSet), ev, true);
            if (node != null) created.add(node);
        }
        importanceAccum = 0; sinceReflect = 0; lastReflectTs = t;
        return created;
    }

    List<AutonomyTypes.MemoryNode> retrieve(String query, double now, String work, List<String> entities, List<String> topics,
                                            Integer topK, boolean requireExternal, boolean touch) {
        int k = topK == null ? c.recall_top_k : topK;
        int cap = work.isEmpty() ? -1 : viewingCap.getOrDefault(work, -1);
        List<AutonomyTypes.MemoryNode> cands = new ArrayList<>();
        for (var n : nodes) {
            if (n.tSec > now || requireExternal && !n.externalAllowed) continue;
            if (!work.isEmpty() && n.work.equals(work) && cap >= 0 && n.storyPos > cap) continue;
            if (grounded && !work.isEmpty() && "ai".equals(n.source) && !n.work.equals(work)) continue;
            cands.add(n);
        }
        if (cands.isEmpty()) return List.of();
        if (!c.enable_memory_reflection) {
            List<AutonomyTypes.MemoryNode> plain = new ArrayList<>();
            for (var n : cands) if (!"insight".equals(n.kind)) plain.add(n);
            return new ArrayList<>(plain.subList(Math.max(0, plain.size() - k), plain.size()));
        }
        List<AutonomyTypes.MemoryNode> ordered = new ArrayList<>(cands);
        ordered.sort(Comparator.comparingDouble((AutonomyTypes.MemoryNode n) -> n.lastAccessedTs).thenComparingDouble(n -> n.tSec));
        Set<String> q = AutonomyText.tokens(query);
        Set<String> qe = new LinkedHashSet<>(entities), qt = new LinkedHashSet<>(topics);
        var union = new LinkedHashSet<>(qe);
        union.addAll(qt);
        float[] qEmb = embedder.encode(query + " " + work + " " + String.join(" ", union));
        Map<String, Double> rec = new LinkedHashMap<>(), imp = new LinkedHashMap<>(), lex = new LinkedHashMap<>(), sem = new LinkedHashMap<>();
        int n = ordered.size();
        for (int i = 0; i < n; i++) {
            var node = ordered.get(i);
            rec.put(node.id, Math.pow(c.mem_recency_decay, n - 1 - i));
            imp.put(node.id, node.poignancy);
            Set<String> nt = tokens.getOrDefault(node.id, Set.of());
            double overlap = 0;
            if (!q.isEmpty()) { int inter = 0; for (String x : q) if (nt.contains(x)) inter++; overlap = inter / (double) Math.max(1, q.size()); }
            int ent = 0, top = 0;
            for (String x : new LinkedHashSet<>(node.entities)) if (qe.contains(x)) ent++;
            for (String x : new LinkedHashSet<>(node.topics)) if (qt.contains(x)) top++;
            lex.put(node.id, overlap + .48 * ent + .32 * top + (!work.isEmpty() && node.work.equals(work) ? .25 : 0.0));
            sem.put(node.id, Math.max(0.0, AutonomyEmbedder.dot(embeddings.get(node.id), qEmb)));
        }
        var recN = robust(rec); var impN = robust(imp); var lexN = robust(lex); var semN = robust(sem);
        List<Object[]> scored = new ArrayList<>();
        boolean hasQuery = !q.isEmpty() || !qe.isEmpty() || !qt.isEmpty();
        for (var node : ordered) {
            if (hasQuery && lex.get(node.id) <= .01 && sem.get(node.id) < .22) continue;
            double pen = "ai".equals(node.source) ? .65 * (1.0 - node.confidence) : 0.0;
            if ("thought".equals(node.kind) && "ai".equals(node.source)) pen += .25;
            // Observed experiences come before the AI's own reflections about them (Android deviation, see grounded).
            if (grounded && "insight".equals(node.kind) && "ai".equals(node.source)) pen += .25;
            double total = c.mem_w_recency * recN.get(node.id) + c.mem_w_importance * impN.get(node.id)
                    + c.mem_w_relevance * lexN.get(node.id) + c.mem_w_semantic * semN.get(node.id) - pen;
            scored.add(new Object[]{total, node});
        }
        scored.sort(Comparator.comparingDouble((Object[] x) -> (double) x[0]).reversed());
        List<AutonomyTypes.MemoryNode> chosen = new ArrayList<>();
        for (int i = 0; i < Math.min(k, scored.size()); i++) chosen.add((AutonomyTypes.MemoryNode) scored.get(i)[1]);
        if (touch) for (var node : chosen) { node.lastAccessedTs = now; access.merge(node.id, 1, Integer::sum); }
        return chosen;
    }

    /** Read-only recall check (research answer_probe): {ok, recalled ids}. */
    JSONObject probe(String query, String work, List<String> expected, List<String> forbidden, int minMatch, double now) {
        var recalled = retrieve(query, now, work, List.of(), List.of(), Math.max(4, c.recall_top_k), true, false);
        StringBuilder blob = new StringBuilder();
        List<String> ids = new ArrayList<>();
        for (var n : recalled) {
            if (blob.length() > 0) blob.append(' ');
            List<String> both = new ArrayList<>(n.entities);
            both.addAll(n.topics);
            blob.append(n.text).append(' ').append(String.join(" ", both));
            ids.add(n.id);
        }
        int matched = 0, bad = 0;
        for (String kw : expected) if (blob.indexOf(kw) >= 0) matched++;
        for (String kw : forbidden) if (blob.indexOf(kw) >= 0) bad++;
        try {
            return new JSONObject().put("ok", matched >= minMatch && bad == 0).put("recalled_ids", new JSONArray(ids));
        } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
    }
}
