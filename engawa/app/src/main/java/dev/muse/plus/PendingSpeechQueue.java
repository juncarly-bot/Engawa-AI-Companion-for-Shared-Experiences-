package dev.muse.plus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Android-portable candidate: held spontaneous speech with intent-specific TTL.
 *
 * Replaces the Phase-9 topic buffer's generic canned-prefix resurfacing for
 * *proactive* remarks.  A held thought is discarded when
 *   - its intent-specific expiry passes,
 *   - the user takes a turn (floor ownership moves to the user),
 *   - the scene changes for scene-bound intents (joke/question/short reaction),
 *   - work/activity changes,
 *   - the user says "avoid:keyword" or enters quiet/closed mode.
 *
 * Pure Java 17; no Android dependencies.  Callers own JSON persistence
 * (see ANDROID_HANDOFF.md for the proposed state fields).
 */
public final class PendingSpeechQueue {
    public static final int MAX_ITEMS = 12;

    private static final Map<String, Double> TTL_BY_INTENT = Map.ofEntries(
            Map.entry("joke", 35.0),
            Map.entry("question", 50.0),
            Map.entry("impression", 55.0),
            Map.entry("empathy", 70.0),
            Map.entry("encourage", 65.0),
            Map.entry("evaluation_revision", 110.0),
            Map.entry("prediction_revision", 120.0),
            Map.entry("prediction_result", 150.0),
            Map.entry("memory", 120.0)
    );

    public static final class Pending {
        public final String id;
        public final String intent;
        public final String topicKey;
        public final String text;
        public final String priority; // critical | high | normal | low
        public final double value;
        public final String work;
        public final String activity;
        public final double createdAtSec;
        public final double expiresAtSec;
        public final int sceneVersion;
        public final boolean requiresSameScene;
        public final boolean invalidIfSad;
        public int holdCount;
        public String holdReason;

        Pending(String id, String intent, String topicKey, String text, String priority, double value,
                String work, String activity, double createdAtSec, double expiresAtSec, int sceneVersion,
                boolean requiresSameScene, boolean invalidIfSad, String holdReason) {
            this.id = id; this.intent = intent; this.topicKey = topicKey == null ? "" : topicKey;
            this.text = text == null ? "" : text.strip(); this.priority = priority == null ? "normal" : priority;
            this.value = value; this.work = work == null ? "" : work; this.activity = activity == null ? "" : activity;
            this.createdAtSec = createdAtSec; this.expiresAtSec = expiresAtSec; this.sceneVersion = sceneVersion;
            this.requiresSameScene = requiresSameScene; this.invalidIfSad = invalidIfSad;
            this.holdReason = holdReason == null ? "" : holdReason; this.holdCount = 1;
        }

        public double remainingSec(double now) { return Math.max(0.0, expiresAtSec - now); }
    }

    public record PruneReport(int expired, int workOrActivityChanged, int sceneChanged, int avoided, int quietOrClosed) {
        public int total() { return expired + workOrActivityChanged + sceneChanged + avoided + quietOrClosed; }
    }

    private final LinkedHashMap<String, Pending> items = new LinkedHashMap<>();
    private int nextId = 1;

    /** Intent-specific TTL; unknown intents get 55 s. */
    public static double ttlFor(String intent) {
        return TTL_BY_INTENT.getOrDefault(intent == null ? "" : intent, 55.0);
    }

    public int size() { return items.size(); }
    public boolean isEmpty() { return items.isEmpty(); }

    public List<Pending> snapshot() { return new ArrayList<>(items.values()); }

    /**
     * Hold a candidate.  Same topicKey+intent replaces the older item when fresher/higher value.
     * Returns the stored Pending, or null if the candidate is not holdable / empty / generic praise.
     */
    public Pending offer(String intent, String topicKey, String text, String priority, double value,
                         boolean genericPraise, String work, String activity, int sceneVersion, double now,
                         boolean requiresSameScene, boolean invalidIfSad, String reason) {
        String clean = text == null ? "" : text.strip();
        if (clean.isEmpty() || genericPraise) return null;
        String p = priority == null ? "normal" : priority;
        double ttl = ttlFor(intent);
        if (ttl <= 0.0) return null;
        if (!"critical".equals(p) && !"high".equals(p) && value < 0.52) return null;
        String key = (topicKey == null ? "" : topicKey) + "\u0000" + (intent == null ? "" : intent);
        Pending old = items.get(key);
        if (old != null) {
            if (value < old.value && old.remainingSec(now) > 0) {
                old.holdCount++;
                old.holdReason = reason == null ? old.holdReason : reason;
                return old;
            }
            items.remove(key);
        }
        String id = String.format(java.util.Locale.ROOT, "pnd_%04d", nextId++);
        Pending created = new Pending(id, intent, topicKey, clean, p, value, work, activity, now, now + ttl, sceneVersion,
                requiresSameScene, invalidIfSad, reason);
        items.put(key, created);
        while (items.size() > MAX_ITEMS) {
            // Drop the lowest value, oldest tie-break.
            String worstKey = null;
            Pending worst = null;
            for (Map.Entry<String, Pending> e : items.entrySet()) {
                Pending x = e.getValue();
                if (worst == null || x.value < worst.value || (x.value == worst.value && x.createdAtSec < worst.createdAtSec)) {
                    worst = x; worstKey = e.getKey();
                }
            }
            if (worstKey == null) break;
            items.remove(worstKey);
        }
        return created;
    }

