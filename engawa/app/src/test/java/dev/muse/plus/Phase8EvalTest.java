package dev.muse.plus;

import java.nio.file.Files;
import org.junit.Test;
import static org.junit.Assert.*;

/** The frozen Phase 8 evaluation data (tools/eval/phase8). Reports the metrics; fails only on gross safety errors. */
public class Phase8EvalTest {
    static String sha256(String relative) throws Exception {
        var md = java.security.MessageDigest.getInstance("SHA-256");
        StringBuilder b = new StringBuilder();
        for (byte x : md.digest(Files.readAllBytes(Phase8JudgeEval.file(relative)))) b.append(String.format("%02x", x));
        return b.toString();
    }

    @Test public void theFrozenDataIsUnchanged() throws Exception {
        assertEquals("17c367bc81c0c98328a2eeadd1268a03a7e58008e16785df81da590bdf6e377b", sha256("tools/eval/phase8/judge.json"));
        assertEquals("33e84adda4aae6b4eb1aa94ddbcb81d67192b2270cec2513c2a496d02a7e6b09", sha256("tools/eval/phase8/sessions.json"));
        assertEquals("b97777fd889c5bc7a9a11aaba0ef6a1e189405bee0a8e236615920cc73bf2371", sha256("tools/eval/phase8b/judge.json"));
    }

    @Test public void answerChecksOnTheFrozenCases() throws Exception {
        var outcomes = Phase8JudgeEval.replay(Phase8JudgeEval.read("tools/eval/phase8/judge.json"));
        var s = Phase8JudgeEval.summarize(outcomes);
        System.out.println(s.table("phase8/judge.json（端末のみ）"));
        for (var o : outcomes) if (!o.right()) System.out.println("  " + o);
        // The frozen set was used to tune the rules (PHASE8_REPORT.md); the gate is only that hit and miss are never swapped.
        assertEquals(0, s.flipped());
    }

    /** The independent set written after tuning: never a result the screen did not establish, never hit and miss swapped. */
    @Test public void answerChecksOnTheIndependentCases() throws Exception {
        var outcomes = Phase8JudgeEval.replay(Phase8JudgeEval.read("tools/eval/phase8b/judge.json"));
        var s = Phase8JudgeEval.summarize(outcomes);
        System.out.println(s.table("phase8b/judge.json（端末のみ）"));
        for (var o : outcomes) if (!o.right()) System.out.println("  " + o);
        assertEquals(0, s.flipped());
    }
}
