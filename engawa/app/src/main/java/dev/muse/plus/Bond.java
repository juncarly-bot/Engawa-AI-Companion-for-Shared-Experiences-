package dev.muse.plus;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Relationship memory: what the user and Engawa experienced together and what the user said about it.
 *
 * Preference evidence follows N.E.K.O. (Apache-2.0, da21be76fbdf4ae3d85483d32d722679314ed382,
 * docs/design/memory-evidence-rfc.md): positive and negative signals decay with separate half-lives
 * (30 and 180 days), the score is their difference, and the companion's own statements never count.
 * A preference is only shown as a guess after several user signals on at least two different days.
 */
final class Bond {
    static final double REIN_HALF_DAYS = 30, DISP_HALF_DAYS = 180;
    private static final Pattern NEGATED = Pattern.compile("(好き|面白|楽し|いい|良)(く|じゃ|では)(ない|なかった)");
    private static final Pattern POSITIVE = Pattern.compile("好き|面白|楽し|最高|すごい|凄い|かっこいい|感動|泣け|いいね|良かった|好み");
    private static final Pattern NEGATIVE = Pattern.compile("嫌い|つまらな|微妙|苦手|退屈|イライラ|いまいち|好きじゃ");

    record Signal(long wall, String work, int polarity) {}

    static final class Evidence {
        final String key;
        final List<Signal> signals = new ArrayList<>();
        Evidence(String key) { this.key = key; }
    }

    static final class Experience {
        String work = "", title = "", app = "", activity = "";
        int sessions; long first, last; long lastPosition = -1; int userOpinions, engawaOpinions;
    }

    record Preference(String key, double score, int signals, int days, int confidence) {
        String describe() {
            return key + "（推測・根拠" + signals + "件/" + days + "日・確信度" + confidence + (score >= 0 ? "・好意的" : "・否定的") + "）";
        }
    }

    private final Map<String, Evidence> evidence = new LinkedHashMap<>();
    private final Map<String, Experience> experiences = new LinkedHashMap<>();
    private final Map<String, Set<String>> topics = new LinkedHashMap<>();

    /** Sentiment of a user's own remark: +1, -1 or 0. Negations win over positive words. */
    static int polarity(String text) {
        if (text == null || text.isBlank()) return 0;
        if (NEGATED.matcher(text).find() || NEGATIVE.matcher(text).find()) return -1;
        return POSITIVE.matcher(text).find() ? 1 : 0;
    }

    /** Only "user" signals are accepted; returns false for anything Engawa said itself. */
    boolean signal(String holder, String target, int polarity, long wall, String work) {
        if (!"user".equals(holder) || polarity == 0 || target == null || target.isBlank() || wall <= 0) return false;
        Evidence e = evidence.computeIfAbsent(target.strip(), Evidence::new);
        e.signals.add(new Signal(wall, work == null ? "" : work, polarity > 0 ? 1 : -1));
        while (e.signals.size() > 60) e.signals.remove(0);
        return true;
    }

    /** A topic the user mentioned; counted once per local day. */
    void mention(String holder, String topic, long wall) {
        if (!"user".equals(holder) || topic == null || topic.isBlank()) return;
        topics.computeIfAbsent(topic.strip(), k -> new HashSet<>()).add(day(wall));
    }

    static double score(Evidence e, long now) {
        double rein = 0, disp = 0;
        for (Signal s : e.signals) {
            double age = Math.max(0, now - s.wall()) / 86400000.0;
            if (s.polarity() > 0) rein += Math.pow(.5, age / REIN_HALF_DAYS);
            else disp += Math.pow(.5, age / DISP_HALF_DAYS);
        }
        return rein - disp;
    }

    List<Preference> preferences(long now) {
        List<Preference> out = new ArrayList<>();
        for (Evidence e : evidence.values()) {
            Set<String> days = new HashSet<>();
            for (Signal s : e.signals) days.add(day(s.wall()));
            double score = score(e, now);
            if (e.signals.size() < 3 || days.size() < 2 || Math.abs(score) < 1) continue;
            int confidence = (int) Math.round(100 * (1 - Math.exp(-Math.abs(score) / 2)));
            out.add(new Preference(e.key, score, e.signals.size(), days.size(), Math.min(90, confidence)));
        }
        out.sort((a, b) -> Double.compare(Math.abs(b.score()), Math.abs(a.score())));
        return out;
    }

    List<String> recurringTopics() {
        List<String> out = new ArrayList<>();
        topics.forEach((topic, days) -> { if (days.size() >= 2) out.add(topic + "（" + days.size() + "日）"); });
        return out;
    }

