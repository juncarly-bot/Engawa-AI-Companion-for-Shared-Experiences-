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
