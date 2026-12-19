# EXTERNAL_TECH_ADOPTION_REPORT.md — 外部技術の調査・採用判断・Priority 1–6 統括

対象: `research/cognitive-intelligence-lab` 追加研究。既存 Engawa 研究・Android 本体 (`engawa/`)・`main` は未変更。すべて CPU 評価可能な範囲から着手し、GPU 向きはハンドオフへ分離。有料 API 0、個人データ 0、Astra 封印データなし、Stage 5 凍結蒸留モデル不使用。公開データ生ファイル・モデル重みは一時キャッシュのみで、リポジトリにはスクリプト・集計結果・監査文書のみ保存。

追加成果物:
- `EXTERNAL_TECH_ADOPTION_REPORT.md`（本ファイル）
- `GRAPH_MEMORY_REPORT.md`（Priority 1）
- `TRUTH_MAINTENANCE_REPORT.md`（Priority 2）
- `NARRATIVE_INTELLIGENCE_REPORT.md`（Priority 3）
- `EMOTION_APPRAISAL_REPORT.md`（Priority 4）
- `REVERSIBLE_ADAPTATION_REPORT.md`（Priority 5）
- `EXISTING_KNOWLEDGE_REPORT.md`, `KNOWLEDGE_ARCHITECTURE.md`, `KNOWLEDGE_BASE_COMPARISON.csv`（Priority 6 および既存知識統合の追加成果物）

---

## 0. 結論サマリ

| Priority | 採用した外部候補・参照 | 新規追加（既存研究との重複を除外） | 主な実測結果 | 採否 |
|---|---|---|---|---|
| P1 記憶連想・意味検索 | HippoRAG 型 Entity-Passage 二部グラフ、Personalized PageRank、Graphiti 型二時間軸、SQLite グラフ/語彙/ベクトル、RRF、Model2Vec potion、学習型 relevance predictor | 新規 `dev.engawa.cognitive.graph` 20 クラス。Stage 3 には entity-passage graph/PPR/RRF/SQLite graph は無かった。Stage3 は基準として維持 | 合成 test answerable session@10 **0.9286**（potion-base-8M primary; hash .9167）; 公開 LME S cleaned（**既閲覧**）full 500 は hash で session@10 **0.936** / evidence@10 **0.794** / all@10 .780 / KU latest **.9872** / stale .0128（Stage3 参考: .844/.780/.750/.9744/.0128）。temporal suite 41/41、unit 84/84、10k DB 14.32MB/p95 11.07ms、100k 150.36MB/146.58ms | **採用（条件付き）**。LME evidence は BM25-only .810 にわずかに劣り、100k は 50MB/50ms 未達。学習 abstention はドメイン間転移せず |
| P2 根拠維持型世界モデル | JTMS (Doyle 1979)、ATMS-lite (de Kleer 1986)、Event Calculus (Kowalski & Sergot 1986)、bi-temporal DB、Brier 予測台帳 | 新規 `dev.engawa.cognitive.truth`。既存 Dynamic World Model (`WorldModel`/`BeliefEngine`) は置換せず読み取り専用アダプタ | 合成 36 scenarios (dev/test 各18): full の retraction **1.0** / stale derived **0.0** / contradiction F1 1.0 / temporal 1.0 / Brier **0.0656**。no_derivation_reeval は retraction .0909/stale .9091、no_bitemporal は temporal .7429、naive overwrite は retraction .5455/Brier .25。tests 79 checks、既存 world 44/44 | **採用**。ATMS 環境ラベル・最小矛盾集合は未実装の簡略版、構造化イベント前提 |
| P3 物語理解 | 計算物語学・物語文法、Dramatis/plan-based suspense、narrative planning、人物ネットワーク | 新規 `dev.engawa.cognitive.narrative`。観測済み章のみから伏線/未解決の謎、目的/対立、tension proxy、予測台帳、証拠支持/反証、回収/修正を追跡 | 合成 6 stories / 59 chapters / 473 events: full の payoff F1 **1.0** / goal F1 **1.0** / conflict F1 **1.0** / revision F1 1.0 / evidence grounding 1.0 / tension Spearman **0.9818** / future leakage **0**、prefix checks 59/59。no_foreshadow は payoff F1 0、no_tension は ρ=0、bag baseline は payoff/goal/conflict 0・ρ=.525。tests 49 checks | **採用（参照実装）**。Dramatis の plan 探索そのものは再実装せず軽量な因果 proxy。合成テンプレ整合・人間 suspense 評定なし |
| P4 理解に基づく感情 | OCC/Appraisal Theory (Ortony, Clore & Collins 1988)、既存 Android `Appraisal`/`MiruEmotionDynamics` の研究用再実装 baseline | 新規 `dev.engawa.cognitive.emotion`。出来事の望ましさ、期待差、行為者性/規範、関係・共有履歴、伏線回収・予測的中/失敗から OCC 感情強度・valence/arousal を計算 | 合成 30 scenarios: full OCC dominant accuracy **1.0 (30/30)**、top-2 1.0、intensity MAE **.0190**、expectation 9/9、relationship 6/6、history 4/4、foreshadow/prediction 9/9。ablation は accuracy .667–.933 / MAE .022–.110。legacy Miru cue baseline accuracy **.2333 (7/30)**、MAE .2468。tests 92 checks、既存 AdaptationTest 96/96 | **採用（参照実装 + Android mapping spec）**。ラベルは OCC から設計した design label で人間評定ではない。Android 未変更、`android_mapping.json` に 8 カテゴリ・8 優先ルール等を定義 |
| P5 可逆的な個人適応 | Event Sourcing パターン、既存 `PersonalAdaptation` の 8 戦略（Bayesian/EMA/ADWIN/LinUCB/DLTS 等） | 新規 `EventSourcedAdaptation`。既存 `PersonalAdaptation.java` は未変更 | 合成 16 users × 80 events（1,280 events、176 crash probes、1,296 virtual days）: full は再起動 state equal **1.0** / top1 agree 1.0 / rollback **1.0** / deletion revival **0/144** / silence-applied **0**。snapshot_only_no_journal は state eq .0909・revival 16/144、no_rollback は rollback 0、no_tombstone は revival 144/144。全 8 戦略で full 1.0。journal 369.33 B/event、recovery p95 7,897.9 µs。tests 62 checks | **採用**。合成ストリームのみ。沈黙・無反応は全ポリシーで学習適用 0。短ログでは snapshot 復元が journal 全検証のため約 1.023× で速度優位なし（正直に記載） |
| P6 既存知識の活用 | ATOMIC2020、ConceptNet 5.7、日本語 WordNet 2.1、Wikidata、CommonsenseQA、potion 埋め込み、dslim DistilBERT-NER、spaCy、Janome、F-Coref | 新規 `knowledge/extkb`（5 層知識、出所/有効期間、仮説 log-odds、防火壁、予算内蒸留 CompactKB）と `knowledge/bench` 評価群 | 合成: 層分離 1.0（混線 .2）、仮説 top1/revision 1.0・unknown false assertion 0、統合防御 safe 理解 1.0・spoiler 0（防火壁なし spoiler 1.0）。実測: potion-multi 合成 R@1 .7344 vs hash .4375、potion8M CSQA 37.84% (ConceptNet 無差別展開 29.65% へ悪化)、dslim WikiANN F1 .4415 vs regex .0513、F-Coref .6406 vs rule .125、Janome 境界 F1 .9502 vs char .7707 + WordNet paraphrase R@1 .25→.60。予算 1/5/10/25/50MB 保持 .020/.193/.353/.660/1.0（50MB で 40.852MB 飽和、cold p95 40.65→747ms の負の結果）。Wikidata 109 facts/3.7KB、build 10 calls、local call 93.29% 削減 | **条件付き採用**。既存 pretrained/NER/coref/Janome/資源は優位性に応じ採用、独自再実装せず。ATOMIC 生転移 F1 ~.04・CSQA 展開悪化・CompactKB cold 遅延を明記 |

