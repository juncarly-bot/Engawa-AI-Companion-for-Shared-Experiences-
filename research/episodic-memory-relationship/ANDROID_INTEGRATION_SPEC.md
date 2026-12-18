# Android 統合仕様・移植手順（独立研究 → Engawa 本体）

- 状態: **研究試作・Android 本体未統合**（このブランチでは `engawa/` 配下を変更していない）
- 対象: Android 14 以上（`minSdk 34`, `targetSdk 35`, Java 17 source/target）
- 前提: Phase 9 `feature/phase9-cognition` `19bef46` の `Store`（SQLite v4, `entries` / `narrative`）、`MemoryArchive`、`MemoryIndex`、`Mood`、`StoryGraph`、`Bond`、`Predictions`、`Diary`、`MuseOverlay`、`PlaybackService` が存在する。
- 禁止・対象外: PC Companion Bridge（Issue #20 で保留）、端末内汎用 LLM、VOICEVOX、有料 API、生画面・生音声の保存。Astra 封印データ不使用。

## 1. 移植するもの

| 研究側（`java/src/dev/engawa/episodic/`） | Android 側の扱い |
|---|---|
| `Json`, `Tokens`, `GzipCodec`, `MemoryRecord`, `RememberRequest`, `RememberResult`, `RecallQuery`, `RecallHit`, `RecallResult`, `ContextSignal`, `TopicSuggestion`, `RelationshipProfile`, `EngineConfig`, `EngineStats`, `ColdMeta`, `ColdQueryFilter`, `ColdHit`, `TokenStat`, `MemoryStore`, `InMemoryStore`, `EpisodicMemoryEngine`, `SqliteSchema` | **そのままコピー可**（JDK 標準ライブラリのみ。`java.time`・`java.sql`・`java.nio.file`・`ProcessHandle` 不使用） |
| `JdbcSqliteStore` | **移植しない**（デスクトップ評価専用。sqlite-jdbc は Android に入れない） |
| `BaselineFlatArchive`, `SyntheticGenerator`, `SyntheticBenchmark`, `BenchUtil`, `PublicBenchmark` | 移植しない（研究評価用。Android の単体テストへは必要なテストケースだけ持っていく） |

- 置き場所の例: `engawa/app/src/main/java/dev/muse/plus/episodic/`（パッケージ宣言は `dev.engawa.episodic` のままでも、`dev.muse.plus.episodic` に一括変更してもよい。研究側との差分比較を容易にするため、当面はパッケージ変更なしを推奨）。
- `EpisodicMemoryEngine` は `synchronized` で単一インスタンスを保護する。UI スレッドから直接呼ばず、単一ライターの `ExecutorService` 上で実行する（§5）。
- 確認済み API 互換性: Phase 9 本体コードが既に `record`、`switch` 式、`String.strip()`、`List.of` 等を使用しており、`minSdk 34` + AGP の desugaring で問題ない。`java.util.zip.GZIPOutputStream/GZIPInputStream`、`java.security.MessageDigest`、`java.text.Normalizer`、`java.util.Base64` は Android API 34 で利用可能。

## 2. 永続化アダプタ `AndroidSqliteStore`

### 2.1 DB の置き場所（2 案）

| 案 | 内容 | 長所 | 短所 | 推奨 |
|---|---|---|---|---|
| A. 別 DB `episodic-memory.db` | `SQLiteOpenHelper` を新設し、`SqliteSchema.DDL` を `onCreate` で実行。`context.getDatabasePath("episodic-memory.db")` | 既存 `Store` v4 スキーマ・移行・既存機能への影響ゼロ。段階導入・ロールバック容易 | 既存 `entries`/`narrative` との二重管理・移行処理が必要 | **第一候補**（Phase 10 以降の実機検証向け） |
| B. 既存 `Store` に統合（v5） | `Store.VERSION = 5`、`onUpgrade` で `SqliteSchema.DDL` を実行。`entries` の memory 行を `episodic` へ移行 | 単一 DB・単一トランザクション・既存削除連鎖と直結 | 既存 DB スキーマ変更を伴う。ロールバックと移行テストが重い | 実機で安定後の第二段階 |

### 2.2 実装すべきメソッド（`MemoryStore` インタフェース）

