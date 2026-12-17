package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Bounded per-consumer PCM fan-out (research Tier 1E, AIRI v3.2 subscription pattern). A slow ASR consumer must
 * never block or grow memory for VAD/YAMNet; drops are counted and the newest items are kept.
 */
public class AudioFanoutTest {
    @Test public void fullChannelDropsOldestAndKeepsNewest() {
        var fan = new AudioFanout<int[]>();
        var asr = fan.channel("asr", 2);
        for (int i = 0; i < 5; i++) AudioFanout.offer(asr, new int[]{i}, i * 250L);
        assertEquals(2, asr.depth());
        assertEquals(3, asr.dropped());
        assertEquals(5, asr.published());
        assertArrayEquals(new int[]{3}, asr.poll());
        assertArrayEquals(new int[]{4}, asr.poll());
        assertNull(asr.poll());
    }

    @Test public void slowConsumerDoesNotAffectFastConsumerAndBroadcastIsBounded() {
        var fan = new AudioFanout<String>();
        var vad = fan.channel("vad", 1);
        var yamnet = fan.channel("yamnet", 8);
        for (int i = 0; i < 20; i++) fan.publish("block" + i, i * 250L);
        assertEquals(1, vad.depth());
        assertEquals(19, vad.dropped());
        assertEquals(8, yamnet.depth());
        assertEquals(12, yamnet.dropped());
        assertEquals("block19", vad.poll());
        assertEquals("block12", yamnet.poll());
        assertEquals("block13", yamnet.poll());
    }

    @Test public void drainDeliversInOrderWithArrivalTimesAndEmptiesChannel() {
        var fan = new AudioFanout<Integer>();
        var ch = fan.channel("asr", 3);
        for (int i = 0; i < 3; i++) AudioFanout.offer(ch, i, 1000L + i);
        List<String> seen = new ArrayList<>();
        int drained = ch.drain((item, at) -> seen.add(item + "@" + at));
        assertEquals(3, drained);
        assertEquals(List.of("0@1000", "1@1001", "2@1002"), seen);
        assertEquals(0, ch.depth());
        assertEquals(3, ch.drained());
        assertEquals(0, ch.drain((item, at) -> fail("empty channel must not deliver")));
    }

    @Test public void longRunStaysBoundedAndCountsEveryDrop() {
        var fan = new AudioFanout<int[]>();
        var vad = fan.channel("vad", 4);
        var yamnet = fan.channel("yamnet", 8);
        var asr = fan.channel("asr", 2);
        int published = 20_000;
        for (int i = 0; i < published; i++) {
            fan.publish(new int[]{i}, i * 250L);
            if (i % 1000 == 0) { vad.drain(null); yamnet.drain(null); } // slow ASR still never drained
        }
        occupiedAndDropped(vad, published);
        occupiedAndDropped(yamnet, published);
        assertTrue(asr.dropped() > 19_000);
        assertTrue("asr buffer stays capped", asr.depth() <= 2);
    }

    private static void occupiedAndDropped(AudioFanout.Channel<int[]> ch, int published) {
        assertTrue("memory bounded by capacity", ch.depth() <= ch.capacity());
        assertEquals(published, ch.published());
        assertEquals(ch.published(), ch.drained() + ch.depth() + ch.dropped());
    }

    @Test public void concurrentProducerAndConsumerNeverCorruptTheChannel() throws Exception {
        var fan = new AudioFanout<Integer>();
        var ch = fan.channel("yamnet", 8);
        int n = 50_000;
        var consumed = new AtomicInteger();
        var producerDone = new java.util.concurrent.atomic.AtomicBoolean();
        var start = new CountDownLatch(1);
        var producer = new Thread(() -> {
            try { start.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            for (int i = 0; i < n; i++) AudioFanout.offer(ch, i, i);
            producerDone.set(true);
        });
        var consumer = new Thread(() -> {
            try { start.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            while (!producerDone.get()) {
                if (ch.drain((item, at) -> { if (item != null) consumed.incrementAndGet(); }) == 0) Thread.yield();
            }
        });
        producer.start(); consumer.start(); start.countDown();
        producer.join(10_000); consumer.join(10_000);
        ch.drain((item, at) -> { if (item != null) consumed.incrementAndGet(); });
        assertEquals(n, ch.published());
        assertEquals(n, consumed.get() + ch.dropped());
        assertTrue(ch.depth() <= 8);
    }

    @Test public void clearEmptiesEveryChannel() {
        var fan = new AudioFanout<String>();
        var a = fan.channel("vad", 2);
        var b = fan.channel("yamnet", 2);
        fan.publish("x", 1);
        fan.clear();
        assertEquals(0, a.depth());
        assertEquals(0, b.depth());
        assertNull(a.poll());
    }
}
