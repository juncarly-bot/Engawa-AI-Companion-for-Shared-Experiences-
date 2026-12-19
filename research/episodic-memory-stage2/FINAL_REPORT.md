# Stage 2 Final Report — Retrieval, Grounding & Capacity for Episodic Memory

- 実施日: 2026-12-19
- ブランチ: `research/episodic-memory-stage2`（新規 worktree、開始点 `research/episodic-memory-relationship` `49727d0`）
- スコープ: `research/episodic-memory-stage2/` のみ。`main`・既存研究・Android 本体は未変更。
- 制約: 有料 API 0 回、Colab/クラウド GPU なし、Astra 封印データ未使用、PC Companion Bridge 対象外、端末内汎用 LLM なし、
  生データ・PII・外部モデル重み・jar は非コミット。
- 評価種別: **すべて machine evaluation**。人間評価は未実施（`HUMAN_EVALUATION_PROTOCOL.md` に手順のみ）。

## 1. Executive summary

Stage 1 の 4 つの弱点（実会話検索が B0 未満 / 不十分情報で棄権不能 / multi-session 弱い / 100k で 155.8 MB）に対し、
Stage 2 は独立 Java ライブラリの拡張・凍結評価・ストレージ再設計・Android 移植仕様を追加した。

- **計算機上で達成したこと**
  - constructed independent suite（EN/JA、dev/test 分離）で evidence hit@10 **1.000**、over-abstention **0.000**、
    insufficient-info abstention recall **1.000 dev / 0.950 EN・0.900 JA test**、multi-session all-gold-sessions@10
    **1.000**、削除メモリ再出現 **0**、p95 **20–26 ms**（24 回帰テストも 24/24）。
  - 100k レコードの SQLite 容量を **116.9 MB（Stage 1 legacy）→ 24.3–32.8 MB**（production chunk store、chunk64 25.6 MB）
    に削減。削除は tombstone + VACUUM で回収（削除マーカー DB 内 0、再出現 0）。
  - Stage 7 v4 との共通 hold-schema 比較（constructed 212 件）で Stage 2 1.000/1.000 vs Stage 7 v4 .977/.992。
  - LoCoMo と LongMemEval への **zero-shot 公開データ評価**、ablation、失敗分析、再現手順、ライセンス・漏洩監査を完備。
- **達成できなかったこと（重要・開示）**
  - **公開実会話データでは目標未達**。LoCoMo held-out（8 会話、1682 QA）: exact evidence .474（dev .532）、
    neighbour ±2 turn .585、session hit .626、over-abstention .328、adversarial abstention recall .563。
    LongMemEval S cleaned: session hit@10 0.830、evidence 0.788、over-abstention 0.121、
    abstention recall 0.600。B0（flat archive）は retrieval で依然優勢（S cleaned session .960 / evidence .842）だが
    棄権 recall 0.000。Stage 2 は棄権 recall を大きく改善したが、grounding が実会話の言い換え・隣接ターン・
    主語入替（adversarial subject swap）を扱いきれず、過剰棄権と取りこぼしが残る。
  - **100k スケールの検索 p95 は未達**。frozen default は **252 ms**（cold chunk 再水和で最大 10 chunk×128 レコードの
    profile を毎クエリ構築）。容量プロファイル override（chunk64 / hot384 / 4 chunks / cache96）で **81 ms** まで改善したが
    50 ms 未達。小〜中規模セット（constructed / LoCoMo / LongMemEval oracle 15 ms・S cleaned 38 ms）は
    p95 50 ms 以内で達成。
  - reranker は constructed dev のみ（333 行・60 正例・46 クエリ）の L2 ロジスティック回帰で、小規模・重みは縮小気味。
    public データでの改善は限定的（LoCoMo dev で no_reranker 比 evidence +.094 / session +.030）。
- **採用提言（要旨）**
  - **条件付き採用（研究・Android 統合の候補）**: 独立ライブラリの API/検証層（grounding/abstention、slot/更新/訂正、
    削除・vacuum、compact chunk storage）。ただし実会話の grounding は「棄権過多」を許容する用途（誤答より棄権を選ぶ
    安全側 UX）に限定し、retrieval は Stage 1/B0 並みの再現率を取り戻す追加研究を前提とする。
  - **不採用（現時点）**: 100k で frozen default のままの端末展開（p95 252 ms）、外部静的埋め込み依存（§5）、
    閾値緩和による LoCoMo 最適化（adversarial recall が崩れるため）。
  - Android 本体へのマージは本ブランチでは行わない。`ANDROID_INTEGRATION_SPEC.md` の検証チェックリスト
    （端末上テスト・p95/容量/RAM 実測）を満たしてから別ブランチで統合する。

