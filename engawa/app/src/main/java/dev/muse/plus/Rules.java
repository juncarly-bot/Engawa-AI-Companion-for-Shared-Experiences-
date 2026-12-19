package dev.muse.plus;

import dev.engawa.policy.PrivacySanitizer;
import java.net.URI;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

final class Rules {
    static final Set<String> MEMORY_KINDS = Set.of("long","study","episode","project","open","summary");
    static final Set<String> TOOLS = Set.of("launch","back","home","scroll","swipe","copy","search","volume","timer","recents");
    static final Set<String> OBSERVATION_ACTIONS = Set.of("speak","question","remember","wait","react");
    static boolean local(URI uri) {
        return "localhost".equalsIgnoreCase(uri.getHost()) || "127.0.0.1".equals(uri.getHost());
    }
    static URI endpoint(String base, boolean offline, boolean requireLocal) {
        URI uri = URI.create(base.strip());
        boolean local = local(uri);
        if (uri.getUserInfo() != null || uri.getHost() == null || uri.getQuery() != null
                || uri.getFragment() != null || (!local && (offline || requireLocal))
                || !("https".equalsIgnoreCase(uri.getScheme()) || (local && "http".equalsIgnoreCase(uri.getScheme())))) {
            throw new IllegalArgumentException("接続先を確認してください。外部 URL には HTTPS が必要です。");
        }
        return uri;
    }
    /**
     * F-007 privacy gate. Wildcard allow (ordinaryApps mode) must still exclude credentials, 2FA, SMS/OTP, IME and
     * financial apps. Always-denied classes (password managers, authenticators, SMS, IME, sensitive system packages)
     * cannot be enabled even by an explicit allow entry; financial/securities/crypto/payment/email/government apps
     * require an explicit allow entry. A malformed or blank package name fails closed.
     */
    static boolean permittedPackage(String name, String allow, String deny) {
        if (name == null) return false;
        String clean = Normalizer.normalize(name, Normalizer.Form.NFKC).trim();
        if (clean.isEmpty() || clean.chars().anyMatch(Character::isWhitespace)) return false;
        String lower = clean.toLowerCase(Locale.ROOT);
        if (alwaysDenied(lower)) return false;
        Set<String> allowed = packages(allow);
        Set<String> denied = packages(deny);
        if (denied.contains("*") || denied.contains(lower)) return false;
        boolean wildcard = allowed.contains("*");
        boolean explicit = allowed.contains(lower);
        if (!wildcard && !explicit) return false;
        if (!explicit && wildcardSensitive(lower)) return false;
        return true;
    }

    private static Set<String> packageTokens(String lower) {
        Set<String> out = new HashSet<>();
        for (String token : lower.split("[^a-z0-9]+")) if (!token.isEmpty()) out.add(token);
        return out;
    }

