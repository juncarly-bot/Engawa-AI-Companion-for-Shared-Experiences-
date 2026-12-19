# PHASE13_ANDROID_REPORT.md — Integrated Cognitive Companion

- **ブランチ:** `feature/phase13-cognitive-companion`
- **基点:** `7389280`（Phase 12 最終コミット `Phase 12 reports: personal adaptation, co-viewing quality, API protocol, Stage 9, device procedure, progress`）
- **研究参照:** `research/cognitive-intelligence-lab` = `7f4e7ff`（P1 Graph Memory / P2 Truth Maintenance / P3 Narrative / P4 Emotion / P5 Reversible Adaptation / P6 Existing Knowledge）
- **変更範囲:** `engawa/app/src/main/java/dev/muse/plus/` の追加・接続、`app/src/test`、`app/src/androidTest`、本レポート・統合仕様。`engawa/app/src/main/assets/` のキャラクター/アニメーション素材、既存 UI デザイン、`main`、他ブランチ、研究ラボは未変更。
- **有料 API:** 0 回 / $0。ネットワーク呼び出しなし。GPU なし。個人データなし。Astra 研究は待機・未統合。

## 1. 目的と実装方針

Phase 11/12 の知覚・世界モデル・物語記憶・個人適応を置き換えず、**共通イベント `Ev` と根拠 ID (`event_id`) を使う追加層**をオプトインで接続した。研究ラボの成果のうち実データで未検証のものは既定 OFF の `cognitiveCompanion` 配下に限定し、既存 `WorldModel`/`StoryGraph`/`Appraisal`/`Mood`/`PersonalAdaptation` の既定挙動は不変にした。Graph Memory は 100k で目標未達（150MB / p95 146ms）のため既定検索に採用していない。知識ベースの全量展開も行わない。

### 1.1 優先項目と実装

| 優先項目 | 実装 | 接続点 |
|---|---|---|
| 1. 根拠維持型世界モデル | `TruthMaintenanceLayer`: JTMS/ATMS-lite、support/out-justification、fixpoint 再評価、代替保持、矛盾/解消、`derive`、Event Calculus `holdsAt(variable, eventTime, asKnownAt)`、不変 prediction ledger (hit/miss/open, Brier, 結果撤回) | `WorldModelSession` の同一 `Ev` ログを `event_id` 根拠 ID のまま消費。`retractEvidence` が `retract` イベントを追記。再起動/削除時はログから `rebuild` |
| 2. 物語理解 | `NarrativeUnderstanding`: 未解決の謎/伏線、人物 goal、goal 対立 + 明示 conflict、goal blocked、緊張 proxy、回収 (`payoff`/`resolution`) | 共有 `Ev` の `foreshadow_hint`/`issue`/`goal`/`conflict`/`payoff`/`resolution` を処理。既存 `WorldModel.foresight`/`StoryGraph` は維持。未来 `availableMs > now` は非表示 |
| 3. 理解に基づく感情 | `OccAppraisal`: 17 OCC 感情、期待差、agency、人物評価、共有履歴、規範、伏線回収、予測的中/失敗、訂正、半減期 45 分 | `Appraisal.Feeling` へ変換し、既存 `Mood.event` / `MuseOverlay.feel()` / `BodyMotion` / 既存 animation ID のみ使用。事実・確信度は不変更 |
| 4. 可逆的個人適応 | `AdaptiveProfile` に hash-chain 状態遷移 journal (`adaptation_journal:v1`, 最大 128) と `rollbackTo(seq,now)` を追加。`paused` を保存 | 既存 `adaptation:v1` 形式・API・明示優先・沈黙非学習を維持。旧 Phase 12 JSON 互換。Store の作品/個別記憶/全削除フックに同期 |
| 5. 既存知識 | `KnowledgeCore` + `KnowledgeGateway`: 5 層、provenance/source/confidence/validity、work/user scope、`reveal_from` fail-closed 防火壁、`guardSpeech`、オンデマンド検索 | 既存 Store SQLite DB に遅延 `knowledge_index` テーブル + scope/subject index。`MuseOverlay` は許可済み frame で最大 2 行だけ prompt に付加。全量 KB 非同梱 |

詳細設計は `COGNITIVE_COMPANION_INTEGRATION.md`。

### 1.2 オプトインフラグ

`CognitiveCompanionFlags`: `cognitiveCompanion` 既定 `false`。ON 時のみ `cognitiveTruth` / `cognitiveNarrative` / `cognitiveAppraisal` / `cognitiveKnowledge` / `cognitiveReversibleAdaptation` が既定 true。OFF では `WorldModelSession` に companion を渡さず、既存 Phase 12 と同一経路。フラグ変更は次回 `MuseOverlay.worldModel()` 取得時にセッション再生成。

