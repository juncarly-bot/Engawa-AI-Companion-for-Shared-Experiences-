package dev.muse.plus;

import dev.engawa.cognitive.adapt.PersonalAdaptation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Phase 12 opt-in personal adaptation profile.
 *
 * <p>Uses the lightweight statistical controller from the cognitive-intelligence-lab research
 * ({@link PersonalAdaptation.Controller} + {@link PersonalAdaptation.EmaStrategy}, chosen for its fast recovery
 * under preference drift) and exposes it through {@link PersonalAdaptationPort}. Safety contract:</p>
 * <ul>
 *   <li>opt-in only: {@code adaptationEnabled} defaults to false; when off every port method is neutral;</li>
 *   <li>explicit preferences/corrections always override learned estimates;</li>
 *   <li>unknown preferences are never asserted: the EMA estimate abstains below threshold and items are omitted;</li>
 *   <li>non-response/silence is never recorded as evidence (ignored in parser and in observeSignal);</li>
 *   <li>users can inspect, correct, delete one learned value, forget a domain, pause learning, erase all;</li>
 *   <li>all state is on-device in {@code NarrativeMemory.Persistence} key {@code adaptation:v1}, epoch-guarded
 *       against late writes after delete-all, and purged/recomputed on text/work deletion.</li>
 * </ul>
 */
final class AdaptiveProfile implements PersonalAdaptationPort {
    static final String KEY = "adaptation:v1";
    static final String KEY_JOURNAL = "adaptation_journal:v1";
    static final int MAX_JOURNAL = 128;
    static final String PREF_ENABLED = "adaptationEnabled";
    static final String DOMAIN_FREQ = "conversation_frequency";
    static final String DOMAIN_DETAIL = "explanation_detail";
    static final String DOMAIN_FOCUS = "focus_interaction";
    static final String TOPIC_PREFIX = "topic:";
    static final int VERSION = 1;
    static final int MAX_OBSERVATIONS = 300;

    /** Minimal environment so the profile can be tested on the JVM with the same logic used on Android. */
    interface Env {
        boolean enabled();
        void setEnabled(boolean on);
        String read();
        void write(String json);
        void delete();
        long epoch();
        default String work() { return ""; }
        /** Phase 13 append-only event journal hooks (default no-op preserves Phase 12 test environments). */
        default String readExtra(String key) { return ""; }
        default void writeExtra(String key, String json) {}
        default void deleteExtra(String key) {}
    }

    static final class Obs {
        final String domain, value, type, note, work;
        final double confidence;
        final long at;
        Obs(String domain, String value, String type, double confidence, String note, String work, long at) {
            this.domain = domain; this.value = value; this.type = type; this.confidence = confidence;
            this.note = note == null ? "" : note; this.work = work == null ? "" : work; this.at = at;
        }
    }

    /** One inspectable/editable row for the adaptation UI (never contains raw message bodies beyond a short basis). */
    record Item(String domain, String label, String value, String valueLabel, String source, double confidence,
                List<String> basis, boolean explicit, boolean hidden) {}

    private final Env env;
    private PersonalAdaptation.Controller controller = newController();
    private final List<Obs> observations = new ArrayList<>();
    private boolean loaded;
    private long epoch = -1L;
    private JSONArray journal = new JSONArray();
    private long journalSeq = 0;
    private boolean journalHealthy = true;
    private String journalPrev = "";
    private String pendingAction = "change";
    private long pendingAt = 0;

    AdaptiveProfile(Env env) { this.env = env; }

    private static PersonalAdaptation.Controller newController() {
        // EMA with alpha .25 (drift recovery) and minScore .20: one direct statement (weight .9 * .25 = .225)
        // can be learned, while weak/implicit/absent signals abstain and stay unasserted.
        return new PersonalAdaptation.Controller(new PersonalAdaptation.EmaStrategy(0.25, 0.20));
    }

    boolean enabled() { return env.enabled(); }

    void setEnabled(boolean on, long now) {
        env.setEnabled(on);
        if (on) { ensureLoaded(); persist("enabled", now); } else persist("enabled", now);
    }

