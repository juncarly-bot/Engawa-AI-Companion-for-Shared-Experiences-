package dev.muse.plus;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * PS-01 / PS-05 / PS-06 pure-JVM regression tests across Rules, DecisionTrace, prompt context, diary and
 * event timeline boundaries. Synthetic data only.
 */
public class Phase15PrivacyIntegrationTest {
    private static final String EMAIL = "audit-synthetic@example.invalid";
    private static final String PHONE = "090-1234-5678";
    private static final String CARD = "4111 1111 1111 1111";

    static final class MemoryPersistence implements NarrativeMemory.Persistence {
        final Map<String, String> rows = new LinkedHashMap<>();
        @Override public String read(String key) { return rows.get(key); }
        @Override public void write(String key, String value) { rows.put(key, value); }
        @Override public void delete(String key) { rows.remove(key); }
        @Override public List<String> keys(String prefix) {
            List<String> out = new ArrayList<>();
            for (String k : rows.keySet()) if (k.startsWith(prefix)) out.add(k);
            return out;
        }
    }

    @Test public void rulesStructuredPiiAndWildcardPackageHardening() {
        assertTrue(Rules.confidential(CARD));
        assertTrue(Rules.confidential("4111111111111111"));
        assertTrue(Rules.confidential("contact " + EMAIL));
        assertTrue(Rules.confidential(PHONE));
        assertTrue(Rules.confidential("1234 5678 9012"));
        assertTrue(Rules.confidential("482913"));
        assertTrue(Rules.confidential("認証コード 482913"));
        assertTrue(Rules.confidential("password: synthetic"));
        assertTrue(Rules.confidential("カード番号 " + CARD));
        assertFalse("ordinary 4-8 digit numbers are not confidential", Rules.confidential("2026"));
        assertFalse(Rules.confidential("score 123456"));
        assertFalse(Rules.confidential("3.141592653589793"));
        assertFalse(Rules.confidential("postal code 123-4567"));

        String redacted = Rules.redact("mail " + EMAIL + " tel " + PHONE + " card " + CARD + " year 2026 score 1234");
        assertFalse(redacted.contains(EMAIL));
        assertFalse(redacted.contains(PHONE));
        assertFalse(redacted.contains(CARD));
        assertTrue(redacted.contains("2026"));
        assertTrue(redacted.contains("1234"));
        assertTrue(redacted.contains("[REDACTED_EMAIL]"));
        assertTrue(redacted.contains("[REDACTED_PHONE]"));
        assertTrue(redacted.contains("[REDACTED_CARD]"));

        String wildcard = "*";
        assertFalse(Rules.permittedPackage("com.android.dialer", wildcard, ""));
        assertFalse(Rules.permittedPackage("com.android.contacts", wildcard, ""));
        assertFalse(Rules.permittedPackage("com.android.server.telecom", wildcard, ""));
        assertFalse(Rules.permittedPackage("com.whatsapp", wildcard, ""));
        assertFalse(Rules.permittedPackage("org.telegram.messenger", wildcard, ""));
        assertFalse(Rules.permittedPackage("jp.naver.line.android", wildcard, ""));
        assertFalse(Rules.permittedPackage("com.google.android.apps.messaging", wildcard, ""));
        assertFalse(Rules.permittedPackage("com.android.mms", wildcard, ""));
        assertFalse(Rules.permittedPackage("com.android.systemui", wildcard, ""));
        assertFalse(Rules.permittedPackage("com.bitwarden.mobile", wildcard, ""));
        // Existing contract kept: financial class blocked under wildcard, explicit allow still opt-in.
        assertFalse(Rules.permittedPackage("com.rakuten.bank", wildcard, ""));
        assertTrue(Rules.permittedPackage("com.rakuten.bank", "com.rakuten.bank", ""));
    }

    @Test public void decisionTraceRedactsStructuredPiiButKeepsOrdinaryNumbers() {
        String trace = DecisionTrace.redact("mail " + EMAIL + " tel " + PHONE + " card " + CARD
                + " otp 482913 pi 3.14159265 score 1234 year 2026");
        assertFalse(trace.contains(EMAIL));
        assertFalse(trace.contains(PHONE));
        assertFalse(trace.contains(CARD));
        assertFalse(trace.contains("482913"));
        assertTrue(trace.contains("3.14159265"));
        assertTrue(trace.contains("score 1234"));
        assertTrue(trace.contains("year 2026"));
        assertTrue(trace.contains("[REDACTED_EMAIL]"));
        assertTrue(trace.contains("[REDACTED_CARD]"));
    }

