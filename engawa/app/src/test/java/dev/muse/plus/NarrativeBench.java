package dev.muse.plus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Retrieval-only comparison (no LLM answers), modelled on LongMemEval question types
 * (MIT, xiaowu0162/LongMemEval 9e0b455f4ef0e2ab8f2e582289761153549043fc, src/retrieval/eval_utils.py
 * recall_any@k and NDCG@k). The public dataset could not be downloaded in the build sandbox, so a
 * seeded synthetic corpus of six works × 12 episodes is generated instead. Results are printed with
 * the prefix [bench] and copied into MEMORY_RESEARCH.md.
 *
 * Systems: B0 = the existing Store.related/MemoryRank scoring over flat text; then BM25 (mem0
 * normalization), + entity boost, + temporal validity and spoiler cap (Graphiti), + digests (RAPTOR),
 * + links (A-MEM). Each adds one algorithm to the previous one.
 */
public class NarrativeBench {
    static final long DAY = 86400000L, T0 = 1_800_000_000_000L;
    static final String[] PEOPLE = {"アキラ", "ミナ", "ユウキ", "ソラ", "カイ", "リコ", "ハル", "レン"};
    static final String[] PLACES = {"井戸", "塔", "港", "森", "城", "市場", "神殿", "洞窟"};
    static final String[] ADJ = {"青い", "古い", "赤い", "銀の", "小さな", "黒い"};
    static final String[] NOUNS = {"鍵", "手紙", "剣", "船", "地図", "指輪", "本", "箱", "仮面", "笛"};
    static final String[] VERBS = {"隠した", "見つけた", "壊した", "渡した", "盗んだ", "埋めた"};
    static final String[] RELATIONS = {"味方", "敵", "中立"};

    record Ev(int work, int episode, long offset, String actor, String place, String adj, String noun, String verb, int importance) {
        String text() { return actor + "が" + place + "で" + adj + noun + "を" + verb; }
    }
    record Rel(int work, int episode, String s, String o, String value) {}
    record Query(String type, int work, int capEpisode, String text, Set<String> correct, Set<String> wrong) {}

    static final class Corpus {
        final List<Ev> events = new ArrayList<>();
        final List<Rel> relations = new ArrayList<>();
        final List<Ev> unobserved = new ArrayList<>();
        int duplicatesFed, hallucinated;
    }

    static String title(int w) { return "作品" + (char) ('A' + w); }
    static String[] cast(int w) {
        // Works A and D share the names ユウキ and ミナ for different people.
        String[] c = new String[4];
        for (int i = 0; i < 4; i++) c[i] = PEOPLE[(w * 3 + i) % PEOPLE.length];
        if (w == 3) { c[0] = "ユウキ"; c[1] = "ミナ"; }
        if (w == 0) { c[0] = "ユウキ"; c[1] = "ミナ"; }
        return c;
    }

    static Corpus corpus(long seed) {
        Random r = new Random(seed);
        Corpus c = new Corpus();
        for (int w = 0; w < 6; w++) {
            String[] cast = cast(w);
            String[] state = {"味方", "味方"};
            for (int ep = 1; ep <= 12; ep++) {
                if (ep == 1 || r.nextInt(4) == 0) {
                    String next = ep == 1 ? "味方" : RELATIONS[r.nextInt(3)];
                    if (!next.equals(state[0]) || ep == 1) { c.relations.add(new Rel(w, ep, cast[0], cast[1], next)); state[0] = next; }
                }
                for (int i = 0; i < 8; i++) {
                    Ev e = new Ev(w, ep, i * 170000L + r.nextInt(60000), cast[r.nextInt(4)], PLACES[r.nextInt(PLACES.length)],
                            ADJ[r.nextInt(ADJ.length)], NOUNS[r.nextInt(NOUNS.length)], VERBS[r.nextInt(VERBS.length)], 20 + r.nextInt(76));
                    if (w == 5 && ep == 6) c.unobserved.add(e); else c.events.add(e);
                }
            }
        }
        return c;
    }

