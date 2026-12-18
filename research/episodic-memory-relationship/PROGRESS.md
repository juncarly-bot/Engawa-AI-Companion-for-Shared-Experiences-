# PROGRESS — Engawa Episodic Memory & Relationship Intelligence

- ブランチ: `research/episodic-memory-relationship`
- 基準コミット: `19bef46`（`feature/phase9-cognition`）
- 作業 worktree: `Engawa-episodic-memory`（独立ブランチ、`main`・既存研究・Android 本体は未変更）

## 2026-12-19 04:25 P0: 監査・計画

- GitHub 最新状態を fetch。`origin/feature/phase9-cognition` は `19bef46`（参照基準と一致）。Phase 10 ブランチなし。Stage 7 はリモート未 push で、別 worktree `Engawa-research-stage7` に未コミット成果物があることを確認（参照のみ、変更しない）。
- Issue #20 確認: PC Companion Bridge は保留・対象外。Issue #18 の開発方針（無断マージ禁止、有料 API なし、端末内 LLM 不採用、Astra 封印データ不使用）を遵守。
- 既存実装・研究を確認:
  - Phase 9 `MemoryArchive`（active 500、gzip blob、`MemorySalientIndex`、top8 再水和、`correct`/`invalidate`/tombstone）
  - `MemoryIndex`（CJK bigram BM25 + mem0 正規化）、`MemoryRank`
  - Stage 3 選択的再水和（active .530→.882）、Stage 4 実本730日・数値索引、Stage 5 更新・混同・保留、Stage 2 忘却・削除
  - `research/autonomous-engine` M10 と 90 日データセット、Phase 8 `NarrativeMemory`
- 公開データ入手先とライセンスを確認: LongMemEval-cleaned（MIT、HF revision `98d7416`、S-cleaned 277MB / oracle 15MB を一時ディレクトリへ取得）、sqlite-jdbc 3.46.1.3（Apache-2.0、一時ディレクトリ）。
- 作業ブランチ `research/episodic-memory-relationship` と worktree `Engawa-episodic-memory` を作成。`RESEARCH_PLAN.md`・`RESEARCH_STATE.json` を保存。

### 次の作業
1. ~~Java ライブラリ本体 `dev.engawa.episodic` の実装~~（完了）
2. ~~テストスイート実行~~（完了）
3. 合成ベンチマーク（5 seeds × 10k/100k × 1/7/30/90/365/730 日）と B0 比較・アブレーション。
4. 公開実データ評価（LongMemEval / 青空文庫）。
5. レポート・Android 統合仕様・SHA256SUMS 作成、commit & push、リモート一致確認。

## 2026-12-19 05:10 P1: Java ライブラリ実装・テスト

- `java/src/dev/engawa/episodic/` に独立ライブラリを実装（JDK 標準ライブラリのみ、実行時依存なし）。
  - `Json`（依存なし JSON コーデック）、`Tokens`（CJK bigram・欧文語・漢数字/助数詞/カタカナ/エンティティ salient、英語助数詞、現在/過去/更新/否定 cue）
  - `MemoryRecord`（9 階層のうち永続 7 層、provenance、slot、予測/未解決の outcome、variants、感情・重要度・確信度）
  - `SqliteSchema` / `MemoryStore` / `JdbcSqliteStore`（hot テーブル・cold_meta・gzip cold_chunks・整数辞書つき cold postings・slots・tombstones・links・mentions・meta）
  - `InMemoryStore`（同じ gzip チャンク・postings 経路をシミュレート）
  - `EpisodicMemoryEngine`（短期/作業メモリ、remember/統合/ slot 更新/訂正/削除連鎖/予測答え合わせ/約束、hot/cold tier 維持、再水和ランキング、自発的想起、話題候補と言及制御、関係性プロファイル、gzip スナップショット、完全消去）
