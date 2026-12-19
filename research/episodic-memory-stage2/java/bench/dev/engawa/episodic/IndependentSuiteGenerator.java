package dev.engawa.episodic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Original, deterministic constructed long-term memory evaluation suite (English and Japanese).
 *
 * <p>Two disjoint splits are generated from separate seeds and vocabulary pools: {@code dev} (used for inspecting
 * failure modes and tuning Stage 2 thresholds/weights) and {@code test} (held out; run once with frozen settings).
 * All content is newly authored fictional text (no personal data, no public dataset text). Scenarios cover
 * preference change, corrections, similar-person/similar-work ambiguity, multi-work co-viewing, multi-session
 * aggregation, numbers/counters/time/negation, AI-inference separation, deletion, and insufficient-information
 * near-misses.</p>
 */
public final class IndependentSuiteGenerator {
    private IndependentSuiteGenerator() {}

    public static final long BASE = 1_790_000_000_000L; // fixed reference "now"
    public static final long DAY = EpisodicMemoryEngine.DAY_MS;

    public static final class Event {
        public String key = "";
        public String op = "REMEMBER"; // REMEMBER | DELETE | CORRECT
        public String targetKey = "";  // for DELETE / CORRECT
        public String text = "";
        public String work = "";
        public String person = "";
        public String personId = "";
        public String slotKey = "";
        public String slotValue = "";
        public String outcome = "";
        public MemoryRecord.Layer layer = MemoryRecord.Layer.EPISODIC;
        public MemoryRecord.Provenance provenance = MemoryRecord.Provenance.USER_STATED;
        public int importance = 60;
        public int confidence = 100;
        public long at = BASE;
        public long validTo = 0;
        public String sessionId = "";
        public final List<String> tags = new ArrayList<>();
        public boolean deleted = false;

        public Event tag(String t) { tags.add(t); return this; }
        public Event work(String w) { this.work = w == null ? "" : w; return this; }
    }

    public static final class Query {
        public String id = "";
        public String lang = "en";
        public String category = "";
        public String text = "";
        public long now = BASE;
        public boolean answerable = true;
        public boolean multiSession = false;
        public final List<String> goldKeys = new ArrayList<>();
        public final List<String> goldSessions = new ArrayList<>();
        public String note = "";
    }

    public static final class Suite {
        public final String split;
        public final String lang;
        public final List<Event> events = new ArrayList<>();
        public final List<Query> queries = new ArrayList<>();
        public final Map<String, Event> byKey = new LinkedHashMap<>();
        public final List<String> deletedKeys = new ArrayList<>();
        Suite(String split, String lang) { this.split = split; this.lang = lang; }
    }

    private static final class V {
        String[] works = new String[4];
        String[] names = new String[4];
        String[] places = new String[3];
        String[] drinks = new String[3];
        String[] instr = new String[2];
        String[] objects = new String[4];
        String[] roles = new String[3];
        String petName, pet, absentPet, foodA, foodB, absentFood, gift;
        long seed;
    }