## 2. 何を作ったか（独立 Java ライブラリ）

- パッケージ `dev.engawa.episodic`、`java/src` 34 ファイル。Stage 2 新規: `Stage2Text`, `PorterStemmer`,
  `SynonymLexicon`, `QueryAnalysis`, `GroundingVerifier`, `LightweightReranker`, `PostingCodec`,
  `DenseEmbeddingProvider`, `ChunkTokenUpdate`, `ColdTokenStat`, `ColdChunkHit`。
- Stage 2 で改修: `EpisodicMemoryEngine`（chunk 検索・RRF/凸融合・reranker・grounding 統合・decompose・diversity・
  日付トークン・有効期間/履歴）、`EngineConfig`/`EngineStats`/`RecallHit`/`RecallResult`、`JdbcSqliteStore`/`InMemoryStore`、
  `SqliteSchema`（cold_postings / cold_chunks.vec / cold_meta 冗長索引削除）。
- 検索: BM25＋Porter stem＋日本語かな正規化・漢字/カタカナ軽量形態素＋同義語/言い換え/危険同義語分離＋256 次元 hashed
  subword/concept embedding。RRF 既定、凸/vector-only/BM25-only 切替可。
- Grounding: `GroundingVerifier` が hard anchor（固有名・数・助数詞・引用・work/person）、IDF 重み付き focus coverage、
  coherence、answer-type（数値/期間）、否定極性、未来/予測、person scope 曖昧、entity-id 曖昧、数値矛盾、主語束縛を検証。
- 分解・多セッション: 比較/集計質問を alternative/aspect に分解。session diversity は multi/count/alternative のみ
  round-robin（単一事実質問は global top-K）。`maxPerSessionSingle=3`, `maxPerSessionMulti=2`, `diversitySessionTarget=8`。
- ストレージ: chunk 単位 delta-varint 転置（重み 1 byte 量子化）、int8 chunk centroid、gzip chunk、冗長索引削除。
- テスト: `Stage1TestSuite`（24 件、`InMemoryStore`/`JdbcSqliteStore` 両方）を Stage 2 でも 24/24 通過。
  レイテンシ smoke は 8 回のウォームアップ後に p95 19–23 ms。

## 3. 評価設計（train / tune / final の分離）

| 役割 | データ | 使途 |
|---|---|---|
| dev (train/tune) | constructed EN/JA dev（43 queries/lang、seed 7101/7102）; LoCoMo conv-26/30（304 QA） | 設計・ablation・reranker 学習・閾値凍結の確認 |
| final test（1 回） | constructed EN/JA test（seed 9203/9204、disjoint vocab） | 凍結後の最終評価。hiragana fallback バグ修正後に 1 回再実行（閾値/重みは不変、開示済み） |
| held-out public | LoCoMo 残り 8 会話（conv-41..44,47..50、1682 QA） | 凍結設定で 1 回だけ実行 |
| public zero-shot | LongMemEval oracle / S cleaned（MIT） | チューニングなしの公開評価・診断 |
| 比較 | Stage 7 v4（pinned commit `3c7b1140…`）+ 共通 hold-schema 212 件 | 棄権/grounding 比較 |
| capacity/stress | CapacityBenchmark 100k（seed 42）、SyntheticBenchmark 100k（seed 42、730 日） | 容量・削除・回帰・latency。seed 42 は synthetic dev seed であり未見 hold-out ではない |

- Reranker: `scripts/train_reranker.py` が `results/reranker/dev_features.jsonl`（constructed dev のみ）で学習。
  凍結重み `results/reranker/stage2_reranker_weights.json` を `-Ds2.reranker=…` で全最終評価に適用。
- LoCoMo は caption (`blip_caption`) を `[shared image caption: …]` としてターンに付加（データセットの一部）。
- 詳細: `RESEARCH_PLAN.md`, `DATA_LEAKAGE_AUDIT.md`, `REPRODUCE.md`。

## 4. 最終結果サマリ（全表は `results/RESULTS_TABLES.md`）

### 4.1 目標スコアカード（machine eval）

