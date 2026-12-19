# Stage 2 Failure Analysis

This document records what failed, what regressed, root-cause hypotheses and what was changed. Numbers are machine
evaluation unless stated otherwise. Full tables: `results/RESULTS_TABLES.md`.

## 1. Stage 1 failures → Stage 2 status

| Stage 1 finding | Stage 2 result | Verdict |
|---|---|---|
| LongMemEval-cleaned S: Stage 1 session hit@10 .928 / evidence .774, below B0 .960 / .842 | Stage 2 frozen config: **session .830 / evidence .788**, still below B0 on retrieval, with over-abstention .121 | **Not fixed on real public data** — Stage 2 evidence now edges Stage 1 (.788 vs .774) but B0 remains much stronger on retrieval; grounding trades recall for abstention recall (.600 vs 0 for both Stage 1/B0) and over-abstains on dense conversational turns |
| No abstention on LongMemEval unanswerable questions (Stage 1 recall 0%) | Oracle abstention recall .833 (Stage 1 .10); S cleaned **.600** (Stage 1/B0 0.000); over-abstention oracle .211 / S cleaned .121 (Stage 1 .060/.009) | Partially fixed: strong abstention recall, but precision on real answerable questions is much worse than Stage 1/B0 |
| Weak multi-session coverage | Constructed dev/test multi-session all-gold-sessions@10 = 1.000; LoCoMo dev .268, held-out .229; LME all-answer-sessions oracle .660 / S cleaned .760; answerable all-sessions .794 | Fixed on constructed suite; still weak on LoCoMo multi-evidence (hard retrieval + grounding gates) |
| 100k SQLite ≈ 155.8 MB (Stage 1 synthetic, seed 42) | Compact store 25.6 MB (chunk64), 24.3 MB (chunk128), 32.8 MB (chunk32); capacity benchmark 100k; synthetic close 40.9 MB | **Fixed** (≤100 MB target, 3–5× smaller than legacy / Stage 1) |
| Search p95 ≤ 50 ms | Constructed 20–26 ms, LoCoMo dev 20 ms / held-out 24 ms, LongMemEval oracle 15 ms / S cleaned 38 ms; **synthetic 100k default p95 ≈ 252 ms** (capacity profile ≈ 81 ms) | Met on small/medium sets; **missed at 100k scale with frozen defaults** (root cause in §5) |

## 2. Constructed independent suite

### 2.1 Dev is saturated; test reveals small real gaps
- Dev (EN/JA, frozen weights): 1.000 evidence hit, 0.000 over-abstention, 1.000 abstention recall, 1.000
  multi-session all-sessions; 24/24 Stage 1 regression tests pass.
- Held-out test (run once after freeze, then re-run after one bug fix): EN evidence 1.000, over-abstention 0.000,
  abstention recall **0.950**; JA evidence 1.000, over-abstention 0.000, abstention recall **0.900**; multi-session
  1.000; deleted reappearance 0 live/reopen; p95 20–25 ms.
- Remaining test failures:
  1. `test_en_insufficient_entity_32`: "How many eggplant plants did I plant in the garden?" — memory says
     tomato/basil plants in the garden; coverage = 0.596 ≥ threshold 0.58 because the unmatched rare noun
     `eggplant` is outweighed by matched garden/plant terms. Same class as dev's earlier "bicycle" false-positive,
     but here the idf weighting over the 32-candidate pool is not sharp enough. Threshold .58 was chosen to keep
     dev abstention recall at 1.0; raising it would also risk answerable over-abstention (dev `grounding_relaxed`
     .45 gives abstention recall .95 on dev, so the margin is narrow).
  2. `test_ja_insufficient_entity_27/32`: "飼っているうさぎの名前は？" and "庭になすを何株植えましたか？" — Japanese
     absent entities are hiragana-only nouns (`うさぎ`, `なす`). Morphology (`m:`) only segments kanji chunks and
     katakana runs; kanji verb `飼` matches the memory about the actual pet (dog あずき) giving coverage 1.0, and
     `庭`+`株植` match the garden memory while `なす` contributes nothing. A hiragana-bigram fallback channel was
     added, but only when **no** stronger focus term exists; otherwise hiragana runs mix verb endings with
     particles (`好みは` → `みは`) and poison coverage on ordinary queries (it broke Stage 1 preference tests).
     Full fix needs a Japanese tokenizer/POS or a noun lexicon, which is out of scope for the pure-Java constraint.
