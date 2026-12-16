package dev.muse.plus;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Joins the story memory (NarrativeMemory, Predictions with PredictionJudge) to the v3 engine. Used by the overlay on
 * every permitted frame and by the evaluations, so both run the same code.
 *
 * Per frame, on the device and without a model: the screen is read with RuleStory and applied to the bound work, which
 * checks open predictions against what is on screen (PredictionJudge, the PR #10 rules); without a work, game predictions
 * are checked against the screen. The result is turned into the inputs the research engine expects but the device did
 * not provide before Phase 8 Stage 4: the story position (spoiler cap of M10 recall), an open question when a prediction
 * was just made (M5 watch_for_resolution goal), the resolved question when one is settled, and an observed evidence signal
 * for M4 (a hit supports the predicted claim, a miss contradicts it). The engine itself is unchanged.
 *
 * Model output (the think reply of AutonomyHost) is used only through {@link #modelReply}: checks with a quoted sentence
 * that the device re-reads, then a new or revised prediction that the device validates. Not thread-safe: main thread.
 */
final class NarrativeLink {
    /** What one frame adds to the engine's tick, and the predictions settled by it (for feelings and remarks). */
    /** people: the names read on this screen (RuleStory), so M10 keeps the moment as a shared experience. */
    record Frame(List<Predictions.Result> settled, int storyPos, String openQuestion, String resolvedQuestion,
                 List<AutonomyTypes.Evidence> evidence, List<String> people) {
        static final Frame NONE = new Frame(List.of(), -1, "", "", List.of(), List.of());
    }

    private final Set<Long> announced = new HashSet<>();
    private String pendingOpen = "";

    /**
     * {@code m} already bound to the frame's work when there is one (MuseOverlay.rememberFrame does it). {@code heard}
     * is recognised speech of the playback, used as evidence only together with the screen.
     */
    Frame frame(NarrativeMemory m, String app, String screen, String heard, long wall) {
        if (m == null || screen == null) return Frame.NONE;
        if (m.current() != null) {
            m.apply(RuleStory.extract(screen), heard == null || heard.isBlank() ? screen : screen + " " + heard, 50, "", "", wall, Map.of());
        } else {
            m.observeApp(app, screen, wall, Map.of());
        }
        Frame f = result(m, m.takeSettled(), true);
        // Research ticks name who is on screen; the device read nobody unless the story already knew them, so plain
        // narration ("時計職人のヨシは…") fell below M10's admission and the shared moment was never remembered.
        return new Frame(f.settled(), f.storyPos(), f.openQuestion(), f.resolvedQuestion(), f.evidence(), RuleStory.extract(screen).people());
    }

    /**
     * The model's think reply: first its checks (each counted only with an on-screen quote, re-read by the device), then
     * its prediction, validated by Predictions.propose (grounded basis, no question, no restatement, limit, revision).
     */
    Frame modelReply(NarrativeMemory m, String app, String screen, String raw, boolean game, String evidence, long wall) {
        if (m == null || raw == null) return Frame.NONE;
        var checks = Predictions.checks(raw);
        if (!checks.isEmpty()) m.check(app, screen, checks, wall);
        List<Predictions.Result> settled = new ArrayList<>(m.takeSettled());
        var guess = Predictions.guess(raw);
        if (guess != null) m.predict(app, guess, game, evidence, "", wall);
        // The reply comes after the engine stepped on this frame: a new prediction becomes the next frame's question.
        return result(m, settled, false);
    }

    /** A prediction recorded outside a frame (the legacy path or the evaluations) becomes the next tick's question. */
    void noticePredictions(NarrativeMemory m) {
        if (m == null) return;
        for (var p : m.predictions().all()) {
            if (p.status != Predictions.Status.OPEN || p.disabled || !announced.add(p.id)) continue;
            pendingOpen = "予想「" + AutonomyText.head(p.expect, 30) + "」は当たるだろうか";
        }
    }

    private Frame result(NarrativeMemory m, List<Predictions.Result> settled, boolean forTick) {
        noticePredictions(m);
        String open = forTick ? pendingOpen : "";
        if (forTick) pendingOpen = "";
        String resolved = "";
        List<AutonomyTypes.Evidence> evidence = new ArrayList<>();
        for (var r : settled) {
            var p = r.prediction();
            String subject = p.subject.isEmpty() || "game".equalsIgnoreCase(p.subject) ? "" : p.subject;
            resolved = "予想「" + AutonomyText.head(p.expect, 30) + "」は" + p.status.label() + (subject.isEmpty() ? "" : "（" + subject + "）");
            double polarity = switch (p.status) { case HIT -> 1.0; case MISS -> -1.0; case PARTIAL -> .3; default -> 0.0; };
            if (polarity == 0.0) continue;
            evidence.add(new AutonomyTypes.Evidence("予想:" + (subject.isEmpty() ? (p.title.isEmpty() ? "game" : p.title) : subject),
                    subject, AutonomyText.head(p.expect, 40), polarity, Math.min(1.0, .45 + .4 * p.confidence / 100.0),
                    AutonomyText.head((p.rule.isEmpty() ? "" : p.rule + ": ") + p.evidence, 60), "observed", true, -1.0));
        }
        var g = m.current();
        int pos = g == null || g.cap() < 0 ? -1 : (int) Math.min(Integer.MAX_VALUE, g.cap() / 1000L);
        return new Frame(List.copyOf(settled), pos, open, resolved, List.copyOf(evidence), List.of());
    }

    static final java.util.regex.Pattern SAYS_RESULT = java.util.regex.Pattern.compile(
            "当たっ|当たり|的中|予想どおり|予想通り|思った通り|思ったとおり|裏付け|外れ|はずれ|読み違");

    /**
     * A remark that announces the result of a prediction the device has not settled ("…という予想が当たりましたわね"
     * while it is still open; DeepSeek flash, phase8 subject session). Such a remark is not shown: results come from
     * the screen through PredictionJudge, never from the model's wording.
     */
    static boolean claimsUnsettled(NarrativeMemory m, String text) {
        if (m == null || text == null || !SAYS_RESULT.matcher(text).find()) return false;
        Predictions.Prediction best = null;
        int score = 1;
        for (var p : m.predictions().all()) {
            if (p.disabled) continue;
            int r = Rules.relevance(p.expect, text);
            if (r > score || r == score && best != null && p.status != Predictions.Status.OPEN) { score = r; best = p; }
        }
        return best != null && best.status == Predictions.Status.OPEN;
    }

    /** The prediction block appended to a think request: instructions and the open predictions at the viewing position. */
    static String prompt(NarrativeMemory m, String app) {
        if (m == null) return "";
        String open = m.predictionPrompt(app);
        return "\n予想について" + Prompts.PREDICT + (open.isEmpty() ? "" : "\n" + open);
    }
}
