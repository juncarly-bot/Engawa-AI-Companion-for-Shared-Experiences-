# 端末・エミュレーター検証レポート（Phase 9 item 10）

> 実機（Motorola edge 40 / Android 14+）は未接続のため、**実機測定は未実施**。以下はすべて JVM 仮想時間・Android 15 x86_64 エミュレーター（ローカル Windows WHPX または GitHub Actions）の結果であり、実機の性能・電池・発熱を保証しない。

## 1. 仮想時間試験（JVM、`Phase9LongRunTest`）

実時間ではなく 3 秒フレーム × 30/60/120 分を一気に回すシミュレーション。イベント bus、gzip アーカイブ、画面変化、連続感情、身体プレゼンス、API ゲートを同時に動かした。

| 時間 | frames | 実測実行時間 | events accepted | bus size (max) | active | expired | memory | max search | body motions | cuts | API ask / local |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 30 分 | 600 | 120 ms | 650 | 227 (434) | 11 | 423 | 3 | 1,072 µs | 113 | 14 | 10 / 590 |
| 60 分 | 1,200 | 104 ms | 1,300 | 445 (445) | 11 | 855 | 6 | 2,272 µs | 193 | 28 | 19 / 1,181 |
| 120 分 | 2,400 | 133 ms | 2,600 | 445 (445) | 11 | 2,155 | 12 | 1,530 µs | 381 | 54 | 37 / 2,363 |

- イベント bus は容量 512 を超えず（追い出し 0、期限切れは時間経過で回収）、メモリ件数は時間に比例（30 分 3 件 / 60 分 6 件 / 120 分 12 件）。API ゲートはローカル優先でも 30 分で 10 回、120 分で 37 回の API 機会を残した。savedTokens 推計は 284,380 / 569,242 / 1,138,966（実 API 費用ではない）。

## 2. ローカル Android 15 エミュレーター（Windows WHPX、AVD EngawaP7, API 35 x86_64）

- `Phase9DeviceTest.phase9CognitivePipelineLoopOnAndroid`: **OK（2.069 s）**
  - `frames=2400 accepted=2600 busSize=445 busCapacity=512 memory=12 asks=67 locals=2333 bodyMotions=438 meanUs=798.5 maxUs=70442.3 pssBeforeKb=35104 pssAfterKb=52342`
  - 120 分相当の仮想パイプラインを端末（Android 15）の ART 上で実行。1 フレーム平均 **0.80 ms**（60 fps 予算 16.67 ms 内）、最大 70.4 ms はアーカイブ flush/クラスロードを含む瞬間値。PSS は 35,104→52,342 KB（+17,238 KB、テスト境界内）。これは実時間 120 分の連続観察ではなく、フレーム処理ロジックの端末上ベンチマーク。
  - 同じテストで `AudioEchoGuard` のスピーカーエコー入力が `user=false / speechOut=true / echoSuppress=true / body=true`、`UncertaintyPolicy` の画面取得不能が `ABSTAIN / body=true / fact=false / memory=false` になることを確認。
- 既存のローカル Android 15 テスト（Phase 8 まで）は同 AVD で成功していた。Phase 9 の変更後に実行したモデル付き CI の結果は §3 に追記する。

## 3. GitHub Actions（Android 15、commit `bb00ac9`、run 50350908007）

- `debug-apk`: JVM 401 tests / 0 failures / 0 errors / 0 skipped（82 suites）、`lintDebug` 成功（ローカル実行の lint レポート: 0 errors / 27 warnings）、APK 生成成功。
- `android-tests`: **43 passed / 0 failed / 6 skipped**（49 tests）。`Phase9DeviceTest.phase9CognitivePipelineLoopOnAndroid` は CI 上で 0.256 s、`frames=2400 accepted=2600 busSize=445 busCapacity=512 memory=12 asks=67 locals=2333 bodyMotions=438 meanUs=97.0 maxUs=17887.4 pssBeforeKb=154286 pssAfterKb=118718`（平均 0.097 ms/frame、最大 17.9 ms、PSS はテスト境界内で増加なし）。`AdaptiveTurboDeviceTest.actualObservationIntervalsAndAudioBurst` は 55.657 s で成功（cadence 修正 `bb00ac9` の再検証）。screen fixture / periodic captions 成功。skip 6 件はモデル・長時間・マイク fixture 依存（`AsrRealDecodeDeviceTest`, `CoViewingProductDeviceTest`, `ContinuousSoakTest`, `PlaybackTest.japanesePcmWithoutMicrophone`, `SileroVadDeviceTest`, `WalkTest.tenMinutes`）。
- `upgrade-from-051`: Android 15 で 0.5.1-preview からの同一キー更新・データ移行・別キー拒否を確認し成功。
- `release-signed-apk`: secrets 未登録のため `signed=false`（署名 artifact なし）。

