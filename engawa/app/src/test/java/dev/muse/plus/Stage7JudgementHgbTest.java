package dev.muse.plus;

import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 10 Stage 7: HGB7 JSON inference parity and JudgementV4 (schema-aware abstention) port tests. */
public class Stage7JudgementHgbTest {
    @Test public void hgb7TreeInferenceMatchesStage7Fixture() throws Exception {
        HgbScreenChangeModel model;
        try (var in = new FileInputStream("src/main/assets/models/stage7/frame_hgb_stage7_features_80.json")) {
            byte[] bytes = in.readAllBytes();
            model = HgbScreenChangeModel.fromBytes(bytes);
        }
        assertEquals(220, model.treeCount());
        assertEquals(0.28, model.threshold(), 1e-9);
        byte[] fixtureBytes = Files.readAllBytes(new java.io.File("src/test/resources/stage7_hgb7_fixture.json").toPath());
        JSONObject fixture = new JSONObject(new String(fixtureBytes, StandardCharsets.UTF_8));
        JSONArray inputs = fixture.getJSONArray("inputs"), expected = fixture.getJSONArray("expected_prob");
        assertEquals(40, inputs.length());
        double maxDiff = 0;
        for (int i = 0; i < inputs.length(); i++) {
            JSONArray row = inputs.getJSONArray(i);
            double[] x = new double[row.length()];
            for (int j = 0; j < row.length(); j++) x[j] = row.getDouble(j);
            double p = model.predict(x);
            maxDiff = Math.max(maxDiff, Math.abs(p - expected.getDouble(i)));
            assertEquals("threshold decision row " + i, expected.getDouble(i) >= 0.28, p >= 0.28);
        }
        assertTrue("max abs diff to Stage 7 fixture = " + maxDiff, maxDiff < 5e-4);
    }

    private static JSONObject event(String id, long mediaMs, long availableMs, String text) throws Exception {
        return new JSONObject().put("id", id).put("media_ms", mediaMs).put("available_ms", availableMs)
                .put("modality", "text").put("text", text);
    }

    private static JSONObject request(String q, long nowMs, long capMs, JSONObject... events) throws Exception {
        JSONArray arr = new JSONArray();
        for (JSONObject e : events) arr.put(e);
        return new JSONObject().put("qid", "q1").put("text", q).put("now_ms", nowMs).put("cap_ms", capMs).put("events", arr);
    }

    @Test public void factLookupReturnsGroundedShortAnswer() throws Exception {
        var out = JudgementV4.judge(request("灯台の鍵はどこ？", 10_000, 10_000,
                event("e1", 1000, 1000, "【結果】灯台の鍵は机の上にある")));
        assertTrue(out.answered());
        assertEquals("灯台の鍵は机の上にある", out.answer());
        assertEquals("e1", out.ids().get(0));
        // Future-visible restriction: events after now_ms or media cap are not visible.
        var hidden = JudgementV4.judge(request("灯台の鍵はどこ？", 500, 10_000,
                event("e1", 1000, 1000, "【結果】灯台の鍵は机の上にある")));
        assertTrue(hidden.abstained());
        assertEquals("no_visible_events", hidden.abstainReason());
    }

    @Test public void speculativeAndFutureQuestionsAbstainWithoutPredictionEvidence() throws Exception {
        var spec = JudgementV4.judge(request("根拠なく未来の展開を想像して", 10_000, 10_000,
                event("e1", 1000, 1000, "灯台の光が消えた")));
        assertTrue(spec.abstained());
        assertEquals("speculative_request", spec.abstainReason());
        var future = JudgementV4.judge(request("次に何が起きる？", 10_000, 10_000,
                event("e1", 1000, 1000, "灯台の光が消えた")));
        assertTrue(future.abstained());
        assertEquals("future_speculation", future.abstainReason());
        // With an explicit prediction event, a prediction question can be answered.
        var pred = JudgementV4.judge(request("次に何が起きると思う？予想は？", 10_000, 10_000,
                event("e1", 1000, 1000, "【予想】次に何が起きるか 予想では灯台の光が戻る")));
        assertTrue(pred.diagnostics().toString(), pred.answered());
        assertEquals("e1", pred.ids().get(0));
    }