    /** User took a turn: all held proactive remarks are stale and must not be pushed afterward. */
    public int clearOnUserTurn() {
        int n = items.size();
        items.clear();
        return n;
    }

    /** A decisive new beat made scene-bound pending thoughts obsolete. */
    public int clearSceneBound() {
        int n = 0;
        Iterator<Map.Entry<String, Pending>> it = items.entrySet().iterator();
        while (it.hasNext()) {
            Pending p = it.next().getValue();
            if (p.requiresSameScene && !"critical".equals(p.priority)) { it.remove(); n++; }
        }
        return n;
    }

    /** Drop held items whose text/topic matches a user avoid keyword. */
    public int dropByKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) return 0;
        String kw = keyword.strip();
        int n = 0;
        Iterator<Map.Entry<String, Pending>> it = items.entrySet().iterator();
        while (it.hasNext()) {
            Pending p = it.next().getValue();
            if (p.text.contains(kw) || p.topicKey.contains(kw)) { it.remove(); n++; }
        }
        return n;
    }

    /**
     * Expire / invalidate held thoughts before a tick or emission attempt.
     * Call even while media dialogue or a tense moment is still blocking release.
     */
    public PruneReport prune(double now, String currentWork, String currentActivity, int sceneVersion,
                             boolean quietOrClosed, List<String> bannedKeywords) {
        int expired = 0, changed = 0, scene = 0, avoided = 0, closed = 0;
        Iterator<Map.Entry<String, Pending>> it = items.entrySet().iterator();
        while (it.hasNext()) {
            Pending p = it.next().getValue();
            if (now > p.expiresAtSec) { it.remove(); expired++; continue; }
            if (!p.work.isEmpty() && currentWork != null && !currentWork.isEmpty() && !p.work.equals(currentWork)) {
                it.remove(); changed++; continue;
            }
            if (!p.activity.isEmpty() && currentActivity != null && !currentActivity.isEmpty()
                    && !"自動".equals(currentActivity) && !p.activity.equals(currentActivity)) {
                it.remove(); changed++; continue;
            }
            if (p.requiresSameScene && p.sceneVersion != sceneVersion) { it.remove(); scene++; continue; }
            if (quietOrClosed) { it.remove(); closed++; continue; }
            boolean banned = false;
            if (bannedKeywords != null) {
                for (String kw : bannedKeywords) {
                    if (kw != null && !kw.isEmpty() && (p.text.contains(kw) || p.topicKey.contains(kw))) { banned = true; break; }
                }
            }
            if (banned) { it.remove(); avoided++; }
        }
        return new PruneReport(expired, changed, scene, avoided, closed);
    }

    /**
     * Eligible items, highest value first.  The caller must still apply timing gates
     * (media dialogue, tense, cooldown, repetition, threshold) before speaking.
     * After speaking, call {@link #markSpoken(Pending)}.
     */
    public List<Pending> eligible(boolean blocked, boolean closedOrQuiet) {
        List<Pending> out = new ArrayList<>();
        if (blocked || closedOrQuiet) return out;
        out.addAll(items.values());
        out.sort(Comparator.comparingDouble((Pending p) -> -p.value).thenComparingDouble(p -> p.createdAtSec));
        return out;
    }

    /** Drop a spoken item and lower-value scene-bound leftovers it supersedes. */
    public void markSpoken(Pending spoken) {
        items.values().removeIf(p -> p.id.equals(spoken.id));
        items.values().removeIf(p -> p.requiresSameScene && p.value < spoken.value + 0.12 && !p.id.equals(spoken.id));
    }

    public void clear() { items.clear(); }

    /** Deletion integrity: drop every held remark that belongs to a deleted work. */
    public int purgeWork(String work) {
        if (work == null || work.isBlank()) return 0;
        int n = 0;
        Iterator<Map.Entry<String, Pending>> it = items.entrySet().iterator();
        while (it.hasNext()) {
            Pending p = it.next().getValue();
            if (work.equals(p.work) || p.text.contains(work) || p.topicKey.contains(work)) { it.remove(); n++; }
        }
        return n;
    }

    /** Deletion integrity: drop held remarks that may quote a deleted memory body. */
    public int purgeRelated(String deletedText) {
        if (deletedText == null || deletedText.isBlank()) return 0;
        String needle = deletedText.strip();
        int n = 0;
        Iterator<Map.Entry<String, Pending>> it = items.entrySet().iterator();
        while (it.hasNext()) {
            Pending p = it.next().getValue();
            if (p.text.contains(needle) || needle.contains(p.text.strip()) || sharesLongFragment(p.text, needle)) {
                it.remove(); n++;
            }
        }
        return n;
    }

    private static boolean sharesLongFragment(String a, String b) {
        String x = a == null ? "" : a.strip(), y = b == null ? "" : b.strip();
        if (x.length() < 4 || y.length() < 4) return false;
        for (int i = 0; i + 4 <= x.length(); i++) if (y.contains(x.substring(i, i + 4))) return true;
        return false;
    }
}
