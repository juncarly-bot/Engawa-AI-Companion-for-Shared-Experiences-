package dev.engawa.world;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Prediction ledger + probabilistic forecast engine (mirrors dwb/prediction.py for structured events). */
public final class PredictionEngine {
    public static final long INF = 1_000_000_000_000_000L;
    public boolean decay, dedup, sourceReliability, multiHypothesis, modeRule, errorMemoryEnabled;
    public double halfLifeMs = 600_000.0, revisionThreshold = 0.03;

    public static PredictionEngine forVariant(String variant, EvidenceGraph graph, BeliefEngine beliefs) {
        PredictionEngine p = new PredictionEngine(graph, beliefs);
        String v = variant.toLowerCase();
        p.modeRule = v.equals("rule") || v.equals("rule_graph") || v.equals("bm25") || v.equals("bm25_flat");
        p.decay = !(p.modeRule || v.equals("bayes"));
        p.dedup = !(p.modeRule || v.equals("bayes") || v.equals("bayes_decay") || v.equals("multi_hypothesis"));
        p.sourceReliability = p.dedup;
        p.multiHypothesis = !(p.modeRule || v.equals("bayes") || v.equals("bayes_decay"));
        p.errorMemoryEnabled = v.equals("full");
        if (!p.decay) p.halfLifeMs = 0.0;
        return p;
    }

    public static final class Pred {
        public String predictionId, predictor, proposition, propositionId, supersedes, status = "open", resolutionEventId, source;
        public double probability; public long createdMs, availableMs; public Long targetMs, resolvedMs; public Double actual, brier;
        public List<String> basisEvidenceIds = new ArrayList<>();
    }
    public static final class Cue {
        public String evidenceId, propositionId, direction, source, sourceType; public int sign; public double strength, confidence; public long availableMs, eventTime;
    }
    public static final class Forecast {
        public String propositionId, proposition; public double probability, rawProbability, prior;
        public List<String> evidenceIds = new ArrayList<>(), independentIds = new ArrayList<>(), duplicateIds = new ArrayList<>();
        public int revisionCount; public boolean resolved; public Double actual;
    }

    public final EvidenceGraph graph;
    public final BeliefEngine beliefs;
    public final Map<String, Pred> predictions = new LinkedHashMap<>();
    public final List<String> predOrder = new ArrayList<>();
    public final Set<String> predRetracted = new LinkedHashSet<>();
    public final List<Map<String, Object>> errorMemory = new ArrayList<>();
    public final List<Map<String, Object>> resolutions = new ArrayList<>();
    public final Map<String, List<Cue>> cues = new LinkedHashMap<>();
    public final Map<String, Map<String, Object>> props = new LinkedHashMap<>();
    public final Map<String, List<Map<String, Object>>> forecastRevisions = new LinkedHashMap<>();
    public final Map<String, Map<String, Object>> outcomes = new LinkedHashMap<>();
    public final Set<String> cueRetracted = new LinkedHashSet<>();

    public PredictionEngine(EvidenceGraph graph, BeliefEngine beliefs) { this.graph = graph; this.beliefs = beliefs; }

    static String canon(String s) { return s == null ? "" : s.trim(); }
    static double clip(double p, double lo, double hi) { return Math.max(lo, Math.min(hi, p)); }
    static double logit(double p) { p = clip(p, 0.001, 0.999); return Math.log(p / (1 - p)); }
    static double sigmoid(double x) { return x >= 0 ? 1.0 / (1.0 + Math.exp(-x)) : Math.exp(x) / (1.0 + Math.exp(x)); }

    public static String propId(String proposition, String explicit) { return (explicit != null && !explicit.isEmpty()) ? explicit : "prop:" + canon(proposition); }

    public void observe(Ev ev) {
        if (ev.retractsEventId != null) {
            predRetracted.add(ev.retractsEventId); cueRetracted.add(ev.retractsEventId);
            Pred p = predictions.get(ev.retractsEventId); if (p != null) p.status = "void";
        }
        if (ev.state.equals("retracted") || ev.state.equals("misrecognition")) return;
        observeLedger(ev);
        observeForecast(ev);
    }

