package dev.engawa.episodic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Curated lightweight bilingual synonym / paraphrase concept lexicon (English + Japanese).
 * It is intentionally small, domain-general and dependency-free so it can ship on-device. Documents and queries
 * both emit {@code syn:<concept>} tokens, giving the lexical index synonym-expansion behaviour without a dictionary
 * file. It is not a neural embedding; limitations are documented in the research report.
 */
public final class SynonymLexicon {
    private SynonymLexicon() {}

    private static final String[][] GROUPS = {
            {"enjoy", "like", "likes", "liked", "love", "loves", "loved", "enjoy", "enjoys", "enjoyed", "fond", "fan", "into", "passionate",
                    "好き", "好む", "大好き", "楽しむ", "楽しみ", "気に入"},
            {"dislike", "hate", "hates", "hated", "dislike", "dislikes", "disliked", "detest", "loath", "苦手", "嫌い", "避ける"},
            {"prefer", "prefer", "prefers", "preferred", "favorite", "favourite", "rather", "好み", "お気に入り", "気に入って"},
            {"recommend", "recommend", "recommends", "recommended", "recommendation", "suggest", "suggests", "suggestion", "advice", "advise", "tip", "tips", "idea", "ideas",
                    "おすすめ", "お勧め", "提案", "アドバイス", "勧め", "助言"},
            {"resource", "resource", "resources", "material", "materials", "guide", "guides", "tutorial", "tutorials", "course", "courses", "article", "articles", "reference",
                    "教材", "資料", "チュートリアル", "講座", "参考書"},
            {"move", "move", "moved", "moving", "relocate", "relocated", "relocation", "transfer", "transferred", "引っ越", "転居", "移住", "転勤"},
            {"reside", "live", "lives", "lived", "living", "reside", "resides", "resided", "resident", "住む", "住んで", "住んだ", "在住", "居住", "暮ら"},
            {"work", "job", "jobs", "work", "works", "worked", "working", "career", "profession", "occupation", "employment", "role", "position",
                    "仕事", "職場", "職業", "勤務", "転職", "役職", "担当"},
            {"buy", "buy", "buys", "bought", "buying", "purchase", "purchases", "purchased", "purchasing", "order", "ordered", "ordering",
                    "買う", "買った", "購入", "注文"},
            {"read", "read", "reads", "reading", "book", "books", "novel", "novels", "読書", "読む", "読んだ", "本", "書籍", "小説"},
            {"movie", "movie", "movies", "film", "films", "cinema", "show", "shows", "series", "drama", "anime", "watch", "watched", "watching",
                    "映画", "作品", "ドラマ", "アニメ", "見る", "観る", "鑑賞", "視聴"},
            {"cook", "cook", "cooks", "cooked", "cooking", "bake", "bakes", "baked", "baking", "recipe", "recipes", "meal", "meals", "dish", "dishes", "kitchen",
                    "料理", "作る", "作った", "調理", "焼く", "焼いた", "レシピ", "台所", "キッチン"},
            {"eat", "eat", "eats", "ate", "eating", "dinner", "lunch", "breakfast", "restaurant", "restaurants", "cafe", "cafes", "dining", "cuisine",
                    "食べる", "食べた", "食事", "レストラン", "飲食店", "カフェ", "外食", "昼食", "夕食", "朝食"},
            {"travel", "travel", "travels", "traveled", "travelled", "traveling", "trip", "trips", "vacation", "vacations", "holiday", "holidays", "journey", "tour", "tourist",
                    "旅行", "旅", "出張", "観光", "休暇"},
            {"stay", "stay", "stays", "stayed", "staying", "hotel", "hotels", "inn", "airbnb", "accommodation", "lodging", "booked",
                    "ホテル", "宿泊", "泊まる", "泊まった", "旅館", "宿"},
            {"medical", "doctor", "doctors", "physician", "physicians", "dr", "clinic", "clinics", "hospital", "hospitals", "appointment", "appointments", "checkup", "dentist", "therapy", "therapist",
                    "医者", "医師", "病院", "通院", "診察", "診療", "予約", "歯医者", "治療"},
            {"exercise", "exercise", "exercises", "exercised", "workout", "workouts", "run", "runs", "ran", "running", "jog", "jogging", "gym", "training", "fitness", "yoga",
                    "運動", "筋トレ", "ランニング", "ジム", "トレーニング", "散歩", "ヨガ"},
            {"music", "music", "musical", "song", "songs", "instrument", "instruments", "piano", "guitar", "violin", "concert", "concerts", "band", "singing", "sing",
                    "音楽", "歌", "楽器", "ピアノ", "ギター", "バイオリン", "コンサート", "演奏", "歌う"},
            {"art", "art", "arts", "paint", "paints", "painted", "painting", "paintings", "draw", "draws", "drew", "drawing", "sketch", "artist", "artists", "museum", "museums", "gallery", "galleries", "exhibition",
                    "絵", "絵画", "描く", "描いた", "芸術", "美術", "博物館", "美術館", "展示", "作品展"},
            {"game", "game", "games", "gaming", "gamer", "play", "plays", "played", "playing", "puzzle", "puzzles",
                    "ゲーム", "遊ぶ", "遊んだ", "パズル", "ゲーマー"},
            {"study", "study", "studies", "studied", "studying", "learn", "learns", "learned", "learnt", "learning", "course", "courses", "class", "classes", "school", "schools", "university", "college", "degree", "education", "student",
                    "勉強", "学ぶ", "学習", "学校", "大学", "学位", "教育", "講義", "授業", "資格"},
            {"pet", "pet", "pets", "cat", "cats", "kitten", "dog", "dogs", "puppy", "hamster", "rabbit", "bird", "fish", "aquarium", "tank",
                    "ペット", "猫", "犬", "ハムスター", "うさぎ", "鳥", "魚", "水槽", "飼って"},
            {"family", "family", "families", "parent", "parents", "mom", "mother", "mum", "dad", "father", "sister", "sisters", "brother", "brothers", "uncle", "aunt", "cousin", "grandma", "grandmother", "grandpa", "grandfather", "niece", "nephew", "daughter", "son", "wife", "husband",
                    "家族", "母", "父", "姉", "妹", "兄", "弟", "お母さん", "お父さん", "叔父", "叔母", "祖父母", "祖母", "祖父", "姪", "甥", "娘", "息子", "妻", "夫"},
            {"friend", "friend", "friends", "buddy", "colleague", "colleagues", "coworker", "coworkers", "classmate", "roommate", "neighbor", "neighbour",
                    "友達", "友人", "同僚", "親友", "知人", "仲間"},
            {"gift", "gift", "gifts", "present", "presents", "birthday", "anniversary", "surprise", "プレゼント", "贈り物", "誕生日", "記念日", "お祝い"},
            {"place", "place", "places", "location", "locations", "spot", "spots", "area", "city", "cities", "town", "towns", "country", "countries", "prefecture", "street",
                    "場所", "地域", "町", "街", "都市", "国", "県", "通り"},
            {"home", "home", "homes", "house", "apartment", "apartments", "flat", "room", "家", "自宅", "アパート", "部屋", "住宅", "住まい"},
            {"cost", "cost", "costs", "price", "prices", "cheap", "expensive", "affordable", "budget", "fee", "fees", "save", "saving", "savings", "dollar", "dollars", "yen",
                    "値段", "価格", "安い", "高い", "予算", "料金", "節約", "円"},
            {"start", "start", "starts", "started", "starting", "begin", "begins", "began", "beginning", "first", "initially", "initial",
                    "始める", "始めた", "開始", "最初", "初め", "まず"},
            {"finish", "finish", "finishes", "finished", "complete", "completed", "completing", "completion", "end", "ended", "ending",
                    "終える", "終えた", "終わった", "完了", "終了", "完成"},
            {"change", "change", "changes", "changed", "changing", "switch", "switched", "update", "updated", "instead", "replace", "replaced",
                    "変更", "変える", "変えた", "切り替え", "更新", "代わり"},
            {"past", "previously", "formerly", "past", "used to", "back then", "earlier", "before", "以前", "昔", "かつて", "当時", "前に", "以前は", "前は"},
            {"current", "currently", "current", "now", "nowadays", "these days", "latest", "present", "recently", "現在", "今の", "今は", "最近", "最新", "現在は"},
            {"correction", "correction", "correct", "corrected", "mistake", "wrong", "actually", "misunderstanding", "訂正", "修正", "間違い", "誤り", "実は"},
            {"promise", "promise", "promised", "appointment", "plan", "plans", "planned", "planning", "schedule", "scheduled", "goal",
                    "約束", "予定", "計画", "目標", "スケジュール"},
            {"predict", "predict", "predicted", "prediction", "predictions", "forecast", "expect", "expectation", "guess", "予想", "予測", "見込み", "期待"},
            {"similar", "similar", "same", "alike", "resemble", "似ている", "似た", "同じ", "類似"},
            {"photo", "photo", "photos", "photograph", "photography", "photographer", "camera", "cameras", "lens", "flash", "tripod", "撮影", "写真", "カメラ", "レンズ"},
            {"video", "video", "videos", "editing", "edit", "editor", "filmmaking", "recording", "動画", "編集", "映像", "録画"},
            {"language", "language", "languages", "speak", "speaking", "fluent", "vocabulary", "grammar", "英語", "語学", "会話", "単語", "文法", "話す"},
            {"sleep", "sleep", "sleeping", "bed", "bedtime", "nap", "insomnia", "睡眠", "寝る", "就寝", "不眠"},
            {"clean", "clean", "cleaning", "tidy", "organize", "organized", "organizing", "mess", "messy", "chore", "chores", "掃除", "片付け", "整理", "散らか"},
            {"inspire", "inspire", "inspired", "inspiration", "motivate", "motivation", "creative", "creativity", "アイデア", "発想", "インスピレーション", "刺激", "創作"},
            {"weather", "weather", "rain", "rainy", "sunny", "snow", "snowy", "storm", "temperature", "天気", "雨", "晴れ", "雪", "気温"},
            {"commute", "commute", "commuting", "bus", "train", "subway", "taxi", "airport", "flight", "drive", "driving", "car",
                    "通勤", "電車", "バス", "地下鉄", "タクシー", "空港", "飛行機", "車"}
    };