    private void ensureLoaded() {
        long e = env.epoch();
        if (loaded && epoch == e) return;
        epoch = e;
        applyRoot(null);
        String raw = null;
        try { raw = env.read(); } catch (Exception ignored) {}
        if (raw != null && !raw.isBlank()) applyRoot(raw);
        journal = new JSONArray(); journalSeq = 0; journalHealthy = true; journalPrev = ""; pendingAction = "change"; pendingAt = 0;
        String rawJournal = null;
        try { rawJournal = env.readExtra(KEY_JOURNAL); } catch (Exception ignored) {}
        if (rawJournal != null && !rawJournal.isBlank()) {
            try {
                JSONArray arr = new JSONArray(rawJournal);
                boolean ok = true;
                String prev = arr.length() > 0 ? arr.optJSONObject(0).optString("prev", "") : "";
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject ev = arr.optJSONObject(i);
                    if (ev == null) { ok = false; break; }
                    String state = ev.optString("state", "");
                    String expected = sha256(ev.optLong("seq", 0) + "|" + ev.optString("action", "") + "|"
                            + ev.optLong("at", 0) + "|" + state + "|" + ev.optString("prev", ""));
                    if (!expected.equals(ev.optString("hash", ""))) { ok = false; break; }
                    if (i > 0 && !ev.optString("prev", "").equals(arr.optJSONObject(i - 1).optString("hash", ""))) { ok = false; break; }
                    prev = ev.optString("hash", "");
                }
                if (ok) {
                    journal = arr;
                    JSONObject last = arr.length() > 0 ? arr.optJSONObject(arr.length() - 1) : null;
                    if (last != null) {
                        // Event-sourced reconstruction: the latest valid state-transition event wins.
                        applyRoot(last.optString("state", ""));
                        journalSeq = last.optLong("seq", arr.length());
                        journalPrev = last.optString("hash", "");
                    }
                } else {
                    // Integrity failure: fail closed to the last valid adaptation:v1 root and never trust the journal.
                    journalHealthy = false; journal = new JSONArray(); journalSeq = 0; journalPrev = "";
                }
            } catch (Exception corrupt) {
                journalHealthy = false; journal = new JSONArray(); journalSeq = 0; journalPrev = "";
            }
        }
        loaded = true;
    }

    private void applyRoot(String raw) {
        controller = newController();
        observations.clear();
        if (raw == null || raw.isBlank()) return;
        try {
            JSONObject root = new JSONObject(raw);
            JSONArray obs = root.optJSONArray("observations");
            if (obs != null) {
                for (int i = 0; i < obs.length() && observations.size() < MAX_OBSERVATIONS; i++) {
                    JSONObject o = obs.optJSONObject(i);
                    if (o == null) continue;
                    Obs x = new Obs(o.optString("domain", ""), o.optString("value", ""), o.optString("type", "direct"),
                            o.optDouble("confidence", 0.9), o.optString("note", ""), o.optString("work", ""), o.optLong("at", 0));
                    if (!x.domain.isBlank() && !x.value.isBlank() && !isNonResponse(x.type)) observations.add(x);
                }
            }
            for (Obs o : observations) controller.observe(signal(o));
            Map<String, Object> settings = mapFromJson(root.optJSONObject("settings"));
            if (!settings.isEmpty()) controller.importUserSettings(settings, System.currentTimeMillis());
            if (root.optBoolean("paused", false)) controller.pause(System.currentTimeMillis());
        } catch (Exception unreadable) {
            controller = newController();
            observations.clear();
        }
    }

    private static boolean isNonResponse(String type) {
        return "nonresponse".equals(type) || "silence".equals(type) || "ignore".equals(type) || "no_response".equals(type);
    }

    private static PersonalAdaptation.Signal signal(Obs o) {
        PersonalAdaptation.Signal s = new PersonalAdaptation.Signal();
        s.domain = o.domain; s.value = o.value; s.type = o.type; s.confidence = o.confidence; s.at = o.at; s.note = o.note;
        return s;
    }

    private void persist() { persist(pendingAction, pendingAt > 0 ? pendingAt : System.currentTimeMillis()); }

    private void persist(String action, long at) {
        if (!loaded) return;
        if (env.epoch() != epoch) { controller = newController(); observations.clear(); epoch = env.epoch(); return; }
        try {
            JSONObject root = new JSONObject();
            root.put("version", VERSION);
            root.put("paused", controller.paused());
            root.put("settings", settingsJson(controller.exportUserSettings()));
            JSONArray arr = new JSONArray();
            for (Obs o : observations) {
                JSONObject x = new JSONObject();
                x.put("domain", o.domain); x.put("value", o.value); x.put("type", o.type);
                x.put("confidence", o.confidence); x.put("note", o.note); x.put("work", o.work); x.put("at", o.at);
                arr.put(x);
            }
            root.put("observations", arr);
            String state = root.toString();
            env.write(state);
            appendJournal(action == null ? "change" : action, at, state);
            pendingAction = "change"; pendingAt = 0;
        } catch (Exception ignored) { /* retried on next change */ }
    }

    private void appendJournal(String action, long at, String state) {
        if (!journalHealthy) return;
        try {
            JSONObject ev = new JSONObject();
            long seq = ++journalSeq;
            ev.put("seq", seq); ev.put("action", action == null ? "change" : action); ev.put("at", at);
            ev.put("state", state); ev.put("prev", journalPrev == null ? "" : journalPrev);
            String hash = sha256(seq + "|" + ev.optString("action", "") + "|" + at + "|" + state + "|" + ev.optString("prev", ""));
            ev.put("hash", hash);
            journal.put(ev);
            while (journal.length() > MAX_JOURNAL) {
                JSONArray keep = new JSONArray();
                for (int i = 1; i < journal.length(); i++) keep.put(journal.opt(i));
                journal = keep;
            }
            journalPrev = hash;
            env.writeExtra(KEY_JOURNAL, journal.toString());
        } catch (Exception ignored) {}
    }

    private static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format("%02x", x));
            return b.toString();
        } catch (Exception e) { return ""; }
    }

    private static Object jsonValue(Object v) throws Exception {
        if (v == null) return JSONObject.NULL;
        if (v instanceof Map<?, ?> m) {
            JSONObject o = new JSONObject();
            for (Map.Entry<?, ?> e : m.entrySet()) o.put(String.valueOf(e.getKey()), jsonValue(e.getValue()));
            return o;
        }
        if (v instanceof List<?> l) {
            JSONArray a = new JSONArray();
            for (Object x : l) a.put(jsonValue(x));
            return a;
        }
        return v;
    }

    private static Object plainValue(Object v) throws Exception {
        if (v == null || v == JSONObject.NULL) return null;
        if (v instanceof JSONObject o) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (var it = o.keys(); it.hasNext(); ) { String k = it.next(); m.put(k, plainValue(o.opt(k))); }
            return m;
        }
        if (v instanceof JSONArray a) {
            List<Object> l = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) l.add(plainValue(a.opt(i)));
            return l;
        }
        return v;
    }

    static JSONObject settingsJson(Map<String, Object> m) {
        JSONObject out = new JSONObject();
        if (m == null) return out;
        try {
            for (Map.Entry<String, Object> e : m.entrySet()) out.put(e.getKey(), jsonValue(e.getValue()));
        } catch (Exception ignored) {}
        return out;
    }

    static Map<String, Object> mapFromJson(JSONObject o) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (o == null) return out;
        try {
            for (var it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                Object v = plainValue(o.opt(k));
                if (v != null) out.put(k, v);
            }
        } catch (Exception ignored) {}
        return out;
    }

    // ------------------------------------------------------------------ observation

    /** Record a validated signal. Non-response/silence is ignored and never persisted as preference evidence. */
    void observeSignal(String domain, String value, String type, double confidence, String note, String work, long now) {
        if (!enabled() || domain == null || domain.isBlank() || value == null || value.isBlank()) return;
        if (isNonResponse(type)) return;
        ensureLoaded();
        if (controller.paused()) return;
        String safeNote = AdaptationSignalParser.clip(note, 48);
        String safeWork = AdaptationSignalParser.clip(work, 40);
        Obs o = new Obs(domain, value, type == null || type.isBlank() ? "direct" : type,
                Math.max(0.0, Math.min(1.0, confidence)), safeNote, safeWork, now);
        observations.add(o);
        controller.observe(signal(o));
        if (observations.size() > MAX_OBSERVATIONS) {
            List<Obs> keep = new ArrayList<>(observations.subList(observations.size() - MAX_OBSERVATIONS, observations.size()));
            rebuildFrom(keep, controller.exportUserSettings(), now);
        }
        persist("observe", now);
    }

    /** Parse a user chat message for clear explicit preferences/style instructions. Returns the number recorded. */
    int observeUserMessage(String text, long now) {
        if (!enabled() || text == null || text.isBlank()) return 0;
        ensureLoaded();
        if (controller.paused()) return 0;
        List<AdaptationSignalParser.Found> found = AdaptationSignalParser.parse(text);
        if (found.isEmpty()) return 0;
        // Chat preferences are not tagged with the currently open work; forgetWork matches the work title in
        // topic/note explicitly so deleting a work does not discard unrelated general user preferences.
        String work = "";
        int n = 0;
        for (AdaptationSignalParser.Found f : found) {
            observations.add(new Obs(f.domain(), f.value(), f.type(), f.confidence(), f.note(), work, now));
            controller.observe(signal(observations.get(observations.size() - 1)));
            n++;
        }
        if (observations.size() > MAX_OBSERVATIONS) {
            List<Obs> keep = new ArrayList<>(observations.subList(observations.size() - MAX_OBSERVATIONS, observations.size()));
            rebuildFrom(keep, controller.exportUserSettings(), now);
        }
        if (n > 0) persist("user_message", now);
        return n;
    }

    private void rebuildFrom(List<Obs> keepObservations, Map<String, Object> settings, long now) {
        controller = newController();
        observations.clear();
        observations.addAll(keepObservations);
        for (Obs o : observations) controller.observe(signal(o));
        if (settings != null && !settings.isEmpty()) controller.importUserSettings(settings, now);
    }

    // ------------------------------------------------------------------ PersonalAdaptationPort

    @Override public double timingScale() {
        if (!enabled()) return 1.0;
        ensureLoaded();
        String freq = resolvedValue(DOMAIN_FREQ);
        if ("low".equals(freq)) return 1.35;
        if ("high".equals(freq)) return 0.85;
        return 1.0;
    }

    @Override public double priorityWeight(String intent, double salience) {
        if (!enabled()) return 1.0;
        ensureLoaded();
        String freq = resolvedValue(DOMAIN_FREQ);
        if ("low".equals(freq)) return 0.95;
        if ("high".equals(freq) && "observation".equals(intent)) return 1.10;
        return 1.0;
    }

    @Override public boolean allowSpontaneous(String intent, double confidence) {
        if (!enabled()) return true;
        ensureLoaded();
        String freq = resolvedValue(DOMAIN_FREQ);
        // Low frequency still allows important/high-confidence remarks; timingScale handles the cadence.
        return !"low".equals(freq) || confidence >= 0.72;
    }

    @Override public boolean allowDuringFocus(String intent, double focus) {
        if (!enabled() || focus < 0.72) return true;
        ensureLoaded();
        String mode = resolvedValue(DOMAIN_FOCUS);
        if ("quiet".equals(mode)) return false;
        if ("brief".equals(mode)) return !("question".equals(intent) || "opinion".equals(intent));
        return true;
    }

    @Override public String toneHint() {
        if (!enabled()) return "";
        ensureLoaded();
        StringBuilder b = new StringBuilder();
        String detail = resolvedValue(DOMAIN_DETAIL);
        if ("brief".equals(detail)) b.append("説明は短く、結論から簡潔に。");
        else if ("detailed".equals(detail)) b.append("説明は理由や背景も添えてやや詳しく。");
        String focus = resolvedValue(DOMAIN_FOCUS);
        if ("quiet".equals(focus)) b.append("読書や勉強など集中中は静かに見守り、原則として声をかけない。");
        else if ("brief".equals(focus)) b.append("集中中は短い一言だけにする。");
        String freq = resolvedValue(DOMAIN_FREQ);
        if ("low".equals(freq)) b.append("自発的な声かけは控えめにする。");
        else if ("high".equals(freq)) b.append("自発的な声かけはやや多めでよい。");
        List<Item> topics = topicItems();
        StringBuilder likes = new StringBuilder(), dislikes = new StringBuilder();
        for (Item it : topics) {
            if (!it.explicit() && it.confidence() < 0.45) continue;
            if ("like".equals(it.value())) { if (likes.length() > 0) likes.append("、"); likes.append(it.label()); }
            else if ("dislike".equals(it.value())) { if (dislikes.length() > 0) dislikes.append("、"); dislikes.append(it.label()); }
        }
        if (likes.length() > 0) b.append("好きな話題: ").append(likes).append("。");
        if (dislikes.length() > 0) b.append("苦手な話題: ").append(dislikes).append("。");
        String out = b.toString().strip();
        return out.length() <= 360 ? out : out.substring(0, 360);
    }

    @Override public int version() { return VERSION; }

    /** Resolved value from explicit setting first, then non-abstaining learned estimate; null when unknown. */
    String resolvedValue(String domain) {
        ensureLoaded();
        try {
            PersonalAdaptation.Estimate e = controller.predict(domain, System.currentTimeMillis(), null);
            if (e == null || e.abstain || e.topValue == null || e.topValue.isBlank()) return null;
            return e.topValue;
        } catch (Exception failed) { return null; }
    }

    // ------------------------------------------------------------------ inspect / edit / delete

    static String labelOf(String domain) {
        return switch (domain) {
            case DOMAIN_FREQ -> "話す頻度";
            case DOMAIN_DETAIL -> "説明の詳しさ";
            case DOMAIN_FOCUS -> "集中時の接し方";
            default -> domain.startsWith(TOPIC_PREFIX) ? domain.substring(TOPIC_PREFIX.length()) : domain;
        };
    }

    static String valueLabel(String domain, String value) {
        if (value == null) return "未設定";
        if (domain.startsWith(TOPIC_PREFIX)) return "like".equals(value) ? "好き・興味" : "dislike".equals(value) ? "苦手・嫌い" : value;
        return switch (domain) {
            case DOMAIN_FREQ -> switch (value) { case "low" -> "少なめ"; case "high" -> "多め"; default -> "ふつう"; };
            case DOMAIN_DETAIL -> switch (value) { case "brief" -> "簡潔"; case "detailed" -> "詳しく"; default -> "ふつう"; };
            case DOMAIN_FOCUS -> switch (value) { case "quiet" -> "静かに見守る"; case "brief" -> "短く声かけ"; default -> "ふつう"; };
            default -> value;
        };
    }

    static List<String> valuesFor(String domain) {
        return switch (domain) {
            case DOMAIN_FREQ -> List.of("low", "normal", "high");
            case DOMAIN_DETAIL -> List.of("brief", "normal", "detailed");
            case DOMAIN_FOCUS -> List.of("quiet", "brief", "normal");
            default -> List.of("like", "dislike");
        };
    }

    /** Inspectable items: 3 style domains plus learned/explicit topic preferences (unknown topics omitted). */
    List<Item> items() {
        ensureLoaded();
        List<Item> out = new ArrayList<>();
        for (String domain : new String[]{DOMAIN_FREQ, DOMAIN_DETAIL, DOMAIN_FOCUS}) {
            PersonalAdaptation.Estimate e = controller.predict(domain, System.currentTimeMillis(), null);
            boolean explicit = e != null && "explicit".equals(e.source) && !e.abstain;
            if (e == null || e.abstain || e.topValue == null || e.topValue.isBlank()) {
                out.add(new Item(domain, labelOf(domain), "", "未設定", "未設定", 0, List.of(), false, false));
            } else {
                out.add(new Item(domain, labelOf(domain), e.topValue, valueLabel(domain, e.topValue),
                        explicit ? "明示" : "学習", e.confidence, basisFor(domain, e.topValue), explicit, false));
            }
        }
        out.addAll(topicItems());
        return out;
    }

    private List<Item> topicItems() {
        Set<String> domains = new LinkedHashSet<>();
        for (Obs o : observations) if (o.domain.startsWith(TOPIC_PREFIX)) domains.add(o.domain);
        Map<String, Object> settings = controller.exportUserSettings();
        if (settings.get("explicit") instanceof Map<?, ?> ex) for (Object k : ex.keySet()) {
            String d = String.valueOf(k);
            if (d.startsWith(TOPIC_PREFIX)) domains.add(d);
        }
        List<Item> out = new ArrayList<>();
        List<String> sorted = new ArrayList<>(domains);
        java.util.Collections.sort(sorted);
        for (String domain : sorted) {
            PersonalAdaptation.Estimate e = controller.predict(domain, System.currentTimeMillis(), null);
            if (e == null || e.abstain || e.topValue == null || e.topValue.isBlank()) continue;
            boolean explicit = "explicit".equals(e.source);
            out.add(new Item(domain, labelOf(domain), e.topValue, valueLabel(domain, e.topValue),
                    explicit ? "明示" : "学習", e.confidence, basisFor(domain, e.topValue), explicit, false));
        }
        return out;
    }

    private List<String> basisFor(String domain, String value) {
        List<String> out = new ArrayList<>();
        for (int i = observations.size() - 1; i >= 0 && out.size() < 2; i--) {
            Obs o = observations.get(i);
            if (!o.domain.equals(domain)) continue;
            if (value != null && !value.equals(o.value)) continue;
            String note = o.note.isBlank() ? "端末内の観測" : o.note;
            out.add(note);
        }
        return out;
    }

    /** Sets an explicit preference/correction (always overrides learned estimates). */
    void setExplicit(String domain, String value, long now) {
        if (domain == null || domain.isBlank() || value == null || value.isBlank()) return;
        ensureLoaded();
        controller.setExplicit(domain, value, now);
        persist("explicit", now);
    }

    void declareTopic(String topic, boolean like, long now) {
        String clean = AdaptationSignalParser.cleanTopic(topic);
        if (clean.isEmpty()) return;
        String domain = TOPIC_PREFIX + clean;
        ensureLoaded();
        controller.setExplicit(domain, like ? "like" : "dislike", now);
        observations.add(new Obs(domain, like ? "like" : "dislike", "explicit", 1.0, "設定で明示", "", now));
        persist("declare_topic", now);
    }

    void clearExplicit(String domain, long now) {
        if (domain == null) return;
        ensureLoaded();
        controller.clearExplicit(domain, now);
        persist("clear_explicit", now);
    }

    /** Deletes one value or an entire domain, hides it from re-learning, and recomputes learned state. */
    int delete(String domain, String value, long now) {
        if (domain == null || domain.isBlank()) return 0;
        ensureLoaded();
        // Values the user deleted are remembered as hidden so the same evidence cannot resurface the preference.
        Set<String> hideValues = new LinkedHashSet<>();
        if (value != null) hideValues.add(value);
        else {
            try {
                PersonalAdaptation.Estimate e = controller.predict(domain, now, null);
                if (e != null) {
                    if (e.topValue != null && !e.topValue.isBlank()) hideValues.add(e.topValue);
                    hideValues.addAll(e.scores.keySet());
                }
            } catch (Exception ignored) {}
            for (Obs o : observations) if (o.domain.equals(domain)) hideValues.add(o.value);
        }
        Map<String, Object> settings = controller.exportUserSettings();
        if (settings.get("explicit") instanceof Map<?, ?> em) {
            Map<String, Object> nextExplicit = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : em.entrySet()) {
                String k = String.valueOf(e.getKey());
                if (k.equals(domain) && (value == null || value.equals(String.valueOf(e.getValue())))) continue;
                nextExplicit.put(k, e.getValue());
            }
            settings.put("explicit", nextExplicit);
        }
        Map<String, Object> hidden = new LinkedHashMap<>();
        if (settings.get("hidden") instanceof Map<?, ?> hm) {
            for (Map.Entry<?, ?> e : hm.entrySet()) {
                List<Object> vals = new ArrayList<>();
                if (e.getValue() instanceof List<?> l) vals.addAll(l);
                hidden.put(String.valueOf(e.getKey()), vals);
            }
        }
        if (!hideValues.isEmpty()) {
            List<Object> vals = new ArrayList<>();
            Object existing = hidden.get(domain);
            if (existing instanceof List<?> l) vals.addAll(l);
            for (String v : hideValues) if (!vals.contains(v)) vals.add(v);
            hidden.put(domain, vals);
        }
        settings.put("hidden", hidden);
        List<Obs> keep = new ArrayList<>();
        int removed = 0;
        for (Obs o : observations) {
            if (o.domain.equals(domain) && (value == null || value.equals(o.value))) removed++;
            else keep.add(o);
        }
        rebuildFrom(keep, settings, now);
        persist("delete", now);
        return removed;
    }

    void pause(long now) { ensureLoaded(); controller.pause(now); persist("pause", now); }
    void resume(long now) { ensureLoaded(); controller.resume(now); persist("resume", now); }
    boolean paused() { ensureLoaded(); return controller.paused(); }

    void eraseAll(long now) {
        ensureLoaded();
        controller = newController();
        observations.clear();
        epoch = env.epoch();
        try { env.delete(); } catch (Exception ignored) {}
        try { env.deleteExtra(KEY_JOURNAL); } catch (Exception ignored) {}
        journal = new JSONArray(); journalSeq = 0; journalPrev = ""; journalHealthy = true; pendingAction = "change"; pendingAt = 0;
        loaded = true;
    }

    /** Purges observations/explicit values derived from a deleted memory text and recomputes learned state. */
    int forgetText(String deletedText, long now) {
        if (!enabled() || deletedText == null || deletedText.isBlank()) return 0;
        String needle = AdaptationSignalParser.clip(deletedText, 60);
        if (needle.length() < 2) return 0;
        return forgetMatching(needle, null, now);
    }

    /** Purges observations/explicit values tied to a deleted work and recomputes learned state. */
    int forgetWork(String work, long now) {
        if (!enabled() || work == null || work.isBlank()) return 0;
        return forgetMatching(AdaptationSignalParser.clip(work, 40), work, now);
    }

    private int forgetMatching(String needle, String work, long now) {
        ensureLoaded();
        pendingAction = work != null ? "forget_work" : "forget_text";
        List<Obs> keep = new ArrayList<>();
        int removed = 0;
        for (Obs o : observations) {
            boolean match = (o.note != null && o.note.contains(needle)) || (o.value != null && o.value.contains(needle))
                    || (o.domain != null && o.domain.contains(needle)) || (work != null && work.equals(o.work));
            if (match) removed++; else keep.add(o);
        }
        Map<String, Object> settings = controller.exportUserSettings();
        Map<String, Object> nextExplicit = new LinkedHashMap<>();
        if (settings.get("explicit") instanceof Map<?, ?> em) {
            for (Map.Entry<?, ?> e : em.entrySet()) {
                String k = String.valueOf(e.getKey()), v = String.valueOf(e.getValue());
                if (k.contains(needle) || v.contains(needle)) { removed++; continue; }
                nextExplicit.put(k, e.getValue());
            }
            settings.put("explicit", nextExplicit);
        }
        Map<String, Object> nextHidden = new LinkedHashMap<>();
        if (settings.get("hidden") instanceof Map<?, ?> hm) {
            for (Map.Entry<?, ?> e : hm.entrySet()) {
                String k = String.valueOf(e.getKey());
                List<Object> vals = new ArrayList<>();
                if (e.getValue() instanceof List<?> l) for (Object o : l) if (!String.valueOf(o).contains(needle)) vals.add(o);
                if (!k.contains(needle) && !vals.isEmpty()) nextHidden.put(k, vals);
            }
            settings.put("hidden", nextHidden);
        }
        if (removed > 0) {
            rebuildFrom(keep, settings, now);
            persist(pendingAction, now);
        }
        return removed;
    }

    /** Resets in-memory state after Store.clearAll (narrative rows are already erased; never writes back). */
    void onStoreCleared() {
        epoch = env.epoch();
        controller = newController();
        observations.clear();
        journal = new JSONArray(); journalSeq = 0; journalPrev = ""; journalHealthy = true; pendingAction = "change"; pendingAt = 0;
        loaded = true;
    }

    /** Phase 13: rollback to a retained state-transition event (seq) and append an audited rollback event. */
    boolean rollbackTo(long seq, long now) {
        ensureLoaded();
        if (!journalHealthy || env.epoch() != epoch) return false;
        JSONObject target = null;
        for (int i = journal.length() - 1; i >= 0; i--) {
            JSONObject ev = journal.optJSONObject(i);
            if (ev != null && ev.optLong("seq", -1) == seq) { target = ev; break; }
        }
        if (target == null) return false;
        applyRoot(target.optString("state", ""));
        persist("rollback:" + seq, now);
        return true;
    }

    JSONArray journalEvents() {
        ensureLoaded();
        try { return new JSONArray(journal.toString()); } catch (Exception e) { return new JSONArray(); }
    }

    boolean journalHealthy() { ensureLoaded(); return journalHealthy; }

    long journalSeq() { ensureLoaded(); return journalSeq; }

    /** Numeric/state diagnostics only (no user text). */
    String statsJson() {
        ensureLoaded();
        return "{\"enabled\":" + enabled() + ",\"paused\":" + controller.paused() + ",\"observations\":" + observations.size()
                + ",\"items\":" + items().size() + ",\"journal_events\":" + journal.length()
                + ",\"journal_healthy\":" + journalHealthy + ",\"journal_seq\":" + journalSeq + "}";
    }

    Map<String, Object> inspect() {
        ensureLoaded();
        Map<String, Object> out = new LinkedHashMap<>(controller.inspect());
        out.put("enabled", enabled());
        out.put("observations", observations.size());
        List<String> notes = new ArrayList<>();
        for (Obs o : observations) notes.add(o.at + "|" + o.domain + "|" + o.value + "|" + o.note);
        out.put("basis", notes);
        out.put("journal_events", journal.length()); out.put("journal_healthy", journalHealthy); out.put("journal_seq", journalSeq);
        return out;
    }

    /** Short summary for the profile tab card. */
    String summaryLine() {
        if (!enabled()) return "オフ（学習も個別調整も行いません）";
        ensureLoaded();
        StringBuilder b = new StringBuilder();
        String freq = resolvedValue(DOMAIN_FREQ), detail = resolvedValue(DOMAIN_DETAIL), focus = resolvedValue(DOMAIN_FOCUS);
        if (freq != null) b.append("話す頻度: ").append(valueLabel(DOMAIN_FREQ, freq));
        if (detail != null) { if (b.length() > 0) b.append(" ・ "); b.append("説明: ").append(valueLabel(DOMAIN_DETAIL, detail)); }
        if (focus != null) { if (b.length() > 0) b.append(" ・ "); b.append("集中時: ").append(valueLabel(DOMAIN_FOCUS, focus)); }
        int topics = topicItems().size();
        if (topics > 0) { if (b.length() > 0) b.append(" ・ "); b.append("好み ").append(topics).append("件"); }
        if (b.length() == 0) b.append("まだ学習していません");
        if (controller.paused()) b.append("（学習を一時停止中）");
        return b.toString();
    }
}
