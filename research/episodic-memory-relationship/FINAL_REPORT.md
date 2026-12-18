# 最終報告 — Engawa Episodic Memory & Relationship Intelligence

- ブランチ: `research/episodic-memory-relationship`（基準 `feature/phase9-cognition` `19bef4615dfadc61d0ce61494bfcbe2c0b885066`）
- 保存先: `research/episodic-memory-relationship/`（worktree: `Engawa-episodic-memory`）
- 検証区分: **実測**（合成ベンチマーク、公開実データ評価、JVM テスト、SQLite 容量・レイテンシ・ヒープ/RSS）／**未検証**（Android 実機・エミュレーター、実ユーザー会話、画面 OCR・音声字幕の実テキスト品質、電池・発熱）／**未実施**（密ベクトル埋め込み、LLM 要約・書き換え、有料 API、VOICEVOX、PC Companion Bridge、Astra 封印データ）
- 制約遵守: Android 本体（`engawa/`）・`main`・既存研究ブランチは未変更。独立ブランチのみで実装・評価。有料 API 0 回。生メディア・個人情報・API キーなし。

## 0. エグゼクティブサマリー

| 目標 | full の実測（合成、5 seeds × 10k/100k × 1/7/30/90/365/730 日） | 判定 |
|---|---|---|
| 重要記憶 Recall@10 ≥ 95% | 全 60 条件で **1.000**（平均・最小とも） | **達成（合成内）** |
| 誤記憶率 ≤ 2% | 全 60 条件で **0.000** | **達成（合成内）** |
| 訂正後旧情報誤採用率 ≤ 1% | 全 60 条件で **0.000** | **達成（合成内）** |
| 削除済み記憶の再出現 0 件 | **0 件**（全クエリ・再起動後・gzip スナップショット・TestSuite） | **達成** |
| 検索 p95 ≤ 50 ms | 10k d730 平均 **3.60 ms**、100k d730 平均 **10.90 ms**、全 60 条件の p95 最大 **17.04 ms**（単発最大は 100k d730 で平均 51.98 ms） | **p95 達成（デスクトップ JVM）**。単発 max は一部 50ms 超、**Android 実機未検証** |

- **合成での改善**: Phase 9 相当のフラットアーカイブ B0 と比較して、100k・d730 で重要記憶 Recall@10 **92.6% → 100%**、誤記憶率 **6.0% → 0%**、履歴想起 **0% → 100%**、自発関連 hit@3 **30% → 100%**、無関係コンテキスト誤発火 **70% → 0%**、p95 **23.29 ms → 10.90 ms**、heap **507 MB → 120 MB**、RSS **1,435 MB → 544 MB**。ただし SQLite 容量は 3.65MB（B0 のメモリ上 gzip blob）→ 250MB と増える。
- **公開実データ（zero-shot、合成で固定した設定のまま）**:
  - LongMemEval-cleaned S cleaned（500 問、英語会話）: 回答可能 session hit@10 **93.2%**、evidence turn hit@10 **81.1%**、knowledge-update 最新セッション命中 **96.2%**、棄権質問の棄権率 **0%**、p95 **4.44 ms**（B0 はそれぞれ 96.0% / 88.1% / 98.7% / 0% / 39.27 ms）。**retrieval では B0 に約 3〜7pt 負けるが約 9 倍高速**。棄権質問の検出は失敗。
  - 青空文庫 2 冊（1,230 チャンク、一意な数値・カタカナ 98 問）: Recall@10 **100%**、Recall@1 **96.9%**、MRR **98.1%**、p95 **14.95 ms**。
- **率直な結論**: 合成の目標はすべて達成したが、合成クエリは gold と語彙を共有するため上限性能に近い。公開英語会話では語形変化・言い換え・推薦質問・情報不足の棄権で明確な弱点が出た。本研究の成果は「合成で検証可能な設計・実装・評価基盤と、その限界の特定」であり、実機・実運用での有効性は未検証である。改善候補は [FAILURE_ANALYSIS.md](FAILURE_ANALYSIS.md) §4.5 に整理した。

## 1. 既存研究・開発方針の確認

- GitHub 最新状態を fetch。`origin/feature/phase9-cognition` は参照基準 `19bef46` と一致（2026-12-19 03:35 JST）。**Phase 10 ブランチは存在しない**。
- **Stage 7**: リモートにコミット済みブランチは存在しない。別 worktree `Engawa-research-stage7` に未コミットの Stage 7 研究ファイル（`research/real-world-cognition-lab/stage7/`）が存在することを確認したが、他担当の作業ファイルのため**参照・変更せず**、本研究には取り込んでいない。
- **Issue #20**: PC Companion Bridge はプロジェクトオーナー決定により保留・現時点の開発対象外。既存試作（`prototype/pc-companion-bridge`）は変更せず、本研究では一切扱っていない。
- **Issue #18 / #10 / #19**: main への無断マージ禁止、有料 API なし、端末内汎用 LLM 不採用、VOICEVOX 後回し、Astra 封印データ不使用、独立評価セットの分離、を遵守した。
- 既存の長期記憶実装・研究を調査:
  - **Phase 9 `MemoryArchive` / `MemorySalientIndex` / `MemoryIndex`**（`19bef46`）: active 500 件、gzip+Base64 の単一 blob、salient-token（漢数字・アラビア数字・助数詞・カタカナ・語・entity）索引、archive top-8 の選択的再水和、`correct`/`invalidate`/tombstone。フラットな 13 フィールド Item。
  - **Phase 8 `NarrativeMemory` / `NarrativeRecall` / `Bond` / `Predictions` / `Diary`**: BM25＋mem0 正規化、時間的妥当性、ネタバレ防止、ユーザー発言のみを好みの証拠にする規則。
  - **Stage 1〜5 長期記憶研究**: 非破壊アーカイブ、選択的再水和（active .530→.882）、数値索引による数字検索改善（.628→1.00、実本730日 detail .942）、実本730日・更新/混同/削除/保留（Stage 5）、忘却・圧縮（Stage 2）、`research/autonomous-engine` M10（意味＋語彙、統合・忘却、reflection）と 90 日データセット。
