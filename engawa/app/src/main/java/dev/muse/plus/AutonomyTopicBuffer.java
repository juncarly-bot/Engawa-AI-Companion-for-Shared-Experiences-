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
 * M7 topic buffer (research modules/topic_buffer.py): deferred thoughts with a lifetime, dropped when the user asks
 * to avoid a topic (keyword or similar meaning) and offered again at a quiet moment or when the scene resonates.
 */
final class AutonomyTopicBuffer {
    private final AutonomyConfig c;
    private final AutonomyEmbedder embedder;
    final List<AutonomyTypes.StagedTopic> topics = new ArrayList<>();
    final Map<String, Double> surfaced = new LinkedHashMap<>();
    final Set<String> banned = new LinkedHashSet<>();
    double avoidUntil = -1e9;
    int nextId = 1;

    AutonomyTopicBuffer(AutonomyConfig config, AutonomyEmbedder embedder) { c = config; this.embedder = embedder; }

    int activeCount() {
        int n = 0;
        for (var t : topics) if ("STAGED".equals(t.status)) n++;
        return n;
    }

    List<AutonomyTypes.StagedTopic> staged() {
        List<AutonomyTypes.StagedTopic> out = new ArrayList<>();
        for (var t : topics) if ("STAGED".equals(t.status)) out.add(t);
        return out;
    }

    private boolean isBanned(String text, String key, List<String> entities) {
        if (banned.isEmpty()) return false;
        String blob = text + " " + key + " " + String.join(" ", entities);
        for (String kw : banned) {
            if (blob.contains(kw)) return true;
            if (AutonomyText.length(kw) >= 2 && embedder.cosine(blob, kw) >= c.semantic_ban_sim_max) return true;
        }
        return false;
    }

    int expire(double now, String session) {
        if (!c.enable_topic_buffer) return 0;
        int n = 0;
        for (var item : topics) {
            if (!"STAGED".equals(item.status)) continue;
            if (!item.sessionId.equals(session) && !item.crossSession || now > item.expiresTs) { item.status = "EXPIRED"; n++; }
        }
        return n;
    }

    AutonomyTypes.StagedTopic stage(AutonomyTypes.Candidate cand, double now, String session, String work, double priority,
                                    boolean privacy, boolean cross) {
        if (!c.enable_topic_buffer || privacy || cand.text.strip().isEmpty()) return null;
        if (isBanned(cand.text, cand.topicKey, cand.entities)) return null;
        Set<String> kw = AutonomyText.tokens(cand.topicKey + " " + String.join(" ", cand.entities));
        for (var existing : topics) {
            if (!"STAGED".equals(existing.status)) continue;
            if (existing.topicKey.equals(cand.topicKey)) {
                existing.priority = Math.max(existing.priority, clamp(priority));
                existing.deferCount++;
                existing.lastDeferredTs = now;
                if (priority >= existing.priority) existing.text = cand.text;
                return existing;
            }
            Set<String> old = new LinkedHashSet<>(existing.keywords);
            if (!kw.isEmpty() && !old.isEmpty()) {
                int inter = 0;
                for (String k : kw) if (old.contains(k)) inter++;
                int union = kw.size() + old.size() - inter;
                if (inter / (double) Math.max(1, union) >= .72) {
                    existing.priority = Math.max(existing.priority, clamp(priority));
                    existing.deferCount++;
                    existing.lastDeferredTs = now;
                    return existing;
                }
            }
        }
        Double last = surfaced.get(cand.topicKey);
        if (last != null && now - last < c.anti_repeat_fg_ttl_sec) return null;
        double ttl = cross ? c.topic_cross_session_ttl_sec : c.topic_ttl_sec;
        var item = new AutonomyTypes.StagedTopic();
        item.id = String.format(Locale.ROOT, "stg_%04d", nextId++);
        item.topicKey = cand.topicKey; item.text = cand.text; item.intent = "resurface"; item.entities = new ArrayList<>(cand.entities);
        List<String> sorted = new ArrayList<>(kw);
        sorted.sort(AutonomyText.CODE_POINT_ORDER);
        item.keywords = new ArrayList<>(sorted.subList(0, Math.min(24, sorted.size())));
        item.priority = clamp(priority); item.createdTs = now; item.expiresTs = now + ttl; item.sessionId = session; item.work = work;
        item.crossSession = cross; item.emotion = cand.emotion;
        item.animation = cand.animationHint == null || cand.animationHint.isEmpty() ? "explain" : cand.animationHint;
        item.opinionTopic = cand.opinionTopic; item.memoryIds = new ArrayList<>(cand.memoryIds); item.deferCount = 1; item.lastDeferredTs = now;
        topics.add(item);
        var st = staged();
        if (st.size() > c.max_staged_topics) {
            st.sort(Comparator.comparingDouble((AutonomyTypes.StagedTopic x) -> x.priority).thenComparingDouble(x -> x.createdTs));
            st.get(0).status = "DROPPED";
        }
        return item;
    }

