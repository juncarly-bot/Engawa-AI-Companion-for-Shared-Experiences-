package dev.muse.plus;

import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.*;

/** The UI contract in ASTRA_INTERFACE.md and the code agree: every call and every field is documented. */
public class AstraInterfaceTest {
    static String doc() throws Exception {
        Path dir = java.nio.file.Paths.get("").toAbsolutePath();
        for (int i = 0; i < 8 && dir != null; i++, dir = dir.getParent()) {
            for (Path p : new Path[]{dir.resolve("ASTRA_INTERFACE.md"), dir.resolve("engawa/ASTRA_INTERFACE.md")})
                if (Files.isRegularFile(p)) return new String(Files.readAllBytes(p), java.nio.charset.StandardCharsets.UTF_8);
        }
        throw new AssertionError("ASTRA_INTERFACE.md not found");
    }

    @Test public void everyCallAndFieldIsDocumented() throws Exception {
        String doc = doc();
        StringBuilder missing = new StringBuilder();
        for (var m : CompanionData.class.getDeclaredMethods()) {
            int mod = m.getModifiers();
            if (!Modifier.isStatic(mod) || Modifier.isPrivate(mod) || m.isSynthetic()) continue;
            if (!doc.contains(m.getName())) missing.append("method ").append(m.getName()).append('\n');
        }
        for (Class<?> r : new Class<?>[]{CompanionData.DiaryDay.class, CompanionData.PredictionView.class, CompanionData.DaySummary.class,
                LifeHost.LifeView.class})
            for (var f : r.getDeclaredFields())
                if (!Modifier.isStatic(f.getModifiers()) && !f.isSynthetic() && !doc.contains(f.getName()))
                    missing.append(r.getSimpleName()).append('.').append(f.getName()).append('\n');
        assertEquals("not in ASTRA_INTERFACE.md:\n" + missing, "", missing.toString());
    }

    @Test public void documentedStatusesAndFacingsAreTheOnesProduced() throws Exception {
        String doc = doc();
        for (var s : Predictions.Status.values()) assertTrue(s.name(), doc.contains(s.name().toLowerCase(java.util.Locale.ROOT)));
        for (var f : ViewingPosture.Facing.values()) assertTrue(f.name(), doc.contains(f.name().toLowerCase(java.util.Locale.ROOT)));
        for (var a : LifeEngine.Action.values()) assertTrue(a.name(), doc.contains(a.name().toLowerCase(java.util.Locale.ROOT)));
    }
}
