package dev.muse.plus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Section 10 scenarios with simulated observation answers and a simulated clock (模擬試験).
 * They check memory behaviour, not the understanding quality of a real model.
 */
public class NarrativeScenarioTest {
    static final long MIN = 60000L, HOUR = 60 * MIN, DAY = 24 * HOUR;
    static final long T0 = 1_800_000_000_000L;

    static final class MapStore implements NarrativeMemory.Persistence {
        final Map<String, String> rows = new HashMap<>();
        public String read(String key) { return rows.get(key); }
        public void write(String key, String value) { rows.put(key, value); }
        public void delete(String key) { rows.remove(key); }
        public List<String> keys(String prefix) {
            List<String> out = new ArrayList<>();
            for (String k : rows.keySet()) if (k.startsWith(prefix)) out.add(k);
            return out;
        }
        int bytes() { return rows.values().stream().mapToInt(v -> v.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).sum(); }
    }

    static StoryNote note(String scene, List<String> people, int importance, String... claims) {
        try {
            JSONObject o = new JSONObject().put("scene", scene).put("people", new org.json.JSONArray(people)).put("importance", importance);
            org.json.JSONArray f = new org.json.JSONArray();
            for (String c : claims) {
                String[] p = c.split("\\|", -1);
                f.put(new JSONObject().put("s", p[0]).put("r", p[1]).put("o", p[2]).put("v", p[3]).put("status", p[4]));
            }
            return StoryNote.parse(o.put("facts", f));
        } catch (org.json.JSONException e) { throw new AssertionError(e); }
    }

    static String clock(long ms) { return String.format("%d:%02d:%02d / 2:00:00", ms / HOUR, ms / MIN % 60, ms / 1000 % 60); }

    @Test public void s1_twoHourFilmRecallsAnEarlyEventAtTheEnd() {
        var store = new MapStore();
        var m = new NarrativeMemory(store);
        var ref = NarrativeMemory.ref("霧の町");
        for (long t = 0; t <= 115 * MIN; t += 30000) {
            m.bind(ref, "player", "動画", clock(t), T0 + t);
            if (t == 5 * MIN) m.apply(note("アキラが青い鍵を古い井戸に隠した", List.of("アキラ"), 85), "アキラ 鍵", 90, "curious", "", T0 + t);
            else m.apply(note("街の人々が雨の中で話している場面 " + t / 30000, List.of("ミナ"), 25), "", 70, "", "", T0 + t);
        }
        var g = m.current();
        assertTrue("old filler is compacted: " + g.events().size(), g.events().size() < 240);
        var ctx = m.context("アキラ 井戸を覗き込む", T0 + 116 * MIN, 700);
        assertTrue(ctx.text(), ctx.recalled().stream().anyMatch(line -> line.contains("青い鍵")));
        assertTrue("context stays inside the budget: " + ctx.tokens(), ctx.tokens() <= 700);
    }

    @Test public void s2_twelveEpisodesTrackAChangingRelationship() {
        var m = new NarrativeMemory(new MapStore());
        for (int ep = 1; ep <= 12; ep++) {
            var ref = NarrativeMemory.ref("星の航路 第" + ep + "話");
            m.bind(ref, "player", "動画", "10:00 / 24:00", T0 + ep * DAY);
            if (ep == 1) m.apply(note("アキラとミナが協力して船を守った", List.of("アキラ", "ミナ"), 70, "アキラ|関係|ミナ|味方|inferred"), "", 85, "", "", T0 + ep * DAY);
            if (ep == 7) m.apply(note("ミナがアキラを裏切り敵の艦に移った", List.of("アキラ", "ミナ"), 90, "ミナ|関係|アキラ|敵|observed"), "ミナ アキラ 敵", 90, "surprise", "", T0 + ep * DAY);
            if (ep == 11) m.apply(note("ミナとアキラが和解した", List.of("アキラ", "ミナ"), 85, "ミナ|関係|アキラ|味方|observed"), "ミナ アキラ 味方", 90, "happy", "", T0 + ep * DAY);
        }
        var g = m.current();
        var mina = g.lookup("ミナ");
        assertNotNull(mina);
        var at8 = g.factsAt(mina.id, StoryGraph.position(8, 0)).stream().filter(f -> f.subject == mina.id).toList();
        assertEquals(1, at8.size());
        assertEquals("敵", at8.get(0).value);
        var at12 = g.factsAt(mina.id, StoryGraph.position(12, 0)).stream().filter(f -> f.subject == mina.id).toList();
        assertEquals("味方", at12.get(0).value);
        assertTrue("history is kept, not deleted", g.facts().stream().anyMatch(f -> "敵".equals(f.value) && f.invalidAt == StoryGraph.position(11, 600000)));
        assertTrue("betrayal lowered trust and has a cause", g.impression(mina.id).values[2] < 0 && !g.impression(mina.id).causes.isEmpty());
        String core = m.context("ミナ", T0 + 13 * DAY, 700).core();
        assertTrue(core, core.contains("味方") && !core.contains("：敵"));
    }

