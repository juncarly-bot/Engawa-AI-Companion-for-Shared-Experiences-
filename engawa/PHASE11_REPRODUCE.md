# Phase 11 再現手順

- ブランチ: `feature/phase11-research-integration`
- 前提: JDK 17+、Android SDK API 35、build-tools 35.0.0、platform-tools、Android 15 x86_64 エミュレーター。
- パスに非 ASCII 文字が含まれる環境では、ASCII の作業コピー / ジャンクションで実行する（OneDrive 同期によるファイルロック回避）。
- 依存は事前に Gradle キャッシュ済み（`--offline` 実行）。初回のみ `sherpa-onnx-1.12.14.aar` と TFLite 2.16.1 AAR を固定 SHA-256 で取得する。
- 有料 API は 0 回。すべてオフライン / モック / 端末内モデル。

## 1. JVM テスト（Phase 11 追加分を含む全件）

```powershell
cd <repo>\engawa
.\gradlew.bat --offline :app:testDebugUnitTest --console=plain --no-daemon
# 結果集計（TEST-*.xml から）
$xmls = Get-ChildItem app\build\test-results\testDebugUnitTest\TEST-*.xml
$t=0;$f=0;$e=0;$s=0
foreach($x in $xmls){ [xml]$d=Get-Content $x.FullName -Raw -Encoding UTF8; $t+=[int]$d.testsuite.tests; $f+=[int]$d.testsuite.failures; $e+=[int]$d.testsuite.errors; $s+=[int]$d.testsuite.skipped }
"suites=$($xmls.Count) tests=$t failures=$f errors=$e skipped=$s"
```

期待値: **suites=100 / tests=517 / failures=0 / errors=0 / skipped=0**。
Phase 11 追加テスト（46 件）:
- `Stage2EpisodicJVMTest` (11): Stage 2 contract suite（Stage 2 research の `Stage1TestSuite` を InMemoryStore 向けに移植）
- `Stage2FeaturesJVMTest` (9): grounding abstention / 日本語・数値・人物検索 / 訂正・削除 / compact chunk postings・ベクトル / frozen reranker / QueryAnalysis
- `WorldModelJVMTest` (9): 世界モデル Java コア研究 TestSuite
- `WorldModelSessionTest` (7): ブリッジ、永続化/再生、伏線・予測、デリベレーション、削除/epoch、有界性
- `PersonalityPhase11Test` (4): 反迎合、適応ポート、ReflectionTiming、プロンプト資産
- `Stage8AdoptionPolicyTest` (3): 知覚モデル受け入れ fail-closed、禁止重み非同梱
- `Phase11LongRunTest` (3): 仮想 30/60/120 分の統合有界性

## 2. Lint / APK ビルド

```powershell
.\gradlew.bat --offline :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest --console=plain --no-daemon
```

ローカル lint レポート: **0 errors / 40 warnings**（HTML/XML は `app\build\reports\lint-results-debug.*`）。

## 3. 端末テスト（Android 15 エミュレーター）

```powershell
$adb = "C:\Users\junca\AppData\Local\Android\Sdk\platform-tools\adb.exe"
$base = "<repo>\engawa"
& $adb -s emulator-5556 install -r -t "$base\app\build\outputs\apk\debug\app-debug.apk"
& $adb -s emulator-5556 install -r -t "$base\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk"
& $adb -s emulator-5556 shell am instrument -w -r -e class `
  "dev.muse.plus.Phase11MemoryStage2DeviceTest,dev.muse.plus.Phase10MemoryDeviceTest" `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
```

期待値（ローカル MuseCI10 320×640 / API 35 / x86_64 エミュレーター）:
- `Phase11MemoryStage2DeviceTest`: **4/4 成功**（compact chunk index・vectors・cold recall・reopen・削除/VACUUM、Phase 10 Stage 1 DB 昇格再索引、CompanionMemory の grounding abstention/shadow metrics、世界モデルの NarrativeMemory 永続化と clearAll 後 fail-closed）。
- `Phase10MemoryDeviceTest`: **3/3 成功**（Stage 2 エンジン上でも回帰なし）。
- 全端末テストは CI `Engawa APK` の `android-tests` ジョブで実行され、結果は `PHASE11_ANDROID_REPORT.md` に記録。

