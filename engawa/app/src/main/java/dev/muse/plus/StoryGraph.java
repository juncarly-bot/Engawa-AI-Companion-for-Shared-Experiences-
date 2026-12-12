package dev.muse.plus;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Work-scoped temporal knowledge graph for one film, series or story game, kept in story time.
 *
 * Distilled, not imported:
 * - Graphiti (Apache-2.0, d34b01a4c3931ee320ced9ac72756075f970d3d1, edge_operations.resolve_edge_contradictions):
 *   facts carry a validity interval; a later contradicting fact closes the older one at its own start
 *   instead of deleting it. Here the clock is the viewing position, not wall time.
 * - mem0 (Apache-2.0, 50d6f4435b39a94fcc410fc25b45e237849d3bc5, DEFAULT_UPDATE_MEMORY_PROMPT): the
 *   ADD / UPDATE / DELETE / NONE outcome, decided by deterministic rules on structured input
 *   instead of an extra model call. DELETE becomes INVALIDATE or RETRACT so nothing is lost.
 * - N.E.K.O. (Apache-2.0, da21be76fbdf4ae3d85483d32d722679314ed382, docs/design/memory-evidence-rfc.md):
 *   reinforcement is never earned from the companion's own statements.
 * - RAPTOR (MIT, 7da1d48a7e1d7dec61a63c9d9aae84e2dfaa5767; arXiv:2401.18059): a tree of summaries over
 *   event → scene → episode → work. Unlike RAPTOR, summaries are extractive and always rebuilt from
 *   the retained leaf events, with their ids, so repeated summarization cannot drift.
 */
final class StoryGraph {
    enum Status {
        UNVERIFIED(1, "未確認"), INFERRED(2, "推測"), OBSERVED(3, "観測"), CONFIRMED(4, "利用者が確認");
        final int strength; final String label;
        Status(int strength, String label) { this.strength = strength; this.label = label; }
        static Status of(String raw) {
            if (raw == null) return UNVERIFIED;
            return switch (raw.toLowerCase(Locale.ROOT)) {
                case "confirmed" -> CONFIRMED;
                case "observed" -> OBSERVED;
                case "inferred" -> INFERRED;
                default -> UNVERIFIED;
            };
        }
    }

    enum Op { ADD, UPDATE, NONE, INVALIDATE, RETRACT, CONTESTED, REJECTED }

    static final long EPISODE = 1_000_000_000L;
    static final long SCENE_MS = 5 * 60 * 1000L;
    /** Relations whose later contradiction means an earlier mistake, not a change in the story. */
    static final Set<String> STABLE = Set.of("正体", "本名", "血縁", "出身");
    /** Single-valued relations; anything else is a set of values (e.g. 持ち物). */
    static final Set<String> FUNCTIONAL = Set.of("関係", "所属", "状態", "目的", "居場所", "立場", "生死", "正体", "本名", "血縁", "出身");
    private static final Pattern UNKNOWN = Pattern.compile(
            "(?i)^(?:男|女|少年|少女|老人|彼|彼女|あの人|誰か|謎の.*|不明.*|人物[a-zａ-ｚ0-9０-９]?|someone|unknown|man|woman|[?？]+)$");
    private static final Pattern QUALIFIED = Pattern.compile("^(.+?)[（(]([^（）()]{1,20})[）)]$");

    static long position(int episode, long ms) {
        return Math.max(0, episode) * EPISODE + Math.max(0, Math.min(EPISODE - 1, ms));
    }
    static int episode(long pos) { return (int) (pos / EPISODE); }
    static long offset(long pos) { return pos % EPISODE; }
    static String describe(long pos) {
        long s = offset(pos) / 1000;
        String clock = s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
        return episode(pos) > 0 ? "第" + episode(pos) + "話 " + clock : clock;
    }

    static final class Entity {
        long id; String name = "", qualifier = ""; final Set<String> aliases = new LinkedHashSet<>();
        long firstSeen; boolean provisional, disabled;
        String label() { return qualifier.isEmpty() ? name : name + "（" + qualifier + "）"; }
    }

    static final class Fact {
        long id, subject, object, validFrom, invalidAt = Long.MAX_VALUE, recordedAt, expiredAt, cause, supersededBy;
        String relation = "", value = "", source = "";
        Status status = Status.UNVERIFIED;
        int confidence;
        boolean contested, retracted, disabled;
        int reinforcement;
        boolean activeAt(long pos) { return !retracted && !disabled && validFrom <= pos && pos < invalidAt; }
        boolean visibleBy(long cap) { return !disabled && validFrom <= cap; }
    }

