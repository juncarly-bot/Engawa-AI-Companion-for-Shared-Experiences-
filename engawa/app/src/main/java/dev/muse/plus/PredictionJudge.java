package dev.muse.plus;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Judges a prediction by meaning instead of shared words. Both the prediction and each observed sentence
 * are read into small event frames (who, what kind of event, to whom, done or negated or only attempted,
 * narration or dialogue). A prediction is settled only by an observed frame:
 *  - 的中: same kind of event by the same person (and to the same target when both name one), done.
 *  - 外れ: the same event explicitly not done ("裏切らなかった"), the opposite event (勝つ ↔ 負ける,
 *    生きる ↔ 死ぬ, 和解 ↔ 決別, 受け入れる ↔ 断る, 成功 ↔ 失敗), or a contest won by the other side.
 *  - 部分的に的中: the event happened but by someone else or to another target.
 *  - 決まらない: an attempt ("取り出そうとした"), a promise or claim in dialogue, a different event, or
 *    an observation without the person; the prediction stays open.
 * Dialogue in 「」 never settles a result on its own, since what a character says may be false. The model's
 * check counts only with a quoted sentence that is on the current screen, and that sentence is judged here
 * too: a model "hit" whose sentence says the opposite is overruled. Kinds of events are a small fixed list;
 * a prediction outside it falls back to the stricter word rules in Predictions.
 * No Android dependency, no model call.
 */
final class PredictionJudge {
    enum Verdict { HIT, MISS, PARTIAL, NONE }

    record Frame(Set<String> actors, String kind, Set<String> targets, String thing, boolean negated, boolean attempt,
                 boolean quoted, String text, int at) {
        boolean done() { return !negated && !attempt; }
    }

    record Judgement(Verdict verdict, String rule, String evidence) {
        static final Judgement NONE = new Judgement(Verdict.NONE, "", "");
    }

    /** Kinds of events: stems in the order they are tried (longer first), and the opposite kind. */
    private record Kind(String id, String[] stems, String opposite, boolean symmetric, boolean contest) {
        /** A passive form keeps the subject for these ("カイが連行された" = カイが捕まる); others swap roles. */
        boolean patientSubject() { return PATIENT.contains(id); }
    }
    private static final Set<String> PATIENT = Set.of("advance", "found", "lose", "die", "survive", "reconcile", "split", "leave", "stay", "appear",
            "escape", "arrest", "succeed", "fail", "cry", "meet", "marry");
    /** Kinds whose object matters ("鍵を見つける" is not "地図を見つける"). */
    private static final Set<String> OBJECT = Set.of("find", "get", "steal", "give", "sell", "open", "break");

