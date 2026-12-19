# GRAPH_MEMORY_REPORT.md — 記憶連想・意味検索 (Entity-Passage Graph + PPR + Bi-temporal SQLite + RRF)

対象ブランチ: `research/cognitive-intelligence-lab`（新規パッケージ `dev.engawa.cognitive.graph` のみ追加。既存ファイル・Stage 1/2/3・Android アプリ `engawa/` は未変更、commit なし）

- 実装: `java/src/dev/engawa/cognitive/graph/`（20 クラス）
- テスト: `java/test/dev/engawa/cognitive/graph/GraphMemoryTest.java` → **`== GRAPH MEMORY TESTS passed=84 failed=0 ==`**
- ベンチ: `java/bench/dev/engawa/cognitive/graph/GraphMemoryBenchmark.java` → `results/graph/graph_memory_eval.json`、合成スイート `results/graph/synthetic_suite.json`
- 実行環境: Windows 11 / OpenJDK 17.0.20.1 / sqlite-jdbc 3.46.1.3 / slf4j 2.0.16 / `-Xmx1600m`

---

## 0. 結論サマリ（実測値）

| 項目 | 実測結果 |
|---|---|
| 単体・契約テスト | **84 checks / 84 passed / 0 failed**（SQLite 往復、entity mention、PPR 多段ホップ、RRF 式・順序・k 依存、bi-temporal 全モード、supersede/invalidate/delete/rollback、edge provenance、dense cosine、TSV text/base64、i8 量子化、predictor 保存/復元・決定性、Stage3 ミラー fixed gate、session aggregation、slot 自動 supersede） |
| temporal validation suite | **41 / 41 checks passed**（update chain old→mid→new、as-of-event-time、as-known-at、bitemporal point query、rollback、invalidate、delete tombstone、edge supersede、履歴保持） |
| 合成スイート（dev 79 / test 104 / holdout 54 = 237 items、9,710 passages、SQLite を item ごとに実使用） | primary（`bm25_dense_ppr`, PPR weight 3.0, k=60, **hash embedding**）: **test answerable session_hit@10 = 0.9167**（BM25-only 0.6905 / dense-only 0.6905 / PPR-only 1.0000 / 等重み RRF 0.7143）、evidence_turn_hit@10 = **0.7308**、multi-session evidence recall@10 = **1.0000**、KU latest@10 = **1.0000** / stale-only = **0.0000**、**holdout（未知語彙・別言い回し）answerable session_hit@10 = 0.9762** |
| 合成 abstention（dev 学習 → test/holdout） | test: learned predictor **abstention recall 0.8500 / over-abstention 0.0119 / balanced acc 0.9190** vs Stage3 ミラー fixed gate **0.5000 / 0.0119 / 0.7440** vs 単一閾値（dev 調整）0.5000 / 0.1310 / 0.6845。holdout: learned **1.0000 / 0.1190 / 0.9405** vs fixed 0.5000 / 0.1190 / 0.6905 |
| 公開 LongMemEval S cleaned（**既閲覧の公開ベンチ。unseen holdout ではない**） | **n=500（全問、246,738 passages / 23,867 sessions）**。埋め込み TSV が実行時に無かったため **hash_char_word_d128** での結果。primary `bm25_dense_ppr`（PPR w=3, k=60）: **session_hit@10 0.936 / evidence_turn_hit@10 0.794 / all_answer_sessions_hit@10 0.780 / multi-session evidence recall 0.6147 / KU latest 0.9872・stale-only 0.0128**。BM25-only は session 0.936 / evidence 0.810 / all 0.770 / KU latest 0.9615 / stale .0385。Stage3 参考値（.844 / .780 / .750 / .9744 / .0128）に対し session・all・KU latest は上回るが evidence は BM25-only にわずかに劣る。abstention は Stage3 ミラー gate が **recall 0.3667 / over 0.1532**（Stage3 参考 .300 / .1298）、合成 dev 学習 predictor の cross-domain 適用は **recall 0.0000 / over 0.0255** と不調（詳細 §7） |
| スケーラビリティ（合成コーパス、SQLite） | 10k: build 0.1786 ms/passage・DB 14.32 MB・load 468.71 ms・query p95 11.07 ms / 100k: build **0.1674 ms/passage**・DB **150.36 MB**・load 5.35 s・snapshot heap +106.2 MB・RSS +383.8 MB・query p95 **146.58 ms**（うち PPR 130.43 ms）。i8 量子化で 10k DB 14.32→12.39 MB（0.8647×） |

> 埋め込みについて: 実行時点で `%LOCALAPPDATA%\Temp\opencode\graph_work\` に pretrained ベクトル TSV が無かったため、合成・公開 LME とも dense は決定的なローカル hash embedding（`hash_char_word_d128`）で評価した。外部 TSV を渡す場合は `--embeddings` / `--lme-embeddings`（または `graph_work` への配置）で再実行でき、合成では外部ベクトル使用時に hash ベースラインも同時に出力する（§4, §9）。

---

## 1. 背景と位置づけ

### 1.1 既存 Engawa research との関係（重複主張しない）

- 既存 `Stage 1`（episodic: BM25 + SQLite/file cold store）、`Stage 2`、`Stage 3`（`dev.engawa.cognitive.memory`: Stage2Text 拡張 S2 BM25 + session aggregation + salience/date/recency + `Stage3Verifier` による証拠検証・abstention、compressed snapshot / SQLite blob store）が存在する。
- Stage 3 の最終公開 LongMemEval S cleaned（500 問）実測は **session_hit@10 0.844 / evidence_turn_hit@10 0.780 / abstention recall 0.300 / over-abstention 0.1298 / KU latest 0.9744 / stale-only 0.0128 / p95 7.63 ms**（`results/stage3/stage3_lme_s_cleaned_all.json`）。
- **Stage 3 には entity-passage graph、PPR、RRF、グラフ用 SQLite ストアは存在しなかった。** 本作業は既存 Stage 3 の再実装ではなく、新規パッケージ `dev.engawa.cognitive.graph` として (a) HippoRAG 型 entity-passage 二部グラフ + Personalized PageRank、(b) Graphiti/Zep に着想を得た bi-temporal 管理、(c) BM25 + dense + PPR の RRF 融合、(d) 学習型 relevance/abstention predictor と Stage3 ミラー fixed gate の比較、を追加するものである。Stage 3 エンジン本体・既存結果・既存レポートは一切変更していない。
- 既存 Stage 3 の独立合成スイート（`results/stage3/stage3_independent_{dev,test}.json`: n=200, session_hit@10 0.700 / 0.675, abstention recall 0.800, p95 2.66 / 2.90 ms）は別データセットであり、本レポートの合成スイート（`engawa_graph_synthetic_v1`）とは直接比較しない。

### 1.2 参考にした 3 系統

1. **HippoRAG (Gutiérrez et al., 2024)**: Entity-Passage 二部グラフを構築し、クエリの entity を seed に Personalized PageRank (PPR) を回して passage スコアを得る memory association。本実装では LLM OpenIE / NER の代わりに軽量で決定的なヒューリスティック抽出（`EntityExtractor`: 大文字句・略語 = `proper`、語幹化 content word / CJK bigram = `term` concept）を使う。グラフライブラリは使わず CSR 隣接配列上の sparse power iteration で実装。
2. **Graphiti / Zep (Rasmussen et al., 2025)**: event time（事実が成立した時間: `valid_from`/`valid_to`）と ingestion/recording time（システムが記録・失効させた時間: `created_at`/`invalidated_at`/`expired_at`/`superseded_by`/`deleted_at`）を分離し、更新・矛盾時も旧事実を物理削除せず supersede する bi-temporal 管理。本実装は **列レベルの bi-temporal モデルと supersede/rollback/tombstone 意味論のみ** を踏襲し、Graphiti のアーキテクチャ（LLM による entity/edge 抽出・矛盾解決 agent、Neo4j、edge invalidation 伝播等）は写していない。
3. **Reciprocal Rank Fusion (Cormack et al., 2009)**: `score(d) = Σ_i w_i / (k + rank_i(d))`。BM25 / dense cosine / PPR / 任意の recency prior を融合。

---

## 2. アーキテクチャとスキーマ

### 2.1 クラス構成

| クラス | 役割 |
|---|---|
| `GraphConfig` | BM25 (`k1=1.2,b=0.75`)、PPR (`alpha=0.5,maxIter=20,tol=1e-4`)、RRF (`k=60`, 重み `bm25=1, dense=1, ppr=3`)、候補数 60、index 上限、hash 次元 128、co-occurrence edge、slot 自動 supersede、i8 量子化、SQLite fast mode |
| `SqliteGraphStore` (`GraphStore`) | JDBC SQLite 実装。スキーマ、prepared statements、batch insert、entity 解決キャッシュ、bi-temporal 列更新、rollback、edge、`GraphIndex` ロード、stats、VACUUM |
| `GraphMemory` | Facade。write 系 API、`TimeQuery` キャッシュ付き `GraphIndex`、`retrieve`（BM25/dense/PPR/RRF/全 ablation variant）、`evaluate`/`search`、gate 適用、`Trace`/`Result` |
| `GraphIndex` | ストア非依存のイミュータブルな retrieval snapshot（passage 配列、BM25 postings、entity mention 隣接、embedding 行列、edge）。**コア検索は `GraphStore` ではなく `GraphIndex` にのみ依存**（別ストア実装・インメモリ構築が可能） |
| `BM25Index` | 自前の compact Okapi BM25（postings は `docs[]`/`tf[]`、sparse 累積 + top-k）。Stage 3 内部は不使用 |
| `PPR` | `BipartiteGraph`（CSR: passage→entity / entity→passage、重み付き）と sparse power iteration PPR。`alpha`（遷移確率）、`maxIter`、`tol` 設定可 |
| `RRF` | 重み付き RRF 融合。決定的 tie-break（rank 和 → doc index） |
| `EmbeddingTable` | TSV ローダ（in-memory `loadTsv` / 遅延 `openLazy` ランダムアクセス）、float32/int8 BLOB codec、base64/text 行パーサ、決定論的 hash embedding、`Provider`（外部 TSV + 欠損時 hash fallback と fallback 計数） |
| `EntityExtractor` | ヒューリスティック entity mention 抽出（`proper` phrase/single/acronym、`term` 語幹/CJK bigram、最大 mention 数 cap） |
| `FeatureExtractor` / `FeatureVector` | 45 次元の relevance/abstention 特徴量（BM25/dense/PPR の top1/top2/margin、entity overlap、Stage3 同系の focus coverage/OOV/sentence coverage/answer-type、session aggregation、RRF 等） |
| `FixedGate` | `Stage3Verifier.decide` と `Stage3Config` frozen 閾値のミラー |
| `RelevancePredictor` | L2 正則化ロジスティック回帰（full-batch GD、標準化、決定論的）、threshold は dev balanced accuracy 最大化で校正、JSON 保存/読込 |
| `GraphText` / `Mention` / `Passage` / `Edge` / `TimeQuery` | 正規化・語幹化（軽量 suffix folding）・CJK bigram・focus term・intent/answer-type cue、データモデル、bi-temporal フィルタ |

### 2.2 SQLite スキーマ（`SqliteGraphStore.SCHEMA`）

```sql
meta(key TEXT PRIMARY KEY, value TEXT)
passages(id INTEGER PRIMARY KEY AUTOINCREMENT, external_id TEXT, content TEXT, session_id TEXT,
         turn_idx INTEGER, role TEXT, event_time INTEGER, created_at INTEGER,
         valid_from INTEGER, valid_to INTEGER, invalidated_at INTEGER, expired_at INTEGER,
         superseded_by INTEGER, deleted_at INTEGER, has_answer INTEGER,
         source_ref TEXT, slot_key TEXT, importance REAL, tags TEXT, length INTEGER)
