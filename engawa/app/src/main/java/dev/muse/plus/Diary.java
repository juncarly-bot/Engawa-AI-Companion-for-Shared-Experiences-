package dev.muse.plus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Engawa's diary of shared days. Every sentence is built from a recorded Item (story events, opinions,
 * feelings, predictions, approved memories, life-support totals); nothing else is written. A model may
 * rewrite the device text once a day, and the rewrite is kept only if it names no person, title or number
 * that the items do not contain. Entries can be listed, searched, corrected and deleted; deleting a work
 * removes its sentences from unedited and edited entries alike.
 *
 * Interface for the UI ("思い出" tab): {@link Book#days}, {@link Book#get}, {@link Book#search},
 * {@link Book#edit}, {@link Book#delete}; an Entry exposes date, body, items (with their sources) and edited.
 */
final class Diary {
    /** kind: watched, scene, feeling, user, prediction, memory, life. ref: "work:<key>", "pred:<id>", "entry:<id>", "life". */
    record Item(String kind, String text, String ref, long wall, String line) {
        Item(String kind, String text, String ref, long wall) { this(kind, text, ref, wall, ""); }
        Item withLine(String l) { return new Item(kind, text, ref, wall, l); }
        Item withText(String t) { return new Item(kind, t, ref, wall, line); }
    }

    record Entry(String date, String body, List<Item> items, boolean edited, long written, String by) {
        String preview(int limit) {
            String b = body.replace("\n", " ");
            return b.codePointCount(0, b.length()) <= limit ? b : b.substring(0, b.offsetByCodePoints(0, limit)) + "…";
        }
    }

    private static final Pattern KATAKANA = Pattern.compile("[\\p{IsKatakana}ー]{2,}");
    private static final Pattern QUOTED = Pattern.compile("[「『]([^」』]{1,40})[」』]");
    private static final Pattern NUMBER = Pattern.compile("[0-9０-９]+");

    // ------------------------------------------------------------------ collection

    /** Items of one local day [from, to). Only records that already exist are read. */
    static List<Item> collect(NarrativeMemory memory, LifeSupport life, String day, long from, long to, List<JSONObject> approved) {
        return collect(memory, life, day, from, to, approved, List.of());
    }

    /**
     * {@code chats}: saved chat rows (kept only when the user turned on conversation saving). The diary
     * counts the user's messages of the day and quotes the first one; Engawa's answers are not quoted.
     */
    static List<Item> collect(NarrativeMemory memory, LifeSupport life, String day, long from, long to, List<JSONObject> approved,
                              List<JSONObject> chats) {
        List<Item> items = new ArrayList<>();
        JSONObject firstTalk = null;
        int talks = 0;
        if (chats != null) for (JSONObject row : chats) {
            long at = row.optLong("updated");
            if (at < from || at >= to || !"user".equals(row.optString("source")) || row.optLong("disabled") != 0) continue;
            talks++;
            if (firstTalk == null || at < firstTalk.optLong("updated")) firstTalk = row;
        }
        if (firstTalk != null)
            items.add(new Item("talk", talks + "|" + clip(firstTalk.optString("body").replaceAll("\\s+", " ").strip(), 30),
                    "entry:" + firstTalk.optLong("id"), firstTalk.optLong("updated")));
        if (memory != null) {
            for (StoryGraph g : memory.works()) {
                List<StoryGraph.Event> today = new ArrayList<>();
                for (StoryGraph.Event e : g.events()) if (!e.disabled && e.wall >= from && e.wall < to) today.add(e);
                if (today.isEmpty()) continue;
                Bond.Experience x = memory.bond().experience(g.key);
                String ref = "work:" + g.key;
                items.add(new Item("watched", g.title + (x == null ? "" : "|" + x.sessions), ref, today.get(0).wall));
                today.stream().filter(e -> "event".equals(e.kind) && e.importance >= 60 && e.confidence >= 60
                                && e.text.codePointCount(0, e.text.length()) >= 8 && !e.text.matches(".*第[0-9０-９]+話.*"))
                        .sorted(Comparator.comparingInt((StoryGraph.Event e) -> -e.importance)).limit(2)
                        .sorted(Comparator.comparingLong(e -> e.wall))
                        .forEach(e -> items.add(new Item("scene", e.text, ref, e.wall)));
                today.stream().filter(e -> "feeling".equals(e.kind)).sorted(Comparator.comparingInt((StoryGraph.Event e) -> -e.importance)).limit(1)
                        .forEach(e -> items.add(new Item("feeling", e.text.replaceAll("（[^）]*）$", ""), ref, e.wall)));
                today.stream().filter(e -> "opinion".equals(e.kind) && "user".equals(e.holder)).limit(1)
                        .forEach(e -> items.add(new Item("user", e.text, ref, e.wall)));
            }
            // Settled predictions, and only the most confident one still open, so the diary is not a list of guesses.
            Predictions.Prediction open = null;
            for (Predictions.Prediction p : memory.predictions().madeOrSettledBetween(from, to)) {
                if (p.status == Predictions.Status.UNDECIDABLE || p.status == Predictions.Status.REVISED) continue;
                if (p.status == Predictions.Status.OPEN) { if (open == null || p.confidence > open.confidence) open = p; continue; }
                items.add(predictionItem(p));
            }
            if (open != null) items.add(predictionItem(open));
        }
        if (approved != null) for (JSONObject row : approved) {
            long updated = row.optLong("updated");
            if (updated < from || updated >= to || row.optLong("disabled") != 0 || !"episode".equals(row.optString("kind"))) continue;
            String body = row.optString("body");
            String text = body.contains("AIの解釈 ") ? body.substring(body.indexOf("AIの解釈 ") + 6) : body.lines().reduce((a, b) -> b).orElse(body);
            items.add(new Item("memory", clip(text, 60), "entry:" + row.optLong("id"), updated));
        }
        if (life != null) {
            Map<LifeSupport.Category, Long> minutes = life.minutes(day);
            int[] rounds = life.rounds(day);
            if (!minutes.isEmpty() || rounds[0] + rounds[1] > 0 || life.goal(day) > 0)
                items.add(new Item("life", day, "life", from));
        }
        return items;
    }

    private static Item predictionItem(Predictions.Prediction p) {
        String ref = p.scope.startsWith("app:") ? "pred:" + p.id : "work:" + p.scope;
        return new Item("prediction", p.id + "|" + p.status.name(), ref, p.resolvedWall > 0 ? p.resolvedWall : p.made);
    }

    // ------------------------------------------------------------------ device text

    /** Builds the device text; each item keeps the sentence written from it, so deletions are exact. */
    static Entry compose(String date, List<Item> items, PersonaLines voice, NarrativeMemory memory, LifeSupport life, long now) {
        if (items.isEmpty()) return new Entry(date, voice.diaryEmpty(date), List.of(), false, now, "device");
        List<Item> written = new ArrayList<>();
        StringBuilder b = new StringBuilder(voice.diaryOpening(date)).append('\n');
        boolean tired = false;
        String lastRef = "";
        for (Item it : items) {
            String line = switch (it.kind()) {
                case "watched" -> {
                    String[] p = it.text().split("\\|", 2);
                    yield voice.diaryWatched(p[0], p.length > 1 ? parse(p[1]) : 1);
                }
                case "scene" -> voice.diaryScene(clip(it.text(), 40));
                case "memory" -> voice.diaryMemory(clip(it.text(), 40));
                case "feeling" -> voice.diaryFeeling(clip(it.text(), 50));
                case "user" -> voice.diaryUser(clip(it.text(), 40));
                case "talk" -> {
                    String[] p = it.text().split("\\|", 2);
                    yield voice.diaryTalk(parse(p[0]), p.length > 1 ? p[1] : "");
                }
                case "prediction" -> {
                    Predictions.Prediction p = memory == null ? null : memory.predictions().find(parse(it.text().split("\\|")[0]));
                    Predictions.Prediction before = p == null || p.revises <= 0 ? null : memory.predictions().find(p.revises);
                    yield p == null ? "" : voice.diaryPrediction(p, before);
                }
                case "life" -> {
                    if (life == null) yield "";
                    tired = life.minutes(it.text()).values().stream().mapToLong(Long::longValue).sum() > 8 * 60;
                    yield voice.diaryLife(life.minutes(it.text()), life.rounds(it.text()), life.goal(it.text()), life.goalReached(it.text()),
                            life.earlierThanUsual(it.text()));
                }
                default -> "";
            };
            if (line.isEmpty()) continue;
            if (!lastRef.isEmpty() && !it.ref().equals(lastRef)) b.append('\n');
            b.append(line);
            lastRef = it.ref();
            written.add(it.withLine(line));
        }
        String body = b.append('\n').append(voice.diaryClosing(tired)).toString().strip();
        return new Entry(date, body, written, false, now, "device");
    }

    /**
     * Builds and saves the diary of {@code date} from records in [from, to); a user-corrected entry is kept.
     * Shared by the overlay and CompanionData (the UI), so both write the same text.
     */
    static Entry write(Book book, Store store, NarrativeMemory memory, LifeSupport life, String date, long from, long to, long now) {
        Entry old = book.get(date);
        if (old != null && old.edited()) return old;
        var items = collect(memory, life, date, from, to, store.rows("memory", 500), store.rows("chat", 300));
        if (items.isEmpty()) return null;
        var entry = compose(date, items, new PersonaLines(CharacterProfile.configured(store)), memory, life, now);
        // PS-01: diary is covered by the central sanitizer (items and body) before persistence and prompt use.
        Entry redacted = Book.redacted(entry);
        book.save(redacted);
        return redacted;
    }

    /** Instruction for an optional rewrite. The facts are the device text itself. */
    static String rewritePrompt(String deviceText) {
        deviceText = Rules.redact(deviceText);
        return "次の日記を、内容を一切足さずに自然な一人称の日記として書き直す。人物名・作品名・数字・出来事は元の文にあるものだけ。"
                + "新しい出来事、感想、推測を加えない。300字以内。日記の本文だけを出力。\n---\n" + deviceText;
    }

    /** Accepts a rewrite only if every name, quoted title and number in it occurs in the device text. */
    static boolean grounded(String rewrite, String deviceText) {
        if (rewrite == null || rewrite.isBlank() || rewrite.codePointCount(0, rewrite.length()) > 420) return false;
        for (Pattern p : new Pattern[]{KATAKANA, NUMBER}) {
            Matcher m = p.matcher(rewrite);
            while (m.find()) if (!deviceText.contains(m.group())) return false;
        }
        // Models insert spaces around numbers ("朝 5 時"); compare titles without whitespace.
        String flat = deviceText.replaceAll("\\s+", "");
        Matcher q = QUOTED.matcher(rewrite);
        while (q.find()) if (!flat.contains(q.group(1).replaceAll("\\s+", ""))) return false;
        return true;
    }

    private static int parse(String s) { try { return Integer.parseInt(s.strip()); } catch (NumberFormatException e) { return 0; } }
    static String clip(String s, int n) { return s.codePointCount(0, s.length()) <= n ? s : s.substring(0, s.offsetByCodePoints(0, n)) + "…"; }

    // ------------------------------------------------------------------ storage

    static final class Book {
        private final NarrativeMemory.Persistence store;
        Book(NarrativeMemory.Persistence store) { this.store = store; }

        /** Central PS-01 redaction for every diary item/body path (model, device and user edits). */
        static Entry redacted(Entry e) {
            if (e == null) return null;
            List<Item> items = new ArrayList<>(e.items().size());
            for (Item it : e.items()) items.add(it.withLine(Rules.redact(it.line())).withText(Rules.redact(it.text())));
            return new Entry(e.date(), Rules.redact(e.body()), items, e.edited(), e.written(), e.by());
        }

        Entry get(String date) {
            String raw = store.read("diary:" + date);
            if (raw == null) return null;
            try {
                JSONObject o = new JSONObject(raw);
                List<Item> items = new ArrayList<>();
                JSONArray a = o.optJSONArray("items");
                for (int i = 0; a != null && i < a.length(); i++) {
                    JSONObject x = a.getJSONObject(i);
                    items.add(new Item(x.optString("k"), x.optString("t"), x.optString("r"), x.optLong("w"), x.optString("l")));
                }
                return new Entry(o.optString("date", date), o.optString("body"), items, o.optBoolean("edited"), o.optLong("written"), o.optString("by"));
            } catch (Exception broken) { return null; }
        }

        void save(Entry e) {
            try {
                JSONArray a = new JSONArray();
                Entry safe = redacted(e);
                for (Item it : safe.items()) a.put(new JSONObject().put("k", it.kind()).put("t", it.text()).put("r", it.ref()).put("w", it.wall()).put("l", it.line()));
                store.write("diary:" + safe.date(), new JSONObject().put("date", safe.date()).put("body", safe.body()).put("items", a)
                        .put("edited", e.edited()).put("written", e.written()).put("by", e.by()).toString());
            } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
        }

        /** Newest first. */
        List<Entry> days(int limit) {
            List<String> keys = new ArrayList<>(store.keys("diary:"));
            keys.sort(Comparator.reverseOrder());
            List<Entry> out = new ArrayList<>();
            for (String k : keys) { if (out.size() >= limit) break; Entry e = get(k.substring(6)); if (e != null) out.add(e); }
            return out;
        }

        List<Entry> search(String query, int limit) { return search(query, limit, 400); }

        /** Searches the newest {@code days} entries only (the chat context looks back two months). */
        List<Entry> search(String query, int limit, int days) {
            List<Entry> out = new ArrayList<>();
            for (Entry e : days(days)) if (e.body().contains(query) || Rules.relevance(query, e.body()) >= 2) { out.add(e); if (out.size() >= limit) break; }
            return out;
        }

        /** A user correction; it is never overwritten by a later regeneration. */
        boolean edit(String date, String body) {
            Entry e = get(date);
            if (e == null || body == null || body.isBlank() || body.length() > 4000) return false;
            save(new Entry(date, body.strip(), e.items(), true, System.currentTimeMillis(), "user"));
            return true;
        }

        void delete(String date) { store.delete("diary:" + date); }

        /** Removes every sentence and item that came from a deleted source ("work:<key>", "entry:<id>", …). */
        int forgetSource(String ref, String title) { return forget(it -> it.ref().equals(ref), title, needles(List.of(ref), title)); }

        /** Several deleted sources in one pass (a work and the memories tagged with it). */
        int forgetSources(Set<String> refs, String title) {
            return refs.isEmpty() && (title == null || title.isBlank()) ? 0 : forget(it -> refs.contains(it.ref()), title, needles(refs, title));
        }

        private static List<String> needles(java.util.Collection<String> refs, String title) {
            List<String> out = new ArrayList<>();
            for (String r : refs) out.add("\"" + r + "\"");
            if (title != null && !title.isBlank()) out.add(title);
            return out;
        }

        /** A single deleted story event or opinion of a work. */
        int forgetEvent(String workKey, String text) {
            String bare = text.replaceAll("（[^）]*）$", "");
            return forget(it -> it.ref().equals("work:" + workKey) && !it.kind().equals("watched")
                    && (it.text().equals(text) || it.text().startsWith(bare)), null, List.of(bare.length() > 20 ? bare.substring(0, 20) : bare));
        }

        /**
         * Entries whose stored text contains one of {@code needles}; others are not parsed. A memory deletion
         * used to parse up to 400 entries; now only the few that mention the source.
         */
        private List<Entry> candidates(List<String> needles) {
            List<Entry> out = new ArrayList<>();
            List<String> keys = new ArrayList<>(store.keys("diary:"));
            keys.sort(Comparator.reverseOrder());
            for (String k : keys.subList(0, Math.min(400, keys.size()))) {
                String raw = store.read(k);
                if (raw == null) continue;
                boolean hit = false;
                for (String n : needles) if (!n.isEmpty() && raw.contains(n)) { hit = true; break; }
                if (!hit) continue;
                Entry e = get(k.substring(6));
                if (e != null) out.add(e);
            }
            return out;
        }

        private int forget(java.util.function.Predicate<Item> gone, String title, List<String> needles) {
            int changed = 0;
            for (Entry e : candidates(needles)) {
                List<Item> kept = new ArrayList<>();
                String body = e.body();
                for (Item it : e.items()) {
                    if (!gone.test(it)) { kept.add(it); continue; }
                    if (!it.line().isEmpty()) body = body.replace(it.line(), "");
                }
                if (title != null && !title.isBlank() && body.contains(title)) {
                    StringBuilder b = new StringBuilder();
                    for (String sentence : body.split("(?<=[。！!？?\\n])")) if (!sentence.contains(title)) b.append(sentence);
                    body = b.toString();
                }
                if (kept.size() == e.items().size() && body.equals(e.body())) continue;
                // A model rewrite does not contain the item sentences verbatim, so fall back to the device lines.
                if (!e.edited() && "model".equals(e.by()) && kept.size() < e.items().size()) {
                    StringBuilder b = new StringBuilder();
                    for (Item it : kept) b.append(it.line()).append('\n');
                    body = b.toString();
                }
                body = body.replaceAll("\n{2,}", "\n").strip();
                if (kept.isEmpty() && !e.edited()) { delete(e.date()); changed++; continue; }
                save(new Entry(e.date(), body, kept, e.edited(), e.written(), e.by()));
                changed++;
            }
            return changed;
        }

        void clear() { for (String k : store.keys("diary:")) store.delete(k); }

        /** Short note of the latest entry before {@code today}, for the next day's prompts. */
        String recall(String today) {
            for (Entry e : days(3)) if (e.date().compareTo(today) < 0) return "前回の日記（" + e.date() + "）: " + Rules.redact(e.preview(120));
            return "";
        }

        Map<String, String> index(int limit) {
            Map<String, String> out = new LinkedHashMap<>();
            for (Entry e : days(limit)) out.put(e.date(), e.preview(60));
            return out;
        }
    }
}