    @Test public void contextDataRedactsChatMemoriesAndDiaryBeforePromptAssembly() throws Exception {
        List<JSONObject> rows = new ArrayList<>();
        rows.add(new JSONObject().put("id", 1).put("kind", "episode").put("source", "user")
                .put("confidence", 100).put("body", "mail " + EMAIL + " tel " + PHONE));
        String memories = ContextData.memories(rows);
        assertFalse(memories, memories.contains(EMAIL));
        assertFalse(memories, memories.contains(PHONE));
        assertTrue(memories.contains("[REDACTED_EMAIL]"));

        List<JSONObject> chats = new ArrayList<>();
        chats.add(new JSONObject().put("source", "user:x").put("body", "password: synthetic-secret " + CARD));
        String recent = ContextData.recentRows(chats);
        assertFalse(recent, recent.contains("synthetic-secret"));
        assertFalse(recent, recent.contains(CARD));
        assertTrue(recent.contains("[REDACTED"));

        MemoryPersistence mem = new MemoryPersistence();
        Diary.Book book = new Diary.Book(mem);
        LocalDateTime now = LocalDateTime.of(2026, 12, 20, 12, 0);
        book.save(new Diary.Entry("2026-12-19", "連絡先 " + EMAIL + " 電話 " + PHONE + " カード " + CARD,
                List.of(new Diary.Item("user", "連絡先 " + EMAIL, "entry:1", 1L)), false, 1L, "device"));
        String recalled = ContextData.recall(book, "昨日の日記を覚えて", now);
        assertFalse(recalled, recalled.contains(EMAIL));
        assertFalse(recalled, recalled.contains(PHONE));
        assertFalse(recalled, recalled.contains(CARD));
        assertTrue(recalled.contains("[REDACTED_EMAIL]"));
    }

    @Test public void diarySanitizesPersistenceRewritePromptsAndRecall() throws Exception {
        MemoryPersistence mem = new MemoryPersistence();
        Diary.Book book = new Diary.Book(mem);
        String date = "2026-12-20";
        book.save(new Diary.Entry(date, "mail " + EMAIL + " tel " + PHONE + " card " + CARD + " 認証コード 482913 score 1234",
                List.of(new Diary.Item("user", "mail " + EMAIL, "entry:7", 1L, "mail " + EMAIL)), false, 1L, "device"));
        String raw = mem.read("diary:" + date);
        assertNotNull(raw);
        assertFalse("raw diary row must not contain email", raw.contains(EMAIL));
        assertFalse(raw.contains(PHONE));
        assertFalse(raw.contains(CARD));
        assertFalse(raw.contains("482913"));
        assertTrue(raw.contains("1234"));
        Diary.Entry stored = book.get(date);
        assertNotNull(stored);
        assertFalse(stored.body().contains(EMAIL));
        assertTrue(stored.body().contains("[REDACTED_EMAIL]"));
        assertFalse(stored.items().get(0).text().contains(EMAIL));
        assertFalse(stored.items().get(0).line().contains(EMAIL));

        assertTrue(book.edit(date, "user correction: password: synthetic " + PHONE));
        String edited = mem.read("diary:" + date);
        assertFalse(edited.contains("password: synthetic"));
        assertFalse(edited.contains(PHONE));
        assertTrue(edited.contains("[REDACTED"));

        String prompt = Diary.rewritePrompt("mail " + EMAIL + " tel " + PHONE + " 2026年 1234円");
        assertFalse(prompt.contains(EMAIL));
        assertFalse(prompt.contains(PHONE));
        assertTrue(prompt.contains("2026年 1234円"));

        // Device-created diary uses the same sanitizer before storage and returns the redacted entry.
        book.delete(date);
        Diary.Entry device = Diary.Book.redacted(new Diary.Entry(date, "mail " + EMAIL + " 1234",
                List.of(new Diary.Item("user", "tel " + PHONE, "entry:1", 1L)), false, 1L, "device"));
        assertFalse(device.body().contains(EMAIL));
        assertTrue(device.body().contains("1234"));
        assertFalse(device.items().get(0).text().contains(PHONE));
    }

    @Test public void eventTimelinePromptContextRedactsStoredText() {
        MemoryPersistence mem = new MemoryPersistence();
        EventTimeline timeline = new EventTimeline(mem);
        JSONObject attrs = new JSONObject();
        try { attrs.put("text", "連絡先 " + EMAIL + " 電話 " + PHONE + " カード " + CARD + " 2026年"); }
        catch (Exception impossible) { throw new AssertionError(impossible); }
        CommonEvent event = new CommonEvent("evt:1", "session1", "visual_object", 1000L, 1000L,
                "ocr", 0.9, List.of(), attrs, List.of(), null, "test-v1", "observed", null, null);
        assertEquals(EventTimeline.Offer.ACCEPTED, timeline.offer(event, 5000L, 5000L));
        String prompt = timeline.promptContext(5000L, 5000L, 4);
        assertFalse(prompt, prompt.contains(EMAIL));
        assertFalse(prompt.contains(PHONE));
        assertFalse(prompt.contains(CARD));
        assertTrue(prompt.contains("2026年"));
        assertTrue(prompt.contains("[REDACTED_EMAIL]"));
    }
}
