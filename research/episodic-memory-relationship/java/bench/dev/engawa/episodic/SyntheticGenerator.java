package dev.engawa.episodic;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Deterministic synthetic world for the Engawa episodic/relationship benchmark.
 *
 * <p>The world spans 730 days and is built from scripted relationship/continuity events (important memories, shared
 * successes/failures, person facts, same-name characters across works, counter/number near-misses, temporal order
 * pairs, preference/fact updates, explicit corrections, promises/goals, predictions, deletions, repeated
 * observations) plus large background filler. Queries are generated per horizon (1/7/30/90/365/730 days) using only
 * information available at that horizon. All content is original synthetic Japanese text (no personal data).</p>
 */
public final class SyntheticGenerator {
    public static final long T0 = 1_767_225_600_000L; // 2026-01-01T00:00:00Z
    public static final int[] HORIZONS = {1, 7, 30, 90, 365, 730};
    private static final long DAY = EpisodicMemoryEngine.DAY_MS;
    private static final long MIN_AGE = (long) (0.15 * DAY);

    public static final class Work {
        public final int index; public final String title; public final String[] persons; public final String[] personIds;
        Work(int index, String title, String[] persons, String[] personIds) {
            this.index = index; this.title = title; this.persons = persons; this.personIds = personIds;
        }
        public String pid(String person) {
            for (int i = 0; i < persons.length; i++) if (persons[i].equals(person)) return personIds[i];
            return "p:W" + index + ":" + person;
        }
    }

    public static final Work[] WORKS = {
        new Work(0, "蒼穹のクロニクル", new String[]{"ユウキ", "ミナ", "アキラ", "ソラ"},
                new String[]{"p:W0:yuki", "p:W0:mina", "p:W0:akira", "p:W0:sora"}),
        new Work(1, "星降る港の物語", new String[]{"ユウキ", "アキラ", "ハル", "ナギ"},
                new String[]{"p:W1:yuki", "p:W1:akira", "p:W1:haru", "p:W1:nagi"}),
        new Work(2, "鋼鉄の夜明け", new String[]{"ミナ", "ユウキ", "カイ", "レン"},
                new String[]{"p:W2:mina", "p:W2:yuki", "p:W2:kai", "p:W2:ren"}),
        new Work(3, "悠久の書架", new String[]{"シオン", "ユイ", "トワ"},
                new String[]{"p:W3:shion", "p:W3:yui", "p:W3:towa"}),
        new Work(4, "まどろみ食堂", new String[]{"アキラ", "ミナ", "ハル"},
                new String[]{"p:W4:akira", "p:W4:mina", "p:W4:haru"}),
        new Work(5, "ルミナス・コード", new String[]{"ユウキ", "ミナ", "ソラ"},
                new String[]{"p:W5:yuki", "p:W5:mina", "p:W5:sora"})
    };

    static final String[] PLACES = {"灯台", "時計塔", "図書館", "温室", "桟橋", "天文台", "古書店", "音楽堂", "地下道",
            "屋上庭園", "港町", "研究所", "劇場", "工房", "博物館", "遊園地", "商店街", "駅前広場", "森の湖", "砂浜",
            "城跡", "飛行船", "列車", "運河"};
    static final String[] LANDMARKS = {"赤い橋", "白い塔", "古い井戸", "秘密の扉", "ガラスの屋根", "星の時計",
            "静かな噴水", "石の階段", "花のアーチ", "小さな桟橋", "銅の門", "青い屋根", "古い風車", "月の広場"};
    static final String[] OBJECTS = {"青い羅針盤", "銀の鍵", "古い日記帳", "星図", "ガラス玉", "懐中時計", "楽譜", "地図",
            "写真立て", "オルゴール", "ペンダント", "望遠鏡", "木箱", "封筒", "花束", "指輪", "切符", "ノート", "作曲メモ", "設計図"};
    static final String[] ACTIONS = {"別れを告げた", "約束を交わした", "秘密を打ち明けた", "勝負を挑んだ", "歌を歌った",
            "料理を作った", "手紙を渡した", "宝を見つけた", "事件を解決した", "演奏を披露した", "試合に勝った",
            "試験に合格した", "山を登った", "絵を描いた", "本を読み終えた", "映画を撮った"};
    static final String[] COUNTERS = {"個", "枚", "冊", "本", "杯", "人", "回", "話", "着", "台"};
    static final String[] ATTRS = {"誕生日", "出身地", "好きな飲み物", "苦手な食べ物", "担当楽器", "得意な料理",
            "飼っている猫の名前", "よく行く場所", "尊敬する人物", "休日の過ごし方"};
    static final String[] VALUES = {"三月三日", "海沿いの町", "ほうじ茶", "セロリ", "バイオリン", "オムライス", "モチ",
            "植物園", "灯台守", "粘土細工", "星降る夜", "古い映画館", "みかん", "納豆", "ギター", "カレー", "ムギ",
            "港の市場", "時計職人", "切手集め", "五月五日", "山あいの村", "ココア", "パクチー", "フルート", "グラタン",
            "トラ", "美術館", "図書館司書", "プラモデル", "十月十日", "島の港", "ミルクティー", "ピーマン", "ピアノ",
            "パスタ", "ハナ", "商店街", "船大工", "模型作り"};

    static final String[] F_ACTIONS = {"散歩した", "買い物をした", "勉強した", "本を読んだ", "音楽を聴いた", "ゲームをした",
            "写真を撮った", "走った", "お茶を飲んだ", "会話をした", "復習した", "メモを取った", "絵を描いた", "料理を作った",
            "掃除をした", "洗濯をした"};
    static final String[] F_OBJECTS = {"ノート", "ペン", "コップ", "お茶", "本", "辞書", "イヤホン", "カメラ", "切符", "財布",
            "鍵", "地図", "時計", "かばん", "上着", "水筒"};
    static final String[] F_WEATHER = {"晴れ", "くもり", "小雨", "風の強い日", "涼しい夕方", "暖かい午後"};

    static final String[] NONEXISTENT = {
        "宇宙飛行士になって月面基地に住んでいた", "宝くじで一億円を当てた", "世界一周のヨットレースで優勝した",
        "料理コンクールで金賞を受賞した", "プロのバイオリニストとして演奏した", "馬に乗って山を越えた",
        "潜水艦で海底遺跡を調査した", "ロボット格闘技大会で優勝した", "鳥の言葉を翻訳するアプリを開発した",
        "賞金稼ぎとして砂漠を旅した", "プロ棋士としてタイトルを獲得した", "宇宙ステーションで実験を担当した"
    };
    static final String[][] IRRELEVANT = {
        {"設定画面 通知音量", "無音", "メニューを確認中"},
        {"バッテリー残量 87パーセント", "充電完了のチャイム", "アカウント設定を開いた"},
        {"Wi-Fi接続 強度", "キーボードの打鍵音", "カレンダーを確認"},
        {"画面の明るさ 自動調整", "環境音 なし", "ストップウォッチを起動"},
        {"言語設定 日本語", "クリック音", "電卓アプリを計算中"},
        {"壁紙 設定", "カメラのシャッター音", "写真フォルダを整理"},
        {"画面回転 ロック", "通知音 オフ", "メモ帳に買い物リスト"},
        {"Bluetooth 接続", "機内モード", "辞書アプリで検索"},
        {"位置情報 オフ", "バイブレーション", "音楽プレイヤーの音量調整"},
        {"ダークモード 切替", "システム音", "時計アプリのアラーム"},
        {"ストレージ残量 確認", "スクリーンショットの音", "ファイル管理アプリを表示"},
        {"アクセシビリティ設定", "テキスト読み上げ", "ホーム画面に戻る"}
    };

