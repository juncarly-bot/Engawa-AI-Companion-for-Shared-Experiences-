package dev.engawa.world;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Open-question registry (foreshadow hints / unresolved issues) and availability-safe payoff retrieval. */
public final class ForesightEngine {
    public static final class Question {
        public String questionId, kind, text, openedEventId, status = "open", resolutionText, resolutionEventId;
        public long openedMs, availableMs; public Long resolvedMs;
        public List<String> relatedEventIds = new ArrayList<>(), entityIds = new ArrayList<>();
    }
    public final Map<String, Question> questions = new LinkedHashMap<>();
    public final List<String> order = new ArrayList<>();
    public final Map<String, Ev> events = new LinkedHashMap<>();
    public final List<Map<String, Object>> resolutions = new ArrayList<>();

    static String canon(String s) { return s == null ? "" : s.trim(); }
    static String cleanHint(String text) {
        String t = canon(text);
        for (String p : new String[]{"【伏線】", "【未解決】", "【疑問】", "【予想】"}) if (t.startsWith(p)) t = t.substring(p.length());
        // strip surrounding quotes
        if ((t.startsWith("「") && t.endsWith("」")) || (t.startsWith("『") && t.endsWith("』")) || (t.startsWith("\"") && t.endsWith("\""))) t = t.substring(1, t.length() - 1);
        return t.trim();
    }

    public void observe(Ev ev) {
        events.put(ev.eventId, ev);
        if (ev.state.equals("retracted") || ev.state.equals("misrecognition")) return;
        String et = ev.eventType;
        if (et.equals("foreshadow_hint") || et.equals("issue")) {
            boolean hint = et.equals("foreshadow_hint");
            String txt = cleanHint(hint ? (ev.has("hint") ? ev.a("hint") : ev.text) : (ev.has("issue") ? ev.a("issue") : ev.text));
            Question q = new Question();
            q.questionId = "q:" + ev.eventId; q.kind = hint ? "hint" : "issue"; q.text = txt; q.openedMs = ev.mediaMs; q.availableMs = ev.availableMs;
            q.openedEventId = ev.eventId; q.relatedEventIds.add(ev.eventId); q.entityIds.addAll(ev.entityIds);
            questions.put(q.questionId, q); order.add(q.questionId);
        } else if (et.equals("payoff")) {
            if ("prediction_outcome".equals(ev.a("kind")) || (ev.has("occurs") && !ev.has("hint"))) return;
            String hint = cleanHint(ev.has("hint") ? ev.a("hint") : ""), outcome = cleanHint(ev.has("outcome") ? ev.a("outcome") : ev.text);
            Question q = matchOpen("hint", hint, ev);
            if (q != null) resolve(q, outcome, ev);
        } else if (et.equals("resolution")) {
            String issue = cleanHint(ev.has("resolves") ? ev.a("resolves") : ev.has("issue") ? ev.a("issue") : "");
            String res = cleanHint(ev.has("resolution") ? ev.a("resolution") : ev.text);
            Question q = matchOpen("issue", issue, ev);
            if (q != null) resolve(q, res, ev);
        }
    }

    private Question matchOpen(String kind, String label, Ev ev) {
        if (ev.supersedesEventId != null && questions.containsKey(ev.supersedesEventId)) return questions.get(ev.supersedesEventId);
        if (ev.has("resolves_question_id")) { Question q = questions.get(ev.a("resolves_question_id")); if (q != null) return q; }
        List<Question> opened = new ArrayList<>();
        for (String qid : order) { Question q = questions.get(qid); if (q.kind.equals(kind) && q.status.equals("open") && q.availableMs <= ev.availableMs) opened.add(q); }
        if (opened.isEmpty()) return null;
        String nl = TextUtil.normalize(label);
        if (!nl.isEmpty()) {
            for (Question q : opened) { String nt = TextUtil.normalize(q.text); if (nt.equals(nl) || nt.contains(nl) || nl.contains(nt)) return q; }
            Question best = null; double bs = 0;
            for (Question q : opened) { double s = TextUtil.similarity(q.text, label); if (s > bs) { bs = s; best = q; } }
            if (bs >= 0.62) return best;
        }
        Question best = null; double bs = 0;
        for (Question q : opened) { double s = TextUtil.similarity(q.text, ev.text); if (s > bs) { bs = s; best = q; } }
        return bs >= 0.66 ? best : null;
    }

    private void resolve(Question q, String resolutionText, Ev ev) {
        q.status = "resolved"; q.resolutionText = resolutionText; q.resolutionEventId = ev.eventId; q.resolvedMs = ev.availableMs;
        if (!q.relatedEventIds.contains(ev.eventId)) q.relatedEventIds.add(ev.eventId);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("question_id", q.questionId); r.put("kind", q.kind); r.put("question", q.text); r.put("resolution", resolutionText);
        r.put("resolution_event_id", ev.eventId); r.put("resolved_ms", ev.availableMs); r.put("opened_event_id", q.openedEventId);
        resolutions.add(r);
    }