- 本研究の差分（拡張点）: 9 階層の明示的モデル、SQLite 常駐の 2 層（hot 768＋cold gzip チャンク＋整数辞書 postings）、汎用 bigram と数値/salient を統合した cold 候補検索、助詞スキップ bigram、content coverage による棄権ゲート、slot 更新と誤り訂正の分離・権威順位、統合ガード（数値/助数詞/否定/スコープ/provenance）、削除の連鎖と完全消去、関係性プロファイル・話題候補・言及クールダウン、自発的想起、1/7/30/90/365/730 日 × 1万/10万件の統合ベンチマークと B0/アブレーション比較、公開実データ（英語会話・日本語小説）での zero-shot 検証。

## 2. 実装した独立ライブラリ（`java/src/dev/engawa/episodic/`、23 クラス）

- **依存**: ライブラリ本体は JDK 標準ライブラリのみ（`JdbcSqliteStore` のみデスクトップ評価で sqlite-jdbc 3.46.1.3 を使用し、同梱しない）。Android では `MemoryStore` を `SQLiteDatabase` で実装する（[ANDROID_INTEGRATION_SPEC.md](ANDROID_INTEGRATION_SPEC.md)）。
- **階層**: 短期（`observeTurn`, 24 件リング、非永続）／作業（`focusWorking`/`noteWorking`, 16 件、非永続）／永続 7 層（`EPISODIC`, `SEMANTIC`, `PERSON`, `SHARED_EXPERIENCE`, `UNRESOLVED`, `PREDICTION`, `EMOTIONAL`）。`SHORT_TERM`/`WORKING` の永続化要求は拒否。
- **発言と推測の区別**: `Provenance` 5 種（`USER_STATED`, `USER_CONFIRMED`, `OBSERVED`, `IMPORTED`, `AI_INFERRED`）と権威順位。`AI_INFERRED` はユーザー確認済み slot を上書きできず `conflict:` 行として隔離。`renderForPrompt` は「ユーザーが話したこと」「画面・音声などから観測したこと」「Engawaの推測（未確認）」「過去の情報」を明示し、根拠不足時は「関連する記憶は見つからなかった（推測で補わない）」を返す。返却テキストは常に保存済み本文またはその variant で、生成文を混ぜない。
- **記憶の統合と忘却**: 同一スコープ・同一層・同 provenance 区分・時間窓内の完全一致/高 Jaccard（0.80）類似のみ統合。数値・助数詞・否定・更新 cue の不一致、スコープ違い、`AI_INFERRED` とユーザー証拠の混合は統合しない。統合は `repeatCount`・重要度・感情・variants を保持し、統合元 ID は link と tombstone で追跡（統合元削除時は privacy-conservative に canonical ごと消去）。保持強度（重要度・感情・反復・時間減衰・層ボーナス）で hot/cold を決定し、原文は cold gzip チャンクに保持して必要時に再水和。
- **矛盾・訂正・削除**: `remember` の slot 更新は旧行を `SUPERSEDED`（`valid_to` 設定、履歴想起可）にして新行へ `supersedes`/`superseded_by` を張る。`correct` は誤りを `RETRACTED` にして置換（既定・履歴とも非返却）。`delete` は hot/cold 即時削除、tombstone、cold チャンク再圧縮、統合元/派生記憶/ slot 履歴鎖の連鎖削除。`eraseAll` は全テーブル削除＋`secure_delete`＋`VACUUM`、`nextId` は巻き戻さない。
- **検索・再水和**: query 解析（既知作品/人物の検出、scope、現在/過去/未解決 cue、counter 制約、content coverage tokens）→ hot プール＋SQLite cold postings 候補 → cold 候補は `chunk_id` ごとに gzip チャンクを LRU キャッシュ付きで再水和し、hot と同一プールで BM25＋salient＋coverage＋scope＋provenance＋recency＋emotion＋repetition＋現在 cue を再ランキング。content coverage hard gate とスコア閾値で棄権。
- **関係性・自発的想起**: `RelationshipProfile`（現在/履歴の好み、未解決の約束・目標、予測的中率、作品別進行・人物、共有成功/失敗・マイルストーン）。`topicCandidates` は固定テンプレート＋保存本文のみで表示文を作り、永続 mention ledger（7 日クールダウン、セッション 3 件、スコープ外は relevance≥0.30）で過剰言及を抑制。`spontaneous` は画面/音声/会話/時刻/スコープから検索し、45 秒間隔・セッション 3 件・同一記憶クールダウン・棄権ゲートを適用。
- **評価ハーネス**: `TestSuite`（24 件）、`SyntheticGenerator`/`SyntheticBenchmark`（full, B0, 7 アブレーション、再起動検査、失敗/遅延サンプル）、`BaselineFlatArchive`（Phase 9 相当）、`PublicBenchmark`（LongMemEval-cleaned、青空文庫）。