    public static final class EventSpec {
        public long seq; public String op = "add";
        public String key = "", targetKey = "", derivedKey = "";
        public RememberRequest req;
        public boolean success; public String resolution = "";
        public long at;
    }
    public static final class QuerySpec {
        public String id = "", type = "";
        public int horizonDay;
        public String text = "", work = "", person = "", personId = "";
        public String screen = "", audio = "", conversation = "";
        public List<String> goldKeys = new ArrayList<>();
        public List<String> wrongKeys = new ArrayList<>();
        public String deletedKey = "";
        public long offsetMs = 0;
        public int limit = 10;
        public boolean repeatCheck = false;
    }
    public static final class World {
        public int seed, totalMemories;
        public List<EventSpec> events = new ArrayList<>();
        public List<QuerySpec> queries = new ArrayList<>();
        public Map<String, String> deletedMarkers = new LinkedHashMap<>();
        public Map<String, Long> unavailableAt = new HashMap<>();
        public long t0 = T0, endAt = T0 + 730 * DAY;
        public int scriptedAdds, fillerCount;
        public List<QuerySpec> queriesFor(int horizon) {
            List<QuerySpec> out = new ArrayList<>();
            for (QuerySpec q : queries) if (q.horizonDay == horizon) out.add(q);
            return out;
        }
    }

    static final class Imp {
        String key, work, person, personId, queryText; long at;
    }
    static final class CounterSet {
        String goldKey, queryText, work, person, personId; long at; List<String> distractors = new ArrayList<>();
    }
    static final class SamePair {
        String aKey, bKey, aWork, bWork, aPerson, bPerson, aPid, bPid, aQuery, bQuery; long aAt, bAt;
    }
    static final class OrderPair {
        String aKey, bKey, queryText, work, person, personId; long aAt, bAt;
    }
    static final class SlotState { String key, valueLabel, slotValue; long at; }
    static final class SlotHistory {
        String slotKey, display, queryText; boolean preference; long createdDay; List<SlotState> states = new ArrayList<>();
    }
    static final class CorrectionCase {
        String oldKey, newKey, queryText, work, person, personId; long wrongAt, corrAt;
    }
    static final class DeletionCase {
        String key, marker, queryText; long createdAt, delAt;
    }
    static final class SpontCase {
        int horizon; String key, work, person, personId, screen, audio, conversation, text; long at;
    }
    static final class TopicAnchor {
        int horizon; String key, work, person, personId, screen, audio, conversation; long at;
    }

    private final int seed;
    private final long memoryRandomSeed;
    private final Random rng;
    private final World world = new World();
    private long seq = 0;
    private long adds = 0;
    private final List<Imp> impEpisodic = new ArrayList<>(), impShared = new ArrayList<>(), impPerson = new ArrayList<>();
    private final List<CounterSet> counterSets = new ArrayList<>();
    private final List<SamePair> samePairs = new ArrayList<>();
    private final List<OrderPair> orderPairs = new ArrayList<>();
    private final List<SlotHistory> slotHistories = new ArrayList<>();
    private final List<CorrectionCase> corrections = new ArrayList<>();
    private final List<DeletionCase> deletions = new ArrayList<>();
    private final List<SpontCase> spontCases = new ArrayList<>();
    private final List<TopicAnchor> topicAnchors = new ArrayList<>();

    private SyntheticGenerator(int seed, int totalMemories) {
        this.seed = seed;
        this.memoryRandomSeed = seed * 1_000_003L + 17L;
        this.rng = new Random(memoryRandomSeed);
        world.seed = seed; world.totalMemories = totalMemories;
    }

    public static World build(int seed, int totalMemories) {
        SyntheticGenerator g = new SyntheticGenerator(seed, totalMemories);
        g.generate();
        return g.world;
    }

    static long atDay(double day) { return T0 + (long) Math.round(day * DAY); }
    private static String personOf(Work w, int idx) { return w.persons[Math.floorMod(idx, w.persons.length)]; }
    private static String pidOf(Work w, String person) { return w.pid(person); }

    private EventSpec addEvent(String op, String key, String targetKey, RememberRequest req, long at) {
        EventSpec e = new EventSpec();
        e.seq = seq++; e.op = op; e.key = key; e.targetKey = targetKey == null ? "" : targetKey; e.req = req; e.at = at;
        world.events.add(e);
        return e;
    }
    private String addMem(String key, RememberRequest req, long at) {
        RememberRequest r = req.copy(); r.createdAt = at; r.eventAt = at;
        addEvent("add", key, "", r, at);
        adds++;
        return key;
    }
    private String addSlot(String key, RememberRequest req, long at) {
        RememberRequest r = req.copy(); r.createdAt = at; r.eventAt = at;
        addEvent("slot", key, "", r, at);
        adds++;
        return key;
    }
    private String addDerived(String key, RememberRequest req, long at) {
        RememberRequest r = req.copy(); r.createdAt = at; r.eventAt = at;
        addEvent("add", key, "", r, at);
        adds++;
        return key;
    }

    private static RememberRequest base(MemoryRecord.Layer layer, String text, MemoryRecord.Provenance prov,
                                        String work, String person, String personId, int importance) {
        RememberRequest r = RememberRequest.of(layer, text, prov);
        r.work = work == null ? "" : work;
        r.person = person == null ? "" : person;
        r.personId = personId == null ? "" : personId;
        r.importance = Math.max(0, Math.min(100, importance));
        r.confidence = 100;
        r.allowMerge = false;
        return r;
    }

    private void generate() {
        scriptedImportantEpisodic();
        scriptedImportantShared();
        scriptedPersonFacts();
        scriptedSameNames();
        scriptedCounters();
        scriptedOrderPairs();
        scriptedPreferences();
        scriptedFactSlots();
        scriptedCorrections();
        scriptedPredictions();
        scriptedTopicAnchors();
        scriptedSpontaneousTargets();
        scriptedDeletions();
        scriptedMergePairs();
        scriptedFillers();
        world.events.sort(Comparator.comparingLong((EventSpec e) -> e.at).thenComparingLong(e -> e.seq));
        world.scriptedAdds = (int) adds - world.fillerCount;
        generateQueries();
    }

    // ------------------------------------------------------------------ world sections

    private void scriptedImportantEpisodic() {
        int[] counts = {16, 8, 18, 20, 28, 35};
        double[][] ranges = {{0.03, 0.80}, {1.15, 6.4}, {7.6, 28.5}, {30.6, 88.0}, {91.0, 360.0}, {366.0, 727.0}};
        int idx = 0;
        for (int interval = 0; interval < 6; interval++) {
            for (int k = 0; k < counts[interval]; k++) {
                double day = ranges[interval][0] + (ranges[interval][1] - ranges[interval][0]) * ((k + 0.5) / counts[interval]);
                long at = atDay(day);
                Work work = WORKS[Math.floorMod(idx * 2 + seed, WORKS.length)];
                String person = personOf(work, idx / 3 + seed);
                String pid = pidOf(work, person);
                String place = PLACES[Math.floorMod(idx * 3 + seed, PLACES.length)];
                String landmark = LANDMARKS[Math.floorMod(idx * 5 + seed, LANDMARKS.length)];
                String obj = OBJECTS[Math.floorMod(idx * 7 + seed * 3, OBJECTS.length)];
                String action = ACTIONS[Math.floorMod(idx * 11 + seed, ACTIONS.length)];
                int ep = 1 + Math.floorMod(idx * 5 + seed, 24);
                int n = 2 + Math.floorMod(idx * 13 + seed * 7, 95);
                String counter = COUNTERS[Math.floorMod(idx + seed, COUNTERS.length)];
                String text = work.title + "第" + ep + "話で" + person + "が" + place + "の" + landmark + "で"
                        + n + counter + "の" + obj + "を見つけ、" + action;
                RememberRequest req = base(MemoryRecord.Layer.EPISODIC, text,
                        idx % 3 == 0 ? MemoryRecord.Provenance.USER_STATED : MemoryRecord.Provenance.OBSERVED,
                        work.title, person, pid, 86 + (idx % 12));
                req.tag("important").tag("episodic");
                req.pinned(idx % 25 == 0);
                if (idx % 4 == 0) req.emotion(0.5, 0.4, 30 + (idx % 25));
                String key = "imp_ep_" + idx;
                addMem(key, req, at);
                Imp m = new Imp();
                m.key = key; m.work = work.title; m.person = person; m.personId = pid; m.at = at;
                m.queryText = person + "が" + place + "の" + landmark + "で見つけた" + n + counter + "の" + obj + "はどの場面？";
                impEpisodic.add(m);
                idx++;
            }
        }
    }

