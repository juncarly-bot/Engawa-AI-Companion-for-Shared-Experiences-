package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Engawa's own predictions about a work or a game, and their later check. Device rules decide every
 * result: a model may propose a prediction and suggest a check, but a result is only recorded when a
 * later observation (story position after the prediction and not beyond the viewing position) contains
 * the predicted subject and words, or when an explicit game result banner is seen. Otherwise the
 * prediction stays open and expires as "判定不能". A recorded prediction is never rewritten.
 */
final class Predictions {
    /** REVISED: Engawa changed its mind before any result; the old record is kept as it was made. */
    enum Status { OPEN, HIT, MISS, PARTIAL, UNDECIDABLE, REVISED;
        String label() {
            return switch (this) { case OPEN -> "未決"; case HIT -> "的中"; case MISS -> "外れ"; case PARTIAL -> "部分的に的中";
                case REVISED -> "考え直し"; default -> "判定不能"; };
        }
    }

    static final class Prediction {
        long id, made, pos = -1, resolvedWall, resolvedPos = -1, revises, revisedBy;
        /** rule: how the result was decided (e.g. "同じ出来事", "反対の出来事", "語の一致"), for display and the eval. */
        String scope = "", title = "", subject = "", expect = "", basis = "", kind = "event", evidence = "", said = "", rule = "";
        int confidence;
        Status status = Status.OPEN;
        boolean disabled;
        /** The stored form of a proposed expectation (for matching a proposal with its record). */
        static String clip(String expect) { return clean(expect, 40); }
        String describe() {
            return "予想#" + id + "「" + expect + "」（確信度" + confidence + "、根拠: " + basis
                    + (pos >= 0 ? "、" + StoryGraph.describe(pos) : "") + "）" + (status == Status.OPEN ? "" : " → " + status.label()
                    + (evidence.isEmpty() ? "" : "（" + evidence + "）"))
                    + (revisedBy > 0 ? " → 予想#" + revisedBy + "へ" : "") + (revises > 0 ? "（予想#" + revises + "を考え直した）" : "");
        }
    }

    /** The optional "predict" and "check" fields of an observation answer, validated as untrusted data. */
    /** revises: id of an earlier open prediction the model says it reconsiders (0 = none). */
    record Guess(String subject, String expect, String basis, int confidence, long revises) {
        Guess(String subject, String expect, String basis, int confidence) { this(subject, expect, basis, confidence, 0); }
    }

    static Guess guess(String raw) {
        try {
            if (raw == null || raw.length() > 6144) return null;
            JSONObject o = new JSONObject(ObservationDecision.json(raw));
            JSONObject story = o.optJSONObject("story");
            Object v = o.has("predict") ? o.opt("predict") : story == null ? null : story.opt("predict");
            if (!(v instanceof JSONObject g)) return null;
            Object c = g.opt("confidence");
            int confidence = c instanceof Integer n ? n : c instanceof Number d && d.doubleValue() > 0 && d.doubleValue() < 1 ? (int) Math.round(d.doubleValue() * 100) : -1;
            String expect = g.optString("expect"), basis = g.optString("basis");
            if (!(g.opt("expect") instanceof String) || !(g.opt("basis") instanceof String) || expect.length() > 60 || basis.length() > 80) return null;
            long revises = g.opt("revises") instanceof Integer r && r > 0 ? r : 0;
            return new Guess(g.opt("about") instanceof String a ? a : "", expect, basis, confidence, revises);
        } catch (Exception invalid) { return null; }
    }

    static java.util.Map<Long, String> checks(String raw) {
        java.util.Map<Long, String> out = new java.util.HashMap<>();
        try {
            if (raw == null || raw.length() > 6144) return out;
            JSONObject o = new JSONObject(ObservationDecision.json(raw));
            JSONObject story = o.optJSONObject("story");
            JSONArray a = o.optJSONArray("check");
            if (a == null && story != null) a = story.optJSONArray("check");
            for (int i = 0; a != null && i < a.length() && i < 4; i++) {
                JSONObject x = a.optJSONObject(i);
                if (x == null || !(x.opt("id") instanceof Integer id)) continue;
                String r = x.optString("result");
                String quote = x.opt("evidence") instanceof String q && !q.isBlank() && q.length() <= 120 ? q.strip() : "";
                if (r.equals("hit") || r.equals("miss") || r.equals("partial")) out.put((long) id, quote.isEmpty() ? r : r + ":" + quote);
            }
        } catch (Exception invalid) { /* no checks */ }
        return out;
    }