- テスト `TestSuite`（24 件、メモリ/SQLite 両方で 22 件＋SQLite 専用 2 件）: **24 passed / 0 failed**。主な検証: 階層の非永続性、千/零/助数詞、統合ガード（数値・否定・スコープ・AI 推測）、slot 更新と履歴、AI 推測による上書き拒否、訂正後の旧情報排除、予測・約束の答え合わせと派生削除、話題候補のクールダウン/セッション上限、自発的想起のスコープ分離・棄権・provenance 表示、hot/cold 削除と再起動、gzip スナップショット復元、eraseAll。
- 1,500 件 SQLite スモーク: hot=128 / cold=1,372 / DB 1.82 MB / p95 11.9 ms（40/40 ヒット）。小規模・合成の参考値。

### 次の作業
1. ~~合成ベンチマーク本体（generator / baseline B0 / ablations / horizons）を実装し、dev seed で調整~~（完了）
2. 5 seeds × 10k/100k の本計測。
3. 公開実データ（LongMemEval-cleaned S/oracle、青空文庫）評価。
4. レポート・Android 統合仕様・SHA256SUMS・最終 commit/push。

## 2026-12-19 06:20 P2: 合成ベンチマーク実装と dev seed 調整

- `SyntheticGenerator`（730 日、作品6・同姓同名キャラ、重要記憶、共同体験/感情、人物事実、助数詞/数値近傍誤り、順序ペア、好み/事実 slot 更新、明示訂正、予測、約束/目標、削除、統合ペア、自発的想起、話題候補、10万件 filler）と `SyntheticBenchmark`（horizon 別、B0 `BaselineFlatArchive`、アブレーション、再起動検査、失敗サンプル・遅延サンプル）を実装。
- dev seed 42 で発見・修正した問題:
  1. JSON parser の数値昇格（Long→Double）バグ。
  2. 工程トークンが content から落ちていたバグ（`lex:` 除去）→ 保持に修正。
  3. 助詞違いの日本語検索失敗（例: 記憶「猫が好き」/クエリ「猫の好み」）→ particle-skipped bigram（`s:猫好`）と prefs slot の仮想トークン「の好み」を追加。B0 は Phase 9 と同じ bigram のまま。
  4. 実体（作品名/人物名）一致だけで無関係クエリが通る誤記憶 → entity を salient スコアから除外し、content coverage による hard gate（`minCoverageGate`）を追加。誤記憶率 13.1%→0.0%（dev）。
  5. 旧 slot 更新の RAG 取りこぼし（「今の紅茶の好みは？」等）→ 上記の助詞スキップ＋仮想トークンで解消、`update_current` top10 1.00。
  6. 10万件で cold SQL が 340ms p95 → 原因は `cold_meta` 起点の join による postings 全走査。token_id 直接参照・1 クエリでの token 統計取得・`CROSS JOIN` による join 順固定・過剰共通トークン時の cold 検索スキップで **p95 9.9ms（100k, dev, d730）** に短縮。
  7. 話題候補の関連度が汎用語で飽和し、古い無関係 shared 記憶が上位に来る問題 → スコープ実体を関連度トークンから除外し、分母を全コンテキストトークンに変更、スコープ外は relevance≥0.30 を要求。話題評価はクエリ間の mention ledger を分離（`resetMentionLedger`）。
- dev seed 42 結果（full, SQLite, 20 分未満の調整時点）: 10k/100k とも 1/7/30/90/365/730 日で重要記憶 Recall@10 1.000、誤記憶率 0.000、旧情報誤採用率 0.000、削除再出現 0、話題 hit@3 1.00、自発関連 hit@3 1.00 / 無関係誤発火 0.00、p95 は 10k 4.0ms・100k 9.9ms（d730）。テスト 24/24 合格。

### 次の作業
1. full を 5 seeds × {10k, 100k} で本計測、B0 とアブレーション（seed 42 + 必要なら全 seed）を計測。
2. 公開実データ（LongMemEval-cleaned S/oracle、青空文庫）評価。
3. レポート・Android 統合仕様・SHA256SUMS・最終 commit/push。

## 2026-12-19 06:20 P3: 公開評価ハーネスとドキュメント整備、本計測開始