## 2. 検証結果（実測）

### 2.1 JVM 単体テスト

- 新規 `Phase13CognitiveCompanionTest`: **6 / 6 成功**（JUnitCore 直接実行）
  1. `truthLayerReevaluatesRetractionPredictionsAndBitemporalHolds` — 誤認識の追加→対立保持→`retractEvidence` で旧事実復活、bi-temporal `holdsAt` が撤回前 Ren / 撤回後 Mina、派生クレームの根拠撤回による消失、prediction ledger の的中・Brier .04・結果撤回で open、highlight の OCC feeling、**再起動後も同じ共有ログから訂正状態を復元**。
  2. `narrativeTracksForeshadowingGoalsConflictsAndBlocksFuture` — 伏線/謎のオープン、goal 2 人の対立検出と `goal_conflict` 反応、回収で未解決 0・緊張低下・`foreshadow_payoff` の OCC feeling、未来イベント (`availableMs > now`) が prompt/一覧から漏れないこと。
  3. `occAppraisalHandlesExpectationRelationshipHistoryAndDecay` — 期待差（負期待→正結果で relief、正期待→負結果で disappointment/distress）、同じ負の行為でも信頼人物は失望・嫌悪人物は怒りが強い、共有履歴、伏線回収・予測的中/失敗、訂正、半減期、既存 Feeling 変換。
  4. `adaptiveProfileJournalSupportsRollbackRestartCorruptionAndLegacyJson` — journal 記録、削除→rollback で復元、再起動で journal から復元、pause 再起動維持、削除後 state への rollback、破損 journal の fail-closed (`journalHealthy=false` で root へフォールバック)、Phase 12 `adaptation:v1` 旧 JSON 互換。
  5. `knowledgeCoreEnforcesLayersValidityUsersAndSpoilerFirewall` — 層/ユーザー/作品分離、validity 失効、未設定 `revealFrom` fail-closed、進捗 3 で未来章・他作品・他ユーザー非表示、進捗 5 で公開、`spoilerFor` 一般知識の遮断、無関係 query は空、prompt 最大行、発言ガードの伏字化と進捗 5 許可。
  6. `companionOffIsIdenticalAndOnStaysBoundedWithoutSuppressingBaselineReactions` — companion なしでは stats に cognitive なし、ON で 700 イベント + companion が 10 秒未満・イベント保持上限内、highlight ≤12、prompt ≤1600 字、無関係知識は空。
- **全 JVM テストクラス（既存 Phase 12 回帰を含む）: 541 tests OK**（Gradle がコンパイルした main/test classes を JUnitCore で実行。ローカルの日本語/OneDrive パス上で `testDebugUnitTest` のテストワーカーがクラスをロードできない環境事象があったため直接実行。コード/テスト失敗ではない。ASCII パスの CI では通常の Gradle 実行を推奨）。
- `compileDebugJavaWithJavac`: 成功。`compileDebugUnitTestJavaWithJavac`: 成功。`compileDebugAndroidTestJavaWithJavac`: 成功。

### 2.2 Android 15 エミュレーター実行（実 SQLite / Instrumentation）

接続済み `emulator-5556`（Android 15 / API 35 / x86_64）へ debug APK と androidTest APK をインストールして実行。

- 新規 `Phase13CognitiveCompanionDeviceTest`: **2 / 2 成功** (`OK (2 tests)`, Time 1.651s)
  - `sqliteKnowledgeIndexScopesProgressPersistsAndPurges`: 実 SQLite の `knowledge_index` へ 4 件登録。進捗 3 で未来章 (`traitor/レン`) と他ユーザーが非表示、進捗 5 で公開、`guardSpeech` が進捗 3 のみ `レン` を伏字化。Store 再起動後も保持。`deleteWorkEntries` で作品行のみ削除、一般知識は残存、`forgetText` で該当共有知識削除、`clearAll` 後の新 Store で空。
  - `adaptiveJournalRollsBackAndPersistsAcrossRealSqliteRestart`: 既定オフ・マスターオフ確認、オプトイン有効化、観測→`topic:音楽` 学習→削除→journal の直前 seq へ rollback で復元、Store 再起動後も実 SQLite の journal から復元・健全性、`CognitiveCompanionFlags` のマスター既定オフ、`clearAll` でマスター・topic 学習状態が消去。
