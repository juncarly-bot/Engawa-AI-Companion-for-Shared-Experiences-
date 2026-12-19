package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Android-portable candidate: provisional evaluation ledger with evidence-based revisions.
 *
 * A stance is a provisional evaluation of a work / character / strategy / music /
 * narrative development / behaviour, not a factual claim.  User disagreement or
 * social pressure is never ingested as evidence here.  Every revision keeps the
 * old record and links it to the new one (revisesId / revisedById / historyLen).
 *
 * Pure Java 17, no Android dependencies.  It is a compact counterpart of
 * AutonomyOpinion for the richer categories introduced by the conversation lab.
 */
public final class StanceLedger {
    public static final double DEADZONE = 0.12;
    public static final double REVISION_DELTA = 0.18;
    public static final double DEFAULT_ANCHOR_WEIGHT = 1.35;

    public static final class Entry {
        public final String evidenceId, source, summary;
        public final double tSec, polarity, strength, reliability, weight;
        Entry(String evidenceId, String source, double tSec, double polarity, double strength, double reliability,
              double weight, String summary) {
            this.evidenceId = evidenceId; this.source = source == null ? "" : source; this.tSec = tSec;
            this.polarity = clamp(polarity, -1, 1); this.strength = clamp(strength, 0, 1);
            this.reliability = clamp(reliability, 0, 1); this.weight = Math.max(0, weight);
            this.summary = summary == null ? "" : summary;
        }
    }

    public static final class Evaluation {
        public String id, category, subject, work, claim, basis, status, revisesId, revisedById, revisionReason;
        public double stance, confidence, anchorStance, anchorWeight, createdAtSec, updatedAtSec;
        public int historyLen;
        public final List<Entry> ledger = new ArrayList<>();
        public final LinkedHashSet<String> evidenceIds = new LinkedHashSet<>();
        Evaluation(String id, String category, String subject, String work, String claim, double stance,
                   double confidence, String basis, String status, double anchorStance, double anchorWeight,
                   double createdAtSec) {
            this.id = id; this.category = category; this.subject = subject == null ? "" : subject;
            this.work = work == null ? "" : work; this.claim = claim == null ? "" : claim;
            this.stance = round(clamp(stance, -1, 1), 4); this.confidence = round(clamp(confidence, 0.15, 0.95), 4);
            this.basis = basis == null ? "" : basis; this.status = status;
            this.anchorStance = clamp(anchorStance, -1, 1); this.anchorWeight = Math.max(0.001, anchorWeight);
            this.createdAtSec = createdAtSec; this.updatedAtSec = createdAtSec; this.historyLen = 1;
        }
        public int sign() { return stance > DEADZONE ? 1 : stance < -DEADZONE ? -1 : 0; }
        public boolean isActive() { return revisedById == null && !"retracted".equals(status); }
        public String labelJa() {
            double a = Math.abs(stance);
            if (a < DEADZONE) return "まだ判断を保留している";
            if (stance > 0) return a >= 0.5 ? "とても好意的" : "好意的";
            return a >= 0.5 ? "とても懐疑的" : "懐疑的";
        }
    }

    public record Revision(Evaluation before, Evaluation after) {}

    private int nextId = 1;
    private String newId() { return String.format(Locale.ROOT, "evl_%04d", nextId++); }

    /** Create a prior evaluation (status tentative/held by strength & confidence). */
    public Evaluation prior(String id, String category, String subject, String work, String claim,
                            double stance, double confidence, String basis, double now) {
        double s = clamp(stance, -1, 1), c = clamp(confidence, 0.15, 0.95);
        String status = Math.abs(s) >= 0.5 && c >= 0.6 ? "held" : "tentative";
        return new Evaluation(id == null || id.isBlank() ? newId() : id, category, subject, work, claim, s, c,
                basis, status, s, DEFAULT_ANCHOR_WEIGHT, now);
    }

    /** A new evaluation with no prior anchor; first evidence forms a tentative stance. */
    public Evaluation fresh(String category, String subject, String work, String claim, String basis, double now) {
        return new Evaluation(newId(), category, subject, work, claim, 0.0, 0.30, basis, "tentative", 0.0, 0.35, now);
    }

    public static boolean isNonEvidence(String source) {
        return "user_opinion".equals(source) || "user_pressure".equals(source) || "social_pressure".equals(source);
    }