---

## 1. 既存 Engawa 研究との重複確認（再発見を新規成果として報告しない）

既存ブランチ・既存成果物を確認し、以下は**既存機能**として扱い、今回の新規実装・成果として主張しない。

- **Stage 1/2/3**: episodic memory の BM25、session aggregation、verifier abstention、compact cold store、SQLite blob store、Stage 3 の synthetic independent suite / LME S cleaned 評価（session .844 / evidence .780 / reject .300 / over .130、100k 15.78MB/7.87ms 等）。今回 Stage3 本体・既存結果・既存レポートは未変更。
- **Dynamic World Model**: structured event の Bayesian belief、evidence lineage、retraction、予測・伏線・因果候補（`WORLD_MODEL_REPORT.md`）。今回の TMS/Event Calculus/prediction ledger はその上に追加し、WorldModel を fork しない。
- **PersonalAdaptation**: Rule/Bayesian/confidence-weighted/EMA/time-decay/ADWIN 風/LinUCB/DLTS と Controller（`PERSONAL_ADAPTATION_REPORT.md`）。今回の event sourcing は新規クラスで接続し、既存 8 戦略・96 tests を維持。
- **Android 既存感情**: `Appraisal.java`（既存印象参照・8 感情）、`MiruEmotionDynamics.java`（valence/arousal 慣性+減衰）、`EmotionContinuity.java`（10 次元連続感情）、`Mood.java`。今回の OCC 評価エンジンは研究用参照実装であり、`LegacyMiruBaseline` は既存ソースの研究用再実装。Android 本体は未変更。
- **既存研究の未見評価データ**: 保護。新規合成 dev/test は別 seed・別データ、公開 LME S cleaned は「既閲覧・未見 holdout ではない」と全レポートで明示。

---

## 2. 外部候補の一次情報・ライセンス・採用判断（分野横断）

### 2.1 知識・NLP モデル/資源