    /** Credential / 2FA / SMS / IME / system classes that stay excluded even under an explicit allow entry. */
    private static boolean alwaysDenied(String lower) {
        if (lower.equals("com.android.systemui") || lower.equals("com.android.settings")
                || lower.startsWith("com.google.android.gms") || lower.startsWith("com.android.vending")
                || lower.contains("permissioncontroller") || lower.contains("keyguard")
                || lower.contains("incognito") || lower.contains("credential")) return true;
        Set<String> tokens = packageTokens(lower);
        if (lower.contains("password") || lower.contains("passwd") || lower.contains("passkey") || lower.contains("keychain")
                || lower.contains("1password") || lower.contains("onepassword") || lower.contains("bitwarden")
                || lower.contains("lastpass") || lower.contains("dashlane") || lower.contains("keepass")
                || lower.contains("enpass") || lower.contains("nordpass") || lower.contains("samsungpass")
                || lower.contains("protonpass") || lower.contains("roboform") || lower.contains("msecure")
                || lower.contains("authenticat") || lower.contains("authy") || lower.contains("freeotp")
                || lower.contains("andotp") || lower.contains("twofactor") || lower.contains("two.factor")
                || lower.contains("aegis") || lower.contains("wallet")
                || tokens.contains("totp") || tokens.contains("2fa") || tokens.contains("mfa") || tokens.contains("otp")
                || tokens.contains("pin")) return true;
        // SMS / OTP messaging apps and telephony/contacts/IM apps (PS-05): phone numbers, call logs,
        // contacts and private chat content must not become observation targets, even under wildcard allow.
        if (tokens.contains("sms") || tokens.contains("mms") || lower.contains("messaging") || lower.contains(".messages")
                || lower.contains("com.android.mms") || tokens.contains("dialer") || tokens.contains("telecom")
                || tokens.contains("contacts") || tokens.contains("phone")
                || lower.equals("com.android.phone") || lower.equals("com.android.server.telecom")
                || lower.contains("com.whatsapp") || lower.contains("org.telegram")
                || lower.contains("jp.naver.line.android") || lower.contains("line.android")
                || lower.contains("facebook.orca") || lower.contains("com.instagram.android")
                || lower.contains("com.facebook.katana") || lower.contains("com.facebook.lite")
                || lower.contains("com.google.android.apps.messaging")
                || lower.contains("com.samsung.android.messaging") || lower.contains("com.android.contacts")) return true;
        // Keyboards / IMEs can observe every keystroke.
        if (lower.contains("inputmethod") || lower.contains("input_method") || lower.contains("keyboard")
                || lower.contains("swiftkey") || lower.contains("gboard") || lower.contains("fleksy")
                || lower.contains("samsungkeyboard") || tokens.contains("ime") || lower.contains(".ime.")) return true;
        return false;
    }

    /** Finance / payments / securities / crypto / email / government classes excluded under wildcard allow. */
    private static boolean wildcardSensitive(String lower) {
        Set<String> tokens = packageTokens(lower);
        String[] substrings = {
                "bank", "creditcard", "credit_card", "payjp", "rakuten.pay", "paypay", "paypal", "venmo", "cash.app",
                "cashapp", "payment", "finance", "moneyforward", "mufg", "smbc", "mizuhobank", "mizuho", "japanpost.jp",
                "rakuten.bank", "aozora", "resona", "securities", "broker", "brokerage", "trading", "investment",
                "crypto", "bitcoin", "coinbase", "binance", "bitflyer", "coincheck", "kraken", "metamask", "phantom",
                "ledger", "trezor", "robinhood", "schwab", "fidelity", "webull", "etrade", "tdameritrade",
                "interactivebrokers", "nomura", "daiwa", "merpay", "dbarai", "d-barai", "au.pay", "linepay", "line.pay",
                "alipay", "tencent.mm", "wechat", "weixin", "mynaportal", "myna", "jp.go.", "gov.",
                "com.google.android.gm", "outlook", "gmail", "com.android.email", "email.provider", "yahoo.mobile.client.android.mail",
                "stripe", "squareup", "sbi", "jcb", "visa", "mastercard", "amex"
        };
        for (String part : substrings) if (lower.contains(part)) return true;
        for (String token : new String[]{"bank", "banking", "stocks", "stock", "invest", "broker", "mail", "email"})
            if (tokens.contains(token)) return true;
        return false;
    }

    /** PS-01: shared PrivacySanitizer (keywords + structured card/phone/email/OTP/API key/Bearer/private key). */
    static boolean confidential(String text) { return PrivacySanitizer.containsSensitive(text); }

    /** Central redaction used by prompts, diaries, logs and external-request boundaries. */
    static String redact(String text) { return PrivacySanitizer.redact(text); }

