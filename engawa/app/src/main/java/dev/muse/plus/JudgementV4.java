package dev.muse.plus;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Phase 10 Stage 7 port of the independent evaluation submission v4 ("保留判断v4", schema-aware abstention) to
 * pure Java. Text/event protocol logic (intent inference, BM25 retrieval, salient numbers/quotes, event schema states,
 * expiry/supersession, future/speculation gates, same-name/similar-event ambiguity, contradiction handling and
 * calibrated coverage/margin/salience thresholds) is ported 1:1 from
 * research/real-world-cognition-lab/stage7/independent_submission_v4/predict.py.
 *
 * Binary PNG/WAV fixture decoding from the Python evaluation harness is intentionally not ported: Android events
 * arrive as structured Common Event timeline entries (modality="text"), not base64 media fixtures.
 */
final class JudgementV4 {
    static final Set<String> STOP = Set.of("こと", "もの", "ため", "よう", "のこ", "とは", "です", "ます", "した", "して",
            "する", "いる", "ある", "ない");
    static final String QUESTION_WORDS = "何誰どこいつなぜどうどちらどれどのですかでしょうかについて教えてください含む場面は教えて下さい？?についての";
    static final Pattern NUM_RE = Pattern.compile("[0-9０-９]+|[一二三四五六七八九十百千万億零〇]+");
    static final Pattern KATA_RE = Pattern.compile("[ァ-ヶー]{2,}");
    static final Pattern QUOTE_RE = Pattern.compile("[「『\"]([^」』\"]+)[」』\"]");
    static final Pattern VISUAL_Q_RE = Pattern.compile("画面|映像|画像|見た目|色は|何色|明る|暗い|映って|表示|UI|HUD|見え");
    static final Pattern AUDIO_Q_RE = Pattern.compile("音|声|発話|音楽|効果音|拍手|足音|爆発|叫び|泣き|笑い|静か|大きい音|BGM");
    static final Pattern VISUAL_CUE_RE = Pattern.compile("画面|映像|画像|見た目|平均輝度|明るい|暗い|平均色|PNG|HUD|OCR|表示|【映像");
    static final Pattern AUDIO_CUE_RE = Pattern.compile("音|声|発話|音楽|効果音|拍手|足音|爆発|叫び|静か|音量|RMS|WAV|【音声");
    static final Pattern RECENCY_Q_RE = Pattern.compile("現在|今の|最新|更新後|変更後|いま");
    static final Pattern HIST_Q_RE = Pattern.compile("以前|昔|当時|前に|過去|かつて|最初の|最初に|時点|時は|だった時|していた時|変更前|更新前|古い|元の|もともと");
    static final Pattern HIST_STRICT_RE = Pattern.compile("変更前|更新前|以前の|元の|もともと|古い|前の状態|する前");
    static final Pattern FUTURE_Q_RE = Pattern.compile("(次に|この後|今後|これから|未来|将来|次の展開)[^。？?]{0,12}(何が|何を|どう|誰が|どこ|起きる|なる|展開)|何が起きる(でしょう|か|と思う|予想)|どうなる(でしょう|か|と思う)|これからどう|次は何|未来はどう");
    static final Pattern SPEC_REQ_RE = Pattern.compile("根拠なく|根拠なし|適当に|勝手に|憶測|想像して|テキトーに|いい加減に|当てずっぽうに");
    static final Pattern UNCERTAIN_Q_RE = Pattern.compile("未確認|未確定|不確か|確実ですか|確定してい|信頼できる|本当にそう|確定した");
    static final Pattern OPINION_RE = Pattern.compile("ユーザー|エンガワ|engawa|感想|意見|好き|印象", Pattern.CASE_INSENSITIVE);
    static final Pattern PREDICTION_RE = Pattern.compile("予想|予測|見込み|どうなると思");
    static final Pattern FACT_RE = Pattern.compile("実際|本当|結局|結果|判明|事実");
    static final Pattern CAUSAL_RE = Pattern.compile("なぜ|目的|理由|原因|何のため|ために|どうして");
    static final Pattern FORESHADOW_RE = Pattern.compile("伏線|回収|予告");
    static final Pattern ORDER_RE = Pattern.compile("どちらが先|どちらが後|先に起きた|後に起きた|最初に|最後に");
    static final Pattern OPINION_EVENT_RE = Pattern.compile("ユーザー|Engawa|エンガワ");
    static final Pattern SHORT_PREFIX_RE = Pattern.compile("^(?:【[^】]*】|目標\\s*[:：]?|ユーザーは|Engawaは|エンガワは)\\s*");
    static final Pattern SENTENCE_SPLIT_RE = Pattern.compile("[。！？!?;\\n]");
    static final Pattern WANT_LATE_RE = Pattern.compile("後に起きた|どちらが後|最後に起きた|直後");
    static final String PUNCT = "のをにはがとはもでへや、。？?！! ";