entities(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE, type TEXT, df INTEGER)
passage_entities(passage_id INTEGER, entity_id INTEGER, weight REAL, PRIMARY KEY(passage_id, entity_id))
edges(id INTEGER PRIMARY KEY AUTOINCREMENT, src_entity_id INTEGER, relation TEXT, dst_entity_id INTEGER,
      passage_id INTEGER, session_id TEXT, weight REAL, event_time INTEGER, created_at INTEGER,
      valid_from INTEGER, valid_to INTEGER, invalidated_at INTEGER, expired_at INTEGER,
      superseded_by INTEGER, deleted_at INTEGER)
postings(passage_id INTEGER, term TEXT, tf INTEGER, PRIMARY KEY(passage_id, term))
vocab  -- VIEW: SELECT term, COUNT(*) df, SUM(tf) cf FROM postings GROUP BY term
embeddings(passage_id INTEGER PRIMARY KEY, dim INTEGER, dtype TEXT, data BLOB)      -- dtype: f32 | i8
query_embeddings(key TEXT PRIMARY KEY, dim INTEGER, dtype TEXT, data BLOB, updated_at INTEGER)
temporal_events(id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER, kind TEXT, target_type TEXT,
                target_id INTEGER, other_id INTEGER, detail TEXT)
```

インデックス: `idx_passages_session(session_id)`, `idx_passages_temporal(valid_from, valid_to)`, `idx_passages_created(created_at, invalidated_at)`, `idx_passages_slot(slot_key)`, `idx_passages_external(external_id)`, `idx_pe_entity(entity_id)`, `idx_edges_src(src_entity_id)`, `idx_edges_dst(dst_entity_id)`, `idx_edges_temporal(valid_from, valid_to)`, `idx_postings_term(term, passage_id)`。

- embedding BLOB: `f32` = `dim × 4` byte little-endian float32。`i8` = 4 byte float scale（little-endian）+ `dim` byte signed int8 の対称量子化。`GraphConfig.quantizeEmbeddings=true` で i8 保存、読込時に復元。`query_embeddings` はクエリベクトルキャッシュ用テーブル（スキーマ・codec は実装済みだが、今回の bench ではクエリ毎に即時計算するため未使用）。
- ストレージ書込みは `beginBatch()`/`endBatch()` で 1 トランザクション、postings/mentions/edges は 1,500 件ごとに `executeBatch`。`fastSqlite=true` は一時 DB 用に `journal_mode=MEMORY, synchronous=OFF, temp_store=MEMORY, locking_mode=EXCLUSIVE` を使う（本番デフォルトは `journal_mode=DELETE, synchronous=NORMAL`）。
- 移植性: SQL は標準 SQLite のみ（FTS・拡張なし）。`GraphStore` インターフェース越しに Android の `android.database.sqlite` 実装へ差し替え可能な形にしている（JDBC 依存は `SqliteGraphStore` に隔離）。

### 2.3 Retrieval パイプライン

1. **BM25**: `GraphText.terms`（NFKC → 小文字 → 軽量語幹化、CJK は文字 bigram、stopword 除去）を index/query 共通で使用。`postings` から `GraphIndex.bm25` を構築し、`BM25Index.search` で top-60。
2. **Dense**: passage 埋め込みは登録時に `EmbeddingTable.Provider` で計算し `embeddings` に保存（外部 TSV に ID があればそれを L2 正規化して使用、無ければ hash fallback を計数）。クエリは同一 Provider で埋め込み、`cosine`（内積）で top-60。埋め込み次元は外部 TSV の次元に追従。
3. **PPR**: クエリから `EntityExtractor.extractQuery` + focus term を seed 候補とし、`entities` に存在するものだけを `weight = mentionWeight × log(1 + (N - df_e + 0.5)/(df_e + 0.5))` で seed。`PPR.run` が `p_{t+1} = (1-α)·s + α·Pᵀp_t` を収束または `maxIter` まで反復し、passage 確率 `p[P]` をスコアに top-60。seed が 0 なら `ppr_skip_reason="no_entity_seeds"`。
4. **Recency prior**: `event_time` 降順のリスト（ablation 用）。
5. **RRF**: `rrf_k=60`、デフォルト重み `[bm25=1.0, dense=1.0, ppr=3.0]`。PPR 重み 3.0 は **合成 dev のみ** で選定（dev で PPR 単独が最強だったため。等重み `[1,1,1]` も ablation として併記）。`k=10/30/100`、`+recency (weight 0.3)`、`bm25+dense` 等を同一クエリで同時計算。
6. **Features + gate**: `FeatureExtractor` が 45 特徴量を計算。`FixedGate`（Stage3 ミラー）と `RelevancePredictor`（任意）を適用。`Result.hits` は abstain 時も保持し、`Result.abstained` / `abstainReason` で判定を返す（benchmark は variant ごとの順位リストを直接評価）。

---

## 3. Bi-temporal 意味論

`TimeQuery` は event time 軸（`validAt`）と recording time 軸（`knownAt`）を独立に持つ。`knownAt == Long.MAX_VALUE` は recording 軸フィルタ無効。削除 tombstone（`deleted_at IS NOT NULL`）は `includeDeleted=true` を除き全モードで除外。`includeHistory=true` は event 有効性・invalidation を無視するが `knownAt`（指定時）と tombstone は尊重する。

| モード | 生成 | 意味 | 主な条件 |
|---|---|---|---|
| latest | `TimeQuery.latest(now)` | 現在有効かつ現在の知識 | `created_at<=now`, (`invalidated_at IS NULL OR invalidated_at>now`), `valid_from<=now`, (`valid_to IS NULL OR valid_to>now`), `deleted_at IS NULL` |
| as-of-event-time | `TimeQuery.asOfEventTime(T)` | 現在の知識集合で event time T に有効だった値（更新前の旧値も返る） | `valid_from<=T`, (`valid_to IS NULL OR valid_to>T`)（invalidation は無効） |
| as-known-at | `TimeQuery.asKnownAt(K)` | ingestion 時刻 K 時点でシステムが信じていた事実（後続の訂正は見えない） | `created_at<=K`, (`invalidated_at IS NULL OR invalidated_at>K`); event 窓は課さない |
| bitemporal point | `TimeQuery.asOf(T, K)` | 両軸の同時点クエリ | 上記 2 つの AND |
| history | `TimeQuery.history()` / `includeHistory(true)` | supersede/invalidate 済みを含む監査・履歴 | `deleted_at IS NULL`（+ 任意で `created_at<=knownAt`） |
| tombstone 含む | `.includeDeleted(true)` | 物理削除されていない tombstone 行を返す | `deleted_at` 条件を外す |

更新操作（passages / edges 共通、いずれも物理 DELETE しない）:

- `addUpdate(newPassage, supersedesId)`: 新行を `created_at = valid_from = 新 event time` で挿入し、旧行に `valid_to = min(旧 valid_to, 新 valid_from)`, `invalidated_at = expired_at = 新 created_at`, `superseded_by = newId` を設定。1 トランザクション。
- `invalidatePassage(id, at)`: `valid_to = min(valid_to, at)`, `invalidated_at = COALESCE(invalidated_at, at)`, `expired_at = COALESCE(expired_at, at)`。
- `deletePassage(id, at)`: `deleted_at = at` を立て、`valid_to` を `at` で clamp、`invalidated_at`/`expired_at` を補完（tombstone）。既に削除済みなら false。
- `rollbackUpdate(newId, now)`: `superseded_by=newId` の旧行を復元（`valid_to/invalidated_at/expired_at/superseded_by = NULL`）し、新行を tombstone 化（`deleted_at=now`）。両行は残る。
- `slot_key` + `GraphConfig.autoSupersedeBySlot=true` の場合、同 slot の現在有効な旧行を自動 supersede（デフォルト off、テストで検証）。
- `temporal_events` に `supersede / invalidate / delete / rollback_restore / rollback_tombstone` を監査ログとして記録。
- 例（テスト・bench で検証）: old@t1 → mid@t2 → new@t3 のとき、`latest` は new のみ、`asOfEventTime(t1+5d)` は old、`asKnownAt(t2+5d)` は mid、`asOf(t1+5d, t2+5d)` は空（t2+5d 時点の知識では old は t2 で失効済み）、`history` は 3 行。

Graphiti/Zep との違い: 本実装は SQLite の行レベル bi-temporal 列と明示的 API による supersede/invalidate/rollback のみで、LLM による関係抽出・矛盾検出・edge の伝播的 invalidation・グラフ DB は持たない。旧事実を消さず履歴を保持する点、event time と ingestion time を分ける点だけを共有する。

---

## 4. API・埋め込み形式

```java
GraphConfig cfg = new GraphConfig();
EmbeddingTable.Provider emb = EmbeddingTable.hashedProvider(128);
// 外部ベクトル: EmbeddingTable.Source src = EmbeddingTable.loadTsv(tsv) もしくは openLazy(tsv);
//               EmbeddingTable.externalProvider(src, 128, "external_tsv")

