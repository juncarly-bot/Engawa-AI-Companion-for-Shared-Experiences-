package dev.muse.plus;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Saves and restores the whole state of the v3 engine as one JSON document (Store narrative row "autonomy:v3"), so
 * that mood, drives, opinions with their history, interests, staged topics, conversation arc and the engine's memory
 * survive an app restart and offline periods. Restoring and continuing gives the same decisions as an uninterrupted
 * run (AutonomyStateTest). Embeddings and token sets are rebuilt from the stored text instead of being saved.
 */
final class AutonomyState {
    static final int VERSION = 1;

    /**
     * What may be written to storage. screenText: memories made from the screen (episodes, and the persona's thoughts
     * and insights about them) plus the perception history; with the app's default settings this is off, because
     * Engawa does not keep the screen's own text. Without it, the persona's short-lived lines that may quote the screen
     * (incubated and deferred thoughts, recent remarks for repetition checks) are not written either; they expire within
     * minutes anyway. chat: what the user typed (the existing "会話を端末に保存する").
     * FULL is for tests that check exact continuation.
     */
    record Retention(boolean screenText, boolean chat) {
        static final Retention FULL = new Retention(true, true);
    }

    private static boolean kept(AutonomyTypes.MemoryNode n, Retention r) {
        return "chat".equals(n.kind) ? r.chat() : r.screenText();
    }

