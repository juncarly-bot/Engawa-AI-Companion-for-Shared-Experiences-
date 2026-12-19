package dev.muse.plus;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 5: Common Event v1 timeline, Narrative Event Profile v1 projection and switchable v4 gate. */
public class TimelineProfileTest {
    static final class MapStore implements NarrativeMemory.Persistence {
        final Map<String, String> map = new LinkedHashMap<>();
        public String read(String key) { return map.get(key); }
        public void write(String key, String value) { map.put(key, value); }
        public void delete(String key) { map.remove(key); }
        public List<String> keys(String prefix) {
            List<String> out = new ArrayList<>();
            for (String k : map.keySet()) if (k.startsWith(prefix)) out.add(k);
            return out;
        }
    }

    private static List<String> lines(String resource) throws Exception {
        File file = new File("src/test/resources/" + resource);
        return List.of(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).split("\n"));
    }

    private static CommonEvent live(String id, String type, long mediaMs, String text, double conf, String state) throws Exception {
        JSONObject attrs = new JSONObject().put("text", text).put("work_id", "灯台");
        return new CommonEvent(id, "session:灯台", type, mediaMs, mediaMs, "heuristic", conf, List.of(), attrs,
                List.of(), null, "test-v1", state, null, null);
    }

    @Test public void commonEventFixturesValidateAndRoundTrip() throws Exception {
        int valid = 0;
        for (String line : lines("longvideo_common_sample.jsonl")) {
            if (line.isBlank()) continue;
            CommonEvent e = CommonEvent.fromJson(new JSONObject(line));
            assertNull(e.validate());
            CommonEvent back = CommonEvent.fromJson(e.toJson());
            assertEquals(e.eventId, back.eventId);
            assertEquals(e.eventType, back.eventType);
            assertEquals(e.attributes.optString("text"), back.attributes.optString("text"));
            valid++;
        }
        assertEquals(5, valid);
        // Invalid envelope cases fail closed.
        for (String bad : new String[]{
                "{\"event_id\":\"x\"}",
                "{\"event_id\":\"x\",\"session_id\":\"s\",\"event_type\":\"unknown\",\"media_ms\":0,\"available_ms\":0,\"source\":\"ocr\",\"confidence\":0.5,\"entity_ids\":[],\"attributes\":{},\"evidence_ids\":[],\"expires_at\":null,\"model_version\":\"v\",\"state\":\"observed\"}",
                "{\"event_id\":\"x\",\"session_id\":\"s\",\"event_type\":\"scene_cut\",\"media_ms\":-1,\"available_ms\":0,\"source\":\"ocr\",\"confidence\":0.5,\"entity_ids\":[],\"attributes\":{},\"evidence_ids\":[],\"expires_at\":null,\"model_version\":\"v\",\"state\":\"observed\"}",
                "{\"event_id\":\"x\",\"session_id\":\"s\",\"event_type\":\"scene_cut\",\"media_ms\":0,\"available_ms\":0,\"source\":\"ocr\",\"confidence\":1.5,\"entity_ids\":[],\"attributes\":{},\"evidence_ids\":[],\"expires_at\":null,\"model_version\":\"v\",\"state\":\"observed\"}",
                "{\"event_id\":\"x\",\"session_id\":\"s\",\"event_type\":\"scene_cut\",\"media_ms\":0,\"available_ms\":0,\"source\":\"ocr\",\"confidence\":0.5,\"entity_ids\":[],\"attributes\":{},\"evidence_ids\":[],\"expires_at\":null,\"model_version\":\"v\",\"state\":\"observed\",\"extra\":1}"}) {
            try { CommonEvent.fromJson(new JSONObject(bad)); fail("should reject: " + bad); }
            catch (IllegalArgumentException expected) {}
        }
    }

    @Test public void narrativeProfileCrosswalkForcesHypothesesToInferred() throws Exception {
        int n = 0;
        for (String line : lines("longvideo_narrative_sample.jsonl")) {
            if (line.isBlank()) continue;
            JSONObject nar = new JSONObject(line);
            CommonEvent c = NarrativeEventProfile.toCommon(nar);
            assertEquals("teacher_model", c.source);
            assertEquals(NarrativeEventProfile.crosswalk(nar.getString("event_type")), c.eventType);
            assertEquals(nar.getString("event_type"), c.attributes.getString("narrative_type"));
            assertNull(c.validate());
            n++;
        }
        assertEquals(5, n);
        // Synthetic causal/foreshadow/prediction narrative events are projected as inferred hypotheses even if
        // upstream marks them observed.
        for (String hyp : new String[]{"causal_link", "foreshadow_hint", "prediction"}) {
            JSONObject nar = new JSONObject()
                    .put("event_id", "ev_" + hyp).put("session_id", "session:test").put("event_type", hyp)
                    .put("media_ms", 1000).put("media_end_ms", 2000).put("available_ms", 1000)
                    .put("source", "teacher_model").put("confidence", 0.5).put("entity_ids", new org.json.JSONArray().put("entity:a"))
                    .put("attributes", new JSONObject().put("text", "仮説イベント").put("narrative_type", hyp)
                            .put("common_event_v1_type", NarrativeEventProfile.crosswalk(hyp)).put("participants", new org.json.JSONArray().put("A")))
                    .put("evidence_ids", new org.json.JSONArray().put("ev:src:1")).put("expires_at", JSONObject.NULL)
                    .put("model_version", "qwen3_4b+evp1").put("state", "observed").put("supersedes_event_id", JSONObject.NULL)
                    .put("state_reason", JSONObject.NULL);
            CommonEvent c = NarrativeEventProfile.toCommon(nar);
            assertEquals("inferred", c.state);
            assertTrue(c.stateReason.contains("推測"));
            assertTrue(c.isHypothesis());
        }
        // Invalid narrative type / source fail closed.
        JSONObject bad = new JSONObject(lines("longvideo_narrative_sample.jsonl").get(0)).put("event_type", "invented");
        try { NarrativeEventProfile.toCommon(bad); fail(); } catch (IllegalArgumentException expected) {}
    }

    @Test public void timelineRejectsFutureRetainsCorrectionsAndPersistsGzipJsonl() throws Exception {
        var store = new MapStore();
        var timeline = new EventTimeline(store);
        CommonEvent early = live("e1", "visual_object", 1000, "灯台の光が消えた", 0.8, "observed");
        CommonEvent futureAvailable = new CommonEvent("e2", "s", "visual_object", 1000, 5000, "ocr", 0.8, List.of(),
                new JSONObject().put("text", "未来のイベント"), List.of(), null, "v", "observed", null, null);
        CommonEvent futureMedia = new CommonEvent("e3", "s", "visual_object", 9000, 1000, "ocr", 0.8, List.of(),
                new JSONObject().put("text", "未来のメディア"), List.of(), null, "v", "observed", null, null);
        assertEquals(EventTimeline.Offer.ACCEPTED, timeline.offer(early, 2000, 2000));
        assertEquals(EventTimeline.Offer.REJECTED_FUTURE, timeline.offer(futureAvailable, 2000, 2000));
        assertEquals(EventTimeline.Offer.REJECTED_FUTURE, timeline.offer(futureMedia, 2000, 2000));
        assertEquals(EventTimeline.Offer.DUPLICATE, timeline.offer(early, 2000, 2000));
        assertEquals(EventTimeline.Offer.REJECTED_INVALID, timeline.offer(null, 2000, 2000));
        assertEquals(1, timeline.size());
        assertTrue(timeline.visible(2000, 2000).stream().noneMatch(e -> e.eventId.equals("e2") || e.eventId.equals("e3")));

        // Correction supersedes the old row; retraction excludes the original and keeps audit trail.
        CommonEvent corrected = new CommonEvent("e1c", "session:灯台", "visual_object", 1000, 2100, "ocr", 0.9, List.of(),
                new JSONObject().put("text", "灯台の光がまた点いた").put("work_id", "灯台"), List.of(), null, "v", "observed", "e1", "訂正");
        assertTrue(timeline.correct("e1", corrected, 3000, 3000));
        assertTrue(timeline.visible(3000, 3000).stream().anyMatch(e -> e.eventId.equals("e1c")));
        assertTrue(timeline.visible(3000, 3000).stream().noneMatch(e -> e.eventId.equals("e1")));
        CommonEvent retract = timeline.retract("e1c", "session:灯台", 3500, "誤認識");
        assertNotNull(retract);
        assertTrue(timeline.visible(4000, 4000).stream().noneMatch(e -> e.eventId.equals("e1c")));
        // Judgement view still sees retracted/superseded events for schema-aware abstention.
        assertTrue(timeline.judgementVisible(4000, 4000, "灯台").stream().anyMatch(e -> e.eventId.equals("e1") && e.supersedesEventId == null));

        // Expired event is excluded from current prompt but kept in judgement view with expires_at.
        CommonEvent withExpiry = new CommonEvent("exp1", "session:灯台", "visual_object", 400, 400, "ocr", 0.8, List.of(),
                new JSONObject().put("text", "期限切れの表示").put("work_id", "灯台"), List.of(), 500L, "v", "observed", null, null);
        assertEquals(EventTimeline.Offer.ACCEPTED, timeline.offer(withExpiry, 1000, 1000));
        assertTrue(timeline.visible(2000, 2000).stream().noneMatch(e -> e.eventId.equals("exp1")));
        assertTrue(timeline.judgementVisible(2000, 2000, "灯台").stream().anyMatch(e -> e.eventId.equals("exp1")));

        // Persist as gzip JSONL, reload in a fresh instance, and delete a work.
        timeline.flush();
        assertTrue(store.map.containsKey(EventTimeline.KEY));
        var loaded = new EventTimeline(store);
        assertEquals(timeline.size(), loaded.size());
        assertEquals(4, loaded.size());
        assertTrue("all non-expired rows are superseded or retracted", loaded.visible(4000, 4000).isEmpty());
        assertTrue(loaded.forgetWork("灯台"));
        loaded.flush();
        var empty = new EventTimeline(store);
        assertEquals(0, empty.visible(9999, 9999).size());
        empty.eraseAll();
        assertFalse(store.map.containsKey(EventTimeline.KEY));
    }

    @Test public void promptContextDedupesTextFiltersLowConfidenceAudioAndLabelsHypotheses() throws Exception {
        var timeline = new EventTimeline(new MapStore());
        timeline.offer(live("ocr1", "visual_object", 1000, "灯台の光が消えた", 0.8, "observed"), 10_000, 10_000);
        timeline.offer(live("sub1", "speech_segment", 1010, "灯台の光が消えた", 0.7, "observed"), 10_000, 10_000);
        timeline.offer(live("asr1", "asr_segment", 1020, "灯台の光が消えた", 0.7, "observed"), 10_000, 10_000);
        timeline.offer(new CommonEvent("lowAudio", "session:灯台", "audio_event", 1030, 1030, "audio_model", 0.20, List.of(),
                new JSONObject().put("text", "歓声").put("work_id", "灯台"), List.of(), null, "test-v1", "observed", null, null), 10_000, 10_000);
        timeline.offer(new CommonEvent("highAudio", "session:灯台", "audio_event", 1040, 1040, "audio_model", 0.80, List.of(),
                new JSONObject().put("text", "波の音").put("work_id", "灯台"), List.of(), null, "test-v1", "observed", null, null), 10_000, 10_000);
        timeline.offer(live("hyp1", "importance_event", 1050, "ミナは灯台を守るために残ったのかもしれない", 0.5, "inferred"), 10_000, 10_000);
        String context = timeline.promptContext(10_000, 10_000, 10);
        int occurrences = context.split("灯台の光が消えた", -1).length - 1;
        assertEquals("OCR/subtitle/ASR duplicates collapse to one line: " + context, 1, occurrences);
        assertFalse("low-confidence acoustic tag must not enter the prompt", context.contains("歓声"));
        assertTrue(context.contains("波の音"));
        assertTrue("inferred hypothesis is labelled", context.contains("推測（未確認）"));
        assertEquals(1, timeline.promptSkippedLowConfidence());
        assertTrue(timeline.promptDeduped() >= 2);
        assertTrue(timeline.stats().contains("events=6"));
        // Search uses the same de-duplicated visible timeline.
        assertFalse(timeline.search("灯台 光", 10_000, 10_000, 5).isEmpty());
    }

    @Test public void judgementV4GateLegacyShadowAndActiveModes() throws Exception {
        var timeline = new EventTimeline(new MapStore());
        // Event text deliberately matches V4's visual cue prefix added by the gate for OCR sources.
        timeline.offer(live("ocr1", "visual_object", 1000, "【映像】画面の灯台の光は赤い", 0.8, "observed"), 10_000, 10_000);
        timeline.offer(new CommonEvent("a", "s", "visual_object", 2000, 2000, "heuristic", 0.85, List.of(),
                new JSONObject().put("text", "【結果】灯台の鍵は机の上にある").put("work_id", "灯台"), List.of(), null, "v", "observed", null, null),
                10_000, 10_000);
        String legacy = "legacy answer";
        var off = JudgementV4Gate.evaluate(timeline, JudgementV4Gate.LEGACY, "灯台の鍵はどこ？", 10_000, 10_000, "灯台", legacy);
        assertFalse(off.fromV4());
        assertEquals(legacy, off.answer());
        JudgementV4Gate.resetShadow();
        var shadow = JudgementV4Gate.evaluate(timeline, JudgementV4Gate.SHADOW, "灯台の鍵はどこ？", 10_000, 10_000, "灯台", legacy);
        assertFalse(shadow.fromV4());
        assertEquals(legacy, shadow.answer());
        assertTrue(JudgementV4Gate.shadowSummary().contains("calls=1"));
        assertTrue(JudgementV4Gate.shadowSummary().contains("v4Answered=1"));
        var active = JudgementV4Gate.evaluate(timeline, JudgementV4Gate.V4, "灯台の鍵はどこ？", 10_000, 10_000, "灯台", legacy);
        assertTrue("active v4 answers from timeline: " + active.diagnostics(), active.fromV4());
        assertEquals("灯台の鍵は机の上にある", active.answer());
        // Omitting future/unoffered events: timeline future rejection keeps future info out of v4 too.
        var none = JudgementV4Gate.evaluate(new EventTimeline(new MapStore()), JudgementV4Gate.V4, "灯台の鍵はどこ？", 10_000, 10_000, "灯台", legacy);
        assertFalse(none.fromV4());
        assertNull(none.answer());
    }

    @Test public void hgb7ShadowSmokeTestOnSyntheticFrames() throws Exception {
        HgbScreenChangeModel model;
        try (var in = new java.io.FileInputStream("src/main/assets/models/stage7/frame_hgb_stage7_features_80.json")) {
            model = HgbScreenChangeModel.fromBytes(in.readAllBytes());
        }
        Hgb7Shadow shadow = new Hgb7Shadow(model);
        int w = Hgb7Shadow.W, h = Hgb7Shadow.H;
        int[] a = new int[w * h], b = new int[w * h];
        java.util.Arrays.fill(a, 0xff203040);
        java.util.Arrays.fill(b, 0xff203040);
        assertTrue(Double.isNaN(shadow.feed(a, w, h)));
        double same = shadow.feed(b, w, h);
        assertTrue(Double.isFinite(same) && same >= 0 && same <= 1);
        // A strong localized change should produce a finite probability; exact quality is shadow-evaluated only.
        int[] c = b.clone();
        for (int y = 0; y < h / 4; y++) for (int x = w / 2; x < w; x++) c[y * w + x] = 0xfff0f0f0;
        double changed = shadow.feed(c, w, h);
        assertTrue(Double.isFinite(changed) && changed >= 0 && changed <= 1);
        shadow.reset();
        assertTrue(Double.isNaN(shadow.feed(c, w, h)));
    }
}
