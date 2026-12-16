package dev.muse.plus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Phase 8 sessions (tools/eval/phase8/sessions.json) with a real model answering the v3 think and reflect calls through
 * an OpenAI-compatible endpoint (llama-server with the pinned Qwen3.5 GGUF in CI; no paid API). The model's replies go
 * through the same device checks as in the app (NarrativeLink.modelReply, PredictionJudge). Also replays the answer-check
 * sets device-only for the same report. Env as ExpressionEval: LLM_URL, LLM_MODEL, THINK_OFF, OUT, LABEL.
 */
public final class Phase8Eval {
    public static void main(String[] args) throws Exception {
        String url = ExpressionEval.env("LLM_URL", ""), model = ExpressionEval.env("LLM_MODEL", "local");
        String label = ExpressionEval.env("LABEL", model);
        Path out = Path.of(ExpressionEval.env("OUT", "build/eval"));
        Files.createDirectories(out);
        int[] calls = {0};
        long[] ms = {0};
        Phase8SessionEval.Model llm = url.isBlank() ? Phase8SessionEval.SCRIPTED : new Phase8SessionEval.Model() {
            public String think(String system, String user) { return ask(system, user, 420); }
            public String reflect(String system, String user) { return ask(system, user, 768); }
            private String ask(String system, String user, int max) {
                try {
                    long t = System.nanoTime();
                    var reply = ExpressionEval.call(url, model, system, user, max, "", true);
                    ms[0] += (System.nanoTime() - t) / 1_000_000; calls[0]++;
                    return Rules.visibleAnswer(reply.optString("content")).strip();
                } catch (Exception e) { return null; }
            }
        };
        var results = Phase8SessionEval.run(llm);
        StringBuilder report = new StringBuilder("# Phase 8 統合評価 " + label + "\n\n");
        report.append(Phase8SessionEval.report("phase8/sessions.json（" + (url.isBlank() ? "定型の代役" : model) + " が思考・内省に答える）", results));
        report.append(String.format(java.util.Locale.ROOT, "\nモデル呼び出し %d 回、平均 %.1f 秒（実測、GitHub Actions の CPU）。\n", calls[0], calls[0] == 0 ? 0 : ms[0] / 1000.0 / calls[0]));
        report.append("\n### 発言（全文）\n\n");
        for (var r : results) for (String t : r.texts) report.append("- ").append(r.id).append(": ").append(t).append('\n');
        report.append("\n### 予想\n\n");
        for (var r : results) report.append("- ").append(r.id).append(": ").append(r.predictions).append(" 正解 ").append(r.gold).append(" 予想の提案 ").append(r.proposed).append('\n');
        for (String set : List.of("phase8", "phase8b", "phase8c")) {
            var s = Phase8JudgeEval.summarize(Phase8JudgeEval.replay(Phase8JudgeEval.read("tools/eval/" + set + "/judge.json")));
            report.append("\n").append(s.table(set + "/judge.json（端末のみ）"));
        }
        Files.writeString(out.resolve("phase8-" + ExpressionEval.safe(label) + ".md"), report.toString());
        System.out.println(report);
    }
}