    private static final List<Kind> KINDS = List.of(
            new Kind("lose", new String[]{"負け", "負けた", "敗れ", "敗北", "敗退", "やられ", "ゲームオーバー", "倒れ", "YOU LOSE", "LOSE"}, "win", false, true),
            new Kind("win", new String[]{"勝利", "勝っ", "勝つ", "勝て", "勝ち", "倒し", "倒す", "倒せ", "倒さ", "撃破", "打ち負か", "優勝", "制し", "クリア", "突破", "YOU WIN", "WIN"}, "lose", false, true),
            new Kind("die", new String[]{"命を落と", "亡くな", "死ん", "死ぬ", "死亡", "息を引き取", "殺され", "帰らぬ人", "息絶え"}, "survive", false, false),
            new Kind("survive", new String[]{"生き延び", "生き残", "一命を取り留め", "助か", "生きて", "無事だ", "無事で"}, "die", false, false),
            new Kind("kill", new String[]{"殺し", "殺す", "殺害", "仕留め"}, "", false, false),
            new Kind("betray", new String[]{"裏切", "寝返", "見捨て", "欺", "騙"}, "", false, false),
            new Kind("save", new String[]{"助け", "救", "守っ", "守る", "守り", "かば", "庇"}, "", false, false),
            new Kind("reconcile", new String[]{"和解", "仲直り", "許し", "許す", "許さ"}, "split", true, false),
            new Kind("split", new String[]{"決別", "絶交", "別れ", "仲違い", "袂を分か"}, "reconcile", true, false),
            new Kind("reveal", new String[]{"打ち明け", "明かし", "明かす", "明かさ", "明か", "白状", "告白", "告げ", "説明し", "説明す", "語っ", "語る", "語り"}, "", false, false),
            // Being found ("ユキが見つかった", "発見された") keeps the one found as the subject; finding is agentive.
            new Kind("found", new String[]{"見つかっ", "見つかる", "見つかり", "見つから", "発見され", "見つけられ", "見つけ出され"}, "", false, false),
            new Kind("find", new String[]{"見つけ", "発見", "探し当て"}, "", false, false),
            new Kind("get", new String[]{"手に入れ", "取り戻", "奪還", "取り出", "取り返", "受け取", "手にし", "手にす", "入手"}, "", false, false),
            new Kind("steal", new String[]{"奪っ", "奪う", "奪わ", "奪い", "盗"}, "", false, false),
            new Kind("give", new String[]{"手渡", "渡し", "渡す", "渡さ", "譲", "差し出"}, "", false, false),
            new Kind("sell", new String[]{"売っ", "売る", "売ら", "売り", "売却"}, "", false, false),
            new Kind("leave", new String[]{"立ち去", "出て行", "出ていっ", "出ていく", "旅立", "去っ", "去る", "去り", "町を出", "を後にし", "をあとにし"}, "stay", false, false),
            new Kind("stay", new String[]{"とどま", "留ま", "残っ", "残る"}, "leave", false, false),
            new Kind("appear", new String[]{"現れ", "出現", "登場", "出てく", "出てき", "姿を見せ"}, "", false, false),
            new Kind("escape", new String[]{"逃げ", "逃れ", "脱出", "逃亡"}, "", false, false),
            new Kind("arrest", new String[]{"逮捕", "連行", "捕ま", "捕らえ"}, "", false, false),
            new Kind("open", new String[]{"開け", "開く", "開い", "開か"}, "", false, false),
            new Kind("break", new String[]{"壊し", "壊す", "壊さ", "破壊", "割っ"}, "", false, false),
            new Kind("succeed", new String[]{"成功", "成し遂げ", "やり遂げ"}, "fail", false, false),
            new Kind("fail", new String[]{"失敗", "しくじ"}, "succeed", false, false),
            new Kind("accept", new String[]{"受け入れ", "引き受け", "承諾", "同意し", "同意す", "サインし", "サインす"}, "refuse", false, false),
            new Kind("refuse", new String[]{"断っ", "断る", "断り", "拒否", "拒ん", "拒む", "拒絶"}, "accept", false, false),
            new Kind("apologize", new String[]{"謝罪", "謝っ", "謝る", "謝り"}, "", false, false),
            new Kind("cry", new String[]{"泣い", "泣く", "泣き", "涙を流"}, "", false, false),
            new Kind("meet", new String[]{"再会", "出会"}, "", true, false),
            new Kind("marry", new String[]{"結婚"}, "", true, false),
            // Games: moving on to the next stage ("次のステージへ進む" is settled by a STAGE CLEAR banner).
            new Kind("advance", new String[]{"STAGE CLEAR", "ステージクリア", "NEXT STAGE", "先へ進", "進む", "進ん", "進め", "進出"}, "", false, false));

