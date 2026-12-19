package dev.muse.plus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Long-term cognition for shared works, independent of Android. Layers:
 * working memory = ContextEngine (not stored); scene memory = StoryGraph level-1 digests and recent events;
 * episodic memory = StoryGraph events; semantic memory = StoryGraph facts and entities plus approved Store rows;
 * relational memory = Bond and the opinions of the user and of Engawa.
 * It never calls a model. It consumes the validated part of the observation answer that was already made.
 */
final class NarrativeMemory {
    interface Persistence {
        String read(String key);
        void write(String key, String value);
        void delete(String key);
        List<String> keys(String prefix);
    }

    record WorkRef(String key, String title, int episode) {}

    record Context(String text, List<String> recalled, List<Long> ids, int tokens, String core) {}

    record Applied(List<StoryGraph.Op> ops, String feeling, double valence, int stored, Appraisal.Feeling detail) {
        Applied(List<StoryGraph.Op> ops, String feeling, double valence, int stored) {
            this(ops, feeling, valence, stored, Appraisal.Feeling.NONE);
        }
    }

    /** A work resumed after a break of at least SharedHistory.SESSION_GAP. */
    record Resume(String title, long position, long awayMs, String lastScene, String question, String userOpinion,
                  String feeling, int sessions) {
        String prompt() {
            return "再開：前回から" + Math.max(1, awayMs / 3600000) + "時間ぶり。前回は" + StoryGraph.describe(Math.max(0, position))
                    + (lastScene.isEmpty() ? "" : "「" + lastScene + "」") + "まで。"
                    + (feeling.isEmpty() ? "" : "Engawa の気持ち: " + feeling + "。")
                    + (question.isEmpty() ? "" : "未解決: " + question + "。")
                    + (userOpinion.isEmpty() ? "" : "利用者の前回の感想: " + userOpinion + "。")
                    + "これを自然に思い出して、続きを一緒に見る一言を speak で言う。";
        }
    }

    private static final Pattern EPISODE = Pattern.compile("(?i)(?:第\\s*([0-9０-９]{1,3})\\s*[話回章]|(?:ep\\.?|episode|#)\\s*([0-9]{1,3})|([0-9０-９]{1,3})\\s*話)");
    private static final Pattern CLOCK = Pattern.compile("(?<![0-9:])((?:[0-9]{1,2}:)?[0-9]{1,2}:[0-9]{2})\\s*/\\s*((?:[0-9]{1,2}:)?[0-9]{1,2}:[0-9]{2})(?![0-9:])");

    static WorkRef ref(String setting) {
        if (setting == null) return null;
        String clean = ViewingSession.clean(setting);
        if (clean.isEmpty()) return null;
        int episode = 0;
        Matcher m = EPISODE.matcher(clean);
        String title = clean;
        if (m.find()) {
            String digits = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
            episode = Integer.parseInt(java.text.Normalizer.normalize(digits, java.text.Normalizer.Form.NFKC));
            title = (clean.substring(0, m.start()) + " " + clean.substring(m.end())).replaceAll("\\s+", " ").strip();
        }
        if (title.isEmpty()) return null;
        return new WorkRef(StoryGraph.normalize(title), title, episode);
    }

    /**
     * The screen text sent to the model with player clocks replaced by one position note; Qwen3.5 4B
     * read "18:50 / 24:00" as amounts growing in the story (tools/eval).
     */
    static String withoutClock(String text) {
        if (text == null) return "";
        Matcher m = CLOCK.matcher(text);
        String note = "";
        while (m.find()) note = "（再生位置 " + m.group(1) + "/" + m.group(2) + "）";
        return m.reset().replaceAll(" ").replaceAll("\\s+", " ").strip() + note;
    }

    /** Player UI such as "12:34 / 45:00". Returns the elapsed part in ms, or -1. */
    static long playerClock(String text) {
        if (text == null) return -1;
        Matcher m = CLOCK.matcher(text);
        long found = -1;
        while (m.find()) {
            long now = millis(m.group(1)), total = millis(m.group(2));
            if (now >= 0 && total > 0 && now <= total) found = now;
        }
        return found;
    }

    private static long millis(String clock) {
        String[] parts = clock.split(":");
        long s = 0;
        for (String p : parts) s = s * 60 + Integer.parseInt(p);
        return s * 1000;
    }

    private final Persistence store;
    private final Map<String, StoryGraph> works = new LinkedHashMap<>();
    private final NarrativeRecall recall = new NarrativeRecall();
    private final Map<String, Long> ids = new HashMap<>();
    private final Map<Long, String> labels = new HashMap<>();
    /** E2E-010: keys of the Store rows currently indexed into {@link #recall}; absent rows are removed on re-index. */
    private final Set<String> entryKeys = new HashSet<>();
    private final Map<String, String> entryTexts = new HashMap<>();
    /** Entry keys dropped by deleteWork: a later re-index in the same process must not resurrect a deleted work's rows. */
    private final Set<String> suppressedEntries = new HashSet<>();
    private Bond bond;
    private Predictions predictions;
    /** Results of the last apply(), read once by the caller for feelings and the next prompt. */
    private final List<Predictions.Result> settled = new ArrayList<>();
    private Resume pendingResume;
    private final Map<Long, Long> lastReappearance = new HashMap<>();
    private StoryGraph current;
    private long lastObserved;
    private long nextItem = 1;
    private boolean dirty;
    NarrativeRecall.Options options = NarrativeRecall.Options.FULL;
    /** Second tier for rows beyond the in-memory cap: a SQLite prefilter whose rows are ranked here. */
    java.util.function.Function<String, List<org.json.JSONObject>> longTail;

    NarrativeMemory(Persistence store) {
        this.store = store;
        bond = Bond.fromJson(store.read("bond"));
        predictions = Predictions.fromJson(store.read("predictions"));
        for (String key : store.keys("work:")) {
            try {
                StoryGraph g = StoryGraph.fromJson(store.read(key));
                works.put(g.key, g);
            } catch (Exception broken) { store.delete(key); }
        }
        for (StoryGraph g : works.values()) indexWork(g, false);
    }

