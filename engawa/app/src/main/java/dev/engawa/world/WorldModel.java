package dev.engawa.world;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight Java core of the Engawa Dynamic World Model (JDK standard library only).
 * Mirrors the Python reference for structured events: belief revision, causal candidates,
 * predictions, open questions and deliberation candidates.  Text cue extraction and the natural
 * language query parser are Python-side adapters; Android receives structured events and queries.
 */
public final class WorldModel {
    public static final long INF = 1_000_000_000_000_000L;
    public final String variant;
    public final EvidenceGraph graph = new EvidenceGraph();
    public final BeliefEngine beliefs = new BeliefEngine(graph);
    public final CausalEngine causal;
    public final PredictionEngine prediction;
    public final ForesightEngine foresight = new ForesightEngine();
    public final Map<String, Ev> events = new LinkedHashMap<>();
    public final List<Map<String, Object>> emitted = new ArrayList<>();
    public final boolean structuredRelated;
    public final boolean errorMemory;

    public WorldModel(String variant) {
        this.variant = variant.toLowerCase();
        String v = this.variant;
        BeliefEngine base = BeliefEngine.forVariant(v);
        beliefs.modeRule = base.modeRule; beliefs.decay = base.decay; beliefs.multiHypothesis = base.multiHypothesis;
        beliefs.evidenceDedup = base.evidenceDedup; beliefs.sourceReliability = base.sourceReliability; beliefs.contradiction = base.contradiction;
        beliefs.halfLifeMs = base.halfLifeMs;
        causal = CausalEngine.forVariant(v, graph, beliefs);
        prediction = PredictionEngine.forVariant(v, graph, beliefs);
        structuredRelated = !(v.equals("bm25") || v.equals("bm25_flat") || v.equals("flat"));
        errorMemory = v.equals("full");
    }

    public static long lng(Object v, long fallback) { return v instanceof Number n ? n.longValue() : fallback; }
    public static double dbl(Object v, double fallback) { return v instanceof Number n ? n.doubleValue() : fallback; }

    public List<Map<String, Object>> ingest(Ev ev) {
        if (allEventsContains(ev.eventId)) return new ArrayList<>();
        if (ev.sourceType == null || ev.sourceType.equals("unknown")) ev.sourceType = Ev.inferSourceType(ev.source);
        EvidenceGraph.Node node = graph.add(ev);
        events.put(ev.eventId, ev);
        List<Map<String, Object>> out = new ArrayList<>();
        out.addAll(beliefs.observe(ev, node));
        causal.observe(ev);
        prediction.observe(ev);
        foresight.observe(ev);
        emitted.addAll(out);
        return out;
    }

    private boolean allEventsContains(String id) { return events.containsKey(id); }

    public void ingestAll(List<Ev> evs) {
        List<Ev> sorted = new ArrayList<>(evs);
        sorted.sort((a, b) -> { int c = Long.compare(a.availableMs, b.availableMs); if (c != 0) return c; c = Long.compare(a.mediaMs, b.mediaMs); return c != 0 ? c : a.eventId.compareTo(b.eventId); });
        for (Ev ev : sorted) ingest(ev);
    }

    public BeliefEngine.Result currentBelief(String variable, long now, long cap) { return beliefs.current(variable, now, cap); }

    // ------------------------------------------------------------------ deliberation
    public static final class Cand {
        public String type, targetKey, summary, status = "hypothesis"; public double confidence, priority; public List<String> evidenceIds = new ArrayList<>();
        public String conversation, nonverbal, memorySummary, memoryKind = "hypothesis"; public int importance;
    }

    static String claimSpeaker(Ev e) {
        for (String k : new String[]{"speaker", "claimant", "person", "predictor", "actor"}) if (e.has(k) && !canon(e.a(k)).isEmpty()) return canon(e.a(k));
        return "";
    }

    static String canon(String s) { return s == null ? "" : s.trim(); }