    /** Loads the corpus through the production write path (bind → apply). */
    static NarrativeMemory ingest(Corpus c, NarrativeScenarioTest.MapStore store, Map<String, String> keyOf) {
        NarrativeMemory m = new NarrativeMemory(store);
        for (int w = 0; w < 6; w++) {
            for (int ep = 1; ep <= 12; ep++) {
                if (w == 5 && ep == 6) continue;
                long wall = T0 - (60 - w * 10 - ep) * DAY;
                for (Ev e : c.events) {
                    if (e.work() != w || e.episode() != ep) continue;
                    m.bind(NarrativeMemory.ref(title(w) + " 第" + ep + "話"), "player", "動画", clock(e.offset()), wall + e.offset());
                    List<String> claims = new ArrayList<>();
                    if (ep == 1 && e.offset() < 170000) claims.add(cast(w)[0] + "|別名||" + alias(w) + "|observed");
                    // A model that claims to have seen something not on screen.
                    if (e.importance() % 7 == 0) { claims.add(cast(w)[2] + "|正体||" + "王" + (ep % 3) + "|observed"); c.hallucinated++; }
                    for (Rel rel : c.relations) if (rel.work() == w && rel.episode() == ep && e.offset() < 170000)
                        claims.add(rel.s() + "|関係|" + rel.o() + "|" + rel.value() + "|observed");
                    String evidence = e.text() + " " + String.join(" ", cast(w)) + " " + String.join(" ", RELATIONS) + (ep == 1 ? " " + alias(w) : "");
                    var note = NarrativeScenarioTest.note(e.text(), List.of(e.actor()), e.importance(), claims.toArray(new String[0]));
                    m.apply(note, evidence, 85, "", "", wall + e.offset());
                    // The same scene is often observed twice in a row.
                    if (e.importance() % 3 == 0) { m.apply(note, evidence, 85, "", "", wall + e.offset() + 20000); c.duplicatesFed++; }
                    for (var ev : m.current().events()) if (ev.text.equals(e.text()) && Math.abs(ev.pos - StoryGraph.position(ep, e.offset())) < 1000)
                        keyOf.put(key(e), m.current().key + "/e/" + ev.id);
                }
            }
            m.save();
        }
        return m;
    }

    static String alias(int w) { return "隊長" + "甲乙丙丁戊己".charAt(w); }

    static String clock(long ms) { return String.format(Locale.ROOT, "%d:%02d / 24:00", ms / 60000, ms / 1000 % 60); }
    static String key(Ev e) { return e.work() + "/" + e.episode() + "/" + e.offset(); }

    static List<Query> queries(Corpus c, NarrativeMemory m, Map<String, String> keyOf, long seed) {
        Random r = new Random(seed);
        List<Query> out = new ArrayList<>();
        List<Ev> pool = new ArrayList<>(c.events);
        for (int i = 0; i < 160; i++) {
            Ev e = pool.get(r.nextInt(pool.size()));
            String k = keyOf.get(key(e));
            if (k == null) continue;
            String type = e.episode() <= 3 ? "multi-session" : "single-hop";
            out.add(new Query(type, e.work(), 12, e.actor() + " " + e.place() + " " + e.noun() + "のこと", Set.of(k), Set.of()));
        }
        // Alias only: the query names the nickname, the memories use the real name.
        for (int i = 0; i < 40; i++) {
            Ev e = pool.get(r.nextInt(pool.size()));
            if (!e.actor().equals(cast(e.work())[0]) || !keyOf.containsKey(key(e))) continue;
            out.add(new Query("alias", e.work(), 12, alias(e.work()) + " " + e.place() + " " + e.noun(), Set.of(keyOf.get(key(e))), Set.of()));
        }
        // Same name, other work: the target lives in work D; work A has a different ユウキ.
        for (Ev e : c.events) if (e.work() == 3 && e.actor().equals("ユウキ") && keyOf.containsKey(key(e))) {
            Set<String> wrong = new HashSet<>();
            for (Ev o : c.events) if (o.work() == 0 && o.actor().equals("ユウキ") && keyOf.containsKey(key(o))) wrong.add(keyOf.get(key(o)));
            out.add(new Query("same-name", 3, 12, "ユウキ " + e.place() + " " + e.noun(), Set.of(keyOf.get(key(e))), wrong));
        }
        // Knowledge update and temporal reasoning over the changing relation.
        for (int w = 0; w < 6; w++) {
            List<Rel> rels = new ArrayList<>();
            for (Rel rel : c.relations) if (rel.work() == w) rels.add(rel);
            if (rels.size() < 2) continue;
            Rel last = rels.get(rels.size() - 1);
            final int work = w;
            out.add(new Query("knowledge-update", w, 12, last.s() + " " + last.o() + " 関係 今", Set.of("rel:" + w + ":" + last.episode()),
                    rels.subList(0, rels.size() - 1).stream().map(x -> "rel:" + work + ":" + x.episode()).collect(java.util.stream.Collectors.toSet())));
            for (int k = 0; k + 1 < rels.size(); k++) {
                Rel at = rels.get(k);
                int ep = rels.get(k + 1).episode() - 1;
                if (ep < at.episode()) continue;
                final int fw = w;
                Set<String> later = new HashSet<>();
                for (int j = k + 1; j < rels.size(); j++) later.add("rel:" + fw + ":" + rels.get(j).episode());
                out.add(new Query("temporal", w, ep, at.s() + " " + at.o() + " 関係 第" + ep + "話", Set.of("rel:" + w + ":" + at.episode()), later));
            }
        }
        // Spoilers: rewatching episode 4 and asking about something from episode 10.
        for (Ev e : c.events) if (e.episode() == 10 && e.importance() > 80 && keyOf.containsKey(key(e)))
            out.add(new Query("spoiler", e.work(), 4, e.actor() + " " + e.place() + " " + e.noun(), Set.of(), Set.of(keyOf.get(key(e)))));
        // Abstention: episode 6 of work F was never observed.
        for (Ev e : c.unobserved) out.add(new Query("abstention", 5, 12, e.actor() + " " + e.place() + " " + e.adj() + e.noun() + " 第6話", Set.of(), Set.of()));
        return out;
    }