    private static Set<String> packages(String list) {
        Set<String> out = new HashSet<>();
        if (list == null) return out;
        for (String part : list.split("[,\\s]+")) if (!part.isBlank()) out.add(part.strip().toLowerCase(Locale.ROOT));
        return out;
    }
    static boolean quiet(int hour, int start, int end) {
        return start != end && (start < end ? hour >= start && hour < end : hour >= start || hour < end);
    }
    static Set<String> tokens(String value) {
        String text = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        Set<String> tokens = new HashSet<>();
        for (String word : text.split("[^\\p{L}\\p{N}]+")) {
            if (word.length() < 2) continue;
            tokens.add(word);
            if (word.matches(".*[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}].*")) {
                for (int i = 0; i < word.length() - 1; i++) tokens.add(word.substring(i, i + 2));
            }
        }
        return tokens;
    }
    static int relevance(String query, String body) {
        Set<String> shared = tokens(query);
        shared.retainAll(tokens(body));
        int overlap = Math.min(12, shared.size());
        // F-018/E2E-011: a one-character (kanji/kana) query such as 「鍵」 has no bigram in the shared fragment index,
        // so fall back to a direct containment check (returns 1, below the >=2 phrase-match thresholds).
        if (overlap == 0 && query != null && body != null) {
            String q = Normalizer.normalize(query, Normalizer.Form.NFKC).strip();
            if (q.codePointCount(0, q.length()) == 1 && !Character.isDigit(q.codePointAt(0))
                    && Character.isLetter(q.codePointAt(0)) && body.contains(q)) return 1;
        }
        return overlap;
    }
    static int sharedAppBonus(String query, String body) {
        String first = query.strip().split("\\s+", 2)[0];
        if (!first.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")) return 0;
        return java.util.regex.Pattern.compile("(?<![A-Za-z0-9_.])" + java.util.regex.Pattern.quote(first)
                + "(?![A-Za-z0-9_.])").matcher(body).find() ? 20 : 0;
    }
    static boolean duplicate(String first, String second) {
        if (first.isBlank() || second.isBlank()) return false;
        if (first.strip().equalsIgnoreCase(second.strip())) return true;
        Set<String> a = tokens(first);
        Set<String> b = tokens(second);
        Set<String> union = new HashSet<>(a);
        union.addAll(b);
        a.retainAll(b);
        return !union.isEmpty() && (double) a.size() / union.size() >= 0.66;
    }
    private static final java.util.regex.Pattern HIDDEN = java.util.regex.Pattern.compile(
            "(?is)<(think|analysis)>.*?(?:</\\1>|\\z)");
    static String visibleAnswer(String output) {
        // Some OpenAI-compatible runtimes embed reasoning in content instead of a separate field.
        return HIDDEN.matcher(output).replaceAll("");
    }
    static String silentEmotion(String action, int confidence, String emotion) {
        return silentEmotion(action, confidence, emotion, 75);
    }

    static String silentEmotion(String action, int confidence, String emotion, int minimum) {
        if (!"react".equals(action) || confidence < minimum || confidence > 100) return "";
        return emotionEvent(emotion);
    }

    static String emotionEvent(String emotion) {
        return switch (emotion) {
            case "happy" -> "win";
            case "funny" -> "funny";
            case "surprise" -> "surprise";
            case "sad" -> "sad";
            case "curious" -> "interesting";
            case "angry","scared","moved","shy","frustrated" -> emotion;
            case "disappointed" -> "disappointed";
            case "worry" -> "worry";
            default -> "";
        };
    }

    static String speechEmotion(int confidence, String emotion) {
        return speechEmotion(confidence, emotion, 75);
    }

    static String speechEmotion(int confidence, String emotion, int minimum) {
        return confidence >= minimum && confidence <= 100 ? emotionEvent(emotion) : "";
    }

    static boolean mayReact(long now, long previousAt, String previous, String next) {
        if (next.isEmpty()) return false;
        if (previousAt == 0) return true;
        long elapsed = Math.max(0, now - previousAt);
        return elapsed >= 20000 && (!next.equals(previous) || elapsed >= 60000);
    }

    static boolean preferSilent(boolean enabled, String mode, String action) {
        return enabled && ("ゲーム".equals(mode) || "動画".equals(mode))
                && ("speak".equals(action) || "question".equals(action));
    }

    static String activityMode(String selected, String proposed, int confidence) {
        if (!"自動".equals(selected)) return selected;
        if (confidence < 80 || confidence > 100) return "自動";
        return switch (proposed) {
            case "game" -> "ゲーム";
            case "video" -> "動画";
            case "reading" -> "読書";
            case "study" -> "勉強";
            case "music" -> "音楽";
            default -> "自動";
        };
    }

    static boolean visualObservationAllowed(boolean enabled, String activity, String aiMode,
                                            boolean offline, boolean share, boolean localVision,
                                            boolean cloudVision, int textLength) {
        if (!enabled || textLength >= 120 || !("自動".equals(activity) || "ゲーム".equals(activity) || "動画".equals(activity))) return false;
        if ("mock".equals(aiMode) || "device".equals(aiMode)) return false;
        if (offline || "local".equals(aiMode) || "auto".equals(aiMode)) return localVision;
        return "cloud".equals(aiMode) && share && cloudVision;
    }

    // Debounce short bursts without starving observation on continuously changing screens.
    static long observationDelay(long now, long firstChange) {
        return Math.max(0, Math.min(3500, 12000 - Math.max(0, now - firstChange)));
    }

    static boolean mayRevisitScreen(long elapsedSinceDecision) {
        return elapsedSinceDecision >= 10 * 60 * 1000L;
    }

    static long viewingSampleInterval(boolean enabled, boolean conserve, String activity, long evaluationInterval) {
        if (!enabled || conserve || !("ゲーム".equals(activity) || "動画".equals(activity))) return 0;
        return Math.min(10000, evaluationInterval);
    }

    static long remainingInterval(long now, long previous, long interval) {
        return previous == 0 ? 0 : Math.max(0, interval - (now - previous));
    }

    static int restingPosition(int anchor, int bottom, int distance) {
        return anchor <= bottom / 2 ? Math.min(bottom, anchor + distance) : Math.max(0, anchor - distance);
    }

    static boolean samePage(String app,String text,long hash,String nextApp,String next,long nextHash){
        return app.equals(nextApp) && text.strip().length()>=12 && Long.bitCount(hash^nextHash)<5
                && text.replaceAll("\\s+"," ").strip().equals(next.replaceAll("\\s+"," ").strip());
    }

    static int sceneTextHash(String text) {
        // Scores and timers can signal an event; whitespace changes alone should not.
        return text.replaceAll("\\s+", " ").strip().hashCode();
    }

    static boolean maySpeak(String act, int score, int threshold, String text, String previous) {
        return ("speak".equals(act) || "question".equals(act)) && score >= threshold && score <= 100
                && !text.isBlank() && text.length() <= 360 && !duplicate(text, previous);
    }
    static JSONArray checkedTools(String raw) throws Exception {
        JSONArray steps = new JSONObject(raw).getJSONArray("steps");
        if (steps.length() == 0 || steps.length() > 4) throw new IllegalArgumentException("操作は最大4件です");
        for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.getJSONObject(i);
            String tool = step.getString("tool");
            String arg = step.optString("arg");
            if (!TOOLS.contains(tool) || arg.length() > 500
                    || ((tool.equals("launch") || tool.equals("search") || tool.equals("copy")) && arg.isBlank())
                    || (tool.equals("launch") && !arg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))
                    || ((tool.equals("scroll") || tool.equals("swipe") || tool.equals("volume")) && !Set.of("up","down").contains(arg))
                    || (tool.equals("timer") && (!arg.matches("[0-9]{1,5}") || Integer.parseInt(arg) < 1 || Integer.parseInt(arg) > 86400))) {
                throw new IllegalArgumentException("操作または引数を確認してください");
            }
        }
        return steps;
    }
}