## 4. 30 分以上の共同鑑賞 trial（実時間、Android 15 エミュレーター、オフライン計数モデル）

- **run 50347904255（commit `974aa93`、success）**: `CoViewingProductDeviceTest.thirtyMinuteCoViewingTrial` 成功（1 test passed / 0 failed / 0 skipped、1860.062 s、`BUILD SUCCESSFUL in 31m 19s`）。
  - `coving_final`: `minutes=31 elapsedMs=1860000 frames=620 engineSteps=620 decisions=620 spoken=1 speechCandidates=1 bodyOnly=0 repeatSuppressed=0 interruptGuards=0 quietBody=0 memoryBackedKept=1 modelRequests=50 actualApiCalls=0 actualCostUsd=0.0 engineMeanMs=1.1184 engineMaxMs=9.350 engineBytes=45294 warmPssKb=35264 finalPssKb=37285 warmJavaKb=4052 finalJavaKb=4772 warmNativeKb=7573 finalNativeKb=7852`。
  - PSS は warmup 後 +2,021 KB（+5.7%）、Java heap +720 KB、native +279 KB。31 分間で 620 フレーム（3 秒間隔）・API 0 回・$0、エンジン平均 1.12 ms / 最大 9.35 ms。成果物 artifact `Engawa-phase9-soak-results`（id 17251702786）に `coving_progress` 30 件（minute 1〜30）・`coving_final`・test XML を収録。
  - この run は cadence 修正前の `974aa93` が対象。`CoViewingProductDeviceTest` は `MuseOverlay`/`AdaptiveTurbo` を実行しないため、修正 `bb00ac9` は §3 の Android 15 テスト（`AdaptiveTurboDeviceTest` 成功）で検証した。
- **修正後 再実行 run 50355671134（commit `fcdd2f5` = アプリコード `bb00ac9` + ドキュメント/検証記録 + soak workflow の concurrency、run 作成 2026-12-18T18:00:47Z、job 18:00:53Z〜18:34:18Z、success）**: `CoViewingProductDeviceTest.thirtyMinuteCoViewingTrial` 成功（1 test passed / 0 failed / 0 skipped、XML 1860.553 s、case 1860.066 s、`Finished 1 tests` 18:34:14Z、`BUILD SUCCESSFUL in 31m 14s`）。
  - `coving_final`: `minutes=31 elapsedMs=1860000 frames=620 engineSteps=620 decisions=620 spoken=1 speechCandidates=1 bodyOnly=0 repeatSuppressed=0 interruptGuards=0 quietBody=0 memoryBackedKept=1 modelRequests=44 actualApiCalls=0 actualCostUsd=0.0 engineMeanMs=0.7119 engineMaxMs=5.572 engineBytes=43729 warmPssKb=35264 finalPssKb=36989 warmJavaKb=4084 finalJavaKb=4588 warmNativeKb=7565 finalNativeKb=7681`。
  - PSS は warmup 後 **+1,725 KB（+4.9%）**、Java heap +504 KB、native +116 KB。31 分間で 620 フレーム（3 秒間隔）・API 0 回・$0、エンジン平均 0.712 ms / 最大 5.572 ms、エンジン状態 43,729 bytes。成果物 artifact `Engawa-phase9-soak-results`（id 17256670192、28,903 bytes）に `coving_progress` 30 件（minute 1〜30）・`coving_final-1897085.txt`・test XML・logcat を収録。
  - 同じ `fcdd2f5` の Engawa APK CI（run 50355671315、success）も確認: 49 tests・0 failed・6 skipped、`AdaptiveTurboDeviceTest` 55.64 s、`Phase9DeviceTest` 0.303 s、upgrade-from-051 成功。アプリコードは `bb00ac9` から変更していない。

---

# Phase 10 追記: 統合後の端末・エミュレーター検証（2026-12-19）

