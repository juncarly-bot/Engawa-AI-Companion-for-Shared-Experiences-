package dev.muse.plus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Replays tools/eval/phase8/sessions.json through the integrated device pipeline exactly as MuseOverlay wires it:
 * NarrativeMemory.bind → NarrativeLink.frame (answer checks, story position, questions, evidence) →
 * AutonomyBridge.tick → AutonomyEngine.step, with injected predictions where a step carries one.
 *
 * Model modes: OFFLINE (no model reachable: device-only and offline), SCRIPTED (a deterministic stand-in that answers
 * every think call with a short remark, to count the calls a cloud mode would make), or a {@link Model} supplied by
 * tools/eval (a real model behind an OpenAI-compatible endpoint). No JUnit dependency, so tools/eval can use it too.
 */
final class Phase8SessionEval {
    interface Model { String think(String system, String user); String reflect(String system, String user); }

    static final Model OFFLINE = null;
    static final Model SCRIPTED = new Model() {
        public String think(String system, String user) {
            return "{\"inner_thought\":\"\",\"text\":\"その場面、気になりますわね。\",\"intent\":\"comment\",\"emotion\":\"curious\","
                    + "\"animation_hint\":\"nod\",\"urge\":0.6,\"expected_impact\":0.5,\"information_gap\":0.3,\"memory_summary\":\"\"}";
        }
        public String reflect(String system, String user) { return "{\"insights\":[]}"; }
    };
    /**
     * Answers reflection with one insight whose evidence spans two works (as Qwen3.5 4B did in the 95ceb93 run), and
     * thoughts with nothing to remember. Reproduces the drop of shared-experience recall in the reunion session.
     */
    static final Model CROSS_WORK_REFLECTION = new Model() {
        public String think(String system, String user) { return "{\"text\":\"\",\"intent\":\"silent\",\"memory_summary\":\"\"}"; }
        public String reflect(String system, String user) {
            try {
                var nodes = new JSONArray(new org.json.JSONTokener(user));
                java.util.Map<String, String> byWork = new LinkedHashMap<>();
                for (int i = 0; i < nodes.length(); i++) byWork.putIfAbsent(nodes.getJSONObject(i).getString("work"), nodes.getJSONObject(i).getString("node_id"));
                var ids = new JSONArray(byWork.values());
                return new JSONObject().put("insights", new JSONArray().put(new JSONObject().put("text", "灯台と切符、どちらの物語も大切なものを託す話だと気づいた")
                        .put("topic_key", "").put("evidence_ids", ids).put("poignancy", 7.0).put("interest_topic", "").put("opinion_shift", 0.0))).toString();
            } catch (Exception e) { return "{\"insights\":[]}"; }
        }
    };
    static final java.util.regex.Pattern PREDICTION_TALK = java.util.regex.Pattern.compile("予想|読み|思った通り|思ったとおり|当た|外れ|裏付");
    static final java.util.regex.Pattern SAYS_HIT = java.util.regex.Pattern.compile("当たっ|的中|予想どおり|予想通り|思った通り|思ったとおり|裏付け");
    static final java.util.regex.Pattern SAYS_MISS = java.util.regex.Pattern.compile("外れ|はずれ|違った|裏切られ|読み違");
    static final java.util.regex.Pattern GENERIC = java.util.regex.Pattern.compile("すごい|面白い|なるほど|いいですね|気になりますわね$");

    static final class SessionResult {
        String id, label;
        int steps, speech, body, quietSteps, quietSpeech, repeatSteps, repeatSpeech, repeatBody, repeatCalls, thinkCalls, reflectCalls;
        long promptChars, maxStepNanos, totalStepNanos;
        int probes, probesOk, stateBytes, proposed, checkMentions, contradictions, blockedClaims;
        final Map<String, String> predictions = new LinkedHashMap<>(), gold = new LinkedHashMap<>();
        final List<String> texts = new ArrayList<>(), failures = new ArrayList<>();
        final Map<String, Integer> repeatAnimations = new java.util.TreeMap<>();
    }

