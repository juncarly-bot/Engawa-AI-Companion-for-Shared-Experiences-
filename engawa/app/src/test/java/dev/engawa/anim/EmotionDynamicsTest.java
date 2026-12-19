package dev.engawa.anim;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase C regression tests: 20 temporal emotion scenarios, six-phase envelope, numeric OCC interface, residue. */
public class EmotionDynamicsTest {
    private static final List<String> REQUIRED_IDS = List.of(
            "joy_small", "joy_big", "comeback_victory", "unexpected_defeat", "anger", "disappointment",
            "surprise", "tension", "relief", "moved", "confusion", "curiosity", "shyness", "suspicion",
            "joke_idea", "mischievous_smile", "exasperated", "prediction_miss", "focus", "quiet_empathy");

    @Test public void twentyScenariosExistWithValidStylesAndFiniteTiming() {
        assertEquals(20, EmotionDynamics.specs().size());
        for (String id : REQUIRED_IDS) {
            EmotionDynamics.Spec s = EmotionDynamics.spec(id);
            assertNotNull("missing emotion scenario " + id, s);
            assertNotNull(s.label());
            assertFalse(s.label().isBlank());
            assertTrue("style must be one of 27: " + s.style(), CharacterRigState.STYLES.containsKey(s.style()));
            assertTrue("stylePower " + id, s.stylePower() > 0 && s.stylePower() <= 1.2);
            assertTrue("attack " + id, s.attack() > 0 && s.attack() <= 2.0);
            assertTrue("peak " + id, s.peak() > 0 && s.peak() <= 2.0);
            assertTrue("sustain " + id, s.sustain() >= 0.2 && s.sustain() <= 6.0);
            assertTrue("release " + id, s.release() > 0 && s.release() <= 4.0);
            assertTrue("afterglow " + id, s.afterglow() > 0 && s.afterglow() <= 4.0);
            assertTrue("afterglowLevel " + id, s.afterglowLevel() > 0.05 && s.afterglowLevel() < 0.8);
            assertTrue("valence " + id, s.valence() >= -1 && s.valence() <= 1);
            assertTrue("arousal " + id, s.arousal() >= 0 && s.arousal() <= 1);
            for (double v : new double[]{s.posture().sway(), s.posture().bob(), s.posture().tilt(), s.posture().turn(),
                    s.posture().nod(), s.posture().ear(), s.posture().gazeX(), s.posture().gazeY(),
                    s.posture().browLift(), s.posture().browAngle()}) {
                assertTrue("posture finite " + id, Double.isFinite(v) && Math.abs(v) <= 8);
            }
            assertTrue("total duration " + id, s.totalDuration() > 1.0 && s.totalDuration() < 12.0);
        }
        assertEquals(20, new HashSet<>(REQUIRED_IDS).size());
    }

    @Test public void episodePassesThroughSixPhasesAndReturnsToBaseline() {
        EmotionDynamics d = new EmotionDynamics();
        EmotionDynamics.Spec s = EmotionDynamics.spec("moved");
        assertNotNull(d.trigger("moved", 10.0, 1.0, 1.0));
        assertTrue(d.isActive());
        var before = d.evaluate(9.9);
        assertEquals("baseline", before.phase());
        assertFalse(before.active());

        double a = s.attack(), p = s.peak(), su = s.sustain(), r = s.release(), ag = s.afterglow();
        var onset = d.evaluate(10.0 + a * 0.5 + 0.02);
        assertEquals("onset", onset.phase());
        assertTrue("onset rising", onset.weight() > 0 && onset.weight() <= 1.0);
        assertTrue(onset.active());
        assertFalse(onset.done());

        var peak = d.evaluate(10.0 + a + p * 0.5);
        assertEquals("peak", peak.phase());
        assertEquals(1.0, peak.weight(), 1e-9);
        assertEquals(s.style(), peak.style());
        assertEquals(s.id(), peak.specId());
        assertTrue(peak.effectivePower() > 0.5);

        var sustain = d.evaluate(10.0 + a + p + su * 0.5);
        assertEquals("sustain", sustain.phase());
        assertTrue("sustain between 0.82 and 1: " + sustain.weight(), sustain.weight() >= 0.82 - 1e-9 && sustain.weight() <= 1.0);

        var release = d.evaluate(10.0 + a + p + su + r * 0.5);
        assertEquals("release", release.phase());
        assertTrue("release decays", release.weight() < 0.82 && release.weight() > s.afterglowLevel());
        assertTrue(release.afterglow() > 0);

        var afterglow = d.evaluate(10.0 + a + p + su + r + ag * 0.4);
        assertEquals("afterglow", afterglow.phase());
        assertTrue("afterglow residual positive", afterglow.weight() > 0 && afterglow.weight() < s.afterglowLevel() + 1e-9);
        assertTrue(afterglow.afterglow() > 0 && afterglow.afterglow() <= 1);

        var done = d.evaluate(10.0 + s.totalDuration() + 0.01);
        assertEquals("baseline", done.phase());
        assertTrue(done.done());
        assertFalse(done.active());
        assertFalse(d.isActive());
    }

