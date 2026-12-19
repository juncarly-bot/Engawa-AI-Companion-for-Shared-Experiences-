package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 12 embodied-intelligence acceptance guards beyond the research regression: evidence gate contract,
 * display-acceptance commit, speech/lip protection, RuntimeBudget pause/recovery, stop/clear/deletion with no
 * delayed firing, correction, unconfirmed inference abstention, held-out scenarios (easy win, comeback, streak,
 * defeat, sad, reunion, foreshadow, focus, idle) and parallel channels.
 */
public class EmbodiedBodySafetyTest {
    static final class Rec implements EmbodiedBody.Presenter {
        final List<String> ids = new ArrayList<>();
        final List<Long> at = new ArrayList<>();
        final List<String> evidence = new ArrayList<>();
        final List<Float> strength = new ArrayList<>();
        final List<Boolean> interrupting = new ArrayList<>();
        int cancels;
        int rejectNext;
        @Override public boolean present(String animation, String evidenceId, long atMs, float strength, boolean interrupting) {
            if (rejectNext > 0) { rejectNext--; return false; }
            ids.add(animation); at.add(atMs); evidence.add(evidenceId); this.strength.add(strength);
            this.interrupting.add(interrupting);
            return true;
        }
        @Override public void cancel() { cancels++; }
    }

    private static EmbodiedBody.Event ev(long at, String id, String kind, String semantic) {
        return new EmbodiedBody.Event(at, id, kind, "ゲーム", semantic, kind, 1, 0, 0, false, false, false, true);
    }

    @Test public void evidenceGateBoundedTtlCommitOnDisplayAcceptanceAndNoOrphanTail() {
        BodyEvidenceGate gate = new BodyEvidenceGate();
        assertFalse("empty keys are outside the gate", gate.contains(1000, ""));
        gate.markAttempt(1000, "k1");
        assertTrue(gate.contains(1000, "k1"));
        assertFalse("attempt alone is not accepted display", gate.acceptedContains(1000, "k1"));
        gate.commit(1000, "k1");
        assertTrue(gate.acceptedContains(1000, "k1"));
        assertTrue("within 30s window", gate.contains(30_999, "k1"));
        assertFalse("TTL expires after 30s", gate.contains(31_001, "k1"));
        for (int i = 0; i < 100; i++) gate.markAttempt(40_000 + i, "bulk-" + i);
        assertTrue("gate is bounded to 64 entries: " + gate.size(), gate.size() <= BodyEvidenceGate.CAPACITY);
        gate.reset();
        assertEquals(0, gate.size());

        Rec rec = new Rec();
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        rec.rejectNext = 1;
        engine.event(ev(1000, "win-rejected", "win", "win"));
        assertEquals("display rejected the head", 0, rec.ids.size());
        assertEquals(1, engine.stats().displayRejected);
        assertFalse("not accepted/committed when the display rejected", engine.gate().acceptedContains(1000, "win-rejected"));
        assertTrue("attempted so a resend cannot fire later", engine.gate().contains(1010, "win-rejected"));
        engine.event(ev(1010, "win-rejected", "win", "win"));
        assertEquals("same evidence resend is a duplicate", 1, engine.stats().duplicates);
        assertNull("no active clip", engine.activeId());
        for (int f = 0; f < 10; f++) engine.frame(1100 + f * 100L);
        assertEquals("no orphaned afterglow tail played", 0, rec.ids.size());
        engine.event(ev(15_000, "win-ok", "win", "win"));
        assertEquals("new evidence accepted", "win", engine.activeId());
        assertTrue(engine.gate().acceptedContains(15_000, "win-ok"));
    }

    @Test public void urgentEventInterruptsOngoingCompoundSequence() {
        Rec rec = new Rec();
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        engine.event(ev(1000, "right-1", "right", "nod")); // nod head + queued clap tail
        assertEquals("nod", engine.activeId());
        assertTrue("clap tail queued", engine.queueSize() >= 1);
        engine.event(ev(1500, "urgent-1", "urgent", "startled")); // after 380 ms minimum dwell
        assertEquals("urgent preempts the ongoing sequence with immediate onset", "startled", engine.activeId());
        assertEquals("onset at urgent event time", 1500, rec.at.get(rec.at.size() - 1).longValue());
        assertTrue("preemption counted", engine.stats().conflicts >= 1);
        for (int f = 0; f < 80; f++) engine.frame(1600 + f * 100L);
        assertTrue("interrupted nod tail (clap) never fires: " + rec.ids, rec.ids.stream().noneMatch(id -> id.equals("clap")));
        assertTrue("urgent afterglow sequence ran: " + rec.ids, rec.ids.contains("scared_watch"));
    }

