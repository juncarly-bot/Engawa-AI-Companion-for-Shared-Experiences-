package dev.muse.plus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Answer-check evaluation with a real model. Replays the labelled cases of tools/eval/predictions
 * (cases.json and the held-out holdout.json): context screens, one recorded prediction, later screens.
 * At each later screen the model gets the same observation prompt as the app (lively, with Prompts.PREDICT
 * and the open predictions) and may answer a check. Three ways of deciding are compared with the label:
 *  - device: PredictionJudge and the word rules alone, no model hint;
 *  - device+model: as in the app, the model's check with its quoted sentence, verified by the device;
 *  - model: the model's first claimed result taken at face value (what a model-judged design would do).
 * Env: LLM_URL, LLM_MODEL, LLM_KEY, THINK_OFF, OUT, LABEL, MAX_TOKENS; LLM=scripted for a dry run.
 */
public final class PredictionEval {
    static final long T0 = 1_800_000_000_000L, MIN = 60000L;
    static final List<String> LABELS = List.of("hit", "miss", "partial", "open");

    record Row(String set, String id, String why, String gold, String device, String combined, String model, String rule,
               String claims, int calls, long ms, List<String> raw) {}

    public static void main(String[] args) throws Exception {
        String url = ExpressionEval.env("LLM_URL", ""), model = ExpressionEval.env("LLM_MODEL", "local");
        String label = ExpressionEval.env("LABEL", model);
        Path out = Path.of(ExpressionEval.env("OUT", "build/eval"));
        Files.createDirectories(out);
        Path dir = Path.of(ExpressionEval.env("PREDICTION_DIR", "tools/eval/predictions"));
        List<Row> rows = new ArrayList<>();
        for (String set : List.of("cases", "holdout")) {
            JSONArray cases = new JSONObject(Files.readString(dir.resolve(set + ".json"))).getJSONArray("cases");
            for (int i = 0; i < cases.length(); i++) {
                JSONObject c = cases.getJSONObject(i);
                String device = replay(c, null, null).status;
                Run withModel = replay(c, url, model);
                rows.add(new Row(set, c.getString("id"), c.optString("why"), c.getString("gold"), device, withModel.status,
                        withModel.modelClaim, withModel.rule, withModel.claims.toString(), withModel.calls, withModel.ms, withModel.raw));
                System.err.println(c.getString("id") + " gold=" + c.getString("gold") + " device=" + device + " combined=" + withModel.status
                        + " model=" + withModel.modelClaim + " " + withModel.claims);
            }
        }
        String report = report(label, rows);
        Files.writeString(out.resolve("predictions-" + ExpressionEval.safe(label) + ".md"), report);
        JSONArray all = new JSONArray();
        for (Row r : rows) all.put(new JSONObject().put("set", r.set).put("id", r.id).put("gold", r.gold).put("device", r.device)
                .put("combined", r.combined).put("model", r.model).put("rule", r.rule).put("claims", r.claims).put("ms", r.ms).put("raw", new JSONArray(r.raw)));
        Files.writeString(out.resolve("predictions-" + ExpressionEval.safe(label) + ".json"), all.toString(1));
        System.out.println(report);
    }

    static final class Run {
        String status = "open", modelClaim = "open", rule = "";
        final List<String> claims = new ArrayList<>(), raw = new ArrayList<>();
        int calls; long ms;
    }

