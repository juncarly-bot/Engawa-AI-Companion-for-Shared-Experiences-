# Stage 2 Research Plan — Episodic Memory Retrieval, Grounding & Capacity

## 1. Starting point and Stage 1 failures to address

Stage 1 (`research/episodic-memory-relationship`, branch `research/episodic-memory-relationship`, base commit `49727d0`)
delivered an independent Java episodic-memory library, 24 unit/integration tests and synthetic/public benchmarks.
Its own reports recorded four weaknesses that Stage 2 must attack:

1. **Real-conversation retrieval below the flat baseline (B0).** On LongMemEval-cleaned S, Stage 1 reached
   `session_hit@10 = 0.928` / `evidence_turn_hit@10 = 0.774` while the simple flat archive B0 reached `0.960` / `0.842`.
   On LongMemEval-oracle Stage 1 was also below B0 (`0.938` / `0.774` vs `0.996` / `0.922`).
2. **No reliable abstention on insufficient information.** Stage 1 abstained on `0%` of LongMemEval unanswerable
   questions; it returned something whenever retrieval relevance was non-zero.
3. **Weak multi-session coverage.** Aggregation/count/comparison questions need evidence spread across sessions;
   Stage 1 had no session-diversity allocation or decomposition into aspects.
4. **Storage growth.** Stage 1's row-level postings + reverse index produced a ~155.8 MB SQLite file at 100k synthetic
   records (seed 42, 730 days), with ~4.4 M posting rows, exceeding the 100 MB target for on-device memory.

Stage 2 starts from commit `49727d0` on a new branch `research/episodic-memory-stage2` in an independent worktree.
All new work lives in `research/episodic-memory-stage2/`; Android production code, `main`, existing research and
Stage 1 files are not modified.

## 2. Hard constraints (unchanged from Stage 1)

- No paid APIs; no Colab/cloud GPU; no Astra sealed data; no PC Companion Bridge; no on-device general LLM.
- Raw public datasets, model weights and any personal data are **not committed** (only hashes/manifests/results).
- Java library remains dependency-free for the core (`JdbcSqliteStore` is desktop-evaluation only; Android uses
  `SQLiteDatabase`).
- All tuning uses only **dev/tune splits**; final/hold-out splits are evaluated once after settings are frozen.
  Machine evaluation is kept separate from human evaluation (no human evaluation was run in this stage).

## 3. Research questions

| ID | Question | Where measured |
|---|---|---|
| RQ1 | Which semantic-search components (stemming, Japanese normalization, morphology, synonyms, hashed embedding, fusion, reranker, decomposition, session diversity) contribute what on real/constructed retrieval? | constructed dev ablations, LoCoMo dev ablations |
| RQ2 | Can a separate grounding/answerability verifier achieve high insufficient-info abstention with low over-abstention, and how does it compare with Stage 7 v4? | constructed dev/test, LoCoMo adversarial, LongMemEval abstention set, Stage 7 hold schema suite |
| RQ3 | Can the cold index be compressed below 100 MB at 100k records without losing recall, and what is the latency cost of chunk-level rehydration? | `CapacityBenchmark` 100k + `SyntheticBenchmark` 100k |
| RQ4 | Do improvements generalize to independent public data (LoCoMo, LongMemEval) and held-out constructed test splits? | dev vs final/held-out tables and gap analysis |

## 4. System design (Stage 2 additions)

All classes are under `java/src/dev/engawa/episodic/`, package `dev.engawa.episodic`.

### 4.1 Semantic search / text pipeline

- `Stage2Text`: single-pass normalization; NFKC/case folding for Latin; Japanese orthographic normalization
  (katakana→hiragana loose channel `jn:`, ゔ→う, づ→ず, ぢ→じ, を→お, long-vowel removal); light Japanese
  morphology (`m:` kanji 2-char chunks and katakana runs); atomic calendar tokens (English month/weekday and
  Japanese weekday tokens) and date tokens in doc profiles; synonym/concept expansion; Porter stemming (`st:`);
  deterministic 256-dim hashed subword/concept embedding (`Stage2Text.embed`).
- `PorterStemmer`: classic Porter stemmer, pure Java.
- `SynonymLexicon`: three separate lexicons — retrieval concepts (`syn:`), safe paraphrase groups (`safe:`),
  and critical sibling groups that must not be merged (e.g., likes/dislikes, before/after, numbers, names).
- `QueryAnalysis`: intent (FACT/COUNT/TIME/DURATION/TEMPORAL_ORDER/YES_NO/PREFERENCE/ASSISTANT_CONTENT/…),
  answer type, subject/work/proper-name binding, number/counter/date/negation cues, frame-word filtering,
  Japanese question masking, decomposition into alternatives/aspects, and hard-anchor marking. A Japanese
  hiragana-bigram fallback channel is activated only when no stronger focus term exists, so purely hiragana
  content queries (e.g. `うさぎの名前は？`) no longer pass grounding vacuously.
