package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static dev.muse.plus.AutonomyText.clamp;
import static dev.muse.plus.AutonomyText.round;

/**
 * M2 thought and speech separation (research modules/thought.py): thinking strength, the local-first model-call
 * gate, eight-dimension scoring with value of information, private unspoken thoughts and their incubation.
 */
final class AutonomyThought {
    record Private(double tSec, String id, String source, String topicKey, String text, double score, boolean spoken,
                   String reason) {}

    static final class Incubating {
        String topicKey; AutonomyTypes.Candidate candidate; int support; double maturation, createdTs, updatedTs, expiresTs;
    }

    private final AutonomyConfig c;
    final ArrayDeque<Private> privateThoughts = new ArrayDeque<>();
    final Map<String, Incubating> incubation = new LinkedHashMap<>();
    private static final int MAX_PRIVATE = 300, MAX_INCUBATION = 16;

    AutonomyThought(AutonomyConfig config) { c = config; }

    double strength(AutonomyTypes.Packet p, AutonomyTypes.DriveState e, boolean userText, boolean revised, boolean staged,
                    boolean goal, boolean reflected, boolean reunion) {
        if (userText) return 1.0;
        if (p.privacyBlocked() || p.hudOscillation()) return 0.0;
        double drive = .30 * e.curiosity + .25 * e.expression + .20 * e.affinity + .25 * e.reflection;
        double raw = .46 * p.salience() + .12 * p.surprise() + .22 * drive + (p.burstFired() ? .10 : 0) + (revised ? .28 : 0)
                + (reunion ? .26 : 0) + (staged ? .14 : 0) + (goal ? .06 : 0) + (reflected ? .10 : 0);
        double damped = raw * (1.0 - c.fatigue_think_damp * e.fatigue);
        return round(clamp(damped, 0, 1), 4);
    }

    boolean shouldThink(double strength, boolean userText) {
        if (userText) return true;
        if (!c.enable_thought_separation) return strength > .08;
        return strength >= c.think_threshold;
    }

    /** {call the model, the gate saved a call}. */
    boolean[] shouldInvokeLlm(AutonomyTypes.Packet p, boolean userText, boolean revised, boolean cooldown, boolean blocked,
                              boolean localCandidates, boolean reunion) {
        if (userText || revised || reunion) return new boolean[]{true, false};
        if (p.privacyBlocked() || p.hudOscillation() || !p.meaningful()) return new boolean[]{false, false};
        if (!c.enable_thought_separation || !c.enable_api_suppression_gate) return new boolean[]{p.salience() >= .28, false};
        boolean highVoi = p.outcome() || p.salience() >= c.local_llm_salience_min
                || p.surprise() >= .45 && p.importance() >= .35 || !p.evidence().isEmpty();
        if (!highVoi) return new boolean[]{false, p.salience() >= .28};
        if (cooldown && !p.outcome() && p.salience() < .72) return new boolean[]{false, true};
        if (blocked && !p.outcome() && p.salience() < .62 && localCandidates) return new boolean[]{false, true};
        return new boolean[]{true, false};
    }

    private void prune(double now) { incubation.values().removeIf(v -> now > v.expiresTs); }

    void incubate(AutonomyTypes.Candidate cand, double now) {
        double ttl = 1200.0;
        prune(now);
        Incubating existing = incubation.get(cand.topicKey);
        if (existing != null) {
            existing.support++;
            existing.maturation = clamp(1.0 - Math.exp(-.65 * existing.support));
            existing.updatedTs = now;
            existing.expiresTs = Math.max(existing.expiresTs, now + ttl);
            if (cand.urge >= existing.candidate.urge) existing.candidate = cand;
            return;
        }
        Incubating entry = new Incubating();
        entry.topicKey = cand.topicKey; entry.candidate = cand; entry.support = 1;
        entry.maturation = clamp(1.0 - Math.exp(-.65)); entry.createdTs = now; entry.updatedTs = now; entry.expiresTs = now + ttl;
        incubation.put(cand.topicKey, entry);
        if (incubation.size() > MAX_INCUBATION) {
            String oldest = null; double best = Double.POSITIVE_INFINITY;
            for (var e : incubation.entrySet()) if (e.getValue().updatedTs < best) { best = e.getValue().updatedTs; oldest = e.getKey(); }
            incubation.remove(oldest);
        }
    }