    private void observeLedger(Ev ev) {
        String et = ev.eventType;
        if (et.equals("prediction") || et.equals("prediction_revision")) {
            String prop = canon(ev.has("proposition") ? ev.a("proposition") : ev.has("prediction") ? ev.a("prediction") : ev.text);
            if (prop.isEmpty()) return;
            String pid = propId(prop, ev.a("proposition_id"));
            double prob = ev.attrs.get("probability") instanceof Number n ? ((Number) ev.attrs.get("probability")).doubleValue() : 0.5 + 0.3 * ev.confidence;
            prob = clip(prob, 0.01, 0.99);
            Pred r = new Pred();
            r.predictionId = ev.eventId; r.predictor = canon(ev.has("predictor") ? ev.a("predictor") : ev.has("person") ? ev.a("person") : "unknown");
            r.proposition = prop; r.propositionId = pid; r.probability = prob; r.createdMs = ev.mediaMs; r.availableMs = ev.availableMs;
            if (ev.attrs.get("target_ms") instanceof Number n) r.targetMs = n.longValue(); else if (ev.expiresAt != null) r.targetMs = ev.expiresAt;
            if (!ev.derivedFrom.isEmpty()) r.basisEvidenceIds.addAll(ev.derivedFrom); else r.basisEvidenceIds.add(ev.eventId);
            r.supersedes = ev.supersedesEventId; r.source = ev.source;
            if (r.supersedes != null && predictions.containsKey(r.supersedes)) {
                Pred old = predictions.get(r.supersedes);
                if (old.status.equals("open")) old.status = "superseded";
            }
            predictions.put(r.predictionId, r); predOrder.add(r.predictionId);
        } else if ((et.equals("payoff") || et.equals("outcome") || et.equals("resolution") || et.equals("observation") || et.equals("confirmation"))
                && (ev.has("resolves_prediction") || ev.has("outcome_of") || (ev.has("proposition_id") && ev.has("occurs")) || (et.equals("payoff") && ev.has("occurs")))) {
            resolveLedger(ev);
        }
    }

    private void resolveLedger(Ev ev) {
        String target = ev.has("resolves_prediction") ? ev.a("resolves_prediction") : ev.a("outcome_of");
        List<Pred> targets = new ArrayList<>();
        if (target != null && predictions.containsKey(target)) targets.add(predictions.get(target));
        else {
            String pid = ev.a("proposition_id"), prop = canon(ev.a("proposition"));
            for (Pred r : predictions.values()) {
                if (!r.status.equals("open") || r.availableMs > ev.availableMs) continue;
                boolean match = (pid != null && r.propositionId.equals(pid)) || (!prop.isEmpty() && (TextUtil.normalize(r.proposition).equals(TextUtil.normalize(prop)) || TextUtil.similarity(r.proposition, prop) >= 0.82));
                if (match) targets.add(r);
            }
        }
        Double actual = ev.attrs.get("occurs") instanceof Boolean b ? (b ? 1.0 : 0.0) : (ev.attrs.get("actual") instanceof Number n ? n.doubleValue() : null);
        if (actual == null) actual = (!ev.has("proposition") || TextUtil.similarity(ev.a("proposition"), ev.text) < 0.6) ? 0.0 : 1.0;
        double af = actual >= 0.5 ? 1.0 : 0.0;
        for (Pred r : targets) {
            if (!(r.status.equals("open") || r.status.equals("superseded"))) continue;
            r.actual = af; r.brier = Math.pow(r.probability - af, 2); r.resolvedMs = ev.availableMs; r.resolutionEventId = ev.eventId;
            r.status = ((r.probability >= 0.5) == (af >= 0.5)) ? "hit" : "miss";
            Map<String, Object> mem = new LinkedHashMap<>();
            mem.put("prediction_id", r.predictionId); mem.put("predictor", r.predictor); mem.put("proposition", r.proposition);
            mem.put("probability", r.probability); mem.put("actual", af); mem.put("correct_direction", r.status.equals("hit"));
            mem.put("brier", r.brier); mem.put("created_ms", r.createdMs); mem.put("resolved_ms", r.resolvedMs); mem.put("resolution_event_id", ev.eventId);
            errorMemory.add(mem);
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("prediction_id", r.predictionId); res.put("predictor", r.predictor); res.put("probability", r.probability); res.put("actual", af);
            res.put("brier", r.brier); res.put("status", r.status); res.put("resolved_ms", r.resolvedMs);
            resolutions.add(res);
        }
    }

    public List<Pred> visiblePredictions(long now, long cap, String predictor) {
        List<Pred> out = new ArrayList<>();
        for (String id : predOrder) {
            Pred r = predictions.get(id);
            if (predRetracted.contains(id) || r.availableMs > now || r.createdMs > cap) continue;
            if (predictor != null && !predictor.equals(r.predictor)) continue;
            out.add(r);
        }
        return out;
    }

