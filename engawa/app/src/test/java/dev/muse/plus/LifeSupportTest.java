package dev.muse.plus;

import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.Test;
import static org.junit.Assert.*;

/** On-device life support with a simulated clock and simulated UsageStats intervals. */
public class LifeSupportTest {
    static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    static final long MIN = 60000L;
    static final LifeSupport.Settings NORMAL = new LifeSupport.Settings(2, 24), FIRM = new LifeSupport.Settings(3, 24),
            GENTLE = new LifeSupport.Settings(1, 24);

    static long at(int day, int hour, int minute) {
        return LocalDateTime.of(2026, 12, day, 0, 0).plusHours(hour).plusMinutes(minute).atZone(TOKYO).toInstant().toEpochMilli();
    }

    /** Continuous use of one app, fed in three-minute reads like UsageReader, checking after each read. */
    static java.util.List<LifeSupport.Nudge> use(LifeSupport s, String app, LifeSupport.Category c, long from, long to, LifeSupport.Settings settings) {
        java.util.List<LifeSupport.Nudge> out = new java.util.ArrayList<>();
        for (long t = from; t < to; t += 3 * MIN) {
            s.use(app, c, t, Math.min(to, t + 3 * MIN));
            var n = s.check(Math.min(to, t + 3 * MIN), settings, false);
            if (n != null) out.add(n);
        }
        return out;
    }

    @Test public void lateNightEscalatesGentlyWithCooldownAndUpToTheLevel() {
        var s = new LifeSupport(TOKYO);
        var got = use(s, "com.google.android.youtube", LifeSupport.Category.VIDEO, at(10, 23, 50), at(10, 26, 30), FIRM)
                .stream().filter(n -> n.kind().equals("late_night")).toList();
        assertTrue(got.size() >= 3);
        assertEquals(1, got.get(0).severity());
        assertEquals(2, got.get(1).severity());
        assertEquals(3, got.get(2).severity());
        var gentle = new LifeSupport(TOKYO);
        var g = use(gentle, "com.google.android.youtube", LifeSupport.Category.VIDEO, at(10, 23, 50), at(10, 26, 30), GENTLE);
        assertTrue("level 1 never goes past a light suggestion", g.stream().allMatch(n -> n.severity() == 1));
        assertTrue("level 1: at most three a day", g.size() <= 3);
    }

    @Test public void cooldownAndDailyCapLimitCautions() {
        var s = new LifeSupport(TOKYO);
        java.util.Map<String, Long> last = new java.util.HashMap<>();
        long previous = Long.MIN_VALUE;
        int cautions = 0;
        for (long t = at(10, 12, 0); t < at(10, 22, 0); t += 3 * MIN) {
            s.use("com.google.android.youtube", LifeSupport.Category.VIDEO, t, t + 3 * MIN);
            var n = s.check(t + 3 * MIN, NORMAL, false);
            if (n == null || n.praise()) continue;
            cautions++;
            Long before = last.put(n.kind(), t);
            assertTrue(n.kind() + " within the 30 min cooldown", before == null || t - before >= 30 * MIN);
            assertTrue("any two cautions at least 10 min apart", previous == Long.MIN_VALUE || t - previous >= 10 * MIN);
            previous = t;
        }
        assertTrue("some caution in 10 h of video", cautions > 0);
        assertTrue("cap 5 at level 2: " + cautions, cautions <= 5);
    }

    @Test public void snoozePhraseRespectsTheUserForTheDayButNotOrdinaryTalk() {
        var s = new LifeSupport(TOKYO);
        s.userSaid("今日はいい天気だね", at(10, 23, 0));
        assertFalse(s.snoozed(s.day(at(10, 23, 0))));
        s.userSaid("今日はもう注意しないで", at(10, 23, 0));
        assertTrue(s.snoozed(s.day(at(10, 23, 0))));
        var got = use(s, "com.google.android.youtube", LifeSupport.Category.VIDEO, at(10, 23, 50), at(10, 26, 0), FIRM);
        assertTrue(got.toString(), got.stream().noneMatch(n -> !n.praise()));
        assertFalse("the next day is a new day", s.snoozed(s.day(at(11, 23, 0))));
    }