- Pre-fix test observation: first test run had JA abstention recall .85 and 3 JA misses `うさぎ`/`なす`; the fallback
  bug fix raised it to .90 (fixing "うさぎの名前を教えてください" style zero-term queries) without changing
  thresholds or weights. EN was .95 before and after. This is an honest dev→test gap and a known Japanese hiragana
  limitation.

### 2.2 Ablations (dev, EN/JA; full table in RESULTS_TABLES §2)
- **Synonyms** are essential on constructed EN: `no_synonyms` drops EN evidence to .826 / over-abstention .174
  (JA .957 / .043). Paraphrase queries without synonyms fail grounding coverage.
- **Japanese morphology** is essential: `no_morphology` drops JA evidence to .609 / over-abstention .391 /
  multi .60 (EN unchanged 1.000). Japanese content relies on `m:` kanji/katakana chunks.
- **Question decomposition** matters for multi-facet/comparison queries: `no_decomposition` drops both EN/JA
  evidence to .913, over-abstention .087, multi .60.
- **Grounding**: retrieval-only (`no_grounding_no_gate`) gives evidence 1.000 but abstention recall 0.000 (EN) /
  .05 (JA), confirming abstention gains come from grounding rather than retrieval. `legacy_all_off` (Stage 1-like
  components) gives evidence .913, over-abstention .087, abstention recall .45–.50, multi .80 — Stage 2 full
  improves all four.
- **Grounding threshold**: `grounding_relaxed` (.45) keeps evidence 1.0 but lowers abstention recall to .95 on both
  languages (2 misses per language).
- **Stemming / JP normalization / reranker / diversity / vector fusion** are not individually decisive on this
  small saturated dev suite (variants stay at/near 1.0 except bm25_only/vector_only/rrf no-rerank JA multi .80);
  their value shows up on LoCoMo dev (§3.2), where `no_reranker` / `rrf_no_rerank` drop evidence from .532 to .438
  and session hit .710 → .680, and `no_stemming` drops evidence .532 → .433.

## 3. LoCoMo (public, CC-BY-NC-4.0)

### 3.1 Main gaps (dev conv-26/30 vs held-out 8 conversations, frozen weights)

| metric | dev (304 QA) | held-out (1682 QA) | gap |
|---|---:|---:|---|
| exact evidence hit@10 | .532 | .474 | −.059 |
| neighbour hit@10 (±2 turns, diagnostic) | .674 | .585 | −.089 |
| session hit@10 | .710 | .626 | −.084 |
| multi-evidence all-gold-sessions@10 | .268 | .229 | −.039 |
| over-abstention (answerable) | .262 | .328 | +.066 (worse) |
| adversarial abstention recall | .408 | .563 | +.154 (better) |

- **Root cause 1 — evidence annotation noise / adjacency.** LoCoMo evidence IDs often point to an image-caption
  turn or an adjacent turn while the answer-bearing statement is spoken one or two turns away. Example (conv-26):
  Q "When did Melanie paint a sunrise?" gold `D1:12` is Caroline's reply with caption "a photo of a painting of a
  sunset over a lake"; the engine's top-1 is `D1:14` ("Yeah, I painted that lake sunrise last year!"), which
  actually answers the question. Neighbour hit@10 (.674 dev / .585 held-out) is much higher than exact hit.
  This is a dataset annotation property, not something the engine can fix without gaming IDs.