    private static final Map<String, List<String>> EN_WORD = new HashMap<>();
    private static final Map<String, List<String>> EN_STEM = new HashMap<>();
    private static final List<String[]> JA_TERMS = new ArrayList<>();
    private static final List<String[]> JA_TERMS_ONLY = new ArrayList<>();
    private static final List<String[]> ASCII_PHRASES = new ArrayList<>();
    private static final Map<Character, List<String[]>> JA_BY_FIRST = new HashMap<>();
    private static final Map<Character, List<String[]>> SAFE_JA_BY_FIRST = new HashMap<>();

    static {
        for (String[] g : GROUPS) {
            String concept = g[0];
            for (int i = 1; i < g.length; i++) {
                String t = Tokens.normalize(g[i]);
                if (t.isEmpty()) continue;
                if (isAsciiPhrase(t)) {
                    String[] parts = t.trim().split("\\s+");
                    if (parts.length == 1) {
                        EN_WORD.computeIfAbsent(parts[0], k -> new ArrayList<>()).add(concept);
                        if (parts[0].matches("[a-z]{3,}")) EN_STEM.computeIfAbsent(PorterStemmer.stem(parts[0]), k -> new ArrayList<>()).add(concept);
                    } else {
                        JA_TERMS.add(new String[]{t, concept}); // multi-word English phrase matched as bounded substring
                    }
                } else {
                    JA_TERMS.add(new String[]{t, concept});
                }
                // Japanese terms in an English entry? handled as non-ascii path above only; all groups mix fine.
            }
        }
        for (String[] e : JA_TERMS) {
            if (isAsciiPhrase(e[0])) ASCII_PHRASES.add(e);
            else {
                JA_TERMS_ONLY.add(e);
                JA_BY_FIRST.computeIfAbsent(e[0].charAt(0), k -> new ArrayList<>()).add(e);
            }
        }
    }

