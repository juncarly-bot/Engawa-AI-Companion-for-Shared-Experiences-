# REPRODUCE.md — 再現手順（Windows PowerShell / JDK 17 / Python 3.15、CPU のみ）

`$ROOT = research/cognitive-intelligence-lab`（リポジトリ内）、`$TMP = C:\Users\...\AppData\Local\Temp\opencode`
（作業用一時領域。生の公開データ・外部 jar はコミットしない）。

## 1. 依存（一時領域のみ、コミットしない）

- JDK 17+ (`javac`, `java`)
- Python 3 標準ライブラリ（numpy 不要）
- 任意: `sqlite-jdbc-3.46.1.3.jar`, `slf4j-api-2.0.16.jar`, `slf4j-nop-2.0.16.jar`（SQLite snapshot store / Stage 2 回帰テスト用）
  - 既存 Stage 2 の手順で Maven Central から取得し SHA-256 検証（`research/episodic-memory-stage2/REPRODUCE.md` 参照）。
  - 一時パス例: `$DEPS = "$TMP\episodic\deps"`

```powershell
$ROOT = "research/cognitive-intelligence-lab"
$TMP  = "$env:LOCALAPPDATA\Temp\opencode"
$DEPS = "$TMP\episodic\deps"
$CLS  = "$TMP\ci-classes"
$CPDEPS = "$DEPS\sqlite-jdbc-3.46.1.3.jar;$DEPS\slf4j-api-2.0.16.jar;$DEPS\slf4j-nop-2.0.16.jar"
New-Item -ItemType Directory -Force $CLS | Out-Null
$files = Get-ChildItem "$ROOT\java\src","$ROOT\java\bench","$ROOT\java\test" -Recurse -Filter *.java | ForEach-Object FullName
javac -encoding UTF-8 -cp $CPDEPS -d $CLS $files
$CP = "$CLS;$CPDEPS"
```

## 2. テスト

```powershell
java -Dfile.encoding=UTF-8 -Xmx1200m -cp $CP dev.engawa.cognitive.memory.Stage3MemoryTest "$TMP\s3-tests"        # 27/27
java -Dfile.encoding=UTF-8 -Xmx1200m -cp $CP dev.engawa.episodic.Stage1TestSuite "$TMP\s2-regress"             # Stage2回帰 24/24
java -Dfile.encoding=UTF-8 -Xmx1200m -cp $CP dev.engawa.cognitive.adapt.AdaptationTest                         # 96/96
java -Dfile.encoding=UTF-8 -Xmx1200m -cp $CP dev.engawa.cognitive.persona.PersonaTest                           # 28/28
java -Dfile.encoding=UTF-8 -Xmx1200m -cp $CP dev.engawa.cognitive.learn.AdaptiveLearningTest                   # 29/29
java -Dfile.encoding=UTF-8 -Xmx1200m -cp $CP dev.engawa.cognitive.CognitiveArchitectureTest                    # 25/25
java -Dfile.encoding=UTF-8 -Xmx1000m -cp $CP dev.engawa.world.TestSuite                                        # Java world 44/44

# Python 側（world_model ディレクトリで）
Set-Location "$ROOT\world_model"
python -X utf8 -m unittest tests.test_raw_extract -v                                                            # 7 tests
Set-Location ..\..\..
```

## 3. Stage 3 評価

### 3.1 独立合成スイート（LongMemEval schema、人工データ）

```powershell
python -X utf8 "$ROOT\scripts\generate_stage3_suite.py" --out "$ROOT\data\stage3\independent_dev.jsonl"  --n 200 --seed 41001 --split dev
python -X utf8 "$ROOT\scripts\generate_stage3_suite.py" --out "$ROOT\data\stage3\independent_test.jsonl" --n 200 --seed 41002 --split test

java -Dfile.encoding=UTF-8 -Xmx1500m -cp $CP dev.engawa.cognitive.memory.Stage3LmeBenchmark `
  --data "$ROOT\data\stage3\independent_dev.jsonl" --dataset stage3_independent_synthetic --split all `
  --out "$ROOT\results\stage3\stage3_independent_dev.json"
java -Dfile.encoding=UTF-8 -Xmx1500m -cp $CP dev.engawa.cognitive.memory.Stage3LmeBenchmark `
  --data "$ROOT\data\stage3\independent_test.jsonl" --dataset stage3_independent_synthetic --split all `
  --out "$ROOT\results\stage3\stage3_independent_test.json"
# ablations: --mode p9/hybrid/dynamic/char, --no-verification, --no-session, --no-date, --no-stem, --no-syn
```

