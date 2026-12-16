package dev.muse.plus;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Locale;
import org.json.JSONObject;

/** Estimated DeepSeek reservations, in millionths of a dollar; not actual billing. */
final class UsageBudget {
    private final Store store;
    private final ApiUsage.Log log;
    private long reserved;
    private String reservedDay,reservedMonth,callId;
    private long reservedAt;
    // AI requests share one serial executor. Unreported usage retains the reservation.
    static long peakMicros(long[] tokens){
        long hit=tokens.length>2?Math.max(0,Math.min(tokens[0],tokens[2])):0;
        return ((tokens[0]-hit)*300+hit*6+tokens[1]*1200+999)/1000;
    }

    /** Kept for callers and tests that predate the per-call record (the purpose is then unknown: user chat). */
    void settle(long[] tokens,boolean rejected){ settle(tokens,rejected,true,ApiUsage.CHAT,"deepseek-flash"); }

    /**
     * Settles the reservation of this attempt exactly once and writes one usage row for it.
     * sent=false means the connection failed before any request byte was written: nothing can have been billed,
     * so the reservation is refunded and no call is counted. A 4xx rejection is refunded and counted with cost 0.
     * Without reported usage (network error, 5xx, cancellation, stream without a usage chunk) the reservation stays
     * in the budget and the call is counted with an unknown cost.
     */
    synchronized void settle(long[] tokens,boolean rejected,boolean sent,String purpose,String model){
        if(reserved==0)return;
        // Freeze this month's earlier totals before the first logged call adds to them.
        store.usageBaseline();
        long hold=reserved;
        boolean refund=rejected || !sent;
        long delta=refund?-hold:tokens==null?0:peakMicros(tokens)-hold;
        reserved=0;
        var edit=store.prefs.edit();
        if(reservedDay.equals(store.text("usageDay","")))
            edit.putLong("usageDaily",Math.max(0,store.prefs.getLong("usageDaily",0)+delta));
        if(reservedMonth.equals(store.text("usageMonth","")))
            edit.putLong("usageMonthly",Math.max(0,store.prefs.getLong("usageMonthly",0)+delta));
        edit.apply();
        if(!sent)return;
        if(log!=null){
            try{
                log.insert(ApiUsage.call(callId,reservedAt,java.time.ZoneId.systemDefault(),purpose,model,tokens,rejected,hold));
            }catch(RuntimeException storage){
                // A usage row must never break the conversation; the budget above is already settled.
            }
        }
        if(!rejected && tokens!=null)record(tokens);
    }
    UsageBudget(Store store) { this(store, store.usageLog()); }
    UsageBudget(Store store, ApiUsage.Log log) { this.store = store; this.log = log; }

    // Provider-reported token counts are separate from the conservative reservation.
    static long[] reportedTokens(JSONObject response) {
        JSONObject usage = response.optJSONObject("usage");
        if (usage == null) return null;
        Object input = usage.opt("prompt_tokens"), output = usage.opt("completion_tokens");
        if (!(input instanceof Integer || input instanceof Long) || !(output instanceof Integer || output instanceof Long)) return null;
        long in = ((Number) input).longValue(), out = ((Number) output).longValue();
        if (in < 0 || out < 0 || in > 10000000 || out > 10000000) return null;
        Object cache=usage.opt("prompt_cache_hit_tokens");
        if(cache instanceof Integer || cache instanceof Long){
            long hit=((Number)cache).longValue();
            if(hit>=0 && hit<=in)return new long[]{in,out,hit};
        }
        return new long[] {in, out};
    }

    synchronized void record(long[] tokens) {
        if (tokens == null) return;
        String month = YearMonth.now().toString();
        boolean same = month.equals(store.prefs.getString("reportedMonth", ""));
        long input = same ? store.prefs.getLong("reportedInput", 0) : 0;
        long output = same ? store.prefs.getLong("reportedOutput", 0) : 0;
        long hits=same?store.prefs.getLong("cacheHits",0):0;
        store.prefs.edit().putString("reportedMonth", month)
                .putLong("cacheHits",hits+(tokens.length>2?tokens[2]:0))
                .putLong("reportedInput", input + tokens[0]).putLong("reportedOutput", output + tokens[1]).apply();
    }

    static long estimate(long inputTokens, long outputTokens) {
        return Math.max(0, inputTokens) * 3 / 10 + Math.max(0, outputTokens) * 12 / 10 + 1;
    }

    static long reportedEstimate(long inputTokens, long outputTokens) {
        return Math.max(0, inputTokens) * 3 / 10 + Math.max(0, outputTokens) * 12 / 10;
    }

    synchronized boolean reserve(long inputTokens, long outputTokens, boolean enforceLimit) {
        String day = LocalDate.now().toString();
        String month = YearMonth.now().toString();
        long daily = store.prefs.getString("usageDay", "").equals(day) ? store.prefs.getLong("usageDaily", 0) : 0;
        long monthly = store.prefs.getString("usageMonth", "").equals(month) ? store.prefs.getLong("usageMonthly", 0) : 0;
        long cost = estimate(inputTokens, outputTokens);
        long dailyLimit = store.number("dailyBudgetCents", 100) * 10000L;
        long monthlyLimit = store.number("monthlyBudgetCents", 1000) * 10000L;
        if (enforceLimit && (daily + cost > dailyLimit || monthly + cost > monthlyLimit)) return false;
        reserved=cost;
        reservedDay=day;
        reservedMonth=month;
        reservedAt=System.currentTimeMillis();
        callId=java.util.UUID.randomUUID().toString();
        return store.prefs.edit().putString("usageDay", day).putString("usageMonth", month)
                .putLong("usageDaily", daily + cost).putLong("usageMonthly", monthly + cost).commit();
    }

    String summary() {
        long day = store.prefs.getString("usageDay", "").equals(LocalDate.now().toString())
                ? store.prefs.getLong("usageDaily", 0) : 0;
        long month = store.prefs.getString("usageMonth", "").equals(YearMonth.now().toString())
                ? store.prefs.getLong("usageMonthly", 0) : 0;
        boolean same = YearMonth.now().toString().equals(store.prefs.getString("reportedMonth", ""));
        long input = same ? store.prefs.getLong("reportedInput", 0) : 0;
        long output = same ? store.prefs.getLong("reportedOutput", 0) : 0;
        long hits=same?Math.min(input,store.prefs.getLong("cacheHits",0)):0;
        return String.format(Locale.ROOT, "DeepSeek の利用概算・未報告分の予約額（手動利用を含む）本日 $%.4f / 今月 $%.4f\n今月の報告トークン 入力 %d / 出力 %d（未報告分を除く）\n報告トークンの概算 $%.4f（ピーク単価・キャッシュ %d トークン）",
                day / 1000000.0, month / 1000000.0, input, output, (reportedEstimate(input-hits,output)+hits*.006)/1000000.0,hits);
    }
}
