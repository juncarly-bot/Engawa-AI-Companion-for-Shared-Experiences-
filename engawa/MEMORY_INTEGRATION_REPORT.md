# Phase 10 長期記憶（Episodic Memory）統合レポート

対象研究: `Engawa-episodic-memory`（参照 SHA `49727d063c391e9380001a82e5bafce1df8152a2`、研究ブランチ全体の
マージは行わず、必要なクラスとテストを手動で移植）。統合 commit: `105a24c`（初期統合）、
`c86d4e2` / `71587ab`（削除整合性・E2E 修正）。

## 1. 統合方針

- 研究の携帯可能なエピソード記憶エンジンを `dev.engawa.episodic` へ移植（23 クラス）。デスクトップ用 JDBC
  ストア `JdbcSqliteStore` は Android に持ち込まず、フレームワーク SQLite を使う `AndroidSqliteStore` を新規実装。
  テスト用の `InMemoryStore`、JSON コードック、トークナイザ、gzip チャンク、スキーマ検証も同梱。
- 既存の Phase 9 `MemoryArchive` / `Store.related` は削除せず、既定検索は **legacy** のまま。
  `memorySearchMode` 設定で `legacy`（既定）/ `episodic` / `shadow` を切替可能。
- 実行時は単一の長期記憶ファサード `CompanionMemory` を通し、単一ワーカースレッドで SQLite 書込みを直列化する。
- 実際の検索バックエンドを `episodic` に切り替えるのは、独立評価で品質・遅延・移行が確認されるまで保留
  （統合は本番接続済み、既定検索の切替は shadow/未採用の扱い。`RESEARCH_ADOPTION_MATRIX.md` 参照）。

## 2. 構成要素

### 2.1 `dev.engawa.episodic`（移植 23 クラス）

`AndroidSqliteStore`, `ColdHit`, `ColdMeta`, `ColdQueryFilter`, `ContextSignal`, `EngineConfig`, `EngineStats`,
`EpisodicMemoryEngine`, `GzipCodec`, `InMemoryStore`, `Json`, `MemoryRecord`, `MemoryStore`, `RecallHit`,
`RecallQuery`, `RecallResult`, `RelationshipProfile`, `RememberRequest`, `RememberResult`, `SqliteSchema`, `Tokens`,
`TokenStat`, `TopicSuggestion`。

- 階層記憶（ワーキング/短期/エピソード/意味/未解決/予測など）、重要度・顕著数値・漢字・助数詞・否定の保持、
  出所（provenance）と確信度、訂正・撤回・スロット上書き、連鎖削除、言及制御、自発想起、関係プロファイル、
  スナップショット入出力を備える。
- `AndroidSqliteStore`: フレームワーク `SQLiteDatabase` 上にホット行・gzip 圧縮コールドチャンク・投稿リスト・
  墓標・スロット・言及台帳・メタデータを格納。`inTransaction` 相当のトランザクション境界、再水和、`eraseAll`、
  ファイルサイズ統計を提供。
- コールドチャンクは gzip 圧縮して保存し、再起動後の検索時に必要チャンクだけ再水和する。

### 2.2 `LegacyMemoryMigrator`（レガシー移行）

- 既存 `Store` の `memory` テーブル行を新しいエピソード記憶へ移行する。
- 全件をトランザクションで移行し、途中失敗時はロールバック。`Store.memoryArchive()` が持つ Phase 9 アーカイブの
  ID と対応付ける台帳（`archive:bridge`）を保存し、中断後はチェックポイントから再開して重複・欠落を防ぐ。
- 移行済み行は `sourceRef` を保持し、`allowMerge=false` 相当で勝手に統合されない。
- `MemoryStore.inTransaction()` とエンジン `beginTx()` への参加を追加し、途中で落ちても半端な状態を残さない。

### 2.3 `CompanionMemory`（統一ファサード）

- 単一ワーカー（`companion-memory` スレッド）上で `EpisodicMemoryEngine` を所有。`Store.memorySink` として
  既存 `Store.add/update/delete/clear` を増分ミラー（追加・編集・削除・全削除）する。
- 検索モード: `searchMode()`（既定 `legacy`）。`promptContext()` はモードに応じて
  legacy 文字列 / エピソード記憶の描画 / shadow（legacy を返しつつ比較指標を記録）を返す。
- 実行時書込み API: `observeTurn()`（会話ターン）、`remember()`（共同鑑賞・チャット・フィードバックの耐久記憶）、
  `focusWorking()`、`maintain()`、`forgetWork()`、`deleteMemory()`、`flush()`。
- 想起 API: `search()`、`topicCandidates()`（自発想起候補）、`spontaneous()`、`relationship()` /
  `relationshipSummary()`（好み・約束・作品の要約）、`shadowSummary()`、`engineStatsJson()`。
- `MuseOverlay.maybeSpontaneousMemory()`: 旧記憶の自発想起を 45 秒間隔・1 セッション 3 回・
  7 日クールダウン・発話中/会話中/緊迫中は抑止、の条件で表示。`episodicSpontaneous` 設定（既定 ON）。
- 削除整合性: `memoryDeleted()` で想起インデックス再構築・保留発話/候補の破棄・該当バブル非表示。

### 2.4 実行時配線

