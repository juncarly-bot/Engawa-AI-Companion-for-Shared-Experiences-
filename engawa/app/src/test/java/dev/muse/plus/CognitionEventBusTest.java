package dev.muse.plus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 9 item 1: common event format, duplicate merge, ordering, late ASR, expiry, retraction and contradictions. */
public class CognitionEventBusTest {
    private static CognitionEvent.Event event(long media, long available, String session, String type, String source,
                                              double confidence, String evidence, Map<String, String> attrs, long expires, String state) {
        return CognitionEvent.of(media, available, session, type, source, confidence, List.of("e1"), attrs, List.of(evidence),
                expires, "test-v1", CognitionEvent.State.valueOf(state));
    }

    private static Map<String, String> map(String... kv) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(kv[i], kv[i + 1]);
        return out;
    }

    @Test public void mergesDuplicatesAndKeepsTheFirstEvidence() {
        var bus = new CognitionEventBus(16);
        long now = 10_000;
        var a = event(5_000, now, "s1", "scene_cut", "scene", .6, "ev1", map("k", "v"), 20_000, "OBSERVED");
        var b = event(5_020, now + 10, "s1", "scene_cut", "scene", .8, "ev2", map("k", "v"), 25_000, "OBSERVED");
        assertEquals(CognitionEventBus.Offer.ACCEPTED, bus.offer(a, now));
        assertEquals(CognitionEventBus.Offer.MERGED, bus.offer(b, now + 10));
        var active = bus.active(now + 20);
        assertEquals(1, active.size());
        assertEquals(1, active.get(0).eventId());
        assertTrue(active.get(0).evidenceIds().containsAll(List.of("ev1", "ev2")));
        assertEquals(.8, active.get(0).confidence(), .0001);
        assertEquals(CognitionEventBus.Offer.DUPLICATE, bus.offer(b, now + 20));
        assertTrue(bus.stats(now + 20).summary().contains("merged=1"));
        assertTrue(bus.stats(now + 20).summary().contains("dup=1"));
    }

    @Test public void ordersByMediaTimeAndAppliesDelayedAsrAtContentTime() {
        var bus = new CognitionEventBus(16);
        long now = 30_000;
        var speech = CognitionEvent.fromSpeech("s1", new PlaybackWords.Result("こんにちは", "会話", 1_000, 2_500, now, 900), now);
        bus.offer(speech, now);
        bus.offer(event(5_000, now, "s1", "scene_cut", "scene", .7, "ev2", Map.of(), 60_000, "OBSERVED"), now);
        var active = bus.active(now);
        assertEquals("speech", active.get(0).eventType());
        assertEquals(1_000, active.get(0).mediaMs());
        assertEquals(now, active.get(0).availableMs());
        assertTrue(bus.stats(now).late() >= 1);
        assertEquals(2, active.size());
    }

    @Test public void rejectsFutureMediaExpiredEventsAndRetractsDoneEvents() {
        var bus = new CognitionEventBus(16);
        long now = 10_000;
        assertEquals(CognitionEventBus.Offer.REJECTED_FUTURE, bus.offer(event(1_000, now + 5_000, "s", "speech", "asr", .5, "e", Map.of(), 0, "OBSERVED"), now));
        assertEquals(CognitionEventBus.Offer.REJECTED_FUTURE_MEDIA, bus.offer(event(9_000, now, "s", "speech", "asr", .5, "e", Map.of(), 0, "OBSERVED"), now, 5_000));
        assertEquals(CognitionEventBus.Offer.REJECTED_EXPIRED, bus.offer(event(1_000, 2_000, "s", "scene_cut", "scene", .5, "e", Map.of(), 5_000, "OBSERVED"), now));
        assertEquals(CognitionEventBus.Offer.ACCEPTED, bus.offer(event(2_000, 2_000, "s", "scene_cut", "scene", .7, "e", Map.of(), 20_000, "OBSERVED"), now));
        long id = bus.active(now).get(0).eventId();
        assertTrue(bus.retract(id));
        assertFalse(bus.retract(id));
        assertTrue(bus.active(now).isEmpty());
        var marker = CognitionEventBus.retraction("s", id, 2_000, now, "wrong read", "review-v1");
        assertEquals(CognitionEventBus.Offer.RETRACTION, bus.offer(marker, now));
        assertEquals(1, bus.stats(now).retractions());
        assertFalse(bus.active(now).stream().anyMatch(e -> e.eventId() == id));
    }
    @Test public void detectsClaimAndOutcomeContradictionsAsUncertain() {
        var bus = new CognitionEventBus(16);
        long now = 50_000;
        bus.offer(event(10_000, now, "s", "hud", "ocr", .8, "e1", map("claim", "hp", "claim_value", "full"), 60_000, "OBSERVED"), now);
        bus.offer(event(10_200, now, "s", "hud", "ocr", .8, "e2", map("claim", "hp", "claim_value", "zero"), 60_000, "OBSERVED"), now);
        var active = bus.active(now);
        assertEquals(2, active.size());
        assertTrue(active.stream().allMatch(e -> e.state() == CognitionEvent.State.UNCERTAIN));
        assertEquals(1, bus.stats(now).contradictions());
        assertEquals(2, bus.stats(now).stateUncertain());
        assertEquals(CognitionEventBus.Offer.ACCEPTED, bus.offer(event(9_000, now, "s2", "victory_or_clear", "ocr", .9, "w", Map.of(), 60_000, "OBSERVED"), now));
        assertEquals(CognitionEventBus.Offer.ACCEPTED, bus.offer(event(9_100, now, "s2", "defeat_or_ko", "ocr", .9, "l", Map.of(), 60_000, "OBSERVED"), now));
        assertTrue(bus.active(now).stream().filter(e -> e.sessionId().equals("s2")).allMatch(e -> e.state() == CognitionEvent.State.UNCERTAIN));
    }

    @Test public void expiresOldEventsAndBoundsQueueCapacity() {
        var bus = new CognitionEventBus(8);
        long now = 1_000;
        bus.offer(event(100, now, "s", "short", "scene", .5, "e", Map.of(), now + 500, "OBSERVED"), now);
        assertTrue(bus.active(now + 1_000).isEmpty());
        assertEquals(1, bus.expire(now + 1_000));
        for (int i = 0; i < 40; i++)
            bus.offer(event(1_000 + i * 100, now + 1_000, "s", "event_" + i, "scene", .5, "e" + i, Map.of(), now + 60_000, "OBSERVED"), now + 1_000, 100_000);
        assertTrue(bus.size() <= 8);
        assertTrue(bus.stats(now + 1_000).evicted() >= 32);
        assertEquals(8, bus.capacity());
    }

    @Test public void adaptersCarryResearchFieldsAndStates() throws Exception {
        var scene = new SceneEvent(12_000, SceneEvent.Kind.OUTCOME, "勝利", 80, 75, false, "win");
        var e = CognitionEvent.fromScene(scene, "s1", 12_500);
        assertEquals("outcome", e.eventType());
        assertEquals(CognitionEvent.State.INFERRED, e.state());
        assertEquals(12_000, e.mediaMs());
        assertEquals(12_500, e.availableMs());
        JSONObject json = e.toJson();
        for (String key : List.of("event_id", "session_id", "event_type", "media_ms", "available_ms", "source",
                "confidence", "entity_ids", "attributes", "evidence_ids", "expires_at", "model_version", "state"))
            assertTrue(key, json.has(key));
        var packet = PerceptionPacket.build(120_000, "s1", "ゲーム", "勝利 STAGE 1", null, 1L, 2L,
                VisualStats.Stats.EMPTY, List.of(), SileroVadGate.State.unavailable(), "やった", List.of("ミナ"), "win", -30, false);
        var pe = CognitionEvent.fromPacket(packet, "s1", 120_100);
        assertEquals(packet.eventType(), pe.eventType());
        assertEquals(packet.detectedEntities(), pe.entityIds());
        assertEquals(CognitionEvent.State.OBSERVED, pe.state());
        var user = CognitionEvent.fromUserText("s1", "これは私の感想です", 50_000);
        assertEquals("user_statement", user.eventType());
        assertEquals(CognitionEvent.State.OBSERVED, user.state());
        assertTrue(user.attributes().containsKey("user_stated"));
    }
}