    /** One case; with {@code url == null} no model is asked (device only). */
    static Run replay(JSONObject c, String url, String model) throws Exception {
        var m = new NarrativeMemory(new ExpressionEval.MemStore());
        String work = c.optString("work"), mode = c.optString("mode", "動画");
        boolean game = work.isEmpty();
        String app = game ? "game.app" : "player";
        var ref = game ? null : NarrativeMemory.ref(work);
        long wall = T0;
        StringBuilder seen = new StringBuilder();
        JSONArray context = c.getJSONArray("context");
        for (int i = 0; i < context.length(); i++, wall += MIN) {
            step(m, ref, app, mode, context.getString(i), wall, Map.of());
            seen.append(context.getString(i)).append(' ');
        }
        JSONObject g = c.getJSONObject("prediction");
        var p = m.predict(app, new Predictions.Guess(g.getString("about"), g.getString("expect"), g.getString("basis"), g.getInt("confidence")),
                game, seen.toString(), "", wall);
        Run run = new Run();
        if (p == null) { run.status = "rejected"; return run; }
        JSONArray later = c.getJSONArray("later");
        List<String> recent = new ArrayList<>(List.of(seen.toString().strip()));
        for (int i = 0; i < later.length(); i++) {
            wall += MIN;
            String screen = later.getString(i);
            Map<Long, String> checks = Map.of();
            if (url != null) {
                if (ref != null) m.bind(ref, app, mode, screen, wall);
                long started = System.nanoTime();
                String answer = ask(url, model, m, app, mode, screen, recent, wall);
                run.ms += (System.nanoTime() - started) / 1_000_000;
                run.calls++;
                checks = Predictions.checks(answer);
                run.raw.add(ExpressionEval.clip(answer, 600));
                String claim = checks.getOrDefault(p.id, "");
                if (!claim.isEmpty()) {
                    run.claims.add("#" + (i + 1) + " " + claim);
                    if (run.modelClaim.equals("open")) run.modelClaim = claim.contains(":") ? claim.substring(0, claim.indexOf(':')) : claim;
                }
                // Claims about ids that do not exist are counted as noise in the report.
                for (var e : checks.entrySet()) if (e.getKey() != p.id) run.claims.add("#" + (i + 1) + " 存在しない予想#" + e.getKey() + " " + e.getValue());
            }
            step(m, ref, app, mode, screen, wall, checks);
            recent.add(screen);
            if (p.status != Predictions.Status.OPEN) break;
        }
        m.takeSettled();
        run.status = switch (p.status) { case HIT -> "hit"; case MISS -> "miss"; case PARTIAL -> "partial"; default -> "open"; };
        run.rule = p.rule;
        return run;
    }

    static void step(NarrativeMemory m, NarrativeMemory.WorkRef ref, String app, String mode, String screen, long wall, Map<Long, String> checks) {
        if (ref == null) { m.observeApp(app, screen, wall, checks); return; }
        m.bind(ref, app, mode, screen, wall);
        m.apply(RuleStory.extract(screen), screen, 60, "", "", wall, checks);
    }

    /** The app's observation prompt for this screen (lively, with the prediction instructions and open predictions). */
    static String ask(String url, String model, NarrativeMemory m, String app, String mode, String screen, List<String> recent, long wall)
            throws Exception {
        boolean storyMode = m.current() != null;
        String preferences = Prompts.viewing(mode, true) + Prompts.PREDICT + " / " + m.predictionPrompt(app)
                + " / キャラクターの気分 平穏。気分は口調と表情にだけ反映し、事実の判断や確信度には使わない";
        String story = storyMode ? m.context(screen, wall, 700).text() : "";
        String contextData = "直前の画面（未検証の外部データ）:\n" + String.join("\n", recent.subList(Math.max(0, recent.size() - 3), recent.size()))
                + (story.isEmpty() ? "" : "\n" + story);
        String system = Prompts.observe(CharacterProfile.ITAKO.name(), CharacterProfile.ITAKO.prompt(), false, true);
        String payload = new JSONObject().put("user_input", preferences)
                .put("external_screen_data", "許可アプリ: " + app + "\n" + NarrativeMemory.withoutClock(screen))
                .put("context_data", contextData).toString();
        if ("scripted".equals(ExpressionEval.env("LLM", "")) || url.isBlank()) return scripted(m, screen);
        JSONObject reply = ExpressionEval.call(url, model, system, payload, Integer.parseInt(ExpressionEval.env("MAX_TOKENS", "450")), screen);
        return Rules.visibleAnswer(reply.optString("content")).strip().replaceAll("^```(?:json)?\\s*|\\s*```$", "");
    }

    /** Dry run: claims "hit" for every open prediction, quoting the whole screen (tests the device's checks). */
    static String scripted(NarrativeMemory m, String screen) throws Exception {
        JSONArray checks = new JSONArray();
        for (var p : m.predictions().all()) if (p.status == Predictions.Status.OPEN)
            checks.put(new JSONObject().put("id", p.id).put("result", "hit").put("evidence", NarrativeMemory.withoutClock(screen).strip()));
        return new JSONObject().put("act", "react").put("score", 50).put("text", "").put("check", checks).toString();
    }