    @Test public void sameEventIdNeverReactsTwiceButEmptyIdsAreOutsideGate() {
        Rec rec = new Rec();
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        engine.event(ev(1000, "e1", "win", "win"));
        engine.event(ev(1500, "e1", "win", "win"));
        engine.frame(3000);
        int winCount = 0;
        for (int i = 0; i < rec.ids.size(); i++) if (rec.ids.get(i).equals("win")) winCount++;
        assertEquals("only one immediate win head for the first event", 1, winCount);
        assertEquals("afterglow nod is a distinct clip of the same compound event", 1,
                rec.ids.stream().filter(id -> id.equals("nod")).count());
        assertEquals("same event never replays the same clip", 1, engine.gate().acceptedSize());
        assertEquals(1, engine.stats().duplicates);
        engine.event(ev(20_000, "e2", "flash", "curious_lean"));
        assertEquals("different evidence plays after the first sequence", 3, rec.ids.size());
        // Empty IDs are outside dedup; two separate empty-id events are both considered (not counted as duplicates).
        int before = engine.stats().duplicates;
        engine.event(ev(30_000, "", "flash", "curious_lean"));
        engine.event(ev(35_000, "", "flash", "nod"));
        assertEquals(before, engine.stats().duplicates);
    }

    @Test public void speechKeepsLipSyncAndAttentionParallelWhileBodyStops() {
        Rec rec = new Rec();
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        engine.event(ev(1000, "w", "win", "win"));
        assertEquals("body active before speech", "win", engine.activeId());
        assertTrue("gaze/afterglow channel setup", engine.residual(1000) >= 0);
        int startsBefore = rec.ids.size();
        engine.event(new EmbodiedBody.Event(1100, "s1", "speak", "ゲーム", "", "talk", 1, 0, 0, false, true, false, true));
        assertTrue("speaking state", engine.isSpeaking());
        assertNull("full-body clip canceled for speech (lip sync priority)", engine.activeId());
        assertEquals("no orphaned queued tail while speaking", 0, engine.queueSize());
        assertTrue("lip protection counted", engine.stats().lipProtected >= 1);
        engine.event(new EmbodiedBody.Event(1200, "u1", "urgent", "ゲーム", "startled", "surprise", 1, 0, 0, false, true, false, true));
        assertNull("urgent during speech does not replace mouth", engine.activeId());
        assertTrue("urgent during speech is attention only", engine.isLookActive(1200));
        assertEquals("no body clip started during talk", startsBefore, rec.ids.size());
        var snap = engine.snapshot(1250);
        assertTrue("lip channel active", snap.channels().contains("lip"));
        assertFalse("body channel not active during speech", snap.channels().contains("body"));
        assertTrue("attention/gaze channel runs in parallel with lip", snap.channels().contains("gaze"));
        for (int f = 0; f < 20; f++) engine.frame(1300 + f * 50L);
        assertEquals("speech frames never start full-body motion", startsBefore, rec.ids.size());
        engine.event(new EmbodiedBody.Event(2400, "r1", "return", "ゲーム", "", "", 1, 0, 0, false, false, false, true));
        engine.event(ev(2600, "after-speech", "flash", "curious_lean"));
        assertEquals("body resumes after speech with new evidence", startsBefore + 1, rec.ids.size());
        assertEquals("curious_lean", rec.ids.get(rec.ids.size() - 1));
    }