    @Test public void s3_resumeNextDayRestoresContextWithoutInventingAGap() {
        var store = new MapStore();
        var m = new NarrativeMemory(store);
        var ref = NarrativeMemory.ref("長い旅 第4話");
        m.bind(ref, "player", "動画", "", T0);
        for (long t = 0; t < 20 * MIN; t += 35000) {
            m.bind(ref, "player", "動画", "", T0 + t);
            if (t == 35000L * 10) m.apply(note("老人が地図の欠けた部分を探せと言った", List.of("老人", "ソラ"), 75), "", 85, "", "", T0 + t);
        }
        m.apply(new StoryNote("", List.of(), List.of(), "", "地図の欠けた部分はどこにあるのか", "", "", 50), "", 80, "", "", T0 + 20 * MIN);
        long before = m.current().current();
        m.save();
        var restored = new NarrativeMemory(store);
        var g = restored.bind(ref, "player", "動画", "", T0 + DAY);
        assertEquals("a day-long pause is not unobserved viewing", before, g.current());
        assertTrue(g.events().stream().noneMatch(e -> "gap".equals(e.kind)));
        String core = restored.context("地図", T0 + DAY, 700).core();
        assertTrue(core, core.contains("未解決の疑問: 地図の欠けた部分はどこにあるのか"));
        assertTrue(core.contains("第4話"));
        assertTrue(restored.context("地図 欠けた", T0 + DAY, 700).recalled().stream().anyMatch(l -> l.contains("老人が地図")));
    }

    @Test public void s4_sharedExperienceFromThirtyDaysAgoAmongThousandsOfMemories() {
        var m = new NarrativeMemory(new MapStore());
        List<JSONObject> rows = new ArrayList<>();
        try {
            for (int i = 0; i < 2000; i++) rows.add(new JSONObject().put("id", i + 10).put("kind", i % 3 == 0 ? "long" : "episode")
                    .put("body", "記録 " + i + " 料理 天気 買い物 " + (i % 17) + " 散歩").put("source", "user").put("weight", 3)
                    .put("updated", T0 - (i % 60) * DAY).put("confidence", 100));
            rows.add(new JSONObject().put("id", 5).put("kind", "episode").put("body", "共同体験 / ゲーム / com.example.game / 氷の城のボス戦で三回目に勝てて二人で喜んだ")
                    .put("source", "ai").put("weight", 4).put("updated", T0 - 30 * DAY).put("confidence", 85));
        } catch (org.json.JSONException e) { throw new AssertionError(e); }
        m.indexEntries(rows);
        var ctx = m.context("氷の城 ボス戦 開始", T0, 700);
        assertTrue(ctx.text(), ctx.recalled().stream().limit(4).anyMatch(l -> l.contains("三回目に勝てて")));
        assertTrue("labelled as an AI guess", ctx.recalled().stream().filter(l -> l.contains("三回目")).findFirst().orElseThrow().contains("AI の推測"));
    }

    @Test public void s5_sameNamesInOtherWorksAndUnknownPeopleAreNotMerged() {
        var m = new NarrativeMemory(new MapStore());
        m.bind(NarrativeMemory.ref("作品A"), "player", "動画", "", T0);
        m.apply(note("ユウキが王の剣を手に入れた", List.of("ユウキ"), 80, "ユウキ|所属||王国騎士団|inferred"), "", 85, "", "", T0);
        m.apply(note("謎の男が扉の前に立っていた", List.of("男"), 60), "", 80, "", "", T0 + MIN);
        m.apply(note("男が手紙を置いて去った", List.of("男"), 60), "", 80, "", "", T0 + 2 * MIN);
        var a = m.current();
        assertEquals("unknown descriptors stay separate", 2, a.entities().stream().filter(e -> e.provisional).count());
        m.save();
        m.bind(NarrativeMemory.ref("作品B"), "player", "動画", "", T0 + DAY);
        m.apply(note("ユウキが料理店を開いた", List.of("ユウキ"), 70), "", 80, "", "", T0 + DAY);
        var b = m.current();
        assertNotSame(a, b);
        var ctx = m.context("ユウキ 剣", T0 + DAY, 700);
        assertFalse(ctx.core(), ctx.core().contains("騎士団"));
        for (String line : ctx.recalled()) if (line.contains("王の剣")) assertTrue("other-work memory is marked: " + line, line.contains("別作品"));
        var g = new StoryGraph("x", "x");
        assertNotNull(g.resolve("ユウキ（姉）", 0));
        assertNotNull(g.resolve("ユウキ（先生）", 0));
        assertNull("an unqualified name shared by two people is ambiguous", g.resolve("ユウキ", 0));
    }

