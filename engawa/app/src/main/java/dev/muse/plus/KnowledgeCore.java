package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Phase 13 lightweight existing-knowledge core (Priority 5), dependency-free and JVM-testable.
 *
 * <p>Every knowledge record carries layer, provenance, source, confidence, validity interval and
 * work/user scope. Work knowledge is spoiler-firewalled by watched progress and fails closed when
 * {@code revealFrom} is unset. Retrieval is on-demand (relevant query only, bounded result count),
 * not a full knowledge-dump context. No large external KB is bundled.</p>
 */
final class KnowledgeCore {
    static final String GENERAL = "general", DOMAIN = "domain", WORK = "work",
            SHARED = "shared_experience", PERSONAL = "personal";
    static final String OBSERVED = "observed", EXTERNAL = "external", INFERRED = "inferred";

    static final class Entry {
        String id = "", layer = GENERAL, subject = "", relation = "", object = "", text = "";
        String provenance = EXTERNAL, source = "", license = "", evidenceId = "";
        double confidence = .7, utility = .5;
        long validFrom = Long.MIN_VALUE, validTo = Long.MAX_VALUE, observedAt;
        String workId = "", userId = "", spoilerWork = "";
        Integer revealFrom = null; // null = fail-closed for WORK/EXTERNAL, safe setup uses 0
        Integer spoilerFrom = null; // applies to non-work layers with spoilerFor work

        Entry id(String v) { id = v == null ? "" : v; return this; }
        Entry layer(String v) { layer = v == null ? GENERAL : v; return this; }
        Entry triple(String s, String r, String o) {
            subject = s == null ? "" : s; relation = r == null ? "" : r; object = o == null ? "" : o;
            if (text.isBlank()) text = (subject + " " + relation + " " + object).trim();
            return this;
        }
        Entry provenance(String v) { provenance = v == null ? EXTERNAL : v; return this; }
        Entry source(String v) { source = v == null ? "" : v; return this; }
        Entry confidence(double v) { confidence = Math.max(0, Math.min(1, v)); return this; }
        Entry validity(long from, long to) { validFrom = from; validTo = to; return this; }
        Entry work(String work, Integer reveal) { workId = work == null ? "" : work; revealFrom = reveal; return this; }
        Entry work(String work) { workId = work == null ? "" : work; revealFrom = null; return this; }
        Entry user(String u) { userId = u == null ? "" : u; return this; }
        Entry spoilerFor(String work, Integer reveal) { spoilerWork = work == null ? "" : work; spoilerFrom = reveal; return this; }
        Entry evidence(String v) { evidenceId = v == null ? "" : v; return this; }
        Entry utility(double v) { utility = v; return this; }
        boolean active(long at) { return validFrom <= at && at < validTo; }
    }

    static final class Hit {
        final Entry entry;
        final double score;
        Hit(Entry e, double score) { this.entry = e; this.score = score; }
    }

    static final class SafeSpeech {
        final boolean leaked;
        final List<String> terms;
        final String safeText;
        SafeSpeech(boolean leaked, List<String> terms, String safeText) {
            this.leaked = leaked; this.terms = List.copyOf(terms); this.safeText = safeText;
        }
    }

    /** Checks whether an entry may be shown to user at progress (chapters watched) for work. */
    static boolean allowed(Entry e, String layer, String workId, String userId, int progress) {
        if (e == null || !layer.equals(e.layer)) return false;
        if (WORK.equals(layer)) {
            if (workId == null || workId.isBlank() || !workId.equals(e.workId)) return false;
            if (e.revealFrom == null) return false; // fail closed: unset reveal boundary hides work knowledge
            if (e.revealFrom > progress) return false;
            return true;
        }
        if (!e.spoilerWork.isBlank()) {
            if (e.spoilerFrom == null) return false;
            if (e.spoilerWork.equals(workId) && e.spoilerFrom > progress) return false;
        }
        if (PERSONAL.equals(layer)) return userId != null && !userId.isBlank() && userId.equals(e.userId);
        if (SHARED.equals(layer) && !e.userId.isBlank()) return userId != null && userId.equals(e.userId);
        return true;
    }

    static boolean allowed(Entry e, String layer, String workId, String userId, int progress, long at) {
        return e != null && e.active(at) && allowed(e, layer, workId, userId, progress);
    }

    /** On-demand retrieval: query tokens are required, results bounded; only allowed active entries score. */
    static List<Hit> retrieve(List<Entry> entries, String query, String layer, String workId, String userId,
                              int progress, long at, int limit) {
        List<String> q = tokens(query);
        if (entries == null || q.isEmpty()) return List.of();
        Set<String> qs = new LinkedHashSet<>(q);
        List<Hit> hits = new ArrayList<>();
        for (Entry e : entries) {
            if (!allowed(e, layer, workId, userId, progress, at)) continue;
            Set<String> et = new LinkedHashSet<>(tokens(e.subject + " " + e.relation + " " + e.object + " " + e.text));
            int overlap = 0;
            for (String t : qs) if (et.contains(t)) overlap++;
            String subj = low(e.subject);
            double bonus = !subj.isBlank() && low(query).contains(subj) ? 3.0 : 0.0;
            if (overlap == 0 && bonus == 0) continue;
            double score = overlap * .6 + bonus + e.confidence * .25 + e.utility * .15;
            hits.add(new Hit(e, Math.round(score * 10000.0) / 10000.0));
        }
        hits.sort((a, b) -> {
            int c = Double.compare(b.score, a.score); if (c != 0) return c;
            c = Double.compare(b.entry.confidence, a.entry.confidence); if (c != 0) return c;
            return a.entry.id.compareTo(b.entry.id);
        });
        return hits.subList(0, Math.min(limit, hits.size()));
    }