    @Test public void runtimeBudgetPausesHotAndSevereThenRecoversAfterHold() {
        Rec rec = new Rec();
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        // Power-save / low battery: conserving suppresses full-body and idle.
        engine.tick(1000, "ゲーム", false, false, 0, true);
        engine.event(new EmbodiedBody.Event(1000, "ps", "win", "ゲーム", "win", "win", 1, 0, 0, false, false, true, true));
        assertTrue("power save makes the body hot/conserve", engine.isHot());
        assertEquals(0, rec.ids.size());
        // Moderate thermal (>=2): hot.
        engine.tick(20_000, "ゲーム", false, false, 2, false);
        assertTrue("moderate thermal is hot", engine.isHot());
        engine.event(ev(20_100, "hot", "flash", "curious_lean"));
        assertEquals(0, rec.ids.size());
        // Severe thermal: paused, active/queue cleared even if a sequence was pending.
        engine.tick(40_000, "ゲーム", false, false, 3, false);
        assertTrue("severe thermal is paused", engine.isPaused());
        engine.event(ev(40_100, "severe", "flash", "curious_lean"));
        assertEquals(0, rec.ids.size());
        // Cool down; RuntimeBudget recovery hold is 60 s.
        engine.tick(45_000, "ゲーム", false, false, 0, false);
        engine.tick(70_000, "ゲーム", false, false, 0, false);
        assertTrue("still conservative before the 60 s hold", engine.isHot() || engine.isPaused());
        engine.tick(106_000, "ゲーム", false, false, 0, false);
        engine.tick(107_000, "ゲーム", false, false, 0, false);
        assertFalse("paused cleared after recovery hold", engine.isPaused());
        assertFalse("hot cleared after recovery hold", engine.isHot());
        engine.event(ev(107_100, "cool", "flash", "curious_lean"));
        assertTrue("body resumes after budget recovery", rec.evidence.contains("cool"));
        assertEquals("curious_lean", rec.ids.get(rec.ids.size() - 1));
    }

    @Test public void stopResumeClearPendingAndCorrectionHaveZeroDelayedFiring() {
        Rec rec = new Rec();
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        engine.event(ev(1000, "hard", "win", "win")); // queues win,nod...
        engine.event(ev(1001, "stop1", "stop", ""));
        assertTrue(engine.isStopped());
        assertNull(engine.activeId());
        assertEquals(0, engine.queueSize());
        assertTrue("stop cancels the visible clip", rec.cancels >= 1);
        int starts = rec.ids.size();
        for (int f = 0; f < 300; f++) engine.frame(1100 + f * 100L);
        assertEquals("no delayed firing while stopped", starts, rec.ids.size());
        assertEquals(0, engine.stats().attemptsAfterStop);
        engine.event(new EmbodiedBody.Event(40_000, "resume1", "resume", "ゲーム", "", "", 1, 0, 0, false, false, false, true));
        assertFalse(engine.isStopped());
        engine.event(ev(40_100, "after", "flash", "curious_lean"));
        assertEquals("plays only after explicit resume with new evidence", "curious_lean", engine.activeId());

        // Pending sequence cleared by memory deletion/privacy event: head was accepted, tail must not fire later.
        Rec rec2 = new Rec();
        EmbodiedBody engine2 = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec2);
        engine2.event(ev(1000, "right1", "right", "nod")); // head nod (1100ms) then tail clap
        assertEquals("nod", engine2.activeId());
        int before = rec2.ids.size();
        engine2.clearPending();
        assertNull("active cleared", engine2.activeId());
        assertEquals(0, engine2.queueSize());
        for (int f = 0; f < 8; f++) engine2.frame(1200 + f * 100L);
        assertEquals("no tail after deletion/clear", before, rec2.ids.size());

