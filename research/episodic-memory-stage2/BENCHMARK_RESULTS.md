# Stage 2 Benchmark Results

All numbers are **machine evaluation** (no human ratings; see `HUMAN_EVALUATION_PROTOCOL.md`). Auto-generated
tables: [`results/RESULTS_TABLES.md`](results/RESULTS_TABLES.md) and [`results/tables/*.csv`](results/tables/).
Raw result JSONs/logs are committed under `results/`; raw public datasets and model weights are not.

## 1. Frozen configuration used for final evaluation

- `EngineConfig` defaults (see `java/src/dev/engawa/episodic/EngineConfig.java`): RRF fusion (`rrfK=20`,
  BM25/vector weights 1.0), 256-dim hashed embedding, stemming/morphology/synonyms/Japanese normalization enabled,
  reranker enabled, decomposition enabled, session diversity enabled (`maxPerSessionSingle=3`,
  `maxPerSessionMulti=2`, `diversitySessionTarget=8`), grounding enabled (`groundingPool=32`,
  `groundingMinCoverage=0.58`, `groundingMinSoftCoverage=0.30`, `groundingMinCoverageSpontaneous=0.32`,
  `groundingMinCoverageMulti=0.30`, `groundingMinCoverageAssistant=0.26`, `groundingAmbiguityMargin=0.12`,
  `groundingLowConfidence=35`), `hotLimit=768`, `chunkSize=128`, `chunkCacheLimit=48`, cold limits 8/6/10.
- Reranker weights: `results/reranker/stage2_reranker_weights.json` trained only on constructed dev features
  (`results/reranker/dev_features.jsonl`, 333 rows/60 positives/46 queries, L2 logistic regression; fit logloss
  0.464, accuracy@0.5 0.820). Passed with `-Ds2.reranker=<path>` (and `--reranker-weights` in some harnesses).
- Per-benchmark sizing passed explicitly: constructed `hotLimit=96, chunkSize=32`; LoCoMo `hotLimit=192,
  chunkSize=64`; LongMemEval & synthetic use library defaults (`hotLimit=768, chunkSize=128`).

## 2. Target scorecard (machine evaluation)

| Target | Value | Constructed dev (EN/JA) | Constructed held-out test (EN/JA) | Public / scale disclosure |
|---|---|---|---|---|
| Session hit@10 | ≥ 0.97 | 1.000 (evidence-gold record hit implies session hit) | 1.000 | LoCoMo dev .710 / held-out **.626**; LongMemEval oracle **.752**, S cleaned 0.830; B0 S cleaned .960 |
| Evidence hit@10 | ≥ 0.90 | 1.000 / 1.000 | 1.000 / 1.000 | LoCoMo exact .532→**.474** (neighbour .674→.585); LongMemEval oracle .718 (B0 .922), S cleaned 0.788 |
| Insufficient-info abstention recall | ≥ 0.80 | 1.000 / 1.000 | **0.950 / 0.900** | LoCoMo adversarial .408→.563; LME oracle .833, S cleaned 0.600 |
| Over-abstention | ≤ 0.05 | 0.000 / 0.000 | 0.000 / 0.000 | LoCoMo dev **.262** / held-out **.328**; LME oracle **.211**, S cleaned 0.121 |
| Multi-session coverage (all gold sessions@10) | ≥ 0.85 | 1.000 / 1.000 | 1.000 / 1.000 | LoCoMo dev .268 / held-out .229; LME all-answer-sessions oracle .660, S cleaned 0.760 |
| Search p95 | ≤ 50 ms | 20.6–25.7 ms (JVM cold-ish per run) | 20.1–24.4 ms | LoCoMo dev 20.2 / held-out 24.4 ms; LME oracle 14.9 ms, S cleaned 37.78 ms; **synthetic 100k 252 ms default / 81 ms capacity profile (miss)** |
| Deleted memories reappear | 0 | 0 (live + reopen) | 0 (live + reopen) | Synthetic 100k 0 (live + reopen); capacity deletion/vacuum 0 |

