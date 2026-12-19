package dev.engawa.cognitive.memory;

import dev.engawa.episodic.BenchUtil;
import dev.engawa.episodic.Json;
import dev.engawa.episodic.PorterStemmer;
import dev.engawa.episodic.Stage2Text;
import dev.engawa.episodic.Tokens;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Fast in-memory LongMemEval retrieval diagnostic used to design Stage 3.
 * NOT the Stage 3 engine / final report harness: this is a research probe for tokenizer, ranking
 * and answerability feature engineering. It deliberately has no persistence, grounding, or final
 * report semantics. Final Stage 3 numbers come from Stage3LmeBenchmark on Stage3MemoryEngine.
 */
public final class LmeFastEval {
    static final DateTimeFormatter LME_DATE = DateTimeFormatter.ofPattern("yyyy/MM/dd (EEE) HH:mm", Locale.ENGLISH);
    static final String[] MONTHS = {"january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"};
    static final String[] WEEKDAYS = {"monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"};

    static final class Doc {
        int id;
        String sid;
        int ti;
        String role;
        String text;
        boolean hasAnswer;
        long at;
        Map<String, Integer> tf = new HashMap<>();
        int len;
        Map<String, Integer> tf2 = null;
        int len2;
        Set<String> content2 = null;
        Set<String> content = new HashSet<>();
        Set<String> salient = new HashSet<>();
        Set<String> salientNums = new HashSet<>();
        boolean hasNum;
        boolean hasDate;
        double sal;
    }

    static final class Args {
        Path data; Path out; String split = "all"; int limit = 0;
        String tokenizer = "p9"; String mode = "b0";
        double salWeight = 0.35, recWeight = 0.12, userBoost = 0.08, impWeight = 0.15, confWeight = 0.10;
        int maxPerSession = 0; boolean neighbor = false; boolean diversify = false;
        int neighborRadius = 1;
        boolean dateTokens = false; boolean phraseBoost = false; boolean answerTypeBoost = false;
        boolean rrf = false; double bm25NormWeight = 0.5; boolean sessionAggregate = false;
        double wP9 = 0.4, wS2 = 0.6; boolean featureSession = false; double sessionBoost = 0.15;
    }