try (SqliteGraphStore store = new SqliteGraphStore(dbPath, cfg, emb);
     GraphMemory gm = new GraphMemory(store, cfg)) {
    long id = gm.remember(new Passage().content("...").session("s1").turn(0)
            .at(eventTime, createdAt).source("s1|0|user").externalId("doc-id"));
    long newId = gm.rememberUpdate(new Passage().content("...").at(t2, t2), id);   // supersede
    GraphMemory.Options opt = new GraphMemory.Options();
    opt.now = now; opt.queryId = "q-id"; opt.time = TimeQuery.latest(now);        // or asOfEventTime/asKnownAt/asOf/history
    GraphMemory.Result r = gm.search("query", opt);                               // hits, features, variants, abstain flags
    GraphMemory.Trace t = r.trace;                                                // t.bm25, t.dense, t.ppr, t.variants, t.features
}
```

### 埋め込み TSV 形式（`EmbeddingTable`）

- 1 行 1 ベクトル、UTF-8。空行と `#` で始まる行は無視。
- `id<TAB>f1 f2 ... fd`（10 進 float、空白区切り）
- `id<TAB>b64:<base64>` または `id<TAB>base64:<base64>`（**little-endian float32** の raw bytes を base64 化、`d*4` byte）
- 読み込み時に L2 正規化。`EmbeddingTable.loadTsv(path)` は全件メモリ（合成用）、`openLazy(path)` は 1 パスで行オフセットを索引化し必要行のみ読む（公開 LME 用、メモリ削減）。
- 次元は TSV 先頭行から決定。TSV に ID が無い passage/query は同じ次元の hash embedding に fallback し、`fallbacks_hash` / `coverage` に記録。
- **ID 規約**
  - 合成: passage `syn:<item_id>:p<index>`、query `syn:<item_id>:q`（`results/graph/synthetic_suite.json` の `external_id` / `query_id` と一致）
  - 公開 LME: passage `lme:<question_id>:<session_id>:<turn_idx>`（`turn_idx` は元 JSON の `turns` 配列の 0-based index）、query `lme:<question_id>:question`（無ければ `lme:<question_id>:q` に fallback）
  - **注意**: query ベクトルが TSV に無いと hash 次元へ fallback するため、外部 pretrained 埋め込みを使う場合は passage と query の両方を同じ TSV に含めること。
