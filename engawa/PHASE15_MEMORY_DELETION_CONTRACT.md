# Phase 15 Memory Deletion Contract (for future personality / shared-memory derived data)

- **Status:** design contract for future work. No personality-lab code or schema was integrated by this task; the read-only reference is `research/personality-shared-memory-lab` @ `83cbfe0` (`android/src/dev/engawa/psm/DeletionGuard.java`, `ANDROID_INTEGRATION_HANDOFF.md`), which requires deletion generation/tombstones, derived records carrying source IDs + generation, tombstones storing IDs/hash prefixes only, L6 pinned memory still user-deletable, and no resurrection across restart/replay.
- **Applies to:** future hierarchical/compressed memory (L0–L6), inside jokes, adaptation/preferences, emotion history, reflection/autonomy, embedding/semantic index, and relationship profiles. The current product implementation in `Store` schema v5 (`deletion_state`) and `CompanionMemory` is the foundation; this document specifies what future derived stores must honor.

## 1. Current foundation (implemented, schema v5)

| Mechanism | Current implementation | Contract for future derived data |
| --- | --- | --- |
| Deletion generation | `deletion_state('generation')` monotonic counter in `muse.db`; bumped by `Store.beginDeletion` for full wipe, work delete, entry delete, consent withdrawal | Every derived record/table/index row stores `deletion_generation` (or a per-scope generation) captured at write time. Writers compare at commit time under the owning store lock (check-and-write atomic, no check-then-write gap). |
| Full wipe | `episode_wipe_pending=<gen>` committed first; `Store.clearAll` clears `entries/narrative/api_usage/knowledge_index/prefs`; `CompanionMemory` erases `episodic-memory.db` synchronously via `onClearedSynchronously` and completes the marker only after worker/startup recovery; `openedEpoch` guards in `MuseOverlay`/`Mood`/`ShadowEvaluationLog`/`Store.narrative()` | Every store/worker/index/scheduler must register a synchronous wipe hook (like `onClearedSynchronously`) or observe the durable marker before serving reads/writes; startup must fail closed until pending erasure completes. |
| Work delete | `work_delete:<gen>` stores title + stable work key + affected entry IDs; committed before deletion; applied by `CompanionMemory.applyPendingDeletions` and Store cascade; startup reconciliation | Derived rows must carry `work_key` plus source `memory_id`/`event_id`; deletion by `work_key` must cascade to compressed summaries, inside jokes, adaptation signals, emotion links, reflections, embeddings and relationships. No title-substring matching as the only key. |
| Entry/event delete | `entry_delete:<gen>` stores entry ID + 16-hex SHA-256 hash prefix, never raw body; `CompanionMemory` removes mapped episodic IDs; `Store.delete` purges diary/adaptation/world/autonomy/knowledge text references; startup reconciliation removes mapping rows whose Store row vanished | Tombstones store only `(source_type, source_id, text_hash16, generation, deleted_at, reason)`; raw deleted text must never be stored in tombstones, logs, prompts, caches or embedding payloads. Hash comparisons use normalized text (`PrivacySanitizer.textHash16`-style strip/collapse-whitespace SHA-256 prefix). |
| Consent withdrawal | `consent_withdraw:<gen>` scope marker for `narrativeMemory` deletes story/relationship/prediction/world rows and bumps `narrativeConsentEpoch`; `Store.narrative()` handles fail closed. SHADOW log/epoch clearing on `observe`/log opt-out and stop/destroy | Each future scope (`personality_memory`, `inside_jokes`, `adaptation`, `emotion_history`, `reflection`, `embedding_index`, `relationships`) must map to an explicit withdrawal scope that: (a) synchronously commits a durable marker/generation, (b) invalidates in-flight writers for that scope, (c) deletes derived rows and index entries, (d) leaves unrelated scopes intact, (e) is idempotent and recovered on startup. |
| Overlay/delayed writers | `openedEpoch` + `prepareForWipe()`; Store.narrative() check+write under `synchronized(Store)`; Mood/Shadow epoch; workers capture `clearEpoch` at scheduling | Any debounce, Handler/Executor task, delayed API response, scheduler, vector-index batch, summary job or reflection job must capture the applicable generation at scheduling and compare at commit; stale work is dropped, not retried. |

## 2. Derived-data classes and required deletion metadata