    /** Builds a bounded, provenance-labeled context from relevant safe entries only (never a KB dump). */
    static String promptContext(List<Entry> entries, String query, String workId, String userId, int progress,
                                long at, int maxLines) {
        List<Hit> hits = retrieve(entries, query, GENERAL, workId, userId, progress, at, 4);
        hits.addAll(retrieve(entries, query, DOMAIN, workId, userId, progress, at, 4));
        hits.addAll(retrieve(entries, query, WORK, workId, userId, progress, at, 4));
        hits.addAll(retrieve(entries, query, SHARED, workId, userId, progress, at, 4));
        hits.addAll(retrieve(entries, query, PERSONAL, workId, userId, progress, at, 4));
        hits.sort((a, b) -> Double.compare(b.score, a.score));
        if (hits.isEmpty()) return "";
        StringBuilder b = new StringBuilder("【関連する既存知識（出所・有効期間つき。推測は事実ではない）】");
        Set<String> seen = new LinkedHashSet<>();
        int lines = 0;
        for (Hit h : hits) {
            if (lines >= maxLines) break;
            if (!seen.add(h.entry.id)) continue;
            String label = WORK.equals(h.entry.layer) ? "作品既視聴" : PERSONAL.equals(h.entry.layer) ? "個人" : "一般";
            b.append("\n- [").append(label).append("/").append(h.entry.provenance).append("] ")
                    .append(clip(h.entry.subject, 32)).append(" ").append(clip(h.entry.relation, 20)).append(" ")
                    .append(clip(h.entry.object, 72));
            if (!h.entry.source.isBlank()) b.append("（出所: ").append(clip(h.entry.source, 36)).append("）");
            lines++;
        }
        return b.toString();
    }

    /** Blocks speech containing terms from entries that are currently hidden for this work/progress. */
    static SafeSpeech guardSpeech(String text, List<Entry> entries, String workId, int progress, long at) {
        if (text == null || text.isBlank() || entries == null) return new SafeSpeech(false, List.of(), text == null ? "" : text);
        String safe = text;
        List<String> leaked = new ArrayList<>();
        for (Entry e : entries) {
            if (WORK.equals(e.layer) && workId != null && workId.equals(e.workId) && !allowed(e, WORK, workId, "", progress, at)) {
                String term = e.object == null ? "" : e.object.strip();
                if (term.length() >= 2 && low(safe).contains(low(term))) {
                    leaked.add(term);
                    safe = replaceIgnoreCase(safe, term, "……");
                }
            }
        }
        return new SafeSpeech(!leaked.isEmpty(), leaked, safe);
    }

    static List<String> tokens(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        String low = s.toLowerCase(Locale.ROOT);
        StringBuilder ascii = new StringBuilder();
        List<String> cjk = new ArrayList<>();
        for (int i = 0; i < low.length(); i++) {
            char c = low.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_') ascii.append(c);
            else {
                flush(ascii, out);
                if (c >= 0x3040 && c <= 0x9fff) cjk.add(String.valueOf(c));
            }
        }
        flush(ascii, out);
        for (int i = 0; i < cjk.size(); i++) {
            out.add(cjk.get(i));
            if (i + 1 < cjk.size()) out.add(cjk.get(i) + cjk.get(i + 1));
        }
        return out;
    }
    private static void flush(StringBuilder ascii, List<String> out) {
        if (ascii.length() == 0) return;
        String w = ascii.toString();
        if (w.length() >= 2 && !STOP.contains(w)) out.add(w);
        ascii.setLength(0);
    }
    private static final Set<String> STOP = Set.of("the", "and", "for", "with", "that", "this", "was", "were", "are", "is", "of", "to", "in", "on", "at", "a", "an", "it", "he", "she", "they", "we", "you", "i");
    private static String low(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }
    private static String clip(String s, int max) { return s == null ? "" : s.length() <= max ? s : s.substring(0, max); }
    private static String replaceIgnoreCase(String text, String term, String rep) {
        if (term == null || term.isBlank()) return text;
        StringBuilder out = new StringBuilder(); String lowText = text.toLowerCase(Locale.ROOT), lowTerm = term.toLowerCase(Locale.ROOT);
        int from = 0;
        while (true) {
            int i = lowText.indexOf(lowTerm, from);
            if (i < 0) { out.append(text, from, text.length()); break; }
            out.append(text, from, i).append(rep); from = i + term.length();
        }
        return out.toString();
    }
}