**Reading the scorecard:** targets are met on the constructed dev suite and (for all except ~50 ms at 100k) on the
constructed held-out test. They are **not** met on public conversational benchmarks (LoCoMo, LongMemEval) or at
100k synthetic scale; those gaps are the main finding of Stage 2 and are quantified below.

## 3. Constructed independent suite (EN + JA, dev + held-out test)

| split/lang | evidence hit@10 | over-abstention | abstention recall | multi all-sessions@10 | deleted (live/reopen) | p95 ms |
|---|---:|---:|---:|---:|---:|---:|
| dev EN | 1.000 | 0.000 | 1.000 | 1.000 | 0/0 | 20.56 |
| dev JA | 1.000 | 0.000 | 1.000 | 1.000 | 0/0 | 25.71 |
| test EN | 1.000 | 0.000 | 0.950 | 1.000 | 0/0 | 20.11 |
| test JA | 1.000 | 0.000 | 0.900 | 1.000 | 0/0 | 24.35 |

- 43 queries/lang (23 answerable, 20 unanswerable), 6 deleted-memory checks, 96 background filler events plus
  paraphrases/updates/corrections/ambiguity/multi-work/multi-session/numeric/negation/time/prediction/deletion
  scenarios; EN/JA use disjoint vocabularies and seeds.
- `Stage1TestSuite`: 24/24 pass (includes SQLite reopen, deletion, slot correction, privacy cascades, latency smoke
  p95 19–23 ms after 8 warmup queries).
- Test misses (2 JA, 1 EN): absent hiragana entity nouns (`うさぎ`, `なす`) and EN `eggplant` below coverage
  threshold; see `FAILURE_ANALYSIS.md` §2. Pre-fix JA test abstention recall was .85; the hiragana-only fallback
  fix (no threshold/weight changes) raised it to .90.

### 3.1 Constructed dev ablations (excerpt; full in RESULTS_TABLES §2)

| variant | EN evidence / abstain recall / multi | JA evidence / abstain recall / multi | note |
|---|---|---|---|
| full (frozen) | 1.000 / 1.000 / 1.000 | 1.000 / 1.000 / 1.000 | |
| no_synonyms | **0.826** / 0.950 / 1.000 | 0.957 / 1.000 / 1.000 | synonyms critical for EN paraphrases |
| no_morphology | 1.000 / 1.000 / 1.000 | **0.609** / 0.850 / **0.60** | JP morphology critical |
| no_decomposition | 0.913 / 1.000 / 0.60 | 0.913 / 1.000 / 0.60 | multi-aspect/comparison hurt |
| grounding_relaxed (.45) | 1.000 / 0.950 / 1.000 | 1.000 / 0.950 / 1.000 | lower threshold costs abstention recall |
| no_grounding (retrieval + legacy gate) | 1.000 / 0.150 / 1.000 | 1.000 / 0.400 / 1.000 | no abstention |
| no_grounding_no_gate | 1.000 / 0.000 / 1.000 | 1.000 / 0.050 / 1.000 | answers everything |
| legacy_all_off (Stage 1-like) | 0.913 / 0.450 / 0.80 | 0.913 / 0.500 / 0.80 | below Stage 2 full on all targets |
| no_stemming | 1.000 / 1.000 / 0.80 | 1.000 / 1.000 / 1.000 | small dev effect (LoCoMo −.10 evidence) |
| no_reranker / rrf_no_rerank | 1.000 / 1.000 / 1.000 | 1.000 / 1.000 / 0.80 | dev saturated; LoCoMo shows −.09 evidence |

## 4. LoCoMo (public, CC-BY-NC-4.0; dev conv-26/30, held-out 8 conversations run once)

| slice | n | answerable | adversarial | exact evidence hit@10 | neighbour hit@10 (±2 turns, diag.) | session hit@10 | multi all-sessions@10 | over-abstention | adversarial abstention recall | p50/p95 ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| dev (conv-26,30) | 304 | 233 | 71 | .532 | .674 | .710 | .268 | .262 | .408 | 9.7 / 20.2 |
| held-out (8 convs) | 1682 | 1307 | 375 | .474 | .585 | .626 | .229 | .328 | .563 | 11.1 / 24.4 |