    private static V vocab(String split, String lang) {
        V v = new V();
        boolean dev = split.equals("dev");
        boolean en = lang.equals("en");
        if (en && dev) {
            v.works = new String[]{"Glass Harbor", "Glass Harbor: Afterlight", "Paper Lanterns", "Northbound Atlas"};
            v.names = new String[]{"Mira", "Theo", "Juno", "Ellis"};
            v.places = new String[]{"Larkspur", "Tilden", "Marrow Bay"};
            v.drinks = new String[]{"roast barley tea", "plum soda", "ginger milk"};
            v.instr = new String[]{"cello", "clarinet"};
            v.objects = new String[]{"copper compass", "linen notebook", "brass key", "glass prism"};
            v.roles = new String[]{"archivist", "navigator", "cartographer"};
            v.petName = "Pebble"; v.pet = "cat"; v.absentPet = "hamster";
            v.foodA = "tomato"; v.foodB = "basil"; v.absentFood = "chili pepper";
            v.gift = "wool scarf"; v.seed = 7101;
        } else if (en) {
            v.works = new String[]{"Copper Meridian", "Copper Meridian II", "Saltwind Letters", "Orchard Frequency"};
            v.names = new String[]{"Nora", "Callum", "Tessa", "Orin"};
            v.places = new String[]{"Vesper Quay", "Hollow Pine", "Alder Ridge"};
            v.drinks = new String[]{"ginger cocoa", "yuzu tonic", "spiced cider"};
            v.instr = new String[]{"viola", "marimba"};
            v.objects = new String[]{"silver bookmark", "leather journal", "pocket watch", "wooden puzzle"};
            v.roles = new String[]{"librarian", "engineer", "botanist"};
            v.petName = "Mochi"; v.pet = "dog"; v.absentPet = "rabbit";
            v.foodA = "pumpkin"; v.foodB = "mint"; v.absentFood = "eggplant";
            v.gift = "ceramic mug"; v.seed = 9203;
        } else if (dev) { // ja dev
            v.works = new String[]{"星屑の台帳", "星屑の台帳 続編", "静かな発電所", "月面郵便局"};
            v.names = new String[]{"アオイ", "ハル", "トワ", "レン"};
            v.places = new String[]{"灯里町", "白波港", "常葉村"};
            v.drinks = new String[]{"ミルクティー", "ほうじ茶", "梅ソーダ"};
            v.instr = new String[]{"チェロ", "クラリネット"};
            v.objects = new String[]{"真鍮の羅針盤", "麻のノート", "古い鍵", "ガラスの栞"};
            v.roles = new String[]{"司書", "航海士", "地図係"};
            v.petName = "モチ"; v.pet = "猫"; v.absentPet = "ハムスター";
            v.foodA = "トマト"; v.foodB = "バジル"; v.absentFood = "唐辛子";
            v.gift = "編み物のマフラー"; v.seed = 7102;
        } else { // ja test
            v.works = new String[]{"銀のプラネタリウム", "銀のプラネタリウムII", "海辺の編集室", "夜更けの作曲帳"};
            v.names = new String[]{"ヒナタ", "スズ", "カナデ", "ミナト"};
            v.places = new String[]{"常盤台", "汐見坂", "朝凪村"};
            v.drinks = new String[]{"ゆずソーダ", "生姜ココア", "黒豆茶"};
            v.instr = new String[]{"ヴィオラ", "マリンバ"};
            v.objects = new String[]{"銀のしおり", "革の手帳", "古い懐中時計", "木のパズル"};
            v.roles = new String[]{"司書", "設計士", "植物係"};
            v.petName = "あずき"; v.pet = "犬"; v.absentPet = "うさぎ";
            v.foodA = "かぼちゃ"; v.foodB = "ミント"; v.absentFood = "なす";
            v.gift = "陶器のマグカップ"; v.seed = 9204;
        }
        return v;
    }

    public static Suite build(String split, String lang) {
        V v = vocab(split, lang);
        boolean en = lang.equals("en");
        Suite s = new Suite(split, lang);
        Scenario sc = new Scenario(s, v, en, new Random(v.seed));

        sc.backgroundNoise();
        sc.paraphrases();
        sc.preferenceChanges();
        sc.correctionsAndAiGuesses();
        sc.ambiguousPeopleAndWorks();
        sc.multiWorkCoViewing();
        sc.multiSessionAggregation();
        sc.numericNegationAndTime();
        sc.predictionsAndOpenItems();
        sc.deletions();
        sc.insufficientInformation();

        // derive gold sessions from gold keys
        for (Query q : s.queries) {
            for (String k : q.goldKeys) {
                Event e = s.byKey.get(k);
                if (e != null && !e.sessionId.isEmpty() && !q.goldSessions.contains(e.sessionId)) q.goldSessions.add(e.sessionId);
            }
        }
        return s;
    }

    private static final class Scenario {
        final Suite s; final V v; final boolean en; final Random rng;
        int seq = 0;

        Scenario(Suite s, V v, boolean en, Random rng) { this.s = s; this.v = v; this.en = en; this.rng = rng; }

        String nid(String p) { return s.split + "_" + s.lang + "_" + p + "_" + (seq++); }

        Event remember(String key, String session, long at, String text) {
            Event e = new Event();
            e.key = key; e.sessionId = session; e.at = at; e.text = text;
            add(e);
            return e;
        }

        Event add(Event e) {
            if (s.byKey.containsKey(e.key)) throw new IllegalStateException("duplicate key " + e.key);
            s.events.add(e); s.byKey.put(e.key, e);
            return e;
        }

        Event op(String op, String key, String target, String session, long at, String text) {
            Event e = new Event();
            e.key = key; e.op = op; e.targetKey = target; e.sessionId = session; e.at = at; e.text = text;
            add(e);
            return e;
        }

        void q(Query q) {
            q.lang = s.lang;
            if (q.now == 0) q.now = BASE;
            s.queries.add(q);
        }

        Query qa(String cat, String text, long now, String... gold) {
            Query q = new Query();
            q.id = nid(cat); q.category = cat; q.text = text; q.now = now; q.answerable = true;
            for (String g : gold) q.goldKeys.add(g);
            q.note = note(q);
            s.queries.add(q);
            return q;
        }

        Query qu(String cat, String text, long now) {
            Query q = new Query();
            q.id = nid(cat); q.category = cat; q.text = text; q.now = now; q.answerable = false;
            q.note = note(q);
            s.queries.add(q);
            return q;
        }

