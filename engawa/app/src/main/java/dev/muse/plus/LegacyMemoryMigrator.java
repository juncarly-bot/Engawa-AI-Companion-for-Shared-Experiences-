package dev.muse.plus;

import dev.engawa.episodic.EpisodicMemoryEngine;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.MemoryStore;
import dev.engawa.episodic.RememberRequest;
import dev.engawa.episodic.RememberResult;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/**
 * Phase 10 migration from the existing Store `entries` memories into the episodic memory engine.
 *
 * Transactional and resumable: rows are processed in ascending id order inside one store transaction, and the
 * last processed entry id plus the entry-id -> episodic-id map are written in the same transaction. An interruption
 * or failure rolls back both memories and ledger, so a retry after restart starts from the previous checkpoint
 * without duplicates or loss. Callers must discard/recreate the in-memory engine after a rollback.
 */
final class LegacyMemoryMigrator {
    static final String META_UPTOD = "legacy_migrated_upto";
    static final String META_MAP = "legacy_entry_map";

    interface Fault { void beforeRow(long entryId, int index) throws Exception; }

    record Result(int migrated, int skipped, long upto, Map<Long, Long> mapping) {}

    private LegacyMemoryMigrator() {}

    static RememberRequest toRequest(JSONObject row, long now) {
        long id = row.optLong("id", 0);
        String kind = row.optString("kind", "episode");
        String source = row.optString("source", "user");
        int weight = Math.max(1, Math.min(5, row.optInt("weight", 3)));
        int confidence = Math.max(0, Math.min(100, row.optInt("confidence", 100)));
        long updated = row.optLong("updated", now);
        MemoryRecord.Layer layer = switch (kind) {
            case "open" -> MemoryRecord.Layer.UNRESOLVED;
            case "long", "study", "project", "summary" -> MemoryRecord.Layer.SEMANTIC;
            default -> MemoryRecord.Layer.EPISODIC;
        };
        MemoryRecord.Provenance provenance = switch (source) {
            case "user" -> MemoryRecord.Provenance.USER_STATED;
            case "ai" -> MemoryRecord.Provenance.AI_INFERRED;
            case "import" -> MemoryRecord.Provenance.IMPORTED;
            default -> MemoryRecord.Provenance.OBSERVED;
        };
        RememberRequest req = RememberRequest.of(layer, row.optString("body", "").strip(), provenance)
                .importance(Math.min(100, weight * 20))
                .confidence(confidence)
                .at(updated > 0 ? updated : now, updated > 0 ? updated : now)
                .sourceRef("entry:" + id)
                .tag("legacy-entry").tag("legacy:" + kind)
                .allowMerge(false);
        return req;
    }

    static Map<Long, Long> loadMapping(MemoryStore store) {
        Map<Long, Long> out = new LinkedHashMap<>();
        String raw = store.getMeta(META_MAP);
        if (raw == null || raw.isBlank()) return out;
        try {
            JSONObject o = new JSONObject(raw);
            for (var it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                try { out.put(Long.parseLong(k), o.getLong(k)); } catch (RuntimeException ignored) {}
            }
        } catch (Exception ignored) {}
        return out;
    }

    static String mappingJson(Map<Long, Long> mapping) {
        JSONObject o = new JSONObject();
        try {
            for (var e : mapping.entrySet()) o.put(Long.toString(e.getKey()), e.getValue());
        } catch (Exception impossible) { throw new IllegalStateException(impossible); }
        return o.toString();
    }

    static Result migrate(MemoryStore store, EpisodicMemoryEngine engine, List<JSONObject> rows, long now, Fault fault)
            throws Exception {
        Map<Long, Long> mapping = loadMapping(store);
        long upto = parseLong(store.getMeta(META_UPTOD), 0);
        List<JSONObject> sorted = new ArrayList<>(rows == null ? List.of() : rows);
        sorted.sort(Comparator.comparingLong(r -> r.optLong("id", 0)));
        int migrated = 0, skipped = 0, index = 0;
        long newUpto = upto;
        store.begin();
        boolean ok = false;
        try {
            for (JSONObject row : sorted) {
                long entryId = row.optLong("id", 0);
                if (entryId <= 0 || entryId <= upto) continue;
                if (fault != null) fault.beforeRow(entryId, index++);
                if (row.optLong("disabled", 0) != 0 || row.optString("body", "").isBlank()) {
                    skipped++;
                    newUpto = Math.max(newUpto, entryId);
                    continue;
                }
                RememberRequest req = toRequest(row, now);
                RememberResult res = engine.remember(req, now);
                if (res != null && res.id > 0) {
                    mapping.put(entryId, res.id);
                    migrated++;
                }
                newUpto = Math.max(newUpto, entryId);
            }
            store.putMeta(META_UPTOD, Long.toString(newUpto));
            store.putMeta(META_MAP, mappingJson(mapping));
            store.commit();
            ok = true;
            return new Result(migrated, skipped, newUpto, mapping);
        } finally {
            if (!ok) store.rollback();
        }
    }

    static long parseLong(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try { return Long.parseLong(raw.strip()); } catch (NumberFormatException e) { return fallback; }
    }
}