- `DenseEmbeddingProvider`: optional hook for an external static embedding model; default is the pure-Java
  hashed embedding. A static multilingual model (`minishlab/potion-multilingual-128M`, MIT) was probed on CPU as
  an optional reference only (not committed, not required; it did not beat the built-in embedding clearly on LoCoMo dev).

### 4.2 Retrieval, fusion, reranking, decomposition, diversity

- Hot tier: in-memory BM25 + salient index (`hotLimit` configurable; benchmarks use 96–192, library default 768).
- Cold tier: compressed chunk postings (`cold_postings`, delta-varint chunk ids + quantized weights) and int8
  chunk centroid vectors (`cold_chunks.vec`); top lexical/vector chunks are rehydrated and merged into one pool.
- Fusion modes: `bm25`, `vector`, `convex`, `rrf` (default RRF k=20; BM25/vector weights 1.0).
- `LightweightReranker`: linear logistic model over 12 features (`hybrid, bm25, vector, coverage, salient,
  strength, recency, scope, phrase, aspect, answer_type, slot_state`). Weights are trained **only** on the
  constructed dev split by `scripts/train_reranker.py` (L2 logistic regression, 333 rows / 60 positives / 46
  queries) and frozen in `results/reranker/stage2_reranker_weights.json`; fallback defaults remain in the class.
- Decomposition & session diversity: comparison/count/multi-work questions are split into aspects/alternatives;
  `selectDiverse` uses round-robin session distribution only for multi-session/count/alternative questions
  (single-fact queries keep pure global top-K), with caps `maxPerSessionSingle=3`, `maxPerSessionMulti=2`,
  `diversitySessionTarget=8`.

### 4.3 Grounding and abstention

`GroundingVerifier` is a separate stage after relevance ranking. It receives the top `groundingPool=32` candidates
and decides grounded vs abstain. It checks, in order: speculation demand; preference requests (partial memory
allowed); hard anchors (quoted terms, numbers/counters, named people/works/proper names); IDF-weighted focus
coverage against best single record / same-session cluster; requirement thresholds for single-fact vs
multi-session vs assistant-content queries; coherent hard-anchor support in one record or same-session cluster;
ambiguous comparison events; answer-type support (numeric/duration); negation polarity; future/prediction
evidence; person-scope ambiguity; entity-id ambiguity; numeric contradiction; subject binding. Frozen thresholds:
`groundingMinCoverage=0.58`, `groundingMinSoftCoverage=0.30`, `groundingMinCoverageSpontaneous=0.32`,
`groundingMinCoverageMulti=0.30`, `groundingMinCoverageAssistant=0.26`, `groundingAmbiguityMargin=0.12`,
`groundingLowConfidence=35`.

### 4.4 Compact storage / capacity

- `SqliteSchema`: removes Stage 1 row `postings`/`token dictionary`/reverse index and `cold_meta` secondary
  indexes; adds `cold_postings(token PK, df, cf, payload BLOB)`, `cold_chunks(chunk_id, body gzip, raw_bytes,
  count, vec int8)`; `cold_meta` keeps only metadata needed for filtering.
- `PostingCodec`: chunk-id delta varints + 1-byte quantized weights; binary search / accumulate helpers.
- `JdbcSqliteStore`: production compact-store implementation used by the desktop benchmarks; `InMemoryStore`
  mirrors the same APIs for tests.
- Deletion: tombstone + chunk rewrite/posting deltas; `vacuum()` reclaims space; deleted markers are checked in
  DB bytes and after reopen.

## 5. Evaluation design and split hygiene

### 5.1 Constructed independent suite (`IndependentSuiteGenerator`, `IndependentSuiteBenchmark`)

- English and Japanese versions; `dev` and `test` splits use distinct vocabularies and seeds (EN dev seed 7101,
  EN test 9203, JA dev 7102, JA test 9204); each has 43 queries (23 answerable, 20 unanswerable/adversarial)
  plus 6 deleted check queries and 96+ background filler events, paraphrases, preference changes, corrections,
  AI guesses, ambiguous persons/works, multi-work co-viewing, multi-session aggregation, numeric/negation/time,
  predictions/open items, deletions and insufficient-entity/number/time questions.
- Metrics: evidence hit@10, over-abstention on answerable, abstention recall on unanswerable, all-gold-sessions
  coverage for multi-session queries, deleted-memory reappearance (live + after reopen), p50/p95 latency.
  (On this suite evidence hit implies the corresponding gold session is hit; direct session-hit is measured on
  LoCoMo/LongMemEval below.)

### 5.2 LoCoMo (`LoCoMoBenchmark`, `scripts/prepare_locomo.py`)

- Dataset: `snap-research/locomo` (ACL 2024), commit `3eb6f2c5…`, CC BY-NC 4.0; raw SHA-256
  `79fa87e9…98ff4`; 10 conversations, categories 1–4 answerable, category 5 adversarial expected abstenation.
