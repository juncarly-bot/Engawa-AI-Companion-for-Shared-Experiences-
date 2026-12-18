# Engawa Episodic Memory & Relationship Intelligence — 研究計画

- ブランチ: `research/episodic-memory-relationship`
- 基準: `feature/phase9-cognition` `19bef4615dfadc61d0ce61494bfcbe2c0b885066`（Phase 9 最新）
- 参照: `research/perception-stage6` `4ce1af3`、`research/integrated-real-world-stage5` `6246f84`、Issue #20（PC Companion Bridge は保留・対象外）、`research/multimodal-stage7`（未コミットの Stage 7 作業が別 worktree に存在するため参照のみ・変更しない）
- 保存先: `research/episodic-memory-relationship/`
- 制約: Android 本体・`main`・既存研究ブランチは変更しない。独立した Java ライブラリ＋評価ハーネス＋移植仕様のみ。PC Companion Bridge、端末内汎用 LLM、VOICEVOX、有料 API は対象外。Astra 封印データにはアクセスしない。

## 1. 既存研究の棚卸しと差分

| 既存成果 | 内容 | 本研究での拡張 |
|---|---|---|
| Phase 9 `MemoryArchive` / `MemorySalientIndex` (`19bef46`) | フラットな Item、active 500 件、gzip blob、salient-token 索引、archive top8 再水和、`correct`/`invalidate`/削除 tombstone | 階層（短期/作業/エピソード/意味/人物/共同体験/未解決/予測/感情）、SQLite 常駐の cold tier＋gzip チャンク再水和、汎用 bigram postings による archive 候補検索、類似統合と削除連鎖、slot による旧情報/現在情報の分離 |
| Stage 3/4/5 長期記憶研究 (`b88d60d`/`4d00f9d`/`405f` 系、`6246f84`) | 非破壊アーカイブ、選択的再水和、salient 数値索引、更新・削除・保留の評価（合成中心、実本は自動検索質問） | 1/7/30/90/365/730 日 × 1万/10万件の統合ベンチ、訂正・削除・同姓同名・類似イベント・数値・順序・作品混同・自発的想起・話題提示・過剰言及まで一つの評価系に統合 |
| Phase 8 `NarrativeMemory` / `MemoryIndex` (`feature/phase8-memory`) | 作品グラフ、BM25、時間的妥当性、ネタバレ防止 | 作品・人物スコープと `personId` による同姓同名分離、関係性プロファイルと話題候補、言及クールダウン |
| `research/autonomous-engine` M10 | 意味＋語彙のハイブリッド、統合・忘却、reflection | 汎用埋め込み・LLM 蒸留は使わず、端末内で説明可能な語彙・salient・時系列・slot 規則に限定 |
| Issue #20 | PC Companion Bridge は保留 | 一切扱わない |

## 2. 研究項目と実装方針

1. **記憶の階層化**: 短期（セッション内リングバッファ、非永続）・作業（注目項目、非永続）・エピソード・意味・人物・共同体験・未解決事項・予測と答え合わせ・感情記憶を明示的な型として持つ。ユーザー発言（`USER_STATED`/`USER_CONFIRMED`）と AI 推測（`AI_INFERRED`）と観測（`OBSERVED`）を別列・別ラベルで保持。
2. **統合と忘却**: 同一スコープ・同一出来事の近類似記憶を統合（数値・助数詞・否定・スコープが食い違う場合は統合しない）。保持強度 = 重要度・感情・反復・アクセス・時間減衰。hot tier（メモリ索引）と cold tier（SQLite の gzip チャンク＋postings）を分離し、必要時に再水和。slot ベースの知識更新は旧行を `SUPERSEDED` として履歴保持し、誤り訂正は `RETRACTED` として既定検索から除外。削除は tombstone＋チャンク書き換え＋統合元/派生記憶の連鎖削除＋`VACUUM`/`eraseAll`。
3. **関係性の継続**: slot 履歴（好みの変化・約束・目標）、共有作品/人物/進行状況、成功/失敗の共同体験、予測的中率。`RelationshipProfile` と `topicCandidates`、およびクールダウン・セッション上限つき `MentionControl` で過剰な過去発言の持ち出しを抑制。
4. **自発的想起**: `ContextSignal`（画面テキスト・音声・会話・時刻・作品/人物スコープ）から検索。明示質問なしでも関連検出するが、内容トークン被覆・スコア閾値・スコープ厳格化・言及制御で無関係な記憶と過剰言及を防ぐ。結果には常に provenance・confidence・evidence id を付与し、AI 推測をユーザー発言として整形しない。根拠不足時は棄権（abstain）。
5. **長期ベンチマーク**:
   - 合成評価（主評価）: 5 seeds、1/7/30/90/365/730 日、1万/10万件。重要記憶 Recall@10、誤記憶率、訂正後旧情報誤採用率、削除済み再出現、検索 p95、SQLite 容量、RAM。
   - 公開実データ評価（分離）: LongMemEval-cleaned（MIT、S/ oracle）による会話記憶検索・棄権、および青空文庫のパブリックドメイン小説2冊（日本語実テキスト）による数値・カタカナ検索。しきい値・重みは合成 dev seed のみで調整し、公開データは調整に使わない。
6. **比較**: Phase 9 相当のフラットアーカイブ（B0）と本エンジンのアブレーションを同一合成データで比較。悪化した手法も記録。

## 3. 目標値（合成評価）

| 指標 | 目標 |
|---|---|
| 重要記憶 Recall@10 | ≥ 95% |
| 誤記憶率 | ≤ 2% |
| 訂正後旧情報誤採用率 | ≤ 1% |
| 削除済み記憶の再出現 | 0 件 |
| 検索 p95（1万/10万件、SQLite） | ≤ 50 ms |

未達の場合は原因を切り分け、可能な改善を実施して再評価し、最終報告に未達を明記する。

## 4. 成果物

- `java/` 独立ライブラリ（`dev.engawa.episodic`、JDK 17 / Android 14+ で移植可能。実行時依存は sqlite-jdbc のみベンチ用で、ライブラリ本体は JDK 標準ライブラリのみ）
- テストスイート、合成ベンチマーク、公開データ評価、比較・アブレーション
- `results/` の JSON/CSV、`FINAL_REPORT.md`、`FAILURE_ANALYSIS.md`、`ANDROID_INTEGRATION_SPEC.md`、`REPRODUCE.md`、`LICENSE_AUDIT.md`、`DATA_LEAKAGE_AUDIT.md`
- `SHA256SUMS.txt`、`PROGRESS.md`、`RESEARCH_STATE.json`