## 3. 合成評価（主評価・実測）

### 3.1 プロトコル

- `SyntheticGenerator` が seed ごとに決定的に生成する 730 日の創作世界（個人情報・実在作品なし）。作品 6、同姓同名キャラクター（ユウキ/ミナ/アキラ）、重要エピソード 125・共同体験/感情 36・人物/意味事実 30、同姓同名ペア 12 組、数値・助数詞近傍誤り 14 セット、順序ペア 10 組、好み slot 8＋更新 10、事実 slot 6＋更新 6、明示訂正 6、予測 8、約束/目標・共有・好みの話題アンカー（各 horizon）、削除 12、統合ペア 40、自発的想起ターゲット 60、一意の記録番号付き背景 filler。合計 add 件数は 10,000 / 100,000 件。
- 評価時点は 1 / 7 / 30 / 90 / 365 / 730 日。各時点までのイベントのみを時系列で ingest し、その時点の状態から生成したクエリ（未来情報なし）を評価。
- seeds: **42（dev、調整に使用）**、**101 / 202 / 303 / 404（held-out）**。スコア式・閾値・cold パラメータは dev seed 42 のみで調整し、その後固定。
- 指標定義は [BENCHMARK_RESULTS.md](BENCHMARK_RESULTS.md) §1.2 のとおり。数値はすべて JVM 内実測（SQLite 3.46.1.3、`-Xmx1400m`、逐次実行）。

### 3.2 目標達成状況（full、5 seeds × 2 sizes × 6 horizons = 60 条件）

| 目標 | 判定に使った実測 | 結果 | 判定 |
|---|---|---|---|
| 重要記憶 Recall@10 ≥ 95% | 全 60 条件の平均・最小 | 平均 1.000 / 最小 1.000（10k・100k、1〜730 日すべて） | **達成（合成内）** |
| 誤記憶率 ≤ 2% | 全 60 条件の誤記憶率 | 平均 0.000 / 最大 0.000（5 seeds すべて） | **達成（合成内）** |
| 訂正後旧情報誤採用率 ≤ 1% | 全 60 条件の `update_current` | 平均 0.000 / 最大 0.000 | **達成（合成内）** |
| 削除済み記憶の再出現 0 件 | 削除確認クエリ＋全クエリ＋再起動後＋gzip スナップショット＋TestSuite | 0 件（5 seeds × 2 sizes、再起動後も 0） | **達成** |
| 検索 p95 ≤ 50 ms | 明示 recall の p95（SQLite を含む） | 10k d730 平均 **3.60 ms**（2.82–4.39）、100k d730 平均 **10.90 ms**（8.18–13.95）。全 60 条件の p95 最大は **17.04 ms**（seed42・100k・d1）。単発最大は 100k d730 で平均 51.98 ms（43.35–63.93 ms） | **p95 は達成（デスクトップ JVM）**。単発 max は 50ms 超あり。**Android 実機未検証** |

**重要な但し書き**: 合成クエリは gold 記憶と主要語彙を共有するよう設計されているため、この 100% は制御された合成条件での成績であり、実世界の言い換え・曖昧質問・発話ゆれ・英語会話での達成を意味しない。公開実データ（§4）では明確に性能が低下する。

### 3.3 full の主要結果（5 seeds 平均、詳細は [BENCHMARK_RESULTS.md](BENCHMARK_RESULTS.md) §1.3）

| 条件 | 重要記憶 Recall@10 | 誤記憶率 | 旧情報誤採用率 | 削除再出現 | 数値/助数詞 Recall@10 | 同姓同名 Recall@10 | 順序ペア Recall@10 | 更新 top10 / top1 | 履歴想起 | 棄権率 | 自発関連 hit@3 | 自発無関係 誤発火 | 話題 hit@3 / 重複 | p50 / p95 ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 10k・d730 | 1.000 | 0.000 | 0.000 | 0 | 1.000 | 1.000 | 1.000 | 1.000 / 0.950 | 1.000 | 1.000 | 1.000 | 0.000 | 1.000 / 0 | 1.09 / 3.60 |
| 100k・d730 | 1.000 | 0.000 | 0.000 | 0 | 1.000 | 1.000 | 1.000 | 1.000 / 0.950 | 1.000 | 1.000 | 1.000 | 0.000 | 1.000 / 0 | 2.11 / 10.90 |