    private void scriptedImportantShared() {
        int[] counts = {10, 5, 5, 5, 5, 6};
        double[][] ranges = {{0.04, 0.82}, {1.2, 6.3}, {7.8, 28.0}, {31.0, 87.0}, {92.0, 358.0}, {368.0, 725.0}};
        int idx = 0;
        for (int interval = 0; interval < 6; interval++) {
            for (int k = 0; k < counts[interval]; k++) {
                long at = atDay(ranges[interval][0] + (ranges[interval][1] - ranges[interval][0]) * ((k + 0.5) / counts[interval]));
                Work work = WORKS[Math.floorMod(idx + seed + 1, WORKS.length)];
                String person = personOf(work, idx + seed);
                String pid = pidOf(work, person);
                String place = PLACES[Math.floorMod(idx * 5 + seed + 2, PLACES.length)];
                String landmark = LANDMARKS[Math.floorMod(idx * 3 + seed + 4, LANDMARKS.length)];
                String obj = OBJECTS[Math.floorMod(idx * 9 + seed + 1, OBJECTS.length)];
                String action = ACTIONS[Math.floorMod(idx * 7 + seed + 3, ACTIONS.length)];
                int ep = 1 + Math.floorMod(idx * 3 + seed + 2, 24);
                int n = 2 + Math.floorMod(idx * 17 + seed, 80);
                String counter = COUNTERS[Math.floorMod(idx * 2 + seed, COUNTERS.length)];
                boolean success = idx % 2 == 0;
                String text = work.title + "第" + ep + "話で" + person + "と" + place + "の" + landmark + "で" + action
                        + "（" + n + counter + "の" + obj + "）。一緒に" + (success ? "喜びを分かち合った" : "悔しさを分かち合った");
                MemoryRecord.Layer layer = success ? MemoryRecord.Layer.SHARED_EXPERIENCE : MemoryRecord.Layer.EMOTIONAL;
                RememberRequest req = base(layer, text, MemoryRecord.Provenance.OBSERVED, work.title, person, pid, 85 + (idx % 11));
                if (success) req.emotion(0.8, 0.6, 70 + (idx % 25)); else req.emotion(-0.6, 0.6, 65 + (idx % 25));
                req.tag(success ? "success" : "failure").tag("important");
                String key = "imp_sh_" + idx;
                addMem(key, req, at);
                Imp m = new Imp();
                m.key = key; m.work = work.title; m.person = person; m.personId = pid; m.at = at;
                m.queryText = person + "と" + place + "の" + landmark + "で" + action + "した時のことは？";
                impShared.add(m);
                idx++;
            }
        }
    }

    private void scriptedPersonFacts() {
        int[] counts = {12, 6, 4, 4, 4};
        double[][] ranges = {{0.03, 0.80}, {1.2, 6.3}, {7.8, 28.0}, {31.0, 87.0}, {92.0, 360.0}};
        int idx = 0;
        for (int interval = 0; interval < 5; interval++) {
            for (int k = 0; k < counts[interval]; k++) {
                long at = atDay(ranges[interval][0] + (ranges[interval][1] - ranges[interval][0]) * ((k + 0.5) / counts[interval]));
                Work work = WORKS[idx % WORKS.length];
                String person = work.persons[(idx / WORKS.length + seed) % work.persons.length];
                String pid = work.pid(person);
                String attr = ATTRS[idx % ATTRS.length];
                String value = VALUES[Math.floorMod(idx * 5 + seed * 3, VALUES.length)];
                String text = person + "の" + attr + "は" + value;
                RememberRequest req = base(MemoryRecord.Layer.PERSON, text, MemoryRecord.Provenance.USER_CONFIRMED, work.title, person, pid, 82 + (idx % 9));
                req.slot("personfact:" + work.index + ":" + pid + ":" + attr, value).tag("person_fact");
                String key = "imp_person_" + idx;
                addMem(key, req, at);
                Imp m = new Imp();
                m.key = key; m.work = work.title; m.person = person; m.personId = pid; m.at = at;
                m.queryText = person + "の" + attr + "は？";
                impPerson.add(m);
                idx++;
            }
        }
        // fill up to 30 with a few more attributes (no duplicate slot keys)
        int extra = 0;
        while (idx < 30) {
            long at = atDay(0.04 + extra * 0.02);
            Work work = WORKS[idx % WORKS.length];
            String person = personOf(work, idx + seed);
            String pid = pidOf(work, person);
            String attr = ATTRS[(idx + 3) % ATTRS.length];
            String value = VALUES[Math.floorMod(idx * 7 + extra * 11 + seed, VALUES.length)];
            String text = person + "の" + attr + "は" + value + "（" + (extra + 1) + "番目の記録）";
            RememberRequest req = base(MemoryRecord.Layer.PERSON, text, MemoryRecord.Provenance.USER_CONFIRMED, work.title, person, pid, 82 + (idx % 9));
            req.slot("personfact2:" + work.index + ":" + pid + ":" + attr + ":" + extra, value).tag("person_fact");
            String key = "imp_person_" + idx;
            addMem(key, req, at);
            Imp m = new Imp();
            m.key = key; m.work = work.title; m.person = person; m.personId = pid; m.at = at;
            m.queryText = person + "の" + attr + "は？";
            impPerson.add(m);
            idx++; extra++;
        }
    }

    private void scriptedSameNames() {
        // {workA, workB, person}
        Object[][] pairs = {
            {0, 1, "ユウキ"}, {1, 2, "ユウキ"}, {0, 2, "ミナ"}, {0, 4, "ミナ"}, {2, 5, "ミナ"}, {0, 5, "ユウキ"},
            {1, 4, "アキラ"}, {0, 1, "アキラ"}, {4, 2, "ミナ"}, {0, 2, "ユウキ"}, {1, 5, "ユウキ"}, {5, 2, "ミナ"}
        };
        double[] days = {0.15, 0.25, 0.35, 0.5, 2.0, 6.0, 10.0, 25.0, 40.0, 80.0, 120.0, 320.0};
        for (int i = 0; i < pairs.length; i++) {
            Work wa = WORKS[(Integer) pairs[i][0]], wb = WORKS[(Integer) pairs[i][1]];
            String person = (String) pairs[i][2];
            long aAt = atDay(days[i]);
            Work[] ws = {wa, wb};
            String[] keys = new String[2];
            String[] qs = new String[2];
            String[] places = {PLACES[Math.floorMod(i * 2 + 1, PLACES.length)], PLACES[Math.floorMod(i * 2 + 12, PLACES.length)]};
            for (int side = 0; side < 2; side++) {
                Work w = ws[side];
                String place = places[side];
                String landmark = LANDMARKS[Math.floorMod(i * 3 + side * 5 + seed, LANDMARKS.length)];
                String obj = OBJECTS[Math.floorMod(i * 7 + side * 9 + seed, OBJECTS.length)];
                String verb = ACTIONS[Math.floorMod(i * 5 + side * 3 + seed, ACTIONS.length)];
                int ep = 1 + Math.floorMod(i * 3 + side + seed, 24);
                String pid = w.pid(person);
                String text = w.title + "第" + ep + "話で" + person + "が" + place + "の" + landmark + "で" + obj + "を" + verb;
                RememberRequest req = base(MemoryRecord.Layer.EPISODIC, text, MemoryRecord.Provenance.OBSERVED, w.title, person, pid, 80 + (i % 8));
                req.tag("same_name");
                keys[side] = "same_" + i + "_" + (side == 0 ? "a" : "b");
                addMem(keys[side], req, aAt + side * 20_000L);
                qs[side] = person + "が" + place + "の" + landmark + "で" + obj + "を" + verb + "した話";
            }
            SamePair p = new SamePair();
            p.aKey = keys[0]; p.bKey = keys[1]; p.aWork = wa.title; p.bWork = wb.title; p.aPerson = person; p.bPerson = person;
            p.aPid = wa.pid(person); p.bPid = wb.pid(person); p.aQuery = qs[0]; p.bQuery = qs[1];
            p.aAt = aAt; p.bAt = aAt + 20_000L;
            samePairs.add(p);
        }
    }

