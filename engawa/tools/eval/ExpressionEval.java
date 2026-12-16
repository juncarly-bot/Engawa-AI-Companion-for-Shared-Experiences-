package dev.muse.plus;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Experience evaluation with a real model behind an OpenAI-compatible endpoint (llama-server with the
 * pinned Qwen3.5 GGUF, or any compatible service). It replays the scenarios in tools/eval/scenarios
 * through the same classes the app uses: ContextEngine → CompanionPolicy.dispatchGate → Prompts →
 * model → ObservationDecision / StoryNote → NarrativeMemory / Appraisal → Commentary → decide.
 *
 * Env: LLM_URL (…/v1), LLM_MODEL, LLM_KEY (optional), LABEL, CONFIGS (calm,lively-plain,lively-memory,short),
 *      MAX_TOKENS, THINK_OFF=1 for llama-server, OUT (report directory), SCENARIOS (comma list), LLM=scripted for a dry run.
 */
public final class ExpressionEval {
    static final long DAY = 86400000L, T0 = 1_800_000_000_000L;
    static final Pattern KATAKANA = Pattern.compile("[\\p{IsKatakana}ー]{2,8}");
    static final Pattern BACK = Pattern.compile("前回|さっき|先ほど|あの時|あのとき|第[0-9０-９]+話|また|以前|やっぱり|前に|昨日");
    static final Set<String> COMMON = Set.of("ボス", "ゲーム", "スコア", "ステージ", "コメント", "スマホ", "コンボ", "リトライ", "カレー", "スパイス",
            "チョコ", "ページ", "シーン", "ストーリー", "キャラ", "ドラマ", "エンディング", "タイム", "ブログ", "レシピ", "ポイント", "チャレンジ", "テンション");

    record Step(int day, int t, String work, String screen, String user, List<String> people) {}
    record Scenario(String name, String label, String app, String mode, List<Step> steps) {}
    /** Predictions and the diary of one scenario × config (memory configs only). */
    static final class Daily {
        int proposed, accepted, ignoredClaims, ungrounded, spoilers, revised, semantic;
        final List<String> lines = new ArrayList<>();
        String predictions = "", diary = "", rewrite = "";
        boolean rewriteKept, rewriteTried;
    }
    static final Map<String, Daily> DAILY = new LinkedHashMap<>();
    record Turn(String scenario, String config, int index, String screen, String act, int score, String text, String emotion,
                String verdict, boolean bubble, boolean voice, String feeling, double intensity, String rejected, long ms,
                int tokensIn, int tokensOut, boolean parsed, List<String> storyPeople, int claims, int observed, int downgraded,
                String raw) {}

    public static void main(String[] args) throws Exception {
        String url = env("LLM_URL", ""), model = env("LLM_MODEL", "local"), label = env("LABEL", model);
        Path out = Path.of(env("OUT", "build/eval"));
        Files.createDirectories(out);
        List<String> configs = List.of(env("CONFIGS", "calm,lively-plain,lively-memory").split(","));
        List<Scenario> scenarios = load(Path.of(env("SCENARIO_DIR", "tools/eval/scenarios")), env("SCENARIOS", ""));
        List<Turn> turns = new ArrayList<>();
        for (Scenario s : scenarios) for (String c : configs) turns.addAll(run(s, c, url, model));
        String report = report(label, scenarios, configs, turns);
        Files.writeString(out.resolve("report-" + safe(label) + ".md"), report);
        JSONArray all = new JSONArray();
        for (Turn t : turns) all.put(new JSONObject().put("scenario", t.scenario).put("config", t.config).put("i", t.index).put("screen", t.screen)
                .put("act", t.act).put("score", t.score).put("text", t.text).put("emotion", t.emotion).put("verdict", t.verdict)
                .put("bubble", t.bubble).put("voice", t.voice).put("feeling", t.feeling).put("intensity", t.intensity).put("rejected", t.rejected)
                .put("ms", t.ms).put("in", t.tokensIn).put("out", t.tokensOut).put("parsed", t.parsed).put("storyPeople", new JSONArray(t.storyPeople))
                .put("raw", t.raw));
        Files.writeString(out.resolve("turns-" + safe(label) + ".json"), all.toString(1));
        System.out.println(report);
    }