    List<AutonomyTypes.Candidate> mature(double now, Set<String> activeKeys) {
        if (!c.enable_thought_separation) return List.of();
        prune(now);
        List<AutonomyTypes.Candidate> out = new ArrayList<>();
        for (Incubating item : incubation.values()) {
            if (item.support < 2 || now - item.updatedTs < 12.0) continue;
            AutonomyTypes.Candidate cand = item.candidate;
            if (!activeKeys.isEmpty()) {
                boolean hit = activeKeys.contains(cand.topicKey);
                for (String e : cand.entities) if (activeKeys.contains(e)) hit = true;
                if (!hit) continue;
            }
            double boost = c.incubation_boost * item.maturation;
            AutonomyTypes.Candidate m = cand.copy();
            m.id = cand.id + "_mat";
            m.urge = clamp(cand.urge + boost);
            m.memoryRelevance = clamp(cand.memoryRelevance + .5 * boost);
            m.timing = clamp(cand.timing + .08);
            m.expectedImpact = clamp(cand.expectedImpact + .5 * boost);
            m.coherence = clamp(cand.coherence + .06);
            m.usedLlm = false;
            out.add(m);
        }
        return out.size() > 2 ? new ArrayList<>(out.subList(0, 2)) : out;
    }

    double voi(AutonomyTypes.Candidate cand, double novelty) {
        return clamp(.32 * novelty + .28 * clamp(cand.expectedImpact) + .22 * clamp(cand.informationGap) + .18 * clamp(cand.memoryRelevance));
    }

    double score(AutonomyTypes.Candidate cand, AutonomyTypes.DriveState e, List<String> spoken) {
        if ("user_reply".equals(cand.source)) return .99;
        double repetition = 0.0;
        for (int i = Math.max(0, spoken.size() - 16); i < spoken.size(); i++) repetition = Math.max(repetition, AutonomyText.jaccard(cand.text, spoken.get(i)));
        double nov = Math.min(clamp(cand.novelty), clamp(1.0 - repetition));
        double w = Math.max(1e-6, c.w_urge + c.w_memory + c.w_novelty + c.w_timing + c.w_info_gap + c.w_impact + c.w_urgency + c.w_coherence);
        double raw = (c.w_urge * clamp(cand.urge) + c.w_memory * clamp(cand.memoryRelevance) + c.w_novelty * nov
                + c.w_timing * clamp(cand.timing) + c.w_info_gap * clamp(cand.informationGap) + c.w_impact * clamp(cand.expectedImpact)
                + c.w_urgency * clamp(cand.urgency) + c.w_coherence * clamp(cand.coherence)) / w;
        double blended = .85 * raw + .15 * Math.sqrt(Math.max(0.0, voi(cand, nov) * clamp(cand.timing)));
        if (c.enable_emotion_dynamics) blended *= 1.0 - c.fatigue_speak_damp * e.fatigue;
        return round(clamp(blended, 0, 1), 4);
    }

    List<AutonomyTypes.Scored> rank(List<AutonomyTypes.Candidate> cands, AutonomyTypes.DriveState e, List<String> spoken) {
        List<AutonomyTypes.Scored> out = new ArrayList<>();
        for (var cand : cands) if (!cand.text.strip().isEmpty()) out.add(new AutonomyTypes.Scored(cand, score(cand, e, spoken)));
        out.sort(Comparator.comparingDouble(AutonomyTypes.Scored::score).reversed());
        return out;
    }

    void recordPrivate(AutonomyTypes.Candidate cand, double t, double score, boolean spoken, String reason) {
        privateThoughts.addLast(new Private(t, cand.id, cand.source, cand.topicKey, cand.text, score, spoken, reason));
        while (privateThoughts.size() > MAX_PRIVATE) privateThoughts.removeFirst();
        if (!spoken && score >= c.defer_threshold * .85) incubate(cand, t);
        else if (spoken) incubation.remove(cand.topicKey);
    }
}