- 全 horizon・全 seed の詳細は `results/synthetic_summary_by_variant.csv` と `BENCHMARK_TABLES.md`。エラー 0、統合 40 件・slot 更新 16 件を全 seed で確認。
- 再起動後（SQLite close→再オープン、d730 で削除確認 12 問＋重要クエリ 80 問）: 削除再出現 0、重要記憶 Recall@10 1.000、p95 平均 3.33 ms（10k）/ 6.53 ms（100k）。
- テスト `TestSuite`: **24 passed / 0 failed**（メモリ・SQLite 両方、最新コードで再実行）。

### 3.4 改善前後（dev seed 42 の実測スナップショット）

| 段階 | 主な変更 | 10k d730 重要 Recall@10 / 誤記憶率 / 旧情報 / 削除再出現 / 更新 top10 / 話題 hit@3 | p95 10k d730 | p95 100k d730 |
|---|---|---|---|---|
| 初期実装 | 階層・cold tier・salient・coverage なし | 1.000 / 0.000 / 0.000 / 0 / 0.950 / 0.200 | 141.3 ms | — |
| 安定化 1 | 工程トークン修正、entity salience 分離、content coverage hard gate、助詞スキップ bigram、prefs 仮想トークン、失敗サンプル | 1.000 / 0.000 / 0.000 / 0 / 1.000 / 1.000 | 18.7 ms | — |
| 安定化 2 | token_id 直接参照・token 統計 1 SQL・`CROSS JOIN` join 順固定・低 df トークンのみ cold 検索、話題関連度修正、評価分離 | 1.000 / 0.000 / 0.000 / 0 / 1.000 / 1.000 | 4.0 ms | 9.9 ms |
| 最終（5 seeds） | filler 一意化（B0 比較公平化）、slot boost 等 | 上表のとおり | 平均 3.60 ms | 平均 10.90 ms |

- 誤記憶率は初期の dev h1 で **13.1%**（abstain 回答率 41.7%、自発無関係誤発火 66.7%）→ 修正後 **0.0%**。10k d730 の p95 は **141.3 ms → 3.60 ms（平均）**、100k d730 は **340.0 ms → 10.90 ms（平均）**。詳細な原因は [FAILURE_ANALYSIS.md](FAILURE_ANALYSIS.md)。

### 3.5 B0（Phase 9 相当フラットアーカイブ）比較（d730、5 seeds 平均）

| 件数 | 方式 | 重要記憶 Recall@10 | 更新 top10 | 履歴想起 | 誤記憶率 | 削除再出現 | 自発関連 hit@3 | 自発無関係 誤発火 | 棄権率 | p95 ms | ディスク/blob | heap / RSS MB |
|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 10k | full | **1.000** | **1.000** | **1.000** | **0.000** | 0 | **1.000** | **0.000** | **1.000** | **3.60** | SQLite 27.2 MB | **31 / 201** |
| 10k | B0 | 0.981 | 0.950 | 0.000 | 0.064 | 0 | 0.580 | 0.783 | 0.083 | 6.87 | gzip 0.40 MB | 52 / 217 |
| 100k | full | **1.000** | **1.000** | **1.000** | **0.000** | 0 | **1.000** | **0.000** | **1.000** | **10.90** | SQLite 250.0 MB | **120 / 544** |
| 100k | B0 | 0.926 | 0.850 | 0.000 | 0.060 | 0 | 0.300 | 0.700 | 0.083 | 23.29 | gzip 3.65 MB | 507 / 1,435 |

- B0 は 100k d730 で重要記憶 Recall@10 92.6%（95% 未達）・誤記憶率 6.0%（2% 未達）・履歴想起 0%・自発関連 30%・無関係誤発火 70%・棄権 8.3%。本研究 full はこれらをすべて改善し、p95 も約 2 倍速い。
- トレードオフ: full は SQLite 容量が大きい（postings 4.42M 行＋cold メタデータ）。B0 は容量が小さい代わりに全件をメモリに置き、heap 507MB / RSS 1.4GB を消費する。

### 3.6 アブレーション（seed 42、d730、実測。全 horizon は `BENCHMARK_TABLES.md` §3）

| 方式 | 件数 | 重要記憶 Recall@10 | 数値/助数詞 Recall@10 | 同姓同名 Recall@10 | 順序ペア Recall@10 | 更新 top10 | 旧情報誤採用率 | 誤記憶率 | 棄権率 | 自発関連 hit@3 | 自発無関係 誤発火 | p95 ms | heap / RSS MB |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **full** | 100k | **1.000** | **1.000** | **1.000** | **1.000** | **1.000** | **0.000** | **0.000** | **1.000** | **1.000** | **0.000** | **10.71** | **120 / 543** |
| hot_only（再水和なし） | 100k | 0.251 | 0.000 | 0.000 | 0.000 | 1.000 | 0.000 | 0.000 | 1.000 | 1.000 | 0.000 | 1.81 | 114 / 510 |
| no_salient | 100k | 1.000 | 1.000 | 1.000 | 1.000 | 1.000 | 0.000 | 0.000 | 1.000 | 1.000 | 0.000 | 9.54 | 120 / 533 |
| no_counter_scope | 100k | 1.000 | 1.000 | 1.000 | 1.000 | 1.000 | 0.000 | 0.081 | 1.000 | 1.000 | 0.000 | 21.24 | 120 / 549 |
| no_slot（slot 上書きなし） | 100k | 1.000 | 1.000 | 1.000 | 1.000 | 0.950 | **0.700** | 0.084 | 1.000 | 1.000 | 0.000 | 9.42 | 120 / 531 |
| no_abstention | 100k | 1.000 | 1.000 | 1.000 | 1.000 | 1.000 | 0.000 | **0.062** | **0.083** | 1.000 | **0.750** | 10.17 | 120 / 544 |
| no_merge | 100k | 1.000 | 1.000 | 1.000 | 1.000 | 1.000 | 0.000 | 0.000 | 1.000 | 1.000 | 0.000 | 10.14 | 120 / 550 |
| all_hot（10k、参考） | 10k | 1.000 | 1.000 | 1.000 | 1.000 | 1.000 | 0.000 | 0.000 | 1.000 | 1.000 | 0.000 | 22.26 | 150 / 581（full 10k は 31 / 231） |

