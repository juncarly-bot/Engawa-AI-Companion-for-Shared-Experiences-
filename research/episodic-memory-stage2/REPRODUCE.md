# Stage 2 Reproduction Steps

All commands below were run on Windows 11 with PowerShell, JDK 17+ (`javac`/`java`, UTF-8) and Python 3 with `numpy`.
Linux/macOS equivalents work with `:` as the classpath separator and `/` paths. No paid API, GPU, Android device or
LLM is required. Raw public data and external jars are kept in a temporary directory and never committed.

Environment variables used below:

```powershell
$ROOT = "research/episodic-memory-stage2"                 # repo-relative research directory
$TMP  = "$env:TEMP\opencode"                               # any temp dir; raw data must stay outside the repo
$DEPS = "$TMP\episodic\deps"
$CLS  = "$TMP\s2-classes"
$RR   = (Resolve-Path "$ROOT\results\reranker\stage2_reranker_weights.json").Path   # frozen reranker
$CP   = "$CLS;$DEPS\sqlite-jdbc-3.46.1.3.jar;$DEPS\slf4j-api-2.0.16.jar;$DEPS\slf4j-nop-2.0.16.jar"
```

## 1. Dependencies (temporary, not committed)

```powershell
New-Item -ItemType Directory -Force $DEPS, $CLS | Out-Null
# sqlite-jdbc 3.46.1.3 (Apache-2.0), slf4j-api/nop 2.0.16 (MIT)
# sha256: 4a4832720a65eaf7f4d6fd7ede52087b994dc5633c076f9e994dc0c8b4b0b4fa (sqlite-jdbc)
#         a12578dde1ba00bd9b816d388a0b879928d00bab3c83c240f7013bf4196c579a (slf4j-api)
#         deca6c04ed35515a0a911fa44c0e836bee92c0c59d2e8fa9bab8ffbc464a9ba7 (slf4j-nop)
# Maven Central URLs:
#   https://repo1.maven.org/maven2/org/xerial/sqlite-jdbc/3.46.1.3/sqlite-jdbc-3.46.1.3.jar
#   https://repo1.maven.org/maven2/org/slf4j/slf4j-api/2.0.16/slf4j-api-2.0.16.jar
#   https://repo1.maven.org/maven2/org/slf4j/slf4j-nop/2.0.16/slf4j-nop-2.0.16.jar
# Verify each file's SHA-256 (Get-FileHash -Algorithm SHA256) before use.
```

## 2. Compile and run the 24 regression tests

```powershell
$files = Get-ChildItem "$ROOT\java\src","$ROOT\java\test","$ROOT\java\bench" -Recurse -Filter *.java | ForEach-Object FullName
javac -encoding UTF-8 -cp "$DEPS\sqlite-jdbc-3.46.1.3.jar;$DEPS\slf4j-api-2.0.16.jar;$DEPS\slf4j-nop-2.0.16.jar" -d $CLS $files
java "-Dfile.encoding=UTF-8" "-Dstdout.encoding=UTF-8" -cp $CP dev.engawa.episodic.Stage1TestSuite "$TMP\s2-tests"
# Expected: "== RESULT passed=24 failed=0 ==" and a latency smoke line p95 < 50 ms after 8 warmup queries.
```

## 3. Constructed independent suite (dev, ablations, features, reranker, test)

```powershell
# dev (frozen weights) -> results/independent/independent_dev_full.json
java "-Dfile.encoding=UTF-8" "-Ds2.reranker=$RR" -Xmx1400m -cp $CP dev.engawa.episodic.IndependentSuiteBenchmark `
  --split dev --variants full --out "$TMP\s2-ind-out" --work "$TMP\s2-ind-work" --hot-limit 96 --chunk-size 32