    public List<Map<String, Object>> deliberation(long now, long cap) {
        List<Ev> visibleEvents = new ArrayList<>();
        for (Ev e : events.values()) if (e.availableMs <= now && e.mediaMs <= cap && !e.state.equals("retracted") && !e.state.equals("misrecognition")) visibleEvents.add(e);
        Map<String, Ev> evById = new LinkedHashMap<>();
        Set<String> visibleIds = new LinkedHashSet<>();
        for (Ev e : visibleEvents) { evById.put(e.eventId, e); visibleIds.add(e.eventId); }
        Set<String> retractedNow = beliefs.retractedIdsAt(now);
        List<Cand> cands = new ArrayList<>();

        class Adder {
            void add(String ctype, String subject, double confidence, String status, List<String> evidenceIds, String convo, String memSummary, String memKind, int importance, boolean reqConfirm, double priority, String targetKey) {
                List<String> evs = new ArrayList<>();
                for (String e : evidenceIds) if (e != null && visibleIds.contains(e) && !evs.contains(e)) evs.add(e);
                if (evs.isEmpty()) return;
                for (String e : evs) if (retractedNow.contains(e)) return;
                Cand c = new Cand();
                c.type = ctype; c.summary = subject; c.confidence = Math.max(0, Math.min(1, confidence)); c.status = status; c.evidenceIds = evs;
                c.conversation = convo; c.memorySummary = memSummary; c.memoryKind = memKind; c.importance = importance; c.priority = priority; c.targetKey = targetKey;
                c.nonverbal = ctype.equals("earlier_prediction_wrong") ? "thoughtful_pause" : ctype.equals("statement_action_contradiction") ? "head_tilt" : ctype.equals("possible_concealment") ? "curious_gaze" : ctype.equals("related_to_previous_event") ? "quiet_nod" : "thinking_pause";
                cands.add(c);
            }
        }
        Adder ad = new Adder();

        // 1) earlier prediction wrong
        if (errorMemory) {
            for (Map<String, Object> mem : prediction.recentErrors(now, 4)) {
                if (Boolean.TRUE.equals(mem.get("correct_direction"))) continue;
                String pid = String.valueOf(mem.get("prediction_id"));
                if (!visibleIds.contains(pid)) continue;
                String prop = String.valueOf(mem.get("proposition"));
                String resEv = mem.get("resolution_event_id") == null ? "" : String.valueOf(mem.get("resolution_event_id"));
                List<String> evs = new ArrayList<>(); evs.add(pid); if (visibleIds.contains(resEv)) evs.add(resEv);
                double prob = dbl(mem.get("probability"), 0.5); double actual = dbl(mem.get("actual"), 0);
                String at = actual >= 0.5 ? "起きた" : "起きなかった";
                ad.add("earlier_prediction_wrong", prop, 1.0, "confirmed_error", evs,
                        "さっきの『" + prop + "』の予想、外れちゃったね。" + at + "ってことみたい。",
                        "予想の誤り: 『" + prop + "』（確率" + String.format("%.2f", prob) + "、結果: " + at + "）", "prediction_error", 65,
                        false, 0.85, "prediction_error|" + pid);
            }
        }

        // 2) concealment cue: own retraction of a statement/claim
        for (Ev e : visibleEvents) {
            if (!e.eventType.equals("retraction")) continue;
            String targetId = e.retractsEventId;
            Ev target = targetId == null ? null : evById.get(targetId);
            if (target != null && (target.eventType.equals("statement") || target.eventType.equals("claim"))) {
                String speaker = claimSpeaker(e); if (speaker.isEmpty()) speaker = claimSpeaker(target);
                String topic = canon(target.a("topic")), claimed = canon(target.a("value"));
                BeliefEngine.Result cur = beliefs.current("topic:" + topic, now, cap);
                String curVal = cur.value != null ? cur.value : "（別の内容）";
                List<String> evs = new ArrayList<>(); evs.add(target.eventId); evs.add(e.eventId); if (!cur.evidenceIds.isEmpty()) evs.add(cur.evidenceIds.get(0));
                ad.add("possible_concealment", speaker + ":" + topic, 0.62, "hypothesis", evs,
                        speaker + "は" + topic + "について前は「" + claimed + "」と言っていたけど、今は話を戻したね。何か事情があるのかな？",
                        speaker + "が" + topic + "に関する発言（『" + claimed + "』）を撤回。現在は『" + curVal + "』。", "hypothesis_concealment", 62,
                        true, 0.7, "conceal_retract|" + speaker + "|" + topic);
            }
        }

        // 3) claims contradicted by current trusted belief
        for (Ev e : visibleEvents) {
            if (!(e.eventType.equals("statement") || e.eventType.equals("claim")) || !e.has("topic") || !e.has("value")) continue;
            String speaker = claimSpeaker(e); if (speaker.isEmpty()) continue;
            String topic = canon(e.a("topic")), claimed = canon(e.a("value"));
            BeliefEngine.Result cur = beliefs.current("topic:" + topic, now, cap);
            if (cur.value == null || cur.value.equals(claimed) || cur.confidence < 0.70) continue;
            if (!(cur.status.equals(BeliefEngine.OBSERVED) || cur.status.equals(BeliefEngine.CONFIRMED_FACT) || cur.status.equals(BeliefEngine.INFERRED))) continue;
            long curT = cur.transitionTime == null ? 0 : cur.transitionTime;
            if (curT <= e.mediaMs) {
                boolean later = false;
                for (String eid : cur.evidenceIds) { EvidenceGraph.Node n = graph.nodes.get(eid); if (n != null && n.eventTime > e.mediaMs) { later = true; break; } }
                if (!later) continue;
            }
            List<String> supportIds = new ArrayList<>();
            List<String> baseIds = !cur.independentIds.isEmpty() ? cur.independentIds : cur.evidenceIds;
            for (String eid : baseIds) { EvidenceGraph.Node n = graph.nodes.get(eid); if (n != null && n.eventTime >= e.mediaMs && supportIds.size() < 3) supportIds.add(eid); }
            if (supportIds.isEmpty()) continue;
            List<String> actionEvidence = new ArrayList<>();
            for (String eid : supportIds) { Ev se = evById.get(eid); if (se != null && se.eventType.equals("action")) { String sp = claimSpeaker(se); if (sp.isEmpty() || sp.equals("unknown") || sp.equals(speaker)) actionEvidence.add(eid); } }
            double posteriorClaimed = cur.posterior.getOrDefault(claimed, 0.0);
            List<String> evs = new ArrayList<>(); evs.add(e.eventId); evs.addAll(supportIds);
            if (!actionEvidence.isEmpty()) {
                ad.add("statement_action_contradiction", speaker + ":" + topic, Math.min(0.95, cur.confidence), "hypothesis", evs,
                        speaker + "は前は" + topic + "は" + claimed + "と言っていたけど、今の行動を見ると" + cur.value + "みたいだね。",
                        "発言と行動の矛盾: " + speaker + "は『" + topic + "は" + claimed + "』と発言後、『" + cur.value + "』を示す行動。", "contradiction_observation", 70,
                        true, 0.9, "stmt_action|" + speaker + "|" + topic + "|" + claimed + "|" + cur.value);
            } else {
                ad.add("possible_concealment", speaker + ":" + topic, Math.max(0.35, Math.min(0.85, cur.confidence * (1.0 - posteriorClaimed))), "hypothesis", evs,
                        speaker + "は" + topic + "について「" + claimed + "」と言っていたけど、別の観測では" + cur.value + "みたい。何か隠しているのかな？",
                        speaker + "の『" + topic + "は" + claimed + "』という主張は独立観測（" + cur.value + "）と矛盾。隠している可能性（未確認）。", "hypothesis_concealment", 58,
                        true, 0.65, "conceal|" + speaker + "|" + topic + "|" + claimed + "|" + cur.value);
            }
        }

        // 4) related to previous event / open hint
        if (structuredRelated) {
            List<ForesightEngine.Question> openHints = foresight.openQuestions(now, "hint");
            List<Ev> recent = new ArrayList<>();
            for (Ev e : visibleEvents) {
                for (String t : new String[]{"action", "dialogue", "observation", "confirmation", "statement", "claim", "location", "possession"}) if (e.eventType.equals(t)) { if (now - e.availableMs <= 600_000) recent.add(e); break; }
            }
            recent.sort((a, b) -> { int c = Long.compare(a.availableMs, b.availableMs); return c != 0 ? c : a.eventId.compareTo(b.eventId); });
            for (ForesightEngine.Question q : openHints) {
                if (q.availableMs > now) continue;
                Ev qe = evById.get(q.openedEventId); if (qe == null) continue;
                Set<String> qTokens = TextUtil.set(TextUtil.tokens(q.text));
                Set<String> qEnt = new LinkedHashSet<>(q.entityIds); if (!qe.entityIds.isEmpty()) qEnt.add(qe.entityIds.get(0));
                double bestScore = 0; Ev bestEv = null;
                for (Ev e : recent) {
                    if (e.eventId.equals(q.openedEventId) || e.mediaMs <= qe.mediaMs) continue;
                    Set<String> eTok = TextUtil.set(TextUtil.tokens(e.text));
                    int inter = 0; for (String t : qTokens) if (eTok.contains(t)) inter++;
                    double ov = qTokens.isEmpty() ? 0 : inter / (double) qTokens.size();
                    double sim = TextUtil.similarity(q.text, e.text);
                    Set<String> eEnt = new LinkedHashSet<>(e.entityIds);
                    for (String k : new String[]{"person", "place", "object", "hint"}) if (e.has(k)) eEnt.add(canon(e.a(k)));
                    int ei = 0; for (String x : qEnt) if (eEnt.contains(x)) ei++;
                    double entOv = qEnt.isEmpty() ? 0 : ei / (double) qEnt.size();
                    double score = 0.45 * sim + 0.35 * ov + 0.20 * entOv;
                    boolean explicit = q.relatedEventIds.contains(e.eventId) || e.has("related_to");
                    if (!explicit && (sim < 0.16 || (ov < 0.25 && entOv < 0.5))) continue;
                    if (bestEv == null || score > bestScore) { bestScore = score; bestEv = e; }
                }
                if (bestEv != null) {
                    ad.add("related_to_previous_event", q.text + "->" + bestEv.eventId, Math.max(0.3, Math.min(0.8, bestScore + 0.15)), "hypothesis",
                            List.of(q.openedEventId, bestEv.eventId),
                            "さっきの『" + q.text + "』の話、今の出来事とどこか繋がっている気がするよ。",
                            "関連候補: 伏線『" + q.text + "』と出来事。未回収の伏線として追跡中。", "association", 55, true, 0.6,
                            "related|" + q.openedEventId + "|" + bestEv.eventId);
                }
                break;
            }
        }

        // 5) cannot judge yet: unresolved / contested belief variables
        List<String> vars = new ArrayList<>(beliefs.variables());
        java.util.Collections.sort(vars);
        int addedVars = 0;
        for (String var : vars) {
            if (addedVars >= 3) break;
            String kind = var.contains(":") ? var.substring(0, var.indexOf(':')) : "";
            if (!(kind.equals("topic") || kind.equals("location") || kind.equals("possession") || kind.equals("emotion") || kind.equals("relation") || kind.equals("member_of"))) continue;
            BeliefEngine.Result res = beliefs.current(var, now, cap);
            if (res.evidenceIds.isEmpty()) continue;
            double maxPost = 0; for (double p : res.posterior.values()) maxPost = Math.max(maxPost, p);
            boolean unresolved = res.status.equals(BeliefEngine.UNRESOLVED) && res.evidenceIds.size() >= 2 && maxPost >= 0.2;
            double second = res.hypothesisProbs.size() > 1 ? res.hypothesisProbs.get(1) : 0.0;
            boolean contested = res.contested && res.value != null && (res.confidence - second) < 0.25;
            if (!(unresolved || contested)) continue;
            List<String> evs = !res.independentIds.isEmpty() ? res.independentIds : res.evidenceIds;
            ad.add("cannot_judge_yet", var, 0.5, "open", evs, "今のところ情報が割れていて判断できないみたい。もう少し様子を見よう。",
                    "保留中の問い: " + var + "。証拠が揃うまで断定しない。", "open_question", 50, false, 0.55, "cannot_judge|" + var);
            addedVars++;
        }
        Set<String> retracted = beliefs.retractedIdsAt(now);
        List<CausalEngine.EvalEdge> cev = causal.evaluate(now, cap, retracted);
        CausalEngine.EvalEdge bestCausal = null;
        for (CausalEngine.EvalEdge e : cev) if (e.status.equals("candidate") && e.posterior >= 0.3 && (bestCausal == null || e.posterior > bestCausal.posterior)) bestCausal = e;
        if (bestCausal != null) {
            ad.add("cannot_judge_yet", "causal", 0.5, "open", bestCausal.evidenceIds, "因果の候補はまだ判断できないね。", "因果保留（候補）。", "open_question", 55, false, 0.6, "cannot_judge_causal|" + bestCausal.candidateId);
        }
        List<ForesightEngine.Question> openHints = foresight.openQuestions(now, "hint");
        if (!openHints.isEmpty()) {
            ForesightEngine.Question q = openHints.get(0);
            if (now >= q.availableMs) ad.add("cannot_judge_yet", q.text, 0.5, "open", List.of(q.openedEventId), "『" + q.text + "』が何を意味するのかは、まだ判断できないね。",
                    "未回収の伏線: 『" + q.text + "』。回収まで保留。", "open_question", 52, false, 0.5, "cannot_judge_hint|" + q.questionId);
        }

        Map<String, Cand> dedup = new LinkedHashMap<>();
        for (Cand c : cands) {
            String k = c.type + "||" + c.targetKey;
            Cand prev = dedup.get(k);
            if (prev == null || c.priority > prev.priority) dedup.put(k, c);
        }
        List<Cand> ranked = new ArrayList<>(dedup.values());
        ranked.sort((a, b) -> { int c = Double.compare(b.priority, a.priority); if (c != 0) return c; c = a.type.compareTo(b.type); return c != 0 ? c : a.targetKey.compareTo(b.targetKey); });
        if (ranked.size() > 12) ranked = ranked.subList(0, 12);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Cand c : ranked) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", c.type); m.put("target_key", c.targetKey); m.put("confidence", c.confidence); m.put("priority", c.priority);
            m.put("evidence_ids", c.evidenceIds); m.put("spoiler_safe", true);
            Map<String, Object> conv = new LinkedHashMap<>(); conv.put("text", c.conversation); m.put("conversation", conv);
            Map<String, Object> nv = new LinkedHashMap<>(); nv.put("type", c.nonverbal); m.put("nonverbal", nv);
            Map<String, Object> mem = new LinkedHashMap<>(); mem.put("summary", c.memorySummary); mem.put("importance", c.importance); mem.put("kind", c.memoryKind); m.put("memory", mem);
            out.add(m);
        }
        return out;
    }
}
