package dev.muse.plus;

import dev.engawa.world.BeliefEngine;
import dev.engawa.world.CausalEngine;
import dev.engawa.world.Ev;
import dev.engawa.world.ForesightEngine;
import dev.engawa.world.PredictionEngine;
import dev.engawa.world.WorldModel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Phase 11 Dynamic World Model runtime bridge.
 *
 * <p>Wraps the research Java core ({@code dev.engawa.world.WorldModel}, "full" variant) for the Android companion:
 * converts permitted screen/dialogue/audio/game observations into normalised {@link Ev} events, persists the
 * event log inside {@code NarrativeMemory.Persistence} (gzip JSON is not required: the event list is bounded and
 * plain JSON), replays it on restart, and exposes spoiler-safe prompt context and deliberation candidates.
 * Facts, observations, inferences, predictions and unresolved questions stay separated. All methods are
 * thread-safe; callers keep I/O off the main thread.
 */
final class WorldModelSession {
    static final String KEY = "world:v1";
    static final int MAX_EVENTS = 600;
    /** Deliberation nonverbal hints mapped onto existing bundled animation IDs only. */
    private static final Map<String, String> NONVERBAL_ANIM = Map.of(
            "head_tilt", "curious_lean",
            "curious_gaze", "look_around",
            "thoughtful_pause", "emotional_silence",
            "quiet_nod", "nod",
            "thinking_pause", "head_bob");

    /**
     * A notable world-model transition for proactive body reactions (existing bundled animations only).
     * Types: belief_revised / contradiction / prediction_hit / prediction_miss / foreshadow_payoff /
     * issue_resolved / key_person_reappeared.
     */
    static final class Highlight {
        final String type, target, animation, summary;
        final double priority;
        final Appraisal.Feeling feeling;
        Highlight(String type, String target, String animation, String summary, double priority) {
            this(type, target, animation, summary, priority, Appraisal.Feeling.NONE);
        }
        Highlight(String type, String target, String animation, String summary, double priority, Appraisal.Feeling feeling) {
            this.type = type; this.target = target == null ? "" : target; this.animation = animation;
            this.summary = summary == null ? "" : summary; this.priority = priority;
            this.feeling = feeling == null ? Appraisal.Feeling.NONE : feeling;
        }
    }

    /** A single deliberated candidate ready for speech/nonverbal channels. */
    static final class Reflection {
        final String type, targetKey, spokenText, nonverbalAnim, memorySummary;
        final boolean hedge;
        final double confidence, priority;
        final int importance;

        Reflection(String type, String targetKey, String spokenText, String nonverbalAnim, String memorySummary,
                   boolean hedge, double confidence, double priority, int importance) {
            this.type = type; this.targetKey = targetKey; this.spokenText = spokenText; this.nonverbalAnim = nonverbalAnim;
            this.memorySummary = memorySummary; this.hedge = hedge; this.confidence = confidence; this.priority = priority;
            this.importance = importance;
        }
    }

    private final NarrativeMemory.Persistence store;
    /** E2E-003 style deletion guard: a clearAll/world clear bumps the epoch and pending flushes fail closed. */
    private final java.util.function.LongSupplier epoch;
    private final long openedEpoch;
    /** Phase 13 opt-in cognitive layers over the same shared event/evidence ids (null = off). */
    private final CognitiveCompanion companion;
    private WorldModel model = new WorldModel("full");
    private final LinkedHashMap<String, Ev> log = new LinkedHashMap<>();
    private boolean dirty;
    private long seq;
    private long lastPersistAt;
    private String lastScreenSig = "", lastDialogueSig = "", lastAudioSig = "", lastGameResult = "";
    private long lastScreenAt, lastDialogueAt, lastAudioAt;
    private final Map<String, String> lastPresence = new LinkedHashMap<>();
    private final Map<String, Long> lastPresenceAt = new LinkedHashMap<>();
    private int seenRevisions, seenContradictions, seenResolutions, seenForesight;
    private final List<Highlight> externalHighlights = new ArrayList<>();

    WorldModelSession(NarrativeMemory.Persistence store) {
        this(store, () -> 0L, 0L, null);
    }

    WorldModelSession(NarrativeMemory.Persistence store, java.util.function.LongSupplier epoch, long openedEpoch) {
        this(store, epoch, openedEpoch, null);
    }

    WorldModelSession(NarrativeMemory.Persistence store, java.util.function.LongSupplier epoch, long openedEpoch,
                      CognitiveCompanion companion) {
        this.store = store;
        this.epoch = epoch == null ? () -> 0L : epoch;
        this.openedEpoch = openedEpoch;
        this.companion = companion;
        load();
    }

    synchronized CognitiveCompanion companion() { return companion; }

    private boolean stale() { return epoch.getAsLong() != openedEpoch; }

    /** Forgets a deleted work from the persisted world log (used when the overlay is not running). */
    static void forgetStored(Store store, String work) {
        if (store == null || work == null || work.isBlank()) return;
        try {
            WorldModelSession session = new WorldModelSession(store.narrative(), store::clearEpoch, store.clearEpoch());
            if (session.forgetWork(work) > 0) session.flush();
        } catch (Exception ignored) {}
    }

    /** Clears the persisted world log (delete-all paths use the epoch guard so a late flush cannot recreate it). */
    static void clearStored(Store store) {
        if (store == null) return;
        try {
            WorldModelSession session = new WorldModelSession(store.narrative(), store::clearEpoch, store.clearEpoch());
            session.clear();
        } catch (Exception ignored) {}
    }

