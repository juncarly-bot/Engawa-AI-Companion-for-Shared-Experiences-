# Engawa Episodic Memory Stage 2 — Retrieval, Grounding & Capacity

Stage 2 research for long-term episodic/relationship memory, built as an **independent Java library** under
`research/episodic-memory-stage2/` on branch `research/episodic-memory-stage2` (base worktree commit `49727d0`,
starting point `research/episodic-memory-relationship`). Android production code, `main`, existing research and
Stage 1 files are untouched.

- 制約遵守: 有料 API 0 回 / Colab・クラウド GPU なし / Astra 封印データ未使用 / PC Companion Bridge 対象外 /
  端末内汎用 LLM 不採用 / 生データ・PII・外部モデル重みは非コミット。
- 評価はすべて **machine evaluation**（人間評価は未実施、プロトコルのみ `HUMAN_EVALUATION_PROTOCOL.md`）。
- 最終設定は constructed dev で凍結し、test・LoCoMo 8 会話・LongMemEval・100k synthetic で検証・開示。

## ドキュメント

| ファイル | 内容 |
|---|---|
| [RESEARCH_PLAN.md](RESEARCH_PLAN.md) | Stage 1 の失敗、Stage 2 の設計（検索・grounding・容量）、データ分割、凍結手順、目標 |
| [FINAL_REPORT.md](FINAL_REPORT.md) | **最終報告**（実測サマリ、目標達成/未達、比較、採用候補・不採用候補、Android 引き継ぎ、コミット） |
| [BENCHMARK_RESULTS.md](BENCHMARK_RESULTS.md) | 評価結果の解釈・比較表（自動集計 `results/RESULTS_TABLES.md` / `results/tables/*.csv`） |
| [FAILURE_ANALYSIS.md](FAILURE_ANALYSIS.md) | 失敗・悪化・原因分析・却下した案・残課題 |
| [ANDROID_INTEGRATION_SPEC.md](ANDROID_INTEGRATION_SPEC.md) | Android 14+ 向け `MemoryStore` 移植仕様、スキーマ、容量プロファイル、検証項目 |
| [REPRODUCE.md](REPRODUCE.md) | 依存取得・コンパイル・テスト・全評価・集計・チェックサム再現手順 |
| [LICENSE_AUDIT.md](LICENSE_AUDIT.md) | データ・依存・参照研究のライセンス監査 |
| [DATA_LEAKAGE_AUDIT.md](DATA_LEAKAGE_AUDIT.md) | dev/test・公開/合成・凍結/チューニングの分離と漏洩防止 |
| [HUMAN_EVALUATION_PROTOCOL.md](HUMAN_EVALUATION_PROTOCOL.md) | 機械評価と人間評価の区別、将来の人間評価プロトコル |
| [PROGRESS.md](PROGRESS.md) / [RESEARCH_STATE.json](RESEARCH_STATE.json) | 進捗と再開用状態 |
| [results/RESULTS_TABLES.md](results/RESULTS_TABLES.md) | コミット済み JSON から自動生成した全結果表 |
| [data/DATA_MANIFEST.json](data/DATA_MANIFEST.json) | データ/モデル/Stage 7 比較対象の pin・SHA-256・ライセンス |
| [SHA256SUMS.txt](SHA256SUMS.txt) | 成果物の SHA-256 一覧 |

## Stage 2 の要点（詳細は FINAL_REPORT.md）

1. **Semantic search**: BM25 + Porter stemmer + 日本語軽量形態素/かな正規化 + 同義語/言い換え辞書 + 256 次元
   hashed subword/concept embedding を RRF/凸融合し、12 特徴の軽量線形 reranker（constructed dev のみで学習・凍結）で
   再順位付け。質問分解と multi-session / alternative 向けの session diversity を追加。
2. **Grounding / abstention**: 検索関連度と分離した `GroundingVerifier` が hard anchors（固有名・数・助数詞・
   引用・work/person）、IDF 重み付き focus coverage、数値/時間/否定/未来/予測/曖昧性/矛盾/主語束縛を検証。
   constructed dev/test で insufficient-info abstention recall 1.00/0.95（EN）・1.00/0.90（JA）、
   over-abstention 0.00、multi-session coverage 1.00。公開データでは過剰棄権・取りこぼしが残る（開示）。
3. **Compact storage**: chunk 単位の delta-varint 転置 (`cold_postings`) + int8 chunk centroid (`cold_chunks.vec`) +
   gzip chunk + 冗長索引削除。100k で 116.9 MB（Stage 1 legacy）→ **24.3–32.8 MB**（≤100 MB 達成）、削除は
   tombstone + VACUUM で回収（削除マーカー DB 内 0、再出現 0）。
