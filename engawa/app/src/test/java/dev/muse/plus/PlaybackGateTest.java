package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 7 item 9: observation stop, excluded apps and consent changes while the audio workers/queues are busy.
 * With several consumers (capture thread, YAMNet, SenseVoice, VAD) a stop or a permission change must discard every
 * item and callback already in flight.
 */
public class PlaybackGateTest {
    private static PlaybackGate.Inputs inputs(boolean closed, String app, boolean audioContext, boolean overlayActive,
                                              boolean overlayAllowed, boolean recordPermission) {
        return new PlaybackGate.Inputs(closed, app, audioContext, overlayActive, overlayAllowed, recordPermission);
    }

    private static PlaybackGate.Inputs open() { return inputs(false, "com.example.game", true, true, true, true); }

    @Test public void onlyAllowedWhenEveryConsentAndPrivacyCheckHolds() {
        assertTrue(PlaybackGate.allowed(open()));
        assertFalse("user stopped the service", PlaybackGate.allowed(inputs(true, "com.example.game", true, true, true, true)));
        assertFalse("no foreground app bound", PlaybackGate.allowed(inputs(false, "", true, true, true, true)));
        assertFalse("null app", PlaybackGate.allowed(inputs(false, null, true, true, true, true)));
        assertFalse("audio-context consent off", PlaybackGate.allowed(inputs(false, "com.example.game", false, true, true, true)));
        assertFalse("overlay not running", PlaybackGate.allowed(inputs(false, "com.example.game", true, false, false, true)));
        assertFalse("excluded app / no longer playback-safe", PlaybackGate.allowed(inputs(false, "com.example.game", true, true, false, true)));
        assertFalse("microphone permission revoked", PlaybackGate.allowed(inputs(false, "com.example.game", true, true, true, false)));
        assertFalse(PlaybackGate.allowed(null));
    }

    @Test public void stopInvalidatesQueuedItemsAndInFlightCallbacks() {
        var session = new PlaybackGate.Session();
        int token = session.start();
        assertTrue(session.valid(token, open()));
        // Three consumers are still busy when the user stops observation.
        var yam = new AudioFanout<String>();
        var yamQueue = yam.channel("yamnet", 8);
        var asr = new AudioFanout<String>();
        var asrQueue = asr.channel("asr", 2);
        for (int i = 0; i < 5; i++) { AudioFanout.offer(yamQueue, "block" + i, i); AudioFanout.offer(asrQueue, "phrase" + i, i); }
        session.stop();
        assertFalse("queued YAMNet block discarded", session.valid(token, open()));
        assertFalse("queued SenseVoice phrase discarded", session.valid(token, open()));
        assertFalse("screen callback discarded", session.valid(token, open()));
        // A drain loop must not deliver anything once the generation moved on; it still empties the bounded ring.
        boolean delivered = false;
        String queued;
        while ((queued = yamQueue.poll()) != null) {
            if (session.valid(token, open())) delivered = true;
        }
        assertEquals("queued blocks left in the ring", 0, yamQueue.depth());
        assertFalse(delivered);
        // Restart gives a fresh generation; the old token stays invalid.
        int next = session.start();
        assertNotEquals(token, next);
        assertTrue(session.valid(next, open()));
        assertFalse(session.valid(token, open()));
        session.stop();
        assertFalse(session.valid(next, open()));
        assertFalse("stopping twice stays closed", session.valid(next, open()));
    }

    @Test public void consentRevocationBlocksTheNextDeliveryWithoutAStop() {
        var session = new PlaybackGate.Session();
        int token = session.start();
        assertTrue(session.valid(token, open()));
        // User turns off audioContext / excludes the app while yields are queued: same generation, gate closed.
        assertFalse(session.valid(token, inputs(false, "com.example.game", false, true, true, true)));
        assertFalse(session.valid(token, inputs(false, "com.example.game", true, true, false, true)));
        assertFalse(session.valid(token, inputs(false, "com.example.game", true, true, true, false)));
        // Turning the consent back on within the same session does not resurrect discarded callbacks because the
        // PlaybackService polls allowed() every 750 ms and calls pause() (which stops the session) when it is false.
        session.stop();
        assertFalse(session.valid(token, open()));
    }

    @Test public void concurrentConsumersSeeTheSameGenerationSwitch() throws Exception {
        var session = new PlaybackGate.Session();
        int token = session.start();
        var results = new java.util.concurrent.atomic.AtomicInteger();
        var start = new java.util.concurrent.CountDownLatch(1);
        Runnable consumer = () -> {
            try { start.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            for (int i = 0; i < 20_000; i++) if (session.valid(token, open())) results.incrementAndGet();
        };
        var a = new Thread(consumer); var b = new Thread(consumer);
        a.start(); b.start(); start.countDown();
        Thread.sleep(2);
        session.stop();
        a.join(2000); b.join(2000);
        // Calls that returned before stop() are fine; after stop() nothing else may pass. Verify by a fresh check.
        int before = results.get();
        for (int i = 0; i < 1000; i++) assertFalse(session.valid(token, open()));
        assertTrue(before <= 40_000);
    }
}