    @Test public void s6_laterObservationCorrectsAnEarlierMisrecognition() {
        var m = new NarrativeMemory(new MapStore());
        m.bind(NarrativeMemory.ref("影の街 第2話"), "player", "動画", "05:00 / 24:00", T0);
        m.apply(note("ミナが密かに電話している", List.of("ミナ"), 60, "ミナ|正体||スパイ|inferred"), "", 70, "", "", T0);
        m.bind(NarrativeMemory.ref("影の街 第2話"), "player", "動画", "18:00 / 24:00", T0 + 13 * MIN);
        var applied = m.apply(note("ミナが警察手帳を見せた", List.of("ミナ"), 85, "ミナ|正体||刑事|observed"), "ミナ 刑事 警察手帳", 90, "surprise", "", T0 + 13 * MIN);
        assertEquals(StoryGraph.Op.RETRACT, applied.ops().get(0));
        var g = m.current();
        assertTrue(g.facts().stream().anyMatch(f -> "スパイ".equals(f.value) && f.retracted));
        String core = m.context("ミナ", T0 + 14 * MIN, 700).core();
        assertTrue(core, core.contains("刑事") && !core.contains("スパイ"));
        // An inference may not override what the user confirmed.
        var confirmed = g.facts().stream().filter(f -> "刑事".equals(f.value)).findFirst().orElseThrow();
        assertTrue(g.confirm(confirmed.id));
        var later = g.assertFact("ミナ", "正体", "", "スパイ", StoryGraph.Status.INFERRED, 95, g.cap(), T0 + 15 * MIN, 0, "model");
        assertEquals(StoryGraph.Op.CONTESTED, later.op());
        assertEquals(StoryGraph.Status.CONFIRMED, confirmed.status);
    }

    @Test public void s7_unobservedScenesAndUnverifiedClaimsAreNotFacts() {
        var m = new NarrativeMemory(new MapStore());
        m.bind(NarrativeMemory.ref("海の歌 第2話"), "player", "動画", "", T0);
        m.apply(note("ソラが灯台に着いた", List.of("ソラ"), 60), "", 80, "", "", T0);
        m.bind(NarrativeMemory.ref("海の歌 第5話"), "player", "動画", "", T0 + DAY);
        var applied = m.apply(note("ソラが船長と話す", List.of("ソラ", "船長"), 60, "ソラ|血縁|船長|親子|observed"), "ソラ 船長", 80, "", "", T0 + DAY);
        var g = m.current();
        var fact = g.facts().get(0);
        assertEquals("words not on screen cannot be 'observed'", StoryGraph.Status.INFERRED, fact.status);
        assertEquals(StoryGraph.Op.ADD, applied.ops().get(0));
        String core = m.context("ソラ 第3話で何があった", T0 + DAY, 700).core();
        assertTrue(core, core.contains("未観測: 第3〜4話は一緒に見ていない"));
        assertTrue(g.events().stream().noneMatch(e -> "event".equals(e.kind) && (StoryGraph.episode(e.pos) == 3 || StoryGraph.episode(e.pos) == 4)));
    }