## 4. 仮想長時間（JVM）

```powershell
.\gradlew.bat --offline :app:testDebugUnitTest --tests "dev.muse.plus.Phase11LongRunTest" --console=plain --no-daemon
```

`TEST-dev.muse.plus.Phase11LongRunTest.xml` の `system-out` に `EngawaPhase11 minutes=30|60|120 ...` が出る。
例（最終実行時）:
```
minutes=30  frames=600  reflections=5  memories=10 worldEvents=573 worldLogBytes=176616 worldPromptLen=153 hot=10
minutes=60  frames=1200 reflections=10 memories=20 worldEvents=541 worldLogBytes=166857 worldPromptLen=124 hot=20
minutes=120 frames=2400 reflections=20 memories=40 worldEvents=475 worldLogBytes=146702 worldPromptLen=124 hot=40
```
（`worldEvents` は 600 上限内でバッチ剪定され変動する。reflections は ReflectionTiming のレート上限内。）

## 5. 実時間トライアル（エミュレーター / 実機）

```powershell
& $adb -s emulator-5556 shell am instrument -w -r `
  -e class dev.muse.plus.Phase10EndToEndTrialDeviceTest `
  -e engawaTrial true -e engawaTrialMinutes 30 `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
& $adb -s emulator-5556 pull /sdcard/Download/engawa-phase7 .\trial30
```

結果例（30 分、Android 15 エミュレーター、`OK (1 test)`、API 0 回）: `frames=600 recallRuns=29 recallHits=29 memoryWrites=30 memoryFailures=0 engineMeanMs=2.1059 adaptiveBurst=48 adaptiveNormal=132 adaptiveStatic=420 timelineEvents=600 timelineReloaded=600`。詳細は `PHASE11_ANDROID_REPORT.md` §7.4。実機（Motorola edge 40）手順は `PHASE11_DEVICE_TEST_PROCEDURE.md`。

## 6. CI（GitHub Actions）

- `Engawa APK`（`.github/workflows/engawa-android.yml`）: `feature/phase11-research-integration` への push で
  `debug-apk`（JVM 全件・lint・APK）、`android-tests`（Android 15 全端末テスト）、`upgrade-from-051`、`release-signed-apk`（secrets 未登録のため `signed=false`）が走る。
- 結果確認: `gh run list --repo kizoku777/Engawa-AI-Companion-for-Shared-Experiences- --branch feature/phase11-research-integration`
- APK 取得と検証:
```powershell
gh run download <run-id> --repo kizoku777/Engawa-AI-Companion-for-Shared-Experiences- -n Engawa-0.6.0-dev-<sha>-debug -D .\apk
Get-FileHash .\apk\Engawa-0.6.0-dev-<sha>-debug.apk -Algorithm SHA256
C:\Users\junca\AppData\Local\Android\Sdk\build-tools\35.0.0\apksigner.bat verify --verbose --print-certs .\apk\Engawa-0.6.0-dev-<sha>-debug.apk
```

## 7. 独立 E2E 評価ランナーの再実行（研究ブランチを変更しない）

```powershell
# Engawa-phase10 リポジトリから一時 worktree を切り、研究ラボをコピーして実行（研究ブランチは触らない）
git -C Engawa-phase10 worktree add --detach <temp>\e2e-work <phase11-code-commit>
robocopy <repo>\Engawa-AI-Companion-for-Shared-Experiences-\research\end-to-end-experience-lab <temp>\e2e-work\research\end-to-end-experience-lab /E
cd <temp>\e2e-work\research\end-to-end-experience-lab
python RUNNER/run_e2e_lab.py --phase10-ref HEAD --workdir <temp>\e2e-run
```

Phase 10 最終コード（`828cc70` 時点）での再実行結果は `PHASE11_RESEARCH_ADOPTION.md` §6 を参照。