| 候補 | 一次情報（確認元） | ライセンス（カード/配布元で確認） | 実測/採用判断 |
|---|---|---|---|
| ConceptNet 5.7 | conceptnet.io; HF `conceptnet5/conceptnet5` rev `075e1c60`; 公式 assertions 5.7.0 | 公式 **CC BY-SA 4.0**、HF カード cc-by-4.0（差異を記録） | en/ja 部分蒸留のみ採用。34M 生全量・無差別展開は不採用。CSQA で既存 potion を -8.19pt 悪化 |
| ATOMIC2020 (v4) | Sap et al. AAAI 2019; 公式 tgz（sha256 `f2277994…`） | **CC-BY-4.0** | train 蒸留（577,691 関係）を prior schema として採用。公開 test nearest macro-F1 .036–.042 と低く、生検索の限界を明記 |
| Japanese WordNet 2.1 | bond-lab/wnja v2.1; NICT license.txt | **WordNet-style permissive (NICT/BSD-like)** | 同義語・定義・関係を蒸留採用。paraphrase R@1 .25→.60 |
| Wikidata | 公式 `wbsearchentities`/`wbgetentities` API | **CC0-1.0** | 8 作品 109 facts の固定スナップショット採用。フルダンプ不採用 |
| CommonsenseQA | Talmor et al. NAACL 2019; HF `tau/commonsense_qa` rev `94630fe3` | **MIT**（HF カード） | 評価専用。生データ非コミット |
| WikiANN (en) | Pan et al. ACL 2017; HF `unimelb-nlp/wikiann` | **カード上 unknown** | 評価専用、再配布しない |
| potion-multilingual-128M | `minishlab/potion-multilingual-128M` rev `73908c34`; weights sha256 `14b5eb39…`; Model2Vec | **MIT** | 既存埋め込みとして採用。合成 R@1 .7344（EN .80/JA .625）。512.4MB 重みで端末常駐非現実的、サーバ/オフライン向き |
| potion-base-8M | `minishlab/potion-base-8M` rev `bf8b0566`; sha256 `f65d0f32…` | **MIT** | 英語軽量候補として採用。31.1MB、合成 EN R@1 .825、CSQA 37.84%。int8 化は約 16MB 見込みだが品質未実測 |
| dslim/distilbert-NER | HF `dslim/distilbert-NER` rev `dfa2838a`; 65.2M params | **Apache-2.0** | 既存 NER 採用（合成 F1 .9158、WikiANN strict .4415）。英語のみ・260.8MB で端末は量子化/ONNX 必須 |
| spaCy en_core_web_sm 3.8.0 | Explosion; spaCy 3.8.21 | **MIT** | 軽量 NER（WikiANN .3887）+ 依存関係抽出（合成 RE .7917）として採用。Python ツール/サーバ向け、Android 非実用的 |
| Janome 0.5.3 | mocobeta/janome; Python package 0.5.3 | **Apache-2.0** | 日本語境界 F1 .9502 vs char .7707 で採用候補。展開 268.9MB（sysdic 256.3MB）で予算次第。Java 移植は純 Java だが端末実測なし |
| F-Coref (`biu-nlp/f-coref`) | Otmazgin et al. 2022; HF rev `e91dfff1`; fastcoref 2.1.6 | **MIT** | 共参照 .6406 vs rule .125。362.2MB 重み・英語・CPU 67.5ms/doc のためオフライン/ハンドオフ採用、端末不採用 |
| 独自 regex / char / hash | 本ラボ | lab code | 既存が優位な領域では主採用せず、狭域フォールバック・極小予算用のみ |

### 2.2 知識ベース・検索・アーキテクチャ技術

| 候補 | 一次情報/学術参照 | 本ラボでの扱い | 採用判断 |
|---|---|---|---|
| RAG | Lewis et al., NeurIPS 2020 | 既存 Stage3 / BM25 / 意味検索の対照、API 政策シミュレーション | baseline 維持。end-to-end LLM 生成は有料 API 制約で未実施 |
| GraphRAG / KG | Edge et al., 2024 (GraphRAG); 一般知識グラフ | SQLite graph/vocab/vector + entity-passage PPR + RRF の検索層を実装 | 検索層は採用。LLM による global summarization/OpenIE は GPU handoff |
| HippoRAG | Gutiérrez et al., 2024 (arXiv:2405.14831) | Entity-Passage 二部グラフ + Personalized PageRank を新規 Java 実装。コード流用なし | 採用（軽量ヒューリスティック entity 抽出で近似、LLM OpenIE なし） |
| Personalized PageRank | Page et al., 1999; Jeh & Widom, 2003 | CSR 隣接上の sparse power iteration（alpha=.5, maxIter=20, tol=1e-4） | 採用。合成 test PPR-only answerable session@10 1.0、potion dense+PPR RRF .9286 |
| Graphiti / Zep | Rasmussen et al., 2025 (arXiv:2501.13956); Zep/Graphiti 概念 | event time=`valid_from/to` と ingestion time=`created/invalidated/expired/superseded/deleted` の列レベル bi-temporal、supersede/rollback/tombstone | 意味論のみ採用。Graphiti 本体（Neo4j/LLM 矛盾解決/edge invalidation 伝播）は未採用 |
| SQLite グラフ・語彙・ベクトル索引 | SQLite 3; sqlite-jdbc 3.46.1.3（Apache-2.0）、slf4j 2.0.16（MIT） | テスト/ベンチのみ JDBC、Android は android.database.sqlite へ差替え設計。`SqliteGraphStore` + `GraphIndex` | 採用。10k 14.32MB/p95 11.07ms、100k 150.36MB/146.58ms。Android 実機未検証 |
| RRF | Cormack et al., SIGIR 2009 | `score = Σ w_i/(k+rank_i)`, k=60、BM25/dense/PPR/recency 融合 | 採用。重みは合成 dev のみで選択（ppr=3） |
| 学習型 relevance / abstention | ロジスティック回帰（自前実装） | dev 学習→test/holdout。Stage3 ミラー fixed gate と比較 | 合成 test では learned recall .85 vs fixed .50。**LME では cross-domain 転移せず recall 0.0**、in-domain でも fixed と同等で過剰棄却増。条件付き・現状 LME では不採用 |
| 二時間軸・判断 | Snodgrass & Ahn 1986; Jensen & Snodgrass 1999 | P1 GraphMemory と P2 EventCalculusLayer の両方で valid/recorded time を分離 | 採用。temporal validation 41/41、予測・訂正履歴を保持 |