- CLI flags: `--embeddings <tsv>`（合成）、`--lme-embeddings <tsv>`（公開 LME）。未指定時は `%LOCALAPPDATA%\Temp\opencode\graph_work\` の `synthetic_embeddings.tsv` / `syn_embeddings.tsv` / `synthetic.tsv` / `syn.tsv` と `lme_embeddings.tsv` / `longmemeval_embeddings.tsv` / `lme.tsv` / `longmemeval.tsv` を自動探索する。存在しなければ `hash_char_word_d128` に fallback し、JSON の `embedding.source` / `embedding.kind` に明記する。

---

## 5. テスト（`GraphMemoryTest`）

実行結果: **`== GRAPH MEMORY TESTS passed=84 failed=0 ==`**

主な検証内容（84 checks）:

- SQLite 往復（close→reopen 後の `GraphIndex`、counts、BM25 top1、embedding BLOB 復元、メタ情報）— 6 checks
- entity 抽出（proper phrase / single / term 語幹一致 / 疑問詞除外 / SQLite `entities`・`passage_entities` 往復）— 6 checks
- PPR 多段ホップ（`Mira inherited a rare astrolabe known as the Zephyr Key` → `The Zephyr Key is kept in the observatory`）で bridge 経由 passage が PPR 上位、非関連 passage より高スコア、決定性、`alpha` 変更の効果 — 6 checks
- RRF（式 `2/61`、tie-break 順序、consensus first、k=1 vs k=100 で順序反転）— 4 checks
- bi-temporal passage（no hard delete、supersede 列、latest/as-of-event-time/as-known-at/as-of/history、retrieval での stale 除外・旧値返却）— 15 checks
- update chain + invalidate + rollback + delete tombstone（履歴・tombstone・二重 delete false・temporal_events）— 17 checks
- edge（co-occurrence provenance、supersede 非削除、history、as-of、rollback）— 6 checks
- 埋め込み（TSV text+base64、lazy=memory、dense top1、BM25 空でも dense が RRF に流れる、直交ベクトル、SQLite roundtrip、外部 fallback 計数、i8 storage、i8 codec、hash 決定性・類似性）— 12 checks
- predictor（学習決定性、分離性能、train/calibrate、save/load 同一確率・同一判定）— 4 checks
- Stage3 ミラー fixed gate（focusCovTop10 / missing anchor / sentence evidence / accept / low relevance）— 5 checks
- 実 retrieval での abstention（OOV クエリを fixed gate が棄却）、session aggregation 特徴量、answer-type cue、learned gate 配線 — 4 checks
- slot 自動 supersede — 2 checks

---

## 6. 合成スイート `engawa_graph_synthetic_v1`（統制された検証用）

### 6.1 設計

- 決定論的生成（seed `20261219`、`java.util.Random` のみ、全 item で型をシャッフル）。**dev 79 / test 104 / holdout 54 = 237 items、9,710 passages**（1 item あたり平均 41 passages・9 session、SQLite を item ごとに新規作成し実使用）。
- 型: `single_hop` / `paraphrase` / `multi_hop` / `multi_session` / `knowledge_update` / `abstention_oov` / `abstention_nearmiss`。
  - `multi_hop`: P が継承した object の bridge entity（例 `Zephyr Key`）を経由して別 session の answer passage に到達。並行 distractor 20 件（12 件が query 動詞 `kept`、8 件が `inherited` を共有）を gold 以外の session に配置し、BM25/hash-dense の top-10 を薄める一方、PPR は bridge 経由の質量で answer を上位化する設計。
  - `paraphrase`: hard 版は passage が `purchased`/`physician`、query が `buy`/`doctor` を使い、同人物 P を含む短い distractor 11 件と競合（lexical には P のみ一致）。外部 pretrained 埋め込みの効果測定用。easy 版も同数。
  - `multi_session`: 2 つの charit event の寄付数を別 session に配置し合計を問う。hard distractor 3 件。
  - `knowledge_update`: old（session s2, t1）→ new（session s6, t2）を `addUpdate` で supersede。`asOfEventTime(old+1s)` / `asKnownAt(new+1s)` / `latest` の 3 経路で retrieval を検証。
  - `abstention_oov`: 語彙に無い非実在 entity 2 語を含む query。
  - `abstention_nearmiss`: P の別属性と別人 Q の対象属性が別々の passage に存在するが、P×対象属性を同時に含む passage は 0 件。
- **語彙分割**: dev/test は main 語彙（persons / objects / places / colors / values / attrs / orgs / bridges / plurals）と main の関係語・疑問文テンプレートを共有。**holdout は entity/attribute/value/place 語彙が main と完全に素（重複 token 0、生成時に例外で検査）で、関係語・疑問文の言い回しも別**（`inherited→received`, `kept→stored`, `donated→gave`, `purchased→acquired`, `favorite→preferred`, `current→present` 等）。テンプレートの機能語のみ共有。
- 埋め込み: 実行時に TSV が無かったため **hash_char_word_d128**（content term の signed feature hashing + 英字語 4 文字以上の char trigram 重み 0.35、L2 正規化）を使用。外部 TSV があれば `primary` を外部ベクトル、`hash_baseline` を同時出力する実装済み。

### 6.2 Retrieval ablation（answerable items 基準、embedding = hash d128）

| split | variant | answerable session@10 | answerable session@1 | evidence_turn@10 | answerable all_sessions@10 | evidence_recall@10 | multi-session evidence recall@10 | KU latest@10 | KU stale-only |
|---|---|---|---|---|---|---|---|---|---|
| dev (answerable 63 / abs 16) | bm25 | 0.7460 | 0.7302 | 0.5823 | 0.7460 | 0.8111 | 1.0000 | 1.0000 | 0.0000 |
| dev | dense | 0.7619 | 0.6190 | 0.5949 | 0.7619 | 0.8222 | 1.0000 | 1.0000 | 0.0000 |
| dev | ppr | 1.0000 | 0.7143 | 0.7975 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 0.0000 |
| dev | bm25_dense | 0.7460 | 0.7302 | 0.5823 | 0.7460 | 0.8111 | 1.0000 | 1.0000 | 0.0000 |
| dev | **bm25_dense_ppr (primary, PPR w=3)** | **0.9683** | 0.7302 | 0.7595 | 0.9683 | 0.9667 | 1.0000 | 1.0000 | 0.0000 |
| dev | bm25_dense_ppr_eq_w1 | 0.7460 | 0.7302 | 0.5823 | 0.7460 | 0.8111 | 1.0000 | 1.0000 | 0.0000 |
| dev | bm25_dense_ppr_recency | 0.9683 | 0.7143 | 0.7595 | 0.9683 | 0.9667 | 1.0000 | 1.0000 | 0.0000 |
| dev | bm25_dense_ppr_k10 | 0.9683 | 0.7302 | 0.7722 | 0.9683 | 0.9778 | 1.0000 | 1.0000 | 0.0000 |
| dev | bm25_dense_ppr_k30 | 0.9683 | 0.7302 | 0.7722 | 0.9683 | 0.9778 | 1.0000 | 1.0000 | 0.0000 |
| dev | bm25_dense_ppr_k100 | 0.9683 | 0.7302 | 0.7595 | 0.9683 | 0.9667 | 1.0000 | 1.0000 | 0.0000 |
| test (answerable 84 / abs 20) | bm25 | 0.6905 | 0.6548 | 0.5288 | 0.6905 | 0.7583 | 1.0000 | 1.0000 | 0.0000 |
| test | dense | 0.6905 | 0.5595 | 0.5577 | 0.6905 | 0.7833 | 1.0000 | 1.0000 | 0.0000 |
| test | ppr | 1.0000 | 0.6548 | 0.8077 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 0.0000 |
| test | bm25_dense | 0.7024 | 0.6548 | 0.5481 | 0.7024 | 0.7750 | 1.0000 | 1.0000 | 0.0000 |
| test | **bm25_dense_ppr (primary)** | **0.9167** | 0.6548 | 0.7308 | 0.9167 | 0.9333 | 1.0000 | 1.0000 | 0.0000 |
| test | bm25_dense_ppr_eq_w1 | 0.7143 | 0.6548 | 0.5481 | 0.7143 | 0.7750 | 1.0000 | 1.0000 | 0.0000 |
| test | bm25_dense_ppr_recency | 0.9524 | 0.6548 | 0.7692 | 0.9524 | 0.9667 | 1.0000 | 1.0000 | 0.0000 |
| test | bm25_dense_ppr_k10 | 0.9643 | 0.6548 | 0.7788 | 0.9643 | 0.9750 | 1.0000 | 1.0000 | 0.0000 |
| test | bm25_dense_ppr_k30 | 0.9643 | 0.6548 | 0.7788 | 0.9643 | 0.9750 | 1.0000 | 1.0000 | 0.0000 |
| test | bm25_dense_ppr_k100 | 0.9048 | 0.6548 | 0.7212 | 0.9048 | 0.9250 | 1.0000 | 1.0000 | 0.0000 |
| holdout (answerable 42 / abs 12) | bm25 | 0.6667 | 0.6429 | 0.5185 | 0.6667 | 0.7667 | 1.0000 | 1.0000 | 0.0000 |
| holdout | dense | 0.7381 | 0.6429 | 0.5741 | 0.7381 | 0.8167 | 1.0000 | 1.0000 | 0.0000 |
| holdout | ppr | 1.0000 | 0.6905 | 0.7778 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 0.0000 |
| holdout | bm25_dense | 0.7143 | 0.6429 | 0.5556 | 0.7143 | 0.8000 | 1.0000 | 1.0000 | 0.0000 |
| holdout | **bm25_dense_ppr (primary)** | **0.9762** | 0.6429 | 0.7593 | 0.9762 | 0.9833 | 1.0000 | 1.0000 | 0.0000 |
| holdout | bm25_dense_ppr_eq_w1 | 0.7619 | 0.6429 | 0.5926 | 0.7619 | 0.8333 | 1.0000 | 1.0000 | 0.0000 |
| holdout | bm25_dense_ppr_recency | 0.9762 | 0.6429 | 0.7593 | 0.9762 | 0.9833 | 1.0000 | 1.0000 | 0.0000 |
| holdout | bm25_dense_ppr_k10 / k30 / k100 | 0.9762 | 0.6429 | 0.7593 | 0.9762 | 0.9833 | 1.0000 | 1.0000 | 0.0000 |

> 全体（abstention items を含む LME 形式の分母）の test primary `session_hit@10 = 0.7404`（= 0.9167 × 84/104）、`evidence_turn_hit@10 = 0.7308`。

**読み方（正直な解釈）**:

- 合成スイートでは **PPR 単独が dev/test/holdout すべてで answerable session@10 = 1.0000** と最強だった。並行 distractor が BM25 と hash-dense の両方を同時に埋めるため、等重み RRF (`eq_w1`) は「複数 retriever で一致する distractor」を優先し、primary の重み付き RRF（PPR 3.0）より大きく劣る（test 0.7143 vs 0.9167）。これは RRF の既知の弱点（弱い retriever 同士の合意が強い単独信号に勝つ）が合成の敵対的 distractor で顕在化したもの。
- 重み `ppr=3.0` は **合成 dev の結果のみから選んだ**（公開 LME は一切見ていない）。それでも PPR 単独 (1.0000) には届かず、また `k=10/30` は `k=60` よりやや良い（test 0.9643）。合成 test/holdout は同分布・制御された語彙のため、この順位が実データに一般化する保証はない。
- `multi-session evidence recall@10` は全 variant で 1.0000（合成 multi_session は 2 gold passage が強い lexical 一致を持つため容易すぎる）。`knowledge_update` は latest index から旧 passage が除外されるため全 variant で latest@10=1.0 / stale-only=0.0、および item 単位の temporal checks（下記）も 36/36。
- 合成の制約: 語彙が有限（main 20 persons 等）でテンプレートが規則的、敵対的 distractor は明確に合成固有。**数値は open-domain 性能の証拠ではない**。

### 6.3 Test split 型別（primary `bm25_dense_ppr`）

| type | n | answerable | answerable session@10 | evidence_turn@10 | answerable evidence@10 | evidence_recall@10 |
|---|---|---|---|---|---|---|
| single_hop | 16 | 16 | 1.0000 | 1.0000 | 1.0000 | 1.0000 |
| paraphrase | 16 | 16 | 0.8125 | 0.8125 | 0.8125 | 0.8125 |
| multi_hop | 20 | 20 | 0.8000 | 0.7500 | 0.7500 | 0.8750 |
| multi_session | 16 | 16 | 1.0000 | 1.0000 | 1.0000 | 1.0000 |
| knowledge_update | 16 | 16 | 1.0000 | 1.0000 | 1.0000 | 1.0000 |
| abstention_oov | 10 | 0 | — | — | — | — |
| abstention_nearmiss | 10 | 0 | — | — | — | — |

- `paraphrase` 0.8125 は主に hard paraphrase（9/16 items）で hash 埋め込みが同義語 (`buy/purchased`, `doctor/physician`) を結び付けられないため。外部 pretrained 埋め込みを入れる余地が大きい。
- `multi_hop` は primary で 0.8000（BM25 単独では 0.0 近辺 → PPR が回復する構図）。PPR 単独では answerable session@10 = 1.0 だが evidence_turn@10 は 0.8077（session 内の他 turn が top-10 に入り answer passage 自体は外れるケース）。

### 6.4 Abstention / relevance predictor（合成、dev 学習）

`RelevancePredictor`: L2=0.1, lr=0.5, 800 iters、標準化、訓練ラベル 1=answerable。threshold は dev balanced accuracy 最大化で **0.30**。代表的な標準化重み（絶対値上位）: `rrf_top1 -0.443`, `q_terms +0.283`, `bm25_hit_frac_top10 +0.269`, `top1_focus_matched +0.260`, `ppr_seed_count +0.242`, `focus_cov_w_top1 / best_sent_* +0.228`, `focus_total +0.204`, `entity_overlap_top1 +0.198`。

| split | gate | abstention recall | over-abstention | balanced accuracy | accuracy |
|---|---|---|---|---|---|
| dev (abs 16 / ans 63) | Stage3 ミラー fixed gate | 0.4375 | 0.0000 | 0.7188 | 0.8861 |
| dev | **learned logistic（in-sample）** | 1.0000 | 0.0000 | 1.0000 | 1.0000 |
| dev | simple threshold `focus_cov_w_top10 < 0.6594`（dev 調整） | 0.5000 | 0.0317 | 0.7341 | 0.8734 |
| test (abs 20 / ans 84) | Stage3 ミラー fixed gate | 0.5000 | 0.0119 | 0.7440 | 0.8942 |
| test | **learned logistic（dev 学習、held-out）** | **0.8500** | **0.0119** | **0.9190** | **0.9615** |
| test | simple threshold（dev 調整） | 0.5000 | 0.1310 | 0.6845 | 0.7981 |
| holdout (abs 12 / ans 42) | Stage3 ミラー fixed gate | 0.5000 | 0.1190 | 0.6905 | 0.7963 |
| holdout | **learned logistic（dev 学習、未知語彙・環境）** | **1.0000** | **0.1190** | **0.9405** | **0.9074** |
| holdout | simple threshold（dev 調整） | 0.5000 | 0.5000 | 0.5000 | 0.5000 |

- Stage3 ミラー fixed gate は OOV を検出できるが near-miss（focus term が top-10 の別々の passage に揃うため union `focus_cov_w_top10 = 1.0`、`best_sent_ans_cov_top5 = 0.5 ≥ 0.22`）を棄却できない → abstention recall 0.5 で頭打ち。
- learned predictor は `top1_full_focus`・`best_sent_*`・margin 系を組み合わせ、test で near-miss の大半を検出（recall 0.85、OOV は全検出）。holdout では recall 1.0 だが、**hash 埋め込みでは hard paraphrase の一部が retrieval 失敗 → その answerable item を abstain するため over-abstention 0.1190**（retrieval 失敗が abstention に反映される構図）。simple 単一閾値は dev→holdout の分布差で崩壊（balanced acc 0.50）。
- dev の learned 指標は in-sample（学習・校正に使用）であり、test/holdout のみ held-out。

### 6.5 合成 knowledge_update の temporal retrieval 検証

| チェック | 結果 |
|---|---|
| answerable KU items | 36（dev+test+holdout） |
| superseded old passage が latest index から除外 | 36 / 36 |
| latest top1 が新値 | 36 / 36 |
| `asOfEventTime(old.event_time + 1s)` top1 が旧値 | 36 / 36 |
| `asKnownAt(new.event_time + 1s)` top1 が新値 | 36 / 36 |

### 6.6 合成スイートのリソース・レイテンシ（test split n=104）

| 指標 | 値 |
|---|---|
| query latency（retrieval + features、in-memory snapshot） | p50 0.5626 ms / p95 **1.3674 ms** / max 2.8702 ms |
| index load（SQLite → `GraphIndex`） | p50 3.867 ms / p95 8.2069 ms |
| query + load | p50 4.6415 ms / p95 9.2305 ms |
| per-item SQLite index build（schema + ≈41 passages + embeddings + mentions + postings） | p50 16.7711 ms / p95 32.4254 ms |
| phase p95 | bm25 0.0576 ms / dense 0.0450 ms / ppr 0.2770 ms / features 0.7916 ms |
| SQLite DB bytes / item（test） | mean 155,214.8 B / median 163,840 B / p95 167,936 B / max 172,032 B |
| totals | 237 items, 9,710 passages, 237 queries, mean entities/item 114.5, wall 7.61 s（合成のみ） |
| heap / RSS（合成終了時点） | heap used 27.1 MB / RSS 205.8 MB |
| embedding | hash_char_word_d128, fallbacks 0, coverage 1.0000 |

---

## 7. 公開 LongMemEval S cleaned 評価（**既閲覧の公開ベンチマーク。unseen holdout ではない**）

### 7.1 プロトコル・注意事項

- データ: `%LOCALAPPDATA%\Temp\opencode\episodic-run\public\longmemeval_s_cleaned.jsonl`（LongMemEval S cleaned, 500 問、246,738 非空 turns、23,867 sessions）。**Stage 2/3 で既に閲覧・評価された公開ベンチマークであり、新規の unseen holdout ではない。**
- 評価: 全 500 問（`--lme-limit 0`、層化 subset ではない）→ Stage 3 の full-500 参考値と同じ問題集合。ただし比較エンジン・特徴量・埋め込みが異なる（§7.3 の注意参照）。
- 1 問ごとに一時 SQLite DB を `work/lme_work.db` に新規作成し、全 turn を passage として投入（`session_id`, `turn_idx`, `role`, `event_time = session_date + ti×1000ms`, `created_at = event_time`, `has_answer`, `source = sid|ti|role`）。query は `question_date` 時点の `TimeQuery.latest(now)`。埋め込みは実行時 TSV 不在のため `hash_char_word_d128`（fallbacks 0 / coverage 1.0、lookups 247,238）。
- 公開 LME 用設定: `fastSqlite=true`, `maxIndexChars=4000`, `maxContentChars=6000`, `maxMentionsPerPassage=32`, `cooccurrenceEdges=false`（速度優先で co-occurrence edge は無効、`edges` は空）, `autoSupersedeBySlot=false`, その他はデフォルト（PPR α=0.5, maxIter=20, tol=1e-4, RRF k=60, 重み 1/1/3）。**公開 LME の結果を見てからの重み・閾値調整はしていない**（PPR 重み 3.0 は合成 dev のみで選定。in-domain LME 校正は明示的に別枠で報告）。
- 指標定義は `Stage3LmeBenchmark` に合わせた: `session_hit@k` は top-k に gold `answer_session_ids` の session が含まれるか、`all_answer_sessions_hit@10` は全 gold session が top-10 に含まれるか、`evidence_turn_hit@10` は `has_answer=true` の turn が top-10 に含まれるか、`evidence_recall@10` は top-10 内の `has_answer` turn 数 / 問題内 `has_answer` turn 総数、KU は `knowledge-update` かつ gold ありの 78 問で latest gold session（session date 最大）が top-10 にあるか、`stale_only` は「top-10 に gold session はあるが latest ではない」率、`stale_passage_retrieved` は top-10 に非 latest gold session の `has_answer` turn が入った率（本レポート独自の補助指標）。全体（abstention 30 問を含む 500 問分母）と answerable 470 問分母の両方を出す。

### 7.2 Retrieval ablation（全 500 問、hash_char_word_d128）

| variant | session@1 | session@10 | all_sessions@10 | evidence_turn@10 | evidence_recall@10 | multi-session all@10 | multi-session ev recall@10 | KU latest@10 | KU stale-only | KU stale passage retrieved |
|---|---|---|---|---|---|---|---|---|---|---|
| bm25 | **0.8380** | 0.9360 | 0.7700 | **0.8100** | **0.6896** | 0.7068 | **0.6239** | 0.9615 | 0.0385 | 0.8462 |
| dense (hash d128) | 0.6120 | 0.8480 | 0.6260 | 0.6540 | 0.4977 | 0.4812 | 0.4281 | 0.9231 | 0.0641 | 0.6923 |
| ppr | 0.6780 | 0.9280 | 0.7640 | 0.7440 | 0.6050 | 0.6692 | 0.5168 | 0.9744 | 0.0256 | 0.7308 |
| bm25_dense | 0.7720 | 0.9140 | 0.7520 | 0.7840 | 0.6467 | 0.6842 | 0.5780 | 0.9744 | 0.0128 | 0.7949 |
| **bm25_dense_ppr（primary; PPR w=3, k=60）** | 0.7940 | 0.9360 | 0.7800 | 0.7940 | 0.6727 | **0.7368** | 0.6147 | **0.9872** | 0.0128 | 0.7949 |
| bm25_dense_ppr_eq_w1（等重み） | 0.8080 | 0.9280 | 0.7660 | 0.8060 | 0.6749 | 0.7143 | 0.6269 | 0.9872 | 0.0128 | 0.8205 |
| bm25_dense_ppr_recency（+recency w=0.3） | 0.7900 | 0.9340 | 0.7800 | 0.7920 | 0.6693 | 0.7293 | 0.6116 | 0.9872 | 0.0128 | 0.7949 |
| bm25_dense_ppr_k10 | 0.7980 | 0.9400 | 0.7760 | 0.7940 | 0.6670 | 0.7218 | 0.6024 | 0.9744 | 0.0256 | 0.7949 |
| bm25_dense_ppr_k30 | 0.7980 | **0.9400** | **0.7820** | 0.7960 | 0.6704 | 0.7293 | 0.5994 | 0.9872 | 0.0128 | 0.7949 |
| bm25_dense_ppr_k100 | 0.7940 | 0.9340 | 0.7800 | 0.8000 | 0.6727 | 0.7368 | 0.6147 | 0.9872 | 0.0128 | 0.7949 |

primary の詳細（`summary_primary`）: n=500, session_hit@1/3/5/10 = 0.7940 / 0.8720 / 0.9140 / 0.9360、all_answer_sessions@10 = 0.7800、evidence_turn_hit@10 = 0.7940、evidence_recall@10 = 0.6727、multi-session n=133（all@10 0.7368 / ev recall 0.6147）、KU n=78（latest 0.9872 / stale-only 0.0128）、answerable n=470（session@1 0.8021 / @10 0.9404、all@10 0.7894、evidence_turn@10 0.8340）。

**正直な読み方**:

- 公開 LME では **BM25-only が session@1・evidence_turn@10・evidence_recall・multi-session evidence recall で primary を上回る**。一方 primary は `all_answer_sessions@10`（0.780 vs 0.770）、multi-session all@10（0.7368 vs 0.7068）、KU latest（0.9872 vs 0.9615）、KU stale-only（0.0128 vs 0.0385）で BM25-only を上回る。つまり hash dense + PPR の追加は「複数 session を揃える」「最新事実を優先する」方向には効いたが、単一 evidence turn の的中や top-1 では lexical チャネルを薄めた。ハイブリッドが BM25 を全面的に置き換える結果にはなっていない。
- hash dense 単独は弱く（session@10 0.848 / evidence 0.654）、`bm25_dense` は BM25 単独より session@10・evidence で低い。**外部 pretrained 埋め込み（例 potion-multilingual-128M）が実行時に無かったため、dense チャネルの本来の効果は未検証**。TSV を置けば同一 benchmark で再評価できる（§4, §11）。
- RRF `k` は 30 が session@10 / all@10 でわずかに最良（0.940 / 0.782）、k=10 は KU stale-only が 0.0256 に悪化、k=100 は evidence 0.800。recency 追加はほぼ中立（session@10 0.934、all@10 0.780、KU latest 0.9872）。等重み RRF は session@1 0.808 / evidence 0.806 で primary より良いが all@10 は 0.766。
- PPR は 500 問中 494 問で実行（5 問 `no_entity_seeds`、1 問 `empty_graph`）。平均 seed 数 5.62、平均反復 14.82（20 回上限前に収束するケースが多い）。

### 7.3 Stage3 full-500 参考値との比較

| 指標 | Stage3 full 500（既存結果、参考値） | 本実装 BM25-only | 本実装 primary (bm25_dense_ppr) |
|---|---|---|---|
| session_hit@10 | 0.844 | 0.936 | 0.936（k30 0.940） |
| all_answer_sessions_hit@10 | 0.750 | 0.770 | 0.780（k30 0.782） |
| evidence_turn_hit@10 | 0.780 | 0.810 | 0.794（eq_w1 0.806 / k100 0.800） |
| answerable evidence_turn_hit@10 | 0.817 | - | 0.834 |
| knowledge_update latest@10 | 0.9744 | 0.9615 | 0.9872 |
| knowledge_update stale-only | 0.0128 | 0.0385 | 0.0128 |
| abstention recall（abstention 30 問） | 0.300 | - | 0.3667（fixed gate on primary features） |
| over-abstention（answerable 470 問） | 0.1298 | - | 0.1532（同上） |
| latency p95 | 7.6277 ms（in-memory hot docs） | - | query 6.2982 ms / SQLite snapshot load を含むと 118.0163 ms |

- 出典: Stage3 参考値は `results/stage3/stage3_lme_s_cleaned_all.json` の `summary`（本サブエージェントでは再実行していない）。同ファイルの by-type（session@10 / evidence@10）: single-session-user .9143/.8429、multi-session .7970/.7293、single-session-preference .6333/.5333、temporal-reasoning .7820/.7368、knowledge-update .9872/.8974、single-session-assistant .9286/.8929。
- **比較の注意**: (1) 同一 500 問だがエンジンが異なる（Stage3 は Stage2Text 展開 S2 BM25 + salience/date/recency/session boost + verifier、本実装は 4000 字 index・別 tokenizer/stemmer・hash dense + entity PPR + RRF）。(2) 本実装の埋め込みは pretrained ではなく hash ベースライン。(3) Stage3 の latency は in-memory hot store の recall 時間、本実装の query_ms はロード済み `GraphIndex` に対する retrieval+features で、SQLite からのロード（p95 112.76 ms）を含まない。よって **精度比較は同一問題集合での参考比較、latency は定義不一致**として読むこと。
- 本実装が Stage3 参考値より高い session/all/KU 数値は、主に BM25 チャネル自体の特性差（Stage3 の S2 展開・スコア正規化・session boost 等を経ないシンプルな Okapi BM25 + 4000 字 index の方が LME の lexically 一致しやすい質問で top-10 に入りやすい等）に由来し得る。本レポートは Stage3 の劣化やグラフ手法の優越を主張しない。

### 7.4 質問タイプ別（primary, 全 500 問）

| question_type | n | session@10 | all_sessions@10 | evidence_turn@10 | multi-session ev recall@10 | KU latest@10 | KU stale-only | Stage3 参考 session@10 / evidence@10 |
|---|---|---|---|---|---|---|---|---|
| single-session-user | 70 | 0.9857 | 0.9857 | 0.8714 | - | - | - | 0.9143 / 0.8429 |
| multi-session | 133 | 0.9774 | 0.7368 | 0.8045 | 0.6147 | - | - | 0.7970 / 0.7293 |
| single-session-preference | 30 | 0.9333 | 0.9333 | 0.6333 | - | - | - | 0.6333 / 0.5333 |
| temporal-reasoning | 133 | 0.8045 | 0.4737 | 0.6842 | - | - | - | 0.7820 / 0.7368 |
| knowledge-update | 78 | 1.0000 | 0.9744 | 0.8718 | - | 0.9872 | 0.0128 | 0.9872 / 0.8974 |
| single-session-assistant | 56 | 1.0000 | 1.0000 | 0.9107 | - | - | - | 0.9286 / 0.8929 |

- `temporal-reasoning` は all_sessions@10 が 0.4737 と低く（Stage3 参考 0.6391）、evidence@10 も 0.6842（同 .7368）で、本実装の弱いカテゴリ。`multi-session` は session@10 0.9774 と高いが all_sessions@10 0.7368 / evidence recall 0.6147 にとどまり、2 つ目の根拠 session を取り切れないケースが残る。

### 7.5 Abstention / relevance predictor（公開 LME）

| 設定 | 対象 | abstention recall | over-abstention | accuracy | balanced accuracy |
|---|---|---|---|---|---|
| Stage3 参考（full 500） | 30 abs / 470 ans | 0.3000 | 0.1298 | - | - |
| Stage3 ミラー fixed gate（本実装 primary 特徴量、全 500） | 30 / 470 | 0.3667 | 0.1532 | 0.8180 | 0.6067 |
| 合成 dev 学習 predictor を cross-domain 適用（全 500、LME 未学習） | 30 / 470 | 0.0000 | 0.0255 | 0.9160 | 0.4872 |
| **in-domain calibration（明示的に別枠）**: fixed gate on LME test half | 11 / 236 | 0.3636 | 0.1059 | 0.8704 | 0.6289 |
| in-domain: learned logistic（LME dev half 学習、test half 評価） | 11 / 236 | 0.3636 | 0.2119 | 0.7692 | 0.5759 |
| in-domain: learned logistic on dev half（in-sample、校正用） | 19 / 234 | 0.8421 | 0.2094 | 0.7945 | 0.8164 |
| in-domain: simple threshold `focus_cov_w_top10 < 0.7776`（dev 調整、test half） | 11 / 236 | 0.3636 | 0.2585 | 0.7247 | 0.5526 |
| in-domain: dev 校正済み learned model を全 500 に適用（dev half は leakage） | 30 / 470 | 0.6667 | 0.2106 | 0.7820 | 0.7280 |
| in-domain: simple threshold を全 500 に適用（同上） | 30 / 470 | 0.6000 | 0.2574 | 0.7340 | 0.6713 |

- in-domain protocol split は Stage3 と同一の qid hash（`floorMod(qid.hashCode()*0x9E3779B9,100) < 50` = dev）。LME dev half は n=253（abs 19 / ans 234）、test half は n=247（abs 11 / ans 236）。学習モデルの校正 threshold は 0.91。
- **否定的結果を明記**: 合成 dev で学習した predictor は LME では abstention recall 0.0（abstention 30 問を 1 つも棄却できず、answerable の 2.55% だけ過剰棄却）で、**cross-domain では abstention に使えない**。LME dev half で再学習しても test half では fixed gate と同じ recall 0.3636 のまま over-abstention が 0.2119 に増え、balanced accuracy 0.5759 < fixed gate 0.6289。少数の abstention 例（dev 19 問）での多特徴学習は過学習し、単一閾値や fixed gate を超えなかった。公開 LME においては Stage3 ミラー fixed gate（recall 0.3667 / over 0.1532）が本実装の最良 abstention で、Stage3 参考（.300 / .1298）と比べ recall はやや高いが over-abstention もやや高い。
- fixed gate の棄却理由内訳（全 500、primary 特徴量）: `insufficient_sentence_evidence` 59、`insufficient_focus_coverage` 22、`low_relevance` 1、`top1_focus_coverage` 1（合計 83 問棄却 = abs 11 + answerable 72）。Stage3 の verifier はシノニム展開・文単位の別特徴を持つため、同じ閾値でも挙動は一致しない。

### 7.6 レイテンシ・リソース（公開 LME、n=500）

| 項目 | 値 |
|---|---|
| `query_ms`（retrieval + features、ロード済み `GraphIndex`） | p50 **3.42 ms** / p90 5.173 / p95 **6.2982 ms** / p99 9.6061 / max 26.0062 |
| `index_load_ms`（SQLite → `GraphIndex`） | p50 86.0057 ms / p90 103.3642 / p95 **112.7619 ms** / max 175.0993 |
| `query + load` | p50 89.5764 ms / p95 **118.0163 ms** |
| `index_build_ms` / 問（一時 DB 作成・schema・turn 投入・entity/postings/埋め込み生成含む） | p50 443.1965 / p95 569.2113 / mean 453.3305 ms → **0.9186 ms / passage** |
| phase p95 / mean | bm25 0.1382 / 0.0718 ms、dense 0.1838 / 0.1420 ms、ppr 1.5974 / 1.1680 ms、features 4.4694 / 2.1886 ms |
| SQLite DB bytes / 問 | mean 3,335,847.9 B（≈3.34 MB）/ median 3,342,336 B / p95 3,477,504 B / max 3,629,056 B（500 問合計 1.668 GB、一時 DB は順次再作成） |
| LME wall time | 276.08 s（benchmark 全体 321.74 s、`-Xmx1600m`） |
| heap / RSS（LME 終了時点） | heap used 55.3 MB / RSS 242.6 MB |
| 埋め込み | hash_char_word_d128, table_rows 0, fallbacks 0, coverage 1.0 |

---

## 8. Temporal validation suite（決定論的シナリオ）

`GraphBenchSynthetic.runTemporalValidation` を独立の一時 SQLite DB で実行。**41 / 41 checks passed（failed 0）**。

シナリオ: `addUpdate` による update chain old(t1) → mid(t2) → new(t3)（`archive:code` slot）、edge の supersede（e1→e2）、`rollbackUpdate(new)`、`invalidatePassage(mid)`、`deletePassage(mid)` tombstone。

| グループ | 検証内容（すべて passed） |
|---|---|
| 行・列保持（5） | 3 行維持（no hard delete）、old 行内容保持、old/mid の `valid_to=t_next`, `invalidated_at=expired_at=t_known`, `superseded_by=next`、new は open & not deleted |
| latest（1） | `latest(t4)` は new のみ |
| as-of-event-time（3） | t1→old、t2→mid、t3→new |
| as-known-at（3） | t1→old、t2→mid、t3→new（後続訂正を隠す） |
| history（2） | `history()` 3 行、`history(knownAt=t2+5d)` 2 行 |
| bitemporal as-of(T,K)（8） | (t1, t2-)→old、(t1, t2+)→空（t2+ の知識では old は失効済み）、(t1, t3+)→空、(t2, t1+)→空（未記録）、(t2, t2+)→mid、(t2, t3+)→空（superseded）、(t3, t2+)→空、(t3, t3+)→new |
| retrieval snapshot（3） | latest index は old を除外し new を top1、as-of-event-time index は old を返す、as-known-at index は mid を返す |
| edges（4） | edge latest は e2 のみ、history は両方、as-of-event-time(t1) は e1、e1 行は残り `invalidated_at=t2`, `superseded_by=e2` |
| rollback（3） | `rollbackUpdate(pNew)` で mid が latest に復帰、new は tombstone 化（行は残る）、history は tombstone を除外 |
| invalidate（4） | latest から消える、history には残る、asKnownAt(tInv-) では見える、asKnownAt(tInv+) では見えない |
| delete tombstone（4） | history 通常は pOld のみ、`includeDeleted(true)` で 3 行・`deleted_at=tDel` 保持、再 delete は false、最終行数 3 のまま |
| audit（1） | `temporal_events` に 7 件以上記録 |

---

## 9. Resource / scalability（合成コーパス、SQLite）

### 9.1 合成 scale コーパス（10k / 100k passages、SQLite、hash d64、cooccurrence edge off）

小語彙（entities 694: persons 200 / objects 150 / places 120 / attrs 50 / values 50 / colors 40 / orgs 30）のテンプレート生成 30 問（gold 30 docs、answer passage は 1 問 1 件）で、**長期記憶の実データではなくストレージ・retrieval コストの測定用**。`fastSqlite=true`, `maxMentionsPerPassage=24`, `hashDim=64`, `PPR α=0.5 / maxIter=20`。

| 指標 | 10,000 passages | 100,000 passages |
|---|---|---|
| raw content | 0.85 MB（845,240 B） | 8.45 MB（8,448,545 B） |
| SQLite DB bytes | **14,323,712 B（14.32 MB）** | **150,360,064 B（150.36 MB）** |
| embeddings BLOB（f32, dim 64） | 2,560,000 B | 25,600,000 B |
| index build 合計 / per passage | 1,786.0 ms / **0.1786 ms** | 16,736.9 ms / **0.1674 ms** |
| `loadIndex`（SQLite → snapshot） | 468.71 ms | 5,353.31 ms（5.35 s） |
| heap before build → after build → after load | 8.7 → 8.8 → 19.4 MB（snapshot +10.5 MB） | 8.7 → 8.9 → 115.0 MB（snapshot **+106.2 MB**） |
| RSS before → after load | 68.5 → 95.8 MB（+27.3 MB） | 106.3 → 490.1 MB（**+383.8 MB**） |
| query latency（30 問、全 variant + features）p50 / p95 / p99 | 9.944 / **11.0678** / 11.8918 ms | 126.5008 / **146.5779** / 151.7231 ms |
| phase p95: bm25 / dense / ppr / features | 0.107 / 0.8676 / 9.4841 / 0.2507 ms | 0.9118 / 11.1257 / **130.4334** / 0.4132 ms |
| table rows: passages / entities / passage_entities / postings / embeddings / edges | 10,000 / 694 / 92,991 / 90,054 / 10,000 / 0 | 100,000 / 694 / 928,949 / 899,982 / 100,000 / 0 |
| sanity query quality（30 問）session@10 / evidence@10 / session@1 | 1.0 / 1.0 / 1.0 | 1.0 / 1.0 / 1.0 |

### 9.2 圧縮・量子化（10k、i8）

| 項目 | f32 | i8（対称量子化、4B scale + 1B/次元） | 比 |
|---|---|---|---|
| DB bytes（10k） | 14,323,712 B（14.32 MB） | 12,386,304 B（12.39 MB） | **0.8647×** |
| embeddings BLOB 推定 | 2,560,000 B | 680,000 B | 0.2656× |

- i8 は埋め込み BLOB を約 1/4 にするが、10k では DB 全体の 18% 程度（postings/mentions/passages が支配的）のため DB 全体では 13.5% 減。i8 の検索品質への影響は本ベンチでは未測定（codec と storage roundtrip はテスト済み、コサイン 0.999 以上）。
- **Stage3（既存）との比較**: Stage3 の 100k SQLite snapshot は 23.70 MB（VACUUM 後 15.66 MB）・p95 7.87 ms だったのに対し、本グラフ記憶は 100k で **150.36 MB**・query p95 **146.58 ms**（PPR が 130.43 ms）。Stage3 は gzip chunk + delta-varint の圧縮スナップショットで hot 800 件をメモリ保持する設計、本実装は postings/mentions/embeddings を無圧縮で SQLite に持ち、毎クエリ全 PPR を回す設計のため、**サイズ・速度とも Stage3 目標（≤50 MB, ≤50 ms）には達していない**。グラフ PPR は 100k では反復 20 × 約 93 万 mention が支配的で、候補 subgraph 限定・反復数削減・warm start 等の最適化は未実施。10k は p95 11.07 ms だが、これは retrieval のみで SQLite ロード 0.47 s を含まない。

---

## 10. 限界と正直な注意（Limitations）

1. **公開 LongMemEval は既閲覧の公開ベンチであり unseen holdout ではない**。Stage 2/3 で既に使われており、本レポートの数値も「新しい未知データでの汎化性能」を意味しない。公開 LME を見てからのパラメータ調整は行っていない（PPR 重み 3.0 は合成 dev のみで選定）が、in-domain calibration（LME dev/test hash split）は同じ公開ベンチ内での校正であり、明示的に別枠として扱っている。
2. **外部 pretrained 埋め込みは実行時に不在だった**。合成・公開 LME とも dense はローカル hash embedding（`hash_char_word_d128`）のみ。公開 LME で dense 単独は weak（session@10 0.848 / evidence@10 0.654）で、`bm25_dense` は BM25 単独より evidence を下げた。**pretrained 埋め込み（例: potion-multilingual-128M）を入れた場合の dense / RRF の効果は未検証**であり、TSV を用意して再実行する必要がある。TSV に query ベクトルが無い場合は hash fallback になるため、passage と query の両方を同一 TSV に含めること。
3. **公開 LME で hybrid は BM25-only を全面支配していない**。primary（PPR w=3）は BM25-only より session@1（0.794 vs 0.838）、evidence_turn@10（0.794 vs 0.810）、evidence_recall（0.6727 vs 0.6896）、multi-session evidence recall（0.6147 vs 0.6239）で劣り、all_answer_sessions@10（0.780 vs 0.770）、multi-session all@10（0.7368 vs 0.7068）、KU latest（0.9872 vs 0.9615）、KU stale-only（0.0128 vs 0.0385）で勝つ。temporal-reasoning（session@10 0.8045 / all@10 0.4737）と multi-session の 2 session 目取り切り（evidence recall 0.6147）が弱点。k=30 が一部指標で primary よりわずかに良いが、単一実行・単一 seed の小さな差であり有意性は未検証。
4. **abstention は公開 LME では学習 predictor が fixed gate に勝てなかった**。合成 dev 学習 predictor の LME cross-domain 適用は recall 0.0000 / over-abstention 0.0255 で実用にならない。LME dev half 再学習でも test half で fixed gate と同 recall 0.3636、over-abstention は 0.2119（fixed gate 0.1059）と悪化。abstention 例が dev 19 / test 11 と少なく、多特徴 logistic は過学習気味。Stage3 ミラー fixed gate は閾値のみ Stage3 と同一で、特徴量定義（シノニムなし・文分割/被覆の統合方法）は完全同一ではないため、Stage3 の verifier を忠実再現した比較ではない。Stage3 参考値も既存 JSON からの引用で再実行していない。
5. **合成スイートは統制・敵対的で、open-domain の証拠ではない**。語彙が有限・テンプレートが規則的・並行 distractor が BM25 と hash dense を同時に埋めるよう設計されているため、PPR 単独が全 split で 1.0、等重み RRF が大きく劣るという極端な結果になった。PPR 重み 3.0 はこの合成 dev から選んだもので、実データへの一般化は保証されない。multi-session evidence recall は全 variant 1.0 で識別力がなく、KU も latest index からの除外により 1.0 になる。holdout は entity/attribute/value/place 語彙と関係語・疑問文の言い回しを変えたが、テンプレート機能語は dev/test と共有する。item 数（test answerable 84 / abstention 20）からくる統計誤差（概ね ±5〜10pt）を超える差のみを解釈すべき。paraphrase の hard 版は hash 埋め込みでは解けず 0.8125 にとどまる（外部埋め込みの効果測定用）。
6. **entity 抽出・グラフ構築は軽量ヒューリスティック**。LLM OpenIE / NER ではなく、大文字句・略語・語幹化 content word・CJK bigram による近似。共参照解決・関係 triple 抽出はなく、`edges` は proper entity 間の自動 co-occurrence（`cooccurrenceEdges=true` 時のみ）と明示 API による。**公開 LME 実行では速度優先で `cooccurrenceEdges=false` としたため `edges` テーブルは空**（schema・temporal edge 機能はテストと合成で検証）。`vocab` は postings からの VIEW（FTS ではない）。`query_embeddings` テーブルはスキーマのみでベンチでは未使用。日本語はトークナイザ/entity 抽出の単体テストのみで、日本語QAでの評価は未実施（LME は英語）。
7. **ストレージ・性能の制約**。公開 LME は 1 問ごとに一時 SQLite DB を作り直しており、**複数 turn をまたぐ永続 DB での長期運用や再起動は評価していない**。クエリごとに `loadIndex` で SQLite から全 snapshot を読み直すため、LME では query 単体 p95 6.30 ms に対し load p95 112.76 ms が支配的（Stage3 の p95 7.63 ms は in-memory hot store）。100k passages では DB 150.36 MB・query p95 146.58 ms（PPR 130.43 ms）で、Stage3 目標（≤50 MB / ≤50 ms）に未達。PPR の候補 subgraph 限定・反復削減・圧縮 postings 等は未実装。i8 量子化は 10k のサイズ比較のみ（DB 0.8647×）で検索品質への影響は未測定。`fastSqlite` は `journal_mode=MEMORY, synchronous=OFF` の一時 DB 用設定であり、クラッシュ耐久性は未検証。Android の `android.database.sqlite` 実装は書いていない（`GraphStore` インターフェースと標準 SQLite 方言への隔離のみ）。
8. **メモリ計測は best-effort**。`System.gc()` ヒント後の `Runtime` heap 使用量と Windows `tasklist` の RSS で、ピーク値や native SQLite キャッシュを含む精密値ではない（LME 終了時 heap 55.3 MB / RSS 242.6 MB、100k snapshot で heap +106.2 MB / RSS +383.8 MB）。
9. **評価は retrieval と abstention のみ**。回答生成・QA accuracy・faithfulness は評価していない。evidence recall は `has_answer` turn ベース、合成の overall 指標は LME 形式に合わせて abstention item を分母に含む一方、`answerable_*` は除外している。latency は Stage3 と定義が異なる（上記 7）。
10. **bi-temporal 意味論の前提**。`asOfEventTime(T)` は「現在の知識のまま event time T に有効だった値」を返すため、後で supersede された旧値も event time 上は返る（意図した仕様）。より厳密な「時点 K の知識で T に有効だった値」は `asOf(T, K)` を使う。`rollbackUpdate(newId)` は `superseded_by=newId` の旧行を 1 件復元して新行を tombstone 化する線形チェーン前提で、分岐する矛盾解決や複数事実の同時整合は扱わない。

---

## 11. 再現コマンド（PowerShell、research root で実行）

```powershell
$r    = "C:\Users\junca\OneDrive\文档\Default Project\Engawa-cognitive-intelligence-lab\research\cognitive-intelligence-lab"
$deps = "$env:LOCALAPPDATA\Temp\opencode\episodic\deps"
$cp   = "$deps\sqlite-jdbc-3.46.1.3.jar;$deps\slf4j-api-2.0.16.jar;$deps\slf4j-nop-2.0.16.jar"
$cls  = "$env:LOCALAPPDATA\Temp\opencode\subagent-c-classes"
New-Item -ItemType Directory -Force -Path $cls | Out-Null

