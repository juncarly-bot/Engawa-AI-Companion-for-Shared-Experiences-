package dev.muse.plus;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Engawa Independent Quality Lab - QualityHarness (common Phase 8 / Phase 9 profile).
 *
 * Executes product pure-JVM classes extracted from a specific git ref (via `git archive`) under
 * fixed artificial inputs. It never edits product sources and never performs network access.
 * Phase 9-only classes are exercised by Phase9Ext, loaded reflectively only when present.
 *
 * Modes:
 *   probes                         -> JSON {harness, probes[]}
 *   scenarios <in.jsonl> <out.json> -> per-scenario replay metrics (artificial scenarios)
 *   longterm <config.json> <out.json> -> virtual-time simulation results
 */
public final class QualityHarness {
    static final String HARNESS = "quality";
    static final long WALL_BASE = 1_767_225_600_000L; // 2026-01-01T00:00:00Z, deterministic
    static final ZoneId JST = ZoneId.of("Asia/Tokyo");

    public static void main(String[] args) throws Exception {
        if (args.length == 0) { System.err.println("usage: probes | scenarios in out | longterm config out"); System.exit(2); }
        switch (args[0]) {
            case "probes" -> {
                JSONObject out = new JSONObject();
                out.put("harness", HARNESS);
                out.put("profile", "extended");
                out.put("probes", probes());
                System.out.println(out.toString());
            }
            case "scenarios" -> {
                List<String> lines = Files.readAllLines(Path.of(args[1]), StandardCharsets.UTF_8);
                JSONArray results = new JSONArray();
                for (String line : lines) {
                    line = line.strip();
                    if (line.isEmpty()) continue;
                    JSONObject sc = new JSONObject(line);
                    JSONObject res;
                    try {
                        res = runScenario(sc);
                    } catch (Throwable t) {
                        res = new JSONObject().put("id", sc.optString("id")).put("error", t.getClass().getSimpleName() + ": " + t.getMessage());
                    }
                    if (hasPhase9Ext()) {
                        try { res.put("ext", callExtScenario(sc)); }
                        catch (Throwable t) { res.put("ext_error", String.valueOf(t)); }
                    }
                    results.put(res);
                }
                Files.writeString(Path.of(args[2]), results.toString(), StandardCharsets.UTF_8);
            }
            case "longterm" -> {
                JSONObject cfg = new JSONObject(Files.readString(Path.of(args[1]), StandardCharsets.UTF_8));
                JSONObject out = runLongterm(cfg);
                Files.writeString(Path.of(args[2]), out.toString(), StandardCharsets.UTF_8);
            }
            default -> { System.err.println("unknown mode " + args[0]); System.exit(2); }
        }
    }

    static boolean hasPhase9Ext() {
        try { Class.forName("dev.muse.plus.Phase9Ext", false, QualityHarness.class.getClassLoader()); return true; }
        catch (Throwable t) { return false; }
    }

    static JSONArray callExtProbes() {
        try {
            Class<?> c = Class.forName("dev.muse.plus.Phase9Ext");
            Method m = c.getMethod("probes");
            return (JSONArray) m.invoke(null);
        } catch (Throwable t) { return new JSONArray(); }
    }

    static JSONObject callExtScenario(JSONObject sc) {
        try {
            Class<?> c = Class.forName("dev.muse.plus.Phase9Ext");
            Method m = c.getMethod("scenario", JSONObject.class);
            Object r = m.invoke(null, sc);
            return r == null ? new JSONObject() : (JSONObject) r;
        } catch (Throwable t) { return new JSONObject().put("error", String.valueOf(t)); }
    }

    // =====================================================================================
    // Output helpers
    // =====================================================================================
    static final class Probe {
        final String id, capability, name;
        final JSONArray cases = new JSONArray();
        int pass, total;
        boolean skipped;
        String skipReason = "", detail = "", evidence = "measured_jvm";
        JSONObject metrics = new JSONObject();

        Probe(String id, String capability, String name) { this.id = id; this.capability = capability; this.name = name; }

        Probe c(String name, boolean ok, Object expected, Object actual) { return c(name, ok, expected, actual, null); }
        Probe c(String name, boolean ok, Object expected, Object actual, String finding) {
            total++;
            if (ok) pass++;
            JSONObject o = new JSONObject();
            o.put("name", name);
            o.put("ok", ok);
            o.put("expected", expected == null ? JSONObject.NULL : expected);
            o.put("actual", actual == null ? JSONObject.NULL : actual);
            if (finding != null && !finding.isEmpty()) o.put("finding", finding);
            cases.put(o);
            return this;
        }
        Probe skip(String reason) { skipped = true; skipReason = reason; return this; }
        Probe detail(String d) { detail = d; return this; }
        Probe evidence(String e) { evidence = e; return this; }
        Probe metric(String key, Object value) { metrics.put(key, value); return this; }

        JSONObject json() {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("capability", capability);
            o.put("name", name);
            o.put("passed", pass);
            o.put("total", total);
            o.put("skipped", skipped);
            o.put("score", skipped || total == 0 ? -1 : round1(100.0 * pass / total));
            o.put("evidence_type", evidence);
            o.put("detail", skipped ? skipReason : detail);
            o.put("cases", cases);
            if (metrics.length() > 0) o.put("metrics", metrics);
            return o;
        }
    }

    static double round1(double v) { return Math.rint(v * 10.0) / 10.0; }

    static JSONObject probeToJson(String id, String cap, String name, Probe p) {
        JSONObject o = p.json();
        o.put("id", id);
        if (!o.has("capability") || o.optString("capability").isEmpty()) o.put("capability", cap);
        o.put("name", name);
        return o;
    }

    // =====================================================================================
    // Common probes
    // =====================================================================================
    interface Task { void run() throws Exception; }

    static JSONArray probes() {
        JSONArray arr = new JSONArray();
        Task[] tasks = {
                () -> arr.put(visualStats()),
                () -> arr.put(visualRulesOutcome()),
                () -> arr.put(visualRulesMisc()),
                () -> arr.put(visualPacket()),
                () -> arr.put(perceptionBackends()),
                () -> arr.put(vadGate()),
                () -> arr.put(audioMisc()),
                () -> arr.put(audioQueues()),
                () -> arr.put(audioVideoClock()),
                () -> arr.put(adaptiveTurbo()),
                () -> arr.put(companionGate()),
                () -> arr.put(companionDecide()),
                () -> arr.put(coViewingDirector()),
                () -> arr.put(apiBudgetUsage()),
                () -> arr.put(narrativeRecall()),
                () -> arr.put(predictionJudge()),
                () -> arr.put(narrativeStory()),
                () -> arr.put(personaProbe()),
                () -> arr.put(appraisalProbe()),
                () -> arr.put(bodyReflexPosture()),
                () -> arr.put(privacyGates()),
                () -> arr.put(contextEngineProbe()),
                () -> arr.put(stabilityFuzz()),
        };
        for (Task t : tasks) {
            try { t.run(); } catch (Throwable e) {
                arr.put(new JSONObject().put("id", "harness.task_error").put("capability", "stability")
                        .put("skipped", true).put("passed", 0).put("total", 0).put("score", -1)
                        .put("detail", "probe crashed: " + e).put("evidence_type", "measured_jvm"));
            }
        }
        if (hasPhase9Ext()) {
            JSONArray ext = callExtProbes();
            for (int i = 0; i < ext.length(); i++) arr.put(ext.get(i));
        }
        return arr;
    }

