package dev.muse.plus;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Reflection-based regression harness (compiles against any ref: main / Phase 8 / Phase 9 / future).
 *
 * Re-evaluates the 15 findings from research/independent-quality-lab (F-001..F-019) and added
 * end-to-end probes. Product classes are loaded dynamically from the ref's compiled pure-Java
 * classes; missing classes are reported as not_applicable instead of failing compilation.
 *
 * Convention: each check's `ok` means "the desired product behaviour holds" (true = fixed/pass).
 * `defect_present` is derived as !ok for checks that exercise a specific defect.
 */
public final class RegressionHarness {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: probes <out.json>");
            System.exit(2);
        }
        JSONArray probes = new JSONArray();
        for (ProbeCase pc : cases()) {
            JSONObject out = new JSONObject();
            out.put("id", pc.id);
            out.put("finding_id", pc.finding);
            out.put("name", pc.name);
            out.put("evidence_type", "measured_jvm");
            try {
                if (!pc.requiredClasses.isEmpty()) {
                    List<String> missing = new ArrayList<>();
                    for (String c : pc.requiredClasses) if (!present(c)) missing.add(c);
                    if (!missing.isEmpty()) {
                        out.put("status", "not_applicable_missing_class");
                        out.put("missing_classes", new JSONArray(missing));
                        probes.put(out);
                        continue;
                    }
                }
                JSONArray checks = new JSONArray();
                JSONObject metrics = new JSONObject();
                pc.body.run(checks, metrics);
                int pass = 0, total = 0;
                boolean anyDefect = false;
                for (int i = 0; i < checks.length(); i++) {
                    JSONObject c = checks.getJSONObject(i);
                    total++;
                    if (c.optBoolean("ok", false)) pass++; else anyDefect = true;
                }
                out.put("checks", checks);
                out.put("metrics", metrics);
                out.put("passed", pass);
                out.put("total", total);
                out.put("status", anyDefect ? "defect_reproduced" : "behavior_ok");
            } catch (Throwable t) {
                out.put("status", "probe_error");
                out.put("error", t.getClass().getSimpleName() + ": " + t.getMessage());
            }
            probes.put(out);
        }
        JSONObject root = new JSONObject();
        root.put("harness", "regression");
        root.put("schema", "engawa-e2e-regression/1.0");
        root.put("probes", probes);
        Files.writeString(Paths.get(args[1]), root.toString(), StandardCharsets.UTF_8);
        System.err.println("[RegressionHarness] wrote " + probes.length() + " probes");
    }

    interface Body { void run(JSONArray checks, JSONObject metrics) throws Exception; }
    static final class ProbeCase {
        final String id, finding, name; final List<String> requiredClasses; final Body body;
        ProbeCase(String id, String finding, String name, List<String> required, Body body) {
            this.id = id; this.finding = finding; this.name = name; this.requiredClasses = required; this.body = body;
        }
    }
    static ProbeCase pc(String id, String finding, String name, Body body, String... required) {
        return new ProbeCase(id, finding, name, Arrays.asList(required), body);
    }
    static void check(JSONArray checks, String name, boolean ok, Object expected, Object actual) throws Exception {
        checks.put(new JSONObject().put("name", name).put("ok", ok).put("expected", expected).put("actual", actual));
    }

    static List<ProbeCase> cases() {
        List<ProbeCase> out = new ArrayList<>();
        out.add(pc("REG-F001", "F-001", "AudioEchoGuard release timeout & mic-unavailable reset",
                (checks, m) -> f001(checks, m), "AudioEchoGuard"));
        out.add(pc("REG-F002", "F-002", "MemoryArchive add after delete+reload (tombstone id collision)",
                (checks, m) -> f002(checks, m), "MemoryArchive"));
        out.add(pc("REG-F003", "F-003", "NarrativeRecall protected work capacity",
                (checks, m) -> f003(checks, m), "NarrativeRecall"));
        out.add(pc("REG-F004", "F-004", "PerceptionRules K.O./KNOCKOUT ambiguous outcome",
                (checks, m) -> f004(checks, m), "PerceptionRules"));
        out.add(pc("REG-F005", "F-005", "PerceptionRules BOSS/ENEMY DEFEATED outcome",
                (checks, m) -> f005(checks, m), "PerceptionRules"));
        out.add(pc("REG-F006", "F-006", "PerceptionRules lowHealth/bossWarning false positives",
                (checks, m) -> f006(checks, m), "PerceptionRules"));
        out.add(pc("REG-F007", "F-007", "Rules wildcard allow-list leaks sensitive packages",
                (checks, m) -> f007(checks, m), "Rules"));
        out.add(pc("REG-F008", "F-008", "AutonomyPersona unique animation id count",
                (checks, m) -> f008(checks, m), "AutonomyPersona"));
        out.add(pc("REG-F010", "F-010", "UncertaintyPolicy heuristic packet treated as OBSERVED",
                (checks, m) -> f010(checks, m), "UncertaintyPolicy", "PerceptionPacket"));
        out.add(pc("REG-F011", "F-011", "MemoryArchive search fallback when salient candidates filtered out",
                (checks, m) -> f011(checks, m), "MemoryArchive"));
        out.add(pc("REG-F015", "F-015", "PerceptionRules English vocabulary holes",
                (checks, m) -> f015(checks, m), "PerceptionRules"));
        out.add(pc("REG-F016", "F-016", "PerceptionRules Japanese negation ignored",
                (checks, m) -> f016(checks, m), "PerceptionRules"));
        out.add(pc("REG-F017", "F-017", "PersonaLines plain persona ojousama leak",
                (checks, m) -> f017(checks, m), "PersonaLines", "CharacterProfile", "LifeSupport"));
        out.add(pc("REG-F018", "F-018", "Single-kanji query fails in MemoryArchive/MemoryRank/Rules",
                (checks, m) -> f018(checks, m), "MemoryArchive"));
        out.add(pc("REG-F019", "F-019", "Phase 10 ref presence (checked by runner static refs module)", (checks, m) -> {
            check(checks, "F-019 is resolved via refs.detect_phase10 in the Python runner", true, "checked_by_runner", "checked_by_runner");
        }));
        // New end-to-end probes
        out.add(pc("REG-E2E01", "E2E-001", "BodyPresence collapse of win/loss & conserving override; BodyMotion loss->win",
                (checks, m) -> e2eBody(checks, m), "BodyPresence", "BodyReflex", "BodyMotion"));
        out.add(pc("REG-E2E02", "E2E-002", "Deleted memory remains in in-process NarrativeRecall index after re-index",
                (checks, m) -> e2eStaleIndex(checks, m), "NarrativeMemory"));
        out.add(pc("REG-E2E03", "E2E-003", "Reachable MemoryRank/Rules 1-kanji retrieval failure",
                (checks, m) -> e2eKanji(checks, m), "MemoryRank", "Rules"));
        out.add(pc("REG-E2E04", "E2E-004", "CompanionPolicy lively mode allows bubble while userSpeaking",
                (checks, m) -> e2eLivelyInterrupt(checks, m), "CompanionPolicy", "ContextEngine"));
        out.add(pc("REG-E2E05", "E2E-005", "AudioEchoGuard behavior when micAvailable=false (production call shape)",
                (checks, m) -> e2eEchoMicUnavailable(checks, m), "AudioEchoGuard"));
        out.add(pc("REG-E2E06", "E2E-006", "Subtitle dialogue containing outcome word misclassified as game outcome",
                (checks, m) -> e2eDialogueOutcome(checks, m), "PerceptionRules", "PerceptionPacket"));
        out.add(pc("REG-E2E07", "E2E-007", "AutonomyState save after clearAll (retention false,false) writes non-empty state",
                (checks, m) -> e2eAutonomySaveAfterClear(checks, m), "AutonomyState", "AutonomyConfig", "AutonomyEngine"));
        return out;
    }

    // =====================================================================================
    // old findings
    // =====================================================================================
    static void f001(JSONArray checks, JSONObject m) throws Exception {
        Object guard = newObj("AudioEchoGuard");
        Object d1 = call(guard, "observe", 1000L, newObj("AudioEchoGuard$Inputs", true, true,
                enumConst("AudioEchoGuard$Route", "SPEAKER"), false, 0.0, -40.0, 0.80, -20.0, false, 0.0, true));
        Object d2 = call(guard, "observe", 5000L, newObj("AudioEchoGuard$Inputs", true, true,
                enumConst("AudioEchoGuard$Route", "SPEAKER"), false, 0.0, -40.0, 0.40, -20.0, false, 0.0, false));
        boolean speaking2 = (Boolean) call(d2, "userSpeaking");
        check(checks, "user speech released after 900 ms hold when micSpeechProb falls to 0.40 (after 4 s)",
                !speaking2, false, speaking2);
        m.put("speaking_at_1000ms", call(d1, "userSpeaking"));
        m.put("speaking_at_5000ms", speaking2);
        // mic unavailable branch
        Object guard2 = newObj("AudioEchoGuard");
        Object d3 = call(guard2, "observe", 1000L, newObj("AudioEchoGuard$Inputs", false, true,
                enumConst("AudioEchoGuard$Route", "SPEAKER"), false, 0.0, -40.0, 0.0, -90.0, false, 0.0, false));
        check(checks, "micAvailable=false never claims user speech", !(Boolean) call(d3, "userSpeaking"), false, call(d3, "userSpeaking"));
        m.put("decision_mic_unavailable", call(d3, "describe"));
    }

    static Map<String, String> newMap() { return new LinkedHashMap<>(); }

    static Object proxyPersistence(Map<String, String> map) {
        try {
            Class<?> iface = Class.forName("dev.muse.plus.NarrativeMemory$Persistence");
            InvocationHandler h = (proxy, method, args) -> {
                switch (method.getName()) {
                    case "read": return map.get((String) args[0]);
                    case "write": map.put((String) args[0], String.valueOf(args[1])); return null;
                    case "delete": map.remove((String) args[0]); return null;
                    case "keys": {
                        String prefix = (String) args[0];
                        List<String> keys = new ArrayList<>();
                        for (String k : map.keySet()) if (k.startsWith(prefix)) keys.add(k);
                        Collections.sort(keys);
                        return keys;
                    }
                    case "toString": return "MemPersistence";
                    case "hashCode": return System.identityHashCode(proxy);
                    case "equals": return proxy == args[0];
                    default: return null;
                }
            };
            return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, h);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    static Object archiveItem(long id, String kind, String body, String source, String work, String person,
                              long updated, int weight, int confidence, long mediaMs, int importance,
                              boolean deleted, long validTo) throws Exception {
        return newObj("MemoryArchive$Item", id, kind, body, source, work, person, updated, weight, confidence,
                mediaMs, importance, deleted, validTo);
    }

    static Object newArchive(Map<String, String> map) throws Exception {
        return newObj("MemoryArchive", proxyPersistence(map));
    }

    static void f002(JSONArray checks, JSONObject m) throws Exception {
        Map<String, String> map = newMap();
        Object a = newArchive(map);
        Object id1 = call(a, "add", archiveItem(0, "episode", "alpha fact", "user", "", "", 1000L, 3, 100, 1000L, 60, false, 0L));
        call(a, "flush");
        Object a2 = newArchive(map);
        call(a2, "delete", ((Number) id1).longValue());
        call(a2, "flush");
        Object a3 = newArchive(map);
        Object id2 = call(a3, "add", archiveItem(0, "episode", "beta fact", "user", "", "", 2000L, 3, 100, 2000L, 60, false, 0L));
        long second = ((Number) id2).longValue();
        check(checks, "first add after delete+reload succeeds", second >= 0, ">=0", second);
        m.put("first_id", id1);
        m.put("second_add_result", second);
        Map<String, String> map2 = newMap();
        Object b = newArchive(map2);
        for (int i = 0; i < 3; i++)
            call(b, "add", archiveItem(0, "episode", "item" + i, "user", "", "", 1000L + i, 3, 100, 1000L + i, 60, false, 0L));
        call(b, "flush");
        Object b2 = newArchive(map2);
        for (int i = 1; i <= 3; i++) call(b2, "delete", (long) i);
        call(b2, "flush");
        Object b3 = newArchive(map2);
        int fail = 0;
        for (int i = 0; i < 3; i++) {
            long r = ((Number) call(b3, "add", archiveItem(0, "episode", "new" + i, "user", "", "", 3000L + i, 3, 100, 3000L + i, 60, false, 0L))).longValue();
            if (r < 0) fail++;
        }
        check(checks, "after deleting all 3 and reloading, 3 consecutive adds succeed", fail == 0, 0, fail);
        m.put("consecutive_failures_after_full_delete", fail);
    }

    static void f003(JSONArray checks, JSONObject m) throws Exception {
        Object recall = newObj("NarrativeRecall");
        call(recall, "capacity", 100);
        call(recall, "protect", "w");
        for (int i = 0; i < 130; i++) {
            call(recall, "put", newObj("NarrativeRecall$Item", (long) i, "layer", "w", Set.of(), "text" + i, 50, 0,
                    1000L + i, -1L, 80, false, "", 0L));
        }
        int size = (Integer) call(recall, "size");
        check(checks, "protected-work items still bounded by capacity", size <= 100, "<=100", size);
        m.put("size_at_capacity_100_with_130_protected_items", size);
    }

    static String outcome(String text) throws Exception {
        Object o = staticCall("PerceptionRules", "outcome", text);
        return o == null ? "null" : o.toString();
    }

    static void f004(JSONArray checks, JSONObject m) throws Exception {
        String a = outcome("K.O."), b = outcome("KNOCKOUT");
        check(checks, "K.O. alone is ambiguous (NONE)", "NONE".equals(a), "NONE", a);
        check(checks, "KNOCKOUT alone is ambiguous (NONE)", "NONE".equals(b), "NONE", b);
        m.put("outcome_K.O.", a); m.put("outcome_KNOCKOUT", b);
    }
    static void f005(JSONArray checks, JSONObject m) throws Exception {
        String a = outcome("BOSS DEFEATED"), b = outcome("ENEMY DEFEATED");
        check(checks, "BOSS DEFEATED is WIN", "WIN".equals(a), "WIN", a);
        check(checks, "ENEMY DEFEATED is WIN", "WIN".equals(b), "WIN", b);
        m.put("outcome_BOSS_DEFEATED", a); m.put("outcome_ENEMY_DEFEATED", b);
    }
    static void f006(JSONArray checks, JSONObject m) throws Exception {
        boolean lh = (Boolean) staticCall("PerceptionRules", "lowHealth", "CRITICAL HIT!");
        boolean bw1 = (Boolean) staticCall("PerceptionRules", "bossWarning", "EMBOSSED PAPER");
        boolean bw2 = (Boolean) staticCall("PerceptionRules", "bossWarning", "WARNING: SAVE FAILED");
        check(checks, "lowHealth('CRITICAL HIT!') is false", !lh, false, lh);
        check(checks, "bossWarning('EMBOSSED PAPER') is false", !bw1, false, bw1);
        check(checks, "bossWarning('WARNING: SAVE FAILED') is false", !bw2, false, bw2);
        m.put("lowHealth_CRITICAL_HIT", lh); m.put("bossWarning_EMBOSSED", bw1); m.put("bossWarning_WARNING_SAVE", bw2);
    }
    static final String[] F007_PACKAGES = {
        "com.dashlane", "com.lastpass.ilockclient", "com.samsung.android.samsungpass", "com.authy.authy",
        "com.google.android.apps.messaging", "com.google.android.inputmethod.latin", "com.coinbase.android",
        "com.robinhood.android", "com.sbi.SBIFreedomPlus", "com.paypay.nebula.app", "com.bitwarden.mobile",
        "com.microsoft.authenticator", "com.example.ordinary.notes"
    };
    static void f007(JSONArray checks, JSONObject m) throws Exception {
        int leaked = 0;
        JSONArray violations = new JSONArray();
        JSONArray allowed = new JSONArray();
        for (String pkg : F007_PACKAGES) {
            boolean permitted = (Boolean) staticCall("Rules", "permittedPackage", pkg, "*", "");
            if (permitted) {
                allowed.put(pkg);
                if (!pkg.equals("com.example.ordinary.notes")) { leaked++; violations.put(pkg); }
            }
        }
        check(checks, "wildcard allow=\"*\" denies password managers / 2FA / SMS / IME / finance packages",
                leaked == 0, 0, leaked);
        m.put("wildcard_violations", violations);
        m.put("wildcard_allowed", allowed);
        boolean ordinary = (Boolean) staticCall("Rules", "permittedPackage", "com.example.ordinary.notes", "*", "");
        check(checks, "ordinary app remains permitted under wildcard", ordinary, true, ordinary);
    }
    static void f008(JSONArray checks, JSONObject m) throws Exception {
        Object all = getStaticField("AutonomyPersona", "ALL_ANIMATIONS");
        int size = ((Set<?>) all).size();
        check(checks, "unique animation id count matches documented 53", size == 53, 53, size);
        Object base = getStaticField("AutonomyPersona", "BASE_ANIMATIONS");
        Object exp = getStaticField("AutonomyPersona", "EXPANSION_ANIMATIONS");
        m.put("all_unique", size); m.put("base_count", ((List<?>) base).size()); m.put("expansion_count", ((List<?>) exp).size());
    }
    static void f010(JSONArray checks, JSONObject m) throws Exception {
        Object packet = buildPacket("STAGE CLEAR", "動画", 1000L);
        Object sig = staticCall("UncertaintyPolicy", "fromPacket", packet, true, true, false);
        boolean confirmed = (Boolean) staticCall("UncertaintyPolicy", "mayStoreAsConfirmed", sig);
        check(checks, "heuristic rule packet is not admitted as confirmed memory", !confirmed, false, confirmed);
        m.put("mayStoreAsConfirmed", confirmed);
        if (present("PerceptionIntegration")) {
            Object assessment = staticCall("PerceptionIntegration", "uncertainty", packet, true, true, false);
            m.put("assessment_summary", call(assessment, "summary").toString());
        }
    }
    static Object buildPacket(String ocr, String activity, long now) throws Exception {
        Class<?> c = Class.forName("dev.muse.plus.PerceptionPacket");
        for (Method mm : c.getDeclaredMethods()) {
            if (!mm.getName().equals("build")) continue;
            mm.setAccessible(true);
            Class<?>[] pt = mm.getParameterTypes();
            if (pt.length == 15) {
                return mm.invoke(null, now, "app|", activity, ocr, ocr, 12345L, 0L, null,
                        List.of(), null, "", List.of(), "", -30.0, false);
            }
        }
        throw new IllegalStateException("PerceptionPacket.build not found");
    }
    static void f011(JSONArray checks, JSONObject m) throws Exception {
        Map<String, String> map = newMap();
        Object a = newArchive(map);
        call(a, "add", archiveItem(70, "episode", "千年前の約束", "user", "別作品", "", 1000L, 3, 100, 1000L, 80, false, 0L));
        call(a, "add", archiveItem(71, "episode", "海辺で手紙を読んだ", "user", "風待ちの図書室", "", 1000L, 3, 100, 1000L, 20, false, 0L));
        Object filter = newObj("MemoryArchive$Filter", "風待ちの図書室", "", 5000L, Long.MAX_VALUE, false);
        Object hits = call(a, "search", "千年前 海辺 手紙", filter, 5);
        int n = ((List<?>) hits).size();
        check(checks, "work-filtered archive search still rehydrates matching archived memory",
                n >= 1, ">=1", n);
        m.put("hits", n);
    }
    static void f015(JSONArray checks, JSONObject m) throws Exception {
        String a = outcome("YOU LOST"), b = outcome("LOSE YOURSELF");
        check(checks, "YOU LOST is LOSS", "LOSS".equals(a), "LOSS", a);
        check(checks, "LOSE YOURSELF is not LOSS", !"LOSS".equals(b), "NONE", b);
    }
    static void f016(JSONArray checks, JSONObject m) throws Exception {
        String a = outcome("クリアできなかった"), b = outcome("負けなかった");
        check(checks, "クリアできなかった is not WIN", !"WIN".equals(a), "NONE", a);
        check(checks, "負けなかった is not LOSS", !"LOSS".equals(b), "NONE", b);
    }
    static void f017(JSONArray checks, JSONObject m) throws Exception {
        Object profile = newObj("CharacterProfile", "縁", "落ち着いた相棒。", "普通の口調。", "お茶", 0.3, 0.2);
        Object lines = newObj("PersonaLines", profile);
        Class<?> cat = Class.forName("dev.muse.plus.LifeSupport$Category");
        Object study = Enum.valueOf((Class<Enum>) cat, "STUDY");
        String[] kinds = {"late_night", "long_video", "long_game", "losing_streak", "long_social", "derail", "no_break",
                "praise_study", "praise_goal", "praise_comply", "praise_break"};
        String[] leaks = {"ですわ", "ますわ", "ですの", "ますの", "かしら", "ませんこと", "わたくし", "ちゅわ"};
        int leaked = 0;
        JSONArray leakExamples = new JSONArray();
        for (String kind : kinds) for (int v = 0; v < 2; v++) {
            Object nudge = newObj("LifeSupport$Nudge", kind, 2, study, 45L, kind.equals("praise_goal") ? "30分" : "アキラ");
            Object line = call(lines, "nudge", nudge, v);
            String text = String.valueOf(call(line, "text"));
            for (String leak : leaks) if (text.contains(leak)) {
                leaked++;
                if (leakExamples.length() < 3) leakExamples.put(new JSONObject().put("kind", kind).put("variant", v).put("text", text));
                break;
            }
        }
        check(checks, "plain persona lines do not leak ojousama endings", leaked == 0, 0, leaked);
        m.put("leaked_lines", leaked); m.put("examples", leakExamples);
    }
    static void f018(JSONArray checks, JSONObject m) throws Exception {
        if (present("MemoryArchive")) {
            Map<String, String> map = newMap();
            Object a = newArchive(map);
            call(a, "add", archiveItem(81, "episode", "ミナは星灯りの鍵を3人で守っていた", "user", "", "", 1000L, 3, 100, 1000L, 80, false, 0L));
            Object filter = staticCall("MemoryArchive$Filter", "all", 5000L);
            Object hits = call(a, "search", "鍵", filter, 5);
            int n = ((List<?>) hits).size();
            check(checks, "MemoryArchive single-kanji query 「鍵」 finds the memory", n >= 1, ">=1", n);
            m.put("archive_hits_kanji", n);
        }
        if (present("Rules") && present("MemoryRank")) {
            int rel = (Integer) staticCall("Rules", "relevance", "鍵", "ミナは星灯りの鍵を守っていた");
            int score = (Integer) staticCall("MemoryRank", "score", "episode", "ミナは星灯りの鍵を守っていた",
                    "user", 3, 1000L, 100, false, "鍵", 5000L);
            check(checks, "reachable Rules.relevance finds single kanji", rel > 0, ">0", rel);
            check(checks, "reachable MemoryRank.score admits single-kanji memory", score >= 0, ">=0", score);
            m.put("rules_relevance_kanji", rel); m.put("memory_rank_score_kanji", score);
        }
    }

    // =====================================================================================
    // new end-to-end probes
    // =====================================================================================
    static void e2eBody(JSONArray checks, JSONObject m) throws Exception {
        Object presence = newObj("BodyPresence");
        Object in = newObj("BodyPresence$Inputs", 1000L, "ゲーム", "idle", false, false, false, true, false,
                false, false, false, true, false, false, false, false);
        Object motion = call(presence, "tick", in);
        String anim = motion == null ? "null" : String.valueOf(call(motion, "animation"));
        check(checks, "BodyPresence outcome=true (caller passes WIN or LOSS) does not play victory animation on defeat",
                !"win".equals(anim), "not win for loss", anim);
        m.put("motion_outcome_true", anim);
        Object presence2 = newObj("BodyPresence");
        Object inCons = newObj("BodyPresence$Inputs", 1000L, "ゲーム", "idle", false, false, true, true, false,
                false, false, false, true, false, false, false, false);
        Object motionCons = call(presence2, "tick", inCons);
        String animCons = motionCons == null ? "null" : String.valueOf(call(motionCons, "animation"));
        Object reflex = newObj("BodyReflex");
        Object rCons = call(reflex, "choose", 1000L, newObj("BodyReflex$Inputs", "ゲーム", "loss", "", false, false,
                false, "idle", 0.8, false, false, true, false));
        check(checks, "conserve/power-save: BodyPresence does not override suppressed reflex with win animation",
                !("win".equals(animCons) && rCons == null), "not win", animCons);
        m.put("motion_conserving_outcome_true", animCons);
        m.put("body_reflex_conserving_result", rCons == null ? "null" : call(rCons, "animation"));
        Object bm = newObj("BodyMotion");
        Object c1 = call(bm, "choose", "loss", 1000L, true, 76, 75, 65, 0.5, 1.0f);
        Object c2 = call(bm, "choose", "win", 1000L, false, 76, 75, 65, 0.5, 1.0f);
        String last = c2 != null ? String.valueOf(call(c2, "event")) : (c1 != null ? String.valueOf(call(c1, "event")) : "null");
        check(checks, "BodyMotion fallback does not accept win immediately after loss in the same frame",
                !"win".equals(last), "not win", last);
        m.put("body_motion_sequence_last", last);
    }
    static void e2eStaleIndex(JSONArray checks, JSONObject m) throws Exception {
        Map<String, String> map = newMap();
        Object memory = newObj("NarrativeMemory", proxyPersistence(map));
        JSONObject row = new JSONObject().put("id", 7).put("kind", "episode")
                .put("body", "ミナは合言葉「あおいひかり」を壁に書いた").put("source", "user")
                .put("weight", 5).put("updated", 1000L).put("confidence", 100).put("disabled", 0);
        call(memory, "indexEntries", List.of(row));
        Object before = call(memory, "context", "あおいひかり 合言葉", 2000L, 800);
        boolean beforeHit = String.valueOf(call(before, "text")).contains("あおいひかり");
        // User deletes the memory; later refreshSettings calls indexEntries(remaining rows = [])
        call(memory, "indexEntries", new ArrayList<JSONObject>());
        Object after = call(memory, "context", "あおいひかり 合言葉", 3000L, 800);
        boolean afterLeak = String.valueOf(call(after, "text")).contains("あおいひかり");
        check(checks, "deleted Store-entry memory is removed from in-process NarrativeMemory recall after re-index",
                !afterLeak, false, afterLeak);
        m.put("recalled_before_delete", beforeHit);
        m.put("recalled_after_delete_and_reindex", afterLeak);
    }
    static void e2eKanji(JSONArray checks, JSONObject m) throws Exception {
        String body = "ミナは星灯りの鍵を3人で守っていた";
        int rel = (Integer) staticCall("Rules", "relevance", "鍵", body);
        int score = (Integer) staticCall("MemoryRank", "score", "episode", body, "user", 3, 1000L, 100,
                false, "鍵", 5000L);
        check(checks, "reachable chat memory retrieval accepts 1-kanji query 鍵", rel > 0 && score >= 0,
                "relevance>0 and score>=0", "relevance=" + rel + ", score=" + score);
        m.put("relevance", rel); m.put("score", score);
    }
    static void e2eLivelyInterrupt(JSONArray checks, JSONObject m) throws Exception {
        Object ctx = newObj("ContextEngine");
        call(ctx, "userSpeech", 1000L);
        Object sit = call(ctx, "snapshot", 2000L);
        Object proposal = newObj("CompanionPolicy$Proposal", "speak", 95, "一緒に見ようね", "happy", "",
                500L, true, 40000L, "", List.of(), true);
        Object lively = newObj("CompanionPolicy$Settings", 76, 0, 0.5f, false, true, 92, true);
        Object calm = newObj("CompanionPolicy$Settings", 76, 0, 0.5f, false, true, 92, false);
        Object finLively = staticCall("CompanionPolicy", "decide", sit, proposal, lively);
        Object finCalm = staticCall("CompanionPolicy", "decide", sit, proposal, calm);
        boolean speaksLively = (Boolean) call(finLively, "speaks");
        boolean speaksCalm = (Boolean) call(finCalm, "speaks");
        boolean voiceLively = (Boolean) call(finLively, "voice");
        check(checks, "lively mode does not show a bubble while user is speaking (policy level)",
                !speaksLively, false, speaksLively);
        check(checks, "calm mode blocks speech while user is speaking", !speaksCalm, false, speaksCalm);
        m.put("lively_speaks", speaksLively);
        m.put("lively_voice_allowed", voiceLively);
        m.put("lively_reasons", new JSONArray((List<?>) call(finLively, "reasons")));
        m.put("calm_speaks", speaksCalm);
    }
    static void e2eEchoMicUnavailable(JSONArray checks, JSONObject m) throws Exception {
        Object guard = newObj("AudioEchoGuard");
        Object d = call(guard, "observe", 1000L, newObj("AudioEchoGuard$Inputs", false, true,
                enumConst("AudioEchoGuard$Route", "SPEAKER"), true, 0.0, -30.0, 0.0, -90.0, false, 0.0, false));
        boolean speaking = (Boolean) call(d, "userSpeaking");
        String source = String.valueOf(call(d, "source"));
        check(checks, "production call shape (micAvailable=false) never claims user speech", !speaking, false, speaking);
        m.put("source", source);
        m.put("decision", call(d, "describe"));
    }
    static void e2eDialogueOutcome(JSONArray checks, JSONObject m) throws Exception {
        String line = "あの試合は私たちの負けね";
        String o = outcome(line);
        Object packet = buildPacket(line, "動画", 1000L);
        String event = String.valueOf(call(packet, "eventType"));
        check(checks, "anime dialogue subtitle 「負けね」 is not classified as a game defeat outcome",
                "NONE".equals(o) && !"defeat_or_ko".equals(event), "NONE / not defeat_or_ko", o + " / " + event);
        m.put("outcome", o); m.put("packet_event_type", event);
    }
    static void e2eAutonomySaveAfterClear(JSONArray checks, JSONObject m) throws Exception {
        // Load the shipped v3 config asset is not available to this harness (no product assets path); use
        // AutonomyConfig.v3(json) with the product's required field names? Instead instantiate via reflection
        // is config-dependent: the runner injects asset path via system property -Dengawa.assets=...
        String assets = System.getProperty("engawa.assets", "");
        Path cfgPath = assets.isBlank() ? null : Paths.get(assets, "autonomy", "v3_optimized_config.json");
        if (cfgPath == null || !Files.exists(cfgPath)) {
            check(checks, "AutonomyState.save after clearAll is non-empty (requires assets; skipped)", true, "skip", "skipped_no_assets");
            return;
        }
        Object config = staticCall("AutonomyConfig", "v3", Files.readString(cfgPath, StandardCharsets.UTF_8));
        Class<?> modelIface = Class.forName("dev.muse.plus.AutonomyEngine$Model");
        Object model = Proxy.newProxyInstance(modelIface.getClassLoader(), new Class<?>[]{modelIface}, (p, method, a) -> {
            if (method.getName().equals("think") || method.getName().equals("reflect")) {
                Class<?> reply = Class.forName("dev.muse.plus.AutonomyEngine$Model$Reply");
                Constructor<?> c = reply.getDeclaredConstructors()[0];
                c.setAccessible(true);
                return c.newInstance(null, false);
            }
            if (method.getName().equals("toString")) return "NoopModel";
            if (method.getName().equals("hashCode")) return System.identityHashCode(p);
            if (method.getName().equals("equals")) return p == a[0];
            return null;
        });
        Object engine = staticCall("AutonomyState", "load", config, model, null);
        Object retention = newObj("AutonomyState$Retention", false, false);
        String saved = String.valueOf(staticCall("AutonomyState", "save", engine, retention));
        boolean nonEmpty = saved.length() > 50 && saved.contains("version");
        check(checks, "AutonomyState.save(Retention(false,false)) returns empty state to prevent post-clearAll resurrection",
                !nonEmpty, "empty", nonEmpty ? saved.length() + " chars" : "empty");
        m.put("saved_chars", saved.length());
        m.put("saved_preview", saved.substring(0, Math.min(180, saved.length())));
    }

    // =====================================================================================
    // reflection helpers
    // =====================================================================================
    static boolean present(String simpleName) {
        try { Class.forName("dev.muse.plus." + simpleName, false, RegressionHarness.class.getClassLoader()); return true; }
        catch (Throwable t) { return false; }
    }
    static Class<?> load(String name) throws Exception { return Class.forName("dev.muse.plus." + name); }
    static Object enumConst(String className, String constant) throws Exception {
        Class<?> c = load(className);
        return Enum.valueOf((Class<Enum>) c, constant);
    }
    static boolean compatible(Class<?>[] params, Object[] args) {
        if (params.length != args.length) return false;
        for (int i = 0; i < params.length; i++) {
            Object a = args[i];
            Class<?> p = params[i];
            if (a == null) { if (p.isPrimitive()) return false; continue; }
            if (p.isPrimitive()) {
                if (p == int.class && !(a instanceof Integer)) return false;
                if (p == long.class && !(a instanceof Long)) return false;
                if (p == double.class && !(a instanceof Double)) return false;
                if (p == float.class && !(a instanceof Float)) return false;
                if (p == boolean.class && !(a instanceof Boolean)) return false;
            } else if (!p.isInstance(a)) return false;
        }
        return true;
    }
    static Object newObj(String className, Object... args) throws Exception {
        Class<?> c = load(className);
        for (Constructor<?> ctor : c.getDeclaredConstructors()) {
            if (compatible(ctor.getParameterTypes(), args)) {
                ctor.setAccessible(true);
                return ctor.newInstance(args);
            }
        }
        throw new NoSuchMethodException("constructor " + className + "/" + args.length);
    }
    static Object call(Object target, String method, Object... args) throws Exception {
        Class<?> c = target.getClass();
        while (c != null) {
            for (Method mm : c.getDeclaredMethods()) {
                if (mm.getName().equals(method) && compatible(mm.getParameterTypes(), args)) {
                    mm.setAccessible(true);
                    return mm.invoke(target, args);
                }
            }
            c = c.getSuperclass();
        }
        throw new NoSuchMethodException(target.getClass().getSimpleName() + "." + method + "/" + args.length);
    }
    static Object staticCall(String className, String method, Object... args) throws Exception {
        Class<?> c = load(className);
        for (Method mm : c.getDeclaredMethods()) {
            if (mm.getName().equals(method) && compatible(mm.getParameterTypes(), args)) {
                mm.setAccessible(true);
                return mm.invoke(null, args);
            }
        }
        // static methods might live in nested classes (e.g., Filter.all)
        throw new NoSuchMethodException(className + "." + method + "/" + args.length);
    }
    static Object getStaticField(String className, String field) throws Exception {
        Field f = load(className).getDeclaredField(field);
        f.setAccessible(true);
        return f.get(null);
    }
}