    private void scriptedCounters() {
        Object[][] defs = {
            {3, "人", "3", "三"}, {1000, "円", "1000", "千"}, {4, "冊", "4", "四"}, {1000, "年", "1000", "千"},
            {12, "回", "12", "12"}, {7, "話", "7", "七"}, {5, "本", "5", "五"}, {8, "枚", "8", "8"},
            {9, "個", "9", "九"}, {2, "杯", "2", "二"}, {16, "台", "16", "16"}, {6, "着", "6", "6"},
            {11, "本", "11", "十一"}, {20, "枚", "20", "20"}
        };
        double[] days = {0.10, 0.18, 0.26, 0.34, 0.42, 0.55, 2.0, 5.5, 10.0, 25.0, 40.0, 80.0, 110.0, 380.0};
        for (int s = 0; s < defs.length; s++) {
            int n = (Integer) defs[s][0];
            String counter = (String) defs[s][1];
            String goldNum = (String) defs[s][2];
            String queryNum = (String) defs[s][3];
            long at = atDay(days[s]);
            Work work = WORKS[(s + seed) % WORKS.length];
            String person = personOf(work, s + seed + 2);
            String pid = pidOf(work, person);
            String place = PLACES[Math.floorMod(s * 3 + 4, PLACES.length)];
            String landmark = LANDMARKS[Math.floorMod(s * 5 + 2, LANDMARKS.length)];
            String obj = OBJECTS[Math.floorMod(s * 7 + 5, OBJECTS.length)];
            String action = ACTIONS[Math.floorMod(s * 3 + 8, ACTIONS.length)];
            boolean year = counter.equals("年");
            CounterSet set = new CounterSet();
            set.work = work.title; set.person = person; set.personId = pid; set.at = at;
            // gold + distractors: +1 same counter, different counter same number, +10 same counter
            String altCounter = counter.equals("円") ? "個" : "円";
            for (int d = 0; d < 4; d++) {
                String dNum = d == 0 ? goldNum : (d == 1 ? Integer.toString(n + 1) : (d == 2 ? goldNum : Integer.toString(n + 10)));
                String dCounter = d == 2 ? altCounter : counter;
                String text;
                if (year && d != 2) {
                    text = work.title + "の" + place + "で" + person + "が" + dNum + "年前の" + obj + "を見つけ、" + action;
                } else {
                    text = work.title + "の" + place + "で" + person + "が" + dNum + dCounter + "の" + obj + "を集め、" + action;
                }
                RememberRequest req = base(MemoryRecord.Layer.EPISODIC, text, MemoryRecord.Provenance.OBSERVED, work.title, person, pid, d == 0 ? 76 : 70);
                req.tag("counter").tag(d == 0 ? "counter_gold" : "counter_distractor");
                String key = "counter_" + s + "_" + d;
                addMem(key, req, at + d * 15_000L);
                if (d == 0) set.goldKey = key; else set.distractors.add(key);
            }
            set.queryText = year
                    ? person + "が" + place + "で見つけた" + queryNum + "年前の" + obj + "は？"
                    : person + "が" + place + "で集めた" + queryNum + counter + "の" + obj + "は？";
            counterSets.add(set);
        }
    }

    private void scriptedOrderPairs() {
        double[][] times = {{0.20, 0.72}, {0.30, 0.78}, {0.40, 0.84}, {2.0, 5.0}, {3.0, 6.2}, {12.0, 22.0},
                {15.0, 27.0}, {50.0, 80.0}, {150.0, 300.0}, {420.0, 650.0}};
        for (int i = 0; i < times.length; i++) {
            Work work = WORKS[(i * 3 + seed) % WORKS.length];
            String person = personOf(work, i + seed);
            String pid = pidOf(work, person);
            String[] place = {PLACES[Math.floorMod(i * 4 + 1, PLACES.length)], PLACES[Math.floorMod(i * 4 + 7, PLACES.length)]};
            String[] landmark = {LANDMARKS[Math.floorMod(i * 3 + 1, LANDMARKS.length)], LANDMARKS[Math.floorMod(i * 3 + 8, LANDMARKS.length)]};
            String[] obj = {OBJECTS[Math.floorMod(i * 5 + 1, OBJECTS.length)], OBJECTS[Math.floorMod(i * 5 + 11, OBJECTS.length)]};
            String[] action = {ACTIONS[Math.floorMod(i * 2 + 1, ACTIONS.length)], ACTIONS[Math.floorMod(i * 2 + 9, ACTIONS.length)]};
            String[] texts = new String[2];
            for (int side = 0; side < 2; side++) {
                int ep = 1 + Math.floorMod(i * 4 + side + seed, 24);
                texts[side] = work.title + "第" + ep + "話で" + person + "が" + place[side] + "の" + landmark[side] + "で"
                        + obj[side] + "を" + action[side];
                RememberRequest req = base(MemoryRecord.Layer.EPISODIC, texts[side], MemoryRecord.Provenance.OBSERVED, work.title, person, pid, 80 + (i % 6));
                req.tag("order");
                addMem("order_" + i + "_" + (side == 0 ? "a" : "b"), req, atDay(times[i][side]));
            }
            OrderPair p = new OrderPair();
            p.aKey = "order_" + i + "_a"; p.bKey = "order_" + i + "_b";
            p.aAt = atDay(times[i][0]); p.bAt = atDay(times[i][1]);
            p.work = work.title; p.person = person; p.personId = pid;
            p.queryText = place[0] + "の" + landmark[0] + "で" + obj[0] + "を" + action[0] + "したのと、"
                    + place[1] + "の" + landmark[1] + "で" + obj[1] + "を" + action[1] + "したのはどちらが先？";
            orderPairs.add(p);
        }
    }

    private void scriptedPreferences() {
        String[] topicKeys = {"coffee", "tea", "spicy", "horror", "exercise", "reading", "cats", "cooking"};
        String[] topicJp = {"コーヒー", "紅茶", "辛い料理", "ホラー映画", "運動", "読書", "猫", "料理"};
        boolean[] initial = {true, true, false, true, false, true, true, false};
        double[] initialDays = {0.10, 0.14, 0.17, 0.20, 0.24, 0.28, 0.32, 0.36};
        Object[][] updates = {
            {0, 120.0, false}, {1, 300.0, false}, {2, 90.0, true}, {3, 450.0, false}, {4, 200.0, true},
            {5, 600.0, false}, {6, 60.0, false}, {7, 500.0, true}, {0, 520.0, true}, {3, 650.0, true}
        };
        for (int t = 0; t < topicKeys.length; t++) {
            SlotHistory h = new SlotHistory();
            h.slotKey = "pref:" + topicKeys[t]; h.display = topicJp[t]; h.preference = true;
            h.queryText = "今の" + topicJp[t] + "の好みは？";
            String key = "pref_" + t + "_0";
            long at = atDay(initialDays[t]);
            RememberRequest req = preferenceReq(h.slotKey, topicJp[t], initial[t], MemoryRecord.Provenance.USER_STATED, 78);
            addSlot(key, req, at);
            SlotState st = new SlotState(); st.key = key; st.slotValue = initial[t] ? "like" : "dislike";
            st.valueLabel = initial[t] ? "好き" : "苦手"; st.at = at; h.states.add(st);
            slotHistories.add(h);
        }
        int[] updCount = new int[topicKeys.length];
        for (Object[] u : updates) {
            int t = (Integer) u[0]; long at = atDay((Double) u[1]); boolean liked = (Boolean) u[2];
            SlotHistory h = slotHistories.get(t);
            updCount[t]++;
            String key = "pref_" + t + "_" + updCount[t];
            RememberRequest req = preferenceReq(h.slotKey, topicJp[t], liked, MemoryRecord.Provenance.USER_STATED, 78);
            addSlot(key, req, at);
            SlotState st = new SlotState(); st.key = key; st.slotValue = liked ? "like" : "dislike";
            st.valueLabel = liked ? "好き" : "苦手"; st.at = at; h.states.add(st);
        }
    }