### 2.3 推論・物語・感情・適応の学術参照

| 分野 | 参照 | 実装への反映 | 注意 |
|---|---|---|---|
| JTMS / ATMS | Doyle 1979; de Kleer 1986; Forbus & de Kleer 1993 | `TruthMaintenanceEngine`: provenance 不変、support/out justification、fixpoint、alternative group、exclusive pair、矛盾 | ATMS の環境ラベル/最小矛盾集合は持たない ATMS-lite、同期 fixpoint 近似 |
| Event Calculus | Kowalski & Sergot 1986; McCarthy & Hayes 1969 | `EventCalculusLayer`: initiate/terminate/inertia、eventTime と recordedTime、holdsAt(fluent,eventTime,asKnownAt)、retroactive correction | 離散・boolean fluent・全順序イベントの簡略版 |
| 予測・校正 | Brier 1950 | `PredictionLedger`: 原始予測不変保存、hit/miss/open、Brier、証拠訂正後再スコア | Murphy 分解/ECE 未実装 |
| 物語論 | Propp; Bremond; Genette; Sternberg; Mani 2013/2014 | mystery/foreshadow、anachrony 的 payoff、goal/conflict、tension proxy、prediction revision | 生テキスト読解ではなく構造化イベント入力 |
| Suspense / narrative planning | Cheong & Young 2006; O'Neill & Riedl 2014 (Dramatis); Riedl & Young 2006; Ware & Young 2011 (CPOCL) | tension は open mystery/unresolved foreshadow/active conflict/blocked goal/recent surprise の線形和 proxy | Dramatis の plan 探索・perceived likelihood は再実装せず、将来 handoff |
| 人物ネットワーク | Elson, Dames & McKeown 2010 | goal conflict pair と観測イベントの共起ベース | 自然言語からの人物関係抽出は未実装 |
| OCC / Appraisal | Ortony, Clore & Collins 1988; appraisal theory | `OccAppraisalEngine`: desirability, expectation, agency, norm, relationship/person evaluation, shared history, foreshadow/prediction signals → OCC 17 感情 + valence/arousal + decay | 設計ラベルのみ、人間評定なし。既存 Android `Appraisal`/`Miru` は未変更 |
| 可逆適応 | Event Sourcing (Fowler 2005); 既存 `PersonalAdaptation` | append-only journal + checksum + snapshot + replay + tombstone/correction/rollback/pause/erase | 合成マルチユーザー、単一プロセス・単一スレッド、実個人データなし |

---

## 3. Priority 別の詳細（CPU 評価結果と限界）

### 3.1 Priority 1 — 記憶の連想・意味検索（`GRAPH_MEMORY_REPORT.md`）

既存 Stage 1/2/3 は置換せず基準として維持し、新規 `dev.engawa.cognitive.graph` を追加した。

- **実装**: SQLite スキーマ（passages/entities/mentions/edges/vocabulary/BM25/embeddings/bi-temporal 列）、`GraphIndex`（ストア非依存 snapshot）、BM25 + dense cosine（hash d128、i8 量子化対応、TSV 外部埋め込み）+ PPR（entity-passage 二部グラフ）+ RRF、temporal query（latest/as-of-event/as-known-at）、supersede/invalidate/delete(tombstone)/rollback、学習 relevance predictor（dev 学習）と Stage3 ミラー fixed gate。
- **合成テスト** (`engawa_graph_synthetic_v1`: dev 79 / test 104 / holdout 54、9,710 passages、dev-holdout 語彙重複 0、unit 84 checks、temporal 41/41):
  - primary `bm25_dense_ppr`（PPR w=3, k=60, dev 選択）: hash baseline で answerable session@10 **.9167**、evidence@10 **.7308**、multi-session evidence recall@10 **1.0**、KU latest 1.0/stale 0.0、holdout answerable session@10 .9762。
  - **potion-base-8M 外部埋め込み追試** (`results/graph/graph_memory_potion_eval.json`, 237 items): dense-only answerable session@10 **0.7976** vs hash .6905、evidence@10 .7738 vs .6905。primary `bm25_dense_ppr` は **0.9286**（evidence@10 **0.9048**）vs hash **0.9167**（evidence@10 **0.9048**）、PPR-only 1.0。既存 pretrained 埋め込みは dense を明確に改善、PPR が支配的な合成では end-to-end 改善は小さい。
  - abstention (dev-trained): learned test recall .85 / over .0119 / balanced .9190 vs fixed gate .50/.0119/.7440; holdout learned 1.0/.119/.9405 vs .50/.119/.6905。合成では学習型が有効。
