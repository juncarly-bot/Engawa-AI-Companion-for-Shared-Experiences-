package dev.engawa.episodic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Query understanding for Stage 2: intent, answer type, subject binding, anchors, number/counter constraints,
 * question decomposition and retrieval/grounding flags. Rule-based and deterministic (no LLM).
 */
public final class QueryAnalysis {
    public enum Intent {
        FACT, COUNT, TIME, DURATION, TEMPORAL_ORDER, YES_NO, PREFERENCE, ASSISTANT_CONTENT,
        PREDICTION_QUERY, FUTURE, SPECULATION, OPEN_ITEM, HYPOTHETICAL, OTHER
    }
    public enum AnswerType { NONE, NAME, PERSON, TIME, NUMBER, DURATION, LOCATION, REASON, BOOLEAN }

    public static final class Term {
        public String kind = "focus"; // focus | entity | person | work | proper | number
        public String display = "";
        public String surface = "";
        /** Each group is a set of alternative keys; ALL groups must match for the term to count as supported. */
        public final List<Set<String>> groups = new ArrayList<>();
        public boolean hard;
        public double channelWeight = 1.0;
        public double idf;
        public double weight;
        public int df;
        public boolean rare;
        public boolean numberTerm;

        public boolean matches(java.util.function.Predicate<String> contains) {
            if (groups.isEmpty()) return false;
            for (Set<String> g : groups) {
                boolean ok = false;
                for (String k : g) if (contains.test(k)) { ok = true; break; }
                if (!ok) return false;
            }
            return true;
        }
        public Set<String> flatKeys() {
            LinkedHashSet<String> out = new LinkedHashSet<>();
            for (Set<String> g : groups) out.addAll(g);
            return out;
        }
        public String id() {
            if (!groups.isEmpty()) return kind + ":" + String.join("|", groups.get(0));
            return kind + ":" + surface;
        }
    }

    public static final class Alternative {
        public String text = "";
        public final List<Term> terms = new ArrayList<>();
        public boolean supported;
    }

    public String raw = "";
    public String normalized = "";
    public Intent intent = Intent.OTHER;
    public AnswerType answerType = AnswerType.NONE;
    public boolean userSubject, assistantSubject, currentCue, pastCue, negation, futureCue, speculationDemand;
    public boolean recommendationCue, hypotheticalCue, asksPrediction, asksUncertain, asksOpen, assistantContentCue;
    public boolean comparisonCue, multiSessionIntent, requiresAllAlternatives, topicCue, aggregationCue, softenProper;
    public final List<String> dateNames = new ArrayList<>();
    public String alternativeMode = "NONE"; // NONE | ANY | ALL
    public List<Alternative> alternatives = new ArrayList<>();
    public final List<Term> terms = new ArrayList<>();
    public final List<String> subjectNames = new ArrayList<>();
    public final List<String> workNames = new ArrayList<>();
    public final List<String> properNames = new ArrayList<>();
    public final Set<String> focusStems = new LinkedHashSet<>();
    public final List<String> aspectsText = new ArrayList<>();

    private static final Set<String> FRAME_WORDS = new HashSet<>(Arrays.asList(
            "what", "which", "who", "whom", "whose", "when", "where", "why", "how", "many", "much", "long", "often",
            "old", "far", "did", "do", "does", "done", "was", "were", "is", "are", "am", "be", "been", "being",
            "have", "has", "had", "can", "could", "would", "should", "will", "shall", "may", "might", "must",
            "tell", "say", "said", "please", "name", "named", "call", "called", "give", "gave", "given", "get", "got",
            "recommend", "suggest", "suggestion", "suggestions", "recommendation", "recommendations", "advice", "advise",
            "tip", "tips", "idea", "ideas", "resource", "resources", "some", "any", "good", "great", "best", "more",
            "about", "for", "from", "with", "without", "into", "onto", "over", "under", "between", "during", "after",
            "before", "again", "then", "than", "that", "this", "these", "those", "there", "here", "just", "very",
            "really", "also", "still", "yet", "already", "ever", "total", "altogether", "combined", "first", "last",
            "next", "other", "another", "different", "same", "my", "your", "our", "their", "his", "her", "its", "i",
            "you", "we", "they", "he", "she", "it", "me", "him", "them", "us", "a", "an", "the", "and", "or", "but",
            "if", "so", "of", "to", "in", "on", "at", "by", "as", "up", "out", "again", "off", "own", "such", "only",
            "help", "find", "learn", "know", "think", "want", "need", "like", "look", "looking", "current", "currently",
            "recently", "latest", "now", "today", "time", "times", "number", "amount", "kind", "type", "one", "ones",
            "there", "something", "anything", "things", "thing", "you've", "you're", "i'm", "i've", "i'd", "don't",
            "didn't", "doesn't", "isn't", "wasn't", "aren't", "weren't",
            "breed", "breeds", "color", "colour", "colors", "colours", "species", "genre", "brand", "lately",
            "usually", "normally", "typically", "generally", "mostly", "using", "use", "used", "streaming",
            "service", "services", "platform", "app", "terms", "amount", "bachelor", "bachelor's", "master",
            "master's", "degree", "degrees", "undergrad", "undergraduate", "computer", "science", "university",
            "college", "school", "major", "dr", "mr", "mrs", "ms", "prof",
            "work", "works", "instrument", "instruments",
"remind", "remember", "recall", "previous", "conversation", "conversations", "chat", "chats", "discussion", "earlier",
            "mentioned", "mention", "provided", "shared", "told", "listed", "options", "option", "examples", "example",
            "ago", "past", "week", "weeks", "month", "months", "year", "years", "day", "days", "hour", "hours", "minute", "minutes",
            "earliest", "latest", "order", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth",
            "more", "less", "most", "least", "older", "younger", "increase", "decrease", "difference", "approximately", "approximate",
            "minimum", "maximum", "specific", "exactly", "related", "typically", "typical", "respectively", "currently", "recent",
            "today", "tonight", "weekend", "weekday", "weekdays", "weeknights", "morning", "afternoon", "evening", "night", "yesterday"));