    /** A judged prediction, for the feeling and the next remark. */
    record Result(Prediction prediction, Appraisal.Feeling feeling) {}

    static final int MAX_OPEN_PER_SCOPE = 3, CAPACITY = 300;
    /** A story prediction without evidence for two episodes (or 90 minutes of a film) is undecidable. */
    // Four episodes (was two): a foreshadowing guess in episode 1 is often answered in episode 3 (Phase 8 sessions).
    static final long STORY_HORIZON = 4 * StoryGraph.EPISODE, FILM_HORIZON = 90 * 60000L, GAME_HORIZON = 6 * 3600000L;
    private static final Pattern WIN = Pattern.compile("勝|クリア|倒せ|倒す|突破|成功|優勝|win", Pattern.CASE_INSENSITIVE);
    private static final Pattern LOSE = Pattern.compile("負け|ゲームオーバー|やられ|失敗|lose", Pattern.CASE_INSENSITIVE);
    // Not predictions: questions, open alternatives ("倒すか和解するか") and wondering ("どうなるか").
    private static final Pattern NOT_A_PREDICTION = Pattern.compile(
            "[？?]|誰|なぜ|どこ[でにへがを]|どちら|どう(なる|する|なった|影響|動く|受け止め)|どう[^、。]{0,8}か|何(が|を)(起き|する)|か[、,]|するか$|か$|か。$|かも$|かな$|だろう$|でしょう$|の続き$");
    private static final Pattern NEGATION = Pattern.compile("ない|なかった|ません|ず[、。に]|ずじまい|ず$|ぬまま|失敗|未遂|やめ");

    private final List<Prediction> items = new ArrayList<>();
    private long nextId = 1;

    List<Prediction> all() { return items; }

    /**
     * Records a prediction proposed in an observation answer. {@code evidence} is what was observed so far
     * (screen text and the work context); a basis that shares nothing with it is rejected as ungrounded.
     */
    Prediction propose(String scope, String title, String subject, String expect, String basis, int confidence,
                       boolean game, long pos, long wall, String evidence, String said) {
        return propose(scope, title, subject, expect, basis, confidence, game, pos, wall, evidence, said, 0);
    }

    /**
     * {@code revises} names an open prediction being reconsidered. Without it, an open prediction about the
     * same named subject whose expectation shares words with the new one is taken as the one revised. The
     * revised record keeps its text, basis and time; it only gains status REVISED and a link to the new one.
     */
    Prediction propose(String scope, String title, String subject, String expect, String basis, int confidence,
                       boolean game, long pos, long wall, String evidence, String said, long revises) {
        String e = clean(expect, 40), b = clean(basis, 60), s = clean(subject, 20);
        // confidence 0 is the prompt's placeholder copied as is (Qwen3.5 4B in tools/eval): no stated belief.
        if (scope == null || scope.isEmpty() || e.isEmpty() || b.isEmpty() || confidence < 1 || confidence > 100) return null;
        if (rejectReason(s, e, b, evidence) != null) return null;
        int open = 0;
        Prediction weakest = null, revised = null;
        for (Prediction p : items) {
            if (!p.scope.equals(scope) || p.disabled || p.status != Status.OPEN) continue;
            if (Rules.duplicate(p.expect, e)) return null;
            if (p.id == revises || revises == 0 && revised == null && sameQuestion(p, s, e)) { revised = p; continue; }
            open++;
            if (weakest == null || p.confidence < weakest.confidence) weakest = p;
        }
        // At the limit a more confident guess replaces the weakest open one (judged undecidable, no feeling);
        // in tools/eval vague early guesses otherwise blocked every later one.
        if (open >= MAX_OPEN_PER_SCOPE) {
            if (weakest == null || confidence <= weakest.confidence) return null;
            weakest.status = Status.UNDECIDABLE; weakest.resolvedWall = wall; weakest.evidence = "より確かな予想に置き換え";
        }
        Prediction p = new Prediction();
        p.id = nextId++; p.scope = scope; p.title = title == null ? "" : title; p.subject = s; p.expect = e; p.basis = b;
        p.confidence = confidence; p.pos = pos; p.made = wall; p.said = clean(said, 120);
        if (revised != null) {
            revised.status = Status.REVISED; revised.revisedBy = p.id; revised.resolvedWall = wall; revised.resolvedPos = pos;
            p.revises = revised.id;
        }
        if (game) p.kind = LOSE.matcher(e).find() ? "loss" : WIN.matcher(e).find() ? "win" : "event";
        items.add(p);
        while (items.size() > CAPACITY) items.remove(0);
        return p;
    }