### 3.2 公開 LongMemEval S cleaned（既閲覧; 未見 hold-out ではない）

```powershell
python -X utf8 "$ROOT\scripts\prepare_longmemeval.py" --out "$TMP\episodic-run\public"
java -Dfile.encoding=UTF-8 -Xmx1600m -cp $CP dev.engawa.cognitive.memory.Stage3LmeBenchmark `
  --data "$TMP\episodic-run\public\longmemeval_s_cleaned.jsonl" --dataset s_cleaned --split all `
  --out "$ROOT\results\stage3\stage3_lme_s_cleaned_all.json"
```

### 3.3 10k / 100k 容量・速度・削除・再起動

```powershell
java -Dfile.encoding=UTF-8 -Xmx1800m -cp $CP dev.engawa.cognitive.memory.Stage3SyntheticBenchmark `
  --sizes 10000,100000 --store file --out "$ROOT\results\stage3" --work "$TMP\ci-syn-final-file" --seed 42
java -Dfile.encoding=UTF-8 -Xmx1800m -cp $CP dev.engawa.cognitive.memory.Stage3SyntheticBenchmark `
  --sizes 100000 --store sqlite --out "$ROOT\results\stage3" --work "$TMP\ci-syn-final-sqlite" --seed 42
```

## 4. Dynamic World Model 拡張

```powershell
python -X utf8 "$ROOT\world_model\bench\synth_raw.py" --out "$ROOT\world_model\data\raw_suite\dev.jsonl"  --split dev  --n 34 --seed 7001
python -X utf8 "$ROOT\world_model\bench\synth_raw.py" --out "$ROOT\world_model\data\raw_suite\test.jsonl" --split test --n 26 --seed 7002
python -X utf8 "$ROOT\world_model\bench\evaluate_world_stage2.py" --out "$ROOT\results\world\world_stage2_eval.json"
```

## 5. Personal Adaptation / Personality / Adaptive Learning

```powershell
java -Dfile.encoding=UTF-8 -Xmx1000m -cp $CP dev.engawa.cognitive.adapt.AdaptationBenchmark `
  --out "$ROOT\results\adaptation\adaptation_eval.json"
java -Dfile.encoding=UTF-8 -Xmx1000m -cp $CP dev.engawa.cognitive.persona.PersonaBenchmark `
  --out "$ROOT\results\personality\persona_eval.json"
java -Dfile.encoding=UTF-8 -Xmx1000m -cp $CP dev.engawa.cognitive.learn.AdaptiveLearningBenchmark `
  --out "$ROOT\results\learning\learning_eval.json"
```

## 6. Cognitive Architecture（統合・アブレーション・仮想時間・再起動）

```powershell
java -Dfile.encoding=UTF-8 -Xmx1500m -cp $CP dev.engawa.cognitive.CognitiveArchitectureBenchmark `
  --out "$ROOT\results\architecture\cognitive_architecture_eval.json" --work "$TMP\arch-bench" --root "$ROOT" --scenarios 12
```

## 7. テーブル・チェックサム

```powershell
python -X utf8 "$ROOT\scripts\build_tables.py"     # MODEL_COMPARISON.csv, ABLATION_RESULTS.csv, results/summary_for_docs.json
python -X utf8 "$ROOT\scripts\update_checksums.py" # SHA256SUMS.txt
```

## 8. 既知の環境差・注意

- `Stage3SyntheticBenchmark` の wall time / heap はマシン負荷で変動する（並列実行時は遅くなる）。
- LongMemEval 実行は 500 問で約 4 分（CPU、JVM -Xmx1600m）。並列で重い処理を同時実行しないこと。
- SQLite テストは sqlite-jdbc がクラスパスにない場合スキップされる（`SKIP sqlite tests`）。
- 生の公開データ（LongMemEval, LoCoMo, Aozora HTML）は一時領域のみに置き、リポジトリには入れない。
  既存の準備スクリプトは SHA-256 検証付き。

## 9. 追加研究（外部技術導入・既存知識統合 Priority 1–6）

