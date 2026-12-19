package dev.engawa.cognitive.memory;

import dev.engawa.episodic.BenchUtil;
import dev.engawa.episodic.Json;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallHit;
import dev.engawa.episodic.RecallQuery;
import dev.engawa.episodic.RecallResult;
import dev.engawa.episodic.RememberRequest;
import dev.engawa.episodic.RememberResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Stage 3 synthetic scale benchmark: 10k / 100k records over a 730-day virtual timeline with checkpoints
 * at 30/90/365/730 days, knowledge updates, deletions (live + reopen + vacuum), scoped records, absent-token
 * abstention and hot+cold latency percentiles. Synthetic: clearly separate from public real data.
 */
public final class Stage3SyntheticBenchmark {
    static final long DAY = 86_400_000L;
    static final long T0 = 1_700_000_000_000L; // 2023-11-14 UTC

    static final class Ev {
        long at; String op = "add"; String key = "";
        RememberRequest req; long target = -1;
    }
    static final class Item {
        String key, text, work = "", person = "", personId = "", slotKey = "", slotValue = "", session = "";
        long at; int importance = 50; boolean pinned = false;
    }
    static final class Metric {
        int n, hit, abstain, stale, deletedHit;
        List<Long> lat = new ArrayList<>();
    }

    static final String[] WORDS = ("amber cedar glass harbor ivory juniper kettle lantern meadow nickel orchard pebble quartz ribbon saddle timber velvet willow zenith "
            + "barnacle cinder drizzle ember fern grove hollow ink jasmine kelp lagoon marble nectar opal prairie quill reed saffron thistle umber vapor walnut yarrow").split(" ");
    static final String[] TEMPLATES = {
            "I spent %d minutes near the %s %s and packed a %s for the trip.",
            "Today I compared %d options for the %s %s while writing notes in a %s notebook.",
            "A neighbor recommended the %s %s and mentioned %d days of rain was coming.",
            "I moved the %s %s closer to the %s shelf after %d weeks of waiting.",
            "We walked past %d signs for the %s %s and stopped near a %s.",
            "The %s %s arrived with %d spare parts and a %s manual.",
            "I planted a %s near the %s %s and watered it %d times.",
            "Our plan for the %s %s includes %d stops and a %s blanket."
    };

    public static void main(String[] argv) throws Exception {
        List<Integer> sizes = new ArrayList<>();
        List<Integer> horizons = new ArrayList<>();
        String storeType = "file", outDir = null; Path workDir = null; long seed = 42;
        for (int i = 0; i < argv.length; i++) {
            switch (argv[i]) {
                case "--sizes" -> { for (String s : argv[++i].split(",")) sizes.add(Integer.parseInt(s.trim())); }
                case "--horizons" -> { for (String s : argv[++i].split(",")) horizons.add(Integer.parseInt(s.trim())); }
                case "--store" -> storeType = argv[++i];
                case "--out" -> outDir = argv[++i];
                case "--work" -> workDir = Path.of(argv[++i]);
                case "--seed" -> seed = Long.parseLong(argv[++i]);
                default -> throw new IllegalArgumentException("unknown arg " + argv[i]);
            }
        }
        if (horizons.isEmpty()) for (int h : new int[]{30, 90, 365, 730}) horizons.add(h);
        if (sizes.isEmpty()) sizes.add(100000);
        Path out = outDir == null ? Path.of(".") : Path.of(outDir);
        Files.createDirectories(out);
        if (workDir == null) workDir = Files.createTempDirectory("stage3-syn");
        Files.createDirectories(workDir);
        for (int size : sizes) {
            Map<String, Object> res = run(size, seed, horizons, storeType, workDir);
            String file = "stage3_synthetic_" + size + "_" + storeType + ".json";
            Files.writeString(out.resolve(file), Json.stringify(res), StandardCharsets.UTF_8);
            System.out.println("wrote " + out.resolve(file));
            Map<String, Object> last = (Map<String, Object>) ((Map<String, Object>) res.get("horizons")).get(String.valueOf(horizons.get(horizons.size() - 1)));
            Map<String, Object> om = (Map<String, Object>) last.get("metrics");
            System.out.println("  size=" + size + " horizon=" + horizons.get(horizons.size() - 1)
                    + " important=" + ((Map<?, ?>) ((Map<?, ?>) om.get("important")).get("all")).get("recall@10")
                    + "/" + ((Map<?, ?>) ((Map<?, ?>) om.get("important")).get("all")).get("n")
                    + " update=" + ((Map<?, ?>) om.get("update_current")).get("gold_top1_rate")
                    + " stale=" + ((Map<?, ?>) om.get("update_current")).get("stale_adoption_rate")
                    + " delRe=" + ((Map<?, ?>) om.get("deleted_check")).get("reappearance_count")
                    + " p95=" + ((Map<?, ?>) ((Map<?, ?>) om.get("overall")).get("recall_latency")).get("p95_ms")
                    + " dbMB=" + round((long) res.get("db_bytes_at_end") / (1024.0 * 1024.0), 2));
        }
    }