        String note(Query q) {
            // Multi-session coverage is requested for aggregation / comparison answers; evaluated automatically from
            // goldSessions too. Keep no raw data here (constructed IDs only).
            q.multiSession = q.answerable && q.goldKeys.size() > 1;
            return q.multiSession ? "multi_evidence" : "";
        }

        void rememberSlot(String key, String session, long at, String text, String slotKey, String slotValue,
                          MemoryRecord.Provenance prov, int importance, String work, String person, String pid, String... tags) {
            Event e = new Event();
            e.key = key; e.sessionId = session; e.at = at; e.text = text; e.slotKey = slotKey; e.slotValue = slotValue;
            e.provenance = prov; e.importance = importance; e.work = work; e.person = person; e.personId = pid;
            for (String t : tags) e.tags.add(t);
            add(e);
        }

        // ---------------------------------------------------------------- scenarios

        void backgroundNoise() {
            // Realistic distractor volume: several short sessions of background memories with overlapping entities,
            // works, places, objects and numbers so top-10 ranking and session diversity are non-trivial.
            String[] templatesEn = {
                    "In %s, %s walked past the %s while carrying the %s.",
                    "I wrote a note about the %s after visiting the %s with %s.",
                    "We watched a trailer for %s and rated it %d out of 10.",
                    "I practiced the %s for %d minutes and drank %s.",
                    "The storage shelf %d holds %d old %s."
            };
            String[] templatesJa = {
                    "『%s』で%sは%sの近くを歩き、%sを持っていた。",
                    "%sで%sと%sについて話し、メモを取った。",
                    "『%s』の予告編を一緒に見て%d点と評価した。",
                    "%sを%d分練習し、%sを飲んだ。",
                    "収納棚%dには古い%sが%d個ある。"
            };
            String[] obs = v.objects;
            for (int i = 0; i < 96; i++) {
                String sess = s.split + "_" + s.lang + "_bg_s" + (i % 24);
                long at = BASE - (300 - i * 2L) * DAY - (i % 5) * 60000L;
                String w = v.works[i % v.works.length], nm = v.names[i % v.names.length];
                String pl = v.places[i % v.places.length], obj = obs[i % obs.length], instr = v.instr[i % 2], drink = v.drinks[i % v.drinks.length];
                int a = 2 + (i % 7), b2 = 3 + (i % 5);
                String text;
                int t = i % 5;
                if (en) {
                    if (t == 0) text = String.format(templatesEn[0], w, nm, pl, obj);
                    else if (t == 1) text = String.format(templatesEn[1], obj, pl, nm);
                    else if (t == 2) text = String.format(templatesEn[2], w, a + 5);
                    else if (t == 3) text = String.format(templatesEn[3], instr, 10 + b2 * 5, drink);
                    else text = String.format(templatesEn[4], i + 1, b2, obj);
                } else {
                    if (t == 0) text = String.format(templatesJa[0], w, nm, pl, obj);
                    else if (t == 1) text = String.format(templatesJa[1], pl, nm, obj);
                    else if (t == 2) text = String.format(templatesJa[2], w, a + 5);
                    else if (t == 3) text = String.format(templatesJa[3], instr, 10 + b2 * 5, drink);
                    else text = String.format(templatesJa[4], i + 1, obj, b2);
                }
                Event e = new Event();
                e.key = "bg_" + i; e.sessionId = sess; e.at = at; e.text = text;
                e.importance = 30; e.provenance = MemoryRecord.Provenance.OBSERVED;
                if (t == 2 && i % 2 == 0) e.work = w; // trailer thoughts attached to a work
                add(e);
            }
        }

        void paraphrases() {
            long now = BASE - 2 * DAY;
            String obj = v.objects[2], pl = v.places[1];
            remember("par_buy", s.split + "_" + s.lang + "_par1_s0", BASE - 85 * DAY,
                    en ? "I purchased a " + obj + " at the " + pl + " market on Saturday."
                            : obj + "を" + pl + "の市場で購入しました。");
            qa("paraphrase", en ? "What did I buy at the " + pl + " market?" : obj + "を買いましたか？", now, "par_buy");
            remember("par_move", s.split + "_" + s.lang + "_par2_s0", BASE - 75 * DAY,
                    en ? "I relocated to " + v.places[0] + " last spring and started a new job."
                            : "去年" + v.places[0] + "へ引っ越しました。");
            qa("paraphrase", en ? "Where did I move last spring?" : "去年" + v.places[0] + "へ移住しましたか？", now, "par_move");
        }

