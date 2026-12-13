package dev.muse.plus;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * On-device life support: aggregates app use (from UsageStatsManager, read by UsageReader) and the
 * companion's own activity estimate, and decides when a caring remark or praise is due. It never names a
 * persona or writes words; PersonaLines turns a Nudge into the character's speech. No model call, no
 * network, and nothing about app content is stored, only per-category minutes.
 *
 * Screen off is not sleep: late-night checks only look at the device being in use.
 */
final class LifeSupport {
    enum Category {
        VIDEO("動画"), GAME("ゲーム"), SOCIAL("SNS"), MUSIC("音楽"), READING("読書"), STUDY("勉強"), OTHER("その他"), UNKNOWN("不明");
        final String label;
        Category(String label) { this.label = label; }
        boolean leisure() { return this == VIDEO || this == GAME || this == SOCIAL; }
        boolean effort() { return this == STUDY || this == READING; }
    }

    /** level: 0 off, 1 gentle, 2 normal, 3 firm. bedHour: local hour 18–28 (24 = midnight, 25 = 1 am). */
    record Settings(int level, int bedHour) {
        int maxSeverity() { return level <= 0 ? 0 : Math.min(3, level); }
        long cooldown() { return level <= 1 ? 45 * 60000L : level == 2 ? 30 * 60000L : 20 * 60000L; }
        int dailyCap() { return level <= 1 ? 3 : level == 2 ? 5 : 7; }
    }

    /** kind: late_night, long_video, long_game, long_social, no_break, derail, losing_streak, praise_study, praise_goal, praise_comply, praise_break. */
    record Nudge(String kind, int severity, Category category, long minutes, String detail) {
        boolean praise() { return kind.startsWith("praise"); }
    }

    record Use(String app, Category category, long start, long end) {}

    static final long GAP = 5 * 60000L, BREAK = 10 * 60000L;
    // "今日はいい天気" must not snooze: the phrase has to end there or name the caution itself.
    private static final Pattern SNOOZE = Pattern.compile("(今日|今夜|今晩)(は|だけ)?(もう)?(いい|大丈夫|不要|ほっといて|放っておいて|見逃して|気にしないで)(から|よ|です|って|の)?[。！!、\\s]*$"
            + "|(今日|今夜|今晩)(は|だけ)?.{0,4}(注意|声かけ|口出し)(は|を)?(いらない|不要|しないで|やめて|なしで?)"
            + "|(注意|声かけ)(は|を)?(いらない|不要|しないで|やめて)");
    private static final Pattern HOLIDAY = Pattern.compile("明日(は)?(休み|休日|祝日|学校(は)?ない|仕事(は)?ない)|夏休み|冬休み|春休み");
    private static final Pattern EXAM = Pattern.compile("試験|テスト|締め?切り|〆切|レポート|課題|受験");
    // A reply to a caution that asks for a little more time ("あと10分", "これだけ"): respected once.
    private static final Pattern GRACE = Pattern.compile("あと\\s*([0-9０-９]{1,2})\\s*分|あと(少し|ちょっと)|もう少し|これ(だけ|で最後)|区切り(の|が)?(いい|つい)|キリ(の|が)?いい");
    private static final Pattern GOAL = Pattern.compile("([0-9０-９]{1,3})\\s*(時間|分)(は)?(勉強|読書|集中)");
    private static final Pattern STUDY_PKG = Pattern.compile("(?i)study|learn|edu|anki|duolingo|quizlet|dictionary|jisho|classroom|khan|mikan|monoxer|eigo|english|math|homework|notebook|onenote|notion|obsidian|pdf");
    private static final Pattern READ_PKG = Pattern.compile("(?i)kindle|book|reader|manga|comic|novel|kobo|bookwalker|piccoma|jumpplus|aozora|kakuyomu|narou");
    private static final Pattern VIDEO_PKG = Pattern.compile("(?i)youtube|netflix|tver|abema|nicovideo|niconico|primevideo|amazon\\.avod|twitch|hulu|disney|unext|dazn|bilibili");
    private static final Pattern SOCIAL_PKG = Pattern.compile("(?i)twitter|\\.x\\.android|instagram|tiktok|musically|facebook|line\\.android|discord|reddit|threads|bluesky");
    private static final Pattern GAME_PKG = Pattern.compile("(?i)game|games|nintendo|square|bandai|sega|cygames|mihoyo|hoyoverse|supercell|konami|capcom");

