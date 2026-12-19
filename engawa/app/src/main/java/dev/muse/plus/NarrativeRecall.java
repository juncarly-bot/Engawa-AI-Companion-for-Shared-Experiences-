package dev.muse.plus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Retrieval over every memory layer. Recalling is separate from speaking: the result only feeds the
 * prompt and the decision trace, and CompanionPolicy still decides whether anything is said.
 *
 * Score = normalized BM25 (mem0 normalize_bm25) + entity boost (mem0 ENTITY_BOOST_WEIGHT 0.5, but only
 * for the same work-scoped entity id) + work match + importance, emotional weight and recency
 * (Generative Agents retrieve.py, Apache-2.0, fe05a71d3e4ed7d10bf68aa4eda6dd995ec070f4) + confidence
 * and approval − a penalty for memories used in the last few recalls.
 * Optional one-hop expansion follows A-MEM links (MIT, ceffb860f0712bbae97b184d440df62bc910ca8d,
 * memory_system.find_related_memories_raw); links come from shared entities and causes, not from a model.
 */
final class NarrativeRecall {
    /** One retrievable record. entityKeys are "workKey/entityId", so equal names in other works never match. */
    record Item(long id, String layer, String work, Set<String> entityKeys, String text, int importance,
                int emotion, long wall, long pos, int confidence, boolean approved, String holder, long cause) {}

    /** relative: blend mem0's sigmoid with score/max of the query, which avoids saturation on long queries. */
    record Options(boolean bm25, boolean entities, boolean spoilerCap, boolean hierarchy, boolean links,
                   boolean recency, boolean dedupe, boolean relative) {
        Options(boolean bm25, boolean entities, boolean spoilerCap, boolean hierarchy, boolean links, boolean recency, boolean dedupe) {
            this(bm25, entities, spoilerCap, hierarchy, links, recency, dedupe, false);
        }
        /** Adopted configuration; see MEMORY_RESEARCH.md for the ablation behind each switch. */
        static final Options FULL = new Options(true, true, true, false, false, true, true, true);
    }

    record Hit(Item item, double score, boolean linked) {}

    private final Map<Long, Item> items = new LinkedHashMap<>();
    private final MemoryIndex index = new MemoryIndex();
    private final Map<String, List<Long>> byEntity = new HashMap<>();
    private final java.util.ArrayDeque<Long> recent = new java.util.ArrayDeque<>();
    /**
     * Measured on the JVM: about 2.3 KB of heap per item (22.7 MB at 10k, 235 MB at 100k), so the
     * in-memory index is capped. The bound work is never evicted; other items go by importance and age.
     */
    static final int CAPACITY = 5000;
    private int capacity = CAPACITY;
    private String protectedWork = "";

    void capacity(int value) { capacity = Math.max(100, value); }
    void protect(String work) { protectedWork = work == null ? "" : work; }

    void clear() { items.clear(); byEntity.clear(); recent.clear(); index.clear(); }

    void put(Item item) {
        remove(item.id());
        items.put(item.id(), item);
        index.put(item.id(), item.text());
        for (String key : item.entityKeys()) byEntity.computeIfAbsent(key, k -> new ArrayList<>()).add(item.id());
        if (items.size() > capacity) evict(now(item));
    }

    private static long now(Item item) { return Math.max(item.wall(), 0); }

    /**
     * Removes the least valuable 5% of items. Unprotected items are chosen first; if the protected work alone (or
     * mostly) fills the pool, the least valuable protected items are evicted too so the capacity stays a hard bound
     * (F-003: a single protected work must not grow without limit).
     */
    private void evict(long now) {
        Comparator<Item> value = Comparator.comparingDouble(it -> it.importance() / 100.0 + (it.approved() ? .5 : 0)
                + Math.pow(.5, Math.max(0, now - it.wall()) / (30 * 86400000.0)));
        List<Item> order = new ArrayList<>();
        List<Item> protectedItems = new ArrayList<>();
        for (Item it : items.values()) {
            if (!protectedWork.isEmpty() && it.work().equals(protectedWork)) protectedItems.add(it);
            else order.add(it);
        }
        order.sort(value);
        protectedItems.sort(value);
        order.addAll(protectedItems);
        int drop = Math.max(1, capacity / 20);
        for (int i = 0; i < Math.min(drop, order.size()); i++) remove(order.get(i).id());
        // A single put can only add one item, but keep the bound exact even if capacity() was lowered.
        while (items.size() > capacity && !order.isEmpty()) remove(order.get(0).id());
    }

    void remove(long id) {
        Item old = items.remove(id);
        if (old == null) return;
        index.remove(id);
        for (String key : old.entityKeys()) {
            List<Long> list = byEntity.get(key);
            if (list != null) { list.remove(id); if (list.isEmpty()) byEntity.remove(key); }
        }
    }

    void removeWork(String work) {
        for (Item item : new ArrayList<>(items.values())) if (work.equals(item.work())) remove(item.id());
    }

    int size() { return items.size(); }

    /** Marks memories as used so the next recalls prefer something else (last 12 ids). */
    void used(List<Hit> hits) {
        for (Hit h : hits) { recent.remove(h.item().id()); recent.addLast(h.item().id()); }
        while (recent.size() > 12) recent.removeFirst();
    }