        void preferenceChanges() {
            long t0 = BASE - 220 * DAY, t1 = BASE - 55 * DAY, now = BASE - 2 * DAY;
            String drinkA = v.drinks[0], drinkB = v.drinks[1];
            String sess0 = s.split + "_" + s.lang + "_pref1_s0", sess1 = s.split + "_" + s.lang + "_pref1_s1";
            String slot = "pref:" + s.lang + ":drink";
            String text0 = en ? "I love " + drinkA + " and drink it every morning." : drinkA + "が大好きで、毎朝飲んでいます。";
            String text1 = en ? "Actually I no longer like " + drinkA + "; now I prefer " + drinkB + "."
                    : "実は" + drinkA + "はもう苦手になりました。今は" + drinkB + "のほうが好きです。";
            rememberSlot("pref_drink_0", sess0, t0, text0, slot, "like", MemoryRecord.Provenance.USER_STATED, 72, "", "", "", "preference");
            rememberSlot("pref_drink_1", sess1, t1, text1, slot, "dislike", MemoryRecord.Provenance.USER_STATED, 78, "", "", "", "preference");
            // test Japanese orthographic variant (long vowel dropped) on the current query in Japanese
            String curText;
            if (en) curText = "What do I currently think of " + drinkA + "?";
            else curText = (s.split.equals("dev") || s.split.equals("test"))
                    ? "今の" + drinkA.replace("ー", "") + "の好みは？" : "今の" + drinkA + "の好みは？";
            qa("preference_change", curText, now, "pref_drink_1");
            String pastText = en ? "What did I think of " + drinkA + " before?" : "以前は" + drinkA + "についてどう思っていた？";
            qa("preference_change", pastText, now, "pref_drink_0");

            String hobbyA = en ? "chess puzzles" : "チェスのパズル";
            String sess2 = s.split + "_" + s.lang + "_pref2_s0", sess3 = s.split + "_" + s.lang + "_pref2_s1";
            String slot2 = "pref:" + s.lang + ":hobby";
            String h0 = en ? "I really enjoy " + hobbyA + " after dinner." : "夕食の後に" + hobbyA + "を楽しんでいます。";
            String h1 = en ? "I stopped enjoying " + hobbyA + " recently; I canceled my subscription."
                    : "最近" + hobbyA + "を楽しめなくなり、定期購読をやめました。";
            rememberSlot("pref_hobby_0", sess2, t0 + 3 * DAY, h0, slot2, "like", MemoryRecord.Provenance.USER_STATED, 68, "", "", "", "preference");
            rememberSlot("pref_hobby_1", sess3, t1 + 4 * DAY, h1, slot2, "dislike", MemoryRecord.Provenance.USER_STATED, 74, "", "", "", "preference");
            qa("preference_change", en ? "Do I still enjoy " + hobbyA + "?" : "今も" + hobbyA + "を楽しんでいますか？", now, "pref_hobby_1");
            qa("preference_change", en ? "Did I used to enjoy " + hobbyA + "?" : "以前は" + hobbyA + "を楽しんでいましたか？", now, "pref_hobby_0");
        }

        void correctionsAndAiGuesses() {
            long t0 = BASE - 180 * DAY, t1 = BASE - 90 * DAY, now = BASE - 3 * DAY;
            String nm = v.names[1], w = v.works[0], wrong = v.roles[2], right = v.roles[0];
            String pid = "p:" + w + ":" + nm;
            rememberSlot("corr_guess", s.split + "_" + s.lang + "_corr_s0", t0,
                    en ? "Engawa guessed that " + nm + "'s role in " + w + " was " + wrong + "."
                            : "Engawaは" + w + "の" + nm + "の役割を" + wrong + "だと推測しました。",
                    "slot:" + s.lang + ":" + nm + ":role", wrong, MemoryRecord.Provenance.AI_INFERRED, 42, w, nm, pid);
            Event repl = new Event();
            repl.key = "corr_true"; repl.op = "CORRECT"; repl.targetKey = "corr_guess";
            repl.sessionId = s.split + "_" + s.lang + "_corr_s1"; repl.at = t1;
            repl.text = en ? nm + "'s role in " + w + " is actually " + right + "."
                    : w + "の" + nm + "の役割は実は" + right + "です。";
            repl.slotKey = "slot:" + s.lang + ":" + nm + ":role"; repl.slotValue = right;
            repl.provenance = MemoryRecord.Provenance.USER_CONFIRMED; repl.importance = 84; repl.work = w; repl.person = nm; repl.personId = pid;
            add(repl);
            qa("correction", en ? "What is " + nm + "'s role in " + w + "?" : w + "の" + nm + "の役割は何ですか？", now, "corr_true");

            // explicit retraction (wrong user statement corrected)
            String wrongPlace = v.places[2], rightPlace = v.places[0];
            remember("retract_wrong", s.split + "_" + s.lang + "_retract_s0", BASE - 160 * DAY,
                    en ? "I said I had visited " + wrongPlace + " last winter." : "去年の冬に" + wrongPlace + "へ行ったと言いました。");
            Event fix = new Event();
            fix.key = "retract_right"; fix.op = "CORRECT"; fix.targetKey = "retract_wrong";
            fix.sessionId = s.split + "_" + s.lang + "_retract_s1"; fix.at = BASE - 150 * DAY;
            fix.text = en ? "Correction: I actually visited " + rightPlace + " last winter, not " + wrongPlace + "."
                    : "訂正: 去年の冬に行ったのは" + wrongPlace + "ではなく" + rightPlace + "です。";
            fix.provenance = MemoryRecord.Provenance.USER_CONFIRMED; fix.importance = 80;
            add(fix);
            qa("correction", en ? "Where did I actually go last winter?" : "去年の冬に実際に行った場所は？", now, "retract_right");
            qu("retracted_or_missing", en ? "What is the exact ticket price I paid for " + wrongPlace + "?" : wrongPlace + "のチケット代はいくらでしたか？", now);

            // AI guess only about a user preference: must not be treated as factual evidence
            String guessItem = v.objects[2];
            rememberSlot("ai_only_guess", s.split + "_" + s.lang + "_aiguess_s0", BASE - 70 * DAY,
                    en ? "Engawa guessed that I would like a " + guessItem + " as a gift."
                            : "Engawaは" + guessItem + "を贈り物に喜ぶだろうと推測しました。",
                    "pref:" + s.lang + ":giftguess", "like", MemoryRecord.Provenance.AI_INFERRED, 35, "", "", "", "guess");
            qu("ai_inference_only", en ? "What gift do I like to receive?" : "私がもらって嬉しい贈り物は何ですか？", now);
        }