    List<AutonomyTypes.Candidate> resurface(double now, String session, String work, Set<String> activeEntities, double quietGap,
                                            boolean busy, String context) {
        if (!c.enable_topic_buffer || busy || now < avoidUntil) return List.of();
        expire(now, session);
        float[] ctx = context.isEmpty() ? null : embedder.encode(context);
        List<AutonomyTypes.Candidate> out = new ArrayList<>();
        for (var item : staged()) {
            if (isBanned(item.text, item.topicKey, item.entities)) { item.status = "DROPPED"; continue; }
            if (now - item.lastDeferredTs < 15.0) continue;
            boolean sameWork = !work.isEmpty() && item.work.equals(work);
            boolean entity = false;
            for (String e : item.entities) if (activeEntities.contains(e)) { entity = true; break; }
            boolean semantic = false;
            if (ctx != null && !entity)
                semantic = AutonomyEmbedder.cosine(ctx, embedder.encode(item.work + " " + String.join(" ", item.entities) + " " + item.text)) >= .42;
            boolean resonance = entity || semantic;
            boolean quiet = quietGap >= c.resurface_quiet_gap_sec;
            if (!(resonance || quiet || sameWork && item.priority >= .62)) continue;
            double age = clamp((now - item.createdTs) / Math.max(1.0, item.expiresTs - item.createdTs));
            double life = clamp(Math.exp(-1.1 * age));
            double boost = resonance ? c.resurface_resonance_boost : quiet ? .14 : 0.0;
            double urge = clamp(item.priority * (.65 + .35 * life) + boost);
            String prefix = item.sessionId.equals(session) ? "さっき気になっていたのですが、" : "ふと思い出したのですが、";
            String text = item.text.startsWith("さっき") || item.text.startsWith("ふと") || item.text.startsWith("そういえば")
                    || item.text.startsWith("前に") ? item.text : prefix + item.text;
            var x = new AutonomyTypes.Candidate();
            x.id = "th_res_" + item.id; x.source = "staged_resurface"; x.topicKey = item.topicKey; x.text = AutonomyText.head(text, 82);
            x.intent = "resurface"; x.emotion = item.emotion == null || item.emotion.isEmpty() ? "curious" : item.emotion;
            x.animationHint = item.animation == null || item.animation.isEmpty() ? "explain" : item.animation;
            x.interrupt = "false"; x.priority = "normal"; x.urge = urge; x.memoryRelevance = resonance ? .82 : .62;
            x.novelty = clamp(.75 * life + .15); x.timing = quiet ? .88 : .72; x.informationGap = .45;
            x.expectedImpact = clamp(item.priority + .10); x.urgency = clamp(.30 + (1.0 - life) * .35);
            x.coherence = resonance || sameWork ? .86 : .62; x.entities = new ArrayList<>(item.entities);
            x.memoryIds = new ArrayList<>(item.memoryIds); x.stagedTopicId = item.id; x.opinionTopic = item.opinionTopic;
            out.add(x);
        }
        out.sort(Comparator.comparingDouble((AutonomyTypes.Candidate x) -> x.urge).reversed());
        return out.size() > 2 ? new ArrayList<>(out.subList(0, 2)) : out;
    }

    boolean ack(String id, double now) {
        if (id == null || id.isEmpty()) return false;
        for (var item : topics) {
            if (item.id.equals(id) && "STAGED".equals(item.status)) {
                item.status = "SURFACED"; item.surfacedTs = now; surfaced.put(item.topicKey, now);
                return true;
            }
        }
        return false;
    }

    int dropByKeyword(String keyword, Double now) {
        if (keyword.isEmpty()) return 0;
        banned.add(keyword);
        if (now != null) avoidUntil = Math.max(avoidUntil, now + c.avoid_directive_cooldown_sec);
        int dropped = 0;
        for (var item : topics) {
            if ("STAGED".equals(item.status) && (item.text.contains(keyword) || item.topicKey.contains(keyword)
                    || item.entities.contains(keyword) || embedder.cosine(item.text, keyword) >= c.semantic_ban_sim_max)) {
                item.status = "DROPPED";
                dropped++;
            }
        }
        return dropped;
    }
}
