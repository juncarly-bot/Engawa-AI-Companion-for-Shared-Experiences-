# Phase 10 再現手順

ブランチ `feature/phase10-integrated-companion`、アプリコードの検証済みコミットは `10dacab`
（端末トライアル・追加テストは `828cc70`、文書コミットはその後）。以下のコマンドは Windows + PowerShell で
実行した実測手順に基づく。Linux/macOS（GitHub Actions）ではパス区切りと `gradlew` の `.bat` を除いて同じ。

## 0. 前提

- JDK 17（`JAVA_HOME`）、Android SDK（`ANDROID_HOME=C:\Users\junca\AppData\Local\Android\Sdk`、API 35、
  build-tools 35.0.0、platform-tools、emulator、system-image `system-images;android-35;default;x86_64`）。
- リポジトリのパスに非 ASCII 文字が含まれるため、ASCII のジャンクションを作って実行した:
  `cmd /c mklink /J C:\Users\junca\AppData\Local\Temp\opencode\engawa-phase10\engawa "<repo>\engawa"`。
  `engawa/local.properties` に `sdk.dir=C\:\\Users\\junca\\AppData\\Local\\Android\\Sdk`、
  `~/.gradle/gradle.properties` に `android.overridePathCheck=true`。
- 依存はオフラインキャッシュ済みのため Gradle は `--offline` で実行した（`sherpa-onnx-1.12.14.aar` と
  TFLite 2.16.1 AAR は Gradle キャッシュに固定 SHA-256 で検証済み）。
- 以下の作業ディレクトリは特に断りがない限り `engawa/`（ジャンクション先）。

## 1. JVM テスト（471 件）

```powershell
cd C:\Users\junca\AppData\Local\Temp\opencode\engawa-phase10\engawa
$env:ANDROID_HOME = "C:\Users\junca\AppData\Local\Android\Sdk"
.\gradlew.bat --stop
Remove-Item -Recurse -Force app\build\test-results\testDebugUnitTest -ErrorAction SilentlyContinue
.\gradlew.bat --offline :app:testDebugUnitTest --console=plain --no-daemon
# 結果集計（TEST-*.xml の tests / failures / errors）
Get-ChildItem app\build\test-results\testDebugUnitTest\TEST-*.xml | ForEach-Object {
  [xml]$x = Get-Content -Raw -Encoding UTF8 $_.FullName
  "{0}: tests={1} failures={2} errors={3}" -f $_.Name, $x.testsuite.tests, $x.testsuite.failures, $x.testsuite.errors
}
```

期待値: **93 スイート / 471 テスト / 失敗 0 / エラー 0**。Phase 10 追加分:
`Phase10RegressionTest`(14), `EpisodicEngineJVMTest`(11), `MemoryMigrationTest`(4), `PersonalityGuardTest`(7),
`Stage7JudgementHgbTest`(6), `TimelineProfileTest`(6), `Stage7AdoptionPolicyTest`(2), `RuntimeOptimizationTest`(4),
`Phase10E2ETest`(11), `Phase10CoViewingDiagnosticsTest`(1), `Phase10LongHorizonTest`(3)。

個別実行の例: `.\gradlew.bat --offline :app:testDebugUnitTest --tests dev.muse.plus.Phase10LongHorizonTest --console=plain --no-daemon`

### 1.1 Phase 9 の 31 分発言 1 回の原因診断（仮想時間・JVM）

```powershell
.\gradlew.bat --offline :app:testDebugUnitTest --tests dev.muse.plus.Phase10CoViewingDiagnosticsTest --console=plain --no-daemon
```

`app/build/test-results/testDebugUnitTest/TEST-dev.muse.plus.Phase10CoViewingDiagnosticsTest.xml` の
`system-out` に `coving_diag frames=620 ... speechCandidates=1 spoken=1 adjusted=0 audioEchoGuardUses=0 ...` と
唯一の発言フレーム（f=132 読書/第4章 灯台の秘密, `CHAT_DELIVERED`）が出力される。

## 2. Android 15 エミュレーターの準備

```powershell
$sdk = "C:\Users\junca\AppData\Local\Android\Sdk"
$adb = "$sdk\platform-tools\adb.exe"
# 新規 AVD（CI と同じ system-image・既定デバイス。解像度 320x640 / density 160）
"no" | & "$sdk\cmdline-tools\latest\bin\avdmanager.bat" create avd --name MuseCI10 `
  --package "system-images;android-35;default;x86_64" --force