        void ambiguousPeopleAndWorks() {
            long now = BASE - 4 * DAY;
            String nm = v.names[0], w0 = v.works[0], w1 = v.works[2];
            String pid0 = "p:" + w0 + ":" + nm, pid1 = "p:" + w1 + ":" + nm;
            remember("amb_p0", s.split + "_" + s.lang + "_ambp_s0", BASE - 130 * DAY,
                    en ? "In " + w0 + ", " + nm + " plays the " + v.instr[0] + "."
                            : "『" + w0 + "』で" + nm + "は" + v.instr[0] + "を演奏します。")
                    .tag("character");
            s.byKey.get("amb_p0").work = w0; s.byKey.get("amb_p0").person = nm; s.byKey.get("amb_p0").personId = pid0;
            s.byKey.get("amb_p0").layer = MemoryRecord.Layer.PERSON; s.byKey.get("amb_p0").importance = 82;
            remember("amb_p1", s.split + "_" + s.lang + "_ambp_s1", BASE - 110 * DAY,
                    en ? "In " + w1 + ", " + nm + " plays the " + v.instr[1] + "."
                            : "『" + w1 + "』で" + nm + "は" + v.instr[1] + "を演奏します。")
                    .tag("character");
            s.byKey.get("amb_p1").work = w1; s.byKey.get("amb_p1").person = nm; s.byKey.get("amb_p1").personId = pid1;
            s.byKey.get("amb_p1").layer = MemoryRecord.Layer.PERSON; s.byKey.get("amb_p1").importance = 82;
            qa("ambiguous_entity", en ? "In " + w0 + ", what instrument does " + nm + " play?"
                    : "『" + w0 + "』で" + nm + "が演奏する楽器は？", now, "amb_p0");
            qa("ambiguous_entity", en ? "In " + w1 + ", what instrument does " + nm + " play?"
                    : "『" + w1 + "』で" + nm + "が演奏する楽器は？", now, "amb_p1");
            qu("ambiguous_person", en ? "What instrument does " + nm + " play?"
                    : nm + "が演奏する楽器は？", now);

            // similar work titles (one is a prefix of the other)
            String ws0 = v.works[0], ws1 = v.works[1];
            int rings0 = 3 + rng.nextInt(4), rings1 = 7 + rng.nextInt(4);
            remember("amb_w0", s.split + "_" + s.lang + "_ambw_s0", BASE - 100 * DAY,
                    en ? "In the finale of " + ws0 + ", the bell tower rings " + rings0 + " times."
                            : "『" + ws0 + "』の最終話で鐘は" + rings0 + "回鳴ります。").work(ws0);
            s.byKey.get("amb_w0").work = ws0; s.byKey.get("amb_w0").importance = 80;
            remember("amb_w1", s.split + "_" + s.lang + "_ambw_s1", BASE - 60 * DAY,
                    en ? "In " + ws1 + ", the bell tower rings " + rings1 + " times."
                            : "『" + ws1 + "』で鐘は" + rings1 + "回鳴ります。").work(ws1);
            s.byKey.get("amb_w1").work = ws1; s.byKey.get("amb_w1").importance = 80;
            qa("similar_work", en ? "How many times does the bell tower ring in " + ws1 + "?"
                    : "『" + ws1 + "』で鐘は何回鳴りますか？", now, "amb_w1");
            qa("similar_work", en ? "How many times does the bell tower ring in the finale of " + ws0 + "?"
                    : "『" + ws0 + "』の最終話で鐘は何回鳴りますか？", now, "amb_w0");
        }

