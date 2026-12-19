# Stage 2 Android Integration Spec (Android 14+)

Status: **research handoff — not integrated into the Android app** in this branch. This document specifies how to port
the independent Java library in `research/episodic-memory-stage2/java/src/dev/engawa/episodic/` to the Android
companion app without changing the app in this branch.

## 1. What ships to Android

| Asset | Required? | Notes |
|---|---|---|
| `dev.engawa.episodic.*` core classes (all `java/src` except `JdbcSqliteStore`) | Yes | Pure Java/JDK; no third-party runtime deps. Uses `java.util`, `java.util.regex`, `java.time`, `java.nio`, `javax.crypto` (hashing in `Tokens`/`MemoryRecord`), `java.util.zip` (`GzipCodec`). Verify desugaring/API level for `java.time` (minSdk 26+ or coreLibraryDesugaring). |
| `JdbcSqliteStore` | **No** (desktop benchmark only) | Uses `java.sql` + sqlite-jdbc. Replace with an Android `MemoryStore` adapter (§4). |
| Frozen reranker weights `results/reranker/stage2_reranker_weights.json` | Recommended | Tiny JSON asset (~1 KB). Put under `assets/stage2_reranker_weights.json`, copy/pass path or add a loader. Defaults inside `LightweightReranker` are a fallback. |
| `DenseEmbeddingProvider` implementation | Optional | Not required: the pure-Java 256-dim hashed embedding in `Stage2Text` is the default. If adding an on-device static embedding model later, implement `DenseEmbeddingProvider` and pass it to the 3-arg `EpisodicMemoryEngine` constructor. Do **not** ship the potion reference model from this study unless its license/upstream terms are re-verified. |
| `JdbcSqliteStore`-only legacy row-posting methods | No | Stage 2 recall path uses `putChunkPostingsBatch/flushPostings/coldTokenStats/searchColdChunks` and chunk vector APIs. Legacy methods may return empty/no-op. |

## 2. Public API surface used by Android

```java
MemoryStore store = new AndroidSqliteStore(context, "episodic-stage2.db"); // implements MemoryStore
EngineConfig cfg = new EngineConfig();                                    // Stage 2 frozen defaults
// optional: cfg.rerankerWeightsFile = <copied asset path>;
EpisodicMemoryEngine engine = new EpisodicMemoryEngine(store, cfg);       // optional 3rd arg: DenseEmbeddingProvider

engine.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, text, provenance)
        .work(work).person(person, personId).importance(...).confidence(...)
        .at(eventAt, createdAt).allowMerge(false).sourceRef(sessionRef), now);
RecallResult r = engine.recall(RecallQuery.of(userQuery, now).limit(10));
if (r.abstained) { /* show abstain / ask clarifying question; never fabricate */ }
else { /* pass r.hits + r.groundingReason to prompt renderer; r.abstained is authoritative */ }
engine.flush(); engine.vacuum(); // maintenance / privacy deletion reclamation
```

Important semantics:
- `RecallResult.abstained` means **insufficient/ungrounded evidence**; `abstainReason` starts with `grounding:` for
  grounding failures. Callers must not treat hits as answerable when `abstained == true` (hits may still be present
  for UI "related memories" depending on path, but Stage 2 abstain paths return no hits).
- `RememberRequest.allowMerge(false)` is used by dataset harnesses to keep one memory per turn; the app may keep
  default merging for near-duplicate utterances.
- Subject binding uses `sourceRef` session keys (`sessionId|turnId|speaker`) and `person`; keep stable
  `sourceRef`/`personId` when importing conversation turns.

## 3. Frozen Stage 2 defaults (`EngineConfig`, library)

`hotLimit=768`, `chunkSize=128`, `chunkCacheLimit=48`, `coldLexChunkLimit=8`, `coldVectorChunkLimit=6`,
`coldMaxChunks=10`, `coldQueryTokenLimit=8`, `fusionMode="rrf"`, `rrfK=20`, `vectorWeight=0.42`,
`enableVectorSearch/Stemming/Morphology/Synonyms/QuestionDecomposition/SessionDiversity/Grounding=true`,
`maxPerSessionSingle=3`, `maxPerSessionMulti=2`, `diversitySessionTarget=8`, `groundingPool=32`,
`groundingMinCoverage=0.58`, `groundingMinCoverageMulti=0.30`, `groundingMinCoverageAssistant=0.26`,
`groundingMinCoverageSpontaneous=0.32`, `groundingMinSoftCoverage=0.30`, `groundingAmbiguityMargin=0.12`,
`groundingLowConfidence=35`. See `EngineConfig.java` for the full list and `results/independent/` for frozen-config
evaluation.