    public Pred initialPrediction(String predictor, long now, long cap) {
        Pred best = null;
        for (Pred r : visiblePredictions(now, cap, predictor)) {
            if (best == null || r.createdMs < best.createdMs || (r.createdMs == best.createdMs && (r.availableMs < best.availableMs || (r.availableMs == best.availableMs && r.predictionId.compareTo(best.predictionId) < 0)))) best = r;
        }
        return best;
    }

    public Pred latestPrediction(String predictor, long now, long cap) {
        List<Pred> vis = visiblePredictions(now, cap, predictor);
        if (vis.isEmpty()) return null;
        Set<String> superseded = new LinkedHashSet<>();
        for (Pred r : vis) if (r.supersedes != null && !r.status.equals("void")) superseded.add(r.supersedes);
        List<Pred> pool = new ArrayList<>();
        for (Pred r : vis) if (!superseded.contains(r.predictionId)) pool.add(r);
        if (pool.isEmpty()) pool = vis;
        Pred best = null;
        for (Pred r : pool) {
            if (best == null || r.createdMs > best.createdMs || (r.createdMs == best.createdMs && (r.availableMs > best.availableMs || (r.availableMs == best.availableMs && r.predictionId.compareTo(best.predictionId) > 0)))) best = r;
        }
        return best;
    }

    public List<Map<String, Object>> recentErrors(long now, int limit) {
        List<Map<String, Object>> mem = new ArrayList<>();
        for (Map<String, Object> m : errorMemory) if (m.get("resolved_ms") instanceof Number n && n.longValue() <= now) mem.add(m);
        mem.sort((a, b) -> {
            int c = Long.compare(((Number) a.get("resolved_ms")).longValue(), ((Number) b.get("resolved_ms")).longValue());
            return c != 0 ? c : String.valueOf(a.get("prediction_id")).compareTo(String.valueOf(b.get("prediction_id")));
        });
        while (mem.size() > limit) mem.remove(0);
        return mem;
    }

    // ---------------- forecast ----------------
    private void observeForecast(Ev ev) {
        String et = ev.eventType;
        if (et.equals("prediction_evidence")) {
            String prop = canon(ev.a("proposition"));
            String pid = propId(prop, ev.a("proposition_id"));
            if (prop.isEmpty()) { Map<String, Object> info = props.get(pid); prop = info != null ? String.valueOf(info.get("proposition")) : pid; }
            Map<String, Object> info = props.get(pid);
            if (info == null) { info = new LinkedHashMap<>(); info.put("proposition", prop); info.put("base_rate", 0.5); info.put("base_rate_available_ms", ev.availableMs); props.put(pid, info); }
            if (!prop.isEmpty() && String.valueOf(info.getOrDefault("proposition", "")).isEmpty()) info.put("proposition", prop);
            if (ev.attrs.get("base_rate") instanceof Number n && ev.availableMs >= ((Number) info.getOrDefault("base_rate_available_ms", -1L)).longValue()) {
                info.put("base_rate", clip(n.doubleValue(), 0.02, 0.98)); info.put("base_rate_available_ms", ev.availableMs);
            }
            if (ev.attrs.get("target_ms") instanceof Number n) info.put("target_ms", n.longValue());
            String dir = ev.has("direction") ? ev.a("direction").toLowerCase() : "support";
            int sign = (dir.equals("support") || dir.equals("for") || dir.equals("raise") || dir.equals("yes") || dir.equals("positive") || dir.equals("+")) ? 1 : -1;
            Forecast before = forecastRaw(pid, ev.availableMs, INF);
            Cue c = new Cue(); c.evidenceId = ev.eventId; c.propositionId = pid; c.direction = dir; c.sign = sign;
            c.strength = ev.ad("strength", 1.0); c.confidence = ev.confidence; c.source = ev.source; c.sourceType = ev.sourceType;
            c.availableMs = ev.availableMs; c.eventTime = ev.mediaMs;
            cues.computeIfAbsent(pid, k -> new ArrayList<>()).add(c);
            Forecast after = forecastRaw(pid, ev.availableMs, INF);
            if (Math.abs(after.rawProbability - before.rawProbability) >= revisionThreshold && !before.evidenceIds.isEmpty()) {
                Map<String, Object> rev = new LinkedHashMap<>();
                rev.put("at_ms", ev.availableMs); rev.put("evidence_id", ev.eventId); rev.put("prev_probability", before.probability);
                rev.put("new_probability", after.probability); rev.put("direction", dir);
                forecastRevisions.computeIfAbsent(pid, k -> new ArrayList<>()).add(rev);
            }
        } else if ((et.equals("payoff") || et.equals("outcome") || et.equals("resolution")) && (ev.has("proposition_id") || ev.has("proposition"))) {
            String prop = canon(ev.a("proposition")); String pid = propId(prop, ev.a("proposition_id"));
            Object occ = ev.attrs.containsKey("occurs") ? ev.attrs.get("occurs") : ev.attrs.get("actual");
            if (occ != null) {
                Map<String, Object> o = new LinkedHashMap<>();
                boolean yes = occ instanceof Boolean b ? b : (occ instanceof Number n && n.doubleValue() != 0);
                o.put("actual", yes ? 1.0 : 0.0); o.put("resolved_ms", ev.availableMs); o.put("event_id", ev.eventId);
                outcomes.put(pid, o);
            }
        }
    }

