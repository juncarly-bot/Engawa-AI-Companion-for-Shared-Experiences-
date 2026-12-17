package dev.muse.plus;

import android.content.Context;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Data interface for the UI (Astra): life state, diary, predictions and the day's life-support totals.
 * Plain records of strings and numbers, so screens do not depend on the engines. Works whether or not the
 * floating overlay runs: it reads the overlay's live objects when present, otherwise the saved state.
 * Call from the main thread; each call is a few SQLite reads. Nothing here calls a model or the network.
 *
 * Proposed in ASTRA_INTERFACE.md; names may change until Astra agrees.
 */
final class CompanionData {
    private CompanionData() {}

    // ------------------------------------------------------------------ life (縁側 and overlay)

    /** Current shared life state. The 縁側 calls {@link #tickHome} each frame instead while it is visible. */
    static LifeHost.LifeView life(Context context) { return LifeHost.view(context); }

    /** Advances the shared life from the 縁側 when the overlay is not running; returns the state to draw. */
    static LifeHost.LifeView tickHome(Context context) { return LifeHost.tickHome(context); }

    /** The 縁側 went to the background. */
    static void pauseHome(Context context) { LifeHost.pauseHome(context); }

    // ------------------------------------------------------------------ diary

    /** sources: "work:<key>", "entry:<id>", "pred:<id>", "life" — where each sentence came from. */
    record DiaryDay(String date, String body, boolean edited, String writtenBy, long written, List<String> sources) {}

    static List<DiaryDay> diaryDays(Context context, int limit) {
        List<DiaryDay> out = new ArrayList<>();
        for (Diary.Entry e : book(context).days(Math.max(1, Math.min(400, limit)))) out.add(day(e));
        return out;
    }

    static DiaryDay diary(Context context, String date) { Diary.Entry e = book(context).get(date); return e == null ? null : day(e); }

    static List<DiaryDay> searchDiary(Context context, String query, int limit) {
        List<DiaryDay> out = new ArrayList<>();
        if (query == null || query.isBlank()) return out;
        for (Diary.Entry e : book(context).search(query.strip(), Math.max(1, Math.min(100, limit)))) out.add(day(e));
        return out;
    }

    /** A user correction (1–4000 characters); never overwritten by a later regeneration. */
    static boolean editDiary(Context context, String date, String body) { return book(context).edit(date, body); }

    static void deleteDiary(Context context, String date) { book(context).delete(date); }

    /** Writes today's diary so far from records only; null if nothing was recorded today. */
    static DiaryDay writeToday(Context context) {
        MuseOverlay overlay = MuseOverlay.active;
        if (overlay != null) { Diary.Entry e = overlay.writeTodayDiary(); return e == null ? null : day(e); }
        Store store = Store.get(context);
        LifeSupport life = wellbeing(store);
        long now = System.currentTimeMillis();
        ZoneId zone = ZoneId.systemDefault();
        String today = life.day(now);
        long from = LocalDate.parse(today).atTime(4, 0).atZone(zone).toInstant().toEpochMilli();
        NarrativeMemory memory = store.flag("narrativeMemory") ? new NarrativeMemory(store.narrative()) : null;
        Diary.Entry e = Diary.write(book(context), store, memory, life, today, from, now + 1, now);
        return e == null ? null : day(e);
    }

    private static DiaryDay day(Diary.Entry e) {
        List<String> sources = new ArrayList<>();
        for (Diary.Item it : e.items()) if (!sources.contains(it.ref())) sources.add(it.ref());
        return new DiaryDay(e.date(), e.body(), e.edited(), e.by(), e.written(), sources);
    }

    private static Diary.Book book(Context context) {
        MuseOverlay overlay = MuseOverlay.active;
        return overlay != null && overlay.diaryBook() != null ? overlay.diaryBook() : new Diary.Book(Store.get(context).narrative());
    }

    // ------------------------------------------------------------------ predictions

    /**
     * status: open, hit, miss, partial, undecidable, revised. position: story position text ("第2話 12:40")
     * or "". revises / revisedBy: ids linking a change of mind (0 = none); the old record is unchanged.
     * rule: how the result was decided ("同じ出来事", "反対の出来事", "起きなかったと明示", "別の人物が同じことをした",
     * "相手が違う", "相手側が勝った", "モデルの判定と画面が一致", "画面の文によりモデルの判定を訂正", "語の一致"), "" while open.
     */
    record PredictionView(long id, String work, String subject, String expect, String basis, int confidence, String status,
                          String statusLabel, String position, long made, long settled, String evidence, long revises, long revisedBy,
                          String rule) {}