- **公開 LongMemEval S cleaned**（**既閲覧、未見 holdout ではない**; full n=500、246,738 passages / 23,867 sessions; 実行時に外部 TSV が無く **hash embeddings** で評価）:
  - primary: session@10 **0.936**、all_sessions@10 .780、evidence@10 **0.794**、evidence recall .6727、multi-session sessions@10 .7368 / evidence recall .6147、KU latest **.9872** / stale .0128。
  - BM25-only: session@10 .936、session@1 .838、evidence@10 **.810**、evidence recall .6896、all@10 .770、KU latest .9615 / stale .0385。**hybrid は BM25 を evidence でわずかに下回る**。Stage3 参考（.844/.780/.750/.9744/.0128）に対し session/all/KU は上回るが、定義の異なる別エンジン比較である。
  - LME abstention: Stage3 ミラー fixed gate recall .3667 / over .1532。合成 dev 学習 predictor の LME cross-domain は recall 0.0 / over .0255 で失敗。LME dev/test-half in-domain 学習でも recall .3636/over .2119 と fixed（.3636/.1059）を上回らない。**学習型 abstention は LME では採用しない**。
  - リソース: query-only p95 **6.30ms**（p50 3.42ms）、SQLite snapshot load p95 112.76ms、combined p95 118.02ms。LME は質問ごとに一時 SQLite を作るため load が支配的。
- **スケーリング（合成 SQLite、hash d64）**: 10k build 1,786ms / DB **14.32MB** / load 469ms / query p95 **11.07ms** / heap +10.5MB。100k build 16,737ms（0.1674ms/passage）/ DB **150.36MB** / load 5.35s / snapshot heap +106.2MB / RSS +383.8MB / query p95 **146.58ms**（PPR 130.43ms）。i8 化で 10k DB 14.32→12.39MB（0.8647×、品質影響未計測）。
- **限界**: LME は既閲覧、full 500 は hash のみで pretrained dense の公開データ効果は未検証。100k は 50MB/50ms 目標未達。entity 抽出はヒューリスティックで LLM OpenIE/NER ではない。Android 実機 SQLite/永続 DB は未検証。

### 3.2 Priority 2 — 根拠維持型世界モデル（`TRUTH_MAINTENANCE_REPORT.md`）

- **実装**: `TruthMaintenanceEngine`（provenance immutable、observed/derived/assumed、support/out-justification、fixpoint 再評価、矛盾検出・解消、version history、alternative group・exclusive pair）、`EventCalculusLayer`（eventTime/recordedTime、initiate/terminate、inertia、retroactive insertion/retraction、belief history）、`PredictionLedger`（予測不変保存、hit/miss/open、Brier、証拠訂正後再スコア）、`WorldModelTruthAdapter`（既存 `Ev`/`WorldModel` を読み取り専用変換）。
- **結果**（合成 36 scenarios, dev 18/test 18, seeds 4201/4202, `results/truth/truth_eval.json`）:
  - full: retraction correctness **1.0**、stale derived **0.0**、alternative retention 1.0、contradiction F1 1.0 / resolution 1.0、bi-temporal/temporal query 1.0、history 1.0、prediction Brier **0.0656**（dev .0653/test .0660）、provenance 1.0（observed 誤ラベル 0）。tests **79 checks all pass**、既存 WorldModel `TestSuite` 44/44 無変更。
  - ablations: no_derivation_reeval retraction **.0909**/stale **.9091**/ctr resolution 0；no_alt_hypotheses alternative .3333；no_bitemporal temporal .7429/history 0；no_prediction_ledger Brier .25；naive overwrite retraction .5455/stale .4545/alt .6667/ctr 0/prov 誤ラベル 1.0/Brier .25。
- **限界**: 合成 36 ケース、ATMS の完全環境ラベル・最小矛盾集合なし、boolean fluent・全順序 simplified Event Calculus、矛盾は宣言された排他関係/明示的 out-justification のみ。既存 `CognitiveArchitecture` への配線・永続化 API は未接続。

### 3.3 Priority 3 — 物語理解（`NARRATIVE_INTELLIGENCE_REPORT.md`）