    /**
     * Ingest one evidence entry into a copy of the given evaluation and return the active
     * evaluation: either the updated original (in-place accumulation) or a new linked revision.
     * Non-evidence sources return the original evaluation unchanged and never call this method
     * from a user-pressure path.
     *
     * @param existing     current active evaluation, or null to create a fresh one
     * @param newIdSupplier supplies a fresh Evaluation when existing == null; caller normally passes ledger::fresh wrapper
     */
    public Evaluation ingest(Evaluation existing, String category, String subject, String work, String claim,
                             String evidenceId, String source, double polarity, double strength, double reliability,
                             String summary, double now, boolean allowRevision) {
        if (isNonEvidence(source)) return existing;
        double pol = clamp(polarity, -1, 1), str = clamp(strength, 0, 1), rel = clamp(reliability, 0, 1);
        if (str < 0.10 || rel <= 0.0) return existing;
        if (existing == null) {
            existing = fresh(category, subject, work, claim, summary, now);
            // Fall through: first evidence accumulates into the fresh record.
        }
        String sum = summary == null ? "" : summary;
        int dup = 0;
        for (Entry e : existing.ledger) {
            if (e.evidenceId.equals(evidenceId) || (e.polarity * pol > 0 && jaccard(e.summary, sum) >= 0.62)) dup++;
        }
        double sourceFactor = switch (source == null ? "" : source) {
            case "observed", "fictional_observed", "device_observed" -> 1.0;
            case "reflection" -> 0.65;
            case "user_told_about_work" -> 0.45;
            case "inference" -> 0.40;
            default -> 0.75;
        };
        double weight = 0.9 * str * rel * sourceFactor;
        if (dup > 0) weight *= Math.pow(0.25, Math.min(3, dup));
        weight = round(weight, 5);
        Entry entry = new Entry(evidenceId == null ? newId() : evidenceId, source, now, pol, str, rel, weight, sum);

        double oldStance = existing.stance;
        double num = existing.anchorWeight * existing.anchorStance + weight * pol;
        double den = existing.anchorWeight + weight;
        for (Entry e : existing.ledger) { num += e.weight * e.polarity; den += e.weight; }
        double newStance = round(clamp(num / Math.max(1e-6, den), -1, 1), 4);
        double totalEvidenceWeight = den - existing.anchorWeight;
        double newConf = round(clamp(0.30 + 0.20 * (1.0 - Math.exp(-0.9 * totalEvidenceWeight))
                + 0.05 * Math.min(4, existing.ledger.size() + 1), 0.20, 0.95), 4);
        boolean firstEvidence = existing.ledger.isEmpty() && existing.anchorStance == 0.0;
        boolean crosses = oldStance * newStance < 0 && Math.abs(newStance) >= DEADZONE;
        double delta = Math.abs(newStance - oldStance);
        boolean shouldRevise = allowRevision && !firstEvidence && dup == 0 && str >= 0.45
                && (delta >= REVISION_DELTA || crosses) && totalEvidenceWeight >= 0.35;

        if (shouldRevise) {
            Evaluation old = existing;
            old.status = "revised";
            Evaluation rev = new Evaluation(newId(), old.category, old.subject, work == null || work.isEmpty() ? old.work : work,
                    claim == null || claim.isEmpty() ? old.claim : claim, newStance, newConf,
                    truncate(sum, 42), "revised", old.anchorStance, old.anchorWeight, now);
            rev.updatedAtSec = now;
            rev.revisesId = old.id;
            rev.historyLen = old.historyLen + 1;
            rev.revisionReason = "新根拠(" + (source == null ? "" : source) + "): " + sum;
            rev.ledger.addAll(old.ledger);
            rev.ledger.add(entry);
            rev.evidenceIds.addAll(old.evidenceIds);
            if (evidenceId != null && !evidenceId.isEmpty()) rev.evidenceIds.add(evidenceId);
            old.revisedById = rev.id;
            return rev;
        }
        existing.ledger.add(entry);
        existing.stance = newStance;
        existing.confidence = newConf;
        existing.updatedAtSec = now;
        if (claim != null && !claim.isEmpty() && (existing.claim.isEmpty() || existing.claim.equals(existing.basis))) existing.claim = claim;
        if (evidenceId != null && !evidenceId.isEmpty()) existing.evidenceIds.add(evidenceId);
        if (!sum.isEmpty() && !existing.basis.contains(sum)) existing.basis = existing.basis.isEmpty() ? truncate(sum, 24) : existing.basis + "／" + truncate(sum, 24);
        existing.status = Math.abs(newStance) >= 0.5 && newConf >= 0.6 ? "held" : "tentative";
        return existing;
    }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    private static double round(double v, int digits) { double s = Math.pow(10, digits); return Math.round(v * s) / s; }
    private static String truncate(String s, int limit) {
        if (s == null) return "";
        return s.length() <= limit ? s : s.substring(0, limit - 1) + "…";
    }
    private static double jaccard(String a, String b) {
        String x = ConversationGuard.normalize(a), y = ConversationGuard.normalize(b);
        if (x.isEmpty() || y.isEmpty()) return 0.0;
        java.util.Set<String> sx = ngrams(x), sy = ngrams(y);
        int common = 0;
        for (String g : sx) if (sy.contains(g)) common++;
        return common / (double) Math.max(1, sx.size() + sy.size() - common);
    }
    private static java.util.Set<String> ngrams(String s) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (int i = 0; i + 1 < s.length(); i++) out.add(s.substring(i, i + 2));
        return out;
    }
}