    /** Same named subject and overlapping expectation (without the name): a change of mind, not a new guess. */
    private static boolean sameQuestion(Prediction p, String subject, String expect) {
        if (subject.isEmpty() || "game".equalsIgnoreCase(subject) || !p.subject.equals(subject)) return false;
        return Rules.relevance(p.expect.replace(subject, ""), expect.replace(subject, "")) >= 2;
    }

    /** Oldest first: the predictions that led to {@code id} through revisions, then {@code id}. */
    List<Prediction> history(long id) {
        List<Prediction> chain = new ArrayList<>();
        Prediction p = find(id);
        java.util.Set<Long> seen = new java.util.HashSet<>();
        while (p != null && seen.add(p.id)) { chain.add(0, p); p = p.revises > 0 ? find(p.revises) : null; }
        return chain;
    }

    /**
     * Why a proposed prediction is not recorded, or null. The basis must share words with what was
     * observed, a named subject must have been observed (no names from outside the watched part), and the
     * expected event must not already be on screen or in the recent record (a restatement is not a guess).
     */
    static String rejectReason(String subject, String expect, String basis, String evidence) {
        String seen = evidence == null ? "" : evidence;
        if (NOT_A_PREDICTION.matcher(expect.strip()).find()) return "疑問・二択・推量だけ";
        if (Rules.relevance(basis, seen) == 0) return "根拠が観測と一致しない";
        if (!subject.isEmpty() && !"game".equalsIgnoreCase(subject) && !StoryGraph.normalize(seen).contains(StoryGraph.normalize(subject)))
            return "未観測の人物";
        // An order or a line in dialogue ("灯を消せ") is not the event having happened.
        java.util.Set<String> want = Rules.tokens(subject.isEmpty() ? expect : expect.replace(subject, ""));
        java.util.Set<String> shared = new java.util.HashSet<>(want);
        shared.retainAll(Rules.tokens(String.join(" ", narration(List.of(seen), java.util.Set.of()))));
        if (!want.isEmpty() && shared.size() >= 3 && (double) shared.size() / want.size() >= .6) return "すでに観測済み";
        // By meaning: "カイは…罪で捕まった" right after "カイが警察に連行された" restates what was seen.
        if (PredictionJudge.judge(subject, expect, narration(List.of(seen), java.util.Set.of()), java.util.Set.of(),
                java.util.function.UnaryOperator.identity()).verdict() == PredictionJudge.Verdict.HIT) return "すでに観測済み";
        // A character's line repeated as a guess ("この灯台は守る" after アキラ「約束する。この灯台は守る」).
        // A prediction that someone else will do what was said ("カイ「灯を消せ」" → "ミナが灯を消す") is a real guess.
        String actor = !subject.isEmpty() && !"game".equalsIgnoreCase(subject) ? subject : "";
        java.util.regex.Matcher line = java.util.regex.Pattern.compile("([\\p{IsKatakana}ー]{2,8})?「([^」]{2,80})」?").matcher(seen);
        while (line.find()) {
            if (!actor.isEmpty() && line.group(1) != null && !line.group(1).equals(actor)) continue;
            java.util.Set<String> said = Rules.tokens(line.group(2));
            java.util.Set<String> common = new java.util.HashSet<>(want);
            common.retainAll(said);
            if (!want.isEmpty() && common.size() >= 2 && (double) common.size() / want.size() >= .6) return "台詞の言い直し";
        }
        return null;
    }