- Captions (`blip_caption`) from LoCoMo were appended as `[shared image caption: …]` per turn; without captions
  earlier probes were weaker (dev evidence .506/session .688 before other fixes; final table uses captions).
- Exact evidence hit@10 is harsh on LoCoMo because many gold `dia_id`s are caption/adjacent turns; neighbour hit@10
  (any top-10 hit within ±2 turns in the same session) is reported only as a diagnostic (dev .674, held-out .585).
- Dev→held-out gap is real: exact evidence −.059, session −.084, over-abstention +.066 (worse), adversarial recall
  +.154 (better). Held-out multi-hop/temporal/single-hop/open-domain all remain below 0.65 session hit
  (open-domain inference worst: .370 session, over-abstention .578).
- Ablations on dev (frozen weights): `no_grounding_no_gate` exact .687 / session .935 / adv recall .000;
  `grounding_relaxed` .562 / .749 / adv .296; `no_reranker` & `rrf_no_rerank` .438 / .680; `bm25_only` .489 / .684;
  `vector_only` .300 / .528; `convex` .498 / .693; `no_synonyms` .519 / .697; `no_stemming` .433 / .654;
  `no_session_diversity` .528 / .710 (neutral after redesign). Full table: RESULTS_TABLES §3.2.
- Optional external embeddings (potion-multilingual-128M, CPU, dev-only probe) did not clearly improve over the
  built-in hashed embedding and would add ~512 MB; not adopted (hook remains).

## 5. LongMemEval-cleaned (public, MIT; zero-shot, no tuning)

| split | engine | session hit@10 | all answer sessions@10 | evidence turn hit@10 | KU latest session@10 | KU stale-only | abstention recall (30 unans) | over-abstention (470 ans) | p50/p95 ms |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| oracle | Stage 2 | .752 | .660 | .718 | .795 | .013 | .833 | .211 | 5.3 / 14.9 |
| oracle | B0 flat | .996 | .968 | .922 | 1.000 | .000 | .000 | .004 | 1.6 / 5.4 |
| oracle | Stage 1 (ref) | .938 | .812 | .774 | .962 | .026 | .100 | .060 | 0.3 / 0.7 |
| s_cleaned | Stage 2 | 0.830 | 0.760 | 0.788 | 0.859 | 0.013 | 0.600 | 0.121 | 15.07 / 37.78 |
| s_cleaned | B0 flat | .960 | .828 | .842 | .987 | .013 | .000 | .004 | 35.4 / 46.0 |
| s_cleaned | Stage 1 (ref) | .928 | .776 | .774 | .962 | .026 | .000 | .009 | 2.2 / 4.4 |

- Stage 2's grounding achieves ~.83 abstention recall on oracle (vs 0 for B0, .10 for Stage 1) but at a large
  retrieval/over-abstention cost; B0 remains the retrieval quality leader on this public benchmark. On S cleaned,
  Stage 2's p95 latency increases vs oracle due to larger per-question haystacks (~100s of sessions) and cold
  chunk rehydration.
- Per-question-type breakdown is in `results/public/longmemeval_oracle.json` (`by_question_type`) and the S-cleaned
  JSON; knowledge-update retrieval remains strong (oracle latest session .795) while temporal/multi-session types
  suffer most from strict focus coverage.

## 6. Capacity (100k synthetic records, seed 42)

| mode | DB size | posting rows / chunk pairs | lookup p95 (SQL, index only) | note |
|---|---:|---:|---:|---|
| legacy_stage1 (row postings + reverse index) | **116.89 MB** | 4,417,691 | 55.15 ms | exceeds 100 MB target; Stage 1 schema |
| delta_memory (per-token delta-varint) | 22.79 MB | 303,902 tokens | 58.59 ms | smallest memory postings, slow scan/lookup |
| FTS5 reference | 84.14 MB | — | 1.10 ms | availability on Android varies; not used by engine |
| chunk32 (production store) | 32.80 MB | 1,485,077 | 1.76 ms | 3,143 chunks |
| chunk64 (production store) | **25.59 MB** | 1,141,242 | 0.47 ms | 1,583 chunks |
| chunk128 (production store, default) | 24.29 MB | 948,519 | 0.33 ms | 803 chunks |

