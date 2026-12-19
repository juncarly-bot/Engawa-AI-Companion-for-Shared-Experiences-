# Stage 2 Progress Log

- 2026-12-19: Stage 2 started from `research/episodic-memory-relationship` `49727d0` in a separate worktree/branch
  `research/episodic-memory-stage2`. Only `research/episodic-memory-stage2/` is touched.
- Stage 2 Java library implemented: `Stage2Text`, `PorterStemmer`, `SynonymLexicon`, `QueryAnalysis`,
  `GroundingVerifier`, `LightweightReranker`, `PostingCodec`, compact `SqliteSchema`/`JdbcSqliteStore`/`InMemoryStore`,
  `DenseEmbeddingProvider`, updated `EpisodicMemoryEngine`/`EngineConfig`/`RecallHit`/`RecallResult`.
- Evaluation harnesses implemented: `IndependentSuiteGenerator` + `IndependentSuiteBenchmark` (EN/JA dev/test,
  16 variants), `LoCoMoBenchmark` (+captions, neighbour diagnostic, dev/held-out split), `SchemaHoldBenchmark` +
  `compare_stage7_hold.py` (pinned Stage 7 v4), `CapacityBenchmark`, `PublicBenchmark` (LongMemEval),
  `SyntheticBenchmark` (Stage 1 generator).
- Scripts: `prepare_locomo.py`, `prepare_longmemeval.py`, `prepare_public_books.py`, `encode_external_vectors.py`
  (optional potion probe), `build_hold_schema_suite.py`, `compare_stage7_hold.py`, `train_reranker.py`,
  `summarize_results.py`, `update_checksums.py`.
- Stage 1 regression tests: 24/24 pass after adding 8 warmup queries to latency smoke (JIT/chunk cache fairness);
  p95 ~19–23 ms (1.5k rows).
- Constructed dev: tuned to 100% evidence / 0 over-abstention / 100% abstention recall / 100% multi-session in EN+JA;
  ablations run (synonyms, JP morphology, decomposition, grounding threshold, legacy_all_off show expected effects).
- Reranker: 333 dev rows / 60 positives / 46 queries, L2 logistic regression; frozen JSON in
  `results/reranker/stage2_reranker_weights.json`; dev stays 100% with weights; LoCoMo dev evidence .5279→.5322.
- Session diversity fix: single-fact queries now use pure global top-K; multi/count/alternative use round-robin.
  LoCoMo dev evidence .5107→.5279, session .6797→.7143, multi .1951→.2683; constructed dev stays 100%.
- Japanese hiragana fallback fix: hiragana-only focus fallback added only when no stronger focus term exists.
  Fixed vacuous grounding (`うさぎの名前は？`); preserved Stage 1 preference tests. Constructed test JA abstention
  recall .85→.90 (pre-fix run acknowledged).
- Constructed held-out test (frozen weights): EN 1.000 evidence / 0.000 over-abst / 0.950 abstention recall /
  1.000 multi; JA 1.000 / 0.000 / 0.900 / 1.000; deleted 0; p95 20–24 ms.
- LoCoMo dev (conv-26/30) full + ablations with frozen weights recorded; held-out 8 conversations run once:
  exact evidence .474, neighbour .585, session .626, multi .229, over-abst .328, adversarial recall .563,
  p95 24.4 ms. Dev→held-out gaps documented.
- LongMemEval oracle final: session .752, evidence .718, abstention recall .833, over-abst .211, p95 14.9 ms.
  LongMemEval S cleaned final: session 0.830, evidence 0.788, abstention recall 0.600,
  over-abst 0.121, p95 37.78 ms (zero-shot, no tuning).
- Stage 7 v4 hold-schema comparison (final engine/weights): Stage 2 1.000/1.000 vs Stage 7 v4 .9773/.9919.
- CapacityBenchmark 100k: legacy 116.89 MB → production chunk store 24.29–32.80 MB (chunk64 25.59 MB); delta 22.79 MB;
  FTS5 84.14 MB; deletion reclamation 3.50→1.99 MB after VACUUM, marker bytes 0, reappear 0.
- SyntheticBenchmark 100k seed 42: frozen defaults quality 1.0/0/0/0 but p95 252 ms (known gap); chunk64 capacity
  profile p95 81 ms, quality 1.0; chunk32 profile worse (124.6 ms, important 190/191) rejected.
- Docs written: README, RESEARCH_PLAN, BENCHMARK_RESULTS, FAILURE_ANALYSIS, FINAL_REPORT, ANDROID_INTEGRATION_SPEC,
  REPRODUCE, LICENSE_AUDIT, DATA_LEAKAGE_AUDIT, HUMAN_EVALUATION_PROTOCOL, data/DATA_MANIFEST.
- Remaining at time of writing: finalize S-cleaned numbers in docs; regenerate tables, checksums; staged commits; push.