    StoryGraph current() { return current; }
    Bond bond() { return bond; }
    java.util.Collection<StoryGraph> works() { return works.values(); }
    NarrativeRecall recall() { return recall; }

    /** Approved Store rows (semantic and relational memories) join the same retrieval. */
    void indexEntries(List<org.json.JSONObject> rows) {
        Set<String> present = new HashSet<>();
        for (var row : rows) {
            String key = "entry/" + row.optLong("id");
            if (row.optLong("disabled") != 0 || suppressedEntries.contains(key)) { dropEntry(key); continue; }
            present.add(key);
            String body = row.optString("body");
            entryTexts.put(key, body);
            String work = "";
            for (StoryGraph g : works.values()) if (tagged(g.title, body)) work = g.key;
            recall.put(new NarrativeRecall.Item(id(key), "entry:" + row.optString("kind"), work, Set.of(), body,
                    20 * Math.max(1, Math.min(5, row.optInt("weight", 3))), 0, row.optLong("updated"), -1,
                    row.optInt("confidence", 100), "user".equals(row.optString("source")) || "episode".equals(row.optString("kind")),
                    "ai".equals(row.optString("source")) ? "ai" : "user", 0));
            labels.put(id(key), MemoryRank.label(row.optString("kind"), row.optString("source"), row.optInt("confidence", 100)));
        }
        // Deletion integrity: rows removed from the Store (or filtered out by a re-index) must disappear from the
        // in-process recall index immediately, not only after a process restart.
        for (String key : new ArrayList<>(entryKeys)) if (!present.contains(key)) dropEntry(key);
        entryKeys.clear();
        entryKeys.addAll(present);
    }

    private void dropEntry(String key) {
        Long old = ids.get(key);
        if (old != null) { recall.remove(old); labels.remove(old); }
        entryKeys.remove(key);
        entryTexts.remove(key);
    }

    /** ViewingSession tags carry the whole setting ("作品A 第3話"); match the title with or without the episode. */
    static boolean tagged(String title, String body) {
        String t = ViewingSession.clean(title);
        return !t.isEmpty() && (body.contains("作品指定「" + t + "」") || body.contains("作品指定「" + t + " "));
    }

    /** True when some recalled item contains every prefilter word; otherwise the long tail is consulted. */
    static boolean covers(List<NarrativeRecall.Hit> hits, String query) {
        List<String> words = prefilterWords(query);
        if (words.isEmpty()) return true;
        for (var h : hits) if (words.stream().allMatch(h.item().text()::contains)) return true;
        return false;
    }

    /** Up to two of the longest query words for a selective SQL LIKE prefilter. */
    static List<String> prefilterWords(String query) {
        List<String> words = new ArrayList<>();
        for (String w : java.text.Normalizer.normalize(query == null ? "" : query, java.text.Normalizer.Form.NFKC).split("[\\s、。,.!?！？「」]+"))
            if (w.codePointCount(0, w.length()) >= 2 && !words.contains(w)) words.add(w);
        words.sort((a, b) -> b.length() - a.length());
        return words.subList(0, Math.min(2, words.size()));
    }

    // ---------------------------------------------------------------- binding and position

    StoryGraph bind(WorkRef ref, String app, String activity, String screenText, long wall) {
        if (ref == null) { current = null; return null; }
        StoryGraph g = works.computeIfAbsent(ref.key(), k -> new StoryGraph(ref.key(), ref.title()));
        if (current != g) { lastObserved = 0; recall.protect(g.key); reindexWork(g); }
        // A shared session that starts again after a break is worth recalling out loud once.
        if (g.lastWall() > 0 && wall - g.lastWall() >= SharedHistory.SESSION_GAP && g.frontier() >= 0)
            pendingResume = resumeOf(g, wall);
        current = g;
        long clock = playerClock(screenText);
        long pos;
        int episode = Math.max(ref.episode(), 0);
        long previous = g.current();
        if (clock >= 0) pos = StoryGraph.position(episode, clock);
        else if (previous < 0 || StoryGraph.episode(previous) != episode) pos = StoryGraph.position(episode, 0);
        else {
            long elapsed = lastObserved == 0 ? 0 : wall - lastObserved;
            // A long pause is a break, not unobserved viewing; continue from the last position.
            pos = elapsed <= 0 || elapsed > SharedHistory.SESSION_GAP ? previous : previous + elapsed;
        }
        lastObserved = wall;
        g.advance(pos, wall);
        bond.shared(g.key, g.title, app, activity, wall, g.frontier());
        dirty = true;
        return g;
    }

    /** Returns and clears the pending resume moment. */
    Resume takeResume() { Resume r = pendingResume; pendingResume = null; return r; }

    private Resume resumeOf(StoryGraph g, long wall) {
        long cap = g.cap();
        String last = "", question = "", user = "", feeling = "";
        for (int i = g.events().size() - 1; i >= 0; i--) {
            StoryGraph.Event e = g.events().get(i);
            if (e.pos > cap || e.disabled) continue;
            if (last.isEmpty() && "event".equals(e.kind) && e.importance >= 40) last = e.text;
            if (feeling.isEmpty() && "feeling".equals(e.kind)) feeling = e.text;
            if (user.isEmpty() && "opinion".equals(e.kind) && "user".equals(e.holder)) user = e.text;
        }
        var open = g.open(cap);
        if (!open.isEmpty()) question = open.get(open.size() - 1).text;
        Bond.Experience x = bond.experience(g.key);
        return new Resume(g.title, g.current(), wall - g.lastWall(), last, question, user, feeling, x == null ? 0 : x.sessions);
    }

