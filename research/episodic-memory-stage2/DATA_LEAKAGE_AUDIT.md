# Stage 2 Data Leakage Audit

## 1. Data classes and storage locations

| Class | Examples | Committed to repo? | Storage |
|---|---|---|---|
| Constructed synthetic evaluation suites | `IndependentSuiteGenerator` dev/test EN+JA; Stage 1 `SyntheticGenerator` worlds | Code only (deterministic seeds). Generated JSONL/results may be committed as aggregate metrics; `hold_schema_suite.jsonl` is a constructed synthetic fixture (no real persons) | Ephemeral temp dirs at run time; result JSONs under `results/` |
| Reranker training data | `results/reranker/dev_features.jsonl` (333 rows derived from constructed dev queries only) | Yes (constructed, no PII) | Repo |
| Public benchmarks | LoCoMo (CC-BY-NC-4.0), LongMemEval-cleaned (MIT) | **Raw data and prepared JSONL are NOT committed** | Temporary directory (`...\Temp\opencode\...`), downloaded/converted by scripts with pinned hashes |
| Public benchmark derived outputs | Aggregate metrics JSON, logs, short failure samples (question snippets ≤ ~110 chars) | Yes, under `results/locomo`, `results/public` | Repo |
| Optional external embedding vectors | `locomo_vectors.tsv` (potion-multilingual-128M) | **No** (temp only); model weights in temp `m2v_model`, never committed | Temp |
| Stage 7 v4 comparison raw files | `predict.py`, `interface.py`, `config.json` from pinned GitHub commit | **No** (downloaded to temp by `compare_stage7_hold.py`; pinned SHA verified) | Temp |
| Personal data / credentials / Astra sealed data / raw media | — | Never accessed or stored | — |

## 2. Split isolation and leakage controls

1. **Constructed dev vs test**: dev and test use different vocabularies, works, names, places, drinks, instruments,
   objects, roles, pets, foods, gifts and seeds (§RESEARCH_PLAN). Engine tuning, reranker training and threshold
   freezing used **dev only** (`IndependentSuiteBenchmark --split dev` and LoCoMo dev conv-26/30).
2. **Reranker training**: `scripts/train_reranker.py` reads only `results/reranker/dev_features.jsonl` exported from
   the constructed dev split. The test split, LoCoMo held-out, LongMemEval and synthetic runs never enter training.
   The trained weights JSON is frozen before final evaluation; final runs pass `-Ds2.reranker=<frozen file>`.
3. **LoCoMo dev/held-out separation**: conv-26/conv-30 were used for diagnostic dev checks; the remaining 8
   conversations were run **once** after freeze with `--skip-conv 2 --limit-conv 8` and recorded in
   `results/locomo/heldout/locomo_heldout_8conv.json`. The held-out run was not re-run after seeing results.
4. **LongMemEval**: never used for tuning (neither thresholds nor weights). `longmemeval_oracle.json` and
   `longmemeval_s_cleaned.json` were evaluated with the same frozen config. Raw files remain outside the repo.
5. **Stage 7 v4 comparison**: the unified hold suite (`results/hold_comparison/hold_schema_suite.jsonl`) is a
   constructed schema-adherence suite; Stage 7 v4 raw files are pinned by commit + raw SHA-256 and used only as a
   comparison baseline. Stage 2 was not tuned on those items.
6. **Constructed test bug-fix disclosure**: during the first held-out constructed test run, a bug was found where
   Japanese queries consisting solely of hiragana content words produced zero focus terms and passed grounding
   vacuously (`うさぎの名前は？`). A general fallback channel in `QueryAnalysis` (hiragana bigram focus terms only
   when no stronger focus term exists) was added without changing thresholds or reranker weights, Stage 1 tests
   were re-run (24/24), and dev/test were re-run once after the fix. The initial (pre-fix) test result and the
   post-fix test result are both acknowledged in `FINAL_REPORT.md` / `BENCHMARK_RESULTS.md`; the post-fix result is
   the reported one.
7. **LoCoMo tuning**: threshold sweep and ablation probes were run on conv-26/30 only (dev). The held-out 8
   conversations were not used to select thresholds or features. LoCoMo is CC-BY-NC-4.0; no raw conversation text is
   committed.
8. **Synthetic 100k**: seed 42 is the synthetic dev seed (also used in Stage 1 tuning); it is a stress/capacity test
   of the frozen engine, not a held-out seed. Multi-seed synthetic (101/202/303/404) was evaluated in Stage 1; Stage 2
   reports seed 42 for direct comparison and does not claim it as an unseen hold-out.
9. **External static embeddings**: optional `DenseEmbeddingProvider` probe used vectors generated from
   potion-multilingual-128M on CPU; only dev-slice diagnostics were inspected and the built-in embedding remains
   the default. No external vectors/weights are committed.
10. **Derived result snippets**: LoCoMo / LongMemEval failure samples in result JSONs contain short question text
    snippets and turn IDs; they are covered by the dataset licenses (CC-BY-NC-4.0 / MIT) and contain no PII beyond
    what is in the public datasets. Do not reuse LoCoMo snippets commercially.

## 3. What is NOT in the repo

- Raw `locomo10.json` / prepared `locomo10.jsonl`, raw `longmemeval_*.json(jsonl)`, Aozora HTML/text, Stage 7 raw
  submission files, potion model weights/dependencies, sqlite-jdbc jars, compiled `.class` files, temporary SQLite
  databases/WAL files, personal data, API keys, Android app changes.

## 4. Reproducibility hashes

- Dataset hashes/pins: `data/DATA_MANIFEST.json`, `scripts/prepare_locomo.py`, `scripts/prepare_longmemeval.py`.
- Stage 7 raw file hashes: `data/DATA_MANIFEST.json` and `scripts/compare_stage7_hold.py`.
- Artifact hashes: `SHA256SUMS.txt` (regenerated by `scripts/update_checksums.py`).