    private final ArrayDeque<Use> recent = new ArrayDeque<>();
    private final Map<String, EnumMap<Category, Long>> days = new LinkedHashMap<>();
    private final Map<String, Long> lastNudge = new HashMap<>();
    private final Map<String, Integer> repeats = new HashMap<>();
    private final Map<String, Integer> nudgesToday = new HashMap<>();
    private final Map<String, Integer> roundsWon = new HashMap<>(), roundsLost = new HashMap<>();
    private String snoozeDay = "", holidayDay = "", examDay = "", goalDay = "", goalDoneDay = "", praisedStudyAt = "";
    private int goalMinutes;
    private Category goalCategory = Category.STUDY;
    private long screenOffAt = Long.MIN_VALUE, screenOnAt = Long.MIN_VALUE, lastStudyAt = Long.MIN_VALUE, lastCautionAt = Long.MIN_VALUE;
    private String lastCautionKind = "";
    private long graceUntil = Long.MIN_VALUE;
    private boolean graceOver;
    /** Latest minute of use per night (4–28 h clock, only after 20:00): the user's own habit. */
    private final java.util.TreeMap<String, Integer> lateMinute = new java.util.TreeMap<>();
    private int losses;
    private final ZoneId zone;

    LifeSupport(ZoneId zone) { this.zone = zone; }

    /** Category from Android's ApplicationInfo.category (−1 when absent) and package-name hints. */
    static Category categorize(String pkg, int androidCategory) {
        String p = pkg == null ? "" : pkg;
        if (STUDY_PKG.matcher(p).find()) return Category.STUDY;
        if (READ_PKG.matcher(p).find()) return Category.READING;
        if (VIDEO_PKG.matcher(p).find()) return Category.VIDEO;
        if (SOCIAL_PKG.matcher(p).find()) return Category.SOCIAL;
        return switch (androidCategory) {
            case 0 -> Category.GAME;          // CATEGORY_GAME
            case 1 -> Category.MUSIC;         // CATEGORY_AUDIO
            case 2 -> Category.VIDEO;         // CATEGORY_VIDEO
            case 4 -> Category.SOCIAL;        // CATEGORY_SOCIAL
            case 5 -> Category.READING;       // CATEGORY_NEWS
            case 3, 6, 7, 8 -> Category.OTHER; // IMAGE, MAPS, PRODUCTIVITY, ACCESSIBILITY
            default -> GAME_PKG.matcher(p).find() ? Category.GAME : Category.UNKNOWN;
        };
    }

    /** The companion's own activity estimate for the visible permitted app (sharedMode or a confident model guess). */
    static Category fromActivity(String mode) {
        return switch (mode == null ? "" : mode) {
            case "勉強" -> Category.STUDY;
            case "読書" -> Category.READING;
            case "ゲーム" -> Category.GAME;
            case "動画" -> Category.VIDEO;
            case "音楽" -> Category.MUSIC;
            default -> null;
        };
    }

    // ------------------------------------------------------------------ input