    private static final Pattern NAME = Pattern.compile("[\\p{IsKatakana}ー]{2,8}|[\\p{IsHan}]{1,4}(?=さん|くん|ちゃん|様)");
    private static final Pattern THING = Pattern.compile("([\\p{IsHan}\\p{IsKatakana}ー]{1,8})を");
    /** A non-name subject such as "雪の巨人が" or "老船長は", used when no character name acts. */
    private static final Pattern NOUN_ACTOR = Pattern.compile("([\\p{IsHan}\\p{IsKatakana}ー]{1,6})(?:が|は)");
    /** Hearsay and guesses in narration ("…という噂", "…らしい") do not settle anything. */
    private static final Pattern UNCERTAIN_AFTER = Pattern.compile("^[^。！？!?\\n]{0,8}?(?:という噂|との噂|らしい|かもしれ|と言われ|そうだ|ようだ|はずだ|だろう|でしょう)");
    private static final Pattern NEGATED_AFTER = Pattern.compile("^[^。！？!?\\n]{0,4}?(?:なかった|なかっ|ない|ません|ず[にのに、。]?|ずに|ぬ|られず|れず|ることはなかった|すに至らなかった|損ね|そこね|切れなかった)");
    private static final Pattern ATTEMPT_AFTER = Pattern.compile("^[^。！？!?\\n]{0,4}?(?:(?:よ)?うと(?:し|する)|かけ|そうに(?:なっ|なる)|たい|ようとして|つもり|予定|ろうとし)");
    /** Pretence ("助けるふりをして") is not the act. */
    private static final Pattern PRETEND_AFTER = Pattern.compile("^[^。！？!?\\n]{0,4}?(?:ふり|振り|まね|真似)");
    /** Hearsay or guess anywhere in the sentence ("…と噂されていた", "…らしい", "どうやら"). */
    static final Pattern HEARSAY = Pattern.compile("噂|うわさ|らしい|どうやら|かもしれ|と言われ|と伝えられ|との話|という話|と聞い|と囁|とささや|ささやかれ|もちきり|とのこと");
    /** "AしたのはBだった", "AしたのはXではなく、Bだった": the doer is B. */
    private static final Pattern CLEFT = Pattern.compile("^(.*?[たる])のは(?:([\\p{IsKatakana}ー]{2,8})ではなく、?)?(?:[\\p{IsHan}\\p{IsHiragana}]{1,6}の)?([\\p{IsKatakana}ー]{2,8})(?:だった|である|だ|でした)");
    /** "裏切り者はゴウではなかった": the agent noun of a verb denied for a person. */
    private static final Pattern AGENT_DENIED = Pattern.compile("^り?者は([\\p{IsKatakana}ー]{2,8})ではな");
    static final String ANYONE = "（誰も）";
    private static final Pattern PASSIVE_AFTER = Pattern.compile("^[^。！？!?\\n]{0,2}?(?:られ|され|れた|れる)");
    // Subtitles usually have no 「」; first person, second person or spoken endings mark a line as dialogue.
    private static final Pattern SPOKEN = Pattern.compile("僕|俺|私|わたし|あたし|わたくし|うち[がは]|君|お前|あなた|おまえ|[よねぜぞわさ]$|だろ$|でしょ$|かな$|のか$|って$|もん$");
    /** Words that contain a verb stem but mean something else ("盗み見る" is to peek, "明かり" is a light). */
    private static final String[] MASK = {"盗み見", "盗み聞", "見守", "救急", "明かり", "売り場", "売り切れ", "負けず嫌い", "泣き虫", "倒れ込", "開店", "残り時間"};
    private static final Set<String> STOP = Set.of("スコア", "ステージ", "ゲーム", "コメント", "コンボ", "リトライ", "タイム", "ページ", "シーン",
            "ボス", "エンディング", "テレビ", "メール", "クリア", "ゲームオーバー", "ハート", "パワー", "アイテム", "レベル");

    private PredictionJudge() {}

    static String kindOf(String text) {
        for (Frame f : frames(text, Set.of())) return f.kind();
        return "";
    }

