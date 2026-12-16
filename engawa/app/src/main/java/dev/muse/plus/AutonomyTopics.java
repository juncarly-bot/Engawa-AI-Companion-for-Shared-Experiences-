package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import static dev.muse.plus.AutonomyText.clamp;

/**
 * M6 association and topic generation (research modules/topic_gen.py): grounded links to earlier shared
 * experiences (also across sessions and works), opinion angles, and original questions from persistent interests.
 * All text is produced on the device; nothing here calls a model.
 */
final class AutonomyTopics {
    private final AutonomyConfig c;
    private final AutonomyEmbedder embedder;
    int nextId = 1;

    AutonomyTopics(AutonomyConfig config, AutonomyEmbedder embedder) { c = config; this.embedder = embedder; }

    private String newId() { return String.format(Locale.ROOT, "th_assoc_%04d", nextId++); }

    private static String join(List<String> v) { return String.join(" ", v); }

    private static AutonomyTypes.Candidate cand(String id, String source, String topic, String text, String intent, String emotion,
                                                String anim, String priority) {
        var x = new AutonomyTypes.Candidate();
        x.id = id; x.source = source; x.topicKey = topic; x.text = text; x.intent = intent; x.emotion = emotion;
        x.animationHint = anim; x.interrupt = "false"; x.priority = priority;
        return x;
    }