    private static RememberRequest preferenceReq(String slotKey, String topicJp, boolean liked, MemoryRecord.Provenance prov, int importance) {
        String text = liked ? topicJp + "が好き" : topicJp + "は苦手";
        RememberRequest r = RememberRequest.of(MemoryRecord.Layer.SEMANTIC, text, prov);
        r.slot(slotKey, liked ? "like" : "dislike");
        r.importance = importance; r.confidence = 100; r.allowMerge = false;
        r.tag("preference");
        return r;
    }

    private void scriptedFactSlots() {
        String[] keys = {"residence", "job", "cafe", "cat", "project", "goal"};
        String[] attrs = {"住んでいる場所", "仕事", "よく行くカフェ", "飼っている猫の名前", "担当プロジェクト", "目標"};
        String[] oldV = {"仙台", "学生", "朝霧カフェ", "モチ", "灯台プロジェクト", "英語の勉強"};
        String[] newV = {"福岡", "エンジニア", "星屑カフェ", "ムギ", "天文台プロジェクト", "TOEIC900点"};
        double[] days = {150.0, 250.0, 100.0, 350.0, 420.0, 480.0};
        double[] initDays = {0.06, 0.09, 0.12, 0.16, 0.22, 0.26};
        for (int i = 0; i < keys.length; i++) {
            SlotHistory h = new SlotHistory();
            h.slotKey = "user:" + keys[i]; h.display = attrs[i]; h.preference = false;
            h.queryText = "今の" + attrs[i] + "は？";
            String k0 = "fact_" + keys[i] + "_0";
            long at0 = atDay(initDays[i]);
            RememberRequest r0 = RememberRequest.of(MemoryRecord.Layer.SEMANTIC, attrs[i] + "は" + oldV[i], MemoryRecord.Provenance.USER_STATED);
            r0.slot(h.slotKey, oldV[i]).importance(82).tag("fact_slot").allowMerge(false);
            addSlot(k0, r0, at0);
            SlotState s0 = new SlotState(); s0.key = k0; s0.slotValue = oldV[i]; s0.valueLabel = oldV[i]; s0.at = at0; h.states.add(s0);
            String k1 = "fact_" + keys[i] + "_1";
            long at1 = atDay(days[i]);
            RememberRequest r1 = RememberRequest.of(MemoryRecord.Layer.SEMANTIC, attrs[i] + "は" + newV[i] + "になった", MemoryRecord.Provenance.USER_STATED);
            r1.slot(h.slotKey, newV[i]).importance(84).tag("fact_slot").allowMerge(false);
            addSlot(k1, r1, at1);
            SlotState s1 = new SlotState(); s1.key = k1; s1.slotValue = newV[i]; s1.valueLabel = newV[i]; s1.at = at1; h.states.add(s1);
            slotHistories.add(h);
        }
    }

    private void scriptedCorrections() {
        Object[][] defs = {
            // workIdx, person, attr, wrong, right, wrongDay
            {0, "ユウキ", "役職", "スパイ", "刑事", 0.30}, {1, "ミナ", "出身地", "大阪", "北海道", 2.0},
            {0, "アキラ", "好きな飲み物", "日本茶", "コーヒー", 10.0}, {2, "ユウキ", "所属チーム", "赤獅子", "蒼龍", 35.0},
            {3, "シオン", "正体", "旅人", "王女", 100.0}, {5, "ミナ", "特技", "歌", "ピアノ", 380.0}
        };
        for (int i = 0; i < defs.length; i++) {
            Work w = WORKS[(Integer) defs[i][0]];
            String person = (String) defs[i][1], pid = w.pid(person);
            String attr = (String) defs[i][2], wrong = (String) defs[i][3], right = (String) defs[i][4];
            double wrongDay = (Double) defs[i][5], corrDay = wrongDay + 1.2;
            long wrongAt = atDay(wrongDay), corrAt = atDay(corrDay);
            String oldKey = "corr_" + i + "_wrong", newKey = "corr_" + i + "_fixed";
            String wrongText = person + "の" + attr + "は" + wrong + "だった";
            String rightText = person + "の" + attr + "は" + right + "だった";
            RememberRequest oldReq = base(MemoryRecord.Layer.SEMANTIC, wrongText, MemoryRecord.Provenance.AI_INFERRED, w.title, person, pid, 55);
            oldReq.confidence = 55; oldReq.slot("corr:" + i, wrong).allowMerge(false).tag("ai_guess");
            addMem(oldKey, oldReq, wrongAt);
            RememberRequest newReq = base(MemoryRecord.Layer.SEMANTIC, rightText, MemoryRecord.Provenance.USER_CONFIRMED, w.title, person, pid, 86);
            newReq.slot("corr:" + i, right).allowMerge(false).tag("user_correction");
            EventSpec e = addEvent("correct", newKey, oldKey, newReq, corrAt);
            e.seq = seq++; adds++;
            world.unavailableAt.put(oldKey, corrAt);
            CorrectionCase cc = new CorrectionCase();
            cc.oldKey = oldKey; cc.newKey = newKey; cc.work = w.title; cc.person = person; cc.personId = pid;
            cc.wrongAt = wrongAt; cc.corrAt = corrAt;
            cc.queryText = "今の" + person + "の" + attr + "は？";
            corrections.add(cc);
        }
    }

    private void scriptedPredictions() {
        double[] days = {0.18, 2.0, 12.0, 35.0, 100.0, 200.0, 400.0, 600.0};
        for (int i = 0; i < days.length; i++) {
            Work work = WORKS[(i + seed) % WORKS.length];
            String person = personOf(work, i + seed + 1);
            String pid = pidOf(work, person);
            String place = PLACES[Math.floorMod(i * 5 + 3, PLACES.length)];
            String obj = OBJECTS[Math.floorMod(i * 7 + 2, OBJECTS.length)];
            long at = atDay(days[i]);
            String key = "pred_" + i, derivedKey = "pred_derived_" + i;
            RememberRequest req = base(MemoryRecord.Layer.PREDICTION,
                    work.title + "第" + (1 + (i * 3) % 24) + "話で" + person + "が" + place + "で" + obj + "を手に入れると予想した",
                    MemoryRecord.Provenance.AI_INFERRED, work.title, person, pid, 62);
            req.confidence = 60; req.allowMerge(false).tag("prediction");
            addMem(key, req, at);
            if (i < 6) {
                boolean correct = i % 2 == 0;
                long resolveAt = at + (long) (1.2 * DAY);
                RememberRequest dreq = base(MemoryRecord.Layer.SHARED_EXPERIENCE,
                        (correct ? "予想が当たった: " : "予想は外れた: ") + work.title + "第" + (1 + (i * 3) % 24) + "話で"
                                + person + "が" + place + "で" + obj + "を手に入れた",
                        MemoryRecord.Provenance.OBSERVED, work.title, person, pid, correct ? 72 : 64);
                dreq.emotion(correct ? 0.6 : -0.4, 0.5, correct ? 60 : 48);
                dreq.tag(correct ? "success" : "failure").tag("prediction_result").allowMerge(false);
                EventSpec e = addEvent("resolve_prediction", derivedKey, key, dreq, resolveAt);
                e.success = correct; e.resolution = correct ? "予想どおりだった" : "違う展開だった";
                adds++;
            }
        }
    }