> 実機（Motorola edge 40 / Android 14+）は引き続き未接続・未検証。以下は Android 15 x86_64 エミュレーター
> （ローカル Windows WHPX + SwiftShader の新規 AVD `MuseCI10`、320×640、および GitHub Actions `ubuntu-latest`）
> と JVM の結果。**実機の性能・電池・発熱を保証しない。** 有料 API は 0 回・$0。

## 5. ローカル Android 15 エミュレーター（新規 AVD `MuseCI10`、API 35 x86_64）

- 新規 AVD を CI と同じ `system-images;android-35;default;x86_64` から作成（320×640 / density 160）。
  既存の `EngawaP7`（1080×2400）ではフィクスチャの `controls` 画面がタイトルバーに重なるため、CI と同条件の
  新規 AVD を使用した。
- 全端末テスト（PCM なし、`rebindFixtureService=true`・`notClass UpgradeFrom051Test`）:
  **56 テスト中 49 成功・7 スキップ・失敗 0**（`Time: 233.167`、`OK (56 tests)`）。
  スキップは引数・モデル依存（`AsrRealDecodeDeviceTest`, `CoViewingProductDeviceTest`, `ContinuousSoakTest`,
  `Phase10EndToEndTrialDeviceTest`, `PlaybackTest.japanesePcmWithoutMicrophone`, `SileroVadDeviceTest`,
  `WalkTest.tenMinutes`）。追加テスト 2 クラス前のビルドでは 54 テスト中 48 成功・6 スキップ。
- `ScreenObservationTest` 一式成功: `permittedReaderScreenReachesMockObservation`、
  `periodicViewingReadsBothQuietCaptionsWithoutAnExtraAiEvaluation`（静かな映像の CAPTION ALPHA→BETA を
  OCR 再利用キャッシュが取りこぼさないことの確認）、`oneTapSeesReaderAndConversationOperatesIt`（UI 操作・
  確認ダイアログ・ページ送りの実証）、`autonomousEngineReactsOnTheDeviceWithoutAModel`。
- `AdaptiveTurboDeviceTest.actualObservationIntervalsAndAudioBurst` 成功（旧 AVD 実測:
  `staticSamples=5 staticIntervalsMs=[20170, 3151, 3155, 10194] minMs=3151 maxMs=20170 modeBefore=静止/10000
  postTriggerIntervalsMs=[4289, 1336, 1360, 1375, 1337] postMinMs=1336 modeAfter=静止/20000`）。
  CI 828cc70 では 37.778 s で成功。
- `Phase10AutonomousDeviceTest` 成功: v3 自律経路（`mode=offline`）で音声キュー後にバーストから
  基本/静止間隔へ復帰（初回実測 `cueToFirstMs=2767 postBurstIntervalsMs=[16520]`、修正後は
  `modeAfter=静止/20000`）。共有記憶 ready、共通イベントタイムラインがランタイムイベントを受信（6 件）。
  CI 828cc70 では 22.762 s で成功。
- `Phase10MemoryDeviceTest` 4 件・`Phase10PersonalityDeviceTest`・`Phase10LongHorizonDeviceTest` 成功
  （個別実行 5 テスト OK、3.819 s）。`Phase10LongHorizonDeviceTest` の実測:
  `runtime8hSlots=9600 normal=74 burst=704 static=8150 slow=672 budgetSteps=4800 maxStepUs=3003.1
  runtime8hMs=582 days=365 records=105 hot=64 cold=41 tombstones=1 coldChunks=11 blobBytes=8554
  rawBytes=8529 anchorFound=true anchorAfterReopen=true coldRehydrated=true coldRecallMs=53
  memory365Ms=1334 dbFilesBytes=184320 pssBeforeKb=35681 pssAfterKb=49609`。
- PCM/Silero/SenseVoice/YAMNet モデルテスト（固定 SHA-256 の `/data/local/tmp/engawa-pcm` フィクスチャ）:
  - `PlaybackTest`: 2 件成功（14.528 s）。実 PCM で YAMNet 音声スコア 0.988、SenseVoice が「弁当」「パン」を
    含む発話を認識。TFLite XNNPACK の WHPX エミュレーター SIGSEGV は `YamNet.interpreterOptions()` の
    エミュレーター向け XNNPACK 無効化で回避（実機は XNNPACK を維持）。
  - `SileroVadDeviceTest`: `blocks=29 meanMs=3.88 p95Ms=4.71 maxMs=6.47 speechMsPeak=1.000 silentPeak=0.0283 onset=true`。
  - `AsrRealDecodeDeviceTest`: `offered=8 delivered=8 dropped=0 maxDepth=1 decodeMeanMs=173.13
    decodeMaxMs=246.00 latencyMeanMs=175.75 latencyMaxMs=248.00 spansOk=8 textReturned=8`。
  - これらはエミュレーターの数値であり、実機速度ではない。

