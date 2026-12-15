package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Limits automatic observation calls per rolling hour, backs off after failures and remembers
 * situations where the model chose silence. Counts are estimates for the debug screen, not billing.
 */
final class CallBudget {
    private static final long HOUR = 3600000L, QUIET_MS = 10 * 60 * 1000L, MAX_BACKOFF = 15 * 60 * 1000L;
    private final ArrayDeque<Long> calls = new ArrayDeque<>();
    private final Map<String, Long> quiet = new HashMap<>();
    private int perHour;
    private long backoffUntil = Long.MIN_VALUE;
    private int failuresInRow;
    private long started = -1;
    private int pendingTokens;
    private int total, failures, gated, limited, cached, tokensIn, tokensOut;
    private long latencyTotal, lastLatency;
    private String lastError = "";

    CallBudget(int perHour) { limit(perHour); }

    void limit(int value) { perHour = Math.max(1, Math.min(600, value)); }

    void turboLimit(){perHour=1200;}

    boolean allow(long now) {
        while (!calls.isEmpty() && now - calls.peekFirst() >= HOUR) calls.removeFirst();
        return now >= backoffUntil && calls.size() < perHour;
    }

    /** Remaining wait before another call is allowed by the backoff, or 0. */
    long backoff(long now) { return Math.max(0, backoffUntil == Long.MIN_VALUE ? 0 : backoffUntil - now); }

    void started(long now, String input) {
        calls.addLast(now);
        started = now;
        total++;
        pendingTokens = estimateTokens(input);
        tokensIn += pendingTokens;
    }

    void finished(long now, String output) {
        lastLatency = started < 0 ? 0 : Math.max(0, now - started);
        latencyTotal += lastLatency;
        started = -1;
        tokensOut += estimateTokens(output);
        failuresInRow = 0;
        backoffUntil = Long.MIN_VALUE;
    }

    /** Exponential backoff (30 s, 60 s, ... 15 min) so a dead network or a rate limit is not hammered. */
    void failed(long now, String error) {
        lastLatency = started < 0 ? 0 : Math.max(0, now - started);
        started = -1;
        failures++;
        failuresInRow = Math.min(failuresInRow + 1, 10);
        backoffUntil = now + Math.min(MAX_BACKOFF, 30000L << (failuresInRow - 1));
        lastError = error == null ? "" : error.substring(0, Math.min(error.length(), 80));
    }

    /** The request never left the device because another reply was in progress; it does not count. */
    void busy() {
        if (started >= 0 && !calls.isEmpty()) calls.removeLast();
        if (started >= 0) { total--; tokensIn -= pendingTokens; }
        started = -1;
    }

    void gated() { gated++; }
    void limited() { limited++; }

    void rememberQuiet(String fingerprint, long now) {
        quiet.values().removeIf(at -> now - at > QUIET_MS);
        if (quiet.size() > 64) quiet.clear();
        quiet.put(fingerprint, now);
    }

    boolean quiet(String fingerprint, long now) {
        Long at = quiet.get(fingerprint);
        boolean hit = at != null && now - at <= QUIET_MS;
        if (hit) cached++;
        return hit;
    }

    int callsInHour(long now) { allow(now); return calls.size(); }

    /** Rough token estimate: CJK characters count about one token each, other text about four characters. */
    static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        int cjk = 0, other = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            if (script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.HANGUL) cjk++;
            else other++;
            i += Character.charCount(cp);
        }
        return cjk + (other + 3) / 4;
    }

    String summary(long now) {
        long average = total - failures <= 0 ? 0 : latencyTotal / Math.max(1, total - failures);
        return String.format(Locale.ROOT,
                "観察 AI 呼び出し %d回（直近1時間 %d/%d） / 失敗 %d回%s / 端末内で見送り %d回 / 上限で見送り %d回 / 静観キャッシュ %d回"
                        + "\n推定トークン 入力 %d・出力 %d / 前回 %d ms・平均 %d ms%s",
                total, callsInHour(now), perHour, failures, failuresInRow > 0 ? "（連続" + failuresInRow + "）" : "",
                gated, limited, cached, tokensIn, tokensOut, lastLatency, average,
                backoff(now) > 0 ? " / 再試行まで " + backoff(now) / 1000 + "秒（" + lastError + "）" : "");
    }

    int total() { return total; }
    int failures() { return failures; }
}