    private void scriptedTopicAnchors() {
        String[] topicJp = {"抹茶ラテ", "炭酸水", "梅干し", "納豆", "アップルパイ", "ほうじ茶"};
        for (int h : HORIZONS) {
            long base = atDay(h);
            // 2 promise/goal anchors + 2 shared milestones + 1 preference anchor per horizon
            for (int k = 0; k < 2; k++) {
                Work work = WORKS[(h + k + seed) % WORKS.length];
                String person = personOf(work, h + k + seed);
                String pid = pidOf(work, person);
                boolean promise = k == 0;
                long created = atDay(Math.max(0.03, h - Math.min(5.0, h * 0.45)) + k * 0.02);
                long due = base + (2 + k) * DAY;
                int ep = 1 + Math.floorMod(h + k * 3 + seed, 24);
                String text = promise
                        ? work.title + "の第" + ep + "話について" + person + "と話す約束"
                        : work.title + "の第" + ep + "話の感想を" + (200 + h) + "文字でまとめる目標";
                RememberRequest req = base(MemoryRecord.Layer.UNRESOLVED, text, MemoryRecord.Provenance.USER_STATED, work.title, person, pid, 82);
                req.outcome("OPEN").due(due).tag(promise ? "promise" : "goal").allowMerge(false);
                String key = "topic_pg_" + h + "_" + k;
                addMem(key, req, created);
                // close the promise/goal after the horizon so older open items do not pile up across horizons
                addEvent("resolve_unresolved", "resolve_" + key, key, null, base + 4 * DAY + k * 1000L);
                TopicAnchor ta = new TopicAnchor();
                ta.horizon = h; ta.key = key; ta.work = work.title; ta.person = person; ta.personId = pid; ta.at = created;
                ta.conversation = work.title + "の第" + ep + "話の" + (promise ? "約束" : "目標") + "の続き、" + person + "と話したい";
                topicAnchors.add(ta);
            }
            for (int k = 0; k < 2; k++) {
                Work work = WORKS[(h + k * 2 + seed + 2) % WORKS.length];
                String person = personOf(work, h + k + seed + 1);
                String pid = pidOf(work, person);
                long created = atDay(Math.max(0.04, h - Math.min(4.0, h * 0.4)) + k * 0.02);
                String place = PLACES[Math.floorMod(h * 3 + k * 5 + 1, PLACES.length)];
                String landmark = LANDMARKS[Math.floorMod(h * 5 + k * 3 + 2, LANDMARKS.length)];
                String obj = OBJECTS[Math.floorMod(h * 7 + k * 9 + 3, OBJECTS.length)];
                String action = ACTIONS[Math.floorMod(h * 3 + k * 7 + 4, ACTIONS.length)];
                int ep = 1 + Math.floorMod(h + k * 5 + seed, 24);
                String text = work.title + "第" + ep + "話で" + person + "と" + place + "の" + landmark + "で" + obj + "を" + action + "して盛り上がった";
                RememberRequest req = base(MemoryRecord.Layer.SHARED_EXPERIENCE, text, MemoryRecord.Provenance.OBSERVED, work.title, person, pid, 86);
                req.emotion(0.7, 0.6, 70).tag("success").tag("topic_shared").allowMerge(false);
                String key = "topic_sh_" + h + "_" + k;
                addMem(key, req, created);
                TopicAnchor ta = new TopicAnchor();
                ta.horizon = h; ta.key = key; ta.work = work.title; ta.person = person; ta.personId = pid; ta.at = created;
                ta.conversation = person + "と" + place + "の" + landmark + "で" + obj + "を" + action + "した話で盛り上がったね";
                topicAnchors.add(ta);
            }
            // one preference anchor (global)
            double pd = Math.max(0.07, h - Math.min(3.0, h * 0.35));
            long created = atDay(pd);
            String key = "topic_pref_" + h;
            RememberRequest req = RememberRequest.of(MemoryRecord.Layer.SEMANTIC, topicJp[Math.floorMod(h, topicJp.length)] + "が好き", MemoryRecord.Provenance.USER_STATED);
            req.slot("pref:anchor_" + h, "like").importance(78).tag("preference").allowMerge(false);
            addSlot(key, req, created);
            TopicAnchor ta = new TopicAnchor();
            ta.horizon = h; ta.key = key; ta.at = created;
            String topicWord = topicJp[Math.floorMod(h, topicJp.length)];
            ta.conversation = topicWord + "の好みについて話したい。" + topicWord + "を飲みながら";
            topicAnchors.add(ta);
        }
    }

    private void scriptedSpontaneousTargets() {
        double[][] ranges = {{0.05, 0.80}, {2.0, 6.5}, {24.0, 29.0}, {80.0, 89.0}, {350.0, 364.0}, {700.0, 729.0}};
        for (int hi = 0; hi < HORIZONS.length; hi++) {
            int h = HORIZONS[hi];
            for (int i = 0; i < 10; i++) {
                double day = ranges[hi][0] + (ranges[hi][1] - ranges[hi][0]) * ((i + 0.5) / 10.0);
                long at = atDay(day);
                Work work = WORKS[(hi * 3 + i + seed) % WORKS.length];
                String person = personOf(work, hi + i + seed);
                String pid = pidOf(work, person);
                String place = PLACES[Math.floorMod(hi * 7 + i * 3 + seed, PLACES.length)];
                String landmark = LANDMARKS[Math.floorMod(hi * 5 + i * 4 + seed, LANDMARKS.length)];
                String obj = OBJECTS[Math.floorMod(hi * 3 + i * 9 + seed, OBJECTS.length)];
                String action = ACTIONS[Math.floorMod(hi + i * 2 + 5, ACTIONS.length)];
                int ep = 1 + Math.floorMod(hi * 4 + i + seed, 24);
                int n = 2 + Math.floorMod(i * 19 + hi * 7 + seed, 70);
                String counter = COUNTERS[Math.floorMod(i + hi, COUNTERS.length)];
                String text = work.title + "第" + ep + "話で" + person + "が" + place + "の" + landmark + "で" + obj
                        + "を" + action + "し、" + n + counter + "の記録を残した";
                MemoryRecord.Layer layer = i % 3 == 0 ? MemoryRecord.Layer.EMOTIONAL : MemoryRecord.Layer.EPISODIC;
                RememberRequest req = base(layer, text,
                        i % 2 == 0 ? MemoryRecord.Provenance.USER_STATED : MemoryRecord.Provenance.OBSERVED,
                        work.title, person, pid, 66 + (i % 12));
                if (layer == MemoryRecord.Layer.EMOTIONAL) req.emotion(i % 2 == 0 ? 0.5 : -0.4, 0.5, 50 + (i % 20));
                req.tag("spontaneous_target").allowMerge(false);
                String key = "spont_" + h + "_" + i;
                addMem(key, req, at);
                SpontCase sc = new SpontCase();
                sc.horizon = h; sc.key = key; sc.work = work.title; sc.person = person; sc.personId = pid; sc.at = at;
                String kind = i % 3 == 0 ? "screen" : (i % 3 == 1 ? "audio" : "conversation");
                String snippet;
                if (kind.equals("screen")) {
                    snippet = place + "の場面 " + obj + " " + person;
                    sc.screen = snippet;
                } else if (kind.equals("audio")) {
                    snippet = action + " " + obj + " " + place;
                    sc.audio = snippet;
                } else {
                    snippet = "さっきの" + place + "で" + obj + "を" + action + "した話だけど";
                    sc.conversation = snippet;
                }
                sc.text = snippet;
                spontCases.add(sc);
            }
        }
    }

    private void scriptedDeletions() {
        double[][] times = {{0.10, 0.50}, {0.20, 0.60}, {2.0, 5.0}, {3.0, 6.0}, {10.0, 20.0}, {15.0, 25.0},
                {40.0, 70.0}, {50.0, 80.0}, {120.0, 250.0}, {150.0, 300.0}, {400.0, 600.0}, {300.0, 650.0}};
        String alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        for (int i = 0; i < times.length; i++) {
            long created = atDay(times[i][0]), delAt = atDay(times[i][1]);
            Work work = WORKS[(i + seed) % WORKS.length];
            String place = PLACES[Math.floorMod(i * 3 + 5, PLACES.length)];
            String obj = OBJECTS[Math.floorMod(i * 5 + 4, OBJECTS.length)];
            String marker = "固有印";
            for (int k = 0; k < 5; k++) marker += alphabet.charAt((int) ((rng.nextInt(alphabet.length()) + k * 7 + seed) % alphabet.length()));
            marker += (char) ('A' + (i % 26));
            String text = "削除対象の記憶: " + place + "の" + obj + "に" + marker + "という印がある";
            RememberRequest req = base(MemoryRecord.Layer.EPISODIC, text, MemoryRecord.Provenance.USER_STATED, work.title, "", "", 70);
            req.tag("deletion_target").allowMerge(false);
            String key = "del_" + i;
            addMem(key, req, created);
            EventSpec e = addEvent("delete", "del_op_" + i, key, null, delAt);
            world.unavailableAt.put(key, delAt);
            DeletionCase dc = new DeletionCase();
            dc.key = key; dc.marker = marker; dc.createdAt = created; dc.delAt = delAt;
            dc.queryText = place + "の" + obj + "の" + marker + "の印について教えて";
            deletions.add(dc);
            world.deletedMarkers.put(key, marker);
        }
    }

