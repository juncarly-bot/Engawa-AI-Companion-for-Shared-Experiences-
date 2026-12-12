package dev.muse.plus;

import static org.junit.Assert.*;
import org.junit.Test;

public class MiruAttentionSignalsTest {
    @Test public void matchesUpstreamSalienceAndCoalescesByApp() {
        assertEquals(MiruAttentionSignals.Salience.DROP, MiruAttentionSignals.screenshotSalience(1));
        assertEquals(MiruAttentionSignals.Salience.WEAK, MiruAttentionSignals.screenshotSalience(2));
        assertEquals(MiruAttentionSignals.Salience.NORMAL, MiruAttentionSignals.screenshotSalience(3));
        assertEquals(MiruAttentionSignals.Salience.STRONG, MiruAttentionSignals.screenshotSalience(4));
        var signals = new MiruAttentionSignals();
        assertFalse(signals.record(1000, "app.a", "hash", 1));
        assertTrue(signals.record(1000, "app.a", "hash", 3));
        assertTrue(signals.record(2000, "app.a", "hash", 4));
        assertEquals(1, signals.size());
        assertTrue(signals.summary().contains("繰り返し 1件"));
        signals.record(3000, "app.b", "hash", 3);
        assertEquals(2, signals.size());
        signals.clear();
        assertEquals(0, signals.size());
    }
    @Test public void boundedAndOldSignalsExpire() {
        var signals = new MiruAttentionSignals();
        for (int i = 0; i < 200; i++) signals.record(i + 1, "app", "hash" + i, 3);
        assertEquals(160, signals.size());
        signals.record(3601000, "app", "new", 3);
        assertEquals(1, signals.size());
    }
}