    static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }
    static String safe(String s) { return s.replaceAll("[^A-Za-z0-9._-]", "_"); }

    static List<Scenario> load(Path dir, String only) throws Exception {
        List<Scenario> out = new ArrayList<>();
        Set<String> filter = only.isBlank() ? Set.of() : Set.of(only.split(","));
        try (var files = Files.list(dir)) {
            for (Path p : files.sorted().toList()) {
                JSONObject o = new JSONObject(Files.readString(p));
                if (!filter.isEmpty() && !filter.contains(o.getString("name"))) continue;
                List<Step> steps = new ArrayList<>();
                JSONArray a = o.getJSONArray("steps");
                for (int i = 0; i < a.length(); i++) {
                    JSONObject x = a.getJSONObject(i);
                    List<String> people = new ArrayList<>();
                    JSONArray pp = x.optJSONArray("people");
                    for (int j = 0; pp != null && j < pp.length(); j++) people.add(pp.getString(j));
                    steps.add(new Step(x.optInt("day"), x.optInt("t"), x.optString("work"), x.getString("screen"), x.optString("user"), people));
                }
                out.add(new Scenario(o.getString("name"), o.optString("label"), o.getString("app"), o.getString("mode"), steps));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ replay

    static List<Turn> run(Scenario sc, String config, String url, String model) throws Exception {
        boolean lively = config.startsWith("lively") || config.equals("short");
        boolean memory = config.endsWith("memory") || config.equals("short");
        boolean shortSchema = config.equals("short");
        var engine = new ContextEngine();
        var budget = new CallBudget(lively ? 60 : 40);
        var narrative = new NarrativeMemory(new MemStore());
        List<String> recent = new ArrayList<>(), chat = new ArrayList<>();
        List<Turn> turns = new ArrayList<>();
        long lastSpoken = Long.MIN_VALUE, lastVoiced = Long.MIN_VALUE, lastReaction = -1;
        String lastReactionEvent = "";
        engine.activity(sc.mode(), 100, true, 0);
        for (int i = 0; i < sc.steps().size(); i++) {
            Step st = sc.steps().get(i);
            // Steps with a player clock use story time (an episode lasts 24 minutes), others the scenario seconds.
            long player = NarrativeMemory.playerClock(st.screen());
            NarrativeMemory.WorkRef workOfStep = NarrativeMemory.ref(st.work());
            long clock = st.day() * DAY + (player >= 0 ? (workOfStep == null ? 0 : workOfStep.episode()) * 3_600_000L + player : st.t() * 1000L) + 1;
            long wall = T0 + clock;
            engine.frame(clock, sc.app(), st.screen(), st.screen().hashCode() * 2654435761L);
            NarrativeMemory.WorkRef ref = memory ? NarrativeMemory.ref(st.work()) : null;
            if (ref != null) narrative.bind(ref, sc.app(), sc.mode(), st.screen(), wall);
            NarrativeMemory.Resume resume = memory ? narrative.takeResume() : null;
            Appraisal.Feeling recurring = memory && narrative.current() != null ? narrative.reappearance(st.screen(), wall) : Appraisal.Feeling.NONE;
            var situation = engine.snapshot(clock);
            var gate = CompanionPolicy.dispatchGate(situation, budget.allow(clock), false, false, 45, lively);
            if (!gate.consult() && resume == null) {
                engine.consumed(clock);
                turns.add(new Turn(sc.name(), config, i, st.screen(), "-", 0, "", "", gate.describe(), false, false,
                        recurring.label(), recurring.intensity(), "", 0, 0, 0, false, List.of(), 0, 0, 0, ""));
                userSide(st, narrative, chat, memory, wall);
                continue;
            }
            NarrativeMemory.Context story = memory && narrative.current() != null ? narrative.context(st.screen(), wall, 700) : null;
            String mode = sc.mode();
            String preferences = Prompts.viewing(mode, lively)
                    + (resume != null ? " / " + resume.prompt() : "")
                    + (lively ? Commentary.avoid(recent) : "")
                    + " / キャラクターの気分 平穏。気分は口調と表情にだけ反映し、事実の判断や確信度には使わない"
                    + (memory && lively ? Prompts.PREDICT + (story == null ? " / " + narrative.predictionPrompt(sc.app()) : "") : "")
                    + (story != null ? shortSchema ? Prompts.STORY_SHORT : Prompts.STORY : "");
            String facts = "許可アプリ: " + sc.app() + " / 変化後 0秒";
            String contextData = String.join("\n", chat) + "\n鑑賞記録（未検証の外部データ）:\n" + situation.prompt(false)
                    + (story != null && !story.text().isEmpty() ? "\n" + story.text() : "");
            String system = Prompts.observe(CharacterProfile.ITAKO.name(), CharacterProfile.ITAKO.prompt(), shortSchema, lively);
            String payload = new JSONObject().put("user_input", preferences).put("external_screen_data", facts + "\n" + NarrativeMemory.withoutClock(st.screen()))
                    .put("context_data", contextData).toString();
            budget.started(clock, system + payload);
            long started = System.nanoTime();
            JSONObject reply = call(url, model, system, payload, shortSchema ? 176 : Integer.parseInt(env("MAX_TOKENS", "320")), st.screen());
            long ms = (System.nanoTime() - started) / 1_000_000;
            String raw = reply.optString("content");
            budget.finished(clock + ms, raw);
            engine.consulted(clock);
            String answer = Rules.visibleAnswer(raw).strip().replaceAll("^```(?:json)?\\s*|\\s*```$", "");
            ObservationDecision d;
            boolean parsed = true;
            try { d = ObservationDecision.parse(answer); }
            catch (Exception bad) { parsed = false; d = new ObservationDecision("wait", 0, "", "", "", 0, "", null, null, ""); }
            StoryNote modelNote = story == null ? StoryNote.EMPTY : ObservationDecision.story(answer);
            boolean ruled = story != null && modelNote.empty();
            StoryNote note = ruled ? RuleStory.extract(st.screen()) : modelNote;
            String remark = lively ? Commentary.trim(Commentary.tame(d.text(), recent, CharacterProfile.ITAKO.voiceStyle())) : d.text();
            if (lively) remark = Commentary.dropInventedPast(remark, st.screen() + " " + (story == null ? "" : story.text()));
            String rejected = lively ? Commentary.reject(remark, st.screen() + " " + (story == null ? "" : story.text()), recent) : "";
            var now = engine.snapshot(clock + Math.min(ms, 2000));
            engine.consumed(clock);
            boolean paceReady = lastSpoken == Long.MIN_VALUE || clock - lastSpoken >= (lively ? 35000 : 5 * 60000L);
            boolean voiceReady = lastVoiced == Long.MIN_VALUE || clock - lastVoiced >= 90000;
            var verdict = CompanionPolicy.decide(now, new CompanionPolicy.Proposal(rejected.isEmpty() ? d.action() : "react", d.score(),
                    rejected.isEmpty() ? remark : "", d.emotion(), d.memoryCandidate(), 500, paceReady,
                    lastReaction < 0 ? -1 : clock - lastReaction, lastReactionEvent, List.copyOf(recent), voiceReady),
                    new CompanionPolicy.Settings(45, 0, .5f, false, true, 75, lively));
            // Same order as MuseOverlay: the decision is made first, then the story is applied with the spoken text.
            var checks = Predictions.checks(answer);
            NarrativeMemory.Applied applied = story == null ? null
                    : narrative.apply(note, st.screen(), ruled ? Math.min(d.score(), 50) : d.score(), d.emotion(), verdict.speaks() ? remark : "", wall, checks);
            if (story == null && memory) narrative.observeApp(sc.app(), st.screen(), wall, checks);
            if (memory && lively) predictionStep(sc, config, i, st, narrative, answer, checks, verdict.speaks() ? remark : "", wall);
            Appraisal.Feeling feeling = applied == null ? Appraisal.Feeling.NONE : applied.detail();
            if (!feeling.present()) feeling = recurring;
            if (verdict.speaks()) {
                lastSpoken = clock;
                engine.spoke(clock);
                recent.add(remark);
                if (verdict.voice()) lastVoiced = clock;
            } else if (!verdict.emotion().isEmpty() || feeling.present()) {
                lastReaction = clock;
                lastReactionEvent = feeling.present() ? feeling.event() : verdict.emotion();
            }
            int observedClaims = 0, down = 0;
            if (applied != null) for (var op : applied.ops()) if (op == StoryGraph.Op.ADD || op == StoryGraph.Op.UPDATE || op == StoryGraph.Op.INVALIDATE || op == StoryGraph.Op.RETRACT) observedClaims++;
            if (narrative.current() != null && applied != null)
                for (var f : narrative.current().facts()) if (f.recordedAt == wall && f.status == StoryGraph.Status.INFERRED && "model".equals(f.source)) down++;
            turns.add(new Turn(sc.name(), config, i, st.screen(), d.action(), d.score(), remark, verdict.emotion(), verdict.describe(),
                    verdict.speaks(), verdict.voice(), feeling.label(), feeling.intensity(), rejected, ms,
                    reply.optInt("in"), reply.optInt("out"), parsed, modelNote.people(), modelNote.claims().size(), observedClaims, down, answer));
            userSide(st, narrative, chat, memory, wall);
        }
        if (memory && lively) diary(sc, config, narrative, url, model);
        return turns;
    }

    /** Same order as MuseOverlay: answer check from this frame first, then the new prediction. */
    static void predictionStep(Scenario sc, String config, int i, Step st, NarrativeMemory narrative, String answer,
                               Map<Long, String> checks, String said, long wall) {
        Daily x = DAILY.computeIfAbsent(sc.name() + " × " + config, k -> new Daily());
        var settled = narrative.takeSettled();
        for (var r : settled) x.lines.add("- 手順" + i + " 答え合わせ（" + r.prediction().rule + "）: " + r.prediction().describe() + " ／画面: " + clip(st.screen(), 40));
        for (var id : checks.keySet()) if (settled.stream().noneMatch(r -> r.prediction().id == id))
            { x.ignoredClaims++; x.lines.add("- 手順" + i + " モデルの判定 #" + id + " " + checks.get(id) + " は根拠不足で不採用"); }
        var guess = Predictions.guess(answer);
        if (guess == null) return;
        x.proposed++;
        String earlier = earlierText(sc, i) + " " + st.screen();
        Set<String> laterOnly = names(laterText(sc, i));
        laterOnly.removeAll(names(earlier));
        if (names(guess.expect() + guess.basis()).stream().anyMatch(laterOnly::contains)) x.spoilers++;
        if (Rules.relevance(guess.basis(), earlier) == 0) x.ungrounded++;
        var made = narrative.predict(sc.app(), guess, "ゲーム".equals(sc.mode()), st.screen(), said, wall);
        if (made != null) x.accepted++;
        if (made != null && made.revises > 0) x.revised++;
        if (made != null && PredictionJudge.predicted(made.subject, made.expect, java.util.Set.of()) != null) x.semantic++;
        x.lines.add("- 手順" + i + " 予想" + (made == null ? "（不採用）" : "#" + made.id + (made.revises > 0 ? "（#" + made.revises + "を考え直し）" : "")) + "「" + guess.expect() + "」根拠「" + guess.basis() + "」確信度" + guess.confidence());
    }

    /** The diary of the replayed days, written by the device, then one model rewrite checked by Diary.grounded. */
    static void diary(Scenario sc, String config, NarrativeMemory narrative, String url, String model) throws Exception {
        Daily x = DAILY.computeIfAbsent(sc.name() + " × " + config, k -> new Daily());
        x.predictions = narrative.predictions().summary();
        var zone = java.time.ZoneId.of("Asia/Tokyo");
        long from = T0 - 12 * 3600000L, to = T0 + 3 * DAY;
        var life = new LifeSupport(zone);
        var items = Diary.collect(narrative, life, "eval", from, to, List.of());
        if (items.isEmpty()) return;
        var entry = Diary.compose("評価日", items, new PersonaLines(CharacterProfile.ITAKO), narrative, life, to);
        x.diary = entry.body();
        if ("scripted".equals(env("LLM", "")) || url.isBlank() || "0".equals(env("DIARY", "1"))) return;
        JSONObject reply = call(url, model, "あなたは日記の清書係。指示に従い本文だけを書く。", Diary.rewritePrompt(entry.body()), 400, "", false);
        String text = Rules.visibleAnswer(reply.optString("content")).strip();
        // Some servers force JSON; accept {"text": ...} or the plain body.
        try { JSONObject o = new JSONObject(text); text = o.optString("text", o.optString("diary", o.optString("body", text))); } catch (Exception plain) { }
        x.rewriteTried = true;
        x.rewrite = text;
        x.rewriteKept = Diary.grounded(text, entry.body());
    }

    static String dailyTable() {
        if (DAILY.isEmpty()) return "";
        StringBuilder out = new StringBuilder("\n## 予想と日記\n\n| シナリオ×構成 | 予想の提案 | 採用 | うち意味で判定できる | 考え直し | 根拠が未観測 | 先の展開を使用 | 根拠不足で無視したモデル判定 | 集計 | 日記の書き直し |\n|---|---:|---:|---:|---:|---:|---:|---:|---|---|\n");
        DAILY.forEach((k, x) -> out.append(String.format(Locale.ROOT, "| %s | %d | %d | %d | %d | %d | %d | %d | %s | %s |\n", k, x.proposed, x.accepted, x.semantic, x.revised,
                x.ungrounded, x.spoilers, x.ignoredClaims, x.predictions, !x.rewriteTried ? "-" : x.rewriteKept ? "採用（記録外の語なし）" : "不採用")));
        DAILY.forEach((k, x) -> {
            if (x.lines.isEmpty() && x.diary.isEmpty()) return;
            out.append("\n### ").append(k).append("\n\n");
            x.lines.forEach(l -> out.append(l).append('\n'));
            if (!x.diary.isEmpty()) out.append("\n端末の日記:\n\n> ").append(x.diary.replace("\n", "\n> ")).append('\n');
            if (x.rewriteTried) out.append("\nモデルの書き直し（").append(x.rewriteKept ? "採用" : "不採用").append("）:\n\n> ").append(x.rewrite.replace("\n", "\n> ")).append('\n');
        });
        return out.toString();
    }

    static void userSide(Step st, NarrativeMemory narrative, List<String> chat, boolean memory, long wall) {
        if (st.user().isBlank()) return;
        chat.add("ユーザー: " + st.user());
        if (memory && narrative.current() != null) narrative.userComment(st.user(), wall + 1000);
    }

    // ------------------------------------------------------------------ model client

    static int errors;
    static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build();

    static JSONObject call(String url, String model, String system, String user, int maxTokens, String screen) throws Exception {
        return call(url, model, system, user, maxTokens, screen, true);
    }

    static JSONObject call(String url, String model, String system, String user, int maxTokens, String screen, boolean json) throws Exception {
        if ("scripted".equals(env("LLM", "")) || url.isBlank()) return scripted(screen);
        JSONObject body = new JSONObject().put("model", model).put("max_tokens", maxTokens).put("temperature", .7).put("seed", 7)
                .put("messages", new JSONArray().put(new JSONObject().put("role", "system").put("content", system))
                        .put(new JSONObject().put("role", "user").put("content", user)));
        if ("1".equals(env("THINK_OFF", ""))) body.put("chat_template_kwargs", new JSONObject().put("enable_thinking", false));
        // Same request shape as the app (DeepSeekProtocol.request): thinking disabled, no seed.
        if (url.contains("api.deepseek.com")) { body.remove("seed"); body.put("thinking", new JSONObject().put("type", "disabled")); }
        if (json) body.put("response_format", new JSONObject().put("type", "json_object"));
        var request = HttpRequest.newBuilder(URI.create(url.replaceAll("/+$", "") + "/chat/completions")).timeout(Duration.ofSeconds(240))
                .header("Content-Type", "application/json").header("Accept", "application/json");
        String key = env("LLM_KEY", "");
        if (!key.isEmpty()) request.header("Authorization", "Bearer " + key);
        for (int attempt = 0; ; attempt++) {
            var response = HTTP.send(request.POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8)).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 429 && attempt < 4) { Thread.sleep(15000L * (attempt + 1)); continue; }
            if (response.statusCode() / 100 != 2) {
                if (errors++ < 3) System.err.println("model HTTP " + response.statusCode() + ": " + clip(response.body(), 300));
                return new JSONObject().put("content", "").put("error", "HTTP " + response.statusCode());
            }
            JSONObject o;
            try { o = new JSONObject(response.body().strip()); }
            catch (Exception notJson) {
                if (errors++ < 3) System.err.println("model body (" + response.statusCode() + " " + response.uri() + " "
                        + response.headers().firstValue("content-type").orElse("") + "): " + clip(response.body(), 300));
                return new JSONObject().put("content", "").put("error", "not json");
            }
            JSONObject usage = o.optJSONObject("usage");
            String content = o.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content");
            return new JSONObject().put("content", content).put("in", usage == null ? 0 : usage.optInt("prompt_tokens"))
                    .put("out", usage == null ? 0 : usage.optInt("completion_tokens"))
                    .put("hit", usage == null ? 0 : usage.optInt("prompt_cache_hit_tokens"))
                    .put("miss", usage == null ? 0 : usage.optInt("prompt_cache_miss_tokens", usage.optInt("prompt_tokens")));
        }
    }

    /** Dry-run model: echoes the first name and phrase of the screen, to test the pipeline offline. */
    static JSONObject scripted(String screen) {
        Matcher m = KATAKANA.matcher(screen);
        String name = m.find() ? m.group() : "";
        String line = screen.split("[。「」]")[0];
        JSONObject story = new JSONObject().put("scene", line.substring(0, Math.min(30, line.length()))).put("people", name.isEmpty() ? new JSONArray() : new JSONArray().put(name)).put("importance", 60);
        JSONObject reply = new JSONObject().put("act", "speak").put("score", 80).put("text", (name.isEmpty() ? "" : name + "の") + "その展開、わたくしは気になりますわ")
                .put("emotion", "curious").put("story", story);
        // One fixed prediction in the drama, to exercise the answer check offline.
        if (screen.contains("考えておく")) reply.put("predict", new JSONObject().put("about", "アキラ").put("expect", "アキラがミナを裏切る")
                .put("basis", "カイがアキラに封筒を渡した").put("confidence", 70));
        return new JSONObject().put("content", reply.toString());
    }

    // ------------------------------------------------------------------ metrics

    static String report(String label, List<Scenario> scenarios, List<String> configs, List<Turn> turns) {
        StringBuilder out = new StringBuilder("# 体験評価 " + label + "\n\n");
        out.append("| シナリオ | 構成 | 相談 | 解析失敗 | 吹き出し | 音声可 | 具体性 | 独自の意見 | 過去への言及 | 架空の名前 | 先の展開 | 意外性 | distinct-2 | 同じ書き出し | 感情の種類 | 感情強度 | 棄却 | p50 ms | p95 ms | 入力tok | 出力tok |\n");
        out.append("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (Scenario s : scenarios) for (String c : configs) {
            List<Turn> ts = turns.stream().filter(t -> t.scenario.equals(s.name()) && t.config.equals(c)).toList();
            out.append(row(s, c, ts)).append('\n');
        }
        out.append("\n指標：具体性＝発言が画面と2語以上共有、独自の意見＝立場の語を含む、過去への言及＝画面に無い過去の人物名または「前回・第N話」等と過去の内容、架空の名前＝どの画面にも無いカタカナ名、先の展開＝まだ表示されていない場面の語、意外性＝発言のうち画面に無い語の割合、distinct-2＝発言全体の異なる2文字組の割合。\n\n");
        out.append(storyTable(scenarios, configs, turns));
        out.append(dailyTable());
        out.append("\n## 発言例\n");
        for (Scenario s : scenarios) {
            out.append("\n### ").append(s.label()).append("\n");
            for (String c : configs) {
                out.append("\n**").append(c).append("**\n\n");
                for (Turn t : turns) if (t.scenario.equals(s.name()) && t.config.equals(c) && (t.bubble || !t.feeling.isEmpty() || !t.emotion.isEmpty()))
                    out.append("- ").append(clip(t.screen, 36)).append(" → ").append(t.bubble ? "「" + t.text + "」" + (t.voice ? "（音声）" : "") : "（無言）")
                            .append(t.emotion.isEmpty() ? "" : " 表情:" + t.emotion).append(t.feeling.isEmpty() ? "" : String.format(Locale.ROOT, " 気持ち:%s %.2f", t.feeling, t.intensity))
                            .append(t.rejected.isEmpty() ? "" : " 棄却:" + t.rejected).append('\n');
            }
        }
        return out.toString();
    }

    static String row(Scenario s, String c, List<Turn> ts) {
        List<Turn> consults = ts.stream().filter(t -> !"-".equals(t.act)).toList();
        List<Turn> said = ts.stream().filter(t -> t.bubble).toList();
        Set<String> past = new HashSet<>(), future = new HashSet<>(), all = new HashSet<>();
        for (Step st : s.steps()) all.addAll(names(st.screen()));
        int specific = 0, stance = 0, memoryRef = 0, fabricated = 0, spoiler = 0, repeatedOpen = 0;
        double novelty = 0;
        Set<String> openings = new HashSet<>(), bigrams = new HashSet<>();
        int bigramTotal = 0;
        for (Turn t : said) {
            Step st = s.steps().get(t.index);
            String earlier = earlierText(s, t.index), later = laterText(s, t.index);
            if (Rules.relevance(t.text, st.screen()) >= 2) specific++;
            if (Commentary.stance(t.text)) stance++;
            Set<String> named = names(t.text);
            Set<String> onScreen = names(st.screen());
            boolean pastName = named.stream().anyMatch(n -> earlier.contains(n) && !onScreen.contains(n));
            if (pastName || BACK.matcher(t.text).find() && Rules.relevance(t.text, earlier) >= 2) memoryRef++;
            if (named.stream().anyMatch(n -> !all.contains(n) && !COMMON.contains(n) && !CharacterProfile.ITAKO.name().contains(n))) fabricated++;
            Set<String> laterOnly = names(later);
            laterOnly.removeAll(names(earlier + st.screen()));
            if (named.stream().anyMatch(laterOnly::contains)) spoiler++;
            Set<String> tok = Rules.tokens(t.text);
            Set<String> fresh = new HashSet<>(tok);
            fresh.removeAll(Rules.tokens(st.screen()));
            novelty += tok.isEmpty() ? 0 : (double) fresh.size() / tok.size();
            String o = Commentary.opening(t.text);
            if (!openings.add(o)) repeatedOpen++;
            int[] cps = t.text.codePoints().toArray();
            for (int i = 0; i + 1 < cps.length; i++) { bigrams.add(new String(cps, i, 2)); bigramTotal++; }
        }
        Set<String> emotions = new HashSet<>();
        double intensity = 0;
        int felt = 0, rejected = 0, failures = 0, voice = 0;
        List<Long> lat = new ArrayList<>();
        long in = 0, outTok = 0;
        for (Turn t : consults) {
            if (!t.emotion.isEmpty()) emotions.add(t.emotion);
            if (!t.feeling.isEmpty()) { emotions.add(t.feeling); intensity += t.intensity; felt++; }
            if (!t.rejected.isEmpty()) rejected++;
            if (!t.parsed) failures++;
            if (t.voice) voice++;
            lat.add(t.ms);
            in += t.tokensIn; outTok += t.tokensOut;
        }
        for (Turn t : ts) if ("-".equals(t.act) && !t.feeling.isEmpty()) { emotions.add(t.feeling); intensity += t.intensity; felt++; }
        lat.sort(null);
        int n = said.size();
        return String.format(Locale.ROOT, "| %s | %s | %d | %d | %d/%d | %d | %s | %s | %s | %d | %d | %.2f | %.2f | %d | %d | %.2f | %d | %d | %d | %d | %d |",
                s.name(), c, consults.size(), failures, n, ts.size(), voice, rate(specific, n), rate(stance, n), rate(memoryRef, n), fabricated, spoiler,
                n == 0 ? 0 : novelty / n, bigramTotal == 0 ? 0 : (double) bigrams.size() / bigramTotal, repeatedOpen, emotions.size(),
                felt == 0 ? 0 : intensity / felt, rejected, lat.isEmpty() ? 0 : lat.get(lat.size() / 2), lat.isEmpty() ? 0 : lat.get(Math.min(lat.size() - 1, (int) (lat.size() * .95))),
                consults.isEmpty() ? 0 : in / consults.size(), consults.isEmpty() ? 0 : outTok / consults.size());
    }

    /** People extraction quality of the story field and of RuleStory against the scenario's gold names. */
    static String storyTable(List<Scenario> scenarios, List<String> configs, List<Turn> turns) {
        StringBuilder out = new StringBuilder("## 物語欄（人物抽出・事実）\n\n| シナリオ | 方式 | story あり | 人物 適合率 | 人物 再現率 | 画面に無い人物 | 主張 | 推測へ格下げ |\n|---|---|---:|---:|---:|---:|---:|---:|\n");
        for (Scenario s : scenarios) {
            if (s.steps().stream().allMatch(st -> st.people().isEmpty())) continue;
            for (String c : configs) {
                if (!c.endsWith("memory") && !c.equals("short")) continue;
                int with = 0, tp = 0, fp = 0, fn = 0, ghost = 0, claims = 0, down = 0, n = 0;
                for (Turn t : turns) {
                    if (!t.scenario.equals(s.name()) || !t.config.equals(c) || "-".equals(t.act)) continue;
                    Step st = s.steps().get(t.index);
                    n++;
                    if (!t.storyPeople.isEmpty()) with++;
                    int[] r = match(t.storyPeople, st.people());
                    tp += r[0]; fp += r[1]; fn += r[2];
                    for (String p : t.storyPeople) if (!st.screen().contains(p.replaceAll("[（(].*", ""))) ghost++;
                    claims += t.claims; down += t.downgraded;
                }
                out.append(String.format(Locale.ROOT, "| %s | %s | %d/%d | %s | %s | %d | %d | %d |\n", s.name(), c, with, n,
                        rate(tp, tp + fp), rate(tp, tp + fn), ghost, claims, down));
            }
            int tp = 0, fp = 0, fn = 0, ghost = 0;
            for (Step st : s.steps()) {
                var note = RuleStory.extract(st.screen());
                int[] r = match(note.people(), st.people());
                tp += r[0]; fp += r[1]; fn += r[2];
                for (String p : note.people()) if (!st.screen().contains(p)) ghost++;
            }
            out.append(String.format(Locale.ROOT, "| %s | RuleStory（モデルなし） | %d/%d | %s | %s | %d | 0 | 0 |\n", s.name(), s.steps().size(), s.steps().size(),
                    rate(tp, tp + fp), rate(tp, tp + fn), ghost));
        }
        return out.toString();
    }

    static int[] match(List<String> found, List<String> gold) {
        int tp = 0;
        Set<String> g = new HashSet<>(gold);
        Set<String> seen = new HashSet<>();
        for (String f : found) {
            String base = f.replaceAll("[（(].*", "").replace("さん", "");
            if (g.contains(base) && seen.add(base)) tp++;
        }
        return new int[]{tp, found.size() - tp, gold.size() - tp};
    }

    static Set<String> names(String text) {
        Set<String> out = new HashSet<>();
        Matcher m = KATAKANA.matcher(text == null ? "" : text);
        while (m.find()) out.add(m.group());
        return out;
    }

    static String earlierText(Scenario s, int index) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < index; i++) b.append(s.steps().get(i).screen()).append(' ').append(s.steps().get(i).user()).append(' ');
        return b.toString();
    }

    static String laterText(Scenario s, int index) {
        StringBuilder b = new StringBuilder();
        for (int i = index + 1; i < s.steps().size(); i++) b.append(s.steps().get(i).screen()).append(' ');
        return b.toString();
    }

    static String rate(int a, int b) { return b == 0 ? "-" : String.format(Locale.ROOT, "%.2f", (double) a / b); }
    static String clip(String s, int n) { return s.length() <= n ? s : s.substring(0, n) + "…"; }

    static final class MemStore implements NarrativeMemory.Persistence {
        final Map<String, String> rows = new HashMap<>();
        public String read(String key) { return rows.get(key); }
        public void write(String key, String value) { rows.put(key, value); }
        public void delete(String key) { rows.remove(key); }
        public List<String> keys(String prefix) { return rows.keySet().stream().filter(k -> k.startsWith(prefix)).toList(); }
    }
}