    /** kind: event, line, question, foreshadow, opinion, device, gap. holder: user or engawa for opinions. */
    static final class Event {
        long id, pos, wall, cause; String kind = "event", text = "", emotion = "", holder = "";
        long[] entities = new long[0];
        int importance, confidence;
        boolean disabled, resolved;
    }

    static final class Digest {
        long id, from, to; int level; String text = ""; List<Long> sources = new ArrayList<>(); int pruned;
    }

    /** Engawa's own impression of a character; kept apart from facts and never read by them. */
    static final class Impression {
        /** 怒り and 失望 were added for lasting feelings; older saves load with them at zero. */
        static final String[] DIMENSIONS = {"好意", "警戒", "信頼", "同情", "興味", "怒り", "失望"};
        final double[] values = new double[DIMENSIONS.length];
        final List<long[]> causes = new ArrayList<>(); // {eventId, dimension, delta*1000, pos}
    }

    final String key, title;
    private final Map<Long, Entity> entities = new LinkedHashMap<>();
    private final List<Fact> facts = new ArrayList<>();
    private final List<Event> events = new ArrayList<>();
    private final List<Digest> digests = new ArrayList<>();
    private final Map<Long, Impression> impressions = new HashMap<>();
    private long nextId = 1, frontier = -1, current = -1, lastWall, prunedTotal;
    private final Set<Integer> watchedEpisodes = new java.util.TreeSet<>();
    private int provisionalCount;

    StoryGraph(String key, String title) { this.key = key; this.title = title; }