| Derived class | Examples in current/future product | Required keys on each record | Delete triggers | Cascade/index actions |
| --- | --- | --- | --- | --- |
| Hierarchical/compressed memory (L0–L6) | raw turn L0, episode L1, work/chapter summary L2, long-term semantic L3, preference L4, reflection L5, relationship/persona L6 | `record_id`, `layer`, `work_key`, `source_memory_ids[]`, `source_event_ids[]`, `deletion_generation`, `text_hash16` (for dedupe/tombstone matching) | entry delete, work delete, full wipe, consent withdrawal, retention decay | Recompute or delete every summary whose `source_*` intersects deleted IDs; never keep a summary containing deleted text. L6 pinned still deletes on explicit user request/full wipe. |
| Inside jokes / humor candidates | joke templates/instances derived from episodes/turns | `joke_id`, `work_key`, `source_event_ids[]`, `source_memory_ids[]`, `generation` | source deletion, work delete, full wipe, user hide/delete | Delete or re-derive candidates; user-hidden tombstone blocks re-learning from remaining sources if spec requires. |
| Adaptation/preferences | `AdaptiveProfile` (`adaptation:v1`, journal, explicit prefs) | `domain`, `value`, `basis_event_ids[]`/`basis_memory_ids[]`, `generation` | explicit forget/delete/erase, work delete, full wipe, scope withdrawal | Remove observations derived from deleted IDs, recompute EMA/state; explicit settings always override; never learn from silence. |
| Emotion history | `EmotionContinuity`, mood summaries, appraisal event links | `emotion_event_id`, `source_event_id`/`source_memory_id`, `generation` | event/memory/work delete, full wipe, consent withdrawal | Remove linked segments and derived trend summaries; current transient UI state resets on wipe (`LifeHost.reset`, epoch guards). |
| Reflection / autonomy | `AutonomyHost` (`autonomy:v3`), reflection nodes/thoughts, world model (`world:v1`) | `node_id`, `source_event_ids[]`, `work_key`, `generation` | source/work delete, full wipe, consent withdrawal | Purge pending speech/thoughts and recompute/purge world beliefs; startup recovery must not resurrect from old snapshots. |
| Embedding / semantic index | `KnowledgeGateway.knowledge_index`, episodic chunk vectors/postings, any future vector DB | `vector_id`, `owner_type` (`memory`/`event`/`summary`), `owner_id`, `work_key`, `generation`; payload must not retain raw secret text if it can be tombstoned by ID | owner delete, work delete, full wipe, consent withdrawal, re-embedding | Delete vectors by `owner_id`/`work_key` synchronously or mark tombstoned and exclude from all reads; rebuild only from live rows; never include deleted IDs in search candidates. |
| Relationships | `Bond`, `RelationshipProfile`, relationship summaries | `relationship_id`, `work_key`/`person_id`, `source_event_ids[]`, `generation` | work/person delete, full wipe, consent withdrawal | Forget per-work/per-person experiences and derived summaries; full wipe removes profile rows (`bond` key). |

## 3. Proposed persistent schema (future migration, not applied in this task)

```sql
-- Already present in Store v5:
-- deletion_state(key TEXT PRIMARY KEY, value TEXT NOT NULL)
--   generation, episode_wipe_pending, work_delete:<gen>, entry_delete:<gen>, consent_withdraw:<gen>

-- Add in a future version (v6+) when personality/derived data lands:
CREATE TABLE derived_tombstones (
  generation INTEGER NOT NULL,
  scope TEXT NOT NULL,            -- memory | event | work | consent | derived_class
  target_id TEXT NOT NULL,        -- record/event/work id, never raw text
  text_hash16 TEXT NOT NULL DEFAULT '',
  deleted_at INTEGER NOT NULL,
  reason TEXT NOT NULL,           -- user_delete | work_delete | full_wipe | consent_withdraw | retention
  PRIMARY KEY (generation, scope, target_id)
);
CREATE INDEX derived_tombstones_target ON derived_tombstones(scope, target_id);
CREATE INDEX derived_tombstones_hash ON derived_tombstones(text_hash16);

-- Every future derived table includes:
--   deletion_generation INTEGER NOT NULL,
--   work_key TEXT NOT NULL DEFAULT '',
--   source_ids TEXT NOT NULL DEFAULT '[]' (or a normalized join table)
-- Tables: memory_summaries, inside_jokes, adaptation_observations, emotion_links,
--         reflection_nodes, embedding_vectors, relationship_evidence.
```

Rules:

1. **No raw deleted text** in tombstone rows, audit logs, metrics, exceptions or prompts. Only IDs + 16-hex normalized-text hash prefixes are retained.
2. **Tombstones are queried by ID first**; hash-prefix matching is only a secondary guard against re-ingestion of the same text from backups/replay. A hash collision must never delete unrelated data; if matched, require normalized text equality check in memory without persisting the raw text.
3. **L6 pinned memory:** pinning protects against retention/decay pruning only; explicit user delete, work delete, consent withdrawal and full wipe always delete it.
4. **Generation monotonicity:** generation must never decrease across restarts/restore; a restored backup must carry its generation/markers or be treated as imported data (sanitized and assigned a new generation).
5. **Single commit boundary per owner store:** a record and its derived rows/index entries should commit/delete atomically where they share SQLite; across DBs/files (episodic DB, file-based logs) use the durable marker + synchronous callback + startup reconciliation pattern from Phase 15.
6. **Fail-closed reads:** while any relevant marker is pending, reads/searches/prompt building for that scope return empty/omitted data; writes from a stale generation are dropped.

## 4. Required API lifecycle for future derived stores

1. **Request:** `beginDeletion(scope, targets)` commits `generation` + scope-specific marker/tombstone rows in `muse.db` transaction before any physical erase. If commit fails, throw and delete nothing; caller reports failure.
2. **Invalidate:** bump the scope/in-memory generation; stale scheduled writers fail closed at commit (atomic check+write under store lock). Overlay/UI cancels pending callbacks (`prepareForWipe`-style) before data deletion.
3. **Cascade:** delete primary rows and derived rows/vectors by source IDs/work key/tombstones; schedule synchronous physical erase for DBs/files that can be erased quickly, or keep a durable `*_wipe_pending` marker for expensive/index stores. Complete each marker only after successful erasure.
4. **Recover:** on open/init, apply pending markers before loading/serving derived data; reconcile orphan derived rows (owner missing) and stale mappings.
5. **Verify:** contract tests must cover full wipe, work delete, single memory/event delete, each consent scope, kill before async work, immediate restart, double delete idempotence, DB/marker write failure, stale writer/race, and replay/restore non-resurrection.

## 5. Contract test matrix for future integration

| Scenario | Required assertion |
| --- | --- |
| Full wipe with blocked worker + abrupt kill | After restart no primary or derived record/vector is recallable; pending markers complete; no prefs/narrative keys resurrect. |
| Work delete (title + stable work key) | Tagged memories, compressed summaries, inside jokes, adaptation signals, emotion links, reflections, embeddings and relationships tied to `work_key` are removed/re-derived; stale queued writer cannot recreate them. |
| Single memory/event delete | All derived rows whose `source_ids` contain the ID are deleted/re-derived; tombstones retain only ID/hash; other data remains. |
| Consent withdrawal per scope | Only that scope's marker/generation is committed; scope data/index entries are erased; in-flight handles from before withdrawal cannot write; unrelated scopes remain. |
| Marker write failure | Exception thrown; no primary/derived data deleted; no success UI. |
| Double delete | Second request is idempotent; no generation/tombstone corruption; no resurrection. |
| Replay/restore/import | Re-importing deleted text from backup is sanitized/tombstoned by hash guard; replayed events do not revive deleted rows; generations never decrease. |
| L6 pinned memory | Pin does not block explicit delete/work delete/consent/full wipe. |
| Index/vector rebuild | Deleted IDs never appear in candidates/results; rebuild from live rows only; search/rank metrics unaffected for live rows. |
| Cross-DB kill window | Any async erase/index purge leaves durable marker and startup recovery completes before ready; recall/prompt fail closed while pending. |

## 6. Integration notes / explicitly not done

- No `dev.engawa.psm` classes, L0–L6 tables, joke/reflection/embedding models or personality features were added by Phase 15. Existing `AdaptiveProfile`, `KnowledgeGateway`, `NarrativeMemory`, `WorldModelSession`, `AutonomyHost`, `CompanionMemory` remain the live systems and were hardened within their current schemas.
- Large spec changes required before implementing this contract:
  1. Add stable `work_key`/`source_ids` to legacy Store rows/migrator (schema v6) and backfill or tombstone-by-mapping strategy.
  2. Introduce scope-specific consent withdrawal UI/semantics for each future derived class (currently only `narrativeMemory` withdrawal and SHADOW/observe consent clearing are wired).
  3. Decide retention/decay rules for L0–L6 and whether re-derived summaries should be recomputed eagerly or lazily after deletion; recomputation must never read tombstoned source IDs.
  4. Define backup/restore generation handling so restoring an older backup cannot lower generations or reintroduce deleted data.
