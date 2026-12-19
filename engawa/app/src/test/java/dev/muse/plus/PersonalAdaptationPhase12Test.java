package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 12 personal adaptation tests: opt-in gate, explicit-first contract, unknown-preference abstention,
 * silence/non-response exclusion, EMA learning, persistence across restart, correction/hide/delete/recompute,
 * work/text deletion, pause/resume, clearAll epoch guard and bounded observation state.
 */
public class PersonalAdaptationPhase12Test {
    private static final class MapEnv implements AdaptiveProfile.Env {
        boolean enabled;
        String storage;
        long epoch = 1;
        String work = "";
        int writes;
        @Override public boolean enabled() { return enabled; }
        @Override public void setEnabled(boolean on) { enabled = on; }
        @Override public String read() { return storage; }
        @Override public void write(String json) { storage = json; writes++; }
        @Override public void delete() { storage = null; }
        @Override public long epoch() { return epoch; }
        @Override public String work() { return work; }
    }

    private static AdaptiveProfile.Item item(AdaptiveProfile p, String domain) {
        for (AdaptiveProfile.Item it : p.items()) if (it.domain().equals(domain)) return it;
        return null;
    }

    @Test public void parserExtractsOnlyClearPreferencesAndStyleInstructions() {
        List<AdaptationSignalParser.Found> a = AdaptationSignalParser.parse("音楽が好きです");
        assertEquals(1, a.size());
        assertEquals("topic:音楽", a.get(0).domain()); assertEquals("like", a.get(0).value());

        List<AdaptationSignalParser.Found> b = AdaptationSignalParser.parse("私は辛い料理は苦手です");
        assertEquals(1, b.size());
        assertEquals("topic:辛い料理", b.get(0).domain()); assertEquals("dislike", b.get(0).value());

        List<AdaptationSignalParser.Found> c = AdaptationSignalParser.parse("読書に興味があります");
        assertEquals(1, c.size()); assertEquals("topic:読書", c.get(0).domain()); assertEquals("like", c.get(0).value());

        List<AdaptationSignalParser.Found> d = AdaptationSignalParser.parse("音楽は好きじゃないです");
        assertEquals(1, d.size()); assertEquals("dislike", d.get(0).value());

        // Questions, silence, acknowledgements, unknown/ambiguous statements and self-directed flattery yield nothing.
        for (String none : new String[]{"", "   ", "うん", "別に", "わからない", "…", "音楽は好きですか？", "これは何？",
                "あなたが好き", "なんとなく", "そうだね", "コーヒーは好き？", "私はあなたが好きです"}) {
            assertTrue("no signal for [" + none + "]", AdaptationSignalParser.parse(none).isEmpty());
        }

        Map<String, String> style = new LinkedHashMap<>();
        for (AdaptationSignalParser.Found f : AdaptationSignalParser.parse("もっと詳しく説明して。簡潔に教えて。集中しているので静かに見守って。集中中は短く声をかけて。もっと話して。あまり話しかけないで。")) {
            style.put(f.domain() + "=" + f.value(), f.type());
        }
        assertEquals("correction", style.get(AdaptiveProfile.DOMAIN_DETAIL + "=detailed"));
        assertEquals("correction", style.get(AdaptiveProfile.DOMAIN_DETAIL + "=brief"));
        assertEquals("correction", style.get(AdaptiveProfile.DOMAIN_FOCUS + "=quiet"));
        assertEquals("correction", style.get(AdaptiveProfile.DOMAIN_FOCUS + "=brief"));
        assertEquals("correction", style.get(AdaptiveProfile.DOMAIN_FREQ + "=high"));
        assertEquals("correction", style.get(AdaptiveProfile.DOMAIN_FREQ + "=low"));
    }

    @Test public void optInDefaultOffIsNeutralAndNeverWrites() {
        MapEnv env = new MapEnv();
        AdaptiveProfile profile = new AdaptiveProfile(env);
        assertFalse(profile.enabled());
        assertEquals(0, profile.observeUserMessage("音楽が好きです", 1000));
        profile.observeSignal("topic:音楽", "like", "direct", 1.0, "x", "", 1000);
        assertEquals(0, env.writes);
        assertEquals(1.0, profile.timingScale(), 0.0);
        assertEquals(1.0, profile.priorityWeight("observation", .5), 0.0);
        assertTrue(profile.allowSpontaneous("observation", .5));
        assertTrue(profile.allowDuringFocus("question", .9));
        assertEquals("", profile.toneHint());
        assertEquals(1, profile.version());
        assertTrue(profile.items().stream().allMatch(it -> it.value().isBlank()));

        profile.setEnabled(true, 2000);
        assertTrue(profile.enabled());
        assertEquals(1, profile.observeUserMessage("音楽が好きです", 3000));
        assertTrue(env.storage.contains("topic:音楽"));
        assertTrue(profile.toneHint().contains("好きな話題: 音楽"));
    }

