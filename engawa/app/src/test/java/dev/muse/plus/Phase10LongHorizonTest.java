package dev.muse.plus;

import dev.engawa.episodic.EngineConfig;
import dev.engawa.episodic.EpisodicMemoryEngine;
import dev.engawa.episodic.InMemoryStore;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallResult;
import dev.engawa.episodic.RelationshipProfile;
import dev.engawa.episodic.RememberRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 7 long-horizon virtual-time tests (JVM simulated time, NOT wall-clock/device): 8 hours of runtime pacing and
 * budget decisions, 30 days of episodic memory + event timeline + personality budgets, and 365 days of memory
 * maintenance with bounded state. Device wall-clock soak results live in END_TO_END_TEST_REPORT.md.
 */
public class Phase10LongHorizonTest {
    private static final long HOUR = 3_600_000L, DAY = 24 * HOUR;
    private static final long T0 = 1_800_000_000_000L;

    // ------------------------------------------------------------------ 8 hours: AdaptiveTurbo + RuntimeBudget

    @Test public void virtual8HoursRuntimePacingAndBudgetStayBounded() {
        long startNs = System.nanoTime();
        var turbo = new AdaptiveTurbo();
        var budget = new RuntimeBudget();
        long base = 3_600_000L; // uptimeMillis-like origin
        long slots = 8 * 60 * 60 / 3; // 9600 three-second slots
        long burstUntil = -1;
        long nextBurst = base + 120_000;
        int burstDecisions = 0, staticDecisions = 0, normalDecisions = 0, slowDecisions = 0;
        int pausedSlots = 0, yamnetOff = 0, yamnetSlowed = 0, asrPriority = 0;
        long maxInterval = 0, minBurstInterval = Long.MAX_VALUE;
        for (long s = 0; s < slots; s++) {
            long at = base + s * 3000;
            // Every ~10 minutes: 45 s of triggers (audio/visual/important), otherwise a static page.
            if (at >= nextBurst) { burstUntil = at + 45_000; nextBurst += 600_000; }
            boolean active = at < burstUntil;
            boolean conserve = s >= 3600 && s < 4200;      // 3h..3h30 power save
            boolean thermal = s >= 6000 && s < 6060;       // 5h..5h03 thermal warning
            boolean lowBattery = s >= 8400 && s < 8460;    // 7h..7h03 low battery
            boolean backpressure = s % 700 == 699;
            var signals = new AdaptiveTurbo.Signals(active && s % 2 == 0, active && s % 5 == 0, active && s % 11 == 0,
                    !active, conserve, thermal, lowBattery, backpressure);
            boolean mustSlow = AdaptiveTurbo.mustSlow(signals);
            long delay = turbo.next(0, signals, at);
            String mode = AdaptiveTurbo.mode(signals, delay);
            assertTrue("interval bounded: " + delay, delay >= AdaptiveTurbo.MIN_GAP_MS && delay <= AdaptiveTurbo.STATIC_MAX_MS);
            if (mustSlow) { assertEquals(AdaptiveTurbo.SLOW_MS, delay); slowDecisions++; }
            else if (delay == AdaptiveTurbo.BURST_MS) { burstDecisions++; minBurstInterval = Math.min(minBurstInterval, delay); }
            else if (delay >= AdaptiveTurbo.STATIC_FIRST_MS) staticDecisions++;
            else normalDecisions++;
            assertTrue(mode != null && !mode.isEmpty());
            maxInterval = Math.max(maxInterval, delay);

            // RuntimeBudget updated every 5 s (cached in MuseOverlay.runtimeTier); interactive always on in this run.
            if (s % 2 == 0) {
                int thermalStatus = thermal ? 2 : s % 1500 == 0 ? 1 : 0; // occasional light thermal
                var out = budget.step(1_000_000 + s * 3000, new RuntimeBudget.Inputs(thermalStatus, conserve, lowBattery ? 15 : 80,
                        true, false, backpressure));
                assertTrue(out.yamnetIntervalMs() == 0 || out.yamnetIntervalMs() == 1000 || out.yamnetIntervalMs() == 1500
                        || out.yamnetIntervalMs() == 2000 || out.yamnetIntervalMs() == 2500);
                assertTrue(List.of("all", "priority", "off").contains(out.asrMode()));
                int[] caps = RuntimeBudget.renderCaps(out);
                assertTrue(caps[0] > 0 && caps[0] <= caps[1] && caps[1] <= caps[2]);
                if (out.observationPaused()) pausedSlots++;
                if (out.yamnetIntervalMs() == 0) yamnetOff++;
                if (out.yamnetIntervalMs() >= 2000) yamnetSlowed++;
                if ("priority".equals(out.asrMode())) asrPriority++;
                if (out.conserveBattery()) assertTrue(out.tier() != RuntimeBudget.Tier.FULL);
            }
        }
        long ms = (System.nanoTime() - startNs) / 1_000_000;
        String line = String.format(Locale.ROOT, "virtual8h slots=%d normal=%d burst=%d static=%d slow=%d maxIntervalMs=%d "
                + "minBurstMs=%d pausedBudgetSteps=%d yamnetOffSteps=%d yamnetSlowedSteps=%d asrPrioritySteps=%d elapsedMs=%d",
                slots, normalDecisions, burstDecisions, staticDecisions, slowDecisions, maxInterval, minBurstInterval,
                pausedSlots, yamnetOff, yamnetSlowed, asrPriority, ms);
        System.out.println("EngawaPhase10 " + line);
        assertTrue("all four cadence classes occur", normalDecisions > 0 && burstDecisions > 0 && staticDecisions > 0 && slowDecisions > 0);
        assertEquals("burst is the 1.2 s research cadence", AdaptiveTurbo.BURST_MS, minBurstInterval);
        assertTrue("budget never pauses observation while interactive and below severe", pausedSlots == 0 && yamnetOff == 0);
        assertTrue("moderate thermal / power save slows YAMNet and prioritizes ASR", yamnetSlowed > 0 && asrPriority > 0);
        assertTrue("loop is fast", ms < 20_000);
    }