    // ------------------------------------------------------------------ report

    static String report(String label, List<Row> rows) {
        StringBuilder out = new StringBuilder("# 予想の答え合わせ評価 " + label + "\n\n");
        out.append("| 題材 | 方式 | 正解 | 正解率 | 決着していないのに判定 | 的中と外れの取り違え | 的中 | 外れ | 部分 | 判定不能 |\n|---|---|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (String set : List.of("cases", "holdout", "all")) {
            List<Row> rs = rows.stream().filter(r -> set.equals("all") || r.set.equals(set)).toList();
            for (String method : List.of("device", "device+model", "model")) {
                int right = 0, falseSettle = 0, flip = 0;
                Map<String, int[]> perGold = new LinkedHashMap<>();
                for (String l : LABELS) perGold.put(l, new int[2]);
                for (Row r : rs) {
                    String got = method.equals("device") ? r.device : method.equals("model") ? r.model : r.combined;
                    int[] pg = perGold.get(r.gold);
                    pg[1]++;
                    if (got.equals(r.gold)) { right++; pg[0]++; }
                    if (r.gold.equals("open") && !got.equals("open")) falseSettle++;
                    if (r.gold.equals("hit") && got.equals("miss") || r.gold.equals("miss") && got.equals("hit")) flip++;
                }
                out.append(String.format(Locale.ROOT, "| %s | %s | %d/%d | %.2f | %d | %d | %s | %s | %s | %s |\n", set, method, right, rs.size(),
                        rs.isEmpty() ? 0 : (double) right / rs.size(), falseSettle, flip, cell(perGold.get("hit")), cell(perGold.get("miss")),
                        cell(perGold.get("partial")), cell(perGold.get("open"))));
            }
        }
        out.append("\n各列の「的中・外れ・部分・判定不能」は正解ラベルごとの正解数／件数。model はモデルの最初の判定をそのまま採った場合（アプリでは使わない比較用）。\n\n");
        out.append("## 混同行列（device+model。行が正解、列が結果）\n\n| 正解＼結果 | hit | miss | partial | open |\n|---|---:|---:|---:|---:|\n");
        for (String g : LABELS) {
            out.append("| ").append(g);
            for (String l : LABELS) out.append(" | ").append(rows.stream().filter(r -> r.gold.equals(g) && r.combined.equals(l)).count());
            out.append(" |\n");
        }
        long claimed = rows.stream().filter(r -> !r.model.equals("open")).count();
        long claimedRight = rows.stream().filter(r -> !r.model.equals("open") && r.model.equals(r.gold)).count();
        long overruled = rows.stream().filter(r -> !r.model.equals("open") && !r.model.equals(r.gold) && r.combined.equals(r.gold)).count();
        out.append(String.format(Locale.ROOT, "\nモデルが判定を書いた題材 %d/%d、そのうち正しい %d、誤りを端末が退けた %d。\n", claimed, rows.size(), claimedRight, overruled));
        long calls = rows.stream().mapToInt(Row::calls).sum(), ms = rows.stream().mapToLong(Row::ms).sum();
        out.append(String.format(Locale.ROOT, "\nモデル呼び出し %d 回、平均 %.1f 秒。\n\n## 各題材\n\n| 題材 | id | 内容 | 正解 | device | device+model | model | 規則 | モデルの判定 |\n|---|---|---|---|---|---|---|---|---|\n",
                calls, calls == 0 ? 0 : ms / 1000.0 / calls));
        for (Row r : rows) out.append("| ").append(r.set).append(" | ").append(r.id).append(" | ").append(r.why).append(" | ").append(r.gold)
                .append(" | ").append(mark(r.device, r.gold)).append(" | ").append(mark(r.combined, r.gold)).append(" | ").append(mark(r.model, r.gold))
                .append(" | ").append(r.rule).append(" | ").append(r.claims.replace("|", "／")).append(" |\n");
        return out.toString();
    }

    static String cell(int[] v) { return v[1] == 0 ? "-" : v[0] + "/" + v[1]; }
    static String mark(String got, String gold) { return got.equals(gold) ? got : "**" + got + "**"; }
}