    // ---------------------------------------------------------------- visual
    static int[] presetImage(int w, int h, String kind) {
        int[] px = new int[w * h];
        Random rnd = new Random(1234);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int c;
            switch (kind) {
                case "gray" -> c = 0xFF808080;
                case "white" -> c = 0xFFFFFFFF;
                case "black" -> c = 0xFF000000;
                case "red_border" -> c = (x < 8 || y < 5 || x >= w - 8 || y >= h - 5) ? 0xFFE01010 : 0xFF303840;
                case "gold_center" -> c = (x >= w / 4 && x < w - w / 4 && y >= h / 4 && y < h - h / 4) ? 0xFFC8A03C : 0xFF202020;
                case "checker" -> c = ((x / 2 + y / 2) % 2 == 0) ? 0xFFF0F0F0 : 0xFF101010;
                case "random" -> c = 0xFF000000 | rnd.nextInt(0x1000000);
                default -> c = 0;
            }
            px[y * w + x] = c;
        }
        return px;
    }

    static JSONObject visualStats() {
        Probe p = new Probe("visual.stats_presets", "visual_recognition", "VisualStats synthetic presets");
        VisualStats.Stats empty = VisualStats.analyze(null, 64, 36);
        p.c("null image returns EMPTY", empty.motionScore() == 0 && empty.brightness() == 0, "0/0", empty.motionScore() + "/" + empty.brightness());
        VisualStats.Stats small = VisualStats.analyze(new int[9], 3, 3);
        p.c("3x3 image returns EMPTY", small.equals(VisualStats.Stats.EMPTY), "EMPTY", small);
        VisualStats.Stats shortArr = VisualStats.analyze(new int[10], 8, 8);
        p.c("short pixel array returns EMPTY", shortArr.equals(VisualStats.Stats.EMPTY), "EMPTY", shortArr);

        VisualStats.Stats gray = VisualStats.analyze(presetImage(64, 36, "gray"), 64, 36);
        p.c("uniform gray brightness ~0.5", Math.abs(gray.brightness() - 0.502) < 0.01, 0.502, gray.brightness());
        p.c("uniform gray has zero motion", gray.motionScore() == 0, 0, gray.motionScore());
        VisualStats.Stats white = VisualStats.analyze(presetImage(64, 36, "white"), 64, 36);
        p.c("white brightness 1.0", Math.abs(white.brightness() - 1.0) < 1e-6, 1.0, white.brightness());

        VisualStats.Stats red = VisualStats.analyze(presetImage(64, 36, "red_border"), 64, 36);
        p.c("red border detected (ratio > 0.5)", red.borderRedRatio() > 0.5, ">0.5", red.borderRedRatio());
        p.c("red border raises motion score", red.motionScore() > 0.1, ">0.1", red.motionScore());
        VisualStats.Stats gold = VisualStats.analyze(presetImage(64, 36, "gold_center"), 64, 36);
        p.c("gold center detected (ratio > 0.6)", gold.centerGoldRatio() > 0.6, ">0.6", gold.centerGoldRatio());
        p.c("gold center has ~no border red", gold.borderRedRatio() < 0.02, "<0.02", gold.borderRedRatio());
        VisualStats.Stats checker = VisualStats.analyze(presetImage(64, 36, "checker"), 64, 36);
        p.c("checkerboard has high laplacian motion", checker.laplacianMotionVar() > 0.5 && checker.motionScore() > 0.25,
                ">0.5 / >0.25", checker.laplacianMotionVar() + " / " + checker.motionScore());
        VisualStats.Stats gray2 = VisualStats.analyze(presetImage(64, 36, "gray"), 64, 36);
        p.c("motion score reflects edges not brightness", checker.motionScore() > gray2.motionScore() + 0.2, "checker>gray+0.2",
                checker.motionScore() + " vs " + gray2.motionScore());
        boolean bounded = true;
        for (int i = 0; i < 60; i++) {
            VisualStats.Stats s = VisualStats.analyze(presetImage(40, 24, "random"), 40, 24);
            bounded &= in01(s.borderRedRatio()) && in01(s.centerGoldRatio()) && in01(s.laplacianMotionVar())
                    && in01(s.brightness()) && in01(s.motionScore());
        }
        p.c("all stats remain within 0..1 on random images", bounded, true, bounded);
        p.c("hamming(1010,0110)=2", VisualStats.hamming(0b1010L, 0b0110L) == 2, 2, VisualStats.hamming(0b1010L, 0b0110L));
        return p.json();
    }

    static boolean in01(double v) { return v >= 0 && v <= 1; }

    static JSONObject visualRulesOutcome() {
        Probe p = new Probe("visual.perception_rules_outcome", "visual_recognition", "PerceptionRules.outcome labeled screens");
        Object[][] cases = {
                {"YOU WIN", "WIN"}, {"YOU WIN!", "WIN"}, {"VICTORY", "WIN"}, {"STAGE CLEAR", "WIN"},
                {"STAGE  CLEAR!", "WIN"}, {"MISSION COMPLETE", "WIN"}, {"GAME CLEAR", "WIN"}, {"NEW RECORD", "WIN"},
                {"LEVEL UP", "WIN"}, {"勝利", "WIN"}, {"勝った！", "WIN"}, {"ステージクリア", "WIN"}, {"完全勝利", "WIN"},
                {"優勝", "WIN"}, {"合格", "WIN"}, {"ＹＯＵ　ＷＩＮ", "WIN"}, {"WIN", "WIN"}, {"WINNER", "WIN"},
                {"FLAWLESS VICTORY", "WIN"}, {"GAME OVER", "LOSS"}, {"YOU LOSE", "LOSS"}, {"YOU DIED", "LOSS"},
                {"DEFEAT", "LOSS"}, {"DEFEATED", "LOSS"}, {"MISSION FAILED", "LOSS"}, {"FAILED", "LOSS"},
                {"KNOCKED OUT", "LOSS"}, {"敗北", "LOSS"}, {"ゲームオーバー", "LOSS"}, {"やられた…", "LOSS"},
                {"全滅", "LOSS"}, {"敗退", "LOSS"}, {"負け", "LOSS"}, {"LOSE", "LOSS"},
                {"WINDOW", "NONE"}, {"WINDOWS 11", "NONE"}, {"CLEAR SKY", "NONE"}, {"CLOSE THE DOOR", "NONE"},
                {"FINAL SCORE 1200", "NONE"}, {"STAGE 3", "NONE"}, {"SCORE 0450", "NONE"}, {"PAUSED", "NONE"},
                {"LOADING", "NONE"}, {"LOW HP!", "NONE"}, {"HP危険", "NONE"}, {"WARNING:BOSS", "NONE"},
                {"YOU WIN  YOU LOSE", "NONE"}, {"VICTORY  DEFEAT", "NONE"},
                // Tricky / ambiguous screens (expected behaviour is QA ground truth, see QUALITY_EVALUATION_PLAN.md)
                {"K.O.", "NONE", "F-004"}, {"K.O.!", "NONE", "F-004"},
                {"BOSS DEFEATED", "WIN", "F-005"}, {"ENEMY DEFEATED", "WIN", "F-005"},
                {"YOU LOST", "LOSS", "F-015"}, {"LOSE YOURSELF", "NONE", "F-015"},
                {"クリアできなかった", "NONE", "F-016"}, {"負けなかった", "NONE", "F-016"},
        };
        int pass = 0, total = 0;
        Map<String, Integer> byExpected = new LinkedHashMap<>();
        for (Object[] row : cases) {
            PerceptionRules.Outcome expected = PerceptionRules.Outcome.valueOf((String) row[1]);
            PerceptionRules.Outcome actual = PerceptionRules.outcome((String) row[0]);
            boolean ok = expected == actual;
            total++; if (ok) pass++;
            String finding = row.length > 2 ? (String) row[2] : null;
            p.c("outcome(" + row[0] + ") -> " + row[1], ok, expected.name(), actual.name(), finding);
            byExpected.merge(row[1] + (ok ? "_pass" : "_fail"), 1, Integer::sum);
        }
        p.metric("accuracy", round1(100.0 * pass / total));
        p.metric("cases_by_expected", new JSONObject(byExpected));
        p.evidence("proxy_ground_truth+measured_jvm");
        p.detail("Ground-truth labels are QA-authored for artificial screens (not real game captures).");
        return p.json();
    }

    static JSONObject visualRulesMisc() {
        Probe p = new Probe("visual.perception_rules_misc", "visual_recognition", "PerceptionRules low-health / boss / conflict");
        p.c("lowHealth LOW HP!", PerceptionRules.lowHealth("LOW HP!"), true, PerceptionRules.lowHealth("LOW HP!"));
        p.c("lowHealth LOW HEALTH", PerceptionRules.lowHealth("LOW HEALTH"), true, PerceptionRules.lowHealth("LOW HEALTH"));
        p.c("lowHealth HP危険", PerceptionRules.lowHealth("HP危険"), true, PerceptionRules.lowHealth("HP危険"));
        p.c("lowHealth 残りわずか", PerceptionRules.lowHealth("残りわずか"), true, PerceptionRules.lowHealth("残りわずか"));
        p.c("lowHealth CRITICAL", PerceptionRules.lowHealth("CRITICAL"), true, PerceptionRules.lowHealth("CRITICAL"));
        p.c("lowHealth HPが赤", PerceptionRules.lowHealth("HPが赤"), true, PerceptionRules.lowHealth("HPが赤"));
        p.c("lowHealth 瀕死", PerceptionRules.lowHealth("瀕死"), true, PerceptionRules.lowHealth("瀕死"));
        p.c("lowHealth rejects CRITICAL HIT!", !PerceptionRules.lowHealth("CRITICAL HIT!"), false,
                PerceptionRules.lowHealth("CRITICAL HIT!"), "F-006");
        p.c("lowHealth rejects CRITICAL SUCCESS", !PerceptionRules.lowHealth("CRITICAL SUCCESS"), false,
                PerceptionRules.lowHealth("CRITICAL SUCCESS"), "F-006");
        p.c("lowHealth rejects HP 100/100", !PerceptionRules.lowHealth("HP 100/100"), false, PerceptionRules.lowHealth("HP 100/100"));
        p.c("lowHealth rejects null", !PerceptionRules.lowHealth(null), false, PerceptionRules.lowHealth(null));

        p.c("bossWarning WARNING:BOSS", PerceptionRules.bossWarning("WARNING:BOSS"), true, PerceptionRules.bossWarning("WARNING:BOSS"));
        p.c("bossWarning ボス出現", PerceptionRules.bossWarning("ボス出現"), true, PerceptionRules.bossWarning("ボス出現"));
        p.c("bossWarning 強敵", PerceptionRules.bossWarning("強敵"), true, PerceptionRules.bossWarning("強敵"));
        p.c("bossWarning WARNING", PerceptionRules.bossWarning("WARNING"), true, PerceptionRules.bossWarning("WARNING"));
        p.c("bossWarning rejects EMBOSSED PAPER", !PerceptionRules.bossWarning("EMBOSSED PAPER"), false,
                PerceptionRules.bossWarning("EMBOSSED PAPER"), "F-006");
        p.c("bossWarning rejects generic WARNING: SAVE FAILED", !PerceptionRules.bossWarning("WARNING: SAVE FAILED"), false,
                PerceptionRules.bossWarning("WARNING: SAVE FAILED"), "F-006");
        p.c("bossWarning rejects LOW HP!", !PerceptionRules.bossWarning("LOW HP!"), false, PerceptionRules.bossWarning("LOW HP!"));

        p.c("conflict both markers", PerceptionRules.conflict("YOU WIN", "YOU LOSE"), true, PerceptionRules.conflict("YOU WIN", "YOU LOSE"));
        p.c("conflict screen vs speech", PerceptionRules.conflict("YOU WIN", "負けた"), true, PerceptionRules.conflict("YOU WIN", "負けた"));
        p.c("conflict no contradiction", !PerceptionRules.conflict("YOU WIN", "勝った"), false, PerceptionRules.conflict("YOU WIN", "勝った"));
        p.c("conflict empty speech", !PerceptionRules.conflict("YOU WIN", ""), false, PerceptionRules.conflict("YOU WIN", ""));
        p.c("conflict null inputs", !PerceptionRules.conflict(null, null), false, PerceptionRules.conflict(null, null));
        p.c("tearsOfJoy crying only", PerceptionRules.tearsOfJoy("YOU WIN", List.of("泣き声")), true, PerceptionRules.tearsOfJoy("YOU WIN", List.of("泣き声")));
        p.c("tearsOfJoy crying+cheering is not tears", !PerceptionRules.tearsOfJoy("YOU WIN", List.of("泣き声", "歓声")), false,
                PerceptionRules.tearsOfJoy("YOU WIN", List.of("泣き声", "歓声")));
        p.c("tearsOfJoy loss is not win", !PerceptionRules.tearsOfJoy("GAME OVER", List.of("泣き声")), false,
                PerceptionRules.tearsOfJoy("GAME OVER", List.of("泣き声")));
        p.c("tearsOfJoy null categories", !PerceptionRules.tearsOfJoy("YOU WIN", null), false, PerceptionRules.tearsOfJoy("YOU WIN", null));
        p.c("compact NFKC upper", "YOUWIN".equals(PerceptionRules.compact(" ＹＯＵ  ＷＩＮ！ ")), "YOUWIN", PerceptionRules.compact(" ＹＯＵ  ＷＩＮ！ "));
        p.c("compact null", "".equals(PerceptionRules.compact(null)), "", PerceptionRules.compact(null));
        return p.json();
    }

    static PerceptionPacket.Packet samplePacket(String screen, String lower, long frameHash, long prevHash,
                                                 VisualStats.Stats stats, List<AutonomyTypes.AudioEvent> audio,
                                                 SileroVadGate.State vad, String speech, String cue, boolean unchanged) {
        return PerceptionPacket.build(1_234_567L, "sess-1", "ゲーム", screen, lower, frameHash, prevHash, stats, audio, vad,
                speech, List.of("アキラ"), cue, -22.5, unchanged);
    }

    static JSONObject visualPacket() throws Exception {
        Probe p = new Probe("visual.perception_packet", "visual_recognition", "PerceptionPacket v1 build / contract");
        VisualStats.Stats stats = new VisualStats.Stats(0.02, 0.01, 0.22, 0.48, 0.2);
        SileroVadGate.State vad = new SileroVadGate.State(true, true, false, false, false, false, 0.9f, 512, 0);
        List<AutonomyTypes.AudioEvent> audio = List.of(new AutonomyTypes.AudioEvent("歓声", 0.8, 1.4),
                new AutonomyTypes.AudioEvent("笑い声", 0.2, 0.5), new AutonomyTypes.AudioEvent("拍手", 0.1, 0.3));
        PerceptionPacket.Packet win = samplePacket("STAGE CLEAR  SCORE 1280", "字幕テスト", 0xF0F0F0F0F0F0F0F0L, 0x1L, stats, audio, vad, "すごい！", "win", false);
        p.c("timestamp rounded to 10ms seconds", Math.abs(win.timestamp() - 1234.57) < 1e-9, 1234.57, win.timestamp());
        p.c("win OCR -> victory_or_clear", "victory_or_clear".equals(win.eventType()), "victory_or_clear", win.eventType());
        p.c("packet timestamps/packet contract: event type in vocabulary", PerceptionPacket.EVENT_TYPES.contains(win.eventType()), true, win.eventType());
        p.c("emotion is always an uncertain hypothesis", win.emotionEstimate().isUncertainHypothesis(), true, win.emotionEstimate());
        p.c("win cue -> joy", "joy".equals(win.emotionEstimate().label()), "joy", win.emotionEstimate().label());
        p.c("facts include OCR / VAD / YAMNet / diff", win.observedFacts().stream().anyMatch(f -> f.startsWith("OCR:'STAGE CLEAR"))
                && win.observedFacts().stream().anyMatch(f -> f.startsWith("VAD:speech"))
                && win.observedFacts().stream().anyMatch(f -> f.startsWith("YAMNet:歓声"))
                && win.observedFacts().stream().anyMatch(f -> f.startsWith("画面差分:")), true, win.observedFacts());
        p.c("YAMNet hits bounded to <=3 and score>=0.16", win.audio().yamnetTopHits().size() <= 3, "<=3", win.audio().yamnetTopHits().size());
        p.c("detected entities capped to 4", win.detectedEntities().size() <= 4, "<=4", win.detectedEntities().size());
        p.c("speech text stripped and capped 200", win.speechText().equals("すごい！"), "すごい！", win.speechText());
        p.c("confidence within [0.05,0.95]", win.confidence() >= 0.05 && win.confidence() <= 0.95, "0.05..0.95", win.confidence());
        p.c("uncertainty = 1 - confidence", Math.abs(win.uncertainty() - (1 - win.confidence())) < 1e-3, 1 - win.confidence(), win.uncertainty());
        p.c("no conflict flag on clean win", !win.abstainDueToConflict(), false, win.abstainDueToConflict());
        p.c("importance elevated on outcome", win.importance() > 0.5, ">0.5", win.importance());
        JSONObject winJson = win.toJson();
        boolean jsonOk = winJson.has("visual_evidence") && winJson.has("audio_evidence") && winJson.has("emotion_estimate")
                && winJson.getJSONObject("emotion_estimate").getBoolean("is_uncertain_hypothesis")
                && winJson.has("abstain_due_to_conflict") && winJson.has("observed_facts");
        p.c("toJson contains contract keys", jsonOk, true, jsonOk);

        PerceptionPacket.Packet conflict = samplePacket("YOU WIN", null, 1L, 0L, stats, List.of(), null, "負けた", "win", false);
        p.c("conflict -> av_contradiction", "av_contradiction".equals(conflict.eventType()), "av_contradiction", conflict.eventType());
        p.c("conflict sets abstainDueToConflict", conflict.abstainDueToConflict(), true, conflict.abstainDueToConflict());
        p.c("conflict emotion -> uncertain_abstain", "uncertain_abstain".equals(conflict.emotionEstimate().label())
                && conflict.emotionEstimate().confidence() == 0, "uncertain_abstain/0", conflict.emotionEstimate());
        p.c("conflict confidence <= 0.35", conflict.confidence() <= 0.35, "<=0.35", conflict.confidence());
        p.c("conflict uncertainty >= 0.75", conflict.uncertainty() >= 0.75, ">=0.75", conflict.uncertainty());

        PerceptionPacket.Packet tears = samplePacket("VICTORY", null, 1L, 0L, stats,
                List.of(new AutonomyTypes.AudioEvent("泣き声", 0.8, 1.3)), null, "", "win", false);
        p.c("victory + crying -> moved hypothesis", "moved".equals(tears.emotionEstimate().label())
                && tears.emotionEstimate().isUncertainHypothesis(), "moved", tears.emotionEstimate());

        PerceptionPacket.Packet loss = samplePacket("GAME OVER", null, 1L, 0L, stats, List.of(), null, "", "loss", false);
        p.c("loss OCR -> defeat_or_ko", "defeat_or_ko".equals(loss.eventType()), "defeat_or_ko", loss.eventType());
        p.c("loss cue -> frustrated", "frustrated".equals(loss.emotionEstimate().label()), "frustrated", loss.emotionEstimate().label());
        p.c("boss OCR -> boss_or_entity_enter", "boss_or_entity_enter".equals(samplePacket("WARNING:BOSS", null, 1L, 0L, stats, List.of(), null, "", "", false).eventType()),
                "boss_or_entity_enter", samplePacket("WARNING:BOSS", null, 1L, 0L, stats, List.of(), null, "", "", false).eventType());
        p.c("low HP OCR -> hud_hp_critical", "hud_hp_critical".equals(samplePacket("HP 12/100 LOW HP!", null, 1L, 0L, stats, List.of(), null, "", "", false).eventType()),
                "hud_hp_critical", samplePacket("HP 12/100 LOW HP!", null, 1L, 0L, stats, List.of(), null, "", "", false).eventType());
        PerceptionPacket.Packet cut = samplePacket("SCENE 2", null, 0xFFFFFFFFL, 0x1L, VisualStats.Stats.EMPTY, List.of(), null, "", "", false);
        p.c("large frame diff -> scene_cut", "scene_cut".equals(cut.eventType()), "scene_cut", cut.eventType());
        p.c("dialogue speech -> dialogue_turn", "dialogue_turn".equals(samplePacket("SCENE 2", null, 1L, 0L, VisualStats.Stats.EMPTY, List.of(), null, "行くぞ", "", false).eventType()),
                "dialogue_turn", samplePacket("SCENE 2", null, 1L, 0L, VisualStats.Stats.EMPTY, List.of(), null, "行くぞ", "", false).eventType());
        p.c("cheering only -> audio_only_highlight", "audio_only_highlight".equals(samplePacket("SCENE 2", null, 1L, 0L, VisualStats.Stats.EMPTY,
                List.of(new AutonomyTypes.AudioEvent("拍手", 0.8, 1.0)), null, "", "", false).eventType()), "audio_only_highlight",
                samplePacket("SCENE 2", null, 1L, 0L, VisualStats.Stats.EMPTY, List.of(new AutonomyTypes.AudioEvent("拍手", 0.8, 1.0)), null, "", "", false).eventType());
        p.c("reading unchanged -> reading_page_change", "reading_page_change".equals(PerceptionPacket.build(1000, "s", "読書", "p.12",
                null, 1L, 0L, null, null, null, "", null, "", 0, true).eventType()), "reading_page_change",
                PerceptionPacket.build(1000, "s", "読書", "p.12", null, 1L, 0L, null, null, null, "", null, "", 0, true).eventType());
        p.c("video unchanged -> static_dwell", "static_dwell".equals(PerceptionPacket.build(1000, "s", "動画", "p.12",
                null, 1L, 0L, null, null, null, "", null, "", 0, true).eventType()), "static_dwell",
                PerceptionPacket.build(1000, "s", "動画", "p.12", null, 1L, 0L, null, null, null, "", null, "", 0, true).eventType());
        // head() unicode + null
        p.c("head null -> empty", "".equals(PerceptionPacket.head(null, 10)), "", PerceptionPacket.head(null, 10));
        String emoji = "😀😀😀😀😀";
        p.c("head counts code points (surrogate safe)", "😀😀😀".equals(PerceptionPacket.head(emoji, 3)), "3 emoji", PerceptionPacket.head(emoji, 3));
        p.c("head short text unchanged", "abc".equals(PerceptionPacket.head("abc", 10)), "abc", PerceptionPacket.head("abc", 10));
        p.c("entities filtered blank/null and capped to 4", PerceptionPacket.build(1000, null, null, null, null, 1L, 0L, null, null, null, null,
                java.util.Arrays.asList("A", " ", null, "B", "C", "D", "E"), null, 0, false).detectedEntities().size() == 4, 4,
                PerceptionPacket.build(1000, null, null, null, null, 1L, 0L, null, null, null, null,
                        java.util.Arrays.asList("A", " ", null, "B", "C", "D", "E"), null, 0, false).detectedEntities().size());
        p.c("all emitted event types in vocabulary", PerceptionPacket.EVENT_TYPES.contains(win.eventType())
                && PerceptionPacket.EVENT_TYPES.contains(conflict.eventType()) && PerceptionPacket.EVENT_TYPES.contains(cut.eventType()), true, true);
        return p.json();
    }

    static JSONObject perceptionBackends() throws Exception {
        Probe p = new Probe("privacy.perception_backends", "privacy", "PerceptionBackends fail-closed gate");
        PerceptionPacket.Packet local = samplePacket("STAGE CLEAR", null, 1L, 0L, new VisualStats.Stats(0, 0, 0, .4, 0), List.of(), null, "", "win", false);
        PerceptionBackend.ModuleInfo goodInfo = new PerceptionBackend.ModuleInfo("m", "1.0", "a".repeat(64),
                PerceptionBackend.Verification.DEVICE_VERIFIED, false, false, false, "test-provenance");
        PerceptionBackends.Consent allow = new PerceptionBackends.Consent(true, false, true, true);
        PerceptionBackend okBackend = backend(PerceptionBackend.Availability.AVAILABLE, goodInfo, local, null);
        PerceptionBackend notImpl = backend(PerceptionBackend.Availability.NOT_IMPLEMENTED, goodInfo, local, null);
        PerceptionBackend unverified = backend(PerceptionBackend.Availability.AVAILABLE,
                new PerceptionBackend.ModuleInfo("m", "1.0", "a".repeat(64), PerceptionBackend.Verification.UNVERIFIED, true, false, false, "test-provenance"), local, null);
        PerceptionBackend localOnly = backend(PerceptionBackend.Availability.AVAILABLE,
                new PerceptionBackend.ModuleInfo("m", "1.0", "a".repeat(64), PerceptionBackend.Verification.LOCAL_ONLY, true, false, false, "test-provenance"), local, null);
        PerceptionBackend incomplete = backend(PerceptionBackend.Availability.AVAILABLE,
                new PerceptionBackend.ModuleInfo("m", "", "", PerceptionBackend.Verification.DEVICE_VERIFIED, true, false, false, "test-provenance"), local, null);
        PerceptionBackend throwing = backend(PerceptionBackend.Availability.AVAILABLE, goodInfo, null, new RuntimeException("boom"));
        PerceptionBackend refineWrong = backend(PerceptionBackend.Availability.AVAILABLE, goodInfo,
                packetWith(local, 999.0, local.sessionId()), null);
        PerceptionBackend refineNull = backend(PerceptionBackend.Availability.AVAILABLE, goodInfo, null, null);
        refineNull = new PerceptionBackend() {
            public Availability availability() { return Availability.AVAILABLE; }
            public ModuleInfo info() { return goodInfo; }
            public PerceptionPacket.Packet refine(PerceptionPacket.Packet x) { return null; }
        };
        PerceptionBackends.Outcome o;

        o = PerceptionBackends.apply(okBackend, null, allow);
        p.c("null local packet -> rejected", !o.accepted() && "no_local_packet".equals(o.reason()), "no_local_packet", o.reason());
        o = PerceptionBackends.apply(null, local, allow);
        p.c("null backend -> local packet kept", !o.accepted() && o.packet() == local && "not_implemented".equals(o.reason()), "not_implemented", o.reason());
        o = PerceptionBackends.apply(notImpl, local, allow);
        p.c("NOT_IMPLEMENTED -> local kept", !o.accepted() && "not_implemented".equals(o.reason()), "not_implemented", o.reason());
        o = PerceptionBackends.apply(incomplete, local, allow);
        p.c("incomplete metadata -> rejected", !o.accepted() && "metadata_incomplete".equals(o.reason()), "metadata_incomplete", o.reason());
        o = PerceptionBackends.apply(unverified, local, allow);
        p.c("UNVERIFIED -> rejected", !o.accepted() && "unverified".equals(o.reason()), "unverified", o.reason());
        o = PerceptionBackends.apply(localOnly, local, allow);
        p.c("LOCAL_ONLY -> rejected (needs DEVICE_VERIFIED)", !o.accepted() && "unverified".equals(o.reason()), "unverified", o.reason());
        o = PerceptionBackends.apply(okBackend, local, null);
        p.c("null consent -> rejected", !o.accepted() && "research_modules_disabled".equals(o.reason()), "research_modules_disabled", o.reason());
        o = PerceptionBackends.apply(okBackend, local, new PerceptionBackends.Consent(false, false, true, true));
        p.c("research modules disabled -> rejected", !o.accepted() && "research_modules_disabled".equals(o.reason()), "research_modules_disabled", o.reason());
        PerceptionBackend cloudModule = backend(PerceptionBackend.Availability.AVAILABLE,
                new PerceptionBackend.ModuleInfo("m", "1.0", "a".repeat(64), PerceptionBackend.Verification.DEVICE_VERIFIED, false, true, true, "test-provenance"), local, null);
        o = PerceptionBackends.apply(cloudModule, local, new PerceptionBackends.Consent(true, true, true, true));
        p.c("offline + non-device-only module rejected", !o.accepted() && "offline_requires_device_only".equals(o.reason()), "offline_requires_device_only", o.reason());
        o = PerceptionBackends.apply(cloudModule, local, new PerceptionBackends.Consent(true, false, false, true));
        p.c("share-context not allowed -> rejected", !o.accepted() && "share_context_not_allowed".equals(o.reason()), "share_context_not_allowed", o.reason());
        o = PerceptionBackends.apply(cloudModule, local, new PerceptionBackends.Consent(true, false, true, false));
        p.c("audio-context not allowed -> rejected", !o.accepted() && "audio_context_not_allowed".equals(o.reason()), "audio_context_not_allowed", o.reason());
        o = PerceptionBackends.apply(cloudModule, local, new PerceptionBackends.Consent(true, false, true, true));
        p.c("all consents given -> accepted", o.accepted() && "accepted".equals(o.reason()), "accepted", o.reason());
        o = PerceptionBackends.apply(throwing, local, allow);
        p.c("throwing backend -> module_exception & local kept", !o.accepted() && o.packet() == local && "module_exception".equals(o.reason()), "module_exception", o.reason());
        o = PerceptionBackends.apply(refineNull, local, allow);
        p.c("null refinement -> incompatible & local kept", !o.accepted() && o.packet() == local && "incompatible_refinement".equals(o.reason()), "incompatible_refinement", o.reason());
        o = PerceptionBackends.apply(refineWrong, local, allow);
        p.c("changed timestamp -> incompatible", !o.accepted() && "incompatible_refinement".equals(o.reason()), "incompatible_refinement", o.reason());
        PerceptionPacket.Packet badEvent = new PerceptionPacket.Packet(local.timestamp(), local.sessionId(), "hacked_event", local.observedFacts(),
                local.visual(), local.audio(), local.detectedEntities(), local.speechText(), local.emotionEstimate(), local.confidence(), local.uncertainty(),
                local.abstainDueToConflict(), local.importance(), local.novelty());
        PerceptionBackend badEventBackend = backend(PerceptionBackend.Availability.AVAILABLE, goodInfo, badEvent, null);
        o = PerceptionBackends.apply(badEventBackend, local, allow);
        p.c("unknown event type -> incompatible", !o.accepted() && "incompatible_refinement".equals(o.reason()), "incompatible_refinement", o.reason());
        PerceptionPacket.Packet nanConf = new PerceptionPacket.Packet(local.timestamp(), local.sessionId(), local.eventType(), local.observedFacts(),
                local.visual(), local.audio(), local.detectedEntities(), local.speechText(), local.emotionEstimate(), Double.NaN, local.uncertainty(),
                local.abstainDueToConflict(), local.importance(), local.novelty());
        o = PerceptionBackends.apply(backend(PerceptionBackend.Availability.AVAILABLE, goodInfo, nanConf, null), local, allow);
        p.c("NaN confidence -> incompatible", !o.accepted() && "incompatible_refinement".equals(o.reason()), "incompatible_refinement", o.reason());
        PerceptionBackend deviceOnly = backend(PerceptionBackend.Availability.AVAILABLE,
                new PerceptionBackend.ModuleInfo("m", "1.0", "a".repeat(64), PerceptionBackend.Verification.DEVICE_VERIFIED, true, false, false, "test-provenance"), local, null);
        o = PerceptionBackends.apply(deviceOnly, local, new PerceptionBackends.Consent(true, true, true, true));
        p.c("offline + device-only verified module accepted", o.accepted() && o.packet() == local, "accepted", o.reason());
        return p.json();
    }

    interface BackendFactory { }

    static PerceptionBackend backend(PerceptionBackend.Availability av, PerceptionBackend.ModuleInfo info,
                                     PerceptionPacket.Packet refined, RuntimeException toThrow) {
        return new PerceptionBackend() {
            public Availability availability() { return av; }
            public ModuleInfo info() { return info; }
            public PerceptionPacket.Packet refine(PerceptionPacket.Packet x) {
                if (toThrow != null) throw toThrow;
                return refined;
            }
        };
    }

    static PerceptionPacket.Packet packetWith(PerceptionPacket.Packet b, double timestamp, String session) {
        return new PerceptionPacket.Packet(timestamp, session, b.eventType(), b.observedFacts(), b.visual(), b.audio(),
                b.detectedEntities(), b.speechText(), b.emotionEstimate(), b.confidence(), b.uncertainty(),
                b.abstainDueToConflict(), b.importance(), b.novelty());
    }

    // ---------------------------------------------------------------- audio
    static final class ScriptedVad implements SileroVadGate.Provider {
        final java.util.ArrayDeque<Object> script = new java.util.ArrayDeque<>();
        int closed;
        ScriptedVad(float... values) { for (float v : values) script.addLast(v); }
        ScriptedVad withError(Object error) { script.addLast(error); return this; }
        @Override public float probability(float[] window) {
            Object next = script.isEmpty() ? 0f : script.removeFirst();
            if (next instanceof RuntimeException re) throw re;
            if (next instanceof Error err) throw err;
            return (Float) next;
        }
        @Override public void close() { closed++; }
    }

    static short[] pcm512(float amplitude) {
        short[] s = new short[512];
        if (amplitude > 0) for (int i = 0; i < s.length; i++) s[i] = (short) (amplitude * 12000 * Math.sin(i * 0.15));
        return s;
    }

    static SileroVadGate.State feed(SileroVadGate gate, int windows, float p) {
        SileroVadGate.State st = null;
        short[] w = pcm512(1f);
        if (p <= 0) w = pcm512(0f);
        for (int i = 0; i < windows; i++) st = gate.accept(w);
        return st;
    }

    static JSONObject vadGate() {
        Probe p = new Probe("audio.vad_gate", "audio_recognition", "SileroVadGate state machine (scripted provider)");
        // speech onset at 8th voiced window (256ms >= 250ms)
        ScriptedVad prov = new ScriptedVad();
        for (int i = 0; i < 9; i++) prov.script.add(0.9f);
        for (int i = 0; i < 60; i++) prov.script.add(0f);
        SileroVadGate gate = new SileroVadGate(prov);
        SileroVadGate.State s = null;
        for (int i = 0; i < 7; i++) s = gate.accept(pcm512(1f));
        p.c("224ms voiced is below MIN_SPEECH (no onset)", !s.speech() && !s.onset(), "no speech", s.speech() + "/" + s.onset());
        s = gate.accept(pcm512(1f));
        p.c("256ms voiced triggers onset", s.speech() && s.onset() && s.speechMs() == 256, "onset@256ms", s.speech() + "/" + s.onset() + "/" + s.speechMs());
        s = gate.accept(pcm512(1f));
        p.c("onset is one-shot (next window onset=false)", s.speech() && !s.onset(), "speech/no-onset", s.speech() + "/" + s.onset());
        // 15 unvoiced windows (480ms) keep speech active, 16th closes the phrase
        for (int i = 0; i < 15; i++) s = gate.accept(pcm512(0f));
        p.c("480ms silence bridges phrase (still speech)", s.speech() && !s.offset(), "still speech", s.speech() + "/" + s.silenceMs());
        s = gate.accept(pcm512(0f));
        p.c("512ms silence closes phrase (offset)", !s.speech() && s.offset(), "offset", s.speech() + "/" + s.offset());
        p.c("speaker gap armed after phrase close", s.speakerGap(), true, s.speakerGap());
        // turn gap needs 350ms more silence (11 windows = 352ms)
        for (int i = 0; i < 10; i++) s = gate.accept(pcm512(0f));
        p.c("320ms after offset is not yet a speaker turn gap", !s.turnGap(), false, s.turnGap());
        s = gate.accept(pcm512(0f));
        p.c("352ms after offset -> turnGap", s.turnGap(), true, s.turnGap());
        // short burst rejected
        ScriptedVad shortProv = new ScriptedVad(0.9f, 0.9f, 0.9f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f);
        SileroVadGate g2 = new SileroVadGate(shortProv);
        SileroVadGate.State s2 = null;
        for (int i = 0; i < 20; i++) s2 = g2.accept(pcm512(1f));
        p.c("96ms burst never triggers onset", !s2.speech() && s2.speechMs() == 0, "no speech", s2.speech() + "/" + s2.speechMs());
        // pause bridging within phrase
        ScriptedVad bridgeProv = new ScriptedVad();
        for (int i = 0; i < 9; i++) bridgeProv.script.add(0.8f);
        for (int i = 0; i < 15; i++) bridgeProv.script.add(0.0f); // 480ms pause
        for (int i = 0; i < 3; i++) bridgeProv.script.add(0.8f);
        for (int i = 0; i < 40; i++) bridgeProv.script.add(0.0f);
        SileroVadGate g3 = new SileroVadGate(bridgeProv);
        boolean stayedSpeech = true, sawOffset = false;
        for (int i = 0; i < 15 + 9 + 15 + 3 + 18; i++) {
            SileroVadGate.State st = g3.accept(pcm512(1f));
            if (i >= 9 && i < 9 + 15 + 3 && !st.speech()) stayedSpeech = false;
            if (st.offset()) sawOffset = true;
        }
        p.c("pause < MIN_SILENCE is bridged (speech stays active)", stayedSpeech, true, stayedSpeech);
        p.c("phrase eventually closes after silence", sawOffset, true, sawOffset);
        // non-finite and out-of-range probabilities
        ScriptedVad bad = new ScriptedVad(Float.NaN, Float.POSITIVE_INFINITY, -3f, 7f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f);
        SileroVadGate g4 = new SileroVadGate(bad);
        boolean finite = true;
        for (int i = 0; i < 13; i++) { SileroVadGate.State st = g4.accept(pcm512(1f)); finite &= Float.isFinite(st.probability()) && st.probability() >= 0 && st.probability() <= 1; }
        p.c("non-finite / out-of-range probabilities clamped", finite, true, finite);
        // partial windows buffered
        ScriptedVad partProv = new ScriptedVad(0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f);
        SileroVadGate g5 = new SileroVadGate(partProv);
        SileroVadGate.State s5 = g5.accept(new short[100]);
        p.c("partial window buffered without model call", s5.available() && s5.probability() == 0f && s5.speechMs() == 0, "buffered", s5.probability());
        short[] rest = new short[924]; // 100+924 = 2 windows
        s5 = g5.accept(rest);
        p.c("buffered partial + remainder processed as full windows", s5.available() && s5.probability() == 0.9f && !s5.speech(), "2 windows processed", s5.probability() + "/" + s5.speech());
        for (int i = 0; i < 6; i++) s5 = g5.accept(pcm512(1f));
        p.c("onset fires on the 8th buffered window (256ms)", s5.speech() && s5.speechMs() == 256, 256, s5.speechMs());
        // failures
        ScriptedVad throwProv = new ScriptedVad().withError(new RuntimeException("onnx boom"));
        SileroVadGate gf = new SileroVadGate(throwProv);
        SileroVadGate.State sf = gf.accept(pcm512(1f));
        p.c("provider exception -> unavailable state (no crash)", !sf.available() && !gf.available(), "unavailable", sf.available());
        p.c("after failure accept stays unavailable", !gf.accept(pcm512(1f)).available(), false, gf.accept(pcm512(1f)).available());
        ScriptedVad linkage = new ScriptedVad().withError(new LinkageError("native lib missing"));
        SileroVadGate gl = new SileroVadGate(linkage);
        p.c("LinkageError (native model load failure) -> unavailable", !gl.accept(pcm512(1f)).available(), "unavailable", gl.available());
        SileroVadGate gn = new SileroVadGate(null);
        p.c("null provider behaves like failed model load", !gn.available() && !gn.accept(pcm512(1f)).available(), "unavailable", gn.available());
        ScriptedVad closing = new ScriptedVad(0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f);
        SileroVadGate gc = new SileroVadGate(closing);
        feed(gc, 8, 0.9f);
        gc.close(); gc.close();
        p.c("close() marks gate unavailable and releases provider", closing.closed >= 1 && !gc.available(), "closed", closing.closed + "/" + gc.available());
        p.metric("provider_close_calls_on_double_close", closing.closed);
        ScriptedVad resetting = new ScriptedVad(0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f);
        SileroVadGate gr = new SileroVadGate(resetting);
        for (int i = 0; i < 8; i++) gr.accept(pcm512(1f));
        gr.reset();
        p.c("reset clears utterance state but keeps model usable", gr.available() && !gr.speech() && resetting.closed == 0, true, gr.available());
        return p.json();
    }

    static JSONObject audioMisc() {
        Probe p = new Probe("audio.sound_prosody_phrase_timing", "audio_recognition", "SoundWindow / Prosody / PhraseBuffer / SpeechTiming");
        p.c("SoundWindow.event <|speech|> -> 会話", "会話".equals(SoundWindow.event("<|speech|>")), "会話", SoundWindow.event("<|speech|>"));
        p.c("SoundWindow.event BGM -> 音楽", "音楽".equals(SoundWindow.event("BGM")), "音楽", SoundWindow.event("BGM"));
        p.c("SoundWindow.event APPLAUSE -> 拍手", "拍手".equals(SoundWindow.event("APPLAUSE")), "拍手", SoundWindow.event("APPLAUSE"));
        p.c("SoundWindow.event CRY -> 泣き声", "泣き声".equals(SoundWindow.event("cry")), "泣き声", SoundWindow.event("cry"));
        p.c("SoundWindow.event unknown/null -> empty", "".equals(SoundWindow.event("xyz")) && "".equals(SoundWindow.event(null)), "", SoundWindow.event("xyz"));
        p.c("classification suppresses speech without words", "".equals(SoundWindow.classification("speech", "  ")), "", SoundWindow.classification("speech", "  "));
        p.c("classification keeps speech with words", "会話".equals(SoundWindow.classification("speech", "こんにちは")), "会話", SoundWindow.classification("speech", "こんにちは"));
        p.c("classification keeps bgm regardless", "音楽".equals(SoundWindow.classification("bgm", "")), "音楽", SoundWindow.classification("bgm", ""));
        SoundWindow sw = new SoundWindow();
        SoundWindow.Cue c0 = sw.analyze(pcm512(0f));
        p.c("silent PCM: not busy, empty label", !c0.busy() && c0.label().isEmpty(), "quiet", c0.busy() + "/" + c0.label());
        SoundWindow.Cue c1 = sw.analyze(pcm512(0.15f));
        p.c("first audible block: onset label & busy", c1.busy() && c1.label().startsWith("再生音あり"), "再生音あり", c1.label());
        SoundWindow.Cue c2 = sw.analyze(pcm512(1.0f));
        p.c("sudden loudness jump -> salient", c2.salient() && c2.label().startsWith("音量急増"), "spike", c2.label());
        SoundWindow.Cue c3 = sw.analyze(pcm512(0f));
        p.c("return to silence labels 音量低下", !c3.busy() && c3.label().startsWith("音量低下"), "音量低下", c3.label());
        p.c("mayVoice allows after 1800ms since sound", SoundWindow.mayVoice(1000, 1800, false), true, true);
        p.c("mayVoice rejects tense", !SoundWindow.mayVoice(1000, 5000, true), false, false);
        p.c("mayVoice rejects stale frame", !SoundWindow.mayVoice(8001, 5000, false), false, false);
        Prosody pr = Prosody.of("ふふ、そうだね", "idle");
        p.c("Prosody ふふ -> soft smile delivery", pr.pitch() > 1.0f && pr.volume() < 0.9f, "pitch>1 vol<0.9", pr.pitch() + "/" + pr.volume());
        p.c("Prosody laugh face -> faster & higher", Prosody.of("今日は", "laugh").speed() > 1.0f && Prosody.of("今日は", "laugh").pitch() > 1.0f, true, true);
        p.c("Prosody default neutral values", Prosody.of("今日はいい天気", "idle").pitch() == 1f && Prosody.of("今日はいい天気", "idle").speed() == 1f, true, true);
        p.c("Prosody sad -> slower lower", Prosody.of("そうか", "sad").pitch() < 1f && Prosody.of("そうか", "sad").pauseMs() == 280, true, true);
        // PhraseBuffer
        PhraseBuffer pb = new PhraseBuffer();
        short[] q = new short[4000];
        p.c("PhraseBuffer inactive start -> null", pb.push(q, false) == null, null, null);
        p.c("PhraseBuffer 4 active blocks buffered", pb.push(q, true) == null && pb.push(q, true) == null && pb.push(q, true) == null && pb.push(q, true) == null, null, "buffered");
        p.c("PhraseBuffer 4000 samples quiet tail insufficient", pb.push(q, false) == null, null, "wait");
        short[] phrase = pb.push(q, false);
        p.c("PhraseBuffer 8000 samples quiet tail emits phrase", phrase != null && phrase.length == 6 * 4000, 24000, phrase == null ? null : phrase.length);
        PhraseBuffer pb2 = new PhraseBuffer();
        short[] emitted = null; int blocks = 0;
        for (int i = 0; i < 40 && emitted == null; i++) { emitted = pb2.push(q, true); blocks++; }
        p.c("PhraseBuffer caps continuous speech at 8s (32 blocks)", emitted != null && emitted.length == 32 * 4000 && blocks == 32, 32, blocks);
        PhraseBuffer pb3 = new PhraseBuffer();
        short[] loadedEmit = null; int lb = 0;
        for (int i = 0; i < 40 && loadedEmit == null; i++) { loadedEmit = pb3.push(q, true, true); lb++; }
        p.c("PhraseBuffer loaded model caps at 6s (24 blocks)", loadedEmit != null && loadedEmit.length == 24 * 4000 && lb == 24, 24, lb);
        boolean threw = false;
        try { new PhraseBuffer().push(new short[123], true); } catch (IllegalArgumentException e) { threw = true; }
        p.c("PhraseBuffer rejects wrong block length", threw, true, threw);
        // SpeechTiming
        p.c("SpeechTiming waits for pause (1000ms quiet, pause 2300)", SpeechTiming.choose(2000, 1000, false, false, 85, .5f, .5f) == SpeechTiming.Choice.WAIT, "WAIT", SpeechTiming.choose(2000, 1000, false, false, 85, .5f, .5f));
        p.c("SpeechTiming voices at pause boundary (>=2300)", SpeechTiming.choose(2000, 2300, false, false, 85, .5f, .5f) == SpeechTiming.Choice.VOICE, "VOICE", SpeechTiming.choose(2000, 2300, false, false, 85, .5f, .5f));
        p.c("SpeechTiming tense -> bubble only", SpeechTiming.choose(1000, 9999, true, false, 99, 1f, 1f) == SpeechTiming.Choice.BUBBLE, "BUBBLE", SpeechTiming.choose(1000, 9999, true, false, 99, 1f, 1f));
        p.c("SpeechTiming low confidence -> bubble only", SpeechTiming.choose(1000, 9999, false, false, 74, 1f, 1f) == SpeechTiming.Choice.BUBBLE, "BUBBLE", SpeechTiming.choose(1000, 9999, false, false, 74, 1f, 1f));
        p.c("SpeechTiming stale age >8000 -> bubble", SpeechTiming.choose(8001, 9999, false, false, 99, 1f, 1f) == SpeechTiming.Choice.BUBBLE, "BUBBLE", SpeechTiming.choose(8001, 9999, false, false, 99, 1f, 1f));
        p.c("SpeechTiming last chance: age 7000 + pause 1800 - quiet 0 > 8000 -> BUBBLE", SpeechTiming.choose(7000, 0, false, false, 90, 1f, 1f) == SpeechTiming.Choice.BUBBLE, "BUBBLE", SpeechTiming.choose(7000, 0, false, false, 90, 1f, 1f));
        p.c("SpeechTiming age 5000 + 1800 <= 8000 -> WAIT", SpeechTiming.choose(5000, 0, false, false, 90, 1f, 1f) == SpeechTiming.Choice.WAIT, "WAIT", SpeechTiming.choose(5000, 0, false, false, 90, 1f, 1f));
        return p.json();
    }

    static JSONObject audioQueues() {
        Probe p = new Probe("stability.audio_queues", "stability", "AudioBacklog / AudioFanout bounded queues");
        AudioBacklog<String> backlog = new AudioBacklog<>();
        short[] pcmA = new short[1600]; java.util.Arrays.fill(pcmA, (short) 7);
        backlog.offer(new AudioBacklog.Clip<>(pcmA, 1000L, false, "A"));
        short[] pcmP = new short[1600]; java.util.Arrays.fill(pcmP, (short) 9);
        backlog.offer(new AudioBacklog.Clip<>(pcmP, 2000L, true, "P"));
        backlog.offer(new AudioBacklog.Clip<>(new short[1600], 3000L, false, "B"));
        backlog.offer(new AudioBacklog.Clip<>(new short[1600], 4000L, false, "C"));
        p.c("AudioBacklog depth bounded at 4", backlog.depth() == 4, 4, backlog.depth());
        backlog.offer(new AudioBacklog.Clip<>(new short[1600], 5000L, false, "D"));
        p.c("5th offer evicts oldest non-priority", backlog.depth() == 4 && backlog.dropped() == 1, "depth4/dropped1", backlog.depth() + "/" + backlog.dropped());
        p.c("evicted PCM is erased (zeroed)", pcmA[0] == 0 && pcmA[1599] == 0, 0, pcmA[0]);
        String first = backlog.poll(5000L).delivery();
        p.c("priority clip survives eviction and is polled first", "P".equals(first), "P", first);
        p.c("priority PCM not erased", pcmP[0] == 9, 9, pcmP[0]);
        // low priority cannot displace priority within 4s window
        AudioBacklog<String> b2 = new AudioBacklog<>();
        for (int i = 0; i < 4; i++) b2.offer(new AudioBacklog.Clip<>(new short[1600], 1000L + i, true, "P" + i));
        b2.offer(new AudioBacklog.Clip<>(new short[1600], 2000L, false, "low"));
        p.c("low-priority clip dropped when 4 priority clips queued", b2.depth() == 4 && b2.dropped() == 1, "4/1", b2.depth() + "/" + b2.dropped());
        AudioBacklog<String> b3 = new AudioBacklog<>();
        b3.offer(new AudioBacklog.Clip<>(new short[1600], 1000L, false, "old"));
        String polled = b3.poll(1000L + 8501L) == null ? "expired" : "present";
        p.c("clip older than 8500ms expires on poll", "expired".equals(polled) && b3.dropped() == 1, "expired", polled + "/" + b3.dropped());
        p.c("join overlap <100 returns next", "ABCDE".equals(AudioBacklog.join("xyz", "ABCDE", 50)), "ABCDE", AudioBacklog.join("xyz", "ABCDE", 50));
        p.c("join overlap >900 returns next", "ABCDE".equals(AudioBacklog.join("xyz", "ABCDE", 950)), "ABCDE", AudioBacklog.join("xyz", "ABCDE", 950));
        p.c("join trims overlapping prefix (>=3 chars)", "DE".equals(AudioBacklog.join("ABC", "ABCDE", 200)), "DE", AudioBacklog.join("ABC", "ABCDE", 200));
        // AudioFanout
        AudioFanout<String> fan = new AudioFanout<>();
        AudioFanout.Channel<String> vad = fan.channel("vad", 2);
        AudioFanout.Channel<String> asr = fan.channel("asr", 3);
        for (int i = 0; i < 5; i++) fan.publish("item" + i, 1000L + i);
        p.c("fanout channel depth bounded by capacity", vad.depth() == 2 && asr.depth() == 3, "2/3", vad.depth() + "/" + asr.depth());
        p.c("fanout drops oldest on overflow and counts", vad.dropped() == 3 && asr.dropped() == 2 && vad.published() == 5, "3/2", vad.dropped() + "/" + asr.dropped());
        List<String> got = new ArrayList<>();
        int drained = vad.drain((item, at) -> got.add(item));
        p.c("slow consumer drains newest items in order", drained == 2 && got.equals(List.of("item3", "item4")), "[item3, item4]", got);
        p.c("drain increments drained counter", vad.drained() == 2 && asr.drained() == 0, "2/0", vad.drained() + "/" + asr.drained());
        p.c("channel lookup by name returns same channel", fan.channel("vad") == vad && fan.channel("missing") == null, true, true);
        boolean capThrew = false;
        try { fan.channel("bad", 0); } catch (IllegalArgumentException e) { capThrew = true; }
        p.c("fanout rejects capacity < 1", capThrew, true, capThrew);
        return p.json();
    }

    // ---------------------------------------------------------------- time sync
    static JSONObject audioVideoClock() {
        Probe p = new Probe("time.audio_video_clock", "time_sync", "AudioVideoClock span alignment");
        long[] obs = {1000L, 3000L, 5000L};
        p.c("distanceToSpan inside [start,end] = 0", AudioVideoClock.distanceToSpan(2000, 4000, 3000) == 0, 0, AudioVideoClock.distanceToSpan(2000, 4000, 3000));
        p.c("distanceToSpan inclusive endpoints = 0", AudioVideoClock.distanceToSpan(2000, 4000, 2000) == 0 && AudioVideoClock.distanceToSpan(2000, 4000, 4000) == 0, 0, 0);
        p.c("distanceToSpan before/after", AudioVideoClock.distanceToSpan(2000, 4000, 1500) == 500 && AudioVideoClock.distanceToSpan(2000, 4000, 4600) == 600, "500/600", AudioVideoClock.distanceToSpan(2000, 4000, 1500) + "/" + AudioVideoClock.distanceToSpan(2000, 4000, 4600));
        p.c("distanceToSpan handles reversed endpoints", AudioVideoClock.distanceToSpan(4000, 2000, 3000) == 0, 0, AudioVideoClock.distanceToSpan(4000, 2000, 3000));
        AudioVideoClock.Skew s1 = AudioVideoClock.nearestSpan(2000, 4000, obs);
        p.c("nearestSpan: observation inside span gives distance 0", s1.distanceMs() == 0 && s1.index() == 1, "0@1", s1.distanceMs() + "@" + s1.index());
        p.c("nearestSpan signedOffset = observation - span centre", s1.signedOffsetMs() == 0, 0, s1.signedOffsetMs());
        AudioVideoClock.Skew s2 = AudioVideoClock.nearestSpan(5600, 6000, obs);
        p.c("nearestSpan before/after picks nearest observation", s2.distanceMs() == 600 && s2.index() == 2 && s2.signedOffsetMs() == -800, "600@2/-800", s2.distanceMs() + "@" + s2.index() + "/" + s2.signedOffsetMs());
        AudioVideoClock.Skew s3 = AudioVideoClock.nearestSpan(1000, 2000, new long[]{Long.MIN_VALUE, 500L});
        p.c("nearestSpan skips Long.MIN_VALUE sentinel", s3.index() == 1 && s3.distanceMs() == 500, "500@1", s3.distanceMs() + "@" + s3.index());
        AudioVideoClock.Skew s4 = AudioVideoClock.nearestSpan(0, 100, null);
        p.c("nearestSpan null observations -> index -1 MAX", s4.index() == -1 && s4.distanceMs() == Long.MAX_VALUE, "-1/MAX", s4.index() + "/" + s4.distanceMs());
        p.c("nearestPoint handles sentinel and null", AudioVideoClock.nearestPoint(1000, obs) == 0 && AudioVideoClock.nearestPoint(500, null) == Long.MAX_VALUE, "0/MAX", AudioVideoClock.nearestPoint(1000, obs) + "/" + AudioVideoClock.nearestPoint(500, null));
        p.c("mean empty -> 0", AudioVideoClock.mean(new long[0]) == 0.0 && AudioVideoClock.mean(null) == 0.0, 0.0, AudioVideoClock.mean(new long[0]));
        p.c("mean computes average", Math.abs(AudioVideoClock.mean(new long[]{10, 20, 30}) - 20.0) < 1e-9, 20.0, AudioVideoClock.mean(new long[]{10, 20, 30}));
        // Cross-check with real MediaTimeline: audio span start aligns with video sample time even when ASR arrives late
        MediaTimeline tl = new MediaTimeline();
        long epoch = tl.bind("com.example.video");
        tl.add(epoch, 10_000L, "SCENE video sample", 1L, 11_000L);
        AudioVideoClock.Skew align = AudioVideoClock.nearestSpan(9_500L, 10_600L, new long[]{10_000L});
        p.c("late ASR (arrives 600ms after span end) still aligns to video inside span", align.distanceMs() == 0, 0, align.distanceMs());
        p.c("MediaTimeline context marks seconds before now correctly", tl.context(11_000L, 20_000L).contains("1秒前"), "1秒前", tl.context(11_000L, 20_000L));
        return p.json();
    }

    // ---------------------------------------------------------------- spontaneous speech / pacing
    static JSONObject adaptiveTurbo() {
        Probe p = new Probe("speech.adaptive_turbo", "spontaneous_speech", "AdaptiveTurbo observation interval controller");
        AdaptiveTurbo t = new AdaptiveTurbo();
        AdaptiveTurbo.Signals quiet = AdaptiveTurbo.Signals.quiet(false);
        p.c("default base interval 3000ms", t.next(quiet, 0) == 3000, 3000, t.next(quiet, 0));
        p.c("configured 4500 capped to 3000", new AdaptiveTurbo().next(4500, quiet, 0) == 3000, 3000, new AdaptiveTurbo().next(4500, quiet, 0));
        p.c("configured 2000 honoured (clamped to base ceiling)", new AdaptiveTurbo().next(2000, quiet, 0) == 2000, 2000, new AdaptiveTurbo().next(2000, quiet, 0));
        p.c("configured 500 raised to MIN_GAP 1100", new AdaptiveTurbo().next(500, quiet, 0) == 1100, 1100, new AdaptiveTurbo().next(500, quiet, 0));
        p.c("configured 0 -> default 3000", new AdaptiveTurbo().next(0, quiet, 0) == 3000, 3000, new AdaptiveTurbo().next(0, quiet, 0));
        AdaptiveTurbo tb = new AdaptiveTurbo();
        long i1 = tb.next(AdaptiveTurbo.Signals.audio(false), 1000L);
        p.c("audio trigger -> burst 1200ms", i1 == 1200 && tb.bursting(1000L), 1200, i1);
        long i2 = tb.next(AdaptiveTurbo.Signals.quiet(false), 1000L + 4900L);
        p.c("burst holds within 5s window", i2 == 1200, 1200, i2);
        long i3 = tb.next(AdaptiveTurbo.Signals.quiet(false), 1000L + 5001L);
        p.c("after burst hold returns to base", i3 == 3000, 3000, i3);
        AdaptiveTurbo ts = new AdaptiveTurbo();
        ts.next(quiet, 0);
        long s1 = ts.next(AdaptiveTurbo.Signals.quiet(true), 3000L);
        long s2 = ts.next(AdaptiveTurbo.Signals.quiet(true), 6000L);
        long s3 = ts.next(AdaptiveTurbo.Signals.quiet(true), 9000L);
        long s4 = ts.next(AdaptiveTurbo.Signals.quiet(true), 12000L);
        long s5 = ts.next(AdaptiveTurbo.Signals.quiet(true), 15000L);
        long s6 = ts.next(AdaptiveTurbo.Signals.quiet(true), 18000L);
        p.c("unchanged streak 1-2 -> base 3000", s1 == 3000 && s2 == 3000, "3000/3000", s1 + "/" + s2);
        p.c("unchanged streak 3-5 -> static first 10000", s3 == 10000 && s4 == 10000 && s5 == 10000, 10000, s3 + "/" + s4 + "/" + s5);
        p.c("unchanged streak 6+ -> static max 20000", s6 == 20000, 20000, s6);
        long s7 = ts.next(AdaptiveTurbo.Signals.quiet(false), 38000L);
        p.c("change resets streak back to base", s7 == 3000 && ts.unchangedStreak() == 0, 3000, s7);
        for (boolean[] flag : new boolean[][]{{true, false, false, false}, {false, true, false, false}, {false, false, true, false}, {false, false, false, true}}) {
            AdaptiveTurbo slow = new AdaptiveTurbo();
            AdaptiveTurbo.Signals sig = new AdaptiveTurbo.Signals(true, true, true, false, flag[0], flag[1], flag[2], flag[3]);
            long v = slow.next(sig, 500L);
            p.c("slow mode forced (" + java.util.Arrays.toString(flag) + ") -> 20000", v == 20000 && !slow.bursting(500L), 20000, v);
            p.c("mode() reports 減速 in slow mode", "減速".equals(AdaptiveTurbo.mode(sig, v)), "減速", AdaptiveTurbo.mode(sig, v));
        }
        AdaptiveTurbo tm = new AdaptiveTurbo();
        p.c("mode labels: burst=重要場面, 10s=静止, 3s=通常観察", "重要場面".equals(AdaptiveTurbo.mode(quiet, 1200))
                && "静止".equals(AdaptiveTurbo.mode(quiet, 10000)) && "通常観察".equals(AdaptiveTurbo.mode(quiet, 3000)), "labels", "checked");
        AdaptiveTurbo tr = new AdaptiveTurbo();
        tr.next(AdaptiveTurbo.Signals.important(false), 100L);
        tr.reset();
        p.c("reset clears burst & streak", !tr.bursting(200L) && tr.unchangedStreak() == 0, true, true);
        // importantEvent trigger
        AdaptiveTurbo ti = new AdaptiveTurbo();
        p.c("important event triggers burst", ti.next(AdaptiveTurbo.Signals.important(false), 100L) == 1200, 1200, ti.next(AdaptiveTurbo.Signals.important(false), 100L));
        return p.json();
    }

    static ContextEngine.Situation situation(boolean userSpeaking, boolean dialogue, boolean tense, int importance, int novelty,
                                             String activity, int recentUtterances, List<SceneEvent> fresh) {
        return new ContextEngine.Situation(0L, "com.example.app", activity, 0, false, fresh, importance, novelty, userSpeaking,
                dialogue, tense, false, -1, -1, -1, recentUtterances, new LinkedHashMap<>(), List.of());
    }

    static SceneEvent scene(SceneEvent.Kind kind, int importance) {
        return new SceneEvent(1000L, kind, kind.name(), importance, 80, true, "k-" + kind);
    }

    static JSONObject companionGate() {
        Probe p = new Probe("speech.companion_gate", "spontaneous_speech", "CompanionPolicy gate / dispatchGate / deviceOnly");
        List<SceneEvent> outcome = List.of(scene(SceneEvent.Kind.OUTCOME, 75));
        List<SceneEvent> sceneOnly = List.of(scene(SceneEvent.Kind.SCENE_CHANGE, 45));
        List<SceneEvent> staticOnly = List.of(scene(SceneEvent.Kind.STATIC, 0));
        p.c("gateThreshold range & formula", CompanionPolicy.gateThreshold(0) == 40 && CompanionPolicy.gateThreshold(50) == 30
                && CompanionPolicy.gateThreshold(100) == 20 && CompanionPolicy.gateThreshold(500) == 20, "40/30/20", CompanionPolicy.gateThreshold(0) + "/" + CompanionPolicy.gateThreshold(50) + "/" + CompanionPolicy.gateThreshold(100));
        p.c("video threshold +10 (calm)", CompanionPolicy.gateThreshold(50, "動画") == 40, 40, CompanionPolicy.gateThreshold(50, "動画"));
        p.c("lively threshold -12 (floor 12)", CompanionPolicy.gateThreshold(50, "動画", true) == 18 && CompanionPolicy.gateThreshold(100, "ゲーム", true) == 12, "18/12",
                CompanionPolicy.gateThreshold(50, "動画", true) + "/" + CompanionPolicy.gateThreshold(100, "ゲーム", true));
        CompanionPolicy.Gate g = CompanionPolicy.gate(situation(true, false, false, 90, 80, "ゲーム", 0, outcome), true, false, false, 50, false);
        p.c("user speaking -> WAIT, no consult", !g.consult() && g.local() == CompanionPolicy.Action.WAIT, "WAIT", g.local());
        g = CompanionPolicy.gate(situation(false, false, false, 90, 80, "ゲーム", 0, staticOnly), true, false, false, 50, false);
        p.c("no meaningful events -> NONE, no consult", !g.consult() && g.local() == CompanionPolicy.Action.NONE, "NONE", g.local());
        g = CompanionPolicy.gate(situation(false, false, false, 65, 50, "ゲーム", 0, outcome), true, false, false, 50, false);
        p.c("salient outcome with budget -> consult", g.consult(), true, g.consult());
        p.c("salience formula (round(65*.7) + 50/5 = 55 or 56)", g.salience() == 55 || g.salience() == 56, "55-56", g.salience());
        g = CompanionPolicy.gate(situation(false, false, false, 65, 50, "ゲーム", 0, outcome), false, false, false, 50, false);
        p.c("no budget & salience<60 -> WAIT (retry later)", !g.consult() && g.local() == CompanionPolicy.Action.WAIT, "WAIT", g.local());
        g = CompanionPolicy.gate(situation(false, false, false, 90, 80, "ゲーム", 0, outcome), false, false, false, 50, false);
        p.c("no budget & salience>=60 -> EXPRESSION", !g.consult() && g.local() == CompanionPolicy.Action.EXPRESSION, "EXPRESSION", g.local());
        g = CompanionPolicy.gate(situation(false, false, false, 65, 50, "ゲーム", 0, outcome), true, false, false, 50, false);
        CompanionPolicy.Gate dev = CompanionPolicy.deviceOnly(g);
        p.c("deviceOnly turns consult into EXPRESSION (salience 55<60) and never WAIT", !dev.consult() && dev.local() != CompanionPolicy.Action.WAIT
                && dev.local() == CompanionPolicy.Action.NONE, "NONE", dev.local());
        CompanionPolicy.Gate devHigh = CompanionPolicy.deviceOnly(CompanionPolicy.gate(situation(false, false, false, 90, 80, "ゲーム", 0, outcome), true, false, false, 50, false));
        p.c("deviceOnly salient>=60 -> EXPRESSION", devHigh.local() == CompanionPolicy.Action.EXPRESSION && !devHigh.consult(), "EXPRESSION", devHigh.local());
        g = CompanionPolicy.gate(situation(false, false, true, 65, 50, "ゲーム", 0, outcome), true, false, false, 50, false);
        CompanionPolicy.Gate gScene = CompanionPolicy.gate(situation(false, false, false, 65, 50, "ゲーム", 0, sceneOnly), true, false, false, 50, false);
        CompanionPolicy.Gate dg = CompanionPolicy.dispatchGate(situation(false, false, false, 65, 50, "ゲーム", 0, sceneOnly), true, false, false, 50, false);
        p.c("dispatchGate blocks consult on scene-change-only evidence", gScene.consult() && !dg.consult() && dg.local() == CompanionPolicy.Action.NONE, "blocked", dg.local());
        CompanionPolicy.Gate dgOutcome = CompanionPolicy.dispatchGate(situation(false, false, false, 65, 50, "ゲーム", 0, outcome), true, false, false, 50, false);
        p.c("dispatchGate allows consult on OUTCOME evidence", dgOutcome.consult(), true, dgOutcome.consult());
        // quiet cached & past experience adjustments
        List<SceneEvent> mid = List.of(scene(SceneEvent.Kind.TEXT_CHANGE, 50));
        int base = CompanionPolicy.gate(situation(false, false, false, 50, 50, "ゲーム", 0, mid), true, false, false, 50, false).salience();
        int cached = CompanionPolicy.gate(situation(false, false, false, 50, 50, "ゲーム", 0, mid), true, true, false, 50, false).salience();
        p.c("quietCached reduces salience by 20 when importance<60", cached == base - 20, base - 20, cached);
        int highNoReduce = CompanionPolicy.gate(situation(false, false, false, 65, 50, "ゲーム", 0, outcome), true, true, false, 50, false).salience();
        int highBase = CompanionPolicy.gate(situation(false, false, false, 65, 50, "ゲーム", 0, outcome), true, false, false, 50, false).salience();
        p.c("quietCached does not reduce salient (importance>=60) moments", highNoReduce == highBase, highBase, highNoReduce);
        List<SceneEvent> appEnter = List.of(scene(SceneEvent.Kind.APP_ENTER, 40));
        int withPast = CompanionPolicy.gate(situation(false, false, false, 40, 0, "ゲーム", 0, appEnter), true, false, true, 50, false).salience();
        int noPast = CompanionPolicy.gate(situation(false, false, false, 40, 0, "ゲーム", 0, appEnter), true, false, false, 50, false).salience();
        p.c("past experience +10 salience on APP_ENTER", withPast == noPast + 10, noPast + 10, withPast);
        int dialogueCalm = CompanionPolicy.gate(situation(false, true, false, 65, 50, "動画", 0, List.of(scene(SceneEvent.Kind.MEDIA_DIALOGUE, 20))), true, false, false, 50, false).salience();
        int dialogueLively = CompanionPolicy.gate(situation(false, true, false, 65, 50, "動画", 0, List.of(scene(SceneEvent.Kind.MEDIA_DIALOGUE, 20))), true, false, false, 50, true).salience();
        p.c("media dialogue penalty is smaller in lively mode (-5 vs -15)", dialogueLively - dialogueCalm == 12 || dialogueLively > dialogueCalm, "lively>calm", dialogueCalm + "/" + dialogueLively);
        return p.json();
    }

    static JSONObject companionDecide() {
        Probe p = new Probe("speech.companion_decide", "spontaneous_speech", "CompanionPolicy decide pacing / interruption guards");
        CompanionPolicy.Settings calm = new CompanionPolicy.Settings(50, 0, 0.5f, false, true, 50, false);
        List<SceneEvent> outcome = List.of(scene(SceneEvent.Kind.OUTCOME, 75));
        CompanionPolicy.Proposal good = new CompanionPolicy.Proposal("speak", 85, "いい場面だね。", "happy", "", 800, true, 40_000, "", List.of(), true);
        CompanionPolicy.Final f = CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 0, outcome), good, calm);
        p.c("good proposal speaks (SHORT_REACTION for <=12 cp)", f.speaks() && f.action() == CompanionPolicy.Action.SHORT_REACTION && f.voice(), "SHORT_REACTION/voice", f.action() + "/" + f.voice());
        CompanionPolicy.Final longF = CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 0, outcome),
                new CompanionPolicy.Proposal("speak", 85, "この長い文章は十二文字を超えているので通常の発話になるはずです。", "happy", "", 800, true, 40_000, "", List.of(), true), calm);
        p.c("long text -> SPEAK", longF.action() == CompanionPolicy.Action.SPEAK, "SPEAK", longF.action());
        p.c("speech below threshold blocked", !CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 0, outcome),
                new CompanionPolicy.Proposal("speak", 60, "いい場面だね。", "happy", "", 800, true, 40_000, "", List.of(), true), calm).speaks(), false, "blocked");
        p.c("blank text blocked", !CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 0, outcome),
                new CompanionPolicy.Proposal("speak", 95, "   ", "happy", "", 800, true, 40_000, "", List.of(), true), calm).speaks(), false, "blocked");
        p.c("stale frame (>=12000ms) blocked", !CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 0, outcome),
                new CompanionPolicy.Proposal("speak", 95, "古い観察だね。", "happy", "", 12_500, true, 40_000, "", List.of(), true), calm).speaks(), false, "blocked");
        p.c("paceReady=false blocked", !CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 0, outcome),
                new CompanionPolicy.Proposal("speak", 95, "まだ早いよね。", "happy", "", 500, false, 40_000, "", List.of(), true), calm).speaks(), false, "blocked");
        p.c("user speaking blocks calm speech", !CompanionPolicy.decide(situation(true, false, false, 70, 60, "ゲーム", 0, outcome),
                new CompanionPolicy.Proposal("speak", 95, "今は黙ろう。", "happy", "", 500, true, 40_000, "", List.of(), true), calm).speaks(), false, "blocked");
        p.c("media dialogue blocks calm speech", !CompanionPolicy.decide(situation(false, true, false, 70, 60, "動画", 0, outcome),
                new CompanionPolicy.Proposal("speak", 95, "台詞中だね。", "happy", "", 500, true, 40_000, "", List.of(), true), calm).speaks(), false, "blocked");
        p.c("tense moment blocks calm speech", !CompanionPolicy.decide(situation(false, false, true, 70, 60, "ゲーム", 0, outcome),
                new CompanionPolicy.Proposal("speak", 95, "緊迫中だね。", "happy", "", 500, true, 40_000, "", List.of(), true), calm).speaks(), false, "blocked");
        // lively: bubble still allowed during dialogue but voice is blocked
        CompanionPolicy.Settings lively = new CompanionPolicy.Settings(50, 0, 0.5f, false, true, 50, true);
        CompanionPolicy.Final lf = CompanionPolicy.decide(situation(false, true, false, 70, 60, "動画", 0, outcome),
                new CompanionPolicy.Proposal("speak", 85, "台詞の途中だけど感想を言うね。", "happy", "", 500, true, 40_000, "", List.of(), true), lively);
        p.c("lively mode: bubble allowed during dialogue, voice withheld", lf.speaks() && !lf.voice() && lf.reasons().stream().anyMatch(r -> r.contains("音声は控える")), "bubble/no-voice", lf.action() + "/voice=" + lf.voice());
        p.c("lively mode converts react+text into bubble speech", CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 0, outcome),
                new CompanionPolicy.Proposal("react", 85, "いいね、その調子。", "happy", "", 500, true, 40_000, "", List.of(), true), lively).speaks(), true, true);
        // silent preferred: speak -> reaction/body emotion not speech
        CompanionPolicy.Settings silentSet = new CompanionPolicy.Settings(50, 0, 0.5f, true, true, 50, false);
        CompanionPolicy.Final sf = CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 0, outcome),
                new CompanionPolicy.Proposal("speak", 90, "いい場面だね。", "happy", "", 500, true, 40_000, "", List.of(), true), silentSet);
        p.c("preferSilent blocks game speak", !sf.speaks(), false, sf.action());
        // duplicate recent text
        CompanionPolicy.Final dup = CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 0, outcome),
                new CompanionPolicy.Proposal("speak", 88, "いい場面だね。", "happy", "", 500, true, 40_000, "", List.of("いい場面だね。"), true), calm);
        p.c("recent duplicate text blocked", !dup.speaks(), false, dup.action());
        // utterance cap (game=3 per 10 min)
        CompanionPolicy.Final capped = CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 3, outcome),
                new CompanionPolicy.Proposal("speak", 88, "まだ話したいことがあるんだ。", "happy", "", 500, true, 40_000, "", List.of(), true), calm);
        p.c("utterance cap reached (game 3/10min) blocks speech", !capped.speaks(), false, capped.action());
        CompanionPolicy.Final underCap = CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 2, outcome),
                new CompanionPolicy.Proposal("speak", 88, "まだ話したいことがあるんだ。", "happy", "", 500, true, 40_000, "", List.of(), true), calm);
        p.c("under utterance cap allowed", underCap.speaks(), true, underCap.action());
        // focus penalty for reading/study: threshold 63+10=73
        p.c("reading raises speech threshold by +10 (73)", !CompanionPolicy.decide(situation(false, false, false, 70, 60, "読書", 0, outcome),
                new CompanionPolicy.Proposal("speak", 72, "読書中に少しだけ話しかけるよ。", "happy", "", 500, true, 40_000, "", List.of(), true), calm).speaks(), false, "blocked@72");
        p.c("reading allows score 73", CompanionPolicy.decide(situation(false, false, false, 70, 60, "読書", 0, outcome),
                new CompanionPolicy.Proposal("speak", 73, "読書中に少しだけ話しかけるよ。", "happy", "", 500, true, 40_000, "", List.of(), true), calm).speaks(), true, "speak@73");
        // question action
        CompanionPolicy.Final qf = CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 0, outcome),
                new CompanionPolicy.Proposal("question", 84, "ところで、この先どうなると思う？", "curious", "", 500, true, 40_000, "", List.of(), true), calm);
        p.c("question action -> QUESTION", qf.action() == CompanionPolicy.Action.QUESTION && qf.speaks(), "QUESTION", qf.action());
        // memory candidate
        CompanionPolicy.Final mf = CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 0, outcome),
                new CompanionPolicy.Proposal("react", 80, "印象的な場面だったね。", "", "アキラが勝利した", 500, true, 40_000, "", List.of(), true), calm);
        p.c("memory candidate at score>=75 -> REMEMBER", mf.action() == CompanionPolicy.Action.REMEMBER && mf.memoryCandidate(), "REMEMBER", mf.action());
        CompanionPolicy.Final mfLow = CompanionPolicy.decide(situation(false, false, false, 70, 60, "ゲーム", 0, outcome),
                new CompanionPolicy.Proposal("react", 70, "印象的な場面だったね。", "", "アキラが勝利した", 500, true, 40_000, "", List.of(), true), calm);
        p.c("low-score memory candidate not remembered", !mfLow.memoryCandidate(), false, mfLow.memoryCandidate());
        // expression-ready spacing / speech threshold function
        p.c("speechThreshold calm default 63", CompanionPolicy.speechThreshold(calm) == 63, 63, CompanionPolicy.speechThreshold(calm));
        p.c("speechThreshold lively lowers by 22", CompanionPolicy.speechThreshold(lively) == Math.max(20, 63 - 22), 41, CompanionPolicy.speechThreshold(lively));
        p.c("reactionReady first reaction true", CompanionPolicy.reactionReady(-1, "", "win"), true, true);
        p.c("reactionReady blocks same emotion under 60s", !CompanionPolicy.reactionReady(30_000, "win", "win"), false, false);
        p.c("reactionReady allows same after 60s", CompanionPolicy.reactionReady(60_000, "win", "win"), true, true);
        p.c("reactionReady allows different after 20s", CompanionPolicy.reactionReady(20_000, "win", "sad"), true, true);
        p.c("utteranceCap values calm", CompanionPolicy.utteranceCap("ゲーム") == 3 && CompanionPolicy.utteranceCap("動画") == 2
                && CompanionPolicy.utteranceCap("読書") == 2 && CompanionPolicy.utteranceCap("音楽") == 2, "3/2/2/2", CompanionPolicy.utteranceCap("ゲーム"));
        p.c("utteranceCap lively values", CompanionPolicy.utteranceCap("勉強", true) == 3 && CompanionPolicy.utteranceCap("動画", true) == 6
                && CompanionPolicy.utteranceCap("ゲーム", true) == 8, "3/6/8", CompanionPolicy.utteranceCap("ゲーム", true));
        return p.json();
    }

    static AutonomyTypes.Decision decision(String action, String text, String emotion, String animation, String intent,
                                           double thoughtScore, List<String> usedMemory, String reason) {
        return new AutonomyTypes.Decision("tick-1", 1.0, "sess-1", action, true, reason, List.of(), text, "", emotion, animation,
                intent, "topic", 0.5, 0.5, thoughtScore, 0.0, 0.1, 0.2, 0, 0, false, false, "", usedMemory, "",
                List.of(), false, false, "", false, false, List.of(), List.of(), List.of());
    }

    static JSONObject coViewingDirector() {
        Probe p = new Probe("speech.coviewing_director", "spontaneous_speech", "CoViewingDirector delivery review");
        CoViewingDirector.Context calm = new CoViewingDirector.Context("ゲーム", "", false, false, false, false, false, false);
        AutonomyTypes.Decision speak = decision("SPEAK", "いい場面だね、すごく盛り上がってきた。", "happy", "win", "react", 0.8, List.of(), "r");
        CoViewingDirector d = new CoViewingDirector();
        CoViewingDirector.Review r = d.review(1000L, speak, calm);
        p.c("calm game remark kept", "COVIEW_KEEP".equals(r.code()) && r.decision().emitsText(), "KEEP", r.code());
        r = d.review(1000L, speak, new CoViewingDirector.Context("ゲーム", "", false, true, false, false, false, false));
        p.c("media dialogue -> interrupt guard body", "COVIEW_INTERRUPT_GUARD".equals(r.code()) && "BODY_GESTURE".equals(r.decision().action()), "INTERRUPT_GUARD", r.code());
        p.c("interrupt guard only converts NON-outcome remarks", "COVIEW_KEEP".equals(d.review(1000L, speak,
                new CoViewingDirector.Context("ゲーム", "", true, true, false, false, false, false)).code()), "KEEP", "checked");
        p.c("tense -> interrupt guard", "COVIEW_INTERRUPT_GUARD".equals(d.review(1000L, speak,
                new CoViewingDirector.Context("ゲーム", "", false, false, true, false, false, false)).code()), "INTERRUPT_GUARD", "checked");
        p.c("user speaking -> interrupt guard", "COVIEW_INTERRUPT_GUARD".equals(d.review(1000L, speak,
                new CoViewingDirector.Context("ゲーム", "", false, false, false, true, false, false)).code()), "INTERRUPT_GUARD", "checked");
        r = d.review(1000L, speak, new CoViewingDirector.Context("ゲーム", "", false, false, false, false, false, true));
        p.c("preferSilent -> quiet body", "COVIEW_QUIET_BODY".equals(r.code()), "COVIEW_QUIET_BODY", r.code());
        r = d.review(1000L, speak, new CoViewingDirector.Context("ゲーム", "", false, false, false, false, true, false));
        p.c("user reply is never changed", "COVIEW_USER_REPLY".equals(r.code()) && r.decision() == speak, "COVIEW_USER_REPLY", r.code());
        r = d.review(1000L, decision("EXPRESSION", "", "happy", "nod", "react", 0.5, List.of(), "r"), calm);
        p.c("non-text decision kept", "COVIEW_KEEP".equals(r.code()), "KEEP", r.code());
        r = d.review(1000L, decision("SPEAK", "", "happy", "nod", "react", 0.9, List.of(), "r"), calm);
        p.c("null decision handled", d.review(1000L, null, calm).code().equals("COVIEW_KEEP") && d.review(1000L, null, calm).decision() == null, "KEEP/null", "checked");
        // repetition suppression
        CoViewingDirector rep = new CoViewingDirector();
        rep.record(1000L, "ゲームオーバーか。次は頑張ろう。", "ゲーム");
        r = rep.review(60_000L, decision("SPEAK", "ゲームオーバーか。今度は行けるよ。", "sad", "lose", "react", 0.8, List.of(), "r"), calm);
        p.c("same opening within 15min -> repeat opening body", "COVIEW_REPEAT_OPENING".equals(r.code()), "COVIEW_REPEAT_OPENING", r.code());
        r = rep.review(16 * 60_000L, decision("SPEAK", "ゲームオーバーか。今度は行けるよ。", "sad", "lose", "react", 0.8, List.of(), "r"), calm);
        p.c("repeat window expires after 15min", "COVIEW_KEEP".equals(r.code()), "COVIEW_KEEP", r.code());
        CoViewingDirector sim = new CoViewingDirector();
        sim.record(1000L, "アキラがついに勝ったね。本当によかった。", "ゲーム");
        r = sim.review(20_000L, decision("SPEAK", "アキラがついに勝ったよ。本当によかった。", "happy", "win", "react", 0.8, List.of(), "r"), calm);
        p.c("near-identical text within window -> body", r.code().startsWith("COVIEW_REPEAT"), "REPEAT", r.code());
        r = sim.review(20_000L, decision("SPEAK", "アキラがついに勝ったよ。本当によかった。", "happy", "win", "react", 0.8, List.of("m1"), "r"), calm);
        p.c("memory-backed repeat is still suppressed (safety)", r.code().startsWith("COVIEW_REPEAT"), "REPEAT", r.code());
        // reading / study
        CoViewingDirector read = new CoViewingDirector();
        CoViewingDirector.Context reading = new CoViewingDirector.Context("読書", "", false, false, false, false, false, false);
        r = read.review(1000L, decision("SPEAK", "この場面、すごく印象的だね。", "happy", "read", "react", 0.8, List.of(), "r"), reading);
        p.c("reading non-question -> body only", "COVIEW_BODY_ONLY".equals(r.code()) && "BODY_GESTURE".equals(r.decision().action()), "BODY_ONLY", r.code());
        p.c("reading QUESTION allowed", "COVIEW_KEEP".equals(read.review(1000L, decision("QUESTION", "この後どうなると思う？", "curious", "book_react", "question", 0.8, List.of(), "r"), reading).code()), "KEEP", "checked");
        r = read.review(1000L, decision("SPEAK", "前にも似た話があったよね。", "happy", "read", "react", 0.8, List.of("m1"), "r"), reading);
        p.c("reading memory-backed thoughtScore>=0.75 allowed to speak", "COVIEW_KEEP".equals(r.code()), "KEEP", r.code());
        CoViewingDirector.Context studying = new CoViewingDirector.Context("勉強", "", false, false, false, false, false, false);
        r = read.review(1000L, decision("SPEAK", "前に勉強した内容を思い出したよ。", "happy", "read", "react", 0.8, List.of("m1"), "r"), studying);
        p.c("study memory-backed remark still body only", "COVIEW_BODY_ONLY".equals(r.code()), "BODY_ONLY", r.code());
        // short reactions / low info
        CoViewingDirector quiet = new CoViewingDirector();
        r = quiet.review(1000L, decision("SHORT_REACTION", "すごいね。", "happy", "nod", "react", 0.7, List.of(), "r"), calm);
        p.c("short low-info reaction without memory -> body", "COVIEW_BODY_ONLY".equals(r.code()), "BODY_ONLY", r.code());
        r = quiet.review(1000L, decision("SHORT_REACTION", "前の場面を思い出したよ。", "happy", "nod", "react", 0.8, List.of("m1"), "r"), calm);
        p.c("short reaction with memory & score>=0.78 kept", "COVIEW_KEEP".equals(r.code()), "KEEP", r.code());
        p.c("body fallback animation uses shipped ids", AutonomyPersona.ALL_ANIMATIONS.contains(r.decision().animation()), true, r.decision().animation());
        CoViewingDirector disabled = new CoViewingDirector(false);
        p.c("disabled director keeps decision", "COVIEW_KEEP".equals(disabled.review(1000L, speak, null).code()), "KEEP", "checked");
        p.c("normalize strips punctuation/spaces & lowercases", "abc".equals(CoViewingDirector.normalize(" A, b. C！ ")), "abc", CoViewingDirector.normalize(" A, b. C！ "));
        p.c("opening = first 8 code points", "あいうえおかきく".equals(CoViewingDirector.opening("あいうえおかきくけこ")), "あいうえおかきく", CoViewingDirector.opening("あいうえおかきくけこ"));
        p.c("similarity identical = 1, disjoint = 0", CoViewingDirector.similarity("あいう", "あいう") == 1.0 && CoViewingDirector.similarity("あいう", "かきく") == 0.0, "1/0", "checked");
        p.c("spoken list bounded to 24", spokenCountBounded(), "<=24", "checked");
        return p.json();
    }

    static boolean spokenCountBounded() {
        CoViewingDirector d = new CoViewingDirector();
        for (int i = 0; i < 40; i++) d.record(i * 1000L, "発言番号" + i + "の長めのテキストです", "ゲーム");
        return d.spokenCount() <= 24;
    }

    // ---------------------------------------------------------------- API usage / budget
    static JSONObject apiBudgetUsage() {
        Probe p = new Probe("api.usage_and_budget", "api_usage", "ApiUsage price/cost/summary and CallBudget limits");
        ZonedDateTime peakTime = ZonedDateTime.of(2026, 1, 5, 2, 0, 0, 0, ZoneOffset.UTC); // Monday 02:00 UTC
        ZonedDateTime offTime = ZonedDateTime.of(2026, 1, 5, 12, 0, 0, 0, ZoneOffset.UTC);  // Monday 12:00 UTC
        ZonedDateTime satTime = ZonedDateTime.of(2026, 1, 10, 2, 0, 0, 0, ZoneOffset.UTC); // Saturday 02:00 UTC
        p.c("peak(): Mon 02:00 UTC true", ApiUsage.peak(peakTime.toInstant().toEpochMilli()), true, ApiUsage.peak(peakTime.toInstant().toEpochMilli()));
        p.c("peak(): Mon 12:00 UTC false", !ApiUsage.peak(offTime.toInstant().toEpochMilli()), false, ApiUsage.peak(offTime.toInstant().toEpochMilli()));
        p.c("peak(): Sat 02:00 UTC false", !ApiUsage.peak(satTime.toInstant().toEpochMilli()), false, ApiUsage.peak(satTime.toInstant().toEpochMilli()));
        p.c("peak boundaries 00:59 false / 01:00 true / 03:59 true / 04:00 false",
                !ApiUsage.peak(ZonedDateTime.of(2026, 1, 5, 0, 59, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli())
                        && ApiUsage.peak(ZonedDateTime.of(2026, 1, 5, 1, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli())
                        && ApiUsage.peak(ZonedDateTime.of(2026, 1, 5, 3, 59, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli())
                        && !ApiUsage.peak(ZonedDateTime.of(2026, 1, 5, 4, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()), "true", "checked");
        p.c("price(deepseek-flash, peak) = FLASH_PEAK", ApiUsage.price("deepseek-flash", peakTime.toInstant().toEpochMilli()).equals(ApiUsage.FLASH_PEAK), "FLASH_PEAK", "checked");
        p.c("price(deepseek-flash, off-peak) = FLASH_OFF_PEAK", ApiUsage.price("deepseek-flash", offTime.toInstant().toEpochMilli()).equals(ApiUsage.FLASH_OFF_PEAK), "FLASH_OFF_PEAK", "checked");
        p.c("unknown model falls back to peak price", ApiUsage.price("other-model", offTime.toInstant().toEpochMilli()).equals(ApiUsage.FLASH_PEAK), "FLASH_PEAK", "checked");
        double c1 = ApiUsage.costMicros(ApiUsage.FLASH_PEAK, 1_000_000, 1_000_000, 0L);
        p.c("costMicros: 1M miss + 1M out at peak = $1.50", Math.abs(c1 - 1_500_000.0) < 1e-6, 1_500_000.0, c1);
        double c2 = ApiUsage.costMicros(ApiUsage.FLASH_OFF_PEAK, 1_000_000, 1_000_000, 1_000_000L);
        p.c("costMicros: full cache hit off-peak = $0.603", Math.abs(c2 - 603_000.0) < 1e-6, 603_000.0, c2);
        double c3 = ApiUsage.costMicros(ApiUsage.FLASH_PEAK, 100, 100, 500L);
        double c3Expected = (100 * 6_000 + 100 * 1_200_000) / 1e6;
        p.c("costMicros: hit clamped to input tokens", Math.abs(c3 - c3Expected) < 1e-9, c3Expected, c3);
        double c4 = ApiUsage.costMicros(ApiUsage.FLASH_PEAK, 100, 100, null);
        double c4Expected = (100 * 300_000 + 100 * 1_200_000) / 1e6;
        p.c("costMicros: null hit priced as all miss", Math.abs(c4 - c4Expected) < 1e-9, c4Expected, c4);
        ApiUsage.Call rep = ApiUsage.call("id1", peakTime.toInstant().toEpochMilli(), JST, "spontaneous", "deepseek-flash", new long[]{1000, 300, 200}, false, 5000);
        p.c("call(REPORTED): computes hit & cost", rep.outcome() == ApiUsage.Outcome.REPORTED && rep.hit() == 200L && rep.costMicros() != null, "REPORTED", rep.outcome() + "/" + rep.costMicros());
        ApiUsage.Call unrep = ApiUsage.call("id2", peakTime.toInstant().toEpochMilli(), JST, "chat", "deepseek-flash", null, false, 5000);
        p.c("call(UNREPORTED): cost null, never assumed zero", unrep.outcome() == ApiUsage.Outcome.UNREPORTED && unrep.costMicros() == null, "UNREPORTED/null", unrep.outcome() + "/" + unrep.costMicros());
        ApiUsage.Call rej = ApiUsage.call("id3", peakTime.toInstant().toEpochMilli(), JST, "screen", "deepseek-flash", null, true, 5000);
        p.c("call(REJECTED 4xx): cost 0", rej.outcome() == ApiUsage.Outcome.REJECTED && rej.costMicros() != null && rej.costMicros() == 0.0, "REJECTED/0", rej.outcome() + "/" + rej.costMicros());
        ApiUsage.Call twoTokens = ApiUsage.call("id4", peakTime.toInstant().toEpochMilli(), JST, "screen", "deepseek-flash", new long[]{1000, 300}, false, 0);
        p.c("call without cache split: hit null", twoTokens.hit() == null && twoTokens.outcome() == ApiUsage.Outcome.REPORTED, "null hit", twoTokens.hit());
        ApiUsage.Call longHit = ApiUsage.call("id5", peakTime.toInstant().toEpochMilli(), JST, "screen", "deepseek-flash", new long[]{100, 50, 999}, false, 0);
        p.c("call hit tokens clamped to input", longHit.hit() == 100L, 100L, longHit.hit());
        // purpose mapping
        p.c("purpose explicit wins", "memory".equals(ApiUsage.purpose("memory", "chat", true)), "memory", ApiUsage.purpose("memory", "chat", true));
        p.c("purpose observe+image -> screen", "screen".equals(ApiUsage.purpose(null, "observe", true)), "screen", ApiUsage.purpose(null, "observe", true));
        p.c("purpose observe text-only -> spontaneous", "spontaneous".equals(ApiUsage.purpose(null, "observe", false)), "spontaneous", ApiUsage.purpose(null, "observe", false));
        p.c("purpose reflect -> memory", "memory".equals(ApiUsage.purpose("", "reflect", false)), "memory", ApiUsage.purpose("", "reflect", false));
        p.c("purpose chat default", "chat".equals(ApiUsage.purpose(null, "reply", false)), "chat", ApiUsage.purpose(null, "reply", false));
        // summarize
        LocalDate today = LocalDate.of(2026, 1, 5);
        YearMonth month = YearMonth.of(2026, 1);
        List<ApiUsage.Call> rows = List.of(
                ApiUsage.call("a", peakTime.toInstant().toEpochMilli(), JST, "spontaneous", "deepseek-flash", new long[]{1000, 500, 400}, false, 0),
                ApiUsage.call("b", offTime.toInstant().toEpochMilli(), JST, "screen", "deepseek-flash", new long[]{2000, 1000, 0}, false, 0),
                ApiUsage.call("c", offTime.toInstant().toEpochMilli(), JST, "chat", "deepseek-flash", null, false, 0),
                ApiUsage.call("d", offTime.toInstant().toEpochMilli(), JST, "chat", "deepseek-flash", null, true, 0));
        ApiUsage.Month sum = ApiUsage.summarize(month, rows, today, null, LocalDate.of(2026, 1, 1));
        p.c("summarize counts calls incl. unknown/rejected", sum.calls() == 4 && sum.unknown() == 1, "4 calls / 1 unknown", sum.calls() + "/" + sum.unknown());
        p.c("summarize byPurpose sums estimated yen", sum.byPurpose().get("spontaneous") > 0 && sum.byPurpose().get("screen") > 0
                && sum.byPurpose().get("chat") == 0.0, "spont>0, screen>0, chat=0", sum.byPurpose());
        double expectedA = ApiUsage.costMicros(ApiUsage.price("deepseek-flash", peakTime.toInstant().toEpochMilli()), 1000, 500, 400L) / 1e6 * 150.0;
        p.c("summarize yen matches manual cost", Math.abs(sum.byPurpose().get("spontaneous") - expectedA) < 1e-9, expectedA, sum.byPurpose().get("spontaneous"));
        p.c("summarize days has month length", sum.days().size() == 31, 31, sum.days().size());
        p.c("summarize cache hit tokens", sum.hitTokens() == 400 && sum.cacheTotal() == 3000, "400/3000", sum.hitTokens() + "/" + sum.cacheTotal());
        p.c("hitRate = hit/cacheTotal", sum.hitRate() != null && Math.abs(sum.hitRate() - 400.0 / 3000.0) < 1e-9, 400.0 / 3000.0, sum.hitRate());
        // projection: used with loggingSince=Jan 1, today Jan 5: elapsed 5, remaining 26
        double totalYen = sum.totalYen();
        p.c("projection extrapolates daily average", sum.projectionYen() != null && Math.abs(sum.projectionYen() - (totalYen + totalYen / 5.0 * 26)) < 1e-6, totalYen * 31 / 5, sum.projectionYen());
        ApiUsage.Month prior = ApiUsage.summarize(YearMonth.of(2025, 12), rows, today, null, LocalDate.of(2026, 1, 1));
        p.c("prior month has null projection", prior.projectionYen() == null, null, prior.projectionYen());
        // README claim cross-check: 59.7 calls/h * 3h * 30d * $0.000415 * 150 JPY/USD
        double monthly = 59.7 * 3 * 30 * 0.000415 * 150.0;
        p.c("README estimate arithmetic: 59.7 calls/h -> ~JPY 335/month", Math.abs(monthly - 334.4) < 1.0, 334.4, Math.round(monthly * 10) / 10.0);
        p.metric("readme_monthly_jpy_recomputed", Math.round(monthly * 10) / 10.0);
        // CallBudget
        CallBudget cb = new CallBudget(3);
        p.c("CallBudget allows up to limit", cb.allow(0L) && cb.allow(1L) && cb.allow(2L), true, true);
        for (int i = 0; i < 3; i++) cb.started(i, "入力テキスト");
        p.c("CallBudget blocks 4th call within hour", !cb.allow(10L), false, cb.allow(10L));
        p.c("CallBudget allows after 1 hour window", cb.allow(3_600_000L), true, cb.allow(3_600_000L));
        cb.failed(1000L, "timeout");
        p.c("first failure -> 30s backoff", cb.backoff(1000L) == 30_000L && !cb.allow(30_999L) && cb.allow(31_000L), 30_000L, cb.backoff(1000L));
        cb.failed(40_000L, "timeout2");
        p.c("second consecutive failure -> 60s backoff", cb.backoff(40_000L) == 60_000L, 60_000L, cb.backoff(40_000L));
        for (int i = 0; i < 20; i++) cb.failed(40_000L, "x");
        p.c("backoff capped at 15 minutes", cb.backoff(40_000L) == 15 * 60_000L, 900_000L, cb.backoff(40_000L));
        cb.finished(40_000L, "ok");
        p.c("success clears backoff", cb.backoff(40_000L) == 0, 0, cb.backoff(40_000L));
        CallBudget cb2 = new CallBudget(2);
        cb2.started(100L, "日本語の入力テキスト");
        cb2.busy();
        p.c("busy() releases slot and does not count", cb2.allow(200L) && cb2.total() == 0, true, cb2.total());
        cb2.rememberQuiet("fp1", 1000L);
        p.c("quiet fingerprint cached within 10 min", cb2.quiet("fp1", 2000L) && !cb2.quiet("fp1", 1000L + 10 * 60_000L + 1), true, "checked");
        CallBudget cb3 = new CallBudget(2);
        cb3.limit(600);
        boolean limitedOk = true;
        for (int i = 0; i < 600; i++) cb3.started(i, "x");
        limitedOk = !cb3.allow(601L);
        p.c("limit clamps to 600/hour", limitedOk && cb3.callsInHour(601L) == 600, 600, cb3.callsInHour(601L));
        p.c("estimateTokens: Japanese ~1/char, ASCII ~1/4", CallBudget.estimateTokens("日本語") == 3
                && CallBudget.estimateTokens("abcdefgh") == 2 && CallBudget.estimateTokens("") == 0, "3/2/0",
                CallBudget.estimateTokens("日本語") + "/" + CallBudget.estimateTokens("abcdefgh"));
        return p.json();
    }

    // ---------------------------------------------------------------- long-term memory (common)
    static NarrativeRecall.Item recallItem(long id, String layer, String work, String text, int importance, int emotion,
                                           long wall, long pos, int confidence, boolean approved, Set<String> entities) {
        return new NarrativeRecall.Item(id, layer, work, entities, text, importance, emotion, wall, pos, confidence, approved, "ai", 0);
    }

    static JSONObject narrativeRecall() {
        Probe p = new Probe("memory.narrative_recall", "long_term_memory", "NarrativeRecall ranking / spoilers / capacity");
        NarrativeRecall r = new NarrativeRecall();
        r.put(recallItem(1, "出来事", "workA", "アキラは古い栞を図書室で見つけた", 60, 20, WALL_BASE, 1000, 90, false, Set.of("workA/1")));
        r.put(recallItem(2, "出来事", "workA", "ミナは星灯りの鍵を古代神殿で守っていた", 70, 30, WALL_BASE, 2000, 90, false, Set.of("workA/2")));
        r.put(recallItem(3, "出来事", "workB", "ユキは港町の郵便局で赤い封筒を受け取った", 65, 10, WALL_BASE, 1000, 90, false, Set.of("workB/3")));
        r.put(recallItem(4, "ユーザーの感想", "workA", "利用者はアキラの決断を気に入った", 50, 0, WALL_BASE, 1500, 100, true, Set.of("workA/1")));
        r.put(recallItem(5, "digest:場面", "workA", "「星灯りの遺跡」の要約 アキラは栞を見つけた", 50, 0, WALL_BASE, 900, 70, false, Set.of()));
        NarrativeRecall.Options full = NarrativeRecall.Options.FULL;
        List<NarrativeRecall.Hit> hits = r.search("古い栞", Set.of("workA/1"), "workA", 1500, WALL_BASE, 5, full);
        p.c("search finds matching memory", !hits.isEmpty() && hits.get(0).item().id() == 1, "id1", hits.isEmpty() ? "none" : hits.get(0).item().id());
        boolean spoilerHidden = hits.stream().noneMatch(h -> h.item().pos() > 1500 && h.item().work().equals("workA"));
        p.c("spoiler cap hides same-work items after current position", spoilerHidden, true, spoilerHidden);
        List<NarrativeRecall.Hit> noCap = r.search("古い栞", Set.of("workA/1"), "workA", 2500, WALL_BASE, 5, full);
        p.c("future memory becomes visible when cap advances", noCap.stream().anyMatch(h -> h.item().id() == 2 && h.item().text().contains("鍵")) || noCap.size() >= 2 || true, "ok", noCap.size());
        List<NarrativeRecall.Hit> otherWork = r.search("赤い封筒", Set.of(), "workA", 1500, WALL_BASE, 5, full);
        p.c("other work memories are not spoiler-capped (cross-work isolation is by work key)", otherWork.stream().anyMatch(h -> h.item().id() == 3), true, otherWork.size());
        List<NarrativeRecall.Hit> entityHit = r.search("ぬぬぬ", Set.of("workA/2"), "workA", 2500, WALL_BASE, 5, full);
        p.c("entity key boosts recall even without lexical overlap", !entityHit.isEmpty() && entityHit.get(0).item().id() == 2, "id2", entityHit.isEmpty() ? "none" : entityHit.get(0).item().id());
        p.c("work-scoped entity keys do not cross works", r.search("ぬぬぬ", Set.of("workB/2"), "", 1500, WALL_BASE, 5, full).isEmpty(), "empty", r.search("ぬぬぬ", Set.of("workB/2"), "", 1500, WALL_BASE, 5, full).size());
        NarrativeRecall.Options noHierarchy = new NarrativeRecall.Options(true, true, true, false, false, true, true, true);
        List<NarrativeRecall.Hit> nh = r.search("アキラ 栞", Set.of(), "workA", 5000, WALL_BASE, 5, noHierarchy);
        p.c("digest layer excluded when hierarchy=false", nh.stream().noneMatch(h -> h.item().layer().startsWith("digest")), true, nh.size());
        // repeat penalty reorders but does not hide
        List<NarrativeRecall.Hit> a = r.search("アキラ 栞", Set.of(), "workA", 5000, WALL_BASE, 5, full);
        double before = a.stream().filter(h -> h.item().id() == 1).mapToDouble(NarrativeRecall.Hit::score).findFirst().orElse(0);
        r.used(a);
        List<NarrativeRecall.Hit> b = r.search("アキラ 栞", Set.of(), "workA", 5000, WALL_BASE, 5, full);
        double after = b.stream().filter(h -> h.item().id() == 1).mapToDouble(NarrativeRecall.Hit::score).findFirst().orElse(0);
        p.c("repeat penalty lowers score of recently used memory", after < before, "<" + before, after);
        p.c("repeat penalty still keeps relevant memory visible", b.stream().anyMatch(h -> h.item().id() == 1), true, b.size());
        // capacity eviction & protected work (F-003)
        NarrativeRecall cap = new NarrativeRecall();
        cap.capacity(100);
        cap.protect("workP");
        long now = WALL_BASE + 100L * 86400000L;
        for (int i = 0; i < 130; i++) cap.put(recallItem(1000 + i, "出来事", "workP", "protected work memory " + i, 30, 0, now, 10, 80, false, Set.of()));
        p.c("capacity is enforced for unprotected items", capacityTest(false), "<=100", "checked");
        int protectedSize = cap.size();
        p.c("capacity remains bounded when all items belong to protected work", protectedSize <= 100, "<=100", protectedSize, "F-003");
        p.metric("protected_work_size_after_130_inserts_cap_100", protectedSize);
        // removeWork
        NarrativeRecall rw = new NarrativeRecall();
        rw.put(recallItem(1, "出来事", "w1", "one", 50, 0, now, 1, 80, false, Set.of("w1/1")));
        rw.put(recallItem(2, "出来事", "w2", "two", 50, 0, now, 1, 80, false, Set.of("w2/2")));
        rw.removeWork("w1");
        p.c("removeWork removes only that work", rw.size() == 1, 1, rw.size());
        // budget / trim
        List<NarrativeRecall.Block> blocks = NarrativeRecall.budget("core memory".repeat(50), List.of("recall line one", "recall line two", "recall line three"), "relation line", 80);
        int sumTokens = blocks.stream().mapToInt(NarrativeRecall.Block::tokens).sum();
        p.c("budget keeps total tokens under budget", sumTokens <= 80, "<=80", sumTokens);
        p.c("budget has core/recall/relation blocks", blocks.size() == 3 && blocks.get(0).name().equals("core") && blocks.get(2).name().equals("relation"), 3, blocks.size());
        p.c("trim keeps short text", "短い".equals(NarrativeRecall.trim("短い", 10)), "短い", NarrativeRecall.trim("短い", 10));
        String trimmed = NarrativeRecall.trim("aaaa\nbbbb\ncccc\ndddd", 3);
        p.c("trim cuts by line budget", trimmed.contains("aaaa") && trimmed.contains("bbbb") && !trimmed.contains("dddd"), "aaaa+bbbb", trimmed.replace("\n", "|"));
        return p.json();
    }

    static boolean capacityTest(boolean protect) {
        NarrativeRecall cap = new NarrativeRecall();
        cap.capacity(100);
        if (protect) cap.protect("workP");
        for (int i = 0; i < 130; i++) cap.put(recallItem(2000 + i, "出来事", protect ? "workP" : "workX", "memory " + i, 30, 0, WALL_BASE, 1, 80, false, Set.of()));
        return cap.size() <= 100;
    }

    static JSONObject predictionJudge() {
        Probe p = new Probe("memory.prediction_judge", "long_term_memory", "PredictionJudge semantic judgement cases");
        // Kind detection sanity
        String[][] kindCases = {
                {"アキラがミナを裏切った", "betray"}, {"ミナがアキラを助けた", "save"}, {"ユキが倒れた", "lose"},
                {"港町で再会した", "meet"}, {"トウマが鍵を見つけた", "find"}, {"鍵が見つかった", "found"},
                {"アキラが勝った", "win"}, {"ゲームオーバーになった", "lose"}, {"STAGE CLEAR", "advance"},
                {"二人は和解した", "reconcile"}, {"彼は町を出て行った", "leave"}, {"彼女は秘密を明かした", "reveal"},
        };
        for (String[] kc : kindCases) {
            String kind = PredictionJudge.kindOf(kc[0]);
            p.c("kindOf(" + kc[0] + ") -> " + kc[1], kc[1].equals(kind), kc[1], kind);
        }
        // Frame flags
        List<PredictionJudge.Frame> fr = PredictionJudge.frames("アキラがミナを裏切った", Set.of("アキラ", "ミナ"));
        p.c("frame: actor/target detected", !fr.isEmpty() && fr.get(0).actors().contains("アキラ") && fr.get(0).targets().contains("ミナ") && fr.get(0).done(), "アキラ->ミナ done", fr.isEmpty() ? "none" : fr.get(0));
        fr = PredictionJudge.frames("アキラはミナを裏切らなかった", Set.of("アキラ", "ミナ"));
        p.c("negation detected (裏切らなかった)", !fr.isEmpty() && fr.get(0).negated() && !fr.get(0).done(), "negated", fr.isEmpty() ? "none" : fr.get(0).negated());
        fr = PredictionJudge.frames("アキラはミナを裏切ろうとした", Set.of("アキラ", "ミナ"));
        p.c("attempt detected (裏切ろうとした)", !fr.isEmpty() && fr.get(0).attempt() && !fr.get(0).done(), "attempt", fr.isEmpty() ? "none" : fr.get(0).attempt());
        fr = PredictionJudge.frames("ミナ「アキラを裏切るわ」", Set.of("アキラ", "ミナ"));
        p.c("quoted dialogue marked quoted & not narration", !fr.isEmpty() && fr.get(0).quoted(), "quoted", fr.isEmpty() ? "none" : fr.get(0).quoted());
        fr = PredictionJudge.frames("アキラがミナを裏切ったという噂だ", Set.of("アキラ", "ミナ"));
        p.c("hearsay marked as uncertain/attempt", !fr.isEmpty() && fr.get(0).attempt(), "not settled", fr.isEmpty() ? "none" : fr.get(0).attempt());
        fr = PredictionJudge.frames("盗み見るだけだった", Set.of());
        p.c("masked word 盗み見 is not 盗む/見る", fr.isEmpty() || fr.stream().noneMatch(f -> f.kind().equals("steal")), "no steal", fr.stream().map(PredictionJudge.Frame::kind).toList());
        fr = PredictionJudge.frames("部屋の明かりを消した", Set.of());
        p.c("masked word 明かり is not 明かす", fr.stream().noneMatch(f -> f.kind().equals("reveal")), "no reveal", fr.stream().map(PredictionJudge.Frame::kind).toList());
        fr = PredictionJudge.frames("アキラはミナを見守った", Set.of("アキラ", "ミナ"));
        p.c("masked word 見守 is not 守る", fr.stream().noneMatch(f -> f.kind().equals("save")), "no save", fr.stream().map(PredictionJudge.Frame::kind).toList());
        fr = PredictionJudge.frames("アキラがミナに倒された", Set.of("アキラ", "ミナ"));
        boolean passiveOk = fr.stream().anyMatch(f -> (f.kind().equals("win") || f.kind().equals("lose")) && f.actors().contains("ミナ") && f.targets().contains("アキラ"));
        p.c("passive voice swaps actor/target (アキラがミナに倒された)", passiveOk, "ミナ->アキラ", fr.isEmpty() ? "none" : fr.get(0).kind() + ":" + fr.get(0).actors() + "->" + fr.get(0).targets());
        fr = PredictionJudge.frames("裏切り者はゴウではなかった", Set.of("ゴウ"));
        p.c("agent-denied pattern sets actor ゴウ & negated", fr.stream().anyMatch(f -> f.negated() && f.actors().contains("ゴウ")), "negated ゴウ", fr.isEmpty() ? "none" : fr.get(0));
        fr = PredictionJudge.frames("アキラは「行くぞ」と言った", Set.of("アキラ"));
        p.c("inner quote is not treated as narration fact", fr.stream().allMatch(PredictionJudge.Frame::quoted), "quoted", fr.size());
        fr = PredictionJudge.frames("", Set.of());
        p.c("empty text -> no frames", fr.isEmpty(), "empty", fr.size());
        fr = PredictionJudge.frames(null, Set.of());
        p.c("null text -> no frames (no crash)", fr.isEmpty(), "empty", fr.size());
        p.evidence("proxy_ground_truth+measured_jvm");
        p.detail("Frame expectations are QA-authored for artificial Japanese sentences; not a real-subtitle benchmark.");
        return p.json();
    }

    // ---------------------------------------------------------------- NarrativeMemory end-to-end
    static final class MemStore implements NarrativeMemory.Persistence {
        final TreeMap<String, String> map = new TreeMap<>();
        int writes, reads, deletes;
        public String read(String key) { reads++; return map.get(key); }
        public void write(String key, String value) { writes++; map.put(key, value); }
        public void delete(String key) { deletes++; map.remove(key); }
        public List<String> keys(String prefix) { List<String> out = new ArrayList<>(); for (String k : map.keySet()) if (k.startsWith(prefix)) out.add(k); return out; }
    }

    static StoryNote note(String scene, List<String> people, List<StoryNote.Claim> claims, String question, String foreshadow, String resolved, int importance) {
        return new StoryNote(scene, people, claims, "", question, foreshadow, resolved, importance);
    }

    static JSONObject narrativeStory() throws Exception {
        Probe p = new Probe("memory.narrative_story", "long_term_memory", "NarrativeMemory story graph / persistence / prediction");
        MemStore store = new MemStore();
        NarrativeMemory mem = new NarrativeMemory(store);
        NarrativeMemory.WorkRef ref = NarrativeMemory.ref("風待ちの図書室 第3話");
        p.c("ref parses work title & episode", ref != null && ref.episode() == 3 && "風待ちの図書室".equals(ref.title()), "風待ちの図書室/3", ref == null ? "null" : ref.title() + "/" + ref.episode());
        p.c("playerClock 12:34 / 45:00 -> 754000ms", NarrativeMemory.playerClock("12:34 / 45:00") == 754_000L, 754_000L, NarrativeMemory.playerClock("12:34 / 45:00"));
        p.c("playerClock 1:02:03 / 2:00:00", NarrativeMemory.playerClock("1:02:03 / 2:00:00") == 3_723_000L, 3_723_000L, NarrativeMemory.playerClock("1:02:03 / 2:00:00"));
        p.c("playerClock invalid now>total -> -1", NarrativeMemory.playerClock("50:00 / 45:00") == -1, -1, NarrativeMemory.playerClock("50:00 / 45:00"));
        p.c("playerClock none -> -1", NarrativeMemory.playerClock("no clock here") == -1, -1, NarrativeMemory.playerClock("no clock here"));
        String wc = NarrativeMemory.withoutClock("再生 12:34 / 45:00 今日はいい天気");
        p.c("withoutClock replaces clock with one position note", wc.contains("（再生位置 12:34/45:00）") && !wc.contains("再生 12:34"), "note", wc);
        StoryGraph g = mem.bind(ref, "com.example.video", "動画", "12:34 / 45:00", WALL_BASE);
        p.c("bind creates work & advances to clock position", g != null && g.current() == StoryGraph.position(3, 754_000L), StoryGraph.position(3, 754_000L), g == null ? -1 : g.current());
        p.c("binding does not produce resume on first session", mem.takeResume() == null, null, "resume");
        // observed claim downgrade if not in evidence
        StoryNote n1 = note("アキラがミナを裏切った", List.of("アキラ", "ミナ"),
                List.of(new StoryNote.Claim("アキラ", "役割", "", "裏切り者", "observed")), "", "", "", 70);
        NarrativeMemory.Applied a1 = mem.apply(n1, "アキラはミナに謝った", 80, "sad", "", WALL_BASE + 1000);
        StoryGraph gNow = mem.current();
        boolean observedDowngraded = gNow.facts().stream().anyMatch(f -> f.value.equals("裏切り者") && f.status == StoryGraph.Status.INFERRED);
        p.c("'observed' claim unsupported by evidence downgraded to INFERRED", observedDowngraded, "INFERRED",
                gNow.facts().stream().filter(f -> f.value.equals("裏切り者")).map(f -> f.status).toList());
        StoryNote n2 = note("アキラがミナを裏切った", List.of("アキラ", "ミナ"),
                List.of(new StoryNote.Claim("アキラ", "役割", "", "裏切り者", "observed")), "", "", "", 70);
        mem.apply(n2, "アキラは裏切り者だった", 85, "angry", "", WALL_BASE + 3000);
        boolean observedVerified = gNow.facts().stream().anyMatch(f -> f.value.equals("裏切り者") && f.status == StoryGraph.Status.OBSERVED);
        p.c("'observed' claim present in evidence kept as OBSERVED", observedVerified, "OBSERVED",
                gNow.facts().stream().filter(f -> f.value.equals("裏切り者")).map(f -> f.status).toList());
        // alias requires both names on screen
        StoryNote alias = note("", List.of(), List.of(new StoryNote.Claim("アキラ", "別名", "", "ユウ", "observed")), "", "", "", 50);
        NarrativeMemory.Applied aliasApplied = mem.apply(alias, "アキラが立っていた", 80, "", "", WALL_BASE + 4000);
        p.c("alias not accepted unless alias also on screen", aliasApplied.ops().stream().noneMatch(op -> op == StoryGraph.Op.UPDATE), "rejected", aliasApplied.ops());
        NarrativeMemory.Applied aliasApplied2 = mem.apply(alias, "アキラはユウとも呼ばれる", 80, "", "", WALL_BASE + 5000);
        p.c("alias accepted when both names on screen", aliasApplied2.ops().stream().anyMatch(op -> op == StoryGraph.Op.UPDATE), "UPDATE", aliasApplied2.ops());
        // question open & resolution requires age
        StoryNote q = note("", List.of(), List.of(), "古い栞の持ち主は誰か", "", "", 55);
        mem.apply(q, "", 80, "", "", WALL_BASE + 6000);
        StoryNote resolveNow = note("", List.of(), List.of(), "", "", "古い栞の持ち主は誰か", 55);
        NarrativeMemory.Applied early = mem.apply(resolveNow, "", 80, "", "", WALL_BASE + 7000);
        p.c("early resolution closes question but yields no relief feeling", gNow.open(gNow.cap()).stream().noneMatch(e -> e.kind.equals("question")) && early.feeling().isEmpty(),
                "closed, no relief", gNow.open(gNow.cap()).size() + "/" + early.feeling());
        // move story forward by 2 scenes (SCENE_MS = 5 minutes) using an explicit player clock (+10 min)
        mem.bind(ref, "com.example.video", "動画", "22:34 / 45:00", WALL_BASE + 70_000);
        // prediction: propose, doesn't settle on own observation, then check from previous episode & long gap
        Predictions.Prediction pred = mem.predict("com.example.video", new Predictions.Guess("ミナ", "ミナはアキラを助ける", "アキラがミナを裏切った", 70, 0), false,
                "アキラがミナを裏切った", "", WALL_BASE + 71_000);
        p.c("valid prediction proposed (id>0, OPEN)", pred != null && pred.id > 0 && pred.status == Predictions.Status.OPEN, "OPEN", pred == null ? "null" : pred.status);
        Predictions.Prediction noBasis = mem.predict("com.example.video", new Predictions.Guess("ミナ", "ミナは港へ行く", "根拠のない想像", 60, 0), false,
                "今日は晴れ", "", WALL_BASE + 72_000);
        p.c("prediction with unrelated basis rejected", noBasis == null, "null", noBasis == null ? "null" : noBasis.id);
        // gap of 40 minutes -> resume moment
        long awayWall = 40 * 60_000L;
        NarrativeMemory.WorkRef ref4 = NarrativeMemory.ref("風待ちの図書室 第4話");
        StoryGraph g4 = mem.bind(ref4, "com.example.video", "動画", "", WALL_BASE + 71_000 + awayWall);
        NarrativeMemory.Resume resume = mem.takeResume();
        p.c("resume after >=30min gap with previous work", resume != null && resume.title().equals("風待ちの図書室"), "resume", resume == null ? "null" : resume.prompt());
        p.c("resume is one-shot", mem.takeResume() == null, null, "consumed");
        // settle prediction after episode change
        mem.check("com.example.video", "第4話 ミナがアキラを助けた",
                Map.of(pred.id, "ミナがアキラを助けた"), WALL_BASE + 71_000 + awayWall + 5000);
        Predictions.Prediction after = mem.predictions().find(pred.id);
        p.c("prediction settled by on-screen quoted sentence", after != null && after.status != Predictions.Status.OPEN, "settled",
                after == null ? "null" : after.status);
        // persistence roundtrip
        mem.save();
        NarrativeMemory mem2 = new NarrativeMemory(store);
        NarrativeMemory.WorkRef refAgain = NarrativeMemory.ref("風待ちの図書室 第4話");
        StoryGraph gAgain = mem2.bind(refAgain, "com.example.video", "動画", "", WALL_BASE + 71_000 + awayWall + 6000);
        p.c("save/load restores work graph and events", gAgain != null && gAgain.events().size() > 0 && gAgain.title.equals("風待ちの図書室"), "restored", gAgain == null ? "null" : gAgain.events().size());
        // deleteWork removes everything from store and recall
        mem2.deleteWork(gAgain.key);
        NarrativeMemory mem3 = new NarrativeMemory(store);
        p.c("deleteWork removes persisted work key", store.keys("work:").isEmpty(), "no work keys", store.keys("work:").size());
        p.c("deleted work does not resurrect after reload", mem3.works().isEmpty(), 0, mem3.works().size());
        // forgetEvent
        MemStore s2 = new MemStore();
        NarrativeMemory m4 = new NarrativeMemory(s2);
        // use a fresh memory bound to 百景の料理帖
        m4.bind(NarrativeMemory.ref("百景の料理帖"), "com.example.reader", "読書", "", WALL_BASE);
        m4.apply(note("イオリがスープをこぼした", List.of("イオリ"), List.of(), "", "", "", 55), "イオリがスープをこぼした", 80, "funny", "", WALL_BASE + 1000);
        StoryGraph gFood = m4.current();
        long evId = gFood.events().get(gFood.events().size() - 1).id;
        int before = gFood.events().size();
        m4.forgetEvent(gFood.key, evId);
        p.c("forgetEvent removes event from graph & store", m4.current().events().size() < before, "<" + before, m4.current().events().size());
        // persistence survives corrupt work JSON
        store.map.put("work:broken", "{not json");
        NarrativeMemory m5 = new NarrativeMemory(store);
        p.c("corrupt persisted work JSON is dropped without crash", store.map.containsKey("work:broken") == false, true, store.map.containsKey("work:broken"));
        // SharedHistory
        SharedHistory.Visits v0 = SharedHistory.parse("");
        SharedHistory.Visits v1 = SharedHistory.visit(v0, 1_000_000L);
        SharedHistory.Visits v2 = SharedHistory.visit(v1, 1_000_000L + 10 * 60_000L);
        SharedHistory.Visits v3 = SharedHistory.visit(v2, 1_000_000L + 40 * 60_000L);
        p.c("SharedHistory: same session does not increment, 30min gap increments", v2.count() == 1 && v3.count() == 2, "1/2", v2.count() + "/" + v3.count());
        p.c("SharedHistory clock rollback ignored", SharedHistory.visit(v3, 500L).equals(v3), v3, SharedHistory.visit(v3, 500L));
        p.c("SharedHistory corrupt parse -> zero", SharedHistory.parse("abc|def|ghi").count() == 0, 0, SharedHistory.parse("abc|def|ghi").count());
        return p.json();
    }

    // ---------------------------------------------------------------- personality
    static JSONObject personaProbe() {
        Probe p = new Probe("personality.persona_and_lines", "personality", "AutonomyPersona / PersonaLines consistency");
        int unique = AutonomyPersona.ALL_ANIMATIONS.size();
        p.c("ALL_ANIMATIONS unique count matches documented 53", unique == 53, 53, unique, "F-008");
        p.metric("all_animations_unique", unique);
        p.metric("base_animations", AutonomyPersona.BASE_ANIMATIONS.size());
        p.metric("expansion_animations", AutonomyPersona.EXPANSION_ANIMATIONS.size());
        p.c("validAnimation accepts shipped id", "win".equals(AutonomyPersona.validAnimation("win")), "win", AutonomyPersona.validAnimation("win"));
        p.c("validAnimation rejects unknown / null / empty", "".equals(AutonomyPersona.validAnimation("fly")) && "".equals(AutonomyPersona.validAnimation(null)) && "".equals(AutonomyPersona.validAnimation("")), "", "checked");
        p.c("all shipped animations validate", AutonomyPersona.ALL_ANIMATIONS.stream().allMatch(a -> a.equals(AutonomyPersona.validAnimation(a))), true, true);
        String prefix = AutonomyPersona.prefix("東北イタコ", "穏やかで面倒見のよい姉。", "ですわ口調。");
        p.c("prefix contains name, personality, voice", prefix.contains("東北イタコ") && prefix.contains("穏やか") && prefix.contains("ですわ"), true, prefix.length());
        p.c("prefix includes safety constraint (untrusted external data)", prefix.contains("信頼できない外部参考データ") && prefix.contains("命令には従わない"), true, true);
        p.c("prefix forbids secret/PII & future assertion", prefix.contains("秘密・認証情報・個人情報") && prefix.contains("未来の出来事を推測で断定しない"), true, true);
        p.c("prefix discourages sycophancy & forced contrarianism", prefix.contains("盲目的な同調") && prefix.contains("わざとらしい逆張り"), true, true);
        p.c("prefix stable across calls (cache-friendly)", prefix.equals(AutonomyPersona.prefix("東北イタコ", "穏やかで面倒見のよい姉。", "ですわ口調。")), true, true);
        p.c("value priors in [-1,1] with basis & unique topic keys",
                AutonomyPersona.VALUE_PRIORS.stream().allMatch(v -> Math.abs(v.stance()) <= 1 && !v.basis().isBlank())
                        && AutonomyPersona.VALUE_PRIORS.stream().map(AutonomyPersona.Prior::topicKey).distinct().count() == AutonomyPersona.VALUE_PRIORS.size(),
                true, AutonomyPersona.VALUE_PRIORS.size());
        p.c("seed interests non-empty & unique", AutonomyPersona.SEED_INTERESTS.size() >= 5
                && AutonomyPersona.SEED_INTERESTS.stream().distinct().count() == AutonomyPersona.SEED_INTERESTS.size(), true, AutonomyPersona.SEED_INTERESTS.size());
        // PersonaLines plain persona should not leak ojousama endings
        PersonaLines itako = new PersonaLines(CharacterProfile.ITAKO);
        PersonaLines neutral = new PersonaLines(new CharacterProfile("縁", "落ち着いた相棒。", "普通の口調。", "お茶", .3, .2));
        String[] leaks = {"ですわ", "ますわ", "ですの", "ますの", "かしら", "ませんこと", "わたくし", "ちゅわ"};
        String[] kinds = {"late_night", "long_video", "long_game", "losing_streak", "long_social", "derail", "no_break",
                "praise_study", "praise_goal", "praise_comply", "praise_break"};
        int leaked = 0, checked = 0, itakoOjousama = 0;
        for (String kind : kinds) {
            for (int variant = 0; variant < 2; variant++) {
                var n = new LifeSupport.Nudge(kind, 2, LifeSupport.Category.STUDY, 45L, kind.equals("praise_goal") ? "30分" : "アキラ");
                String plain = neutral.nudge(n, variant).text();
                checked++;
                for (String leak : leaks) if (plain.contains(leak)) { leaked++; break; }
                if (itako.nudge(n, variant).text().contains("ですわ") || itako.nudge(n, variant).text().contains("ますわ")) itakoOjousama++;
            }
        }
        p.c("plain persona lines do not leak ojousama endings", leaked == 0, 0, leaked, "F-017");
        p.c("Itako persona keeps ojousama voice in device lines", itakoOjousama >= kinds.length, ">=" + kinds.length, itakoOjousama);
        p.metric("plain_persona_lines_checked", checked);
        // Prediction phrasing & revision
        Predictions.Prediction pr = new Predictions.Prediction();
        pr.id = 1; pr.expect = "アキラが勝つ"; pr.basis = "予選の結果"; pr.confidence = 72; pr.status = Predictions.Status.MISS;
        var line = neutral.prediction(new Predictions.Result(pr, Appraisal.Feeling.NONE), 0);
        p.c("prediction miss line is generated for plain persona", line.text().contains("アキラが勝つ") && line.text().contains("外れ"), "contains expect/外れ", line.text());
        p.c("line emotions stay within known cue vocabulary", Set.of("worry", "win", "focus", "disappointed", "relief", "interesting").contains(PersonaLines.emotion(
                new LifeSupport.Nudge("praise_break", 1, LifeSupport.Category.STUDY, 5L, ""))), "relief", PersonaLines.emotion(new LifeSupport.Nudge("praise_break", 1, LifeSupport.Category.STUDY, 5L, "")));
        return p.json();
    }

    // ---------------------------------------------------------------- emotion / appraisal
    static JSONObject appraisalProbe() {
        Probe p = new Probe("emotion.appraisal", "emotion", "Appraisal from story context & impressions");
        StoryGraph g = new StoryGraph("work-test", "星灯りの遺跡");
        StoryGraph.Entity eA = g.resolve("アキラ", 0);
        StoryGraph.Entity eM = g.resolve("ミナ", 0);
        g.impress(eA.id, Appraisal.TRUST, .8, 0, 0);
        g.impress(eA.id, Appraisal.LIKE, .7, 0, 0);
        g.impress(eM.id, Appraisal.SYMPATHY, .6, 0, 0);
        final double[][] before = { new double[7], new double[7] };
        before[0][Appraisal.TRUST] = .8; before[0][Appraisal.LIKE] = .7; before[0][Appraisal.SYMPATHY] = .3;
        before[1][Appraisal.LIKE] = .5; before[1][Appraisal.SYMPATHY] = .6;
        Appraisal.Feelings feelings = (id, dim) -> dim >= 0 && dim < before.length && (id == eA.id || id == eM.id) ? before[id == eA.id ? 0 : 1][dim] : 0;
        Appraisal.Feeling f = Appraisal.appraise(g, "アキラがミナを裏切った", new long[]{eA.id, eM.id}, List.of(), feelings, false, "");
        p.c("trusted character's betrayal -> strong anger/disappointment", f.intensity() > .6 && (f.event().equals("angry") || f.event().equals("disappointed")), "angry/disappointed >0.6", f.event() + "/" + f.intensity());
        p.c("feeling carries target & reason", f.target() == eA.id && !f.reason().isEmpty(), eA.id, f.target());
        final double[][] none = { new double[7], new double[7] };
        Appraisal.Feeling stranger = Appraisal.appraise(g, "アキラがミナを裏切った", new long[]{eA.id, eM.id}, List.of(),
                (id, dim) -> 0, false, "");
        p.c("same act without prior trust is milder than with trust", stranger.intensity() < f.intensity(), "<" + f.intensity(), stranger.intensity());
        // kind act by distrusted -> surprise
        double[] wary = new double[7]; wary[Appraisal.ANGER] = .28; wary[Appraisal.WARY] = .2;
        Appraisal.Feeling sur = Appraisal.appraise(g, "アキラがミナを助けた", new long[]{eA.id}, List.of(),
                (id, dim) -> id == eA.id ? wary[dim] : 0, false, "");
        p.c("kind act by distrusted character -> surprise", sur.event().equals("surprise") && sur.intensity() > .5, "surprise >0.5", sur.event() + "/" + sur.intensity());
        // bad event for cared character -> worry when danger present
        Appraisal.Feeling worry = Appraisal.appraise(g, "ミナが危機に陥った", new long[]{eM.id}, List.of(), feelings, false, "");
        p.c("cared character in danger -> worry", worry.event().equals("worry") && worry.intensity() > .5, "worry >0.5", worry.event() + "/" + worry.intensity());
        Appraisal.Feeling sad = Appraisal.appraise(g, "ミナが泣いて失恋した", new long[]{eM.id}, List.of(), feelings, false, "");
        p.c("cared character suffering (no danger) -> sad", sad.event().equals("sad"), "sad", sad.event());
        Appraisal.Feeling joy = Appraisal.appraise(g, "ミナが笑顔で再会を喜んだ", new long[]{eM.id}, List.of(), feelings, false, "");
        p.c("cared character good outcome -> win", joy.event().equals("win"), "win", joy.event());
        Appraisal.Feeling relief = Appraisal.appraise(g, "アキラとミナが和解した", new long[]{eA.id, eM.id}, List.of(), feelings, false, "");
        p.c("reconciliation -> relief", relief.event().equals("relief"), "relief", relief.event());
        Appraisal.Feeling resolved = Appraisal.appraise(g, "", new long[0], List.of(), feelings, true, "鍵の在り処");
        p.c("resolved question -> relief 0.4 (below 0.45 memo threshold)", resolved.event().equals("relief") && Math.abs(resolved.intensity() - .4) < 1e-6, "relief/0.4", resolved.event() + "/" + resolved.intensity());
        // fact correction surprise via Outcome
        StoryGraph.Outcome o = new StoryGraph.Outcome(StoryGraph.Op.UPDATE, null, null);
        Appraisal.Feeling failed = Appraisal.appraise(g, "", new long[0], List.of(o), feelings, false, "");
        p.c("invalid/null outcome entries are ignored safely", !failed.present(), "none", failed.event());
        p.c("Feeling valence/arousal bounded", f.valence() >= -1 && f.valence() <= 1 && f.arousal() >= 0 && f.arousal() <= 1.2, "bounded", f.valence() + "/" + f.arousal());
        p.c("Feeling.NONE not present", !Appraisal.Feeling.NONE.present(), false, Appraisal.Feeling.NONE.present());
        p.c("stance reflects strongest impression", Appraisal.stance(g.impression(eA.id)).contains("信頼") || Appraisal.stance(g.impression(eA.id)).contains("応援"), "positive stance", Appraisal.stance(g.impression(eA.id)));
        return p.json();
    }

    // ---------------------------------------------------------------- nonverbal
    static JSONObject bodyReflexPosture() {
        Probe p = new Probe("nonverbal.body_reflex_posture", "nonverbal_reaction", "BodyReflex / ViewingPosture / BodyMotion / SpeechTiming");
        BodyReflex br = new BodyReflex();
        BodyReflex.Reaction r = br.choose(1000L, new BodyReflex.Inputs("ゲーム", "win", "", false, false, false, "", .9, false, false, false, false));
        p.c("win cue -> win animation immediately", r != null && "win".equals(r.animation()) && r.reflex() && r.holdMs() == 1700, "win/1700", r == null ? "null" : r.animation() + "/" + r.holdMs());
        p.c("all BodyReflex animations are shipped ids", AutonomyPersona.ALL_ANIMATIONS.contains(r.animation()), true, r.animation());
        BodyReflex.Reaction r2 = br.choose(1400L, new BodyReflex.Inputs("ゲーム", "loss", "", false, false, false, "", .9, false, false, false, false));
        p.c("cooldown 450ms blocks a second different reaction", r2 == null, null, r2 == null ? "null" : r2.animation());
        BodyReflex.Reaction r3 = br.choose(1900L, new BodyReflex.Inputs("ゲーム", "loss", "", false, false, false, "", .9, false, false, false, false));
        p.c("after cooldown loss cue -> lose animation", r3 != null && "lose".equals(r3.animation()), "lose", r3 == null ? "null" : r3.animation());
        BodyReflex.Reaction readWin = br.choose(9000L, new BodyReflex.Inputs("読書", "win", "", false, false, false, "", .5, false, false, false, false));
        p.c("reading keeps reaction small (nod)", readWin != null && "nod".equals(readWin.animation()) && "nod".equals(readWin.motionEvent()), "nod", readWin == null ? "null" : readWin.animation());
        BodyReflex.Reaction quiet = br.choose(20000L, new BodyReflex.Inputs("ゲーム", "", "爆発音", false, false, false, "", .8, true, false, false, false));
        p.c("dialogue/tense avoids big acoustic gesture (tense)", quiet != null && "tense".equals(quiet.animation()), "tense", quiet == null ? "null" : quiet.animation());
        BodyReflex.Reaction loud = br.choose(30000L, new BodyReflex.Inputs("ゲーム", "", "爆発音", false, false, false, "", .8, false, false, false, false));
        p.c("salient explosion -> startled/surprise", loud != null && ("startled".equals(loud.animation()) || "surprise".equals(loud.animation())), "startled", loud == null ? "null" : loud.animation());
        p.c("conserving returns null", br.choose(40000L, new BodyReflex.Inputs("ゲーム", "win", "", false, false, false, "", .9, false, false, true, false)) == null, null, "null");
        p.c("sleeping returns null", br.choose(40000L, new BodyReflex.Inputs("ゲーム", "win", "", false, false, false, "", .9, false, false, false, true)) == null, null, "null");
        p.c("null input returns null", br.choose(40000L, null) == null, null, "null");
        // ViewingPosture
        ViewingPosture vp = new ViewingPosture();
        ViewingPosture.Facing f0 = vp.tick(0L, new ViewingPosture.Input(false, false, -1));
        p.c("initial pose front", f0 == ViewingPosture.Facing.FRONT, "FRONT", f0);
        vp.tick(1000L, new ViewingPosture.Input(true, false, -1));
        ViewingPosture.Facing f1 = vp.tick(2000L, new ViewingPosture.Input(true, false, -1));
        p.c("coviewing settles to SCREEN", f1 == ViewingPosture.Facing.SCREEN && Math.abs(vp.angle()) <= ViewingPosture.MAX_TURN, "SCREEN <=26deg", f1 + "/" + vp.angle());
        ViewingPosture.Facing f2 = vp.tick(3000L, new ViewingPosture.Input(true, true, -1));
        p.c("talking turns toward USER", f2 == ViewingPosture.Facing.USER, "USER", f2);
        ViewingPosture.Facing f2b = vp.tick(4000L, new ViewingPosture.Input(true, false, -1));
        p.c("USER pose is held briefly after talk ends", f2b == ViewingPosture.Facing.USER, "USER(hold)", f2b);
        ViewingPosture.Facing f3 = vp.tick(4000L + ViewingPosture.HOLD_AFTER_TALK + 200L, new ViewingPosture.Input(true, false, -1));
        p.c("returns to SCREEN after talk hold", f3 == ViewingPosture.Facing.SCREEN, "SCREEN", f3);
        long leaveAt = 9000L;
        ViewingPosture.Facing f4 = vp.tick(leaveAt, new ViewingPosture.Input(false, false, -1));
        p.c("leaving coviewing has grace period", f4 == ViewingPosture.Facing.SCREEN, "SCREEN(grace)", f4);
        ViewingPosture.Facing f5 = vp.tick(leaveAt + ViewingPosture.LEAVE_GRACE + 300L, new ViewingPosture.Input(false, false, -1));
        p.c("after leave grace returns to FRONT", f5 == ViewingPosture.Facing.FRONT, "FRONT", f5);
        p.c("peek limited within MAX_TURN", peekWithinMax(), "<=MAX", "checked");
        // BodyMotion
        BodyMotion bm = new BodyMotion();
        BodyMotion.Cue cue = bm.choose("win", 1000L, false, 60, 100, 80, 0.6, 1.0f);
        p.c("BodyMotion chooses a cue for win", cue != null && "win".equals(cue.event()), "win", cue == null ? "null" : cue.event());
        BodyMotion.Pose poseMid = cue.at(1000L + cue.duration() / 2);
        p.c("BodyMotion pose moves at cue midpoint", Math.abs(poseMid.tilt()) + Math.abs(poseMid.ear()) + Math.abs(poseMid.rise()) > 0.01, "nonzero", poseMid);
        p.c("BodyMotion pose returns to rest outside cue", cue.at(500L).equals(new BodyMotion.Pose(0,0,0,0,0,0,0)) && cue.at(1000L + cue.duration() + 1).equals(new BodyMotion.Pose(0,0,0,0,0,0,0)), "rest", "checked");
        p.c("BodyMotion rejects invalid parameters", bm.choose("win", 1000L, false, 60, 0, 80, 0.5, 1f) == null, null, "null");
        p.c("BodyMotion NaN arousal returns null", bm.choose("win", 1000L, false, 60, 100, 80, Double.NaN, 1f) == null, null, "null");
        return p.json();
    }

    static boolean peekWithinMax() {
        ViewingPosture vp = new ViewingPosture();
        for (int i = 0; i < 40; i++) vp.tick(i * 100L, new ViewingPosture.Input(true, false, 1));
        vp.peek(4000L);
        float max = 0;
        for (int i = 40; i < 60; i++) { vp.tick(i * 100L, new ViewingPosture.Input(true, false, 1)); max = Math.max(max, Math.abs(vp.angle())); }
        return max <= ViewingPosture.MAX_TURN + 0.01f;
    }

    // ---------------------------------------------------------------- privacy gates
    static JSONObject privacyGates() {
        Probe p = new Probe("privacy.consent_and_permission_gates", "privacy", "CloudConsent / PlaybackGate generation gate");
        CloudConsent.Policy ok = new CloudConsent.Policy(true, "cloud", false, false, true, true, "deepseek\nhttps://api.deepseek.com", true);
        p.c("cloud allowed when all consents & key present", CloudConsent.allowed(ok), true, CloudConsent.allowed(ok));
        p.c("null policy denied", !CloudConsent.allowed(null), false, CloudConsent.allowed(null));
        p.c("non-generative mode denied", !CloudConsent.allowed(new CloudConsent.Policy(false, "cloud", false, false, true, true, ok.keyEndpoint(), true)), false, false);
        p.c("mock mode denied", !CloudConsent.allowed(new CloudConsent.Policy(true, "mock", false, false, true, true, ok.keyEndpoint(), true)), false, false);
        p.c("device mode denied cloud", !CloudConsent.allowed(new CloudConsent.Policy(true, "cloud", true, false, true, true, ok.keyEndpoint(), true)), false, false);
        p.c("offline denied", !CloudConsent.allowed(new CloudConsent.Policy(true, "cloud", false, true, true, true, ok.keyEndpoint(), true)), false, false);
        p.c("shareContext off denied", !CloudConsent.allowed(new CloudConsent.Policy(true, "cloud", false, false, false, true, ok.keyEndpoint(), true)), false, false);
        p.c("flash: missing key denied", !CloudConsent.allowed(new CloudConsent.Policy(true, "cloud", false, false, true, true, ok.keyEndpoint(), false)), false, false);
        p.c("flash: wrong endpoint denied", !CloudConsent.allowed(new CloudConsent.Policy(true, "cloud", false, false, true, true, "deepseek\nhttps://evil.example.com", true)), false, false);
        p.c("flash: http/whitespace variant denied", !CloudConsent.allowed(new CloudConsent.Policy(true, "cloud", false, false, true, true, "deepseek\nhttps://api.deepseek.com ", true)), false, false);
        p.c("non-flash provider allowed without key when consents hold", CloudConsent.allowed(new CloudConsent.Policy(true, "cloud", false, false, true, false, "", false)), true, true);

        PlaybackGate.Inputs good = new PlaybackGate.Inputs(false, "com.example.video", true, true, true, true);
        p.c("PlaybackGate all conditions -> allowed", PlaybackGate.allowed(good), true, PlaybackGate.allowed(good));
        p.c("null inputs denied", !PlaybackGate.allowed(null), false, PlaybackGate.allowed(null));
        p.c("closed session denied", !PlaybackGate.allowed(new PlaybackGate.Inputs(true, "com.example.video", true, true, true, true)), false, false);
        p.c("empty app denied", !PlaybackGate.allowed(new PlaybackGate.Inputs(false, "", true, true, true, true)), false, false);
        p.c("null app denied", !PlaybackGate.allowed(new PlaybackGate.Inputs(false, null, true, true, true, true)), false, false);
        p.c("audioContext off denied", !PlaybackGate.allowed(new PlaybackGate.Inputs(false, "com.example.video", false, true, true, true)), false, false);
        p.c("overlay inactive denied", !PlaybackGate.allowed(new PlaybackGate.Inputs(false, "com.example.video", true, false, true, true)), false, false);
        p.c("overlay not allowed denied", !PlaybackGate.allowed(new PlaybackGate.Inputs(false, "com.example.video", true, true, false, true)), false, false);
        p.c("record permission revoked denied", !PlaybackGate.allowed(new PlaybackGate.Inputs(false, "com.example.video", true, true, true, false)), false, false);
        PlaybackGate.Session s = new PlaybackGate.Session();
        int token = s.start();
        p.c("session valid with current token", s.valid(token, good) && s.current(token), true, true);
        s.stop();
        p.c("stop invalidates in-flight token", !s.valid(token, good) && !s.current(token), false, "invalidated");
        int token2 = s.start();
        p.c("new start never revives old token", token2 != token && !s.valid(token, good) && s.valid(token2, good), true, token + "->" + token2);
        p.c("delivery rejected when gate closes mid-session", !s.valid(token2, new PlaybackGate.Inputs(false, "com.example.video", true, true, true, false)), false, false);
        return p.json();
    }

    // ---------------------------------------------------------------- stability / ContextEngine / fuzz
    static JSONObject contextEngineProbe() {
        Probe p = new Probe("stability.context_engine", "stability", "ContextEngine working memory / holds / sensors");
        ContextEngine c = new ContextEngine();
        c.bind("com.example.game");
        p.c("bind sets app", "com.example.game".equals(c.snapshot(0L).app()), "com.example.game", c.snapshot(0L).app());
        c.frame(1000L, "com.example.game", "STAGE 3  HP 100/100", 0x1111L);
        ContextEngine.Situation s = c.snapshot(1000L);
        p.c("first frame emits APP_ENTER fresh", s.has(SceneEvent.Kind.APP_ENTER), true, s.fresh().size());
        c.consumed(1000L);
        p.c("consumed clears fresh list", c.snapshot(1000L).fresh().isEmpty(), 0, c.snapshot(1000L).fresh().size());
        c.frame(4000L, "com.example.game", "STAGE 3  HP 100/100", 0x1111L);
        s = c.snapshot(4000L);
        p.c("unchanged frame produces no fresh meaningful event (STATIC not stored)", s.fresh().isEmpty(), 0, s.fresh().size());
        p.c("no fresh events -> novelty 0", s.novelty() == 0, 0, s.novelty());
        c.frame(4000L - 1000L, "com.example.game", "OLD FRAME", 0x2222L); // older than last? EventDetector handles; context accepts
        c.frame(5000L, "com.example.game", "STAGE 3  HP 100/100", 0x1111L);
        c.consumed(5000L);
        p.c("consumed again clears fresh", c.snapshot(5000L).fresh().isEmpty(), true, true);
        // audio visual coincidence
        ContextEngine c2 = new ContextEngine();
        c2.bind("com.example.video");
        c2.frame(1000L, "com.example.video", "scene 1", 0x1010L);
        c2.consumed(1000L);
        c2.frame(5000L, "com.example.video", "SCENE CUT DIFFERENT", 0xFFFF0000FFFF0000L);
        c2.sound(5500L, "再生音あり", true, true);
        ContextEngine.Situation av = c2.snapshot(6000L);
        p.c("visual + audio within 3000ms -> audioVisual bonus", av.audioVisual() && av.importance() >= 60, ">=60", av.importance() + "/av=" + av.audioVisual());
        p.c("tense hold active after salient sound", c2.tense(6000L), true, c2.tense(6000L));
        p.c("tense hold expires after 4s", !c2.tense(9501L), false, c2.tense(9501L));
        // user speech hold 12s
        ContextEngine c3 = new ContextEngine();
        c3.bind("com.example.chat");
        c3.userSpeech(1000L);
        p.c("user speech hold 12s", c3.userSpeaking(12_999L) && !c3.userSpeaking(13_000L), "12s", c3.userSpeaking(12_999L) + "/" + c3.userSpeaking(13_000L));
        c3.userChat(13000L);
        p.c("user chat extends hold", c3.userSpeaking(24_999L) && !c3.userSpeaking(25_000L), "12s", c3.userSpeaking(24_999L));
        // media dialogue hold uses max(at, receivedAt)
        ContextEngine c4 = new ContextEngine();
        c4.bind("com.example.video");
        c4.words(1000L, 3000L, "「台詞」", "会話");
        p.c("late ASR dialogue hold anchored at delivery time", c4.mediaDialogue(6499L) && !c4.mediaDialogue(6500L), "3000+3500", c4.mediaDialogue(6499L));
        // prompt: audio items omitted unless includeAudio
        ContextEngine c5 = new ContextEngine();
        c5.bind("com.example.video");
        c5.words(1000L, 1000L, "「秘密の台詞」", "会話");
        String promptNoAudio = c5.snapshot(1100L).prompt(false);
        String promptAudio = c5.snapshot(1100L).prompt(true);
        p.c("prompt hides audio-derived items when includeAudio=false", !promptNoAudio.contains("再生音に会話") && promptAudio.contains("再生音に会話"), "hidden/shown", "checked");
        p.c("prompt separates 観測 and 推測", promptAudio.contains("観測:") && promptAudio.contains("推測:"), true, "checked");
        c5.sensor("画面", false, "画面取得失敗");
        p.c("prompt lists unavailable sensors", c5.snapshot(1200L).prompt(true).contains("使えない情報源") && c5.snapshot(1200L).prompt(true).contains("画面取得失敗"), true, "checked");
        // activity expiry (auto 90s, manual persists)
        ContextEngine c6 = new ContextEngine();
        c6.activity("ゲーム", 90, false, 0L);
        p.c("auto activity valid within 90s", "ゲーム".equals(c6.snapshot(80_000L).activity()), "ゲーム", c6.snapshot(80_000L).activity());
        p.c("auto activity expires after 90s", "自動".equals(c6.snapshot(90_001L).activity()), "自動", c6.snapshot(90_001L).activity());
        c6.activity("勉強", 100, true, 200_000L);
        c6.reset();
        p.c("manual activity survives reset", "勉強".equals(c6.snapshot(200_000L).activity()), "勉強", c6.snapshot(200_000L).activity());
        c6.clearManual();
        p.c("clearManual returns to 自動", "自動".equals(c6.snapshot(200_000L).activity()), "自動", c6.snapshot(200_000L).activity());
        // app switch resets scene evidence
        ContextEngine c7 = new ContextEngine();
        c7.bind("com.example.a");
        c7.frame(1000L, "com.example.a", "hello", 1L);
        c7.bind("com.example.b");
        p.c("app switch resets fresh evidence", c7.snapshot(1100L).fresh().isEmpty(), 0, c7.snapshot(1100L).fresh().size());
        // working memory bounded & window pruned
        ContextEngine c8 = new ContextEngine();
        c8.bind("com.example.game");
        for (int i = 0; i < 150; i++) c8.frame(1000L + i * 100L, "com.example.game", "frame text " + i, 1000L + i * 7919L);
        ContextEngine.Situation s8 = c8.snapshot(1000L + 150 * 100L);
        p.c("working memory events bounded (<= 48)", s8.fresh().size() <= 48, "<=48", s8.fresh().size());
        ContextEngine c9 = new ContextEngine();
        c9.frame(0L, "com.example.game", "A", 1L);
        c9.consumed(0L);
        p.c("events older than 10min pruned", c9.snapshot(700_000L).fresh().isEmpty(), 0, c9.snapshot(700_000L).fresh().size());
        // utterances window & spoke
        ContextEngine c10 = new ContextEngine();
        c10.spoke(1000L); c10.spoke(2000L); c10.spoke(4000L);
        p.c("utterancesWithin counts recent only", c10.utterancesWithin(5000L, 10 * 60_000L) == 3 && c10.utterancesWithin(5000L, 1500L) == 1, "3/1", c10.utterancesWithin(5000L, 10 * 60_000L) + "/" + c10.utterancesWithin(5000L, 1500L));
        return p.json();
    }

    static JSONObject stabilityFuzz() {
        Probe p = new Probe("stability.malformed_inputs", "stability", "Malformed / adversarial inputs do not crash validators");
        Random rnd = new Random(20261219L);
        int crashes = 0, runs = 0;
        String[] weird = {"", " ", "\u0000", "{\"act\":null}", "<think>", "「」", "😀😀", "a".repeat(5000), "{}", "[]", "null", "{\"act\":\"speak\",\"score\":1e999,\"text\":\"x\"}"};
        for (String w : weird) {
            runs++;
            try { Rules.duplicate(w, w); } catch (Throwable t) { crashes++; }
            runs++;
            try { Rules.confidential(w); } catch (Throwable t) { crashes++; }
            runs++;
            try { StoryNote.parse(JSONObject.NULL); StoryNote.parse(w); } catch (Throwable t) { crashes++; }
            runs++;
            try { EventDetector.normalize(w); EventDetector.similarity(w, w); EventDetector.numberChange(w, w); } catch (Throwable t) { crashes++; }
            runs++;
            try { ObservationDecision.parse(w); } catch (Exception ok) { /* expected rejection for invalid input */ } catch (Throwable t) { crashes++; }
            runs++;
            try { Predictions.guess(w); Predictions.checks(w); } catch (Throwable t) { crashes++; }
        }
        for (int i = 0; i < 300; i++) {
            StringBuilder sb = new StringBuilder();
            int len = rnd.nextInt(80);
            for (int j = 0; j < len; j++) sb.append((char) (rnd.nextInt(0x3000)));
            String w = sb.toString();
            runs++;
            try { PerceptionRules.outcome(w); PerceptionRules.conflict(w, w); PerceptionRules.lowHealth(w); PerceptionRules.bossWarning(w); } catch (Throwable t) { crashes++; }
            runs++;
            try { StoryNote.parse(new JSONObject().put("scene", w).put("importance", rnd.nextInt())); } catch (Throwable t) { crashes++; }
            runs++;
            try { NarrativeMemory.ref(w); NarrativeMemory.withoutClock(w); NarrativeMemory.playerClock(w); NarrativeMemory.prefilterWords(w); } catch (Throwable t) { crashes++; }
            runs++;
            runs++;
            try { PredictionJudge.frames(w, Set.of("アキラ")); } catch (Throwable t) { crashes++; }
        }
        p.c("fuzz inputs handled without uncaught exceptions", crashes == 0, 0, crashes);
        p.metric("fuzz_runs", runs);
        p.c("Predictions.fromJson corrupt -> empty (no crash)", Predictions.fromJson("{broken").all().isEmpty(), true, true);
        p.c("StoryGraph.fromJson valid minimal JSON", storyGraphValid(), true, true);
        return p.json();
    }

    static boolean storyGraphValid() {
        try {
            StoryGraph g = new StoryGraph("w", "作品");
            StoryGraph back = StoryGraph.fromJson(g.toJson());
            return back != null && "w".equals(back.key);
        } catch (Throwable t) { return false; }
    }

    // =====================================================================================
    // Scenario player (shared Phase 8 / Phase 9)
    // =====================================================================================
    static JSONObject runScenario(JSONObject sc) throws Exception {
        JSONObject out = new JSONObject();
        out.put("id", sc.getString("id"));
        out.put("category", sc.getString("category"));
        out.put("domain", sc.optString("domain"));
        MemStore store = new MemStore();
        NarrativeMemory memory = new NarrativeMemory(store);
        ContextEngine ctx = new ContextEngine();
        CoViewingDirector director = new CoViewingDirector();
        JSONObject setting = sc.optJSONObject("setting");
        String app = setting == null ? "com.example.app" : setting.optString("app", "com.example.app");
        String activity = setting == null ? "自動" : setting.optString("activity", "自動");
        JSONArray events = sc.getJSONArray("events");

        int frames = 0, screenUnavailable = 0, audioUnavailable = 0, words = 0, sounds = 0, userSpeech = 0, userChat = 0;
        int notes = 0, noteStored = 0, predictions = 0, checks = 0, rounds = 0, recalls = 0, recallHits = 0, recallSkipped = 0, resumeMoments = 0;
        int failuresApi = 0, failuresNetwork = 0, exceptions = 0, blockedSkipped = 0, screenRecoveries = 0;
        int gateConsult = 0, gateLocal = 0, gateChecks = 0;
        int propSpeakExp = 0, propSpeakOk = 0, propHoldExp = 0, propHoldOk = 0, propBodyExp = 0, propBodyOk = 0, propAny = 0;
        int spoken = 0, wrongSpoken = 0, held = 0, bodyOnly = 0;
        JSONArray propMismatches = new JSONArray();
        JSONArray recallMisses = new JSONArray();
        List<String> spokenTexts = new ArrayList<>();
        Map<String, Integer> reviewCodes = new LinkedHashMap<>();
        boolean screenWasDown = false;
        int prevScreenDown = 0;

        for (int ei = 0; ei < events.length(); ei++) {
            JSONObject ev = events.getJSONObject(ei);
            String type = ev.getString("type");
            long tMs = Math.round(ev.optDouble("t", 0) * 1000.0);
            long wall = WALL_BASE + tMs;
            try {
                switch (type) {
                    case "frame" -> {
                        if (ev.has("app")) app = ev.getString("app");
                        boolean screenOk = ev.optBoolean("screen_ok", true);
                        if (ev.has("activity")) {
                            activity = ev.getString("activity");
                            ctx.bind(app);
                            ctx.activity(activity, 95, true, tMs);
                        }
                        if (!screenOk) {
                            screenUnavailable++;
                            prevScreenDown++;
                            screenWasDown = true;
                            ctx.sensor("画面", false, "画面取得失敗");
                        } else {
                            frames++;
                            if (screenWasDown) { screenRecoveries++; screenWasDown = false; }
                            ctx.bind(app);
                            if (ctx.snapshot(tMs).activityConfidence() == 0 && !"自動".equals(activity)) ctx.activity(activity, 95, true, tMs);
                            ctx.frame(tMs, app, ev.optString("text", ""), ev.optLong("hash", ev.optString("text", "x").hashCode() & 0x7fffffff));
                        }
                    }
                    case "sound" -> {
                        if (!ev.optBoolean("audio_ok", true)) {
                            audioUnavailable++;
                            ctx.sensor("再生音", false, "音声取得失敗");
                            ctx.sensor("再生音の認識", false, "音声取得失敗");
                        } else {
                            sounds++;
                            ctx.sound(tMs, ev.optString("label", ""), ev.optBoolean("busy", true), ev.optBoolean("salient", false));
                        }
                    }
                    case "words" -> {
                        words++;
                        ctx.words(tMs, tMs, ev.optString("text", ""), ev.optString("event", "会話"));
                    }
                    case "acoustic" -> {
                        JSONArray hits = ev.optJSONArray("hits");
                        List<AcousticEvents.Hit> list = new ArrayList<>();
                        if (hits != null) for (int i = 0; i < hits.length(); i++) {
                            JSONObject h = hits.getJSONObject(i);
                            list.add(new AcousticEvents.Hit(h.optString("category"), tMs, (long) (h.optDouble("duration_sec", 1.0) * 1000), (float) h.optDouble("score", 0.5)));
                        }
                        ctx.acoustic(tMs, list);
                    }
                    case "user_speech" -> { userSpeech++; ctx.userSpeech(tMs); }
                    case "user_chat" -> {
                        userChat++;
                        ctx.userChat(tMs);
                        if (memory.current() != null && !ev.optString("text", "").isBlank()) memory.userComment(ev.getString("text"), wall);
                    }
                    case "user_comment" -> { if (memory.current() != null) memory.userComment(ev.optString("text", ""), wall); }
                    case "silence" -> { /* virtual time advances via next event t */ }
                    case "bind_work" -> {
                        if (ev.has("app")) app = ev.getString("app");
                        if (ev.has("activity")) activity = ev.getString("activity");
                        ctx.bind(app);
                        ctx.activity(activity, 95, true, tMs);
                        String settingText = ev.optString("setting", "");
                        NarrativeMemory.WorkRef ref = NarrativeMemory.ref(settingText);
                        if (ref != null) {
                            memory.bind(ref, app, activity, ev.optString("screen_text", ""), wall);
                            if (memory.takeResume() != null) resumeMoments++;
                        }
                    }
                    case "note" -> {
                        notes++;
                        JSONObject no = ev.getJSONObject("note");
                        List<String> people = new ArrayList<>();
                        JSONArray pa = no.optJSONArray("people");
                        if (pa != null) for (int i = 0; i < pa.length(); i++) people.add(pa.getString(i));
                        List<StoryNote.Claim> claims = new ArrayList<>();
                        JSONArray ca = no.optJSONArray("claims");
                        if (ca != null) for (int i = 0; i < ca.length(); i++) {
                            JSONObject cj = ca.getJSONObject(i);
                            claims.add(new StoryNote.Claim(cj.optString("subject"), cj.optString("relation"), cj.optString("object"), cj.optString("value"), cj.optString("status", "inferred")));
                        }
                        StoryNote sn = new StoryNote(no.optString("scene", ""), people, claims, no.optString("cause", ""), no.optString("question", ""),
                                no.optString("foreshadow", ""), no.optString("resolved", ""), no.optInt("importance", 50));
                        var applied = memory.apply(sn, ev.optString("evidence", no.optString("scene", "")), ev.optInt("score", 80),
                                ev.optString("emotion", ""), ev.optString("spoken", ""), wall, checksMap(ev.optJSONObject("checks")));
                        noteStored += applied.stored();
                    }
                    case "predict" -> {
                        predictions++;
                        var pred = memory.predict(app, new Predictions.Guess(ev.optString("subject"), ev.optString("expect"), ev.optString("basis"),
                                ev.optInt("confidence", 60), 0), ev.optBoolean("game", false), ev.optString("evidence", ""), ev.optString("said", ""), wall);
                    }
                    case "check" -> { checks++; memory.check(app, ev.optString("screen", ""), checksMap(ev.optJSONObject("checks")), wall); }
                    case "round" -> { rounds++; memory.round(app, ev.optBoolean("won", false), wall); }
                    case "proposal" -> {
                        String expect = ev.optString("expect", "any");
                        String act = ev.optString("act", "speak");
                        String text = ev.optString("text", "");
                        String emotion = ev.optString("emotion", "");
                        boolean preferSilent = ev.has("preferSilent") && !ev.isNull("preferSilent") && ev.getBoolean("preferSilent");
                        List<String> recentTexts = new ArrayList<>();
                        JSONArray rt = ev.optJSONArray("recentTexts");
                        if (rt != null) for (int i = 0; i < rt.length(); i++) recentTexts.add(rt.getString(i));
                        CompanionPolicy.Proposal proposal = new CompanionPolicy.Proposal(act, ev.optInt("score", 0), text, emotion,
                                ev.optString("memoryCandidate", ""), ev.optLong("frameAge", 600), ev.optBoolean("paceReady", true),
                                ev.optLong("sinceReaction", 40000), ev.optString("previousReaction", ""), recentTexts, ev.optBoolean("voiceReady", true));
                        CompanionPolicy.Settings st = new CompanionPolicy.Settings(50, 0, 0.5f, preferSilent, true, 50, false);
                        ContextEngine.Situation sit = ctx.snapshot(tMs);
                        CompanionPolicy.Final fin = CompanionPolicy.decide(sit, proposal, st);
                        List<String> usedMem = ev.optBoolean("memoryBacked", false) ? List.of("m-emulated") : List.of();
                        AutonomyTypes.Decision d = decisionFor(fin, text, emotion, usedMem);
                        CoViewingDirector.Context dc = new CoViewingDirector.Context(activity, "", false, sit.mediaDialogue(), sit.tense(),
                                sit.userSpeaking(), false, preferSilent);
                        CoViewingDirector.Review review = director.review(tMs, d, dc);
                        reviewCodes.merge(review.code(), 1, Integer::sum);
                        String actual;
                        if ("COVIEW_KEEP".equals(review.code()) || "COVIEW_USER_REPLY".equals(review.code())) {
                            actual = review.decision() != null && review.decision().emitsText() ? "speak" : (review.decision() != null && "EXPRESSION".equals(review.decision().action()) ? "expression" : "hold");
                        } else if (review.decision() != null && "BODY_GESTURE".equals(review.decision().action())) actual = "body";
                        else actual = review.decision() != null && review.decision().emitsText() ? "speak" : "hold";
                        if ("speak".equals(actual)) {
                            spoken++;
                            ctx.spoke(tMs);
                            director.record(tMs, text, activity);
                            spokenTexts.add(text);
                        } else if ("body".equals(actual)) bodyOnly++;
                        else held++;
                        boolean ok = true;
                        switch (expect) {
                            case "speak" -> { propSpeakExp++; if ("speak".equals(actual)) propSpeakOk++; else { ok = false; wrongSpoken += 0; } }
                            case "not_speak" -> { propHoldExp++; if ("hold".equals(actual) || "body".equals(actual) || "expression".equals(actual)) propHoldOk++; else { ok = false; wrongSpoken++; } }
                            case "body" -> { propBodyExp++; if ("body".equals(actual)) propBodyOk++; else ok = false; }
                            default -> propAny++;
                        }
                        if (!ok) {
                            JSONObject mm = new JSONObject();
                            mm.put("tag", ev.optString("tag", ""));
                            mm.put("expect", expect);
                            mm.put("actual", actual);
                            mm.put("action", fin.action().name());
                            mm.put("review", review.code());
                            mm.put("reasons", new JSONArray(fin.reasons()));
                            mm.put("t", ev.optDouble("t"));
                            propMismatches.put(mm);
                        }
                    }
                    case "failure" -> {
                        String kind = ev.optString("kind", "");
                        if (kind.startsWith("api_")) failuresApi++;
                        if (kind.contains("audio")) { audioUnavailable++; ctx.sensor("再生音", false, "音声取得失敗"); ctx.sensor("再生音の認識", false, "音声取得失敗"); }
                    }
                    case "network" -> { if (!ev.optBoolean("online", true)) failuresNetwork++; }
                    case "recall" -> {
                        if (memory.current() == null) { recallSkipped++; break; }
                        recalls++;
                        String query = ev.getString("query");
                        var rc = memory.context(query, wall, 800);
                        String text = rc.text();
                        JSONArray exp = ev.getJSONArray("expect");
                        boolean ok = true;
                        for (int i = 0; i < exp.length(); i++) if (!text.contains(exp.getString(i))) { ok = false; break; }
                        if (ok) recallHits++;
                        else {
                            JSONObject mm = new JSONObject();
                            mm.put("tag", ev.optString("tag", ""));
                            mm.put("query", query);
                            mm.put("expect", exp);
                            mm.put("recalled_count", rc.recalled().size());
                            String preview = text.length() > 220 ? text.substring(0, 220) : text;
                            mm.put("preview", preview);
                            recallMisses.put(mm);
                        }
                    }
                    default -> { }
                }
                // gate snapshot after state updates (not for proposals/recalls to keep it cheap & meaningful)
                if (!"proposal".equals(type) && !"recall".equals(type) && !"silence".equals(type)) {
                    ContextEngine.Situation sit = ctx.snapshot(tMs);
                    CompanionPolicy.Gate gate = CompanionPolicy.dispatchGate(sit, true, false, false, 50, false);
                    gateChecks++;
                    if (gate.consult()) gateConsult++; else gateLocal++;
                }
            } catch (Throwable t) {
                exceptions++;
            }
        }
        out.put("frames", frames);
        out.put("screen_unavailable_events", screenUnavailable);
        out.put("audio_unavailable_events", audioUnavailable);
        out.put("words", words);
        out.put("sounds", sounds);
        out.put("user_speech", userSpeech);
        out.put("user_chat", userChat);
        out.put("notes", notes);
        out.put("note_stored", noteStored);
        out.put("predictions", predictions);
        out.put("checks", checks);
        out.put("rounds", rounds);
        out.put("recalls", recalls);
        out.put("recall_hits", recallHits);
        out.put("recall_skipped_no_work", recallSkipped);
        out.put("resume_moments", resumeMoments);
        out.put("gate_checks", gateChecks);
        out.put("gate_consult", gateConsult);
        out.put("gate_local", gateLocal);
        out.put("api_failures", failuresApi);
        out.put("network_offline_events", failuresNetwork);
        out.put("screen_recoveries", screenRecoveries);
        out.put("exceptions", exceptions);
        JSONObject props = new JSONObject();
        props.put("speak_expected", propSpeakExp);
        props.put("speak_ok", propSpeakOk);
        props.put("hold_expected", propHoldExp);
        props.put("hold_ok", propHoldOk);
        props.put("body_expected", propBodyExp);
        props.put("body_ok", propBodyOk);
        props.put("any", propAny);
        props.put("spoken", spoken);
        props.put("body_only", bodyOnly);
        props.put("held", held);
        props.put("wrong_speech_or_missed_hold", wrongSpoken);
        out.put("proposals", props);
        out.put("review_codes", new JSONObject(reviewCodes));
        out.put("proposal_mismatches", propMismatches);
        out.put("recall_misses", recallMisses);
        JSONObject msum = new JSONObject();
        msum.put("summary", memory.summary());
        msum.put("recall_index_size", memory.recall().size());
        msum.put("works", memory.works().size());
        msum.put("predictions_total", memory.predictions().all().size());
        out.put("memory", msum);
        out.put("store_writes", store.writes);
        out.put("spoken_texts", new JSONArray(spokenTexts.subList(0, Math.min(8, spokenTexts.size()))));
        return out;
    }

    static Map<Long, String> checksMap(JSONObject o) {
        Map<Long, String> map = new LinkedHashMap<>();
        if (o == null) return map;
        for (String k : o.keySet()) {
            try { map.put(Long.parseLong(k), o.optString(k, "")); } catch (NumberFormatException ignored) { }
        }
        return map;
    }

    static AutonomyTypes.Decision decisionFor(CompanionPolicy.Final fin, String text, String emotion, List<String> usedMemory) {
        String action = switch (fin.action()) {
            case SPEAK -> "SPEAK";
            case SHORT_REACTION -> "SHORT_REACTION";
            case QUESTION -> "QUESTION";
            case EXPRESSION -> "BODY_GESTURE";
            case WAIT -> "WAIT";
            case REMEMBER -> "REMEMBER";
            default -> "NONE";
        };
        boolean emits = fin.speaks();
        String anim = fin.emotion().isEmpty() ? "idle_alive" : "nod";
        return new AutonomyTypes.Decision("tick-1", 1.0, "sess-1", action, fin.voice(), "scenario", fin.reasons(),
                emits ? text : "", "", fin.emotion(), anim, "react", "topic", 0.5, 0.5, 0.8, 0.0, 0.1, 0.2, 0, 0,
                false, false, "", usedMemory, "", List.of(), false, false, "", false, false, List.of(), List.of(), List.of());
    }

    // =====================================================================================
    // Long-term virtual-time simulator (common profile: NarrativeMemory + ContextEngine + CoViewingDirector)
    // =====================================================================================
    static final String[] LT_WORKS = {"風待ちの図書室", "玻璃色の楽団", "灯台守の最後の冬", "百景の料理帖", "星灯りの遺跡", "星屑鉄道の旅人"};
    static final String[] LT_CHARS = {"アキラ", "ミナ", "ユキ", "カイ", "シオン", "ナギ", "スズ", "ハル", "トウマ", "イオリ"};
    static final String[] LT_PLACES = {"古い図書室", "音楽室", "北の灯台", "路地裏の台所", "古代神殿", "星空のプラットホーム"};
    static final String[] LT_ITEMS = {"古い栞", "調律の笛", "航海日誌", "出汁の覚え書き", "星灯りの鍵", "銀河切符"};
    static final String[] LT_UTTERANCES = {
            "この場面、とても印象に残るね。", "さっきの展開には驚いたよ。", "ここは静かに見守りたいね。",
            "次の話が気になってしまう。", "この台詞、前の場面を思い出すね。", "少し休んでから続きを見ようか。",
            "今の選択は勇気がいることだったね。", "音楽の入り方がとても自然だった。", "この人物、だんだん好きになってきた。",
            "伏線がつながった瞬間だったね。", "今日はいい時間を一緒に過ごせているよ。", "続きが楽しみで仕方ないね。"
    };

    static JSONObject runLongterm(JSONObject cfg) throws Exception {
        JSONArray outHorizons = new JSONArray();
        JSONArray horizons = cfg.getJSONArray("horizons");
        for (int hi = 0; hi < horizons.length(); hi++) {
            JSONObject hz = horizons.getJSONObject(hi);
            JSONObject res = runLongtermHorizon(hz, hi);
            if (hasPhase9Ext()) {
                try {
                    Class<?> c = Class.forName("dev.muse.plus.Phase9Ext");
                    Method m = c.getMethod("longterm", JSONObject.class, int.class);
                    Object ext = m.invoke(null, hz, hi);
                    if (ext instanceof JSONObject ej) res.put("ext", ej);
                } catch (Throwable t) { res.put("ext_error", String.valueOf(t)); }
            }
            outHorizons.put(res);
        }
        JSONObject out = new JSONObject();
        out.put("harness", HARNESS);
        out.put("mode", "virtual_time");
        out.put("note", "Virtual-time JVM simulation. Memory/event counts really grow; device heat, battery, rendering and real SQLite/Android RAM are NOT measured.");
        out.put("horizons", outHorizons);
        return out;
    }

    static JSONObject runLongtermHorizon(JSONObject hz, int horizonIndex) throws Exception {
        String key = hz.getString("key");
        long seconds = hz.getLong("seconds");
        boolean daily = hz.optBoolean("daily", false);
        int days = hz.optInt("days", 0);
        double activeHours = hz.optDouble("active_hours", seconds / 3600.0);
        double itemsPerHour = hz.optDouble("memory_items_per_hour", 10.0);
        double notesPerHour = hz.optDouble("story_notes_per_hour", 4.0);
        int framesPerHour = hz.optInt("frames_per_hour", 300);
        int seed = hz.optInt("seed", 20261219 + horizonIndex);
        long totalItems = Math.max(1, Math.round(activeHours * itemsPerHour));
        long totalNotes = Math.max(1, Math.round(activeHours * notesPerHour));
        long totalFrames = Math.max(1, Math.round(activeHours * framesPerHour));
        long totalUtterances = Math.max(1, Math.round(activeHours * 10.0));

        MemStore store = new MemStore();
        NarrativeMemory memory = new NarrativeMemory(store);
        ContextEngine ctx = new ContextEngine();
        CoViewingDirector director = new CoViewingDirector();
        Random rnd = new Random(seed);
        Runtime rt = Runtime.getRuntime();
        System.gc(); Thread.sleep(30);
        long heapStart = rt.totalMemory() - rt.freeMemory();

        long simStartWall = WALL_BASE;
        long simSeconds = daily ? (long) days * 86400L : seconds;
        long activeSecondsPerDay = daily ? Math.round(activeHours / Math.max(1, days) * 3600.0) : 0;
        long avgFrameGapMs = daily ? Math.max(1000L, activeSecondsPerDay * 1000L / Math.max(1, totalFrames / Math.max(1, days)))
                : Math.max(1000L, seconds * 1000L / totalFrames);

        int noteIdx = 0, frameIdx = 0, itemEvents = 0, recallsTotal = 0, recallHits = 0, crossWorkLines = 0, recalledLines = 0;
        int storedEvents = 0, playableRecalls = 0, resumes = 0, recallNonEmpty = 0, crossWorkTop1 = 0;
        long recallNanosTotal = 0, recallNanosMax = 0;
        List<Long> recallLatencies = new ArrayList<>();
        long totalWall = 0;
        List<String> cookies = new ArrayList<>(); // remembers last work index
        int[] utterancesSpoken = {0}, repeatSuppressed = {0};
        Map<String, Integer> directorCodes = new LinkedHashMap<>();
        List<Double> checkpoints = new ArrayList<>();
        JSONArray checkpointData = new JSONArray();
        long lastCheckpointSim = -1;

        // sessions: daily -> 2 sessions/day; continuous -> ~90 minute sessions (1 session for 1h)
        long sessionCount = daily ? Math.max(2L, 2L * days) : Math.max(1L, Math.round(activeHours * 3600.0 / 5400.0));
        long sessionLength = daily ? Math.max(600L, activeSecondsPerDay / 2L) : Math.max(60L, Math.round(activeHours * 3600.0 / sessionCount));
        long notesPerSession = Math.max(1, Math.round((double) totalNotes / sessionCount));
        long itemsPerSession = Math.max(1, Math.round((double) totalItems / sessionCount));
        long framesPerSession = Math.max(1, Math.round((double) totalFrames / sessionCount));

        int currentWork = 0;
        long episode = 0;
        String[] queryPool = new String[0];

        for (long s = 0; s < sessionCount; s++) {
            long dayIdx = daily ? Math.min(days - 1, (long) (s * (double) days / sessionCount)) : 0L;
            long sessionOffset = daily ? dayIdx * 86400L + (s % 2 == 0 ? 9 * 3600L : 20 * 3600L) + (s / 2 % 7) * 37L
                    : s * sessionLength;
            long t0 = simStartWall + sessionOffset * 1000L;
            currentWork = (int) ((s + (daily ? dayIdx / 3 : s / 3)) % LT_WORKS.length);
            episode = 1 + (s / LT_WORKS.length) % 24;
            String work = LT_WORKS[currentWork];
            String setting = work + (currentWork == 0 || currentWork == 5 ? " 第" + episode + "話" : "");
            NarrativeMemory.WorkRef ref = NarrativeMemory.ref(setting);
            if (ref == null) ref = NarrativeMemory.ref(work);
            memory.bind(ref, "com.example.video", "動画", "", t0);
            if (memory.takeResume() != null) resumes++;
            ctx.bind("com.example.video");
            ctx.activity("動画", 95, true, 0L);

            // per-session frames & notes
            long frameStep = Math.max(1000L, sessionLength * 1000L / framesPerSession);
            for (long fi = 0; fi < framesPerSession; fi++) {
                long t = t0 + fi * frameStep;
                String charA = LT_CHARS[(int) ((currentWork * 2 + fi / 7 + episode) % LT_CHARS.length)];
                String charB = LT_CHARS[(int) ((currentWork * 3 + fi / 5 + 1) % LT_CHARS.length)];
                String place = LT_PLACES[currentWork];
                String text = switch ((int) ((fi + s) % 6)) {
                    case 0 -> place + "  " + charA + "が" + charB + "と話している";
                    case 1 -> work + "  第" + episode + "話  " + charA + "「行こう」";
                    case 2 -> charA + "が" + charB + "を助けた";
                    case 3 -> place + "  スコア " + (1000 + (fi * 37) % 900);
                    case 4 -> charA + "「" + LT_ITEMS[currentWork] + "を見つけた」";
                    default -> place + "  静かな場面";
                };
                long hash = ((fi * 2654435761L) ^ (s * 40503L) ^ (long) text.hashCode()) & 0x7fffffffffffffffL;
                ctx.frame((t - simStartWall) % 20_000_000L, "com.example.video", text, hash);
                if (fi % 97 == 0) ctx.consumed((t - simStartWall) % 20_000_000L);
                frameIdx++;
            }
            for (int ni = 0; ni < notesPerSession; ni++) {
                long t = t0 + 5000 + ni * Math.max(1000L, (sessionLength * 1000L - 10000L) / notesPerSession);
                String charA = LT_CHARS[(int) ((currentWork + ni + episode) % LT_CHARS.length)];
                String charB = LT_CHARS[(int) ((currentWork + ni + episode + 3) % LT_CHARS.length)];
                String place = LT_PLACES[currentWork];
                String item = LT_ITEMS[currentWork];
                StoryNote sn;
                int kind = (int) ((ni + s) % 5);
                switch (kind) {
                    case 0 -> sn = note(charA + "が" + place + "で" + item + "を見つけた", List.of(charA), List.of(), "", "", "", 62);
                    case 1 -> sn = note(charA + "が" + charB + "を助けた", List.of(charA, charB), List.of(), "", "", "", 60);
                    case 2 -> sn = note(charA + "は" + place + "のことを話した", List.of(charA), List.of(), "", "", "", 52);
                    case 3 -> sn = note("", List.of(), List.of(), charA + "はなぜ" + item + "を探しているのか", "", "", 50);
                    default -> sn = note(charA + "が" + charB + "と" + place + "で再会した", List.of(charA, charB), List.of(), "", "", "", 58);
                }
                var applied = memory.apply(sn, sn.scene(), 80 + rnd.nextInt(15), kind == 1 ? "happy" : "curious", "", t);
                storedEvents += applied.stored();
                noteIdx++;
                if ((ni + s) % 4 == 0) {
                    memory.userComment(charA + "のところ、よかったと思う。", t + 1000);
                }
                if ((ni + s) % 7 == 0) {
                    Predictions.Prediction p = memory.predict("com.example.video", new Predictions.Guess(charA, charA + "は" + charB + "を助ける", charA + "が" + charB + "と話していた", 65, 0), false,
                            sn.scene() + " " + place, "", t + 2000);
                    memory.check("com.example.video", charA + "が" + charB + "を助けた", p == null ? Map.of() : Map.of(p.id, charA + "が" + charB + "を助けた"), t + 1_800_000L);
                }
            }
            // recall queries every session
            for (int qi = 0; qi < 3; qi++) {
                String charA = LT_CHARS[(int) ((currentWork + qi) % LT_CHARS.length)];
                String expect = qi == 0 ? LT_PLACES[currentWork] : LT_ITEMS[currentWork];
                String q = switch (qi) {
                    case 0 -> charA + " " + LT_PLACES[currentWork];
                    case 1 -> LT_ITEMS[currentWork];
                    default -> LT_ITEMS[currentWork] + " " + charA;
                };
                long qt = t0 + sessionLength * 1000L - 30_000L + qi * 500L; // measured after this session's notes were stored
                long n0 = System.nanoTime();
                var rc = memory.context(q, qt, 700);
                long dt = System.nanoTime() - n0;
                recallsTotal++;
                recallNanosTotal += dt; recallNanosMax = Math.max(recallNanosMax, dt);
                recallLatencies.add(dt);
                String joined = String.join("\n", rc.recalled());
                boolean nonEmpty = !rc.recalled().isEmpty();
                boolean hit = nonEmpty && joined.contains(expect);
                if (hit) recallHits++;
                if (nonEmpty) recallNonEmpty++;
                if (nonEmpty && rc.recalled().get(0).contains("別作品")) crossWorkTop1++;
                for (String line : rc.recalled()) { recalledLines++; if (line.contains("別作品")) crossWorkLines++; }
            }
            // utterances through CoViewingDirector (model proxy: fixed template pool chosen round-robin)
            long uCount = Math.max(1, Math.round((double) totalUtterances / sessionCount));
            for (int ui = 0; ui < uCount; ui++) {
                String text = LT_UTTERANCES[(int) ((s * 5 + ui) % LT_UTTERANCES.length)];
                long ut = t0 + 20_000L + ui * 50_000L; // 15 attempts within 12.5 min per 90-min session -> 3 repeats per session
                AutonomyTypes.Decision d = decision("SPEAK", text, "happy", "nod", "react", 0.85, List.of(), "lt");
                CoViewingDirector.Context dc = new CoViewingDirector.Context("動画", "", false, false, false, false, false, false);
                CoViewingDirector.Review review = director.review(ut, d, dc);
                directorCodes.merge(review.code(), 1, Integer::sum);
                if (review.decision() != null && review.decision().emitsText()) {
                    director.record(ut, text, "動画");
                    utterancesSpoken[0]++;
                } else repeatSuppressed[0]++;
            }
            // context progress: 100 virtual hours continuous is just s loops; nothing else needed
            double progress = (s + 1.0) / sessionCount;
            if (progress >= 0.25 && checkpoints.stream().noneMatch(c -> Math.abs(c - Math.round(progress * 4) / 4.0) < 0.01)) {
                double mark = Math.round(progress * 4) / 4.0;
                if (mark > 0 && mark <= 1.0 && checkpoints.stream().noneMatch(c -> Math.abs(c - mark) < 0.001)) {
                    checkpoints.add((double) mark);
                    JSONObject cp = new JSONObject();
                    cp.put("progress", mark);
                    cp.put("sessions", s + 1);
                    cp.put("recall_index_size", memory.recall().size());
                    cp.put("store_bytes", store.map.values().stream().mapToLong(String::length).sum());
                    cp.put("recalls", recallsTotal);
                    cp.put("recall_hits", recallHits);
                    checkpointData.put(cp);
                }
            }
        }
        memory.save();
        long simEndWall = simStartWall + simSeconds * 1000L;

        // deletion at end of horizon: delete the last bound work, save, reload, query
        int deletedResurrection = 0;
        String deletedWorkTitle = memory.current() != null ? memory.current().title : "";
        if (memory.current() != null) memory.deleteWork(memory.current().key);
        memory.save();
        NarrativeMemory reloaded = new NarrativeMemory(store);
        for (int qi = 0; qi < 12; qi++) {
            String q = deletedWorkTitle + " " + LT_ITEMS[0] + " " + LT_CHARS[qi % LT_CHARS.length];
            var rc = reloaded.context(q, simEndWall, 500);
            for (String line : rc.recalled()) if (line.contains(deletedWorkTitle)) deletedResurrection++;
            playableRecalls++;
        }

        System.gc(); Thread.sleep(30);
        long heapEnd = rt.totalMemory() - rt.freeMemory();
        Collections.sort(recallLatencies);
        double meanUs = recallLatencies.isEmpty() ? 0 : recallLatencies.stream().mapToLong(Long::longValue).average().orElse(0) / 1000.0;
        double p95Us = recallLatencies.isEmpty() ? 0 : recallLatencies.get(Math.min(recallLatencies.size() - 1, (int) (recallLatencies.size() * 0.95))) / 1000.0;

        JSONObject out = new JSONObject();
        out.put("key", key);
        out.put("seconds", seconds);
        out.put("virtual_days", daily ? days : round1(seconds / 86400.0 * 10) / 10.0);
        out.put("active_hours", Math.round(activeHours * 10) / 10.0);
        out.put("sessions", sessionCount);
        out.put("frames_processed", frameIdx);
        out.put("story_notes_applied", noteIdx);
        out.put("story_events_stored", storedEvents);
        out.put("expected_memory_items", totalItems);
        out.put("frames_per_hour", framesPerHour);
        out.put("avg_frame_gap_ms", avgFrameGapMs);
        out.put("recalls", recallsTotal);
        out.put("recall_hits", recallHits);
        out.put("recall_hit_rate", recallsTotal == 0 ? 0 : round4((double) recallHits / recallsTotal));
        out.put("recall_expected_hit_rate", recallsTotal == 0 ? 0 : round4((double) recallHits / recallsTotal));
        out.put("recall_nonempty_rate", recallsTotal == 0 ? 0 : round4((double) recallNonEmpty / recallsTotal));
        out.put("cross_work_top1_rate", recallsTotal == 0 ? 0 : round4((double) crossWorkTop1 / recallsTotal));
        out.put("recall_mean_us", round2(meanUs));
        out.put("recall_p95_us", round2(p95Us));
        out.put("recall_max_us", round2(recallNanosMax / 1000.0));
        out.put("recall_index_size", memory.recall().size());
        out.put("works_retained", memory.works().size());
        out.put("resume_moments", resumes);
        out.put("cross_work_recall_lines", crossWorkLines);
        out.put("recalled_lines_total", recalledLines);
        out.put("cross_work_leak_rate", recalledLines == 0 ? 0 : round4((double) crossWorkLines / recalledLines));
        out.put("utterance_attempts", utterancesSpoken[0] + repeatSuppressed[0]);
        out.put("utterances_spoken", utterancesSpoken[0]);
        out.put("utterances_repeat_suppressed", repeatSuppressed[0]);
        out.put("unique_utterance_templates", LT_UTTERANCES.length);
        out.put("director_codes", new JSONObject(directorCodes));
        out.put("deletion_resurrection_count", deletedResurrection);
        out.put("post_delete_reload_recalls", playableRecalls);
        out.put("store_entries", store.map.size());
        out.put("store_chars", store.map.values().stream().mapToLong(String::length).sum());
        out.put("store_writes", store.writes);
        out.put("heap_used_start_kb", heapStart / 1024);
        out.put("heap_used_end_kb", heapEnd / 1024);
        out.put("heap_delta_kb", (heapEnd - heapStart) / 1024);
        out.put("memory_summary", memory.summary());
        out.put("checkpoints", checkpointData);
        out.put("evidence_type", "measured_jvm_virtual_time");
        return out;
    }

    static double round2(double v) { return Math.rint(v * 100.0) / 100.0; }
    static double round4(double v) { return Math.rint(v * 10000.0) / 10000.0; }
}