**Capacity/latency profile (recommended for large on-device archives, measured as an override in Stage 2, not the
frozen default):**

```
hotLimit=256, chunkSize=32, chunkCacheLimit=256,
coldLexChunkLimit=3, coldVectorChunkLimit=1, coldMaxChunks=3, coldQueryTokenLimit=6
```

Rationale: at 100k synthetic records, default cold retrieval rehydrates up to 10 chunks × 128 records per query
(≈1280 profiles) causing desktop p95 ≈ 252 ms; smaller chunks/caps and a larger chunk-cache cut rehydration cost
substantially. See `results/RESULTS_TABLES.md` for the measured default/tuned 100k numbers and quality checks.
Validate this profile on the target device; tune `hotLimit` for available RAM.

## 4. Android `MemoryStore` adapter (`AndroidSqliteStore`)

Implement `dev.engawa.episodic.MemoryStore` over `android.database.sqlite.SQLiteDatabase` (no `java.sql` on Android).
The schema is in `SqliteSchema.DDL` (SQLite DDL is portable to Android framework SQLite; `WITHOUT ROWID`, WAL and
`PRAGMA` support depend on the device SQLite version — Android 14 uses SQLite ≥ 3.39, check target range).

### 4.1 Schema (same tables as desktop)

- `hot_memories` — hot tier rows (full `MemoryRecord` fields, unique `hash`/`mergeKey` columns optional).
- `cold_meta` — one row per cold memory: id, layer, provenance, work, person, person_id, slot_key, importance,
  confidence, event_at, created_at, valid_to, status, chunk_id, outcome, pinned. **No secondary indexes** (removed in
  Stage 2 to save space); PK lookups are by id.
- `cold_chunks` — `chunk_id` PK, `body` gzip blob of serialized records (see `GzipCodec`), `raw_bytes`, `count`,
  `vec` binary int8 centroid (see `JdbcSqliteStore.encodeVector/decodeVector` logic; replicate byte layout).
- `cold_postings` — `token TEXT PRIMARY KEY, df, cf, payload BLOB` `WITHOUT ROWID`; payload is
  `PostingCodec.encodeChunkPostings(chunkIds, weights)` (delta-varint chunk ids + 1-byte quantized weights).
- `tombstones`, `links`, `slots`, `mentions`, `meta` — same semantics as desktop.

Transactions: the engine calls `store.begin()/commit()/rollback()` for batch writes and internal operations
(`beginBatch()`/`endBatch()` wrap many remembers). Use `SQLiteDatabase.beginTransaction()` /
`setTransactionSuccessful()` / `endTransaction()` and make nested calls safe (engine tracks owner via
`beginTx`). Keep a single writer; `EpisodicMemoryEngine` public methods are `synchronized`, so a single engine
instance serializes recall/remember. Do DB work off the main thread.

### 4.2 Chunk posting update semantics

When the engine demotes/deletes/corrects a memory in a cold chunk it calls `putChunkPostingsBatch(Map<chunkId,
ChunkTokenUpdate>)` with **signed per-token weight deltas** for that chunk, then `flushPostings()`. The adapter must:
1. Merge deltas per token (accumulate pending weights, drop near-zero entries).
2. For each affected token, read existing `(df, cf, payload)`, decode `PostingCodec.decodeChunkPostings`, apply the
   per-chunk weight delta, remove chunks whose weight is near zero, recompute `df` (chunks count), `cf` (pair count),
   re-encode, and upsert. `cf`/payload use the same quantization as `PostingCodec` (quantization step is defined in
   `PostingCodec`/`JdbcSqliteStore`; copy constants exactly to keep capacity measurements valid).
3. Run the flush inside a transaction; WAL + `PRAGMA synchronous=NORMAL` is reasonable on device (desktop benchmark
   uses WAL; Android `enableWriteAheadLogging()`).

### 4.3 Query methods

- `coldTokenStats(tokens)` → `SELECT token, df, cf FROM cold_postings WHERE token IN (...)`.
- `searchColdChunks(tokens, queryWeights, limit)` → load payloads for tokens, call
  `PostingCodec.accumulate(payload, qw, scores)`, return top `limit` `ColdChunkHit(chunkId, score)`.
- `allChunkVectors()` / `putChunkVector` / `getChunkVector` — load/prepare chunk centroid vectors at engine open
  (`loadState()` calls `store.allChunkVectors()`); int8 encoding keeps 256 dims ≈ 300 bytes per chunk.
- `readChunk/writeChunk/deleteChunk` — gzip encode/decode of `Collection<MemoryRecord>` via `GzipCodec` (must be byte
  compatible with desktop if DB files are ever moved; not required on device if generated locally).