    Experience experience(String work) { return experiences.get(work); }
    java.util.Collection<Experience> experiences() { return experiences.values(); }

    /** One shared session with a work; a new session starts after 30 minutes apart (SharedHistory.SESSION_GAP). */
    Experience shared(String work, String title, String app, String activity, long wall, long position) {
        Experience x = experiences.computeIfAbsent(work, k -> new Experience());
        if (x.sessions == 0 || wall - x.last >= SharedHistory.SESSION_GAP) x.sessions++;
        if (x.first == 0) x.first = wall;
        x.work = work; x.title = title; x.app = app == null ? x.app : app;
        if (activity != null && !activity.isBlank() && !"自動".equals(activity)) x.activity = activity;
        x.last = Math.max(x.last, wall);
        x.lastPosition = Math.max(x.lastPosition, position);
        return x;
    }

    /** Deleting a work removes every derived trace: experience, its signals and its topics. */
    void forgetWork(String work, String title) {
        experiences.remove(work);
        for (Evidence e : evidence.values()) e.signals.removeIf(s -> work.equals(s.work()));
        evidence.values().removeIf(e -> e.signals.isEmpty());
        topics.remove(title);
    }

    void clear() { evidence.clear(); experiences.clear(); topics.clear(); }

    String describe(long now) {
        List<String> lines = new ArrayList<>();
        for (Preference p : preferences(now)) { lines.add("好みの推測 " + p.describe()); if (lines.size() >= 3) break; }
        List<String> recurring = recurringTopics();
        if (!recurring.isEmpty()) lines.add("繰り返し話した話題 " + String.join("、", recurring.subList(0, Math.min(4, recurring.size()))));
        return String.join("\n", lines);
    }

    private static String day(long wall) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.ROOT);
        f.setTimeZone(TimeZone.getDefault());
        return f.format(new Date(wall));
    }

    String toJson() {
        try {
            JSONArray ev = new JSONArray();
            for (Evidence e : evidence.values()) {
                JSONArray s = new JSONArray();
                for (Signal x : e.signals) s.put(new JSONArray().put(x.wall()).put(x.work()).put(x.polarity()));
                ev.put(new JSONObject().put("k", e.key).put("s", s));
            }
            JSONArray ex = new JSONArray();
            for (Experience x : experiences.values()) ex.put(new JSONObject().put("w", x.work).put("t", x.title).put("a", x.app)
                    .put("m", x.activity).put("n", x.sessions).put("f", x.first).put("l", x.last).put("p", x.lastPosition)
                    .put("u", x.userOpinions).put("e", x.engawaOpinions));
            JSONObject tp = new JSONObject();
            for (var t : topics.entrySet()) tp.put(t.getKey(), new JSONArray(t.getValue()));
            return new JSONObject().put("v", 1).put("evidence", ev).put("experiences", ex).put("topics", tp).toString();
        } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    static Bond fromJson(String raw) {
        Bond b = new Bond();
        if (raw == null || raw.isBlank()) return b;
        try {
            JSONObject o = new JSONObject(raw);
            JSONArray ev = o.optJSONArray("evidence");
            for (int i = 0; ev != null && i < ev.length(); i++) {
                JSONObject x = ev.getJSONObject(i);
                Evidence e = new Evidence(x.getString("k"));
                JSONArray s = x.getJSONArray("s");
                for (int j = 0; j < s.length(); j++) {
                    JSONArray y = s.getJSONArray(j);
                    e.signals.add(new Signal(y.getLong(0), y.getString(1), y.getInt(2)));
                }
                b.evidence.put(e.key, e);
            }
            JSONArray ex = o.optJSONArray("experiences");
            for (int i = 0; ex != null && i < ex.length(); i++) {
                JSONObject x = ex.getJSONObject(i);
                Experience e = new Experience();
                e.work = x.getString("w"); e.title = x.optString("t"); e.app = x.optString("a"); e.activity = x.optString("m");
                e.sessions = x.optInt("n"); e.first = x.optLong("f"); e.last = x.optLong("l"); e.lastPosition = x.optLong("p", -1);
                e.userOpinions = x.optInt("u"); e.engawaOpinions = x.optInt("e");
                b.experiences.put(e.work, e);
            }
            JSONObject tp = o.optJSONObject("topics");
            if (tp != null) for (var it = tp.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONArray d = tp.getJSONArray(k);
                Set<String> days = new HashSet<>();
                for (int j = 0; j < d.length(); j++) days.add(d.getString(j));
                b.topics.put(k, days);
            }
        } catch (org.json.JSONException broken) { return new Bond(); }
        return b;
    }
}