    /** An explicit result banner in a game (RoundReaction) settles "win"/"loss" predictions of the scope. */
    List<Result> round(String scope, boolean won, long wall) {
        List<Result> out = new ArrayList<>();
        for (Prediction p : items) {
            if (p.disabled || p.status != Status.OPEN || !p.scope.equals(scope) || wall <= p.made) continue;
            if (!"win".equals(p.kind) && !"loss".equals(p.kind)) continue;
            boolean hit = "win".equals(p.kind) == won;
            out.add(settle(p, hit ? Status.HIT : Status.MISS, won ? "勝利の表示" : "敗北の表示", -1, wall));
        }
        return out;
    }

    /**
     * Checks open story predictions against observations made after them. {@code observed} are texts of
     * this observation (screen text, device action phrase). {@code suggested} maps prediction ids to the
     * model's claimed result, "hit", "miss" or "partial", optionally followed by ":" and the quoted sentence.
     */
    List<Result> observe(String scope, List<String> observed, long pos, long cap, long wall, java.util.Map<Long, String> suggested) {
        return observe(scope, observed, pos, cap, wall, suggested, java.util.Set.of(), java.util.function.UnaryOperator.identity());
    }

    /**
     * Predictions whose event is one of PredictionJudge's kinds are judged by meaning (who did what to whom,
     * done, negated or only attempted, narration or dialogue). Others fall back to word rules, which never
     * use dialogue or attempts. {@code known} and {@code canon} are the story's names and aliases.
     */
    List<Result> observe(String scope, List<String> observed, long pos, long cap, long wall, java.util.Map<Long, String> suggested,
                         java.util.Set<String> known, java.util.function.UnaryOperator<String> canon) {
        List<Result> out = new ArrayList<>();
        String evidence = String.join(" ", observed);
        String norm = StoryGraph.normalize(evidence);
        List<PredictionJudge.Frame> frames = null;
        for (Prediction p : items) {
            if (p.disabled || p.status != Status.OPEN || !p.scope.equals(scope)) continue;
            // Spoiler guard: only observations after the prediction and within what has been watched.
            if (p.pos >= 0 && (pos <= p.pos || pos > cap)) continue;
            if (p.pos < 0 && wall <= p.made) continue;
            String raw = suggested == null ? "" : suggested.getOrDefault(p.id, "");
            String hint = raw.contains(":") ? raw.substring(0, raw.indexOf(':')) : raw;
            String quote = raw.contains(":") ? raw.substring(raw.indexOf(':') + 1) : "";
            if (PredictionJudge.predicted(p.subject, p.expect, known) != null) {
                if (frames == null) { frames = new ArrayList<>(); for (String o : observed) frames.addAll(PredictionJudge.frames(o, known)); }
                var j = PredictionJudge.judgeFrames(p.subject, p.expect, frames, known, canon);
                if (j.verdict() == PredictionJudge.Verdict.NONE && !quote.isEmpty())
                    j = PredictionJudge.grounded(p.subject, p.expect, hint, quote, observed, known, canon);
                if (j.verdict() != PredictionJudge.Verdict.NONE) {
                    Status st = switch (j.verdict()) { case HIT -> Status.HIT; case MISS -> Status.MISS; default -> Status.PARTIAL; };
                    Result r = settle(p, st, j.evidence(), pos, wall);
                    p.rule = j.rule();
                    out.add(r);
                }
                continue;
            }
            if (!"event".equals(p.kind)) continue; // game win/loss without a readable sentence: result banners only
            // "game" is the prompt's word for the match itself, not a name that appears on screen.
            boolean subject = p.subject.isEmpty() || "game".equalsIgnoreCase(p.subject) || norm.contains(StoryGraph.normalize(p.subject));
            // Share of the predicted words (without the subject) seen now; a few common bigrams are not enough.
            java.util.Set<String> want = Rules.tokens(p.subject.isEmpty() || "game".equalsIgnoreCase(p.subject) ? p.expect : p.expect.replace(p.subject, ""));
            String line = bestLine(narration(observed, known), p);
            java.util.Set<String> seen = new java.util.HashSet<>(want);
            seen.retainAll(Rules.tokens(line));
            int overlap = seen.size();
            double share = want.isEmpty() ? 0 : (double) overlap / want.size();
            boolean negated = !line.isEmpty() && NEGATION.matcher(line).find();
            if (!subject || overlap < 2) continue;
            Status st = null;
            if (!negated && overlap >= 3 && share >= .6) st = Status.HIT;
            else if (negated && share >= .5 || "miss".equals(hint) && share >= .4) st = Status.MISS;
            else if (("partial".equals(hint) || "hit".equals(hint)) && share >= .3) st = Status.PARTIAL;
            // A model claim without matching words on screen is ignored: no result without a basis.
            if (st != null) { out.add(settle(p, st, line, pos, wall)); p.rule = "語の一致"; }
        }
        return out;
    }