    /** Frames of every sentence; text inside 「」 is dialogue. {@code known} are names already in the story. */
    static List<Frame> frames(String text, Set<String> known) {
        List<Frame> out = new ArrayList<>();
        if (text == null || text.isBlank()) return out;
        String t = Normalizer.normalize(text, Normalizer.Form.NFKC);
        // Split dialogue from narration, keeping the speaker (a name right before 「) as the actor of dialogue.
        Matcher q = Pattern.compile("([\\p{IsKatakana}ー]{2,8})?「([^」]{0,120})」?").matcher(t);
        int last = 0;
        StringBuilder narration = new StringBuilder();
        while (q.find()) {
            narration.append(t, last, q.start()).append('。');
            last = q.end();
            for (String s : q.group(2).split("[。！？!?…]+")) sentence(s, true, q.group(1), known, out, null);
        }
        narration.append(t.substring(Math.min(last, t.length())));
        String carry = "";
        for (String s : narration.toString().split("[。！？!?\\n]+|\\s{2,}")) carry = sentence(s, false, null, known, out, carry);
        return out;
    }

    private static String sentence(String s, boolean quoted, String speaker, Set<String> known, List<Frame> out, String carry) {
        String text = s.replaceAll("(?:[0-9]{1,2}:)?[0-9]{1,2}:[0-9]{2}\\s*/\\s*(?:[0-9]{1,2}:)?[0-9]{1,2}:[0-9]{2}", " ").strip();
        if (text.length() < 2) return carry;
        Matcher cleft = CLEFT.matcher(text);
        if (!quoted && cleft.find()) text = cleft.group(3) + "が" + cleft.group(1).replaceAll("^[、\\s]+", "");
        // Every verb of a known kind in the sentence ("裏切って逃げた" has two); a longer stem wins an overlap.
        List<int[]> spans = new ArrayList<>();
        List<Kind> kinds = new ArrayList<>();
        List<String> stems = new ArrayList<>();
        List<Object[]> found = new ArrayList<>();
        String search = text.toUpperCase(Locale.ROOT);
        for (String m : MASK) search = search.replace(m, "＿".repeat(m.length()));
        for (Kind k : KINDS) for (String stem : k.stems()) {
            int at = search.indexOf(stem);
            // ASCII banners ("WIN") only as whole words, so "WINDOW" or "CLOSE" do not count.
            while (at >= 0 && stem.matches("[A-Z ]+") && (at > 0 && Character.isLetter(search.charAt(at - 1))
                    || at + stem.length() < search.length() && Character.isLetter(search.charAt(at + stem.length()))))
                at = search.indexOf(stem, at + 1);
            if (at >= 0) found.add(new Object[]{at, stem, k});
        }
        found.sort((a, b) -> ((String) b[1]).length() - ((String) a[1]).length());
        for (Object[] f : found) {
            int at = (int) f[0], end = at + ((String) f[1]).length();
            boolean overlaps = false, sameKind = false;
            for (int i = 0; i < spans.size(); i++) {
                if (at < spans.get(i)[1] && end > spans.get(i)[0]) overlaps = true;
                if (kinds.get(i) == f[2]) sameKind = true;
            }
            if (overlaps || sameKind) continue;
            spans.add(new int[]{at, end}); kinds.add((Kind) f[2]); stems.add((String) f[1]);
        }
        boolean spoken = quoted || SPOKEN.matcher(text).find();
        boolean hearsay = HEARSAY.matcher(text).find();
        for (int i = 0; i < spans.size(); i++) {
            Frame f = frame(text, spans.get(i)[0], stems.get(i), kinds.get(i), spoken, speaker, known);
            // Narration often drops a subject that the previous sentence of the same text named ("…扉を開けた。中から手紙を見つけた").
            if (f.actors().isEmpty() && !spoken && carry != null && !carry.isEmpty() && f.targets().stream().noneMatch(carry::equals))
                f = new Frame(Set.of(carry), f.kind(), f.targets(), f.thing(), f.negated(), f.attempt(), f.quoted(), f.text(), f.at());
            if (hearsay && !f.attempt()) f = new Frame(f.actors(), f.kind(), f.targets(), f.thing(), f.negated(), true, f.quoted(), f.text(), f.at());
            out.add(f);
        }
        if (spoken) return carry;
        Matcher subject = Pattern.compile("([\\p{IsKatakana}ー]{2,8})(?:は|が)").matcher(text);
        String next = carry;
        while (subject.find()) if (isName(subject.group(1), known)) { next = subject.group(1); break; }
        return next;
    }

