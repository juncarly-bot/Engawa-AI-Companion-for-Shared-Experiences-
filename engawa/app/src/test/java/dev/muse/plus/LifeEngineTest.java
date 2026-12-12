package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

public class LifeEngineTest {
    private final LifeEngine.Context daytime = new LifeEngine.Context(14, .25f, .1f, .3f, .25f,
            "自動", true, true, true, 45);

    @Test public void teaCanBeInterruptedAndResumedWithRemainingTime() {
        var life = new LifeEngine(CharacterProfile.ITAKO);
        life.tick(1000, daytime);
        life.tick(13000, daytime);
        assertEquals(LifeEngine.Action.TEA, life.action());
        assertEquals(LifeEngine.Phase.START, life.phase());
        life.tick(14000, daytime);
        assertEquals(LifeEngine.Phase.CONTINUE, life.phase());
        life.interrupt(15000);
        assertEquals(LifeEngine.Action.WATCH, life.action());
        life.tick(20000, daytime);
        assertEquals(LifeEngine.Action.TEA, life.action());
        assertEquals(2000, life.elapsedInAction());
        life.tick(24500, daytime);
        assertEquals(LifeEngine.Phase.END, life.phase());
        life.tick(25500, daytime);
        assertEquals(LifeEngine.Action.IDLE, life.action());
    }

    @Test public void activeVideoKeepsRoutineQuiet() {
        var life = new LifeEngine(CharacterProfile.ITAKO);
        var video = new LifeEngine.Context(13, .5f, .5f, .5f, .25f, "動画", true, true, true, 100);
        life.tick(1000, video);
        life.tick(13000, video);
        assertEquals(LifeEngine.Action.IDLE, life.action());
    }
}
