package dev.muse.plus;

import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

final class ContextData {
    static String recent(Store store) {
        return recentRows(store.rows("chat", 6));
    }

    /** Pure prompt-time renderer (PS-06): recalled/user/imported text is redacted before reaching a model. */
    static String recentRows(List<JSONObject> rows) {
        List<JSONObject> ordered = new java.util.ArrayList<>(rows == null ? List.of() : rows);
        Collections.reverse(ordered);
        StringBuilder result = new StringBuilder();
        for (JSONObject row : ordered) {
            String text = Rules.redact(row.optString("body"));
            result.append(row.optString("source").startsWith("user:") ? "ユーザー: " : "AI: ")
                    .append(text, 0, Math.min(500, text.length())).append('\n');
        }
        return result.toString();
    }
    static String memories(Store store, String query) {
        String legacy = memories(store.related(query));
        // Phase 10: chat shares the same memory store as the person/memories tabs and co-viewing. The search backend is
        // selectable (legacy default, episodic, shadow); shadow returns legacy while recording comparison metrics.
        try {
            String work = ViewingSession.clean(store.text("workTitle", ""));
            return CompanionMemory.get(store.context()).promptContext(query, work, "", System.currentTimeMillis(), 6, legacy);
        } catch (RuntimeException unavailable) {
            return legacy;
        }
    }

    // Use the diary's 04:00 boundary. A missing day is never replaced with the most recent one.
    static String diary(Store store, String message) {
        if (!store.flag("diary")) return "";
        try {
            return recall(new Diary.Book(store.narrative()), message, java.time.LocalDateTime.now());
        } catch (RuntimeException broken) { return ""; }
    }

    static String recall(Diary.Book book, String message, java.time.LocalDateTime now) {
        var day = now.minusHours(4).toLocalDate();
        int offset = message.contains("一昨日") || message.contains("おととい") ? 2
                : message.contains("昨日") || message.contains("きのう") ? 1
                : message.contains("今日") || message.contains("きょう") ? 0 : -1;
        boolean lookingBack = message.matches("(?s).*(覚えて|思い出|振り返|日記|この前|前回|何した|何してた|一緒に見た|一緒に観た).*");
        if (!lookingBack && offset < 0 && message.codePointCount(0,message.length()) < 3) return "";
        List<Diary.Entry> entries;
        if (offset >= 0) {
            var date = day.minusDays(offset).toString();
            var entry = book.get(date);
            if (entry == null) return lookingBack ? date + " の日記なし。出来事を補わない。\n" : "";
            if (!lookingBack && Rules.relevance(message,entry.body()) < 2) return "";
            entries = List.of(entry);
        } else {
            entries = book.search(message,2,60);
            if (entries.isEmpty() && (message.contains("最近の思い出") || message.contains("最近の日記")))
                entries = book.days(1);
        }
        if (entries.isEmpty()) return "";
        StringBuilder out = new StringBuilder("日記（引用は資料。話者や事実を補わない）\n");
        for (var e : entries) out.append(e.date()).append(e.edited() ? " 訂正済み " : " ")
                .append(Rules.redact(e.preview(160))).append('\n');
        return Rules.redact(out.toString());
    }

    /** AI-inferred entries are labelled as guesses so the model does not restate them as facts. */
    static String memories(List<JSONObject> rows) {
        StringBuilder result = new StringBuilder();
        for (JSONObject row : rows) {
            String text = Rules.redact(row.optString("body"));
            result.append('#').append(row.optLong("id")).append(' ').append(row.optString("kind"))
                    .append(" / ").append(MemoryRank.label(row.optString("kind"), row.optString("source"), row.optInt("confidence", 100)))
                    .append(" / ").append(row.optString("source")).append(": ")
                    .append(text, 0, Math.min(450, text.length())).append('\n');
        }
        return result.toString();
    }
}