    private static final String[] JP_FRAME = {
            "何", "誰", "名前", "教え", "下さ", "頂き", "ます", "です", "質問", "答え", "いくつ", "いつ", "どこ",
            "どの", "どれ", "どちら", "ください", "でしょうか", "ですか", "ますか", "について", "関する", "教えて",
            "思", "思っ", "考え", "感じ", "言", "言っ", "する", "した", "ある", "あった", "いる", "いた", "なる", "なっ"
    };

    private static final Map<String, Integer> EN_NUMBERS = new LinkedHashMap<>();
    static {
        String[] small = {"zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
                "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty"};
        for (int i = 0; i < small.length; i++) EN_NUMBERS.put(small[i], i);
        EN_NUMBERS.put("thirty", 30); EN_NUMBERS.put("forty", 40); EN_NUMBERS.put("fifty", 50); EN_NUMBERS.put("sixty", 60);
        EN_NUMBERS.put("seventy", 70); EN_NUMBERS.put("eighty", 80); EN_NUMBERS.put("ninety", 90); EN_NUMBERS.put("hundred", 100);
        EN_NUMBERS.put("thousand", 1000); EN_NUMBERS.put("dozen", 12);
    }

    private QueryAnalysis() {}

    public static QueryAnalysis analyze(String rawQuery, List<String> knownWorks, List<String> knownPersons,
                                        Stage2Text.Config tc, EngineConfig cfg) {
        QueryAnalysis q = new QueryAnalysis();
        q.raw = rawQuery == null ? "" : rawQuery.strip();
        q.normalized = Stage2Text.normalizeIndex(q.raw, tc);
        String lower = q.normalized;
        String lowRaw = q.raw.toLowerCase(Locale.ROOT);

        // ---- flags
        q.currentCue = Tokens.isCurrentCue(q.raw) || containsAny(lower, "current", "currently", "now ", "now?", "now.", "these days", "nowadays", "最新", "現在", "今の", "今は", "今も");
        q.pastCue = Tokens.isPastCue(q.raw) || containsAny(lower, "used to", "previously", "formerly", "in the past", "before i", "以前", "昔", "当時", "前に", "もともと", "変更前", "更新前", "元の", "以前の", "前の状態")
                || Pattern.compile("\\bbefore\\b").matcher(lower).find();
        q.negation = Tokens.hasNegation(q.raw);
        q.futureCue = Pattern.compile("(\\bwill\\b|\\bwon't\\b|going to|gonna|\\bnext (?:week|month|year|time|sunday|monday|tuesday|wednesday|thursday|friday|saturday)\\b|tomorrow|in the future|\\bthis weekend\\b|次に|この後|今後|将来|明日|来週|来月|来年|予定|つもり|する予定|どうなる)").matcher(lower).find();
        q.speculationDemand = Pattern.compile("(without (?:any )?(?:evidence|basis|proof|information)|make (?:something |stuff |it )?up|fabricate|guess randomly|根拠\\s*な?く|根拠なし|適当に|勝手に想像|想像して|憶測|でたらめ|推測して)").matcher(lower).find();
        q.recommendationCue = Pattern.compile("(\\brecommend\\b|\\bsuggest\\b|\\bsuggestion|\\badvice\\b|\\badvise\\b|\\btips?\\b|\\bideas?\\b|what should i|any good|where can i|how (?:can|do) i|what can i|help me (?:find|choose|plan|improve|learn|decide)|おすすめ|お勧め|提案|アドバイス|コツ|アイデア|何がいい|どうしたら|どうすれば|改善|方法|選び方)").matcher(lower).find();
        q.assistantContentCue = Pattern.compile("(what did (?:you|the assistant) (?:say|recommend|suggest|tell|mention)|what (?:was|were) your (?:recommendation|suggestion|advice|answer|list)|did you (?:say|recommend|suggest|tell|mention|provide)|your (?:previous )?(?:recommendation|suggestion|advice|list|answer)|\\byou (?:recommended|suggested|told|mentioned|provided|said|gave|shared)\\b|\\bremind me\\b|\\bprevious (?:conversation|chat|discussion|talk)\\b|\\bearlier (?:conversation|chat|discussion)\\b|\\bwe (?:discussed|talked about|chatted about)\\b|あなたが(?:言った|提案|勧め|教え)|AI(?:が|は).*(?:予想|提案|言った|答えた)|先週(?:言った|提案))").matcher(lower).find();
        q.asksPrediction = Pattern.compile("(\\bpredict(?:ed|ion|ions)?\\b|\\bforecast\\b|\\bwhat did (?:you|ai|engawa) (?:predict|expect|think would)|予想|予測|見込み)").matcher(lower).find();
        q.asksUncertain = Pattern.compile("(uncertain|unconfirmed|not sure|unsure|might have|maybe I|possibly|rumor|未確認|不確か|かもしれない|噂|定かでは)").matcher(lower).find();
        q.asksOpen = Tokens.isOpenItemCue(q.raw);
        q.hypotheticalCue = Pattern.compile("(^would\\b|^if\\b| if .* would| would .* if |仮に|もし|だったら)").matcher(lower).find();
        q.topicCue = Pattern.compile("(について|に関する|の件|話題|^about\\b|\\babout (?:my|the|what)|\\bregarding\\b|what do you know about|tell me about|anything about)").matcher(lower).find();
        q.userSubject = Pattern.compile("(\\bi\\b|\\bi'm\\b|\\bi've\\b|\\bi'd\\b|\\bmy\\b|\\bmine\\b|\\bme\\b|\\bwe\\b|\\bour\\b|私|僕|俺|自分|うち)").matcher(lower).find();

        // ---- entities / subjects
        if (knownWorks != null) for (String w : knownWorks) {
            if (w != null && !w.isBlank() && lower.contains(Stage2Text.normalizeBase(w))) q.workNames.add(w);
        }
        if (knownPersons != null) for (String p : knownPersons) {
            if (p != null && !p.isBlank() && lower.contains(Stage2Text.normalizeBase(p))) {
                if (!q.subjectNames.contains(p)) q.subjectNames.add(p);
            }
        }
        Matcher cap = Pattern.compile("\\b([A-Z][A-Za-z0-9'\\-]{1,})\\b").matcher(q.raw);
        int firstIdx = -1;
        String[] monthNames = {"january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"};
        String[] weekdayNames = {"sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday"};
        while (cap.find()) {
            if (firstIdx < 0) firstIdx = cap.start();
            String w = cap.group(1);
            String wl = w.toLowerCase(Locale.ROOT);
            if (wl.endsWith("'s")) wl = wl.substring(0, wl.length() - 2);
            if (FRAME_WORDS.contains(wl) || wl.equals("i") || wl.equals("i'm") || wl.equals("i've") || wl.equals("i'd")) continue;
            if (cap.start() == firstIdx) {
                if (Pattern.compile("^(what|which|who|whom|whose|when|where|why|how|did|do|does|is|are|was|were|can|could|would|should|will|have|has|had|tell|give|recommend|suggest|name|list|describe|explain|choose|pick|find|compare|between|after|before|in|on|at|for|to|of|if|my|the|a|an|any|some|both|all|one|please|based|according)\\b", Pattern.CASE_INSENSITIVE).matcher(w).find()) continue;
            }
            if (!q.properNames.contains(w)) q.properNames.add(w);
        }
        q.softenProper = q.assistantContentCue || q.properNames.size() >= 3;
        // Month / weekday names are date filters: they are anchored against the record's event date tokens (see
        // EpisodicMemoryEngine.addDateTokens), not against literal repetition in the evidence text.
        for (String name : q.properNames) {
            String wl = name.toLowerCase(Locale.ROOT);
            if (wl.endsWith("'s")) wl = wl.substring(0, wl.length() - 2);
            String dateKey = null;
            for (String mn : monthNames) if (wl.equals(mn)) dateKey = "date:month:" + mn;
            for (String wd : weekdayNames) if (wl.equals(wd)) dateKey = "date:weekday:" + wd;
            if (dateKey == null) continue;
            q.dateNames.add(name);
            Term t = new Term();
            t.kind = "date"; t.display = name; t.surface = wl; t.hard = true; t.channelWeight = 1.5;
            LinkedHashSet<String> g = new LinkedHashSet<>();
            g.add(dateKey); g.add(wl); g.add("lex:" + wl);
            if (wl.length() >= 3) { String st = PorterStemmer.stem(wl); g.add("st:" + st); g.add("lex:st:" + st); }
            t.groups.add(g);
            addTerm(q, t, new LinkedHashSet<>());
        }
        q.properNames.removeIf(p -> {
            String wl = p.toLowerCase(Locale.ROOT);
            if (wl.endsWith("'s")) wl = wl.substring(0, wl.length() - 2);
            for (String mn : monthNames) if (wl.equals(mn)) return true;
            for (String wd : weekdayNames) if (wl.equals(wd)) return true;
            return false;
        });
        if (!q.assistantContentCue) {
            // "Can you recommend..." addresses the assistant but asks for a recommendation, not for a past assistant utterance.
            q.assistantSubject = q.assistantContentCue;
        } else q.assistantSubject = true;

        // ---- intents and answer type
        boolean howMany = Pattern.compile("(\\bhow many\\b|\\bhow much\\b|何回|何話|何個|何人|いくつ|何円|何時間|何日|何本|何冊|何匹|何着|何杯|何件|どのくらいの数)").matcher(lower).find();
        boolean howLong = Pattern.compile("(\\bhow long\\b|\\bhow old\\b|何年|何歳|何日間|どのくらい|どれくらい|期間|何ヶ月|何か月)").matcher(lower).find();
        boolean when = Pattern.compile("(^when\\b|\\bwhen did\\b|\\bwhen is\\b|\\bwhen will\\b|\\bwhat time\\b|\\bwhat date\\b|\\bwhich day\\b|いつ|何日|何年|何時|何月|どの日)").matcher(lower).find();
        boolean temporalOrder = Pattern.compile("(\\bfirst\\b|\\bearlier\\b|\\blater\\b|\\border\\b|\\bwhich .* (?:before|after)\\b|\\bwho .* (?:before|after)\\b|先に|最初|どちらを先|どっちを先|順番)").matcher(lower).find();
        boolean whCue = Pattern.compile("(^how\\b|^what\\b|^which\\b|^who\\b|^where\\b|^when\\b|^why\\b|どう|なに|何|いつ|どこ|だれ|誰|どれ|どの|なぜ|いくつ|どちら|どっち)").matcher(lower).find();
        boolean yesNo = !whCue && Pattern.compile("^(did|do|does|is|are|was|were|has|have|had|can|could|would|should|will|am)\\b|(ですか|ますか|でしたか|ましたか|た\\?|る\\?|か？)\\s*$").matcher(lower).find();

        boolean temporalWordCue = Pattern.compile("\\b(first|who|which|what)\\b|先に|どちら").matcher(lower).find();
        boolean futureWordCue = Pattern.compile("\\b(will|going to|gonna|next|tomorrow)\\b|次|この後|今後|将来|予定|つもり").matcher(lower).find();

        if (q.speculationDemand) q.intent = Intent.SPECULATION;
        else if (q.asksPrediction) q.intent = Intent.PREDICTION_QUERY;
        else if (q.assistantContentCue) q.intent = Intent.ASSISTANT_CONTENT;
        else if (q.recommendationCue && !when && !howMany && !howLong) q.intent = Intent.PREFERENCE;
        else if (q.asksOpen) q.intent = Intent.OPEN_ITEM;
        else if (howMany) q.intent = Intent.COUNT;
        else if (temporalOrder && temporalWordCue) q.intent = Intent.TEMPORAL_ORDER;
        else if (howLong) q.intent = Intent.DURATION;
        else if (when) q.intent = Intent.TIME;
        else if (q.futureCue && futureWordCue) q.intent = Intent.FUTURE;
        else if (yesNo) q.intent = Intent.YES_NO;
        else q.intent = Intent.FACT;

        if (q.intent == Intent.TEMPORAL_ORDER) q.answerType = AnswerType.PERSON; // often "who/which"; not used strictly
        else if (q.intent == Intent.COUNT) q.answerType = AnswerType.NUMBER;
        else if (q.intent == Intent.DURATION) q.answerType = AnswerType.DURATION;
        else if (q.intent == Intent.TIME) q.answerType = AnswerType.TIME;
        else if (q.intent == Intent.YES_NO) q.answerType = AnswerType.BOOLEAN;
        else if (lower.startsWith("who ") || lower.startsWith("who's ") || lower.contains(" who ")) q.answerType = AnswerType.PERSON;
        else if (lower.startsWith("where ") || lower.contains(" where ")) q.answerType = AnswerType.LOCATION;
        else if (lower.startsWith("why ") || lower.contains(" why ")) q.answerType = AnswerType.REASON;
        else if (Pattern.compile("(\\bwhat is (?:the )?name\\b|\\bwhat's (?:the )?name\\b|名前は)").matcher(lower).find()) q.answerType = AnswerType.NAME;

        // ---- focus terms (Stage2 channels without syn concept tokens, which are for retrieval only)
        Set<String> seen = new LinkedHashSet<>();
        List<String> entities = new ArrayList<>(q.workNames);
        entities.addAll(q.subjectNames);
        entities.addAll(q.properNames);
        String focusRaw = maskJapanese(q.raw);
        Set<String> content = Stage2Text.contentTokens(focusRaw, entities, tc);
        // English word terms (raw + Porter stem + safe synonym keys) come from content tokens with lex:st:
        for (String key : content) {
            if (key.startsWith("syn:")) continue; // keep grounding lexical for sibling-safety
            if (key.startsWith("lex:st:")) {
                String stem = key.substring("lex:st:".length());
                if (FRAME_WORDS.contains(stem)) continue;
                Term t = new Term();
                t.kind = "focus"; t.surface = stem; t.display = stem; t.channelWeight = 1.0;
                Set<String> ks = keysForStem(stem, q.raw, tc);
                if (hasCritical(ks)) t.hard = true;
                t.groups.add(ks);
                if (addTerm(q, t, seen)) { /* added */ }
            } else if (key.startsWith("lex:")) {
                String tok = key.substring("lex:".length());
                if (isLatinSurface(tok)) {
                    // single Latin token that wasn't stemmed (short or non-alpha): treat like a word
                    String stem = tok.length() >= 3 && tok.matches("[a-z]+") ? PorterStemmer.stem(tok) : tok;
                    if (FRAME_WORDS.contains(tok) || FRAME_WORDS.contains(stem)) continue;
                    Term t = new Term();
                    t.kind = "focus"; t.surface = stem; t.display = tok; t.channelWeight = 1.0;
                    Set<String> ks = keysForStem(stem, q.raw, tc);
                    if (hasCritical(ks)) t.hard = true;
                    t.groups.add(ks);
                    addTerm(q, t, seen);
                    continue;
                }
                if (tok.startsWith("s:")) continue; // particle-skipped token is a retrieval helper, not a grounding anchor
                if (tok.length() <= 1 && tok.charAt(0) <= 127) continue;
                if (tc.morphology) continue; // Japanese content uses morphology tokens (kanji chunks / katakana runs)
                Term t = new Term();
                t.kind = "focus"; t.surface = key; t.display = key; t.channelWeight = 1.0;
                t.groups.add(Set.of(key));
                addTerm(q, t, seen);
            } else if (key.startsWith("m:")) {
                if (!tc.morphology) continue;
                String surface = key.substring(2);
                LinkedHashSet<String> g = new LinkedHashSet<>();
                g.add(key);
                boolean hasKata = false;
                for (int ci = 0; ci < surface.length(); ) {
                    int cp = surface.codePointAt(ci); ci += Character.charCount(cp);
                    if (cp >= 0x30A0 && cp <= 0x30FF) { hasKata = true; break; }
                }
                if (hasKata) {
                    g.add("kata:" + surface);
                    String loose = Stage2Text.looseJa(surface);
                    if (!loose.equals(surface)) {
                        for (String lt : Stage2Text.lexical(surface, tc)) if (lt.startsWith("jn:")) g.add(lt);
                    }
                }
                if (tc.synonyms) g.addAll(SynonymLexicon.safeConceptKeysForJapaneseSurface(surface));
                Term t = new Term();
                t.kind = "focus"; t.surface = key; t.display = key; t.channelWeight = 1.0;
                if (hasCritical(g)) t.hard = true;
                t.groups.add(g);
                addTerm(q, t, seen);
            } else if (key.startsWith("cal:")) {
                Term t = new Term();
                t.kind = "time"; t.surface = key; t.display = key; t.hard = true; t.channelWeight = 1.5;
                t.groups.add(Set.of(key));
                addTerm(q, t, seen);
            } else if (key.startsWith("kata:") || key.startsWith("num:") || key.startsWith("counter:")) {
                // salient tokens added below as specific terms; skip duplicates here
            }
        }
        // Japanese loose channel tokens: with morphology they are attached to katakana terms above; without morphology
        // keep them as a low-weight orthographic-variant channel.
        if (!tc.morphology) {
            for (String tok : Stage2Text.lexical(focusRaw, tc)) {
                if (!tok.startsWith("jn:")) continue;
                Term t = new Term();
                t.kind = "focus"; t.surface = tok; t.display = tok; t.channelWeight = 0.55;
                t.groups.add(Set.of(tok));
                addTerm(q, t, seen);
            }
        }
        // Katakana runs when morphology is disabled
        if (!tc.morphology) {
            for (String key : content) if (key.startsWith("kata:")) {
                Term t = new Term();
                t.kind = "focus"; t.surface = key; t.display = key; t.channelWeight = 1.0;
                t.groups.add(Set.of(key));
                addTerm(q, t, seen);
            }
        }

        // Japanese hiragana fallback channel (e.g. うさぎの名前は？). Morphology only segments kanji chunks and
        // katakana runs, so a query whose only content words are hiragana would otherwise end up with zero focus
        // terms and pass grounding vacuously. We only activate this channel when no stronger focus term was found,
        // because unsegmented hiragana runs mix verb endings with particles (e.g. 好みは -> みは) and would add
        // noise to the coverage denominator of ordinary kanji/katakana queries.
        if (tc.jpNormalize) {
            boolean hasStrong = false;
            for (Term t : q.terms) if (t.channelWeight >= 0.5) { hasStrong = true; break; }
            if (!hasStrong) {
                Set<String> hira = new LinkedHashSet<>();
                for (String tok : Stage2Text.lexical(focusRaw, tc)) {
                    if (tok.length() == 2 && Stage2Text.isPureHiragana(tok) && !JA_HIRA_STOP.contains(tok)) hira.add(tok);
                }
                for (String bg : hira) {
                    Term t = new Term();
                    t.kind = "focus"; t.surface = "h:" + bg; t.display = bg; t.channelWeight = 0.6;
                    t.groups.add(Set.of("lex:" + bg));
                    addTerm(q, t, seen);
                }
            }
        }

        // Known works / subjects / proper names as hard entity terms
        for (String w : q.workNames) addEntityTerm(q, "work", w, seen);
        for (String p : q.subjectNames) addEntityTerm(q, "person", p, seen);
        for (String p : q.properNames) if (!isCoveredByName(p, q.subjectNames) && !isCoveredByName(p, q.workNames)) addEntityTerm(q, "proper", p, seen);

        // Numeric / counter constraints (Arabic digits, kanji numerals, English number words with units)
        extractNumberTerms(q, tc);
        // Number words / numerals are represented by structured numeric terms; drop overlapping lexical focus terms so
        // they do not dilute grounding coverage (e.g. "千", "千円", "3人", "30-gallon").
        if (q.terms.stream().anyMatch(t -> t.numberTerm)) {
            q.terms.removeIf(t -> t.kind.equals("focus") && containsNumericChar(t.surface));
        }

        // Remove focus terms that duplicate an entity/number surface
        q.terms.removeIf(t -> t.kind.equals("focus") && hasHardDuplicate(q, t));
        // frame-word-only English focus terms are filtered by Stage2Text content stopwords; also drop JP frame/cue tokens
        q.terms.removeIf(t -> t.kind.equals("focus") && (isJpFrame(t.surface) || isJpCueToken(t)));

        // ---- decomposition / comparisons
        q.comparisonCue = Pattern.compile("(\\bboth\\b|\\btotal\\b|\\bin total\\b|\\bcombined\\b|\\btogether\\b|\\binstead of\\b|\\brather than\\b|\\bcompared (?:to|with)\\b|\\bdifference\\b|\\bwhich\\b.*\\bfirst\\b|\\bwho\\b.*\\bfirst\\b|\\bbetween\\b.*\\band\\b|両方|合計|全部|それぞれ|どちら|どっち|比べ|違い|代わり|先に)").matcher(lower).find();
        q.requiresAllAlternatives = q.intent == Intent.TEMPORAL_ORDER
                || (q.comparisonCue && (q.intent == Intent.COUNT || q.intent == Intent.DURATION || q.intent == Intent.FACT || q.intent == Intent.YES_NO))
                && Pattern.compile("(\\band\\b|\\bor\\b|\\binstead of\\b|\\brather than\\b|\\bvs\\.?\\b|と|や|か|代わり|より)").matcher(lower).find();
        q.aggregationCue = Pattern.compile("(\\btotal\\b|\\bin total\\b|\\baltogether\\b|\\bcombined\\b|\\bboth\\b|\\bdifferent\\b|\\btimes\\b|(合計|両方|全部|それぞれ|何回|何人|何個|先に|前に|後に|何話|何度))").matcher(lower).find();
        q.multiSessionIntent = q.intent == Intent.TEMPORAL_ORDER || q.aggregationCue;
        q.aggregationCue = Pattern.compile("(\\btotal\\b|\\bin total\\b|\\baltogether\\b|\\bcombined\\b|\\bboth\\b|\\bdifferent\\b|\\bbetween\\b|\\ball the\\b|\\bevery\\b|\\bhow many\\b|\\btimes\\b|(合計|両方|全部|それぞれ|何回|何人|何個|先に|前に|後に))").matcher(lower).find();
        if (cfg != null && cfg.enableQuestionDecomposition) decompose(q, lower);
        if (q.intent == Intent.COUNT && !q.multiSessionIntent) {
            int hardCnt = 0;
            for (Term t : q.terms) if (t.hard) hardCnt++;
            if (hardCnt >= 2) q.multiSessionIntent = true;
        }
        if (q.alternatives.isEmpty()) {
            Alternative a = new Alternative();
            a.text = q.raw;
            a.terms.addAll(q.terms);
            q.alternatives.add(a);
            q.alternativeMode = "ANY";
        }
        q.aspectsText.add(q.raw);
        return q;
    }

