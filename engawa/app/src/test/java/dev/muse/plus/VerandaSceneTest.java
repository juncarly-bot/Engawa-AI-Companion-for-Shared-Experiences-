package dev.muse.plus;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.*;

/** Verifies time-of-day/rain scene blending and presence of all 5 painted Veranda assets. */
public class VerandaSceneTest {

    @Test public void timeOfDayBlendsSmoothlyAcrossAllPhases() {
        var night = VerandaScene.computeBlend(2.0, false);
        assertEquals(VerandaScene.Phase.NIGHT, night.primary());
        assertEquals(0f, night.daylight(), 0.001f);

        var dawn = VerandaScene.computeBlend(5.75, false);
        assertEquals(VerandaScene.Phase.NIGHT, dawn.primary());
        assertEquals(VerandaScene.Phase.MORNING, dawn.secondary());
        assertTrue(dawn.secondaryAlpha() > 0.4f && dawn.secondaryAlpha() < 0.6f);

        var morning = VerandaScene.computeBlend(7.5, false);
        assertEquals(VerandaScene.Phase.MORNING, morning.primary());
        assertEquals(0f, morning.secondaryAlpha(), 0.001f);

        var midday = VerandaScene.computeBlend(13.0, false);
        assertEquals(VerandaScene.Phase.DAY, midday.primary());
        assertEquals(1f, midday.daylight(), 0.001f);

        var evening = VerandaScene.computeBlend(18.0, false);
        assertEquals(VerandaScene.Phase.EVENING, evening.primary());
        assertTrue(evening.daylight() > 0.5f && evening.daylight() < 0.8f);

        var rain = VerandaScene.computeBlend(14.0, true);
        assertEquals(VerandaScene.Phase.RAIN, rain.primary());
        assertTrue(rain.rain());
    }

    @Test public void paintedVerandaAssetsExistAndAreNonEmpty() throws Exception {
        Path base = Path.of("src/main/assets");
        if (!Files.isDirectory(base)) base = Path.of("app/src/main/assets");
        for (VerandaScene.Phase phase : VerandaScene.Phase.values()) {
            Path file = base.resolve(phase.assetPath);
            assertTrue("Missing veranda asset: " + file, Files.isRegularFile(file));
            assertTrue("Empty veranda asset: " + file, Files.size(file) > 20_000);
        }
    }

    @Test public void mascotMotionClampsStayWithinSafeBounds() {
        assertEquals(WebpMascot.MAX_DX, WebpMascot.clamp(99f, -WebpMascot.MAX_DX, WebpMascot.MAX_DX), 0.001f);
        assertEquals(WebpMascot.MIN_DY, WebpMascot.clamp(-120f, WebpMascot.MIN_DY, WebpMascot.MAX_DY), 0.001f);
        assertEquals(WebpMascot.MAX_ANGLE, WebpMascot.clamp(26f, -WebpMascot.MAX_ANGLE, WebpMascot.MAX_ANGLE), 0.001f);
    }
}