# 1) compile (graph package + benchmark + test + existing Json codec; JDK 17)
$files  = @()
$files += Get-ChildItem "$r\java\src\dev\engawa\cognitive\graph","$r\java\bench\dev\engawa\cognitive\graph","$r\java\test\dev\engawa\cognitive\graph" -Recurse -Filter *.java | % FullName
$files += "$r\java\src\dev\engawa\episodic\Json.java"
javac -encoding UTF-8 -cp $cp -d $cls $files
# （リポジトリ全体コンパイルは java\src, java\bench, java\test の全 *.java を同じ $cp で javac すればよい。
#   他サブエージェントの並行作業で全体コンパイルが衝突する場合は上記の限定コンパイルを使う）

# 2) tests（84 checks）
java -Xmx1024m "-Dfile.encoding=UTF-8" -cp "$cls;$cp" dev.engawa.cognitive.graph.GraphMemoryTest "$env:LOCALAPPDATA\Temp\opencode\graph-tests-run"

# 3) full benchmark（合成 + temporal + 公開 LME 全 500 問 + scaling 10k/100k）
Set-Location $r
java -Xmx1600m "-Dfile.encoding=UTF-8" -cp "$cls;$cp" dev.engawa.cognitive.graph.GraphMemoryBenchmark `
  --work "$env:LOCALAPPDATA\Temp\opencode\graph-bench-final" `
  --out "results\graph\graph_memory_eval.json" `
  --export-synthetic "results\graph\synthetic_suite.json"

# 4) 外部 pretrained 埋め込みを使う場合（TSV 形式・ID 規約は §4）
java -Xmx1600m "-Dfile.encoding=UTF-8" -cp "$cls;$cp" dev.engawa.cognitive.graph.GraphMemoryBenchmark `
  --embeddings "<path>\synthetic_embeddings.tsv" `
  --lme-embeddings "<path>\lme_embeddings.tsv"
#   `%LOCALAPPDATA%\Temp\opencode\graph_work\synthetic_embeddings.tsv` と `lme_embeddings.tsv` に置けばフラグ不要で自動検出。
#   部分評価: --lme-limit 120（question_type × abstention の層化比例・決定論的抽出）、
#             --skip-lme / --skip-scale / --skip-scale-100k / --skip-synthetic
```