- Prepared JSONL adds shared-image `blip_caption` text as `[shared image caption: …]` (the caption is part of the
  dataset and often contains the evidence described by questions).
- Dev/tune: `conv-26`, `conv-30` (304 QA, 233 answerable, 71 adversarial). Held-out final: the remaining 8
  conversations (`conv-41,42,43,44,47,48,49,50`; 1682 QA), evaluated once with frozen weights/config.
- Metrics: exact-evidence hit@10 (gold `dia_id`), diagnostic neighbour hit@10 (±2 turns in the same session,
  not a target), session hit@10, multi-evidence all-gold-sessions@10, over-abstention, adversarial abstention
  recall, latency. LoCoMo evidence annotations are noisy: gold evidence often points at an image-caption turn
  adjacent to the answer-bearing reply, so exact-turn and neighbour metrics are reported separately.

### 5.3 LongMemEval (`PublicBenchmark`, `scripts/prepare_longmemeval.py`)

- Dataset: `xiaowu0162/longmemeval-cleaned`, revision `98d7416c…`, MIT; `longmemeval_oracle.json` and
  `longmemeval_s_cleaned.json`; raw data stays in a temporary directory.
- Metrics: session hit@1/3/5/10, all-answer-sessions hit@10, evidence turn hit@10, knowledge-update latest
  session hit / stale-only rate, abstention rate on the 30 unanswerable questions, over-abstention on 470
  answerable questions, p50/p95 latency. B0 (`BaselineFlatArchive`) is the flat archive baseline from Stage 1.
- Not tuned on this dataset; used as a public independent evaluation and diagnostic.

### 5.4 Stage 7 v4 rejection comparison (`scripts/build_hold_schema_suite.py`, `scripts/compare_stage7_hold.py`)

- Uses the pinned Stage 7 v4 public submission files (commit `3c7b1140…`; raw SHA-256 recorded in
  `data/DATA_MANIFEST.json`) and a unified schema-adherence hold suite (212 items: 88 answerable, 124
  reject/abstain) constructed by the comparison script. Both Stage 2 and Stage 7 v4 receive the same items;
  the script compares answerable evidence/answer and rejection recall/macro recall.

### 5.5 Capacity and synthetic stress (`CapacityBenchmark`, `SyntheticBenchmark`)

- `CapacityBenchmark --n 100000 --seed 42`: builds the same ~100k synthetic records in legacy Stage 1 row postings,
  delta-varint memory postings, production compact chunk stores (chunk size 32/64/128) and an FTS5 reference;
  measures SQLite file size, table sizes, posting pairs, lookup p95, deletion/vacuum reclamation and deleted
  marker absence in DB bytes / after reopen.
- `SyntheticBenchmark --variant full --seeds 42 --sizes 100000 --store sqlite`: original Stage 1 synthetic
  world (horizons 1–730 days) measuring important recall@10, counter/scope traps, order pairs, update
  current/history, abstention, deletions, false memory, latency, DB bytes, heap/RSS. Run with frozen default
  limits and with an explicitly documented small-chunk capacity profile (override only, not library defaults).

### 5.6 Final targets (machine-eval, frozen config)

| Target | Value | Primary check |
|---|---|---|
| Session hit@10 | ≥ 0.97 | constructed dev/test + public disclosure |
| Evidence hit@10 | ≥ 0.90 | constructed dev/test |
| Insufficient-info abstention recall | ≥ 0.80 | constructed dev/test; LoCoMo adversarial / LongMemEval reported |
| Over-abstention | ≤ 0.05 | constructed dev/test; public reported |
| Multi-session coverage | ≥ 0.85 | constructed dev/test |
| Search p95 | ≤ 50 ms | constructed/LoCoMo/LongMemEval; synthetic 100k reported separately |
| Deleted memories reappear | 0 | constructed + synthetic + capacity reopen checks |

## 6. Tuning protocol

1. Engine functionality was developed and debugged on constructed **dev** and Stage 1 tests.
2. Reranker trained on constructed dev exported features (`results/reranker/dev_features.jsonl`) only.
3. Grounding thresholds and diversity logic were frozen after constructed dev reached 100% on all four primary
   metrics in EN and JA, with LoCoMo dev used to confirm generalization direction (not to overfit thresholds).
4. Constructed **test** was run after freeze; one bug fix (hiragana-only focus fallback, which removed vacuous
   grounding for hiragana-only queries) was applied and both dev and test were re-run; thresholds/weights were
   not re-tuned on test.
5. LoCoMo held-out (8 conversations) was run once with frozen weights/config.
6. LongMemEval oracle/S-cleaned, capacity and synthetic benchmarks were run with frozen config; a synthetic
   capacity profile experiment is reported separately as a deployment recommendation, not as the frozen default.

## 7. Deliverables

Java library + tests + benchmarks + scripts; results JSON/logs/tables under `results/`; documentation as listed
in `README.md`; checksums in `SHA256SUMS.txt`; staged commits and push on branch `research/episodic-memory-stage2`.
