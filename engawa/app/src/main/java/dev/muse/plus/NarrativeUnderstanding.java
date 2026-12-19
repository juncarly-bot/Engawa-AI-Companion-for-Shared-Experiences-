package dev.muse.plus;

import dev.engawa.world.Ev;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Phase 13 narrative understanding (Priority 3) layered on the shared Ev stream.
 *
 * <p>It tracks open mysteries/foreshadowing, character goals and conflicts, causal tension and
 * prediction revisions (via {@link TruthMaintenanceLayer}). It is not a second StoryGraph: the
 * existing {@link NarrativeMemory}/{@link StoryGraph} and WorldModel foresight remain intact;
 * this adapter reads the same event/evidence ids and only surfaces currently available facts
 * ({@code availableMs <= now}, never future work information).</p>
 */
final class NarrativeUnderstanding {
    static final class Thread {
        final String id, kind, question, evidenceId, work, person;
        final long openedAt;
        final List<String> parties;
        boolean resolved;
        String resolvedBy = "";
        long resolvedAt;
        Thread(String id, String kind, String question, String evidenceId, String work, String person, long openedAt, List<String> parties) {
            this.id = id; this.kind = kind; this.question = question == null ? "" : question;
            this.evidenceId = evidenceId == null ? "" : evidenceId; this.work = work == null ? "" : work;
            this.person = person == null ? "" : person; this.openedAt = openedAt;
            this.parties = parties == null ? List.of() : List.copyOf(parties);
        }
        String partiesString() {
            StringBuilder b = new StringBuilder();
            for (String p : parties) {
                if (p == null || p.isBlank()) continue;
                if (b.length() > 0) b.append(" ↔ ");
                b.append(p);
            }
            return b.toString();
        }
    }

    static final class Reaction {
        final String type, target, summary, evidenceId;
        final double priority;
        final long at;
        Reaction(String type, String target, String summary, double priority, String evidenceId, long at) {
            this.type = type; this.target = target == null ? "" : target; this.summary = summary == null ? "" : summary;
            this.priority = priority; this.evidenceId = evidenceId == null ? "" : evidenceId; this.at = at;
        }
    }

    private final Map<String, Ev> events = new LinkedHashMap<>();
    private final Map<String, Thread> mysteries = new LinkedHashMap<>();
    private final Map<String, Thread> goals = new LinkedHashMap<>();
    private final Map<String, Thread> conflicts = new LinkedHashMap<>();
    private final List<Reaction> pending = new ArrayList<>();
    private final List<Reaction> history = new ArrayList<>();
    private Set<String> previousOpenMysteries = new LinkedHashSet<>();
    private Set<String> previousConflicts = new LinkedHashSet<>();
    private double tension;

    void clear() {
        events.clear(); mysteries.clear(); goals.clear(); conflicts.clear(); pending.clear(); history.clear();
        previousOpenMysteries.clear(); previousConflicts.clear(); tension = 0;
    }

    void ingest(Ev e) {
        if (e == null) return;
        String t = low(e.eventType);
        boolean keep = t.equals("foreshadow_hint") || t.equals("payoff") || t.equals("issue") || t.equals("resolution")
                || t.equals("goal") || t.equals("goal_blocked") || t.equals("goal_achieved") || t.equals("goal_abandoned")
                || t.equals("conflict") || t.equals("conflict_resolved")
                || e.a("goal") != null || e.a("goal_text") != null || e.a("conflict") != null || e.a("mystery") != null
                || e.a("hint") != null || e.a("issue") != null;
        if (!keep) return;
        events.put(e.eventId, e);
        if (events.size() > WorldModelSession.MAX_EVENTS) {
            String first = events.keySet().iterator().next(); events.remove(first);
        }
        recompute(Long.MAX_VALUE, true);
    }

    void rebuild(Collection<Ev> all, long now) {
        events.clear(); mysteries.clear(); goals.clear(); conflicts.clear(); pending.clear(); history.clear();
        previousOpenMysteries.clear(); previousConflicts.clear();
        if (all != null) for (Ev e : all) {
            if (e == null) continue;
            String t = low(e.eventType);
            if (t.equals("foreshadow_hint") || t.equals("payoff") || t.equals("issue") || t.equals("resolution")
                    || t.equals("goal") || t.equals("goal_blocked") || t.equals("goal_achieved") || t.equals("goal_abandoned")
                    || t.equals("conflict") || t.equals("conflict_resolved")
                    || e.a("goal") != null || e.a("conflict") != null || e.a("mystery") != null
                    || e.a("hint") != null || e.a("issue") != null) events.put(e.eventId, e);
        }
        recompute(now, false);
    }