| メソッド群 | 対応する SQL / Android API |
|---|---|
| `open/close` | `SQLiteOpenHelper.getWritableDatabase()` / `close()`（共有 DB の場合は `Store` の DB を借り、`close` では閉じない） |
| `begin/commit/rollback` | `db.beginTransaction()` / `setTransactionSuccessful()` + `endTransaction()` / `endTransaction()`（`beginTransactionNonExclusive()` は WAL 時） |
| `putHot/getHot/allHot/removeHot/countHot` | `hot_memories` テーブルへの `INSERT OR REPLACE` / `query` / `DELETE`。`variants` は JSON 文字列、`tags` は CSV |
| `putColdMeta/getColdMeta/allColdMeta/coldMetaByWork/removeColdMeta/countCold/coldWorks/countColdByLayer` | `cold_meta` テーブル。`coldWorks` は `SELECT DISTINCT work FROM cold_meta WHERE work <> ''` |
| `readChunk/writeChunk/deleteChunk/chunkIds/chunkBlobBytes/chunkRawBytes` | `cold_chunks` テーブル。BLOB は `SQLiteStatement.bindBlob` または `ContentValues.put(String, byte[])`、読みは `Cursor.getBlob` |
| `putPostings/putPostingsBatch/removePostings/searchColdPostings/tokenStats/tokenDf/coldTokenRows` | `tokens` / `postings` テーブル。`searchColdPostings` は §2.3 の SQL をそのまま使用 |
| `putSlot/getSlot/removeSlot/allSlots` | `slots` テーブル |
| `addTombstone/isTombstoned/tombstoneIds/putLink/linkTarget/linkRelation/linkSourcesTo/removeLink` | `tombstones` / `links` テーブル |
| `putMention/getMention/clearMentions` | `mentions` テーブル |
| `getMeta/putMeta` | `meta` テーブル（`next_id`, `next_chunk_id`） |
| `checkpoint/vacuum/eraseAll/storageBytes` | WAL チェックポイント（`PRAGMA wal_checkpoint(TRUNCATE)` は結果を返すため `rawQuery` + `moveToFirst`）、`VACUUM`、`eraseAll` は全テーブル DELETE 後に `VACUUM`（`PRAGMA secure_delete=ON` を `rawQuery` で設定してから）、`storageBytes` は `getDatabasePath` のファイルサイズ合計 |

### 2.3 クリティカルな SQL（変更禁止）

```sql
-- 候補検索: token_id の範囲スキャンで postings を駆動し、cold_meta は主キーで引く。
-- JOIN 順を固定するため CROSS JOIN を使う。CROSS JOIN を外すと cold_meta 起点の計画になり
-- 10万件で p95 が 10ms → 340ms に悪化することを実測済み（FAILURE_ANALYSIS.md）。
SELECT p.memory_id, c.chunk_id, SUM(p.weight) AS s
FROM postings p
CROSS JOIN cold_meta c ON c.id = p.memory_id
WHERE p.token_id IN (?, ?, ...)
  AND (c.work = ? OR c.work = '')
  AND (c.person_id = ? OR c.person_id = '')
  AND c.status = 'active' AND (c.valid_to = 0 OR c.valid_to > ?)
GROUP BY p.memory_id
ORDER BY s DESC, p.memory_id DESC
LIMIT ?;
```

- `SqliteSchema.DDL` の `WITHOUT ROWID`、`CREATE INDEX IF NOT EXISTS`、`ON CONFLICT ... DO UPDATE` は Android 14 の SQLite（3.42 系）で利用可能。`RETURNING` は使っていない。
- `putPostingsBatch` は大きなバッチ（数万件）を 1 トランザクションで実行すると UI を止めうるため、呼び出し側で 5,000〜10,000 件ごとに分割し、各バッチ間で `Thread.yield()` やワーカー継続を行う。
- `storageBytes()` は研究実装ではファイルサイズを返す。Android 版では `File(dbPath).length()`（+ `-wal`）で代用する。

### 2.4 `inMemoryStore` の扱い

- 単体テスト・プレビュー用に `InMemoryStore` を同梱してよい。gzip チャンク・postings・tombstone・mention の挙動は SQLite 版と同じコードパスを通る。
- アプリの既定は SQLite。`InMemoryStore` は再起動で消えるため本番データには使わない。

## 3. 既存 `Store` / 機能への接続点（Phase 10 実装案）