    /**
     * A character Engawa feels strongly about appears on screen again. Device-only: returns the lasting
     * feeling (anger, disappointment, affection, worry) at most once per four minutes per character.
     */
    Appraisal.Feeling reappearance(String screenText, long wall) {
        if (current == null || screenText == null || screenText.isBlank()) return Appraisal.Feeling.NONE;
        StoryGraph g = current;
        String norm = StoryGraph.normalize(screenText);
        Appraisal.Feeling best = Appraisal.Feeling.NONE;
        for (StoryGraph.Entity e : g.entities()) {
            if (e.provisional || e.disabled || !g.hasImpression(e.id) || norm.length() < 2) continue;
            boolean seen = norm.contains(StoryGraph.normalize(e.name));
            for (String a : e.aliases) seen |= norm.contains(a);
            if (!seen || wall - lastReappearance.getOrDefault(e.id, 0L) < 4 * 60000L) continue;
            double[] v = g.impression(e.id).values;
            String[][] map = {{"angry", "怒り"}, {"disappointed", "失望"}, {"win", "好意"}, {"worry", "同情"}};
            double[] strength = {at(v, Appraisal.ANGER), at(v, Appraisal.DISAPPOINT), at(v, Appraisal.LIKE), at(v, Appraisal.SYMPATHY) * .8};
            for (int i = 0; i < map.length; i++) if (strength[i] >= .3 && strength[i] * .7 > best.intensity())
                best = new Appraisal.Feeling(map[i][0], map[i][1], strength[i] * .7, e.id, e.label(), e.label() + "がまた出てきた（" + map[i][1] + "が続いている）");
        }
        if (best.present()) lastReappearance.put(best.target(), wall);
        return best;
    }

    private static double at(double[] v, int i) { return i < v.length ? v[i] : 0; }

    // ---------------------------------------------------------------- writing

    /** Device-detected outcome words become episodic events without any model call. */
    void device(List<SceneEvent> events, long wall) {
        if (current == null) return;
        for (SceneEvent e : events) if (e.kind() == SceneEvent.Kind.OUTCOME && e.importance() >= 60) {
            var stored = current.event("event", e.detail() + "（端末内の検出・意味は未確定）", List.of(), e.importance(), e.confidence(), "", current.cap(), wall, 0, "");
            if (stored != null) put(current, stored);
        }
    }

    /**
     * Applies the story part of an observation. {@code evidence} is the screen text and recognized
     * speech of that observation; an "observed" claim whose words are not in it is downgraded to inferred.
     */
    Predictions predictions() { return predictions; }

    /** Scope of predictions: the bound work, or the app for games without a named work. */
    String scope(String app) { return current != null ? current.key : app == null || app.isBlank() ? "" : "app:" + app; }

    /** Returns and clears the predictions settled since the last call. */
    List<Predictions.Result> takeSettled() { List<Predictions.Result> out = new ArrayList<>(settled); settled.clear(); return out; }

    /** Answer check for predictions of an app without a named work (games), against the screen only. */
    void observeApp(String app, String screen, long wall, java.util.Map<Long, String> checks) {
        if (current != null || app == null || app.isBlank()) return;
        String sc = scope(app);
        StoryNote device = RuleStory.extract(screen);
        List<String> observed = new ArrayList<>();
        if (!device.scene().isEmpty()) observed.add(device.scene());
        if (screen != null && !screen.isBlank()) observed.add(screen);
        var judged = predictions.observe(sc, observed, -1, Long.MAX_VALUE, wall, checks);
        predictions.expire(sc, -1, wall);
        if (!judged.isEmpty()) { settled.addAll(judged); dirty = true; }
    }

    /**
     * The model's checks for the frame just applied (v3 think reply, NarrativeLink.modelReply). Each check counts only
     * with its quoted sentence on this screen, re-read by PredictionJudge; nothing else about the story is recorded.
     */
    void check(String app, String screen, java.util.Map<Long, String> checks, long wall) {
        if (checks == null || checks.isEmpty()) return;
        if (current == null) { observeApp(app, screen, wall, checks); return; }
        StoryGraph g = current;
        long pos = g.cap();
        var judged = predictions.observe(g.key, judgedTexts(screen, RuleStory.extract(screen)), pos, g.cap(), wall, checks, names(g), canon(g));
        for (var r : judged) {
            var e = g.event("check", "予想#" + r.prediction().id + "「" + r.prediction().expect + "」は" + r.prediction().status.label()
                    + (r.prediction().evidence.isEmpty() ? "" : "（" + r.prediction().evidence + "）"), List.of(), 60, 100, r.feeling().event(), pos, wall, 0, "engawa");
            if (e != null) put(g, e);
        }
        if (!judged.isEmpty()) { settled.addAll(judged); dirty = true; }
    }

    /** An explicit game result banner (RoundReaction). */
    void round(String app, boolean won, long wall) {
        settled.addAll(predictions.round(scope(app), won, wall));
        dirty = true;
    }

    /**
     * Records Engawa's own prediction, judged first against nothing (a prediction is never settled by the
     * observation that produced it). The basis must share words with what was observed.
     */
    Predictions.Prediction predict(String app, Predictions.Guess guess, boolean game, String evidence, String said, long wall) {
        if (guess == null) return null;
        String sc = scope(app);
        String context = evidence + " " + (current == null ? "" : recentText(current));
        var p = predictions.propose(sc, current == null ? "" : current.title, guess.subject(), guess.expect(), guess.basis(),
                guess.confidence(), game, current == null ? -1 : current.cap(), wall, context, said, guess.revises());
        if (p != null) {
            dirty = true;
            if (current != null) {
                var e = current.event("prediction", "予想#" + p.id + " " + p.expect + (p.revises > 0 ? "（予想#" + p.revises + "を考え直した）" : ""), guess.subject().isEmpty() ? List.of() : List.of(guess.subject()),
                        55, p.confidence, "", current.cap(), wall, 0, "engawa");
                if (e != null) put(current, e);
            }
        }
        return p;
    }