& "$sdk\emulator\emulator.exe" -avd MuseCI10 -port 5556 -no-window -gpu swiftshader_indirect `
  -no-snapshot -no-audio -no-boot-anim -memory 2560
# 別シェルで起動待ち（sys.boot_completed=1）
& $adb -s emulator-5556 shell "settings put system screen_off_timeout 2147483647; settings put global stay_on_while_plugged_in 1; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard"
```

> 既存の `EngawaP7` AVD（1080x2400）ではフィクスチャの `controls` 画面がタイトルバーに隠れるため、
> CI と同じ新規 AVD（320x640）を使う。エミュレーターは x86_64（WHPX）。TFLite XNNPACK はエミュレーターで
> 無効化される（`YamNet.interpreterOptions()`）。

## 3. ビルド・インストール・端末テスト

```powershell
$base = "C:\Users\junca\AppData\Local\Temp\opencode\engawa-phase10\engawa"
.\gradlew.bat --offline :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug --console=plain --no-daemon
# フィクスチャ（Reader）をビルド
.\gradlew.bat --offline -p tests\screen-fixture assembleDebug --console=plain --no-daemon
$adb install -r -t "$base\app\build\outputs\apk\debug\app-debug.apk"
$adb install -r -t "$base\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk"
$adb install -r -t "$base\tests\screen-fixture\build\outputs\apk\debug\MuseFixture-debug.apk"
$adb shell settings put secure enabled_accessibility_services "dev.muse.plus/dev.muse.plus.ScreenAccess"
$adb shell settings put secure accessibility_enabled 1
# 全端末テスト（UpgradeFrom051Test は 0.5.1-preview APK が必要なため CI ジョブで実行）
$adb shell am instrument -w -r -e rebindFixtureService true -e notClass dev.muse.plus.UpgradeFrom051Test `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
```

期待値（新規 AVD・PCM なし）: **OK (54 tests)**（48 成功 + 引数/モデル依存 6 スキップ、失敗 0）。
`Phase10EndToEndTrialDeviceTest` は `engawaTrial=true` が無いためスキップされる。

Phase 10 だけを個別に回す例:

```powershell
$adb shell am instrument -w -r -e rebindFixtureService true -e class `
  "dev.muse.plus.Phase10LongHorizonDeviceTest,dev.muse.plus.Phase10MemoryDeviceTest,dev.muse.plus.Phase10PersonalityDeviceTest,dev.muse.plus.Phase10AutonomousDeviceTest" `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
```

### 3.1 PCM / Silero VAD / SenseVoice / YAMNet モデルテスト

`ci/pcm-fixture.sh` と同じ固定 URL・固定 SHA-256 のファイルをダウンロードし、`/data/local/tmp/engawa-pcm/` へ
`tokens.txt`, `model.int8.onnx`, `ja.wav`, `yamnet.tflite`, `silero_vad.onnx` を push する。

```powershell
$adb push <dir>\tokens.txt /data/local/tmp/engawa-pcm/tokens.txt   # 他の 4 ファイルも同様
# SHA-256 期待値:
# 4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf  yamnet.tflite
# c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51  model.int8.onnx
# f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc  tokens.txt
# 460bd8dccb0d2a5f4e29c628f837be4082d13defc64c3fc21dd1b6bb0e119095  ja.wav
# 9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6  silero_vad.onnx
$adb shell pm clear dev.muse.plus   # PlaybackTest は SoundModel フォルダが無いことを前提にする
$adb shell am instrument -w -r -e engawaPcm true -e engawaVad true -e engawaAsrReal true `
  -e class "dev.muse.plus.PlaybackTest,dev.muse.plus.SileroVadDeviceTest,dev.muse.plus.AsrRealDecodeDeviceTest" `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