# dev ablations (each saved as independent_dev_<variant>.json)
java "-Dfile.encoding=UTF-8" "-Ds2.reranker=$RR" -Xmx1400m -cp $CP dev.engawa.episodic.IndependentSuiteBenchmark `
  --split dev --variants no_stemming,no_jp_norm,no_morphology,no_synonyms,bm25_only,vector_only,convex,rrf_no_rerank,no_reranker,no_decomposition,no_session_diversity,no_grounding,no_grounding_no_gate,grounding_relaxed,legacy_all_off `
  --out "$TMP\s2-ind-out\ablations" --work "$TMP\s2-ind-work" --hot-limit 96 --chunk-size 32

# export dev features (dev only) and train reranker
Remove-Item "$TMP\s2-dev-features.jsonl" -ErrorAction SilentlyContinue
java "-Dfile.encoding=UTF-8" -Xmx1400m -cp $CP dev.engawa.episodic.IndependentSuiteBenchmark `
  --split dev --variants full --out "$TMP\s2-ind-out" --work "$TMP\s2-ind-work" --hot-limit 96 --chunk-size 32 `
  --export-features "$TMP\s2-dev-features.jsonl"
python "$ROOT\scripts\train_reranker.py" --input "$TMP\s2-dev-features.jsonl" --out "$ROOT\results\reranker\stage2_reranker_weights.json" --l2 2.0

# test split (run once with frozen weights; used for final reporting)
java "-Dfile.encoding=UTF-8" "-Ds2.reranker=$RR" -Xmx1400m -cp $CP dev.engawa.episodic.IndependentSuiteBenchmark `
  --split test --variants full --out "$TMP\s2-ind-out" --work "$TMP\s2-ind-work" --hot-limit 96 --chunk-size 32
```

Note: `-Ds2.override=key=value,...` exists only as a benchmark experiment hook (`BenchUtil.applySystemOverrides`);
the committed final runs use the frozen `EngineConfig` defaults plus `-Ds2.reranker=$RR`.

## 4. Stage 7 v4 unified hold comparison

```powershell
python "$ROOT\scripts\build_hold_schema_suite.py" --out "$TMP\s2-hold\hold_schema_suite.jsonl"
java "-Dfile.encoding=UTF-8" "-Ds2.reranker=$RR" -Xmx1400m -cp $CP dev.engawa.episodic.SchemaHoldBenchmark `
  --data "$TMP\s2-hold\hold_schema_suite.jsonl" --out "$TMP\s2-hold\stage2_pred.json" --variant full
python "$ROOT\scripts\compare_stage7_hold.py" --suite "$TMP\s2-hold\hold_schema_suite.jsonl" `
  --stage2-pred "$TMP\s2-hold\stage2_pred.json" --out-dir "$TMP\s2-hold\results" --temp-dir "$TMP\s7_v4_check"
# compare_stage7_hold.py downloads the pinned Stage 7 v4 files (commit 3c7b1140...) into --temp-dir,
# checks their raw SHA-256, runs predict.py-equivalent scoring and writes stage7_hold_v4_comparison.json.
```

## 5. Public datasets (raw data only in temp)

### LoCoMo (CC-BY-NC-4.0)

```powershell
python "$ROOT\scripts\prepare_locomo.py" --out "$TMP\s2-data"        # downloads pinned locomo10.json, writes locomo10.jsonl + manifest (verified sha256)
# dev (conv-26, conv-30):
java "-Dfile.encoding=UTF-8" "-Ds2.reranker=$RR" -Xmx1400m -cp $CP dev.engawa.episodic.LoCoMoBenchmark `
  --data "$TMP\s2-data\locomo10.jsonl" --out "$TMP\s2-locomo-out\dev" --work "$TMP\s2-locomo-work" `
  --limit-conv 2 --variant full --tag dev_full --hot-limit 192 --chunk-size 64
# dev ablations: replace --variant with no_grounding_no_gate, no_session_diversity, no_reranker, bm25_only,
#   vector_only, convex, rrf_no_rerank, no_synonyms, no_stemming, grounding_relaxed
# held-out once (remaining 8 conversations):
java "-Dfile.encoding=UTF-8" "-Ds2.reranker=$RR" -Xmx1400m -cp $CP dev.engawa.episodic.LoCoMoBenchmark `
  --data "$TMP\s2-data\locomo10.jsonl" --out "$TMP\s2-locomo-out\heldout" --work "$TMP\s2-locomo-work" `
  --skip-conv 2 --variant full --tag heldout_8conv --hot-limit 192 --chunk-size 64
```