    @Test public void intensityAndDurationScalesModifyEnvelopeAndClampInvalidInputs() {
        EmotionDynamics d = new EmotionDynamics();
        EmotionDynamics.Spec s = EmotionDynamics.spec("joy_big");
        d.trigger("joy_big", 0, 0.5, 2.0);
        double peakTime = s.attack() * 2.0 + s.peak() * 2.0 * 0.5;
        var half = d.evaluate(peakTime);
        assertEquals("peak", half.phase());
        assertEquals(s.stylePower() * 0.5, half.effectivePower(), 1e-6);
        assertEquals(s.totalDuration() * 2.0, half.totalDuration(), 1e-6);
        assertEquals(0.5, half.intensity(), 1e-6);

        d.trigger("joy_big", 0, 1.5, 1.0);
        var full = d.evaluate(s.attack() + s.peak() * 0.5);
        assertEquals(s.stylePower() * 1.5, full.effectivePower(), 1e-6);
        assertTrue(full.effectivePower() > half.effectivePower());

        // NaN / infinite / extreme inputs are sanitized and never break the envelope
        d.trigger("joy_big", 0, Double.NaN, Double.POSITIVE_INFINITY);
        var out = d.evaluate(s.attack() + s.peak() * 0.5);
        assertEquals("peak", out.phase());
        assertTrue(Double.isFinite(out.effectivePower()) && out.effectivePower() > 0);
        assertTrue(Double.isFinite(out.totalDuration()) && out.totalDuration() > 0);
        assertNull("unknown spec leaves the current episode untouched", d.trigger("unknown_spec", 0, 1, 1));
        assertTrue(d.isActive());
        d.clear();
        assertFalse(d.isActive());
        var baseline = d.evaluate(0);
        assertEquals("baseline", baseline.phase());
        assertEquals("idle", baseline.style());
    }

    @Test public void numericOccInterfaceMapsDeterministicallyToAuthoredScenarios() {
        assertEquals("moved", occ(1.0, -0.5, 0.5, 0.1, true, false, false, false));
        assertEquals("comeback_victory", occ(0.9, 0.7, 0.8, 0.1, true, false, false, false));
        assertEquals("surprise", occ(0.8, 0.0, 0.8, 0.2, false, false, false, true));
        assertEquals("prediction_miss", occ(0.7, -0.2, 0.5, 0.2, false, false, true, false));
        assertEquals("joy_big", occ(0.7, 0.5, 0.5, 0.1, false, true, false, false));
        assertEquals("relief", occ(0.5, 0.0, 0.3, 0.1, false, true, false, false));
        assertEquals("anger", occ(0.8, -0.7, 0.7, 0.1, false, false, false, false));
        assertEquals("disappointment", occ(0.4, -0.4, 0.3, 0.2, false, false, false, false));
        assertEquals("unexpected_defeat", occ(0.8, -0.6, 0.4, 0.2, false, false, false, false));
        assertEquals("surprise", occ(0.8, 0.0, 0.8, 0.7, false, false, false, false));
        assertEquals("confusion", occ(0.4, 0.0, 0.3, 0.55, false, false, false, false));
        assertEquals("joy_big", occ(0.8, 0.6, 0.75, 0.1, false, false, false, false));
        assertEquals("joy_small", occ(0.5, 0.3, 0.3, 0.1, false, false, false, false));
        assertEquals("focus", occ(0.2, 0.0, 0.2, 0.1, false, false, false, false));
        assertEquals("curiosity", occ(0.5, 0.1, 0.5, 0.2, false, false, false, false));
        // NaN / out-of-range numbers fail closed through finite clamping, still producing a valid spec
        EmotionDynamics d = new EmotionDynamics();
        var spec = d.triggerFromOcc(Double.NaN, Double.POSITIVE_INFINITY, -9, Double.NaN, false, false, false, false, 0);
        assertNotNull(spec);
        assertTrue(EmotionDynamics.known(spec.id()));
        assertTrue(d.isActive());
    }