    @Test public void s8_userAndEngawaOpinionsStaySeparate() {
        var m = new NarrativeMemory(new MapStore());
        m.bind(NarrativeMemory.ref("春の庭"), "player", "動画", "", T0);
        m.apply(note("ミナが花を植えた", List.of("ミナ"), 60), "", 80, "", "", T0);
        m.apply(note("ミナが隣人に嘘をついた", List.of("ミナ"), 70), "", 80, "", "ミナは何か隠している気がします", T0 + MIN);
        m.userComment("ミナが好き。優しいところがいい", T0 + 2 * MIN);
        var ctx = m.context("ミナ", T0 + 3 * MIN, 700);
        String user = ctx.recalled().stream().filter(l -> l.contains("ミナが好き")).findFirst().orElseThrow();
        String mine = ctx.recalled().stream().filter(l -> l.contains("隠している")).findFirst().orElseThrow();
        assertTrue(user, user.contains("利用者の感想"));
        assertTrue(mine, mine.contains("Engawa の感想"));
        assertFalse("Engawa's remark never becomes user evidence", m.bond().signal("engawa", "ミナ", 1, T0, "x"));
        assertTrue(ctx.text().contains("利用者の感想: ミナが好き"));
        assertTrue(ctx.text().contains("Engawa の感想: ミナは何か隠している"));
        assertTrue("one comment is not a preference yet", m.bond().preferences(T0 + 3 * MIN).isEmpty());
    }

    @Test public void s9_rewatchingAnEarlierEpisodeDoesNotLeakLaterContent() {
        var m = new NarrativeMemory(new MapStore());
        for (int ep = 1; ep <= 10; ep++) {
            m.bind(NarrativeMemory.ref("砂の王 第" + ep + "話"), "player", "動画", "", T0 + ep * DAY);
            m.apply(note(ep == 9 ? "王の正体は兄のカイだと判明した" : "第" + ep + "話でカイが旅を続けた", List.of("カイ"), ep == 9 ? 95 : 60,
                    ep == 9 ? "カイ|正体||王|observed" : "カイ|居場所||砂漠" + ep + "|inferred"), "カイ 王", 90, "", "", T0 + ep * DAY);
        }
        m.bind(NarrativeMemory.ref("砂の王 第3話"), "player", "動画", "", T0 + 20 * DAY);
        var ctx = m.context("カイ 王 正体", T0 + 20 * DAY, 700);
        assertFalse(ctx.text(), ctx.text().contains("兄のカイ"));
        assertFalse(ctx.text(), ctx.text().contains("正体：王"));
        assertTrue(ctx.text(), ctx.text().contains("砂漠3") || ctx.text().contains("第3話"));
    }

    @Test public void s10_threeHourSessionCostsAndFootprint() {
        var store = new MapStore();
        var m = new NarrativeMemory(store);
        var engine = new ContextEngine();
        var budget = new CallBudget(40);
        var ref = NarrativeMemory.ref("三時間の旅");
        int consults = 0, frames = 0, maxTokens = 0;
        long totalTokens = 0, worstMicros = 0;
        long hash = 7;
        java.util.Random random = new java.util.Random(3);
        engine.activity("動画", 100, true, 0);
        for (long t = 0; t < 3 * HOUR; t += 10000) {
            frames++;
            boolean change = random.nextInt(6) == 0;
            if (change) hash = random.nextLong();
            String caption = change ? "字幕 " + (t / 10000) : "字幕 静か";
            engine.frame(t, "player", caption, hash);
            m.bind(ref, "player", "動画", "", T0 + t);
            var gate = CompanionPolicy.gate(engine.snapshot(t), budget.allow(t), false, false, 45);
            if (!gate.consult()) { engine.consumed(t); continue; }
            long started = System.nanoTime();
            var ctx = m.context(caption + " ハル", T0 + t, 700);
            m.apply(note("ハルが" + (t / 60000) + "分目に新しい手掛かりを見つけた", List.of("ハル", "リコ"), 40 + random.nextInt(50),
                    "ハル|居場所||区画" + (t / 600000) + "|inferred"), caption, 80, "", "", T0 + t);
            worstMicros = Math.max(worstMicros, (System.nanoTime() - started) / 1000);
            budget.started(t, ctx.text()); budget.finished(t + 800, "{}");
            engine.consumed(t);
            consults++;
            totalTokens += ctx.tokens();
            maxTokens = Math.max(maxTokens, ctx.tokens());
        }
        m.save();
        System.out.printf("[s10] frames=%d consults=%d avgCtxTokens=%d maxCtxTokens=%d store=%dB events=%d worstApply+Recall=%dus%n",
                frames, consults, consults == 0 ? 0 : totalTokens / consults, maxTokens, store.bytes(), m.current().events().size(), worstMicros);
        assertTrue("hourly cap holds: " + consults, consults <= 3 * 40);
        assertTrue(maxTokens <= 700);
        assertTrue("persisted size stays small: " + store.bytes(), store.bytes() < 400_000);
        assertTrue("per-call device work stays bounded: " + worstMicros, worstMicros < 250_000);
    }
}
