package dev.muse.plus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * The labelled answer-check cases of tools/eval/predictions/cases.json, judged by the device alone (no
 * model hints). The same cases run with Qwen in tools/eval/PredictionEval.java.
 */
public class PredictionCasesTest {
    static final long T0 = NarrativeScenarioTest.T0, MIN = 60000L;

    record Outcome(String id, String gold, String got, String rule, String evidence) {}

    static Path cases() { return file("cases.json"); }

    static Path file(String name) {
        Path dir = java.nio.file.Paths.get("").toAbsolutePath();
        for (int i = 0; i < 8 && dir != null; i++, dir = dir.getParent()) {
            Path p = dir.resolve("tools/eval/predictions/" + name);
            if (Files.isRegularFile(p)) return p;
            p = dir.resolve("engawa/tools/eval/predictions/" + name);
            if (Files.isRegularFile(p)) return p;
        }
        throw new AssertionError(name + " not found");
    }

    static List<Outcome> replay(java.util.function.BiFunction<JSONObject, String, Map<Long, String>> checks) throws Exception {
        return replay(cases(), checks);
    }

    static List<Outcome> replay(Path file, java.util.function.BiFunction<JSONObject, String, Map<Long, String>> checks) throws Exception {
        JSONArray all = new JSONObject(new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8)).getJSONArray("cases");
        List<Outcome> out = new ArrayList<>();
        for (int i = 0; i < all.length(); i++) out.add(replay(all.getJSONObject(i), checks));
        return out;
    }

    static Outcome replay(JSONObject c, java.util.function.BiFunction<JSONObject, String, Map<Long, String>> checks) throws Exception {
        var m = new NarrativeMemory(new NarrativeScenarioTest.MapStore());
        String work = c.optString("work"), mode = c.optString("mode", "動画");
        boolean game = work.isEmpty();
        String app = game ? "game.app" : "player";
        var ref = game ? null : NarrativeMemory.ref(work);
        long wall = T0;
        StringBuilder seen = new StringBuilder();
        JSONArray context = c.getJSONArray("context");
        for (int i = 0; i < context.length(); i++, wall += MIN) {
            String screen = context.getString(i);
            step(m, ref, app, mode, screen, wall, Map.of());
            seen.append(screen).append(' ');
        }
        JSONObject g = c.getJSONObject("prediction");
        var p = m.predict(app, new Predictions.Guess(g.getString("about"), g.getString("expect"), g.getString("basis"), g.getInt("confidence")),
                game, seen.toString(), "", wall);
        if (p == null) return new Outcome(c.getString("id"), c.getString("gold"), "rejected", "", "");
        JSONArray later = c.getJSONArray("later");
        for (int i = 0; i < later.length(); i++) {
            wall += MIN;
            String screen = later.getString(i);
            step(m, ref, app, mode, screen, wall, checks == null ? Map.of() : checks.apply(c, screen));
            if (p.status != Predictions.Status.OPEN) break;
        }
        m.takeSettled();
        String got = switch (p.status) { case HIT -> "hit"; case MISS -> "miss"; case PARTIAL -> "partial"; default -> "open"; };
        return new Outcome(c.getString("id"), c.getString("gold"), got, p.rule, p.evidence);
    }

    static void step(NarrativeMemory m, NarrativeMemory.WorkRef ref, String app, String mode, String screen, long wall, Map<Long, String> checks) {
        if (ref == null) { m.observeApp(app, screen, wall, checks); return; }
        m.bind(ref, app, mode, screen, wall);
        m.apply(RuleStory.extract(screen), screen, 60, "", "", wall, checks);
    }

    @Test public void deviceAloneSettlesTheLabelledCasesCorrectly() throws Exception {
        var outcomes = replay(null);
        StringBuilder report = new StringBuilder();
        int right = 0, falseSettled = 0, flipped = 0;
        for (var o : outcomes) {
            if (o.gold().equals(o.got())) right++;
            else report.append(o).append('\n');
            if (o.gold().equals("open") && !o.got().equals("open")) falseSettled++;
            if (o.gold().equals("hit") && o.got().equals("miss") || o.gold().equals("miss") && o.got().equals("hit")) flipped++;
        }
        assertTrue("no case may be rejected as a prediction:\n" + report, outcomes.stream().noneMatch(o -> o.got().equals("rejected")));
        assertEquals("a result where none was shown:\n" + report, 0, falseSettled);
        assertEquals("hit and miss swapped:\n" + report, 0, flipped);
        assertEquals("all labelled cases:\n" + report, outcomes.size(), right);
    }

    /** Held-out cases, not used to tune the rules: reported, and only gross errors fail the build. */
    @Test public void heldOutCasesNeverInventAResultOrSwapHitAndMiss() throws Exception {
        var outcomes = replay(file("holdout.json"), null);
        int right = 0;
        StringBuilder wrong = new StringBuilder();
        for (var o : outcomes) { if (o.gold().equals(o.got())) right++; else wrong.append(o).append('\n'); }
        System.out.println("held-out " + right + "/" + outcomes.size() + "\n" + wrong);
        for (var o : outcomes) {
            assertNotEquals(o.toString(), "rejected", o.got());
            assertFalse("a result where none was shown: " + o, o.gold().equals("open") && !o.got().equals("open"));
            assertFalse("hit and miss swapped: " + o, o.gold().equals("hit") && o.got().equals("miss") || o.gold().equals("miss") && o.got().equals("hit"));
        }
    }

    /** Cost on the main thread: one observation with three open predictions, measured over 2,000 screens. */
    @Test public void judgingIsCheapEnoughForEveryObservation() {
        var m = new NarrativeMemory(new NarrativeScenarioTest.MapStore());
        var ref = NarrativeMemory.ref("灯台守の娘 第1話");
        m.bind(ref, "player", "動画", "01:00 / 24:00", T0);
        m.apply(RuleStory.extract("カイがアキラに封筒を渡した。ミナは灯台の上にいる"), "カイがアキラに封筒を渡した。ミナは灯台の上にいる", 60, "", "", T0, Map.of());
        m.predict("player", new Predictions.Guess("アキラ", "アキラがミナを裏切る", "カイがアキラに封筒を渡した", 60), false, "カイ アキラ 封筒", "", T0);
        m.predict("player", new Predictions.Guess("カイ", "カイが灯台を手に入れる", "カイがアキラに封筒を渡した", 50), false, "カイ アキラ 封筒 灯台", "", T0);
        m.predict("player", new Predictions.Guess("ミナ", "ミナが灯台に再び灯をともす", "ミナは灯台の上にいる", 40), false, "ミナ 灯台", "", T0);
        String screen = "ミナ「どうして…信じてたのに」 ミナが泣いている。アキラは港を見つめた。カイは書類を読み上げる 15:00 / 24:00";
        long started = System.nanoTime();
        int n = 2000;
        for (int i = 0; i < n; i++) {
            long t = T0 + (i + 2) * 1000L;
            m.bind(ref, "player", "動画", String.format("%02d:%02d / 24:00", 2 + i / 60 % 20, i % 60), t);
            m.apply(StoryNote.EMPTY, screen, 60, "", "", t, Map.of());
        }
        double ms = (System.nanoTime() - started) / 1e6 / n;
        System.out.printf("apply with 3 open predictions: %.3f ms per observation%n", ms);
        assertTrue("per observation " + ms + " ms", ms < 5);
    }

    @Test public void framesReadWhoDidWhatToWhom() {
        var f = PredictionJudge.frames("アキラはカイに倒された", java.util.Set.of()).get(0);
        assertEquals("win", f.kind());
        assertEquals(java.util.Set.of("カイ"), f.actors());
        assertEquals(java.util.Set.of("アキラ"), f.targets());
        var q = PredictionJudge.frames("アキラ「僕は絶対にミナを裏切らない」", java.util.Set.of()).get(0);
        assertTrue(q.quoted() && q.negated());
        assertEquals(java.util.Set.of("アキラ"), q.actors());
        var two = PredictionJudge.frames("アキラはミナを裏切って逃げた", java.util.Set.of());
        assertEquals(2, two.size());
        assertTrue(PredictionJudge.frames("アキラは鍵を取り出そうとした", java.util.Set.of()).get(0).attempt());
        assertTrue(PredictionJudge.frames("カイが逮捕されたという噂が流れた", java.util.Set.of()).get(0).attempt());
    }

    @Test public void theModelsClaimCountsOnlyWithItsSentenceOnScreenAndIsCorrectedByIt() {
        var known = java.util.Set.of("アキラ", "ミナ");
        java.util.function.UnaryOperator<String> id = s -> s;
        var screen = List.of("アキラは最後までミナを裏切らなかった");
        assertEquals(PredictionJudge.Verdict.NONE, PredictionJudge.grounded("アキラ", "アキラがミナを裏切る", "hit",
                "アキラがミナを裏切った", screen, known, id).verdict());
        var corrected = PredictionJudge.grounded("アキラ", "アキラがミナを裏切る", "hit", "最後までミナを裏切らなかった",
                List.of("アキラは最後までミナを裏切らなかった"), known, id);
        assertEquals("names the person? the quote lacks アキラ", PredictionJudge.Verdict.NONE, corrected.verdict());
        var right = PredictionJudge.grounded("アキラ", "アキラがミナを裏切る", "hit", "アキラは最後までミナを裏切らなかった", screen, known, id);
        assertEquals(PredictionJudge.Verdict.MISS, right.verdict());
        assertEquals("画面の文によりモデルの判定を訂正", right.rule());
    }
}