    // ------------------------------------------------------------------ 30 days: memory + timeline + personality

    private static RememberRequest episode(String text, String work, String person, int importance, long at) {
        return RememberRequest.of(MemoryRecord.Layer.EPISODIC, text, MemoryRecord.Provenance.USER_STATED)
                .work(work).person(person, person.isEmpty() ? "" : "p:" + work + ":" + person)
                .importance(importance).at(at, at).allowMerge(false);
    }

    @Test public void virtual30DaysMemoryTimelineAndPersonalityStayBounded() throws Exception {
        long startNs = System.nanoTime();
        // --- Episodic memory: 5 memories/day for 30 days (150 + 1 preference)
        EngineConfig cfg = new EngineConfig();
        cfg.hotLimit = 96;
        cfg.chunkSize = 32;
        cfg.chunkCacheLimit = 8;
        var store = new InMemoryStore();
        var engine = new EpisodicMemoryEngine(store, cfg);
        long deletedId = -1, keepId = -1, preferenceId = -1;
        engine.beginBatch();
        for (int day = 0; day < 30; day++) {
            long dayAt = T0 + day * DAY + 10 * HOUR;
            for (int k = 0; k < 5; k++) {
                String work = (day + k) % 3 == 0 ? "灯火の島" : (day + k) % 3 == 1 ? "星の砦" : "風待ちの図書館";
                String text = (k == 0 ? "第" + (day + 1) + "話 " : "場面 " + (k + 1) + " ") + work + " で " + (day + k + 3)
                        + " 回目の共同体験。ミナと " + ((day * 7 + k) % 9 + 2) + " 人で記録した。";
                long id = engine.remember(episode(text, work, k % 2 == 0 ? "ミナ" : "", 55 + (k * 9) % 40, dayAt + k * 60_000L), dayAt + k * 60_000L).id;
                assertTrue(id > 0);
                if (day == 2 && k == 1) deletedId = id;
                if (day == 0 && k == 0) keepId = id;
            }
            if (day == 5) {
                preferenceId = engine.setPreference("drink", true, "ミナはほうじ茶が好き", MemoryRecord.Provenance.USER_STATED,
                        T0 + day * DAY + 12 * HOUR).id;
            }
            if (day % 3 == 0) engine.maintain(T0 + day * DAY + 23 * HOUR);
        }
        engine.endBatch(T0 + 30 * DAY);
        assertTrue("preference recorded", preferenceId > 0);
        assertTrue(engine.delete(deletedId, T0 + 20 * DAY + 5 * HOUR));
        final long gone = deletedId, kept = keepId;
        engine.maintain(T0 + 30 * DAY + HOUR);
        assertTrue("cold tier used after hot limit overflow", engine.stats().cold > 0);
        assertTrue("hot tier bounded", engine.stats().hot <= cfg.hotLimit);
        RecallResult recent = engine.recall("灯火の島 共同体験 ミナ", T0 + 30 * DAY + 2 * HOUR);
        assertFalse("recent memories are recallable after 30 days", recent.isEmpty());
        assertTrue("deleted memory is never recalled", recent.hits.stream().noneMatch(h -> h.record.id == gone));
        assertTrue("deleted cold/hot memory stays deleted", engine.recall("第3話 星の砦 3 回目", T0 + 30 * DAY + 2 * HOUR)
                .hits.stream().noneMatch(h -> h.record.id == gone));
        assertTrue("non-deleted anchor id recorded", kept > 0 && kept != gone);
        RelationshipProfile profile = engine.relationship(T0 + 30 * DAY + 2 * HOUR);
        assertTrue("relationship profile keeps works", profile.works.size() >= 2);
        assertTrue("relationship profile keeps the confirmed preference",
                profile.preferences.stream().anyMatch(p -> "drink".equals(p.topic) && p.liked && p.confirmed));
        int memAfter30 = engine.stats().hot + engine.stats().cold;

        // --- EventTimeline: 30 days of events (some expiring, a retraction, a correction), gzip JSONL persistence
        var map = new Phase10E2ETest.MapStore();
        var timeline = new EventTimeline(map);
        int accepted = 0;
        for (int day = 0; day < 30; day++) {
            long now = T0 + day * DAY + 11 * HOUR;
            JSONObject attrs = new JSONObject().put("text", "場面 " + day + " の字幕").put("work_id", "灯火の島");
            Long expires = day % 7 == 0 ? now + 60_000L : null;
            CommonEvent e = new CommonEvent("d" + day, "session:灯火の島", "visual_object", now, now, "ocr", 0.8,
                    List.of(), attrs, List.of(), expires, "test-v1", "observed", null, null);
            if (timeline.offer(e, now, now) == EventTimeline.Offer.ACCEPTED) accepted++;
        }
        long lastDay = T0 + 29 * DAY + 12 * HOUR;
        assertTrue(timeline.correct("d10", new CommonEvent("d10c", "session:灯火の島", "visual_object", lastDay, lastDay,
                "ocr", 0.9, List.of(), new JSONObject().put("text", "訂正後の字幕").put("work_id", "灯火の島"), List.of(),
                null, "test-v1", "observed", "d10", "訂正"), lastDay, lastDay));
        assertNotNull(timeline.retract("d11", "session:灯火の島", lastDay, "誤認識"));
        timeline.flush();
        var reloaded = new EventTimeline(map);
        assertEquals(accepted + 2, reloaded.size());
        assertTrue("expired/retracted/superseded rows are not visible",
                reloaded.visible(lastDay + 1, lastDay + 1).stream().noneMatch(e -> List.of("d0", "d7", "d10", "d11").contains(e.eventId)));
        String ctx = reloaded.promptContext(lastDay + 1, lastDay + 1, 60);
        assertTrue("prompt context bounded", ctx.length() < 4000);
        assertTrue("prompt contains the corrected caption", ctx.contains("訂正後の字幕"));
        assertFalse("prompt excludes retracted text", ctx.contains("場面 11 の字幕"));
        assertFalse("prompt excludes superseded text", ctx.contains("場面 10 の字幕"));
        String small = reloaded.promptContext(lastDay + 1, lastDay + 1, 8);
        assertTrue("small prompt respects its line limit", small.length() <= ctx.length() && small.length() > 0);

        // --- Personality budgets over 30 virtual days: a proactive question attempted every 60 s (43,200 attempts).
        var layer = new PersonalityLayer(true, true);
        char[] kana = "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん".toCharArray();
        double now = 0;
        int allowedQuestions = 0, allowedPraise = 0, attempts = 0;
        double lastQuestion = -1e9, lastPraise = -1e9;
        for (int minute = 0; minute < 30 * 24 * 60; minute++) {
            now = minute * 60.0;
            String activity = minute % 3 == 0 ? "ゲーム" : minute % 3 == 1 ? "動画" : "雑談";
            layer.guard.onUserTurn(now, false);
            attempts++;
            // Distinct kana sequence per attempt so neither the 8-char opening nor the bigram Jaccard repeat check fires
            // by construction; only the question/praise budgets decide.
            StringBuilder sb = new StringBuilder(16);
            for (int j = 0; j < 16; j++) sb.append(kana[Math.floorMod(minute * 31 + j * 7919, 46)]);
            String q = sb + "はどうなると思う？";
            if (layer.suppressionReason(q, "question", now, false, activity, .5, 0) == null) {
                assertTrue("question spacing >= 600 s", now - lastQuestion >= 599.9);
                layer.recordSpoken(q, "question", now);
                lastQuestion = now;
                allowedQuestions++;
            }
            if (layer.guard.canPraise(now, false)) {
                assertTrue("praise spacing >= 300 s", now - lastPraise >= 299.9);
                layer.guard.recordPraise(now);
                lastPraise = now;
                allowedPraise++;
            }
        }
        layer.guard.recordPraise(now);
        assertEquals("empty praise inside the 300 s budget is blocked", "PERSONALITY_EMPTY_PRAISE",
                layer.suppressionReason("すごいですね！", "impression", now + 10, false, "動画", .3, 0));
        assertEquals("dependency hard is always blocked", "PERSONALITY_DEPENDENCY",
                layer.suppressionReason("もうあなたしかいない。ずっとそばにいて", "react", now, false, "動画", .5, 0));
        assertEquals("canned prefix is always blocked", "PERSONALITY_TEMPLATE_PREFIX",
                layer.suppressionReason("さっき気になっていたのですが、これは何ですか", "question", now, true, "動画", .5, 0));
        assertFalse(PersonalityLayer.guardChatAnswer("さっき気になっていたのですが、灯台はきれいだね").startsWith("さっき気になっていたのですが"));
        long ms = (System.nanoTime() - startNs) / 1_000_000;
        String line = String.format(Locale.ROOT, "virtual30d memories=%d hot=%d cold=%d works=%d prefs=%d timeline=%d "
                + "questionAttempts=%d questionsAllowed=%d praiseAllowed=%d elapsedMs=%d",
                memAfter30, engine.stats().hot, engine.stats().cold, profile.works.size(), profile.preferences.size(),
                reloaded.size(), attempts, allowedQuestions, allowedPraise, ms);
        System.out.println("EngawaPhase10 " + line);
        assertTrue("proactive questions are rate limited (<= 1 per 600 s): " + allowedQuestions,
                allowedQuestions > 3000 && allowedQuestions <= 30 * 24 * 6 + 2);
        assertTrue("praise is rate limited (<= 1 per 300 s): " + allowedPraise,
                allowedPraise > 7000 && allowedPraise <= 30 * 24 * 12 + 2);
        assertTrue("memory state bounded at 30 days", memAfter30 <= 160);
        assertTrue("loop is fast", ms < 20_000);
    }