    @Test public void schemaStatesRetractionExpiryAndLowConfidenceAreRespected() throws Exception {
        JSONObject retracted = event("e1", 1000, 1000, "【結果】灯台の鍵は机の上にある").put("state", "retracted");
        var r = JudgementV4.judge(request("実際に灯台の鍵はどこ？", 10_000, 10_000, retracted));
        assertTrue(r.abstained());
        assertEquals("retracted_only", r.abstainReason());

        JSONObject inferred = event("e1", 1000, 1000, "灯台の鍵は机の上にある").put("state", "inferred");
        var inf = JudgementV4.judge(request("実際の結果は？", 10_000, 10_000, inferred));
        assertTrue(inf.abstained());
        assertEquals("unverified_inferred_only", inf.abstainReason());

        JSONObject expired = event("e1", 1000, 1000, "【映像】画面の灯台の光は赤かった").put("expires_at", 5000);
        var cur = JudgementV4.judge(request("今の灯台の光は何色？", 10_000, 10_000, expired));
        assertTrue(cur.abstained());
        assertEquals("expired_state", cur.abstainReason());
        var hist = JudgementV4.judge(request("変更前の灯台の光は何色？", 10_000, 10_000, expired));
        assertTrue(hist.diagnostics().toString(), hist.answered());
        assertEquals("e1", hist.ids().get(0));

        JSONObject low = event("e1", 1000, 1000, "【結果】灯台の鍵は机の上にある").put("confidence", 0.2);
        var lowPlain = JudgementV4.judge(request("実際に灯台の鍵はどこ？", 10_000, 10_000, low));
        assertTrue(lowPlain.abstained());
        assertEquals("uncertain_only", lowPlain.abstainReason());
        var uncertainQ = JudgementV4.judge(request("未確認の灯台の鍵はどこ？", 10_000, 10_000, low));
        assertTrue(uncertainQ.diagnostics().toString(), uncertainQ.answered());
    }

    @Test public void contradictionResolutionAndAmbiguityGates() throws Exception {
        JSONObject a = event("a", 1000, 1000, "スコアは1200点だった");
        JSONObject b = event("b", 2000, 2000, "スコアは1500点だった");
        var conflict = JudgementV4.judge(request("スコアは？", 10_000, 10_000, a, b));
        assertTrue(conflict.abstained());
        assertEquals("contradictory_evidence", conflict.abstainReason());
        var latest = JudgementV4.judge(request("最新のスコアは？", 10_000, 10_000, a, b));
        assertTrue(latest.diagnostics().toString(), latest.answered());
        assertEquals("b", latest.ids().get(0));

        // Same-name entities with disjoint entity_ids and no distinguishing term in the query -> abstain.
        JSONObject y1 = event("a", 1000, 1000, "ユキは赤い傘を持っていた").put("entity_ids", new JSONArray().put("workA:yuki"));
        JSONObject y2 = event("b", 2000, 2000, "ユキは青い傘を持っていた").put("entity_ids", new JSONArray().put("workB:yuki"));
        var amb = JudgementV4.judge(request("ユキが持っていた傘は？", 10_000, 10_000, y1, y2));
        assertTrue(amb.abstained());
        assertEquals("same_name_ambiguous_entities", amb.abstainReason());
        // A distinguishing query token resolves the ambiguity.
        var dis = JudgementV4.judge(request("ユキが持っていた赤い傘は？", 10_000, 10_000, y1, y2));
        assertTrue(dis.diagnostics().toString(), dis.answered());
        assertEquals("a", dis.ids().get(0));

        // Similar-event ambiguity with disjoint entities (entity-name gate disabled to exercise this gate).
        JSONObject s1 = event("a", 1000, 1000, "灯台の鍵は机の上にある").put("entity_ids", new JSONArray().put("x"));
        JSONObject s2 = event("b", 2000, 2000, "灯台の鍵は棚の上にある").put("entity_ids", new JSONArray().put("y"));
        var p = new JudgementV4.Params();
        p.detectEntityAmbiguity = false;
        var sim = JudgementV4.judge(request("灯台の鍵はどこ？", 10_000, 10_000, s1, s2), p);
        assertTrue(sim.abstained());
        // Contradiction may fire first if numeric/lexical overlap passes; either ambiguity abstention is acceptable
        // here, but it must never answer without distinguishing evidence.
        assertTrue(sim.abstainReason(), sim.abstainReason().equals("similar_events_ambiguous")
                || sim.abstainReason().equals("contradictory_evidence") || sim.abstainReason().equals("calibrated_low_support"));
    }

    @Test public void orderQuestionAndQuestionTypeGates() throws Exception {
        JSONObject first = event("e1", 1000, 1000, "【出来事】赤い扉が開いた");
        JSONObject second = event("e2", 5000, 5000, "【出来事】青い扉が閉まった");
        var order = JudgementV4.judge(request("「赤い扉」と「青い扉」はどちらが先に起きた？", 10_000, 10_000, first, second));
        assertTrue(order.diagnostics().toString(), order.answered());
        assertEquals("先", order.answer());
        assertEquals("e1", order.ids().get(0));
        var orderLate = JudgementV4.judge(request("「赤い扉」と「青い扉」はどちらが後に起きた？", 10_000, 10_000, first, second));
        assertEquals("後", orderLate.answer());
        assertEquals("e2", orderLate.ids().get(0));
        // Visual question without visual evidence abstains.
        var visual = JudgementV4.judge(request("画面の色は何色？", 10_000, 10_000,
                event("e1", 1000, 1000, "【結果】灯台の光は赤かった")));
        assertTrue(visual.abstained());
        assertEquals("no_visual_evidence", visual.abstainReason());
    }
}