- **Root cause 2 — paraphrase / semantic gap.** Q "How does Melanie prioritize self-care?" gold memory says
  "carving out some me-time each day – running, reading, or playing my violin"; lexical/synonym/hashed-vector
  matching ranks same-session turns mentioning "self-care" (D2:4/D2:3) top, gold D2:5 is adjacent but outside
  exact hit. A static multilingual embedding probe (potion-multilingual-128M, CPU, dev-only) did not clearly
  improve dev (session .697 vs built-in .697–.714 range; evidence ~.51), so it was not adopted; a cross-encoder
  or LLM would be needed for this class, which violates on-device/no-LLM constraints.
- **Root cause 3 — adversarial subject swap.** Category-5 adversarial questions often swap the subject of a
  fact (e.g., asking about Melanie's adoption agency when adoption belongs to Caroline). Speaker-bound grounding
  filters some, but memories spoken by the queried person that talk about the *other* person still pass subject
  binding, so adversarial recall is only .408 dev / .563 held-out. Solving this requires discourse-level
  coreference/first-second-person resolution, not local lexical grounding.
- **Root cause 4 — grounding threshold precision/recall tension.** Retrieval-only (`no_grounding_no_gate`) on dev
  gives neighbour hit .880, session hit .935, exact .687, but adversarial abstention recall 0.000. Full grounding
  shifts exact to .532, session .710, adversarial recall .408. Dev threshold sweep (earlier build; direction
  confirmed) showed lowering `groundingMinCoverage` .58 → .40 raised evidence .511 → .567 but dropped adversarial
  recall .423 → .254. The frozen .58 favors abstention safety on the constructed suite; on LoCoMo the separation
  between answerable and adversarial turns is simply weak for a lexical verifier.
- **Root cause 5 — English-only evaluation of reranker weights.** The reranker weights were trained on 46
  constructed dev queries (23/language); on LoCoMo dev with reranker vs `rrf_no_rerank`, evidence improves
  .438 → .532 and session .680 → .710, so it helps, but it cannot repair missing semantic match.

### 3.2 LoCoMo dev ablations (frozen weights)

| variant | exact evidence | neighbour | session | multi all-sessions | over-abst | adv abstain | p95 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| full (frozen) | .532 | .674 | .710 | .268 | .262 | .408 | 20.2 |
| no_grounding_no_gate | .687 | .880 | .935 | .415 | .000 | .000 | 17.4 |
| grounding_relaxed (.45) | .562 | .708 | .749 | .342 | .215 | .296 | 20.1 |
| no_reranker / rrf_no_rerank | .438 | .614 | .680 | .220 | .270 | .422 | ~18.5 |
| bm25_only | .489 | .635 | .684 | .244 | .279 | .422 | 22.5 |
| vector_only | .300 | .455 | .528 | .146 | .386 | .493 | 18.9 |
| convex | .498 | .644 | .693 | .244 | .266 | .437 | 17.4 |
| no_synonyms | .519 | .669 | .697 | .317 | .258 | .380 | 21.6 |
| no_stemming | .433 | .601 | .654 | .146 | .300 | .422 | 19.4 |
| no_session_diversity | .528 | .678 | .710 | .268 | .262 | .408 | 19.2 |

- Reranker and stemming have the largest positive effects; built-in vector-only is weak (hashed embedding alone);
  BM25-only beats vector-only but is below hybrid+reranker. Session diversity is neutral after the redesign
  (single-fact queries bypass per-session caps; multi/alternative queries use round-robin), whereas the earlier
  block-fill implementation hurt LoCoMo dev evidence (.511 vs .528 without it) and was fixed.
- External vectors probe (dev-only, earlier config): did not beat built-in embedding; not adopted.

## 4. LongMemEval-cleaned (public, MIT; zero-shot)

| split | metric | Stage 2 (frozen) | B0 flat archive | Stage 1 (reference) |
|---|---|---:|---:|---:|
| oracle | session_hit@10 | .752 | .996 | .938 |
| oracle | evidence_turn_hit@10 | .718 | .922 | .774 |
| oracle | abstention recall (unans) | .833 | .000 | .100 |
| oracle | over-abstention (answerable) | .211 | .004 | .060 |
| oracle | p95 ms | 14.9 | 5.4 | 0.7 |
| s_cleaned | session_hit@10 | 0.830 | .960 | .928 |
| s_cleaned | evidence_turn_hit@10 | 0.788 | .842 | .774 |
| s_cleaned | abstention recall (unans) | 0.600 | .000 | .000 |
| s_cleaned | over-abstention (answerable) | 0.121 | .004 | .009 |
| s_cleaned | p95 ms | 37.78 | 46.0 | 4.4 |

- Stage 2 oracle abstains on 25/30 unanswerable questions (recall .833) but abstains on ~21% of answerable ones,
  and its retrieval session hit .752 is far below B0 .996. On S cleaned retrieval is higher (session .830,
  evidence .788, answerable session .862) and over-abstention is lower (.121, vs oracle .211), yet abstention
  recall falls to .600 and makes the safety/precision trade-off visible. In both splits grounding rejects many
  correct-context turns because focus coverage over long, information-dense sessions is fragmented (question terms
  appear across multiple turns, while the verifier requires one record or same-session cluster to cover ≥.58
  weighted focus coverage; single-fact mode disables the lower multi-session threshold). Additionally,
  `hitEligible` requires all hard anchors (proper names/numbers) to be present in a single record; LongMemEval
  questions often reference a name that appears only in an adjacent turn.
- The reranker trained on constructed dev was active in these runs; its cross-domain effect is small compared
  to the grounding gate. B0 is an uncapped flat lexical archive with no abstention; it retrieves broadly but cannot
  abstain (0% on unanswerable). Stage 2's value is calibratable abstention, not beating B0 on raw retrieval. On
  S cleaned Stage 2 beats Stage 1 on evidence (.788 vs .774), abstention recall (.600 vs .000) and session hit is
  lower (.830 vs .928); Stage 1's near-zero abstention is not acceptable for safety, while Stage 2's .121
  over-abstention is still too high for a good experience.
- Not tuned on LongMemEval (leakage control); these gaps must be disclosed rather than fixed by threshold tuning
  on this dataset.

## 5. Capacity / latency

### 5.1 Storage (CapacityBenchmark, 100k docs, desktop SQLite 3.46.1.3)

| mode | DB MB | notes |
|---|---:|---|
| legacy_stage1 row postings + reverse index | **116.89** | exceeds 100 MB; 4.42M posting rows; SQL lookup p95 55 ms |
| delta_memory (per-token delta-varint memory postings) | 22.79 | compact but SQL lookup p95 ~59 ms (large payload scans) |
| FTS5 reference | 84.14 | lookup fast but FTS5 availability on Android varies; not used by engine |
| chunk32 / chunk64 / chunk128 production compact store | 32.80 / **25.59** / 24.29 | all ≤100 MB; SQL chunk lookup p95 1.8 / 0.5 / 0.3 ms |

Deletion reclamation: 6000-doc compact DB 3.50 MB → after delete+checkpoint still 3.50 MB → after VACUUM
1.99 MB (reclaimed 1.52 MB); deleted marker bytes in DB file = 0; reappearances after reopen = 0.

### 5.2 Synthetic 100k full engine (seed 42, 730 days)

- Quality: important recall@10 = 1.000, counter recall 1.000, same-name cross-scope hit 0.000, order pair
  recall 1.000, update-current top1/recall 1.000, stale adoption 0.000, abstain rate 1.000, false memory 0.000,
  deleted reappearance 0, scope-trap abstain .833 (unchanged from Stage 1 synthetic design, 2/12 answered?).
- **Latency regression vs Stage 1**: Stage 1 seed-42 100k synthetic p95 was ~10.7 ms (hot tier + cold rows), DB
  ~155.8 MB, heap ~120 MB, RSS ~556 MB. Stage 2 frozen defaults: DB at close 40.9 MB, heap 214 MB, RSS 878 MB,
  but **p95 = 252 ms (h730), p50 = 79 ms; reopen p95 249 ms**. Cause: chunk-level retrieval rehydrates up to
  `coldMaxChunks=10` chunks × `chunkSize=128` = up to 1280 cold records per query and builds a `DocProfile`
  (Stage2Text.analyze + embedding + date tokens + regex cues) for every record in a loaded chunk; top chunks are
  diverse across 99k cold records so the 48-chunk LRU misses often. E.g. slow query: pool=1357, coldCand=1132, 318 ms.
- **Capacity profile experiment (override `-Ds2.override=hotLimit=384,chunkSize=64,coldMaxChunks=4,
  coldLexChunkLimit=4,coldVectorChunkLimit=2,chunkCacheLimit=96`)**: p95 81 ms (p50 56 ms), cold hydrate down from
  49.8 s to 6.4 s cumulative, cache misses 4498 → 851, quality unchanged (important 1.0, false 0, stale 0,
  deleted 0), DB 42.9 MB, heap 183 MB. Still above 50 ms p95 target at 100k on this desktop.
- More aggressive chunk32 profile experiment (`hotLimit=256,chunkSize=32,coldMaxChunks=3,coldLexChunkLimit=3,
  coldVectorChunkLimit=1,chunkCacheLimit=256,coldQueryTokenLimit=6`) gave p95 124.6 ms (worse tail, with a 726 ms
  GC/OS outlier) and dropped important recall to 0.9948 (190/191) and order pair recall to 0.8; rejected. The
  remaining tail variance is partly desktop JVM/OS noise (Stage 1 latency smoke varied 32–61 ms across runs on
  this host before warmup was added).
- **Honest verdict**: compact storage target is met; search p95 ≤ 50 ms is met on constructed/dev/LoCoMo/LME sets
  (15–27 ms p95) but **not met at the 100k synthetic scale with the frozen default config**; the chunk64
  capacity profile gets to ~81 ms p95, still above target, and requires further work (e.g., persisting per-record
  compact profiles in chunk blobs or two-stage chunk→record pruning) before claiming on-device 100k latency.

## 6. Stage 7 v4 comparison (constructed hold-schema suite)

- Stage 2: answerable answered 1.000, evidence 1.000, correct 1.000; reject abstain recall 1.000 / macro 1.000.
- Stage 7 v4: answerable answered .9773, evidence .9773, correct .9773; reject recall .9919 / macro .9938.
- Category gaps for v4: `disambiguation` (.875), `evidence_hidden` (.938), plus test-split answerable miss (.9545).
- Caveats: this suite is constructed/schema-adherent and Stage 2 was tuned for these grounding patterns, so
  saturation (Stage 2 1.0) overstates real conversational performance (§3–4). The comparison is still valid for
  schema-adherence behavior on the same 212 items, using pinned Stage 7 v4 files and a deterministic script.

## 7. Failed / rejected ideas and regressions found during development

1. **Global lowering of grounding coverage** (.58 → .45/.40): improves LoCoMo answerable evidence but collapses
   adversarial abstention (.408 → .296/.254) and breaks constructed dev abstention recall (1.0 → .95). Rejected.
2. **Unweighted rare focus guard** (`df==0` focus terms always abstain): caused false abstentions on paraphrase
   queries where a query synonym/verb form is absent from memory (e.g., correction query "Where did I actually go"
   missing `go` while memory uses `visit`). Disabled; replaced by prose-aware coverage/rare handling.
3. **Adding hiragana bigram terms unconditionally**: brokes Stage 1 preference recall (`今のコーヒーの好みは？`
   gets noisy term `みは` with df=0 and high IDF, coverage collapses from grounded to abstain; tests
   `memory/sqlite.slotUpdatesAndCorrection` failed). Fixed by activating the hiragana channel only when no stronger
   focus term exists. Residual limitation: hiragana-only nouns alongside kanji verbs (`うさぎ` + `飼`) are still
   invisible to grounding (test JA miss).
4. **Chunk32 aggressive capacity profile**: quality drop (important 190/191, order-pair .8) and worse tail latency
   than chunk64 profile; rejected.
5. **Increasing `maxPerSessionSingle`** (3 → 5/10) or disabling diversity on LoCoMo dev reduced session hit
   (.71 → .60/.53) because caps forced diverse sessions into top-10; instead single-fact queries were changed to
   pure global top-K, and multi sessions use round-robin (dev session hit returned to .710 with same evidence .532).
6. **Block-fill session diversity** (fill session A quota then B): distorted ranking on LoCoMo (evidence .511,
   multi .195); replaced by round-robin passes (evidence .528, multi .268 before weights).
7. **External potion-multilingual static embedding**: dev probe did not beat built-in hashed embedding and adds
   ~512 MB model dependency; not adopted as default (hook retained for future on-device embedding research).
8. **`no_grounding` ablations initially looked catastrophic (evidence 0.0)**: root cause was benchmark config
   artifact — with grounding disabled the engine fell back to `minRecallScore=0.28` against a sigmoid reranker
   score whose scale depends on weight regularization; the trained weights yield probabilities ≈0.15–0.25, so all
   results were abstained. Fixed in `IndependentSuiteBenchmark.configFor` by setting `minRecallScore=0` for the
   retrieval-only ablation variants. Engine behavior with grounding enabled was unaffected.
9. **CapacityBenchmark VACUUM error** ("cannot VACUUM from within a transaction"): legacy/delta/FTS builders kept
   `autoCommit=false` after commit; fixed by restoring autocommit before checkpoint/VACUUM. No data impact.
10. **LoCoMo benchmark initial `sample_id`/counter quirks**: `qaN` unused, `sampleIdMatch` always true; not used
    for metrics; left as is (documented) to avoid unnecessary harness churn.

## 8. Scope notes and what remains for future work

- **Char-bigram channel**: base CJK character bigrams (and the Latin subword n-grams inside the hashed embedding)
  are fused into `Stage2Text` tokenization and are not switchable through `EngineConfig`; there is therefore no
  independent `no_char_bigram` ablation variant. Their contribution is only indirectly visible through
  `vector_only` (hashed subword/concept embedding only, weak: LoCoMo dev evidence .300) and through
  `no_morphology`/`no_jp_norm` ablations. A standalone bigram-off ablation would require threading a config flag
  through `baseTokens` and is left as future work.
- **Japanese real conversation**: Stage 2 evaluates Japanese on the constructed EN/JA suite and the bilingual
  synthetic world; the Stage 1 Aozora Bunko real-text evaluation (public-domain Japanese books) was **not** rerun
  with the Stage 2 engine, so Stage 2 has no real-conversation Japanese public benchmark result.
- **External static embedding**: only a dev-slice probe (potion-multilingual-128M, CPU) was run; it did not clearly
  beat the built-in hashed embedding and was not integrated into final runs beyond the optional `DenseEmbeddingProvider`
  hook.
- Real conversational grounding: cross-turn evidence stitching (question terms split across adjacent turns/sessions)
  and coreference/first-second-person resolution for adversarial subject swaps, without violating on-device/no-LLM
  constraints.
- Japanese hiragana content nouns: bundle a tiny pure-Java noun lexicon or morphological analyzer, or embed a
  hiragana-run segmenter; re-evaluate on JA dev/test (and a Japanese real-conversation set — none was evaluated
  in Stage 2 besides synthetic JA).
- 100k cold-path latency: persist compact per-record profiles/embeddings inside the chunk blob (avoid rebuilding
  `DocProfile` after rehydration), two-stage chunk→record pruning, or smaller hot/cold candidate budgets with
  measured quality trade-offs; profile on an Android device.
- Reranker: more dev queries/multilingual training data and calibration; current weights are tiny/L2-shrunk and
  mainly act as feature rank ordering. Keep test/held-out separation for any retraining.
- Human evaluation (protocol in `HUMAN_EVALUATION_PROTOCOL.md`) is required before user-facing quality claims.