    private static JSONArray list(List<String> v) { return new JSONArray(v); }
    private static JSONArray list(Set<String> v) { return new JSONArray(new ArrayList<>(v)); }
    private static List<String> strings(JSONArray a) {
        List<String> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) out.add(a.optString(i));
        return out;
    }
    private static Object nul(Object v) { return v == null ? JSONObject.NULL : v; }
    private static String str(JSONObject o, String k) { return o.isNull(k) ? null : o.optString(k); }
    private static Double dbl(JSONObject o, String k) throws JSONException { return o.isNull(k) ? null : o.getDouble(k); }

    static JSONObject candidate(AutonomyTypes.Candidate c) throws JSONException {
        return new JSONObject().put("id", c.id).put("source", c.source).put("topic", c.topicKey).put("text", c.text).put("intent", c.intent)
                .put("emotion", nul(c.emotion)).put("hint", nul(c.animationHint)).put("interrupt", c.interrupt).put("priority", c.priority)
                .put("v", new JSONArray().put(c.urge).put(c.memoryRelevance).put(c.novelty).put(c.timing).put(c.informationGap)
                        .put(c.expectedImpact).put(c.urgency).put(c.coherence))
                .put("entities", list(c.entities)).put("memories", list(c.memoryIds)).put("staged", nul(c.stagedTopicId))
                .put("opinion", c.opinionTopic).put("llm", c.usedLlm);
    }

    static AutonomyTypes.Candidate candidate(JSONObject o) throws JSONException {
        var c = new AutonomyTypes.Candidate();
        c.id = o.getString("id"); c.source = o.getString("source"); c.topicKey = o.getString("topic"); c.text = o.getString("text");
        c.intent = o.getString("intent"); c.emotion = str(o, "emotion"); c.animationHint = str(o, "hint");
        c.interrupt = o.getString("interrupt"); c.priority = o.getString("priority");
        JSONArray v = o.getJSONArray("v");
        c.urge = v.getDouble(0); c.memoryRelevance = v.getDouble(1); c.novelty = v.getDouble(2); c.timing = v.getDouble(3);
        c.informationGap = v.getDouble(4); c.expectedImpact = v.getDouble(5); c.urgency = v.getDouble(6); c.coherence = v.getDouble(7);
        c.entities = strings(o.getJSONArray("entities")); c.memoryIds = strings(o.getJSONArray("memories"));
        c.stagedTopicId = str(o, "staged"); c.opinionTopic = o.getString("opinion"); c.usedLlm = o.getBoolean("llm");
        return c;
    }

    static String save(AutonomyEngine e) { return save(e, Retention.FULL); }

    static String save(AutonomyEngine e, Retention r) {
        if (e == null) return "";
        if (r == null) r = Retention.FULL;
        // E2E-003: an untouched engine with neither work-memory nor chat retention has nothing worth persisting.
        // Returning the empty state keeps a queued post-clearAll save from resurrecting "autonomy:v3"; live hosts also
        // drop close-time saves through Store.clearEpoch()/discard() (AutonomyHost/MuseOverlay).
        if (!r.screenText() && !r.chat() && e.lastT <= -1e9 + 1 && (e.lastSession == null || e.lastSession.isEmpty())) return "";
        try { return toJson(e, r).toString(); } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    static JSONObject toJson(AutonomyEngine e, Retention r) throws JSONException {
        var root = new JSONObject().put("version", VERSION);
        root.put("engine", new JSONObject().put("session", e.lastSession).put("t", e.lastT).put("seq", e.thoughtSeq).put("boredom", e.boredom));

        var p = e.perception;
        var seen = new JSONArray();
        for (var x : p.seen.entrySet()) seen.put(new JSONArray().put(x.getKey()).put(x.getValue()[0]).put(x.getValue()[1]));
        var tokens = new JSONArray();
        if (r.screenText()) for (var t : p.recentTokens) tokens.put(list(t));
        var cues = new JSONArray();
        for (var x : p.emaCue.entrySet()) cues.put(new JSONArray().put(x.getKey()).put(x.getValue()));
        var counts = new JSONArray();
        for (int n : p.window.counts) counts.put(n);
        root.put("perception", new JSONObject().put("counts", counts).put("head", p.window.head).put("total", p.window.total)
                .put("lastSlot", p.window.lastSlot).put("fire", nul(p.window.lastFireWindow)).put("frame", p.lastFrameHash).put("score", p.lastScore)
                .put("t", nul(p.lastT)).put("user", p.userUntil).put("dialogue", p.dialogueUntil).put("tense", p.tenseUntil)
                .put("attention", p.attention).put("seen", seen).put("tokens", tokens)
                .put("templates", r.screenText() ? new JSONArray(new ArrayList<>(p.recentTemplates)) : new JSONArray())
                .put("fps", new JSONArray(new ArrayList<>(p.recentFingerprints))).put("emaImp", p.emaImportance).put("emaMot", p.emaMotion)
                .put("cues", cues).put("n", p.predictions));

        var th = new JSONObject();
        var inc = new JSONArray();
        if (r.screenText()) for (var x : e.thought.incubation.values())
            inc.put(new JSONObject().put("key", x.topicKey).put("c", candidate(x.candidate)).put("support", x.support).put("mat", x.maturation)
                    .put("created", x.createdTs).put("updated", x.updatedTs).put("expires", x.expiresTs));
        var priv = new JSONArray();
        if (r.screenText()) for (var x : e.thought.privateThoughts)
            priv.put(new JSONArray().put(x.tSec()).put(x.id()).put(x.source()).put(x.topicKey()).put(x.text()).put(x.score()).put(x.spoken()).put(x.reason()));
        root.put("thought", th.put("incubation", inc).put("private", priv));

        var s = e.emotion.state;
        root.put("emotion", new JSONObject().put("v", new JSONArray().put(s.valence).put(s.arousal).put(s.moodValence).put(s.moodArousal)
                        .put(s.curiosity).put(s.affinity).put(s.expression).put(s.reflection).put(s.serenity).put(s.fatigue).put(s.userDistress).put(s.updatedTs))
                .put("uv", nul(s.userValence)).put("ua", nul(s.userArousal))
                .put("pv", nul(e.emotion.pendingUserValence)).put("pa", nul(e.emotion.pendingUserArousal)));

        var ops = new JSONArray();
        for (var o : e.opinion.records)
            ops.put(new JSONObject().put("id", o.id).put("topic", o.topicKey).put("subject", o.subject).put("claim", o.claim).put("stance", o.stance)
                    .put("confidence", o.confidence).put("basis", o.basis).put("evidence", list(o.evidenceIds)).put("created", o.createdTs)
                    .put("status", o.status).put("revises", nul(o.revisesId)).put("revisedBy", nul(o.revisedById)).put("reason", o.revisionReason)
                    .put("count", o.evidenceCount));
        var ledger = new JSONObject();
        for (var x : e.opinion.ledger.entrySet()) {
            var arr = new JSONArray();
            for (var l : x.getValue()) arr.put(new JSONArray().put(l.evidenceId()).put(l.tSec()).put(l.source()).put(l.polarity()).put(l.strength())
                    .put(l.reliability()).put(l.weight()).put(l.summary()));
            ledger.put(x.getKey(), arr);
        }
        var active = new JSONArray();
        for (var x : e.opinion.active.entrySet()) active.put(new JSONArray().put(x.getKey()).put(x.getValue().id));
        root.put("opinion", new JSONObject().put("records", ops).put("active", active).put("ledger", ledger).put("next", e.opinion.nextId));

        var ints = new JSONArray();
        for (var n : e.interest.interests.values())
            ints.put(new JSONObject().put("topic", n.topic).put("v", new JSONArray().put(n.strength).put(n.infoGap).put(n.firstSeenTs).put(n.lastSeenTs)
                    .put(n.stabilityHr).put(n.satiation)).put("sessions", list(n.sessions)).put("mentions", n.mentions).put("seeded", n.seeded));
        var goals = new JSONArray();
        for (var g : e.interest.goals)
            goals.put(new JSONObject().put("id", g.id).put("kind", g.kind).put("topic", g.topic).put("description", g.description)
                    .put("priority", g.priority).put("created", g.createdTs).put("expires", g.expiresTs).put("status", g.status));
        root.put("interest", new JSONObject().put("interests", ints).put("goals", goals).put("next", e.interest.nextGoal).put("t", nul(e.interest.lastT)));
        root.put("topicGen", new JSONObject().put("next", e.topicGen.nextId));

        var staged = new JSONArray();
        if (r.screenText()) for (var t : e.topicBuffer.topics)
            staged.put(new JSONObject().put("id", t.id).put("key", t.topicKey).put("text", t.text).put("intent", t.intent).put("entities", list(t.entities))
                    .put("keywords", list(t.keywords)).put("priority", t.priority).put("created", t.createdTs).put("expires", t.expiresTs)
                    .put("session", t.sessionId).put("work", t.work).put("cross", t.crossSession).put("emotion", nul(t.emotion))
                    .put("animation", nul(t.animation)).put("opinion", t.opinionTopic).put("memories", list(t.memoryIds)).put("defer", t.deferCount)
                    .put("status", t.status).put("deferred", t.lastDeferredTs).put("surfaced", nul(t.surfacedTs)));
        var surfaced = new JSONArray();
        for (var x : e.topicBuffer.surfaced.entrySet()) surfaced.put(new JSONArray().put(x.getKey()).put(x.getValue()));
        root.put("topics", new JSONObject().put("items", staged).put("surfaced", surfaced).put("banned", list(e.topicBuffer.banned))
                .put("avoid", e.topicBuffer.avoidUntil).put("next", e.topicBuffer.nextId));

        var cs = e.conversation.s;
        var utt = new JSONArray();
        for (double u : cs.utterances) utt.put(u);
        root.put("conversation", new JSONObject().put("momentum", cs.momentum).put("arc", cs.arc).put("focus", cs.focus).put("reunion", cs.reunion)
                .put("unanswered", cs.unanswered).put("closure", cs.closure).put("topic", cs.activeTopic).put("turns", cs.topicTurns)
                .put("user", cs.lastUserTs).put("proactive", cs.lastProactiveTs).put("speech", cs.lastSpeechTs).put("t", cs.lastT)
                .put("speechId", cs.speechId).put("round", cs.roundId).put("quiet", cs.quietUntil).put("avoid", cs.avoidUntil)
                .put("banned", list(cs.banned)).put("utterances", utt).put("spoken", r.screenText() ? new JSONArray(new ArrayList<>(cs.spoken)) : new JSONArray()));

        var repeat = new JSONArray();
        if (r.screenText()) for (var x : e.actions.antiRepeat.entries) repeat.put(new JSONArray().put(x.t()).put(x.text()));
        root.put("actions", new JSONObject().put("gestureTs", e.actions.lastGestureTs).put("gesture", e.actions.lastGesture).put("repeat", repeat));

        var m = e.memory;
        var nodes = new JSONArray();
        for (var n : m.nodes)
            if (kept(n, r)) nodes.put(new JSONObject().put("id", n.id).put("t", n.tSec).put("day", n.day).put("session", n.sessionId).put("work", n.work).put("pos", n.storyPos)
                    .put("kind", n.kind).put("source", n.source).put("text", n.text).put("poignancy", n.poignancy).put("confidence", n.confidence)
                    .put("entities", list(n.entities)).put("topics", list(n.topics)).put("evidence", list(n.evidenceIds)).put("accessed", n.lastAccessedTs)
                    .put("external", n.externalAllowed).put("index", n.indexText).put("count", m.access.getOrDefault(n.id, 0)));
        var caps = new JSONArray();
        for (var x : m.viewingCap.entrySet()) caps.put(new JSONArray().put(x.getKey()).put(x.getValue()));
        root.put("memory", new JSONObject().put("nodes", nodes).put("next", m.nextId).put("accum", m.importanceAccum).put("since", m.sinceReflect)
                .put("reflected", m.lastReflectTs).put("caps", caps));
        return root;
    }

    /** A restored engine, or a new one when the saved state is missing or unreadable (never a half-restored engine). */
    static AutonomyEngine load(AutonomyConfig config, AutonomyEngine.Model model, String saved) {
        var engine = new AutonomyEngine(config, model);
        return restore(engine, saved) ? engine : new AutonomyEngine(config, model);
    }

    /**
     * Restores a saved state into a freshly constructed engine. Returns false when unreadable; the engine may then be
     * partly modified and must be discarded (use {@link #load}).
     */
    static boolean restore(AutonomyEngine e, String saved) {
        if (saved == null || saved.isEmpty()) return false;
        try {
            var root = new JSONObject(saved);
            if (root.optInt("version") != VERSION) return false;
            apply(e, root);
            return true;
        } catch (Exception broken) {
            // JSONException is checked on Android and unchecked in the standalone org.json used by tools/eval.
            return false;
        }
    }

    private static void apply(AutonomyEngine e, JSONObject root) throws JSONException {
        var en = root.getJSONObject("engine");
        e.lastSession = en.getString("session"); e.lastT = en.getDouble("t"); e.thoughtSeq = en.getInt("seq"); e.boredom = en.getInt("boredom");

        var p = root.getJSONObject("perception");
        var counts = p.getJSONArray("counts");
        if (counts.length() == e.perception.window.counts.length) for (int i = 0; i < counts.length(); i++) e.perception.window.counts[i] = counts.getInt(i);
        e.perception.window.head = p.getInt("head"); e.perception.window.total = p.getInt("total"); e.perception.window.lastSlot = p.getInt("lastSlot");
        e.perception.window.lastFireWindow = p.isNull("fire") ? null : p.getInt("fire");
        e.perception.lastFrameHash = p.getString("frame"); e.perception.lastScore = p.getString("score"); e.perception.lastT = dbl(p, "t");
        e.perception.userUntil = p.getDouble("user"); e.perception.dialogueUntil = p.getDouble("dialogue"); e.perception.tenseUntil = p.getDouble("tense");
        e.perception.attention = p.getDouble("attention");
        var seen = p.getJSONArray("seen");
        for (int i = 0; i < seen.length(); i++) { var x = seen.getJSONArray(i); e.perception.seen.put(x.getString(0), new double[]{x.getDouble(1), x.getDouble(2)}); }
        var tokens = p.getJSONArray("tokens");
        for (int i = 0; i < tokens.length(); i++) e.perception.recentTokens.addLast(new LinkedHashSet<>(strings(tokens.getJSONArray(i))));
        e.perception.recentTemplates.addAll(strings(p.getJSONArray("templates")));
        e.perception.recentFingerprints.addAll(strings(p.getJSONArray("fps")));
        e.perception.emaImportance = p.getDouble("emaImp"); e.perception.emaMotion = p.getDouble("emaMot");
        e.perception.emaCue.clear();
        var cues = p.getJSONArray("cues");
        for (int i = 0; i < cues.length(); i++) e.perception.emaCue.put(cues.getJSONArray(i).getString(0), cues.getJSONArray(i).getDouble(1));
        e.perception.predictions = p.getInt("n");

        var th = root.getJSONObject("thought");
        var inc = th.getJSONArray("incubation");
        for (int i = 0; i < inc.length(); i++) {
            var o = inc.getJSONObject(i);
            var x = new AutonomyThought.Incubating();
            x.topicKey = o.getString("key"); x.candidate = candidate(o.getJSONObject("c")); x.support = o.getInt("support");
            x.maturation = o.getDouble("mat"); x.createdTs = o.getDouble("created"); x.updatedTs = o.getDouble("updated"); x.expiresTs = o.getDouble("expires");
            e.thought.incubation.put(x.topicKey, x);
        }
        var priv = th.getJSONArray("private");
        for (int i = 0; i < priv.length(); i++) {
            var x = priv.getJSONArray(i);
            e.thought.privateThoughts.addLast(new AutonomyThought.Private(x.getDouble(0), x.getString(1), x.getString(2), x.getString(3),
                    x.getString(4), x.getDouble(5), x.getBoolean(6), x.getString(7)));
        }

        var em = root.getJSONObject("emotion");
        var v = em.getJSONArray("v");
        var s = e.emotion.state;
        s.valence = v.getDouble(0); s.arousal = v.getDouble(1); s.moodValence = v.getDouble(2); s.moodArousal = v.getDouble(3);
        s.curiosity = v.getDouble(4); s.affinity = v.getDouble(5); s.expression = v.getDouble(6); s.reflection = v.getDouble(7);
        s.serenity = v.getDouble(8); s.fatigue = v.getDouble(9); s.userDistress = v.getDouble(10); s.updatedTs = v.getDouble(11);
        s.userValence = dbl(em, "uv"); s.userArousal = dbl(em, "ua");
        e.emotion.pendingUserValence = dbl(em, "pv"); e.emotion.pendingUserArousal = dbl(em, "pa");

        var op = root.getJSONObject("opinion");
        Map<String, AutonomyTypes.Opinion> byId = new java.util.HashMap<>();
        var records = op.getJSONArray("records");
        for (int i = 0; i < records.length(); i++) {
            var o = records.getJSONObject(i);
            var r = new AutonomyTypes.Opinion();
            r.id = o.getString("id"); r.topicKey = o.getString("topic"); r.subject = o.getString("subject"); r.claim = o.getString("claim");
            r.stance = o.getDouble("stance"); r.confidence = o.getDouble("confidence"); r.basis = o.getString("basis");
            r.evidenceIds = strings(o.getJSONArray("evidence")); r.createdTs = o.getDouble("created"); r.status = o.getString("status");
            r.revisesId = str(o, "revises"); r.revisedById = str(o, "revisedBy"); r.revisionReason = o.getString("reason"); r.evidenceCount = o.getInt("count");
            e.opinion.records.add(r);
            byId.put(r.id, r);
        }
        var active = op.getJSONArray("active");
        for (int i = 0; i < active.length(); i++) {
            var r = byId.get(active.getJSONArray(i).getString(1));
            if (r != null) e.opinion.active.put(active.getJSONArray(i).getString(0), r);
        }
        var ledger = op.getJSONObject("ledger");
        for (Iterator<String> it = ledger.keys(); it.hasNext(); ) {
            String topic = it.next();
            var arr = ledger.getJSONArray(topic);
            List<AutonomyOpinion.LedgerEntry> entries = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                var x = arr.getJSONArray(i);
                entries.add(new AutonomyOpinion.LedgerEntry(x.getString(0), x.getDouble(1), x.getString(2), x.getDouble(3), x.getDouble(4),
                        x.getDouble(5), x.getDouble(6), x.getString(7)));
            }
            e.opinion.ledger.put(topic, entries);
        }
        e.opinion.nextId = op.getInt("next");

        var in = root.getJSONObject("interest");
        e.interest.interests.clear();
        var ints = in.getJSONArray("interests");
        for (int i = 0; i < ints.length(); i++) {
            var o = ints.getJSONObject(i);
            var n = new AutonomyTypes.Interest();
            n.topic = o.getString("topic");
            var x = o.getJSONArray("v");
            n.strength = x.getDouble(0); n.infoGap = x.getDouble(1); n.firstSeenTs = x.getDouble(2); n.lastSeenTs = x.getDouble(3);
            n.stabilityHr = x.getDouble(4); n.satiation = x.getDouble(5);
            n.sessions.addAll(strings(o.getJSONArray("sessions"))); n.mentions = o.getInt("mentions"); n.seeded = o.getBoolean("seeded");
            e.interest.interests.put(n.topic, n);
        }
        var goals = in.getJSONArray("goals");
        for (int i = 0; i < goals.length(); i++) {
            var o = goals.getJSONObject(i);
            var g = new AutonomyTypes.Goal();
            g.id = o.getString("id"); g.kind = o.getString("kind"); g.topic = o.getString("topic"); g.description = o.getString("description");
            g.priority = o.getDouble("priority"); g.createdTs = o.getDouble("created"); g.expiresTs = o.getDouble("expires"); g.status = o.getString("status");
            e.interest.goals.add(g);
        }
        e.interest.nextGoal = in.getInt("next"); e.interest.lastT = dbl(in, "t");
        e.topicGen.nextId = root.getJSONObject("topicGen").getInt("next");

        var tb = root.getJSONObject("topics");
        var items = tb.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) {
            var o = items.getJSONObject(i);
            var t = new AutonomyTypes.StagedTopic();
            t.id = o.getString("id"); t.topicKey = o.getString("key"); t.text = o.getString("text"); t.intent = o.getString("intent");
            t.entities = strings(o.getJSONArray("entities")); t.keywords = strings(o.getJSONArray("keywords")); t.priority = o.getDouble("priority");
            t.createdTs = o.getDouble("created"); t.expiresTs = o.getDouble("expires"); t.sessionId = o.getString("session"); t.work = o.getString("work");
            t.crossSession = o.getBoolean("cross"); t.emotion = str(o, "emotion"); t.animation = str(o, "animation"); t.opinionTopic = o.getString("opinion");
            t.memoryIds = strings(o.getJSONArray("memories")); t.deferCount = o.getInt("defer"); t.status = o.getString("status");
            t.lastDeferredTs = o.getDouble("deferred"); t.surfacedTs = dbl(o, "surfaced");
            e.topicBuffer.topics.add(t);
        }
        var surfaced = tb.getJSONArray("surfaced");
        for (int i = 0; i < surfaced.length(); i++) e.topicBuffer.surfaced.put(surfaced.getJSONArray(i).getString(0), surfaced.getJSONArray(i).getDouble(1));
        e.topicBuffer.banned.addAll(strings(tb.getJSONArray("banned")));
        e.topicBuffer.avoidUntil = tb.getDouble("avoid"); e.topicBuffer.nextId = tb.getInt("next");

        var cv = root.getJSONObject("conversation");
        var cs = e.conversation.s;
        cs.momentum = cv.getDouble("momentum"); cs.arc = cv.getString("arc"); cs.focus = cv.getDouble("focus"); cs.reunion = cv.getBoolean("reunion");
        cs.unanswered = cv.getInt("unanswered"); cs.closure = cv.getString("closure"); cs.activeTopic = cv.getString("topic"); cs.topicTurns = cv.getInt("turns");
        cs.lastUserTs = cv.getDouble("user"); cs.lastProactiveTs = cv.getDouble("proactive"); cs.lastSpeechTs = cv.getDouble("speech"); cs.lastT = cv.getDouble("t");
        cs.speechId = cv.getInt("speechId"); cs.roundId = cv.getInt("round"); cs.quietUntil = cv.getDouble("quiet"); cs.avoidUntil = cv.getDouble("avoid");
        cs.banned.addAll(strings(cv.getJSONArray("banned")));
        var utt = cv.getJSONArray("utterances");
        for (int i = 0; i < utt.length(); i++) cs.utterances.addLast(utt.getDouble(i));
        cs.spoken.addAll(strings(cv.getJSONArray("spoken")));

        var ac = root.getJSONObject("actions");
        e.actions.lastGestureTs = ac.getDouble("gestureTs"); e.actions.lastGesture = ac.getString("gesture");
        var repeat = ac.getJSONArray("repeat");
        for (int i = 0; i < repeat.length(); i++) e.actions.antiRepeat.add(repeat.getJSONArray(i).getDouble(0), repeat.getJSONArray(i).getString(1));

        var mm = root.getJSONObject("memory");
        var nodes = mm.getJSONArray("nodes");
        for (int i = 0; i < nodes.length(); i++) {
            var o = nodes.getJSONObject(i);
            var n = new AutonomyTypes.MemoryNode();
            n.id = o.getString("id"); n.tSec = o.getDouble("t"); n.day = o.getInt("day"); n.sessionId = o.getString("session"); n.work = o.getString("work");
            n.storyPos = o.getInt("pos"); n.kind = o.getString("kind"); n.source = o.getString("source"); n.text = o.getString("text");
            n.poignancy = o.getDouble("poignancy"); n.confidence = o.getDouble("confidence"); n.entities = strings(o.getJSONArray("entities"));
            n.topics = strings(o.getJSONArray("topics")); n.evidenceIds = strings(o.getJSONArray("evidence")); n.lastAccessedTs = o.getDouble("accessed");
            n.externalAllowed = o.getBoolean("external"); n.indexText = o.getString("index");
            e.memory.restore(n, o.getInt("count"));
        }
        e.memory.nextId = mm.getInt("next"); e.memory.importanceAccum = mm.getDouble("accum"); e.memory.sinceReflect = mm.getInt("since");
        e.memory.lastReflectTs = mm.getDouble("reflected");
        var caps = mm.getJSONArray("caps");
        for (int i = 0; i < caps.length(); i++) e.memory.viewingCap.put(caps.getJSONArray(i).getString(0), caps.getJSONArray(i).getInt(1));
    }

    /** Forgets the engine's memories and staged topics of one work (used when the user deletes that work). */
    static int forgetWork(AutonomyEngine e, String work) {
        if (work == null || work.isBlank()) return 0;
        int removed = 0;
        for (var it = e.memory.nodes.iterator(); it.hasNext(); ) {
            var n = it.next();
            if (work.equals(n.work)) {
                it.remove();
                e.memory.byId.remove(n.id); e.memory.tokens.remove(n.id); e.memory.embeddings.remove(n.id); e.memory.access.remove(n.id);
                removed++;
            }
        }
        for (var t : e.topicBuffer.topics) if ("STAGED".equals(t.status) && work.equals(t.work)) t.status = "DROPPED";
        e.memory.viewingCap.remove(work);
        // Phase 12 deletion integrity: opinions, their evidence ledger and interest/goal derivations of the work
        // must not survive work deletion (no separate count increment to keep the memory-removal contract).
        e.opinion.records.removeIf(o -> mentions(o.topicKey, work) || mentions(o.subject, work) || mentions(o.claim, work) || mentions(o.basis, work));
        e.opinion.active.entrySet().removeIf(en -> mentions(en.getKey(), work)
                || en.getValue() == null || mentions(en.getValue().subject, work) || mentions(en.getValue().claim, work)
                || mentions(en.getValue().basis, work));
        e.opinion.ledger.entrySet().removeIf(en -> {
            if (mentions(en.getKey(), work)) return true;
            if (en.getValue() == null) return false;
            en.getValue().removeIf(le -> mentions(le.summary(), work));
            return en.getValue().isEmpty();
        });
        e.interest.interests.entrySet().removeIf(en -> mentions(en.getKey(), work) || mentions(en.getValue().topic, work));
        e.interest.goals.removeIf(g -> mentions(g.topic, work) || mentions(g.description, work));
        return removed;
    }

    private static boolean mentions(String text, String needle) {
        return text != null && needle != null && !needle.isBlank() && text.contains(needle);
    }

    /**
     * Deletion integrity for a Store memory row: remove engine memory nodes whose text repeats the deleted body and
     * drop staged topics quoting it, so stored rows/prompt candidates cannot outlive the deleted row.
     */
    static int forgetText(AutonomyEngine e, String deleted) {
        if (e == null || deleted == null || deleted.isBlank()) return 0;
        String needle = deleted.replaceAll("\\s+", " ").strip();
        int removed = 0;
        for (var it = e.memory.nodes.iterator(); it.hasNext(); ) {
            var n = it.next();
            String text = n.text == null ? "" : n.text.replaceAll("\\s+", " ").strip();
            if (text.isEmpty()) continue;
            if (text.contains(needle) || needle.contains(text) || sharesFragment(text, needle)) {
                it.remove();
                e.memory.byId.remove(n.id); e.memory.tokens.remove(n.id); e.memory.embeddings.remove(n.id); e.memory.access.remove(n.id);
                removed++;
            }
        }
        for (var t : e.topicBuffer.topics) {
            if (!"STAGED".equals(t.status)) continue;
            String text = t.text == null ? "" : t.text;
            if (text.contains(needle) || needle.contains(text) || sharesFragment(text, needle)) { t.status = "DROPPED"; removed++; }
        }
        // Phase 12: opinions/ledger/interest derived from the deleted text are removed as well.
        java.util.Set<String> droppedTopics = new java.util.LinkedHashSet<>();
        for (var it = e.opinion.records.iterator(); it.hasNext(); ) {
            var o = it.next();
            if (matchesText(o.subject, needle) || matchesText(o.claim, needle) || matchesText(o.basis, needle)
                    || matchesText(o.topicKey, needle)) {
                droppedTopics.add(o.topicKey);
                it.remove();
            }
        }
        for (var it = e.opinion.active.entrySet().iterator(); it.hasNext(); ) {
            var en = it.next();
            if (en.getValue() == null || matchesText(en.getKey(), needle) || matchesText(en.getValue().subject, needle)
                    || matchesText(en.getValue().claim, needle) || matchesText(en.getValue().basis, needle)) {
                droppedTopics.add(en.getKey());
                it.remove();
            }
        }
        final java.util.Set<String> dropped = droppedTopics;
        e.opinion.ledger.entrySet().removeIf(en -> {
            if (dropped.contains(en.getKey()) || matchesText(en.getKey(), needle)) return true;
            if (en.getValue() == null) return false;
            en.getValue().removeIf(le -> matchesText(le.summary(), needle));
            return en.getValue().isEmpty();
        });
        e.interest.interests.entrySet().removeIf(en -> matchesText(en.getKey(), needle) || matchesText(en.getValue().topic, needle));
        e.interest.goals.removeIf(g -> matchesText(g.topic, needle) || matchesText(g.description, needle));
        return removed;
    }

    private static boolean matchesText(String text, String needle) {
        if (text == null || text.isBlank()) return false;
        String t = text.replaceAll("\\s+", " ").strip();
        return t.contains(needle) || needle.contains(t) || sharesFragment(t, needle);
    }

    private static boolean sharesFragment(String a, String b) {
        if (a.length() < 4 || b.length() < 4) return false;
        for (int i = 0; i + 4 <= a.length(); i++) if (b.contains(a.substring(i, i + 4))) return true;
        return false;
    }

    private AutonomyState() {}
}