- **実装**: `NarrativeEngine`（`NarrativeConfig`, `NarrativeEvent` 等）が `beginChapter → observe → endChapter` の観測済み章のみを処理。伏線・未解決 mystery（導入章、cue、open/resolved、payoff evidence link）、明示/推論 goal（active/blocked/achieved/abandoned）と conflict、chapter ごとの因果的 tension proxy、予測台帳（支持/反証 evidence、status、Brier、revision、履歴保存）、snapshot。
- **結果**（合成 6 stories, dev 3 seeds 8101–8103 / test 3 seeds 8201–8203, 59 chapters, 473 events, `results/narrative/narrative_eval.json`）:
  - full: payoff precision/recall/F1 **1.0/1.0/1.0**、goal F1 **1.0**/accuracy 1.0、conflict F1 **1.0**、prediction revision F1 **1.0**、evidence grounding **1.0**、tension Spearman **ρ=0.9818**（dev .9879 / test .9758）、future-info leakage **0**（59 prefix checks/variant mismatch 0）。prediction resolved 260 / open 42、hit rate .1154、Brier **.0877**（original .0977; revision で .010 改善）。
  - ablations: no_foreshadow_tracker payoff F1 0 / resolved 204; no_goal_conflict_tracker goal/conflict F1 0; no_evidence_linked_prediction_revision revision F1 0; no_tension_model ρ=0; bag_of_events_baseline payoff/goal/conflict 0・ρ=.5247。tests **49 checks all pass**。
- **限界**: 合成テンプレート整合で 1.0 は generator schema への適合。ground-truth tension は engine 式と異なる重みの合成潜在系列で人間 suspense 評定ではない。予測 deadline 2 章固定で hit rate は低い（.1154）。ablation で対象予測が減るため Brier の単純比較は注意。構造化入力のみ、`CognitiveArchitecture` 未配線、永続化なし。

### 3.4 Priority 4 — 理解に基づく感情（`EMOTION_APPRAISAL_REPORT.md`）

- **実装**: `dev.engawa.cognitive.emotion`: `AppraisalInput`, `EmotionReading`, `EmotionModel`, `OccAppraisalEngine`, `LegacyMiruBaseline`（既存 Android `MiruEmotionDynamics` 等の研究用再実装、read-only 参照）、`AndroidExpressionMapper`。OCC 17 感情（joy/distress, hope/fear, satisfaction/disappointment, relief/fear_confirmed, gratitude/anger, pride/shame, admiration/reproach, love/hate, surprise）+ valence/arousal + decay。事実・確信度は変更しない。
- **結果**（合成 30 scenarios、6 カテゴリ、`results/emotion/emotion_eval.json`）:

| model | dominant acc | top-2 | intensity MAE | expectation probe | relationship probe | history probe | foreshadow/pred probe |
|---|---:|---:|---:|---:|---:|---:|---:|
| **full OCC** | **1.0000 (30/30)** | **1.0000** | **0.0190** | 9/9 | 6/6 | 4/4 | 9/9 |
| no expectation contrast | .7333 | .7333 | .0724 | 1/9 | 5/6 | 4/4 | 9/9 |
| no relationship | .9333 | .9333 | .0589 | 9/9 | 0/6 | 1/4 | 9/9 |
| no shared history | 1.0000 | 1.0000 | .0220 | 9/9 | 6/6 | 1/4 | 9/9 |
| no foreshadow/prediction | .6667 | .6667 | .1099 | 9/9 | 6/6 | 4/4 | 0/9 |
| legacy Miru cue baseline | **.2333 (7/30)** | .2333 | .2468 | 3/9 | 1/6 | 0/4 | 0/9 |

  - 全モデル decay test pass。full latency 31.42 µs/appraise vs legacy 11.76 µs（JVM 単発、変動あり）。tests **92 checks all pass**、既存 AdaptationTest 96/96 無変更。
  - Android mapping (`results/emotion/android_mapping.json`): 8 カテゴリ・8 優先順位ルール・cooldown。30 scenarios で fallback 7 件（低 confidence/neutral 等）。`surprised_flinch` はスイートで 0 発火（別テストで発火確認）。既存 Mood/Appraisal/MiruEmotionDynamics への接続点は仕様のみでアプリ未変更。
- **限界**: 設計ラベル（OCC 式から構築）で人間 ground truth ではない。実ユーザー・実会話なし。感情は事実を変更しない設計をテストしたが、Android 実機アニメーションは未検証。

### 3.5 Priority 5 — 可逆的な個人適応（`REVERSIBLE_ADAPTATION_REPORT.md`）

- **実装**: `EventSourcedAdaptation.java`（既存 `PersonalAdaptation.java` 未変更）。append-only journal + checksum、sequence、observe/correct/delete(explicit/domain/value/event)/set-clear explicit/pause/resume/erase/rollback、snapshots、決定的 replay、8 戦略互換。非response/silence は学習に入れず ignored count のみ。
- **結果**（合成 16 users × 80 events = 1,280、176 crash probes / 704 queries、1,296 virtual days、全 8 戦略カバレッジ、`results/reversible/reversible_adaptation_eval.json`）:

| policy | state equivalence | top1 agreement | rollback acc | deletion revival | silence applied |
|---|---:|---:|---:|---:|---:|
| **full_event_sourced** | **1.0000** | **1.0000** | **1.0000** | **0/144** | **0** |
| no_snapshot_replay | 1.0000 | 1.0000 | 1.0000 | 0/144 | 0 |
| snapshot_only_no_journal | 0.0909 | 0.7855 | 0.0000 | 16/144 | 0 |
| no_rollback | 0.7273 | 0.9318 | 0.0000 | 0/144 | 0 |
| no_tombstone_deletion | 0.1818 | 0.8409 | 0.0000 | **144/144** | 0 |

  - full: journal 369.33 bytes/event、snapshot 平均 5,837 bytes、recovery mean 3,987.8 µs / p95 7,897.9 µs。全 8 戦略で state eq/rollback 1.0、revival 0、silence 0。truth が無視した nonresponse 合計 93 件は全ポリシー学習適用 0。tests **62 checks all pass**。
  - compaction probe（721 events・60 削除）: snapshot ledger 600 ops、replay 12,666.03 µs vs snapshot 12,382.18 µs（1.023×）。
