package dev.muse.plus;

import dev.engawa.world.Ev;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Phase 13 unified adapter over the shared {@link Ev} stream / evidence ids. It connects the
 * evidence-maintaining layer, narrative understanding and OCC appraisal to the existing world model
 * without creating a second event store or changing facts. Everything here is opt-in through
 * {@code CognitiveCompanionFlags}; with the flag off the Phase 11/12 paths are untouched.
 */
final class CognitiveCompanion {
    static final class Reaction {
        final String type, target, animation, summary, evidenceId;
        final double priority;
        final Appraisal.Feeling feeling;
        Reaction(String type, String target, String animation, String summary, double priority,
                 String evidenceId, Appraisal.Feeling feeling) {
            this.type = type == null ? "" : type; this.target = target == null ? "" : target;
            this.animation = animation == null ? "" : animation; this.summary = summary == null ? "" : summary;
            this.priority = priority; this.evidenceId = evidenceId == null ? "" : evidenceId;
            this.feeling = feeling == null ? Appraisal.Feeling.NONE : feeling;
        }
    }

    private final TruthMaintenanceLayer truth = new TruthMaintenanceLayer();
    private final NarrativeUnderstanding narrative = new NarrativeUnderstanding();
    private final OccAppraisal appraisal = new OccAppraisal();
    private final List<Reaction> pending = new ArrayList<>();
    private final List<Reaction> history = new ArrayList<>();
    private final boolean truthOn, narrativeOn, appraisalOn;
    private final Map<String, Long> reacted = new LinkedHashMap<>();

    CognitiveCompanion() { this(true, true, true); }
    CognitiveCompanion(boolean truthOn, boolean narrativeOn, boolean appraisalOn) {
        this.truthOn = truthOn; this.narrativeOn = narrativeOn; this.appraisalOn = appraisalOn;
    }

    TruthMaintenanceLayer truth() { return truth; }
    NarrativeUnderstanding narrative() { return narrative; }
    OccAppraisal appraisal() { return appraisal; }
    OccAppraisal.Reading lastReading(long now) { return appraisal.current(now); }
    List<Reaction> history() { return java.util.Collections.unmodifiableList(history); }

    void clear() {
        truth.clear(); narrative.clear(); pending.clear(); history.clear(); reacted.clear();
    }

    /** Incrementally consumes one shared event (called by WorldModelSession.addEvent). */
    void ingest(Ev e, long now) {
        if (e == null) return;
        if (truthOn) {
            truth.ingest(e);
            List<TruthMaintenanceLayer.Revision> revs = truth.drainRevisions();
            Set<String> revised = new LinkedHashSet<>(), resolved = new LinkedHashSet<>();
            for (TruthMaintenanceLayer.Revision r : revs) {
                if (r.type.equals("belief_revised")) revised.add(r.target);
                if (r.type.equals("contradiction_resolved")) resolved.add(r.target);
            }
            for (TruthMaintenanceLayer.Revision r : revs) {
                if (r.type.equals("contradiction") && revised.contains(r.target)) continue;
                if (r.type.equals("belief_revised") && resolved.contains(r.target)) continue;
                onTruthRevision(r, now);
            }
        }
        if (narrativeOn) {
            narrative.ingest(e);
            for (NarrativeUnderstanding.Reaction r : narrative.drainReactions()) onNarrativeReaction(r, now);
        }
        if (appraisalOn) appraiseExplicit(e, now);
    }

    /** Rebuilds all derived layers from the retained shared log (deletion/restart consistency). */
    void rebuild(Collection<Ev> events, long now) {
        truth.rebuild(events);
        narrative.rebuild(events, now);
        pending.clear(); reacted.clear();
        // Do not replay old reactions; only retain state. Future events create new reactions.
        // The immutable prediction/claim ledgers survive rebuild through the shared log.
    }

    private void onTruthRevision(TruthMaintenanceLayer.Revision r, long now) {
        String type = r.type;
        if (!(type.equals("evidence_retracted") || type.equals("belief_revised")
                || type.equals("contradiction") || type.equals("contradiction_resolved"))) return;
        if (alreadyReacted("truth:" + type + ":" + r.target + ":" + r.evidenceId)) return;
        String t, anim; double p = r.priority;
        switch (type) {
            case "evidence_retracted" -> { t = "evidence_retraction"; anim = "head_bob"; }
            case "belief_revised" -> { t = "belief_revised"; anim = "realization"; }
            case "contradiction" -> { t = "contradiction"; anim = "debate"; }
            default -> { t = "contradiction_resolved"; anim = "nod"; }
        }
        Appraisal.Feeling feel = Appraisal.Feeling.NONE;
        if (appraisalOn) {
            OccAppraisal.Input in = new OccAppraisal.Input().evidence(r.evidenceId).text(r.summary).intensity(Math.max(.4, p));
            if (type.equals("evidence_retracted")) { in.actual(.25).expected(.1).correction(); }
            else if (type.equals("contradiction")) { in.actual(-.25).expected(.2).surprised(); }
            else { in.actual(.45).expected(-.05).correction(); }
            feel = appraisal.appraise(in, now).feeling();
        }
        emit(new Reaction(t, r.target, anim, r.summary, p, r.evidenceId, feel), now);
    }