    @Test public void holidayMovesBedtimeAndExamNightIsSupportedNotScolded() {
        var s = new LifeSupport(TOKYO);
        s.userSaid("明日は休みだから", at(10, 22, 0));
        var got = use(s, "game", LifeSupport.Category.OTHER, at(10, 23, 50), at(10, 24, 55), NORMAL);
        assertTrue("no late caution before 1 am on a holiday eve: " + got, got.stream().noneMatch(n -> n.kind().equals("late_night")));

        var e = new LifeSupport(TOKYO);
        e.userSaid("明日テストなんだ", at(10, 22, 0));
        var study = use(e, "com.anki.android", LifeSupport.Category.STUDY, at(10, 23, 40), at(11, 1, 30), FIRM)
                .stream().filter(n -> n.kind().equals("late_night")).toList();
        assertFalse(study.isEmpty());
        assertTrue(study.stream().allMatch(n -> n.severity() == 1 && "exam".equals(n.detail())));
    }

    @Test public void screenOffIsNotSleepAndNotUse() {
        var s = new LifeSupport(TOKYO);
        s.use("com.google.android.youtube", LifeSupport.Category.VIDEO, at(10, 23, 0), at(10, 23, 30));
        s.screen(false, at(10, 23, 30));
        assertNull("screen off after midnight is not use", s.check(at(11, 1, 0), FIRM, false));
        assertEquals(30, s.minutes(s.day(at(10, 23, 0))).get(LifeSupport.Category.VIDEO).longValue());
    }

    @Test public void derailFromStudyAndMissingBreakAreNoticed() {
        var s = new LifeSupport(TOKYO);
        use(s, "com.anki.android", LifeSupport.Category.STUDY, at(10, 15, 0), at(10, 15, 40), NORMAL);
        var got = use(s, "com.zhiliaoapp.musically", LifeSupport.Category.SOCIAL, at(10, 15, 41), at(10, 16, 5), NORMAL);
        assertTrue(got.toString(), got.stream().anyMatch(n -> n.kind().equals("derail")));

        var b = new LifeSupport(TOKYO);
        var nb = use(b, "com.example.reader", LifeSupport.Category.OTHER, at(10, 13, 0), at(10, 15, 30), NORMAL);
        assertTrue(nb.toString(), nb.stream().anyMatch(n -> n.kind().equals("no_break")));
    }

    @Test public void losingStreakIsCaredForAndRoundsAreCounted() {
        var s = new LifeSupport(TOKYO);
        for (int i = 0; i < 3; i++) s.round("game", false, at(10, 14, i));
        var got = use(s, "com.game", LifeSupport.Category.GAME, at(10, 14, 0), at(10, 15, 10), NORMAL);
        assertTrue(got.toString(), got.stream().anyMatch(n -> n.kind().equals("losing_streak") && n.detail().equals("3連敗")));
        assertArrayEquals(new int[]{0, 3}, s.rounds(s.day(at(10, 14, 0))));
    }

    @Test public void effortGoalAndComplianceArePraised() {
        var s = new LifeSupport(TOKYO);
        s.userSaid("今日は1時間勉強する", at(10, 9, 0));
        var got = use(s, "com.anki.android", LifeSupport.Category.STUDY, at(10, 10, 0), at(10, 11, 5), NORMAL);
        assertTrue(got.toString(), got.stream().anyMatch(n -> n.kind().equals("praise_study")));
        assertTrue(got.toString(), got.stream().anyMatch(n -> n.kind().equals("praise_goal") && n.detail().equals("60分")));
        assertTrue(s.goalReached(s.day(at(10, 12, 0))));

        var c = new LifeSupport(TOKYO);
        use(c, "com.anki.android", LifeSupport.Category.STUDY, at(10, 15, 0), at(10, 15, 40), NORMAL);
        var derail = use(c, "com.zhiliaoapp.musically", LifeSupport.Category.SOCIAL, at(10, 15, 41), at(10, 16, 0), NORMAL);
        assertTrue(derail.stream().anyMatch(n -> n.kind().equals("derail")));
        var back = use(c, "com.anki.android", LifeSupport.Category.STUDY, at(10, 16, 1), at(10, 16, 10), NORMAL);
        assertTrue(back.toString(), back.stream().anyMatch(n -> n.kind().equals("praise_comply")));
    }

