package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** The story memory ↔ v3 engine link: what a frame adds to the tick, and think replies verified by the device. */
public class NarrativeLinkTest {
    static final long T0 = NarrativeScenarioTest.T0, MIN = 60000L;

    private static NarrativeMemory watching(String work, String screen, long wall) {
        var m = new NarrativeMemory(new NarrativeScenarioTest.MapStore());
        m.bind(NarrativeMemory.ref(work), "player", "動画", screen, wall);
        return m;
    }

    @Test public void aThinkReplysPredictionIsValidatedAndBecomesTheNextQuestion() {
        String screen = "カイがアキラに封筒を渡した。中身は札束 05:00 / 24:00";
        var m = watching("灯台守の娘 第1話", screen, T0);
        var link = new NarrativeLink();
        link.frame(m, "player", screen, "", T0);
        String raw = "{\"text\":\"アキラ、受け取ってしまうのかしら\",\"predict\":{\"about\":\"アキラ\",\"expect\":\"アキラがミナを裏切る\","
                + "\"basis\":\"カイがアキラに札束を渡した\",\"confidence\":65}}";
        link.modelReply(m, "player", screen, raw, false, screen, T0);
        assertEquals(1, m.predictions().all().size());
        String next = "アキラは封筒を見つめた 06:00 / 24:00";
        m.bind(NarrativeMemory.ref("灯台守の娘 第1話"), "player", "動画", next, T0 + MIN);
        var f = link.frame(m, "player", next, "", T0 + MIN);
        assertTrue(f.openQuestion(), f.openQuestion().contains("アキラがミナを裏切る"));
        assertTrue("position for the spoiler cap of recall", f.storyPos() >= 6 * 60);
        assertTrue(f.evidence().isEmpty());
        // A question in the model's text is not a prediction.
        link.modelReply(m, "player", next, "{\"predict\":{\"about\":\"アキラ\",\"expect\":\"アキラはどうするのか\",\"basis\":\"封筒\",\"confidence\":50}}", false, next, T0 + MIN);
        assertEquals(1, m.predictions().all().size());
    }

    @Test public void aSettledPredictionResolvesTheQuestionAndIsObservedEvidence() {
        String screen = "カイがアキラに封筒を渡した 05:00 / 24:00";
        var m = watching("灯台守の娘 第2話", screen, T0);
        var link = new NarrativeLink();
        link.frame(m, "player", screen, "", T0);
        m.predict("player", new Predictions.Guess("アキラ", "アキラがミナを裏切る", "カイがアキラに封筒を渡した", 70), false, screen, "", T0);
        String later = "アキラは最後までミナを裏切らなかった 20:00 / 24:00";
        m.bind(NarrativeMemory.ref("灯台守の娘 第2話"), "player", "動画", later, T0 + 10 * MIN);
        var f = link.frame(m, "player", later, "", T0 + 10 * MIN);
        assertEquals(1, f.settled().size());
        assertTrue(f.resolvedQuestion(), f.resolvedQuestion().contains("外れ") && f.resolvedQuestion().contains("アキラ"));
        var e = f.evidence().get(0);
        assertEquals("observed", e.source());
        assertEquals(-1.0, e.polarity(), 1e-9);
        assertEquals("予想:アキラ", e.topicKey());
        // The engine's tick carries all of it.
        var o = new AutonomyBridge.Observation(T0, 20, "player", "灯台守の娘", "動画", later, "", 1, List.of(), "", false, false, false, true,
                List.of("アキラ"), "").withStory(f);
        var tick = AutonomyBridge.tick(o, "s", T0 / 1000.0, 1);
        assertEquals(f.storyPos(), tick.storyPos());
        assertEquals(f.resolvedQuestion(), tick.resolvedQuestion());
        assertEquals(1, tick.evidence().size());
    }

    @Test public void theModelsCheckIsReReadOnTheScreenAndCorrected() {
        String screen = "カイがアキラに封筒を渡した 05:00 / 24:00";
        var m = watching("灯台守の娘 第2話", screen, T0);
        var link = new NarrativeLink();
        link.frame(m, "player", screen, "", T0);
        var p = m.predict("player", new Predictions.Guess("アキラ", "アキラがミナを裏切る", "カイがアキラに封筒を渡した", 70), false, screen, "", T0);
        // The frame alone cannot settle it (a pronoun hides the subject); the model claims a hit quoting the screen.
        String later = "彼は最後までミナを裏切らなかった 20:00 / 24:00";
        m.bind(NarrativeMemory.ref("灯台守の娘 第2話"), "player", "動画", later, T0 + 10 * MIN);
        link.frame(m, "player", later, "", T0 + 10 * MIN);
        assertEquals(Predictions.Status.OPEN, p.status);
        String raw = "{\"check\":[{\"id\":" + p.id + ",\"result\":\"hit\",\"evidence\":\"彼は最後までミナを裏切らなかった\"}]}";
        link.modelReply(m, "player", later, raw, false, later, T0 + 10 * MIN);
        assertEquals("a quote without the person does not count", Predictions.Status.OPEN, p.status);
        String raw2 = "{\"check\":[{\"id\":" + p.id + ",\"result\":\"hit\",\"evidence\":\"ミナを裏切った\"}]}";
        link.modelReply(m, "player", later, raw2, false, later, T0 + 10 * MIN);
        assertEquals("a quote that is not on screen does not count", Predictions.Status.OPEN, p.status);
    }

    @Test public void thePromptBlockCarriesTheInstructionsAndOpenPredictions() {
        String screen = "カイがアキラに封筒を渡した 05:00 / 24:00";
        var m = watching("灯台守の娘 第2話", screen, T0);
        new NarrativeLink().frame(m, "player", screen, "", T0);
        m.predict("player", new Predictions.Guess("アキラ", "アキラがミナを裏切る", "カイがアキラに封筒を渡した", 70), false, screen, "", T0);
        String note = NarrativeLink.prompt(m, "player");
        assertTrue(note.contains("\"check\"") && note.contains("evidence") && note.contains("アキラがミナを裏切る"));
        assertEquals("", NarrativeLink.prompt(null, "player"));
    }

    @Test public void aRemarkAnnouncingAnUnsettledResultIsCaught() {
        String screen = "セリは港の倉庫へ向かった 10:00 / 24:00";
        var m = watching("月影の港 第2話", screen, T0);
        new NarrativeLink().frame(m, "player", screen, "", T0);
        m.predict("player", new Predictions.Guess("セリ", "セリがトウマを裏切る", "セリは港の倉庫へ向かった", 55), false, screen + " トウマ", "", T0);
        assertTrue(NarrativeLink.claimsUnsettled(m, "セリがトウマを裏切る、という予想が当たりましたわね。"));
        assertFalse("no result claimed", NarrativeLink.claimsUnsettled(m, "セリはトウマを裏切るのかしら、気になりますわ。"));
        assertFalse(NarrativeLink.claimsUnsettled(null, "当たりましたわ"));
    }
}
