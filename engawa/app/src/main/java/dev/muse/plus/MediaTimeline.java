package dev.muse.plus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Adapted from xiaokeai companion/backend/app/modules/glance/media_timeline.py,
 * commit 59a9a5f87a228f58aab27ee3eb81436def724f3a.
 * Copyright 2026 xiaoke.ai contributors; Apache-2.0; see assets/notices/xiaokeai-NOTICE.txt.
 * Mobile changes: bounded screen text and visual-change markers, with no audio inference.
 */
final class MediaTimeline {
    private static final long WINDOW_MS = 600000;
    private static final int CAPACITY = 8, MAX_CONTEXT = 1600;
    private record Moment(long capturedAt, String text, long hash, boolean visualChange) {}
    private final ArrayList<Moment> moments = new ArrayList<>();
    private String source = "";
    private long epoch, cutAt;

    synchronized void reset() { source = ""; epoch++; moments.clear(); cutAt = 0; }
    synchronized long bind(String next) {
        if (!next.equals(source)) { source = next; epoch++; moments.clear(); cutAt = 0; }
        return epoch;
    }
    synchronized boolean current(long expected, long at) { return expected == epoch && at >= cutAt; }
    synchronized void cut(long at) { moments.clear(); cutAt = at; }
    synchronized void add(long expected, long capturedAt, String raw, long hash, long now) {
        prune(now);
        if (expected != epoch || source.isBlank() || capturedAt < cutAt || capturedAt < now - WINDOW_MS || capturedAt > now + 1000) return;
        String value = raw.replaceAll("\\s+", " ").strip();
        int n = Math.min(400, value.codePointCount(0, value.length()));
        value = value.substring(0, value.offsetByCodePoints(0, n));
        Moment previous = null;
        for (Moment moment : moments) {
            if (moment.capturedAt() == capturedAt) return;
            if (moment.capturedAt() < capturedAt) previous = moment;
        }
        boolean changed = previous != null && Long.bitCount(previous.hash() ^ hash) >= 12;
        if (!changed && previous != null && previous.text().equals(value)) return;
        moments.add(new Moment(capturedAt, value, hash, changed));
        moments.sort(Comparator.comparingLong(Moment::capturedAt));
        while (moments.size() > CAPACITY) moments.remove(0);
    }
    private void prune(long now) { moments.removeIf(m -> m.capturedAt() < now - WINDOW_MS || m.capturedAt() > now + 1000); }
    synchronized String context(long now, long before) {
        prune(now);
        if (moments.isEmpty()) return "";
        String header = "直近の画面記録（取得順。画像差分から出来事の意味を推測しない。未取得の音声や展開にも言及しない）:";
        List<String> chosen = new ArrayList<>();
        int budget = MAX_CONTEXT - header.length();
        for (int i = moments.size() - 1; i >= 0; i--) {
            Moment moment = moments.get(i);
            if (moment.capturedAt() >= before || moment.text().isEmpty() && !moment.visualChange()) continue;
            String visual = moment.visualChange() ? "画面の見た目が変化" : "";
            String content = moment.text().isEmpty() ? visual : (visual.isEmpty() ? "" : visual + " / ") + "画面文字: " + moment.text();
            String line = String.format(Locale.ROOT, "%d秒前 / %s", Math.max(0, (now - moment.capturedAt()) / 1000), content);
            if (line.length() + 1 <= budget) { chosen.add(0, line); budget -= line.length() + 1; }
        }
        return chosen.isEmpty() ? "" : header + "\n" + String.join("\n", chosen);
    }
}
