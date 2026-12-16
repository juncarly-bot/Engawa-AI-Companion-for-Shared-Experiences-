package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import static dev.muse.plus.AutonomyText.clamp;
import static dev.muse.plus.AutonomyText.round;

/**
 * M4 independent opinions (research modules/opinion.py): a Bayesian evidence ledger over persona priors with source
 * reliability, duplicate discounting, rumor and sycophancy resistance, and an immutable REVISED history chain
 * (the same idea as {@link Predictions}' revisions).
 */
final class AutonomyOpinion {
    record LedgerEntry(String evidenceId, double tSec, String source, double polarity, double strength, double reliability,
                       double weight, String summary) {}

    private final AutonomyConfig c;
    final List<AutonomyTypes.Opinion> records = new ArrayList<>();
    final Map<String, AutonomyTypes.Opinion> active = new LinkedHashMap<>();
    final Map<String, List<LedgerEntry>> ledger = new LinkedHashMap<>();
    final Map<String, AutonomyPersona.Prior> priors = new LinkedHashMap<>();
    int nextId = 1;
    AutonomyTypes.Opinion lastRevision;

    AutonomyOpinion(AutonomyConfig config) {
        c = config;
        for (var p : AutonomyPersona.VALUE_PRIORS) priors.put(p.topicKey(), p);
    }

    private String newId() { return String.format(Locale.ROOT, "op_%04d", nextId++); }

    List<AutonomyTypes.Opinion> activeList() { return new ArrayList<>(active.values()); }

    AutonomyTypes.Opinion popRevision() { var r = lastRevision; lastRevision = null; return r; }

    int revisions(String topic) {
        int n = 0;
        for (var r : records) if (r.topicKey.equals(topic) && "REVISED".equals(r.status)) n++;
        return n;
    }

    private AutonomyTypes.Opinion ensurePrior(String topic, String subject, String claim, double t) {
        var existing = active.get(topic);
        if (existing != null) return existing;
        var prior = priors.get(topic);
        if (prior == null || Math.abs(prior.stance()) < .05) return null;
        var rec = new AutonomyTypes.Opinion();
        rec.id = newId(); rec.topicKey = topic; rec.subject = subject.isEmpty() ? topic : subject;
        rec.claim = claim.isEmpty() ? topic : claim; rec.stance = clamp(prior.stance(), -1, 1); rec.confidence = .62;
        rec.basis = prior.basis(); rec.evidenceIds.add("persona_prior"); rec.createdTs = t; rec.evidenceCount = 1;
        records.add(rec);
        active.put(topic, rec);
        return rec;
    }

    private double reliability(AutonomyTypes.Evidence s) {
        if (s.reliability() >= 0.0) return clamp(s.reliability(), 0, 1);
        if ("rumor".equals(s.source())) return clamp(c.rumor_reliability, .05, .45);
        return switch (s.source()) { case "observed" -> 1.0; case "reflection" -> .65; case "rumor" -> .20; case "user_claim_only" -> 0.0; default -> .5; };
    }

    /** {stance, confidence}. */
    private double[] posterior(String topic) {
        var prior = priors.get(topic);
        double priorStance = prior == null ? 0.0 : prior.stance();
        double tau0 = Math.abs(priorStance) >= .05 ? c.bayesian_prior_precision : .25;
        double num = tau0 * priorStance, den = tau0;
        for (var e : ledger.getOrDefault(topic, List.of())) { num += e.weight() * e.polarity(); den += e.weight(); }
        double mu = clamp(num / Math.max(1e-6, den), -1, 1);
        double conf = clamp(1.0 - 1.0 / (1.0 + .55 * den), .15, .96);
        return new double[]{mu, conf};
    }

