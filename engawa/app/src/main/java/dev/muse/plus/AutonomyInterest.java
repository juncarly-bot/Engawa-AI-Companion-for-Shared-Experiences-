package dev.muse.plus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import static dev.muse.plus.AutonomyText.clamp;

/**
 * M5 autonomous interests and goals (research modules/interest.py): power-law (Ebbinghaus) retention, stability
 * growing with spaced re-encounters, satiation against obsessive repetition, and goals from open questions and
 * reflection.
 */
final class AutonomyInterest {
    private final AutonomyConfig c;
    final Map<String, AutonomyTypes.Interest> interests = new LinkedHashMap<>();
    final List<AutonomyTypes.Goal> goals = new ArrayList<>();
    int nextGoal = 1;
    Double lastT;

    AutonomyInterest(AutonomyConfig config) {
        c = config;
        for (String topic : AutonomyPersona.SEED_INTERESTS) {
            var n = new AutonomyTypes.Interest();
            n.topic = topic; n.strength = .46; n.infoGap = .15; n.sessions.add("seed"); n.seeded = true; n.stabilityHr = 72.0;
            interests.put(topic, n);
        }
    }

    static double effective(AutonomyTypes.Interest n) { return clamp(n.strength * (1.0 - .55 * n.satiation) + .28 * n.infoGap); }

    Set<String> activeTopics() {
        Set<String> out = new LinkedHashSet<>();
        if (!c.enable_interest_module) return out;
        for (var e : interests.entrySet()) if (e.getValue().strength >= .35 && e.getValue().satiation < .82) out.add(e.getKey());
        return out;
    }

    List<AutonomyTypes.Interest> top(int limit) {
        if (!c.enable_interest_module) return List.of();
        List<AutonomyTypes.Interest> all = new ArrayList<>(interests.values());
        all.sort(Comparator.comparingDouble(AutonomyInterest::effective).reversed());
        return all.size() > limit ? new ArrayList<>(all.subList(0, limit)) : all;
    }

    List<AutonomyTypes.Goal> activeGoals() {
        List<AutonomyTypes.Goal> out = new ArrayList<>();
        if (!c.enable_interest_module) return out;
        for (var g : goals) if ("ACTIVE".equals(g.status)) out.add(g);
        return out;
    }

    private static int learnedSessions(AutonomyTypes.Interest n) {
        int k = 0;
        for (String s : n.sessions) if (!"seed".equals(s)) k++;
        return k;
    }

    void update(AutonomyTypes.Packet p, String session, String openQuestion, String resolvedQuestion, List<String> reflectionTopics) {
        double t = p.tSec();
        if (!c.enable_interest_module) { lastT = t; return; }
        if (lastT != null && t > lastT) {
            double dtHr = Math.min((t - lastT) / 3600.0, 24.0 * 90.0);
            double sat = Math.pow(.5, dtHr / Math.max(.5, c.satiation_half_life_hr));
            double alpha = Math.max(1e-4, c.ebbinghaus_alpha), beta = clamp(c.ebbinghaus_beta, .10, 1.20);
            for (var n : interests.values()) {
                double retention = Math.pow(1.0 + alpha * dtHr / Math.max(1.0, n.stabilityHr), -beta);
                double floor = n.seeded ? .26 : learnedSessions(n) >= 2 ? .14 : .04;
                n.strength = Math.max(floor, floor + (n.strength - floor) * retention);
                n.infoGap = Math.max(0.0, n.infoGap * Math.pow(.5, dtHr / 36.0));
                n.satiation = clamp(n.satiation * sat);
            }
        }
        lastT = t;
        for (var g : goals) if ("ACTIVE".equals(g.status) && t > g.expiresTs) g.status = "EXPIRED";
        if (p.privacyBlocked() || p.hudOscillation()) return;

        List<String> refl = new ArrayList<>();
        for (String r : reflectionTopics) if (!r.isEmpty()) refl.add(r);
        var keys = new LinkedHashSet<String>(p.topics());
        keys.addAll(p.entities());
        keys.addAll(refl);
        List<String> observed = new ArrayList<>(keys);
        for (String key : observed) {
            if (key.isEmpty()) continue;
            var n = interests.get(key);
            if (n == null) {
                n = new AutonomyTypes.Interest();
                n.topic = key; n.strength = clamp(.34 + .25 * p.importance()); n.infoGap = openQuestion.isEmpty() ? .16 : .45;
                n.firstSeenTs = t; n.lastSeenTs = t; n.sessions.add(session); n.mentions = 1; n.stabilityHr = 24.0; n.satiation = .10;
                interests.put(key, n);
            } else {
                double gapHr = Math.max(0.0, (t - n.lastSeenTs) / 3600.0);
                boolean newSession = !n.sessions.contains(session);
                if (newSession || gapHr >= 2.0) {
                    n.stabilityHr = Math.min(24.0 * 180.0, n.stabilityHr * (1.0 + .55 * Math.log1p(gapHr + (newSession ? 6.0 : 0.0))));
                    n.satiation = clamp(n.satiation * .45);
                } else n.satiation = clamp(n.satiation + c.satiation_gain * (1.0 - .3 * n.satiation));
                double gain = c.interest_boost * (1.0 - .5 * n.satiation) + (newSession ? .12 : 0.0);
                n.strength = clamp(n.strength + gain);
                if (!openQuestion.isEmpty()) n.infoGap = clamp(n.infoGap + .28);
                n.lastSeenTs = t;
                n.sessions.add(session);
                n.mentions++;
            }
        }
        if (!openQuestion.isEmpty() && activeGoals().size() < 8) {
            String anchor = !observed.isEmpty() ? observed.get(0) : !p.work().isEmpty() ? p.work() : "shared";
            boolean exists = false;
            for (var g : goals) if ("ACTIVE".equals(g.status) && g.topic.equals(anchor) && "watch_for_resolution".equals(g.kind)) exists = true;
            if (!exists) goals.add(goal("watch_for_resolution", anchor, "疑問「" + AutonomyText.head(openQuestion, 32) + "」の答えを見届ける", .78, t, t + 86400.0 * 7));
        }
        for (int i = 0; i < Math.min(2, refl.size()); i++) {
            String topic = refl.get(i);
            if (activeGoals().size() >= 8) break;
            boolean exists = false;
            for (var g : goals) if ("ACTIVE".equals(g.status) && g.topic.equals(topic) && "share_association".equals(g.kind)) exists = true;
            if (!exists) goals.add(goal("share_association", topic, "内省で深まった「" + AutonomyText.head(topic, 24) + "」の気づきを自然な折に共有する", .68, t, t + 86400.0 * 14));
        }
        if (!resolvedQuestion.isEmpty()) {
            for (var g : goals) {
                if ("ACTIVE".equals(g.status) && "watch_for_resolution".equals(g.kind) && (resolvedQuestion.contains(g.topic) || observed.contains(g.topic))) {
                    g.status = "COMPLETED";
                    var n = interests.get(g.topic);
                    if (n != null) n.infoGap = .05;
                }
            }
        }
    }

    private AutonomyTypes.Goal goal(String kind, String topic, String description, double priority, double created, double expires) {
        var g = new AutonomyTypes.Goal();
        g.id = String.format(Locale.ROOT, "goal_%04d", nextGoal++); g.kind = kind; g.topic = topic; g.description = description;
        g.priority = priority; g.createdTs = created; g.expiresTs = expires;
        return g;
    }
}
