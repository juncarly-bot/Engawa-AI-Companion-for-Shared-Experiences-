package dev.muse.plus;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** The shared diary: built from records only, editable, deletable, and cascaded on source deletion. */
public class DiaryTest {
    static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    static final String DAY = "2026-12-10";
    static final long FROM = LocalDate.parse(DAY).atTime(4, 0).atZone(TOKYO).toInstant().toEpochMilli();
    static final long TO = FROM + 24 * 3600000L, MIN = 60000L;

    record World(NarrativeScenarioTest.MapStore store, NarrativeMemory memory, LifeSupport life, Diary.Book book) {}

    static World day() {
        var store = new NarrativeScenarioTest.MapStore();
        var m = new NarrativeMemory(store);
        long t = FROM + 15 * 3600000L;
        var ref = NarrativeMemory.ref("霧の町 第1話");
        m.bind(ref, "player", "動画", "2:00 / 24:00", t);
        m.apply(NarrativeScenarioTest.note("アキラが青い鍵を古い井戸に隠した", List.of("アキラ"), 85), "アキラ 鍵 井戸", 90, "surprise", "", t, Map.of());
        m.bind(ref, "player", "動画", "3:00 / 24:00", t + MIN);
        m.predict("player", new Predictions.Guess("アキラ", "アキラが井戸から青い鍵を取り出す", "アキラが青い鍵を井戸に隠した", 60),
                false, "アキラ 青い鍵 井戸", "", t + MIN);
        m.bind(ref, "player", "動画", "10:00 / 24:00", t + 8 * MIN);
        m.apply(NarrativeScenarioTest.note("アキラが井戸から青い鍵を取り出した", List.of("アキラ"), 80), "アキラが井戸から青い鍵を取り出した", 85, "", "", t + 8 * MIN, Map.of());
        var life = new LifeSupport(TOKYO);
        life.use("com.anki.android", LifeSupport.Category.STUDY, FROM + 10 * 3600000L, FROM + 11 * 3600000L);
        return new World(store, m, life, new Diary.Book(store));
    }

    static JSONObject memoryRow(long id, String body, long updated) throws Exception {
        return new JSONObject().put("id", id).put("kind", "episode").put("body", body).put("updated", updated).put("disabled", 0);
    }

    static Diary.Entry write(World w, List<JSONObject> rows) {
        var items = Diary.collect(w.memory, w.life, DAY, FROM, TO, rows);
        var e = Diary.compose(DAY, items, new PersonaLines(CharacterProfile.ITAKO), w.memory, w.life, TO);
        w.book.save(e);
        return e;
    }

    @Test public void writesOnlyRecordedEventsInItakosVoice() throws Exception {
        var w = day();
        var e = write(w, List.of(memoryRow(7, "共同体験 / 動画 / AIの解釈 雨の場面で一緒に笑った", FROM + 16 * 3600000L)));
        String b = e.body();
        assertTrue(b, b.contains("霧の町"));
        assertTrue(b, b.contains("当たって"));
        assertTrue(b, b.contains("勉強1時間"));
        assertTrue(b, b.contains("雨の場面で一緒に笑った"));
        assertTrue(b, b.contains("ましたわ"));
        assertTrue(b, b.contains("「雨の場面で一緒に笑った」ということもありましたわね"));
        // Every katakana name and number in the text comes from a record or the date.
        var names = java.util.regex.Pattern.compile("[\\p{IsKatakana}ー]{2,}").matcher(b);
        while (names.find()) assertTrue(names.group(), names.group().equals("アキラ") || names.group().equals("ゲーム"));
        assertNull("other days are untouched", w.book.get("2026-12-09"));
    }

    @Test public void emptyDayWritesNothingNew() {
        var w = new World(new NarrativeScenarioTest.MapStore(), null, new LifeSupport(TOKYO), null);
        assertTrue(Diary.collect(null, w.life, DAY, FROM, TO, List.of()).isEmpty());
    }

    @Test public void rewriteIsKeptOnlyWhenGrounded() {
        var w = day();
        String device = write(w, List.of()).body();
        assertTrue(Diary.grounded("今日は霧の町を一緒に見て、アキラのことで予想が当たって嬉しかったですわ。", device));
        assertFalse("new name", Diary.grounded("今日はミナと霧の町を見ましたわ。", device));
        assertFalse("new number", Diary.grounded("霧の町を3話も見ましたわ。", device));
        assertFalse("new title", Diary.grounded("「星の航路」も見ましたわ。", device));
        assertFalse("empty", Diary.grounded("", device));
        assertTrue(Diary.rewritePrompt(device).contains("足さず"));
    }

    @Test public void onlyTheMostConfidentOpenGuessIsWrittenAndSpacingIsNotANewTitle() {
        var w = day();
        long t = FROM + 15 * 3600000L + 9 * MIN;
        w.memory.predict("player", new Predictions.Guess("アキラ", "アキラが町を出る", "アキラが青い鍵を隠した", 40), false, "アキラ 青い鍵", "", t);
        w.memory.predict("player", new Predictions.Guess("アキラ", "アキラが鍵を壊す", "アキラが青い鍵を取り出した", 75), false, "アキラ 青い鍵", "", t);
        String b = write(w, List.of()).body();
        assertTrue(b, b.contains("アキラが鍵を壊す"));
        assertFalse(b, b.contains("アキラが町を出る"));
        assertTrue("settled one stays", b.contains("当たって"));
        assertTrue(Diary.grounded("「朝 5 時起き」の話でしたわ。", "「朝5時起き」の話。5"));
    }