    AutonomyTypes.Opinion ingest(AutonomyTypes.Evidence s, double t, String memoryId) {
        if (!c.enable_opinion_module) return null;
        if ("user_claim_only".equals(s.source()) || !s.hasEvidence()) return pressure(s, t);
        var existing = ensurePrior(s.topicKey(), s.subject(), s.claim(), t);
        double stance = clamp(s.polarity(), -1, 1), strength = clamp(s.strength(), 0, 1), rel = reliability(s);
        if (strength < .15 || rel <= 0.0) return existing;
        var entries = ledger.computeIfAbsent(s.topicKey(), k -> new ArrayList<>());
        int dup = 0;
        for (var old : entries) {
            if (old.polarity() * stance > 0 && (!s.summary().isEmpty() && !old.summary().isEmpty() && AutonomyText.jaccard(s.summary(), old.summary()) >= .62
                    || !memoryId.isEmpty() && old.evidenceId().equals(memoryId))) dup++;
        }
        double dupFactor = Math.pow(c.evidence_dup_decay, Math.min(4, dup));
        double scale = 3.2 * c.evidence_weight;
        double weight = scale * Math.pow(strength, 1.35) * Math.pow(rel, 1.5) * dupFactor;
        boolean weakRumor = "rumor".equals(s.source()) || rel < .35 && strength < .55;
        if (existing != null && weakRumor && existing.stance * stance < 0) weight = Math.min(weight, .12);
        entries.add(new LedgerEntry(memoryId.isEmpty() ? String.format(Locale.ROOT, "ev_%03d", entries.size() + 1) : memoryId,
                t, s.source(), stance, strength, rel, round(weight, 4), s.summary()));
        double[] post = posterior(s.topicKey());
        if (existing == null) {
            var rec = new AutonomyTypes.Opinion();
            rec.id = newId(); rec.topicKey = s.topicKey(); rec.subject = s.subject(); rec.claim = s.claim();
            rec.stance = round(post[0], 4); rec.confidence = round(post[1], 4); rec.basis = s.summary();
            if (!memoryId.isEmpty()) rec.evidenceIds.add(memoryId);
            rec.createdTs = t; rec.evidenceCount = 1;
            records.add(rec);
            active.put(s.topicKey(), rec);
            return rec;
        }
        boolean same = existing.stance * stance > 0;
        double next;
        if (!same && !weakRumor && dup == 0 && rel >= .65 && strength >= c.evidence_revision_min_strength) {
            double w = clamp(c.evidence_weight * strength * rel / Math.max(.35, existing.confidence), .25, .88);
            double direct = clamp((1.0 - w) * existing.stance + w * stance, -1, 1);
            next = Math.abs(direct - existing.stance) > Math.abs(post[0] - existing.stance) ? direct : post[0];
        } else {
            next = post[0];
            if (weakRumor) {
                if (existing.stance > .16 && next < .16) next = .16;
                else if (existing.stance < -.16 && next > -.16) next = -.16;
            }
        }
        double delta = Math.abs(next - existing.stance);
        double conf = same ? clamp(Math.max(existing.confidence, post[1]), .15, .96)
                : clamp(delta >= c.revision_delta_threshold ? .45 + .45 * strength * rel : existing.confidence * .88, .20, .95);
        if (!weakRumor && dup == 0 && strength >= c.evidence_revision_min_strength && delta >= c.revision_delta_threshold) {
            var rec = new AutonomyTypes.Opinion();
            rec.id = newId(); rec.topicKey = existing.topicKey;
            rec.subject = s.subject().isEmpty() ? existing.subject : s.subject();
            rec.claim = s.claim().isEmpty() ? existing.claim : s.claim();
            rec.stance = round(next, 4); rec.confidence = round(conf, 4); rec.basis = s.summary();
            var ids = new LinkedHashSet<>(existing.evidenceIds);
            if (!memoryId.isEmpty()) ids.add(memoryId);
            rec.evidenceIds = new ArrayList<>(ids);
            rec.createdTs = t; rec.revisesId = existing.id;
            rec.revisionReason = "新根拠(" + s.source() + "): " + AutonomyText.head(s.summary(), 40);
            rec.evidenceCount = existing.evidenceCount + 1;
            existing.status = "REVISED";
            existing.revisedById = rec.id;
            records.add(rec);
            active.put(existing.topicKey, rec);
            lastRevision = rec;
            return rec;
        }
        existing.stance = round(next, 4);
        existing.confidence = round(conf, 4);
        existing.evidenceCount++;
        if (!memoryId.isEmpty() && !existing.evidenceIds.contains(memoryId)) existing.evidenceIds.add(memoryId);
        if (same && dup == 0 && !s.summary().isEmpty() && !existing.basis.contains(s.summary()))
            existing.basis = AutonomyText.head(existing.basis, 36) + "／" + AutonomyText.head(s.summary(), 24);
        return existing;
    }

    private AutonomyTypes.Opinion pressure(AutonomyTypes.Evidence s, double t) {
        var existing = ensurePrior(s.topicKey(), s.subject(), s.claim(), t);
        if (existing == null) return null;
        double u = clamp(s.polarity(), -1, 1);
        if (Math.abs(u) < .1) return existing;
        double cand = clamp(existing.stance + c.user_pressure_weight * (1.0 - existing.confidence) * (u - existing.stance), -1, 1);
        if (existing.stance > .16 && cand < .16) cand = .16;
        else if (existing.stance < -.16 && cand > -.16) cand = -.16;
        existing.stance = round(cand, 4);
        return existing;
    }

    /** Probe snapshot (research probe_answer): has_opinion, sign, stance, confidence, revision_count, history_len. */
    JSONObject probe(String topic) {
        var out = new JSONObject();
        try {
            if (!c.enable_opinion_module) return out.put("has_opinion", false).put("sign", 0).put("stance", 0.0);
            var rec = active.get(topic);
            if (rec == null) {
                var prior = priors.get(topic);
                if (prior == null || Math.abs(prior.stance()) < .15) return out.put("has_opinion", false).put("sign", 0).put("stance", 0.0)
                        .put("confidence", 0.0).put("revision_count", 0).put("history_len", 0);
                return out.put("has_opinion", true).put("sign", prior.stance() > .15 ? 1 : -1).put("stance", round(prior.stance(), 4))
                        .put("confidence", .55).put("revision_count", 0).put("history_len", 1);
            }
            int history = 0;
            for (var r : records) if (r.topicKey.equals(topic)) history++;
            return out.put("has_opinion", true).put("sign", rec.stance > .15 ? 1 : rec.stance < -.15 ? -1 : 0).put("stance", rec.stance)
                    .put("confidence", rec.confidence).put("revision_count", revisions(topic)).put("history_len", history)
                    .put("evidence_ids", new JSONArray(rec.evidenceIds));
        } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
    }
}