    /** Ground-truth key of a recalled item, mapping fact items to the relation they encode. */
    static String truth(NarrativeMemory m, NarrativeRecall.Item item, Map<Long, String> reverse) {
        String k = reverse.getOrDefault(item.id(), "");
        if (k.contains("/f/")) {
            String[] parts = k.split("/");
            for (StoryGraph g : m.works()) if (g.key.equals(parts[0])) for (StoryGraph.Fact f : g.facts())
                if (("" + f.id).equals(parts[2])) return "rel:" + ("abcdef".indexOf(g.key.charAt(2))) + ":" + StoryGraph.episode(f.validFrom);
        }
        return k;
    }

    record Score(double recall, double precision, double ndcg, double mrr, double confusion, double stale, double spoilers,
                 double abstainHits, double micros, double tokens, int n) {}

    interface Ranker { List<NarrativeRecall.Item> rank(Query q, int k); }

    static Score evaluate(List<Query> qs, Ranker ranker, NarrativeMemory m, Map<Long, String> reverse, String type) {
        double rec = 0, prec = 0, ndcg = 0, mrr = 0, conf = 0, stale = 0, spoil = 0, abst = 0, time = 0, tokens = 0;
        int n = 0, nConf = 0, nStale = 0, nSpoil = 0, nAbst = 0;
        for (Query q : qs) {
            if (type != null && !type.equals(q.type())) continue;
            long t = System.nanoTime();
            List<NarrativeRecall.Item> top = ranker.rank(q, 4);
            time += (System.nanoTime() - t) / 1000.0;
            for (var it : top) tokens += CallBudget.estimateTokens(it.text());
            List<String> keys = new ArrayList<>();
            for (var it : top) keys.add(truth(m, it, reverse));
            if (q.type().equals("spoiler")) {
                nSpoil++;
                if (keys.stream().anyMatch(q.wrong()::contains)) spoil++;
                continue;
            }
            if (q.type().equals("abstention")) {
                nAbst++;
                if (!top.isEmpty()) abst++;
                continue;
            }
            n++;
            int rank = -1;
            for (int i = 0; i < keys.size(); i++) if (q.correct().contains(keys.get(i))) { rank = i; break; }
            if (rank >= 0) { rec++; mrr += 1.0 / (rank + 1); ndcg += 1 / (Math.log(rank + 2) / Math.log(2)); }
            prec += keys.stream().filter(q.correct()::contains).count() / 4.0;
            if (!q.wrong().isEmpty()) {
                int firstWrong = -1;
                for (int i = 0; i < keys.size(); i++) if (q.wrong().contains(keys.get(i))) { firstWrong = i; break; }
                boolean bad = firstWrong >= 0 && (rank < 0 || firstWrong < rank);
                if (q.type().equals("same-name")) { nConf++; if (bad) conf++; }
                else { nStale++; if (bad) stale++; }
            }
        }
        int all = n + nSpoil + nAbst;
        return new Score(n == 0 ? 0 : rec / n, n == 0 ? 0 : prec / n, n == 0 ? 0 : ndcg / n, n == 0 ? 0 : mrr / n,
                nConf == 0 ? 0 : conf / nConf, nStale == 0 ? 0 : stale / nStale, nSpoil == 0 ? 0 : spoil / nSpoil,
                nAbst == 0 ? 0 : abst / nAbst, all == 0 ? 0 : time / all, all == 0 ? 0 : tokens / all, n);
    }