- 既存 Phase 12 回帰サブセット（新規 1 クラス + Phase12 1 + Phase11 1 + Phase10 3 + Activity + Store の計 8 クラス）: **20 / 20 成功** (`OK (20 tests)`, Time 39.64s)。
  - `Phase13CognitiveCompanionDeviceTest` 2、`Phase12PersonalCompanionDeviceTest` 3、`Phase11MemoryStage2DeviceTest` 4、`Phase10PersonalityDeviceTest` 1、`Phase10MemoryDeviceTest` 3、`Phase10LongHorizonDeviceTest` 1、`ActivityTest` 2、`StoreTest` 4。
- 既存 Phase 12 の残り Android テスト全件・長時間 soak は本環境では未実行。JVM 全 541 テストと主要端末回帰 20 件で互換性を確認した範囲を報告する。

### 2.3 ビルド成果物

- `assembleDebug`: 成功。`app-debug.apk` = **108,755,845 bytes**、SHA-256 `00dbad8fbd31c0f1fd2cd05d36ca9fda775efa0b6d83787d08674b415186e30c`（ローカル debug 鍵、前回 Phase 12 の 108.7MB と同水準）。
- `assembleDebugAndroidTest`: 成功（テスト APK 生成・端末インストール成功）。
- lintDebug: 成功（0 errors / 40 warnings、既存 Phase 12 と同数。BUILD SUCCESSFUL）。

## 3. 要件別検証マトリクス

| 検証項目 | 結果 | 根拠 |
|---|---|---|
| 誤認識の訂正が感情・推論・記憶に反映されるか | **確認** | TMS が旧事実復活・派生再評価・prediction 再評価、OCC 订正感情付き highlight、`world:v1` 再起動復元。unit test 1、端末 journal/SQLite 回帰 |
| 長編作品の伏線回収に適切に反応できるか | **合成シナリオで確認** | 未解決伏線/謎→回収で解決・緊張低下、既存 `foreshadow_payoff`/`issue_resolved` highlight に OCC feeling、goal 対立は `debate` 反応。unit test 2 |
| 個人適応と個別記憶の削除整合性 | **確認** | 既存 Phase 12 削除テスト全通過 + journal rollback/再起動/破損 fail-closed、知識行も Store の作品/単一記憶/全削除フックで削除（端末テスト） |
| 未来情報や知識ベースによるネタバレがないか | **確認（テスト範囲）** | 未来 `Ev` は `availableMs > now` で prompt 非表示、WORK 知識は `reveal_from` 非 NULL かつ `<= progress` のみ、未設定 fail-closed、`guardSpeech` が伏字化、`spoilerFor` 一般知識も遮断。unit test 2/5、端末 test 2 |
| 自発的反応が過剰に抑制されないか | **変更なし + 追加反応を確認** | `PersonalityLayer`/`ReflectionTiming`/`allowSpontaneous`/`allowDuringFocus` は未変更。既存 Phase12/Phase11/Phase10 テスト成功。companion は highlight を最大 12 件に制限し追加/装飾のみ。unit test 6、端末回帰 20 |
| API 使用量・メモリ・処理遅延の回帰 | **確認（ローカル）** | 新規ネットワーク/有料 API 呼び出しなし。既存 mock loopback API 評価含む 541 JVM tests 成功。700 イベント+companion が <1s（テスト全体 0.9s、上限 10s アサート）、イベント上限 600、prompt ≤1600 字、highlight ≤12、journal ≤128。APK サイズ 108.76MB。実機電力/長期メモリは未検証 |
| Phase 12 の全既存テストの維持 | **JVM 全件 + 端末主要回帰で成功** | JVM 541 tests OK（新規 6 含む）。端末 20 tests OK（新規 2 + 既存 18）。端末全件/実機は未実施 |

## 4. 制約・未検証・明示的な不採用