    private static Frame frame(String text, int at, String stem, Kind k, boolean quoted, String speaker, Set<String> known) {
        String after = text.substring(at + stem.length());
        String before = text.substring(0, at);
        boolean negated = NEGATED_AFTER.matcher(after).find() || before.endsWith("未");
        boolean attempt = !negated && (ATTEMPT_AFTER.matcher(after).find() || after.startsWith("未遂") || UNCERTAIN_AFTER.matcher(after).find()
                || PRETEND_AFTER.matcher(after).find());
        Matcher denied = AGENT_DENIED.matcher(after);
        boolean agentDenied = denied.find();
        if (agentDenied) negated = true;
        // Potential forms ("見つけられない") look passive; a negated verb is read as active.
        boolean passive = !negated && PASSIVE_AFTER.matcher(after).find() && !k.patientSubject() && !stem.endsWith("され");
        String kind = k.id();
        Set<String> actors = new LinkedHashSet<>(), targets = new LinkedHashSet<>();
        roles(before, known, actors, targets);
        if (passive) {
            // "アキラがカイに倒された": カイ acted on アキラ.
            Set<String> agent = agentsOfPassive(before, known);
            targets = new LinkedHashSet<>(actors);
            actors = agent;
        }
        if (stem.equals("殺され")) targets = new LinkedHashSet<>(); // the one who died stays the actor
        if (agentDenied) { actors = new LinkedHashSet<>(Set.of(denied.group(1))); targets = new LinkedHashSet<>(); }
        if (actors.isEmpty() && quoted && speaker != null && first(before)) actors.add(speaker);
        if (actors.isEmpty() && !quoted && before.contains("誰も") && negated) actors.add(ANYONE);
        if (actors.isEmpty() && !passive) {
            // "トウマの作戦が", "トウマの『完璧な作戦』は": the person whose plan, letter or attempt it is acts.
            Matcher owner = Pattern.compile("([\\p{IsKatakana}ー]{2,8})の[『「]?[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}ー]{0,10}[』」]?(?:が|は)").matcher(before);
            if (owner.find() && isName(owner.group(1), known)) actors.add(owner.group(1));
        }
        if (actors.isEmpty() && !passive) {
            Matcher n = NOUN_ACTOR.matcher(before);
            String noun = "";
            while (n.find()) noun = n.group(1);
            if (!noun.isEmpty() && !STOP.contains(noun)) actors.add(noun.replaceAll("^.*の", ""));
        }
        if (actors.isEmpty() && k.patientSubject() && !quoted) {
            // A headline "灯台守トウマ、逮捕される": a single name without a particle is the one it happens to.
            Matcher names = Pattern.compile("[\\p{IsKatakana}ー]{2,8}").matcher(before);
            List<String> found = new ArrayList<>();
            while (names.find()) if (isName(names.group(), known)) found.add(names.group());
            if (found.size() == 1) actors.add(found.get(0));
        }
        Matcher th = THING.matcher(before);
        String thing = "";
        while (th.find()) if (!isName(th.group(1), known)) thing = th.group(1);
        return new Frame(actors, kind, targets, OBJECT.contains(kind) ? thing : "", negated, attempt, quoted, text, at);
    }

    /** First person in dialogue ("僕が", "私は") or no subject: the speaker is the actor. */
    private static boolean first(String before) {
        return !Pattern.compile("[\\p{IsKatakana}ー]{2,8}(?:が|は)").matcher(before).find();
    }