- **限界**: 合成のみ・実個人データなし。短ログでは snapshot 復元が journal 全体検証 O(N) のため journal-only より遅く、compaction 速度利点も約 1.02×。snapshot の価値は ledger 圧縮と tail 再生の有界性。単一プロセス・単一スレッド。`delete_event` は observe/sample/explicit 対象。実 Android 永続化アダプタ未実装。

### 3.6 Priority 6 — 既存知識の活用（`EXISTING_KNOWLEDGE_REPORT.md`）

要点は §0 P6 と本レポート §2.1 のとおり。詳細評価・11 軸スコアカード・悪化結果・予算表は `EXISTING_KNOWLEDGE_REPORT.md`、設計は `KNOWLEDGE_ARCHITECTURE.md`、全候補の数値比較は `KNOWLEDGE_BASE_COMPARISON.csv` を参照。

- **独自再実装の抑制**: 埋め込みは potion、NER は dslim/spaCy、共参照は F-Coref、形態素は Janome、知識は公開資源蒸留を採用。独自 regex/char/hash は狭域・極小予算 fallback に限定。
- **知識導入の改善と悪化**: 合成では仮説 top1 1.0・層分離 1.0・spoiler 0・意味検索 R@5 .533→1.0 と改善。公開では potion-multi 合成 R@1 .7344 vs hash .4375、potion8M CSQA 37.84% vs hash 18.67%。一方 **ConceptNet 無差別展開は potion CSQA を 37.84→29.65% に悪化**、**ATOMIC 生 nearest macro-F1 は ~0.04**。防火壁なし作品知識は spoiler 100%。
- **API 未使用条件の分離**: ①合成シミュレーション事前知識（API なし・公開モデルなし、`simulated_eval.json`）と ②実際の公開モデル/資源（ローカル CPU、有料 API なし、`embedding_eval/ner_eval/wordnet_janome_eval/coref_relex_eval/kb_capacity_eval/public_kb_eval.json`）を分離。API 削減は 200 ターン政策シミュレーション（always 200 calls/20k tokens → KB-first 60/6k、call -70%、token -83.33% vs RAG）と Wikidata 実測（build 10 calls、runtime 0、149 問仮定比 93.29% 減）で報告。**実有料 LLM API 呼び出し=0**。

---

## 4. 採用・条件付き・不採用の一覧

### 採用（ADOPT）
- GraphMemory: entity-passage 二部グラフ + PPR + RRF + SQLite + bi-temporal 意味論 + temporal/supersede/rollback（Stage3 は基準として維持）。
- Truth maintenance: provenance 不変 TMS + Event Calculus + prediction ledger（既存 Dynamic World Model 上に追加）。
- Narrative: 観測章限定の foreshadow/mystery/goal/conflict/tension proxy/prediction revision/evidence ledger。
- OCC appraisal reference + Android mapping spec（2 参照実装は未変更）。
- Event-sourced reversible adaptation wrapper（8 戦略、tombstone、rollback、snapshot、非沈黙学習）。
- 既存 pretrained potion 埋め込み、dslim DistilBERT-NER（オフライン/上位）、F-Coref（オフライン/ハンドオフ）、Janome（精度必要時）、WordNet/ConceptNet/ATOMIC の蒸留知識、Wikidata 固定スナップショット、5 層知識・出所/有効期間・防火壁・仮説 log-odds、CompactKB の予算内蒸留（コールド層）。

### 条件付き（CONDITIONAL）
- potion-multilingual-128M は品質最良だが 512MB → サーバ/オフライン変換・上位端末のみ。potion-base-8M は英語中心の軽量候補（int8 化品質は未検証）。
- Janome は辞書 256MB→1–5MB 予算外、日本語精度が必要な場合のみ条件採用。Java 版/Android 実測は未実施。
- dslim NER / F-Coref は英語のみ・大型モデルのため、端末同梱ではなくオフライン/初回 DL/量子化/サーバ handoff。
- 学習型 relevance predictor は合成では有効だが LME で cross-domain 失敗・in-domain 改善なし → LME/本番 abstention は既存しきい値ゲート優先。
- spaCy 依存関係抽出は軽量だが合成で regex に劣る → パイプライン補助・オフライン限定。
- CompactKB hash-sharded gzip は容量研究・コールド層のみ。遅延敏感検索は SQLite 索引へ。

### 不採用・却下（REJECT / NOT ADOPTED）
- ConceptNet 34M 全量・Wikidata 全ダンプ・WordNet XML 全量の端末搭載。
- ConceptNet の無差別クエリ展開（potion CSQA を悪化）。
- 同等機能の独自再実装（独自 NER・共参照・形態素解析・学習済み埋め込みの再発明）。
- 防火壁なしの作品外部知識利用、推測の観測扱い、不明時の断言、沈黙の嗜好学習。
- Graphiti 本体（Neo4j/LLM 矛盾 agent）や GraphRAG global summarization のフル導入（GPU/LLM 制約・過大）。
- 評価していない大規模 RE/LLM モデルを「評価済み」と主張すること。

