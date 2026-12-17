package dev.muse.plus;

import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 5: the perception state Astra reads is documented in ASTRA_INTERFACE.md and the feed stays bounded. */
public class AstraPerceptionInterfaceTest {
    static String doc() throws Exception {
        Path dir = java.nio.file.Paths.get("").toAbsolutePath();
        for (int i = 0; i < 8 && dir != null; i++, dir = dir.getParent()) {
            for (Path p : new Path[]{dir.resolve("ASTRA_INTERFACE.md"), dir.resolve("engawa/ASTRA_INTERFACE.md")})
                if (Files.isRegularFile(p)) return new String(Files.readAllBytes(p), java.nio.charset.StandardCharsets.UTF_8);
        }
        throw new AssertionError("ASTRA_INTERFACE.md not found");
    }

    @Test public void perceptionCallsAndFieldsAreDocumented() throws Exception {
        String doc = doc();
        for (var m : CompanionData.class.getDeclaredMethods()) {
            int mod = m.getModifiers();
            if (!Modifier.isStatic(mod) || Modifier.isPrivate(mod) || m.isSynthetic()) continue;
            assertTrue("method " + m.getName() + " missing from ASTRA_INTERFACE.md", doc.contains(m.getName()));
        }
        for (var f : PerceptionFeed.View.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) continue;
            assertTrue("View." + f.getName(), doc.contains(f.getName()));
        }
        for (var f : PerceptionFeed.Event.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) continue;
            assertTrue("Event." + f.getName(), doc.contains(f.getName()));
        }
        for (String label : new String[]{"観測中", "音声のみ", "画面のみ", "保留", "停止", "通常観察", "重要場面", "静止", "減速",
                "発話中", "思考中", "沈黙", "curious_lean"})
            assertTrue(label, doc.contains(label));
    }

    @Test public void idleViewIsSafeAndFeedRingIsBoundedAndOrdered() {
        PerceptionFeed.clear();
        assertEquals(PerceptionFeed.View.IDLE, PerceptionFeed.latest());
        assertEquals("停止", PerceptionFeed.latest().recognition());
        assertEquals("通常観察", PerceptionFeed.latest().observationMode());
        assertEquals("", PerceptionFeed.latest().apiState());
        long first = PerceptionFeed.publish(100, "packet", "victory_or_clear").seq();
        for (int i = 0; i < 100; i++) PerceptionFeed.publish(200 + i, "decision", "SILENCE idle");
        assertEquals(101, PerceptionFeed.sequence());
        assertEquals(PerceptionFeed.MAX_EVENTS, PerceptionFeed.since(0).size());
        var newer = PerceptionFeed.since(first + 90);
        assertEquals(10, newer.size());
        assertEquals("decision", newer.get(0).type());
        assertTrue(newer.get(0).seq() > first + 90);
        PerceptionFeed.update(new PerceptionFeed.View("観測中", "重要場面", "happy", .7, .3, "curious_lean", "待機", "待機",
                "沈黙", "API 0/40", "共同体験を記録", false, "victory_or_clear", .8, 1, PerceptionFeed.sequence()));
        assertEquals("重要場面", PerceptionFeed.latest().observationMode());
        PerceptionFeed.clear();
        assertEquals(0, PerceptionFeed.sequence());
    }
}
