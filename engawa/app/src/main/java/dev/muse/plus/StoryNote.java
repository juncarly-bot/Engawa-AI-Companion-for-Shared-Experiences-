package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Optional "story" part of the observation answer, validated as untrusted data. The model may only
 * describe what it saw; the device decides what is kept and downgrades unverifiable "observed" claims.
 */
record StoryNote(String scene, List<String> people, List<Claim> claims, String cause, String question,
                 String foreshadow, String resolved, int importance) {
    record Claim(String subject, String relation, String object, String value, String status) {}

    static final StoryNote EMPTY = new StoryNote("", List.of(), List.of(), "", "", "", "", 0);

    boolean empty() { return scene.isEmpty() && claims.isEmpty() && question.isEmpty() && foreshadow.isEmpty(); }

    static StoryNote parse(Object raw) {
        if (!(raw instanceof JSONObject o)) return EMPTY;
        List<String> people = new ArrayList<>();
        JSONArray p = o.optJSONArray("people");
        for (int i = 0; p != null && i < p.length() && people.size() < 5; i++) {
            Object v = p.opt(i);
            if (v instanceof String s && !s.isBlank() && s.length() <= 30) people.add(s.strip());
        }
        List<Claim> claims = new ArrayList<>();
        JSONArray f = o.optJSONArray("facts");
        for (int i = 0; f != null && i < f.length() && claims.size() < 4; i++) {
            if (!(f.opt(i) instanceof JSONObject c)) continue;
            String s = text(c, "s", 30), r = text(c, "r", 12), ob = text(c, "o", 30), v = text(c, "v", 60);
            if (s.isEmpty() || r.isEmpty() || ob.isEmpty() && v.isEmpty()) continue;
            String status = text(c, "status", 10);
            claims.add(new Claim(s, r, ob, v, "observed".equals(status) ? "observed" : "inferred"));
        }
        Object importance = o.opt("importance");
        int value = importance instanceof Integer n ? Math.max(0, Math.min(100, n)) : 50;
        return new StoryNote(text(o, "scene", 120), people, claims, text(o, "cause", 100), text(o, "question", 100),
                text(o, "foreshadow", 100), text(o, "resolved", 100), value);
    }

    private static String text(JSONObject o, String key, int limit) {
        Object v = o.opt(key);
        if (!(v instanceof String s)) return "";
        String clean = s.replaceAll("[\\p{Cntrl}]", " ").strip();
        return clean.length() > limit ? "" : clean;
    }
}