- `PublicBenchmark`（LongMemEval-cleaned S cleaned/oracle の streaming 評価、青空文庫チャンク評価、B0 比較）と `scripts/prepare_longmemeval.py`（277MB を 1 問ずつ `raw_decode` で変換）、`scripts/prepare_public_books.py`（青空文庫 HTML 取得→チャンク→一意数値/カタカナクエリ）、`summarize.py`、`update_checksums.py` を実装。
- B0 比較の公平性のため filler に一意の記録番号を付与（Phase 9 B0 の完全一致 dedup で 100k が 13k に縮んでいたため）。full / baseline を再計測中。
- `ANDROID_INTEGRATION_SPEC.md`、`LICENSE_AUDIT.md`、`DATA_LEAKAGE_AUDIT.md`、`REPRODUCE.md`、`FAILURE_ANALYSIS.md`（途中）、`BENCHMARK_RESULTS.md`（骨子）、`FINAL_REPORT.md`（骨子）を作成。
- テスト 24/24 合格（最新コード）。

### 次の作業
1. ablations（seed 42, 10k/100k）と公開実データ評価を完了。
2. 集計・最終レポート数値埋め・SHA256SUMS・最終 commit/push・リモート一致確認。

## 2026-12-19 06:45 P4: 全計測・集計・ドキュメント・最終化

- full（5 seeds × 10k/100k）: 全 60 条件で重要記憶 Recall@10 1.000、誤記憶率 0.000、旧情報誤採用率 0.000、削除再出現 0。p95 は 10k d730 平均 3.60ms、100k d730 平均 10.90ms（全条件 p95 最大 17.04ms）。再起動後も削除再出現 0・重要 Recall 1.000・p95 3.33/6.53ms。
- B0（Phase 9 相当、5 seeds × 10k/100k）: 100k d730 で重要 Recall 0.926、誤記憶率 0.060、履歴想起 0.000、自発関連 0.300、無関係誤発火 0.700、棄権 0.083、p95 23.29ms、heap 507MB / RSS 1,435MB。full が品質・速度・RAM で優位（SQLite 容量 250MB vs blob 3.65MB のトレードオフ）。
- アブレーション（seed 42、10k/100k）: hot_only 100k d730 重要 Recall 0.251・数値/同姓同名/順序 0.000、no_slot 旧情報誤採用 0.700、no_counter_scope 誤記憶 0.081・p95 21.24ms、no_abstention 誤記憶 0.062・無関係誤発火 0.750、no_merge 品質ほぼ同等、no_salient 合成ではほぼ無影響、all_hot 10k は heap 150MB・RSS 581MB・p95 22.26ms。
- 公開実データ（zero-shot）:
  - LongMemEval-cleaned S cleaned: full answerable session hit@10 0.932 / evidence 0.811 / KU 最新 0.962 / 棄権質問棄権率 0.000 / p95 4.44ms（B0: 0.960 / 0.881 / 0.987 / 0.000 / 39.27ms）。oracle: full 0.940 / B0 0.996（full の過剰棄権 5.96%）。公開英語会話では B0 に retrieval で劣る一方 9〜13 倍高速。語形変化・推薦質問・情報不足の棄権・multi-session 被覆が未解決。
  - 青空文庫 2 冊（1,230 チャンク、98 問）: full Recall@10 1.000 / Recall@1 0.969 / MRR 0.981 / p95 14.95ms（B0: Recall@10 1.000 / Recall@1 0.949 / p95 1.63ms）。
- テスト 24/24 合格（最新コード、`results/logs/test_suite.log`）。`summarize.py` で `results/BENCHMARK_TABLES.md`・CSV を生成。`FINAL_REPORT.md`・`BENCHMARK_RESULTS.md`・`FAILURE_ANALYSIS.md`・`ANDROID_INTEGRATION_SPEC.md` 等を最終化。
- 次: 最終 commit & push、SHA256SUMS 検証、リモート一致確認（マージ・リリースなし）。