| 目標 | 基準 | constructed dev (EN/JA) | constructed test (EN/JA) | 公開・スケール開示 |
|---|---:|---:|---:|---|
| Session hit@10 | ≥ .97 | 1.000（gold evidence 取得＝gold session 取得） | 1.000 | LoCoMo dev .710 / held-out **.626**; LME oracle .752 / S cleaned 0.830; B0 S .960 |
| Evidence hit@10 | ≥ .90 | 1.000 / 1.000 | 1.000 / 1.000 | LoCoMo exact .532→**.474**（neighbour .674→.585）; LME oracle .718 / S cleaned 0.788 |
| 不十分情報の棄権 recall | ≥ .80 | 1.000 / 1.000 | **.950 / .900** | LoCoMo adversarial .408→.563; LME oracle .833 / S cleaned 0.600 |
| Over-abstention | ≤ .05 | 0.000 / 0.000 | 0.000 / 0.000 | LoCoMo dev **.262** / held-out **.328**; LME oracle .211 / S cleaned 0.121 |
| Multi-session coverage（all gold sessions@10） | ≥ .85 | 1.000 / 1.000 | 1.000 / 1.000 | LoCoMo dev .268 / held-out .229; LME all-answer-sessions oracle .660 / S cleaned 0.760 |
| Search p95 | ≤ 50 ms | 20.6 / 25.7 ms | 20.1 / 24.4 ms | LoCoMo dev 20.2 / held-out 24.4; LME oracle 14.9 / S cleaned 37.78; **synthetic 100k 252 ms default / 81 ms capacity profile（未達）** |
| 削除メモリ再出現 | 0 | 0 / 0（再起動後も 0） | 0 / 0 | synthetic 100k 0; capacity deletion/vacuum 0（削除マーカー DB 内 0） |

### 4.2 主要な数値

- **Constructed suite**: dev 1.000/0.000/1.000/1.000（EN/JA とも）。test: EN 1.000/0.000/**0.950**/1.000、JA
  1.000/0.000/**0.900**/1.000（順に evidence / over-abst / abstention recall / multi）。p95 20–26 ms。
- **Ablations（constructed dev）**: `no_synonyms` EN evidence .826・over-abst .174、`no_morphology` JA evidence .609・
  over-abst .391・multi .60、`no_decomposition` 両言語 .913・multi .60、`legacy_all_off` .913/over .087/abstain .45–.50/multi .80、
  `no_grounding_no_gate` abstain 0–.05、`grounding_relaxed` abstain .95。詳細は RESULTS_TABLES §2。
- **LoCoMo**:
  - dev（conv-26/30、304 QA）: exact evidence .532、neighbour .674、session .710、multi-all .268、over-abst .262、
    adversarial recall .408、p50/p95 9.7/20.2 ms。
  - held-out（8 会話、1682 QA、1 回）: exact .474、neighbour .585、session .626、multi-all .229、over-abst .328、
    adversarial recall .563、p50/p95 11.1/24.4 ms。dev→held-out で over-abst は悪化（+.066）、adversarial recall は改善（+.154）。
  - ablations（dev）: full .532 > convex .498 > bm25_only .489 > rrf_no_rerank/no_reranker .438 > no_stemming .433 >
    vector_only .300（exact）。no_grounding_no_gate .687 / session .935 / adv recall 0.000。
    grounding_relaxed .562 / session .749 / adv recall .296。
- **LongMemEval**（zero-shot、weights 凍結）:
  - oracle: Stage 2 session .752 / evidence .718 / all-sessions .660 / abstain recall .833 / over-abst .211 / p95 14.9 ms。
    B0: .996 / .922 / .968 / .000 / .004。Stage 1: .938 / .774 / .812 / .100 / .060。
  - S cleaned: Stage 2 session 0.830 / evidence 0.788 / all-answer-sessions 0.760 /
    KU latest 0.859 / abstain recall 0.600 / over-abst 0.121 / p95 37.78 ms。
    B0: .960 / .842 / .828 / .987 / .000 / .004。Stage 1: .928 / .774 / .776 / .962 / .000 / .009。
- **Capacity 100k**: legacy_stage1 116.89 MB（4.42M postings）; delta 22.79 MB; FTS5 84.14 MB; chunk32 32.80 MB;
  chunk64 25.59 MB; chunk128 24.29 MB。deletion reclamation: 3.50 MB → VACUUM 1.99 MB、削除マーカー 0、再出現 0。
- **Synthetic 100k（seed 42, 730 日）**: frozen default important recall 1.000 / false memory 0 / stale 0 / deleted 0 /
  abstain 1.000 / DB 40.9 MB / heap 214 MB / p50 79 ms / **p95 252 ms**。capacity profile chunk64: 同じ品質で
  DB 42.9 MB / heap 183 MB / p50 56 ms / **p95 81 ms**。chunk32 profile は p95 124.6 ms・important 190/191・order-pair .8 で不採用。
- **Stage 7 v4 比較**: Stage 2 answerable answered/evidence/correct = 1.000、reject abstain recall/macro = 1.000。
  Stage 7 v4 = .977/.977/.977、.992/.994（dev は両者 1.0、test で v4 が .9545/.9839）。