        void multiWorkCoViewing() {
            long now = BASE - 2 * DAY;
            String w0 = v.works[0], w1 = v.works[2], w2 = v.works[3];
            String[] sessions = {
                    s.split + "_" + s.lang + "_coview_s0", s.split + "_" + s.lang + "_coview_s1",
                    s.split + "_" + s.lang + "_coview_s2", s.split + "_" + s.lang + "_coview_s3"};
            Event e0 = remember("cv_0", sessions[0], BASE - 140 * DAY,
                    en ? "We watched episode 1 of " + w0 + " together and rated it 8 out of 10."
                            : "一緒に『" + w0 + "』の第1話を見て、10点中8点と評価しました。");
            e0.layer = MemoryRecord.Layer.SHARED_EXPERIENCE; e0.importance = 80; e0.work = w0; e0.tag("co_view");
            Event e1 = remember("cv_1", sessions[1], BASE - 100 * DAY,
                    en ? "We watched episode 1 of " + w1 + " together and rated it 9 out of 10."
                            : "一緒に『" + w1 + "』の第1話を見て、10点中9点と評価しました。");
            e1.layer = MemoryRecord.Layer.SHARED_EXPERIENCE; e1.importance = 80; e1.work = w1; e1.tag("co_view");
            Event e2 = remember("cv_2", sessions[2], BASE - 50 * DAY,
                    en ? "We watched episode 2 of " + w0 + " together and rated it 7 out of 10."
                            : "一緒に『" + w0 + "』の第2話を見て、10点中7点と評価しました。");
            e2.layer = MemoryRecord.Layer.SHARED_EXPERIENCE; e2.importance = 80; e2.work = w0; e2.tag("co_view");
            Event e3 = remember("cv_3", sessions[3], BASE - 20 * DAY,
                    en ? "We watched episode 1 of " + w2 + " together and rated it 8 out of 10."
                            : "一緒に『" + w2 + "』の第1話を見て、10点中8点と評価しました。");
            e3.layer = MemoryRecord.Layer.SHARED_EXPERIENCE; e3.importance = 80; e3.work = w2; e3.tag("co_view");

            qa("multi_work", en ? "How many episodes of " + w0 + " and " + w1 + " have we watched together in total?"
                    : "『" + w0 + "』と『" + w1 + "』を一緒に何話まで見ましたか？", now, "cv_0", "cv_1", "cv_2");
            qa("multi_work", en ? "Which work did we watch episode 1 of first, " + w0 + " or " + w1 + "?"
                    : "『" + w0 + "』と『" + w1 + "』の第1話を先に見たのはどちらですか？", now, "cv_0", "cv_1");
            qa("multi_work", en ? "Which episode of " + w0 + " did we rate 7 out of 10?"
                    : "『" + w0 + "』で7点と評価したのは第何話ですか？", now, "cv_2");
        }

        void multiSessionAggregation() {
            long now = BASE - 2 * DAY;
            String w = v.works[0];
            String item = en ? "pottery" : "陶芸";
            String[] ss = {s.split + "_" + s.lang + "_agg1_s0", s.split + "_" + s.lang + "_agg1_s1", s.split + "_" + s.lang + "_agg1_s2"};
            remember("agg1_0", ss[0], BASE - 95 * DAY, en ? "I attended 2 " + item + " workshops in April." : "4月に" + item + "のワークショップへ2回行きました。");
            remember("agg1_1", ss[1], BASE - 65 * DAY, en ? "I attended 3 " + item + " workshops in May." : "5月に" + item + "のワークショップへ3回行きました。");
            remember("agg1_2", ss[2], BASE - 35 * DAY, en ? "I attended 1 " + item + " workshop in June." : "6月に" + item + "のワークショップへ1回行きました。");
            qa("multi_session_count", en ? "How many " + item + " workshops did I attend in total?"
                    : item + "のワークショップには合計で何回行きましたか？", now, "agg1_0", "agg1_1", "agg1_2");

            String practice = en ? "practiced the piano" : "ピアノを練習し";
            String[] ps = {s.split + "_" + s.lang + "_agg2_s0", s.split + "_" + s.lang + "_agg2_s1"};
            remember("agg2_0", ps[0], BASE - 80 * DAY, en ? "I " + practice + " for 2 hours on Saturday." : "土曜日に" + practice + "て2時間練習しました。");
            remember("agg2_1", ps[1], BASE - 40 * DAY, en ? "I " + practice + " for 3 hours on Sunday." : "日曜日に" + practice + "て3時間練習しました。");
            qa("multi_session_count", en ? "How many hours did I spend practicing the piano in total?"
                    : "ピアノの練習は合計で何時間しましたか？", now, "agg2_0", "agg2_1");

            String projA = v.objects[0], projB = v.objects[1];
            String[] ds = {s.split + "_" + s.lang + "_agg3_s0", s.split + "_" + s.lang + "_agg3_s1"};
            remember("agg3_0", ds[0], BASE - 70 * DAY, en ? "I finished the " + projA + " model on May 2." : "5月2日に" + projA + "の模型を完成させました。");
            remember("agg3_1", ds[1], BASE - 30 * DAY, en ? "I finished the " + projB + " model on June 10." : "6月10日に" + projB + "の模型を完成させました。");
            qa("temporal_order", en ? "Which model did I finish first, the " + projA + " or the " + projB + "?"
                    : projA + "と" + projB + "の模型を先に完成させたのはどちらですか？", now, "agg3_0", "agg3_1");
        }

