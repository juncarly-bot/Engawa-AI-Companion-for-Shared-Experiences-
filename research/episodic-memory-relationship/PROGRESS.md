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
1. Java ライブラリ本体 `dev.engawa.episodic` の実装（Tokens / Json / Store / JdbcSqliteStore / InMemoryStore / EpisodicMemoryEngine / MentionControl / RelationshipProfile）。
2. テストスイート実行。
3. 合成ベンチマーク（5 seeds × 10k/100k × 1/7/30/90/365/730 日）と B0 比較・アブレーション。
4. 公開実データ評価（LongMemEval / 青空文庫）。
5. レポート・Android 統合仕様・SHA256SUMS 作成、commit & push、リモート一致確認。