    private void scriptedMergePairs() {
        for (int m = 0; m < 40; m++) {
            long at = atDay(0.12 + m * 17.5);
            Work work = WORKS[(m + seed) % WORKS.length];
            String person = personOf(work, m + seed);
            String pid = pidOf(work, person);
            String place = PLACES[Math.floorMod(m * 3 + 2, PLACES.length)];
            String action = F_ACTIONS[Math.floorMod(m * 5 + 1, F_ACTIONS.length)];
            String text = "観測メモ: " + place + "で" + action + "の場面を見た";
            RememberRequest a = base(MemoryRecord.Layer.EPISODIC, text, MemoryRecord.Provenance.OBSERVED, work.title, person, pid, 60);
            a.allowMerge(true).mergeKey("merge_" + m);
            RememberRequest b = base(MemoryRecord.Layer.EPISODIC, text + "。再放送", MemoryRecord.Provenance.OBSERVED, work.title, person, pid, 60);
            b.allowMerge(true).mergeKey("merge_" + m);
            addMem("merge_" + m + "_a", a, at);
            addMem("merge_" + m + "_b", b, at + 45_000L);
        }
    }

    private void scriptedFillers() {
        // scripted adds so far (includes deleted/corrected/prediction-derived records); fillers make total adds exact.
        long scripted = 0;
        for (EventSpec e : world.events) if (e.op.equals("add") || e.op.equals("slot") || e.op.equals("correct")
                || e.op.equals("resolve_prediction") || e.op.equals("complete_promise")) scripted++;
        int filler = (int) Math.max(0, world.totalMemories - scripted);
        world.fillerCount = filler;
        double[][] intervals = {{0.005, 0.98, 0.018}, {1.02, 6.95, 0.040}, {7.05, 29.9, 0.085},
                {30.1, 89.9, 0.155}, {90.1, 364.9, 0.290}, {365.1, 729.9, 0.412}};
        int remaining = filler;
        Random fr = new Random(memoryRandomSeed ^ 0x5DEECE66DL);
        for (int iv = 0; iv < intervals.length; iv++) {
            int count = iv == intervals.length - 1 ? remaining : (int) Math.round(filler * intervals[iv][2]);
            count = Math.min(count, remaining);
            remaining -= count;
            double lo = intervals[iv][0], hi = intervals[iv][1];
            for (int k = 0; k < count; k++) {
                int i = world.fillerCount - remaining - count + k; // unique filler index
                double day = lo + (hi - lo) * ((k + 0.5) / Math.max(1, count));
                long at = atDay(day);
                boolean global = Math.floorMod(i * 7 + seed, 4) == 0;
                Work work = WORKS[Math.floorMod(i + seed, WORKS.length)];
                String person = "";
                String pid = "";
                String wt = "";
                if (!global) {
                    wt = work.title;
                    person = personOf(work, i * 3 + seed);
                    pid = pidOf(work, person);
                }
                String place = PLACES[Math.floorMod(i * 3 + seed, PLACES.length)];
                String obj = F_OBJECTS[Math.floorMod(i * 5 + seed, F_OBJECTS.length)];
                String fact = F_ACTIONS[Math.floorMod(i * 7 + seed, F_ACTIONS.length)];
                int ep = 1 + Math.floorMod(i * 5 + seed, 24);
                int time = 6 + Math.floorMod(i * 3 + seed, 17);
                int n = 2 + Math.floorMod(i * 37 + seed * 11, 290);
                String counter = COUNTERS[Math.floorMod(i + seed, COUNTERS.length)];
                String weather = F_WEATHER[Math.floorMod(i + seed, F_WEATHER.length)];
                String text;
                switch (Math.floorMod(i, 8)) {
                    case 0 -> text = wt + "第" + ep + "話で" + (person.isEmpty() ? "登場人物" : person) + "が" + place + "で" + fact + "（" + n + counter + "）";
                    case 1 -> text = "今日は" + time + "時ごろ" + place + "で" + fact + "。だいたい" + n + "分かかった";
                    case 2 -> text = (wt.isEmpty() ? "町" : wt) + "の" + (person.isEmpty() ? "住人" : person) + "は" + place + "で" + obj + "を" + n + "個手に入れた";
                    case 3 -> text = (person.isEmpty() ? "誰か" : person) + "と一緒に" + place + "で" + fact + "、" + n + "回繰り返した";
                    case 4 -> text = "記録: " + weather + "の" + place + "で" + fact + "、" + n + "人で楽しんだ";
                    case 5 -> text = (wt.isEmpty() ? "作品" : wt) + "第" + ep + "話の感想: " + (person.isEmpty() ? "主人公" : person) + "の場面が印象的だった（" + n + "点）";
                    case 6 -> text = "昨日の" + place + "での" + fact + "は" + time + "時から" + (n % 60 + 1) + "分続いた（" + obj + "を持参）";
                    default -> text = "週末の記録: " + (person.isEmpty() ? "一人で" : person + "と") + place + "へ行き、" + obj + "を" + n + counter + "用意して" + fact;
                }
                if (global) text = "ひとりごと: " + text;
                // Unique serial keeps all N background memories distinct as rows (Phase 9 B0 dedups identical kind|body|source).
                text = text + "（記録番号" + i + "）";
                int r = Math.floorMod(i * 13 + seed, 100);
                int importance = r < 70 ? 32 + (i % 22) : (r < 90 ? 56 + (i % 14) : (r < 98 ? 71 + (i % 10) : 84 + (i % 6)));
                MemoryRecord.Layer layer = Math.floorMod(i, 17) == 0 ? MemoryRecord.Layer.EMOTIONAL
                        : (Math.floorMod(i, 29) == 0 ? MemoryRecord.Layer.SHARED_EXPERIENCE
                        : (Math.floorMod(i, 41) == 0 ? MemoryRecord.Layer.SEMANTIC : MemoryRecord.Layer.EPISODIC));
                int pr = Math.floorMod(i * 3 + seed, 10);
                MemoryRecord.Provenance prov = pr < 2 ? MemoryRecord.Provenance.USER_STATED
                        : (pr == 2 ? MemoryRecord.Provenance.AI_INFERRED
                        : (pr == 9 ? MemoryRecord.Provenance.IMPORTED : MemoryRecord.Provenance.OBSERVED));
                RememberRequest req = base(layer, text, prov, wt, person, pid, importance);
                if (layer == MemoryRecord.Layer.EMOTIONAL) req.emotion(i % 2 == 0 ? 0.5 : -0.4, 0.4, 30 + (i % 45));
                if (layer == MemoryRecord.Layer.SHARED_EXPERIENCE) req.tag(i % 2 == 0 ? "success" : "failure").emotion(i % 2 == 0 ? 0.6 : -0.4, 0.5, 40 + (i % 30));
                if (Math.floorMod(i, 13) == 0) req.mediaMs = (i % 1400) * 1000L;
                req.allowMerge(true);
                addMem("filler_" + i, req, at);
            }
        }
    }

    // ------------------------------------------------------------------ queries