    public List<Question> openQuestions(long now, String kind) {
        List<Question> out = new ArrayList<>();
        for (String qid : order) {
            Question q = questions.get(qid);
            if (q.availableMs > now) continue;
            if (q.resolvedMs != null && q.resolvedMs <= now) continue;
            if (!q.status.equals("open") && !(q.status.equals("resolved") && q.resolvedMs != null && q.resolvedMs > now)) continue;
            if (kind != null && !q.kind.equals(kind)) continue;
            out.add(q);
        }
        out.sort((a, b) -> { int c = Long.compare(a.openedMs, b.openedMs); return c != 0 ? c : a.questionId.compareTo(b.questionId); });
        return out;
    }

    public Question findQuestion(String label, long now, String kind) {
        Question best = null; double bs = 0;
        for (Question q : questions.values()) {
            if (q.availableMs > now) continue;
            if (kind != null && !q.kind.equals(kind)) continue;
            if (TextUtil.normalize(q.text).equals(TextUtil.normalize(cleanHint(label)))) return q;
            double s = TextUtil.similarity(q.text, label);
            if (s > bs) { bs = s; best = q; }
        }
        return bs >= 0.6 ? best : null;
    }

    public Map<String, Object> resolved(String label, long now) {
        Question q = findQuestion(label, now, null);
        if (q == null || !q.status.equals("resolved") || q.resolvedMs == null || q.resolvedMs > now) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("question_id", q.questionId); m.put("kind", q.kind); m.put("question", q.text); m.put("resolution", q.resolutionText);
        m.put("resolution_event_id", q.resolutionEventId); m.put("resolved_ms", q.resolvedMs); m.put("opened_event_id", q.openedEventId);
        return m;
    }

    public static final class Hit {
        public String eventId, text, eventType; public long mediaMs, availableMs; public double score;
    }

    public List<Hit> retrievePayoff(String queryText, long now, int topK, List<String> queryEntities, String hint, boolean structured) {
        String qText = canon(queryText), qHint = cleanHint(hint == null ? "" : hint);
        Set<String> qTokens = TextUtil.set(TextUtil.tokens(qText + " " + qHint));
        Set<String> qEnt = new LinkedHashSet<>();
        if (queryEntities != null) for (String e : queryEntities) qEnt.add(canon(e));
        List<Question> openQs = new ArrayList<>();
        for (Question q : questions.values()) if (q.availableMs <= now && q.kind.equals("hint")) openQs.add(q);
        List<Hit> hits = new ArrayList<>();
        for (Ev ev : events.values()) {
            if (ev.availableMs > now || ev.state.equals("retracted")) continue;
            double lexical = TextUtil.similarity(qText + " " + qHint, ev.text);
            if (hint != null && !hint.isEmpty()) lexical = Math.max(lexical, TextUtil.similarity(qHint, ev.text));
            Set<String> evTok = TextUtil.set(TextUtil.tokens(ev.text));
            int inter = 0; for (String t : qTokens) if (evTok.contains(t)) inter++;
            double tokOv = qTokens.isEmpty() ? 0 : inter / (double) qTokens.size();
            Set<String> evEnt = new LinkedHashSet<>();
            for (String e : ev.entityIds) evEnt.add(canon(e));
            for (String k : new String[]{"hint", "issue", "outcome", "place", "object", "person"}) if (ev.has(k)) evEnt.add(canon(ev.a(k)));
            int eInter = 0; for (String e : qEnt) if (evEnt.contains(e)) eInter++;
            double entOv = qEnt.isEmpty() ? 0 : eInter / (double) qEnt.size();
            double typeBonus = ev.eventType.equals("foreshadow_hint") ? 1.0 : ev.eventType.equals("issue") ? 0.7 : (ev.eventType.equals("observation") || ev.eventType.equals("statement") || ev.eventType.equals("claim")) ? 0.25 : 0.0;
            double openBonus = 0;
            if (structured) {
                for (Question q : openQs) {
                    if (q.openedEventId.equals(ev.eventId) && q.status.equals("open") && q.availableMs <= now) {
                        double s = TextUtil.similarity(q.text, qText + " " + qHint);
                        Set<String> qt = TextUtil.set(TextUtil.tokens(q.text));
                        int qi = 0; for (String t : qt) if (qTokens.contains(t)) qi++;
                        s = Math.max(s, qt.isEmpty() || qTokens.isEmpty() ? 0 : qi / (double) qt.size());
                        openBonus = Math.max(openBonus, s);
                    }
                }
            }
            double score = structured ? (0.25 * lexical + 0.10 * tokOv + 0.45 * entOv + 0.15 * typeBonus + 0.05 * openBonus)
                    : (0.70 * lexical + 0.30 * tokOv);
            if (score <= 0) continue;
            Hit h = new Hit(); h.eventId = ev.eventId; h.text = ev.text; h.eventType = ev.eventType; h.mediaMs = ev.mediaMs; h.availableMs = ev.availableMs; h.score = score;
            hits.add(h);
        }
        hits.sort((a, b) -> { int c = Double.compare(b.score, a.score); if (c != 0) return c; c = Long.compare(a.availableMs, b.availableMs); return c != 0 ? c : a.eventId.compareTo(b.eventId); });
        return hits.subList(0, Math.min(topK, hits.size()));
    }
}
