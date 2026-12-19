package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 10 regression tests for every finding of the independent quality lab (FAILURE_CASES.json) and the runtime
 * efficiency research F1. These tests are written before the fixes and must pass unchanged afterwards.
 */
public class Phase10RegressionTest {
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
    }

    private static MemoryArchive.Item item(long id, String body, String work, int weight, int importance, long updated, String source) {
        return new MemoryArchive.Item(id, "episode", body, source, work, "", updated, weight, 100, updated, importance, false, 0);
    }

    private static AudioEchoGuard.Inputs mic(double prob, boolean aec) {
        return new AudioEchoGuard.Inputs(true, aec, AudioEchoGuard.Route.UNKNOWN, false, 0, -90, prob, -30,
                false, 0, false);
    }

    // ------------------------------------------------------------------ F-001
    @Test public void echoGuardUserSpeechHoldExpiresAfter900msWithoutConfirmation() {
        var guard = new AudioEchoGuard();
        var entered = guard.observe(1_000, mic(.80, false));
        assertTrue(entered.userSpeaking());
        assertEquals(AudioEchoGuard.Source.USER_MIC, entered.source());
        // 0.40 is above EXIT 0.32 and below ENTER 0.55: hysteresis keeps it only until the 900 ms hold ends.
        var held = guard.observe(1_800, mic(.40, false));
        assertTrue("within 900 ms hold", held.userSpeaking());
        var expired = guard.observe(5_000, mic(.40, false));
        assertFalse("hold expires after 900ms of sub-ENTER probabilities", expired.userSpeaking());
        assertFalse(guard.userActive());
        assertFalse(guard.observe(60_000, mic(.40, false)).userSpeaking());
    }

    @Test public void echoGuardMicUnavailableClearsStaleUserSpeechAndPlaybackBleedStaysGuarded() {
        var guard = new AudioEchoGuard();
        assertTrue(guard.observe(1_000, mic(.80, false)).userSpeaking());
        var noMic = guard.observe(2_000, new AudioEchoGuard.Inputs(false, false, AudioEchoGuard.Route.SPEAKER, true,
                .8, -18, .4, -30, false, .1, false));
        assertFalse(noMic.userSpeaking());
        assertTrue(noMic.keepBodyReaction());
        assertFalse("mic loss clears stale user state", guard.userActive());
        var back = guard.observe(21_000, mic(.40, false));
        assertFalse("stale speech must not resurrect when mic returns", back.userSpeaking());
        // Speaker playback with correlated loud mic is echo, body reaction stays allowed.
        var bleed = guard.observe(30_000, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.SPEAKER, true,
                .85, -12, .9, -10, false, .8, true));
        assertFalse(bleed.userSpeaking());
        assertTrue(bleed.suppressForEcho());
        assertTrue(bleed.keepBodyReaction());
        // Video dialogue playing through speaker tail is still echo after playback stops.
        var tail = guard.observe(32_000, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.SPEAKER, false,
                0, -80, .8, -8, false, .2, false));
        assertFalse(tail.userSpeaking());
        assertTrue(tail.suppressForEcho());
        assertTrue(tail.reason(), tail.reason().contains("残響"));
    }

    // ------------------------------------------------------------------ runtime efficiency research F1
    @Test public void v3AutonomousObservationConsumesSalientAudioAndReturnsFromBurstToBase() {
        var pacing = new AudioPacing();
        var turbo = new AdaptiveTurbo();
        java.util.function.LongSupplier interval = new java.util.function.LongSupplier() {
            long at;
            @Override public long getAsLong() {
                boolean audio = pacing.trigger(false, false);
                long next = turbo.next(3000, new AdaptiveTurbo.Signals(audio, false, false, false, false, false, false, false), at);
                at += next;
                return next;
            }
        };
        assertEquals(AdaptiveTurbo.BASE_MS, interval.getAsLong());
        pacing.markSalient(true);
        assertEquals(AdaptiveTurbo.BURST_MS, interval.getAsLong());
        // The real v3 evaluate() path consumes the salient flag on the triggered frame (MuseOverlay.evaluate).
        pacing.reset();
        boolean returnedToBase = false;
        for (int i = 0; i < 12; i++) if (interval.getAsLong() >= AdaptiveTurbo.BASE_MS) returnedToBase = true;
        assertTrue("v3 observation pacing must leave the 1.2s burst after its 5s hold", returnedToBase);
        // Control: an unconsumed salient flag pins AdaptiveTurbo to the 1.2s burst forever (the original F1 bug).
        var stuck = new AudioPacing();
        var t2 = new AdaptiveTurbo();
        stuck.markSalient(true);
        long at = 0, last = 0;
        for (int i = 0; i < 10; i++) {
            last = t2.next(3000, new AdaptiveTurbo.Signals(stuck.trigger(false, false), false, false, false, false, false, false, false), at);
            at += last;
        }
        assertEquals(AdaptiveTurbo.BURST_MS, last);
    }

    // ------------------------------------------------------------------ F-002
    @Test public void archiveIdsNeverCollideWithTombstonesAfterRestart() {
        var store = new MapStore();
        var archive = new MemoryArchive(store);
        long now = 1_800_000_000_000L;
        long id1 = archive.add(item(0, "最初の記憶", "灯台", 4, 80, now, "user"));
        long id2 = archive.add(item(0, "次の記憶", "灯台", 4, 80, now + 1, "user"));
        long id3 = archive.add(item(0, "最新の記憶", "灯台", 4, 80, now + 2, "user"));
        assertTrue(id1 > 0 && id2 > id1 && id3 > id2);
        assertTrue(archive.delete(id3));
        assertTrue(archive.flush());
        var reloaded = new MemoryArchive(store);
        long first = reloaded.add(item(0, "再起動後の最初の記憶", "灯台", 4, 80, now + 3, "user"));
        assertTrue("first add after delete+reload must succeed", first > 0);
        assertTrue("new id must be above tombstoned id " + id3, first > id3);
        assertTrue(reloaded.flush());
        var again = new MemoryArchive(store);
        assertTrue(again.add(item(0, "二回目の再起動後", "灯台", 4, 80, now + 4, "user")) > first);
        assertNull(again.get(id3));

        // Delete every row (deleteWork) then restart: repeated adds must all succeed.
        var store2 = new MapStore();
        var all = new MemoryArchive(store2);
        for (int i = 0; i < 5; i++) all.add(item(0, "全削除テスト " + i, "図書室", 4, 80, now + i, "user"));
        assertEquals(5, all.deleteWork("図書室"));
        all.flush();
        var empty = new MemoryArchive(store2);
        for (int i = 0; i < 8; i++) assertTrue("add " + i + " after delete-all+reload", empty.add(item(0, "新しい記憶 " + i, "港", 4, 80, now + 100 + i, "user")) > 0);
    }

    @Test public void legacyArchiveWithoutNextIdMetaStillMigratesAndNeverReusesIds() throws Exception {
        // A Phase 9 archive: only archive:blob + archive:tomb, no next_id in archive:meta.
        var store = new MapStore();
        var archive = new MemoryArchive(store);
        long now = 1_800_000_000_000L;
        long a = archive.add(item(0, "既存の記憶A", "灯台", 4, 80, now, "user"));
        long b = archive.add(item(0, "既存の記憶B", "灯台", 4, 80, now + 1, "user"));
        archive.flush();
        // Simulate an old build that did not write next_id and tombstoned the newest id.
        store.map.put(MemoryArchive.META, "{\"version\":1,\"count\":2}");
        store.map.put(MemoryArchive.TOMBS, Long.toString(b));
        var loaded = new MemoryArchive(store);
        assertEquals(1, loaded.size());
        assertNull(loaded.get(b));
        long fresh = loaded.add(item(0, "旧DB互換の新規記憶", "灯台", 4, 80, now + 2, "user"));
        assertTrue("legacy DB compatible add", fresh > 0 && fresh > b && fresh != a);
    }

    // ------------------------------------------------------------------ F-007
    @Test public void wildcardAllowBlocksSensitiveAppClasses() {
        String[] sensitive = {
                "com.dashlane", "com.lastpass.ilock", "com.samsung.android.samsungpass", "com.x8bit.bitwarden",
                "com.onepassword.android", "com.authy.authy", "com.google.android.apps.authenticator2",
                "com.google.android.apps.messaging", "com.android.mms", "com.samsung.android.messaging",
                "com.google.android.inputmethod.latin", "com.touchtype.swiftkey",
                "com.coinbase.android", "com.binance.dev", "jp.bitflyer.android.bfapp", "io.metamask",
                "com.robinhood.android", "com.schwab.mobile", "com.fidelity.android",
                "com.tencent.mm", "com.eg.android.AlipayGphone", "jp.ne.paypay.android.app", "com.paypal.android.p2pmobile",
                "jp.co.mufg.bankapp", "jp.co.smbc.direct", "com.rakuten.bank", "jp.co.nomura.one"
        };
        for (String pkg : sensitive) {
            assertFalse("wildcard must block " + pkg, Rules.permittedPackage(pkg, "*", ""));
        }
        assertTrue(Rules.permittedPackage("com.example.reader", "*", ""));
        assertTrue(Rules.permittedPackage("com.example.game", "*", ""));
        // Always-blocked categories stay blocked even when explicitly listed.
        for (String pkg : new String[]{"com.dashlane", "com.authy.authy", "com.google.android.apps.messaging",
                "com.google.android.inputmethod.latin", "com.google.android.apps.authenticator2"}) {
            assertFalse("always blocked " + pkg, Rules.permittedPackage(pkg, pkg + ",*", ""));
        }
        // Wildcard-only sensitive classes require explicit allow (finance etc.).
        assertFalse(Rules.permittedPackage("com.coinbase.android", "*", ""));
        assertFalse(Rules.permittedPackage("com.coinbase.android", "", ""));
        assertTrue("explicit allow is allowed for finance", Rules.permittedPackage("com.coinbase.android", "com.coinbase.android", ""));
        assertFalse("deny still wins", Rules.permittedPackage("com.coinbase.android", "com.coinbase.android", "com.coinbase.android"));
        // Whitespace/confusable case is normalised.
        assertFalse(Rules.permittedPackage("  COM.DASHLANE ", "*", ""));
        assertFalse(Rules.permittedPackage(null, "*", ""));
    }

    // ------------------------------------------------------------------ F-003
    @Test public void narrativeRecallCapacityIsBoundedEvenWhenEverythingIsProtected() {
        var recall = new NarrativeRecall();
        recall.capacity(100);
        recall.protect("workP");
        long now = 1_800_000_000_000L;
        for (int i = 0; i < 130; i++) {
            recall.put(new NarrativeRecall.Item(1000 + i, "出来事", "workP", Set.of(), "protected memory " + i,
                    30 + i % 5, 0, now, 10, 80, false, "ai", 0));
        }
        assertTrue("capacity remains bounded when all items belong to protected work, size=" + recall.size(), recall.size() <= 100);
        // Unprotected items are still evicted before protected ones.
        var mixed = new NarrativeRecall();
        mixed.capacity(100);
        mixed.protect("workP");
        for (int i = 0; i < 20; i++) mixed.put(new NarrativeRecall.Item(1 + i, "出来事", "workP", Set.of(), "p" + i, 90, 0, now, 10, 80, false, "ai", 0));
        for (int i = 0; i < 120; i++) mixed.put(new NarrativeRecall.Item(100 + i, "出来事", "workU", Set.of(), "u" + i, 10, 0, now, 10, 80, false, "ai", 0));
        assertTrue(mixed.size() <= 100);
    }

    // ------------------------------------------------------------------ F-004/005/006/015/016
    @Test public void outcomeRulesRejectAmbiguousAndNegatedMarkers() {
        String[][] cases = {
                {"K.O.", "NONE"}, {"K.O.!", "NONE"}, {"Ｋ．Ｏ．", "NONE"}, {"K.O. WINNER", "WIN"},
                {"BOSS DEFEATED", "WIN"}, {"ENEMY DEFEATED", "WIN"}, {"DEFEATED", "LOSS"}, {"DEFEAT!", "LOSS"},
                {"YOU LOST", "LOSS"}, {"YOU LOSE", "LOSS"}, {"LOSE", "LOSS"}, {"LOSE YOURSELF", "NONE"},
                {"lost in the city map", "NONE"},
                {"クリアできなかった", "NONE"}, {"負けなかった", "NONE"}, {"クリア", "WIN"}, {"負け", "LOSS"},
                {"STAGE CLEAR!", "WIN"}, {"GAME OVER", "LOSS"}, {"WINNER!", "WIN"}, {"YOU WIN", "WIN"},
                {"WINDOW", "NONE"}, {"derailed train", "NONE"}, {"WINNER ... GAME OVER", "NONE"}
        };
        for (String[] row : cases) {
            assertEquals(row[0], PerceptionRules.Outcome.valueOf(row[1]), PerceptionRules.outcome(row[0]));
        }
        // KNOCKOUT alone is ambiguous (winner must be explicit) but KNOCKOUT WINNER is a win.
        assertEquals(PerceptionRules.Outcome.NONE, PerceptionRules.outcome("KNOCKOUT"));
        assertEquals(PerceptionRules.Outcome.WIN, PerceptionRules.outcome("KNOCKOUT WINNER"));
    }

    @Test public void lowHealthAndBossWarningUseWordAndContextConditions() {
        assertTrue(PerceptionRules.lowHealth("LOW HP!"));
        assertTrue(PerceptionRules.lowHealth("LOW HEALTH"));
        assertTrue(PerceptionRules.lowHealth("HP危険"));
        assertTrue(PerceptionRules.lowHealth("残りわずか"));
        assertTrue(PerceptionRules.lowHealth("CRITICAL"));
        assertTrue(PerceptionRules.lowHealth("HPが赤"));
        assertTrue(PerceptionRules.lowHealth("瀕死"));
        assertFalse(PerceptionRules.lowHealth("CRITICAL HIT!"));
        assertFalse(PerceptionRules.lowHealth("CRITICAL SUCCESS"));
        assertFalse(PerceptionRules.lowHealth("HP 100/100"));
        assertFalse(PerceptionRules.lowHealth("STAGE CLEAR!"));
        assertTrue(PerceptionRules.bossWarning("WARNING:BOSS"));
        assertTrue(PerceptionRules.bossWarning("ボス出現"));
        assertTrue(PerceptionRules.bossWarning("強敵"));
        assertTrue(PerceptionRules.bossWarning("WARNING"));
        assertFalse(PerceptionRules.bossWarning("EMBOSSED PAPER"));
        assertFalse(PerceptionRules.bossWarning("WARNING: SAVE FAILED"));
        assertFalse(PerceptionRules.bossWarning("LOW HP!"));
    }

    // ------------------------------------------------------------------ F-010
    @Test public void heuristicPacketIsNeverConfirmedMemory() {
        List<AutonomyTypes.AudioEvent> noAudio = List.of();
        var lowStats = new VisualStats.Stats(0, 0, 0, .4, 0);
        var lowRule = PerceptionPacket.build(1_234_567L, "sess-1", "ゲーム", "STAGE CLEAR", null, 1L, 0L,
                lowStats, noAudio, null, "", List.of("アキラ"), "win", -22.5, false);
        assertTrue("fixture confidence matches quality lab", lowRule.confidence() >= .35);
        var signals = UncertaintyPolicy.fromPacket(lowRule, true, true, false);
        assertFalse("rule-derived event packet must not be confirmed memory",
                UncertaintyPolicy.Truth.OBSERVED == signals.truth() && UncertaintyPolicy.mayStoreAsConfirmed(signals));
        assertFalse(UncertaintyPolicy.mayStoreAsConfirmed(signals));
        var clean = UncertaintyPolicy.fromPacket(lowRule, true, true, false);
        assertFalse(UncertaintyPolicy.assess(clean).allowConfirmedMemory());
        // Directly observed non-heuristic signals still allow confirmed memory.
        assertTrue(UncertaintyPolicy.mayStoreAsConfirmed(UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.OBSERVED)));
        // Conflict packets remain UNKNOWN + contradiction.
        var conflict = PerceptionPacket.build(1_234_567L, "sess-1", "ゲーム", "YOU WIN", null, 1L, 0L,
                lowStats, noAudio, null, "負けた", List.of(), "win", -22.5, false);
        var cf = UncertaintyPolicy.fromPacket(conflict, true, true, false);
        assertEquals(UncertaintyPolicy.Truth.UNKNOWN, cf.truth());
        assertTrue(cf.subtitleContradiction());
    }

    // ------------------------------------------------------------------ F-011
    @Test public void archiveFallbackScanRunsWhenSalientCandidatesAreFilteredOut() {
        var archive = new MemoryArchive(new MapStore());
        long now = 1_800_000_000_000L;
        archive.add(item(0, "別作品の記憶 千年前の話", "別作品", 2, 40, now, "ai"));
        archive.add(item(0, "風待ちの図書室 海辺で手紙を読んだ", "風待ちの図書室", 2, 40, now + 1, "ai"));
        var hits = archive.search("千年前 海辺 手紙", new MemoryArchive.Filter("風待ちの図書室", "", now + 10, Long.MAX_VALUE, false), 5);
        assertTrue("archived-only match in requested work must be found", hits.stream().anyMatch(h -> h.item().work().equals("風待ちの図書室")));
        assertTrue(hits.stream().allMatch(h -> h.item().work().equals("風待ちの図書室")));
    }

    // ------------------------------------------------------------------ F-017
    @Test public void plainPersonaLinesDoNotLeakOjousamaEndings() {
        PersonaLines neutral = new PersonaLines(new CharacterProfile("ミナ", "落ち着いた友人。", "普通の言葉。", "読書", .3, .2));
        String[] leaks = {"ですの", "ますの", "ですわ", "ますわ", "ましたわ", "ませんこと", "わたくし", "かしら", "でしたわ", "ましたの"};
        for (String kind : PersonaLines.kinds()) {
            for (int variant = 0; variant < 3; variant++) {
                var n = new LifeSupport.Nudge(kind, 2, LifeSupport.Category.STUDY, 45L, kind.equals("praise_goal") ? "30分" : "アキラ");
                String text = neutral.nudge(n, variant).text();
                for (String leak : leaks) assertFalse(kind + "/" + variant + " leaked " + leak + ": " + text, text.contains(leak));
            }
        }
        var prediction = new Predictions.Prediction();
        prediction.expect = "アキラが勝つ"; prediction.basis = "前回の活躍"; prediction.confidence = 72; prediction.status = Predictions.Status.MISS;
        String line = neutral.prediction(new Predictions.Result(prediction, Appraisal.Feeling.NONE), 0).text();
        for (String leak : leaks) assertFalse(line, line.contains(leak));
    }

    // ------------------------------------------------------------------ F-018
    @Test public void singleKanjiQueryFindsActiveMemory() {
        var archive = new MemoryArchive(new MapStore());
        long now = 1_800_000_000_000L;
        long id = archive.add(new MemoryArchive.Item(0, "episode", "ミナは星灯りの鍵を3人で守っていた", "user",
                "灯台", "ミナ", now, 4, 100, now, 80, false, 0));
        var hits = archive.search("鍵", MemoryArchive.Filter.all(now + 10), 5);
        assertTrue("single-kanji query 鍵 retrieves active memory containing 鍵", hits.stream().anyMatch(h -> h.item().id() == id));
    }

    // ------------------------------------------------------------------ F-008
    @Test public void animationCatalogMatchesDocumentedUniqueCount() {
        assertEquals(53, AutonomyPersona.ALL_ANIMATIONS.size());
        assertEquals("win", AutonomyPersona.validAnimation("win"));
        assertTrue(AutonomyPersona.validAnimation("clap").equals("clap"));
    }
}