    public static void main(String[] argv) throws Exception {
        Args a = new Args();
        for (int i = 0; i < argv.length; i++) {
            String k = argv[i];
            switch (k) {
                case "--data" -> a.data = Path.of(argv[++i]);
                case "--out" -> a.out = Path.of(argv[++i]);
                case "--split" -> a.split = argv[++i];
                case "--limit" -> a.limit = Integer.parseInt(argv[++i]);
                case "--tokenizer" -> a.tokenizer = argv[++i];
                case "--mode" -> a.mode = argv[++i];
                case "--sal-weight" -> a.salWeight = Double.parseDouble(argv[++i]);
                case "--rec-weight" -> a.recWeight = Double.parseDouble(argv[++i]);
                case "--user-boost" -> a.userBoost = Double.parseDouble(argv[++i]);
                case "--max-per-session" -> a.maxPerSession = Integer.parseInt(argv[++i]);
                case "--neighbor" -> a.neighbor = true;
                case "--neighbor-radius" -> a.neighborRadius = Integer.parseInt(argv[++i]);
                case "--diversify" -> a.diversify = true;
                case "--date-tokens" -> a.dateTokens = true;
                case "--phrase-boost" -> a.phraseBoost = true;
                case "--answer-type-boost" -> a.answerTypeBoost = true;
                case "--rrf" -> a.rrf = true;
                case "--bm25-norm-weight" -> a.bm25NormWeight = Double.parseDouble(argv[++i]);
                case "--session-aggregate" -> a.sessionAggregate = true;
                case "--w-p9" -> a.wP9 = Double.parseDouble(argv[++i]);
                case "--w-s2" -> a.wS2 = Double.parseDouble(argv[++i]);
                case "--feature-session" -> a.featureSession = true;
                case "--session-boost" -> { a.sessionAggregate = true; a.sessionBoost = Double.parseDouble(argv[++i]); }
                default -> throw new IllegalArgumentException("unknown arg " + k);
            }
        }
        if (a.data == null) throw new IllegalArgumentException("--data required");
        String tokName = a.tokenizer;
        long t0 = System.nanoTime();
        int total = 0, used = 0;
        List<Object> rows = new ArrayList<>();
        int s1 = 0, s10 = 0, ev = 0, all = 0, absN = 0, absHit = 0, ansN = 0, ansSession = 0, ansEv = 0, ansAll = 0;
        try (BufferedReader br = Files.newBufferedReader(a.data, StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                total++;
                Map<String, Object> row = Json.parseObject(line);
                String qid = Json.str(row, "question_id", "");
                if (!inSplit(qid, a.split)) continue;
                if (a.limit > 0 && used >= a.limit) break;
                used++;
                boolean isAbs = Json.bool(row, "abstention", qid.endsWith("_abs"));
                String q = Json.str(row, "question", "");
                String qtype = Json.str(row, "question_type", "");
                long now = parseDate(Json.str(row, "question_date", ""), 1672531200000L);
                Set<String> goldSids = new HashSet<>();
                for (Object o : Json.list(row, "answer_session_ids")) goldSids.add(String.valueOf(o));

                List<Doc> docs = new ArrayList<>();
                Map<String, List<Doc>> bySession = new LinkedHashMap<>();
                int id = 0;
                for (Object so : Json.list(row, "sessions")) {
                    Map<String, Object> sess = Json.map(so);
                    String sid = Json.str(sess, "session_id", "");
                    long sDate = parseDate(Json.str(sess, "date", ""), 1672531200000L);
                    List<Doc> sessDocs = new ArrayList<>();
                    for (Object to : Json.list(sess, "turns")) {
                        Map<String, Object> t = Json.map(to);
                        Doc d = new Doc();
                        d.id = id++;
                        d.sid = sid;
                        d.ti = sessDocs.size();
                        d.role = Json.str(t, "role", "user");
                        d.text = Json.str(t, "content", "").strip();
                        if (d.text.length() > 6000) d.text = d.text.substring(0, 6000);
                        d.hasAnswer = Json.bool(t, "has_answer", false);
                        d.at = sDate + d.ti * 1000L;
                        docs.add(d);
                        sessDocs.add(d);
                    }
                    bySession.put(sid, sessDocs);
                }
                QueryTerms qt = queryTerms(q, tokName, a.dateTokens, now);
                if (tokName.equals("hybrid")) {
                    qt.counts2 = new LinkedHashMap<>();
                    for (String t : tokenize(q, "s2")) qt.counts2.merge(t, 1, Integer::sum);
                    qt.ordered2 = new ArrayList<>();
                    for (String t : qt.counts2.keySet()) if (!isStop(t)) qt.ordered2.add(t);
                }
                for (Doc d : docs) tokenizeDoc(d, tokName, a.dateTokens, bySession.getOrDefault(d.sid, List.of()));
                List<Doc> ranked = rank(docs, qt, bySession, q, now, a);
                Set<String> hitSessions = new HashSet<>();
                boolean evHit = false;
                for (int r = 0; r < Math.min(10, ranked.size()); r++) {
                    Doc d = ranked.get(r);
                    if (goldSids.contains(d.sid)) {
                        hitSessions.add(d.sid);
                        if (d.hasAnswer) evHit = true;
                    }
                }
                boolean sess10 = false, sess1 = false;
                if (!ranked.isEmpty() && goldSids.contains(ranked.get(0).sid)) sess1 = true;
                for (String s : hitSessions) if (goldSids.contains(s)) { sess10 = true; break; }
                boolean all10 = sess10 && hitSessions.containsAll(goldSids);
                if (isAbs) { absN++; if (absHit > 0) {} } else {
                    ansN++;
                    if (sess10) ansSession++;
                    if (evHit) ansEv++;
                    if (all10) ansAll++;
                }
                if (sess10) s10++;
                if (sess1) s1++;
                if (evHit) ev++;
                if (all10) all++;

                // answerability features from top docs
                Map<String, Object> f = features(q, qt, docs, ranked, goldSids, now, bySession);
                Map<String, Object> pq = new LinkedHashMap<>();
                pq.put("qid", qid); pq.put("type", qtype); pq.put("abstention", isAbs);
                pq.put("session_hit@1", sess1); pq.put("session_hit@10", sess10); pq.put("evidence_turn@10", evHit);
                pq.put("all_sessions@10", all10); pq.put("features", f);
                pq.put("gold_sessions", new ArrayList<>(goldSids));
                List<String> topSids = new ArrayList<>();
                for (int r = 0; r < Math.min(10, ranked.size()); r++) topSids.add(ranked.get(r).sid + (ranked.get(r).hasAnswer ? "*" : ""));
                pq.put("top_sessions", topSids);
                rows.add(pq);
                if (used % 100 == 0) System.out.println("  processed " + used + " (" + Math.round((System.nanoTime() - t0) / 1e9) + "s)");
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("split", a.split); root.put("n", used); root.put("tokenizer", a.tokenizer); root.put("mode", a.mode);
        root.put("args", argsJson(a));
        root.put("session_hit@1", round((double) s1 / Math.max(1, used)));
        root.put("session_hit@10", round((double) s10 / Math.max(1, used)));
        root.put("evidence_turn_hit@10", round((double) ev / Math.max(1, used)));
        root.put("all_sessions@10", round((double) all / Math.max(1, used)));
        root.put("answerable_n", ansN);
        root.put("answerable_session_hit@10", round((double) ansSession / Math.max(1, ansN)));
        root.put("answerable_evidence_hit@10", round((double) ansEv / Math.max(1, ansN)));
        root.put("answerable_all_sessions@10", round((double) ansAll / Math.max(1, ansN)));
        root.put("abstention_n", absN);
        root.put("per_question", rows);
        root.put("wall_seconds", round((System.nanoTime() - t0) / 1e9));
        if (a.out != null) {
            if (a.out.getParent() != null) Files.createDirectories(a.out.getParent());
            Files.writeString(a.out, Json.stringify(root), StandardCharsets.UTF_8);
            System.out.println("wrote " + a.out);
        }
        System.out.println("n=" + used + " s@1=" + root.get("session_hit@1") + " s@10=" + root.get("session_hit@10")
                + " ev@10=" + root.get("evidence_turn_hit@10") + " all@10=" + root.get("all_sessions@10")
                + " wall=" + root.get("wall_seconds") + "s");
    }

    static boolean inSplit(String qid, String split) {
        if (split == null || split.equals("all")) return true;
        int h = Math.floorMod(qid.hashCode() * 0x9E3779B9, 100);
        boolean dev = h < 50;
        return split.equals("dev") ? dev : !dev;
    }

    static Map<String, Object> argsJson(Args a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tokenizer", a.tokenizer); m.put("mode", a.mode); m.put("salWeight", a.salWeight);
        m.put("recWeight", a.recWeight); m.put("userBoost", a.userBoost); m.put("maxPerSession", a.maxPerSession);
        m.put("neighbor", a.neighbor); m.put("neighborRadius", a.neighborRadius); m.put("diversify", a.diversify);
        m.put("dateTokens", a.dateTokens); m.put("phraseBoost", a.phraseBoost); m.put("answerTypeBoost", a.answerTypeBoost);
        m.put("rrf", a.rrf); m.put("sessionAggregate", a.sessionAggregate);
        m.put("wP9", a.wP9); m.put("wS2", a.wS2); m.put("sessionBoost", a.sessionBoost);
        return m;
    }

    static double round(double v) { return Math.round(v * 10000.0) / 10000.0; }

    static long parseDate(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try { return LocalDateTime.parse(raw.strip(), LME_DATE).toInstant(ZoneOffset.UTC).toEpochMilli(); }
        catch (Exception e) { return fallback; }
    }

    static final class QueryTerms {
        Map<String, Integer> counts = new LinkedHashMap<>();
        int distinct;
        List<String> ordered = new ArrayList<>();
        Map<String, Integer> counts2;
        List<String> ordered2 = new ArrayList<>();
        Set<String> content = new LinkedHashSet<>();
        Set<String> focus = new LinkedHashSet<>();
        Set<String> proper = new LinkedHashSet<>();
        Set<String> properPhrases = new LinkedHashSet<>();
        Set<String> numbers = new LinkedHashSet<>();
        String intent = "FACT";
    }

    static QueryTerms queryTerms(String q, String tok, boolean dateTokens, long now) {
        QueryTerms qt = new QueryTerms();
        String baseTok = tok.equals("hybrid") ? "p9" : tok;
        for (String t : tokenize(q, baseTok)) qt.counts.merge(t, 1, Integer::sum);
        qt.distinct = 0;
        for (String t : qt.counts.keySet()) if (!isStop(t)) { qt.distinct++; qt.ordered.add(t); }
        if (qt.distinct == 0) { qt.distinct = Math.max(1, qt.counts.size()); qt.ordered.addAll(qt.counts.keySet()); }
        for (String t : tokenizeContent(q, baseTok)) if (!isStop(t)) qt.content.add(t);
        for (String t : Tokens.lexicalPhase9(q)) {
            if (Tokens.isStopword(t)) continue;
            if (QA_STOP.contains(t)) continue;
            if (t.chars().allMatch(Character::isDigit)) continue;
            qt.focus.add(t);
        }
        String norm = Tokens.normalize(q);
        // proper phrases: consecutive capitalized words
        java.util.regex.Matcher pm = java.util.regex.Pattern.compile("\\b([A-Z][A-Za-z0-9'_-]+(?:\\s+[A-Z][A-Za-z0-9'_-]+)+)\\b").matcher(q);
        while (pm.find()) qt.properPhrases.add(pm.group(1).toLowerCase(Locale.ROOT));
        // crude proper noun detection: capitalized words not at start, all-caps acronyms, numbers
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[A-Za-z][A-Za-z0-9'_-]+").matcher(q);
        int idx = 0;
        while (m.find()) {
            String w = m.group();
            boolean first = m.start() == 0 || (m.start() > 0 && ".?!".indexOf(q.charAt(m.start() - 1)) >= 0);
            if (!first && Character.isUpperCase(w.charAt(0)) && w.length() >= 2) qt.proper.add(w.toLowerCase(Locale.ROOT));
            if (w.length() >= 2 && w.equals(w.toUpperCase(Locale.ROOT)) && !w.equals(w.toLowerCase(Locale.ROOT))) qt.proper.add(w.toLowerCase(Locale.ROOT));
            idx++;
        }
        for (String s : qt.content) if (s.chars().anyMatch(Character::isDigit)) qt.numbers.add(s);
        String nq = " " + norm + " ";
        if (nq.contains(" how many ") || nq.contains(" how much ") || nq.contains(" number of ") || nq.contains(" total ")) qt.intent = "NUMBER";
        else if (nq.contains(" when ") || nq.contains(" what date ") || nq.contains(" what year ") || nq.contains(" which day ")) qt.intent = "TIME";
        else if (nq.contains(" how long ") || nq.contains(" how many days ") || nq.contains(" how many weeks ")) qt.intent = "DURATION";
        return qt;
    }

    static final Set<String> QA_STOP = new HashSet<>(java.util.Arrays.asList(
            "what", "when", "where", "who", "whom", "whose", "which", "why", "how", "many", "much", "long", "often",
            "did", "do", "does", "have", "has", "had", "was", "were", "is", "are", "am", "be", "been", "being",
            "my", "me", "i", "you", "your", "we", "our", "they", "their", "he", "she", "it", "its", "the", "a", "an",
            "of", "in", "on", "at", "to", "for", "from", "with", "by", "about", "as", "and", "or", "but", "if", "so",
            "that", "this", "these", "those", "there", "here", "then", "than", "also", "just", "ever", "last", "first",
            "most", "more", "some", "any", "all", "total", "number", "times", "time", "many", "take", "took", "get", "got",
            "current", "currently", "recently", "started", "start", "gave", "give", "left", "add", "added", "old",
            "days", "day", "weeks", "week", "months", "month", "years", "year", "hours", "hour", "minutes", "minute"));

    static boolean isStop(String t) { return Tokens.isStopword(t); }

    static List<String> tokenize(String raw, String tok) {
        switch (tok) {
            case "p9": return Tokens.lexicalPhase9(raw);
            case "p9s": {
                List<String> out = new ArrayList<>();
                for (String t : Tokens.lexicalPhase9(raw)) if (!Tokens.isStopword(t)) out.add(t);
                return out;
            }
            case "stem": {
                List<String> out = new ArrayList<>();
                for (String t : Tokens.lexicalPhase9(raw)) {
                    if (Tokens.isStopword(t)) continue;
                    out.add(t);
                    if (Stage2Text.isLatinWord(t) && t.length() >= 3) {
                        String st = PorterStemmer.stem(t);
                        if (!st.equals(t)) out.add("st:" + st);
                    }
                }
                return out;
            }
            case "s2": {
                Stage2Text.Config c = Stage2Text.Config.full();
                return Stage2Text.lexical(raw, c);
            }
            case "s2base": {
                Stage2Text.Config c = Stage2Text.Config.full();
                c.stemming = false; c.morphology = false; c.jpNormalize = false; c.synonyms = false;
                return Stage2Text.lexical(raw, c);
            }
            case "s2syn": {
                Stage2Text.Config c = Stage2Text.Config.full();
                c.stemming = true; c.morphology = true; c.jpNormalize = true; c.synonyms = true;
                return Stage2Text.lexical(raw, c);
            }
            case "word": {
                List<String> out = new ArrayList<>();
                for (String t : Tokens.lexicalPhase9(raw)) {
                    if (Tokens.isStopword(t)) continue;
                    if (Stage2Text.isLatinWord(t) && t.length() >= 3) out.add("st:" + PorterStemmer.stem(t));
                    else out.add(t);
                }
                return out;
            }
            default: throw new IllegalArgumentException("tokenizer " + tok);
        }
    }

    static List<String> tokenizeContent(String raw, String tok) {
        List<String> out = new ArrayList<>();
        for (String t : tokenize(raw, tok)) if (!t.startsWith("st:")) out.add(t);
        return out;
    }

    static void tokenizeDoc(Doc d, String tok, boolean dateTokens, List<Doc> sessionDocs) {
        if (tok.equals("hybrid")) {
            d.tf2 = new HashMap<>();
            d.content2 = new HashSet<>();
            int[] l2 = {0};
            addTokens(d.tf2, d.content2, tokenize(d.text, "s2"), l2);
            d.len2 = l2[0];
            for (String t : tokenize(d.text, "p9")) {
                d.tf.merge(t, 1, Integer::sum);
                if (!Tokens.isStopword(t)) d.content.add(t);
                d.len++;
            }
        } else {
            for (String t : tokenize(d.text, tok)) {
                d.tf.merge(t, 1, Integer::sum);
                if (!Tokens.isStopword(t)) d.content.add(t);
                d.len++;
            }
        }
        if (dateTokens && d.at > 0) {
            java.time.ZonedDateTime z = java.time.Instant.ofEpochMilli(d.at).atZone(ZoneOffset.UTC);
            for (String t : new String[]{"date:month:" + MONTHS[z.getMonthValue() - 1], "date:weekday:" + WEEKDAYS[z.getDayOfWeek().getValue() - 1],
                    "date:year:" + z.getYear(), "date:ym:" + z.getYear() + "-" + z.getMonthValue()}) {
                d.tf.merge(t, 1, Integer::sum); d.content.add(t); d.len++;
            }
        }
        for (Map.Entry<String, Double> e : Tokens.salient(d.text, null).entrySet()) {
            d.salient.add(e.getKey());
            if (e.getKey().startsWith("num:")) d.salientNums.add(e.getValue() > 0 ? e.getKey() : e.getKey());
        }
        d.hasNum = d.salient.stream().anyMatch(s -> s.startsWith("num:"));
        d.hasDate = d.text.matches("(?s).*\\b(19|20)\\d{2}\\b.*") || d.content.contains("date:year");
    }

    static void addTokens(Map<String, Integer> tf, Set<String> content, List<String> toks, int[] len) {
        for (String t : toks) {
            tf.merge(t, 1, Integer::sum);
            if (!Tokens.isStopword(t)) content.add(t);
            len[0]++;
        }
    }

    static List<Doc> rank(List<Doc> docs, QueryTerms qt, Map<String, List<Doc>> bySession, String q, long now, Args a) {
        int N = docs.size();
        if (N == 0) return List.of();
        boolean hybrid = "hybrid".equals(a.tokenizer);
        // df only over docs
        Map<String, Integer> df = new HashMap<>();
        Map<String, Integer> df2 = new HashMap<>();
        long totalLen = 0, totalLen2 = 0;
        for (Doc d : docs) {
            totalLen += d.len;
            if (hybrid) totalLen2 += d.len2;
            for (String t : d.tf.keySet()) if (qt.counts.containsKey(t)) df.merge(t, 1, Integer::sum);
            if (hybrid) for (String t : d.tf2.keySet()) if (qt.counts2.containsKey(t)) df2.merge(t, 1, Integer::sum);
        }
        double avgdl = Math.max(1e-9, (double) totalLen / N);
        double avgdl2 = Math.max(1e-9, (double) totalLen2 / N);
        Map<String, Double> idf = new HashMap<>();
        for (String t : qt.counts.keySet()) {
            int dft = df.getOrDefault(t, 0);
            double id = Math.log(1.0 + (N - dft + 0.5) / (dft + 0.5));
            double cw = channelWeight(t);
            idf.put(t, id * cw);
        }
        Map<String, Double> idf2 = new HashMap<>();
        if (hybrid) {
            for (String t : qt.counts2.keySet()) {
                int dft = df2.getOrDefault(t, 0);
                idf2.put(t, Math.log(1.0 + (N - dft + 0.5) / (dft + 0.5)) * channelWeight(t));
            }
        }
        Set<String> qSalient = Tokens.salient(q, null).keySet();
        // raw bm25
        double[] raw = new double[N];
        double[] raw2 = hybrid ? new double[N] : null;
        double[] salScore = new double[N];
        double maxRaw = 0, maxRaw2 = 0;
        double k1 = 1.2, b = 0.75;
        for (Doc d : docs) {
            double s = 0;
            for (Map.Entry<String, Integer> qe : qt.counts.entrySet()) {
                Integer tf = d.tf.get(qe.getKey());
                if (tf == null) continue;
                double id = idf.getOrDefault(qe.getKey(), 0.0);
                double qw = 1.0 + Math.log(qe.getValue());
                s += id * qw * (tf * (k1 + 1)) / (tf + k1 * (1 - b + b * d.len / avgdl));
            }
            raw[d.id] = s;
            if (s > maxRaw) maxRaw = s;
            if (hybrid) {
                double s2 = 0;
                for (Map.Entry<String, Integer> qe : qt.counts2.entrySet()) {
                    Integer tf = d.tf2.get(qe.getKey());
                    if (tf == null) continue;
                    double id = idf2.getOrDefault(qe.getKey(), 0.0);
                    double qw = 1.0 + Math.log(qe.getValue());
                    s2 += id * qw * (tf * (k1 + 1)) / (tf + k1 * (1 - b + b * d.len2 / avgdl2));
                }
                raw2[d.id] = s2;
                if (s2 > maxRaw2) maxRaw2 = s2;
            }
            double salRaw = 0;
            if (!qSalient.isEmpty()) for (String k : qSalient) if (d.salient.contains(k)) salRaw += 2.0;
            salScore[d.id] = Math.min(1.0, salRaw / 4.0);
        }
        // ranks for RRF hybrid
        int[] rankP9 = null, rankS2 = null;
        if (hybrid && a.rrf) {
            rankP9 = ranks(raw);
            rankS2 = ranks(raw2);
        }
        // session aggregation (max + small neighbor/session score)
        Map<String, Double> sessMax = new HashMap<>();
        if (a.sessionAggregate || a.featureSession) {
            for (Doc d : docs) {
                double sv = raw[d.id];
                if (hybrid) sv = (sv / Math.max(1e-9, maxRaw)) * 0.4 + (raw2[d.id] / Math.max(1e-9, maxRaw2)) * 0.6;
                sessMax.merge(d.sid, sv, Math::max);
            }
        }
        // answer type
        boolean wantsNum = qt.intent.equals("NUMBER") || qt.intent.equals("DURATION");
        boolean wantsTime = qt.intent.equals("TIME");
        int qTerms = Math.max(1, qt.ordered.size());
        List<Object[]> scored = new ArrayList<>(N);
        for (Doc d : docs) {
            double sig = sigmoid(raw[d.id], Math.max(1, qTerms / 2));
            double lex = a.bm25NormWeight * sig + (1 - a.bm25NormWeight) * (maxRaw > 0 ? raw[d.id] / maxRaw : 0);
            if (hybrid) {
                double sig2 = sigmoid(raw2[d.id], Math.max(1, (qt.ordered2.isEmpty() ? qTerms : qt.ordered2.size()) / 2));
                double lex2 = 0.5 * sig2 + 0.5 * (maxRaw2 > 0 ? raw2[d.id] / maxRaw2 : 0);
                if (a.rrf) {
                    double rr = a.wP9 / (60.0 + rankP9[d.id]) + a.wS2 / (60.0 + rankS2[d.id]);
                    double rrMax = (a.wP9 + a.wS2) / 61.0;
                    lex = 0.5 * lex + 0.5 * (rr / Math.max(1e-9, rrMax));
                } else {
                    lex = a.wP9 * lex + a.wS2 * lex2;
                }
                if (d.tf2 == null) lex = 0;
            }
            double score = lex + a.salWeight * salScore[d.id] + a.impWeight * 0.6 + a.confWeight * 1.0;
            if ("user".equals(d.role)) score += a.userBoost;
            if (a.recWeight > 0) score += a.recWeight * Math.pow(0.5, Math.max(0, now - d.at) / (30.0 * 86400000.0));
            if (a.phraseBoost && !qt.ordered.isEmpty()) {
                String nt = " " + Tokens.normalize(d.text) + " ";
                int hits = 0;
                for (int i = 0; i + 1 < qt.ordered.size(); i++) {
                    String p = qt.ordered.get(i) + " " + qt.ordered.get(i + 1);
                    if (nt.contains(p)) hits++;
                }
                if (hits > 0) score += 0.12 * hits / Math.max(1, qt.ordered.size() - 1);
            }
            if (a.answerTypeBoost) {
                if (wantsNum && d.hasNum) score += 0.06;
                if (wantsTime && d.hasDate) score += 0.06;
            }
            if (a.sessionAggregate || a.featureSession) score += a.sessionBoost * Math.min(1.0, sessMax.getOrDefault(d.sid, 0.0) / (hybrid ? 1.0 : Math.max(1e-9, maxRaw)));
            if (lex == 0 && salScore[d.id] <= 0) continue;
            scored.add(new Object[]{d, score});
        }
        scored.sort((x, y) -> {
            int c = Double.compare((Double) y[1], (Double) x[1]);
            if (c != 0) return c;
            int c2 = Long.compare(((Doc) y[0]).at, ((Doc) x[0]).at);
            return c2 != 0 ? c2 : Integer.compare(((Doc) x[0]).id, ((Doc) y[0]).id);
        });
        List<Doc> out = new ArrayList<>();
        Map<String, Integer> perSess = new HashMap<>();
        for (Object[] o : scored) {
            Doc d = (Doc) o[0];
            if (a.maxPerSession > 0 && perSess.getOrDefault(d.sid, 0) >= a.maxPerSession) continue;
            out.add(d);
            perSess.merge(d.sid, 1, Integer::sum);
            if (out.size() >= 10 && !a.neighbor) break;
            if (out.size() >= 10) break;
        }
        return out;
    }

    static int[] ranks(double[] raw) {
        int n = raw.length;
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (x, y) -> {
            int c = Double.compare(raw[y], raw[x]);
            return c != 0 ? c : Integer.compare(x, y);
        });
        int[] rank = new int[n];
        for (int r = 0; r < n; r++) rank[idx[r]] = r + 1;
        return rank;
    }

    static double channelWeight(String t) {
        if (t.startsWith("syn:")) return 1.15;
        if (t.startsWith("st:")) return 0.85;
        if (t.startsWith("m:")) return 0.75;
        if (t.startsWith("jn:")) return 0.55;
        if (t.startsWith("s:")) return 0.25;
        return 1.0;
    }

    static double sigmoid(double raw, int queryTerms) {
        double mid, slope;
        if (queryTerms <= 3) { mid = 5; slope = .7; }
        else if (queryTerms <= 6) { mid = 7; slope = .6; }
        else if (queryTerms <= 9) { mid = 9; slope = .5; }
        else if (queryTerms <= 15) { mid = 10; slope = .5; }
        else { mid = 12; slope = .5; }
        return 1 / (1 + Math.exp(-slope * (raw - mid)));
    }

    static Map<String, Object> features(String q, QueryTerms qt, List<Doc> docs, List<Doc> ranked, Set<String> goldSids, long now, Map<String, List<Doc>> bySession) {
        Map<String, Object> f = new LinkedHashMap<>();
        int n = docs.size();
        f.put("n_docs", n); f.put("q_terms", qt.ordered.size()); f.put("q_content", qt.content.size());
        f.put("q_proper", new ArrayList<>(qt.proper)); f.put("q_numbers", new ArrayList<>(qt.numbers));
        f.put("q_intent", qt.intent);
        List<Doc> top = ranked.subList(0, Math.min(10, ranked.size()));
        // coverage of query content tokens in top-k union
        for (int k : new int[]{1, 3, 5, 10}) {
            Set<String> union = new HashSet<>();
            int cnt = Math.min(k, top.size());
            for (int i = 0; i < cnt; i++) union.addAll(top.get(i).content);
            int matched = 0;
            for (String t : qt.content) if (union.contains(t)) matched++;
            f.put("cov_" + k, qt.content.isEmpty() ? 0.0 : (double) matched / qt.content.size());
            f.put("matched_" + k, matched);
        }
        // idf-weighted coverage using pool df
        Map<String, Integer> df = new HashMap<>();
        for (Doc d : docs) for (String t : qt.content) if (d.content.contains(t)) df.merge(t, 1, Integer::sum);
        double totalW = 0, matchedW1 = 0, matchedW5 = 0, matchedW10 = 0;
        for (String t : qt.content) {
            double w = Math.log(1.0 + (n - df.getOrDefault(t, 0) + 0.5) / (df.getOrDefault(t, 0) + 0.5));
            totalW += w;
            if (!top.isEmpty() && top.get(0).content.contains(t)) matchedW1 += w;
            for (int i = 0; i < Math.min(5, top.size()); i++) if (top.get(i).content.contains(t)) { matchedW5 += w; break; }
            for (int i = 0; i < Math.min(10, top.size()); i++) if (top.get(i).content.contains(t)) { matchedW10 += w; break; }
        }
        f.put("wcov_1", totalW > 0 ? matchedW1 / totalW : 0.0);
        f.put("wcov_5", totalW > 0 ? matchedW5 / totalW : 0.0);
        f.put("wcov_10", totalW > 0 ? matchedW10 / totalW : 0.0);
        // hard anchors: proper nouns / numbers present in top-10 union or top-1
        Set<String> top1c = top.isEmpty() ? Set.of() : top.get(0).content;
        Set<String> top10c = new HashSet<>();
        for (Doc d : top) top10c.addAll(d.content);
        String top1norm = top.isEmpty() ? "" : Tokens.normalize(top.get(0).text);
        String top10norm = "";
        for (Doc d : top) top10norm += " " + Tokens.normalize(d.text);
        int missingProper = 0, missingNum = 0;
        for (String p : qt.proper) if (!top1norm.contains(p)) missingProper++;
        for (String num : qt.numbers) if (!top10norm.contains(num)) missingNum++;
        f.put("missing_proper_top1", missingProper);
        f.put("missing_num_top10", missingNum);
        // lexical best raw-ish: count of content tokens in top1 and best doc
        int bestMatched = 0;
        for (Doc d : top) { int m = 0; for (String t : qt.content) if (d.content.contains(t)) m++; bestMatched = Math.max(bestMatched, m); }
        f.put("best_content_matched", bestMatched);
        f.put("top_roles_user", top.isEmpty() ? 0 : ("user".equals(top.get(0).role) ? 1 : 0));
        f.put("has_top", top.isEmpty() ? 0 : 1);
        // numbers/dates in top1
        f.put("top1_has_num", !top.isEmpty() && top.get(0).hasNum ? 1 : 0);
        f.put("top1_has_date", !top.isEmpty() && top.get(0).hasDate ? 1 : 0);
        // non-answer probability sort: various content ratios
        f.put("matched_ratio_top1", !top.isEmpty() && !qt.content.isEmpty()
                ? (double) countOverlap(qt.content, top.get(0).content) / qt.content.size() : 0.0);
        // richer answerability features
        double maxWcov = 0;
        for (Doc d : top) {
            double mw = 0;
            for (String t : qt.content) {
                if (!d.content.contains(t)) continue;
                double w = Math.log(1.0 + (n - df.getOrDefault(t, 0) + 0.5) / (df.getOrDefault(t, 0) + 0.5));
                mw += w;
            }
            if (totalW > 0 && mw / totalW > maxWcov) maxWcov = mw / totalW;
        }
        f.put("max_wcov", maxWcov);
        int oovCount = 0; double oovIdf = 0;
        for (String t : qt.content) {
            int dft = df.getOrDefault(t, 0);
            if (dft == 0) {
                oovCount++;
                oovIdf += Math.log(1.0 + (n + 0.5) / 0.5);
            }
        }
        f.put("oov_count", oovCount);
        f.put("oov_frac", qt.content.isEmpty() ? 0.0 : (double) oovCount / qt.content.size());
        f.put("oov_idf_frac", totalW > 0 ? oovIdf / totalW : 0.0);
        // missing terms in top1 weighted by idf, and missing terms in top10 union
        double missW1 = 0, missW10 = 0; List<String> missing1 = new ArrayList<>();
        for (String t : qt.content) {
            double w = Math.log(1.0 + (n - df.getOrDefault(t, 0) + 0.5) / (df.getOrDefault(t, 0) + 0.5));
            if (!top1c.contains(t)) { missW1 += w; missing1.add(t); }
            if (!top10c.contains(t)) missW10 += w;
        }
        f.put("miss_wcov_1", totalW > 0 ? 1.0 - missW1 / totalW : 0.0);
        f.put("miss_wcov_10", totalW > 0 ? 1.0 - missW10 / totalW : 0.0);
        f.put("missing_terms_top1", missing1);
        f.put("missing_terms_top10", new ArrayList<>(missingTerms(qt.content, top10c)));
        // answer type evidence in top 1..3
        int numTop3 = 0, dateTop3 = 0;
        for (int i = 0; i < Math.min(3, top.size()); i++) {
            if (top.get(i).hasNum) numTop3++;
            if (top.get(i).hasDate) dateTop3++;
        }
        f.put("num_top3", numTop3); f.put("date_top3", dateTop3);
        // question tokens repeated / generic
        f.put("q_has_how_many", Tokens.normalize(q).matches("(?s).*\\bhow (many|much|long)\\b.*") ? 1 : 0);
        f.put("q_has_when", Tokens.normalize(q).matches("(?s).*\\bwhen\\b.*") ? 1 : 0);
        f.put("q_has_where", Tokens.normalize(q).matches("(?s).*\\bwhere\\b.*") ? 1 : 0);
        f.put("q_has_who", Tokens.normalize(q).matches("(?s).*\\bwho\\b.*") ? 1 : 0);
        f.put("q_has_what", Tokens.normalize(q).matches("(?s).*\\bwhat\\b.*") ? 1 : 0);
        // session diversity count among top 10
        Set<String> sids = new HashSet<>();
        for (Doc d : top) sids.add(d.sid);
        f.put("distinct_sessions_top10", sids.size());

        // refined focus-term features (question words / generic verbs removed)
        Map<String, Integer> dfocus = new HashMap<>();
        for (Doc d : docs) for (String t : qt.focus) if (d.content.contains(t)) dfocus.merge(t, 1, Integer::sum);
        double fwTotal = 0, fwMiss1 = 0, fwMiss10 = 0;
        List<String> missF1 = new ArrayList<>(), missF10 = new ArrayList<>(), missRare1 = new ArrayList<>(), missRare10 = new ArrayList<>();
        int focusMatched1 = 0;
        for (String t : qt.focus) {
            int dft = dfocus.getOrDefault(t, 0);
            double w = Math.log(1.0 + (n - dft + 0.5) / (dft + 0.5));
            fwTotal += w;
            boolean in1 = top1c.contains(t);
            boolean in10 = top10c.contains(t);
            if (in1) focusMatched1++; else { missF1.add(t); fwMiss1 += w; }
            if (!in10) { missF10.add(t); fwMiss10 += w; }
            boolean rare = dft <= Math.max(2, (int) (n * 0.08)) || Character.isUpperCase(t.charAt(0));
            if (!in1 && rare) missRare1.add(t);
            if (!in10 && rare) missRare10.add(t);
        }
        f.put("focus_n", qt.focus.size());
        f.put("focus_cov_w_top1", fwTotal > 0 ? 1.0 - fwMiss1 / fwTotal : 0.0);
        f.put("focus_cov_w_top10", fwTotal > 0 ? 1.0 - fwMiss10 / fwTotal : 0.0);
        f.put("focus_matched_top1", focusMatched1);
        f.put("missing_focus_top1", missF1);
        f.put("missing_focus_top10", missF10);
        f.put("missing_rare_top1", missRare1);
        f.put("missing_rare_top10", missRare10);
        f.put("missing_rare_n1", missRare1.size());
        f.put("missing_rare_n10", missRare10.size());
        // proper phrase anchor presence
        String t10norm = "";
        for (Doc d : top) t10norm += " " + Tokens.normalize(d.text);
        int phrMissing1 = 0, phrMissing10 = 0;
        for (String ph : qt.properPhrases) {
            if (!top1norm.contains(ph)) phrMissing1++;
            if (!t10norm.contains(ph)) phrMissing10++;
        }
        f.put("phrase_missing_top1", phrMissing1);
        f.put("phrase_missing_top10", phrMissing10);
        // sentence-level coverage + answer-type binding
        String intent = qt.intent;
        double bestSentTop1 = 0, bestSentTop5 = 0, bestSentAnsTop1 = 0, bestSentAnsTop5 = 0;
        int bestSentHitsTop1 = 0, bestSentHitsTop5 = 0, ansSentTop1 = 0, ansSentTop5 = 0;
        for (int di = 0; di < Math.min(5, top.size()); di++) {
            for (String sent : splitSentences(top.get(di).text)) {
                Set<String> stoks = new HashSet<>(tokenize(sent, "s2"));
                double cov = 0; int hits = 0;
                for (String t : qt.focus) {
                    if (!stoks.contains(t)) continue;
                    hits++;
                    int dft = dfocus.getOrDefault(t, 0);
                    cov += Math.log(1.0 + (n - dft + 0.5) / (dft + 0.5));
                }
                double covN = fwTotal > 0 ? cov / fwTotal : 0.0;
                boolean at = answerTypePresent(sent, intent);
                if (di == 0) { bestSentTop1 = Math.max(bestSentTop1, covN); bestSentHitsTop1 = Math.max(bestSentHitsTop1, hits); }
                bestSentTop5 = Math.max(bestSentTop5, covN); bestSentHitsTop5 = Math.max(bestSentHitsTop5, hits);
                if (at) {
                    if (di == 0) { bestSentAnsTop1 = Math.max(bestSentAnsTop1, covN); if (covN >= 0.5) ansSentTop1++; }
                    bestSentAnsTop5 = Math.max(bestSentAnsTop5, covN); if (covN >= 0.5) ansSentTop5++;
                }
            }
        }
        f.put("best_sent_cov_top1", bestSentTop1);
        f.put("best_sent_cov_top5", bestSentTop5);
        f.put("best_sent_ans_cov_top1", bestSentAnsTop1);
        f.put("best_sent_ans_cov_top5", bestSentAnsTop5);
        f.put("best_sent_hits_top1", bestSentHitsTop1);
        f.put("best_sent_hits_top5", bestSentHitsTop5);
        f.put("ans_sent_top1", ansSentTop1);
        f.put("ans_sent_top5", ansSentTop5);
        f.put("needs_answer_type", (intent.equals("NUMBER") || intent.equals("DURATION") || intent.equals("TIME")) ? 1 : 0);
        f.put("focus", new ArrayList<>(qt.focus));
        return f;
    }

    static List<String> splitSentences(String text) {
        if (text == null || text.isBlank()) return List.of();
        String[] parts = text.split("(?<=[.!?。！？\\n])\\s+|\\n+");
        List<String> out = new ArrayList<>();
        for (String p : parts) { String s = p.strip(); if (!s.isEmpty()) out.add(s); }
        if (out.isEmpty()) out.add(text.strip());
        return out;
    }

    static boolean answerTypePresent(String s, String intent) {
        String n = Tokens.normalize(s);
        if (intent.equals("NUMBER") || intent.equals("DURATION")) {
            if (n.matches("(?s).*\\d.*")) return true;
            for (String w : new String[]{" one ", " two ", " three ", " four ", " five ", " six ", " seven ", " eight ", " nine ", " ten ",
                    " eleven ", " twelve ", " twenty ", " thirty ", " hundred ", " thousand ", " dozen ", " once ", " twice ", " half ",
                    " couple ", " several ", " few "}) if ((" " + n + " ").contains(w)) return true;
            return false;
        }
        if (intent.equals("TIME")) {
            if (n.matches("(?s).*\\b(19|20)\\d{2}\\b.*")) return true;
            for (String w : new String[]{" january ", " february ", " march ", " april ", " may ", " june ", " july ", " august ",
                    " september ", " october ", " november ", " december ", " monday ", " tuesday ", " wednesday ", " thursday ",
                    " friday ", " saturday ", " sunday ", " yesterday ", " today ", " tomorrow ", " ago ", " last week ",
                    " last month ", " last year ", " next week ", " next month ", " next year "}) if ((" " + n + " ").contains(w)) return true;
            return false;
        }
        return true;
    }

    static List<String> missingTerms(Set<String> content, Set<String> top10c) {
        List<String> out = new ArrayList<>();
        for (String t : content) if (!top10c.contains(t)) out.add(t);
        return out;
    }

    static int countOverlap(Set<String> a, Set<String> b) {
        int c = 0;
        for (String s : a) if (b.contains(s)) c++;
        return c;
    }
}