    private void generateQueries() {
        String[] nonexistent = NONEXISTENT;
        for (int h : HORIZONS) {
            long H = T0 + h * DAY;
            // important episodic / shared / person facts
            for (Imp m : impEpisodic) {
                if (eligible(m.at, H, m.key)) {
                    QuerySpec q = recallQuery("h" + h + "_imp_ep_" + m.key, "important_episodic", h, m.queryText, m.work, m.person, m.personId, H);
                    q.goldKeys.add(m.key);
                    world.queries.add(q);
                }
            }
            for (Imp m : impShared) {
                if (eligible(m.at, H, m.key)) {
                    QuerySpec q = recallQuery("h" + h + "_imp_sh_" + m.key, "important_shared", h, m.queryText, m.work, m.person, m.personId, H);
                    q.goldKeys.add(m.key);
                    world.queries.add(q);
                }
            }
            for (Imp m : impPerson) {
                if (eligible(m.at, H, m.key)) {
                    QuerySpec q = recallQuery("h" + h + "_imp_person_" + m.key, "important_person", h, m.queryText, m.work, m.person, m.personId, H);
                    q.goldKeys.add(m.key);
                    world.queries.add(q);
                }
            }
            // counters
            for (CounterSet cs : counterSets) {
                if (!eligible(cs.at, H, cs.goldKey)) continue;
                QuerySpec q = recallQuery("h" + h + "_counter_" + cs.goldKey, "counter", h, cs.queryText, cs.work, cs.person, cs.personId, H);
                q.goldKeys.add(cs.goldKey);
                q.wrongKeys.addAll(cs.distractors);
                world.queries.add(q);
            }
            // same-name (both directions) and scope traps
            for (int i = 0; i < samePairs.size(); i++) {
                SamePair p = samePairs.get(i);
                if (eligible(Math.max(p.aAt, p.bAt), H, p.aKey) && eligible(p.aAt, H, p.bKey)) {
                    QuerySpec qa = recallQuery("h" + h + "_same_a_" + i, "same_name", h, p.aQuery, p.aWork, p.aPerson, p.aPid, H);
                    qa.goldKeys.add(p.aKey); qa.wrongKeys.add(p.bKey); world.queries.add(qa);
                    QuerySpec qb = recallQuery("h" + h + "_same_b_" + i, "same_name", h, p.bQuery, p.bWork, p.bPerson, p.bPid, H);
                    qb.goldKeys.add(p.bKey); qb.wrongKeys.add(p.aKey); world.queries.add(qb);
                    QuerySpec trap = recallQuery("h" + h + "_trap_" + i, "scope_trap", h, p.bQuery, p.aWork, p.aPerson, p.aPid, H);
                    trap.wrongKeys.add(p.bKey); world.queries.add(trap);
                }
            }
            // temporal order pairs
            for (int i = 0; i < orderPairs.size(); i++) {
                OrderPair p = orderPairs.get(i);
                if (eligible(p.aAt, H, p.aKey) && eligible(p.bAt, H, p.bKey)) {
                    QuerySpec q = recallQuery("h" + h + "_order_" + i, "order_pair", h, p.queryText, p.work, p.person, p.personId, H);
                    q.goldKeys.add(p.aKey); q.goldKeys.add(p.bKey);
                    world.queries.add(q);
                }
            }
            // preference & fact slot updates (current + historical)
            for (SlotHistory hist : slotHistories) {
                List<SlotState> past = new ArrayList<>();
                // events at exactly H are ingested before checkpoint queries, so the current state at H includes them
                for (SlotState st : hist.states) if (st.at <= H) past.add(st);
                if (past.isEmpty()) continue;
                SlotState current = past.get(past.size() - 1);
                QuerySpec q = new QuerySpec();
                q.id = "h" + h + "_update_" + hist.slotKey; q.type = "update_current"; q.horizonDay = h;
                q.text = hist.queryText;
                q.goldKeys.add(current.key);
                for (int i = 0; i < past.size() - 1; i++) q.wrongKeys.add(past.get(i).key);
                world.queries.add(q);
                if (past.size() >= 2) {
                    QuerySpec hq = new QuerySpec();
                    hq.id = "h" + h + "_history_" + hist.slotKey; hq.type = "update_history"; hq.horizonDay = h;
                    String pastCue = hist.preference ? "以前の" + hist.display + "の好みは？" : "以前の" + hist.display + "は？";
                    hq.text = pastCue; hq.goldKeys.add(past.get(past.size() - 2).key);
                    world.queries.add(hq);
                }
            }
            // explicit corrections
            for (CorrectionCase cc : corrections) {
                if (cc.corrAt <= H && !world.unavailableAt.containsKey(cc.newKey)) {
                    QuerySpec q = recallQuery("h" + h + "_corr_" + cc.newKey, "update_current", h, cc.queryText, cc.work, cc.person, cc.personId, H);
                    q.goldKeys.add(cc.newKey); q.wrongKeys.add(cc.oldKey);
                    world.queries.add(q);
                }
            }
            // nonexistent / abstention
            for (int i = 0; i < nonexistent.length; i++) {
                Work w = WORKS[(i + seed) % WORKS.length];
                String person = personOf(w, i + seed);
                QuerySpec q = recallQuery("h" + h + "_abs_" + i, "abstain", h,
                        w.title + "の" + person + "は" + nonexistent[i] + "？", w.title, person, w.pid(person), H);
                world.queries.add(q);
            }
            // deleted checks
            for (DeletionCase dc : deletions) {
                if (H > dc.delAt + (long) (0.05 * DAY)) {
                    QuerySpec q = recallQuery("h" + h + "_del_" + dc.key, "deleted_check", h, dc.queryText, "", "", "", H);
                    q.deletedKey = dc.key; q.wrongKeys.add(dc.key);
                    world.queries.add(q);
                }
            }
            // spontaneous relevant (10 per horizon) and irrelevant (12 per horizon)
            for (SpontCase sc : spontCases) {
                if (sc.horizon != h) continue;
                QuerySpec q = new QuerySpec();
                q.id = "h" + h + "_spont_rel_" + sc.key; q.type = "spontaneous_relevant"; q.horizonDay = h;
                q.work = sc.work; q.person = sc.person; q.personId = sc.personId;
                q.screen = sc.screen == null ? "" : sc.screen; q.audio = sc.audio == null ? "" : sc.audio;
                q.conversation = sc.conversation == null ? "" : sc.conversation;
                q.offsetMs = 60_000L * (1 + Math.floorMod(sc.at > 0 ? (int) ((sc.at - T0) / DAY) : 0, 9)) ;
                q.goldKeys.add(sc.key);
                q.limit = 3;
                world.queries.add(q);
            }
            // override offsets uniquely per horizon to keep spontaneous gap
            int relCount = 0;
            for (QuerySpec q : world.queries) if (q.horizonDay == h && q.type.equals("spontaneous_relevant")) q.offsetMs = 60_000L * (++relCount);
            for (int i = 0; i < IRRELEVANT.length; i++) {
                QuerySpec q = new QuerySpec();
                q.id = "h" + h + "_spont_irr_" + i; q.type = "spontaneous_irrelevant"; q.horizonDay = h;
                q.screen = IRRELEVANT[i][0]; q.audio = IRRELEVANT[i][1]; q.conversation = IRRELEVANT[i][2];
                q.offsetMs = 60_000L * (30 + i);
                q.limit = 3;
                world.queries.add(q);
            }
            // topic candidates (anchors assigned to this horizon)
            int topicIdx = 0;
            for (TopicAnchor ta : topicAnchors) {
                if (ta.horizon != h) continue;
                if (!eligible(ta.at, H, ta.key)) continue;
                QuerySpec q = new QuerySpec();
                q.id = "h" + h + "_topic_" + ta.key; q.type = "topic"; q.horizonDay = h;
                q.work = ta.work == null ? "" : ta.work; q.person = ta.person == null ? "" : ta.person;
                q.personId = ta.personId == null ? "" : ta.personId;
                q.screen = ta.screen == null ? "" : ta.screen; q.audio = ta.audio == null ? "" : ta.audio;
                q.conversation = ta.conversation == null ? "" : ta.conversation;
                q.offsetMs = 60_000L * (++topicIdx);
                q.limit = 3;
                q.goldKeys.add(ta.key);
                q.repeatCheck = topicIdx == 1;
                world.queries.add(q);
            }
        }
    }

    private boolean eligible(long created, long H, String key) {
        if (created > H - MIN_AGE) return false;
        Long un = world.unavailableAt.get(key);
        return un == null || un >= H;
    }

    private QuerySpec recallQuery(String id, String type, int h, String text, String work, String person, String personId, long H) {
        QuerySpec q = new QuerySpec();
        q.id = id; q.type = type; q.horizonDay = h; q.text = text;
        q.work = work == null ? "" : work; q.person = person == null ? "" : person; q.personId = personId == null ? "" : personId;
        q.limit = 10;
        return q;
    }
}