## 6. 実時間トライアル（15 / 31 / 61 分、`Phase10EndToEndTrialDeviceTest`）

実時間・オフライン計数モデル（API 0 回・$0）。v3 エンジン（`perception_hygiene=true` + `PersonalityLayer(true,true)`）、
`NarrativeMemory`/`NarrativeLink`、`CoViewingDirector`、`CompanionMemory`（Android SQLite・episodic 検索）、
`EventTimeline`（gzip JSONL）、`AdaptiveTurbo`、`RuntimeBudget` を 3 秒ごとに実行。

| 分 | 実行環境 | 結果 | frames | memoryWrites / recallHits | timeline (reload) | adaptive burst/normal/static | engine mean/max ms | PSS warm→final (KB) | API |
|---:|---|---|---:|---|---|---|---|---|---|
| 15 | ローカル AVD | OK（`Time: 900.596 s`） | 300 | 15 / 53（14 回） | 300（300） | 24 / 66 / 210 | 2.766 / 35.395 | 37,127→39,378（+6.1%） | 0 回・$0 |
| 31 | ローカル AVD | OK（`Time: 1,861.086 s`） | 620 | 31 / 117（30 回） | 620（620） | 48 / 138 / 434 | 2.541 / 37.950 | 37,330→38,517（+3.2%） | 0 回・$0 |
| 61 | GitHub Actions Android 15 | OK（XML `time=3660.87 s`） | 1,220 | 61 / 237（60 回） | 1,220（1,220） | 94 / 272 / 854 | 0.931 / 10.041 | 36,082→39,442（+9.3%） | 0 回・$0 |

- 15 分: `warmJavaKb=3364 finalJavaKb=4680 warmNativeKb=7079 finalNativeKb=7684 engineBytes=27227`。
- 31 分: `warmJavaKb=3268 finalJavaKb=3472 warmNativeKb=7026 finalNativeKb=6746 engineBytes=48685`。
- 61 分: `warmJavaKb=3272 finalJavaKb=4144 warmNativeKb=7021 finalNativeKb=6818 engineBytes=92235
  memoryMeanMs=3.808 memoryMaxMs=10.687 recallMeanMs=0.833 recallMaxMs=1.452 timelinePersistedBytes=18480`
  （run `50449448376`、commit `7eb2ffc`、artifact `Engawa-phase10-soak-results` id 17296441534、
  `trial_progress` 60 件 + `trial_final` + test XML: `tests=1 failures=0 errors=0 skipped=0 time=3660.87`）。
- 発話は 3 回とも 0（オフライン計数モデル）。Phase 9 の 31 分トライアルで `spoken=1` だった原因は
  `END_TO_END_TEST_REPORT.md` §3 のとおり `AudioEchoGuard` ではなく、オフライン計数モデルのフォールバック発話。

## 7. GitHub Actions（Phase 10 の検証済み実行）

- **run `50445664649`（commit `10dacab`）: 全 4 ジョブ成功。** JVM 467 成功、Android 48 成功 / 6 スキップ、
  `upgrade-from-051` 成功、`release-signed-apk` は `signed=false`（secrets 未登録）。
- **run `50446253905`（commit `828cc70`）: 全 4 ジョブ成功。** JVM **471 成功**、Android **49 成功 / 7 スキップ /
  失敗 0**（`Phase10LongHorizonDeviceTest` 0.652 s、`Phase10AutonomousDeviceTest` 22.762 s、
  `AdaptiveTurboDeviceTest` 37.778 s）、`upgrade-from-051` 成功、APK artifact
  `Engawa-0.6.0-dev-828cc70-debug`（108,261,032 bytes、SHA-256
  `8726da4a6019bb5ac1b88fc773d6af0801738df048d13ffd399f80d4741b4916`、v2 デバッグ署名）。
- **run `50449448237`（commit `7eb2ffc`、Phase 10 soak workflow 追加）: 全 4 ジョブ成功。**
- **run `50449448376`（commit `7eb2ffc`、workflow `Engawa Phase 10 soak`）: success。** 実時間 61 分トライアル
  `Phase10EndToEndTrialDeviceTest.integratedRealTimeTrial` 成功（1 test passed / 0 failed / 0 skipped、XML 3,660.87 s、
  ジョブ 05:33:17Z〜06:37:10Z、artifact `Engawa-phase10-soak-results` id 17296441534、55,513 bytes）。