    private void recompute(long now, boolean track) {
        List<Ev> list = new ArrayList<>(events.values());
        list.sort((a, b) -> {
            int c = Long.compare(a.availableMs, b.availableMs); if (c != 0) return c;
            c = Long.compare(a.mediaMs, b.mediaMs); if (c != 0) return c;
            return String.valueOf(a.eventId).compareTo(String.valueOf(b.eventId));
        });
        mysteries.clear(); goals.clear(); conflicts.clear();
        for (Ev e : list) {
            if (e.availableMs > now) continue; // fail closed: future/not-yet-available text is never processed
            String t = low(e.eventType);
            String evId = e.eventId == null ? "" : e.eventId;
            String work = e.a("work") == null ? "" : e.a("work");
            if (t.equals("foreshadow_hint") || t.equals("issue") || e.a("mystery") != null) {
                String q = first(e.a("mystery"), e.a("hint"), e.a("issue"), e.text);
                String kind = t.equals("issue") ? "issue" : "mystery";
                List<String> parties = new ArrayList<>();
                for (String k : new String[]{"person", "a", "b"}) if (!blank(e.a(k))) parties.add(e.a(k));
                mysteries.put(evId, new Thread(evId, kind, q, evId, work, e.a("person"), e.availableMs, parties));
            } else if (t.equals("payoff") || t.equals("resolution")) {
                String key = first(e.a("hint"), e.a("issue"), e.a("resolves"), e.a("question"));
                String out = first(e.a("outcome"), e.a("resolution"), e.text);
                for (Thread th : mysteries.values()) {
                    if (th.resolved || !safeMatch(th.question, key, th.id, e)) continue;
                    th.resolved = true; th.resolvedBy = evId; th.resolvedAt = e.availableMs;
                    if (track) emit(new Reaction(t.equals("resolution") ? "mystery_resolved" : "foreshadow_payoff",
                            th.question, (t.equals("resolution") ? "疑問が解決: " : "伏線が回収: ") + clip(th.question, 56)
                            + (blank(out) ? "" : " → " + clip(out, 36)), .80, evId, e.availableMs));
                }
            } else if (t.startsWith("goal") || e.a("goal") != null || e.a("goal_text") != null) {
                String person = first(e.a("person"), e.a("actor"));
                String text = first(e.a("goal"), e.a("goal_text"), e.text);
                String gid = blank(person) || blank(text) ? evId : "goal:" + person + ":" + normalize(text);
                Thread g = goals.get(gid);
                if (t.equals("goal_blocked") || t.equals("goal_achieved") || t.equals("goal_abandoned")) {
                    if (g != null) { g.resolved = true; g.resolvedBy = evId; g.resolvedAt = e.availableMs; }
                    continue;
                }
                if (g == null) goals.put(gid, new Thread(gid, "goal", text, evId, work, person, e.availableMs,
                        blank(person) ? List.of() : List.of(person)));
            } else if (t.equals("conflict") || e.a("conflict") != null) {
                String a = first(e.a("a"), e.a("person_a")), b = first(e.a("b"), e.a("person_b"));
                String text = first(e.a("conflict"), e.a("target"), e.text);
                String cid = "conflict:" + normalize(a) + "|" + normalize(b) + "|" + normalize(text);
                conflicts.put(cid, new Thread(cid, "conflict", text, evId, work, "", e.availableMs,
                        List.of(a == null ? "" : a, b == null ? "" : b)));
            } else if (t.equals("conflict_resolved")) {
                String a = e.a("a"), b = e.a("b");
                for (Thread c : conflicts.values())
                    if (safePair(c, a, b)) { c.resolved = true; c.resolvedBy = evId; c.resolvedAt = e.availableMs; }
            }
        }
        // Inferred goal conflict: two active goals targeting the same object/resource.
        for (Thread g1 : goals.values()) for (Thread g2 : goals.values()) {
            if (g1 == g2 || g1.resolved || g2.resolved || blank(g1.person) || blank(g2.person) || g1.person.equals(g2.person)) continue;
            String shared = sharedTarget(g1.question, g2.question);
            if (shared != null) {
                String a = g1.person.compareTo(g2.person) <= 0 ? g1.person : g2.person;
                String b = g1.person.compareTo(g2.person) <= 0 ? g2.person : g1.person;
                String cid = "inferred:" + a + "|" + b + "|" + normalize(shared);
                conflicts.putIfAbsent(cid, new Thread(cid, "conflict", shared, g1.evidenceId + "," + g2.evidenceId,
                        g1.work, "", Math.max(g1.openedAt, g2.openedAt), List.of(a, b)));
            }
        }
        int openM = 0; Set<String> openIds = new LinkedHashSet<>();
        for (Thread t : mysteries.values()) if (!t.resolved) { openM++; openIds.add(t.id); }
        int activeC = 0; Set<String> cIds = new LinkedHashSet<>();
        for (Thread c : conflicts.values()) if (!c.resolved) { activeC++; cIds.add(c.id); }
        int activeG = 0, blockedG = 0;
        for (Thread g : goals.values()) if (!g.resolved) activeG++;
        for (Ev e : list) if (low(e.eventType).equals("goal_blocked") && e.availableMs <= now) blockedG++;
        tension = round(Math.min(1.0, .22 * openM + .20 * activeC + .06 * activeG + .10 * blockedG));
        if (track) {
            for (String id : openIds) if (!previousOpenMysteries.contains(id)) {
                Thread t = mysteries.get(id);
                emit(new Reaction("mystery_opened", t.question, "未解決の伏線: " + clip(t.question, 48), .58, t.evidenceId, now));
            }
            for (String id : cIds) if (!previousConflicts.contains(id)) {
                Thread c = conflicts.get(id);
                emit(new Reaction("goal_conflict", c.question, "目的の対立: " + clip(c.partiesString(), 36) + " / " + clip(c.question, 44), .70, c.evidenceId, now));
            }
        }
        previousOpenMysteries = openIds; previousConflicts = cIds;
    }