    private void onNarrativeReaction(NarrativeUnderstanding.Reaction r, long now) {
        // Foreshadow payoff / issue resolution are already emitted by the Phase 11 world model; here
        // they update narrative state/tension and decorate that existing highlight with feeling.
        // Only genuinely new narrative reactions (goal conflict) are added as extra highlights.
        if (r.type.equals("goal_conflict")) {
            if (alreadyReacted("narr:" + r.type + ":" + r.target + ":" + r.evidenceId)) return;
            Appraisal.Feeling feel = Appraisal.Feeling.NONE;
            if (appraisalOn) {
                OccAppraisal.Input in = new OccAppraisal.Input().evidence(r.evidenceId).text(r.summary).intensity(.65);
                in.actual(-.15).expected(.15).personEval(-.15).surprised();
                feel = appraisal.appraise(in, now).feeling();
            }
            emit(new Reaction("goal_conflict", r.target, "debate", r.summary, r.priority, r.evidenceId, feel), now);
        } else if (r.type.equals("foreshadow_payoff") || r.type.equals("mystery_resolved")) {
            if (appraisalOn) {
                OccAppraisal.Input in = new OccAppraisal.Input().evidence(r.evidenceId).text(r.summary).intensity(.7);
                in.actual(.5).expected(.35).payoff();
                appraisal.appraise(in, now);
            }
        } else if (r.type.equals("mystery_opened")) {
            if (appraisalOn) {
                OccAppraisal.Input in = new OccAppraisal.Input().evidence(r.evidenceId).text(r.summary).intensity(.4);
                in.actual(0).expected(0).setup(); in.surprise = true;
                // setup alone does not create a body reaction; retain only a mild state update if needed.
            }
        }
    }

    private void appraiseExplicit(Ev e, long now) {
        String type = e.eventType == null ? "" : e.eventType.toLowerCase(Locale.ROOT);
        if (!type.equals("appraisal") && e.a("desirability") == null && e.a("expected") == null) return;
        if (e.a("desirability") == null && e.a("expected") == null && e.a("agency") == null) return;
        double actual = e.ad("desirability", 0), expected = e.ad("expected", 0);
        OccAppraisal.Input in = new OccAppraisal.Input().evidence(e.eventId).text(e.text)
                .person(e.a("person")).actual(actual).expected(expected)
                .agency(e.ad("agency", -.5)).personEval(e.ad("person_eval", e.ad("person_evaluation", 0)))
                .history(e.ad("shared_history", 0)).norm(e.ad("norm", 0))
                .intensity(e.ad("intensity", 1)).certainty(e.ad("certainty", .6));
        String kind = e.a("appraisal_kind") == null ? "" : e.a("appraisal_kind");
        if ("payoff".equals(kind) || "payoff".equals(type)) in.payoff();
        if ("setup".equals(kind) || "setup".equals(type)) in.setup();
        if (e.ab("prediction_hit", false)) in.hit();
        if (e.ab("prediction_miss", false)) in.miss();
        if (e.ab("correction", false) || type.equals("retract")) in.correction();
        if (e.ab("surprise", false)) in.surprised();
        OccAppraisal.Reading r = appraisal.appraise(in, now);
        if (type.equals("appraisal") && r.intensity >= .12) {
            if (alreadyReacted("appraisal:" + e.eventId)) return;
            Appraisal.Feeling feel = r.feeling();
            String anim = switch (feel.event()) {
                case "angry" -> "debate";
                case "disappointed", "sad", "worry" -> "emotional_silence";
                case "relief" -> "nod";
                case "surprise" -> "head_bob";
                default -> "realization";
            };
            emit(new Reaction("appraisal_" + r.dominant, e.a("person") == null ? "" : e.a("person"),
                    anim, "感情評価: " + r.dominant + " (" + round(r.intensity) + ")", Math.max(.55, Math.min(.9, r.intensity)), e.eventId, feel), now);
        }
    }

    private boolean alreadyReacted(String key) {
        if (reacted.containsKey(key)) return true;
        reacted.put(key, System.currentTimeMillis());
        if (reacted.size() > 128) reacted.remove(reacted.keySet().iterator().next());
        return false;
    }

    private void emit(Reaction r, long now) {
        pending.add(r); history.add(r);
        if (history.size() > 64) history.remove(0);
    }

    /** Extra highlights owned by the Phase 13 layers (existing world highlights are decorated separately). */
    List<Reaction> drainReactions(long now) {
        List<Reaction> out = new ArrayList<>(pending);
        pending.clear();
        return out;
    }

    /** Adds an OCC feeling to an existing Phase 11/12 world highlight without changing its animation. */
    Appraisal.Feeling feelingForHighlight(String type, String target, String summary, double priority, long now) {
        if (!appraisalOn) return Appraisal.Feeling.NONE;
        OccAppraisal.Reading r = appraisal.appraiseWorldHighlight(type, target, summary, priority, now);
        return r.feeling();
    }

    String promptContext(long now, long cap) {
        if (!narrativeOn) return "";
        return narrative.promptContext(now, cap);
    }

    String statsJson(long now) {
        OccAppraisal.Reading r = appraisal.current(now);
        return "{\"truth\":" + truth.summaryJson() + ",\"narrative\":" + narrative.statsJson()
                + ",\"emotion\":{\"dominant\":\"" + r.dominant + "\",\"intensity\":" + r.intensity
                + ",\"valence\":" + r.valence + ",\"arousal\":" + r.arousal + "}}";
    }

    private static String round(double v) { return String.format(Locale.ROOT, "%.2f", v); }
}
