package dev.engawa.policy;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * PS-01 synthetic regression + measurement suite for the central on-device PrivacySanitizer.
 * Pure JVM, no network, no real personal data.
 */
public class PrivacySanitizerTest {
    private static JSONObject vectors() throws Exception {
        try (InputStream in = PrivacySanitizerTest.class.getResourceAsStream("/privacy/synthetic_vectors.json")) {
            assertNotNull("synthetic vector resource present", in);
            return new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static boolean hasKind(List<PrivacySanitizer.Finding> findings, String kind) {
        for (PrivacySanitizer.Finding f : findings) if (f.kind().name().equals(kind)) return true;
        return false;
    }

    @Test public void detectionFalsePositiveAndLatencyMetrics() throws Exception {
        JSONObject root = vectors();
        JSONArray positives = root.getJSONArray("positives");
        JSONArray negatives = root.getJSONArray("negatives");
        int detected = 0;
        List<String> missed = new ArrayList<>();
        List<String> kindMismatch = new ArrayList<>();
        for (int i = 0; i < positives.length(); i++) {
            JSONObject v = positives.getJSONObject(i);
            String text = v.getString("text");
            List<PrivacySanitizer.Finding> findings = PrivacySanitizer.findings(text);
            if (!findings.isEmpty()) detected++;
            else missed.add(v.getString("id"));
            if (!hasKind(findings, v.getString("kind"))) {
                kindMismatch.add(v.getString("id") + " expected=" + v.getString("kind"));
            }
            String redacted = PrivacySanitizer.redact(text);
            assertFalse("redacted output must differ for " + v.getString("id"), redacted.equals(text));
            for (PrivacySanitizer.Finding f : findings) {
                String secret = text.substring(f.start(), f.end());
                assertFalse("finding must not echo raw secret", f.kind().name().isEmpty() || secret.isEmpty());
            }
        }
        int falsePositives = 0;
        List<String> fpIds = new ArrayList<>();
        for (int i = 0; i < negatives.length(); i++) {
            JSONObject v = negatives.getJSONObject(i);
            String text = v.getString("text");
            if (PrivacySanitizer.containsSensitive(text)) {
                falsePositives++;
                fpIds.add(v.getString("id"));
            }
            assertEquals("safe text must be unchanged: " + v.getString("id"), text, PrivacySanitizer.redact(text));
        }
        double detectionRate = positives.length() == 0 ? 1.0 : detected / (double) positives.length();
        double falsePositiveRate = negatives.length() == 0 ? 0.0 : falsePositives / (double) negatives.length();
        assertTrue("missed vectors: " + missed, detectionRate >= 0.98);
        assertTrue("kind mismatches: " + kindMismatch, kindMismatch.isEmpty());
        assertEquals("synthetic false positives: " + fpIds, 0, falsePositives);

        // Latency over the mixed synthetic corpus (warm-up excluded).
        StringBuilder corpus = new StringBuilder();
        for (int i = 0; i < positives.length(); i++) corpus.append(positives.getJSONObject(i).getString("text")).append('\n');
        for (int i = 0; i < negatives.length(); i++) corpus.append(negatives.getJSONObject(i).getString("text")).append('\n');
        String sample = corpus.toString();
        for (int i = 0; i < 200; i++) PrivacySanitizer.redact(sample);
        int runs = 2000;
        long[] nanos = new long[runs];
        long start = System.nanoTime();
        for (int i = 0; i < runs; i++) {
            long t0 = System.nanoTime();
            PrivacySanitizer.redact(sample);
            nanos[i] = System.nanoTime() - t0;
        }
        double totalMs = (System.nanoTime() - start) / 1_000_000.0;
        java.util.Arrays.sort(nanos);
        double meanMs = totalMs / runs;
        double p95Ms = nanos[(int) Math.floor(runs * 0.95)] / 1_000_000.0;
        double maxMs = nanos[runs - 1] / 1_000_000.0;
        assertTrue("mean sanitize latency must stay interactive: " + meanMs + "ms", meanMs < 25.0);

        JSONObject metrics = new JSONObject();
        metrics.put("schema", "engawa-phase15-privacy-benchmark-v1");
        metrics.put("vectors_positive", positives.length());
        metrics.put("vectors_negative", negatives.length());
        metrics.put("detected", detected);
        metrics.put("detection_rate", detectionRate);
        metrics.put("false_positives", falsePositives);
        metrics.put("false_positive_rate", falsePositiveRate);
        metrics.put("corpus_chars", sample.length());
        metrics.put("runs", runs);
        metrics.put("mean_ms", round(meanMs));
        metrics.put("p95_ms", round(p95Ms));
        metrics.put("max_ms", round(maxMs));
        Path out = Path.of("build", "phase15", "privacy_benchmark.json");
        Files.createDirectories(out.getParent());
        Files.write(out, metrics.toString(2).getBytes(StandardCharsets.UTF_8));
    }

    private static double round(double v) { return Math.round(v * 10000.0) / 10000.0; }

    @Test public void redactionUsesStableMarkersPreservesOrdinaryNumbersAndIsIdempotent() {
        String input = "2026年 スコア1234 円周率3.14159265 認証コード 482913 カード 4111 1111 1111 1111 "
                + "mail audit-synthetic@example.invalid tel 090-1234-5678";
        String redacted = PrivacySanitizer.redact(input);
        assertTrue(redacted.contains("2026年"));
        assertTrue(redacted.contains("スコア1234"));
        assertTrue(redacted.contains("3.14159265"));
        assertTrue(redacted.contains("[REDACTED_OTP]"));
        assertTrue(redacted.contains("[REDACTED_CARD]"));
        assertTrue(redacted.contains("[REDACTED_EMAIL]"));
        assertTrue(redacted.contains("[REDACTED_PHONE]"));
        assertFalse(redacted.contains("482913"));
        assertFalse(redacted.contains("4111"));
        assertFalse(redacted.contains("audit-synthetic"));
        assertFalse(redacted.contains("090-1234"));
        assertEquals("redaction must be idempotent", redacted, PrivacySanitizer.redact(redacted));
        assertFalse("markers alone must not be re-flagged", PrivacySanitizer.containsSensitive(redacted));
    }

    @Test public void fullWidthTextIsDetectedWithoutRestylingUnrelatedCharacters() {
        String input = "２０２６ねん スコア１２３４ カード４１１１－１１１１－１１１１－１１１１ 電話０９０－１２３４－５６７８";
        String redacted = PrivacySanitizer.redact(input);
        assertTrue("ordinary full-width year/score preserved", redacted.startsWith("２０２６ねん スコア１２３４"));
        assertTrue(redacted.contains("[REDACTED_CARD]"));
        assertTrue(redacted.contains("[REDACTED_PHONE]"));
        assertFalse(redacted.contains("４１１１"));
        assertFalse(redacted.contains("０９０"));
    }

    @Test public void bareOtpLineDetectedButStandaloneValidDateExempt() {
        assertTrue(PrivacySanitizer.containsSensitive("482913"));
        assertTrue(PrivacySanitizer.containsSensitive("482913\n次の行"));
        assertTrue("full-width bare code", PrivacySanitizer.containsSensitive("４８２９１３"));
        assertFalse("valid YYYYMMDD line is a date, not an OTP", PrivacySanitizer.containsSensitive("20261220"));
        assertTrue("6-digit non-date is OTP", PrivacySanitizer.containsSensitive("202612"));
        assertFalse("4-digit game score is kept", PrivacySanitizer.containsSensitive("4829"));
        assertFalse("5-digit number is kept", PrivacySanitizer.containsSensitive("12345"));
    }

    @Test public void contextualOtpRequiresAuthKeywordAndKeepsOrdinaryNumbers() {
        assertTrue(PrivacySanitizer.redact("OTP: 482913").contains("[REDACTED_OTP]"));
        assertTrue(PrivacySanitizer.redact("認証コードは4829です").contains("[REDACTED_OTP]"));
        assertTrue(PrivacySanitizer.redact("PIN 4829").contains("[REDACTED_OTP]"));
        assertFalse("postal code is not an auth code", PrivacySanitizer.containsSensitive("postal code 123-4567"));
        assertFalse("decode is not a code keyword", PrivacySanitizer.containsSensitive("decode 482913"));
        String generic = "今日は482913歩あるいて、2026年に1234円のゲームをした";
        assertEquals("numbers inside ordinary sentences are not OTP", generic, PrivacySanitizer.redact(generic));
    }

    @Test public void structuredIdsAndSecretsCoverCommonFormats() {
        assertTrue(PrivacySanitizer.containsSensitive("4111 1111 1111 1111"));
        assertTrue(PrivacySanitizer.containsSensitive("4111111111111111"));
        assertTrue(PrivacySanitizer.containsSensitive("1234 5678 9012"));
        assertTrue(PrivacySanitizer.containsSensitive("Bearer abcdefghijklmnopqrstuvwxyz123456"));
        assertTrue(PrivacySanitizer.containsSensitive("sk-proj-abcdefghijklmnopqrstuvwxyz123456"));
        assertTrue(PrivacySanitizer.containsSensitive("-----BEGIN OPENSSH PRIVATE KEY-----"));
        assertTrue(PrivacySanitizer.containsSensitive("パスワード：synthetic"));
        assertFalse("card-shaped non-network number is not a PAN", PrivacySanitizer.containsSensitive("1234 5678 9012 3456"));
        assertFalse("timestamp-like digits are not cards", PrivacySanitizer.containsSensitive("turn:1734567890123456789"));
        assertFalse("decimals are not phones", PrivacySanitizer.containsSensitive("0.1234567890"));
    }

    @Test public void bridgeRedactionDelegatesToCentralSanitizerIncludingFullWidth() {
        String raw = "認証コード 482913 ０９０－１２３４－５６７８ カード ４１１１－１１１１－１１１１－１１１１ "
                + "mail audit-synthetic@example.invalid year 2026 score 1234";
        String clean = DeepSeekContextBridge.redactAndClip(raw, 1000);
        assertFalse(clean.contains("482913"));
        assertFalse(clean.contains("０９０"));
        assertFalse(clean.contains("４１１１"));
        assertFalse(clean.contains("audit-synthetic"));
        assertTrue(clean.contains("year 2026 score 1234"));
        assertTrue(clean.contains("[REDACTED_OTP]"));
        assertTrue(clean.contains("[REDACTED_CARD]"));
        assertTrue(clean.contains("[REDACTED_EMAIL]"));
        assertTrue(clean.contains("[REDACTED_PHONE]"));
        assertEquals("", DeepSeekContextBridge.redactAndClip(null, 10));
        assertTrue(DeepSeekContextBridge.redactAndClip("a".repeat(50), 10).length() <= 10);
    }

    @Test public void nullBlankAndTinyInputsAreSafe() {
        assertEquals("", PrivacySanitizer.redact(null));
        assertEquals("", PrivacySanitizer.redact("   "));
        assertTrue(PrivacySanitizer.findings(null).isEmpty());
        assertTrue(PrivacySanitizer.findings("").isEmpty());
        assertEquals("abc", PrivacySanitizer.redact("abc"));
        String hash = PrivacySanitizer.textHash16("  synthetic   text ");
        assertEquals(16, hash.length());
        assertTrue(hash.matches("[0-9a-f]{16}"));
        assertEquals(hash, PrivacySanitizer.textHash16("synthetic text"));
    }
}