    private static String recentText(StoryGraph g) {
        StringBuilder b = new StringBuilder();
        for (int i = g.events().size() - 1; i >= 0 && b.length() < 800; i--) {
            var e = g.events().get(i);
            if (e.pos <= g.cap() && ("event".equals(e.kind) || "opinion".equals(e.kind))) b.append(e.text).append(' ');
        }
        return b.toString();
    }

    Applied apply(StoryNote note, String evidence, int score, String emotion, String spoken, long wall) {
        return apply(note, evidence, score, emotion, spoken, wall, java.util.Map.of());
    }

    Applied apply(StoryNote note, String evidence, int score, String emotion, String spoken, long wall, java.util.Map<Long, String> checks) {
        List<StoryGraph.Op> ops = new ArrayList<>();
        if (current == null || note == null) return new Applied(ops, "", 0, 0);
        StoryGraph g = current;
        long pos = g.cap();
        String seen = StoryGraph.normalize(evidence);
        int stored = 0;
        Map<Long, double[]> before = new HashMap<>();
        for (StoryGraph.Entity e : g.entities()) if (g.hasImpression(e.id)) before.put(e.id, g.impression(e.id).values.clone());
        List<StoryGraph.Outcome> outcomes = new ArrayList<>();
        StoryGraph.Event scene = null;
        if (!note.scene().isEmpty()) {
            scene = g.event("event", note.scene(), note.people(), note.importance(), score, emotion, pos, wall, 0, "");
            if (scene != null) {
                if (!note.cause().isEmpty()) scene.cause = causeOf(g, note.cause(), scene.id, pos);
                stored++;
            }
        }
        for (StoryNote.Claim c : note.claims()) {
            if ("別名".equals(c.relation())) {
                // An alias merges identities, so it needs the name and the alias on screen.
                boolean onScreen = seen.contains(StoryGraph.normalize(c.subject())) && seen.contains(StoryGraph.normalize(c.value()));
                ops.add(onScreen && g.alias(g.resolve(c.subject(), pos), c.value(), StoryGraph.Status.OBSERVED) ? StoryGraph.Op.UPDATE : StoryGraph.Op.REJECTED);
                continue;
            }
            boolean verified = "observed".equals(c.status()) && seen.contains(StoryGraph.normalize(c.subject()))
                    && (c.value().isEmpty() || seen.contains(StoryGraph.normalize(c.value())))
                    && (c.object().isEmpty() || seen.contains(StoryGraph.normalize(c.object())))
                    && !claimContested(c.subject(), c.value(), evidence);
            StoryGraph.Status status = verified ? StoryGraph.Status.OBSERVED : StoryGraph.Status.INFERRED;
            int confidence = verified ? score : Math.round(score * .8f);
            var outcome = g.assertFact(c.subject(), c.relation(), c.object(), c.value(), status, confidence, pos, wall,
                    scene == null ? 0 : scene.id, verified ? "screen" : "model");
            ops.add(outcome.op());
            outcomes.add(outcome);
            if (outcome.fact() != null && outcome.op() != StoryGraph.Op.REJECTED) {
                stored++;
                impress(g, outcome.fact().subject, c.relation() + " " + c.value() + " " + note.scene(), scene == null ? 0 : scene.id, pos, confidence);
            }
        }
        if (scene != null) for (long id : scene.entities) impress(g, id, note.scene(), scene.id, pos, score);
        if (!note.question().isEmpty() && g.event("question", note.question(), note.people(), 55, score, "", pos, wall, scene == null ? 0 : scene.id, "") != null) stored++;
        if (!note.foreshadow().isEmpty() && g.event("foreshadow", note.foreshadow(), note.people(), 60, Math.min(score, 70), "", pos, wall, scene == null ? 0 : scene.id, "") != null) stored++;
        boolean resolvedOne = false;
        if (!note.resolved().isEmpty()) for (StoryGraph.Event open : g.open(pos))
            // A question counts as answered only after it stayed open for five minutes of the story;
            // models often ask and "resolve" the same thing on consecutive observations.
            if (Rules.relevance(note.resolved(), open.text) >= 2) {
                g.resolveQuestion(open.id);
                resolvedOne = open.pos <= pos - 2 * StoryGraph.SCENE_MS || StoryGraph.episode(open.pos) < StoryGraph.episode(pos);
                break;
            }
        if (spoken != null && !spoken.isBlank()) {
            var opinion = g.event("opinion", spoken, note.people(), 45, 100, emotion, pos, wall, scene == null ? 0 : scene.id, "engawa");
            if (opinion != null) { Bond.Experience x = bond.experience(g.key); if (x != null) x.engawaOpinions++; }
        }
        // Appraise against what Engawa felt before this scene, then let the feeling persist on the person.
        Appraisal.Feeling felt = Appraisal.appraise(g, note.scene(), scene == null ? new long[0] : scene.entities, outcomes,
                (id, dim) -> { double[] v = before.get(id); return v == null || dim >= v.length ? 0 : v[dim]; },
                resolvedOne, note.resolved());
        // The model's scene line may omit the act ("権利書を渡す" for a betrayal); the device phrase of the
        // same screen is appraised too and the stronger feeling wins.
        StoryNote device = RuleStory.extract(evidence);
        // Answer check against this observation only; spoiler and evidence rules are inside Predictions.
        var judged = predictions.observe(g.key, judgedTexts(evidence, device), pos, g.cap(), wall, checks, names(g), canon(g));
        settled.addAll(judged);
        predictions.expire(g.key, pos, wall);
        for (var r : judged) {
            var e = g.event("check", "予想#" + r.prediction().id + "「" + r.prediction().expect + "」は" + r.prediction().status.label()
                    + (r.prediction().evidence.isEmpty() ? "" : "（" + r.prediction().evidence + "）"), List.of(), 60, 100, r.feeling().event(), pos, wall, 0, "engawa");
            if (e != null) stored++;
        }
        if (!device.scene().isEmpty() && !device.scene().equals(note.scene())) {
            List<Long> ids = new ArrayList<>();
            for (String name : device.people()) { var e = g.lookup(name); if (e != null) ids.add(e.id); }
            Appraisal.Feeling alt = Appraisal.appraise(g, device.scene(), ids.stream().mapToLong(Long::longValue).toArray(), List.of(),
                    (id, dim) -> { double[] v = before.get(id); return v == null || dim >= v.length ? 0 : v[dim]; }, false, "");
            if (alt.intensity() > felt.intensity()) felt = alt;
        }
        if (felt.present()) {
            long cause = scene == null ? 0 : scene.id;
            if (felt.target() != 0) switch (felt.event()) {
                case "angry" -> g.impress(felt.target(), Appraisal.ANGER, .35 * felt.intensity(), cause, pos);
                case "disappointed" -> { g.impress(felt.target(), Appraisal.DISAPPOINT, .4 * felt.intensity(), cause, pos);
                    g.impress(felt.target(), Appraisal.TRUST, -.25 * felt.intensity(), cause, pos);
                    g.impress(felt.target(), Appraisal.LIKE, -.3 * felt.intensity(), cause, pos); }
                case "surprise" -> g.impress(felt.target(), Appraisal.INTEREST, .15 * felt.intensity(), cause, pos);
                default -> { }
            }
            if (felt.intensity() >= .45) {
                var memo = g.event("feeling", felt.reason() + "（" + felt.label() + "）", felt.targetName().isEmpty() ? List.of() : List.of(felt.targetName()),
                        (int) Math.round(40 + 50 * felt.intensity()), 100, felt.event(), pos, wall, cause, "engawa");
                if (memo != null) stored++;
            }
        }
        if (note.scene().matches(".*(和解|謝|仲直り|許).*")) for (long id : scene == null ? new long[0] : scene.entities)
            if (g.hasImpression(id) && g.impression(id).values[Appraisal.ANGER] > 0)
                g.impress(id, Appraisal.ANGER, -Math.min(.3, g.impression(id).values[Appraisal.ANGER]), scene.id, pos);
        maintain(g);
        reindexWork(g);
        dirty = true;
        return new Applied(ops, felt.event(), felt.present() ? felt.valence() : 0, stored, felt);
    }

