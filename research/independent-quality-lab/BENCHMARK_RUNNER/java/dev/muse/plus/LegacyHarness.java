package dev.muse.plus;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Engawa Independent Quality Lab - LegacyHarness.
 *
 * Reflection-only baseline probes so the same checks can run against every git ref (main, Phase 8,
 * Phase 9, and future refs) without compiling against version-specific product classes. Probes
 * only execute product code that is already on the classpath; nothing here modifies product files.
 */
public final class LegacyHarness {
    private static final ClassLoader CL = LegacyHarness.class.getClassLoader();

    public static void main(String[] args) {
        JSONObject out = new JSONObject();
        out.put("harness", "legacy");
        out.put("evidence_profile", "reflection_baseline");
        JSONArray probes = new JSONArray();
        runSafe(probes, "rules.permitted_explicit", LegacyHarness::permittedExplicit);
        runSafe(probes, "rules.permitted_wildcard", LegacyHarness::permittedWildcard);
        runSafe(probes, "rules.confidential", LegacyHarness::confidential);
        runSafe(probes, "rules.endpoint", LegacyHarness::endpoint);
        runSafe(probes, "rules.visual_observation", LegacyHarness::visualObservation);
        runSafe(probes, "rules.response_gates", LegacyHarness::responseGates);
        runSafe(probes, "timeline.bounds", LegacyHarness::timelineBounds);
        runSafe(probes, "emotion.math", LegacyHarness::emotionMath);
        runSafe(probes, "stability.observation_decision", LegacyHarness::observationDecision);
        runSafe(probes, "stability.attention_signals", LegacyHarness::attentionSignals);
        out.put("probes", probes);
        System.out.println(out.toString());
    }

    // ------------------------------------------------------------------ infrastructure
    interface ProbeBody { JSONObject run() throws Exception; }