- **研究モデルは未実データ検証**: `cognitiveCompanion` は既定 OFF のオプトイン。実ユーザー・実作品での有効性、OCC の人間評定、物語 tension の妥当性は未検証。合成・制御テストのみ。
- **Graph Memory 不採用**: 研究ラボの entity-passage PPR/SQLite Graph Memory は 100k 件で 150MB / p95 146ms と端末目標未達のため、既定検索にも Phase 13 にも組み込んでいない。既定検索は既存 `CompanionMemory`/`NarrativeMemory` のまま。
- **知識ベース全量非同梱**: `knowledge_index` は空から始まる汎用テーブル。アセットに公開知識 DB は同梱せず、全量ロードもしない。エントリ投入 UI/取り込みは未接続（API とテストのみ）。SQLite 検索は `LIKE`/token scoring の試作で FTS/埋め込み検索ではない。
- **UI なし**: フラグは prefs/API のみ。Phase 12 の人物タブ・設定画面は変更なし。キャラクター・アニメーション素材も未変更。
- **Journal の意味論**: 厳密な操作 replay ではなく、ハッシュチェーン付き状態遷移スナップショット journal（最大 128 件）。rollback は保持 window 内の seq のみ。破損時は fail-closed で root に戻る。
- **実機未検証**: Android 15 x86_64 エミュレーターのみ。Motorola edge 40 実機での電力・発熱・実 SQLite 長期性能・AEC/実画面は未実施。Stage 9/Astra 研究は待機。
- **Gradle テストランナー**: ローカルの日本語/OneDrive パスで `testDebugUnitTest` のワーカーが Compiled test classes をロードできない事象を確認。Gradle の compile/assemble は成功しており、同一コンパイル済みクラスで JUnitCore 全 541 テストを実行して合格。CI（ASCII パス）では通常 Gradle 実行が可能。
- **有料 API**: 0 回。DeepSeek 実 API は引き続き未承認・未実行。Phase 12 のモック評価テストのみ成功。

## 5. 変更ファイル

新規:
- `app/src/main/java/dev/muse/plus/CognitiveCompanionFlags.java`
- `app/src/main/java/dev/muse/plus/TruthMaintenanceLayer.java`
- `app/src/main/java/dev/muse/plus/NarrativeUnderstanding.java`
- `app/src/main/java/dev/muse/plus/OccAppraisal.java`
- `app/src/main/java/dev/muse/plus/CognitiveCompanion.java`
- `app/src/main/java/dev/muse/plus/KnowledgeCore.java`
- `app/src/main/java/dev/muse/plus/KnowledgeGateway.java`
- `app/src/test/java/dev/muse/plus/Phase13CognitiveCompanionTest.java`
- `app/src/androidTest/java/dev/muse/plus/Phase13CognitiveCompanionDeviceTest.java`
- `COGNITIVE_COMPANION_INTEGRATION.md`, `PHASE13_ANDROID_REPORT.md`

変更:
- `AdaptiveProfile.java` — hash-chain journal / rollback / paused 保存（既存 Phase 12 データ互換）
- `WorldModelSession.java` — 共有 `Ev` での opt-in companion、retract イベント、OCC feeling highlight、物語 prompt、stats
- `MuseOverlay.java` — opt-in companion 接続、許可 frame からのオンデマンド知識 prompt、既存 `feel()` への感情接続
- `Store.java` — `knowledge()` 遅延生成、削除フック（作品/個別記憶/全削除）、adaptation extra 永続化
- 既存コード・アセット・Android マニフェスト・Gradle 設定・Phase 12 テストは未変更。

## 6. 再現コマンド

```powershell
# 作業 worktree: Engawa-phase13（branch feature/phase13-cognitive-companion）
$W = "C:\Users\junca\OneDrive\文档\Default Project\Engawa-phase13\engawa"
$env:ANDROID_HOME = "C:\Users\junca\AppData\Local\Android\Sdk"; $env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
cd $W
.\gradlew.bat compileDebugJavaWithJavac compileDebugUnitTestJavaWithJavac compileDebugAndroidTestJavaWithJavac --offline
.\gradlew.bat assembleDebug assembleDebugAndroidTest --offline
# JVM tests: (ASCII path/CI では .\gradlew.bat testDebugUnitTest --offline)
# 本環境では Gradle コンパイル済み classes を JUnitCore で全 541 tests 実行。
# Android 15 emulator (接続済み emulator-5556) へ:
adb -s emulator-5556 install -r app\build\outputs\apk\debug\app-debug.apk
adb -s emulator-5556 install -r app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb -s emulator-5556 shell am instrument -w -e class dev.muse.plus.Phase13CognitiveCompanionDeviceTest `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
# 回帰サブセット（Phase 13 2 + Phase12/11/10/Activity/Store 18 = 20 tests）
adb -s emulator-5556 shell am instrument -w -e class `
 dev.muse.plus.Phase13CognitiveCompanionDeviceTest,dev.muse.plus.Phase12PersonalCompanionDeviceTest,dev.muse.plus.Phase11MemoryStage2DeviceTest,dev.muse.plus.Phase10PersonalityDeviceTest,dev.muse.plus.Phase10MemoryDeviceTest,dev.muse.plus.Phase10LongHorizonDeviceTest,dev.muse.plus.ActivityTest,dev.muse.plus.StoreTest `
 dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
```