```

期待値: 4 テスト成功（`jniLoads`, `japanesePcmWithoutMicrophone`, `realModelLoadsInfersAndSeparatesSpeechFromSilence`,
`realSenseVoiceDecodeLatencyAndDrops`）。`PlaybackTest` は XNNPACK 無効のエミュレーターオプションで実行され
SIGSEGV しない。

## 4. 実時間トライアル（15 / 31 / 61 分）と仮想長期試験

```powershell
# 実時間トライアル（分を変えて 15, 31, 61 を順に実行。各回の前に pm clear で分離）
$adb shell pm clear dev.muse.plus
$adb shell am instrument -w -r -e engawaTrial true -e engawaTrialMinutes 15 `
  -e class "dev.muse.plus.Phase10EndToEndTrialDeviceTest" dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
# 結果は logcat（EngawaPhase10 trial_progress / trial_final）と
# /sdcard/Download/engawa-phase7/trial_progress-*.txt, trial_final-*.txt に出力
$adb pull /sdcard/Download/engawa-phase7 <保存先>

# 仮想 8 時間 + 365 日（端末 SQLite、数秒で完了）
$adb shell am instrument -w -r -e class "dev.muse.plus.Phase10LongHorizonDeviceTest" `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
```

- `Phase10EndToEndTrialDeviceTest` は v3 エンジン（`perception_hygiene=true` + `PersonalityLayer(true,true)`）、
  `NarrativeMemory`/`NarrativeLink`、`CoViewingDirector`、`PerceptionPacket`、`CompanionMemory`（episodic 検索モード、
  Android SQLite）、`EventTimeline`（gzip JSONL）、`AdaptiveTurbo`、`RuntimeBudget` を 3 秒ごとに実時間で回す。
  モデルはオフライン計数モデルで API 0 回・$0。
- 期待する最終行の形式（実測は `END_TO_END_TEST_REPORT.md`）:
  `EngawaPhase10 trial_final device=... minutes=... elapsedMs=... frames=... memoryWrites=... recallHits=...
  timelineEvents=... timelineReloaded=... actualApiCalls=0 actualCostUsd=0.0 ...`

## 5. APK・署名・ハッシュ検証

```powershell
# ローカルビルド
.\gradlew.bat --offline :app:assembleDebug --console=plain --no-daemon
(Get-Item app\build\outputs\apk\debug\app-debug.apk).Length
(Get-FileHash app\build\outputs\apk\debug\app-debug.apk -Algorithm SHA256).Hash.ToLower()
& "C:\Users\junca\AppData\Local\Android\Sdk\build-tools\35.0.0\apksigner.bat" verify --verbose --print-certs `
  app\build\outputs\apk\debug\app-debug.apk

# GitHub Actions の検証済み APK 取得（run ID / artifact 名は読み替え）
gh run download <run-id> --repo kizoku777/Engawa-AI-Companion-for-Shared-Experiences- `
  -n "Engawa-0.6.0-dev-<sha>-debug" -D <dir>
```

検証済み APK の記録は `PHASE10_ANDROID_REPORT.md` §5。`release-signed-apk` はリポジトリ secrets 未登録のため
`SIGNING.md` の手順で継続署名鍵を登録するまでデバッグ署名（CI 実行ごとの一時鍵）のみ。

## 6. 独立品質評価ラボの再実行

`Engawa-quality-lab` リポジトリの作業ツリーを変更しないため、`independent-quality-lab` 一式を**同一 Git リポジトリの
すぐ下**（例: `<Engawa-phase10>\quality-lab-copy\independent-quality-lab`）へコピーして実行し、終了後にコピーを削除した
（ランナーは `independent-quality-lab` の 2 階層上を対象 Git リポジトリとみなすため）。

```powershell
# worktree を汚さないようコピーして実行（<repo> は feature/phase10-integrated-companion をチェックアウトしたリポジトリ）
Copy-Item -Recurse "<Engawa-quality-lab>\research\independent-quality-lab" "<repo>\quality-lab-copy\independent-quality-lab"
cd "<repo>\quality-lab-copy\independent-quality-lab"
python BENCHMARK_RUNNER\run_benchmark.py --new-ref feature/phase10-integrated-companion `
  --phase10-ref feature/phase10-integrated-companion --workdir "$env:TEMP\qlab-p10-work"
# 自己テスト
python BENCHMARK_RUNNER\tests\run_tests.py
```

出力（`results/evaluation_results.json`, `FAILURE_CASES.json`, `REGRESSION_REPORT.md`, `PRIVACY_TEST_REPORT.md`,
`MODEL_COMPARISON.csv` 等）を確認後、`<repo>\quality-lab-copy` を削除する。結果の要約は
`END_TO_END_TEST_REPORT.md`。

## 7. CI（GitHub Actions）

- `.github/workflows/engawa-android.yml` が `feature/**` への push で `debug-apk`（JVM テスト + lint + assemble）、
  `android-tests`（Android 15 エミュレーター）、`upgrade-from-051`（0.5.1-preview からの上書き・アンインストール・
  インポート）、`release-signed-apk` を実行する。
- 検証済み実行: run `50445664649`（commit `10dacab`、2026-12-19T04:52:36Z〜04:58:12Z、全 4 ジョブ success）。
  テスト結果: JVM 467 件成功、Android 48 成功 + 6 スキップ（失敗 0）。
- workflow_dispatch（モデル付き全端末テスト）は `engawaPcm=true / engawaVad=true / engawaAsrReal=true` を付けて
  `ci/run-android-tests.sh` を実行する（Phase 8 の run `50283897445` と同条件。Phase 10 ではローカルで
  同等の PCM テストを実行済み）。
