package dev.muse.plus;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 9 item 2: gzip archive, salient numerals/proper nouns, selective rehydration, deletion and migration. */
public class MemoryArchiveTest {
    static final class MapStore implements NarrativeMemory.Persistence {
        final Map<String, String> map = new LinkedHashMap<>();
        public String read(String key) { return map.get(key); }
        public void write(String key, String value) { map.put(key, value); }
        public void delete(String key) { map.remove(key); }
        public List<String> keys(String prefix) {
            List<String> out = new ArrayList<>();
            for (String k : map.keySet()) if (k.startsWith(prefix)) out.add(k);
            return out;
        }
        String archiveJson() throws Exception {
            byte[] raw = Base64.getDecoder().decode(map.getOrDefault(MemoryArchive.BLOB, ""));
            try (var gz = new GZIPInputStream(new java.io.ByteArrayInputStream(raw))) {
                return new String(gz.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
    }

    private static MemoryArchive.Item item(long id, String kind, String body, String work, String person,
                                           long updated, int weight, int importance, String source) {
        return new MemoryArchive.Item(id, kind, body, source, work, person, updated, weight, 100, updated, importance, false, 0);
    }

    private static String hints(List<MemoryArchive.Hit> hits) {
        StringBuilder b = new StringBuilder();
        for (var h : hits) b.append(h.item().id()).append(':').append(h.score()).append(':').append(h.rehydrated()).append(' ');
        return b.toString();
    }

    private static List<Long> ids(List<MemoryArchive.Hit> hits) {
        List<Long> out = new ArrayList<>();
        for (var h : hits) out.add(h.item().id());
        return out;
    }

    @Test public void singleKanjiArabicAndCountersMatchWithoutConfusingEvents() {
        var archive = new MemoryArchive(new MapStore());
        long now = 1_800_000_000_000L;
        archive.add(item(1, "episode", "城には千山の兵がいた", "灯台", "ミナ", now, 3, 70, "user"));
        archive.add(item(2, "episode", "残りは零個だった", "灯台", "アキラ", now, 3, 70, "user"));
        archive.add(item(3, "episode", "3人の仲間と1000円の宝", "灯台", "ミナ", now, 3, 70, "user"));
        archive.add(item(4, "episode", "ミナが港で別れを告げた", "灯台", "ミナ", now, 3, 70, "user"));
        var f = MemoryArchive.Filter.all(now + 1000);
        var thousand = ids(archive.search("千", f, 4));
        assertTrue(thousand.toString(), thousand.contains(1L));
        assertEquals("single kanji matches 千山 first", 1L, (long) thousand.get(0));
        assertEquals(List.of(2L), ids(archive.search("零", f, 4)));
        assertEquals(List.of(3L), ids(archive.search("三人", f, 4)));
        assertEquals(List.of(3L), ids(archive.search("千円", f, 4)));
        assertEquals(List.of(3L), ids(archive.search("1000円", f, 4)));
        assertEquals(List.of(4L), ids(archive.search("港で別れ", f, 4)));
        assertTrue(archive.search("ミナ", new MemoryArchive.Filter("灯台", "アキラ", now + 1000, Long.MAX_VALUE, false), 4).isEmpty());
        assertTrue(archive.search("港", new MemoryArchive.Filter("別作品", "", now + 1000, Long.MAX_VALUE, false), 4).isEmpty());
    }

    @Test public void selectiveRehydrationRestoresArchivedNumbersAfterActiveEviction() {
        var archive = new MemoryArchive(new MapStore());
        long now = 1_800_000_000_000L;
        archive.add(item(1, "episode", "古文書に千年前の約束が書かれていた", "灯台", "", now, 2, 20, "ai"));
        for (int i = 0; i < 650; i++)
            archive.add(item(10 + i, "episode", "何気ない港の場面 " + i, "灯台", "", now + i, 4, 90, "user"));
        assertTrue("active pool is bounded", archive.activeSize() <= MemoryArchive.ACTIVE_LIMIT);
        var hits = archive.search("千年前", MemoryArchive.Filter.all(now + 10_000), 6);
        assertTrue(hits.size() >= 1);
        assertEquals(1L, hits.get(0).item().id());
        assertTrue("archived row was rehydrated: " + hints(hits), hits.get(0).rehydrated());
        assertTrue("stats: " + archive.stats().summary(), archive.stats().rehydrated() > 0);
        assertTrue(archive.stats().ramBytes() > 0);
        archive.search("千年前", MemoryArchive.Filter.all(now + 10_000), 6);
        assertTrue(archive.stats().cacheHits() >= 1);
    }
    @Test public void archiveSurvivesRestartAndFlushCompressesIt() throws Exception {
        var store = new MapStore();
        var archive = new MemoryArchive(store);
        long now = 1_800_000_000_000L;
        for (int i = 1; i <= 30; i++) archive.add(item(i, "episode", "共同体験 " + i + " の記録", "灯台", "ミナ", now + i, 3, 70, "user"));
        assertTrue(archive.flush());
        assertTrue(store.map.containsKey(MemoryArchive.BLOB));
        assertTrue(store.archiveJson().contains("共同体験 30 の記録"));
        var loaded = new MemoryArchive(store);
        assertEquals(30, loaded.size());
        var hits = loaded.search("共同体験 30", MemoryArchive.Filter.all(now + 1000), 4);
        assertFalse(hits.isEmpty());
        assertEquals(30L, hits.get(0).item().id());
        assertTrue(loaded.stats().compressedBytes() < loaded.stats().ramBytes());
    }

    @Test public void deletionTombstonesRemainDeletedInArchiveIndexCacheAndRegeneratedBlob() throws Exception {
        var store = new MapStore();
        var archive = new MemoryArchive(store);
        long now = 1_800_000_000_000L;
        archive.add(item(7, "episode", "消すべき秘密の千年前の話", "灯台", "ミナ", now, 3, 80, "user"));
        archive.add(item(8, "episode", "残すべき港の話", "灯台", "ミナ", now, 3, 80, "user"));
        archive.flush();
        archive.search("千年", MemoryArchive.Filter.all(now + 1000), 4);
        assertTrue(archive.delete(7));
        var mid = new MemoryArchive(store);
        assertTrue(mid.search("千年前の秘密", MemoryArchive.Filter.all(now + 1000), 4).isEmpty());
        assertNull(mid.get(7));
        assertTrue(archive.flush());
        assertFalse(archive.search("千年前の秘密", MemoryArchive.Filter.all(now + 1000), 4).stream().anyMatch(h -> h.item().id() == 7));
        assertFalse(store.archiveJson().contains("消すべき秘密"));
        var reloaded = new MemoryArchive(store);
        assertNull(reloaded.get(7));
        assertEquals(1, reloaded.size());
        assertEquals(1, reloaded.search("港の話", MemoryArchive.Filter.all(now + 1000), 4).size());
        MemoryArchive.markDeleted(store, 8);
        var afterMark = new MemoryArchive(store);
        assertNull(afterMark.get(8));
        assertEquals(0, afterMark.size());
    }

    @Test public void correctionInvalidationAndWorkDeletionKeepHistoryAndCurrentFactsSeparate() {
        var archive = new MemoryArchive(new MapStore());
        long now = 1_800_000_000_000L;
        archive.add(item(1, "fact", "鍵は机の上にある", "灯台", "ミナ", now, 4, 80, "user"));
        archive.add(item(2, "fact", "別作品の鍵は棚にある", "港", "アキラ", now, 4, 80, "user"));
        assertTrue(archive.invalidate(1, now + 10_000));
        var current = archive.search("鍵は机", MemoryArchive.Filter.all(now + 20_000), 4);
        assertTrue(current.stream().noneMatch(h -> h.item().id() == 1));
        var history = archive.search("鍵は机", new MemoryArchive.Filter("", "", now + 20_000, Long.MAX_VALUE, true), 4);
        assertTrue(history.stream().anyMatch(h -> h.item().id() == 1));
        long corrected = archive.correct(2, item(0, "fact", "別作品の鍵は引き出しにある", "", "", now + 20_000, 4, 85, "user"));
        assertTrue(corrected > 0);
        assertNull(archive.get(2));
        assertTrue(archive.search("引き出し", MemoryArchive.Filter.all(now + 30_000), 4).stream().anyMatch(h -> h.item().id() == corrected));
        assertEquals(1, archive.deleteWork("灯台"));
        assertTrue(archive.search("机の上", new MemoryArchive.Filter("", "", now + 30_000, Long.MAX_VALUE, true), 4).isEmpty());
    }

    @Test public void migrationKeepsExistingUserRowsAndSkipsDisabledRows() throws Exception {
        var archive = new MemoryArchive(new MapStore());
        long now = 1_800_000_000_000L;
        List<JSONObject> rows = new ArrayList<>();
        rows.add(new JSONObject().put("id", 11).put("kind", "episode").put("body", "利用者が書いた昨日の思い出")
                .put("source", "user").put("weight", 4).put("updated", now).put("confidence", 100).put("disabled", 0));
        rows.add(new JSONObject().put("id", 12).put("kind", "long").put("body", "AI の推測メモ 千")
                .put("source", "ai").put("weight", 2).put("updated", now).put("confidence", 60).put("disabled", 0));
        rows.add(new JSONObject().put("id", 13).put("kind", "episode").put("body", "無効にされた記憶")
                .put("source", "user").put("weight", 3).put("updated", now).put("confidence", 100).put("disabled", 1));
        assertEquals(2, archive.migrate(rows, now));
        assertEquals("利用者が書いた昨日の思い出", archive.get(11).body());
        assertEquals(12L, archive.search("千", MemoryArchive.Filter.all(now + 1000), 4).get(0).item().id());
        assertNull(archive.get(13));
        assertEquals(2, archive.size());
        assertTrue(archive.flush());
    }
}