    private void emit(Reaction r) { pending.add(r); history.add(r); }

    List<Thread> openMysteries(long now) {
        List<Thread> out = new ArrayList<>();
        for (Thread t : mysteries.values()) if (!t.resolved && t.openedAt <= now) out.add(t);
        return out;
    }
    List<Thread> activeGoals(long now) {
        List<Thread> out = new ArrayList<>();
        for (Thread g : goals.values()) if (!g.resolved && g.openedAt <= now) out.add(g);
        return out;
    }
    List<Thread> activeConflicts(long now) {
        List<Thread> out = new ArrayList<>();
        for (Thread c : conflicts.values()) if (!c.resolved && c.openedAt <= now) out.add(c);
        return out;
    }
    double tension() { return tension; }
    List<Reaction> drainReactions() { List<Reaction> out = new ArrayList<>(pending); pending.clear(); return out; }
    List<Reaction> history() { return Collections.unmodifiableList(history); }
    void consumePending() { pending.clear(); }

    String promptContext(long now, long cap) {
        if (events.isEmpty()) return "";
        long limit = cap <= 0 ? now : Math.min(now, cap);
        StringBuilder b = new StringBuilder("【物語理解（観測済みの出来事のみ・推測は未確認）】");
        int lines = 0;
        for (Thread t : activeConflicts(limit)) {
            if (lines >= 2) break;
            b.append("\n- [対立] ").append(clip(t.partiesString(), 36)).append(": ").append(clip(t.question, 48));
            lines++;
        }
        for (Thread g : activeGoals(limit)) {
            if (lines >= 4) break;
            b.append("\n- [目的・未確認] ").append(clip(g.person, 24)).append(": ").append(clip(g.question, 48));
            lines++;
        }
        int om = 0;
        for (Thread t : openMysteries(limit)) {
            if (om >= 2 || lines >= 6) break;
            b.append("\n- [未解決の伏線] ").append(clip(t.question, 60));
            om++; lines++;
        }
        if (lines > 0 && tension >= .20) b.append(String.format(Locale.ROOT, "\n- [物語の緊張] %.2f", tension));
        return lines == 0 ? "" : b.toString();
    }

    String statsJson() {
        int openM = 0, openC = 0, openG = 0;
        for (Thread t : mysteries.values()) if (!t.resolved) openM++;
        for (Thread t : conflicts.values()) if (!t.resolved) openC++;
        for (Thread t : goals.values()) if (!t.resolved) openG++;
        return "{\"mysteries_open\":" + openM + ",\"goals_open\":" + openG + ",\"conflicts_open\":" + openC
                + ",\"tension\":" + tension + "}";
    }

    private static boolean safeMatch(String question, String key, String id, Ev e) {
        if (!blank(key) && (normalize(question).contains(normalize(key)) || normalize(key).contains(normalize(question)))) return true;
        if (!blank(key) && normalize(e.text).contains(normalize(key))) return true;
        String hint = e.a("hint");
        if (!blank(hint) && normalize(question).contains(normalize(hint))) return true;
        String questionAttr = e.a("question");
        return !blank(questionAttr) && normalize(question).contains(normalize(questionAttr));
    }
    private static boolean safePair(Thread c, String a, String b) {
        if (blank(a) || blank(b) || c.parties.size() < 2) return false;
        return (c.parties.get(0).equalsIgnoreCase(a) && c.parties.get(1).equalsIgnoreCase(b))
                || (c.parties.get(0).equalsIgnoreCase(b) && c.parties.get(1).equalsIgnoreCase(a));
    }
    private static String sharedTarget(String g1, String g2) {
        if (blank(g1) || blank(g2)) return null;
        for (String suffix : new String[]{"を手に入れる", "を得る", "を守る", "を救う", "を奪う", "を隠す", "を解く", "を見つける"}) {
            int i1 = g1.indexOf(suffix), i2 = g2.indexOf(suffix);
            if (i1 > 0 && i2 > 0 && g1.substring(0, i1).equals(g2.substring(0, i2))) return g1.substring(0, i1 + suffix.length());
        }
        String n1 = normalize(g1), n2 = normalize(g2);
        return n1.equals(n2) && n1.length() >= 2 ? g1 : null;
    }
    private static String first(String... xs) { for (String x : xs) if (!blank(x)) return x; return ""; }
    private static boolean blank(String s) { return s == null || s.isBlank(); }
    private static String low(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }
    private static String normalize(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[\\s、。,.!?！？「」『』]", ""); }
    private static String clip(String s, int max) { return s == null ? "" : s.length() <= max ? s : s.substring(0, max); }
    private static double round(double v) { return Math.round(v * 10000.0) / 10000.0; }

    private static final class ThreadParties { }
}
