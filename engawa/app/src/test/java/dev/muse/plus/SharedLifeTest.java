package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/** Interrupt and resume with props and progress, long absences, and the co-viewing posture (simulated clock). */
public class SharedLifeTest {
    static final long MIN = 60000L, HOUR = 60 * MIN;

    private static LifeEngine.Context context(String activity) {
        return new LifeEngine.Context(14, .4f, .7f, .6f, .5f, activity, true, true, true, 60);
    }

    /** Reading starts at 12 s; returns the engine 4 s into the book. */
    private static LifeEngine reading() {
        var e = new LifeEngine(CharacterProfile.ITAKO);
        e.tick(0, context("読書"));
        e.tick(12000, context("読書"));
        e.tick(16000, context("読書"));
        assertEquals(LifeEngine.Action.READ, e.action());
        return e;
    }

    @Test public void theBookStaysInHandWhileWatchingAndReadingContinuesFromTheSamePage() {
        var e = reading();
        assertEquals("book", e.prop());
        e.interrupt(16000);
        e.tick(20000, context("動画"));
        assertEquals(LifeEngine.Action.WATCH, e.action());
        assertEquals("book", e.prop());
        assertEquals(LifeEngine.Action.READ, e.interrupted());
        assertEquals(4000f / 18000f, e.progress(), .001);
        e.tick(30 * MIN, context("動画"));
        assertEquals("held for a whole video", LifeEngine.Action.WATCH, e.action());
        e.tick(30 * MIN + 400, context("読書"));
        assertEquals(LifeEngine.Action.READ, e.action());
        assertEquals(4000, e.elapsedInAction());
    }

    @Test public void aBookmarkSurvivesALongAbsenceButColdTeaIsNotPickedUp() {
        var e = reading();
        e.interrupt(16000);
        e.tick(17000, context("動画"));
        String saved = e.snapshot(1_000_000);
        var later = new LifeEngine(CharacterProfile.ITAKO);
        later.restore(saved, 1_000_000 + 3 * HOUR, 0);
        assertEquals(LifeEngine.Action.IDLE, later.action());
        assertEquals("book", later.prop());
        later.tick(0, context("自動"));
        later.tick(12400, context("自動"));
        assertEquals(LifeEngine.Action.READ, later.action());
        assertEquals("same page", 4000, later.elapsedInAction(), 400);

        var tooLate = new LifeEngine(CharacterProfile.ITAKO);
        tooLate.restore(saved, 1_000_000 + 13 * HOUR, 0);
        assertNull(tooLate.interrupted());

        var tea = new LifeEngine(CharacterProfile.ITAKO);
        tea.restore("1000," + "WATCH,2000,IDLE,TEA,3000,0", 1000 + 40 * MIN, 0);
        assertNull("tea left 40 minutes has gone cold", tea.interrupted());
        assertEquals("", tea.prop());
        var warm = new LifeEngine(CharacterProfile.ITAKO);
        warm.restore("1000," + "WATCH,2000,IDLE,TEA,3000,0", 1000 + 5 * MIN, 0);
        assertEquals("cup", warm.prop());
    }

    @Test public void coViewingTurnsToTheScreenTheUserAndBack() {
        var p = new ViewingPosture();
        long t = 0;
        p.tick(t, new ViewingPosture.Input(true, false, -1));
        assertEquals("not before it settles", ViewingPosture.Facing.FRONT, p.facing());
        for (t = 0; t <= 3000; t += 160) p.tick(t, new ViewingPosture.Input(true, false, -1));
        assertEquals(ViewingPosture.Facing.SCREEN, p.facing());
        assertEquals(-ViewingPosture.SCREEN_ANGLE, p.angle(), .1);
        assertTrue("face stays visible", Math.abs(p.angle()) <= 26);
        p.attend(t);
        p.tick(t += 400, new ViewingPosture.Input(true, false, -1));
        assertTrue("leans in on a scene change", p.angle() < -ViewingPosture.SCREEN_ANGLE);
        for (long end = t + 2000; t < end; t += 160) p.tick(t, new ViewingPosture.Input(true, true, -1));
        assertEquals(ViewingPosture.Facing.USER, p.facing());
        assertEquals(0, p.angle(), .5);
        p.tick(t += 160, new ViewingPosture.Input(true, false, -1));
        assertEquals("holds a moment after speaking", ViewingPosture.Facing.USER, p.facing());
        p.tick(t += ViewingPosture.HOLD_AFTER_TALK, new ViewingPosture.Input(true, false, -1));
        assertEquals(ViewingPosture.Facing.SCREEN, p.facing());
        assertEquals("鑑賞再開", p.reason());
    }

    @Test public void anAppSwitchDoesNotSnapThePoseAndLeavingEndsCoViewing() {
        var p = new ViewingPosture();
        long t;
        for (t = 0; t <= 2000; t += 160) p.tick(t, new ViewingPosture.Input(true, false, 1));
        assertEquals(ViewingPosture.SCREEN_ANGLE, p.angle(), .1);
        p.tick(t += 1000, new ViewingPosture.Input(false, false, 1));
        assertEquals("switching apps keeps watching briefly", ViewingPosture.Facing.SCREEN, p.facing());
        p.tick(t += 500, new ViewingPosture.Input(true, false, 1));
        assertEquals(ViewingPosture.Facing.SCREEN, p.facing());
        for (long end = t + 5000; t < end; t += 160) p.tick(t, new ViewingPosture.Input(false, false, 1));
        assertEquals(ViewingPosture.Facing.FRONT, p.facing());
        assertEquals(0, p.angle(), .1);
    }
}