    void use(String app, Category category, long start, long end) {
        if (end <= start || start <= 0) return;
        Use last = recent.peekLast();
        if (last != null && last.app.equals(app) && last.category == category && start - last.end < GAP) {
            recent.removeLast();
            recent.addLast(new Use(app, category, last.start, Math.max(last.end, end)));
        } else recent.addLast(new Use(app, category, start, end));
        while (!recent.isEmpty() && end - recent.peekFirst().end > 6 * 3600000L) recent.removeFirst();
        if (category.effort()) lastStudyAt = Math.max(lastStudyAt, end);
        int m = nightMinute(end);
        if (m >= 20 * 60) lateMinute.merge(day(end), m, Math::max);
        while (lateMinute.size() > 15) lateMinute.pollFirstEntry();
        // Daily totals by local day starting at 4 am, split at the boundary.
        long t = start;
        while (t < end) {
            long boundary = nextBoundary(t);
            long upto = Math.min(end, boundary);
            days.computeIfAbsent(day(t), k -> new EnumMap<>(Category.class)).merge(category, upto - t, Long::sum);
            t = upto;
        }
        while (days.size() > 15) days.remove(days.keySet().iterator().next());
    }

    void screen(boolean on, long at) {
        if (on) screenOnAt = at; else screenOffAt = at;
    }

    /** Words the user typed or said to the companion. Only the effect is kept, never the text. */
    void userSaid(String text, long at) {
        if (text == null) return;
        String d = day(at);
        if (SNOOZE.matcher(text).find()) snoozeDay = d;
        if (HOLIDAY.matcher(text).find()) holidayDay = d;
        if (EXAM.matcher(text).find()) examDay = d;
        Matcher grace = GRACE.matcher(text);
        // Only as an answer to a recent caution; "あと少しで終わる" in ordinary talk does not pause anything.
        if (grace.find() && lastCautionAt != Long.MIN_VALUE && at - lastCautionAt < 20 * 60000L) {
            int minutes = grace.group(1) == null ? 15
                    : Integer.parseInt(java.text.Normalizer.normalize(grace.group(1), java.text.Normalizer.Form.NFKC));
            graceUntil = at + Math.max(5, Math.min(60, minutes)) * 60000L;
            graceOver = false;
        }
        Matcher g = GOAL.matcher(text);
        if (g.find()) {
            int n = Integer.parseInt(java.text.Normalizer.normalize(g.group(1), java.text.Normalizer.Form.NFKC));
            goalMinutes = Math.max(5, Math.min(600, g.group(2).equals("時間") ? n * 60 : n));
            goalCategory = g.group(4).equals("読書") ? Category.READING : Category.STUDY;
            goalDay = d;
        }
    }

    void round(String app, boolean won, long at) {
        String d = day(at);
        (won ? roundsWon : roundsLost).merge(d, 1, Integer::sum);
        losses = won ? 0 : Math.min(20, losses + 1);
    }

    // ------------------------------------------------------------------ decision