    /**
     * E2E-007: an "observed" claim is not verified when the evidence itself states a different value for the same
     * subject (e.g. OCR subtitle 「鍵は海に捨てた」 together with a conflicting 「鍵は金庫にしまった」).
     */
    private static boolean claimContested(String subject, String value, String evidence) {
        String subjectN = StoryGraph.normalize(subject), valueN = StoryGraph.normalize(value);
        if (subjectN.isEmpty() || valueN.isEmpty() || evidence == null) return false;
        String text = java.text.Normalizer.normalize(evidence, java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        for (String clause : text.split("[。．.!！?？\\n/]+")) {
            String c = clause.replaceAll("[\\s「」『』\\[\\]（）()、,：:]+", "");
            for (int at = c.indexOf(subjectN + "は"); at >= 0; at = c.indexOf(subjectN + "は", at + 1)) {
                String candidate = leadingNoun(c.substring(at + subjectN.length() + 1));
                if (!candidate.isEmpty() && !candidate.equals(valueN) && !valueN.contains(candidate) && !candidate.contains(valueN))
                    return true;
            }
        }
        return false;
    }

    private static String leadingNoun(String rest) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < rest.length(); ) {
            int cp = rest.codePointAt(i);
            if (!Character.isLetterOrDigit(cp) || Character.UnicodeScript.of(cp) == Character.UnicodeScript.HIRAGANA) break;
            out.appendCodePoint(cp);
            i += Character.charCount(cp);
        }
        return out.toString();
    }

    /**
     * E2E-007 correction: 「字幕が間違っている。鍵は海じゃなくて金庫にしまった」 retracts the old observed value and
     * records the user-confirmed replacement in the same relation. Returns true when a stored fact was corrected.
     */
    private static final Pattern CORRECTION = Pattern.compile(
            "([\\p{L}\\p{N}_]{1,12})は(.{1,16}?)(?:じゃなくて|じゃなく|ではなく|でなく)(.{1,30})");

    private boolean applyUserCorrection(StoryGraph g, String message, long wall) {
        if (message == null || message.isBlank()) return false;
        String norm = java.text.Normalizer.normalize(message, java.text.Normalizer.Form.NFKC);
        boolean changed = false;
        for (String clause : norm.split("[。．.!！?？\\n]+")) {
            Matcher m = CORRECTION.matcher(clause.strip());
            if (!m.find()) continue;
            String subject = m.group(1).strip(), oldValue = leadingNoun(m.group(2).strip()), newValue = leadingNoun(m.group(3).strip());
            if (subject.isEmpty() || oldValue.isEmpty() || newValue.isEmpty() || oldValue.equals(newValue)) continue;
            StoryGraph.Entity entity = g.lookup(subject);
            if (entity == null) continue;
            String oldNorm = StoryGraph.normalize(oldValue);
            List<StoryGraph.Fact> targets = new ArrayList<>();
            for (StoryGraph.Fact f : g.facts()) {
                if (f.subject == entity.id && !f.retracted && !f.disabled && f.validFrom <= g.cap()
                        && StoryGraph.normalize(f.value).equals(oldNorm)) targets.add(f);
            }
            if (targets.isEmpty()) continue;
            String relation = targets.get(0).relation;
            long pos = g.cap();
            for (StoryGraph.Fact f : targets) {
                f.retracted = true;
                f.invalidAt = Math.min(f.invalidAt, pos);
                f.expiredAt = wall;
                f.contested = false;
            }
            StoryGraph.Outcome outcome = g.assertFact(entity.name, relation, "", newValue, StoryGraph.Status.CONFIRMED,
                    100, pos, wall, 0, "user");
            if (outcome.fact() != null) {
                for (StoryGraph.Fact f : targets) f.supersededBy = outcome.fact().id;
                changed = true;
            }
        }
        return changed;
    }

    private static long causeOf(StoryGraph g, String cause, long self, long pos) {
        long best = 0;
        int bestScore = 1;
        for (StoryGraph.Event e : g.events()) {
            if (e.id == self || e.pos > pos || !"event".equals(e.kind)) continue;
            int r = Rules.relevance(cause, e.text);
            if (r > bestScore) { bestScore = r; best = e.id; }
        }
        return best;
    }

    /** Device rules turn observed actions into Engawa's impression of a character. Facts are never touched. */
    private static void impress(StoryGraph g, long entity, String text, long cause, long pos, int confidence) {
        double w = Math.max(0, Math.min(100, confidence)) / 100.0 * .6;
        if (text.matches(".*(助け|守っ|救っ|かば|優し).*")) { g.impress(entity, 0, .15 * w, cause, pos); g.impress(entity, 2, .15 * w, cause, pos); }
        if (text.matches(".*(裏切|嘘|騙|隠し).*")) { g.impress(entity, 2, -.3 * w, cause, pos); g.impress(entity, 1, .25 * w, cause, pos); }
        if (text.matches(".*(攻撃|脅|襲).*")) { g.impress(entity, 1, .2 * w, cause, pos); g.impress(entity, 0, -.1 * w, cause, pos); }
        if (text.matches(".*(泣|傷つ|失っ|負傷|孤独|捕ま).*")) g.impress(entity, 3, .2 * w, cause, pos);
        if (text.matches(".*(謎|秘密|正体|過去).*")) g.impress(entity, 4, .15 * w, cause, pos);
    }

    /** The user's own remark. Stored as the user's opinion; never mixed with Engawa's. */
    void userComment(String message, long wall) {
        if (current == null || message == null || message.isBlank()) return;
        StoryGraph g = current;
        String text = message.strip();
        List<String> names = mentioned(g, text);
        var opinion = g.event("opinion", text.substring(0, Math.min(text.length(), 120)), names, 50, 100, "", g.cap(), wall, 0, "user");
        if (opinion == null) return;
        Bond.Experience x = bond.experience(g.key);
        if (x != null) x.userOpinions++;
        int polarity = Bond.polarity(text);
        if (names.isEmpty()) { bond.signal("user", "作品「" + g.title + "」", polarity, wall, g.key); bond.mention("user", g.title, wall); }
        for (String name : names) {
            var e = g.lookup(name);
            String label = "「" + g.title + "」の" + (e == null ? name : e.label());
            bond.signal("user", label, polarity, wall, g.key);
            bond.mention("user", label, wall);
        }
        if (applyUserCorrection(g, text, wall)) scheduleNarrativeEvent(g, "利用者の訂正", wall);
        reindexWork(g);
        dirty = true;
    }

    private void scheduleNarrativeEvent(StoryGraph g, String text, long wall) {
        var e = g.event("opinion", text + "（記憶の訂正）", List.of(), 60, 100, "", g.cap(), wall, 0, "user");
        if (e != null) labels.put(id(g.key + "/e/" + e.id), "利用者の訂正");
    }

    static List<String> mentioned(StoryGraph g, String text) {
        List<String> names = new ArrayList<>();
        String norm = StoryGraph.normalize(text);
        for (StoryGraph.Entity e : g.entities()) {
            if (e.provisional || e.disabled) continue;
            boolean hit = norm.contains(StoryGraph.normalize(e.name));
            for (String a : e.aliases) hit |= norm.contains(a);
            if (hit && names.size() < 4) names.add(e.label());
        }
        return names;
    }

    private void maintain(StoryGraph g) {
        if (g.events().size() > 600) g.compact(g.cap() - 20 * 60000L, 1200, 55);
        else g.rebuildDigests();
    }

    // ---------------------------------------------------------------- reading

    /** Retrieval plus a budgeted prompt block. Recalling does not imply speaking. */
    Context context(String query, long wall, int tokenBudget) {
        Set<String> keys = new HashSet<>();
        String work = current == null ? "" : current.key;
        long cap = current == null ? Long.MAX_VALUE : current.cap();
        if (current != null) for (String name : mentioned(current, query)) {
            var e = current.lookup(name);
            if (e != null) keys.add(current.key + "/" + e.id);
        }
        var hits = recall.search(query, keys, work, cap, wall, 6, options);
        if (longTail != null && !covers(hits, query)) {
            indexEntries(longTail.apply(query));
            hits = recall.search(query, keys, work, cap, wall, 6, options);
        }
        List<String> lines = new ArrayList<>();
        List<Long> found = new ArrayList<>();
        for (var h : hits) {
            found.add(h.item().id());
            lines.add(render(h));
        }
        recall.used(hits);
        String core = current == null ? "" : core(current, wall);
        var blocks = NarrativeRecall.budget(core, lines, bond.describe(wall) + opinionsLine(), tokenBudget);
        StringBuilder text = new StringBuilder();
        int tokens = 0;
        for (var b : blocks) if (!b.text().isEmpty()) {
            text.append(switch (b.name()) {
                case "core" -> "作品の文脈（端末内の記録。推測と確認済みを区別）\n";
                case "recall" -> "関連する記憶（想起しても話す必要はない）\n";
                default -> "利用者との関係（推測を含む）\n";
            }).append(b.text()).append('\n');
            tokens += b.tokens();
        }
        return new Context(text.toString().strip(), lines, found, tokens, core);
    }

    private String render(NarrativeRecall.Hit h) {
        var it = h.item();
        String when = it.pos() >= 0 ? StoryGraph.describe(it.pos()) : it.wall() > 0 ? java.text.DateFormat.getDateInstance().format(new java.util.Date(it.wall())) : "";
        String other = current != null && !it.work().isEmpty() && !it.work().equals(current.key) ? "別作品 " : "";
        String label = labels.getOrDefault(it.id(), it.layer());
        return "#" + it.id() + " " + other + label + (when.isEmpty() ? "" : " " + when) + (h.linked() ? " 関連" : "") + ": "
                + it.text().substring(0, Math.min(it.text().length(), 140));
    }

    /**
     * What answer checks may use: the screen and heard text, and the device's own action phrase. The model's
     * scene line is a summary that may guess, so it is not evidence for a result.
     */
    private static List<String> judgedTexts(String evidence, StoryNote device) {
        List<String> out = new ArrayList<>();
        if (evidence != null && !evidence.isBlank()) out.add(evidence);
        if (!device.scene().isEmpty()) out.add(device.scene());
        return out;
    }

    private static java.util.Set<String> names(StoryGraph g) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (StoryGraph.Entity e : g.entities()) if (!e.disabled && !e.provisional) { out.add(e.name); out.addAll(e.aliases); }
        return out;
    }

    private static java.util.function.UnaryOperator<String> canon(StoryGraph g) {
        return name -> { StoryGraph.Entity e = g.lookup(name); return e == null ? name : e.name; };
    }

    /** Prompt block of predictions for an app or the bound work. */
    String predictionPrompt(String app) {
        String sc = scope(app);
        return sc.isEmpty() ? "" : predictions.prompt(sc, current == null ? Long.MAX_VALUE : current.cap());
    }

    private String core(StoryGraph g, long wall) {
        long cap = g.cap();
        StringBuilder out = new StringBuilder("作品「" + g.title + "」 現在 " + StoryGraph.describe(Math.max(0, g.current())));
        Bond.Experience x = bond.experience(g.key);
        if (x != null && x.sessions > 1) out.append(" / 一緒に見るのは").append(x.sessions).append("回目");
        out.append("\n");
        for (StoryGraph.Event e : g.events()) if ("gap".equals(e.kind) && e.pos <= cap) out.append("未観測: ").append(e.text).append("（内容は不明として扱う）\n");
        Map<Long, Integer> weight = new HashMap<>();
        for (StoryGraph.Event e : g.events()) if (e.pos <= cap && !e.disabled) for (long id : e.entities) weight.merge(id, 1, Integer::sum);
        for (StoryGraph.Fact f : g.facts()) if (f.visibleBy(cap)) { weight.merge(f.subject, 2, Integer::sum); if (f.object != 0) weight.merge(f.object, 1, Integer::sum); }
        List<Long> people = new ArrayList<>(weight.keySet());
        people.removeIf(id -> g.find(id) == null || g.find(id).provisional || g.find(id).disabled);
        people.sort((a, b) -> weight.get(b) - weight.get(a));
        for (long id : people.subList(0, Math.min(6, people.size()))) {
            StoryGraph.Entity e = g.find(id);
            List<String> facts = new ArrayList<>();
            for (StoryGraph.Fact f : g.factsAt(id, cap)) if (f.subject == id && facts.size() < 3) facts.add(g.render(f));
            out.append("人物 ").append(e.label());
            if (!e.aliases.isEmpty()) out.append("（別名 ").append(String.join("・", e.aliases)).append("）");
            if (!facts.isEmpty()) out.append(": ").append(String.join("、", facts));
            if (g.hasImpression(id)) {
                String stance = Appraisal.stance(g.impression(id));
                out.append(" / Engawa は").append(stance.isEmpty() ? "まだ判断中" : stance).append("（").append(impression(g.impression(id))).append("）");
            }
            out.append("\n");
        }
        int shown = 0;
        for (StoryGraph.Event q : g.open(cap)) {
            if (shown++ >= 3) break;
            out.append(q.kind.equals("question") ? "未解決の疑問: " : "伏線の可能性: ").append(q.text).append("\n");
        }
        for (StoryGraph.Digest d : g.digests()) if (d.level == 2 && d.to < StoryGraph.position(StoryGraph.episode(cap), 0) && StoryGraph.episode(d.from) >= StoryGraph.episode(cap) - 2)
            out.append("第").append(StoryGraph.episode(d.from)).append("話の要点: ").append(d.text).append("\n");
        String guesses = predictions.prompt(g.key, cap);
        if (!guesses.isEmpty()) out.append(guesses).append("\n");
        return out.toString().strip();
    }

    static String impression(StoryGraph.Impression im) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < im.values.length; i++) if (Math.abs(im.values[i]) >= .1)
            parts.add(StoryGraph.Impression.DIMENSIONS[i] + String.format(Locale.ROOT, "%+.1f", im.values[i]));
        return parts.isEmpty() ? "なし" : String.join(" ", parts);
    }

    private String opinionsLine() {
        if (current == null) return "";
        StringBuilder user = new StringBuilder(), mine = new StringBuilder();
        for (int i = current.events().size() - 1; i >= 0; i--) {
            StoryGraph.Event e = current.events().get(i);
            if (!("opinion".equals(e.kind) || "feeling".equals(e.kind)) || e.pos > current.cap()) continue;
            StringBuilder target = "user".equals(e.holder) ? user : mine;
            if (target.length() > 120) continue;
            if (target.length() > 0) target.append(" / ");
            target.append(e.text);
        }
        return (user.length() == 0 ? "" : "\n利用者の感想: " + user) + (mine.length() == 0 ? "" : "\nEngawa の感想: " + mine);
    }

    // ---------------------------------------------------------------- index

    private long id(String key) {
        return ids.computeIfAbsent(key, k -> nextItem++);
    }

    private void put(StoryGraph g, StoryGraph.Event e) {
        if (e.disabled || "gap".equals(e.kind)) return;
        Set<String> keys = new HashSet<>();
        for (long id : e.entities) keys.add(g.key + "/" + id);
        String layer = switch (e.kind) {
            case "opinion" -> "user".equals(e.holder) ? "利用者の感想" : "Engawa の感想";
            case "feeling" -> "Engawa の気持ち";
            case "prediction" -> "Engawa の予想";
            case "check" -> "予想の答え合わせ";
            case "question" -> "未解決の疑問";
            case "foreshadow" -> "伏線の可能性";
            default -> "出来事・推測" + e.confidence;
        };
        String key = g.key + "/e/" + e.id;
        long cause = e.cause == 0 ? 0 : id(g.key + "/e/" + e.cause);
        recall.put(new NarrativeRecall.Item(id(key), layer, g.key, keys, e.text, e.importance, e.emotion.isEmpty() ? 0 : 60,
                e.wall, e.pos, e.confidence, false, e.holder, cause));
        labels.put(id(key), layer);
    }

    private void reindexWork(StoryGraph g) { indexWork(g, true); }

    /** Full index for the bound work; other works contribute their important records only. */
    private void indexWork(StoryGraph g, boolean full) {
        recall.removeWork(g.key);
        for (StoryGraph.Event e : g.events()) if (full || e.importance >= 70 || "opinion".equals(e.kind) || "feeling".equals(e.kind)
                || "prediction".equals(e.kind) || "check".equals(e.kind)) put(g, e);
        for (StoryGraph.Fact f : g.facts()) {
            if (f.retracted || f.disabled || !full && f.status.strength < StoryGraph.Status.OBSERVED.strength) continue;
            Set<String> keys = new HashSet<>();
            keys.add(g.key + "/" + f.subject);
            if (f.object != 0) keys.add(g.key + "/" + f.object);
            String key = g.key + "/f/" + f.id;
            String layer = (f.invalidAt != Long.MAX_VALUE ? "過去の事実" : "事実") + "・" + f.status.label;
            recall.put(new NarrativeRecall.Item(id(key), layer, g.key, keys, g.render(f), 60, 0, f.recordedAt, f.validFrom,
                    f.confidence, f.status == StoryGraph.Status.CONFIRMED, "", id(g.key + "/e/" + f.cause)));
            labels.put(id(key), layer);
        }
        for (StoryGraph.Digest d : g.digests()) {
            if (!full && d.level < 3) continue;
            String key = g.key + "/d/" + d.level + "/" + d.from;
            String layer = d.level == 1 ? "digest:場面" : d.level == 2 ? "digest:話" : "digest:作品";
            recall.put(new NarrativeRecall.Item(id(key), layer, g.key, Set.of(), "「" + g.title + "」" + d.text, 50, 0, g.lastWall(),
                    d.level == 3 ? d.from : d.to, 70, false, "", 0));
            labels.put(id(key), layer.substring(7) + "の要約（元 " + d.sources.size() + " 件）");
        }
    }

    // ---------------------------------------------------------------- persistence and deletion

    boolean dirty() { return dirty; }

    void save() {
        if (current != null) store.write("work:" + current.key, current.toJson());
        store.write("bond", bond.toJson());
        store.write("predictions", predictions.toJson());
        dirty = false;
    }

    /** Saves a work edited in the settings screen and refreshes its retrieval entries. */
    void saveWork(StoryGraph g) {
        indexWork(g, g == current);
        store.write("work:" + g.key, g.toJson());
        store.write("bond", bond.toJson());
    }

    /** Removes the work and everything derived from it (index entries, opinions, preference signals). */
    void deleteWork(String key) {
        StoryGraph g = works.remove(key);
        if (g == null) return;
        if (current == g) { current = null; pendingResume = null; }
        // Entries tagged with the work carry work=key too and are removed by removeWork; Store rows whose text names
        // the deleted work (e.g. 「読書メモ：静かなページの栞…」) are dropped now and suppressed from the current process.
        recall.removeWork(key);
        for (String entryKey : new ArrayList<>(entryKeys)) {
            String body = entryTexts.getOrDefault(entryKey, "");
            if (!g.title.isEmpty() && body.contains(g.title)) {
                dropEntry(entryKey);
                suppressedEntries.add(entryKey);
            }
        }
        lastReappearance.clear();
        settled.clear();
        bond.forgetWork(key, g.title);
        predictions.forgetScope(key);
        store.delete("work:" + key);
        store.write("bond", bond.toJson());
        store.write("predictions", predictions.toJson());
    }

    void forgetEvent(String work, long eventId) {
        StoryGraph g = works.get(work);
        if (g == null) return;
        g.forgetEvent(eventId);
        indexWork(g, g == current);
        store.write("work:" + g.key, g.toJson());
    }

    /**
     * Phase 12: deletion hook used by Store.delete when no overlay/NarrativeMemory instance is running.
     * Purges stored predictions whose recorded text repeats the deleted memory body and writes the cleaned row.
     */
    static void forgetStoredText(Persistence store, String deletedText) {
        if (store == null || deletedText == null || deletedText.isBlank()) return;
        try {
            String raw = store.read("predictions");
            if (raw == null || raw.isEmpty()) return;
            Predictions p = Predictions.fromJson(raw);
            if (p.forgetText(deletedText) > 0) store.write("predictions", p.toJson());
        } catch (RuntimeException ignored) {}
    }

    void clearAll() {
        for (String key : new ArrayList<>(works.keySet())) store.delete("work:" + key);
        works.clear();
        recall.clear();
        bond.clear();
        predictions.clear();
        store.delete("bond");
        store.delete("predictions");
        current = null;
        pendingResume = null;
        lastReappearance.clear();
        settled.clear();
        entryKeys.clear();
        entryTexts.clear();
        suppressedEntries.clear();
        ids.clear();
        labels.clear();
        dirty = false;
    }

    String summary() {
        int events = 0, facts = 0;
        for (StoryGraph g : works.values()) { events += g.events().size(); facts += g.facts().size(); }
        return String.format(Locale.ROOT, "物語記憶 作品 %d / 出来事 %d / 事実 %d / 検索対象 %d", works.size(), events, facts, recall.size());
    }
}
