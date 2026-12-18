package dev.engawa.episodic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Outcome of remember/correct: which row became the canonical memory and what changed. */
public final class RememberResult {
    public long id = -1;
    public boolean merged;              // consolidated into an existing canonical memory
    public boolean confirmed;           // same value as current slot -> confirmed existing
    public boolean supersededOld;       // old slot value moved to SUPERSEDED history
    public boolean conflictRejected;    // lower-authority (e.g. AI guess) could not overwrite user-confirmed slot
    public long mergedFromId;
    public List<Long> supersededIds = new ArrayList<>();

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id); m.put("merged", merged); m.put("confirmed", confirmed);
        m.put("superseded_old", supersededOld); m.put("conflict_rejected", conflictRejected);
        m.put("merged_from_id", mergedFromId); m.put("superseded_ids", supersededIds);
        return m;
    }
}