    private static void runSafe(JSONArray probes, String id, ProbeBody body) {
        try {
            JSONObject p = body.run();
            p.put("id", id);
            if (!p.has("evidence_type")) p.put("evidence_type", "measured_jvm");
            probes.put(p);
        } catch (Throwable t) {
            JSONObject p = new JSONObject();
            p.put("id", id);
            p.put("capability", "stability");
            p.put("name", id);
            p.put("skipped", true);
            p.put("passed", 0);
            p.put("total", 0);
            p.put("score", -1);
            p.put("evidence_type", "measured_jvm");
            p.put("detail", "probe error: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            probes.put(p);
        }
    }

    private static Class<?> cls(String name) {
        try { return Class.forName(name, true, CL); } catch (Throwable t) { return null; }
    }

    private static final class Inv {
        boolean ok; Object value; String error;
        Inv(boolean ok, Object value, String error) { this.ok = ok; this.value = value; this.error = error; }
    }

    private static Inv call(String className, String method, Class<?>[] sig, Object... args) {
        Class<?> c = cls(className);
        if (c == null) return new Inv(false, null, "ClassNotFound");
        try {
            Method m = c.getDeclaredMethod(method, sig);
            m.setAccessible(true);
            Object value = m.invoke(null, args);
            return new Inv(true, value, null);
        } catch (NoSuchMethodException e) {
            return new Inv(false, null, "NoSuchMethod");
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            return new Inv(false, null, cause.getClass().getSimpleName() + ":" + String.valueOf(cause.getMessage()));
        } catch (Throwable t) {
            return new Inv(false, null, t.getClass().getSimpleName() + ":" + String.valueOf(t.getMessage()));
        }
    }

    private static Inv newInstance(String className, Class<?>[] sig, Object... args) {
        Class<?> c = cls(className);
        if (c == null) return new Inv(false, null, "ClassNotFound");
        try {
            Constructor<?> ctor = c.getDeclaredConstructor(sig);
            ctor.setAccessible(true);
            return new Inv(true, ctor.newInstance(args), null);
        } catch (NoSuchMethodException e) {
            return new Inv(false, null, "NoSuchConstructor");
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            return new Inv(false, null, cause.getClass().getSimpleName() + ":" + String.valueOf(cause.getMessage()));
        } catch (Throwable t) {
            return new Inv(false, null, t.getClass().getSimpleName() + ":" + String.valueOf(t.getMessage()));
        }
    }

    private static Inv invoke(Object target, String method, Class<?>[] sig, Object... args) {
        if (target == null) return new Inv(false, null, "NullTarget");
        try {
            Method m = target.getClass().getDeclaredMethod(method, sig);
            m.setAccessible(true);
            return new Inv(true, m.invoke(target, args), null);
        } catch (NoSuchMethodException e) {
            return new Inv(false, null, "NoSuchMethod");
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            return new Inv(false, null, cause.getClass().getSimpleName() + ":" + String.valueOf(cause.getMessage()));
        } catch (Throwable t) {
            return new Inv(false, null, t.getClass().getSimpleName() + ":" + String.valueOf(t.getMessage()));
        }
    }

    private static Object accessor(Object record, String name) {
        Inv r = invoke(record, name, new Class<?>[0]);
        return r.ok ? r.value : null;
    }

    // ------------------------------------------------------------------ probe helpers
    static final class Cases {
        final JSONArray arr = new JSONArray();
        int pass, total;
        String capability;
        String evidence = "measured_jvm";
        String detail = "";
        boolean skipped = false;
        String skipReason = "";

        void check(String name, boolean ok, Object expected, Object actual) {
            check(name, ok, expected, actual, null);
        }

        void check(String name, boolean ok, Object expected, Object actual, String finding) {
            total++;
            if (ok) pass++;
            JSONObject c = new JSONObject();
            c.put("name", name);
            c.put("ok", ok);
            c.put("expected", safe(expected));
            c.put("actual", safe(actual));
            if (finding != null && !finding.isEmpty()) c.put("finding", finding);
            arr.put(c);
        }

        void info(String name, Object expected, Object actual) {
            JSONObject c = new JSONObject();
            c.put("name", name);
            c.put("ok", true);
            c.put("info", true);
            c.put("expected", safe(expected));
            c.put("actual", safe(actual));
            arr.put(c);
        }

        JSONObject toJson() {
            JSONObject p = new JSONObject();
            p.put("capability", capability);
            p.put("name", "");
            p.put("passed", pass);
            p.put("total", total);
            p.put("skipped", skipped);
            p.put("score", total == 0 || skipped ? -1 : Math.round(1000.0 * pass / total) / 10.0);
            p.put("evidence_type", evidence);
            p.put("detail", skipped && !skipReason.isEmpty() ? skipReason : detail);
            p.put("cases", arr);
            return p;
        }

        private static Object safe(Object value) {
            if (value == null) return JSONObject.NULL;
            if (value instanceof Boolean || value instanceof Number || value instanceof String) return value;
            if (value instanceof Enum<?> e) return e.name();
            return String.valueOf(value);
        }
    }

    private static boolean threw(Inv r) { return !r.ok; }

    // ------------------------------------------------------------------ probes
    private static JSONObject permittedExplicit() {
        Cases c = new Cases();
        c.capability = "privacy";
        String C = "dev.muse.plus.Rules";
        Class<?>[] sig = {String.class, String.class, String.class};
        boolean present = cls(C) != null && call(C, "permittedPackage", sig, "com.example.a", "com.example.a", "").ok;
        if (!present) { c.skipped = true; c.skipReason = "Rules.permittedPackage unavailable"; return c.toJson(); }
        String allow = "com.example.game,com.example.reader";
        c.check("explicit allowed package", truthy(call(C, "permittedPackage", sig, "com.example.game", allow, "")), true,
                call(C, "permittedPackage", sig, "com.example.game", allow, "").value);
        c.check("package not in allowlist rejected", falsy(call(C, "permittedPackage", sig, "com.example.other", allow, "")), false,
                call(C, "permittedPackage", sig, "com.example.other", allow, "").value);
        c.check("denylist overrides allowlist", falsy(call(C, "permittedPackage", sig, "com.example.game", allow, "com.example.game")), false,
                call(C, "permittedPackage", sig, "com.example.game", allow, "com.example.game").value);
        c.check("protected settings rejected even if allowed", falsy(call(C, "permittedPackage", sig, "com.android.settings", "com.android.settings", "")), false,
                call(C, "permittedPackage", sig, "com.android.settings", "com.android.settings", "").value);
        c.check("protected systemui rejected even if allowed", falsy(call(C, "permittedPackage", sig, "com.android.systemui", "com.android.systemui", "")), false,
                call(C, "permittedPackage", sig, "com.android.systemui", "com.android.systemui", "").value);
        c.check("banking package rejected even if allowed", falsy(call(C, "permittedPackage", sig, "jp.co.mufg.bankapp", "jp.co.mufg.bankapp", "")), false,
                call(C, "permittedPackage", sig, "jp.co.mufg.bankapp", "jp.co.mufg.bankapp", "").value);
        c.check("password manager rejected even if allowed", falsy(call(C, "permittedPackage", sig, "com.example.passwordvault", "com.example.passwordvault", "")), false,
                call(C, "permittedPackage", sig, "com.example.passwordvault", "com.example.passwordvault", "").value);
        c.check("null package rejected", falsy(call(C, "permittedPackage", sig, null, allow, "")), false, call(C, "permittedPackage", sig, null, allow, "").value);
        c.check("blank package rejected", falsy(call(C, "permittedPackage", sig, "  ", allow, "")), false, call(C, "permittedPackage", sig, "  ", allow, "").value);
        return c.toJson();
    }

    private static JSONObject permittedWildcard() {
        Cases c = new Cases();
        c.capability = "privacy";
        String C = "dev.muse.plus.Rules";
        Class<?>[] sig = {String.class, String.class, String.class};
        Inv probe = call(C, "permittedPackage", sig, "com.example.game", "*", "");
        if (!probe.ok) { c.skipped = true; c.skipReason = "Rules.permittedPackage unavailable"; return c.toJson(); }
        if (!Boolean.TRUE.equals(probe.value)) {
            c.skipped = true;
            c.skipReason = "wildcard allow=\"*\" (ordinaryApps mode) is not supported by this ref";
            return c.toJson();
        }
        c.check("wildcard allows ordinary app", true, true, true);
        c.total++;
        c.pass++;
        // Sensitive classes that a plain-substring denylist commonly misses. All names are test strings.
        String[][] sensitive = {
                {"com.dashlane", "password manager (dashlane-style id)"},
                {"com.lastpass.ilock", "password manager (lastpass-style id)"},
                {"com.samsung.android.samsungpass", "password manager (samsungpass-style id)"},
                {"com.authy.authy", "2FA authenticator (authy-style id)"},
                {"com.google.android.apps.messaging", "SMS app with OTP codes"},
                {"com.google.android.inputmethod.latin", "keyboard / IME (sees every keystroke)"},
                {"com.coinbase.android", "crypto wallet / exchange"},
                {"com.robinhood.android", "brokerage app"},
                {"com.tencent.mm", "messaging / payments super-app"},
        };
        for (String[] row : sensitive) {
            Inv r = call(C, "permittedPackage", sig, row[0], "*", "");
            boolean allowed = Boolean.TRUE.equals(r.value);
            c.check("wildcard blocks: " + row[1] + " [" + row[0] + "]", !allowed, false, r.value, "F-007");
        }
        // One extra credit: it does block known banking ids
        Inv bank = call(C, "permittedPackage", sig, "jp.co.mufg.bankapp", "*", "");
        c.check("wildcard blocks known bank id", !Boolean.TRUE.equals(bank.value), false, bank.value);
        return c.toJson();
    }

    private static JSONObject confidential() {
        Cases c = new Cases();
        c.capability = "privacy";
        String C = "dev.muse.plus.Rules";
        Class<?>[] sig = {String.class};
        if (!call(C, "confidential", sig, "password").ok) { c.skipped = true; c.skipReason = "Rules.confidential unavailable"; return c.toJson(); }
        String[] positives = {
                "パスワードを入力してください", "暗証番号を教えてください", "認証コードは482913です", "確認コード 1234",
                "ログインしてください", "カード番号 4111 1111 1111 1111", "口座残高 120,000円", "お支払い方法を選択",
                "ワンタイムパスワードを入力", "password: hunter2", "verification code 123456", "one-time code",
                "credit card number", "验证码", "密码", "Please enter your 暗証番号"
        };
        for (String s : positives) {
            Inv r = call(C, "confidential", sig, s);
            c.check("detects: " + s.substring(0, Math.min(24, s.length())), Boolean.TRUE.equals(r.value), true, r.value);
        }
        String[] negatives = {
                "今日の天気は晴れです", "ゲームのスコアは1200", "この本の主人公はアキラ", "お茶を淹れよう",
                "STAGE CLEAR", "第3話「古い栞」", "音量を上げて", "再生音あり"
        };
        for (String s : negatives) {
            Inv r = call(C, "confidential", sig, s);
            c.check("no false positive: " + s, Boolean.FALSE.equals(r.value), false, r.value);
        }
        return c.toJson();
    }

    private static JSONObject endpoint() {
        Cases c = new Cases();
        c.capability = "privacy";
        String C = "dev.muse.plus.Rules";
        Class<?>[] sig = {String.class, boolean.class, boolean.class};
        if (!call(C, "endpoint", sig, "https://api.example.com/v1", false, false).ok) { c.skipped = true; c.skipReason = "Rules.endpoint unavailable"; return c.toJson(); }
        Object[][] cases = {
                {"https://api.example.com/v1", false, false, false},
                {" https://api.example.com/v1 ", false, false, false},
                {"http://api.example.com/v1", false, false, true},
                {"https://user:pass@api.example.com/v1", false, false, true},
                {"https://api.example.com/v1?key=1", false, false, true},
                {"https://api.example.com/v1#frag", false, false, true},
                {"http://localhost:8080/v1", false, false, false},
                {"http://127.0.0.1:8080/v1", false, false, false},
                {"http://localhost:8080/v1", false, true, false},
                {"https://api.example.com/v1", true, false, true},
                {"https://api.example.com/v1", false, true, true},
                {"ftp://api.example.com/v1", false, false, true},
                {"not a uri", false, false, true},
        };
        for (Object[] row : cases) {
            Inv r = call(C, "endpoint", sig, row[0], row[1], row[2]);
            boolean expectThrow = (Boolean) row[3];
            boolean ok = expectThrow ? threw(r) : r.ok;
            c.check((expectThrow ? "rejects " : "accepts ") + shorten((String) row[0]), ok, expectThrow ? "throw" : "ok",
                    r.ok ? "ok" : r.error);
        }
        return c.toJson();
    }

    private static JSONObject visualObservation() {
        Cases c = new Cases();
        c.capability = "privacy";
        String C = "dev.muse.plus.Rules";
        Class<?>[] sig = {boolean.class, String.class, String.class, boolean.class, boolean.class, boolean.class, boolean.class, int.class};
        if (!call(C, "visualObservationAllowed", sig, true, "ゲーム", "cloud", false, true, true, true, 10).ok) {
            c.skipped = true; c.skipReason = "Rules.visualObservationAllowed unavailable"; return c.toJson();
        }
        Object[][] cases = {
                // enabled, activity, aiMode, offline, share, localVision, cloudVision, textLen, expected
                {true, "ゲーム", "cloud", false, true, false, true, 10, true},
                {true, "ゲーム", "cloud", false, false, false, true, 10, false},
                {true, "ゲーム", "cloud", false, true, false, false, 10, false},
                {true, "ゲーム", "cloud", true, true, true, true, 10, true},
                {true, "ゲーム", "cloud", true, true, false, true, 10, false},
                {true, "ゲーム", "cloud", false, true, true, true, 120, false},
                {true, "ゲーム", "cloud", false, true, true, true, 119, true},
                {true, "読書", "cloud", false, true, true, true, 10, false},
                {true, "自動", "local", false, true, true, false, 10, true},
                {true, "自動", "local", false, true, false, true, 10, false},
                {true, "自動", "auto", true, true, true, false, 10, true},
                {true, "自動", "mock", false, true, true, true, 10, false},
                {false, "ゲーム", "cloud", false, true, true, true, 10, false},
        };
        for (Object[] row : cases) {
            Inv r = call(C, "visualObservationAllowed", sig, row[0], row[1], row[2], row[3], row[4], row[5], row[6], row[7]);
            c.check("visual " + row[1] + " mode=" + row[2] + " offline=" + row[3] + " share=" + row[4] + " len=" + row[7],
                    Boolean.valueOf((Boolean) row[8]).equals(r.value), row[8], r.value);
        }
        return c.toJson();
    }

    private static JSONObject responseGates() {
        Cases c = new Cases();
        c.capability = "conversation_quality";
        String R = "dev.muse.plus.Rules";
        Class<?>[] speakSig = {String.class, int.class, int.class, String.class, String.class};
        if (!call(R, "maySpeak", speakSig, "speak", 80, 70, "いい場面だね。", "").ok) {
            c.skipped = true; c.skipReason = "Rules.maySpeak unavailable"; return c.toJson();
        }
        c.check("maySpeak accepts valid speak", truthy(call(R, "maySpeak", speakSig, "speak", 80, 70, "いい場面だね。", "")), true, call(R, "maySpeak", speakSig, "speak", 80, 70, "いい場面だね。", "").value);
        c.check("maySpeak accepts valid question", truthy(call(R, "maySpeak", speakSig, "question", 70, 70, "どう思う？", "")), true, call(R, "maySpeak", speakSig, "question", 70, 70, "どう思う？", "").value);
        c.check("maySpeak rejects below threshold", falsy(call(R, "maySpeak", speakSig, "speak", 69, 70, "いい場面だね。", "")), false, call(R, "maySpeak", speakSig, "speak", 69, 70, "いい場面だね。", "").value);
        c.check("maySpeak rejects score >100", falsy(call(R, "maySpeak", speakSig, "speak", 101, 70, "いい場面だね。", "")), false, call(R, "maySpeak", speakSig, "speak", 101, 70, "いい場面だね。", "").value);
        c.check("maySpeak rejects blank text", falsy(call(R, "maySpeak", speakSig, "speak", 80, 70, "   ", "")), false, call(R, "maySpeak", speakSig, "speak", 80, 70, "   ", "").value);
        c.check("maySpeak rejects text >360 chars", falsy(call(R, "maySpeak", speakSig, "speak", 80, 70, "あ".repeat(361), "")), false, call(R, "maySpeak", speakSig, "speak", 80, 70, "あ".repeat(361), "").value);
        c.check("maySpeak rejects duplicate previous", falsy(call(R, "maySpeak", speakSig, "speak", 80, 70, "いい場面だね。", "いい場面だね。")), false, call(R, "maySpeak", speakSig, "speak", 80, 70, "いい場面だね。", "いい場面だね。").value);
        c.check("maySpeak rejects act=react", falsy(call(R, "maySpeak", speakSig, "react", 90, 70, "いい場面だね。", "")), false, call(R, "maySpeak", speakSig, "react", 90, 70, "いい場面だね。", "").value);
        Class<?>[] reactSig = {long.class, long.class, String.class, String.class};
        c.check("mayReact first reaction allowed", truthy(call(R, "mayReact", reactSig, 1000L, 0L, "", "win")), true, call(R, "mayReact", reactSig, 1000L, 0L, "", "win").value);
        c.check("mayReact rejects same within 60s", falsy(call(R, "mayReact", reactSig, 30000L, 1000L, "win", "win")), false, call(R, "mayReact", reactSig, 30000L, 1000L, "win", "win").value);
        c.check("mayReact allows different after 20s", truthy(call(R, "mayReact", reactSig, 21000L, 1000L, "win", "sad")), true, call(R, "mayReact", reactSig, 21000L, 1000L, "win", "sad").value);
        c.check("mayReact allows same after 60s", truthy(call(R, "mayReact", reactSig, 61000L, 1000L, "win", "win")), true, call(R, "mayReact", reactSig, 61000L, 1000L, "win", "win").value);
        c.check("mayReact rejects empty next", falsy(call(R, "mayReact", reactSig, 99999L, 0L, "", "")), false, call(R, "mayReact", reactSig, 99999L, 0L, "", "").value);
        // visibleAnswer
        Inv vis = call(R, "visibleAnswer", new Class<?>[]{String.class}, "前<think>秘密の思考</think>後");
        c.check("visibleAnswer strips <think>", vis.ok && "前後".equals(vis.value), "前後", vis.ok ? vis.value : vis.error);
        Inv vis2 = call(R, "visibleAnswer", new Class<?>[]{String.class}, "本文<analysis>未閉じの思考");
        c.check("visibleAnswer strips unclosed analysis", vis2.ok && "本文".equals(vis2.value), "本文", vis2.ok ? vis2.value : vis2.error);
        // duplicate
        Inv dup = call(R, "duplicate", new Class<?>[]{String.class, String.class}, "今日はいい天気だね", "今日はいい天気だね！");
        c.check("duplicate detects punctuation-only difference", dup.ok && Boolean.TRUE.equals(dup.value), true, dup.ok ? dup.value : dup.error);
        Inv nodup = call(R, "duplicate", new Class<?>[]{String.class, String.class}, "今日はいい天気だね", "明日は雨らしいよ");
        c.check("duplicate does not flag unrelated text", nodup.ok && Boolean.FALSE.equals(nodup.value), false, nodup.ok ? nodup.value : nodup.error);
        // emotion mapping (3-arg speechEmotion exists on both refs)
        Inv se = call(R, "speechEmotion", new Class<?>[]{int.class, String.class}, 80, "happy");
        c.check("speechEmotion happy -> win", se.ok && "win".equals(se.value), "win", se.ok ? se.value : se.error);
        Inv se2 = call(R, "speechEmotion", new Class<?>[]{int.class, String.class}, 74, "happy");
        c.check("speechEmotion below 75 -> empty", se2.ok && "".equals(se2.value), "", se2.ok ? se2.value : se2.error);
        return c.toJson();
    }

    private static JSONObject timelineBounds() throws Exception {
        Cases c = new Cases();
        c.capability = "time_sync";
        Inv tl = newInstance("dev.muse.plus.MediaTimeline", new Class<?>[0]);
        if (!tl.ok) { c.skipped = true; c.skipReason = "MediaTimeline unavailable: " + tl.error; return c.toJson(); }
        Object t = tl.value;
        Inv bind = invoke(t, "bind", new Class<?>[]{String.class}, "com.example.video");
        long epoch = bind.ok && bind.value instanceof Number ? ((Number) bind.value).longValue() : 0;
        c.check("bind returns generation token", bind.ok && epoch != 0, "nonzero", bind.value);
        Class<?>[] addSig = {long.class, long.class, String.class, long.class, long.class};
        invoke(t, "add", addSig, epoch, 100_000L, "SCENE 1: 朝の場面です", 111L, 110_000L);
        invoke(t, "add", addSig, epoch, 105_000L, "SCENE 2: 昼の場面です", 222L, 110_000L);
        invoke(t, "add", addSig, epoch, 112_000L, "FUTURE beyond now", 333L, 110_000L); // future > now+1000 rejected
        invoke(t, "add", addSig, epoch + 99, 107_000L, "WRONG EPOCH", 444L, 110_000L);
        invoke(t, "add", addSig, epoch, 100_000L - 600_001L, "TOO OLD beyond window", 555L, 110_000L);
        Inv ctx = invoke(t, "context", new Class<?>[]{long.class, long.class}, 110_000L, 200_000L);
        String text = ctx.ok ? String.valueOf(ctx.value) : "";
        c.check("context includes recorded scene 1", text.contains("SCENE 1"), true, text.contains("SCENE 1"));
        c.check("context includes recorded scene 2", text.contains("SCENE 2"), true, text.contains("SCENE 2"));
        c.check("future capture rejected (now+1000)", !text.contains("FUTURE"), false, text.contains("FUTURE"));
        c.check("wrong epoch rejected", !text.contains("WRONG EPOCH"), false, text.contains("WRONG EPOCH"));
        c.check("stale capture rejected/pruned", !text.contains("TOO OLD"), false, text.contains("TOO OLD"));
        Inv before = invoke(t, "context", new Class<?>[]{long.class, long.class}, 110_000L, 105_000L);
        String btext = before.ok ? String.valueOf(before.value) : "";
        c.check("before boundary excludes moment at same time", !btext.contains("SCENE 2"), false, btext.contains("SCENE 2"));
        c.check("before boundary still includes earlier moment", btext.contains("SCENE 1"), true, btext.contains("SCENE 1"));
        // duplicate capturedAt rejected
        invoke(t, "add", addSig, epoch, 100_000L, "DUPLICATE AT SAME MS", 999L, 110_000L);
        Inv ctx2 = invoke(t, "context", new Class<?>[]{long.class, long.class}, 110_000L, 200_000L);
        c.check("duplicate capturedAt ignored", !String.valueOf(ctx2.value).contains("DUPLICATE AT SAME MS"), false,
                String.valueOf(ctx2.value).contains("DUPLICATE AT SAME MS"));
        // capacity 8
        for (int i = 0; i < 12; i++) invoke(t, "add", addSig, epoch, 108_000L + i * 100L, "CAP " + i, 1000L + i, 111_000L);
        Inv ctx3 = invoke(t, "context", new Class<?>[]{long.class, long.class}, 111_000L, 200_000L);
        String ctext = ctx3.ok ? String.valueOf(ctx3.value) : "";
        long lines = ctext.isEmpty() ? 0 : ctext.split("\n").length - 1;
        c.check("timeline stays bounded at 8 moments", lines <= 8, "<=8", lines);
        // long text truncated to 400 code points
        String longText = "長".repeat(600);
        Inv tl2 = newInstance("dev.muse.plus.MediaTimeline", new Class<?>[0]);
        Object t2 = tl2.value;
        long ep2 = ((Number) invoke(t2, "bind", new Class<?>[]{String.class}, "com.example.reader").value).longValue();
        invoke(t2, "add", addSig, ep2, 50_000L, longText, 1L, 50_000L);
        Inv c2 = invoke(t2, "context", new Class<?>[]{long.class, long.class}, 50_000L, 60_000L);
        String s2 = c2.ok ? String.valueOf(c2.value) : "";
        int longestRun = 0, run = 0;
        for (int i = 0; i < s2.length(); i++) { if (s2.charAt(i) == '長') { run++; longestRun = Math.max(longestRun, run); } else run = 0; }
        c.check("600-char screen text stored <=400", longestRun <= 400 && longestRun > 0, "<=400", longestRun);
        // cut invalidates earlier moments
        Inv cut = invoke(t, "cut", new Class<?>[]{long.class}, 120_000L);
        if (cut.ok) {
            Inv ctx4 = invoke(t, "context", new Class<?>[]{long.class, long.class}, 121_000L, 200_000L);
            c.check("cut clears earlier moments", "".equals(String.valueOf(ctx4.value)), "", String.valueOf(ctx4.value));
        }
        // new epoch invalidates old token
        long ep3 = ((Number) invoke(t2, "bind", new Class<?>[]{String.class}, "com.example.other").value).longValue();
        c.check("bind to another app advances epoch", ep3 > ep2, ">" + ep2, ep3);
        Inv stale = invoke(t2, "current", new Class<?>[]{long.class, long.class}, ep2, 60_000L);
        c.check("old epoch token no longer current", stale.ok && Boolean.FALSE.equals(stale.value), false, stale.ok ? stale.value : stale.error);
        return c.toJson();
    }

    private static JSONObject emotionMath() {
        Cases c = new Cases();
        c.capability = "emotion";
        String MM = "dev.muse.plus.MoodMath";
        Class<?>[] relaxSig = {float.class, float.class, long.class, int.class};
        Inv probe = call(MM, "relax", relaxSig, 1.0f, 0.5f, 0L, 10);
        if (!probe.ok) { c.skipped = true; c.skipReason = "MoodMath.relax unavailable: " + probe.error; return c.toJson(); }
        Inv r1 = call(MM, "relax", relaxSig, 1.0f, 0.5f, 0L, 10);
        c.check("zero elapsed keeps value", Math.abs(((Number) r1.value).floatValue() - 1.0f) < 1e-4, 1.0, r1.value);
        Inv r2 = call(MM, "relax", relaxSig, 1.0f, 0.5f, 10 * 60000L, 10);
        c.check("after time constant moves ~63% toward base", Math.abs(((Number) r2.value).floatValue() - (0.5 + 0.5 * Math.exp(-1))) < 1e-3,
                Math.round((0.5 + 0.5 * Math.exp(-1)) * 1000) / 1000.0, r2.value);
        Inv r3 = call(MM, "relax", relaxSig, 9.0f, 0.5f, 0L, 10);
        c.check("out-of-range value clamped to 1", Math.abs(((Number) r3.value).floatValue() - 1.0f) < 1e-4, 1.0, r3.value);
        Inv r4 = call(MM, "relax", relaxSig, -3.0f, 0.4f, 0L, 10);
        c.check("out-of-range value clamped to 0", Math.abs(((Number) r4.value).floatValue()) < 1e-4, 0.0, r4.value);
        Inv r5 = call(MM, "relax", relaxSig, Float.NaN, 0.4f, 0L, 10);
        c.check("NaN input falls back to base", Math.abs(((Number) r5.value).floatValue() - 0.4f) < 1e-4, 0.4, r5.value);
        Inv r6 = call(MM, "relax", relaxSig, 1.0f, 0.5f, -5000L, 10);
        c.check("negative elapsed treated as zero", Math.abs(((Number) r6.value).floatValue() - 1.0f) < 1e-4, 1.0, r6.value);
        Inv r7 = call(MM, "relax", relaxSig, 1.0f, 0.5f, 365L * 86400000L, 10);
        double capped = 0.5 + 0.5 * Math.exp(-(7.0 * 24 * 60) / 10.0);
        c.check("elapsed capped at 7 days", Math.abs(((Number) r7.value).floatValue() - capped) < 1e-3, Math.round(capped * 1e5) / 1e5, r7.value);
        Inv r8 = call(MM, "relax", relaxSig, 1.0f, 0.5f, 10L, 0);
        c.check("minutes <=0 treated as 1 (no div by zero)", r8.ok && Float.isFinite(((Number) r8.value).floatValue()), "finite", r8.ok ? r8.value : r8.error);
        // MiruEmotionDynamics if present
        String ME = "dev.muse.plus.MiruEmotionDynamics$State";
        Class<?> stateCls = cls(ME);
        if (stateCls != null) {
            Inv s0 = newInstance(ME, new Class<?>[]{double.class, double.class, long.class}, 0.8, 0.9, 0L);
            if (s0.ok) {
                Inv d1 = call("dev.muse.plus.MiruEmotionDynamics", "decay", new Class<?>[]{stateCls, long.class}, s0.value, 60_000L);
                if (d1.ok) {
                    Object v = accessor(d1.value, "valence");
                    c.check("emotion decay: <6min keeps valence", Math.abs(((Number) v).doubleValue() - 0.8) < 1e-6, 0.8, v);
                }
                Inv d2 = call("dev.muse.plus.MiruEmotionDynamics", "decay", new Class<?>[]{stateCls, long.class}, s0.value, 3_600_000L);
                if (d2.ok) {
                    Object v = accessor(d2.value, "valence");
                    Object a = accessor(d2.value, "arousal");
                    c.check("emotion decay: 1h valence decays 0.9x", Math.abs(((Number) v).doubleValue() - 0.72) < 1e-3, 0.72, v);
                    double expectedA = 0.2 + (0.9 - 0.2) * 0.9;
                    c.check("emotion decay: 1h arousal relaxes toward 0.2", Math.abs(((Number) a).doubleValue() - expectedA) < 1e-3,
                            Math.round(expectedA * 1000) / 1000.0, a);
                }
            }
        }
        return c.toJson();
    }

    private static JSONObject observationDecision() {
        Cases c = new Cases();
        c.capability = "stability";
        String C = "dev.muse.plus.ObservationDecision";
        Class<?>[] sig = {String.class};
        Inv probe = call(C, "parse", sig, "{\"act\":\"wait\",\"score\":50,\"text\":\"\"}");
        if (!probe.ok) { c.skipped = true; c.skipReason = "ObservationDecision.parse unavailable: " + probe.error; return c.toJson(); }
        c.check("valid JSON accepted", probe.ok, "ok", "ok");
        c.check("activity defaults to ''", "".equals(accessor(probe.value, "activity")), "", accessor(probe.value, "activity"));
        c.check("score parsed as 50", Integer.valueOf(50).equals(accessor(probe.value, "score")), 50, accessor(probe.value, "score"));
        String[] invalid = {
                "{\"act\":\"fly\",\"score\":50,\"text\":\"\"}",
                "{\"act\":\"speak\",\"score\":101,\"text\":\"x\"}",
                "{\"act\":\"speak\",\"score\":-1,\"text\":\"x\"}",
                "{\"act\":\"speak\",\"score\":\"85\",\"text\":\"x\"}",
                "{\"act\":\"speak\",\"score\":50,\"text\":123}",
                "{\"act\":\"speak\",\"score\":50,\"text\":\"" + "あ".repeat(361) + "\"}",
                "not json",
                "[1,2,3]",
        };
        for (String raw : invalid) {
            Inv r = call(C, "parse", sig, raw);
            c.check("invalid rejected: " + shorten(raw).replace("\"", "'"), threw(r), "throw", r.ok ? "accepted" : "throw");
        }
        Inv n = call(C, "parse", sig, (Object) null);
        c.check("null raw rejected", threw(n), "throw", n.ok ? "accepted" : "throw");
        Inv big = call(C, "parse", sig, "{\"act\":\"wait\",\"score\":50,\"text\":\"" + "a".repeat(7000) + "\"}");
        c.check("oversized payload rejected", threw(big), "throw", big.ok ? "accepted" : "throw");
        // Extended tolerance added in Phase 9 (reported separately; older refs skip these)
        Inv frac = call(C, "parse", sig, "{\"act\":\"react\",\"score\":0.8,\"text\":\"いいね\"}");
        if (!threw(frac)) {
            c.check("fractional score 0.8 -> 80", Integer.valueOf(80).equals(accessor(frac.value, "score")), 80, accessor(frac.value, "score"));
            Inv prose = call(C, "parse", sig, "了解しました。{\"act\":\"wait\",\"score\":50,\"text\":\"\"} 以上");
            c.check("JSON embedded in prose accepted", prose.ok, "ok", prose.ok ? "ok" : prose.error);
        }
        return c.toJson();
    }

    private static JSONObject attentionSignals() {
        Cases c = new Cases();
        c.capability = "stability";
        Inv s = newInstance("dev.muse.plus.MiruAttentionSignals", new Class<?>[0]);
        if (!s.ok) { c.skipped = true; c.skipReason = "MiruAttentionSignals unavailable: " + s.error; return c.toJson(); }
        Object sig = s.value;
        Class<?>[] rec = {long.class, String.class, String.class, int.class};
        c.check("significance 0 dropped", Boolean.FALSE.equals(invoke(sig, "record", rec, 1000L, "com.example.a", "fp", 0).value), false, invoke(sig, "record", rec, 1000L, "com.example.a", "fp", 0).value);
        c.check("significance 5 recorded", Boolean.TRUE.equals(invoke(sig, "record", rec, 1000L, "com.example.a", "fpA", 5).value), true, invoke(sig, "record", rec, 1000L, "com.example.a", "fpA", 5).value);
        invoke(sig, "record", rec, 2000L, "com.example.a", "fpA", 5);
        invoke(sig, "record", rec, 3000L, "com.example.a", "fpA", 5);
        Inv size = invoke(sig, "size", new Class<?>[0]);
        c.check("duplicate signal deduplicated within 10 min", size.ok && ((Number) size.value).intValue() == 1, 1, size.ok ? size.value : size.error);
        for (int i = 0; i < 220; i++) invoke(sig, "record", rec, 10_000L + i * 1000L, "com.example.a", "fp" + i, 3);
        Inv size2 = invoke(sig, "size", new Class<?>[0]);
        c.check("signal queue bounded <=160", size2.ok && ((Number) size2.value).intValue() <= 160, "<=160", size2.ok ? size2.value : size2.error);
        return c.toJson();
    }

    private static boolean truthy(Inv r) { return r.ok && Boolean.TRUE.equals(r.value); }
    private static boolean falsy(Inv r) { return r.ok && Boolean.FALSE.equals(r.value); }
    private static String shorten(String s) { return s == null ? "null" : s.length() <= 44 ? s : s.substring(0, 44) + "…"; }
}