### LongMemEval-cleaned (MIT)

```powershell
python "$ROOT\scripts\prepare_longmemeval.py" --out "$TMP\episodic-run\public"   # pinned HF revision + sha256 verification
# oracle:
java "-Dfile.encoding=UTF-8" "-Ds2.reranker=$RR" -Xmx1400m -cp $CP dev.engawa.episodic.PublicBenchmark `
  --dataset longmemeval_oracle --data "$TMP\episodic-run\public\longmemeval_oracle.jsonl" --out "$TMP\s2-lme-final" --work "$TMP\s2-public-work"
# S cleaned (engine only; pass "--no-baseline true" to skip B0; omit to also run B0):
java "-Dfile.encoding=UTF-8" "-Ds2.reranker=$RR" -Xmx1600m -cp $CP dev.engawa.episodic.PublicBenchmark `
  --dataset longmemeval_s_cleaned --data "$TMP\episodic-run\public\longmemeval_s_cleaned.jsonl" --out "$TMP\s2-lme-final" --work "$TMP\s2-public-work" --no-baseline
```

### Optional external vectors (not needed for default results)

```powershell
# python -m pip install model2vec (temporary venv); download minishlab/potion-multilingual-128M at pinned revision
python "$ROOT\scripts\encode_external_vectors.py" --data "$TMP\s2-data\locomo10.jsonl" --out "$TMP\s2-data\locomo_vectors.tsv" --model-dir "$TMP\m2v_model"
# pass --external-vectors "$TMP\s2-data\locomo_vectors.tsv" to LoCoMoBenchmark
```

## 6. Capacity & synthetic 100k

```powershell
# storage comparison at 100k synthetic records (legacy, delta, chunk32/64/128, FTS5, deletion reclamation):
java "-Dfile.encoding=UTF-8" -Xmx2000m -cp $CP dev.engawa.episodic.CapacityBenchmark `
  --n 100000 --seed 42 --out "$TMP\s2-capacity" --work "$TMP\s2-capacity-work"

# synthetic 100k full (frozen defaults):
java "-Dfile.encoding=UTF-8" "-Ds2.reranker=$RR" -Xmx2000m -cp $CP dev.engawa.episodic.SyntheticBenchmark `
  --variant full --seeds 42 --sizes 100000 --store sqlite --out "$TMP\s2-syn" --work "$TMP\s2-syn-work"

# deployment capacity profile (override experiment; documented in ANDROID_INTEGRATION_SPEC.md):
java "-Dfile.encoding=UTF-8" "-Ds2.reranker=$RR" `
  "-Ds2.override=hotLimit=384,chunkSize=64,coldMaxChunks=4,coldLexChunkLimit=4,coldVectorChunkLimit=2,chunkCacheLimit=96" `
  -Xmx2000m -cp $CP dev.engawa.episodic.SyntheticBenchmark --variant full --seeds 42 --sizes 100000 --store sqlite `
  --out "$TMP\s2-syn-tuned" --work "$TMP\s2-syn-work2"
```

## 7. Aggregate tables and checksums

```powershell
python "$ROOT\scripts\summarize_results.py"            # writes results/RESULTS_TABLES.md + results/tables/*.csv
python "$ROOT\scripts\update_checksums.py"             # writes SHA256SUMS.txt (excludes itself)
```

Expected frozen outputs are committed under `results/` (JSONs, logs, comparison, tables) with `SHA256SUMS.txt`.