4. **Capacity/latency の未達**: 100k synthetic の engine p95 は凍結デフォルトで **252 ms**（chunk 再水和で最大
   10×128 レコードの profile 再構築）。容量プロファイル override（chunk64/hot384/4 chunks）で **81 ms** まで短縮
   したが 50 ms 目標には未達。小〜中規模セット（constructed / LoCoMo / LongMemEval）は p95 15–38 ms で達成。
5. **公開データ**: LoCoMo dev→held-out は exact evidence .532→.474、neighbour .674→.585、session .710→.626、
   over-abstention .262→.328、adversarial recall .408→.563。LongMemEval は B0 に retrieval で劣り、grounding は
   abstention recall を大きく改善するが over-abstention が高い（詳細は `BENCHMARK_RESULTS.md`）。Stage 7 v4
   との共通 hold-schema 比較は Stage 2 1.000/1.000 vs Stage 7 v4 .977/.992（ただし constructed で飽和）。

## Java ライブラリ API（概要）

```java
EpisodicMemoryEngine engine = new EpisodicMemoryEngine(new InMemoryStore(), new EngineConfig());
// または Android: new AndroidSqliteStore(...); デスクトップ評価: new JdbcSqliteStore(Path.of("memory.db"))
// 任意の埋め込み: new EpisodicMemoryEngine(store, cfg, denseEmbeddingProvider)

engine.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "第3話でミナが港で別れを告げた",
        MemoryRecord.Provenance.OBSERVED).work("W1").person("ミナ", "p:W1:mina")
        .importance(88).sourceRef("s1|t3|user").at(now, now), now);
engine.setPreference("coffee", false, "コーヒーは苦手になった", MemoryRecord.Provenance.USER_STATED, later);
RecallResult res = engine.recall(RecallQuery.of("今のコーヒーの好みは？", later).limit(10));
if (res.abstained) { /* grounding:… — 推測禁止 */ }
String promptBlock = engine.renderForPrompt(res);
RecallResult sp = engine.spontaneous(ContextSignal.at(now).scope("W1", "ミナ", "p:W1:mina"), 2);
engine.correct(oldId, replacement, now); engine.delete(id, now); engine.vacuum(); engine.close();
```

- 階層: 短期・作業（揮発）／エピソード・意味・人物・共同体験・未解決事項・予測・感情記憶（永続 7 層）。
- 保存: hot tier（メモリ内 BM25+salient 索引）＋ cold tier（SQLite gzip chunk + chunk postings + int8 centroid）。
- 依存: ライブラリ本体は JDK 標準ライブラリのみ（`JdbcSqliteStore` はデスクトップ評価用に sqlite-jdbc を別途使用）。

## ディレクトリ

| パス | 内容 |
|---|---|
| `java/src/dev/engawa/episodic/` | 独立ライブラリ本体（34 Java ファイル。Stage 2 新規: `Stage2Text`, `PorterStemmer`, `SynonymLexicon`, `QueryAnalysis`, `GroundingVerifier`, `LightweightReranker`, `PostingCodec`, `DenseEmbeddingProvider`, `ChunkTokenUpdate`, `ColdTokenStat`, `ColdChunkHit` 等） |
| `java/test/dev/engawa/episodic/Stage1TestSuite.java` | Stage 1 回帰テスト 24 件（InMemory / SQLite 両方、Stage 2 でも 24/24 通過） |
| `java/bench/dev/engawa/episodic/` | `IndependentSuiteGenerator` / `IndependentSuiteBenchmark`、`LoCoMoBenchmark`、`SchemaHoldBenchmark`、`CapacityBenchmark`、`PublicBenchmark`、`SyntheticBenchmark`、`FileEmbeddingProvider` 等 |
| `scripts/` | データ準備（LoCoMo / LongMemEval）、reranker 学習、Stage 7 比較、集計、チェックサム |
| `results/` | 凍結 eval の JSON・ログ・比較・CSV・`RESULTS_TABLES.md`・reranker 重み |
| `data/` | 公開データ/モデル/Stage 7 のマニフェスト（生データは含まない） |

## テスト

```powershell
javac -encoding UTF-8 -cp "<sqlite-jdbc.jar>;<slf4j-api.jar>;<slf4j-nop.jar>" -d <classes> (Get-ChildItem java/src,java/test,java/bench -Recurse -Filter *.java).FullName
java -Dfile.encoding=UTF-8 -cp "<classes>;<deps>" dev.engawa.episodic.Stage1TestSuite <temp-dir>
# => == RESULT passed=24 failed=0 ==
```

完全な手順・全 benchmark コマンドは [REPRODUCE.md](REPRODUCE.md) を参照。