- アップグレード（0.5.1-preview → 本ビルド）・別鍵拒否・再インストール/JSON 取り込みは CI の
  `upgrade-from-051` で確認（ローカルは 0.5.1-preview APK が必要なため未実行）。
- 実 DeepSeek API・実機・実データでの未検証事項は `PHASE10_ANDROID_REPORT.md` §7 を参照。


---

# Phase 12 追記: 個人適応・削除整合性・共同体験品質・Stage 9 契約（2026-12-19）

> 実機（Motorola edge 40 / Android 14+）は未接続のため**未実施**。以下は JVM と Android 15 x86_64 エミュレーター（ローカル `emulator-5556`、320×640、Android 15 / API 35）および CI の結果。実機の性能・電池・発熱・実マイク/AEC・実再生音を保証しない。有料 API は 0 回・$0。

## 8. ローカル Android 15 エミュレーター（`emulator-5556`）

- 端末プロパティ: `ro.product.model=Android SDK built for x86_64`、`ro.build.version.release=15`、`sdk=35`、`wm size=320x640`、`abi=x86_64`。
- インストール: `app-debug.apk`（ローカルビルド、108,690,309 bytes、SHA-256 `ef898992ca2bcbd6082b43d541e9720834996ee9cb194369214186097be82908`）と `app-debug-androidTest.apk`（SHA-256 `9942ba7823958548f0e167745f672a864f7fe2346d60aa0392cc72de5ab1cc12`）。
- **`Phase12PersonalCompanionDeviceTest`: 3/3 成功（`OK (3 tests)`）**
  - `adaptationPersistsAcrossRealRestartAndSupportsCorrectionDeletePauseAndClear`: 専用 SQLite DB でオプトイン既定 OFF・明示優先・沈黙/質問/無反応の非学習・再起動 7 回の永続化・訂正・hidden 削除・作品削除・本文削除・eraseAll・`clearAll` 後の prefs リセットと新 epoch を確認。
  - `opinionLedgerWorldModelPredictionsAndNarrativePersistThenPurgeThroughStoreDeletion`: 実 SQLite で意見台帳・ledger・過去予測・共有記憶・未解決疑問/伏線・世界モデル予測/伏線の再起動永続化と、作品削除・単一記憶行削除・`clearAll` 後の同期削除を確認。
  - `profileTabAdaptationUiInspectsCorrectsPausesAndTurnsOffWithoutNewSettings`: MainActivity の「人物」タブに既存セクションと個人適応カードが共存し、オプトイン→確認/訂正サブ画面→「簡潔（明示）」訂正→一時停止/再開→オフ、の UI 操作を確認。設定タブ・項目は増えていない。
- **既存回帰サブセット 7 クラス: 18/18 成功（`OK (18 tests)`、`Time: 15.046`）**
  - クラス: `Phase12PersonalCompanionDeviceTest`, `Phase11MemoryStage2DeviceTest`, `Phase10PersonalityDeviceTest`, `Phase10MemoryDeviceTest`, `Phase10LongHorizonDeviceTest`, `ActivityTest`, `StoreTest`。
- 全端末テスト（PCM フィクスチャ・長時間試験・モデル依存スキップを含む）は CI で実行する（結果は §9）。

## 9. Phase 12 CI（Android 15 エミュレーター・JVM・APK）