### 9.1 Java コンパイル・追加テスト（全 127+ ファイル、JDK17、sqlite-jdbc/slf4j は一時 deps）
```powershell
$CLS2 = "$TMP\final2-classes"
$files = Get-ChildItem "$ROOT\java\src","$ROOT\java\bench","$ROOT\java\test" -Recurse -Filter *.java | ForEach-Object FullName
javac -encoding UTF-8 -cp $CPDEPS -d $CLS2 $files
$CP2 = "$CLS2;$CPDEPS"
java -Dfile.encoding=UTF-8 -Xmx1400m -cp $CP2 dev.engawa.cognitive.graph.GraphMemoryTest            # 84/84
java -Dfile.encoding=UTF-8 -Xmx1400m -cp $CP2 dev.engawa.cognitive.truth.TruthMaintenanceTest      # 79/79
java -Dfile.encoding=UTF-8 -Xmx1400m -cp $CP2 dev.engawa.cognitive.narrative.NarrativeTest          # 49/49
java -Dfile.encoding=UTF-8 -Xmx1400m -cp $CP2 dev.engawa.cognitive.emotion.EmotionAppraisalTest     # 92/92
java -Dfile.encoding=UTF-8 -Xmx1400m -cp $CP2 dev.engawa.cognitive.adapt.ReversibleAdaptationTest   # 62/62
java -Dfile.encoding=UTF-8 -Xmx1000m -cp $CP2 dev.engawa.cognitive.adapt.AdaptationTest             # 96/96（既存）
java -Dfile.encoding=UTF-8 -Xmx1000m -cp $CP2 dev.engawa.world.TestSuite                           # 44/44（既存）
```
既存 Stage3/Persona/Learning/Architecture/Stage2 回帰は §2 の通り（すべて pass 確認済み）。

### 9.2 外部技術ベンチマーク（結果はコミット済み JSON。再実行は各レポート末尾参照）
```powershell
java -Dfile.encoding=UTF-8 -Xmx1600m -cp $CP2 dev.engawa.cognitive.graph.GraphMemoryBenchmark --work "$TMP\graph_work2" --out "$ROOT\results\graph\graph_memory_eval.json"
# 合成 potion 追試: knowledge/bench で potion-base-8M の TSV を作成後 --embeddings <tsv> --skip-lme --skip-scale --skip-temporal
java -Dfile.encoding=UTF-8 -Xmx1000m -cp $CP2 dev.engawa.cognitive.truth.TruthMaintenanceBenchmark --out "$ROOT\results\truth\truth_eval.json"
java -Dfile.encoding=UTF-8 -Xmx1000m -cp $CP2 dev.engawa.cognitive.narrative.NarrativeBenchmark --out "$ROOT\results\narrative\narrative_eval.json"
java -Dfile.encoding=UTF-8 -Xmx1000m -cp $CP2 dev.engawa.cognitive.emotion.EmotionAppraisalBenchmark --out "$ROOT\results\emotion\emotion_eval.json"
java -Dfile.encoding=UTF-8 -Xmx1000m -cp $CP2 dev.engawa.cognitive.adapt.ReversibleAdaptationBenchmark --out "$ROOT\results\reversible\reversible_adaptation_eval.json"
```

### 9.3 既存知識統合（Python: `knowledge/README.md` 参照。評価用 venv に model2vec/numpy/pyarrow/scikit-learn/janome/torch/transformers/spacy/fastcoref/requests、spacy `en_core_web_sm==3.8.0`。重み・公開生データは一時キャッシュのみ）
```powershell
python -X utf8 "$ROOT\knowledge\bench\prepare_public_data.py"
python -X utf8 "$ROOT\knowledge\tests\test_extkb.py"                # 12 tests OK
python -X utf8 "$ROOT\knowledge\bench\run_simulated_eval.py"
python -X utf8 "$ROOT\knowledge\bench\run_embedding_eval.py"
python -X utf8 "$ROOT\knowledge\bench\run_ner_eval.py"
python -X utf8 "$ROOT\knowledge\bench\run_wordnet_janome_eval.py"
python -X utf8 "$ROOT\knowledge\bench\run_coref_relex_eval.py"
python -X utf8 "$ROOT\knowledge\bench\run_kb_capacity_eval.py"      # 初回 ~10 分（抽出込み）
python -X utf8 "$ROOT\knowledge\bench\run_public_kb_eval.py"
python -X utf8 "$ROOT\knowledge\bench\build_knowledge_csv.py"
```
- 注意: `prepare_public_data.py` は約 1.3GB を一時キャッシュへ取得（SHA-256 検証）。`run_public_kb_eval.py` の Wikidata 構築のみ無料公開 API を実 HTTP 10 回呼ぶ（結果 JSON に実測記録、runtime 外部呼び出し 0）。有料 LLM API は全実験 0。
- `SHA256SUMS.txt` は最終成果物から `python -X utf8 "$ROOT\scripts\update_checksums.py"` で再生成。

