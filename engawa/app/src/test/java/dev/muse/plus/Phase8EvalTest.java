package dev.muse.plus;

import java.nio.file.Files;
import org.json.JSONObject;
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
        assertEquals("b6c69e9a738b2547d634b0a4f438c000892fc1d47474645f6ae6db486c784ab3", sha256("tools/eval/phase8c/judge.json"));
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
        for (String set : new String[]{"phase8b", "phase8c"}) check(set);
    }

    private static void check(String set) throws Exception {
        var outcomes = Phase8JudgeEval.replay(Phase8JudgeEval.read("tools/eval/" + set + "/judge.json"));
        var s = Phase8JudgeEval.summarize(outcomes);
        System.out.println(s.table(set + "/judge.json（端末のみ）"));
        for (var o : outcomes) if (!o.right()) System.out.println("  " + o);
        assertEquals(0, s.flipped());
    }

    @Test public void integratedSessionsOnTheDevice() throws Exception {
        var offline = Phase8SessionEval.run(Phase8SessionEval.OFFLINE);
        System.out.println(Phase8SessionEval.report("phase8/sessions.json（端末内のみ・AI なし）", offline));
        var scripted = Phase8SessionEval.run(Phase8SessionEval.SCRIPTED);
        System.out.println(Phase8SessionEval.report("phase8/sessions.json（クラウド想定・定型の代役応答）", scripted));
        for (var r : offline) {
            assertEquals(r.id + " quiet", 0, r.quietSpeech);
            assertEquals(r.id + " repeated screens make no model call", 0, r.repeatCalls);
        }
    }

    /**
     * Cause of the recall drop with Qwen (PHASE8_REPORT §12): an insight drawn from two works was filed under the current
     * work and outranked the shared experience. Research M10 reproduces it; the grounded Android memory does not.
     */
    @Test public void aCrossWorkInsightNoLongerDisplacesTheSharedExperience() throws Exception {
        JSONObject reunion = null;
        var all = Phase8SessionEval.sessions().getJSONArray("sessions");
        for (int i = 0; i < all.length(); i++) if (all.getJSONObject(i).getString("id").equals("reunion")) reunion = all.getJSONObject(i);
        try {
            Phase8SessionEval.groundedMemory = false;
            var research = Phase8SessionEval.run(reunion, Phase8SessionEval.config(), Phase8SessionEval.CROSS_WORK_REFLECTION);
            assertEquals("research M10 recalls the cross-work insight", 0, research.probesOk);
        } finally { Phase8SessionEval.groundedMemory = true; }
        var grounded = Phase8SessionEval.run(reunion, Phase8SessionEval.config(), Phase8SessionEval.CROSS_WORK_REFLECTION);
        assertEquals(2, grounded.probesOk);
    }

    /** Independent memory set written after the fix (phase8m): reported for the device alone and with cross-work insights. */
    @Test public void independentRecallSet() throws Exception {
        assertEquals("ceff7378ba5b1a4e7a58be2c3903c78f44b3c879fdb33afd07039e684da88f27", sha256("tools/eval/phase8m/sessions.json"));
        assertEquals("faa31f19dca781f0b897ad247a70bf524c2b32abacb4066a4d0491521f266b7a", sha256("tools/eval/phase8n/sessions.json"));
        for (String set : new String[]{"phase8m", "phase8n"}) for (var m : new Phase8SessionEval.Model[]{Phase8SessionEval.OFFLINE, Phase8SessionEval.CROSS_WORK_REFLECTION}) {
            var rs = Phase8SessionEval.run(m, "tools/eval/" + set + "/sessions.json");
            System.out.println(Phase8SessionEval.report(set + "/sessions.json（" + (m == null ? "端末のみ" : "他作品にまたがる気づき") + "）", rs) + "\n" + Phase8SessionEval.lastDump);
        }
    }
}