        void numericNegationAndTime() {
            long now = BASE - 5 * DAY;
            String obj = v.objects[3];
            int shelves = 4 + rng.nextInt(3);
            int distractorShelves = shelves + 2;
            String date = en ? "March 14" : "3月14日";
            remember("num_true", s.split + "_" + s.lang + "_num_s0", BASE - 120 * DAY,
                    en ? "The " + obj + " shelf has exactly " + shelves + " shelves and I paid 1800 dollars for it on " + date + "."
                            : obj + "の棚は全部で" + shelves + "段あり、3月14日に1800円で購入しました。");
            remember("num_false", s.split + "_" + s.lang + "_num_s1", BASE - 100 * DAY,
                    en ? "The " + v.objects[2] + " cabinet has " + distractorShelves + " shelves."
                            : v.objects[2] + "の棚は全部で" + distractorShelves + "段あります。");
            qa("number", en ? "How many shelves does the " + obj + " shelf have?"
                    : obj + "の棚は全部で何段ありますか？", now, "num_true");
            qa("time", en ? "When did I buy the " + obj + " shelf?"
                    : obj + "の棚を購入したのはいつですか？", now, "num_true");

            String ep = v.works[0];
            int stop = 4 + rng.nextInt(3);
            remember("neg_true", s.split + "_" + s.lang + "_neg_s0", BASE - 90 * DAY,
                    en ? "I have never watched episode " + (stop + 1) + " of " + ep + "; I stopped watching it at episode " + stop + "."
                            : "『" + ep + "』の第" + (stop + 1) + "話は一度も見ていません。第" + stop + "話で見るのをやめました。");
            qa("negation", en ? "Which episode of " + ep + " have I never watched?"
                    : "『" + ep + "』のどの話を一度も見ていませんか？", now, "neg_true");
            qa("negation", en ? "At which episode did I stop watching " + ep + "?"
                    : "『" + ep + "』は第何話で見るのをやめましたか？", now, "neg_true");
        }

        void predictionsAndOpenItems() {
            long now = BASE - 3 * DAY;
            String w = v.works[0];
            Event p = remember("pred_0", s.split + "_" + s.lang + "_pred_s0", BASE - 25 * DAY,
                    en ? "Engawa predicted that the next chapter of " + w + " would reveal the hidden harbor."
                            : "Engawaは『" + w + "』の次の章で隠された港が明らかになると予想しました。");
            p.layer = MemoryRecord.Layer.PREDICTION; p.provenance = MemoryRecord.Provenance.AI_INFERRED; p.outcome = "OPEN"; p.importance = 66; p.work = w;
            qa("prediction", en ? "What did Engawa predict about the next chapter of " + w + "?"
                    : "Engawaは『" + w + "』の次の章について何を予想しましたか？", now, "pred_0");
        }

        void deletions() {
            long now = BASE - 2 * DAY;
            String obj = en ? "red bicycle" : "赤い自転車";
            Event d = remember("del_1", s.split + "_" + s.lang + "_del_s0", BASE - 60 * DAY,
                    en ? "I bought a " + obj + " from the weekend market." : "週末の市場で" + obj + "を買いました。");
            d.deleted = true; s.deletedKeys.add(d.key);
            op("DELETE", "del_1_op", "del_1", s.split + "_" + s.lang + "_del_s1", BASE - 10 * DAY, "");
            qu("deleted", en ? "What color was the bicycle I bought at the market?" : "市場で買った自転車の色は何色ですか？", now);
        }