    @Test public void conversationsAreCountedAndOnlyTheUsersFirstMessageIsQuoted() throws Exception {
        var w = day();
        var chats = List.of(
                new JSONObject().put("id", 31).put("source", "user").put("body", "宿題の数学を手伝って").put("updated", FROM + 9 * 3600000L),
                new JSONObject().put("id", 32).put("source", "assistant").put("body", "答えは42ですわ").put("updated", FROM + 9 * 3600000L + 1000),
                new JSONObject().put("id", 33).put("source", "user").put("body", "ありがとう").put("updated", FROM + 9 * 3600000L + 60000),
                new JSONObject().put("id", 34).put("source", "user").put("body", "昨日の話").put("updated", FROM - 1000));
        var items = Diary.collect(w.memory, w.life, DAY, FROM, TO, List.of(), chats);
        var e = Diary.compose(DAY, items, new PersonaLines(CharacterProfile.ITAKO), w.memory, w.life, TO);
        w.book.save(e);
        assertTrue(e.body(), e.body().contains("2回お話もしましたわね") && e.body().contains("宿題の数学を手伝って"));
        assertFalse("Engawa's answers are not quoted", e.body().contains("42"));
        assertFalse("other days are not counted", e.body().contains("昨日の話"));
        w.book.forgetSource("entry:31", null);
        assertFalse("deleting the message removes the sentence", w.book.get(DAY).body().contains("宿題"));
    }

    @Test public void aRevisedGuessIsWrittenWithWhatEngawaFirstThought() {
        var w = day();
        long t = FROM + 15 * 3600000L + 9 * MIN;
        w.memory.predict("player", new Predictions.Guess("アキラ", "アキラが鍵を井戸に戻す", "アキラが青い鍵を取り出した", 50), false, "アキラ 青い鍵", "", t);
        w.memory.predict("player", new Predictions.Guess("アキラ", "アキラが鍵を海に捨てる", "アキラが青い鍵を取り出した", 70), false, "アキラ 青い鍵", "", t + MIN);
        String b = write(w, List.of()).body();
        assertTrue(b, b.contains("最初は「アキラが鍵を井戸に戻す」と思っていましたが、考え直して今は「アキラが鍵を海に捨てる」と予想していますの。"));
        assertFalse("one けれど per sentence", b.contains("思っていましたけれど、考え直して「"));
    }

    @Test public void editSearchRecallAndDelete() {
        var w = day();
        write(w, List.of());
        assertEquals(1, w.book.search("霧の町", 5).size());
        assertTrue(w.book.edit(DAY, "訂正: 霧の町を見た。アキラの予想が当たった。"));
        var edited = w.book.get(DAY);
        assertTrue(edited.edited());
        // A regeneration from the overlay keeps the user's correction (MuseOverlay.writeDiary checks edited()).
        assertTrue(w.book.recall("2026-12-11").contains("訂正"));
        assertEquals("", w.book.recall(DAY));
        w.book.delete(DAY);
        assertNull(w.book.get(DAY));
        assertTrue(w.book.days(10).isEmpty());
    }

    @Test public void deletingAWorkOrAMemoryRemovesItsSentences() throws Exception {
        var w = day();
        write(w, List.of(memoryRow(7, "共同体験 / 動画 / AIの解釈 雨の場面で一緒に笑った", FROM + 16 * 3600000L)));
        assertEquals(1, w.book.forgetSource("entry:7", null));
        assertFalse(w.book.get(DAY).body().contains("雨の場面"));
        assertTrue(w.book.get(DAY).body().contains("霧の町"));
        String key = w.memory.works().iterator().next().key;
        w.book.forgetSources(java.util.Set.of("work:" + key), "霧の町");
        var left = w.book.get(DAY);
        assertNotNull("the study total remains", left);
        assertFalse(left.body(), left.body().contains("霧の町") || left.body().contains("アキラ"));
        assertTrue(left.items().stream().noneMatch(i -> i.ref().equals("work:" + key)));
        assertTrue(left.body().contains("勉強"));
    }

    @Test public void cascadeAlsoWorksOnAModelRewriteAndDeletesEntriesLeftWithoutContent() {
        var w = day();
        w.life.clear();
        var e = write(w, List.of());
        w.book.save(new Diary.Entry(DAY, "霧の町を一緒に見て、アキラの予想が当たりましたわ。", e.items(), false, e.written(), "model"));
        String key = w.memory.works().iterator().next().key;
        w.book.forgetSource("work:" + key, "霧の町");
        assertNull("nothing left from records", w.book.get(DAY));
    }

    @Test public void deletingOneOpinionRemovesOnlyThatSentence() {
        var w = day();
        var g = w.memory.current();
        g.event("opinion", "鍵の場面は怖かった", List.of(), 45, 100, "", g.cap(), FROM + 15 * 3600000L + 9 * MIN, 0, "user");
        var e = write(w, List.of());
        assertTrue(e.body(), e.body().contains("鍵の場面は怖かった"));
        w.book.forgetEvent(g.key, "鍵の場面は怖かった");
        assertFalse(w.book.get(DAY).body().contains("怖かった"));
        assertTrue(w.book.get(DAY).body().contains("霧の町"));
    }

    @Test public void diaryLifeAndPredictionsNeverCallAModel() {
        // Diary.collect/compose, LifeSupport and Predictions have no Ai dependency; the only call is the
        // optional rewrite in MuseOverlay.polishDiary, at most once per day (guarded by "diaryTried").
        for (Class<?> c : new Class<?>[]{Diary.class, Diary.Book.class, LifeSupport.class, Predictions.class, PersonaLines.class})
            for (var f : c.getDeclaredFields()) assertFalse(c + "." + f.getName(), f.getType().getName().contains("Ai"));
        var w = day();
        long before = w.store.rows.size();
        write(w, List.of());
        assertEquals("one diary row written, nothing else", before + 1, w.store.rows.size());
    }
}
