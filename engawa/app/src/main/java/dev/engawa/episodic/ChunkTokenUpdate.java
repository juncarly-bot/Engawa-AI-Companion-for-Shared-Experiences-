package dev.engawa.episodic;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Token contribution of one or more memories in a cold chunk: aggregated postings weight per token and document
 * frequency delta per token. Positive for additions, negative values for removals.
 */
public final class ChunkTokenUpdate {
    public final Map<String, Double> weights = new LinkedHashMap<>();
    public final Map<String, Integer> dfCounts = new LinkedHashMap<>();

    public void add(String token, double weight) {
        weights.merge(token, weight, Double::sum);
        dfCounts.merge(token, 1, Integer::sum);
    }

    public void subtract(String token, double weight) {
        weights.merge(token, -weight, Double::sum);
        dfCounts.merge(token, -1, Integer::sum);
    }

    public void addAll(ChunkTokenUpdate other) {
        for (Map.Entry<String, Double> e : other.weights.entrySet()) weights.merge(e.getKey(), e.getValue(), Double::sum);
        for (Map.Entry<String, Integer> e : other.dfCounts.entrySet()) dfCounts.merge(e.getKey(), e.getValue(), Integer::sum);
    }

    public boolean isEmpty() { return weights.isEmpty() && dfCounts.isEmpty(); }
}