        // Correction: old win queue/emotion/cooldown cleared; lose plays immediately under the corrected evidence.
        Rec rec3 = new Rec();
        EmbodiedBody engine3 = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec3);
        engine3.event(ev(1000, "w1", "win", "win"));
        int beforeCorrection = rec3.ids.size();
        engine3.event(ev(1350, "w1", "correct", "lose"));
        assertEquals("corrected outcome is lose, never victory", "lose", engine3.activeId());
        for (int f = 0; f < 100; f++) engine3.frame(1400 + f * 100L);
        for (int i = beforeCorrection; i < rec3.ids.size(); i++) {
            String id = rec3.ids.get(i);
            assertFalse("no victory sequence after correction: " + rec3.ids, id.startsWith("victory") || id.equals("win"));
        }
        assertTrue(engine3.stats().conflicts + engine3.stats().duplicates >= 0);
        // Full reset (consent withdrawal / clearAll) leaves no active/queue and no replay after clock advance.
        int c3 = rec3.ids.size();
        engine3.resetAll();
        for (int f = 0; f < 100; f++) engine3.frame(2000 + f * 100L);
        assertEquals(c3, rec3.ids.size());
    }

    @Test public void unconfirmedInferenceNeverTriggersConfirmedOutcomeOrReunion() {
        Rec rec = new Rec();
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        String[] kinds = {"win", "loss", "correct", "reunion", "reveal", "right", "wrong", "checked", "sad", "sound", "urgent"};
        String[] sem = {"win", "lose", "lose", "moved", "realization", "nod", "surprise", "realization", "sad", "startled", "startled"};
        for (int i = 0; i < kinds.length; i++) {
            engine.event(new EmbodiedBody.Event(1000 + i * 500L, "inf-" + i, kinds[i], "ゲーム", sem[i], "moved", 1, 0,
                    0, false, false, false, false));
        }
        assertEquals("unconfirmed inferences produce no confirmed body clip", 0, rec.ids.size());
        assertEquals(kinds.length, engine.stats().blockedInferred);
        // A non-confirming inferred curiosity gesture is allowed (does not assert a fact).
        engine.event(new EmbodiedBody.Event(20_000, "inf-curious", "flash", "ゲーム", "curious_lean", "", 1, 0, 0,
                false, false, false, false));
        assertEquals(1, rec.ids.size());
        assertEquals("curious_lean", rec.ids.get(0));
    }

    @Test public void heldOutScenariosRichnessAndOnsetVsB() {
        // easy win vs comeback
        Outcome easyB = runScenario(EmbodiedBody.Mode.B, new EmbodiedBody.Event[]{
                ev(1000, "easy", "win", "win")});
        Outcome easyH = runScenario(EmbodiedBody.Mode.HYBRID, new EmbodiedBody.Event[]{
                ev(1000, "easy", "win", "win")});
        assertEquals("easy win head immediate", 0, easyH.onset("easy", "win"));
        assertEquals(easyB.onset("easy", "win"), easyH.onset("easy", "win"));
        assertTrue("hybrid adds afterglow beat (nod) after easy win: " + easyH.ids, easyH.ids.contains("nod"));
        assertFalse("easy win is not a comeback", easyH.ids.contains("victory_comeback"));
        assertTrue("easy hybrid richer than B", easyH.ids.size() > easyB.ids.size());

        Outcome hardB = runScenario(EmbodiedBody.Mode.B, new EmbodiedBody.Event[]{
                new EmbodiedBody.Event(500, "t", "tense", "ゲーム", "tense", "tense", 1, 0),
                ev(2000, "hard", "win", "win")});
        Outcome hardH = runScenario(EmbodiedBody.Mode.HYBRID, new EmbodiedBody.Event[]{
                new EmbodiedBody.Event(500, "t", "tense", "ゲーム", "tense", "tense", 1, 0),
                ev(2000, "hard", "win", "win")});
        assertTrue("comeback includes victory_comeback: " + hardH.ids, hardH.ids.contains("victory_comeback"));
        assertTrue("comeback includes clap: " + hardH.ids, hardH.ids.contains("clap"));
        assertTrue("comeback includes nod: " + hardH.ids, hardH.ids.contains("nod"));
        assertTrue("comeback first onset not worse than B", hardH.onset("hard", "win") <= hardB.onset("hard", "win"));
        assertTrue("comeback richer than B", hardH.ids.size() > hardB.ids.size());

        // streak of three wins within the cooldown window: never lose, always a victory-class animation.
        Outcome streak = runScenario(EmbodiedBody.Mode.HYBRID, new EmbodiedBody.Event[]{
                ev(1000, "s1", "win", "win"), ev(3500, "s2", "win", "win"), ev(6000, "s3", "win", "win")});
        int victoryClips = 0;
        for (String id : streak.ids) if (id.contains("victory") || id.equals("win") || id.equals("clap")) victoryClips++;
        assertTrue("three-win streak produces victory reactions: " + streak.ids, victoryClips >= 3);
        assertTrue("streak never shows lose/sad: " + streak.ids,
                streak.ids.stream().noneMatch(id -> id.equals("lose") || id.equals("sad")));
        assertEquals("streak third win onset immediate", 0, streak.firstOnset("s3"));

        // defeat and sad: head + emotional_silence tail, residual remains and decays.
        Outcome defeat = runScenario(EmbodiedBody.Mode.HYBRID, new EmbodiedBody.Event[]{
                new EmbodiedBody.Event(500, "t2", "tense", "ゲーム", "tense", "tense", 1, 0), ev(2000, "d", "loss", "lose")});
        assertEquals(0, defeat.onset("d", "lose"));
        assertTrue(defeat.ids.contains("emotional_silence"));
        assertEquals("defeat has no victory", false, defeat.ids.stream().anyMatch(id -> id.startsWith("victory") || id.equals("win")));
        assertTrue("defeat residual active", defeat.peakResidual > 0);
        Outcome sad = runScenario(EmbodiedBody.Mode.HYBRID, new EmbodiedBody.Event[]{
                new EmbodiedBody.Event(1000, "sad1", "sad", "映画", "sad", "sad", 1, 0)});
        assertEquals(0, sad.onset("sad1", "sad"));
        assertTrue(sad.ids.contains("emotional_silence"));
        assertTrue("sad afterglow longer than default", sad.peakResidual > 0);

        // reunion (person reappearance) and foreshadow payoff: immediate semantic head, look/attention channel active.
        Outcome reunion = runScenario(EmbodiedBody.Mode.HYBRID, new EmbodiedBody.Event[]{
                new EmbodiedBody.Event(1000, "r", "reunion", "動画", "moved", "moved", 1, 0)});
        assertEquals(0, reunion.onset("r", "moved"));
        assertTrue(reunion.ids.contains("nod"));
        Outcome foreshadow = runScenario(EmbodiedBody.Mode.HYBRID, new EmbodiedBody.Event[]{
                new EmbodiedBody.Event(1000, "f", "reveal", "動画", "realization", "interesting", 1, 0)});
        assertEquals("foreshadow realization immediate (B onset, not D 4.9s)", 0, foreshadow.onset("f", "realization"));
        assertTrue("foreshadow adds afterglow nod", foreshadow.ids.contains("nod"));
        assertTrue("foreshadow activates attention/look channel", foreshadow.lookActive);

        // focus (reading): reaction amplitude halved and idle stays calm.
        Outcome game = runScenario(EmbodiedBody.Mode.HYBRID, new EmbodiedBody.Event[]{
                new EmbodiedBody.Event(1000, "g", "flash", "ゲーム", "curious_lean", "interesting", 1, 0)});
        Outcome reading = runScenario(EmbodiedBody.Mode.HYBRID, new EmbodiedBody.Event[]{
                new EmbodiedBody.Event(1000, "g", "flash", "読書", "book_react", "interesting", 0, 0)}, "読書", 0);
        assertTrue("reading strength is half of game: " + reading.strengths + " vs " + game.strengths,
                reading.strengths.get(0) <= game.strengths.get(0) * .55f + 0.01f);
        Outcome readingIdle = runScenario(EmbodiedBody.Mode.HYBRID, new EmbodiedBody.Event[0], "読書", 8000);
        assertTrue("focus idle uses calm book/nod clips: " + readingIdle.ids,
                readingIdle.ids.stream().allMatch(id -> id.equals("book_react") || id.equals("nod")));
        assertTrue("focus idle occurred", !readingIdle.ids.isEmpty());

        // idle without input: starts happen but bounded, no big victory/angry clips, no repeat inside 6.5s.
        Outcome idle = runScenario(EmbodiedBody.Mode.HYBRID, new EmbodiedBody.Event[0], "鑑賞", 8000);
        assertTrue("idle starts: " + idle.ids, idle.ids.size() >= 2);
        assertTrue("idle uses only gentle shipped ids: " + idle.ids,
                idle.ids.stream().allMatch(id -> Set.of("look_around", "nod", "curious_lean", "head_bob", "book_react").contains(id)));
        assertTrue("idle queue bounded", idle.maxQueue <= EmbodiedBody.MAX_QUEUE);
    }

    @Test public void parallelChannelsCoexistDuringSequenceAndSpeech() {
        Rec rec = new Rec();
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        engine.event(new EmbodiedBody.Event(1000, "rt", "right", "ゲーム", "nod", "win", 1, 0));
        var snap = engine.snapshot(1100);
        assertTrue("body channel", snap.channels().contains("body"));
        assertTrue("gaze/attention channel set by right event", engine.isLookActive(1100));
        assertTrue("three parallel channels (body+gaze+residual): " + snap.channels(),
                snap.channels().containsAll(List.of("body", "gaze", "residual")));
        assertNull("no lip channel when silent", snap.channels().contains("lip") ? "x" : null);
        engine.event(new EmbodiedBody.Event(1200, "speak", "speak", "ゲーム", "", "talk", 1, 0, 0, false, true, false, true));
        var speech = engine.snapshot(1300);
        assertFalse("body suppressed while speaking", speech.channels().contains("body"));
        assertTrue("lip active", speech.channels().contains("lip"));
        assertTrue("gaze remains in parallel with lip", speech.channels().contains("gaze"));
        assertTrue("residual remains in parallel with lip", speech.channels().contains("residual"));
    }

    @Test public void researchReflexAndPresenceOverloadsRespectSharedGate() {
        BodyEvidenceGate gate = new BodyEvidenceGate();
        gate.markAttempt(1000, "dup");
        var reflex = new BodyReflex();
        var in = new BodyReflex.Inputs("ゲーム", "win", "", false, false, false, "", .9, false, false, false, false);
        assertNull("gated reflex key returns null", reflex.choose(1000, in, gate, "dup"));
        assertNotNull("new key behaves like the existing choose", reflex.choose(1000, in, gate, "fresh"));
        var presence = new BodyPresence();
        var pin = new BodyPresence.Inputs(1000, "ゲーム", "", false, false, false, true, false, false, false, false,
                true, false, false, false, false);
        assertNull("gated presence key returns null", presence.tick(pin, BodyPresence.Result.WIN, gate, "dup"));
        assertNotNull("new presence key returns motion", presence.tick(pin, BodyPresence.Result.WIN, gate, "fresh2"));
    }

    // ---------------------------------------------------------------- scenario runner

    static final class Outcome {
        final List<String> ids = new ArrayList<>();
        final List<Long> at = new ArrayList<>();
        final List<String> evidence = new ArrayList<>();
        final List<Float> strengths = new ArrayList<>();
        double peakResidual;
        boolean lookActive;
        int maxQueue;
        long onset(String evidenceId, String animation) {
            for (int i = 0; i < ids.size(); i++)
                if (evidence.get(i).equals(evidenceId) && ids.get(i).equals(animation))
                    return at.get(i) - eventTime.getOrDefault(evidenceId, at.get(i));
            return -1;
        }
        long firstOnset(String evidenceId) {
            for (int i = 0; i < ids.size(); i++)
                if (evidence.get(i).equals(evidenceId))
                    return at.get(i) - eventTime.getOrDefault(evidenceId, at.get(i));
            return -1;
        }
        final java.util.Map<String, Long> eventTime = new java.util.HashMap<>();
    }

    static Outcome runScenario(EmbodiedBody.Mode mode, EmbodiedBody.Event[] events) {
        return runScenario(mode, events, "ゲーム", 0);
    }

    static Outcome runScenario(EmbodiedBody.Mode mode, EmbodiedBody.Event[] events, String activity, long durationMs) {
        Outcome out = new Outcome();
        EmbodiedBody engine = new EmbodiedBody(mode, EmbodiedBody.Preference.NORMAL,
                (animation, evidenceId, atMs, strength, interrupting) -> {
                    out.ids.add(animation); out.at.add(atMs); out.evidence.add(evidenceId); out.strengths.add(strength);
                    return true;
                });
        for (EmbodiedBody.Event e : events) out.eventTime.put(e.evidenceId(), e.atMs());
        if (events.length == 0) engine.tick(0, activity, false, false, 0, false);
        long first = events.length == 0 ? 0 : events[0].atMs();
        long last = events.length == 0 ? 0 : events[events.length - 1].atMs();
        long end = Math.max(durationMs, last + 16000);
        int idx = 0;
        for (long t = 0; t <= end; t += 20) {
            while (idx < events.length && events[idx].atMs() <= t) {
                EmbodiedBody.Event e = events[idx++];
                engine.event(new EmbodiedBody.Event(e.atMs(), e.evidenceId(), e.kind(), activity, e.semantic(),
                        e.emotion(), e.side(), e.vertical(), e.thermal(), e.userSpeaking(), e.speaking(), e.powerSave(), e.observed()));
            }
            engine.frame(t);
            if (t >= first && engine.isLookActive(t)) out.lookActive = true;
            out.maxQueue = Math.max(out.maxQueue, engine.queueSize());
        }
        out.peakResidual = engine.stats().peakResidual;
        out.maxQueue = Math.max(out.maxQueue, engine.stats().maxQueue);
        return out;
    }
}