## 5. わかったこと（分析・知見）

1. **Grounding は constructed では有効だが、実会話では精度・再現率のトレードオフが厳しい**。閾値を緩めると
   LoCoMo の answerable evidence は .532→.562（.45）と上がるが adversarial recall は .408→.296 に落ちる。
   実会話の adversarial は主語入替（同じ発話者だが話題の人物が逆）が多く、局所的な語彙 coverage では分離できない。
2. **LoCoMo の exact evidence 指標は注釈の隣接性で過小評価される**。caption ターンや隣接返答が gold `dia_id` で、
   実際の回答文は ±1–2 ターンにある。neighbour ±2 hit は exact より +.11〜+.14 高い（dev .674 vs .532、
   held-out .585 vs .474）。評価指標として exact と neighbour を分離して開示する必要がある。
3. **Reranker と stemming は LoCoMo で効く**（exact +.094 / +.099）。一方で hashed 埋め込み単独（vector_only .300）は弱く、
   BM25 + stem + synonym + 軽量 reranker の組み合わせが支配的。外部静的埋め込み（potion-128M）は dev で明確な改善なし。
4. **日本語は形態素チャネルが本質**（no_morphology で evidence .609 / over-abst .391）。ただしひらがなのみの名詞
   （うさぎ・なす）は漢字/カタカナ形態素の対象外で、test の abstention 取りこぼし 2 件の原因。全 hiragana チャネルを
   常時有効にすると助詞/活用語尾ノイズ（例 `みは`）で既存の preference recall を壊すため、強い focus 語がない場合のみの
   fallback に限定した（これで `今のコーヒーの好みは？` 回帰は解消、`うさぎの名前を教えてください` 型は解決）。
5. **容量と latency のトレードオフ**。chunk 単位圧縮で DB は 116.9 → 24–33 MB になるが、cold 検索が chunk 全体
   （最大 10×128 レコード）を再水和して profile を作り直すため、100k で p95 が 252 ms に悪化。chunk64・4 chunk 上限・
   hot384 で 81 ms まで短縮できるが 50 ms 未達。per-record profile のチャンク内永続化 or 2 段絞り込みが必要。
6. **B0 は依然強い**。LongMemEval では B0 が retrieval（session .96/.996）で Stage 2 を大きく上回る。Stage 2 の価値は
   abstention recall（.833 oracle）と更新/削除/正しさの一貫性・容量であり、retrieval 品質そのものではない。
7. **synthetic 100k の品質は崩れていない**（important 1.0、false memory 0、stale 0、deleted 0）が、latency と
   heap/RSS（214 MB / 878 MB、JVM -Xmx2000m）は Android では要実測・要チューニング。

## 6. 採用候補・不採用候補・提言

### 採用候補（条件付き）
- **`GroundingVerifier` + `QueryAnalysis` の棄権/検証層**（安全側 UX: 不確実なら棄権して質問する）。constructed で
  高精度、LongMemEval oracle で abstention recall .833。ただし実会話の over-abstention が 21–33% あるため、
  そのままユーザーに「記憶なし」と返すのではなく、棄権理由（`grounding:insufficient_focus_coverage` 等）を
  ログ・UI に出し、閾値はアプリのリスク選好で調整する（dev/test で再評価）。
- **独立ライブラリ API と 24 回帰テスト**（slot 更新・訂正・AI 推測拒否・削除連鎖・privacy・reopen 一貫性）。
- **Compact chunk storage**（chunk64 既定候補、24–26 MB/100k、削除 vacuum 回収）。ただし latency 対策（§5）と
  Android `MemoryStore` 実装が前提。
- **Reranker 凍結重み**（小さい JSON、dev のみ学習）。LoCoMo で有意な改善（+.094 evidence）。再学習時は dev/test 分離を維持。
- **多言語検索設定**（stemming + JP morphology + synonyms + decomposition）は dev ablation で根拠あり。

### 不採用（現時点）
- **100k で frozen default のままの端末展開**（p95 252 ms、RSS 878 MB は Android 非現実的）。容量プロファイルでも 81 ms で未達。
- **外部静的埋め込みモデル（potion-128M 等）を標準依存にすること**（512 MB、dev で改善明確でなく、ライセンス再確認も必要）。
- **grounding 閾値の全体的緩和**（adversarial recall 崩壊、constructed abstention recall 低下）。
- **hiragana ビッグラムの常時追加**（preference recall 回帰）。
- **Stage 1 互換の row postings を残すこと**（容量 116.9 MB、100 MB 超）。

