package dev.muse.plus;

import java.util.HashSet;
import org.junit.Test;
import static org.junit.Assert.*;

public class LifeContinuityTest {
    private LifeEngine.Context context(String activity, int hour) {
        return new LifeEngine.Context(hour, .4f, .7f, .6f, .5f, activity, true, true, true, 60);
    }

    @Test public void silentLaughRequiresConfidence() {
        assertEquals("funny", Rules.silentEmotion("react", 95, "funny"));
        assertEquals("", Rules.silentEmotion("react", 20, "funny"));
    }

    @Test public void offlineHour() {
        for (String mode : new String[]{"読書", "ゲーム", "動画", "自動"}) {
            var engine = new LifeEngine(CharacterProfile.ITAKO);
            var stages = new HashSet<String>();
            for (long t = 0; t < 3600000; t += 400) {
                engine.tick(t, context(mode, 12));
                stages.add(engine.stage());
            }
            if (mode.equals("動画") || mode.equals("ゲーム")) assertEquals(1, stages.size());
            else assertTrue(stages.toString(), stages.contains("page") && stages.contains("idle"));
        }
    }

    @Test public void bookmarkAndResumeAfterViewing() {
        var engine = new LifeEngine(CharacterProfile.ITAKO);
        engine.tick(0, context("読書", 14));
        engine.tick(12000, context("読書", 14));
        engine.tick(15000, context("動画", 14));
        assertEquals("bookmark", engine.stage());
        engine.tick(45000, context("動画", 14));
        assertEquals("watch", engine.stage());
        var reloaded = new LifeEngine(CharacterProfile.ITAKO);
        reloaded.restore(engine.snapshot(80000), 90000, 100);
        reloaded.tick(100, context("動画", 14));
        assertEquals("watch", reloaded.stage());
        reloaded.tick(600, context("読書", 14));
        assertEquals(3000, reloaded.elapsedInAction());
        engine.tick(46000, context("読書", 14));
        assertEquals("read", engine.stage());
        assertEquals(3000, engine.elapsedInAction());
        var restarted = new LifeEngine(CharacterProfile.ITAKO);
        restarted.restore(engine.snapshot(90000), 93000, 100);
        assertEquals("page", restarted.stage());
    }

    @Test public void nightSleepAndWake() {
        var life = new LifeEngine(CharacterProfile.ITAKO);
        life.tick(0, context("自動", 2));
        life.tick(12000, context("自動", 2));
        assertEquals("doze", life.stage());
        life.pause(13000);
        life.tick(73000, context("自動", 2));
        assertEquals("doze", life.stage());
        life.wake(74000);
        assertEquals("wake", life.stage());
        life.tick(77000, context("自動", 2));
        assertEquals("idle", life.stage());
    }
}