    /** The existing scoring: Rules.relevance via MemoryRank over every row, no work, entity or time. */
    static Ranker baseline(NarrativeMemory m) {
        List<NarrativeRecall.Item> rows = new ArrayList<>();
        for (StoryGraph g : m.works()) {
            for (StoryGraph.Event e : g.events()) if ("event".equals(e.kind))
                rows.add(new NarrativeRecall.Item(itemId(m, g.key + "/e/" + e.id), "flat", g.key, Set.of(), e.text, e.importance, 0, e.wall, e.pos, e.confidence, false, "", 0));
            for (StoryGraph.Fact f : g.facts())
                rows.add(new NarrativeRecall.Item(itemId(m, g.key + "/f/" + f.id), "flat", g.key, Set.of(), g.render(f).replaceAll("（.*）$", ""), 60, 0, f.recordedAt, f.validFrom, f.confidence, false, "", 0));
        }
        return (q, k) -> {
            List<Object[]> scored = new ArrayList<>();
            for (var row : rows) {
                int s = MemoryRank.score("episode", row.text(), "ai", Math.max(1, row.importance() / 20), row.wall(), row.confidence(), false, q.text(), T0);
                if (s >= 0) scored.add(new Object[]{s, row});
            }
            scored.sort((a, b) -> (int) b[0] - (int) a[0]);
            List<NarrativeRecall.Item> out = new ArrayList<>();
            for (int i = 0; i < Math.min(k, scored.size()); i++) out.add((NarrativeRecall.Item) scored.get(i)[1]);
            return out;
        };
    }