- 再水和なし（hot_only）で重要記憶 Recall@10 25.1%・数値/同姓同名/順序 0%。slot 上書きなしで旧情報誤採用率 70.0%（d90 で 11.1%、d365 で 47.4% と進行）。counter/scope ガードなしで誤記憶率 8.1〜10.5%（かつ p95 21.2ms に悪化）。棄権なしで誤記憶率 6.2〜19.2%、自発無関係誤発火 75%。merge 無効化は品質にほぼ影響なし（統合は recall の主要因ではない）。salient 単独無効化は合成クエリではほぼ無影響（数値以外の内容語と counter 制約が残るため。単一漢数字クエリの必要性はユニットテストで確認）。all_hot は品質同等で RAM・p95 が大幅悪化（10k d730 で heap 150MB / RSS 581MB / p95 22.3ms）。

## 4. 公開実データ評価（合成とは分離、zero-shot、実測）

しきい値・重みは合成 dev seed 42 で固定したまま、公開データでは一切調整していない。生データは一時ディレクトリのみで、リポジトリには集計結果・短い失敗サンプルのみ保存。

### 4.1 LongMemEval-cleaned（MIT、英語会話記憶、S cleaned / oracle）

| データ | 方式 | 回答可能 session hit@1 | @5 | @10 | evidence turn hit@10 | 全 answer session hit@10 | KU 最新 session hit@10 | KU stale-only | 棄権質問の棄権率 | 回答可能の過剰棄権率 | p50 ms | p95 ms |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| S cleaned（500 問、平均 493 ターン/問） | **full** | 0.855 | 0.917 | **0.932** | **0.811** | **0.792** | 0.962 | 0.026 | **0.000** | 0.009 | **2.17** | **4.44** |
| S cleaned | B0 | 0.864 | 0.938 | **0.960** | **0.881** | **0.836** | 0.987 | 0.013 | 0.000 | 0.004 | 29.28 | 39.27 |
| oracle（証拠セッションのみ、500 問） | **full** | 0.940 | 0.940 | **0.940** | **0.811** | **0.828** | 0.962 | 0.026 | **0.100** | 0.060 | **0.31** | **0.73** |
| oracle | B0 | 0.996 | 0.996 | **0.996** | **0.964** | **0.966** | 1.000 | 0.000 | 0.000 | 0.004 | 1.45 | 3.46 |

S cleaned の質問種別（full、抜粋）: single-session-user session hit@10 **0.971**（evidence 0.843）、single-session-assistant **1.000**（0.893）、single-session-preference **0.700**（0.400、n=30）、multi-session **0.917**（evidence 0.714、全 answer session 0.587）、temporal-reasoning **0.902**（0.767）、knowledge-update **0.987**（0.885、最新セッション 0.962、stale-only 2.6%）。

- **失敗の切り分け**:
  1. **英語の語形変化**: 語形正規化がないため `doctors/doctor`、`attended/attend`、`festivals/festival`、`appointments/appointment` が不一致となり、coverage hard gate で棄却→過剰棄権（oracle 28/470 = 6.0%、S cleaned 4/470 = 0.9%）。B0 は棄権しないため単に候補を返して当たる。
  2. **推薦・好み質問**: single-session-preference は S cleaned で session hit@10 0.70・evidence 0.40、oracle では 8/30 を過剰棄権。依頼文と過去の好み発言の語彙が重ならない。
  3. **情報不足の棄権質問**: 棄権率 S cleaned 0/30、oracle 3/30。近い会話が haystack にあり表層語彙が一致するため、閾値ベース棄権では「前提の欠落」を検出できない。
  4. **セッション多様性**: multi-session の全 answer session 被覆 0.587。top10 が 1 セッションの複数ターンで埋まりやすい。
  5. **B0 との差**: B0 は active 500 件に全ターンが収まる S cleaned / oracle では棄権・coverage ゲートなしの単純 BM25 が有利に出た。一方 full は約 9〜13 倍高速（S cleaned p95 4.44 vs 39.27 ms）で、過剰棄権を除けば実用速度域にある。
- 1 問あたり投入: S cleaned 平均 171ms（平均 493 ターン、SQLite flush 含む）、oracle 平均 11ms。DB サイズ: S cleaned 平均 1.36MB/問、oracle 平均 0.15MB/問。全 500 問で S cleaned 119.3 秒、oracle 17.3 秒。