- `checkpoint()` → `PRAGMA wal_checkpoint(TRUNCATE)` (best effort); `vacuum()` → `VACUUM` **outside** a transaction;
  `eraseAll()` → drop/delete rows from all tables, reset meta; `storageBytes()` → page_count × page_size + WAL size.

### 4.4 Deletion and privacy

- `delete(id, now)` writes tombstones, removes hot row, rewrites/deletes affected cold chunk, updates chunk postings
  and removes chunk vector if chunk disappears. Deleted memories must never be returned (Stage 1/2 tests assert 0
  reappearances live and after reopen; capacity benchmark asserts marker bytes absent from DB file after `vacuum()`).
- `vacuum()` is required to reclaim disk space after large deletions; schedule it when idle/charging. Without
  VACUUM the DB pages remain allocated (expected SQLite behavior).

## 5. Optional reranker asset

Copy `results/reranker/stage2_reranker_weights.json` to app assets; at startup copy to `context.getFilesDir()` (or
parse into a small `LightweightReranker` loader) and set `cfg.rerankerWeightsFile` to the absolute path. The
`LightweightReranker` constructor reads `{ "bias": …, "weights": { feature: … } }`. If the file is absent, default
weights in code are used. Weights were trained only on the constructed dev split; re-training on-device data is out
of scope for Stage 2 and would require a new frozen evaluation.

## 6. Threading, lifecycle and memory

- Use one `EpisodicMemoryEngine` per store (synchronized methods). Close engine on app shutdown; call `flush()`
  after batch writes.
- Cold chunks are held in an LRU (`chunkCacheLimit`); profiles for cached chunks are kept in memory. At 100k
  records default cache 48 chunks×128 records ≈ 6k profiles; capacity profile 256×32 ≈ 8k profiles. Desktop
  synthetic 100k: default heap ≈ 214 MB / RSS ≈ 878 MB (JVM `-Xmx2000m`), tuned chunk64 profile heap ≈ 183 MB; Android
  ART memory will differ — measure with Android Studio Memory Profiler. Keep `hotLimit` modest (256–768).
- `open()` loads hot rows, counters, slots, tombstones and chunk vectors (`loadState()`); keep startup under control
  on large archives (consider lazy loading vectors if startup is slow on device; not implemented).

## 7. Migration from Stage 1 schema

Stage 2 uses a **new compact cold schema** (`cold_chunks` gains `vec`; `cold_postings` replaces Stage 1 row
`postings`/dictionary). No automatic Stage 1→Stage 2 database migration is implemented in this research branch.
Options for app integration:
1. Re-ingest memories from the app's durable transcript/source into a new Stage 2 DB (simplest, recommended).
2. Write one-off migration: read Stage 1 hot rows → `remember`; decode Stage 1 archive chunks → rebuild cold chunks
   and postings via the engine demotion path; verify counts and `delete` tombstones.
Do not run both schemas in one DB file unless tables are namespaced.

## 8. Verification checklist before merging into the app

1. Port `Stage1TestSuite` (24 tests) to run on JVM against `InMemoryStore` and `JdbcSqliteStore` (already passes in
   this branch), then run the same contract tests against `AndroidSqliteStore` as instrumented tests (memory and
   on-disk DB, reopen persistence, deletion + vacuum, slot correction, latency smoke).
2. Verify byte-compatible round-trip of `GzipCodec`, `PostingCodec`, and int8 vector encoding against fixture
   blobs generated by `JdbcSqliteStore` (golden blobs can be generated by a small JVM test; not committed).
3. Run the app-level evaluation with the frozen config and weights (constructed suite if prompts/data can be
   packaged in test assets, or at least the Stage 1 test suite + a device latency measurement).
4. Profile 100k-record archive on device: DB size (target ≤ 100 MB; desktop compact store ≈ 25–33 MB at 100k),
   recall p50/p95 (target ≤ 50 ms; desktop `LongMemEval`/LoCoMo/dev runs p95 15–27 ms; synthetic 100k default
   profile misses the target — use capacity profile and re-measure), cold-start load time, memory (RSS/heap).
5. Confirm no raw public/private data or third-party model weights are packaged in the APK.

## 9. Known gaps / unverified on Android

- No Android device/emulator run was performed in Stage 2 (desktop JVM + sqlite-jdbc only); all Android latency/RAM
  numbers must be treated as projections until measured.
- SQLite FTS5 availability varies across Android OS/vendor builds; Stage 2 engine does not depend on FTS5 (it was
  only a capacity reference). Do not rely on FTS5 in the adapter.
- `java.time` usage requires API 26+ or core library desugaring; `Character.UnicodeScript` is available on Android
  (API 19+).
- Cold-path latency at 100k has a known gap under the frozen default config (§3); capacity profile improves it on
  desktop, but on-device tuning is required.