    private double effProb(Cue c, long now) {
        double rel = sourceReliability ? beliefs.reliability(c.source, c.sourceType, now) : 0.85;
        return clip(c.confidence * (0.4 + 0.6 * rel), 0.08, 0.95);
    }

    public Forecast forecastRaw(String pid, long now, long cap) {
        Map<String, Object> info = props.get(pid);
        String proposition = info != null ? String.valueOf(info.getOrDefault("proposition", pid)) : pid;
        double base = 0.5;
        if (info != null && ((Number) info.getOrDefault("base_rate_available_ms", 0L)).longValue() <= now && info.get("base_rate") instanceof Number n) base = n.doubleValue();
        List<Cue> visible = new ArrayList<>();
        for (Cue c : cues.getOrDefault(pid, new ArrayList<>())) {
            if (c.availableMs > now || cueRetracted.contains(c.evidenceId) || c.eventTime > cap) continue;
            visible.add(c);
        }
        Forecast f = new Forecast(); f.propositionId = pid; f.proposition = proposition; f.prior = base; f.probability = base; f.rawProbability = base;
        for (Cue c : visible) f.evidenceIds.add(c.evidenceId);
        List<Map<String, Object>> revs = forecastRevisions.getOrDefault(pid, new ArrayList<>());
        f.revisionCount = revs.size();
        if (modeRule) {
            if (!visible.isEmpty()) {
                Cue latest = visible.get(0);
                for (Cue c : visible) if (c.availableMs > latest.availableMs || (c.availableMs == latest.availableMs && c.evidenceId.compareTo(latest.evidenceId) > 0)) latest = c;
                double p = clip(base + 0.18 * latest.sign * latest.strength, 0.05, 0.95);
                f.rawProbability = p; f.probability = p; f.independentIds.add(latest.evidenceId);
            }
            return f;
        }
        List<String> ids = new ArrayList<>();
        for (Cue c : visible) ids.add(c.evidenceId);
        Map<String, Cue> byId = new LinkedHashMap<>();
        for (Cue c : visible) byId.put(c.evidenceId, c);
        List<Cue> accepted = new ArrayList<>();
        if (dedup) {
            EvidenceGraph.Selection sel = graph.selectIndependent(ids, eid -> {
                Cue c = byId.get(eid);
                double s = Math.abs(logit(effProb(c, now))) * c.strength;
                if (dedup) s *= Math.pow(0.6, graph.depth(eid));
                return s;
            });
            Set<String> acc = new LinkedHashSet<>(sel.accepted);
            for (Cue c : visible) if (acc.contains(c.evidenceId)) accepted.add(c);
            for (String rej : sel.rejected.keySet()) f.duplicateIds.add(rej);
            java.util.Collections.sort(f.duplicateIds);
        } else accepted.addAll(visible);
        double llrTotal = logit(base);
        Long target = info != null && info.get("target_ms") instanceof Number n ? n.longValue() : null;
        for (Cue c : accepted) {
            double p = effProb(c, now);
            double llr = c.sign * c.strength * logit(p);
            double w = dedup ? Math.pow(0.6, graph.depth(c.evidenceId)) : 1.0;
            if (decay && halfLifeMs > 0) {
                w *= Math.pow(0.5, Math.max(0, now - c.availableMs) / halfLifeMs);
                if (target != null && target > now) w *= Math.pow(0.5, (target - now) / (8.0 * halfLifeMs));
            }
            llrTotal += llr * w;
            f.independentIds.add(c.evidenceId);
        }
        double raw = sigmoid(llrTotal);
        f.rawProbability = raw; f.probability = raw;
        return f;
    }

    public Forecast forecast(String pid, long now, long cap) {
        Forecast f = forecastRaw(pid, now, cap);
        Map<String, Object> o = outcomes.get(pid);
        if (o != null && ((Number) o.get("resolved_ms")).longValue() <= now) { f.resolved = true; f.actual = ((Number) o.get("actual")).doubleValue(); }
        return f;
    }
}