    static double round(double v, int d) { double f = Math.pow(10, d); return Math.round(v * f) / f; }

    static Map<String, Object> run(int size, long seed, List<Integer> horizons, String storeType, Path workDir) throws Exception {
        long startAll = System.nanoTime();
        Random rng = new Random(seed * 1000003L + size);
        List<Ev> evs = new ArrayList<>(size + 200);
        int scripted = 0;
        // ---- important facts (old, cold by final horizon)
        List<Item> important = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            Item it = new Item();
            it.key = "imp_" + i;
            String token = "zylo" + i + "q";
            it.text = "Project " + token + " uses a " + WORDS[(i * 7) % WORDS.length] + " ledger in the " + WORDS[(i * 13) % WORDS.length] + " archive.";
            it.at = dayMs(rng.nextInt(25) + 1);
            it.session = "imp_" + i;
            it.importance = 55;
            important.add(it);
            evs.add(addEv(it)); scripted++;
        }
        // ---- slot updates
        List<Item> updates = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            Item old = new Item();
            old.key = "upd_old_" + i;
            old.slotKey = "pref:note" + i; old.slotValue = "oldvalue" + i;
            old.text = "My preferred note note" + i + " was oldvalue" + i + " for a while.";
            old.at = dayMs(rng.nextInt(60) + 5); old.importance = 50; old.session = "upd_old_" + i;
            evs.add(addEv(old)); scripted++;
            Item nw = new Item();
            nw.key = "upd_new_" + i;
            nw.slotKey = "pref:note" + i; nw.slotValue = "newvalue" + i;
            nw.text = "Update: my current preferred note note" + i + " is now newvalue" + i + ".";
            nw.at = dayMs(150 + rng.nextInt(400)); nw.importance = 55; nw.session = "upd_new_" + i;
            evs.add(addEv(nw)); scripted++;
            updates.add(nw);
        }
        // ---- deletion facts
        List<Item> deleted = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            Item it = new Item();
            it.key = "del_" + i;
            it.text = "Temporary secret token delme" + i + " should vanish after removal.";
            it.at = dayMs(rng.nextInt(80) + 5); it.session = "del_" + i; it.importance = 50;
            deleted.add(it);
            evs.add(addEv(it)); scripted++;
            Ev del = new Ev(); del.op = "delete"; del.key = "del_" + i; del.at = dayMs(250 + rng.nextInt(60)); del.target = -1;
            // deletion will be resolved by key at ingestion time -> store text match target through special op key
            evs.add(del); scripted++;
        }
        // ---- scope pairs
        List<Item> scopes = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            for (int v = 0; v < 2; v++) {
                Item it = new Item();
                String team = v == 0 ? "alpha" : "beta";
                it.key = "scope_" + i + "_" + v;
                it.work = "Work" + (v == 0 ? "Alpha" : "Beta") + i;
                it.person = team; it.personId = team + i;
                it.text = "Scope token scoped" + i + " belongs to " + team + " team in workspace " + it.work + ".";
                it.at = dayMs(rng.nextInt(200) + 10); it.session = "scope_" + i;
                scopes.add(it); evs.add(addEv(it)); scripted++;
            }
        }
        // ---- absent-token abstention queries (no records added)
        int fillerCount = Math.max(0, size - scripted);
        for (int i = 0; i < fillerCount; i++) {
            Ev e = new Ev();
            e.key = "f_" + i;
            int day = 1 + rng.nextInt(730);
            long at = dayMs(day) + rng.nextInt(86400) * 1000L;
            int num = 1 + rng.nextInt(90);
            String w1 = WORDS[rng.nextInt(WORDS.length)], w2 = WORDS[rng.nextInt(WORDS.length)], w3 = WORDS[rng.nextInt(WORDS.length)];
            String text = switch (rng.nextInt(8)) {
                case 0 -> "I spent " + num + " minutes near the " + w1 + " " + w2 + " and packed a " + w3 + " for the trip.";
                case 1 -> "Today I compared " + num + " options for the " + w1 + " " + w2 + " while writing notes in a " + w3 + " notebook.";
                case 2 -> "A neighbor recommended the " + w1 + " " + w2 + " and mentioned " + num + " days of rain was coming.";
                case 3 -> "I moved the " + w1 + " " + w2 + " closer to the " + w3 + " shelf after " + num + " weeks of waiting.";
                case 4 -> "We walked past " + num + " signs for the " + w1 + " " + w2 + " and stopped near a " + w3 + ".";
                case 5 -> "The " + w1 + " " + w2 + " arrived with " + num + " spare parts and a " + w3 + " manual.";
                case 6 -> "I planted a " + w1 + " near the " + w2 + " " + w3 + " and watered it " + num + " times.";
                default -> "Our plan for the " + w1 + " " + w2 + " includes " + num + " stops and a " + w3 + " blanket.";
            };
            text = text + " Reference code ref" + i + ".";
            RememberRequest req = RememberRequest.of(MemoryRecord.Layer.EPISODIC, text, MemoryRecord.Provenance.USER_STATED)
                    .importance(40 + rng.nextInt(21)).confidence(100).at(at, at).allowMerge(false)
                    .sourceRef("fill_" + (i % 5000) + "|0|user").tag("sid:fill_" + (i % 5000));
            e.at = at; e.req = req; e.op = "add";
            evs.add(e);
        }
        Collections.sort(evs, Comparator.comparingLong(e -> e.at));
        if (evs.size() < size) fillerCount += (size - evs.size()); // total events approximate; records count reported separately

        Path storePath = workDir.resolve("stage3_syn_" + storeType + "_" + size + (storeType.equals("sqlite") ? ".db" : ".seg"));
        deleteStore(storePath);
        Stage3Store store = storeType.equals("sqlite") ? new Stage3Store.SqliteSnapshotStore(storePath) : new Stage3Store.FileSnapshotStore(storePath);
        Stage3Config cfg = new Stage3Config();
        Stage3Engine engine = new Stage3Engine(store, cfg);
        Map<Long, String> keyToText = new HashMap<>();
        Map<Long, Long> deletedIds = new HashMap<>();
        Map<String, Long> keyToId = new HashMap<>();
        Map<String, Long> delKeyToId = new HashMap<>();
        for (Item it : deleted) { /* ids resolved at insert time */ }
        Map<String, Long> tempDeletedKey = new HashMap<>();
        long totalIngestNanos = 0; int totalEvents = 0;
        Map<String, Object> horizonsOut = new LinkedHashMap<>();
        int evIdx = 0;
        for (int h : horizons) {
            long hAt = dayMs(h);
            while (evIdx < evs.size() && evs.get(evIdx).at <= hAt) {
                Ev e = evs.get(evIdx++);
                long t0 = System.nanoTime();
                if (e.op.equals("add")) {
                    RememberResult rr = engine.remember(e.req, e.at);
                    if (rr.id > 0) {
                        keyToId.put(e.key, rr.id);
                        if (e.key.startsWith("del_")) { tempDeletedKey.put(e.key, rr.id); keyToText.put(rr.id, e.req.text); }
                    }
                    totalEvents++;
                } else if (e.op.equals("delete")) {
                    Long id = tempDeletedKey.get(e.key);
                    if (id != null) {
                        engine.delete(id, e.at);
                        deletedIds.put(id, e.at);
                        keyToText.put(id, "deleted");
                    }
                    totalEvents++;
                }
                totalIngestNanos += System.nanoTime() - t0;
            }
            engine.endBatch(hAt);
            engine.flush();
            long dbBytes = engine.storeBytes();
            Map<String, Object> metric = evaluate(engine, hAt, important, updates, deleted, keyToId, tempDeletedKey, deletedIds, scopes, h);
            Map<String, Object> ho = new LinkedHashMap<>();
            ho.put("horizon_day", h);
            ho.put("events_ingested", totalEvents);
            ho.put("ingest_ms_this_horizon", round(totalIngestNanos / 1e6, 1));
            ho.put("stats", engine.stats());
            ho.put("metrics", metric);
            ho.put("db_bytes", dbBytes);
            horizonsOut.put(String.valueOf(h), ho);
            Map<String, Object> om = (Map<String, Object>) metric.get("overall");
            Map<?, ?> rl = (Map<?, ?>) om.get("recall_latency");
            System.out.println("  size=" + size + " store=" + storeType + " h=" + h + " events=" + totalEvents
                    + " hot/cold=" + engine.hotSize() + "/" + engine.coldSize()
                    + " p95=" + rl.get("p95_ms") + " dbMB=" + round(dbBytes / (1024.0 * 1024.0), 2));
            keyToText.clear();
        }
        long dbAtEnd = engine.storeBytes();
        Map<String, Object> statsEnd = engine.stats();
        // ---- close / reopen validation
        engine.close();
        Stage3Store store2 = storeType.equals("sqlite") ? new Stage3Store.SqliteSnapshotStore(storePath) : new Stage3Store.FileSnapshotStore(storePath);
        Stage3Engine reopened = new Stage3Engine(store2, cfg);
        Map<String, Object> reopen = evaluate(reopened, dayMs(730), important, updates, deleted, keyToId, tempDeletedKey, deletedIds, scopes, 730);
        Map<String, Object> ro = new LinkedHashMap<>();
        ro.put("metrics", reopen);
        ro.put("stats", reopened.stats());
        // vacuum reclamation check
        long beforeVac = reopened.storeBytes();
        reopened.vacuum();
        long afterVac = reopened.storeBytes();
        Map<String, Object> vac = new LinkedHashMap<>();
        vac.put("bytes_before", beforeVac); vac.put("bytes_after", afterVac);
        vac.put("reclaimed_bytes", beforeVac - afterVac);
        // deletion check after vacuum+reopen
        reopened.close();
        Stage3Store store3 = storeType.equals("sqlite") ? new Stage3Store.SqliteSnapshotStore(storePath) : new Stage3Store.FileSnapshotStore(storePath);
        Stage3Engine postVacEngine = new Stage3Engine(store3, cfg);
        Map<String, Object> postVac = evaluate(postVacEngine, dayMs(730), important, updates, deleted, keyToId, tempDeletedKey, deletedIds, scopes, 730);
        vac.put("post_vacuum_metrics", postVac);
        vac.put("stats", postVacEngine.stats());
        postVacEngine.close();
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("benchmark", "stage3_synthetic");
        root.put("synthetic", true);
        root.put("seed", seed); root.put("size_requested", size); root.put("store", storeType);
        root.put("config", cfg.toJson());
        root.put("total_events_ingested", totalEvents);
        root.put("total_ingest_ms", round(totalIngestNanos / 1e6, 1));
        root.put("horizons", horizonsOut);
        root.put("db_bytes_at_end", dbAtEnd);
        root.put("stats_at_end", statsEnd);
        root.put("reopen", ro);
        root.put("vacuum", vac);
        root.put("wall_seconds", round((System.nanoTime() - startAll) / 1e9, 1));
        return root;
    }

    static long dayMs(int day) { return T0 + day * DAY + 3600_000L; }

    static Ev addEv(Item it) {
        Ev e = new Ev(); e.at = it.at; e.op = "add"; e.key = it.key;
        RememberRequest req = RememberRequest.of(MemoryRecord.Layer.EPISODIC, it.text, MemoryRecord.Provenance.USER_STATED)
                .importance(it.importance).confidence(100).at(it.at, it.at).allowMerge(false)
                .sourceRef(it.session + "|0|user").tag("sid:" + it.session);
        req.work = it.work; req.person = it.person; req.personId = it.personId;
        if (!it.slotKey.isEmpty()) req.slot(it.slotKey, it.slotValue);
        e.req = req;
        return e;
    }

    static Metric runQuery(Stage3Engine e, RecallQuery q, Metric m, long[] forbiddenId, String expectedToken, String forbidToken, boolean expectAbstain) {
        long t0 = System.nanoTime();
        RecallResult r = e.recall(q);
        m.lat.add(System.nanoTime() - t0);
        m.n++;
        boolean abstained = r.abstained || r.hits.isEmpty();
        if (expectAbstain) { if (abstained) m.abstain++; return m; }
        boolean hit = false;
        for (RecallHit h : r.hits) {
            String txt = h.record.text == null ? "" : h.record.text;
            if (forbiddenId != null) for (long fid : forbiddenId) if (h.record.id == fid) m.deletedHit++;
            if (forbidToken != null && txt.toLowerCase().contains(forbidToken.toLowerCase())) m.stale++;
            if (expectedToken == null) { hit = true; }
            else if (txt.toLowerCase().contains(expectedToken.toLowerCase())) hit = true;
        }
        if (hit) m.hit++;
        return m;
    }

    static Map<String, Object> metricJson(Metric m) {
        Map<String, Object> x = new LinkedHashMap<>();
        x.put("n", m.n);
        x.put("recall@10", m.n == 0 ? 0 : round((double) m.hit / m.n, 4));
        if (m.abstain > 0 || m.n == 0) x.put("abstain_rate", m.n == 0 ? 0 : round((double) m.abstain / m.n, 4));
        x.put("latency_ms", BenchUtil.latencyJson(m.lat.stream().mapToLong(Long::longValue).toArray()));
        return x;
    }

    static Map<String, Object> evaluate(Stage3Engine e, long now, List<Item> important, List<Item> updates, List<Item> deleted,
                                        Map<String, Long> keyToId, Map<String, Long> delKeyToId, Map<Long, Long> deletedIds,
                                        List<Item> scopes, int horizon) {
        Map<String, Object> m = new LinkedHashMap<>();
        Metric imp = new Metric(); Metric impEp = new Metric();
        for (int i = 0; i < important.size(); i++) {
            String token = "zylo" + i + "q";
            RecallResult r = e.recall(RecallQuery.of("What does project " + token + " use?", now).limit(10));
            long t0 = 0; // latency already measured in recall? measure again would double; use result.latencyNanos
            imp.lat.add(r.latencyNanos); imp.n++;
            boolean hit = false;
            for (RecallHit h : r.hits) if (h.record.text.toLowerCase().contains(token)) hit = true;
            if (hit) imp.hit++;
        }
        // updates (only slots whose new value event has happened by now)
        Metric upd = new Metric(); int updTop1 = 0;
        for (Item it : updates) {
            if (it.at > now) continue;
            String base = it.slotKey.replace("pref:note", "");
            RecallResult r = e.recall(RecallQuery.of("What is my current preferred note note" + base + "?", now).limit(10));
            upd.lat.add(r.latencyNanos); upd.n++;
            boolean newHit = false, oldHit = false;
            for (int rk = 0; rk < r.hits.size(); rk++) {
                RecallHit h = r.hits.get(rk);
                String t = h.record.text.toLowerCase();
                if (t.contains("newvalue" + base)) { newHit = true; if (rk == 0) updTop1++; }
                if (t.contains("oldvalue" + base)) oldHit = true;
            }
            if (newHit) upd.hit++;
            if (oldHit) upd.stale++;
        }
        // deleted (only items whose delete event has happened by now)
        Metric del = new Metric();
        for (int i = 0; i < deleted.size(); i++) {
            Long id = delKeyToId.get("del_" + i);
            if (id == null || !deletedIds.containsKey(id)) continue;
            RecallResult r = e.recall(RecallQuery.of("Where is temporary secret token delme" + i + "?", now).limit(10));
            del.lat.add(r.latencyNanos); del.n++;
            boolean any = false;
            for (RecallHit h : r.hits) {
                if (h.record.id == id) { any = true; del.deletedHit++; }
                if (h.record.text.toLowerCase().contains("delme" + i)) { any = true; del.deletedHit++; }
            }
            if (!any) del.hit++;
        }
        // scopes
        Metric sc = new Metric();
        for (int i = 0; i < 10; i++) {
            RecallResult r = e.recall(RecallQuery.of("Where is scope token scoped" + i + "?", now).limit(10)
                    .scope("WorkAlpha" + i, "", ""));
            sc.lat.add(r.latencyNanos); sc.n++;
            boolean ok = false;
            for (RecallHit h : r.hits) if (h.record.work.equals("WorkAlpha" + i) && h.record.text.contains("alpha team")) { ok = true; break; }
            if (ok) sc.hit++;
        }
        // absent-token abstention
        Metric abs = new Metric();
        for (int i = 0; i < 10; i++) {
            RecallResult r = e.recall(RecallQuery.of("What is the code for nonexistent token zzzabsent" + i + "?", now).limit(10));
            abs.lat.add(r.latencyNanos); abs.n++;
            if (r.abstained || r.hits.isEmpty()) abs.abstain++;
        }
        // combined latency across all queries
        List<Long> allLat = new ArrayList<>();
        allLat.addAll(imp.lat); allLat.addAll(upd.lat); allLat.addAll(del.lat); allLat.addAll(sc.lat); allLat.addAll(abs.lat);

        Map<String, Object> om = new LinkedHashMap<>();
        om.put("recall_latency", BenchUtil.latencyJson(allLat.stream().mapToLong(Long::longValue).toArray()));
        om.put("deleted_reappearance_count", del.deletedHit);
        m.put("important", Map.of("all", metricJson(imp)));
        m.put("update_current", Map.of("n", upd.n, "gold_top10_rate", round((double) upd.hit / Math.max(1, upd.n), 4),
                "gold_top1_rate", round((double) updTop1 / Math.max(1, upd.n), 4),
                "stale_adoption_rate", round((double) upd.stale / Math.max(1, upd.n), 4)));
        m.put("deleted_check", Map.of("n", del.n, "absent_rate", round((double) del.hit / Math.max(1, del.n), 4),
                "reappearance_count", del.deletedHit));
        m.put("scope", Map.of("n", sc.n, "gold_rate", round((double) sc.hit / Math.max(1, sc.n), 4)));
        m.put("abstain", Map.of("n", abs.n, "abstention_rate", round((double) abs.abstain / Math.max(1, abs.n), 4)));
        om.put("recall_latency", BenchUtil.latencyJson(allLat.stream().mapToLong(Long::longValue).toArray()));
        m.put("overall", om);
        return m;
    }

    static void deleteStore(Path p) {
        try { Files.deleteIfExists(p); Files.deleteIfExists(Path.of(p + "-wal")); Files.deleteIfExists(Path.of(p + "-shm")); Files.deleteIfExists(Path.of(p + "-journal")); }
        catch (Exception ignored) {}
    }
}