- `synthetic_suite.json` には全 item の passage（`external_id`, `content`, `session_id`, `turn_idx`, `event_time`, `created_at`, `has_answer`, `supersedes_external_id`）、query（`query`, `query_id`）、正解（`answer_passages`, `evidence_passages`, `stale_passage`, `gold_sessions`）が含まれる。外部埋め込み生成はこの JSON の `external_id` / `query_id` をそのまま使う。
- 公開 LME の TSV を作る場合は `longmemeval_s_cleaned.jsonl` の各 question について passage `lme:<question_id>:<session_id>:<turn_idx>`（`turn_idx` は元 `turns` 配列の 0-based index）、query `lme:<question_id>:question` を埋め込む。

---

## 12. 追加・変更ファイル（すべて新規、所有パスのみ）

- `java/src/dev/engawa/cognitive/graph/`（20 files）: `GraphConfig`, `GraphText`, `EntityExtractor`, `Mention`, `Passage`, `Edge`, `TimeQuery`, `GraphStore`, `GraphIndex`, `BM25Index`, `RankedList`, `RRF`, `PPR`, `FeatureVector`, `FixedGate`, `RelevancePredictor`, `FeatureExtractor`, `EmbeddingTable`, `GraphMemory`, `SqliteGraphStore`
- `java/test/dev/engawa/cognitive/graph/GraphMemoryTest.java`
- `java/bench/dev/engawa/cognitive/graph/`: `SyntheticSuite.java`, `GraphBenchSupport.java`, `GraphBenchSynthetic.java`, `GraphBenchLme.java`, `GraphMemoryBenchmark.java`
- `results/graph/graph_memory_eval.json`, `results/graph/synthetic_suite.json`
- `GRAPH_MEMORY_REPORT.md`
- 既存ファイルの変更なし。`git add` / `commit` なし。

