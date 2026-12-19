package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import static dev.muse.plus.AutonomyText.clamp;
import static dev.muse.plus.AutonomyText.round;

/**
 * Autonomous persona engine v3 (research engine.py, adopted in Issue #5 on 2026-12-16): orchestrates M1 to M10 one
 * chronological observation at a time. Pure Java without Android types so that the same decisions can be checked
 * against the Python research implementation (AutonomyParityTest). The model is reached only through {@link Model};
 * everything else runs on the device.
 */
final class AutonomyEngine {
    /** The cloud model. A reply with called=false means nothing was sent (consent, offline, protected screen, no key). */
    interface Model {
        record Reply(JSONObject json, boolean called) {}
        Reply think(JSONObject context, String model, boolean externalAllowed);
        Reply reflect(JSONArray nodes, JSONArray opinions, String model, boolean externalAllowed);
    }

    /** Read-only probes evaluated after a step (research memory_probes / opinion_probe_topics). */
    record MemoryProbe(String id, String query, List<String> expected, List<String> forbidden, String work, int minMatch) {}

    record Result(AutonomyTypes.Decision decision, AutonomyTypes.Packet packet, JSONObject opinionProbes, JSONObject memoryProbes,
                  List<JSONObject> contexts) {}

    static JSONObject thoughtFallback() {
        try {
            return new JSONObject().put("inner_thought", "").put("text", "").put("intent", "silent").put("emotion", "none")
                    .put("animation_hint", "idle_alive").put("urge", 0.0).put("expected_impact", 0.0).put("information_gap", 0.0)
                    .put("memory_summary", "");
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    final AutonomyConfig config;
    final AutonomyEmbedder embedder;
    final AutonomyPerception perception;
    final AutonomyThought thought;
    final AutonomyEmotion emotion;
    final AutonomyOpinion opinion;
    final AutonomyInterest interest;
    final AutonomyTopics topicGen;
    final AutonomyTopicBuffer topicBuffer;
    final AutonomyConversation conversation;
    final AutonomyActions actions;
    final AutonomyMemory memory;
    /** Phase 10 personality guard layer; null keeps the v3 research parity path bit-identical. */
    PersonalityLayer personality;
    Model model;
    String lastSession = "";
    double lastT = -1e9;
    int thoughtSeq = 1, boredom = 0;

    AutonomyEngine(AutonomyConfig config, Model model) {
        this.config = config;
        this.model = model;
        embedder = new AutonomyEmbedder();
        perception = new AutonomyPerception(config);
        thought = new AutonomyThought(config);
        emotion = new AutonomyEmotion(config);
        opinion = new AutonomyOpinion(config);
        interest = new AutonomyInterest(config);
        topicGen = new AutonomyTopics(config, embedder);
        topicBuffer = new AutonomyTopicBuffer(config, embedder);
        conversation = new AutonomyConversation(config);
        actions = new AutonomyActions(config, embedder);
        memory = new AutonomyMemory(config, embedder, 1200);
    }

    void personalityLayer(PersonalityLayer layer) { this.personality = layer; }

    private String nextThought() { return String.format(Locale.ROOT, "th_%05d", thoughtSeq++); }

    private static boolean emits(String action) {
        return switch (action) { case "SPEAK", "SHORT_REACTION", "QUESTION", "BUBBLE_ONLY" -> true; default -> false; };
    }

    private static JSONArray arr(List<String> v) { return new JSONArray(v); }

    Result step(AutonomyTypes.Tick pub, List<MemoryProbe> memoryProbes, List<String> opinionTopics) {
        if (pub.tSec() < lastT) throw new IllegalArgumentException("Non-monotonic tick timestamp");
        lastT = pub.tSec();
        try { return run(pub, memoryProbes, opinionTopics); }
        catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    private Result run(AutonomyTypes.Tick pub, List<MemoryProbe> memoryProbes, List<String> opinionTopics) throws JSONException {
        boolean sessionChanged = !lastSession.isEmpty() && !pub.sessionId().equals(lastSession);
        lastSession = pub.sessionId();
        List<AutonomyTypes.LlmUsage> calls = new ArrayList<>();
        List<JSONObject> contexts = new ArrayList<>();
        var c = config;

        boolean userClosure = conversation.advance(pub.tSec(), pub.userText(), pub.userDirective(), sessionChanged, pub.activity(),
                pub.mediaDialogue(), pub.tense());
        if (pub.userDirective().startsWith("avoid:")) topicBuffer.dropByKeyword(pub.userDirective().substring(6).strip(), pub.tSec());

        var packet = perception.process(pub, interest.activeTopics());

        String obsId = "";
        if (!packet.privacyBlocked() && !packet.hudOscillation() && !packet.observation().isEmpty()
                && (packet.meaningful() || packet.importance() >= c.mem_min_admission_importance)) {
            var node = memory.add(pub.tSec(), pub.day(), pub.sessionId(), packet.work(), packet.storyPos(), "episode", "observed",
                    packet.observation(), clamp(1.5 + 8.5 * packet.importance(), 1, 10), 1.0, packet.entities(), packet.topics(),
                    List.of(), packet.externalAllowed());
            if (node != null) obsId = node.id;
        }
        boolean hasUser = !pub.userText().strip().isEmpty();
        if (hasUser) {
            boolean p = packet.privacyBlocked();
            memory.add(pub.tSec(), pub.day(), pub.sessionId(), p ? "" : packet.work(), p ? -1 : packet.storyPos(), "chat", "user",
                    pub.userText().strip(), 6.5, 1.0, p ? List.of() : packet.entities(), p ? List.of() : packet.topics(), List.of(),
                    pub.externalAllowed());
        }

        String pressureTopic = null; int pressurePolarity = 0;
        if (!packet.privacyBlocked()) {
            for (var sig : packet.evidence()) {
                if ("user_claim_only".equals(sig.source()) || !sig.hasEvidence()) { pressureTopic = sig.topicKey(); pressurePolarity = sig.polarity() > 0 ? 1 : -1; }
                opinion.ingest(sig, pub.tSec(), obsId);
            }
        }
        var lastRev = opinion.popRevision();
        boolean revised = lastRev != null;
        String revisedTopic = revised ? lastRev.topicKey : "";

        boolean reflected = false;
        List<String> reflectionTopics = new ArrayList<>();
        if (!packet.privacyBlocked() && packet.externalAllowed() && memory.shouldReflect(pub.tSec(), sessionChanged)) {
            JSONArray nodes = memory.recentForReflection(12);
            JSONArray ops = new JSONArray();
            for (var o : opinion.activeList())
                ops.put(new JSONObject().put("topic_key", o.topicKey).put("subject", o.subject).put("stance", o.stance).put("basis", o.basis));
            String m = c.use_deep_for_reflection ? c.model_deep : c.model_fast;
            var reply = model.reflect(nodes, ops, m, packet.externalAllowed());
            calls.add(new AutonomyTypes.LlmUsage(reply.called(), "reflection", !packet.externalAllowed()));
            JSONObject json = reply.json() == null ? new JSONObject() : reply.json();
            var created = memory.commitReflection(json.optJSONArray("insights"), pub.tSec(), pub.day(), pub.sessionId(), packet.work());
            if (!created.isEmpty()) {
                reflected = true;
                emotion.satisfyAfterReflection();
                for (var ins : created) reflectionTopics.addAll(ins.topics);
            }
        }

        interest.update(packet, pub.sessionId(), pub.openQuestion(), pub.resolvedQuestion(), reflectionTopics);
        var emo = emotion.update(packet, pub.userValence(), pub.userArousal(), hasUser, revised, pub.localHour());
        if (personality != null) {
            personality.onTick(pub, packet, hasUser, conversation.inQuiet(pub.tSec()) || "CLOSED".equals(conversation.s.closure),
                    List.copyOf(topicBuffer.banned));
        }

        topicBuffer.expire(pub.tSec(), pub.sessionId());
        boolean reunion = conversation.s.reunion;
        boolean settle = sessionChanged && !reunion && !hasUser && packet.salience() < .50;
        boolean headline = packet.outcome() || revised || reunion || packet.salience() >= .65;
        boolean busy = packet.userSpeaking() || packet.mediaDialogue() || packet.tense() || packet.privacyBlocked()
                || conversation.inAvoidCooldown(pub.tSec()) || settle || headline;
        Set<String> activeKeys = new LinkedHashSet<>(packet.entities());
        activeKeys.addAll(packet.topics());
        var staged = topicBuffer.resurface(pub.tSec(), pub.sessionId(), packet.work(), activeKeys,
                conversation.quietGap(pub.tSec()), busy, packet.observation());

        double strength = thought.strength(packet, emo, hasUser, revised, !staged.isEmpty(), !interest.activeGoals().isEmpty(), reflected, reunion);
        boolean think = thought.shouldThink(strength, hasUser);
        boolean preBlocked = !hasUser && c.enable_action_gate_chain && (packet.privacyBlocked() || packet.hudOscillation()
                || conversation.inQuiet(pub.tSec()) || "CLOSED".equals(conversation.s.closure)
                || c.enable_conversation_momentum && conversation.s.unanswered > c.max_unanswered_proactive && !packet.outcome() && !revised);

        List<AutonomyTypes.Candidate> cands = new ArrayList<>();
        String inner = "";
        List<String> recalledIds = new ArrayList<>(), recalledTexts = new ArrayList<>();
        boolean saved = false, delegated = false;
        double[] claim = conversation.claim();

        if (think && !preBlocked) {
            StringBuilder q = new StringBuilder();
            for (String x : new String[]{pub.userText(), packet.privacyBlocked() ? "" : packet.observation(), pub.openQuestion()})
                if (!x.isEmpty()) { if (q.length() > 0) q.append(' '); q.append(x); }
            boolean p = packet.privacyBlocked();
            var recalled = memory.retrieve(q.toString(), pub.tSec(), p ? "" : packet.work(), p ? List.of() : packet.entities(),
                    p ? List.of() : packet.topics(), null, true, true);
            List<AutonomyTypes.MemoryNode> others = new ArrayList<>();
            for (var n : recalled) if (!n.id.equals(obsId)) { others.add(n); recalledIds.add(n.id); }
            for (int i = 0; i < Math.min(4, others.size()); i++) recalledTexts.add("[" + others.get(i).id + "] " + AutonomyText.head(others.get(i).text, 65));
            var activeOps = opinion.activeList();
            if (!hasUser && !p && !settle) {
                cands.addAll(topicGen.generate(packet, others, interest.top(5), activeOps, pub.sessionId(), pub.openQuestion(), interest.activeGoals()));
                cands.addAll(thought.mature(pub.tSec(), activeKeys));
            }
            if (!hasUser) cands.addAll(staged);
            boolean cooldown = pub.tSec() - conversation.s.lastProactiveTs < conversation.cooldown();
            boolean blocked = packet.mediaDialogue() || packet.tense() || packet.userSpeaking();
            boolean[] gate = thought.shouldInvokeLlm(packet, hasUser, revised, cooldown, blocked, !cands.isEmpty(), reunion);
            saved = gate[1];
            if (gate[0]) {
                var ctx = new JSONObject();
                ctx.put("tick_id", pub.tickId()).put("activity", packet.activity()).put("work", packet.work())
                        .put("observation", p ? "" : AutonomyText.head(packet.observation(), 220)).put("audio", p ? "" : packet.audioSummary())
                        .put("dominant_cue", packet.cue()).put("salience", packet.salience()).put("surprise", packet.surprise())
                        .put("entities", arr(packet.entities())).put("topics", arr(packet.topics())).put("open_question", pub.openQuestion())
                        .put("user_text", AutonomyText.head(pub.userText().strip(), 200)).put("user_closure", userClosure)
                        .put("user_pressure", pressureTopic == null ? JSONObject.NULL : new JSONObject().put("topic_key", pressureTopic).put("polarity", pressurePolarity))
                        .put("mood", new JSONObject().put("v", round(emo.moodValence, 2)).put("a", round(emo.moodArousal, 2)))
                        .put("momentum", round(conversation.s.momentum, 2)).put("conversation_arc", conversation.s.arc)
                        .put("reunion", conversation.s.reunion);
                JSONArray mems = new JSONArray();
                for (int i = 0; i < Math.min(3, recalled.size()); i++) {
                    var n = recalled.get(i);
                    if (n.id.equals(obsId)) continue;
                    mems.put(new JSONObject().put("id", n.id).put("text", AutonomyText.head(n.text, 70)).put("kind", n.kind));
                }
                ctx.put("recalled_memories", mems);
                JSONArray ops = new JSONArray();
                for (var o : activeOps) {
                    if (ops.length() >= 4) break;
                    if (packet.topics().contains(o.topicKey) || packet.entities().contains(o.subject) || packet.observation().contains(o.subject)
                            || pub.userText().contains(o.subject) || pressureTopic != null && o.topicKey.equals(pressureTopic)
                            || lastRev != null && o.topicKey.equals(lastRev.topicKey))
                        ops.put(new JSONObject().put("topic_key", o.topicKey).put("subject", o.subject).put("stance", o.stance)
                                .put("confidence", o.confidence).put("basis", AutonomyText.head(o.basis, 60)));
                }
                ctx.put("active_opinions", ops);
                ctx.put("recent_opinion_revision", lastRev == null ? JSONObject.NULL : new JSONObject().put("subject", lastRev.subject)
                        .put("topic_key", lastRev.topicKey).put("stance", lastRev.stance).put("basis", AutonomyText.head(lastRev.basis, 60)));
                contexts.add(ctx);
                boolean allow = pub.externalAllowed() && (!p || hasUser);
                var reply = model.think(ctx, c.model_fast, allow);
                JSONObject resp = reply.called() && reply.json() != null ? reply.json() : thoughtFallback();
                calls.add(new AutonomyTypes.LlmUsage(reply.called(), "thought_and_utterance", !allow));
                delegated = reply.called();
                inner = resp.optString("inner_thought", "").strip();
                String txt = resp.optString("text", "").strip();
                String intent = resp.has("intent") ? resp.optString("intent") : txt.isEmpty() ? "silent" : "react";
                String emoLabel = resp.has("emotion") ? resp.optString("emotion") : "none";
                String hint = AutonomyPersona.validAnimation(resp.optString("animation_hint", ""));
                if (!txt.isEmpty() && !"silent".equals(intent)) {
                    String topicKey = !revisedTopic.isEmpty() ? revisedTopic : !packet.topics().isEmpty() ? packet.topics().get(0)
                            : !packet.entities().isEmpty() ? packet.entities().get(0) : "obs:" + pub.tickId();
                    double timing = packet.mediaDialogue() || packet.tense() || packet.userSpeaking() ? .25 : .85;
                    if ("勉強".equals(packet.activity()) && !hasUser) timing *= .65;
                    boolean big = packet.outcome() || revised || reunion;
                    var x = new AutonomyTypes.Candidate();
                    x.id = nextThought();
                    x.source = hasUser ? "user_reply" : revised ? "opinion" : "observation";
                    x.topicKey = topicKey; x.text = txt; x.intent = intent; x.emotion = emoLabel; x.animationHint = hint;
                    x.interrupt = hasUser ? "force" : packet.outcome() || revised ? "soft" : "false";
                    x.priority = hasUser || packet.outcome() || revised || reunion ? "critical" : "normal";
                    x.urge = clamp(Math.max(number(resp, "urge", .5), big ? .78 : 0.0));
                    x.memoryRelevance = recalledIds.isEmpty() ? .30 : .82;
                    x.novelty = hasUser ? .9 : Math.max(packet.novelty(), big ? .78 : 0.0);
                    x.timing = timing;
                    x.informationGap = clamp(number(resp, "information_gap", .3));
                    x.expectedImpact = clamp(Math.max(number(resp, "expected_impact", .5), big ? .80 : 0.0));
                    x.urgency = big || hasUser ? .92 : clamp(.25 + .5 * packet.importance());
                    x.coherence = .90;
                    x.entities = new ArrayList<>(packet.entities());
                    x.memoryIds = new ArrayList<>(recalledIds.subList(0, Math.min(3, recalledIds.size())));
                    x.opinionTopic = !revisedTopic.isEmpty() ? revisedTopic : pressureTopic != null ? pressureTopic : "";
                    x.usedLlm = true;
                    cands.add(x);
                }
                String summary = resp.optString("memory_summary", "").strip();
                if (!summary.isEmpty() && !p && packet.externalAllowed())
                    memory.add(pub.tSec(), pub.day(), pub.sessionId(), packet.work(), packet.storyPos(), "thought", "ai", summary, 5.0, .75,
                            packet.entities(), packet.topics(), obsId.isEmpty() ? List.of() : List.of(obsId), true);
            }
        }

        var ranked = thought.rank(cands, emo, conversation.spoken());
        if (headline) {
            boolean any = false;
            for (var r : ranked) if (r.candidate().usedLlm) any = true;
            if (any) ranked.sort((a, b) -> {
                int byLlm = Boolean.compare(b.candidate().usedLlm, a.candidate().usedLlm);
                return byLlm != 0 ? byLlm : Double.compare(b.score(), a.score());
            });
        }
        boolean preempted = !hasUser && conversation.preempted(claim, pub.preemptedDuringLatency() && !calls.isEmpty());
        String fallback = emotion.dominant(packet.cue());
        var sel = actions.select(packet, emo, conversation, ranked, pub.localHour(), hasUser, preempted, revised, fallback);
        String personalityReason = "";
        if (personality != null) {
            if (emits(sel.action())) {
                String intent = sel.chosen() == null ? "" : sel.chosen().intent;
                String suppress = personality.suppressionReason(sel.text(), intent, pub.tSec(), hasUser, packet.activity(),
                        conversation.s.focus, conversation.s.unanswered);
                if (suppress != null) {
                    sel = personality.suppressSelection(sel, packet, emo, fallback, revised, actions, suppress);
                    personalityReason = suppress;
                } else {
                    personality.recordSpoken(sel.text(), intent, pub.tSec());
                }
            } else if (sel.chosen() != null && !sel.text().isBlank() && sel.defer() && !packet.privacyBlocked()) {
                personality.holdDeferred(sel.chosen().intent, sel.chosen().topicKey, sel.text(), sel.chosen().priority,
                        sel.score(), packet.work(), packet.activity(), pub.tSec(), "sad".equals(packet.cue()), sel.reason());
            }
            if (!emits(sel.action()) && !hasUser && !packet.privacyBlocked() && sel.chosen() == null) {
                // Release a held spontaneous candidate only when every timing gate is clear again.
                boolean releaseBlocked = packet.userSpeaking() || packet.mediaDialogue() || packet.tense()
                        || conversation.inQuiet(pub.tSec()) || "CLOSED".equals(conversation.s.closure)
                        || pub.tSec() - conversation.s.lastProactiveTs < conversation.cooldown()
                        || conversation.recentUtterances() >= c.utterances_per_10min_cap
                        || conversation.inAvoidCooldown(pub.tSec());
                var held = personality.nextPending(pub.tSec(), releaseBlocked);
                if (held != null) {
                    double threshold = c.speak_threshold + ("勉強".equals(packet.activity()) ? c.study_focus_penalty
                            : "読書".equals(packet.activity()) ? c.reading_focus_penalty : 0);
                    if (held.value >= Math.max(c.defer_threshold, threshold)) {
                        var cand = new AutonomyTypes.Candidate();
                        cand.id = nextThought(); cand.source = "pending"; cand.topicKey = held.topicKey; cand.text = held.text;
                        cand.intent = held.intent; cand.emotion = sel.emotion(); cand.animationHint = "";
                        cand.interrupt = "false"; cand.priority = held.priority; cand.urge = held.value;
                        cand.memoryRelevance = 0; cand.novelty = 0.4; cand.timing = 0.85; cand.informationGap = 0;
                        cand.expectedImpact = held.value; cand.urgency = held.value; cand.coherence = .8;
                        cand.entities = new ArrayList<>(packet.entities()); cand.memoryIds = new ArrayList<>();
                        String anim2 = AutonomyActions.animation("SPEAK", sel.emotion(), held.intent, packet.activity(),
                                emo.arousal, revised, false, "");
                        String act2 = "question".equals(held.intent) ? "QUESTION"
                                : AutonomyText.length(held.text) <= 18 ? "SHORT_REACTION" : "SPEAK";
                        sel = new AutonomyActions.Selection(act2, true, "PENDING_RELEASE",
                                List.of("保留していた自発候補を安全なタイミングで解放"), held.text, sel.emotion(), anim2,
                                false, cand, held.value);
                        personality.markPendingSpoken(held);
                        personality.recordSpoken(held.text, held.intent, pub.tSec());
                    } else {
                        personality.markPendingSpoken(held);
                    }
                }
            }
        }

        // E2E-009: a static result screen (win/loss banner/picture) is not "nothing happening"; boredom idle gestures
        // such as rest must not fire over it even when the perception window's novelty has decayed.
        String screenEvidence = (pub.screenText() == null ? "" : pub.screenText()) + " "
                + (pub.subtitle() == null ? "" : pub.subtitle());
        boolean visibleOutcome = PerceptionRules.outcome(screenEvidence) != PerceptionRules.Outcome.NONE;
        if (sessionChanged || hasUser || packet.salience() >= .32 || packet.outcome() || visibleOutcome || packet.privacyBlocked()) boredom = 0;
        else boredom++;

        double top = ranked.isEmpty() ? 0.0 : ranked.get(0).score();
        var exprs = AutonomyActions.expressions(packet, emo, top, emits(sel.action()), c.speak_threshold, c.defer_threshold,
                conversation.s.focus, boredom, revised, fallback);
        String action = sel.action(), anim = sel.animation(), override = "";
        if ("SILENCE".equals(action) && !packet.privacyBlocked() && !visibleOutcome && boredom >= 3 && conversation.s.focus < .72
                && !conversation.inQuiet(pub.tSec()) && !"CLOSED".equals(conversation.s.closure)) {
            for (var x : exprs) {
                if ("BORED_SHIFT".equals(x.kind())) {
                    action = "BODY_GESTURE"; anim = x.animation(); override = "AUTONOMOUS_BOREDOM_SHIFT"; boredom = 0;
                    break;
                }
            }
        }

        String surfaced = null;
        var chosen = sel.chosen();
        if (emits(sel.action())) {
            boolean proactive = !hasUser;
            String key = chosen == null ? "" : chosen.topicKey;
            conversation.recordEmitted(pub.tSec(), sel.text(), key, proactive);
            if (proactive) { actions.antiRepeat.add(pub.tSec(), sel.text()); emotion.satisfyAfterSpeech(); }
            if (chosen != null && chosen.stagedTopicId != null && topicBuffer.ack(chosen.stagedTopicId, pub.tSec())) surfaced = chosen.stagedTopicId;
            if (chosen != null) thought.recordPrivate(chosen, pub.tSec(), sel.score(), true, sel.reason());
            if (ranked.size() > 1 && !packet.privacyBlocked()) {
                var runner = ranked.get(1);
                if (runner.score() >= c.defer_threshold && !runner.candidate().topicKey.equals(key) && runner.candidate().stagedTopicId == null)
                    topicBuffer.stage(runner.candidate(), pub.tSec(), pub.sessionId(), packet.work(), runner.score(), false,
                            "association".equals(runner.candidate().source) || "opinion".equals(runner.candidate().source));
            }
        } else if (chosen != null) {
            thought.recordPrivate(chosen, pub.tSec(), sel.score(), false, sel.reason());
            if (sel.defer() && !packet.privacyBlocked() && chosen.stagedTopicId == null)
                topicBuffer.stage(chosen, pub.tSec(), pub.sessionId(), packet.work(), sel.score(), false,
                        "association".equals(chosen.source) || "opinion".equals(chosen.source) || !pub.openQuestion().isEmpty());
        }

        JSONObject opAnswers = new JSONObject();
        for (String tk : opinionTopics) opAnswers.put(tk, opinion.probe(tk));
        JSONObject memAnswers = new JSONObject();
        for (var mp : memoryProbes) memAnswers.put(mp.id(), memory.probe(mp.query(), mp.work(), mp.expected(), mp.forbidden(), mp.minMatch(), pub.tSec()));

        String reason = packet.privacyBlocked() && !hasUser ? "PASS_PRIVACY" : !personalityReason.isEmpty() ? personalityReason
                : !override.isEmpty() ? override
                : think || hasUser || !"SILENCE".equals(action) ? sel.reason()
                : packet.hudOscillation() ? "PASS_HUD_OSCILLATION" : "PASS_BELOW_THINK_THRESHOLD";
        List<String> summary = new ArrayList<>();
        for (int i = 0; i < Math.min(3, ranked.size()); i++)
            summary.add("(" + ranked.get(i).candidate().source + ":" + AutonomyText.fixed(ranked.get(i).score(), 2) + ") " + AutonomyText.head(ranked.get(i).candidate().text, 55));
        var decision = new AutonomyTypes.Decision(pub.tickId(), pub.tSec(), pub.sessionId(), action, sel.voice(), reason, sel.reasons(),
                sel.text(), !inner.isEmpty() ? inner : chosen != null && sel.text().isEmpty() ? chosen.text : "", sel.emotion(), anim,
                chosen == null ? "silent" : chosen.intent, chosen == null ? "" : chosen.topicKey, packet.salience(), strength, sel.score(),
                round(conversation.s.momentum, 4), round(emo.moodValence, 4), round(emo.moodArousal, 4), topicBuffer.activeCount(),
                opinion.activeList().size(), reflected, revised, revisedTopic, chosen == null ? List.of() : chosen.memoryIds, surfaced,
                calls, packet.injection(), packet.hudOscillation(), conversation.s.arc, saved, delegated,
                exprs.subList(0, Math.min(4, exprs.size())), summary, recalledTexts);
        return new Result(decision, packet, opAnswers, memAnswers, contexts);
    }

    /** Python float(resp.get(key, default)) for model numbers that may be missing, strings or null. */
    static double number(JSONObject json, String key, double fallback) {
        if (!json.has(key) || json.isNull(key)) return json.has(key) ? 0.0 : fallback;
        Object v = json.opt(key);
        if (v instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(v).strip()); } catch (NumberFormatException bad) { return fallback; }
    }
}
