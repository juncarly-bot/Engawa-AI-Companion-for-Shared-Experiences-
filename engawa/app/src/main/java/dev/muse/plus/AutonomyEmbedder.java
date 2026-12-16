package dev.muse.plus;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic 256-dimensional hashed n-gram embedding of the v3 engine (research embeddings.py,
 * backend "hashed_ngram"): word, CJK bigram and trigram features plus bilingual concept clusters,
 * signed feature hashing with BLAKE2b, L2-normalised in float32 like numpy. No model file, no network.
 */
final class AutonomyEmbedder {
    static final int DIM = 256;

    private static final String[][] CLUSTERS = {
            {"concept:tea_calm", "お茶", "紅茶", "抹茶", "緑茶", "珈琲", "コーヒー", "湯気", "一息", "休憩", "静か", "縁側"},
            {"concept:mystery_clue", "伏線", "謎", "真犯人", "手掛かり", "鍵", "アリバイ", "秘密", "密会", "証言", "証拠", "時計", "暗号"},
            {"concept:game_battle", "ボス", "撃破", "勝利", "敗北", "コンボ", "戦略", "布石", "防衛", "逆転", "クリア", "旗艦", "攻略"},
            {"concept:music_sound", "音楽", "旋律", "ライブ", "演奏", "ピアノ", "ギター", "曲", "歌", "リズム", "夜会", "アコースティック"},
            {"concept:study_reading", "勉強", "読書", "エッセイ", "本", "小説", "論文", "英語", "数学", "歴史", "哲学", "要約", "図書館"},
            {"concept:emotion_bond", "ありがとう", "和解", "約束", "涙", "切ない", "感動", "救われ", "信頼", "仲間", "家族", "再会"},
            {"concept:sleep_health", "睡眠", "夜更かし", "朝型", "夜型", "寝", "体調", "休息", "一夜漬け", "早起き"},
            {"concept:cooking_food", "料理", "カレー", "焦げ", "レシピ", "味", "チョコ", "食材", "ご飯", "菓子"},
    };

    private final Map<String, float[]> cache = new LinkedHashMap<>(256, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, float[]> eldest) { return size() > 4096; }
    };

    static float[] embed(String text) {
        float[] vec = new float[DIM];
        if (text == null || text.strip().isEmpty()) return vec;
        String norm = AutonomyText.normalize(text);
        List<String> names = new ArrayList<>();
        List<Double> weights = new ArrayList<>();
        for (String part : AutonomyText.words(text)) {
            names.add("w:" + part); weights.add(1.35);
            int[] cps = part.codePoints().toArray();
            boolean cjk = false;
            for (int cp : cps) if (AutonomyText.cjk(cp)) { cjk = true; break; }
            if (cjk) {
                for (int i = 0; i < cps.length - 1; i++) { names.add("b:" + new String(cps, i, 2)); weights.add(1.0); }
                for (int i = 0; i < cps.length - 2; i++) { names.add("t:" + new String(cps, i, 3)); weights.add(1.15); }
            }
        }
        for (String[] cluster : CLUSTERS) {
            int hits = 0;
            for (int i = 1; i < cluster.length; i++) if (norm.contains(cluster[i])) hits++;
            if (hits > 0) {
                double cw = 2.6 * Math.min(3, hits);
                for (int slot = 0; slot < 4; slot++) { names.add(cluster[0] + ":" + slot); weights.add(cw); }
            }
        }
        for (int i = 0; i < names.size(); i++) {
            byte[] h = Blake2b.digest(names.get(i).getBytes(StandardCharsets.UTF_8), 8);
            // int.from_bytes(h, "little") % 256 is the first byte; bit 16 is the lowest bit of the third byte.
            int idx = h[0] & 0xff;
            double sign = (h[2] & 1) == 0 ? 1.0 : -1.0;
            vec[idx] = (float) (vec[idx] + sign * weights.get(i));
        }
        float norm2 = dot(vec, vec);
        double length = Math.sqrt(norm2);
        if (length > 1e-8) {
            float f = (float) length;
            for (int i = 0; i < DIM; i++) vec[i] = vec[i] / f;
        }
        return vec;
    }

    /** float32 dot product. */
    static float dot(float[] a, float[] b) {
        float sum = 0f;
        for (int i = 0; i < a.length; i++) sum += a[i] * b[i];
        return sum;
    }

    synchronized float[] encode(String text) {
        String key = text == null ? "" : text.strip();
        if (key.isEmpty()) return new float[DIM];
        float[] v = cache.get(key);
        if (v == null) { v = embed(key); cache.put(key, v); }
        return v;
    }

    /** Cosine in [-1, 1] of two unit vectors (hashed backend: no calibration). */
    static double cosine(float[] a, float[] b) {
        double v = dot(a, b);
        if (!Double.isFinite(v)) return 0.0;
        return Math.max(-1.0, Math.min(1.0, v));
    }

    double cosine(String a, String b) { return cosine(encode(a), encode(b)); }
}