    /** Newest first; {@code work} is a work title or null for all (games without a work use their app). */
    static List<PredictionView> predictions(Context context, String work, int limit) {
        List<PredictionView> out = new ArrayList<>();
        NarrativeMemory m = memory(context);
        if (m == null) return out;
        String key = work == null ? null : StoryGraph.normalize(work);
        List<Predictions.Prediction> all = m.predictions().all();
        for (int i = all.size() - 1; i >= 0 && out.size() < Math.max(1, limit); i--) {
            var p = all.get(i);
            if (p.disabled || key != null && !p.scope.equals(key)) continue;
            out.add(view(p));
        }
        return out;
    }

    /** The chain of revisions that led to {@code id}, oldest first. */
    static List<PredictionView> predictionHistory(Context context, long id) {
        List<PredictionView> out = new ArrayList<>();
        NarrativeMemory m = memory(context);
        if (m == null) return out;
        for (var p : m.predictions().history(id)) out.add(view(p));
        // Later revisions of the same chain, so the screen can show the whole story of the guess.
        var last = m.predictions().find(id);
        while (last != null && last.revisedBy > 0 && (last = m.predictions().find(last.revisedBy)) != null) out.add(view(last));
        return out;
    }

    private static PredictionView view(Predictions.Prediction p) {
        return new PredictionView(p.id, p.title.isEmpty() ? p.scope.replaceFirst("^app:", "") : p.title, p.subject, p.expect, p.basis,
                p.confidence, p.status.name().toLowerCase(java.util.Locale.ROOT), p.status.label(), p.pos >= 0 ? StoryGraph.describe(p.pos) : "",
                p.made, p.resolvedWall, p.evidence, p.revises, p.revisedBy, p.rule);
    }

    private static NarrativeMemory memory(Context context) {
        MuseOverlay overlay = MuseOverlay.active;
        if (overlay != null && overlay.narrative() != null) return overlay.narrative();
        Store store = Store.get(context);
        return store.flag("narrativeMemory") ? new NarrativeMemory(store.narrative()) : null;
    }

    // ------------------------------------------------------------------ life support

    /** minutes: category label → minutes (動画, ゲーム, SNS, 音楽, 読書, 勉強, その他, 不明). */
    record DaySummary(String day, Map<String, Long> minutes, int won, int lost, int goalMinutes, boolean goalReached,
                      int nudges, boolean snoozed, boolean earlierThanUsual, int level, int bedHour, boolean usageAccess) {}

    /** {@code day}: "YYYY-MM-DD" (local day from 4 am) or null for today. */
    static DaySummary day(Context context, String day) {
        Store store = Store.get(context);
        LifeSupport life = wellbeing(store);
        String d = day == null ? life.day(System.currentTimeMillis()) : day;
        Map<String, Long> minutes = new LinkedHashMap<>();
        life.minutes(d).forEach((c, v) -> minutes.put(c.label, v));
        int[] r = life.rounds(d);
        return new DaySummary(d, minutes, r[0], r[1], life.goal(d), life.goalReached(d), life.nudges(d), life.snoozed(d),
                life.earlierThanUsual(d), store.number("lifeSupport", 0), store.number("bedHour", 24), UsageReader.granted(context));
    }

    /** "今日は声かけ不要" from the UI; the same as saying it. */
    static void snoozeToday(Context context) {
        Store store = Store.get(context);
        LifeSupport life = wellbeing(store);
        life.snooze(System.currentTimeMillis());
        store.prefs.edit().putString("wellbeing", life.toJson()).apply();
    }

    private static LifeSupport wellbeing(Store store) {
        MuseOverlay overlay = MuseOverlay.active;
        if (overlay != null && overlay.wellbeing() != null) return overlay.wellbeing();
        return LifeSupport.fromJson(store.text("wellbeing", ""), ZoneId.systemDefault());
    }

    // ------------------------------------------------------------------ perception (Phase 5, Astra)

    /**
     * Recognition state, observation mode, mood and its intensity, body reaction request, speech/thought/silence
     * state, API usage summary and the last shared-memory update. Never contains screen text or transcript.
     */
    static PerceptionFeed.View perception(Context context) {
        MuseOverlay overlay = MuseOverlay.active;
        return overlay != null ? overlay.perceptionView() : PerceptionFeed.latest();
    }

    /** Perception events (packet summaries, decisions, memory updates) after {@code sinceSeq}; no text content. */
    static List<PerceptionFeed.Event> perceptionEvents(Context context, long sinceSeq) {
        return PerceptionFeed.since(sinceSeq);
    }
}