### 4.2 青空文庫「坊っちゃん」「こころ」（パブリックドメイン、1,230 チャンク、98 問）

| 方式 | Recall@1 | Recall@5 | Recall@10 | MRR@10 | p50 ms | p95 ms | 最大 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| **full** | **0.969** | **1.000** | **1.000** | **0.981** | 6.82 | 14.95 | 102.79 |
| B0 Phase 9 相当 | 0.949 | n/a | 1.000 | 0.971 | 0.34 | 1.63 | 6.54 |

- 種別 full: number 53 問 Recall@1 0.943 / Recall@10 1.000、katakana 45 問 Recall@1 1.000 / Recall@10 1.000。
- B0 は importance 55・person なしのため active 0 件となり、salient top-8 再水和のみで高速（p95 1.63ms）。一意語検索では Recall@10 は同等で、full は top1/MRR と汎用検索・棄権・スコープ機能で優位だが、この小規模・一意語条件での優位は限定的。full の p99/最大 102.8ms は cold チャンク再水和＋GC の単発スパイク。

## 5. 処理負荷・保存量（デスクトップ JVM 実測）

| 件数・データ | 検索 p50 / p95 ms | 単発最大（平均） | SQLite 容量 | cold gzip / 生推定 | cold postings 行 | heap / RSS MB | 投入時間 |
|---|---|---:|---:|---:|---:|---:|---:|
| 合成 10k（d730、5 seeds 平均） | 1.09 / 3.60 | 18.34 ms | 27.2 MB | 0.90 / 2.43 MB | 409,583 | 31 / 201 | 730 日累積 5.98 s |
| 合成 100k（d730、5 seeds 平均） | 2.11 / 10.90 | 51.98 ms | **250.0 MB** | 9.49 / 26.32 MB | **4,416,977** | **120 / 544** | **70.38 s**（seed 42: 71.3 s） |
| B0 100k（d730、5 seeds 平均） | — / 23.29 | — | メモリ上 gzip 3.65 MB | — | — | 507 / 1,435 | — |
| all_hot 10k（d730、seed 42） | 8.09 / 22.26 | 34.08 ms | 11.0 MB | — | — | 150 / 581 | 3.8 s |
| LongMemEval S cleaned（1 問平均、493 ターン） | 2.17 / 4.44 | 17.78 ms | 1.36 MB | — | — | — | 171 ms/問 |
| 青空文庫（1,230 チャンク） | 6.82 / 14.95 | 102.79 ms | 4.69 MB（close 時） | 0.16 / 0.36 MB | 88,674 | 226 / 350 | 3.07 s |

- 100k の検索内訳（seed 42、全 1,136 recall 累積）: cold SQL 0.20s、cold 再水和 1.20s、hot プール 0.21s、BM25/スコア 1.33s。cold チャンクキャッシュ hit 2,345 / miss 425。検索の支配要因は SQL ではなく候補スコアリングとチャンク再水和。
- 100k の DB 250MB の支配要因は cold postings 4.42M 行とメタデータ・インデックス。gzip チャンク本体は 9.49MB（生推定 26.32MB の 36.1%）。B0 より容量は大きいが、RAM を約 4 分の 1（heap）/ 約 2.7 分の 1（RSS）に抑える。
- 一括投入 70s/100k 件は 730 日分を 6 horizon で分割し、各 horizon で hot→cold 降格・gzip チャンク作成・postings 書き込みを行うデスクトップ実測。ライブ運用ではイベント単位の書き込み＋バッチ maintenance となるが、**既存データの一括移行時間と Android 実機での性能は未計測**。
- 再起動後（cold キャッシュ空）: d730 で削除再出現 0、重要記憶 Recall@10 1.000、p95 平均 3.33ms（10k）/ 6.53ms（100k）。**実機の SQLite・電池・発熱・起動時間は未計測**。

## 6. 未達・制約・未検証

1. **公開実データでの retrieval は B0 に敗北**（LongMemEval S cleaned: full 0.932 vs B0 0.960 session hit@10）。合成目標は達成したが、実世界の言い換え質問・英語形態素・推薦依頼への一般化は未達。合成の 100% を実運用性能と解釈してはならない。
2. **棄権質問（情報不足）の検出失敗**: 公開 LongMemEval の棄権質問は S cleaned 0/30、oracle 3/30。表層語彙ベースの棄権ゲートでは前提欠落を検出できない。
3. **single-session-preference の弱さ**（session hit@10 0.70、evidence 0.40）と **multi-session の全セッション被覆 0.59**。
4. **Android 実機・エミュレーター未検証**: `AndroidSqliteStore` は未実装（仕様のみ）、`androidTest` なし。p95・RAM・容量・電池・発熱・起動時間はデスクトップ JVM 実測のみ。`CROSS JOIN` のクエリプランが Android SQLite でも維持されるか未確認。
5. **Android 本体未統合**: `engawa/`・`main`・既存研究ブランチは未変更。`Store` v5 移行、`NarrativeMemory`/`Bond`/`Predictions`/`Diary`/`MuseOverlay`/`AutonomyHost` との接続は仕様のみ。
6. **100k all-hot アブレーション未実施**（10k のみ）。`-Xmx1400m` のメモリ予算では 100k 全件 hot は実行不能見込み。
7. **容量**: 100k で SQLite 250MB。postings の可変長圧縮・量子化・トークン選択の削減は未実施。Android のストレージと起動時ロードへの影響未検証。
8. **合成の限界**: filler は一意な記録番号を含むテンプレート生成、重要記憶クエリは gold と語彙共有。統合・忘却の評価は 40 統合ペア・12 削除・固定 5 seeds に限られる。閾値は dev seed 42 のみで調整し、公開データでの再調整はしていない。
9. **未実施の手法**: 密ベクトル埋め込み、LLM による要約・照合・棄権、英語ステミング、同義語展開、セッション多様性制約、画面 OCR・音声字幕の実テキスト評価。端末内汎用 LLM・有料 API・VOICEVOX・PC Companion Bridge は制約により対象外。Astra 封印データは未アクセス。
10. **単発レイテンシ**: p95 は全条件 50ms 未満だが、100k d730 の単発最大は平均 51.98ms（最大 63.93ms）、青空文庫で 102.8ms のスパイクあり。