    /**
     * busy: the user is talking, the chat is open, an operation runs or a line of dialogue plays. A due
     * nudge is then postponed, not lost. Returns at most one nudge.
     */
    Nudge check(long now, Settings settings, boolean busy) {
        if (settings.maxSeverity() == 0 || busy) return null;
        String today = day(now);
        Use current = recent.peekLast();
        boolean inUse = current != null && now - current.end < 2 * 60000L && screenOffAt <= current.end;
        Nudge praise = praise(now, today, current, inUse);
        if (praise != null) return praise;
        if (!inUse || snoozeDay.equals(today)) return null;
        if (graceUntil != Long.MIN_VALUE && now < graceUntil) return null;
        if (graceUntil != Long.MIN_VALUE && !graceOver) { graceOver = true; lastNudge.clear(); lastCautionAt = Long.MIN_VALUE; }
        if (nudgesToday.getOrDefault(today, 0) >= settings.dailyCap()) return null;
        List<Nudge> due = new ArrayList<>();
        long session = sessionMinutes(current, now);
        long sinceBreak = minutesSinceBreak(now);
        int bed = settings.bedHour() * 60 + (holidayDay.equals(today) ? 60 : 0);
        int minuteOfNight = nightMinute(now);
        boolean exam = examDay.equals(today);
        Integer usual = usualLateMinute(today);
        if (minuteOfNight >= bed && minuteOfNight < bed + 6 * 60 && minuteOfNight < 30 * 60)
            due.add(new Nudge("late_night", 1, current.category, minuteOfNight - bed,
                    exam && current.category.effort() ? "exam" : usual != null && minuteOfNight > usual + 30 ? "later_than_usual" : ""));
        if (current.category == Category.VIDEO && session >= 90) due.add(new Nudge("long_video", 1, current.category, session, ""));
        if (current.category == Category.GAME && losses >= 3 && session >= 60) due.add(new Nudge("losing_streak", 1, current.category, session, losses + "連敗"));
        else if (current.category == Category.GAME && session >= 90) due.add(new Nudge("long_game", 1, current.category, session, ""));
        if (current.category == Category.SOCIAL && session >= 60) due.add(new Nudge("long_social", 1, current.category, session, ""));
        if (current.category.leisure() && lastStudyAt != Long.MIN_VALUE && current.start - lastStudyAt < 20 * 60000L
                && current.start >= lastStudyAt && session >= 10 && session <= 60)
            due.add(new Nudge("derail", 1, current.category, session, ""));
        if (sinceBreak >= 120) due.add(new Nudge("no_break", 1, current.category, sinceBreak, ""));
        for (Nudge n : due) {
            long last = lastNudge.getOrDefault(n.kind, Long.MIN_VALUE);
            if (last != Long.MIN_VALUE && now - last < settings.cooldown()) continue;
            if (lastCautionAt != Long.MIN_VALUE && now - lastCautionAt < 10 * 60000L) return null;
            String key = n.kind + "@" + today;
            int r = repeats.getOrDefault(key, 0);
            int severity = Math.min(settings.maxSeverity(), 1 + r);
            if ("exam".equals(n.detail)) severity = 1; // studying late before an exam: support, do not scold
            String detail = n.detail;
            if (graceOver && graceUntil != Long.MIN_VALUE) {
                if (now - graceUntil < 30 * 60000L && detail.isEmpty()) detail = "grace_over";
                graceUntil = Long.MIN_VALUE;
            }
            repeats.put(key, r + 1);
            lastNudge.put(n.kind, now);
            lastCautionAt = now;
            lastCautionKind = n.kind;
            nudgesToday.merge(today, 1, Integer::sum);
            return new Nudge(n.kind, severity, n.category, n.minutes, detail);
        }
        return null;
    }

    /** Median latest-use minute of up to 7 earlier nights with use after 20:00; null with fewer than 3. */
    Integer usualLateMinute(String today) {
        List<Integer> v = new ArrayList<>();
        List<String> keys = new ArrayList<>(lateMinute.keySet());
        for (int i = keys.size() - 1; i >= 0 && v.size() < 7; i--) if (keys.get(i).compareTo(today) < 0) v.add(lateMinute.get(keys.get(i)));
        if (v.size() < 3) return null;
        v.sort(null);
        return v.get(v.size() / 2);
    }

    /** The night ended at least 30 minutes earlier than usual (for the diary and praise the next day). */
    boolean earlierThanUsual(String day) {
        Integer usual = usualLateMinute(day), last = lateMinute.get(day);
        return usual != null && last != null && last <= usual - 30;
    }

    private Nudge praise(long now, String today, Use current, boolean inUse) {
        // The user stopped leisure within 15 minutes of a caution: acknowledge it once.
        if (lastCautionAt != Long.MIN_VALUE && now - lastCautionAt < 15 * 60000L && !lastCautionKind.isEmpty()
                && (!inUse || current != null && !current.category.leisure() && current.start > lastCautionAt)) {
            String kind = lastCautionKind;
            lastCautionKind = "";
            if (!inUse && screenOffAt > lastCautionAt) return new Nudge("praise_break", 1, Category.UNKNOWN, 0, kind);
            if (current != null && current.category.effort()) return new Nudge("praise_comply", 1, current.category, 0, kind);
        }
        if (inUse && current.category.effort()) {
            long session = sessionMinutes(current, now);
            String key = today + "/" + current.start / 60000;
            if (session >= 45 && !praisedStudyAt.equals(key)) { praisedStudyAt = key; return new Nudge("praise_study", 1, current.category, session, ""); }
        }
        if (goalDay.equals(today) && !goalDoneDay.equals(today) && goalMinutes > 0) {
            long done = total(today, goalCategory) / 60000;
            if (done >= goalMinutes) { goalDoneDay = today; return new Nudge("praise_goal", 1, goalCategory, done, goalMinutes + "分"); }
        }
        return null;
    }