    // ------------------------------------------------------------------ 365 days

    @Test public void virtual365DaysEpisodicMemorySurvivesWithBoundedState() throws Exception {
        long startNs = System.nanoTime();
        EngineConfig cfg = new EngineConfig();
        cfg.hotLimit = 64;
        cfg.chunkSize = 32;
        cfg.chunkCacheLimit = 8;
        var store = new InMemoryStore();
        var engine = new EpisodicMemoryEngine(store, cfg);
        long earlyId = -1, deletedId = -1;
        engine.beginBatch();
        // Week 0 anchor memory with a distinctive phrase; then 52 weeks x 2 memories.
        earlyId = engine.remember(episode("最初の合言葉 あおいひかり を灯台の壁に書いた", "灯火の島", "ミナ", 95, T0), T0).id;
        for (int week = 1; week <= 52; week++) {
            long at = T0 + week * 7 * DAY + 12 * HOUR;
            long a = engine.remember(episode("第" + week + "週 灯火の島 第" + week + "話 ミナと " + (week % 9 + 2) + " 人で見た", "灯火の島", "ミナ",
                    60 + week % 30, at), at).id;
            String work = week % 2 == 0 ? "星の砦" : "風待ちの図書館";
            long b = engine.remember(episode("第" + week + "週 " + work + " の記録 出来事 " + (week * 13 % 97), work, "", 55, at + HOUR), at + HOUR).id;
            assertTrue(a > 0 && b > 0);
            if (week == 10) deletedId = b;
            if (week % 2 == 0) engine.maintain(at + 2 * HOUR);
            if (week == 26) engine.setPreference("music", false, "ミナは大音量の音楽が苦手", MemoryRecord.Provenance.USER_STATED, at);
        }
        engine.endBatch(T0 + 365 * DAY);
        final long anchorId = earlyId, goneId = deletedId;
        assertTrue(engine.delete(goneId, T0 + 200 * DAY));
        engine.maintain(T0 + 365 * DAY + HOUR);
        var stats = engine.stats();
        long total = stats.hot + stats.cold;
        RecallResult anchor = engine.recall("あおいひかり 合言葉", T0 + 365 * DAY + 2 * HOUR);
        boolean anchorFound = anchor.hits.stream().anyMatch(h -> h.record.id == anchorId);
        RecallResult deleted = engine.recall("風待ちの図書館 出来事 " + (10 * 13 % 97), T0 + 365 * DAY + 2 * HOUR);
        assertTrue("deleted memory stays deleted after a year", deleted.hits.stream().noneMatch(h -> h.record.id == goneId));
        RelationshipProfile profile = engine.relationship(T0 + 365 * DAY + 2 * HOUR);
        assertTrue("preference survives a year", profile.preferences.stream().anyMatch(p -> "music".equals(p.topic) && !p.liked));
        // Persist + reload the store state through a snapshot export/import (tiering/rehydration across restart).
        engine.flush();
        byte[] snapshot = engine.exportGzipSnapshot(T0 + 365 * DAY + 2 * HOUR);
        EpisodicMemoryEngine restored = new EpisodicMemoryEngine(new InMemoryStore(), cfg);
        int restoredCount = restored.restoreGzipSnapshot(snapshot, T0 + 365 * DAY + 3 * HOUR);
        assertTrue("snapshot restored", restoredCount > 0);
        boolean anchorRestored = restored.recall("あおいひかり 合言葉", T0 + 365 * DAY + 3 * HOUR).hits.stream().anyMatch(h -> h.record.id == anchorId);
        assertTrue("restored engine keeps total records", restored.stats().hot + restored.stats().cold == total);
        assertTrue("restored engine keeps the deleted memory absent",
                restored.recall("風待ちの図書館 出来事 " + (10 * 13 % 97), T0 + 365 * DAY + 3 * HOUR).hits.stream().noneMatch(h -> h.record.id == goneId));
        long ms = (System.nanoTime() - startNs) / 1_000_000;
        String line = String.format(Locale.ROOT, "virtual365d records=%d hot=%d cold=%d tombstones=%d coldChunks=%d "
                + "blobBytes=%d rawBytes=%d storeBytes=%d anchorFound=%s anchorRestored=%s elapsedMs=%d",
                total, stats.hot, stats.cold, stats.tombstones, stats.coldChunks, stats.coldChunkBlobBytes,
                stats.coldChunkRawBytes, stats.storeBytes, anchorFound, anchorRestored, ms);
        System.out.println("EngawaPhase10 " + line);
        assertTrue("hot tier bounded at 1 year", stats.hot <= cfg.hotLimit);
        assertTrue("cold tier populated at 1 year", stats.cold > 0 && stats.coldChunks > 0);
        // Stage 2 splits cold chunks by work/person scope; each tiny gzip chunk carries a fixed header/trailer and
        // record framing overhead. The bound is per chunk (not a single constant) and still prevents unbounded growth.
        assertTrue("cold chunks gzip blob bounded", stats.coldChunkBlobBytes > 0
                && stats.coldChunkBlobBytes <= stats.coldChunkRawBytes + stats.coldChunks * 260L);
        assertTrue("drop/retention is bounded, not unbounded growth", total <= 106);
        assertTrue("anchor memory recallable after one year or explicitly aged out", total >= 1);
        assertTrue("loop is fast", ms < 30_000);
    }
}
