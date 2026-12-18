package dev.muse.plus;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/**
 * Stage-2 JVM harness: feeds identical JSONL records/queries into the unmodified
 * b88d60d Java search (NarrativeRecall + MemoryIndex + Rules + MemoryRank) and writes top-k ids.
 * Retrieval input contains only query text + work/cap_pos/now_ms; answers are never read here.
 */
public final class Stage2JavaRecallHarness {
    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage: Stage2JavaRecallHarness records.jsonl queries.jsonl out.jsonl");
            System.exit(2);
        }
        Map<String, JSONObject> records = new LinkedHashMap<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(args[0]), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                JSONObject o = new JSONObject(line);
                records.put(o.getString("id"), o);
            }
        }
        NarrativeRecall recall = new NarrativeRecall();
        Map<Long, String> idOf = new HashMap<>();
        // Sequential replay: records are inserted only when recorded_at <= query now_ms, before search.
        // Thus future records cannot contribute to BM25 statistics, entity boosts or rankings.
        List<JSONObject> recList = new ArrayList<>(records.values());
        recList.sort(Comparator.comparingLong(o -> o.optLong("recorded_at", 0)));
        List<JSONObject> qList = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(args[1]), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                qList.add(new JSONObject(line));
            }
        }
        qList.sort(Comparator.comparingLong(q -> q.optLong("now_ms", Long.MAX_VALUE)));
        long numeric = 1;
        int recPtr = 0;
        Map<String, JSONObject> loadedById = new LinkedHashMap<>();
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(args[2]), StandardCharsets.UTF_8))) {
            for (JSONObject q : qList) {
                String work = q.optString("work", "");
                long cap = q.has("cap_pos") && q.optLong("cap_pos", -1) >= 0 ? q.optLong("cap_pos") : Long.MAX_VALUE;
                long now = q.optLong("now_ms", 0);
                while (recPtr < recList.size()) {
                    JSONObject o = recList.get(recPtr);
                    long recAt = o.optLong("recorded_at", 0);
                    if (recAt > now && now > 0) break;
                    String kind = o.optString("kind", "episode");
                    String layer = kind;
                    if ("summary".equals(kind)) layer = "digest:summary";
                    if (("closed".equals(o.optString("status", "")) || o.optLong("valid_to", -1) >= 0) && "fact".equals(kind)) {
                        layer = "過去の事実";
                    }
                    Set<String> ents = new LinkedHashSet<>();
                    JSONArray ea = o.optJSONArray("entities");
                    if (ea != null) for (int i = 0; i < ea.length(); i++) ents.add(ea.getString(i));
                    NarrativeRecall.Item item = new NarrativeRecall.Item(
                            numeric, layer, o.optString("work", ""), ents, o.getString("text"),
                            o.optInt("importance", 50), o.optInt("emotion", 0), recAt,
                            o.optLong("pos", -1), o.optInt("confidence", 85), o.optBoolean("approved", false),
                            o.optString("holder", ""), 0);
                    recall.put(item);
                    idOf.put(numeric, o.getString("id"));
                    loadedById.put(o.getString("id"), o);
                    numeric++;
                    recPtr++;
                }
                int k = q.optInt("top_k", 10);
                String text = q.getString("text");
                Set<String> qents = new HashSet<>();
                for (JSONObject o : loadedById.values()) {
                    if (!work.isEmpty() && !work.equals(o.optString("work", ""))) continue;
                    JSONArray ea = o.optJSONArray("entities");
                    if (ea == null) continue;
                    for (int i = 0; i < ea.length(); i++) {
                        String e = ea.getString(i);
                        int slash = e.lastIndexOf('/');
                        String leaf = slash >= 0 ? e.substring(slash + 1) : e;
                        if (!leaf.isEmpty() && text.contains(leaf)) qents.add(e);
                    }
                }
                List<NarrativeRecall.Hit> hits = recall.search(text, qents, work, cap, now, k, NarrativeRecall.Options.FULL);
                JSONArray ids = new JSONArray();
                for (NarrativeRecall.Hit h : hits) ids.put(idOf.get(h.item().id()));
                JSONObject out = new JSONObject().put("qid", q.getString("id")).put("ids", ids);
                bw.write(out.toString()); bw.newLine();
            }
        }
    }
}
