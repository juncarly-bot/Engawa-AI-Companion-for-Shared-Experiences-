# Engawa Episodic Memory & Relationship Intelligence

数か月〜数年間の共同体験を保持し、現在の状況に関連する記憶を自然に取り出すための独立研究です。Android 本体への統合は行わず、Java/Kotlin 移植可能な独立ライブラリ、評価ハーネス、移植仕様を `research/episodic-memory-relationship/` に保存します。

- 基準: `feature/phase9-cognition` `19bef4615dfadc61d0ce61494bfcbe2c0b885066`（Phase 9 最新）
- ブランチ: `research/episodic-memory-relationship`（`main`・既存研究・Android 本体は未変更）
- 制約遵守: PC Companion Bridge 対象外（Issue #20）、端末内汎用 LLM 不採用、VOICEVOX なし、有料 API 0 回、Astra 封印データ未アクセス、生メディア・個人情報・認証情報なし

## ドキュメント

| ファイル | 内容 |
|---|---|
| [RESEARCH_PLAN.md](RESEARCH_PLAN.md) | 既存研究の棚卸し、拡張方針、評価設計 |
| [FINAL_REPORT.md](FINAL_REPORT.md) | **最終報告**（実測、改善前後、未達、採用/不採用候補、処理負荷、保存先、コミット） |
| [BENCHMARK_RESULTS.md](BENCHMARK_RESULTS.md) | 合成評価と公開実データ評価の結果・比較表（自動集計 `results/BENCHMARK_TABLES.md` への案内） |
| [FAILURE_ANALYSIS.md](FAILURE_ANALYSIS.md) | 失敗・悪化した手法・原因切り分け・改善の記録 |
| [ANDROID_INTEGRATION_SPEC.md](ANDROID_INTEGRATION_SPEC.md) | Android 14+ への移植仕様・SQLite アダプタ・統合手順・未検証事項 |
| [REPRODUCE.md](REPRODUCE.md) | 再現手順（依存取得・コンパイル・テスト・評価・集計） |
| [LICENSE_AUDIT.md](LICENSE_AUDIT.md) | データ・依存・参照研究のライセンス監査 |
| [DATA_LEAKAGE_AUDIT.md](DATA_LEAKAGE_AUDIT.md) | 合成/公開/封印データの分離とリーク防止 |
| [PROGRESS.md](PROGRESS.md) / [RESEARCH_STATE.json](RESEARCH_STATE.json) | 進捗と再開用状態 |
| [SHA256SUMS.txt](SHA256SUMS.txt) | 成果物の SHA-256 一覧 |

## ライブラリ API（概要）

```java
EpisodicMemoryEngine engine = new EpisodicMemoryEngine(new InMemoryStore(), new EngineConfig());
// または Android: new AndroidSqliteStore(...); デスクトップ評価: new JdbcSqliteStore(Path.of("memory.db"))

engine.observeTurn("user", "今日は第3話を見た", now, work, personId);       // 短期記憶（非永続）
engine.remember(RememberRequest.of(Layer.EPISODIC, "第3話でミナが港で別れを告げた", Provenance.OBSERVED)
        .work("W1").person("ミナ", "p:W1:mina").importance(88).at(now, now), now);
RememberResult r = engine.setPreference("coffee", false, "コーヒーは苦手になった", Provenance.USER_STATED, later);
RecallResult res = engine.recall(RecallQuery.of("今のコーヒーの好みは？", later).limit(4));
String promptBlock = engine.renderForPrompt(res);                          // provenance ラベル付き。棄権時は推測禁止
RecallResult sp = engine.spontaneous(ContextSignal.at(now).scope("W1", "ミナ", "p:W1:mina")
        .screen("港の灯台の場面 ミナ"), 2);                                  // 自発的想起（クールダウン・上限つき）
List<TopicSuggestion> topics = engine.topicCandidates(ctx, 3, now);       // 関係性に基づく話題候補
engine.correct(oldId, replacement, now);  engine.delete(id, now);  engine.eraseAll(); engine.close();
```

- 階層: 短期・作業（揮発）／エピソード・意味・人物・共同体験・未解決事項・予測・感情記憶（永続7層）
- 保存: hot tier（メモリ内 BM25＋salient 索引）＋ cold tier（SQLite の gzip チャンク＋整数辞書 postings）。問い合わせ時に cold 候補を再水和して同一ランキングへ戻す。
- 一貫性: slot による現在値/履歴分離、`AI_INFERRED` によるユーザー確認済み上書き拒否、数値・助数詞・否定・スコープを跨ぐ統合の禁止、削除の連鎖（hot/cold/統合元/派生/slot 履歴）と tombstone。
- 依存: ライブラリ本体は **JDK 標準ライブラリのみ**（`JdbcSqliteStore` はデスクトップ評価用に sqlite-jdbc を別途使用。Android では `SQLiteDatabase` アダプタに置換）。

## ディレクトリ

| パス | 内容 |
|---|---|
| `java/src/dev/engawa/episodic/` | 独立ライブラリ本体（23 クラス、うち `JdbcSqliteStore` はデスクトップ評価用） |
| `java/test/dev/engawa/episodic/TestSuite.java` | 依存なしテスト（24 件、メモリ/SQLite 両方） |
| `java/bench/dev/engawa/episodic/` | 合成ベンチ（`SyntheticGenerator`, `SyntheticBenchmark`）、B0（`BaselineFlatArchive`）、公開実データ評価（`PublicBenchmark`） |
| `scripts/` | 依存取得・コンパイル・評価・公開データ準備・集計・チェックサム |
| `results/synthetic/` | 合成評価 JSON（full / baseline / ablations） |
| `results/public/` | 公開実データ評価 JSON（LongMemEval-cleaned S/oracle、青空文庫） |
| `results/synthetic_runs.csv`, `synthetic_summary_by_variant.csv`, `BENCHMARK_TABLES.md` | 集計 CSV・表 |
| `data/` | 公開データのマニフェスト（生データは含まない） |