## 7. 採用候補・不採用候補

### 採用候補（研究内で有効性を確認、Android 実機検証は条件付き）

1. **2 層記憶（hot 768＋SQLite cold tier）**: gzip チャンク＋整数辞書 postings＋必要時再水和。再水和なしでは 100k d730 の重要記憶 Recall@10 が 25.1% に崩壊し、all-hot では RAM・p95 が 4〜5 倍悪化した。
2. **SQLite 候補検索の設計**: `CROSS JOIN` で postings の token_id 範囲から駆動し、cold_meta を主キーで引く。token 統計は 1 SQL、postings 検索結果に `chunk_id` を含める。これがないと 100k で p95 340ms。
3. **トークン化**: 文字 bigram＋助詞スキップ bigram（`s:猫好`）＋漢数字/数字/助数詞/カタカナ/entity の salient。単一漢数字・助詞違いの日本語検索を改善。B0 は Phase 9 の bigram のまま比較。
4. **content coverage hard gate＋スコア閾値による棄権**（entity salience からの分離）: 合成で誤記憶率 13.1%→0%、無関係自発誤発火 66.7%→0%。ただし公開英語の言い換えには厳しすぎる（過剰棄権）ため、IDF 重み付け・語形正規化と組み合わせる必要がある（未検証）。
5. **slot 更新（SUPERSEDED、履歴保持）と誤り訂正（RETRACTED）の分離**、provenance 権威順位（AI 推測はユーザー確認済みを上書き不可、`conflict:` 隔離）。slot 上書きなしでは旧情報誤採用率 70%。
6. **統合ガード**（数値・助数詞・否定・スコープ・provenance・時間窓）と統合元削除時の canonical 連鎖削除。品質への影響は中立だが、重複観測の整理・反復/重要度更新・安全な削除のために有用。
7. **削除の連鎖と完全消去**（hot/cold 即時削除、cold チャンク再圧縮、tombstone、派生/統合元/slot 履歴鎖、`eraseAll`＋`secure_delete`＋`VACUUM`、`nextId` 非巻き戻し）。全評価で削除再出現 0。
8. **`RelationshipProfile` / `topicCandidates` / 言及制御**（固定テンプレート＋保存本文のみ、7 日クールダウン、45 秒間隔、セッション 3 件、スコープ外 relevance≥0.30）。合成で話題 hit@3 100%・重複言及 0・自発関連 hit@3 100%。
9. **`renderForPrompt` の provenance ラベルと棄権メッセージ**（ユーザー発言・観測・AI 推測・過去情報を明示、根拠不足時は推測で補わない）。
10. **独立評価ハーネス**（合成 dev/held-out、B0、アブレーション、公開データ分離、失敗・遅延サンプル自動記録、gzip/SHA-256 固定データ）。

### 不採用候補（悪化または危険を確認）

- entity 一致だけで関連と判定する salience、共通トークン overflow の無制限 cold 走査、助詞の単純全除去。
- 数値・助数詞・否定・スコープ・provenance を無視した近類似統合、AI 推論によるユーザー確認済み slot の上書き、訂正時の旧行物理削除（履歴喪失）。
- 全件 hot 保持（all-hot）や Phase 9 フラットアーカイブ B0 を本番既定にすること（100k で重要 Recall 92.6%・誤記憶率 6%・RSS 1.4GB）。
- 100k スケールで cold 再水和を使わない設計（重要 Recall 25.1%）、db 全体をメモリに載せる設計。
- 公開実データでの結果を見た後の閾値再調整（zero-shot の分離を守るため未実施。改善する場合は dev/held-out 分割を新設して行う）。
- 失敗・中立だった手法も記録: `no_salient` 単独無効化は合成でほぼ無影響（冗長性）、`no_merge` は品質にほぼ無影響（統合は recall の主要因ではない）、Aozora では B0 が p95 で大きく優位（一意語・小規模条件）。

## 8. 成果物・保存先・再現・コミット

### 8.1 保存先