    private long sessionMinutes(Use current, long now) {
        if (current == null) return 0;
        long start = current.start;
        Use next = null;
        for (var it = recent.descendingIterator(); it.hasNext(); ) {
            Use u = it.next();
            if (next != null && (u.category != current.category || next.start - u.end >= GAP)) break;
            start = u.start;
            next = u;
        }
        if (screenOffAt != Long.MIN_VALUE && screenOffAt > start && screenOnAt - screenOffAt >= BREAK) start = Math.max(start, screenOnAt);
        return Math.max(0, Math.min(now, current.end) - start) / 60000;
    }

    private long minutesSinceBreak(long now) {
        long start = Long.MIN_VALUE;
        Use later = null;
        for (var it = recent.descendingIterator(); it.hasNext(); ) {
            Use u = it.next();
            if (later != null && later.start - u.end >= BREAK) break;
            start = u.start;
            later = u;
        }
        if (start == Long.MIN_VALUE) return 0;
        if (screenOffAt != Long.MIN_VALUE && screenOnAt > screenOffAt && screenOnAt - screenOffAt >= BREAK) start = Math.max(start, screenOnAt);
        return Math.max(0, now - start) / 60000;
    }

    /** Minutes since 4 am of the night's day, so 1 am is 25 * 60 − 4 * 60 … expressed on a 4–28 h clock. */
    private int nightMinute(long at) {
        LocalDateTime t = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), zone);
        int m = t.getHour() * 60 + t.getMinute();
        return m < 4 * 60 ? m + 24 * 60 : m;
    }

    String day(long at) {
        LocalDateTime t = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), zone).minusHours(4);
        return t.toLocalDate().toString();
    }

    private long nextBoundary(long at) {
        LocalDateTime t = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), zone).minusHours(4);
        return t.toLocalDate().plusDays(1).atTime(4, 0).atZone(zone).toInstant().toEpochMilli();
    }

    // ------------------------------------------------------------------ data for the diary and UI

    long total(String day, Category c) {
        EnumMap<Category, Long> m = days.get(day);
        return m == null ? 0 : m.getOrDefault(c, 0L);
    }

    /** Per-category minutes of a local day (4 am to 4 am), in descending order. */
    Map<Category, Long> minutes(String day) {
        Map<Category, Long> out = new LinkedHashMap<>();
        EnumMap<Category, Long> m = days.get(day);
        if (m == null) return out;
        m.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue(), a.getValue()))
                .forEach(e -> { if (e.getValue() >= 60000) out.put(e.getKey(), e.getValue() / 60000); });
        return out;
    }

    int[] rounds(String day) { return new int[]{roundsWon.getOrDefault(day, 0), roundsLost.getOrDefault(day, 0)}; }
    int goal(String day) { return goalDay.equals(day) ? goalMinutes : 0; }
    boolean goalReached(String day) { return goalDoneDay.equals(day); }
    boolean snoozed(String day) { return snoozeDay.equals(day); }
    int nudges(String day) { return nudgesToday.getOrDefault(day, 0); }
    /** The same effect as saying "今日はもう注意しないで" (a UI button). */
    void snooze(long at) { snoozeDay = day(at); }

    String summary(long now) {
        String d = day(now);
        StringBuilder b = new StringBuilder("生活 " + d + ":");
        minutes(d).forEach((c, m) -> b.append(' ').append(c.label).append(m).append("分"));
        return b.append(" / 声かけ ").append(nudgesToday.getOrDefault(d, 0)).append("回").append(snoozed(d) ? "（今日は不要と言われた）" : "").toString();
    }

    void clear() {
        recent.clear(); days.clear(); lastNudge.clear(); repeats.clear(); nudgesToday.clear(); roundsWon.clear(); roundsLost.clear();
        snoozeDay = holidayDay = examDay = goalDay = goalDoneDay = praisedStudyAt = "";
        goalMinutes = 0; losses = 0; lastCautionKind = ""; lateMinute.clear(); graceUntil = Long.MIN_VALUE; graceOver = false;
        lastStudyAt = lastCautionAt = screenOffAt = screenOnAt = Long.MIN_VALUE;
    }

    /** Daily totals and preferences only; recent app intervals stay in memory. */
    String toJson() {
        try {
            JSONObject d = new JSONObject();
            days.forEach((k, m) -> { JSONObject x = new JSONObject(); m.forEach((c, v) -> { try { x.put(c.name(), v); } catch (org.json.JSONException ignored) { } });
                try { d.put(k, x); } catch (org.json.JSONException ignored) { } });
            JSONObject o = new JSONObject().put("v", 1).put("days", d).put("snooze", snoozeDay).put("holiday", holidayDay).put("exam", examDay)
                    .put("goalDay", goalDay).put("goal", goalMinutes).put("goalCat", goalCategory.name()).put("goalDone", goalDoneDay)
                    .put("won", new JSONObject(roundsWon)).put("lost", new JSONObject(roundsLost)).put("today", new JSONObject(nudgesToday)).put("late", new JSONObject(lateMinute));
            return o.toString();
        } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    static LifeSupport fromJson(String raw, ZoneId zone) {
        LifeSupport s = new LifeSupport(zone);
        if (raw == null || raw.isBlank()) return s;
        try {
            JSONObject o = new JSONObject(raw);
            JSONObject d = o.optJSONObject("days");
            if (d != null) for (var it = d.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject x = d.getJSONObject(k);
                EnumMap<Category, Long> m = new EnumMap<>(Category.class);
                for (var jt = x.keys(); jt.hasNext(); ) { String c = jt.next(); try { m.put(Category.valueOf(c), x.getLong(c)); } catch (IllegalArgumentException ignored) { } }
                s.days.put(k, m);
            }
            s.snoozeDay = o.optString("snooze"); s.holidayDay = o.optString("holiday"); s.examDay = o.optString("exam");
            s.goalDay = o.optString("goalDay"); s.goalMinutes = o.optInt("goal"); s.goalDoneDay = o.optString("goalDone");
            try { s.goalCategory = Category.valueOf(o.optString("goalCat", "STUDY")); } catch (IllegalArgumentException ignored) { }
            for (String[] pair : new String[][]{{"won", ""}, {"lost", ""}, {"today", ""}, {"late", ""}}) {
                JSONObject x = o.optJSONObject(pair[0]);
                Map<String, Integer> target = pair[0].equals("won") ? s.roundsWon : pair[0].equals("lost") ? s.roundsLost
                        : pair[0].equals("late") ? s.lateMinute : s.nudgesToday;
                if (x != null) for (var it = x.keys(); it.hasNext(); ) { String k = it.next(); target.put(k, x.getInt(k)); }
            }
        } catch (Exception broken) { return new LifeSupport(zone); }
        return s;
    }

    static String minutesText(Map<Category, Long> m) {
        List<String> parts = new ArrayList<>();
        m.forEach((c, v) -> parts.add(c.label + (v >= 60 ? String.format(Locale.ROOT, "%d時間%s", v / 60, v % 60 == 0 ? "" : v % 60 + "分") : v + "分")));
        return String.join("、", parts);
    }
}