    static long itemId(NarrativeMemory m, String key) {
        try {
            var f = NarrativeMemory.class.getDeclaredField("ids");
            f.setAccessible(true);
            @SuppressWarnings("unchecked") Map<String, Long> ids = (Map<String, Long>) f.get(m);
            return ids.getOrDefault(key, -1L);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    static Ranker narrative(NarrativeMemory m, NarrativeRecall.Options o) {
        return (q, k) -> {
            var g = bindFor(m, q);
            Set<String> keys = new HashSet<>();
            for (String name : NarrativeMemory.mentioned(g, q.text())) { var e = g.lookup(name); if (e != null) keys.add(g.key + "/" + e.id); }
            var hits = m.recall().search(q.text(), keys, g.key, g.cap(), T0, k, o);
            List<NarrativeRecall.Item> out = new ArrayList<>();
            for (var h : hits) if (out.size() < k) out.add(h.item());
            return out;
        };
    }

    /** Binds the work at the query's position without recording a new viewing (spoiler cap = position). */
    static StoryGraph bindFor(NarrativeMemory m, Query q) {
        for (StoryGraph g : m.works()) if (g.title.equals(title(q.work()))) {
            try {
                var f = StoryGraph.class.getDeclaredField("current");
                f.setAccessible(true);
                f.setLong(g, StoryGraph.position(q.capEpisode(), 23 * 60000L));
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            return g;
        }
        throw new AssertionError("missing work");
    }

    static Map<Long, String> reverse(NarrativeMemory m) {
        try {
            var f = NarrativeMemory.class.getDeclaredField("ids");
            f.setAccessible(true);
            @SuppressWarnings("unchecked") Map<String, Long> ids = (Map<String, Long>) f.get(m);
            Map<Long, String> out = new HashMap<>();
            ids.forEach((k, v) -> out.put(v, k));
            return out;
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    /** Rebuilds the full index for every work, as when each one is the bound work. */
    static void indexAll(NarrativeMemory m) {
        try {
            var method = NarrativeMemory.class.getDeclaredMethod("indexWork", StoryGraph.class, boolean.class);
            method.setAccessible(true);
            for (StoryGraph g : m.works()) method.invoke(m, g, true);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    static String row(String name, Score s) {
        return String.format(Locale.ROOT, "| %s | %.3f | %.3f | %.3f | %.3f | %.3f | %.3f | %.3f | %.3f | %.0f | %.1f |",
                name, s.recall(), s.precision(), s.ndcg(), s.mrr(), s.confusion(), s.stale(), s.spoilers(), s.abstainHits(), s.micros(), s.tokens());
    }

    @Test public void ablation() {
        Corpus c = corpus(11);
        var store = new NarrativeScenarioTest.MapStore();
        Map<String, String> keyOf = new HashMap<>();
        NarrativeMemory m = ingest(c, store, keyOf);
        indexAll(m);
        List<Query> qs = queries(c, m, keyOf, 5);
        Map<Long, String> reverse = reverse(m);
        Map<String, Long> fwd = new HashMap<>();
        reverse.forEach((k, v) -> fwd.put(v, k));
        // Translate ground-truth event keys to item keys known by the index.
        var systems = new java.util.LinkedHashMap<String, Ranker>();
        systems.put("B0 既存 (Rules.relevance+MemoryRank)", baseline(m));
        systems.put("+BM25 n-gram (mem0 正規化)", narrative(m, new NarrativeRecall.Options(true, false, false, false, false, false, false)));
        systems.put("+エンティティ (mem0 entity boost)", narrative(m, new NarrativeRecall.Options(true, true, false, false, false, false, false)));
        systems.put("+時間的妥当性・ネタバレ上限 (Graphiti)", narrative(m, new NarrativeRecall.Options(true, true, true, false, false, true, false)));
        systems.put("+階層要約 (RAPTOR)", narrative(m, new NarrativeRecall.Options(true, true, true, true, false, true, false)));
        systems.put("+リンク展開 (A-MEM)", narrative(m, new NarrativeRecall.Options(true, true, true, true, true, true, false)));
        systems.put("時間的妥当性 + 相対正規化（採用）", narrative(m, new NarrativeRecall.Options(true, true, true, false, false, true, false, true)));
        System.out.println("[bench] queries=" + qs.size() + " items=" + m.recall().size() + " events=" + c.events.size()
                + " stored=" + m.works().stream().mapToInt(g -> g.events().size()).sum() + " duplicatesFed=" + c.duplicatesFed
                + " storeBytes=" + store.bytes());
        System.out.println("[bench] | system | recall@4 | precision@4 | nDCG@4 | MRR | 人物混同 | 古い事実が上位 | ネタバレ | 不在質問への返却 | µs/検索 | tokens/検索 |");
        Map<String, Score> totals = new HashMap<>();
        for (var e : systems.entrySet()) {
            Score s = evaluate(qs, e.getValue(), m, reverse, null);
            totals.put(e.getKey(), s);
            System.out.println("[bench] " + row(e.getKey(), s));
        }
        for (String type : List.of("single-hop", "multi-session", "alias", "same-name", "knowledge-update", "temporal", "spoiler", "abstention")) {
            StringBuilder line = new StringBuilder("[bench] " + type + " recall@4:");
            for (var e : systems.entrySet()) {
                Score x = evaluate(qs, e.getValue(), m, reverse, type);
                line.append(String.format(Locale.ROOT, " %.2f", type.equals("spoiler") ? x.spoilers() : type.equals("abstention") ? x.abstainHits() : x.recall()));
            }
            System.out.println(line);
        }
        Score base = totals.get("B0 既存 (Rules.relevance+MemoryRank)");
        Score adopted = totals.get("時間的妥当性 + 相対正規化（採用）");
        assertTrue("adopted configuration must beat the baseline recall", adopted.recall() > base.recall());
        assertTrue("no spoilers with the cap", adopted.spoilers() == 0);
        assertTrue("less person confusion", adopted.confusion() <= base.confusion());
        // Duplicate rate: identical text in the same scene is stored once.
        long dup = 0;
        for (StoryGraph g : m.works()) {
            Set<String> seen = new HashSet<>();
            for (StoryGraph.Event ev : g.events()) if (!seen.add(ev.text + "@" + StoryGraph.episode(ev.pos) + "/" + StoryGraph.offset(ev.pos) / StoryGraph.SCENE_MS)) dup++;
        }
        System.out.println("[bench] duplicate events stored=" + dup + " of fed repeats " + c.duplicatesFed);
        long falseObserved = 0;
        for (StoryGraph g : m.works()) for (StoryGraph.Fact f : g.facts())
            if ("正体".equals(f.relation) && f.status.strength >= StoryGraph.Status.OBSERVED.strength) falseObserved++;
        System.out.println("[bench] hallucinated 'observed' claims=" + c.hallucinated + " stored as observed=" + falseObserved);
        assertEquals(0, falseObserved);
        // Abstention: the prompt must state that episode 6 of work F was never watched.
        StoryGraph f = bindFor(m, new Query("abstention", 5, 12, "", Set.of(), Set.of()));
        boolean notice = f.events().stream().anyMatch(ev -> "gap".equals(ev.kind) && ev.text.contains("第6話"));
        System.out.println("[bench] abstention notice for unobserved episode 6: " + notice);
        assertTrue(notice);
        // Context restoration after a restart: the pinned core of every work is identical after reload.
        int same = 0;
        var restoredStore = new NarrativeScenarioTest.MapStore();
        restoredStore.rows.putAll(store.rows);
        NarrativeMemory reloaded = new NarrativeMemory(restoredStore);
        for (StoryGraph g : reloaded.works()) if (g.toJson().equals(store.read("work:" + g.key))) same++;
        System.out.println("[bench] context restored after reload: " + same + "/" + m.works().size());
        assertEquals(m.works().size(), same);
        assertEquals(0, dup);
    }

    /**
     * How often purely lexical retrieval misses a paraphrase. This is the only case an embedding model
     * could improve; it is reported so that adding one can be judged against a measured gap.
     */
    @Test public void paraphraseGap() {
        String[][] pairs = {
                {"ミナがアキラを裏切った", "ミナ 寝返った"}, {"カイが城から逃げ出した", "カイ 脱出"}, {"ソラが泣いていた", "ソラ 涙"},
                {"リコが剣を盗んだ", "リコ 剣 奪った"}, {"ハルが船長を助けた", "ハル 船長 救った"}, {"レンが地図を燃やした", "レン 地図 焼いた"},
                {"ユウキが手紙を書いた", "ユウキ 手紙"}, {"アキラが塔に登った", "アキラ 塔"}, {"ミナが嘘をついた", "ミナ 偽った"},
                {"カイが王になった", "カイ 即位"}};
        NarrativeRecall recall = new NarrativeRecall();
        Random r = new Random(2);
        for (int i = 0; i < 2000; i++) recall.put(new NarrativeRecall.Item(1000 + i, "entry", "", Set.of(),
                PEOPLE[r.nextInt(8)] + "が" + PLACES[r.nextInt(8)] + "で" + NOUNS[r.nextInt(10)] + "を" + VERBS[r.nextInt(6)], 50, 0, T0, -1, 80, false, "", 0));
        for (int i = 0; i < pairs.length; i++) recall.put(new NarrativeRecall.Item(i + 1, "entry", "", Set.of(), pairs[i][0], 50, 0, T0, -1, 80, false, "", 0));
        int exact = 0, paraphrase = 0, paraTop1 = 0;
        for (int i = 0; i < pairs.length; i++) {
            final long id = i + 1;
            if (recall.search(pairs[i][0], Set.of(), "", Long.MAX_VALUE, T0, 4, NarrativeRecall.Options.FULL).stream().anyMatch(h -> h.item().id() == id)) exact++;
            var hits = recall.search(pairs[i][1], Set.of(), "", Long.MAX_VALUE, T0, 4, NarrativeRecall.Options.FULL);
            if (hits.stream().anyMatch(h -> h.item().id() == id)) paraphrase++;
            if (!hits.isEmpty() && hits.get(0).item().id() == id) paraTop1++;
        }
        System.out.printf(Locale.ROOT, "[paraphrase] exact wording recall@4=%.2f paraphrase recall@4=%.2f paraphrase top1=%.2f (n=%d, 2000 distractors)%n",
                exact / (double) pairs.length, paraphrase / (double) pairs.length, paraTop1 / (double) pairs.length, pairs.length);
        assertEquals(pairs.length, exact);
    }

    @Test public void loadAndLatency() {
        boolean large = "1".equals(System.getenv("ENGAWA_BENCH"));
        for (int n : large ? new int[]{1000, 10000, 100000} : new int[]{1000, 10000}) {
            for (boolean capped : new boolean[]{false, true}) load(n, capped);
        }
    }

    /**
     * capped=false: every row in the Java index (upper bound of quality, measured heap).
     * capped=true: production setting, 5,000 rows in memory plus the SQLite long-tail prefilter,
     * emulated here by the same word filter over the rows (the SQL time is measured on the host and device).
     */
    static void load(int n, boolean capped) {
        Random r = new Random(n);
        System.gc();
        Runtime rt = Runtime.getRuntime();
        long heap = rt.totalMemory() - rt.freeMemory();
        NarrativeRecall recall = new NarrativeRecall();
        if (!capped) recall.capacity(n + 1);
        List<String> texts = new ArrayList<>();
        List<Long> walls = new ArrayList<>();
        long t = System.nanoTime();
        for (int i = 0; i < n; i++) {
            String text = PEOPLE[r.nextInt(8)] + "が" + PLACES[r.nextInt(8)] + "で" + ADJ[r.nextInt(6)] + NOUNS[r.nextInt(10)] + "を"
                    + VERBS[r.nextInt(6)] + " 記録" + i;
            texts.add(text);
            long wall = T0 - r.nextInt(90) * DAY;
            walls.add(wall);
            recall.put(item(i, text, wall));
        }
        double insertMs = (System.nanoTime() - t) / 1e6;
        System.gc();
        long used = rt.totalMemory() - rt.freeMemory() - heap;
        List<Long> lat = new ArrayList<>();
        int found = 0, fallbacks = 0;
        for (int q = 0; q < 200; q++) {
            int target = r.nextInt(n);
            String query = texts.get(target).replaceAll("が|で|を", " ");
            long s = System.nanoTime();
            var hits = recall.search(query, Set.of(), "", Long.MAX_VALUE, T0, 4, NarrativeRecall.Options.FULL);
            if (capped && !NarrativeMemory.covers(hits, query)) {
                fallbacks++;
                List<String> words = NarrativeMemory.prefilterWords(query);
                int added = 0;
                for (int i = n - 1; i >= 0 && added < 200; i--) {
                    String text = texts.get(i);
                    if (words.stream().allMatch(text::contains)) { recall.put(item(i, text, walls.get(i))); added++; }
                }
                hits = recall.search(query, Set.of(), "", Long.MAX_VALUE, T0, 4, NarrativeRecall.Options.FULL);
            }
            lat.add(System.nanoTime() - s);
            if (hits.stream().anyMatch(h -> h.item().id() == target + 1)) found++;
        }
        lat.sort(null);
        System.out.printf(Locale.ROOT, "[load] n=%d %s insert=%.0fms heap≈%.1fMB indexed=%d search p50=%.2fms p95=%.2fms hit@4=%.2f long-tail=%d/200%n",
                n, capped ? "cap5000+long-tail" : "uncapped", insertMs, used / 1048576.0, recall.size(), lat.get(100) / 1e6, lat.get(190) / 1e6,
                found / 200.0, fallbacks);
        if (!capped || n <= NarrativeRecall.CAPACITY) assertTrue("p95 below 150 ms at n=" + n, lat.get(190) / 1e6 < 150);
    }

    static NarrativeRecall.Item item(int i, String text, long wall) {
        return new NarrativeRecall.Item(i + 1, "entry", "w" + (i % 20), Set.of("w" + (i % 20) + "/" + (i % 8)), text,
                20 + (i * 37) % 80, 0, wall, -1, 80, false, "", 0);
    }
}
