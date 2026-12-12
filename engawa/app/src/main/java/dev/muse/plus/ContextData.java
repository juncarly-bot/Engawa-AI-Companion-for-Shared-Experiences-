package dev.muse.plus;

import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

final class ContextData {
    static String recent(Store store) {
        List<JSONObject> rows = store.rows("chat", 6);
        Collections.reverse(rows);
        StringBuilder result = new StringBuilder();
        for (JSONObject row : rows) {
            String text = row.optString("body");
            result.append(row.optString("source").startsWith("user:") ? "ユーザー: " : "AI: ")
                    .append(text, 0, Math.min(500, text.length())).append('\n');
        }
        return result.toString();
    }
    static String memories(Store store, String query) { return memories(store.related(query)); }

    /** AI-inferred entries are labelled as guesses so the model does not restate them as facts. */
    static String memories(List<JSONObject> rows) {
        StringBuilder result = new StringBuilder();
        for (JSONObject row : rows) {
            String text = row.optString("body");
            result.append('#').append(row.optLong("id")).append(' ').append(row.optString("kind"))
                    .append(" / ").append(MemoryRank.label(row.optString("kind"), row.optString("source"), row.optInt("confidence", 100)))
                    .append(" / ").append(row.optString("source")).append(": ")
                    .append(text, 0, Math.min(450, text.length())).append('\n');
        }
        return result.toString();
    }
}