| Engawa 既存機能 | 接続内容 | 注意 |
|---|---|---|
| `Store.entries`（承認済み記憶） | 起動時または `Store.memoryArchive()` で `rows("memory", 10000)` を `RememberRequest` に変換して `remember`（`sourceRef="entry:<id>"`, `provenance` は user→`USER_STATED` / ai→`AI_INFERRED`、`layer` は kind から EPISODIC/SEMANTIC/UNRESOLVED へ）。以後はデュアルライトまたは新規書き込みを `EpisodicMemoryEngine` に寄せる | 既存 `entries` 行は削除・編集・インポート・完全消去の経路をすべて `engine.delete/deleteWork/eraseAll` と同期する。`MemoryArchive`（Phase 9）とは機能が重複するため、移行完了後にどちらかを読み取り元として一本化する（併存時は `MemoryArchive` を書き込み停止） |
| `NarrativeMemory`（`StoryGraph`/`Bond`/`Predictions`） | 作品・人物スコープ（`work` タイトル、`person` 表示名、`personId` は `workKey + ":" + personKey` 等の安定 ID）を共有。`Bond` の好みはユーザー発言のみ `setPreference` へ。`Predictions` は `PREDICTION` レイヤーへ写し、確定時に `resolvePrediction`。`NarrativeRecall` は当分維持し、話題候補は `topicCandidates` を併用 | 既存の 1,676 tick パリティ・日記・タブ挙動を壊さない。`Bond` の AI 推測は `AI_INFERRED` のまま扱い、ユーザー確認後のみ `USER_CONFIRMED` |
| `MuseOverlay`（観測ループ） | `PlaybackWords.Result` / OCR 字幕 / `CognitionEvent` / ユーザー発話を短いイベントに変換し、`observeTurn`（短期）と、許可された重要イベントのみ `remember(EPISODIC, OBSERVED)` に渡す。`ContextSignal`（`screenText` は OCR の短い断片、`audioText` は再生字幕、`conversationText` は直近ユーザー発言、`work`, `personId`, `now`, `mediaMs`, `sessionKey`）を組み立て、`spontaneous` を呼ぶ | 生画面・生音声・スクリーンショットは保存しない。既存の `PlaybackGate`・許可アプリ・`FLAG_SECURE`・機密判定・キーボード停止をバイパスしない。`spontaneous` は 45 秒間隔・1 セッション 3 件・同一記憶 7 日クールダウンを守る |
| `AutonomyHost` / プロンプト生成 | 明示質問や発話直前に `recall(RecallQuery)` を呼び、`renderForPrompt(result)` の文字列だけをプロンプトへ挿入。`AI_INFERRED` は「Engawaの推測（未確認）」、`SUPERSEDED` は「過去の情報」と明示され、ユーザー発言と混ざらない | `RecallResult.abstained` のときは「関連する記憶は見つからなかった（推測で補わない）」を使い、モデルに補完させない。トークン上限のため `limit=4〜6` を推奨 |
| `Predictions` / 答え合わせ | 予想登録は `layer=PREDICTION, outcome=OPEN, dueAt=...`。確定時 `resolvePrediction(id, correct, actual, now)` が `SHARED_EXPERIENCE` の答え合わせ記憶を派生作成 | 派生記憶は元予想削除時に連鎖削除される |
| `Diary` / 人物・思い出タブ | `relationship(now)` の `preferences` / `openPromises` / `works` を表示。`topicCandidates` は「話題候補」として UI に出すだけに留め、自動発話は既存の `CoViewingDirector` / 発話抑制を通す | ユーザーが「記憶を削除」したら `engine.delete`、作品ごと削除は `engine.deleteWork`、全消去は `engine.eraseAll`（既存 `Store.clearAll` と同時に呼ぶ） |
| `Store.clearAll`（完全消去） | `engine.eraseAll()` → DB の `VACUUM` → 別 DB 方式なら `deleteDatabase("episodic-memory.db")` も実行 | `nextId` は巻き戻さない（削除 ID の再利用禁止） |

## 4. 初期設定（研究で固定した値）

`EngineConfig` の既定値（合成 dev seed で調整し、held-out と公開データでは未調整）:

- `hotLimit=768`, `coldCandidateLimit=24`, `chunkSize=128`, `chunkCacheLimit=48`
- `coldMaxDfRatio=0.02`, `coldMaxDfFloor=24`, `coldMaxDfCap=1200`, `coldQueryTokenLimit=8`
- `minRecallScore=0.28`, `minSpontaneousScore=0.32`, `minCoverage=0.34`, `minCoverageGate=0.22`
- 言及制御: `mentionCooldownMs=7日`, `spontaneousGapMs=45秒`, `maxSpontaneousPerSession=3`, `maxTopicSuggestionsPerSession=3`
- `mergeJaccard=0.80`, `mergeNearWindowMs=10分`, `mergeExactWindowMs=24時間`
- 機能フラグ（すべて true）: `enableTiering`, `enableRehydration`, `enableSalient`, `enableCounterConstraint`, `enableScopeGuard`, `enableAbstention`, `enableConsolidation`, `enableSlotSupersede`, `enableMentionControl`, `enableProvenanceBoost`

実機では `hotLimit` を 512〜1024、`chunkSize` を 64〜128 の範囲で RAM とレイテンシを見て調整する。Android 実機の p95 目標は 50ms。研究のデスクトップ JVM 実測（Windows, JDK 17, sqlite-jdbc 3.46.1.3、合成 5 seeds、SQLite）では、100k 件・d730 で **p50 2.11ms / p95 10.90ms（最大 13.95ms）**、検索 1,136 回の内訳は cold SQL 0.20s・cold 再水和 1.20s・hot プール 0.21s・スコア 1.33s。検索後 heap 約 120MB / RSS 約 544MB、SQLite 約 250MB（cold gzip チャンク 9.49MB＋postings 4.42M 行）、730 日分 100k 件の一括投入は約 70 秒。**Android 実機・エミュレーターでの再計測は未実施**であり、この数値は実機性能を保証しない。

**公開実データでの注意（LongMemEval-cleaned、zero-shot）**: 英語会話では B0（Phase 9 相当）より retrieval が低く（S cleaned answerable session hit@10 0.932 vs 0.960）、情報不足質問の棄権はほぼ失敗（0/30）。英語語形変化・推薦質問・multi-session 被覆が弱点であり、そのまま既定 ON にせず、Android 実機検証と合わせて `FAILURE_ANALYSIS.md` §4.5 の改善（語形正規化、IDF 重み付き coverage、セッション多様性）を検討する。本研究の合成目標達成は実運用性能を意味しない。

## 5. スレッド・ライフサイクル設計

```
UI / Overlay / PlaybackService
        │  (軽量なイベント enqueue のみ、ブロッキング禁止)
        ▼
SingleThreadExecutor "episodic-memory"
   ├─ observeTurn / remember / correct / delete / resolvePrediction
   ├─ every N events or onStop: maintain(now) / flush()
   ├─ recall / spontaneous / topicCandidates (呼び出し元へ Future 返却)
   └─ onDestroy: flush() → close()
```

- `EpisodicMemoryEngine` の全 public メソッドは `synchronized`。単一ワーカーから呼ぶことでロック競合と DB 同時書き込みを避ける。
- バッチ取り込み: 画面/音声イベントは 30〜60 秒または 64 件ごとにまとめ、`beginBatch()` → `remember(...)` × N → `endBatch(now)` をワーカー上で実行する。`endBatch` が `maintainInternal(now)` とコミットをまとめて行う。
- 検索は 1 回あたり p95 10〜20ms 程度（研究デスクトップ実測、1万/10万件）。Android 実機ではこの 2〜5 倍を見込み、UI スレッド外で実行する。`ContextSignal` の空フィールドは最小限にし、画面 OCR は 1〜2 行の短いテキストに切る。
- プロセス kill 対策: `endBatch` ごとにコミット、`onStop` で `flush()`。`InMemoryStore` は使わない。WAL のチェックポイントは `onStop` または 5 分ごと。

## 6. プライバシー・安全要件（必ず維持）