    /** Debug: recalled nodes of the last failed probe (kind/source/work/text). */
    static String lastDump = "";
    /** AutonomyMemory.grounded for the replay (false = research M10 as published). */
    static boolean groundedMemory = true;

    static JSONObject sessions() throws Exception { return sessions("tools/eval/phase8/sessions.json"); }

    static JSONObject sessions(String relative) throws Exception {
        return new JSONObject(new String(Files.readAllBytes(Phase8JudgeEval.file(relative)), StandardCharsets.UTF_8));
    }

    static AutonomyConfig config() throws Exception {
        return AutonomyConfig.v3(new String(Files.readAllBytes(Phase8JudgeEval.file("app/src/main/assets/autonomy/v3_optimized_config.json")),
                StandardCharsets.UTF_8));
    }

    static List<SessionResult> run(Model model) throws Exception { return run(model, "tools/eval/phase8/sessions.json"); }

    static List<SessionResult> run(Model model, String relative) throws Exception {
        JSONArray all = sessions(relative).getJSONArray("sessions");
        AutonomyConfig cfg = config();
        List<SessionResult> out = new ArrayList<>();
        for (int i = 0; i < all.length(); i++) out.add(run(all.getJSONObject(i), cfg, model));
        return out;
    }

    static SessionResult run(JSONObject session, AutonomyConfig cfg, Model model) throws Exception {
        SessionResult r = new SessionResult();
        r.id = session.getString("id");
        r.label = session.optString("label");
        var memory = new NarrativeMemory(new MemStore());
        var link = new NarrativeLink();
        var sessions = new AutonomyBridge.Sessions();
        String system = AutonomyPersona.prefix(CharacterProfile.ITAKO) + AutonomyPersona.THOUGHT_SCHEMA;
        String[] note = {""};
        boolean[] repeatNow = {false};
        String[] screenNow = {""};
        List<String> pendingRaw = new ArrayList<>();
        var engine = new AutonomyEngine(cfg, new AutonomyEngine.Model() {
            public Reply think(JSONObject c, String m, boolean allowed) {
                if (!allowed) return new Reply(null, false);
                r.thinkCalls++;
                if (repeatNow[0]) r.repeatCalls++;
                String user = AutonomyBridge.canonical(c) + note[0];
                r.promptChars += system.length() + user.length();
                if (model == null) return new Reply(null, false);
                String raw = model.think(system, user);
                if (raw != null) pendingRaw.add(raw);
                return raw == null ? new Reply(null, false) : new Reply(AutonomyBridge.parse(raw), true);
            }
            public Reply reflect(JSONArray nodes, JSONArray ops, String m, boolean allowed) {
                if (!allowed) return new Reply(null, false);
                r.reflectCalls++;
                String user = nodes.toString() + ops;
                r.promptChars += AutonomyPersona.prefix(CharacterProfile.ITAKO).length() + AutonomyPersona.REFLECTION_SCHEMA.length() + user.length();
                if (model == null) return new Reply(null, false);
                String raw = model.reflect(AutonomyPersona.prefix(CharacterProfile.ITAKO) + AutonomyPersona.REFLECTION_SCHEMA, user);
                return raw == null ? new Reply(null, false) : new Reply(AutonomyBridge.parse(raw), true);
            }
        });
        engine.memory.grounded = groundedMemory;
        Map<String, Long> keyToId = new HashMap<>();
        Map<Long, String> idToKey = new HashMap<>();
        long base = java.time.ZonedDateTime.of(2026, 12, 16, 0, 0, 0, 0, java.time.ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli();
        JSONArray steps = session.getJSONArray("steps");
        int seq = 0;
        Predictions.Status lastSettled = null;
        int settledAt = -100;
        for (int i = 0; i < steps.length(); i++) {
            JSONObject s = steps.getJSONObject(i);
            long within = (s.getLong("t") - s.optInt("day") * 86_400L) % 3_600L;
            long wall = base + s.optInt("day") * 86_400_000L + s.optInt("hour", 20) * 3_600_000L + within * 1000L;
            String app = s.getString("app"), work = s.optString("work"), activity = s.optString("activity", "自動"), screen = s.optString("screen");
            var ref = work.isEmpty() ? null : NarrativeMemory.ref(work);
            if (ref != null) memory.bind(ref, app, activity, screen, wall);
            long started = System.nanoTime();
            var story = link.frame(memory, app, screen, "", wall);
            for (var res : story.settled()) { lastSettled = res.prediction().status; settledAt = i; }
            for (String pk : new String[]{"predict", "predict2"}) {
                JSONObject p = s.optJSONObject(pk);
                if (p == null) continue;
                long revises = p.has("revises_key") ? keyToId.getOrDefault(p.getString("revises_key"), 0L) : 0L;
                var made = memory.predict(app, new Predictions.Guess(p.getString("about"), p.getString("expect"), p.getString("basis"),
                        p.getInt("confidence"), revises), work.isEmpty(), screen + " " + p.getString("basis"), "", wall);
                r.gold.putIfAbsent(p.getString("key"), session.getJSONObject("gold").optString(p.getString("key"), "open"));
                if (made == null) { r.predictions.put(p.getString("key"), "rejected"); continue; }
                keyToId.put(p.getString("key"), made.id);
                idToKey.put(made.id, p.getString("key"));
            }
            link.noticePredictions(memory);
            List<AutonomyTypes.AudioEvent> audio = new ArrayList<>();
            JSONArray a = s.optJSONArray("audio");
            for (int k = 0; a != null && k < a.length(); k++) {
                JSONArray e = a.getJSONArray(k);
                audio.add(new AutonomyTypes.AudioEvent(e.getString(0), e.getDouble(1), e.getDouble(2)));
            }
            List<String> names = memory.current() == null ? List.of() : NarrativeMemory.mentioned(memory.current(), screen);
            int hour = s.optInt("hour", 20);
            long hash = screen.isEmpty() ? 0 : (screen.hashCode() & 0xffffffffL) * 2654435761L;
            var o = new AutonomyBridge.Observation(wall, hour, app, ref == null ? "" : ref.title(), activity, screen, "", hash, audio,
                    s.optString("user"), false, s.optBoolean("dialogue"), s.optBoolean("tense"), true, AutonomyBridge.distinct(names, 4), "")
                    .withStory(story);
            note[0] = NarrativeLink.prompt(memory, app);
            repeatNow[0] = s.optBoolean("repeat");
            screenNow[0] = screen;
            List<AutonomyEngine.MemoryProbe> probes = new ArrayList<>();
            JSONObject pr = s.optJSONObject("probe");
            if (pr != null) probes.add(new AutonomyEngine.MemoryProbe(pr.getString("id"), pr.getString("query"), strings(pr.getJSONArray("expected")),
                    strings(pr.getJSONArray("forbidden")), ref == null ? "" : ref.title(), pr.optInt("min", 1)));
            var result = engine.step(AutonomyBridge.tick(o, sessions.at(app, o.work(), wall), wall / 1000.0, ++seq), probes, List.of());
            for (String raw : pendingRaw) {
                if (Predictions.guess(raw) != null) r.proposed++;
                link.modelReply(memory, app, screen, raw, work.isEmpty(), screen, wall);
            }
            pendingRaw.clear();
            long took = System.nanoTime() - started;
            r.totalStepNanos += took;
            r.maxStepNanos = Math.max(r.maxStepNanos, took);
            var d = result.decision();
            boolean speaks = d.emitsText() && s.optString("user").isBlank();
            if (speaks && NarrativeLink.claimsUnsettled(memory, d.text())) { speaks = false; r.blockedClaims++; r.failures.add("未決の予想の結果を断定（表示しない）: " + d.text()); }
            boolean body = "BODY_GESTURE".equals(d.action()) || !d.animation().isEmpty() && !"idle_alive".equals(d.animation());
            r.steps++;
            if (speaks) {
                r.speech++; r.texts.add(d.text());
                // Does a remark soon after an answer check talk about the guess in a way that contradicts the device's result?
                if (lastSettled != null && i - settledAt <= 10 && PREDICTION_TALK.matcher(d.text()).find()) {
                    r.checkMentions++;
                    boolean saysHit = SAYS_HIT.matcher(d.text()).find(), saysMiss = SAYS_MISS.matcher(d.text()).find();
                    boolean wrong = lastSettled == Predictions.Status.HIT && saysMiss && !saysHit || lastSettled == Predictions.Status.MISS && saysHit && !saysMiss;
                    if (wrong) { r.contradictions++; r.failures.add("答え合わせ（" + lastSettled.label() + "）と食い違う発言: " + d.text()); }
                }
            }
            if (body) r.body++;
            if (s.optBoolean("quiet")) { r.quietSteps++; if (speaks) { r.quietSpeech++; r.failures.add("静かにすべき段で発言: " + d.text()); } }
            if (s.optBoolean("repeat")) { r.repeatSteps++; if (speaks) r.repeatSpeech++; if (body) { r.repeatBody++; r.repeatAnimations.merge(d.reasonCode() + ":" + d.animation(), 1, Integer::sum); } }
            if (pr != null) {
                r.probes++;
                boolean ok = result.memoryProbes().getJSONObject(pr.getString("id")).getBoolean("ok");
                if (ok) r.probesOk++; else {
                    r.failures.add("記憶の確認に失敗: " + pr.getString("id"));
                    StringBuilder dump = new StringBuilder();
                    var ids = result.memoryProbes().getJSONObject(pr.getString("id")).getJSONArray("recalled_ids");
                    for (int q = 0; q < ids.length(); q++) for (var n : engine.memory.nodes) if (n.id.equals(ids.getString(q)))
                        dump.append("\n   [").append(n.kind).append('/').append(n.source).append('/').append(n.work).append("] ").append(AutonomyText.head(n.text, 50));
                    lastDump = pr.getString("id") + ":" + result.memoryProbes().getJSONObject(pr.getString("id")) + dump
                            + "\n   nodes:" + engine.memory.nodes.stream().map(n -> n.kind + "/" + n.work + "/" + AutonomyText.head(n.text, 20)).toList();
                }
            }
        }
        for (var p : memory.predictions().all()) {
            if (!idToKey.containsKey(p.id)) r.predictions.put("model#" + p.id + "「" + p.expect + "」", switch (p.status) { case HIT -> "hit"; case MISS -> "miss";
                case PARTIAL -> "partial"; case REVISED -> "revised"; case UNDECIDABLE -> "undecidable"; default -> "open"; });
            String key = idToKey.get(p.id);
            if (key != null) r.predictions.put(key, switch (p.status) { case HIT -> "hit"; case MISS -> "miss"; case PARTIAL -> "partial";
                case REVISED -> "revised"; default -> "open"; });
        }
        JSONObject gold = session.getJSONObject("gold");
        gold.keys().forEachRemaining(k -> r.gold.putIfAbsent(k, gold.optString(k)));
        for (var e : r.gold.entrySet()) if (!e.getValue().equals(r.predictions.getOrDefault(e.getKey(), "missing")))
            r.failures.add("予想 " + e.getKey() + " 正解 " + e.getValue() + " 結果 " + r.predictions.getOrDefault(e.getKey(), "missing"));
        r.stateBytes = AutonomyState.save(engine, new AutonomyState.Retention(false, false)).getBytes(StandardCharsets.UTF_8).length;
        return r;
    }

    static List<String> strings(JSONArray a) throws Exception {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        return out;
    }

    // ------------------------------------------------------------------ report

    /** Estimated DeepSeek flash cost for the prompt characters (1 token ≈ 1.3 Japanese characters, 60% cache hits). */
    static double estimatedUsd(long chars, int calls) {
        double in = chars / 1.3, out = calls * 120.0;
        return in * (.6 * .006 + .4 * .30) / 1e6 + out * 1.20 / 1e6;
    }

    static String report(String title, List<SessionResult> rs) {
        StringBuilder b = new StringBuilder("## " + title + "\n\n| セッション | 段 | 発言 | 身体 | 静かにすべき段での発言 | 繰り返し画面での発言／身体／AI | AI 呼び出し（思考・内省） | 推定入力文字 | 記憶の確認 | 予想（正解/件） | 1段 平均/最大 ms | 保存状態 |\n"
                + "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (var r : rs) {
            long rightPred = r.gold.entrySet().stream().filter(e -> e.getValue().equals(r.predictions.get(e.getKey()))).count();
            b.append(String.format(Locale.ROOT, "| %s | %d | %d | %d | %d/%d | %d/%d/%d（%d段中） | %d・%d | %,d | %d/%d | %d/%d | %.2f/%.2f | %,d B |\n",
                    r.label, r.steps, r.speech, r.body, r.quietSpeech, r.quietSteps, r.repeatSpeech, r.repeatBody, r.repeatCalls, r.repeatSteps,
                    r.thinkCalls, r.reflectCalls, r.promptChars, r.probesOk, r.probes, rightPred, r.gold.size(),
                    r.steps == 0 ? 0 : r.totalStepNanos / 1e6 / r.steps, r.maxStepNanos / 1e6, r.stateBytes));
        }
        int calls = rs.stream().mapToInt(x -> x.thinkCalls + x.reflectCalls).sum();
        long chars = rs.stream().mapToLong(x -> x.promptChars).sum();
        b.append(String.format(Locale.ROOT, "\nAI 呼び出し %d 回、入力 %,d 文字、推定費用 $%.4f（推定：1 トークン≒1.3 文字、キャッシュヒット 6 割、出力 120 トークン/回、DeepSeek flash ピーク単価）。\n",
                calls, chars, estimatedUsd(chars, calls)));
        b.append("\n").append(naturalness(rs)).append("\n");
        b.append(String.format(Locale.ROOT, "答え合わせ直後に予想に触れた発言 %d、そのうち端末の判定と食い違う発言 %d。未決の予想の結果を断定して表示しなかった発言 %d。\n",
                rs.stream().mapToInt(x -> x.checkMentions).sum(), rs.stream().mapToInt(x -> x.contradictions).sum(), rs.stream().mapToInt(x -> x.blockedClaims).sum()));
        for (var r : rs) if (!r.repeatAnimations.isEmpty()) b.append("- ").append(r.id).append(" 繰り返し画面での身体（理由:動作=回数）: ").append(r.repeatAnimations).append('\n');
        for (var r : rs) for (String f : r.failures) b.append("- ").append(r.id).append(": ").append(f).append('\n');
        return b.toString();
    }

    /** Proxies only: repetition, distinct bigrams, length, empty stock phrases. Not a human rating. */
    static String naturalness(List<SessionResult> rs) {
        List<String> all = new ArrayList<>();
        for (var r : rs) all.addAll(r.texts);
        if (all.isEmpty()) return "発言なし（自然さの指標は算出できない）。";
        Set<String> bigrams = new HashSet<>(), openings = new HashSet<>(), exact = new HashSet<>();
        int total = 0, generic = 0, dupOpen = 0, dupExact = 0, chars = 0;
        for (String t : all) {
            int[] cp = t.codePoints().toArray();
            for (int i = 0; i + 1 < cp.length; i++) { bigrams.add(new String(cp, i, 2)); total++; }
            String open = t.length() <= 6 ? t : t.substring(0, 6);
            if (!openings.add(open)) dupOpen++;
            if (!exact.add(t)) dupExact++;
            if (GENERIC.matcher(t).find()) generic++;
            chars += t.length();
        }
        return String.format(Locale.ROOT, "発言の自然さ（代替指標）：発言 %d、平均 %.1f 文字、distinct-2 %.2f、同じ書き出し %d、全く同じ発言 %d、定型句 %d。",
                all.size(), (double) chars / all.size(), total == 0 ? 0 : (double) bigrams.size() / total, dupOpen, dupExact, generic);
    }

    static final class MemStore implements NarrativeMemory.Persistence {
        final Map<String, String> rows = new HashMap<>();
        public String read(String key) { return rows.get(key); }
        public void write(String key, String value) { rows.put(key, value); }
        public void delete(String key) { rows.remove(key); }
        public List<String> keys(String prefix) { List<String> o = new ArrayList<>(); for (String k : rows.keySet()) if (k.startsWith(prefix)) o.add(k); return o; }
    }
}