    /**
     * @param queryEntities work-scoped keys of characters recognized in the current evidence
     * @param work current work key or ""
     * @param cap spoiler boundary for the current work (Long.MAX_VALUE when no work is bound)
     */
    List<Hit> search(String query, Set<String> queryEntities, String work, long cap, long now, int limit, Options o) {
        Map<Long, Double> lexical = new HashMap<>();
        int terms = MemoryIndex.effectiveTerms(query);
        if (o.bm25()) {
            Map<Long, Double> raw = index.search(query);
            double max = raw.values().stream().mapToDouble(Double::doubleValue).max().orElse(1);
            raw.forEach((id, value) -> lexical.put(id, o.relative()
                    ? .5 * MemoryIndex.normalize(value, terms) + .5 * value / max : MemoryIndex.normalize(value, terms)));
        }
        else for (Item item : items.values()) {
            int overlap = Rules.relevance(query, item.text());
            if (overlap > 0) lexical.put(item.id(), Math.min(1, overlap / 6.0));
        }
        Set<Long> candidates = new HashSet<>(lexical.keySet());
        if (o.entities()) for (String key : queryEntities) candidates.addAll(byEntity.getOrDefault(key, List.of()));
        List<Hit> hits = new ArrayList<>();
        for (long id : candidates) {
            Item item = items.get(id);
            if (item == null || !allowed(item, work, cap, o)) continue;
            double score = score(item, lexical.getOrDefault(id, 0.0), queryEntities, work, now, o);
            // The repeat penalty reorders results; it does not hide a relevant memory.
            if (score < .22) continue;
            if (o.dedupe() && recent.contains(id)) score -= .3;
            hits.add(new Hit(item, score, false));
        }
        hits.sort(Comparator.comparingDouble((Hit h) -> -h.score()).thenComparingLong(h -> -h.item().id()));
        List<Hit> top = new ArrayList<>(hits.subList(0, Math.min(limit, hits.size())));
        if (o.links() && !top.isEmpty()) expand(top, work, cap, limit, o);
        return top;
    }

    private boolean allowed(Item item, String work, long cap, Options o) {
        if (!o.hierarchy() && item.layer().startsWith("digest")) return false;
        boolean sameWork = !work.isEmpty() && work.equals(item.work());
        if (o.spoilerCap() && sameWork && item.pos() > cap) return false;
        return true;
    }

    private double score(Item item, double lexical, Set<String> queryEntities, String work, long now, Options o) {
        double entity = 0;
        if (o.entities()) for (String key : item.entityKeys()) if (queryEntities.contains(key)) { entity = .5; break; }
        boolean sameWork = !work.isEmpty() && work.equals(item.work());
        double score = lexical + entity + (sameWork ? .15 : 0);
        if (lexical == 0 && entity == 0) return 0;
        score += .15 * item.importance() / 100.0 + .1 * item.emotion() / 100.0 + .1 * item.confidence() / 100.0;
        if (item.approved()) score += .08;
        if (o.recency() && item.wall() > 0 && now >= item.wall()) score += .12 * Math.pow(.5, (now - item.wall()) / (30 * 86400000.0));
        // Digests stand for many leaves; favour the specific leaf on an equal match.
        if (item.layer().startsWith("digest")) score -= .05;
        // Graphiti-style validity: a closed fact is history, ranked below the fact that holds now.
        if (o.spoilerCap() && item.layer().startsWith("過去の事実")) score -= .25;
        return score;
    }

    private void expand(List<Hit> top, String work, long cap, int limit, Options o) {
        Set<Long> present = new HashSet<>();
        for (Hit h : top) present.add(h.item().id());
        List<Hit> extra = new ArrayList<>();
        for (Hit h : List.copyOf(top)) {
            for (String key : h.item().entityKeys()) for (long id : byEntity.getOrDefault(key, List.of())) {
                Item n = items.get(id);
                if (n == null || present.contains(id) || !allowed(n, work, cap, o)) continue;
                boolean causal = n.cause() == h.item().id() || h.item().cause() == n.id();
                if (!causal && n.importance() < 70) continue;
                present.add(id);
                extra.add(new Hit(n, h.score() * .5, true));
            }
        }
        extra.sort(Comparator.comparingDouble((Hit h) -> -h.score()));
        for (Hit h : extra) { if (top.size() >= limit + 2) break; top.add(h); }
    }

    // ---------------------------------------------------------------- context budget (Letta)

    record Block(String name, String text, int tokens) {}

    /**
     * Letta (Apache-2.0, tag 0.16.8 = 1131535716e8a31c9a437f8695e25ac98f203a24, letta/constants.py
     * CORE_MEMORY_*_CHAR_LIMIT and SUMMARIZATION_TRIGGER_MULTIPLIER 0.9): pinned core memory has its own
     * limit, and once the assembled context passes 90% of the budget the lowest-ranked recalls are
     * dropped first. The model cannot edit these blocks; only on-device rules fill them.
     */
    static List<Block> budget(String core, List<String> recalled, String relation, int total) {
        List<Block> out = new ArrayList<>();
        String pinned = trim(core, total * 4 / 10);
        out.add(new Block("core", pinned, CallBudget.estimateTokens(pinned)));
        String rel = trim(relation, total * 15 / 100);
        int used = out.get(0).tokens() + CallBudget.estimateTokens(rel);
        StringBuilder memories = new StringBuilder();
        for (String line : recalled) {
            int cost = CallBudget.estimateTokens(line) + 1;
            if (used + cost > total * 9 / 10) break;
            memories.append(line).append('\n');
            used += cost;
        }
        out.add(new Block("recall", memories.toString().strip(), CallBudget.estimateTokens(memories.toString())));
        out.add(new Block("relation", rel, CallBudget.estimateTokens(rel)));
        return out;
    }

    static String trim(String text, int tokens) {
        if (text == null || text.isEmpty()) return "";
        if (CallBudget.estimateTokens(text) <= tokens) return text;
        StringBuilder out = new StringBuilder();
        for (String line : text.split("\n")) {
            if (CallBudget.estimateTokens(out + line) > tokens) break;
            out.append(line).append('\n');
        }
        return out.toString().strip();
    }
}