    private static boolean isAsciiPhrase(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 127) return false;
        return true;
    }

    /** Concept tokens ({@code syn:<concept>}) found in normalized text. */
    public static Set<String> concepts(String normalizedText) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (normalizedText == null || normalizedText.isEmpty()) return out;
        String text = normalizedText;
        // English words
        StringBuilder word = new StringBuilder();
        for (int i = 0; i <= text.length(); i++) {
            char c = i < text.length() ? text.charAt(i) : ' ';
            if ((c >= 'a' && c <= 'z') || c == '\'') {
                word.append(c);
            } else if (word.length() > 0) {
                String w = word.toString();
                word.setLength(0);
                List<String> c1 = EN_WORD.get(w);
                if (c1 != null) for (String x : c1) out.add("syn:" + x);
                if (w.length() >= 4) {
                    String st = PorterStemmer.stem(w);
                    List<String> c2 = EN_STEM.get(st);
                    if (c2 != null) for (String x : c2) out.add("syn:" + x);
                }
            }
        }
        // Multi-word English phrases with word boundaries
        for (String[] e : ASCII_PHRASES) {
            if (containsBoundedAscii(text, e[0])) out.add("syn:" + e[1]);
        }
        // Japanese terms: scan positions against first-character buckets (avoids O(terms * text) contains calls)
        for (int i = 0; i < text.length(); i++) {
            List<String[]> bucket = JA_BY_FIRST.get(text.charAt(i));
            if (bucket == null) continue;
            for (String[] e : bucket) if (text.startsWith(e[0], i)) out.add("syn:" + e[1]);
        }
        return out;
    }

    private static boolean containsBoundedAscii(String text, String phrase) {
        int from = 0;
        while (true) {
            int idx = text.indexOf(phrase, from);
            if (idx < 0) return false;
            int before = idx - 1;
            int after = idx + phrase.length();
            boolean okBefore = before < 0 || !isWordChar(text.charAt(before));
            boolean okAfter = after >= text.length() || !isWordChar(text.charAt(after));
            if (okBefore && okAfter) return true;
            from = idx + 1;
        }
    }

    private static boolean isWordChar(char c) { return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'); }

    /**
     * Tight paraphrase groups used ONLY for grounding anchor matching. These are deliberately narrower than the
     * retrieval concept groups above: category siblings (uncle/niece, violin/guitar, cat/hamster, Italy/Korea) are
     * never in the same safe group, so a near-miss substitution cannot satisfy a grounding anchor.
     */
    private static final String[][] SAFE_GROUPS = {
            {"smove", "move", "moved", "moving", "relocate", "relocated", "relocation", "引っ越", "引っ越し", "転居", "移住"},
            {"sreside", "live", "lives", "lived", "living", "reside", "resides", "resided", "resident", "住む", "住んで", "住んだ", "在住", "居住", "暮ら"},
            {"swork", "job", "jobs", "work", "works", "worked", "working", "career", "profession", "occupation", "employment", "仕事", "職場", "職業", "勤務"},
            {"sbuy", "buy", "buys", "bought", "buying", "purchase", "purchases", "purchased", "purchasing", "買", "買う", "買った", "購入"},
            {"sgift", "gift", "gifts", "present", "presents", "プレゼント", "贈り物"},
            {"stravel", "travel", "travels", "traveled", "travelled", "traveling", "trip", "trips", "vacation", "vacations", "holiday", "holidays", "journey", "tour", "旅行", "旅", "出張", "go", "goes", "went", "gone", "going", "visit", "visited", "visiting", "行く", "行った", "訪れる", "訪れた", "出かける", "出かけた"},
            {"smusic", "music", "musical", "song", "songs", "音楽", "歌", "曲"},
            {"smovie", "movie", "movies", "film", "films", "cinema", "映画"},
            {"sdoctor", "doctor", "doctors", "physician", "physicians", "dr", "医者", "医師"},
            {"sstart", "start", "starts", "started", "starting", "begin", "begins", "began", "beginning", "始める", "始めた", "開始"},
            {"sfinish", "finish", "finishes", "finished", "complete", "completed", "completing", "completion", "終える", "終わった", "完了", "終了", "完成"},
            {"schange", "change", "changes", "changed", "changing", "switch", "switched", "update", "updated", "変更", "変える", "変えた", "切り替え", "更新"},
            {"sweekday", "weekday", "weekdays", "weeknight", "weeknights", "平日", "週日"},
            {"spast", "previously", "formerly", "past", "used to", "back then", "earlier", "以前", "昔", "かつて", "当時"},
            {"scurrent", "currently", "current", "now", "nowadays", "these days", "latest", "現在", "今の", "今は", "最近", "最新"},
            {"scorrection", "correction", "corrected", "mistake", "wrong", "actually", "訂正", "修正", "間違い"},
            {"spredict", "predict", "predicted", "prediction", "predictions", "forecast", "予想", "予測", "見込み"},
            {"srecommend", "recommend", "recommends", "recommended", "recommendation", "recommendations", "suggest", "suggests", "suggestion", "suggestions", "advice", "advise", "tips", "おすすめ", "お勧め", "提案", "アドバイス"},
            {"sresource", "resource", "resources", "material", "materials", "guide", "guides", "tutorial", "tutorials", "course", "courses", "article", "articles", "教材", "資料", "チュートリアル", "講座"},
            {"sphoto", "photo", "photos", "photograph", "photography", "camera", "cameras", "写真", "撮影", "カメラ"},
            {"svideo", "video", "videos", "editing", "edit", "editor", "動画", "編集", "映像"},
            {"sworkout", "exercise", "exercises", "workout", "workouts", "gym", "training", "fitness", "運動", "筋トレ", "ジム", "トレーニング"},
            {"sweather", "weather", "rain", "rainy", "sunny", "snow", "snowy", "storm", "temperature", "天気", "雨", "晴れ", "雪", "気温"},
            {"ssleep", "sleep", "sleeping", "bed", "bedtime", "nap", "insomnia", "睡眠", "寝る", "就寝", "不眠"},
            {"sclean", "clean", "cleaning", "tidy", "organize", "organized", "organizing", "mess", "messy", "掃除", "片付け", "整理", "散らか"},
            {"sinspire", "inspire", "inspired", "inspiration", "motivate", "motivation", "creative", "creativity", "発想", "インスピレーション", "刺激"},
            {"scommute", "commute", "commuting", "通勤"},
            {"spromise", "promise", "promised", "約束"},
            {"sfather", "dad", "father", "daddy", "父", "お父さん", "父親"},
            {"smother", "mom", "mother", "mum", "mommy", "母", "お母さん", "母親"},
            {"ssister", "sister", "sisters", "姉", "妹", "お姉さん", "お姉ちゃん"},
            {"sbrother", "brother", "brothers", "兄", "弟", "お兄さん", "お兄ちゃん"},
            {"suncle", "uncle", "叔父", "おじ"},
            {"saunt", "aunt", "叔母", "おば"},
            {"sniece", "niece", "姪"},
            {"snephew", "nephew", "甥"},
            {"sgrandma", "grandma", "grandmother", "祖母", "おばあちゃん"},
            {"sgrandpa", "grandpa", "grandfather", "祖父", "おじいちゃん"},
            {"scousin", "cousin", "いとこ"},
            {"sviolin", "violin", "バイオリン", "ヴァイオリン"},
            {"sguitar", "guitar", "ギター"},
            {"spiano", "piano", "ピアノ"},
            {"scello", "cello", "チェロ"},
            {"sclarinet", "clarinet", "クラリネット"},
            {"sflute", "flute", "フルート"},
            {"ssoccer", "soccer", "football", "サッカー"},
            {"sbaseball", "baseball", "野球"},
            {"sbasketball", "basketball", "バスケットボール", "バスケ"},
            {"stennis", "tennis", "テニス"},
            {"stabletennis", "table tennis", "卓球"},
            {"sswimming", "swimming", "水泳"},
            {"sbachelor", "bachelor", "bachelor's", "undergrad", "undergraduate", "学士", "学部"},
            {"smaster", "master", "master's", "masters", "修士", "大学院"},
            {"sdoctorate", "doctorate", "phd", "博士"},
            {"scat", "cat", "cats", "猫", "ねこ"},
            {"sdog", "dog", "dogs", "犬", "いぬ"},
            {"shamster", "hamster", "ハムスター"},
            {"srabbit", "rabbit", "bunny", "うさぎ", "ウサギ"},
            {"scountry_jp", "japan", "japanese", "日本", "日本語"},
            {"scountry_kr", "korea", "korean", "韓国", "朝鮮"},
            {"scountry_it", "italy", "italian", "イタリア", "イタリアン"},
            {"scountry_fr", "france", "french", "フランス", "フランス語"},
            {"scountry_es", "spain", "spanish", "スペイン", "スペイン語"},
            {"scountry_cn", "china", "chinese", "中国", "中国語"},
            {"scountry_de", "germany", "german", "ドイツ", "ドイツ語"},
            {"scountry_us", "america", "american", "アメリカ", "米国"},
            {"scountry_uk", "uk", "britain", "british", "england", "english", "イギリス", "英国", "英語"},
            {"scountry_ca", "canada", "canadian", "カナダ"},
            {"scountry_au", "australia", "australian", "オーストラリア"},
            {"scountry_se", "sweden", "swedish", "スウェーデン"},
            {"scs", "computer science", "cs", "computer", "computing", "コンピュータ", "情報科学"},
            {"sacq", "acquire", "acquired", "obtain", "obtained", "get", "got", "gotten", "手に入れる", "入手", "手に入れた", "得る"},
            {"smoney", "money", "cash", "spend", "spent", "pay", "paid", "expense", "expenses", "cost", "costs", "fee", "fees", "dollar", "dollars", "お金", "費用", "料金", "支出", "使う", "使った", "支払う", "支払った"},
            {"srun2", "jogging", "jog", "jogged", "running", "ran", "run", "yoga", "ジョギング", "ランニング", "走る", "走った", "ウォーキング", "散歩", "ヨガ"},
            {"smusic2", "music", "song", "songs", "album", "albums", "playlist", "音楽", "歌", "曲", "アルバム"},
            {"sart2", "art", "arts", "painting", "paintings", "drawing", "sketch", "illustration", "芸術", "絵", "絵画", "イラスト"}
    };

    private static final Map<String, List<String>> SAFE_EN_WORD = new HashMap<>();
    private static final Map<String, List<String>> SAFE_EN_STEM = new HashMap<>();
    private static final List<String[]> SAFE_TERMS = new ArrayList<>();

    static {
        for (String[] g : SAFE_GROUPS) {
            String concept = g[0];
            for (int i = 1; i < g.length; i++) {
                String t = Tokens.normalize(g[i]);
                if (t.isEmpty()) continue;
                if (isAsciiPhrase(t)) {
                    String[] parts = t.trim().split("\\s+");
                    if (parts.length == 1) {
                        SAFE_EN_WORD.computeIfAbsent(parts[0], k -> new ArrayList<>()).add(concept);
                        if (parts[0].matches("[a-z]{3,}")) SAFE_EN_STEM.computeIfAbsent(PorterStemmer.stem(parts[0]), k -> new ArrayList<>()).add(concept);
                    } else SAFE_TERMS.add(new String[]{t, concept});
                } else {
                    SAFE_TERMS.add(new String[]{t, concept});
                }
            }
        }
        for (String[] e : SAFE_TERMS) {
            if (!isAsciiPhrase(e[0])) SAFE_JA_BY_FIRST.computeIfAbsent(e[0].charAt(0), k -> new ArrayList<>()).add(e);
        }
    }

    private static final java.util.Set<String> CRITICAL_SAFE_CONCEPTS = java.util.Set.of(
            "sfather", "smother", "ssister", "sbrother", "suncle", "saunt", "sniece", "snephew",
            "sgrandma", "sgrandpa", "scousin",
            "sviolin", "sguitar", "spiano", "scello", "sclarinet", "sflute",
            "ssoccer", "sbaseball", "sbasketball", "stennis", "stabletennis", "sswimming",
            "sbachelor", "smaster", "sdoctorate",
            "scat", "sdog", "shamster", "srabbit",
            "scountry_jp", "scountry_kr", "scountry_it", "scountry_fr", "scountry_es", "scountry_cn",
            "scountry_de", "scountry_us", "scountry_uk", "scountry_ca", "scountry_au", "scountry_se", "scs");

    public static boolean isCriticalSafeKey(String key) {
        return key != null && key.startsWith("safe:") && CRITICAL_SAFE_CONCEPTS.contains(key.substring(5));
    }

    /** Tight safe paraphrase keys ({@code safe:<concept>}) for an English word or stem. */
    public static Set<String> safeConceptKeysForAnyForm(String wordOrStem, boolean isStem) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (wordOrStem == null || wordOrStem.isEmpty()) return out;
        String w = wordOrStem.toLowerCase(Locale.ROOT);
        List<String> c1 = SAFE_EN_WORD.get(w);
        if (c1 != null) for (String c : c1) out.add("safe:" + c);
        String stem = isStem ? w : (w.length() >= 3 && w.matches("[a-z]+") ? PorterStemmer.stem(w) : w);
        List<String> c2 = SAFE_EN_STEM.get(stem);
        if (c2 != null) for (String c : c2) out.add("safe:" + c);
        return out;
    }

    /** Safe paraphrase keys present in a Japanese surface term (exact or containment, min length 2). */
    public static Set<String> safeConceptKeysForJapaneseSurface(String surface) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (surface == null || surface.isEmpty()) return out;
        String s = Tokens.normalize(surface);
        for (String[] e : SAFE_TERMS) {
            if (isAsciiPhrase(e[0])) continue;
            if ((s.length() == 1 && e[0].equals(s)) || (e[0].length() >= 2 && (s.equals(e[0]) || (s.length() >= 2 && e[0].contains(s)) || s.contains(e[0])))) out.add("safe:" + e[1]);
        }
        return out;
    }

    /** All safe paraphrase keys present in normalized text (used when building candidate evidence keys). */
    public static Set<String> safeTokensInText(String normalizedText) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (normalizedText == null || normalizedText.isEmpty()) return out;
        String text = normalizedText;
        StringBuilder word = new StringBuilder();
        for (int i = 0; i <= text.length(); i++) {
            char c = i < text.length() ? text.charAt(i) : ' ';
            if ((c >= 'a' && c <= 'z') || c == '\'') {
                word.append(c);
            } else if (word.length() > 0) {
                String w = word.toString();
                word.setLength(0);
                List<String> c1 = SAFE_EN_WORD.get(w);
                if (c1 != null) for (String x : c1) out.add("safe:" + x);
                if (w.length() >= 3) {
                    List<String> c2 = SAFE_EN_STEM.get(PorterStemmer.stem(w));
                    if (c2 != null) for (String x : c2) out.add("safe:" + x);
                }
            }
        }
        for (String[] e : SAFE_TERMS) {
            if (isAsciiPhrase(e[0]) && e[0].indexOf(' ') >= 0) {
                if (containsBoundedAscii(text, e[0])) out.add("safe:" + e[1]);
            }
        }
        for (int i = 0; i < text.length(); ) {
            List<String[]> bucket = SAFE_JA_BY_FIRST.get(text.charAt(i));
            String[] best = null;
            if (bucket != null) {
                for (String[] e : bucket) if (text.startsWith(e[0], i) && (best == null || e[0].length() > best[0].length())) best = e;
            }
            if (best != null) { out.add("safe:" + best[1]); i += best[0].length(); }
            else i++;
        }
        return out;
    }

    public static List<String> conceptList() {
        List<String> out = new ArrayList<>();
        for (String[] g : GROUPS) out.add(g[0]);
        return out;
    }
}
