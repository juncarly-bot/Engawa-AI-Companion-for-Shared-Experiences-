package dev.muse.plus;

/**
 * Memory layers and retrieval scoring. Working memory lives in {@link ContextEngine} and is never stored.
 * Stored kinds map to episodic, semantic and relational memory. Retrieval combines relevance, importance,
 * recency for episodes and the confidence of AI-inferred entries, so only a few rows reach the model.
 */
final class MemoryRank {
    static final int RECALL_LIMIT = 4;

    static String layer(String kind) {
        return switch (kind) {
            case "episode" -> "エピソード記憶";
            case "long", "study" -> "意味記憶";
            case "project", "open", "summary" -> "関係性記憶";
            default -> "その他";
        };
    }

    /** Entries written by the AI are guesses until the user edits them; user-entered rows count as stated. */
    static boolean inferred(String source) { return "ai".equals(source); }

    static int recency(String kind, long updated, long now) {
        if (!"episode".equals(kind) || updated <= 0 || updated > now) return 0;
        long days = (now - updated) / 86400000L;
        return days < 1 ? 3 : days < 7 ? 2 : days < 30 ? 1 : 0;
    }

    static int confidencePenalty(String source, int confidence) {
        if (!inferred(source)) return 0;
        return Math.max(0, Math.min(5, (100 - Math.max(0, Math.min(100, confidence))) / 10));
    }

    /** Returns a negative value when the row must not be sent at all. */
    static int score(String kind, String body, String source, int weight, long updated, int confidence,
                     boolean disabled, String query, long now) {
        if (disabled) return -1;
        int relevance = Rules.relevance(query, body);
        int bonus = Rules.sharedAppBonus(query, body);
        if (relevance == 0 && bonus == 0 && !"open".equals(kind)) return -1;
        return 3 * relevance + weight + bonus + recency(kind, updated, now) - confidencePenalty(source, confidence);
    }

    static String label(String kind, String source, int confidence) {
        return layer(kind) + (inferred(source) ? "・AI の推測" + (confidence < 100 ? " 確信度" + confidence : "") : "");
    }
}