    @Test public void aReplyAskingForTenMoreMinutesIsRespectedOnceThenRemembered() {
        var s = new LifeSupport(TOKYO);
        s.userSaid("あと少しで終わる", at(10, 23, 0));
        var first = use(s, "com.google.android.youtube", LifeSupport.Category.VIDEO, at(10, 23, 50), at(10, 24, 3), NORMAL);
        assertEquals("ordinary talk before any caution changes nothing", "late_night", first.get(0).kind());
        long caution = at(10, 24, 3);
        s.userSaid("あと10分だけ", caution + MIN);
        var during = use(s, "com.google.android.youtube", LifeSupport.Category.VIDEO, caution + MIN, caution + 10 * MIN, NORMAL);
        assertTrue("no caution during the promised time: " + during, during.stream().noneMatch(n -> !n.praise()));
        var after = use(s, "com.google.android.youtube", LifeSupport.Category.VIDEO, caution + 10 * MIN, caution + 20 * MIN, NORMAL);
        assertFalse(after.isEmpty());
        assertEquals("grace_over", after.get(0).detail());
        assertTrue(new PersonaLines(CharacterProfile.ITAKO).nudge(after.get(0), 0).text().startsWith("お約束の時間"));
    }

    @Test public void habitsMakeALaterNightNoticeableAndAnEarlierOneIsNoticedToo() {
        var s = new LifeSupport(TOKYO);
        for (int d = 1; d <= 5; d++) s.use("com.google.android.youtube", LifeSupport.Category.VIDEO, at(d, 23, 0), at(d, 24, 0));
        assertEquals(Integer.valueOf(24 * 60), s.usualLateMinute("2026-12-06"));
        var late = use(s, "com.google.android.youtube", LifeSupport.Category.VIDEO, at(6, 24, 40), at(6, 25, 0), NORMAL);
        assertTrue(late.toString(), late.stream().anyMatch(n -> n.kind().equals("late_night") && "later_than_usual".equals(n.detail())));
        var b = new LifeSupport(TOKYO);
        for (int d = 1; d <= 5; d++) b.use("v", LifeSupport.Category.VIDEO, at(d, 24, 0), at(d, 25, 0));
        b.use("v", LifeSupport.Category.VIDEO, at(6, 21, 0), at(6, 22, 0));
        assertTrue(b.earlierThanUsual("2026-12-06"));
        var back = LifeSupport.fromJson(b.toJson(), TOKYO);
        assertTrue("habit survives a restart", back.earlierThanUsual("2026-12-06"));
    }

    @Test public void appsThatCannotBeToldApartStayUnknownAndAreNeverCalledLeisure() {
        assertEquals(LifeSupport.Category.UNKNOWN, LifeSupport.categorize("com.android.chrome", -1));
        assertEquals(LifeSupport.Category.UNKNOWN, LifeSupport.categorize("org.mozilla.firefox", -1));
        assertNull(LifeSupport.fromActivity("自動"));
        var s = new LifeSupport(TOKYO);
        use(s, "com.anki.android", LifeSupport.Category.STUDY, at(10, 15, 0), at(10, 15, 40), NORMAL);
        var got = use(s, "com.android.chrome", LifeSupport.Category.UNKNOWN, at(10, 15, 41), at(10, 17, 30), NORMAL);
        assertTrue("an unknown app is not a derail or long viewing: " + got,
                got.stream().noneMatch(n -> n.kind().equals("derail") || n.kind().startsWith("long_")));
    }