    static String normalize(String name) {
        if (name == null) return "";
        return Normalizer.normalize(name, Normalizer.Form.NFKC).replaceAll("[\\s\\p{Cntrl}「」『』]", "").toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- position

    long frontier() { return frontier; }
    long current() { return current; }
    long lastWall() { return lastWall; }
    Set<Integer> watchedEpisodes() { return watchedEpisodes; }

    /**
     * Moves the viewing position. A jump forward past content that was never observed records a gap,
     * so later prompts can say that part is unknown instead of inventing it.
     */
    void advance(long pos, long wall) {
        if (pos < 0) return;
        int ep = episode(pos);
        if (frontier >= 0) {
            int last = episode(frontier);
            if (ep > last + 1) gap(position(last + 1, 0), position(ep, 0), wall,
                    (ep - 1 == last + 1 ? "第" + (last + 1) : "第" + (last + 1) + "〜" + (ep - 1)) + "話は一緒に見ていない");
            else if (ep == last && offset(pos) - offset(frontier) > 15 * 60000L)
                gap(frontier, pos, wall, describe(frontier) + "〜" + describe(pos) + " は観測していない");
            else if (ep == last + 1 && offset(pos) > 15 * 60000L)
                gap(position(ep, 0), pos, wall, describe(position(ep, 0)) + "〜" + describe(pos) + " は観測していない");
        } else if (offset(pos) > 15 * 60000L) gap(position(ep, 0), pos, wall, describe(position(ep, 0)) + "〜" + describe(pos) + " は観測していない");
        watchedEpisodes.add(ep);
        current = pos;
        frontier = Math.max(frontier, pos);
        lastWall = Math.max(lastWall, wall);
    }

    private void gap(long from, long to, long wall, String text) {
        Event e = new Event();
        e.id = nextId++; e.pos = from; e.wall = wall; e.kind = "gap"; e.text = text; e.importance = 40; e.confidence = 100;
        e.cause = to;
        events.add(e);
    }

    /** Spoiler boundary: nothing recorded after this position may reach a prompt. */
    long cap() { return current < 0 ? frontier : current; }

    // ---------------------------------------------------------------- entities

    Entity find(long id) { return entities.get(id); }
    java.util.Collection<Entity> entities() { return entities.values(); }

    /**
     * Resolves a name inside this work only. Unknown descriptors ("男", "謎の人物") always create a new
     * provisional entity, and an unqualified name shared by several qualified entities is ambiguous.
     */
    Entity resolve(String raw, long pos) {
        String cleaned = raw == null ? "" : raw.strip();
        if (cleaned.isEmpty() || cleaned.length() > 40) return null;
        String base = cleaned, qual = "";
        Matcher m = QUALIFIED.matcher(cleaned);
        if (m.matches()) { base = m.group(1).strip(); qual = m.group(2).strip(); }
        if (UNKNOWN.matcher(base).matches()) {
            Entity e = create(base + "#" + (++provisionalCount), "", pos);
            e.provisional = true;
            return e;
        }
        String norm = normalize(base);
        List<Entity> sameBase = new ArrayList<>();
        for (Entity e : entities.values()) {
            if (e.provisional || e.disabled) continue;
            if (normalize(e.name).equals(norm) || e.aliases.contains(norm)) sameBase.add(e);
        }
        if (!qual.isEmpty()) {
            for (Entity e : sameBase) if (normalize(e.qualifier).equals(normalize(qual))) return e;
            for (Entity e : sameBase) if (e.qualifier.isEmpty() && sameBase.size() == 1) { e.qualifier = qual; return e; }
            return create(base, qual, pos);
        }
        if (sameBase.size() == 1) return sameBase.get(0);
        if (sameBase.size() > 1) return null; // ambiguous: do not guess
        return create(base, "", pos);
    }

    /** Name lookup without creating anything; null when absent or ambiguous. */
    Entity lookup(String raw) {
        String norm = normalize(raw);
        Entity found = null;
        for (Entity e : entities.values()) {
            if (e.provisional || e.disabled) continue;
            if (normalize(e.name).equals(norm) || normalize(e.label()).equals(norm) || e.aliases.contains(norm)) {
                if (found != null && found != e) return null;
                found = e;
            }
        }
        return found;
    }

    private Entity create(String name, String qualifier, long pos) {
        Entity e = new Entity();
        e.id = nextId++; e.name = name; e.qualifier = qualifier; e.firstSeen = pos;
        entities.put(e.id, e);
        return e;
    }

    /** Aliases merge identities, so only directly observed or user-confirmed evidence may add one. */
    boolean alias(Entity entity, String alias, Status status) {
        if (entity == null || status.strength < Status.OBSERVED.strength) return false;
        String norm = normalize(alias);
        if (norm.isEmpty() || UNKNOWN.matcher(alias.strip()).matches()) return false;
        Entity other = lookup(alias);
        if (other != null && other != entity) return false;
        entity.aliases.add(norm);
        return true;
    }

    // ---------------------------------------------------------------- facts

    List<Fact> facts() { return facts; }

    record Outcome(Op op, Fact fact, Fact previous) {}

    /**
     * Applies one structured claim. "source" is user, screen, model or engawa. Claims made by the
     * companion itself are stored as unverified and never reinforce anything.
     */
    Outcome assertFact(String subject, String relation, String object, String value, Status status, int confidence,
                       long pos, long wall, long cause, String source) {
        Entity s = resolve(subject, pos);
        String rel = relation == null ? "" : relation.strip();
        String val = value == null ? "" : value.strip();
        if (s == null || rel.isEmpty() || rel.length() > 12 || val.length() > 60) return new Outcome(Op.REJECTED, null, null);
        Entity o = object == null || object.isBlank() ? null : resolve(object, pos);
        if (object != null && !object.isBlank() && o == null) return new Outcome(Op.REJECTED, null, null);
        if ("engawa".equals(source)) status = Status.UNVERIFIED;
        if (s.provisional && status.strength > Status.INFERRED.strength && !"user".equals(source)) status = Status.INFERRED;
        boolean functional = FUNCTIONAL.contains(rel);
        long objectId = o == null ? 0 : o.id;
        Fact same = null, conflict = null;
        for (Fact f : facts) {
            if (f.retracted || f.disabled || f.subject != s.id || !f.relation.equals(rel) || f.object != objectId) continue;
            if (f.invalidAt != Long.MAX_VALUE && f.invalidAt <= pos) continue;
            if (f.value.equals(val)) same = f;
            else if (functional && !f.contested) conflict = f;
        }
        if (same != null) {
            boolean stronger = status.strength > same.status.strength;
            if (!"engawa".equals(source)) same.reinforcement++;
            if (stronger) { same.status = status; same.source = source; }
            same.confidence = Math.max(same.confidence, clamp(confidence));
            return new Outcome(stronger ? Op.UPDATE : Op.NONE, same, null);
        }
        Fact f = new Fact();
        f.id = nextId++; f.subject = s.id; f.relation = rel; f.object = objectId; f.value = val; f.status = status;
        f.confidence = clamp(confidence); f.validFrom = pos; f.recordedAt = wall; f.cause = cause; f.source = source;
        if (conflict == null) { facts.add(f); return new Outcome(Op.ADD, f, null); }
        boolean later = pos - conflict.validFrom >= 60000 && episode(pos) >= episode(conflict.validFrom);
        // An inference never overrides what the user confirmed.
        if (conflict.status == Status.CONFIRMED && status != Status.CONFIRMED) {
            f.contested = true; facts.add(f); return new Outcome(Op.CONTESTED, f, conflict);
        }
        if (later && !STABLE.contains(rel) && status.strength >= Status.INFERRED.strength) {
            conflict.invalidAt = pos; conflict.supersededBy = f.id; conflict.expiredAt = wall;
            facts.add(f); return new Outcome(Op.INVALIDATE, f, conflict);
        }
        if (status.strength > conflict.status.strength) {
            conflict.retracted = true; conflict.supersededBy = f.id; conflict.expiredAt = wall;
            facts.add(f); return new Outcome(Op.RETRACT, f, conflict);
        }
        f.contested = true;
        if (status.strength == conflict.status.strength) conflict.contested = true;
        facts.add(f);
        return new Outcome(Op.CONTESTED, f, conflict);
    }

    /** Facts about an entity that hold at the position, excluding anything after the spoiler cap. */
    List<Fact> factsAt(long entityId, long pos) {
        List<Fact> out = new ArrayList<>();
        for (Fact f : facts) if ((f.subject == entityId || f.object == entityId) && f.activeAt(pos) && f.validFrom <= cap()) out.add(f);
        return out;
    }

    String render(Fact f) {
        Entity s = entities.get(f.subject), o = entities.get(f.object);
        String body = (s == null ? "?" : s.label()) + " " + f.relation + (o == null ? "" : "→" + o.label()) + (f.value.isEmpty() ? "" : "：" + f.value);
        String flags = f.status.label + (f.status == Status.CONFIRMED ? "" : " " + f.confidence) + (f.contested ? "・矛盾あり" : "");
        return body + "（" + flags + "、" + describe(f.validFrom) + "〜" + (f.invalidAt == Long.MAX_VALUE ? "" : describe(f.invalidAt)) + "）";
    }

    boolean confirm(long factId) {
        for (Fact f : facts) if (f.id == factId && !f.retracted) {
            f.status = Status.CONFIRMED; f.contested = false; f.source = "user";
            for (Fact g : facts) if (g != f && g.subject == f.subject && g.relation.equals(f.relation) && g.object == f.object
                    && FUNCTIONAL.contains(f.relation) && g.activeAt(f.validFrom) && !g.value.equals(f.value) && g.status != Status.CONFIRMED) {
                g.retracted = true; g.supersededBy = f.id;
            }
            return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- events

    List<Event> events() { return events; }

    Event event(String kind, String text, List<String> names, int importance, int confidence, String emotion,
                long pos, long wall, long cause, String holder) {
        String clean = text == null ? "" : text.replaceAll("\\s+", " ").strip();
        if (clean.isEmpty()) return null;
        clean = clean.substring(0, Math.min(clean.length(), 160));
        for (int i = events.size() - 1; i >= 0 && i >= events.size() - 12; i--) {
            Event e = events.get(i);
            // mem0-style exact dedup: identical text in the same scene adds nothing.
            if (e.kind.equals(kind) && e.text.equals(clean) && e.holder.equals(holder == null ? "" : holder) && Math.abs(e.pos - pos) < SCENE_MS) {
                e.importance = Math.max(e.importance, importance);
                return e;
            }
        }
        Event e = new Event();
        e.id = nextId++; e.kind = kind; e.text = clean; e.pos = pos; e.wall = wall; e.cause = cause;
        e.importance = Math.max(0, Math.min(100, importance)); e.confidence = clamp(confidence);
        e.emotion = emotion == null ? "" : emotion; e.holder = holder == null ? "" : holder;
        List<Long> ids = new ArrayList<>();
        if (names != null) for (String n : names) {
            Entity en = resolve(n, pos);
            if (en != null && !ids.contains(en.id)) ids.add(en.id);
            if (ids.size() >= 6) break;
        }
        e.entities = ids.stream().mapToLong(Long::longValue).toArray();
        events.add(e);
        return e;
    }

    Event findEvent(long id) {
        for (Event e : events) if (e.id == id) return e;
        return null;
    }

    boolean resolveQuestion(long id) {
        Event e = findEvent(id);
        if (e == null || !("question".equals(e.kind) || "foreshadow".equals(e.kind))) return false;
        e.resolved = true;
        return true;
    }

    List<Event> open(long cap) {
        List<Event> out = new ArrayList<>();
        for (Event e : events) if (!e.disabled && !e.resolved && e.pos <= cap && ("question".equals(e.kind) || "foreshadow".equals(e.kind))) out.add(e);
        return out;
    }

    // ---------------------------------------------------------------- impressions

    Impression impression(long entity) { return impressions.computeIfAbsent(entity, k -> new Impression()); }
    boolean hasImpression(long entity) { return impressions.containsKey(entity); }

    void impress(long entity, int dimension, double delta, long eventId, long pos) {
        if (!entities.containsKey(entity) || dimension < 0 || dimension >= Impression.DIMENSIONS.length || !Double.isFinite(delta)) return;
        Impression im = impression(entity);
        double before = im.values[dimension];
        im.values[dimension] = Math.max(-1, Math.min(1, before + delta));
        im.causes.add(new long[]{eventId, dimension, Math.round((im.values[dimension] - before) * 1000), pos});
        while (im.causes.size() > 40) im.causes.remove(0);
    }

    // ---------------------------------------------------------------- hierarchy and compaction

    List<Digest> digests() { return digests; }

    /**
     * Rebuilds scene (5 min), episode and work digests from the retained leaf events only. Each digest
     * lists the ids it was built from. Calling this repeatedly gives the same result.
     */
    void rebuildDigests() {
        Map<Long, Integer> pruned = new HashMap<>();
        for (Digest d : digests) if (d.level == 1) pruned.put(d.from, d.pruned);
        digests.clear();
        Map<Long, List<Event>> scenes = new java.util.TreeMap<>();
        Map<Integer, List<Event>> episodes = new java.util.TreeMap<>();
        for (Event e : events) {
            if (e.disabled || "gap".equals(e.kind) || "opinion".equals(e.kind) || "feeling".equals(e.kind)
                    || "prediction".equals(e.kind) || "check".equals(e.kind)) continue;
            long scene = episode(e.pos) * EPISODE + offset(e.pos) / SCENE_MS * SCENE_MS;
            scenes.computeIfAbsent(scene, k -> new ArrayList<>()).add(e);
            episodes.computeIfAbsent(episode(e.pos), k -> new ArrayList<>()).add(e);
        }
        long id = -1;
        for (var entry : scenes.entrySet()) {
            Digest d = digest(id--, 1, entry.getKey(), entry.getKey() + SCENE_MS - 1, entry.getValue(), 3);
            d.pruned = pruned.getOrDefault(entry.getKey(), 0);
            digests.add(d);
        }
        List<Event> all = new ArrayList<>();
        for (var entry : episodes.entrySet()) {
            digests.add(digest(id--, 2, position(entry.getKey(), 0), position(entry.getKey(), EPISODE - 1), entry.getValue(), 5));
            all.addAll(entry.getValue());
        }
        if (!all.isEmpty()) digests.add(digest(id, 3, all.get(0).pos, frontier, all, 8));
    }

    private static Digest digest(long id, int level, long from, long to, List<Event> leaves, int keep) {
        Digest d = new Digest();
        d.id = id; d.level = level; d.from = from; d.to = to;
        List<Event> top = new ArrayList<>(leaves);
        top.sort(Comparator.comparingInt((Event e) -> -e.importance).thenComparingLong(e -> e.pos));
        top = new ArrayList<>(top.subList(0, Math.min(keep, top.size())));
        top.sort(Comparator.comparingLong(e -> e.pos));
        StringBuilder text = new StringBuilder();
        for (Event e : top) {
            if (text.length() > 0) text.append("；");
            text.append(e.text);
            d.sources.add(e.id);
        }
        d.text = text.toString();
        return d;
    }

    /**
     * Letta-style eviction adapted to a story: events older than {@code keepAfter} that are unimportant
     * and not the cause of a fact, question or other event are dropped. Their count stays on the scene.
     */
    int compact(long keepAfter, int maxEvents, int minImportance) {
        Set<Long> needed = new java.util.HashSet<>();
        for (Fact f : facts) needed.add(f.cause);
        for (Event e : events) needed.add(e.cause);
        for (Impression im : impressions.values()) for (long[] c : im.causes) needed.add(c[0]);
        int before = events.size();
        Map<Long, Integer> sceneDrops = new HashMap<>();
        events.removeIf(e -> {
            boolean drop = e.pos < keepAfter && e.importance < minImportance && !needed.contains(e.id)
                    && "event".equals(e.kind) || "device".equals(e.kind) && e.pos < keepAfter && !needed.contains(e.id);
            if (drop) sceneDrops.merge(episode(e.pos) * EPISODE + offset(e.pos) / SCENE_MS * SCENE_MS, 1, Integer::sum);
            return drop;
        });
        if (events.size() > maxEvents) {
            List<Event> order = new ArrayList<>(events);
            order.sort(Comparator.comparingInt((Event e) -> e.importance).thenComparingLong(e -> e.pos));
            Set<Long> remove = new java.util.HashSet<>();
            for (Event e : order) {
                if (events.size() - remove.size() <= maxEvents) break;
                if (!needed.contains(e.id) && !"question".equals(e.kind) && !"opinion".equals(e.kind) && !"feeling".equals(e.kind) && !"gap".equals(e.kind)
                        && !"prediction".equals(e.kind) && !"check".equals(e.kind)) {
                    remove.add(e.id);
                    sceneDrops.merge(episode(e.pos) * EPISODE + offset(e.pos) / SCENE_MS * SCENE_MS, 1, Integer::sum);
                }
            }
            events.removeIf(e -> remove.contains(e.id));
        }
        int dropped = before - events.size();
        prunedTotal += dropped;
        rebuildDigests();
        for (Digest d : digests) if (d.level == 1) d.pruned += sceneDrops.getOrDefault(d.from, 0);
        return dropped;
    }

    long prunedTotal() { return prunedTotal; }

    // ---------------------------------------------------------------- privacy

    /** Removes an event and anything that only existed because of it. */
    void forgetEvent(long id) {
        events.removeIf(e -> e.id == id);
        facts.removeIf(f -> f.cause == id && f.status != Status.CONFIRMED);
        for (Impression im : impressions.values()) {
            for (var it = im.causes.iterator(); it.hasNext(); ) {
                long[] c = it.next();
                if (c[0] == id) { im.values[(int) c[1]] = Math.max(-1, Math.min(1, im.values[(int) c[1]] - c[2] / 1000.0)); it.remove(); }
            }
        }
        rebuildDigests();
    }

    void disableFact(long id, boolean disabled) { for (Fact f : facts) if (f.id == id) f.disabled = disabled; }

    // ---------------------------------------------------------------- persistence

    String toJson() {
        try {
            JSONObject o = new JSONObject().put("v", 1).put("key", key).put("title", title).put("next", nextId)
                    .put("frontier", frontier).put("current", current).put("wall", lastWall).put("pruned", prunedTotal)
                    .put("prov", provisionalCount).put("episodes", new JSONArray(watchedEpisodes));
            JSONArray en = new JSONArray();
            for (Entity e : entities.values()) en.put(new JSONObject().put("id", e.id).put("n", e.name).put("q", e.qualifier)
                    .put("a", new JSONArray(e.aliases)).put("f", e.firstSeen).put("p", e.provisional).put("d", e.disabled));
            JSONArray fa = new JSONArray();
            for (Fact f : facts) fa.put(new JSONObject().put("id", f.id).put("s", f.subject).put("o", f.object).put("r", f.relation)
                    .put("v", f.value).put("st", f.status.name()).put("c", f.confidence).put("from", f.validFrom).put("to", f.invalidAt)
                    .put("rec", f.recordedAt).put("exp", f.expiredAt).put("cause", f.cause).put("by", f.supersededBy).put("src", f.source)
                    .put("con", f.contested).put("ret", f.retracted).put("dis", f.disabled).put("rein", f.reinforcement));
            JSONArray ev = new JSONArray();
            for (Event e : events) ev.put(new JSONObject().put("id", e.id).put("k", e.kind).put("t", e.text).put("p", e.pos).put("w", e.wall)
                    .put("c", e.cause).put("i", e.importance).put("cf", e.confidence).put("em", e.emotion).put("h", e.holder)
                    .put("en", new JSONArray(e.entities)).put("dis", e.disabled).put("res", e.resolved));
            JSONArray im = new JSONArray();
            for (var entry : impressions.entrySet()) {
                JSONArray causes = new JSONArray();
                for (long[] c : entry.getValue().causes) causes.put(new JSONArray(c));
                im.put(new JSONObject().put("e", entry.getKey()).put("v", new JSONArray(entry.getValue().values)).put("c", causes));
            }
            return o.put("entities", en).put("facts", fa).put("events", ev).put("impressions", im).toString();
        } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    static StoryGraph fromJson(String raw) throws org.json.JSONException {
        JSONObject o = new JSONObject(raw);
        StoryGraph g = new StoryGraph(o.getString("key"), o.optString("title"));
        g.nextId = o.optLong("next", 1); g.frontier = o.optLong("frontier", -1); g.current = o.optLong("current", -1);
        g.lastWall = o.optLong("wall"); g.prunedTotal = o.optLong("pruned"); g.provisionalCount = o.optInt("prov");
        JSONArray eps = o.optJSONArray("episodes");
        if (eps != null) for (int i = 0; i < eps.length(); i++) g.watchedEpisodes.add(eps.getInt(i));
        JSONArray en = o.optJSONArray("entities");
        for (int i = 0; en != null && i < en.length(); i++) {
            JSONObject x = en.getJSONObject(i);
            Entity e = new Entity();
            e.id = x.getLong("id"); e.name = x.optString("n"); e.qualifier = x.optString("q"); e.firstSeen = x.optLong("f");
            e.provisional = x.optBoolean("p"); e.disabled = x.optBoolean("d");
            JSONArray a = x.optJSONArray("a");
            for (int j = 0; a != null && j < a.length(); j++) e.aliases.add(a.getString(j));
            g.entities.put(e.id, e);
        }
        JSONArray fa = o.optJSONArray("facts");
        for (int i = 0; fa != null && i < fa.length(); i++) {
            JSONObject x = fa.getJSONObject(i);
            Fact f = new Fact();
            f.id = x.getLong("id"); f.subject = x.getLong("s"); f.object = x.optLong("o"); f.relation = x.optString("r");
            f.value = x.optString("v"); f.status = Status.valueOf(x.optString("st", "UNVERIFIED")); f.confidence = x.optInt("c");
            f.validFrom = x.optLong("from"); f.invalidAt = x.optLong("to", Long.MAX_VALUE); f.recordedAt = x.optLong("rec");
            f.expiredAt = x.optLong("exp"); f.cause = x.optLong("cause"); f.supersededBy = x.optLong("by"); f.source = x.optString("src");
            f.contested = x.optBoolean("con"); f.retracted = x.optBoolean("ret"); f.disabled = x.optBoolean("dis"); f.reinforcement = x.optInt("rein");
            g.facts.add(f);
        }
        JSONArray ev = o.optJSONArray("events");
        for (int i = 0; ev != null && i < ev.length(); i++) {
            JSONObject x = ev.getJSONObject(i);
            Event e = new Event();
            e.id = x.getLong("id"); e.kind = x.optString("k", "event"); e.text = x.optString("t"); e.pos = x.optLong("p"); e.wall = x.optLong("w");
            e.cause = x.optLong("c"); e.importance = x.optInt("i"); e.confidence = x.optInt("cf"); e.emotion = x.optString("em");
            e.holder = x.optString("h"); e.disabled = x.optBoolean("dis"); e.resolved = x.optBoolean("res");
            JSONArray ids = x.optJSONArray("en");
            e.entities = new long[ids == null ? 0 : ids.length()];
            for (int j = 0; j < e.entities.length; j++) e.entities[j] = ids.getLong(j);
            g.events.add(e);
        }
        JSONArray im = o.optJSONArray("impressions");
        for (int i = 0; im != null && i < im.length(); i++) {
            JSONObject x = im.getJSONObject(i);
            Impression m = new Impression();
            JSONArray v = x.getJSONArray("v");
            for (int j = 0; j < Math.min(v.length(), m.values.length); j++) m.values[j] = v.getDouble(j);
            JSONArray c = x.optJSONArray("c");
            for (int j = 0; c != null && j < c.length(); j++) {
                JSONArray item = c.getJSONArray(j);
                m.causes.add(new long[]{item.getLong(0), item.getLong(1), item.getLong(2), item.getLong(3)});
            }
            g.impressions.put(x.getLong("e"), m);
        }
        g.rebuildDigests();
        return g;
    }

    private static int clamp(int value) { return Math.max(0, Math.min(100, value)); }
}