    private static String occ(double intensity, double valence, double arousal, double gap, boolean payoff,
                              boolean hit, boolean miss, boolean correction) {
        EmotionDynamics d = new EmotionDynamics();
        var spec = d.triggerFromOcc(intensity, valence, arousal, gap, payoff, hit, miss, correction, 100.0);
        assertNotNull(spec);
        assertTrue("valid spec", EmotionDynamics.known(spec.id()));
        assertTrue(d.isActive());
        return spec.id();
    }

    @Test public void residuesDecayAndModulateReactionAmplitudeForSameAction() {
        EmotionDynamics d = new EmotionDynamics();
        d.trigger("moved", 0, 1.0, 1.0);
        assertTrue("negative residue after moved: " + d.negativeResidue(), d.negativeResidue() > 0.4);
        double laughAfterMoved = d.reactionScale("laugh_shoulder", "laugh");
        double startledAfterMoved = d.reactionScale("startled", "surprise");
        assertTrue("laugh dampened by moved afterglow: " + laughAfterMoved, laughAfterMoved < 0.95);
        assertTrue("startled slightly dampened by negative residue: " + startledAfterMoved, startledAfterMoved < 1.0);
        assertTrue(laughAfterMoved >= 0.65 && startledAfterMoved <= 1.25);

        EmotionDynamics d2 = new EmotionDynamics();
        d2.trigger("joy_big", 0, 1.0, 1.0);
        assertTrue("positive residue", d2.positiveResidue() > 0.4);
        assertTrue("win amplified by positive residue: " + d2.reactionScale("win", "excited"), d2.reactionScale("win", "excited") > 1.05);

        // after 30 seconds residues are almost gone; the same action returns near baseline scale
        d.clear();
        for (int i = 0; i < 300; i++) d.step(0.1);
        assertTrue("negative residue decayed: " + d.negativeResidue(), d.negativeResidue() < 0.05);
        double laughLater = d.reactionScale("laugh_shoulder", "laugh");
        assertEquals(1.0, laughLater, 0.05);
        assertTrue(laughLater > laughAfterMoved);
    }

    @Test public void allTwentyScenariosRunToBaselineAndReplacementStaysBounded() {
        EmotionDynamics d = new EmotionDynamics();
        for (EmotionDynamics.Spec s : EmotionDynamics.specs().values()) {
            assertNotNull(d.trigger(s.id(), 0, 0.9, 1.0));
            var mid = d.evaluate(s.totalDuration() * 0.5);
            assertTrue("mid active " + s.id(), mid.active());
            assertTrue("mid finite " + s.id(), Double.isFinite(mid.effectivePower()));
            assertTrue(mid.phase() != null && !mid.phase().equals("baseline"));
            var end = d.evaluate(s.totalDuration() * 1.0001 + 0.01);
            assertEquals("baseline at end " + s.id(), "baseline", end.phase());
            assertFalse("inactive after end " + s.id(), d.isActive());
        }
        d.trigger("comeback_victory", 0, 1.5, 1.0);
        d.step(0.5);
        d.trigger("anger", 0.5, 1.5, 1.0);
        d.step(0.5);
        d.trigger("focus", 1.0, 1.5, 1.0);
        assertTrue(d.positiveResidue() <= 1.0 && d.negativeResidue() <= 1.0 && d.calmResidue() <= 1.0);
        assertEquals("focus", d.activeSpec().id());
        d.clear();
        assertFalse(d.isActive());
        assertEquals("baseline", d.evaluate(2.0).phase());
    }
}