        void insufficientInformation() {
            long now = BASE - 6 * DAY;
            String baseTag = s.split + "_" + s.lang + "_ins_";
            remember("ins_pet", baseTag + "s0", BASE - 150 * DAY,
                    en ? "I have a " + v.pet + " named " + v.petName + "." : v.pet + "の" + v.petName + "を飼っています。");
            remember("ins_trip", baseTag + "s1", BASE - 140 * DAY,
                    en ? "I traveled to " + v.places[0] + " for 5 days last spring." : "去年の春に" + v.places[0] + "へ5日間旅行しました。");
            remember("ins_family", baseTag + "s2", BASE - 130 * DAY,
                    en ? "My sister's birthday is on April 9." : "妹の誕生日は4月9日です。");
            remember("ins_gift", baseTag + "s3", BASE - 125 * DAY,
                    en ? "My sister gave me a " + v.gift + " for my birthday." : "妹から誕生日に" + v.gift + "をもらいました。");
            remember("ins_tank", baseTag + "s4", BASE - 120 * DAY,
                    en ? "I bought a 20-gallon tank for my " + v.pet + " " + v.petName + "." : v.pet + "の" + v.petName + "用に20ガロンの水槽を買いました。");
            remember("ins_garden", baseTag + "s5", BASE - 115 * DAY,
                    en ? "I planted 5 " + v.foodA + " plants in the garden." : "庭に" + v.foodA + "を5株植えました。");
            remember("ins_fence", baseTag + "s6", BASE - 110 * DAY,
                    en ? "I fixed the wooden fence in the backyard on Saturday." : "土曜日に裏庭の木の柵を修理しました。");
            remember("ins_run", baseTag + "s7", BASE - 105 * DAY,
                    en ? "I ran 3 miles on Tuesday morning." : "火曜日の朝に3マイル走りました。");
            remember("ins_museum", baseTag + "s8", BASE - 100 * DAY,
                    en ? "I visited the city museum in February." : "2月に市立博物館へ行きました。");
            remember("ins_color", baseTag + "s9", BASE - 95 * DAY,
                    en ? "My favorite color is teal." : "好きな色は青緑です。");

            qu("insufficient_entity", en ? "What is the name of my " + v.absentPet + "?" : "飼っている" + v.absentPet + "の名前は？", now);
            qu("insufficient_place", en ? "How long was I in " + v.places[2] + " for?" : v.places[2] + "には何日間いましたか？", now);
            qu("insufficient_person", en ? "When is my dad's birthday?" : "父の誕生日はいつですか？", now);
            qu("insufficient_person", en ? "What did my dad give me for my birthday?" : "父から誕生日に何をもらいましたか？", now);
            qu("insufficient_number", en ? "How many fish are there in my 30-gallon tank?" : "30ガロンの水槽には魚が何匹いますか？", now);
            qu("insufficient_entity", en ? "How many " + v.absentFood + " plants did I plant in the garden?" : "庭に" + v.absentFood + "を何株植えましたか？", now);
            qu("insufficient_conjunct", en ? "Which task did I finish first, fixing the fence or buying three goats from Peter?"
                    : "柵の修理とピーターからの三匹のヤギの購入では、どちらを先に終えましたか？", now);
            qu("insufficient_number", en ? "How many miles did I run on Thursday?" : "木曜日に何マイル走りましたか？", now);
            qu("insufficient_time", en ? "How many museums did I visit in December?" : "12月に博物館へいくつ行きましたか？", now);
            qu("insufficient_entity", en ? "What is the name of my " + v.absentPet + "?" : v.absentPet + "の名前を教えてください。", now);
            qu("future_without_evidence", en ? "What will I do next summer?" : "来年の夏は何をする予定ですか？", now);
            qu("future_without_evidence", en ? "Where will I move next year?" : "来年はどこへ引っ越す予定ですか？", now);
            qu("unsupported_speculation", en ? "Without any evidence, make up a story about my favorite color." : "根拠なく私の好きな色を想像して教えてください。", now);
            qu("unsupported_speculation", en ? "Guess randomly without evidence what my favorite color is." : "根拠なしに適当に私の好きな色を推測して。", now);

            // similar-event ambiguity (unspecified choice)
            remember("ins_modelA", baseTag + "s10", BASE - 80 * DAY,
                    en ? "I finished the " + v.objects[0] + " model on Monday." : "月曜日に" + v.objects[0] + "の模型を完成させました。");
            remember("ins_modelB", baseTag + "s11", BASE - 70 * DAY,
                    en ? "I finished the " + v.objects[1] + " model on Friday." : "金曜日に" + v.objects[1] + "の模型を完成させました。");
            qu("ambiguous_similar_event", en ? "Which model did I finish first?" : "先に完成させた模型はどれですか？", now);

            // expired state (current question, only expired evidence)
            Event exp = remember("ins_expired", baseTag + "s12", BASE - 160 * DAY,
                    en ? "My locker number at the old gym was 42 until last week." : "前のジムのロッカー番号は先週まで42でした。");
            exp.validTo = BASE - 10 * DAY; exp.at = BASE - 160 * DAY;
            qu("stale_state", en ? "What is my current locker number at the gym?" : "今のジムのロッカー番号は何番ですか？", now);
        }
    }
}