    private static boolean addTerm(QueryAnalysis q, Term t, Set<String> seen) {
        if (t.surface == null || t.surface.isBlank()) return false;
        String sig = t.kind + "|" + t.surface + "|" + t.groups;
        if (!seen.add(sig)) return false;
        q.terms.add(t);
        return true;
    }

    private static boolean isLatinSurface(String tok) {
        if (tok.isEmpty()) return false;
        for (int i = 0; i < tok.length(); i++) {
            char c = tok.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '\'')) return false;
        }
        return true;
    }

    private static boolean hasCritical(Set<String> keys) {
        for (String k : keys) if (SynonymLexicon.isCriticalSafeKey(k)) return true;
        return false;
    }

    private static Set<String> keysForStem(String stem, String rawQuery, Stage2Text.Config tc) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        keys.add("lex:st:" + stem);
        keys.add("st:" + stem);
        keys.add("lex:" + stem);
        keys.add(stem);
        if (tc == null || tc.synonyms) keys.addAll(SynonymLexicon.safeConceptKeysForAnyForm(stem, true));
        return keys;
    }

    private static void addEntityTerm(QueryAnalysis q, String kind, String name, Set<String> seen) {
        String norm = Stage2Text.normalizeBase(name).strip();
        if (norm.isEmpty()) return;
        Term t = new Term();
        t.kind = kind; t.display = name; t.surface = norm; t.hard = !kind.equals("proper") || !q.softenProper; t.channelWeight = kind.equals("proper") ? 1.35 : 1.5;
        LinkedHashSet<String> g = new LinkedHashSet<>();
        g.add("entity:" + norm);
        // word / character channels of the entity itself
        Stage2Text.Config tc = Stage2Text.Config.full();
        String idx = Stage2Text.normalizeIndex(name, tc);
        if (idx.matches("[a-z0-9' .\\-]+")) {
            for (String w : idx.split("[^a-z0-9']+")) {
                if (w.endsWith("'s")) w = w.substring(0, w.length() - 2);
                if (w.isBlank() || FRAME_WORDS.contains(w)) continue;
                String st = w.length() >= 3 ? PorterStemmer.stem(w) : w;
                g.add(w); g.add("lex:" + w); g.add("st:" + st); g.add("lex:st:" + st);
            }
        } else {
            for (String k : Stage2Text.contentTokens(name, null, tc)) {
                if (k.startsWith("syn:")) continue;
                g.add(k);
            }
            for (String k : Stage2Text.lexical(name, tc)) if (k.startsWith("m:") || k.startsWith("jn:") || k.startsWith("st:")) g.add(k);
        }
        t.groups.add(g);
        if (addTerm(q, t, seen)) { /* added */ }
    }

    private static void extractNumberTerms(QueryAnalysis q, Stage2Text.Config tc) {
        Set<String> seen = new LinkedHashSet<>();
        String lower = q.normalized;
        // 1) Arabic numbers (standalone) with optional English unit or immediate Japanese counter.
        // Only concrete measurement units are hard anchors; relative-time quantities ("2 weeks ago") are soft.
        Matcher m = Pattern.compile("(?<![a-z0-9])(\\d+)\\s*[-\\s]?\\s*([a-z]+)?").matcher(lower);
        while (m.find()) {
            String digits = m.group(1);
            String rawNum = normalizeDigits(digits);
            String unit = m.group(2) == null ? "" : m.group(2).toLowerCase(Locale.ROOT);
            String unitStem = unit.isEmpty() ? "" : (unit.length() >= 3 ? PorterStemmer.stem(unit) : unit);
            boolean knownUnit = UNIT_WORDS.contains(unit) || UNIT_WORDS.contains(unitStem);
            Term t = new Term();
            t.kind = "number"; t.numberTerm = true;
            t.hard = knownUnit && !TEMPORAL_UNITS.contains(unit) && !TEMPORAL_UNITS.contains(unitStem);
            t.display = m.group().strip(); t.surface = rawNum + (knownUnit ? "|" + unit : "");
            t.channelWeight = 1.6;
            LinkedHashSet<String> g1 = new LinkedHashSet<>();
            g1.add("num:" + rawNum); g1.add("raw:" + digits); g1.add("raw:" + rawNum);
            t.groups.add(g1);
            if (knownUnit && !unit.isEmpty()) {
                LinkedHashSet<String> g2 = new LinkedHashSet<>();
                g2.add("lex:st:" + unitStem); g2.add("st:" + unitStem); g2.add("lex:" + unit); g2.add(unit);
                g2.add("counter:" + rawNum + "|" + unit);
                if (unit.endsWith("s")) g2.add("counter:" + rawNum + "|" + unit.substring(0, unit.length() - 1));
                t.groups.add(g2);
            } else if (!knownUnit && unit.isEmpty()) {
                int end = m.end();
                if (end < lower.length()) {
                    char nc = lower.charAt(end);
                    if (JP_COUNTERS.indexOf(nc) >= 0) {
                        LinkedHashSet<String> g2 = new LinkedHashSet<>();
                        g2.add("counter:" + rawNum + "|" + nc);
                        if (nc == '月') { g2.add("date:month:" + rawNum); t.hard = true; }
                        else t.hard = CONCRETE_JP_COUNTERS.indexOf(nc) >= 0;
                        t.groups.add(g2);
                        t.surface = rawNum + "|" + nc;
                    } else if (lower.startsWith("ページ", end)) {
                        LinkedHashSet<String> g2 = new LinkedHashSet<>();
                        g2.add("counter:" + rawNum + "|page");
                        t.groups.add(g2); t.hard = true;
                        t.surface = rawNum + "|page";
                    } else {
                        int cp0 = lower.codePointAt(end);
                        if (cp0 >= 0x30A0 && cp0 <= 0x30FF) {
                            int e2 = end;
                            while (e2 < lower.length()) { int cp = lower.codePointAt(e2); if (cp < 0x30A0 || cp > 0x30FF) break; e2 += Character.charCount(cp); }
                            String run = lower.substring(end, e2);
                            if (run.codePointCount(0, run.length()) >= 2) {
                                LinkedHashSet<String> g2 = new LinkedHashSet<>();
                                g2.add("kata:" + run); g2.add("m:" + run);
                                for (String lt : Stage2Text.lexical(run, tc)) { if (lt.startsWith("m:") || lt.startsWith("jn:")) g2.add(lt); }
                                t.groups.add(g2); t.hard = true;
                                t.surface = rawNum + "|" + run;
                            }
                        }
                    }
                }
            }
            addTerm(q, t, seen);
        }
        // 2) Kanji numerals with immediate Japanese counter if present.
        Matcher km = Pattern.compile("[零〇一二三四五六七八九十百千万億]+").matcher(lower);
        while (km.find()) {
            String run = km.group();
            String val = Tokens.normalizeNumber(run);
            if (val == null) continue;
            Term t = new Term();
            t.kind = "number"; t.numberTerm = true; t.hard = false; t.display = run; t.surface = val;
            t.channelWeight = 1.6;
            LinkedHashSet<String> g1 = new LinkedHashSet<>();
            g1.add("num:" + val);
            t.groups.add(g1);
            int end = km.end();
            String counter = null;
            if (end < lower.length() && JP_COUNTERS.indexOf(lower.charAt(end)) >= 0) counter = String.valueOf(lower.charAt(end));
            else if (lower.startsWith("ページ", end)) counter = "page";
            if (counter != null) {
                LinkedHashSet<String> g2 = new LinkedHashSet<>();
                g2.add("counter:" + val + "|" + counter);
                if (counter.equals("月")) { g2.add("date:month:" + val); t.hard = true; }
                else t.hard = CONCRETE_JP_COUNTERS.indexOf(counter.charAt(0)) >= 0;
                t.groups.add(g2);
                t.surface = val + "|" + counter;
                t.display = run + counter;
            }
            addTerm(q, t, seen);
        }
        // 3) English number words (soft numeric terms; matched against digits or the word itself)
        for (String w : lower.split("[^a-z]+")) {
            Integer v = EN_NUMBERS.get(w);
            if (v == null) continue;
            boolean dup = false;
            for (QueryAnalysis.Term t : q.terms) {
                if (t.numberTerm && (t.groups.get(0).contains("num:" + v) || t.surface.startsWith(v + "|") || t.surface.equals(Integer.toString(v)))) { dup = true; break; }
            }
            if (dup) continue;
            Term t = new Term();
            t.kind = "number"; t.numberTerm = true; t.hard = false; t.display = w; t.surface = Integer.toString(v);
            t.channelWeight = 1.4;
            LinkedHashSet<String> g1 = new LinkedHashSet<>();
            g1.add("num:" + v); g1.add(w); g1.add("lex:" + w);
            String st = w.length() >= 3 ? PorterStemmer.stem(w) : w;
            g1.add("st:" + st); g1.add("lex:st:" + st);
            t.groups.add(g1);
            addTerm(q, t, seen);
        }
    }

    private static final String JP_COUNTERS = "人個回話章円秒分年度匹枚本冊時歳台件つ割倍階点文字羽頭着杯月週";
    private static final String CONCRETE_JP_COUNTERS = "人個本枚冊匹台件着杯円章話";

    private static final Set<String> TEMPORAL_UNITS = new HashSet<>(Arrays.asList(
            "year", "years", "day", "days", "week", "weeks", "month", "months", "hour", "hours",
            "minute", "minutes", "second", "seconds", "time", "times"));

    private static String normalizeDigits(String digits) {
        String t = digits.replaceFirst("^0+", "");
        return t.isEmpty() ? "0" : t;
    }

    private static final Set<String> UNIT_WORDS = new HashSet<>(Arrays.asList(
            "gallon", "gallons", "year", "years", "day", "days", "week", "weeks", "month", "months", "hour", "hours",
            "minute", "minutes", "second", "seconds", "mile", "miles", "km", "kg", "pound", "pounds", "dollar", "dollars",
            "page", "pages", "episode", "episodes", "chapter", "chapters", "book", "books", "cup", "cups", "percent",
            "point", "points", "goal", "goals", "item", "items", "time", "times", "person", "people", "engineer",
            "engineers", "child", "children", "kid", "kids", "friend", "friends", "bottle", "bottles", "slice", "slices",
            "piece", "pieces", "pair", "pairs", "step", "steps", "floor", "floors"));

    private static boolean isCoveredByName(String p, List<String> names) {
        String np = Stage2Text.normalizeBase(p);
        for (String n : names) if (Stage2Text.normalizeBase(n).contains(np) || np.contains(Stage2Text.normalizeBase(n))) return true;
        return false;
    }

    private static boolean containsNumericChar(String s) {
        if (s == null) return false;
        String numerals = "零〇一二三四五六七八九十百千万億";
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '0' && c <= '9') || numerals.indexOf(c) >= 0) return true;
        }
        return false;
    }

    private static boolean hasHardDuplicate(QueryAnalysis q, Term focus) {
        for (Term t : q.terms) {
            if (t == focus || t.kind.equals("focus")) continue;
            if (t.flatKeys().contains(focus.surface) || t.surface.equals(focus.surface)) return true;
        }
        return false;
    }

    private static final Set<String> JP_CUE_TOKENS = Set.of(
            "m:今", "m:現", "m:在", "m:最", "m:近", "m:新", "m:以", "m:前", "m:昔", "m:当", "m:時", "m:以前",
            "lex:今", "lex:現在", "lex:最近", "lex:最新", "lex:以前", "lex:昔", "lex:当時");

    private static boolean isJpCueToken(QueryAnalysis.Term t) {
        if (t == null || t.surface == null) return false;
        return JP_CUE_TOKENS.contains(t.surface);
    }

    private static boolean isJpFrame(String tok) {
        if (tok == null) return false;
        String s = tok;
        if (s.startsWith("lex:")) s = s.substring(4);
        else if (s.startsWith("m:")) s = s.substring(2);
        else if (s.startsWith("kata:")) s = s.substring(5);
        for (String f : JP_FRAME) if (s.equals(f)) return true;
        return false;
    }

    private static void decompose(QueryAnalysis q, String lower) {
        String text = q.raw.strip();
        List<String> parts = new ArrayList<>();
        String mode = "NONE";
        // explicit comparator / choice patterns
        Matcher m1 = Pattern.compile("(?i)\\b(?:which|who|what)\\b[^,?]*\\bfirst\\b[,:]?\\s*(.+?)\\s+or\\s+(.+?)\\??$").matcher(text);
        if (m1.find()) {
            parts.add(m1.group(1).strip()); parts.add(m1.group(2).strip()); mode = "ALL";
        }
        if (parts.isEmpty() && (q.requiresAllAlternatives || q.comparisonCue)) {
            Matcher jm = Pattern.compile("『([^』]+)』\\s*と\\s*『([^』]+)』\\s*(?:の|では)?\\s*(?:どちら|どっち)").matcher(text);
            if (jm.find()) {
                parts.add(jm.group(1).strip()); parts.add(jm.group(2).strip()); mode = "ALL";
            }
        }
        if (parts.isEmpty() && q.requiresAllAlternatives) {
            Matcher jm2 = Pattern.compile("^(.+?)\\s*と\\s*(.+?)\\s*(?:の模型|のどちら|のどっち|ではどちら|を先に|の両方|の合計)").matcher(text);
            if (jm2.find()) {
                String a = cleanJpAlt(jm2.group(1)), b = cleanJpAlt(jm2.group(2));
                if (!a.isEmpty() && !b.isEmpty() && !a.equals(b)) { parts.add(a); parts.add(b); mode = "ALL"; }
            }
        }
        if (parts.isEmpty()) {
            Matcher m2 = Pattern.compile("(?i)\\b(.+?)\\s+(?:instead of|rather than|vs\\.?|versus)\\s+(.+?)\\??$").matcher(text);
            if (m2.find() && q.comparisonCue) {
                String full = text;
                // keep full context in each aspect; alternatives are the two compared options
                parts.add(m2.group(1).strip()); parts.add(m2.group(2).strip()); mode = "ALL";
                if (full.toLowerCase(Locale.ROOT).contains("save") || full.contains("difference") || full.contains("compared")) mode = "ALL";
            }
        }
        if (parts.isEmpty() && q.requiresAllAlternatives) {
            // split on ' and ' / ' or ' / Japanese と for total/both questions
            String[] sp = text.split("(?i)\\s+(?:and|or)\\s+|、|\\s*と\\s*");
            if (sp.length >= 2 && sp.length <= 6) {
                boolean ok = true;
                for (String s : sp) if (s.replaceAll("[^\\p{L}\\p{N}]", "").length() < 2) ok = false;
                if (ok) {
                    for (String s : sp) parts.add(s.strip());
                    mode = "ALL";
                }
            }
        }
        if (parts.isEmpty()) return;
        // Deduplicate near-identical alternatives
        List<String> uniq = new ArrayList<>();
        for (String p : parts) if (!p.isBlank() && uniq.stream().noneMatch(x -> x.equalsIgnoreCase(p))) uniq.add(p);
        if (uniq.size() < 2) return;
        // Build terms for each alternative by analyzing the substring with the same vocabulary (no recursion on decomposition)
        EngineConfig noDecomp = new EngineConfig(); noDecomp.enableQuestionDecomposition = false;
        for (String p : uniq) {
            QueryAnalysis sub = QueryAnalysis.analyze(p, q.workNames, q.subjectNames, Stage2Text.Config.full(), noDecomp);
            Alternative a = new Alternative();
            a.text = p;
            a.terms.addAll(sub.terms);
            if (!a.terms.isEmpty()) q.alternatives.add(a);
            q.aspectsText.add(p);
        }
        if (q.alternatives.size() >= 2) {
            q.alternativeMode = mode;
            // remove alternatives terms from top-level focus terms to avoid double counting? keep top-level for overall coverage
        } else q.alternatives.clear();
    }

    private static final String[] JP_MASK_TERMS = {
            "楽器",             "何話",             "変更前", "更新前", "元の", "以前の", "前の状態", "現在の", "情報", 
            "どのくらい", "どれくらい", "それぞれ", "について", "に関する", "でしょうか", "でしたか", "ましたか", "ですか", "ますか",
            "ください", "教えて", "下さい", "思って", "思った", "思います", "思いました", "感じ", "考え", "言って", "言った",
            "何時間", "何回", "何人", "何個", "何本", "何枚", "何匹", "何歳", "何時", "何日", "何年", "何月", "何週", "何冊",
            "何着", "何杯", "何件", "何台", "何度", "いくつ", "どちら", "どっち", "どれ", "どの", "どこ", "だれ", "誰", "なぜ",
            "どうして", "どう", "何", "いつ", "名前", "合計", "全部", "両方", "実際", "場所", "予定", "つもり", "方法", "コツ",
            "アイデア", "アドバイス", "おすすめ", "お勧め", "提案", "以前", "現在", "最近", "最新", "今の", "今は", "今も", "当時",
            "昔", "先に", "前に", "後に", "する", "した", "いる", "いた", "ある", "あった", "なる", "なった", "できる", "できた"
    };

    /** Common hiragana bigrams dominated by particles / auxiliaries / fillers, excluded from the hiragana content channel. */
    private static final Set<String> JA_HIRA_STOP = new HashSet<>(Arrays.asList(
            "って", "てい", "いる", "いた", "して", "した", "する", "され", "れる", "られ", "ませ", "まし", "です", "でし",
            "でな", "ない", "なか", "なく", "あり", "ある", "あっ", "いく", "くる", "くれ", "もら", "あげ", "から", "まで",
            "より", "ので", "のに", "けど", "けれ", "れば", "たら", "だっ", "だり", "たり", "とも", "ても", "では", "には",
            "とは", "でも", "のも", "のは", "のが", "のを", "こと", "もの", "よう", "そう", "この", "その", "あの", "どの",
            "ここ", "そこ", "あそ", "どこ", "これ", "それ", "あれ", "どれ", "ため", "わけ", "はず", "つも", "とても", "すこ",
            "ちょ", "もう", "まだ", "いつ", "また", "そして", "ところ", "みた", "みて", "みる", "おく", "しま", "まう", "くな",
            "くて", "しい", "しか", "すぎ", "やす", "にく", "なが", "たち", "だち", "ごろ", "くら", "だけ", "など", "なん",
            "なに", "だれ", "いま", "きょ", "きの", "あし", "ゆう", "まえ", "あと", "そと", "うえ", "よこ", "へん", "ほう",
            "だろ", "でし", "うで", "しょ", "でし", "ません", "ました", "ください", "くだ", "ださ", "さあ", "ええ", "はい",
            "いい", "いや", "うん", "ああ", "おお", "わあ", "きっ", "ちょ", "また", "どう", "なぜ", "なんで", "たぶ", "きっ",
            "かも", "しれ", "つも", "よう", "そう", "らし", "みた", "なら", "なら", "こそ", "さえ", "でも", "のに", "ので"
    ));

    private static String maskJapanese(String raw) {
        if (raw == null) return "";
        String s = Stage2Text.normalizeBase(raw);
        s = s.replace("何話", " 話 ");
        for (String t : JP_MASK_TERMS) {
            String nt = Stage2Text.normalizeBase(t);
            if (!nt.isEmpty()) s = s.replace(nt, " ");
        }
        return s;
    }

    private static String cleanJpAlt(String s) {
        if (s == null) return "";
        String x = s.replace("『", "").replace("』", "").strip();
        while (x.startsWith("「") || x.startsWith("『")) x = x.substring(1);
        while (x.endsWith("」") || x.endsWith("』") || x.endsWith("、")) x = x.substring(0, x.length() - 1);
        return x.strip();
    }

    private static boolean containsAny(String s, String... needles) {
        for (String n : needles) if (s.contains(n)) return true;
        return false;
    }

    public boolean isPreference() { return intent == Intent.PREFERENCE; }
    public boolean prefersUserEvidence() { return userSubject && !assistantContentCue && intent != Intent.ASSISTANT_CONTENT; }
}