    @Test public void unknownPreferencesAbstainAndSilenceIsNeverLearned() {
        MapEnv env = new MapEnv(); env.enabled = true;
        AdaptiveProfile profile = new AdaptiveProfile(env);
        for (String quiet : new String[]{"", "うん", "別に", "わからない", "…"}) {
            assertEquals(0, profile.observeUserMessage(quiet, 1000));
        }
        profile.observeSignal("topic:音楽", "like", "silence", 1.0, "沈黙", "", 1000);
        profile.observeSignal("topic:音楽", "like", "nonresponse", 1.0, "無反応", "", 1000);
        profile.observeSignal("topic:音楽", "like", "ignore", 1.0, "無視", "", 1000);
        assertTrue(profile.items().stream().noneMatch(it -> it.domain().startsWith(AdaptiveProfile.TOPIC_PREFIX)));
        assertEquals("unknown does not produce a tone hint", "", profile.toneHint());
        assertEquals("no persisted observations", 0, profile.inspect().get("observations"));
        // Unknown preferences are not guessed even when asking for a hint.
        assertNull(profile.resolvedValue(AdaptiveProfile.DOMAIN_FREQ));
        assertNull(profile.resolvedValue(AdaptiveProfile.DOMAIN_DETAIL));
        assertNull(profile.resolvedValue(AdaptiveProfile.DOMAIN_FOCUS));
    }

    @Test public void explicitSettingsOverrideLearnedAndControlPortBehaviour() {
        MapEnv env = new MapEnv(); env.enabled = true;
        AdaptiveProfile profile = new AdaptiveProfile(env);
        profile.observeUserMessage("音楽が好きです", 1000);
        AdaptiveProfile.Item learned = item(profile, "topic:音楽");
        assertNotNull(learned);
        assertEquals("like", learned.value());
        assertEquals("学習", learned.source());
        assertFalse(learned.basis().isEmpty());

        // Explicit correction overrides the learned preference and is always reported as 明示.
        profile.setExplicit("topic:音楽", "dislike", 2000);
        AdaptiveProfile.Item corrected = item(profile, "topic:音楽");
        assertEquals("dislike", corrected.value());
        assertEquals("明示", corrected.source());
        assertTrue(profile.toneHint().contains("苦手な話題: 音楽"));
        // Deleting the explicit setting reverts to the learned estimate, not back to unknown.
        profile.clearExplicit("topic:音楽", 2500);
        assertEquals("like", item(profile, "topic:音楽").value());
        assertEquals("学習", item(profile, "topic:音楽").source());

        // Style settings drive timing, focus gate and tone hints.
        profile.setExplicit(AdaptiveProfile.DOMAIN_FREQ, "low", 3000);
        assertEquals(1.35, profile.timingScale(), 0.0);
        assertFalse("low frequency holds low-confidence spontaneous remarks", profile.allowSpontaneous("observation", .3));
        assertTrue("high-confidence important remarks still allowed", profile.allowSpontaneous("observation", .9));
        profile.setExplicit(AdaptiveProfile.DOMAIN_FREQ, "high", 3100);
        assertEquals(0.85, profile.timingScale(), 0.0);
        assertTrue(profile.allowSpontaneous("observation", .3));
        profile.setExplicit(AdaptiveProfile.DOMAIN_DETAIL, "detailed", 3200);
        assertTrue(profile.toneHint().contains("やや詳しく"));
        profile.setExplicit(AdaptiveProfile.DOMAIN_DETAIL, "brief", 3300);
        assertTrue(profile.toneHint().contains("短く、結論から"));
        profile.setExplicit(AdaptiveProfile.DOMAIN_FOCUS, "quiet", 3400);
        assertFalse(profile.allowDuringFocus("observation", .85));
        assertTrue("non-focus contexts unaffected", profile.allowDuringFocus("observation", .3));
        assertTrue(profile.toneHint().contains("静かに見守り"));
        profile.setExplicit(AdaptiveProfile.DOMAIN_FOCUS, "brief", 3500);
        assertFalse("questions are held during focus in brief mode", profile.allowDuringFocus("question", .85));
        assertTrue("short reactions allowed in brief mode", profile.allowDuringFocus("observation", .85));
        assertTrue(profile.summaryLine().contains("話す頻度: 多め"));
        assertTrue(profile.summaryLine().contains("説明: 簡潔"));
        assertTrue(profile.summaryLine().contains("集中時: 短く声かけ"));
    }