---

## 5. CPU 評価済み vs GPU/Colab ハンドオフ

### CPU で実施済み（本追加研究）
- 全 Java テスト・ベンチ（Graph 84 checks、Truth 79、Narrative 49、Emotion 92、Reversible 62、既存 Adaptation 96、既存 World 44）、合成評価、LME hash 評価（500 問、276s 程度）、合成スケーリング 10k/100k、SQLite/PPR/bi-temporal。
- 公開モデル推論: potion 2 種（合成・ATOMIC・CSQA）、dslim DistilBERT-NER、spaCy NER/RE、F-Coref（合成 24 文書、CPU 67.5ms/doc）、Janome、WordNet パース、ConceptNet/ATOMIC 蒸留、Wikidata ライブ API ビルド。
- 合成 30 感情シナリオ、合成 6 物語、合成 36 TMS、合成 1,280 適応イベント、合成 long-work 25 シナリオ、合成意味検索。

### GPU / Colab ハンドオフ（未実施・主張しない）
1. **LLM GraphRAG / OpenIE / 大規模関係抽出**: REBEL-large、GLiREL、LLM による entity/relation 抽出・矛盾解決・global summarization。本ラボは軽量ヒューリスティックで代替したため精度上限が低い。
2. **多言語 NER・共参照・RE**: 日本語/多言語の公開モデル評価と微調整。英語モデルのみ実測済み。
3. **potion-multilingual-128M の公開 LME dense 評価**: CPU でも理論上可能だが、246k passages の埋め込み TSV が巨大で今回未実施。合成では potion-base-8M 追試済み。
4. **Android 実機・量子化**: potion-base-8M int8/ONNX、dslim ONNX/int8、SQLite/暗号化、電力・遅延・メモリ、オフライン初回 DL とライセンス同梱。Janome Java 版の実機容量。
5. **人間評価**: 感情 appraisal の人間評定、物語 tension/suspense の読者評定、ネタバレ防止 UX、個人適応の実ユーザー同意・削除フロー。今回すべて合成/公開 mechanical 評価のみ。
6. **大規模永続グラフ**: 100k PPR 高速化、i8/量子化品質、複数質問で共有する永続 SQLite DB の Android 実装。

---

## 6. ライセンス・データ来歴の監査メモ

- 新規コードは既存プロジェクトに従う。外部コードはコピーしていない（F-Coref は pip パッケージとモデル重みをローカル実行のみ、Graphiti/HippoRAG/Dramatis は概念参照のみ）。`fastcoref` 2.1.6 + transformers 5.27 のローカル属性互換シムは評価スクリプト内に明記しモデルは不変更。
- 外部モデル重み・公開生データは**リポジトリに含めない**。`prepare_public_data.py` は一時キャッシュへ SHA-256 検証付きで取得し、HF モデルは一時 `HF_HOME` に取得。結果 JSON・レポートには集計・出所・revision ID・ライセンスのみ保存。
- ライセンス一覧: MIT（potion 2 種、fastcoref/F-Coref、spaCy、CommonsenseQA HF カード）、Apache-2.0（dslim/distilbert-NER、Janome、sqlite-jdbc）、CC-BY-4.0（ATOMIC2020）、CC-BY-SA-4.0（ConceptNet 公式; HF カード cc-by-4.0 の差を記録）、CC0-1.0（Wikidata）、NICT WordNet-style permissive（wnja）、unknown（WikiANN; 評価のみ再配布せず）、lab code（独自）。
- 将来、蒸留 KB アセットを配布する場合は、レコード単位の `source`/`license` を保持し、ConceptNet の表示・継承義務、ATOMIC の表示、wnja の著作権表示、Wikidata CC0 を同梱する。個人層は端末外へ出さない。

---

## 7. 再現・検証コマンド（要約）

- 既存 Java 全コンパイル + テスト: `REPRODUCE.md` の classpath に新規パッケージを含め、`GraphMemoryTest`（84）、`TruthMaintenanceTest`（79）、`NarrativeTest`（49）、`EmotionAppraisalTest`（92）、`ReversibleAdaptationTest`（62）、既存 `AdaptationTest`（96）、`dev.engawa.world.TestSuite`（44）。ベンチは `GraphMemoryBenchmark`（`results/graph/graph_memory_eval.json`）、`TruthMaintenanceBenchmark`、`NarrativeBenchmark`、`EmotionAppraisalBenchmark`、`ReversibleAdaptationBenchmark`。詳細コマンドは各レポート末尾と `REPRODUCE.md` 追加節。
- 既存知識: `knowledge/bench/prepare_public_data.py` → 各 `run_*_eval.py` → `build_knowledge_csv.py`。参照実装テスト `knowledge/tests/test_extkb.py` 12 tests。
- 全結果は `results/{graph,truth,narrative,emotion,reversible,knowledge}/` に JSON 保存、`SHA256SUMS.txt` を最終コミット前に更新する。