- ブランチ: `research/episodic-memory-relationship`（origin に push 済み、リモート一致は最終節で確認）
- worktree / 保存先: `Engawa-episodic-memory/research/episodic-memory-relationship/`（リポジトリ相対）
- 既存の `main`・`feature/phase9-cognition`・研究ブランチ・`engawa/` 本体・他担当 worktree は未変更。マージ・リリースなし。

### 8.2 成果物一覧

| 区分 | パス | 内容 |
|---|---|---|
| 独立ライブラリ | `java/src/dev/engawa/episodic/`（23 クラス） | `EpisodicMemoryEngine`, `MemoryRecord`, `Tokens`, `Json`, `GzipCodec`, `SqliteSchema`, `MemoryStore`, `InMemoryStore`, `JdbcSqliteStore`, `RelationshipProfile`, 各種リクエスト/結果クラス |
| テスト | `java/test/dev/engawa/episodic/TestSuite.java` | 24 テスト（メモリ/SQLite 両方 22＋SQLite 専用 2）。最新実行: `results/logs/test_suite.log`（24 passed / 0 failed） |
| 合成評価 | `java/bench/dev/engawa/episodic/SyntheticGenerator.java`, `SyntheticBenchmark.java`, `BaselineFlatArchive.java`, `BenchUtil.java` | 合成世界生成、full/B0/アブレーション、再起動検査 |
| 公開実データ評価 | `java/bench/dev/engawa/episodic/PublicBenchmark.java`, `scripts/prepare_longmemeval.py`, `scripts/prepare_public_books.py` | LongMemEval-cleaned S/oracle、青空文庫チャンク評価 |
| 実行・集計 | `scripts/run_benchmarks.py`, `scripts/summarize.py`, `scripts/update_checksums.py` | 依存取得（SHA-256 固定）・コンパイル・逐次評価・集計・チェックサム |
| 合成結果 | `results/synthetic/`（40 JSON）、`results/synthetic_runs.csv`, `results/synthetic_summary_by_variant.csv`, `results/BENCHMARK_TABLES.md` | full 10 runs、baseline 10 runs、ablations 13 runs、horizon 別・失敗/遅延サンプル |
| 公開結果 | `results/public/longmemeval_s_cleaned.json`, `longmemeval_oracle.json`, `aozora_books.json`、`results/logs/` | 集計・per-question 概要・失敗サンプル、実行ログ |
| マニフェスト | `data/PUBLIC_DATASETS_MANIFEST.json` | 公開データ・依存の出典、revision、SHA-256、ライセンス（生データは非コミット） |
| ドキュメント | `README.md`, `RESEARCH_PLAN.md`, `FINAL_REPORT.md`, `BENCHMARK_RESULTS.md`, `FAILURE_ANALYSIS.md`, `ANDROID_INTEGRATION_SPEC.md`, `REPRODUCE.md`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`, `PROGRESS.md`, `RESEARCH_STATE.json` | 計画・結果・失敗・移植仕様・監査・再開用状態 |
| チェックサム | `SHA256SUMS.txt`, `COMMIT_METADATA.json` | 成果物 SHA-256 一覧、コミットメタデータ |

### 8.3 コミット履歴（このブランチ）

- `f688580`: 研究計画・状態（`RESEARCH_PLAN.md`, `RESEARCH_STATE.json`, `PROGRESS.md`）
- `1304b80`: 独立ライブラリ本体＋テスト 24 件
- `f13a1cd`: 合成ベンチマーク・B0・SQLite 最適化
- 本最終成果物コミット（公開評価・最終結果・ドキュメント・データマニフェスト・スクリプト）: `COMMIT_METADATA.json` の `content_commit` に記録
- SHA256SUMS 更新コミット（最終 HEAD）: `COMMIT_METADATA.json` と `SHA256SUMS.txt` を追加したコミット。ハッシュは最終報告（引き継ぎ）で連絡し、`git log -1 --format=%H` / `git ls-remote origin research/episodic-memory-relationship` で確認できる。

### 8.4 再現

```powershell
python research\episodic-memory-relationship\scripts\run_benchmarks.py --only all `
  --work "$env:TEMP\opencode\episodic-run" --deps "$env:TEMP\opencode\episodic-deps" `
  --results research\episodic-memory-relationship\results
```

詳細・個別実行・手動コンパイルは [REPRODUCE.md](REPRODUCE.md)。依存 jar・公開データは一時ディレクトリへ取得され、SHA-256 を固定値と照合する。有料 API・外部 LLM 呼び出しは 0 回。

### 8.5 検証区分の再掲

- **実測**: 合成ベンチマーク（5 seeds × 10k/100k × 6 horizons、B0、7 アブレーション、再起動）、公開実データ評価（LongMemEval-cleaned S/oracle 500 問ずつ、青空文庫 1,230 チャンク・98 問）、`TestSuite` 24 件、SQLite 容量・レイテンシ・heap/RSS。
- **未検証**: Android 実機・エミュレーター、`AndroidSqliteStore` 実装、`Store` 統合、実ユーザー会話、画面 OCR・音声字幕テキスト、電池・発熱・起動時間。
- **未実施**: 密ベクトル埋め込み、LLM 照合・要約、英語ステミング、同義語展開、セッション多様性制約、100k all-hot、Astra 封印データ、有料 API、VOICEVOX、PC Companion Bridge。