### Android 統合への提言（詳細は `ANDROID_INTEGRATION_SPEC.md`）
1. `MemoryStore` の Android SQLite アダプタを実装し、24 回帰テスト＋新規 contract test を端末で通す。
2. 100k アーカイブで DB サイズ・p95・heap/RSS・コールドスタートを実測。p95 50 ms 未達なら本レポートの chunk64
   容量プロファイルまたは追加最適化（profile 永続化）を適用。
3. reranker 重み JSON を assets に同梱（約 1 KB）、grounding 閾値・棄権理由の UI 方針を決める。
4. Stage 1 DB からの自動移行は未実装。再取り込みまたは移行スクリプトを別途作成。
5. 実会話 grounding の改善（隣接ターン結合・主語解決）と人間評価（`HUMAN_EVALUATION_PROTOCOL.md`）を次の研究課題とする。

## 7. 成果物一覧

- コード: `java/src/dev/engawa/episodic/`（34 ファイル）、`java/test/.../Stage1TestSuite.java`（24 テスト）、
  `java/bench/.../`（`IndependentSuiteGenerator`, `IndependentSuiteBenchmark`, `LoCoMoBenchmark`, `SchemaHoldBenchmark`,
  `CapacityBenchmark`, `PublicBenchmark`, `SyntheticBenchmark`, `FileEmbeddingProvider`, `BaselineFlatArchive`,
  `SyntheticGenerator`, `BenchUtil`）。
- スクリプト: `scripts/prepare_locomo.py`, `prepare_longmemeval.py`, `prepare_public_books.py`,
  `encode_external_vectors.py`, `build_hold_schema_suite.py`, `compare_stage7_hold.py`, `train_reranker.py`,
  `summarize_results.py`, `update_checksums.py`。
- 結果: `results/RESULTS_TABLES.md`, `results/tables/*.csv`, `results/independent/`, `results/locomo/`,
  `results/public/`, `results/storage/`, `results/synthetic/`, `results/hold_comparison/`, `results/reranker/`,
  `results/logs/`。
- ドキュメント: `README.md`, `RESEARCH_PLAN.md`, `FINAL_REPORT.md`, `BENCHMARK_RESULTS.md`, `FAILURE_ANALYSIS.md`,
  `ANDROID_INTEGRATION_SPEC.md`, `REPRODUCE.md`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`,
  `HUMAN_EVALUATION_PROTOCOL.md`, `PROGRESS.md`, `RESEARCH_STATE.json`, `data/DATA_MANIFEST.json`, `SHA256SUMS.txt`。

## 8. コミットと検証

- `e8631af` — Add Stage 2 episodic memory library: semantic search, grounding, compact chunk storage
  （`java/src`, `java/test`, `java/bench`, `scripts`）
- `22e88cc` — Add Stage 2 evaluation results, capacity tables and frozen reranker weights
  （`results/`, `data/DATA_MANIFEST.json`）
- 本ドキュメント一式（`README.md`, `FINAL_REPORT.md`, `BENCHMARK_RESULTS.md`, `FAILURE_ANALYSIS.md`,
  `ANDROID_INTEGRATION_SPEC.md`, `REPRODUCE.md`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`,
  `HUMAN_EVALUATION_PROTOCOL.md`, `RESEARCH_PLAN.md`, `PROGRESS.md`, `RESEARCH_STATE.json`, `SHA256SUMS.txt`）を
  別コミットで追加し、`COMMIT_METADATA.json` に全コミットハッシュを記録。ブランチ `research/episodic-memory-stage2` を
  `origin` に push してリモートを検証（詳細は `COMMIT_METADATA.json` と最終報告）。

## 9. 既知の限界

- 人間評価なし（machine eval のみ）。construct suite は合成で dev は飽和（100%）。test も 1 クエリあたりの母数が小さく
  （23 answerable / 20 unanswerable per lang）、1 件の差が 4–5 ポイントになる。
- 日本語の実会話データは未評価（日本語は constructed と synthetic のみ。Stage 1 の青空文庫実テキスト評価は
  Stage 2 エンジンで未再実行）。char bigram は tokenizer に融合しており独立 ablation なし（`vector_only`・
  `no_morphology`・`no_jp_norm` で間接的にのみ観察）。
- 外部埋め込みは dev の probe のみ。埋め込みプロバイダ API は用意したが既定は pure-Java hashed embedding。
- Android 実機・エミュレータでの動作・性能・SQLite 互換性は未検証（デスクトップ JVM + sqlite-jdbc のみ）。
- 100k 検索 p95 は未達（§4–5）。capacity profile は override 実験であり Android 実測ではない。
- Stage 1 DB からの移行スクリプトなし。FTS5 は参照のみ。