- **実装コミット `4c778457b854a6ca30829610e4de28dd3a74f0a6` / CI run `50477435966`（2026-12-19T10:40:44Z〜10:46:12Z）: 全 4 ジョブ成功。**
  - `debug-apk`: JVM 106 スイート / 538 テスト成功（失敗 0・エラー 0・スキップ 0）、lint 成功（0 errors / 40 warnings）、APK 生成 `Engawa-0.6.0-dev-4c77845-debug.apk`（**108,671,593 bytes**、SHA-256 `bc889e1922387c724a4f9f45bc27d7a40e0f53c626388430a2e3aea675459e01`、artifact id 17306185638、zip 47,889,913 bytes、v2 デバッグ署名）。詳細は `PHASE12_ANDROID_REPORT.md` §6.1。
  - `android-tests`: Android 15 エミュレーターで **56 passed / 0 failed / 7 skipped**（63 テスト、Phase 11 の 60 から Phase 12 新規 3 件増）。画面フィクスチャ合格、周期字幕合格。スキップ 7 件は Phase 11 と同じモデル・長時間・fixture 依存（`AsrRealDecodeDeviceTest.realSenseVoiceDecodeLatencyAndDrops`, `CoViewingProductDeviceTest.thirtyMinuteCoViewingTrial`, `ContinuousSoakTest.continuousPerceptionSoak`, `Phase10EndToEndTrialDeviceTest.integratedRealTimeTrial`, `PlaybackTest.japanesePcmWithoutMicrophone`, `SileroVadDeviceTest.realModelLoadsInfersAndSeparatesSpeechFromSilence`, `WalkTest.tenMinutes`）。
  - `upgrade-from-051`: 同一鍵更新 0.5.1-preview → 0.6.0-dev 合格（データ・設定・権限・予算・端末のみ設定・廃止モデル質問）、別鍵更新は `INSTALL_FAILED_UPDATE_INCOMPATIBLE` で拒否。
  - `release-signed-apk`: secrets 未登録のため `signed=false`。
  - 固定タグ `phase12-eval-20261219` は文書コミット先頭（Markdown のみ差分）に付与。

## 10. 仮想時間・モック API 評価

- `Phase12CoViewingLongRunTest` 仮想 30/60/120 分: 成功（`CO_VIEWING_QUALITY_REPORT.md` §3）。
- `CoViewingQualityPhase12Test` 2 件成功: オフライン計数モデルは 30 分で候補 1・`PersonalityLayer` 無しで発話 1、`PersonalityLayer` 有りで `PERSONALITY_TEMPLATE_PREFIX` により 0（`CoViewingDirector` 調整 0）。スクリプトモデルでは 8〜9 件発話。世界モデルハイライトのマッピング・重複なし・再起動非再生を確認。
- `DeepSeekApiEvaluationPhase12Test` 2 件成功: モック 10 ターン、`spoken=9/10`、`cacheHitRate=0.8214`、概算 `$0.001452`、自然さ/人格/迎合耐性 9/9、話題 8/8、長期記憶 1/1、ガード修復成功、個人適応 brief 遵守。実 API は `SKIPPED (NO_API_KEY)`・`paidCalls=0`・`costUsd=0.0`。

## 11. 未検証

- Motorola edge 40 実機: 未実施（`PHASE12_DEVICE_TEST_PROCEDURE.md`）。実機 SQLite の長期性能、実マイク/AEC、再生音キャプチャ、実ゲーム/アニメ/映画/読書/勉強、実時間 30/60/120 分、電池・発熱・FPS・PSS は未測定。
- 実 DeepSeek API: 0 回・$0。品質・実トークン・キャッシュ率・実費用・体感遅延は未検証（`API_EVALUATION_PROTOCOL.md`）。
- Stage 9 モデル: 研究成果物が存在しないため未評価（契約・flag・フォールバックのみ）。

---

# Phase 12 追加: 身体性・非言語知能（embodied-intelligence-lab d186021）

> 実機（Motorola edge 40）は引き続き未接続・未実施。以下は Android 15 x86_64 エミュレーター（`emulator-5556`）・JVM の結果。**実機の電池・発熱・GPU 合成 FPS・自然さは未保証**。有料 API 0 回・$0。

## 12. JVM・エミュレーター検証（追加分）

- **JVM:** 109 スイート / **553 テスト成功**（失敗 0・エラー 0・スキップ 0）、lint 0 errors / 40 warnings。研究 30 場面 56 プローブで **B 54/56・HYBRID 56/56**、逆転 0・同一証拠再生 0・口形競合 0・無効 ID 0・キューの上限 4。重要 15 件で HYBRID の初動は B 以下、研究 D の遅延 4 件を 0ms に改善。24 時間仮想で HYBRID 開始 24,220（B 17,100）・後続 9,000・event p95 12.9µs・停止中発火 0。
- **`EmbodiedBodyDeviceTest` 実描画/フラグ/実サービス:**
  - 同梱 WebP 53 ID を実 `MascotTrack.perform` がすべて受理、代表 13 クリップを実 `WebpMascot.draw`（512 Canvas）で非透過描画確認。ハイブリッドの `speak` イベントで `MascotTrack` が解除され `expressions/talk_small` が描画されることを確認。
  - 開発者向け設定に `既存の身体表現（従来経路）` 既定 ON、`B方式の身体調停（実験）` 既定 OFF、`B+D ハイブリッド身体表現（実験）` 既定 OFF が表示・永続化。
  - 実 `MuseOverlay` サービスをハイブリッド ON・`observe` ON で起動し、`previewExpression("win")` が実エンジン→実 `WebpMascot` 経路へ入り、`debugReport` に `embodied mode=HYBRID` とカウンタを出すことを確認。
  - 既存回帰（Phase12 / Phase11 Memory / Personality / Memory / LongHorizon / Activity / Store / Overlay）含む **22/22 成功**（`OK (22 tests)`、`Time: 24.028`）。
