package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Read-only state and event stream for Astra's UI (Phase 5). It contains no screen text, no transcript and no key:
 * only recognition/mode labels, mood label and intensity, body/speech/thought/silence states, API usage summary and a
 * short memory-update line. Main thread updates; any thread may read the immutable snapshot.
 *
 * The ring keeps the last 32 events so a UI that resumes can ask for what it missed by sequence number.
 */
final class PerceptionFeed {
    static final int MAX_EVENTS = 32;

    record Event(long seq, long at, String type, String detail) {}

    record View(String recognition, String observationMode, String emotion, double emotionIntensity,
                double emotionConfidence, String bodyRequest, String speechState, String thoughtState,
                String silenceState, String apiState, String memoryUpdate, boolean abstaining, String eventType,
                double confidence, long updated, long seq) {
        static final View IDLE = new View("停止", "通常観察", "neutral", 0, 0, "", "待機", "待機", "沈黙", "", "", false, "", 0, 0, 0);
    }

    private static final ArrayDeque<Event> events = new ArrayDeque<>();
    private static volatile View latest = View.IDLE;
    private static long seq;

    static View latest() { return latest; }
    static synchronized void update(View view) { if (view != null) latest = view; }

    static synchronized Event publish(long at, String type, String detail) {
        seq++;
        Event event = new Event(seq, at, type == null ? "" : type, detail == null ? "" : PerceptionPacket.head(detail, 120));
        events.addLast(event);
        while (events.size() > MAX_EVENTS) events.removeFirst();
        return event;
    }

    /** Events with a sequence number greater than {@code after}, oldest first. */
    static synchronized List<Event> since(long after) {
        List<Event> out = new ArrayList<>();
        for (Event e : events) if (e.seq() > after) out.add(e);
        return List.copyOf(out);
    }

    static synchronized long sequence() { return seq; }

    static synchronized void clear() {
        events.clear();
        seq = 0;
        latest = View.IDLE;
    }
}