---

## 12. 追記: 既存 pretrained 埋め込み (potion-base-8M) による合成スイート追試

初回評価では外部埋め込み TSV が実行時に無かったため、合成・公開 LME とも hash 埋め込み (hash_char_word_d128) で評価した。追加研究の既存技術比較として、**合成スイート engawa_graph_synthetic_v1 の全 237 item（passage 9,710 + query 237）** を MIT ライセンスの既存軽量モデル minishlab/potion-base-8M（256-d、モデルファイル 31.1 MB、CPU で 9,947 テキストを約 3 秒でエンコード）でベクトル化し、--embeddings 経由で再評価した。結果は 
esults/graph/graph_memory_potion_eval.json（合成のみ、LME・scaling・temporal は skip）。**公開 LME 500 問の pretrained dense 評価は実施していない**（246k passages の TSV が巨大なため。LME の数値は初回の hash 評価のまま）。

| 合成 test（answerable 84 問） | hash d128 primary | potion-base-8M primary | 差分 |
|---|---:|---:|---:|
| dense-only answerable session_hit@10 | 0.6905 | **0.7976** | +0.1071 |
| dense-only answerable evidence_turn_hit@10 | 0.6905 | **0.7738** | +0.0833 |
| bm25_dense (RRF) answerable session_hit@10 | 0.7024 | **0.7857** | +0.0833 |
| m25_dense_ppr (k=60, PPR w=3) answerable session_hit@10 | 0.9167 | **0.9286** | +0.0119 |
| 同 evidence_turn_hit@10 | 0.9048 | 0.9048 | 0.0000 |
| PPR-only answerable session_hit@10 | 1.0000 | 1.0000 | 0.0000 |

- 既存 pretrained 埋め込みは合成意味検索の dense 検索を明確に改善した（dense-only +10.7pt）。一方、この合成スイートは並列 distractor に対し entity-passage PPR が非常に強く（PPR-only 1.0）、PPR 重み 3 の RRF では end-to-end 改善は +1.2pt に留まる。dense 重みを上げる再調整はテストを見た後になるため行っていない（dev 選択の重みを固定）。
- 限界: (1) 合成スイートのみの追試で、公開 LME の pretrained dense/hybrid 効果は未検証。(2) モデル重みは一時キャッシュのみでリポジトリ非同梱、再現は knowledge/bench/run_embedding_eval.py 等で示した potion-base-8M の取得後、GraphMemoryBenchmark --embeddings <synthetic_embeddings.tsv> --skip-lme --skip-scale --skip-temporal による。(3) 合成 test は 84 answerable と小さく、+1.2pt は統計的に有意と主張しない。