    private static void roles(String before, Set<String> known, Set<String> actors, Set<String> targets) {
        Matcher m = Pattern.compile("([\\p{IsKatakana}ー]{2,8}|[\\p{IsHan}]{1,4}(?:さん|くん|ちゃん|様))(と|が|は|を|に|から|へ|の)").matcher(before);
        List<String[]> found = new ArrayList<>();
        while (m.find()) {
            String name = m.group(1).replaceAll("(さん|くん|ちゃん|様)$", "");
            if (!isName(name, known)) continue;
            found.add(new String[]{name, m.group(2)});
        }
        for (int i = 0; i < found.size(); i++) {
            String[] f = found.get(i);
            switch (f[1]) {
                case "が", "は" -> actors.add(f[0]);
                case "と" -> {
                    // "ミナとアキラが": both act; "アキラがミナと": a partner.
                    boolean coordinated = i + 1 < found.size() && (found.get(i + 1)[1].equals("が") || found.get(i + 1)[1].equals("は"));
                    (coordinated ? actors : targets).add(f[0]);
                }
                case "を", "に", "から", "へ" -> targets.add(f[0]);
                default -> { }
            }
        }
    }

    private static Set<String> agentsOfPassive(String before, Set<String> known) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = Pattern.compile("([\\p{IsKatakana}ー]{2,8})(?:に|によって)").matcher(before);
        while (m.find()) if (isName(m.group(1), known)) out.add(m.group(1));
        return out;
    }

    private static boolean isName(String w, Set<String> known) {
        if (w == null || w.length() < 2) return false;
        if (known.contains(w)) return true;
        return w.matches("[\\p{IsKatakana}ー]{2,8}") && !STOP.contains(w);
    }

    // ------------------------------------------------------------------ judging

    /**
     * Judges one prediction against the sentences observed now. {@code canon} maps a name to the story's
     * canonical name (aliases), {@code known} are the story's names. Returns NONE when nothing settles it.
     */
    /** The player in a game prediction ("このボス戦に勝つ") and in a game screen without a named actor. */
    static final String PLAYER = "（プレイヤー）";

    static Judgement judge(String subject, String expect, List<String> observed, Set<String> known, UnaryOperator<String> canon) {
        List<Frame> seen = new ArrayList<>();
        for (String o : observed) seen.addAll(frames(o, known));
        return judgeFrames(subject, expect, seen, known, canon);
    }

    /** As {@link #judge} with the observation already read (one reading serves every open prediction). */
    static Judgement judgeFrames(String subject, String expect, List<Frame> observed, Set<String> known, UnaryOperator<String> canon) {
        Frame want = predicted(subject, expect, known);
        if (want == null) return Judgement.NONE;
        boolean game = "game".equalsIgnoreCase(subject == null ? "" : subject.strip());
        Judgement best = Judgement.NONE;
        for (Frame f : observed) {
            Frame seen = game && f.actors().isEmpty()
                    ? new Frame(Set.of(PLAYER), f.kind(), f.targets(), f.thing(), f.negated(), f.attempt(), f.quoted(), f.text(), f.at()) : f;
            Judgement j = compare(want, seen, canon);
            if (rank(j.verdict()) > rank(best.verdict())) best = j;
        }
        return best;
    }

    /** The prediction's own frame; the model's "about" fills a missing actor. Null outside the known kinds. */
    static Frame predicted(String subject, String expect, Set<String> known) {
        List<Frame> fs = frames(expect, known);
        if (fs.isEmpty()) return null;
        // The main verb of a Japanese sentence is the last one ("灯台を売ることに同意する" predicts agreeing).
        Frame f = fs.get(0);
        for (Frame x : fs) if (x.at() > f.at()) f = x;
        Set<String> actors = new LinkedHashSet<>(f.actors());
        String s = subject == null ? "" : subject.strip();
        if (actors.isEmpty() && !s.isEmpty() && !"game".equalsIgnoreCase(s)) actors.add(s);
        if (actors.isEmpty() && "game".equalsIgnoreCase(s)) actors.add(PLAYER);
        // A predicted "X does not do Y" is the prediction of the negation: flip the expected outcome.
        return new Frame(actors, f.kind(), f.targets(), f.thing(), f.negated(), false, false, f.text(), f.at());
    }

    /** "AがBに負けた" is "BがAに勝った": one frame for one contest. */
    private static Frame contest(Frame f) {
        if (!f.kind().equals("lose") || f.targets().isEmpty()) return f;
        return new Frame(f.targets(), "win", f.actors(), f.thing(), f.negated(), f.attempt(), f.quoted(), f.text(), f.at());
    }

    static Judgement compare(Frame want, Frame seen, UnaryOperator<String> canon) {
        if (seen.quoted() || seen.attempt()) return Judgement.NONE;
        // "セリがカゲに負ける" against "セリは負けなかった": compare as written first, then as one contest.
        Judgement direct = compareOnce(want, seen, canon);
        if (direct.verdict() != Verdict.NONE) return direct;
        Frame w = contest(want), s = contest(seen);
        if (w == want && s == seen) return direct;
        return compareOnce(w, s, canon);
    }

    private static Judgement compareOnce(Frame want, Frame seen, UnaryOperator<String> canon) {
        Kind wk = kind(want.kind()), sk = kind(seen.kind());
        if (wk == null || sk == null) return Judgement.NONE;
        Set<String> wa = canon(want.actors(), canon), wt = canon(want.targets(), canon);
        Set<String> sa = canon(seen.actors(), canon), st = canon(seen.targets(), canon);
        if (wk.symmetric()) { wa.addAll(wt); wt.clear(); sa.addAll(st); st.clear(); }
        // "誰も…なかった": nobody did it, including the predicted person.
        if (sa.contains(ANYONE)) { sa = new LinkedHashSet<>(wa); }
        // Killing fails when the victim is seen alive afterwards.
        if (wk.id().equals("kill") && sk.id().equals("survive") && seen.done() && !wt.isEmpty() && intersects(wt, sa))
            return new Judgement(want.negated() ? Verdict.HIT : Verdict.MISS, "対象が生きていた", seen.text());
        boolean actorKnown = !wa.isEmpty() && !sa.isEmpty();
        boolean sameActor = wa.isEmpty() || !sa.isEmpty() && (wk.symmetric() ? sa.containsAll(wa) || wa.containsAll(sa) : intersects(wa, sa));
        boolean otherActor = actorKnown && !intersects(wa, sa) && !wk.symmetric();
        boolean targetOk = wt.isEmpty() || st.isEmpty() || intersects(wt, st);
        boolean thingOk = want.thing().isEmpty() || seen.text().contains(want.thing()) || seen.thing().isEmpty();
        boolean predictedNot = want.negated();
        String line = seen.text();
        if (wk.id().equals(sk.id())) {
            if (sa.isEmpty() && !wa.isEmpty()) return Judgement.NONE; // no person in the observation
            if (sameActor && targetOk && thingOk) {
                if (seen.done()) return new Judgement(predictedNot ? Verdict.MISS : Verdict.HIT, predictedNot ? "予想と逆の出来事" : "同じ出来事", line);
                if (seen.negated()) return new Judgement(predictedNot ? Verdict.HIT : Verdict.MISS, predictedNot ? "同じ出来事" : "起きなかったと明示", line);
            }
            // A contest won by the other side.
            if (wk.contest() && seen.done() && !predictedNot && actorKnown && intersects(wt, sa) && (st.isEmpty() || intersects(wa, st)))
                return new Judgement(Verdict.MISS, "相手側が勝った", line);
            boolean sameObject = !wt.isEmpty() ? intersects(wt, st)
                    : !want.thing().isEmpty() && seen.text().contains(want.thing());
            if (seen.done() && !predictedNot && (otherActor && sameObject || sameActor && (!targetOk || !thingOk)))
                return new Judgement(Verdict.PARTIAL, otherActor ? "別の人物が同じことをした" : "相手が違う", line);
            return Judgement.NONE;
        }
        if (wk.opposite().equals(sk.id()) && sameActor && !wa.isEmpty() && seen.done() && targetOk)
            return new Judgement(predictedNot ? Verdict.HIT : Verdict.MISS, "反対の出来事", line);
        return Judgement.NONE;
    }

    /**
     * The model's claimed result for a prediction, counted only if its quoted evidence is on the current
     * screen and mentions the person; the quoted sentence is then judged like any observation.
     */
    static Judgement grounded(String subject, String expect, String claim, String quote, List<String> observed, Set<String> known,
                              UnaryOperator<String> canon) {
        if (quote == null || quote.isBlank() || claim == null) return Judgement.NONE;
        // The prompt shows player clocks as "（再生位置 …）"; the model often copies that note into its quote.
        quote = quote.replaceAll("[（(]再生位置[^）)]*[）)]", "").replaceAll("(?:[0-9]{1,2}:)?[0-9]{1,2}:[0-9]{2}\\s*/\\s*(?:[0-9]{1,2}:)?[0-9]{1,2}:[0-9]{2}", "");
        String q = flat(quote);
        if (q.length() < 4) return Judgement.NONE;
        boolean onScreen = false;
        for (String o : observed) if (flat(NarrativeMemory.withoutClock(o).replaceAll("[（(]再生位置[^）)]*[）)]", "")
                .replaceAll("(?:[0-9]{1,2}:)?[0-9]{1,2}:[0-9]{2}\\s*/\\s*(?:[0-9]{1,2}:)?[0-9]{1,2}:[0-9]{2}", "")).contains(q)) { onScreen = true; break; }
        if (!onScreen) return new Judgement(Verdict.NONE, "モデルの根拠が画面に無い", "");
        String s = subject == null ? "" : subject.strip();
        if (!s.isEmpty() && !"game".equalsIgnoreCase(s) && !q.contains(flat(canon.apply(s))) && !q.contains(flat(s)))
            return new Judgement(Verdict.NONE, "モデルの根拠に人物が無い", "");
        Judgement device = judge(subject, expect, List.of(quote), known, canon);
        if (device.verdict() != Verdict.NONE) {
            Verdict said = switch (claim) { case "hit" -> Verdict.HIT; case "miss" -> Verdict.MISS; case "partial" -> Verdict.PARTIAL; default -> Verdict.NONE; };
            return said == device.verdict() ? new Judgement(device.verdict(), "モデルの判定と画面が一致", device.evidence())
                    : new Judgement(device.verdict(), "画面の文によりモデルの判定を訂正", device.evidence());
        }
        return new Judgement(Verdict.NONE, "画面の文から判定できない", "");
    }

    private static String flat(String s) {
        return s == null ? "" : Normalizer.normalize(s, Normalizer.Form.NFKC).replaceAll("[\\s「」『』、。！？!?…・]", "").toLowerCase(Locale.ROOT);
    }

    private static Kind kind(String id) { for (Kind k : KINDS) if (k.id().equals(id)) return k; return null; }
    private static int rank(Verdict v) { return switch (v) { case HIT, MISS -> 2; case PARTIAL -> 1; default -> 0; }; }
    private static boolean intersects(Set<String> a, Set<String> b) { for (String x : a) if (b.contains(x)) return true; return false; }
    private static Set<String> canon(Set<String> names, UnaryOperator<String> canon) {
        Set<String> out = new LinkedHashSet<>();
        for (String n : names) out.add(canon == null ? n : canon.apply(n));
        return out;
    }

    /** For tests and the eval: verdicts of all known kinds as text. */
    static String describe(Frame f) {
        return String.join("・", f.actors()) + " " + f.kind() + (f.targets().isEmpty() ? "" : " →" + String.join("・", f.targets()))
                + (f.thing().isEmpty() ? "" : " [" + f.thing() + "]") + (f.negated() ? " 否定" : "") + (f.attempt() ? " 未遂" : "") + (f.quoted() ? " 台詞" : "");
    }

    static Map<String, String> kinds() {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        for (Kind k : KINDS) m.put(k.id(), k.opposite());
        return m;
    }
}
