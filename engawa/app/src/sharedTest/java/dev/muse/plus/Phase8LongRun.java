package dev.muse.plus;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A long shared viewing through the integrated pipeline (NarrativeMemory + NarrativeLink + v3), as one frame every
 * {@code gapSec}: cost per frame, saved state sizes and retained heap. Used by the JVM test and the Android 15 test
 * (androidTest LongRunTest), so the two measurements come from the same code. No JUnit dependency.
 */
final class Phase8LongRun {
    record Result(int frames, double meanMs, double p95Ms, double maxMs, long engineStateBytes, long narrativeBytes,
                  long heapBeforeKb, long heapAfterKb, int predictions, int settled, int remarks, int calls) {
        String line() {
            return String.format(Locale.ROOT, "%d 段：1段 平均 %.2f ms・95%% %.2f ms・最大 %.2f ms、保存 v3 %,d B・物語 %,d B、保持ヒープ %,d → %,d KB、予想 %d（決着 %d）、発言 %d、AI 呼び出し要求 %d",
                    frames, meanMs, p95Ms, maxMs, engineStateBytes, narrativeBytes, heapBeforeKb, heapAfterKb, predictions, settled, remarks, calls);
        }
    }

    private static final String[] LINES = {
            "港に霧が立ちこめている", "ミナ「今日は静かね」", "アキラは灯台の階段を上る", "カイは帳簿をめくった", "汽笛が遠くで鳴った",
            "雨が屋根を叩いている", "アキラ「明日は晴れるといいな」", "猫が桟橋で眠っている", "ミナは窓辺で手紙を読んでいる",
            "カイがアキラに封筒を渡した", "アキラがミナを助けた", "ミナが泣いている", "灯台に灯がともる", "市場のざわめきが聞こえる"};

    static long heapKb() {
        Runtime rt = Runtime.getRuntime();
        for (int i = 0; i < 3; i++) { System.gc(); try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
        return (rt.totalMemory() - rt.freeMemory()) / 1024;
    }

    /** {@code config}: the shipped v3 configuration. Episodes of 24 minutes; one prediction every 40 frames. */
    static Result run(AutonomyConfig config, int frames, int gapSec) {
        var store = new MemStore();
        var memory = new NarrativeMemory(store);
        var link = new NarrativeLink();
        int[] calls = {0};
        var engine = new AutonomyEngine(config, new AutonomyEngine.Model() {
            public Reply think(org.json.JSONObject c, String m, boolean a) { if (a) calls[0]++; return new Reply(null, false); }
            public Reply reflect(org.json.JSONArray n, org.json.JSONArray o, String m, boolean a) { if (a) calls[0]++; return new Reply(null, false); }
        });
        var sessions = new AutonomyBridge.Sessions();
        long heapBefore = heapKb();
        long wall = 1_800_000_000_000L;
        List<Long> nanos = new ArrayList<>(frames);
        int remarks = 0, made = 0;
        int perEpisode = Math.max(1, 24 * 60 / gapSec);
        for (int i = 0; i < frames; i++) {
            int ep = 1 + i / perEpisode;
            int sec = (i % perEpisode) * gapSec;
            String screen = LINES[(i * 7 + ep) % LINES.length] + " " + String.format(Locale.ROOT, "%02d:%02d / 24:00", sec / 60, sec % 60);
            var ref = NarrativeMemory.ref("灯台守の娘 第" + ep + "話");
            wall += gapSec * 1000L;
            long t0 = System.nanoTime();
            memory.bind(ref, "player", "動画", screen, wall);
            var story = link.frame(memory, "player", screen, "", wall);
            if (i % 40 == 5 && memory.predict("player", new Predictions.Guess("アキラ", "アキラがミナを" + (i % 80 == 5 ? "裏切る" : "助ける"),
                    "カイがアキラに封筒を渡した", 55), false, screen + " カイがアキラに封筒を渡した", "", wall) != null) made++;
            var o = new AutonomyBridge.Observation(wall, 20, "player", ref.title(), "動画", screen, "", (screen.hashCode() & 0xffffffffL) * 2654435761L,
                    List.of(), "", false, screen.contains("「"), false, true, NarrativeMemory.mentioned(memory.current(), screen), "").withStory(story);
            var d = engine.step(AutonomyBridge.tick(o, sessions.at("player", ref.title(), wall), wall / 1000.0, i + 1), List.of(), List.of()).decision();
            nanos.add(System.nanoTime() - t0);
            if (d.emitsText()) remarks++;
        }
        memory.save();
        long heapAfter = heapKb();
        long engineBytes = AutonomyState.save(engine, new AutonomyState.Retention(true, false)).getBytes(StandardCharsets.UTF_8).length;
        long narrativeBytes = 0;
        for (String v : store.rows.values()) narrativeBytes += v.getBytes(StandardCharsets.UTF_8).length;
        int settled = 0;
        for (var p : memory.predictions().all()) if (p.status != Predictions.Status.OPEN) settled++;
        List<Long> sorted = new ArrayList<>(nanos);
        sorted.sort(null);
        double mean = sorted.stream().mapToLong(Long::longValue).average().orElse(0) / 1e6;
        return new Result(frames, mean, sorted.get((int) (sorted.size() * .95)) / 1e6, sorted.get(sorted.size() - 1) / 1e6,
                engineBytes, narrativeBytes, heapBefore, heapAfter, made, settled, remarks, calls[0]);
    }

    static final class MemStore implements NarrativeMemory.Persistence {
        final java.util.Map<String, String> rows = new java.util.HashMap<>();
        public String read(String key) { return rows.get(key); }
        public void write(String key, String value) { rows.put(key, value); }
        public void delete(String key) { rows.remove(key); }
        public List<String> keys(String prefix) { List<String> o = new ArrayList<>(); for (String k : rows.keySet()) if (k.startsWith(prefix)) o.add(k); return o; }
    }
}