    /** Sentences that are narration (not dialogue) and not an unfinished attempt, for the word rules. */
    private static List<String> narration(List<String> observed, java.util.Set<String> known) {
        List<String> out = new ArrayList<>();
        for (String o : observed) {
            String plain = o.replaceAll("「[^」]*」?", "。");
            for (String sentence : plain.split("[。！？!?\\n]+")) {
                if (sentence.isBlank()) continue;
                boolean skip = PredictionJudge.HEARSAY.matcher(sentence).find() || sentence.matches(".*(ふり|つもり|ようとし|うとし|かけて).*");
                for (var f : PredictionJudge.frames(sentence, known)) if (f.quoted() || f.attempt()) skip = true;
                if (!skip) out.add(sentence.strip());
            }
        }
        return out;
    }

    /** Old open predictions become undecidable without any feeling or remark. */
    int expire(String scope, long pos, long wall) {
        int n = 0;
        for (Prediction p : items) {
            if (p.status != Status.OPEN || !p.scope.equals(scope)) continue;
            boolean old = "event".equals(p.kind)
                    ? p.pos >= 0 ? pos - p.pos > (StoryGraph.episode(p.pos) > 0 ? STORY_HORIZON : FILM_HORIZON) : wall - p.made > GAME_HORIZON
                    : wall - p.made > GAME_HORIZON;
            if (old) { p.status = Status.UNDECIDABLE; p.resolvedWall = wall; n++; }
        }
        return n;
    }

    private static String bestLine(List<String> observed, Prediction p) {
        String best = "";
        int score = 0;
        for (String o : observed) {
            int r = Rules.relevance(p.expect, o);
            if (r > score) { score = r; best = o; }
        }
        return clean(best, 60);
    }

    private static Result settle(Prediction p, Status status, String evidence, long pos, long wall) {
        p.status = status; p.evidence = clean(evidence, 60); p.resolvedPos = pos; p.resolvedWall = wall;
        double c = p.confidence / 100.0;
        Appraisal.Feeling f = switch (status) {
            case HIT -> new Appraisal.Feeling("win", "的中の喜び", Math.min(1, .35 + .5 * c), 0, p.subject, "予想「" + p.expect + "」が当たった");
            case MISS -> c >= .7 ? new Appraisal.Feeling("surprise", "予想外", Math.min(1, .4 + .5 * c), 0, p.subject, "自信のあった予想「" + p.expect + "」が外れた")
                    : new Appraisal.Feeling("loss", "悔しさ", .35 + .3 * c, 0, p.subject, "予想「" + p.expect + "」が外れた");
            case PARTIAL -> new Appraisal.Feeling("interesting", "考え直し", .4, 0, p.subject, "予想「" + p.expect + "」は半分当たった");
            default -> Appraisal.Feeling.NONE;
        };
        return new Result(p, f);
    }

    /** Open predictions visible at the viewing position, and the latest results, for the prompt. */
    String prompt(String scope, long cap) {
        StringBuilder open = new StringBuilder(), done = new StringBuilder();
        for (Prediction p : items) {
            if (p.disabled || !p.scope.equals(scope) || p.pos >= 0 && p.pos > cap) continue;
            if (p.status == Status.OPEN && open.length() < 300) open.append("\n").append(p.describe());
            if (p.status != Status.OPEN && p.status != Status.UNDECIDABLE && p.status != Status.REVISED && (p.resolvedPos < 0 || p.resolvedPos <= cap) && done.length() < 200)
                done.append("\n").append(p.describe());
        }
        return (open.length() == 0 ? "" : "Engawa の未決の予想（当たり外れは端末が画面から判定する。結果を決めつけない）:" + open)
                + (done.length() == 0 ? "" : "\nEngawa の予想の答え合わせ済み:" + done);
    }

