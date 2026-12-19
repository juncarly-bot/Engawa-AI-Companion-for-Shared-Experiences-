package dev.muse.plus;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * In-memory record of what the companion used for each decision: events, situation, mood, gate scores,
 * the model's structured answer, the final action and costs. It never stores screen text, images,
 * audio, API keys or model reasoning, and long digit runs or e-mail addresses are masked.
 */
final class DecisionTrace {
    record Entry(long wallTime, String app, String events, String situation, String mood, String gate,
                 String model, String result, String memories, int tokens, long latencyMs, String error, int repeats) {}

    private static final int CAPACITY = 60;
    private final ArrayDeque<Entry> entries = new ArrayDeque<>();

    static String redact(String value) {
        if (value == null) return "";
        String masked = Rules.redact(value);
        // Keep the historical compact masking symbol for long digit runs that are not PII on their own
        // (9+ digits used to be shown as [数字] in the diagnostic buffer).
        masked = java.util.regex.Pattern.compile("[0-9]{9,}").matcher(masked).replaceAll("[数字]");
        return masked.length() > 600 ? masked.substring(0, 600) + "…" : masked;
    }

    synchronized void add(Entry raw) {
        Entry entry = new Entry(raw.wallTime(), redact(raw.app()), redact(raw.events()), redact(raw.situation()),
                redact(raw.mood()), redact(raw.gate()), redact(raw.model()), redact(raw.result()), redact(raw.memories()),
                raw.tokens(), raw.latencyMs(), redact(raw.error()), 1);
        Entry last = entries.peekLast();
        // Collapse identical quiet ticks so that a static screen does not flood the buffer.
        if (last != null && last.model().isEmpty() && entry.model().isEmpty() && last.app().equals(entry.app())
                && last.gate().equals(entry.gate()) && last.result().equals(entry.result())) {
            entries.removeLast();
            entry = new Entry(entry.wallTime(), entry.app(), entry.events(), entry.situation(), entry.mood(), entry.gate(),
                    entry.model(), entry.result(), entry.memories(), entry.tokens(), entry.latencyMs(), entry.error(), last.repeats() + 1);
        }
        entries.addLast(entry);
        while (entries.size() > CAPACITY) entries.removeFirst();
    }

    synchronized List<Entry> latest(int limit) {
        List<Entry> out = new ArrayList<>(entries);
        java.util.Collections.reverse(out);
        return out.subList(0, Math.min(limit, out.size()));
    }

    synchronized int size() { return entries.size(); }
    synchronized void clear() { entries.clear(); }

    static String render(Entry e) {
        StringBuilder out = new StringBuilder(new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date(e.wallTime())));
        if (e.repeats() > 1) out.append(" ×").append(e.repeats());
        out.append("  ").append(e.app().isEmpty() ? "-" : e.app())
                .append("\n結果: ").append(e.result())
                .append("\n判定: ").append(e.gate());
        if (!e.events().isEmpty()) out.append("\n出来事: ").append(e.events());
        if (!e.situation().isEmpty()) out.append("\n状況: ").append(e.situation());
        if (!e.mood().isEmpty()) out.append("\n感情: ").append(e.mood());
        if (!e.model().isEmpty()) out.append("\nAI 提案: ").append(e.model());
        if (!e.memories().isEmpty()) out.append("\n参照記憶: ").append(e.memories());
        if (e.tokens() > 0 || e.latencyMs() > 0) out.append("\n推定トークン ").append(e.tokens()).append(" / 処理 ").append(e.latencyMs()).append(" ms");
        if (!e.error().isEmpty()) out.append("\nエラー: ").append(e.error());
        return out.toString();
    }
}