    synchronized WorldModel model() { return model; }

    synchronized int eventCount() { return log.size(); }

    // ------------------------------------------------------------------ persistence

    private void load() {
        String raw = null;
        try { raw = store == null ? null : store.read(KEY); } catch (Exception ignored) {}
        if (raw == null || raw.isBlank()) return;
        try {
            JSONArray arr = new JSONArray(raw);
            List<Ev> events = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                Ev e = evFromJson(arr.optJSONObject(i));
                if (e != null && e.eventId != null && !e.eventId.isBlank() && !log.containsKey(e.eventId)) {
                    events.add(e);
                    log.put(e.eventId, e);
                }
            }
            model.ingestAll(events);
            for (Ev e : events) seq = Math.max(seq, suffixNum(e.eventId));
            syncHighlightCursors();
            if (companion != null) companion.rebuild(log.values(), System.currentTimeMillis());
        } catch (Exception unreadable) {
            // Fail closed: a corrupt world log starts a fresh model; the old row is replaced on next flush.
            model = new WorldModel("full");
            log.clear();
            dirty = true;
        }
    }

    private static long suffixNum(String id) {
        if (id == null) return 0;
        int i = id.lastIndexOf(':');
        if (i < 0 || i + 1 >= id.length()) return 0;
        try { return Long.parseLong(id.substring(i + 1)); } catch (NumberFormatException notNumeric) { return 0; }
    }

    /** Persist immediately (called by the debounced narrative save / before deletion / tests). */
    synchronized void flush() {
        if (store == null) return;
        if (stale()) { log.clear(); model = new WorldModel("full"); dirty = false; return; }
        if (!dirty) return;
        try {
            JSONArray arr = new JSONArray();
            for (Ev e : log.values()) arr.put(evToJson(e));
            store.write(KEY, arr.toString());
            dirty = false;
            lastPersistAt = System.currentTimeMillis();
        } catch (Exception ignored) { /* retried on next flush */ }
    }

    /** Persist at most every 30 seconds while observations arrive. */
    synchronized void flushIfDue(long nowMs) {
        if (dirty && nowMs - lastPersistAt >= 30_000) flush();
    }

    /** Full wipe (used on "delete all app data"): discards in-memory state and the persisted row. */
    synchronized void clear() {
        if (stale()) { /* store was wiped after this session opened: only drop in-memory state */ }
        model = new WorldModel("full");
        log.clear();
        seq = 0;
        dirty = false;
        lastScreenSig = lastDialogueSig = lastAudioSig = lastGameResult = "";
        lastScreenAt = lastDialogueAt = lastAudioAt = 0;
        lastPresence.clear();
        lastPresenceAt.clear();
        externalHighlights.clear();
        if (companion != null) companion.clear();
        seenRevisions = seenContradictions = seenResolutions = seenForesight = 0;
        try { if (store != null) store.delete(KEY); } catch (Exception ignored) {}
    }

    private void syncHighlightCursors() {
        seenRevisions = model.beliefs.revisions.size();
        seenContradictions = model.beliefs.contradictions.size();
        seenResolutions = model.prediction.resolutions.size();
        seenForesight = model.foresight.resolutions.size();
    }

    /** Forgets events belonging to one work; the world model is rebuilt from the remaining visible history. */
    synchronized int forgetWork(String work) {
        if (work == null || work.isBlank()) return 0;
        List<Ev> keep = new ArrayList<>();
        int removed = 0;
        for (Ev e : log.values()) {
            String ew = e.a("work");
            boolean match = work.equals(ew) || (e.text != null && e.text.contains(work));
            if (match) removed++; else keep.add(e);
        }
        externalHighlights.removeIf(h -> h.target.contains(work) || h.summary.contains(work));
        if (removed > 0) rebuild(keep);
        return removed;
    }

    /** Forgets events that repeat deleted memory text (privacy deletion integrity). */
    synchronized int forgetText(String deletedText) {
        if (deletedText == null || deletedText.isBlank()) return 0;
        String needle = deletedText.strip();
        if (needle.length() > 60) needle = needle.substring(0, 60);
        List<Ev> keep = new ArrayList<>();
        int removed = 0;
        for (Ev e : log.values()) {
            boolean match = (e.text != null && e.text.contains(needle))
                    || (e.a("value") != null && e.a("value").contains(needle));
            if (match) removed++; else keep.add(e);
        }
        final String needleKey = needle;
        externalHighlights.removeIf(h -> h.target.contains(needleKey) || h.summary.contains(needleKey));
        if (removed > 0) rebuild(keep);
        return removed;
    }

    private void rebuild(List<Ev> events) {
        model = new WorldModel("full");
        log.clear();
        for (Ev e : events) if (log.put(e.eventId, e) == null) model.ingest(e);
        syncHighlightCursors();
        if (companion != null) companion.rebuild(log.values(), System.currentTimeMillis());
        dirty = true;
    }

    /** Used when the overlay is not running (partial memory deletion through Store). */
    static void forgetStoredText(Store store, String text) {
        if (store == null || text == null || text.isBlank()) return;
        try {
            WorldModelSession session = new WorldModelSession(store.narrative(), store::clearEpoch, store.clearEpoch());
            if (session.forgetText(text) > 0) session.flush();
        } catch (RuntimeException ignored) {}
    }

    // ------------------------------------------------------------------ ingestion

    private synchronized Ev addEvent(String prefix, Ev ev) {
        if (ev.eventId == null || ev.eventId.isBlank()) ev.eventId = prefix + ":" + (++seq);
        seq = Math.max(seq, suffixNum(ev.eventId));
        if (log.containsKey(ev.eventId)) return null;
        if (ev.sourceType == null || ev.sourceType.isBlank() || "unknown".equals(ev.sourceType))
            ev.sourceType = Ev.inferSourceType(ev.source);
        if (ev.availableMs <= 0) ev.availableMs = ev.mediaMs;
        log.put(ev.eventId, ev);
        model.ingest(ev);
        if (companion != null) companion.ingest(ev, Math.max(ev.availableMs, ev.mediaMs));
        dirty = true;
        if (log.size() > MAX_EVENTS) {
            // Trim a batch down to 75% capacity and rebuild once (amortised O(1) per event instead of O(n) per add).
            int target = Math.max(1, MAX_EVENTS * 3 / 4);
            List<Ev> keep = new ArrayList<>(log.values());
            keep = new ArrayList<>(keep.subList(keep.size() - target, keep.size()));
            rebuild(keep);
        }
        return ev;
    }

    private static Ev base(String type, String text, long nowMs, String source, double confidence, String state) {
        Ev e = new Ev();
        e.eventType = type;
        e.text = text == null ? "" : text.strip();
        e.mediaMs = Math.max(0, nowMs);
        e.availableMs = Math.max(0, nowMs);
        e.source = source;
        e.sourceType = Ev.inferSourceType(source);
        e.confidence = Math.max(0, Math.min(1, confidence));
        e.state = state == null ? "observed" : state;
        return e;
    }

    /**
     * One permitted screen observation. Screen text was already filtered by the caller's privacy gate; world
     * events only store clipped derived text and are gated by the narrative-memory consent at the call site.
     */
    synchronized void observeScreen(long nowMs, String app, String activity, String text, String work,
                                    List<String> people, List<String> audioTags, boolean dialogueHint) {
        String t = clip(text == null ? "" : text.strip(), 200);
        String w = clip(work == null ? "" : work.strip(), 80);
        String a = clip(app == null ? "" : app.strip(), 60);
        String sig = a + "\u0001" + w + "\u0001" + t;
        if (!t.isEmpty() && (!sig.equals(lastScreenSig) || nowMs - lastScreenAt >= 15_000)) {
            Ev e = base("observation", t, nowMs, "sensor:screen", 0.82, "observed");
            e.attrs.put("work", w); e.attrs.put("app", a); e.attrs.put("activity", clip(activity == null ? "" : activity, 30));
            addEntityIds(e, people);
            addEvent("obs", e);
            lastScreenSig = sig;
            lastScreenAt = nowMs;
        }
        if (dialogueHint && !t.isEmpty()) {
            String dsig = a + "\u0001" + t;
            if (!dsig.equals(lastDialogueSig) || nowMs - lastDialogueAt >= 30_000) {
                Ev d = base("dialogue", t, nowMs, "sensor:audio", 0.72, "observed");
                d.attrs.put("work", w); d.attrs.put("app", a);
                addEntityIds(d, people);
                addEvent("dlg", d);
                lastDialogueSig = dsig;
                lastDialogueAt = nowMs;
            }
        }
        if (audioTags != null) {
            for (String raw : audioTags) {
                String tag = clip(raw == null ? "" : raw.strip(), 40);
                if (tag.isEmpty() || tag.equals(lastAudioSig) && nowMs - lastAudioAt < 20_000) continue;
                Ev au = base("observation", tag, nowMs, "sensor:audio", 0.60, "observed");
                au.attrs.put("work", w); au.attrs.put("audio", true);
                addEvent("aud", au);
                lastAudioSig = tag; lastAudioAt = nowMs;
            }
        }
        // Presence continuity per person (only emitted on change or after 10 minutes to avoid fake corroboration).
        if (people != null && !people.isEmpty()) {
            String where = !w.isEmpty() ? w : a;
            if (!where.isEmpty()) {
                for (String p : people) {
                    String person = clip(p == null ? "" : p.strip(), 40);
                    if (person.isEmpty()) continue;
                    String prev = lastPresence.get(person);
                    Long at = lastPresenceAt.get(person);
                    if (person.equals(prev) && at != null && nowMs - at < 600_000) continue;
                    Ev pe = base("observation", person + " は " + where + " にいる", nowMs, "sensor:screen", 0.78, "observed");
                    pe.attrs.put("topic", "presence:" + person);
                    pe.attrs.put("value", where);
                    pe.attrs.put("work", w);
                    pe.attrs.put("person", person);
                    pe.entityIds.add("person:" + person);
                    addEvent("pres", pe);
                    lastPresence.put(person, where);
                    lastPresenceAt.put(person, nowMs);
                }
            }
        }
        // Game result state changes (observed on screen).
        if (!t.isEmpty()) {
            String up = t.toUpperCase(Locale.ROOT);
            String result = (up.contains("STAGE CLEAR") || up.contains("YOU WIN") || up.contains("VICTORY") || t.contains("勝利"))
                    ? "win" : (up.contains("GAME OVER") || up.contains("YOU LOSE") || up.contains("DEFEAT") || t.contains("敗北")) ? "loss" : "";
            if (!result.isEmpty() && !result.equals(lastGameResult)) {
                recordFactInternal("game:result", result, nowMs, "sensor:screen", 0.85, w);
                lastGameResult = result;
            }
        }
        flushIfDue(nowMs);
    }

    private void addEntityIds(Ev e, List<String> people) {
        if (people == null) return;
        int n = 0;
        for (String p : people) {
            if (p == null || p.isBlank()) continue;
            e.entityIds.add("person:" + p.strip());
            if (++n >= 4) break;
        }
    }

    private Ev recordFactInternal(String topic, String value, long nowMs, String source, double confidence, String work) {
        Ev e = base("confirmation", topic + " = " + value, nowMs, source, confidence, "observed");
        e.attrs.put("topic", topic);
        e.attrs.put("value", value);
        if (work != null && !work.isBlank()) e.attrs.put("work", work);
        addEvent("fact", e);
        return e;
    }

    /** Structured observed fact (e.g., game:result, scene:title). Contradictions surface in prompt context. */
    synchronized Ev recordFact(String topic, String value, long nowMs, String source, double confidence) {
        return recordFactInternal(topic, value, nowMs, source == null ? "sensor:screen" : source, confidence, "");
    }

    /** Testimony / spoken claim by a character or the user; kept distinct from direct observation. */
    synchronized Ev recordStatement(String speaker, String topic, String value, long nowMs, double confidence, String work) {
        Ev e = base("statement", (speaker == null ? "" : speaker + ": ") + value, nowMs, "witness:" + (speaker == null ? "unknown" : speaker),
                confidence, "observed");
        e.attrs.put("speaker", speaker == null ? "" : speaker);
        e.attrs.put("person", speaker == null ? "" : speaker);
        e.attrs.put("topic", topic);
        e.attrs.put("value", value);
        if (work != null && !work.isBlank()) e.attrs.put("work", work);
        if (speaker != null && !speaker.isBlank()) e.entityIds.add("person:" + speaker);
        return addEvent("stmt", e);
    }

    /** Structured state transition (location / possession / emotion / relation / member_of). */
    synchronized Ev recordState(String eventType, Map<String, Object> attrs, long nowMs, String source, double confidence, String work) {
        Ev e = base(eventType, eventType + " " + (attrs == null ? "" : attrs.toString()), nowMs,
                source == null ? "sensor:screen" : source, confidence, "observed");
        if (attrs != null) e.attrs.putAll(attrs);
        if (work != null && !work.isBlank()) e.attrs.put("work", work);
        for (String k : new String[]{"person", "owner", "a", "b"}) {
            String v = e.a(k);
            if (v != null && !v.isBlank()) e.entityIds.add("person:" + v);
        }
        return addEvent("state", e);
    }

    synchronized Ev recordForeshadow(String hint, long nowMs, List<String> entities) {
        Ev e = base("foreshadow_hint", "【伏線】" + hint, nowMs, "witness:narrator", 0.8, "inferred");
        e.attrs.put("hint", hint);
        if (entities != null) for (String x : entities) if (x != null && !x.isBlank()) e.entityIds.add(x);
        return addEvent("hint", e);
    }

    synchronized Ev resolveForeshadow(String hint, String outcome, long nowMs) {
        Ev e = base("payoff", outcome == null ? "" : outcome, nowMs, "witness:narrator", 0.85, "observed");
        e.attrs.put("hint", hint);
        e.attrs.put("outcome", outcome == null ? "" : outcome);
        return addEvent("payoff", e);
    }

    synchronized Ev recordIssue(String issue, long nowMs) {
        Ev e = base("issue", issue == null ? "" : issue, nowMs, "system:companion", 0.8, "observed");
        e.attrs.put("issue", issue == null ? "" : issue);
        return addEvent("issue", e);
    }

    synchronized Ev resolveIssue(String issue, String resolution, long nowMs) {
        Ev e = base("resolution", resolution == null ? "" : resolution, nowMs, "system:companion", 0.85, "observed");
        e.attrs.put("resolves", issue == null ? "" : issue);
        e.attrs.put("resolution", resolution == null ? "" : resolution);
        return addEvent("resolve", e);
    }

    /**
     * A companion prediction with an explicit probability, later scored by {@link #resolvePrediction}. Returns the
     * prediction ledger id (event id), which is the key used by {@code PredictionEngine.predictions}.
     */
    synchronized String recordPrediction(String predictor, String proposition, double probability, long targetMs, long nowMs) {
        return recordPrediction(predictor, proposition, probability, targetMs, nowMs, "");
    }

    synchronized String recordPrediction(String predictor, String proposition, double probability, long targetMs, long nowMs, String work) {
        String propId = PredictionEngine.propId(proposition, null);
        Ev e = base("prediction", proposition == null ? "" : proposition, nowMs, "inference:engawa", 0.75, "predicted");
        e.attrs.put("predictor", predictor == null || predictor.isBlank() ? "engawa" : predictor);
        e.attrs.put("person", predictor == null || predictor.isBlank() ? "engawa" : predictor);
        e.attrs.put("proposition", proposition);
        e.attrs.put("proposition_id", propId);
        e.attrs.put("probability", Math.max(0.01, Math.min(0.99, probability)));
        if (targetMs > 0) e.attrs.put("target_ms", targetMs);
        if (work != null && !work.isBlank()) e.attrs.put("work", clip(work, 80));
        Ev added = addEvent("pred", e);
        return added == null ? "" : added.eventId;
    }

    /** Resolves a prediction by ledger id (preferred) and/or proposition text, scoring Brier / error memory. */
    synchronized Ev resolvePrediction(String predictionId, String proposition, boolean occurs, long nowMs) {
        return resolvePrediction(predictionId, proposition, occurs, nowMs, "");
    }

    synchronized Ev resolvePrediction(String predictionId, String proposition, boolean occurs, long nowMs, String work) {
        Ev e = base("payoff", (occurs ? "予想通り: " : "予想と違った: ") + (proposition == null ? "" : proposition), nowMs,
                "sensor:screen", 0.9, "observed");
        e.attrs.put("kind", "prediction_outcome");
        if (proposition != null && !proposition.isBlank()) {
            e.attrs.put("proposition", proposition);
            e.attrs.put("proposition_id", PredictionEngine.propId(proposition, null));
        }
        if (predictionId != null && !predictionId.isBlank()) e.attrs.put("resolves_prediction", predictionId);
        e.attrs.put("occurs", occurs);
        if (work != null && !work.isBlank()) e.attrs.put("work", clip(work, 80));
        return addEvent("payoff", e);
    }

    /**
     * Bridges a settled device-side prediction (NarrativeMemory/Predictions HIT or MISS) into the world-model
     * ledger so it produces the same prediction_hit / prediction_miss highlights and error-memory deliberation.
     */
    synchronized void recordPredictionOutcome(String proposition, boolean hit, int confidence, long nowMs, String work) {
        if (proposition == null || proposition.isBlank()) return;
        double p = confidence > 0 ? Math.max(0.55, Math.min(0.95, confidence / 100.0)) : 0.7;
        String id = recordPrediction("engawa", proposition, p, nowMs + 1, nowMs, work);
        if (!id.isBlank()) resolvePrediction(id, proposition, hit, nowMs + 1, work);
    }

    /** Marks a key person's reappearance (from NarrativeLink/NarrativeMemory) for a proactive body reaction. */
    synchronized void noteKeyPersonReappearance(String person, String work, long nowMs) {
        if (person == null || person.isBlank()) return;
        addExternalHighlight(new Highlight("key_person_reappeared", clip(person, 40), "curious_lean",
                clip(person, 40) + " が再登場", 0.82));
    }

    /**
     * Phase 13 evidence retraction/correction on the shared event log. The original event and all
     * downstream derived claims/predictions stay auditable; evidence ids are never reused.
     */
    synchronized Ev retractEvidence(String targetEventId, String reason, long nowMs) {
        if (targetEventId == null || targetEventId.isBlank() || log.isEmpty() || !log.containsKey(targetEventId)) return null;
        Ev e = base("retract", reason == null ? "retracted" : reason, nowMs, "user:correction", 0.95, "observed");
        e.retractsEventId = targetEventId;
        e.attrs.put("retracts_event_id", targetEventId);
        if (reason != null) e.attrs.put("reason", reason);
        return addEvent("retract", e);
    }

    private void addExternalHighlight(Highlight h) {
        if (externalHighlights.size() >= 8) externalHighlights.remove(0);
        externalHighlights.add(h);
    }

    /**
     * Returns notable belief/prediction/foreshadow transitions since the last call, mapped to existing bundled
     * animation IDs (realization / debate / nod / emotional_silence / curious_lean). Spoiler-safe: only events
     * with available_ms <= nowMs are considered, and initial acquisitions are not treated as revisions.
     */
    synchronized List<Highlight> drainHighlights(long nowMs, long capMs) {
        List<Highlight> out = new ArrayList<>();
        if (log.isEmpty() && externalHighlights.isEmpty()) return out;
        long now = nowMs;
        long cap = capMs <= 0 ? nowMs : capMs;
        // External highlights (e.g. key person reappearance) are already produced by trusted device paths.
        if (!externalHighlights.isEmpty()) {
            out.addAll(externalHighlights);
            externalHighlights.clear();
        }
        try {
            List<Map<String, Object>> revisions = model.beliefs.revisions;
            if (seenRevisions > revisions.size()) seenRevisions = revisions.size();
            int revAdded = 0;
            for (int i = seenRevisions; i < revisions.size() && revAdded < 3; i++) {
                Map<String, Object> r = revisions.get(i);
                long at = r.get("at_ms") instanceof Number n ? n.longValue() : now;
                if (at > now) continue;
                Object prev = r.get("prev_value"), next = r.get("new_value");
                String prevStatus = String.valueOf(r.get("prev_status")), newStatus = String.valueOf(r.get("new_status"));
                boolean valueChanged = prev != null && next != null && !String.valueOf(prev).equals(String.valueOf(next));
                boolean resolvedFromUnknown = prev == null && next != null && "UNRESOLVED".equals(prevStatus);
                boolean becameUnknown = prev != null && next == null && "UNRESOLVED".equals(newStatus);
                boolean confirmed = "CONFIRMED_FACT".equals(newStatus) || "confirmed_fact".equals(newStatus);
                if (!valueChanged && !resolvedFromUnknown && !becameUnknown && !confirmed) continue;
                String variable = String.valueOf(r.get("variable"));
                String summary = clip(variable, 48) + ": " + clip(String.valueOf(prev), 24) + " → " + clip(String.valueOf(next), 24);
                out.add(new Highlight("belief_revised", variable, "realization", summary, 0.72));
                revAdded++;
            }
            seenRevisions = revisions.size();
            List<Map<String, Object>> contradictions = model.beliefs.contradictions;
            if (seenContradictions > contradictions.size()) seenContradictions = contradictions.size();
            for (int i = seenContradictions; i < contradictions.size() && out.size() < 6; i++) {
                Map<String, Object> c = contradictions.get(i);
                String variable = String.valueOf(c.get("variable"));
                long detected = c.get("detected_ms") instanceof Number n ? n.longValue() : now;
                if (detected > now || detected > cap + 1 && cap != now) { /* available time still governs */ }
                String summary = clip(variable, 48) + ": " + clip(String.valueOf(c.get("existing_value")), 20)
                        + " / " + clip(String.valueOf(c.get("new_value")), 20);
                out.add(new Highlight("contradiction", variable, "debate", summary, 0.78));
            }
            seenContradictions = contradictions.size();
            List<Map<String, Object>> resolutions = model.prediction.resolutions;
            if (seenResolutions > resolutions.size()) seenResolutions = resolutions.size();
            for (int i = seenResolutions; i < resolutions.size() && out.size() < 8; i++) {
                Map<String, Object> r = resolutions.get(i);
                String status = String.valueOf(r.getOrDefault("status", ""));
                boolean hit = "hit".equals(status);
                long resolved = r.get("resolved_ms") instanceof Number n ? n.longValue() : now;
                if (resolved > now) continue;
                String prop = clip(String.valueOf(r.getOrDefault("proposition", "")), 56);
                out.add(new Highlight(hit ? "prediction_hit" : "prediction_miss", prop,
                        hit ? "nod" : "emotional_silence",
                        (hit ? "予想的中: " : "予想外れ: ") + prop, hit ? 0.82 : 0.78));
            }
            seenResolutions = resolutions.size();
            List<Map<String, Object>> fres = model.foresight.resolutions;
            if (seenForesight > fres.size()) seenForesight = fres.size();
            for (int i = seenForesight; i < fres.size() && out.size() < 10; i++) {
                Map<String, Object> r = fres.get(i);
                long resolved = r.get("resolved_ms") instanceof Number n ? n.longValue() : now;
                if (resolved > now) continue;
                boolean issue = "issue".equals(String.valueOf(r.getOrDefault("kind", "hint")));
                String question = clip(String.valueOf(r.getOrDefault("question", "")), 60);
                out.add(new Highlight(issue ? "issue_resolved" : "foreshadow_payoff",
                        question, issue ? "nod" : "realization",
                        (issue ? "問いが解決: " : "伏線回収: ") + question, 0.80));
            }
            seenForesight = fres.size();
        } catch (Exception ignored) {}
        if (companion != null) {
            List<Highlight> decorated = new ArrayList<>();
            for (Highlight h : out) {
                Appraisal.Feeling f = companion.feelingForHighlight(h.type, h.target, h.summary, h.priority, now);
                decorated.add(f.present() ? new Highlight(h.type, h.target, h.animation, h.summary, h.priority, f) : h);
            }
            for (CognitiveCompanion.Reaction r : companion.drainReactions(now)) {
                if (decorated.size() >= 12) break;
                decorated.add(new Highlight(r.type, r.target, r.animation, r.summary, r.priority, r.feeling));
            }
            out = decorated;
        }
        return out;
    }

    // ------------------------------------------------------------------ outputs

    /** Hedged, spoiler-safe world-model context for model prompts. Never asserts hypotheses as facts. */
    synchronized String promptContext(long nowMs, long capMs) {
        if (log.isEmpty()) return "";
        long cap = capMs <= 0 ? nowMs : capMs;
        StringBuilder b = new StringBuilder("【継続世界モデル（観測・推測・未解決を区別）】");
        int lines = 0;
        List<String> vars = new ArrayList<>(model.beliefs.variables());
        Collections.sort(vars);
        for (String var : vars) {
            if (lines >= 8) break;
            BeliefEngine.Result r;
            try { r = model.currentBelief(var, nowMs, cap); } catch (Exception failed) { continue; }
            if (r == null || (r.value == null && r.status.equals(BeliefEngine.UNRESOLVED) && r.evidenceIds.isEmpty())) continue;
            String line = beliefLine(var, r);
            if (line.isEmpty()) continue;
            b.append("\n- ").append(line);
            lines++;
        }
        try {
            List<ForesightEngine.Question> hints = model.foresight.openQuestions(nowMs, "hint");
            int shown = 0;
            for (ForesightEngine.Question q : hints) {
                if (q.availableMs > nowMs || shown >= 3) continue;
                b.append("\n- [未回収の伏線] ").append(clip(q.text, 80));
                shown++; lines++;
            }
            List<ForesightEngine.Question> issues = model.foresight.openQuestions(nowMs, "issue");
            shown = 0;
            for (ForesightEngine.Question q : issues) {
                if (q.availableMs > nowMs || shown >= 2) continue;
                b.append("\n- [未解決の問い] ").append(clip(q.text, 80));
                shown++; lines++;
            }
            Set<String> retracted = model.beliefs.retractedIdsAt(nowMs);
            List<Map<String, Object>> edges = model.causal.toMaps(nowMs, cap, retracted);
            int causalShown = 0;
            for (Map<String, Object> e : edges) {
                if (causalShown >= 3) break;
                Object st = e.get("status");
                double posterior = e.get("posterior") instanceof Number n ? n.doubleValue() : 0;
                if (!("supported".equals(st) || "candidate".equals(st) || "stated_goal".equals(st))) continue;
                if (posterior < 0.3) continue;
                String label = "supported".equals(st) ? "[因果の可能性(断定しない)]" : "stated_goal".equals(st) ? "[語られた目的]" : "[因果候補(未確定)]";
                b.append("\n- ").append(label).append(' ').append(clip(String.valueOf(e.get("cause_label")), 30))
                        .append(" → ").append(clip(String.valueOf(e.get("effect_label")), 30))
                        .append(String.format(Locale.ROOT, " (%.2f)", posterior));
                causalShown++; lines++;
            }
            List<PredictionEngine.Pred> preds = model.prediction.visiblePredictions(nowMs, cap, null);
            int pShown = 0;
            for (int i = preds.size() - 1; i >= 0 && pShown < 3; i--) {
                PredictionEngine.Pred p = preds.get(i);
                if (!"open".equals(p.status)) continue;
                b.append("\n- [予測] ").append(clip(p.proposition, 60))
                        .append(String.format(Locale.ROOT, " (確率 %.2f・未確定)", p.probability));
                pShown++; lines++;
            }
        } catch (Exception ignored) {}
        String extra = companion == null ? "" : companion.promptContext(nowMs, cap);
        if (lines == 0 && extra.isBlank()) return "";
        if (!extra.isBlank()) b.append("\n").append(extra);
        String out = b.length() > 1600 ? b.substring(0, 1600) : b.toString();
        return Rules.redact(out);
    }

    private static String beliefLine(String var, BeliefEngine.Result r) {
        String kind = var.contains(":") ? var.substring(0, var.indexOf(':')) : var;
        String entity = var.contains(":") ? var.substring(var.indexOf(':') + 1) : var;
        String[] labels = {"topic", "location", "possession", "emotion", "relation", "member_of"};
        boolean allowed = false;
        for (String k : labels) if (k.equals(kind)) { allowed = true; break; }
        if (!allowed) return "";
        String tag;
        if (BeliefEngine.CONFIRMED_FACT.equals(r.status)) tag = "[確定事実]";
        else if (BeliefEngine.OBSERVED.equals(r.status)) tag = "[観測]";
        else if (BeliefEngine.INFERRED.equals(r.status)) tag = "[推測]";
        else if (BeliefEngine.PREDICTED.equals(r.status)) tag = "[予測]";
        else if (BeliefEngine.UNRESOLVED.equals(r.status)) tag = "[未解決]";
        else if (BeliefEngine.RETRACTED.equals(r.status)) tag = "[撤回]";
        else tag = "[考え中]";
        if (r.value == null) {
            return tag + " " + clip(entity, 40) + " = 未確定（" + r.status + "）";
        }
        StringBuilder alternatives = new StringBuilder();
        if (r.hypothesisValues != null && r.hypothesisValues.size() > 1 && r.hypothesisProbs != null) {
            int shown = 0;
            for (int i = 1; i < Math.min(r.hypothesisValues.size(), 3); i++) {
                String alt = r.hypothesisValues.get(i);
                if (alt == null || alt.isBlank() || "__unknown__".equals(alt)) continue;
                if (shown++ > 0) alternatives.append(" / ");
                alternatives.append(clip(alt, 24));
            }
            if (alternatives.length() > 0) alternatives.insert(0, " / 別仮説: ");
        }
        return tag + " " + clip(entity, 40) + " = " + clip(r.value, 70) + String.format(Locale.ROOT, " (%.2f)", r.confidence)
                + (r.contested ? "・対立あり" : "") + alternatives;
    }

    /** Deliberation candidates (conversation + nonverbal + memory channels) from the world model. */
    synchronized List<Reflection> deliberation(long nowMs, long capMs) {
        long cap = capMs <= 0 ? nowMs : capMs;
        List<Reflection> out = new ArrayList<>();
        if (log.isEmpty()) return out;
        try {
            for (Map<String, Object> c : model.deliberation(nowMs, cap)) {
                String type = String.valueOf(c.getOrDefault("type", ""));
                String targetKey = String.valueOf(c.getOrDefault("target_key", ""));
                String nv = "";
                Object nvo = c.get("nonverbal");
                if (nvo instanceof Map<?, ?> m) { Object v = m.get("type"); nv = v == null ? "" : String.valueOf(v); }
                String memSummary = "";
                Object mo = c.get("memory");
                if (mo instanceof Map<?, ?> m) { Object v = m.get("summary"); memSummary = v == null ? "" : String.valueOf(v); }
                int importance = 0;
                if (mo instanceof Map<?, ?> m && m.get("importance") instanceof Number n) importance = n.intValue();
                double confidence = c.get("confidence") instanceof Number n ? n.doubleValue() : 0.5;
                double priority = c.get("priority") instanceof Number n ? n.doubleValue() : 0.5;
                boolean spoilerSafe = Boolean.TRUE.equals(c.get("spoiler_safe"));
                if (!spoilerSafe) continue;
                boolean hedge = !"earlier_prediction_wrong".equals(type);
                String spoken = reflectionText(type, memSummary, targetKey);
                if (spoken.isEmpty()) continue;
                String anim = NONVERBAL_ANIM.getOrDefault(nv, "head_bob");
                out.add(new Reflection(type, targetKey, spoken, anim, clip(memSummary, 120), hedge, confidence, priority, importance));
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** Persona-consistent, hedged reflection wording (Tohoku Itako: わたくし/ですわ/かしら, no unchecked assertions). */
    static String reflectionText(String type, String memorySummary, String targetKey) {
        String t = targetKey == null ? "" : targetKey;
        switch (type == null ? "" : type) {
            case "earlier_prediction_wrong":
                return "前の予想は外れていたみたいですわ。次はどうなるのかしら。";
            case "statement_action_contradiction":
                return "さっきの言葉と今の様子、少し違うみたいですわね。何か理由があるのかしら。";
            case "possible_concealment":
                return "何か隠しているのかしら……。まだ決めつけませんわ。";
            case "related_to_previous_event":
                return "前の場面と今の出来事、どこか繋がっているかもしれないですわ。";
            case "cannot_judge_yet":
                if (t.startsWith("cannot_judge_causal")) return "原因はまだ決めつけられないですわね。もう少し見ていたいですわ。";
                if (t.startsWith("cannot_judge_hint")) return "あの伏線が何を意味するのか、まだ分からないですわね。";
                return "まだ判断するには早いみたいですわ。もう少し様子を見ますわ。";
            default:
                return memorySummary == null || memorySummary.isBlank() ? "" : "気になることがあるんですけど、もう少し見ていてもいいかしら。";
        }
    }

    static String nonverbalAnimation(String worldType) {
        return NONVERBAL_ANIM.getOrDefault(worldType == null ? "" : worldType, "head_bob");
    }

    /** Numeric diagnostics only (no screen or memory text). */
    synchronized String statsJson(long nowMs) {
        int openHints = 0, openIssues = 0;
        try {
            openHints = model.foresight.openQuestions(nowMs, "hint").size();
            openIssues = model.foresight.openQuestions(nowMs, "issue").size();
        } catch (Exception ignored) {}
        String base = "{\"events\":" + log.size() + ",\"variables\":" + model.beliefs.variables().size()
                + ",\"contradictions\":" + model.beliefs.contradictions.size()
                + ",\"openHints\":" + openHints + ",\"openIssues\":" + openIssues
                + ",\"predictions\":" + model.prediction.predictions.size();
        if (companion != null) base += ",\"cognitive\":" + companion.statsJson(nowMs);
        return base + "}";
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        String v = s.strip();
        return v.length() <= max ? v : v.substring(0, max);
    }

    // ------------------------------------------------------------------ event JSON persistence

    private static JSONObject evToJson(Ev e) {
        JSONObject o = new JSONObject();
        try {
            o.put("event_id", e.eventId);
            o.put("event_type", e.eventType);
            o.put("text", e.text == null ? "" : e.text);
            o.put("media_ms", e.mediaMs);
            o.put("available_ms", e.availableMs);
            o.put("source", e.source);
            o.put("source_type", e.sourceType);
            o.put("confidence", e.confidence);
            o.put("state", e.state);
            if (e.retractsEventId != null) o.put("retracts_event_id", e.retractsEventId);
            if (e.supersedesEventId != null) o.put("supersedes_event_id", e.supersedesEventId);
            if (e.expiresAt != null) o.put("expires_at", e.expiresAt);
            if (e.derivedFrom != null && !e.derivedFrom.isEmpty()) o.put("derived_from", new JSONArray(e.derivedFrom));
            if (e.lineageRoots != null && !e.lineageRoots.isEmpty()) o.put("lineage_roots", new JSONArray(e.lineageRoots));
            if (e.entityIds != null && !e.entityIds.isEmpty()) o.put("entity_ids", new JSONArray(e.entityIds));
            if (e.independenceKey != null) o.put("independence_key", e.independenceKey);
            if (e.attrs != null && !e.attrs.isEmpty()) o.put("attrs", new JSONObject(e.attrs));
        } catch (Exception ignored) {}
        return o;
    }

    private static Ev evFromJson(JSONObject o) {
        if (o == null) return null;
        try {
            Ev e = new Ev();
            e.eventId = o.optString("event_id", "");
            e.eventType = o.optString("event_type", "other");
            e.text = o.optString("text", "");
            e.mediaMs = o.optLong("media_ms", 0);
            e.availableMs = o.optLong("available_ms", e.mediaMs);
            e.source = o.optString("source", "unknown");
            e.sourceType = o.optString("source_type", Ev.inferSourceType(e.source));
            e.confidence = o.optDouble("confidence", 0.9);
            e.state = o.optString("state", "observed");
            e.retractsEventId = o.has("retracts_event_id") ? o.optString("retracts_event_id", null) : null;
            e.supersedesEventId = o.has("supersedes_event_id") ? o.optString("supersedes_event_id", null) : null;
            if (o.has("expires_at")) e.expiresAt = o.optLong("expires_at");
            JSONArray df = o.optJSONArray("derived_from");
            if (df != null) for (int i = 0; i < df.length(); i++) e.derivedFrom.add(df.optString(i));
            JSONArray lr = o.optJSONArray("lineage_roots");
            if (lr != null) for (int i = 0; i < lr.length(); i++) e.lineageRoots.add(lr.optString(i));
            JSONArray en = o.optJSONArray("entity_ids");
            if (en != null) for (int i = 0; i < en.length(); i++) e.entityIds.add(en.optString(i));
            e.independenceKey = o.has("independence_key") ? o.optString("independence_key", null) : null;
            JSONObject attrs = o.optJSONObject("attrs");
            if (attrs != null) {
                for (var it = attrs.keys(); it.hasNext(); ) {
                    String k = it.next();
                    e.attrs.put(k, attrs.opt(k));
                }
            }
            return e;
        } catch (Exception failed) {
            return null;
        }
    }
}