1. **生メディア非保存**: `MemoryRecord` はテキスト・スコア・`mediaMs`・`sourceRef` のみ。スクリーンショット、PCM、画像、音声は保存しない。`screenText` は OCR の必要最小限の断片だけを渡し、パスワード・機密画面は既存 `Rules.confidential` で除外してから渡す。
2. **ユーザー発言と AI 推測の区別**: `provenance` を必ず設定（ユーザー発言=`USER_STATED`/`USER_CONFIRMED`、AI 推測=`AI_INFERRED`、観測=`OBSERVED`）。`AI_INFERRED` は `rememberFact` でユーザー確認済み slot を上書きできない（`conflict:` 行として保存され、既定検索から除外）。`renderForPrompt` はラベルを必ず付ける。
3. **削除・完全消去**: `delete(id)` は hot/cold 双方から即時削除し、tombstone、統合元/派生記憶、slot 履歴鎖を連鎖削除。cold チャンクは即時再圧縮して削除テキストを除去する。`eraseAll()` は全テーブル削除 + `VACUUM`（`secure_delete=ON`）+ `nextId` 維持。既存の `Store.delete`/`deleteWorkEntries`/`clearAll` と接続する。
4. **過剰言及の抑制**: 自発的想起・話題候補は `MentionControl`（永続クールダウン 7 日、45 秒間隔、セッション 3 件上限）を通す。ユーザーが明示的に質問した想起は制限しない。
5. **課金・外部送信なし**: 本モジュールは API を呼ばない。`recall` 結果を外部 API に送るかは既存 `CloudConsent` / `ApiCostGate` の判断に従う。
6. **バックアップ**: `gzip` スナップショットは平文を gzip しただけなので、クラウドバックアップや共有機能に自動で載せない（ユーザー操作時のみ、必要なら既存の Android バックアップ除外設定 `no_backup` に従う）。
7. **PC Companion Bridge**: このモジュールは PC 側入力を一切扱わない（Issue #20 保留）。

## 7. 移植手順（チェックリスト）

1. `java/src/dev/engawa/episodic/` から `JdbcSqliteStore.java` を除く全クラスを Android モジュールへコピーし、コンパイルを通す（`Json` は `org.json` に置き換えず、そのまま使うと挙動が一致する）。
2. `AndroidSqliteStore` を `MemoryStore` 実装として新規作成する（§2）。`SqliteSchema.DDL` をそのまま実行し、`PRAGMA journal_mode=WAL` は `SQLiteOpenHelper.setWriteAheadLoggingEnabled(true)` 等で有効化する。
3. 研究側の `TestSuite` のうち store 非依存のテスト（`jsonAndTokens`, `hierarchyTransient`, `salientNumbersAndCounters`, `consolidationGuards`, `slotUpdatesAndCorrection`, `predictionsAndPromises`, `relationshipAndMentions`, `spontaneousRecallAndGuards`, `deleteColdHotAndErasure`, `tieringRehydrationAndRestart`, `snapshotExportRestore`）を `AndroidSqliteStore` でも実行する JVM テスト／androidTest に移植する。
4. 単一ワーカー `ExecutorService` と `EpisodicMemoryController`（アプリ側ファサード）を作成し、`Store.memoryArchive()` からの移行または並行書き込み、`MuseOverlay` のイベント接続、`AutonomyHost` のプロンプト挿入、削除連鎖を接続する（機能フラグ既定 OFF）。
5. 実機 Motorola edge 40 / Android 14+ で `tests/` の削除・再起動・画面回転・プロセス kill・電池・発熱・p50/p95・DB 容量・RAM を計測する（本ブランチでは未実施）。
6. p95 50ms 以下・削除再出現 0・既存 401 JVM テスト回帰なし・既存端末試験の回帰なしを確認してから既定 ON にする。マージ・リリースは別承認。

## 8. 未検証事項（Android 側）

- Android 実機・エミュレーターでの SQLite 検索 p50/p95、起動時ロード時間、`cold_chunks` の BLOB 読み込み速度、`VACUUM` 時間、電池・発熱・RAM（研究実測はデスクトップ JVM のみ）。
- `AndroidSqliteStore` の実装・`androidTest` は本ブランチに含まれない（設計・移植仕様のみ）。`sqlite-jdbc` と Android framework SQLite の差（3.46.1 vs 3.42〜3.44 系）は SQL 機能面では確認したが、実機クエリプランは未確認。特に `CROSS JOIN` の計画が Android SQLite でも維持されるか `EXPLAIN QUERY PLAN` で確認する必要がある。
- 実アプリの画面 OCR・再生字幕・発話のテキスト品質での検索精度、日本語入力ゆれ、ユーザーによる大量削除時のレイテンシ。