| 接続箇所 | 内容 |
|---|---|
| `MuseOverlay` | `evaluate()` の記憶コンテキストに `CompanionMemory.promptContext()`、`get()` 初期化、自発想起、削除通知、`observeTurn`（v3 発話） |
| `ChatPanel` | チャット文脈へ `relationshipSummary()` と `promptContext()`、応答ターンを `observeTurn("assistant", …)` で記録、記憶タブからの削除を反映 |
| `MainActivity`（人物・思い出タブ） | 関係サマリ・記憶一覧・作品単位削除（`forgetWork`）・起動時初期化 |
| `AutonomyHost` | エピソード記憶を物語想起・ユーザー発言・記憶削除イベントに接続 |
| `Store` | `memoryArchive()` を実行時初期化に接続（従来テストのみ）、`memorySink` 通知、`clear()` で全削除 |
| `ContextData` | レガシー記憶コンテキストに `CompanionMemory` を併用 |

## 3. テストと検証結果

### 3.1 JVM（オフライン・仮想時間）

- `EpisodicEngineJVMTest` 11 件: 研究付属の `TestSuite`（JSON/トークン、階層・一時記憶、顕著数値・助数詞、
  統合ガード、スロット更新・訂正、予測・約束、関係・言及制御、自発想起ガード、ホット/コールド削除・全消去、
  階層化・再水和・再起動、スナップショット）を `InMemoryStore` 上で全通過。
- `MemoryMigrationTest` 4 件: 全行の層・出所・台帳保持、中断時ロールバックと再開の無欠落・無重複、
  部分コミット後のチェックポイント再開、`sourceRef` 保持と非統合。
- `Phase10LongHorizonTest`（新規, 仮想時間）:
  - **30 日**: 1 日 5 件 × 30 日 + 好み 1 件 = 151 件、ホット上限 96 でコールド 54 件へ階層化。削除済み記憶は
    想起されず、関係プロファイルは作品 3 件・確定好み 1 件を保持。タイムライン 30 日分 32 イベント
    （30 日次 + 訂正 + 撤回）を gzip JSONL で永続化・再読込し、期限切れ/撤回/上書きを可視集合から除外。
  - **365 日**: 53 週分 105 件（ホット上限 64）。`records=105 hot=64 cold=41 tombstones=1 coldChunks=11
    blobBytes=8554 rawBytes=8529`。1 年後の `あおいひかり 合言葉` 想起成功、削除記憶は 1 年後も非想起、
    スナップショット復元後も件数・想起・削除状態を保持。実行 68–228 ms（仮想時間）。
- 全 JVM テスト: **471 件成功 / 失敗 0 / エラー 0**。

### 3.2 Android 15 エミュレーター（実 SQLite）

- `Phase10MemoryDeviceTest` 4 件:
  `sqliteStoreHotColdRehydrationDeletionAndRestart`（70 件、ホット→コールド gzip、寒色再水和、ホット/コールド
  削除の再起動後保持、DB 再オープン）、`migrationRollbackRestartRetryAndCompletionOnAndroidSqlite`、
  `companionMemoryMirrorSearchModesAndRelationshipSummary`、`sqliteStoreHotColdRehydrationDeletionAndRestart` ほか。
- `Phase10LongHorizonDeviceTest`（新規, 仮想時間）:
  `runtime8hSlots=9600 normal=74 burst=704 static=8150 slow=672 budgetSteps=4800 maxStepUs=3003.1 runtime8hMs=582`、
  `days=365 records=105 hot=64 cold=41 tombstones=1 coldChunks=11 blobBytes=8554 rawBytes=8529
  anchorFound=true anchorAfterReopen=true coldRehydrated=true coldRecallMs=53 memory365Ms=1334
  dbFilesBytes=184320 pssBeforeKb=35681 pssAfterKb=49609`。
  Android SQLite 上で 1 年分の記憶・階層化・削除・再オープン後の再水和を確認。
- `Phase10EndToEndTrialDeviceTest`（実時間 15/31/61 分、`END_TO_END_TEST_REPORT.md` に結果）:
  実行中の `CompanionMemory`（episodic 検索モード）へ毎分記憶を書き込み、毎分想起プローブを実行。
- 全端末テスト（PCM フィクスチャなし）: 54 件中 48 成功・6 スキップ・失敗 0。PCM/VAD/ASR フィクスチャ投入時は
  `PlaybackTest`・`SileroVadDeviceTest`・`AsrRealDecodeDeviceTest` も成功。

## 4. 制約・未検証・残課題

- **既定検索は legacy のまま。** `episodic` 検索の品質（現実の会話・作品での想起精度、誤想起、検索遅延）は
  合成・仮想データと端末エミュレーターでの範囲であり、実機・実データでの独立評価は未実施。既定切替は未採用。
- **実機未検証:** 実機 SQLite の起動時間・ストレージ消費・電池、長時間放置後のコールド再水和、実作品での
  人物/作品記憶の長期更新は未測定。エミュレーターの数値（DB 184 KB、再水和 53 ms 等）は実機性能ではない。
- **移行:** `LegacyMemoryMigrator` は JVM と端末の両方でロールバック/再開を確認したが、Phase 9 実機ユーザーの
  実データ量での移行時間は未測定。
- **Gzip 効率:** コールドチャンクが小さいと gzip ヘッダ分で圧縮後サイズが生データをわずかに上回る
  （365 日試験で 8,554 vs 8,529 bytes）。大チャンクでは圧縮が効くことを端末テストで確認している。
- **オフライン/クラウド:** 記憶はすべて端末内。クラウド API への記憶送信は既存の同意・ゲートに従い、
  実 API での検証は費用 $0 のため未実施。