    Prediction find(long id) { for (Prediction p : items) if (p.id == id) return p; return null; }

    void forgetScope(String scope) { items.removeIf(p -> p.scope.equals(scope)); }
    void clear() { items.clear(); }

    /**
     * Phase 12 deletion integrity: removes predicted expectations/basis/evidence that repeat deleted memory text so
     * quoted screen/memory content and its derived prediction do not survive deletion.
     */
    int forgetText(String deletedText) {
        if (deletedText == null || deletedText.isBlank()) return 0;
        String needle = deletedText.replaceAll("\\s+", " ").strip();
        if (needle.length() < 2) return 0;
        int before = items.size();
        items.removeIf(p -> repeats(p.title, needle) || repeats(p.subject, needle) || repeats(p.expect, needle)
                || repeats(p.basis, needle) || repeats(p.evidence, needle) || repeats(p.said, needle));
        return before - items.size();
    }

    private static boolean repeats(String text, String needle) {
        if (text == null || text.isBlank()) return false;
        String t = text.replaceAll("\\s+", " ").strip();
        if (t.contains(needle) || needle.contains(t)) return true;
        return t.length() >= 4 && needle.length() >= 4 && needle.contains(t.substring(0, Math.min(t.length(), 12)));
    }

    List<Prediction> madeOrSettledBetween(long from, long to) {
        List<Prediction> out = new ArrayList<>();
        for (Prediction p : items) if (!p.disabled && (p.made >= from && p.made < to || p.resolvedWall >= from && p.resolvedWall < to)) out.add(p);
        return out;
    }

    String summary() {
        int[] n = new int[Status.values().length];
        for (Prediction p : items) n[p.status.ordinal()]++;
        return String.format(Locale.ROOT, "予想 %d件（未決%d・的中%d・外れ%d・部分%d・判定不能%d・考え直し%d）", items.size(), n[0], n[1], n[2], n[3], n[4], n[5]);
    }

    private static String clean(String s, int limit) {
        if (s == null) return "";
        String t = s.replaceAll("[\\p{Cntrl}]", " ").strip();
        return t.codePointCount(0, t.length()) > limit ? t.substring(0, t.offsetByCodePoints(0, limit)) : t;
    }

    String toJson() {
        try {
            JSONArray a = new JSONArray();
            for (Prediction p : items) a.put(new JSONObject().put("id", p.id).put("sc", p.scope).put("ti", p.title).put("su", p.subject)
                    .put("ex", p.expect).put("ba", p.basis).put("k", p.kind).put("c", p.confidence).put("st", p.status.name())
                    .put("m", p.made).put("p", p.pos).put("rw", p.resolvedWall).put("rp", p.resolvedPos).put("ev", p.evidence)
                    .put("sa", p.said).put("d", p.disabled).put("rv", p.revises).put("rb", p.revisedBy).put("ru", p.rule));
            return new JSONObject().put("v", 1).put("next", nextId).put("items", a).toString();
        } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    static Predictions fromJson(String raw) {
        Predictions out = new Predictions();
        if (raw == null || raw.isBlank()) return out;
        try {
            JSONObject o = new JSONObject(raw);
            out.nextId = o.optLong("next", 1);
            JSONArray a = o.optJSONArray("items");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject x = a.getJSONObject(i);
                Prediction p = new Prediction();
                p.id = x.getLong("id"); p.scope = x.optString("sc"); p.title = x.optString("ti"); p.subject = x.optString("su");
                p.expect = x.optString("ex"); p.basis = x.optString("ba"); p.kind = x.optString("k", "event"); p.confidence = x.optInt("c");
                p.status = Status.valueOf(x.optString("st", "OPEN")); p.made = x.optLong("m"); p.pos = x.optLong("p", -1);
                p.resolvedWall = x.optLong("rw"); p.resolvedPos = x.optLong("rp", -1); p.evidence = x.optString("ev"); p.said = x.optString("sa");
                p.disabled = x.optBoolean("d"); p.revises = x.optLong("rv"); p.revisedBy = x.optLong("rb"); p.rule = x.optString("ru");
                out.items.add(p);
            }
        } catch (Exception broken) { return new Predictions(); }
        return out;
    }
}
