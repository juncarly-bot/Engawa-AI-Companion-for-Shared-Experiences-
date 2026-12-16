package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Without a usable model the companion still reacts on the device, and never waits for a call that cannot happen. */
public class DeviceOnlyPolicyTest {
    @Test public void consultBecomesALocalExpressionOrQuiet() {
        var salient = new CompanionPolicy.Gate(true, CompanionPolicy.Action.NONE, 72, 30, List.of("重要度"));
        var local = CompanionPolicy.deviceOnly(salient);
        assertFalse(local.consult());
        assertEquals(CompanionPolicy.Action.EXPRESSION, local.local());
        assertEquals(72, local.salience());
        assertTrue(local.reasons().contains("端末内のみ（AI を呼ばない）"));

        var mild = CompanionPolicy.deviceOnly(new CompanionPolicy.Gate(true, CompanionPolicy.Action.NONE, 40, 30, List.of()));
        assertEquals(CompanionPolicy.Action.NONE, mild.local());
    }

    @Test public void localDecisionsAreKept() {
        var waiting = new CompanionPolicy.Gate(false, CompanionPolicy.Action.WAIT, 0, 30, List.of("利用者が話している"));
        assertSame(waiting, CompanionPolicy.deviceOnly(waiting));
    }
}