    List<AutonomyTypes.Candidate> generate(AutonomyTypes.Packet p, List<AutonomyTypes.MemoryNode> recalled,
                                           List<AutonomyTypes.Interest> top, List<AutonomyTypes.Opinion> opinions, String session,
                                           String openQuestion, List<AutonomyTypes.Goal> goals) {
        if (!c.enable_topic_generation || p.privacyBlocked() || p.hudOscillation() || !p.meaningful()) return List.of();
        List<AutonomyTypes.Candidate> out = new ArrayList<>();
        Set<String> activeKeys = new LinkedHashSet<>(p.entities());
        activeKeys.addAll(p.topics());
        Map<String, AutonomyTypes.Interest> interestMap = new java.util.LinkedHashMap<>();
        for (var n : top) interestMap.put(n.topic, n);
        Set<String> goalTopics = new LinkedHashSet<>();
        for (var g : goals) if ("ACTIVE".equals(g.status)) goalTopics.add(g.topic);
        float[] obsEmb = embedder.encode(p.work() + " " + join(p.topics()) + " " + join(p.entities()) + " " + AutonomyText.head(p.observation(), 160));

        double bestScore = 0; AutonomyTypes.MemoryNode bestMem = null; String bestAnchor = ""; boolean bestCross = false; double bestSyn = 0;
        for (var mem : recalled) {
            if (mem.sessionId.equals(session) && p.tSec() - mem.tSec < 120.0) continue;
            Set<String> memKeys = new LinkedHashSet<>(mem.entities);
            memKeys.addAll(mem.topics);
            Set<String> shared = new TreeSet<>(AutonomyText.CODE_POINT_ORDER);
            for (String k : activeKeys) if (memKeys.contains(k)) shared.add(k);
            float[] memEmb = embedder.encode(mem.work + " " + join(mem.topics) + " " + join(mem.entities) + " " + AutonomyText.head(mem.text, 160));
            double sim = Math.max(0.0, AutonomyEmbedder.cosine(obsEmb, memEmb));
            if (shared.isEmpty() && sim < c.semantic_assoc_min_sim) continue;
            boolean cross = !mem.sessionId.equals(session);
            double nonTrivial = cross && shared.isEmpty() && sim >= c.semantic_assoc_min_sim ? .16 : 0.0;
            double syn = 0.0;
            Set<String> bridge = !shared.isEmpty() ? shared : !memKeys.isEmpty() ? memKeys : activeKeys;
            for (String bk : bridge) {
                var node = interestMap.get(bk);
                if (node != null) syn = Math.max(syn, c.m5_m6_synergy_weight * (node.strength * (1.0 - .55 * node.satiation)));
                if (goalTopics.contains(bk)) syn = Math.max(syn, c.m5_m6_synergy_weight * .9);
            }
            String anchor = !shared.isEmpty() ? ((TreeSet<String>) shared).first()
                    : !mem.topics.isEmpty() ? mem.topics.get(0) : !p.topics().isEmpty() ? p.topics().get(0)
                    : !mem.work.isEmpty() ? mem.work : "記憶";
            double rank = .45 * sim + (shared.isEmpty() ? 0 : .25) + (cross ? .20 : 0) + nonTrivial + syn;
            if (bestMem == null || rank > bestScore) { bestScore = rank; bestMem = mem; bestAnchor = anchor; bestCross = cross; bestSyn = syn; }
        }
        if (bestMem != null) {
            var mem = bestMem;
            String snippet = AutonomyText.rstrip(AutonomyText.head(mem.text, 24), "、。");
            boolean overlap = false;
            for (String k : activeKeys) if (mem.entities.contains(k) || mem.topics.contains(k)) { overlap = true; break; }
            String text = bestCross && !overlap ? "以前の「" + snippet + "」とどこか響き合いますわね。今回の" + bestAnchor + "も似た気配を感じますの。"
                    : bestCross ? "前にも「" + snippet + "」がありましたわよね。今回の" + bestAnchor + "とつながる気がいたしますの。"
                    : "先ほどの「" + snippet + "」を思い出すと、" + bestAnchor + "の見え方が少し変わりますわね。";
            var x = cand(newId(), "association", "assoc:" + bestAnchor, text, "association", "curious", "explain", "normal");
            x.urge = clamp((bestCross ? .64 : .50) + bestSyn);
            x.memoryRelevance = bestCross ? .92 : .74;
            x.novelty = clamp((bestCross ? .80 : .60) + .4 * bestSyn);
            x.timing = .58;
            x.informationGap = !openQuestion.isEmpty() ? .58 : clamp(.36 + .5 * bestSyn);
            x.expectedImpact = clamp((bestCross ? .74 : .54) + bestSyn);
            x.urgency = .36; x.coherence = .88;
            x.entities = new ArrayList<>(List.of(bestAnchor)); x.memoryIds = new ArrayList<>(List.of(mem.id));
            out.add(x);
        }
        for (var op : opinions) {
            if (activeKeys.contains(op.topicKey) && "ACTIVE".equals(op.status) && op.confidence >= .48) {
                String basis = AutonomyText.rstrip(AutonomyText.head(op.basis, 26), "、。");
                String text, anim;
                if (op.stance < -.25) { text = op.subject + "の件は少し立ち止まって考えたいですわ。" + basis + "ですし。"; anim = "debate"; }
                else if (op.stance > .25) { text = op.subject + "は納得できるところがありますわね。" + basis + "ので。"; anim = "explain"; }
                else continue;
                var x = cand(newId(), "opinion", "op:" + op.topicKey, text, "opinion_form", "curious", anim, "normal");
                x.urge = clamp(.46 + .36 * op.confidence); x.memoryRelevance = .62; x.novelty = .72; x.timing = .52;
                x.informationGap = .40; x.expectedImpact = .75; x.urgency = .38; x.coherence = .86;
                x.entities = new ArrayList<>(List.of(op.subject)); x.opinionTopic = op.topicKey;
                x.memoryIds = new ArrayList<>(op.evidenceIds.subList(0, Math.min(2, op.evidenceIds.size())));
                out.add(x);
                break;
            }
        }
        for (var intr : top) {
            double eff = intr.strength * (1.0 - .55 * intr.satiation);
            if (activeKeys.contains(intr.topic) && eff >= .46 && !intr.seeded) {
                boolean goal = goalTopics.contains(intr.topic);
                String text, intent, anim;
                if (!openQuestion.isEmpty() || intr.infoGap >= .35 || goal) {
                    text = intr.topic + "の続き、どうしてこうなったのでしょうね？前の流れと照らして気になりますわ。"; intent = "question"; anim = "interesting";
                } else {
                    text = "ずっと追っていた" + intr.topic + "、今の展開でまた面白い表情が見えてきましたわね。"; intent = "association"; anim = "curious_lean";
                }
                double syn = c.m5_m6_synergy_weight * eff;
                var x = cand(newId(), "association", "intr:" + intr.topic, text, intent, "curious", anim, goal ? "normal" : "low");
                x.urge = clamp(.42 + .36 * eff + syn); x.memoryRelevance = goal ? .62 : .54;
                x.novelty = clamp(.68 * (1.0 - .35 * intr.satiation)); x.timing = .48;
                x.informationGap = clamp(intr.infoGap + (goal ? .20 : 0.0)); x.expectedImpact = clamp(.58 + syn);
                x.urgency = goal ? .32 : .25; x.coherence = .84; x.entities = new ArrayList<>(List.of(intr.topic));
                out.add(x);
                break;
            }
        }
        return out;
    }
}