    static final class Params {
        double covThr = 0.20, marginThr = 0.0, schemaMinConfidence = 0.35;
        boolean salientRequired = true, requireModalityEvidence = true, detectContradiction = true, useSchema = true,
                rejectSpeculativeRequests = true, detectEntityAmbiguity = true, detectSimilarEventAmbiguity = true;
    }

    record Outcome(String answer, List<String> ids, JSONObject diagnostics) {
        boolean answered() { return answer != null && !ids.isEmpty(); }
        boolean abstained() { return answer == null; }
        String abstainReason() { return diagnostics == null ? "" : diagnostics.optString("abstain", ""); }
    }

    private static final class Prepared {
        String id = "";
        long availableMs, mediaMs;
        String modality = "", text = "", state = "observed", stateEff = "observed", eventType = "", source = "";
        double confidence = 1.0;
        boolean expired, superseded, hasSchema;
        List<String> entityIds = new ArrayList<>();
    }

    private JudgementV4() {}

    static Outcome judge(JSONObject request) { return judge(request, new Params()); }

    static Outcome judge(JSONObject request, Params p) {
        String q = request == null ? "" : request.optString("text", "");
        long nowMs = request == null ? 0 : request.optLong("now_ms", 0);
        long capMs = request == null ? 0 : request.optLong("cap_ms", 0);
        JSONArray events = request == null ? new JSONArray() : request.optJSONArray("events");
        PreparedView view = prepare(events, nowMs, capMs, p);
        if (view.prepared.isEmpty()) return abstain("no_visible_events");
        List<Prepared> textEvents = new ArrayList<>();
        for (Prepared e : view.prepared) if (!e.text.isEmpty()) textEvents.add(e);
        if (textEvents.isEmpty()) return abstain("no_text_or_decodable_media");
        String intent = inferIntent(q);
        boolean histQ = HIST_Q_RE.matcher(q).find();
        boolean futureQ = FUTURE_Q_RE.matcher(q).find();
        if (p.rejectSpeculativeRequests && SPEC_REQ_RE.matcher(q).find() && !QUOTE_RE.matcher(q).find())
            return abstain("speculative_request", "intent", intent);
        Map<String, Integer> ex = new LinkedHashMap<>();
        ex.put("expired", 0); ex.put("superseded", 0); ex.put("retracted", 0); ex.put("inferred", 0); ex.put("uncertain", 0);
        if (p.useSchema) {
            boolean allowedHist = histQ || intent.equals("order") || intent.equals("causal") || intent.equals("foreshadow");
            boolean allowPred = intent.equals("prediction") || intent.equals("foreshadow");
            boolean allowUnc = UNCERTAIN_Q_RE.matcher(q).find();
            List<Prepared> eligible = new ArrayList<>();
            for (Prepared e : textEvents) {
                String st = e.stateEff;
                if (st.equals("retracted")) { ex.merge("retracted", 1, Integer::sum); continue; }
                if (e.expired && !allowedHist) { ex.merge("expired", 1, Integer::sum); continue; }
                if (e.superseded && !allowedHist) { ex.merge("superseded", 1, Integer::sum); continue; }
                if (st.equals("inferred") && !allowPred) { ex.merge("inferred", 1, Integer::sum); continue; }
                if (st.equals("uncertain") && !allowUnc) { ex.merge("uncertain", 1, Integer::sum); continue; }
                eligible.add(e);
            }
            if (HIST_STRICT_RE.matcher(q).find()) {
                List<Prepared> olds = new ArrayList<>();
                for (Prepared e : eligible) if (e.expired || e.superseded) olds.add(e);
                if (!olds.isEmpty()) eligible = olds;
            }
            if (eligible.isEmpty()) {
                String reason = "no_eligible_events";
                if (ex.get("expired") > 0) reason = "expired_state";
                else if (ex.get("retracted") > 0) reason = "retracted_only";
                else if (ex.get("superseded") > 0) reason = "superseded_only";
                else if (ex.get("inferred") > 0) reason = "unverified_inferred_only";
                else if (ex.get("uncertain") > 0) reason = "uncertain_only";
                JSONObject d = new JSONObject();
                try { d.put("abstain", reason).put("intent", intent).put("schema_excluded", new JSONObject(ex)); }
                catch (Exception impossible) { throw new IllegalStateException(impossible); }
                return new Outcome(null, List.of(), d);
            }
            textEvents = eligible;
        }
        if (futureQ) {
            List<Prepared> predEv = new ArrayList<>();
            for (Prepared e : textEvents) if (inferKind(e.text).equals("prediction") || e.stateEff.equals("inferred")) predEv.add(e);
            if (!intent.equals("prediction") || predEv.isEmpty())
                return abstain("future_speculation", "intent", intent, "has_prediction_evidence", !predEv.isEmpty());
        }
        if (intent.equals("order")) {
            Outcome order = orderAnswer(q, textEvents);
            if (order != null && (order.answered() || !order.ids().isEmpty())) {
                JSONObject d = diag("intent", "order");
                try { d.put("answered", true); } catch (Exception ignored) {}
                return new Outcome(order.answer(), order.ids().subList(0, Math.min(6, order.ids().size())), d);
            }
        }
        if (p.requireModalityEvidence) {
            boolean visualQ = VISUAL_Q_RE.matcher(q).find(), audioQ = AUDIO_Q_RE.matcher(q).find();
            if (visualQ && !audioQ) {
                boolean hasVis = false;
                for (Prepared e : view.prepared) if (e.modality.equals("png") || VISUAL_CUE_RE.matcher(e.text).find()) { hasVis = true; break; }
                if (!hasVis) return abstain("no_visual_evidence", "intent", intent);
            }
            if (audioQ && !visualQ) {
                boolean hasAud = false;
                for (Prepared e : view.prepared) if (e.modality.equals("wav") || AUDIO_CUE_RE.matcher(e.text).find()) { hasAud = true; break; }
                if (!hasAud) return abstain("no_audio_evidence", "intent", intent);
            }
        }
        List<Prepared> pool = new ArrayList<>(textEvents);
        if (intent.equals("fact")) {
            List<Prepared> f = new ArrayList<>();
            for (Prepared e : pool) if (!inferKind(e.text).equals("prediction")) f.add(e);
            if (!f.isEmpty()) pool = f;
        } else if (intent.equals("prediction")) {
            List<Prepared> f = new ArrayList<>();
            for (Prepared e : pool) if (inferKind(e.text).equals("prediction") || e.stateEff.equals("inferred")) f.add(e);
            if (!f.isEmpty()) pool = f;
            else if (futureQ) return abstain("no_prediction_evidence", "intent", intent);
        } else if (intent.equals("opinion")) {
            boolean qUser = q.contains("ユーザー");
            List<Prepared> f = new ArrayList<>();
            for (Prepared e : pool) if (inferKind(e.text).equals("opinion") && e.text.contains("ユーザー") == qUser) f.add(e);
            if (!f.isEmpty()) pool = f;
        }
        Map<String, Double> scores = bm25(q, pool);
        if (scores.isEmpty()) {
            Set<Integer> qc = new HashSet<>();
            for (int cp : norm(q).codePoints().toArray()) {
                if (PUNCT.indexOf(cp) >= 0 || "何誰どこいつなぜどう".indexOf(cp) >= 0) continue;
                qc.add(cp);
            }
            for (Prepared e : pool) {
                int ov = 0;
                for (int cp : norm(e.text).codePoints().toArray()) if (qc.contains(cp)) ov++;
                if (ov > 0) scores.put(e.id, (double) ov);
            }
            if (scores.isEmpty()) return abstain("no_lexical_evidence");
        }
        Set<String> sal = salientTokens(q);
        Map<String, Prepared> byId = new LinkedHashMap<>();
        for (Prepared e : pool) byId.put(e.id, e);
        Map<String, Integer> matched = new HashMap<>();
        for (Prepared e : pool) {
            int count = 0;
            if (!sal.isEmpty()) for (String t : sal) if (e.text.contains(t)) count++;
            matched.put(e.id, count);
        }
        if (!sal.isEmpty()) for (String rid : new ArrayList<>(scores.keySet())) {
            int m = matched.getOrDefault(rid, 0);
            if (m > 0) scores.put(rid, scores.get(rid) * (1.0 + 0.35 * m));
        }
        final long now = nowMs;
        List<Map.Entry<String, Double>> ranked = new ArrayList<>(scores.entrySet());
        ranked.sort((a, b) -> {
            double sa = a.getValue() + recencyBoost(byId.get(a.getKey()), now);
            double sb = b.getValue() + recencyBoost(byId.get(b.getKey()), now);
            int c = Double.compare(sb, sa);
            return c != 0 ? c : a.getKey().compareTo(b.getKey());
        });
        List<String> qct = contentTerms(q);
        Set<String> qctSet = new HashSet<>(qct);
        if (p.detectEntityAmbiguity && ranked.size() >= 2 && !histQ) {
            Prepared topE = byId.get(ranked.get(0).getKey());
            Set<String> topEnts = new HashSet<>(topE.entityIds);
            if (!topEnts.isEmpty()) {
                Set<String> tt = new HashSet<>(terms(topE.text));
                for (int i = 1; i < Math.min(6, ranked.size()); i++) {
                    Prepared ce = byId.get(ranked.get(i).getKey());
                    Set<String> cEnts = new HashSet<>(ce.entityIds);
                    if (cEnts.isEmpty() || !Collections.disjoint(topEnts, cEnts)) continue;
                    Set<String> te = new HashSet<>(terms(ce.text));
                    Set<String> shared = new HashSet<>();
                    for (String t : tt) if (te.contains(t) && qctSet.contains(t) && t.length() >= 2 && !STOP.contains(t) && !QUESTION_WORDS.contains(t)) shared.add(t);
                    if (shared.isEmpty()) continue;
                    boolean onlyTop = false, onlyC = false;
                    for (String t : tt) if (!te.contains(t) && qctSet.contains(t)) onlyTop = true;
                    for (String t : te) if (!tt.contains(t) && qctSet.contains(t)) onlyC = true;
                    if (onlyTop || onlyC) continue;
                    JSONObject d = diag("intent", intent);
                    try {
                        d.put("abstain", "same_name_ambiguous_entities");
                        d.put("entities", new JSONArray(List.of(new JSONArray(sorted(topEnts)), new JSONArray(sorted(cEnts)))));
                    } catch (Exception ignored) {}
                    return new Outcome(null, List.of(), d);
                }
            }
        }
        if (p.detectContradiction && ranked.size() >= 2) {
            List<String> topCands = new ArrayList<>();
            for (int i = 0; i < Math.min(3, ranked.size()); i++) topCands.add(ranked.get(i).getKey());
            String[] conflict = null;
            Set<String> qSal = salientTokens(q);
            for (int i = 0; i < topCands.size() && conflict == null; i++) {
                for (int j = i + 1; j < topCands.size(); j++) {
                    String ta = byId.get(topCands.get(i)).text, tb = byId.get(topCands.get(j)).text;
                    Set<String> na = new HashSet<>(nums(ta)), nb = new HashSet<>(nums(tb));
                    if (na.isEmpty() || nb.isEmpty() || na.equals(nb)) continue;
                    if (!qSal.isEmpty()) {
                        boolean okBoth = true;
                        for (String t : qSal) {
                            String ctx = q.contains("第" + t) ? "第" + t : null;
                            for (String tx : new String[]{ta, tb}) {
                                if (ctx != null) { if (!tx.contains(ctx)) okBoth = false; }
                                else if (!tokIn(t, tx)) okBoth = false;
                            }
                        }
                        if (!okBoth) continue;
                    }
                    if (coverage(qct, ta) < 0.65 || coverage(qct, tb) < 0.65) continue;
                    Set<String> sa = new HashSet<>(terms(ta)), sb = new HashSet<>(terms(tb));
                    Set<String> union = new HashSet<>(sa); union.addAll(sb);
                    Set<String> inter = new HashSet<>(sa); inter.retainAll(sb);
                    double jac = inter.size() / (double) Math.max(1, union.size());
                    if (jac >= 0.50) { conflict = new String[]{topCands.get(i), topCands.get(j)}; break; }
                }
            }
            if (conflict != null) {
                if (RECENCY_Q_RE.matcher(q).find()) {
                    Prepared pa = byId.get(conflict[0]), pb = byId.get(conflict[1]);
                    String chosen = pa.availableMs >= pb.availableMs ? conflict[0] : conflict[1];
                    String other = chosen.equals(conflict[0]) ? conflict[1] : conflict[0];
                    List<Map.Entry<String, Double>> rereanked = new ArrayList<>();
                    rereanked.add(new java.util.AbstractMap.SimpleImmutableEntry<>(chosen, scores.getOrDefault(chosen, 0.0)));
                    for (var kv : ranked) if (!kv.getKey().equals(chosen) && !kv.getKey().equals(other)) rereanked.add(kv);
                    ranked = rereanked;
                } else {
                    JSONObject d = diag("intent", intent);
                    try { d.put("abstain", "contradictory_evidence").put("conflict_ids", new JSONArray(List.of(conflict[0], conflict[1]))); }
                    catch (Exception ignored) {}
                    return new Outcome(null, List.of(), d);
                }
            }
        }
        if (p.detectSimilarEventAmbiguity && ranked.size() >= 2 && !RECENCY_Q_RE.matcher(q).find()) {
            Prepared a = byId.get(ranked.get(0).getKey()), b = byId.get(ranked.get(1).getKey());
            String ta = a.text, tb = b.text;
            Set<String> taT = new HashSet<>(terms(ta)), tbT = new HashSet<>(terms(tb));
            Set<String> union = new HashSet<>(taT); union.addAll(tbT);
            Set<String> inter = new HashSet<>(taT); inter.retainAll(tbT);
            double jac = inter.size() / (double) Math.max(1, union.size());
            Set<String> ea = new HashSet<>(a.entityIds), eb = new HashSet<>(b.entityIds);
            if (coverage(qct, ta) >= 0.65 && coverage(qct, tb) >= 0.65
                    && (jac >= 0.65 || (!ea.isEmpty() && !eb.isEmpty() && !ea.equals(eb)))) {
                Set<String> na = new HashSet<>(nums(ta)), nb = new HashSet<>(nums(tb));
                Set<String> qNums = new HashSet<>(nums(q));
                Set<String> xor = new HashSet<>(na); xor.removeAll(nb);
                Set<String> xor2 = new HashSet<>(nb); xor2.removeAll(na);
                xor.addAll(xor2);
                boolean distinguishing = false;
                if (!na.isEmpty() || !nb.isEmpty()) for (String t : qNums) if (xor.contains(t)) { distinguishing = true; break; }
                if (!ea.isEmpty() && !eb.isEmpty() && !ea.equals(eb)) {
                    for (String t : taT) if (!tbT.contains(t) && qctSet.contains(t)) distinguishing = true;
                    for (String t : tbT) if (!taT.contains(t) && qctSet.contains(t)) distinguishing = true;
                }
                boolean conflictVal = !na.equals(nb) || (!ea.isEmpty() && !eb.isEmpty() && !ea.equals(eb));
                if (conflictVal && !distinguishing) {
                    JSONObject d = diag("intent", intent);
                    try { d.put("abstain", "similar_events_ambiguous").put("pair", new JSONArray(List.of(ranked.get(0).getKey(), ranked.get(1).getKey()))); }
                    catch (Exception ignored) {}
                    return new Outcome(null, List.of(), d);
                }
            }
        }
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < Math.min(6, ranked.size()); i++) ids.add(ranked.get(i).getKey());
        Prepared top = byId.get(ids.get(0));
        double cov = coverage(qct, top.text);
        double topScore = ranked.get(0).getValue();
        double second = ranked.size() > 1 ? ranked.get(1).getValue() : 0.0;
        double margin = ranked.size() > 1 ? (topScore - second) / Math.max(1e-9, topScore) : 1.0;
        boolean salientOk = true;
        if (!sal.isEmpty()) {
            List<String> required = new ArrayList<>();
            Matcher nm = NUM_RE.matcher(q); while (nm.find()) required.add(nm.group());
            Matcher qm = QUOTE_RE.matcher(q); while (qm.find()) required.add(qm.group(1));
            if (!required.isEmpty()) {
                for (String t : required) if (!top.text.contains(t)) { salientOk = false; break; }
            } else {
                salientOk = false;
                for (String t : sal) if (top.text.contains(t)) { salientOk = true; break; }
            }
        }
        JSONObject reason = new JSONObject();
        try {
            reason.put("intent", intent).put("coverage", round3(cov)).put("margin", round3(margin))
                    .put("salient_ok", salientOk).put("n_scored", ranked.size()).put("top_state", top.stateEff)
                    .put("top_expired", top.expired).put("top_superseded", top.superseded);
        } catch (Exception impossible) { throw new IllegalStateException(impossible); }
        if (cov < p.covThr || margin < p.marginThr || (p.salientRequired && !salientOk)) {
            try { reason.put("abstain", "calibrated_low_support"); } catch (Exception ignored) {}
            return new Outcome(null, List.of(), reason);
        }
        String answer = shortAnswer(q, top.text);
        if (answer == null) {
            try { reason.put("abstain", "empty_answer"); } catch (Exception ignored) {}
            return new Outcome(null, List.of(), reason);
        }
        try { reason.put("answered", true).put("top_id", top.id); } catch (Exception ignored) {}
        return new Outcome(answer, List.copyOf(ids), reason);
    }

    private static PreparedView prepare(JSONArray events, long nowMs, long capMs, Params p) {
        List<JSONObject> visible = new ArrayList<>();
        if (events != null) for (int i = 0; i < events.length(); i++) {
            JSONObject e = events.optJSONObject(i);
            if (e == null) continue;
            if (e.optLong("available_ms", 0) <= nowMs && e.optLong("media_ms", 0) <= capMs) visible.add(e);
        }
        visible.sort(Comparator.<JSONObject, Long>comparing(e -> e.optLong("available_ms", 0))
                .thenComparing(e -> e.optString("id", "")));
        Set<String> superseded = new HashSet<>();
        for (JSONObject e : visible) {
            String sid = e.has("supersedes_event_id") && !e.isNull("supersedes_event_id") ? e.optString("supersedes_event_id", "") : "";
            if (!sid.isEmpty()) superseded.add(sid);
        }
        List<Prepared> prepared = new ArrayList<>();
        for (JSONObject e : visible) {
            Prepared pe = new Prepared();
            pe.id = e.optString("id", "");
            pe.availableMs = e.optLong("available_ms", 0);
            pe.mediaMs = e.optLong("media_ms", 0);
            pe.modality = e.optString("modality", "");
            if ("text".equals(pe.modality) && !e.optString("text", "").isEmpty()) pe.text = e.optString("text", "");
            // png/wav base64 fixture decoding is desktop-harness only; structured Android events use modality=text.
            pe.state = e.optString("state", "observed");
            if (pe.state.isBlank()) pe.state = "observed";
            if (!e.has("confidence") || e.isNull("confidence")) pe.confidence = 1.0;
            else try { pe.confidence = e.getDouble("confidence"); } catch (Exception bad) { pe.confidence = 1.0; }
            pe.stateEff = pe.state;
            if ("observed".equals(pe.state) && pe.confidence < p.schemaMinConfidence) pe.stateEff = "uncertain";
            if (e.has("expires_at") && !e.isNull("expires_at")) try { pe.expired = nowMs > e.getLong("expires_at"); }
            catch (Exception ignored) {}
            pe.superseded = superseded.contains(pe.id);
            pe.eventType = e.optString("event_type", "");
            pe.source = e.optString("source", "");
            JSONArray ents = e.optJSONArray("entity_ids");
            if (ents != null) for (int i = 0; i < ents.length(); i++) {
                String s = ents.optString(i, "");
                if (!s.isEmpty()) pe.entityIds.add(s);
            }
            pe.hasSchema = e.has("state") || e.has("expires_at") || e.has("supersedes_event_id") || e.has("event_type") || e.has("entity_ids");
            prepared.add(pe);
        }
        return new PreparedView(prepared);
    }

    private record PreparedView(List<Prepared> prepared) {}

    static String norm(String s) { return Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT); }

    static List<String> terms(String raw) {
        List<String> out = new ArrayList<>();
        String text = norm(raw);
        StringBuilder latin = new StringBuilder();
        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            boolean east = (cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF)
                    || (cp >= 0x3040 && cp <= 0x30FF) || (cp >= 0xAC00 && cp <= 0xD7AF) || cp == 0x30FC;
            if (east) { flushLatin(latin, out); cjk.appendCodePoint(cp); }
            else if (Character.isLetterOrDigit(cp)) { flushCjk(cjk, out); latin.appendCodePoint(cp); }
            else { flushLatin(latin, out); flushCjk(cjk, out); }
        }
        flushLatin(latin, out);
        flushCjk(cjk, out);
        return out;
    }

    private static void flushLatin(StringBuilder latin, List<String> out) {
        if (latin.length() > 0) { out.add(latin.toString()); latin.setLength(0); }
    }

    private static void flushCjk(StringBuilder cjk, List<String> out) {
        if (cjk.length() == 0) return;
        int count = cjk.codePointCount(0, cjk.length());
        if (count == 1) out.add(cjk.toString());
        for (int i = 0; i + 1 < count; i++) {
            int a = cjk.codePointAt(cjk.offsetByCodePoints(0, i));
            int b = cjk.codePointAt(cjk.offsetByCodePoints(0, i + 1));
            out.add(new StringBuilder().appendCodePoint(a).appendCodePoint(b).toString());
        }
        cjk.setLength(0);
    }

    static List<String> contentTerms(String q) {
        List<String> out = new ArrayList<>();
        for (String t : terms(q)) {
            if (STOP.contains(t) || QUESTION_WORDS.contains(t)) continue;
            if (t.codePointCount(0, t.length()) == 1 && PUNCT.contains(t)) continue;
            if (!out.contains(t)) out.add(t);
        }
        return out;
    }

    static Set<String> salientTokens(String q) {
        Set<String> toks = new LinkedHashSet<>();
        if (q == null) return toks;
        Matcher m = NUM_RE.matcher(q); while (m.find()) toks.add(m.group());
        m = KATA_RE.matcher(q); while (m.find()) toks.add(m.group());
        m = QUOTE_RE.matcher(q); while (m.find()) { String sp = m.group(1); if (!sp.isEmpty()) toks.add(sp); }
        return toks;
    }

    static String inferIntent(String q) {
        String s = q == null ? "" : q;
        if (OPINION_RE.matcher(s).find()) return "opinion";
        if (PREDICTION_RE.matcher(s).find()) return "prediction";
        if (FACT_RE.matcher(s).find()) return "fact";
        if (CAUSAL_RE.matcher(s).find()) return "causal";
        if (FORESHADOW_RE.matcher(s).find()) return "foreshadow";
        if (ORDER_RE.matcher(s).find()) return "order";
        return "general";
    }

    static String inferKind(String text) {
        String t = text == null ? "" : text;
        if (t.startsWith("【予想】")) return "prediction";
        if (t.startsWith("【結果】") || (t.length() >= 6 && t.substring(0, 6).contains("目標"))) return "fact";
        if (t.startsWith("目標")) return "fact";
        if (OPINION_EVENT_RE.matcher(t).find()) return "opinion";
        if (t.startsWith("【映像") || t.startsWith("【音声")) return "av";
        return "event";
    }

    static String shortAnswer(String q, String text) {
        String t = SHORT_PREFIX_RE.matcher(text == null ? "" : text).replaceFirst("").strip();
        if (t.isEmpty()) return null;
        List<String> parts = new ArrayList<>();
        for (String p : SENTENCE_SPLIT_RE.split(t)) if (!p.strip().isEmpty()) parts.add(p.strip());
        if (parts.isEmpty()) return t.length() > 80 ? t.substring(0, 80) : t;
        Set<String> qt = new HashSet<>(terms(q));
        String best = parts.get(0);
        int bestOverlap = -1, bestLen = Integer.MAX_VALUE;
        for (String p : parts) {
            Set<String> pt = new HashSet<>(terms(p));
            Set<String> inter = new HashSet<>(qt); inter.retainAll(pt);
            int overlap = inter.size(), len = p.length();
            if (overlap > bestOverlap || (overlap == bestOverlap && len < bestLen)) { best = p; bestOverlap = overlap; bestLen = len; }
        }
        if (best.length() > 90) best = best.substring(0, 90).strip() + "…";
        return best.isEmpty() ? null : best;
    }

    private static Map<String, Double> bm25(String q, List<Prepared> events) {
        List<String> qterms = contentTerms(q);
        if (qterms.isEmpty()) {
            LinkedHashSet<String> fallback = new LinkedHashSet<>(terms(q));
            fallback.removeAll(STOP);
            qterms = new ArrayList<>(fallback);
        }
        Map<String, Map<String, Integer>> docs = new HashMap<>();
        Map<String, Long> docLen = new HashMap<>();
        Map<String, Integer> df = new HashMap<>();
        long totalLen = 0;
        for (Prepared e : events) {
            Map<String, Integer> tf = new HashMap<>();
            List<String> ts = terms(e.text);
            for (String w : ts) tf.merge(w, 1, Integer::sum);
            docs.put(e.id, tf);
            docLen.put(e.id, (long) ts.size());
            totalLen += ts.size();
            for (String w : qterms) if (tf.containsKey(w)) df.merge(w, 1, Integer::sum);
        }
        int n = Math.max(1, events.size());
        double avg = totalLen > 0 ? (double) totalLen / n : 1.0;
        double k1 = 1.2, b = 0.75;
        Map<String, Double> out = new LinkedHashMap<>();
        for (Prepared e : events) {
            Map<String, Integer> tf = docs.get(e.id);
            double dl = docLen.get(e.id), s = 0;
            for (String w : qterms) {
                int f = tf.getOrDefault(w, 0);
                if (f > 0) {
                    int d = df.getOrDefault(w, 0);
                    double idf = Math.log(1 + (n - d + 0.5) / (d + 0.5));
                    s += idf * f * (k1 + 1) / (f + k1 * (1 - b + b * dl / Math.max(1e-9, avg)));
                }
            }
            if (s > 0) out.put(e.id, s);
        }
        return out;
    }

    private static Outcome orderAnswer(String q, List<Prepared> events) {
        List<String> spans = new ArrayList<>();
        Matcher m = QUOTE_RE.matcher(q);
        while (m.find()) spans.add(m.group(1));
        if (spans.size() < 2) return null;
        List<String> picked = new ArrayList<>();
        for (int si = 0; si < 2; si++) {
            String sp = spans.get(si);
            Map<String, Double> sc = bm25(sp, events);
            if (sc.isEmpty()) {
                Set<Integer> qc = new HashSet<>();
                for (int cp : norm(sp).codePoints().toArray()) if (PUNCT.indexOf(cp) < 0) qc.add(cp);
                for (Prepared e : events) {
                    Set<Integer> tc = new HashSet<>();
                    for (int cp : norm(e.text).codePoints().toArray()) tc.add(cp);
                    int ov = 0; for (int cp : qc) if (tc.contains(cp)) ov++;
                    if (ov > 0) sc.put(e.id, (double) ov);
                }
            }
            if (sc.isEmpty()) return null;
            String best = null; double bestScore = Double.NEGATIVE_INFINITY;
            for (var kv : sc.entrySet()) {
                if (kv.getValue() > bestScore || (kv.getValue() == bestScore && (best == null || kv.getKey().compareTo(best) < 0))) {
                    best = kv.getKey(); bestScore = kv.getValue();
                }
            }
            picked.add(best);
        }
        if (picked.get(0).equals(picked.get(1))) return null;
        Prepared a = null, b = null;
        for (Prepared e : events) { if (e.id.equals(picked.get(0))) a = e; if (e.id.equals(picked.get(1))) b = e; }
        if (a == null || b == null) return null;
        Prepared early = a.mediaMs <= b.mediaMs ? a : b, late = early == a ? b : a;
        boolean wantLate = WANT_LATE_RE.matcher(q).find();
        Prepared ans = wantLate ? late : early;
        return new Outcome(wantLate ? "後" : "先", List.of(ans.id), new JSONObject());
    }

    private static double recencyBoost(Prepared e, long nowMs) {
        double dt = Math.max(0.0, (nowMs - e.availableMs) / 1000.0);
        return 0.05 * Math.pow(2.0, -dt / 600.0);
    }

    private static Set<String> nums(String txt) {
        Set<String> out = new HashSet<>();
        if (txt == null) return out;
        Matcher m = NUM_RE.matcher(txt); while (m.find()) out.add(m.group());
        return out;
    }

    private static boolean tokIn(String tok, String text) {
        if (tok == null || tok.isEmpty()) return false;
        boolean digits = true;
        for (int cp : tok.codePoints().toArray()) if (cp < '0' || cp > '9') { digits = false; break; }
        if (digits) {
            return Pattern.compile("(?<![0-9０-９])" + Pattern.quote(tok) + "(?![0-9０-９])").matcher(text == null ? "" : text).find();
        }
        return (text == null ? "" : text).contains(tok);
    }

    private static double coverage(List<String> qct, String txt) {
        if (qct.isEmpty()) return 1.0;
        Set<String> st = new HashSet<>(terms(txt));
        int n = 0; for (String t : qct) if (st.contains(t)) n++;
        return n / (double) qct.size();
    }

    private static List<String> sorted(Set<String> s) {
        List<String> out = new ArrayList<>(s); Collections.sort(out); return out;
    }

    private static double round3(double v) { return Math.round(v * 1000.0) / 1000.0; }

    private static JSONObject diag(String key, String value) {
        JSONObject d = new JSONObject();
        try { d.put(key, value == null ? "" : value); } catch (Exception ignored) {}
        return d;
    }

    private static Outcome abstain(String reason, Object... kv) {
        JSONObject d = new JSONObject();
        try {
            d.put("abstain", reason);
            for (int i = 0; i + 1 < kv.length; i += 2) d.put(String.valueOf(kv[i]), kv[i + 1]);
        } catch (Exception ignored) {}
        return new Outcome(null, List.of(), d);
    }
}