- **実時間 30 分トライアル（エミュレーター、HYBRID、実 WebP Canvas、オフライン・API 0 回）:** **成功**（`OK (1 test)`、1,800.023 秒）。`events=405 starts=461 seqClips=177 idle=8 duplicates=24 detectedDupes=32 conflicts=27 blocked=25 earlyCuts=4 deferred=1 invalidId=0 maxQueue=4 maxGate=8 attemptsAfterStop=0 stopViolations=0 forbiddenViolations=0 probes=5 draws=15159 renderLoopFps=8.422 drawMeanMs=6.994 drawMaxMs=129.002 maxDrawIntervalMs=16324 lipBodyCallsWhileSpeaking=0 lipDrawMisses=0 lipFramesWhileSpeaking=1259 eventP50Ms=1.1119 eventP95Ms=15.5229 PSS 75,178〜103,256 kB（warm 84,445 → final 94,496 kB）`。初回はハーネス側 2 点で失敗しテストのみ修正（commit `8285aed`、製品コード変更なし）して再実行。詳細は `EMBODIED_INTELLIGENCE_INTEGRATION.md` §6.2。
- **検証済み APK（追加分）:** 最終 `Engawa-0.6.0-dev-8285aed-debug.apk`、**108,720,745 bytes**、SHA-256 `71eff5e725898cc80662cff5db011076000aea9d0e3f70f6d6ff7b2442d96520`（CI run `50494659321` / artifact id 17312373938、v2 デバッグ署名、証明書 SHA-256 `01f9bd5934cef0558812e4d4608a64fa2b7923229aad368414a726cf77f8a17f`）。参考: `8cf33d5` の APK は SHA-256 `fa67464c799d9deae60ece133d4c4ed9a8fce2294f407d787916e0f8c7c02e92`（artifact id 17309597281、同一サイズ）。端末トライアルは `8cf33d5` と同一 `app/src/main` の手元ビルド APK（110,329,578 bytes、SHA-256 `ba8f64ee1d6a1b165aad4311d3c8a3ff2fa178b8888f542c77f3558773e558d1`）＋修正版テスト APK（`8285aed`）で実施。
- **CI（追加分）:** run `50487361007`（`8cf33d5`、研究統合本体）と run `50494659321`（`8285aed`、テストハーネス修正）がいずれも全 4 ジョブ成功。JVM **109 スイート / 553 テスト成功**（失敗 0・エラー 0・スキップ 0）、lint 0 errors / 40 warnings、Android 15 エミュレーター **59 passed / 0 failed / 8 skipped**（画面フィクスチャ合格・周期字幕合格、`EmbodiedBodyDeviceTest` 非トライアル 3 件成功、`thirtyMinuteEmbodiedRealtimeTrial` は CI では任意フラグ未指定のためスキップ）、upgrade-from-051 合格、`release-signed-apk` は `signed=false`。両 run とも初回に Maven Central の一時的 HTTP 429 で一部ジョブが失敗し、`--failed` 再実行で成功（コード起因の失敗なし）。固定タグ `phase12-embodied-eval-20261219` を文書コミット先頭に付与（既存 `phase12-eval-20261219` は移動しない）。

## 13. 未検証（追加分）

- 実機（Motorola edge 40）での A/B 交互評価、電池・発熱・GPU FPS・タッチ/発話体感、人間の自然さ 5 段階評価は未実施。新フラグは既定 OFF のまま。
- エミュレーターの描画ループ FPS（約 8〜9fps 駆動）は実ディスプレイ FPS ではない。PSS はテストプロセスの値。
- 研究 C/D の全機能・学習モデルの置換は行っていない（B/D 設計の製品再実装）。