- All production compact modes are far below 100 MB (24.3–32.8 MB vs 116.9 MB legacy, ~3.6–4.8× smaller).
- Deletion reclamation: 6,000 docs 3.50 MB → after delete+checkpoint 3.50 MB → after VACUUM **1.99 MB**
  (1.52 MB reclaimed); deleted marker bytes in DB file 0; reappearance after reopen 0.
- FTS5 is fast/small-ish but not chosen because availability on Android framework SQLite varies and it duplicates
  token storage.

## 7. Synthetic benchmark at 100k events / 730 days (seed 42, SQLite)

| profile | important recall@10 | counter | same-name cross-scope | scope-trap abstain | order-pair | update top1 | stale | abstain | false memory | deleted | DB MB (close) | heap MB | p50 / p95 ms | reopen p95 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Stage 1 full (reference, seed 42) | 1.000 | — | — | — | — | — | 0.000 | — | 0.000 | 0 | 155.8 | 119.5 | — / 10.7 | — |
| Stage 2 frozen defaults | 1.000 | 1.000 | 0.000 | 0.833 | 1.000 | 1.000 | 0.000 | 1.000 | 0.000 | 0 | 40.9 | 214.4 | 79.3 / **252.2** | 248.6 |
| Stage 2 capacity profile chunk64 (override) | 1.000 | 1.000 | 0.000 | 0.833 | 1.000 | 1.000 | 0.000 | 1.000 | 0.000 | 0 | 42.9 | 183.1 | 56.2 / **81.0** | 74.5 |
| Stage 2 chunk32 profile (override, rejected) | 0.995 | 1.000 | 0.000 | 0.833 | 0.800 | 1.000 | 0.000 | 1.000 | 0.000 | 0 | 44.1 | 220.1 | 75.6 / 124.6 | 92.4 |

- Quality (important recall, false memory 0, stale 0, deleted 0, counter/order/update) is preserved by compact
  storage; DB shrinks ~3.8× vs Stage 1 (155.8 → 40.9 MB at engine close; 24–26 MB in standalone capacity build).
- **Latency regression**: frozen defaults p95 252 ms at 100k due to cold-chunk rehydration building profiles for up
  to 1280 records/query. The chunk64 capacity profile cuts it to 81 ms (still >50 ms target); chunk32 worsens tail
  variance and loses 1/191 important items. The remaining gap is documented, not claimed as met.

## 8. Stage 7 v4 hold-schema comparison (constructed, 212 items)

| method | answerable n | answered rate | evidence hit | answer correct | reject n | abstain recall | macro abstain recall |
|---|---:|---:|---:|---:|---:|---:|---:|
| Stage 2 | 88 | 1.000 | 1.000 | 1.000 | 124 | 1.000 | 1.000 |
| Stage 7 v4 (`3c7b1140…`) | 88 | .977 | .977 | .977 | 124 | .992 | .994 |

- Stage 7 v4 misses: `disambiguation` .875, `evidence_hidden` .938, test-split answerable 1 miss; dev split ties 1.0.
- Caveat: constructed schema-adherent suite saturates Stage 2; public-data gaps (§4–5) are the realistic view.

## 9. What this means

- **Works**: grounding/abstention machinery on controlled schema/memory questions; compact storage; deletion
  privacy/vacuum; multilingual (EN+JA) retrieval features (synonyms, JP morphology, decomposition) on constructed
  dev/test; zero-shot knowledge-update recency on LongMemEval oracle.
- **Does not yet work**: matching B0 retrieval on real conversations; limiting over-abstention on dense real
  sessions; multi-session coverage on LoCoMo; coreference/adversarial subject swaps; 50 ms p95 at 100k scale.
- Adoption recommendation and priorities: `FINAL_REPORT.md` §Recommendations.