    @Test public void learnedAndExplicitStateSurvivesRestartWithBasisAndPause() {
        MapEnv env = new MapEnv(); env.enabled = true; env.work = "灯台の秘密";
        AdaptiveProfile first = new AdaptiveProfile(env);
        first.observeUserMessage("音楽が好きです", 1000);
        first.setExplicit(AdaptiveProfile.DOMAIN_FREQ, "low", 1100);
        first.setExplicit("topic:星", "like", 1200);
        first.pause(1300);
        assertEquals(0, first.observeUserMessage("読書に興味があります", 1400)); // paused: no learning
        assertNotNull(env.storage);

        AdaptiveProfile restarted = new AdaptiveProfile(env);
        assertTrue("learned topic persisted", restarted.items().stream().anyMatch(it -> it.domain().equals("topic:音楽") && it.value().equals("like")));
        assertTrue("explicit setting persisted", restarted.items().stream().anyMatch(it -> it.domain().equals("topic:星") && it.explicit()));
        assertTrue("explicit style persisted", restarted.summaryLine().contains("話す頻度: 少なめ"));
        assertTrue("paused flag persisted", restarted.paused());
        assertEquals(0, restarted.observeUserMessage("読書に興味があります", 1500));
        assertTrue("paused did not learn", restarted.items().stream().noneMatch(it -> it.domain().equals("topic:読書")));
        restarted.resume(1600);
        assertEquals(1, restarted.observeUserMessage("読書に興味があります", 1700));
        assertTrue(restarted.items().stream().anyMatch(it -> it.domain().equals("topic:読書")));
        AdaptiveProfile.Item music = restarted.items().stream().filter(it -> it.domain().equals("topic:音楽")).findFirst().orElseThrow();
        assertTrue("basis note restored from persistence", music.basis().stream().anyMatch(b -> b.contains("音楽が好き")));
        Map<String, Object> inspect = restarted.inspect();
        assertEquals(true, inspect.get("enabled"));
        assertTrue(((Number) inspect.get("observations")).intValue() >= 2);
        String stats = restarted.statsJson();
        assertTrue(stats.contains("\"enabled\":true"));
        assertFalse("diagnostics must not contain user text", stats.contains("音楽"));
    }

    @Test public void deleteHidesAndRecomputesAndWorkTextDeletionPurgesDerivedState() {
        MapEnv env = new MapEnv(); env.enabled = true; env.work = "灯台の秘密";
        AdaptiveProfile profile = new AdaptiveProfile(env);
        profile.observeUserMessage("音楽が好きです", 1000);
        profile.observeUserMessage("読書に興味があります", 1100);
        profile.declareTopic("料理", true, 1200);
        assertEquals(1, profile.delete("topic:料理", null, 1300));
        assertNull("deleted explicit topic removed", item(profile, "topic:料理"));
        assertEquals(1, profile.delete("topic:音楽", null, 1400));
        assertNull("deleted learned topic removed", item(profile, "topic:音楽"));
        AdaptiveProfile restarted = new AdaptiveProfile(env);
        assertNull("deletion persists after restart", item(restarted, "topic:音楽"));
        assertNotNull("other topic remains", item(restarted, "topic:読書"));
        // Re-observing a deleted value does not make it asserted again (hidden values stay hidden).
        restarted.observeUserMessage("音楽が好きです", 1500);
        assertNull("deleted value does not resurface", item(restarted, "topic:音楽"));

        // Work recall/forget and text purge recompute derived state.
        MapEnv env2 = new MapEnv(); env2.enabled = true; env2.work = "灯台の秘密";
        AdaptiveProfile p2 = new AdaptiveProfile(env2);
        p2.observeUserMessage("灯台の秘密が好きです", 2000);
        p2.observeUserMessage("音楽が好きです", 2100);
        p2.setExplicit(AdaptiveProfile.DOMAIN_DETAIL, "detailed", 2200);
        assertTrue(p2.toneHint().contains("やっと詳しく") || p2.toneHint().contains("やや詳しく"));
        assertEquals(1, p2.forgetWork("灯台の秘密", 2300));
        assertNull("work-derived preference purged", item(p2, "topic:灯台の秘密"));
        assertNotNull("unrelated preference retained", item(p2, "topic:音楽"));
        assertEquals(1, p2.forgetText("音楽が好きです", 2400));
        assertNull("text-derived preference purged", item(p2, "topic:音楽"));
        assertTrue("explicit style retained", p2.toneHint().contains("やや詳しく"));
    }

    @Test public void clearAllEpochResetsAndBoundedObservationHistory() {
        MapEnv env = new MapEnv(); env.enabled = true;
        AdaptiveProfile profile = new AdaptiveProfile(env);
        for (int i = 0; i < 320; i++) {
            profile.observeSignal("topic:話題" + (i % 12), "like", "direct", 0.9, "根拠" + i, "", 1000 + i);
        }
        int obs = ((Number) profile.inspect().get("observations")).intValue();
        assertTrue("observation history capped: " + obs, obs <= AdaptiveProfile.MAX_OBSERVATIONS);
        assertTrue("persisted JSON bounded", env.storage.length() < 80_000);
        assertNotNull(item(profile, "topic:話題0"));

        env.enabled = false; // Store.clearAll clears prefs (opt-in resets off) and bumps epoch
        env.epoch++;
        env.storage = null;
        profile.onStoreCleared();
        assertEquals(0, profile.observeUserMessage("音楽が好きです", 9000));
        assertNull("late disabled observation cannot recreate adaptation state", env.storage);
        assertTrue(profile.items().stream().allMatch(it -> it.value().isBlank()));
        assertFalse(profile.paused());
    }
}
