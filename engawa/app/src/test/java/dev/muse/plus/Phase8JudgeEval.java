package dev.muse.plus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Replays tools/eval/phase8/judge.json (or another file in the same format) through NarrativeMemory and Predictions,
 * device only, exactly as the overlay does on every frame. Steps are strings (the case's work) or {work, screen}, so a
 * prediction can be followed across episodes. Shared by Phase8EvalTest and tools/eval.
 */
final class Phase8JudgeEval {
    static final long T0 = 1_800_000_000_000L, MIN = 60000L;
    static final List<String> LABELS = List.of("hit", "miss", "partial", "open");

    record Outcome(String id, String kind, String gold, String got, String rule, String evidence) {
        boolean right() { return gold.equals(got); }
        /** A result was recorded that the screen did not establish, or the wrong one. */
        boolean falseSettlement() { return !got.equals("open") && !got.equals("rejected") && !got.equals(gold); }
        /** Not admitted as a prediction (e.g. a person not yet seen on screen): the case cannot be judged. */
        boolean rejected() { return got.equals("rejected"); }
        /** The screen established a result but the device kept the prediction open. */
        boolean held() { return got.equals("open") && !gold.equals("open"); }
    }

    record Summary(int n, int right, int falseSettled, int held, int flipped, int rejected, Map<String, int[]> byKind) {
        String table(String title) {
            StringBuilder b = new StringBuilder("| " + title + " | 件数 | 正解 | 正解率 | 誤判定 | 保留（決着を見送り） | 的中↔外れの取り違え |\n|---|---:|---:|---:|---:|---:|---:|\n");
            b.append(String.format(Locale.ROOT, "| 全体 | %d | %d | %.2f | %d (%.2f) | %d (%.2f) | %d |\n", n, right, rate(right, n),
                    falseSettled, rate(falseSettled, n), held, rate(held, n), flipped));
            if (rejected > 0) b.append(String.format(Locale.ROOT, "| （予想として受け付けず・正解率の分母に含む） | %d | | | | | |\n", rejected));
            byKind.forEach((k, v) -> b.append(String.format(Locale.ROOT, "| %s | %d | %d | %.2f | %d | %d | %d |\n", k, v[0], v[1], rate(v[1], v[0]), v[2], v[3], v[4])));
            return b.toString();
        }
    }

    static double rate(int a, int b) { return b == 0 ? 0 : (double) a / b; }

    static Path file(String relative) {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 8 && dir != null; i++, dir = dir.getParent()) {
            for (Path p : new Path[]{dir.resolve(relative), dir.resolve("engawa").resolve(relative)}) if (Files.isRegularFile(p)) return p;
        }
        throw new IllegalStateException(relative + " not found");
    }

    static JSONObject read(String relative) throws Exception {
        return new JSONObject(new String(Files.readAllBytes(file(relative)), StandardCharsets.UTF_8));
    }

    static List<Outcome> replay(JSONObject root) throws Exception {
        JSONArray all = root.getJSONArray("cases");
        List<Outcome> out = new ArrayList<>();
        for (int i = 0; i < all.length(); i++) out.add(replayCase(all.getJSONObject(i)));
        return out;
    }

    static Outcome replayCase(JSONObject c) throws Exception {
        var m = new NarrativeMemory(new NarrativeScenarioTest.MapStore());
        var link = new NarrativeLink();
        String work = c.optString("work"), mode = c.optString("mode", "動画");
        boolean game = work.isEmpty();
        String app = game ? "game.app" : "player";
        long wall = T0;
        StringBuilder seen = new StringBuilder();
        JSONArray context = c.getJSONArray("context");
        for (int i = 0; i < context.length(); i++, wall += MIN) {
            String[] s = step(context.get(i), work);
            frame(m, link, s[0], app, mode, s[1], wall);
            seen.append(s[1]).append(' ');
        }
        JSONObject g = c.getJSONObject("prediction");
        var p = m.predict(app, new Predictions.Guess(g.getString("about"), g.getString("expect"), g.getString("basis"), g.getInt("confidence")),
                game, seen.toString(), "", wall);
        String id = c.getString("id"), kind = c.optString("kind"), gold = c.getString("gold");
        if (p == null) return new Outcome(id, kind, gold, "rejected", "", "");
        JSONArray later = c.getJSONArray("later");
        for (int i = 0; i < later.length(); i++) {
            wall += MIN;
            String[] s = step(later.get(i), work);
            frame(m, link, s[0], app, mode, s[1], wall);
            if (p.status != Predictions.Status.OPEN) break;
        }
        m.takeSettled();
        String got = switch (p.status) { case HIT -> "hit"; case MISS -> "miss"; case PARTIAL -> "partial"; default -> "open"; };
        return new Outcome(id, kind, gold, got, p.rule, p.evidence);
    }

    private static String[] step(Object o, String work) {
        if (o instanceof JSONObject j) return new String[]{j.optString("work", work), j.optString("screen")};
        return new String[]{work, String.valueOf(o)};
    }

    /** One frame as the overlay sees it (NarrativeLink is the same path the app uses). */
    static NarrativeLink.Frame frame(NarrativeMemory m, NarrativeLink link, String work, String app, String mode, String screen, long wall) {
        var ref = work.isEmpty() ? null : NarrativeMemory.ref(work);
        if (ref != null) m.bind(ref, app, mode, screen, wall);
        return link.frame(m, app, screen, "", wall);
    }

    static Summary summarize(List<Outcome> outcomes) {
        int right = 0, fs = 0, held = 0, flip = 0, rej = 0;
        Map<String, int[]> byKind = new LinkedHashMap<>();
        for (var o : outcomes) {
            int[] k = byKind.computeIfAbsent(o.kind().isEmpty() ? "-" : o.kind(), x -> new int[5]);
            k[0]++;
            if (o.right()) { right++; k[1]++; }
            if (o.falseSettlement()) { fs++; k[2]++; }
            if (o.held()) { held++; k[3]++; }
            if (o.rejected()) rej++;
            boolean f = o.gold().equals("hit") && o.got().equals("miss") || o.gold().equals("miss") && o.got().equals("hit");
            if (f) { flip++; k[4]++; }
        }
        return new Summary(outcomes.size(), right, fs, held, flip, rej, byKind);
    }
}