    @Test public void expressionsFollowTheDecisionNotThePersona() {
        assertEquals("relief", PersonaLines.emotion(new LifeSupport.Nudge("praise_comply", 1, LifeSupport.Category.STUDY, 0, "")));
        assertEquals("win", PersonaLines.emotion(new LifeSupport.Nudge("praise_goal", 1, LifeSupport.Category.STUDY, 60, "60分")));
        assertEquals("worry", PersonaLines.emotion(new LifeSupport.Nudge("late_night", 1, LifeSupport.Category.VIDEO, 5, "")));
        assertEquals("disappointed", PersonaLines.emotion(new LifeSupport.Nudge("derail", 2, LifeSupport.Category.SOCIAL, 30, "")));
        assertEquals("focus", PersonaLines.emotion(new LifeSupport.Nudge("late_night", 3, LifeSupport.Category.VIDEO, 90, "")));
    }

    @Test public void busyPostponesAndOffDoesNothing() {
        var s = new LifeSupport(TOKYO);
        s.use("com.google.android.youtube", LifeSupport.Category.VIDEO, at(10, 23, 50), at(10, 24, 20));
        assertNull(s.check(at(10, 24, 20), new LifeSupport.Settings(0, 24), false));
        assertNull(s.check(at(10, 24, 20), NORMAL, true));
        assertNotNull("postponed, not lost", s.check(at(10, 24, 20), NORMAL, false));
    }

    @Test public void categoriesAndTheFourAmDayBoundary() {
        assertEquals(LifeSupport.Category.VIDEO, LifeSupport.categorize("com.google.android.youtube", -1));
        assertEquals(LifeSupport.Category.STUDY, LifeSupport.categorize("com.duolingo", 0));
        assertEquals(LifeSupport.Category.GAME, LifeSupport.categorize("jp.co.example.puzzle", 0));
        assertEquals(LifeSupport.Category.READING, LifeSupport.categorize("com.amazon.kindle", -1));
        assertEquals(LifeSupport.Category.UNKNOWN, LifeSupport.categorize("org.example.tool", -1));
        assertEquals(LifeSupport.Category.STUDY, LifeSupport.fromActivity("勉強"));
        var s = new LifeSupport(TOKYO);
        assertEquals("2026-12-10", s.day(at(11, 3, 59)));
        assertEquals("2026-12-11", s.day(at(11, 4, 0)));
        s.use("v", LifeSupport.Category.VIDEO, at(11, 3, 30), at(11, 4, 30));
        assertEquals(30, s.minutes("2026-12-10").get(LifeSupport.Category.VIDEO).longValue());
        assertEquals(30, s.minutes("2026-12-11").get(LifeSupport.Category.VIDEO).longValue());
    }

    @Test public void persistsTotalsAndChoicesOnly() {
        var s = new LifeSupport(TOKYO);
        s.use("com.secret.app", LifeSupport.Category.VIDEO, at(10, 12, 0), at(10, 13, 0));
        s.userSaid("今日はもう大丈夫", at(10, 13, 0));
        String json = s.toJson();
        assertFalse("package names are not stored", json.contains("secret"));
        var back = LifeSupport.fromJson(json, TOKYO);
        assertEquals(60, back.minutes("2026-12-10").get(LifeSupport.Category.VIDEO).longValue());
        assertTrue(back.snoozed("2026-12-10"));
    }

    @Test public void personaLinesSeparateJudgementFromVoice() {
        var itako = new PersonaLines(CharacterProfile.ITAKO);
        var other = new PersonaLines(new CharacterProfile("ミライ", "明るい友人", "です・ます", "", .2, .2));
        String[] banned = {"ダメな人", "最低", "失望", "あなたのせい", "罰", "監視", "強制", "やめなさい", "消します"};
        for (String kind : PersonaLines.kinds()) for (int sev = 1; sev <= 3; sev++) for (int v = 0; v < 3; v++) {
            var n = new LifeSupport.Nudge(kind, sev, LifeSupport.Category.VIDEO, 95, kind.equals("praise_goal") ? "60分" : "");
            var a = itako.nudge(n, v);
            var b = other.nudge(n, v);
            assertFalse(a.text().isEmpty());
            assertEquals("the same decision gives the same expression", a.emotion(), b.emotion());
            assertFalse(b.text(), b.text().contains("わたくし") || b.text().contains("ですわ") || b.text().contains("姉"));
            for (String w : banned) assertFalse(a.text(), a.text().contains(w));
        }
    }
}
