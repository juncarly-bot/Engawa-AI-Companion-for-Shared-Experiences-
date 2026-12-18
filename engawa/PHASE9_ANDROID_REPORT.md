# Phase 9 Android レポート：統合認知と表現豊かなコンパニオン

- **ブランチ:** `feature/phase9-cognition`（基準 `feature/perception-integration` の `6a40059` から作成）
- **研究参照:** `research/continuous-cognition-stage3`（`4d00f9d`）、`research/real-world-cognition-stage4`（`c40e1ae`）、`research/integrated-real-world-stage5`（`6246f84`）、`research/perception-stage6`（`4ce1af3`、Stage 6 成果物の確認のみ）。研究ブランチ・`research/` 配下は**一切変更していない**。`main`・過去開発ブランチも未変更。
- **制約:** 大型端末内 LLM は採用しない。既存キャラクター素材・アニメーションを維持し、VOICEVOX は統合しない。有料 API 実験は行わず **0 回・$0**。Stage 5 の蒸留モデル（500 件由来）と実映像統合人物追跡は本番判断に採用しない。Stage 6 は別ブランチ `research/perception-stage6`（最終 `4ce1af3`）で完了しており、Android 側は接続口とガイドだけを用意した（Stage 6 のモデルは未採用）。
- **環境:** Windows ローカル（JDK 17、Gradle オフライン）、GitHub Actions `ubuntu-latest` / Android 15 (API 35) x86_64 エミュレーター。実機 Motorola edge 40 は未接続。

## 1. Phase 0：既存コード監査（分類）

| 領域 | 実装 | 状態 | 根拠・Phase 9 の扱い |
|---|---|---|---|
| 画面取得 | `ScreenAccess`（AccessibilityService + API 34 `takeScreenshotOfWindow`）、`MediaProjection` は音声用 | 実装済み・エミュレーター検証済み | 前面アプリ許可・IME/パスワード/機密除外・`FLAG_SECURE` 尊重。Phase 9 で 32×18 輝度グリッドを追加取得 |
| OCR | ML Kit Japanese/Chinese（`ScreenAccess`） | 実装済み・エミュレーター検証済み | 端末内。Phase 9 では変更なし |
| Accessibility | `ScreenAccess`、`PhoneTools`（限定操作・確認） | 実装済み・エミュレーター検証済み | 生画面の永続保存なし |
| 再生音声取得 | `PlaybackService` + `AudioPlaybackCapture`（対象 UID の MEDIA/GAME） | 実装済み・エミュレーター検証済み、実機未検証 | DRM/オプトアウトは Android が拒否。マイク入力経路は**無い** |
| YAMNet | `YamNet`（TFLite 4.1 MB）+ `AcousticEvents` | 実装済み・CI 検証済み | 9 カテゴリ写像。Phase 9 でイベント bus へ接続 |
| SenseVoice | `PlaybackWords`（sherpa-onnx、239 MB int8、VAD 済み区間） | 実装済み・CI 実デコード検証済み（平均 228.75 ms、最大 336 ms、破棄 0） | Phase 8 の区間 `[start,end]` を維持。Phase 9 で遅延イベントとして bus へ |
| Silero VAD | `SileroVad`/`SileroVadGate`（sherpa-onnx、v5） | 実装済み・CI 検証済み（平均 1.61 ms） | 鳴動なし時は -49 dB ゲートへフォールバック |
| sherpa-onnx | 固定 SHA-256 の AAR 1.12.14 同梱 | 実装済み | 新規ネイティブライブラリなし |
| CoViewingDirector | Phase 8 の配信直前レビュー | 実装済み・JVM/CI 検証済み | v3 パリティ不変。Phase 9 で変更なし |
| メモリ管理 | `StoryGraph`/`NarrativeMemory`/`NarrativeRecall`/`MemoryIndex`/`Bond`/`Predictions`/`Diary`、`Store` v4 | 実装済み・JVM/CI 検証済み | Phase 9 で `MemoryArchive`/`MemorySalientIndex` を追加（DB スキーマ変更なし） |
| 感情管理 | `Mood`/`MiruEmotionDynamics`/`MoodMath`/`Appraisal` | 実装済み・JVM 検証済み | Phase 9 で `EmotionContinuity` を追加 |
| アニメーション | 53 エントリ（52 一意）、`MascotTrack`/`WebpMascot`/`BodyReflex`/`ViewingPosture` | 実装済み・JVM/CI 検証済み | Phase 9 で `BodyPresence` を追加。既存素材は不変 |
| API 呼び出し | `Ai`/`DeepSeekProtocol`/`CloudConsent`/`UsageBudget`/`CallBudget`、DeepSeek とローカル | 実装済み・オフライン検証 | 実 DeepSeek は未使用。Phase 9 で `ApiCostGate` を追加 |
| 費用計測 | `ApiUsage`/`UsageBudget`/`Store.api_usage`、API タブ | 実装済み | Phase 9 で実測トークン・画像回数・キャッシュ・未報告の表示を追加 |
| プライバシー設定 | `CloudConsent`/`PlaybackGate`/`Store.permitted`/`Rules.confidential`/`FLAG_SECURE`/`no_backup` | 実装済み | 既存 UI と同意を維持。研究用設定画面は追加しない |
| 研究試作（GPU 理解・追跡・蒸留・CLAP 等） | `research/` ブランチのみ | 研究試作（本番未採用） | Stage 5 の結果を踏まえ fail-closed の接続口のみ |

**ベースライン（Phase 9 開始時、`6a40059`）:** JVM **364 tests / 0 failures / 0 errors / 0 skipped**（71 スイート）。Phase 8 の CI は Android 15 モデル付き 45 passed / 0 failed / 3 skipped（48 tests）、31 分共同鑑賞 trial 成功（620 フレーム）。Phase 8 の検証済み APK は `Engawa-0.6.0-dev-11863f2-debug`（107,536,700 bytes、SHA-256 `320710f9…e890a`）。
## 2. 実装した Phase 9 機能

1. **認知イベント統合（`CognitionEvent` / `CognitionEventBus`）:** 研究の共通 12 フィールド＋状態（observed/inferred/uncertain/retracted）。重複統合、media_ms 順、遅延 ASR（media_ms は発話開始、available_ms は配信時刻）、期限、矛盾検出、取消、未来情報拒否、容量 512 の追い出し。`PerceptionPacket`/`SceneEvent`/`PlaybackWords.Result`/YAMNet/ユーザー発言のアダプターを `MuseOverlay` に接続。詳細 `COGNITION_INTEGRATION.md`。
2. **長期記憶（`MemoryArchive` / `MemorySalientIndex`）:** gzip 非破壊アーカイブ、単一漢数字（零/〇/一〜九/十/百/千/万/億）・アラビア数字・助数詞・固有名詞の索引、active 500 件＋archive 候補 top8 の選択的再水和と再ランキング、人物/作品フィルタ、訂正 (`correct`)・失効 (`invalidate`)・作品削除、tombstone による復活防止、既存 `entries` 行の移行。`Store.memoryArchive()` と削除連鎖に接続。詳細・1,000/10,000/50,000 件ベンチマークは `MEMORY_BENCHMARK.md`。
3. **動的画面認識（`ScreenChangeAnalyzer`）:** 32×18 輝度グリッドで全体/領域差分、字幕帯（下 30%）、HUD 帯（上 25%）、シフト補正（±3 セル）によるスクロール/カメラ移動、場面転換、静止、信頼度、推奨間隔。`ScreenAccess` がグリッドを Frame に付与し、`MuseOverlay` が `AdaptiveTurbo` の visual/important トリガーと `BodyReflex`/`BodyPresence` へ反映（静止バックオフは既存 `Cognition` の連続不変判定が担当し、初回から静止扱いにしない）。Stage 5 の実映像追跡（proxy-IDF1 .23〜.36）・YOLOS/CLIP 統合追跡は本番確定判断に導入しない。
4. **聴覚・エコー（`AudioEchoGuard`）:** 再生音/マイク/Engawa 自身/環境音の分離、スピーカー 3 秒（ヘッドセット 0.25 秒、Bluetooth 1.2 秒）のエコー尾、相関・音量比・出力経路・AEC 可否・ヒステリシス、マイク未取得フォールバック、身体反応維持。`PlaybackService` で経路/AEC を取得し 250 ms ブロックごとに判定。現行は再生音のみ（マイク入力なし）。詳細 `AUDIO_ECHO_TEST.md`。
5. **感情の連続性（`EmotionContinuity`）:** 10 次元（喜び/悲しみ/驚き/緊張/安心/好奇心/期待/困惑/共感/興奮）の強度・共存・半減期減衰・直前の緊張履歴に基づく勝利の余韻差。`Mood.event(..., intensity)` と `Mood.expression()` に接続し、`MuseOverlay.feel` は Appraisal の強度を渡す。詳細 `EMOTION_AND_ANIMATION_REPORT.md`。
6. **非言語リアクション（`BodyPresence`）:** IDLE/OBSERVE/MAJOR の 3 層、余韻 30 秒、7〜11.5 秒の可変待機、直近 3 動作の反復禁止、`curious_lean` の覗き込み、読書/勉強での縮小、台詞/緊迫時の大型反応抑制、出荷済み `ALL_ANIMATIONS` のみ。`MuseOverlay.presenceTick` で `express` へ接続。
7. **API 費用最適化（`ApiCostGate` + API タブ）:** 重要・新規人物・矛盾・複雑・記憶関連・不確実・高新規性は API、重複画像・同一字幕・既知イベント・明確な非言語反応・単純変化は端末内、連続 5 回ローカルかつ 60 秒経過で周期機会を許可。`AutonomyHost.model().think` に接続し、`costSummary()`/`debugReport()` に統計。API タブへ入力/出力トークン（実測）、画像処理回数、キャッシュ利用、報告あり/未報告、推定費用の区別を追加。詳細 `API_COST_REPORT.md`。
8. **保留判断（`UncertaintyPolicy`）:** 人物同一性不明・発話者不明・画面/音声取得不能・API 応答遅延・字幕矛盾・未来不明・未検証モデル・低信頼を区別。観測/推測/ユーザー明示を分離し、推測を確定記憶にしない。身体・表情は常に許可。`PerceptionIntegration.uncertainty` を追加。
9. **プライバシー・安定性:** 既存の同意・`PlaybackGate`・`FLAG_SECURE`・機密判定・停止世代・通知を維持。イベント bus とメモリは容量制限、生画面/音声は保存しない。`researchPerceptionModules` は既定オフ。
10. **Stage 6 連携:** `PerceptionBackends` の fail-closed ゲートを維持し、`STAGE6_MODEL_INTEGRATION_GUIDE.md` に成果物・検証条件・手順を明文化。研究ブランチには触れていない。
## 3. テスト結果（ローカル）

- **JVM:** `./gradlew --offline :app:testDebugUnitTest :app:compileDebugAndroidTestJavaWithJavac` → **401 tests / 0 failures / 0 errors / 0 skipped**（82 スイート）。Phase 8 の 364 件から 37 件増。
  - 新規: `CognitionEventBusTest` 6、`MemoryArchiveTest` 6、`MemoryBenchmarkTest` 1、`ScreenChangeAnalyzerTest` 5、`AudioEchoGuardTest` 5、`EmotionContinuityTest` 3、`BodyPresenceTest` 2、`ApiCostGateTest` 3、`UncertaintyPolicyTest` 4、`ApiUsageDetailTest` 1、`Phase9LongRunTest` 1。
  - 既存回帰: `AutonomyParityTest`（1,676 tick）、`AutonomyDeviceParityTest`、`AutonomyBridgeTest`、`CoViewingDirectorTest`、`PerceptionBackendsTest`、`NarrativeScenarioTest`、`MascotTrackTest`/`ExpansionTest`/`SharedLifeTest`/`TogetherTest` 等すべて合格。
- **仮想 30/60/120 分（`Phase9LongRunTest`, JVM 仮想時間。実時間・実機ではない）:**
  - 30 分: 600 frames / 120 ms、events 650、bus size 227（max 434、capacity 512）、active 11、expired 423、evicted 0、memory 3、maxSearch 1,072 µs、body motions 113、cuts 14、API ask 10 / local 590、savedTokens 284,380。
  - 60 分: 1,200 frames / 104 ms、events 1,300、bus 445（max 445）、active 11、expired 855、memory 6、maxSearch 2,272 µs、motions 193、cuts 28、API ask 19 / local 1,181。
  - 120 分: 2,400 frames / 133 ms、events 2,600、bus 445（max 445）、active 11、expired 2,155、memory 12、maxSearch 1,530 µs、motions 381、cuts 54、API ask 37 / local 2,363。
- **メモリベンチマーク（JVM、`MemoryBenchmarkTest`）:** 1,000/10,000/50,000 件で追加 15/154/330 ms、flush 17/170/681 ms、再読込 38/318/915 ms、検索平均 64/118/37 µs、gzip+Base64 16,720/164,372/820,524 bytes、削除後件数 999/9,999/49,999。詳細と推定 RAM は `MEMORY_BENCHMARK.md`。
## 4. GitHub Actions 検証（Android 15）

### 4.1 コード修正 commit `bb00ac9` の回帰（run 50350908007、成功）

- 実行: `feature/phase9-cognition` push、head `bb00ac9691a5c4844e739238c3aa32b10006ed1e`、2026-12-18T17:34:47Z 作成、17:40:23Z 完了（全体 success）。
- **debug-apk**: `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` 成功。JVM **401 tests / 0 failures / 0 errors / 0 skipped**（82 スイート、artifact XML 集計）、`lintDebug` 成功（ローカル実行の lint レポート: **0 errors / 27 warnings**）、debug APK 生成。
- **android-tests**: Android 15 (API 35) x86_64 エミュレーターで **43 passed / 0 failed / 6 skipped**（49 tests）。`Phase9DeviceTest.phase9CognitivePipelineLoopOnAndroid` 成功（0.256 s、CI logcat: frames=2400 accepted=2600 busSize=445 busCapacity=512 memory=12 asks=67 locals=2333 bodyMotions=438 meanUs=97.0 maxUs=17887.4 pssBeforeKb=154286 pssAfterKb=118718）、`AdaptiveTurboDeviceTest.actualObservationIntervalsAndAudioBurst` 成功（55.657 s）、screen fixture / periodic captions 成功。skip 6 件はモデル・長時間・マイク fixture 依存（`AsrRealDecodeDeviceTest`, `CoViewingProductDeviceTest`, `ContinuousSoakTest`, `PlaybackTest.japanesePcmWithoutMicrophone`, `SileroVadDeviceTest`, `WalkTest.tenMinutes`）。
- **upgrade-from-051**: 0.5.1-preview → 本ビルドの同一キー更新・データ移行・別キー拒否（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）を Android 15 で確認し成功。
- **release-signed-apk**: ジョブ自体は成功だが、`ENGAWA_KEYSTORE_B64` / `ENGAWA_KEYSTORE_PASSWORD` が空のため `signed=false` で署名 artifact の upload は skip（§5）。

### 4.2 検出・修正した不具合と再検証

- `974aa93` の初回 Android 15 run（50347904155 / 50347904762）で `AdaptiveTurboDeviceTest.actualObservationIntervalsAndAudioBurst` が失敗（`base interval present: [21787, 10029]` / `[21901, 9978]`）。原因は `MuseOverlay` が輝度グリッド未取得の初回から `ScreenChangeAnalyzer.Change.NONE` を STATIC とみなし、`unchanged` と静止バックオフ（10–20 s）を最初のフレームから適用していたこと。
- `bb00ac9` で `screenChangeValid` を導入し、実際のグリッド解析後だけ visual/important トリガーを適用。STATIC バックオフは既存 `Cognition` の連続不変判定（3 回目/6 回目）に委ね、初回から静止扱いにしないよう修正。run 50350908007 で JVM 401 件・Android 15 43 件（`AdaptiveTurboDeviceTest` 55.657 s を含む）・更新試験の成功を再確認した。

### 4.3 30 分以上の共同鑑賞 trial（実時間、Android 15 エミュレーター）

- **初回 run 50347904255（commit `974aa9366c07e7158b34fdf9f970287b6d7f6e19`、cadence 修正前、workflow `engawa-phase9-soak.yml`、run 作成 2026-12-18T17:18:53Z、job 17:19:01Z〜17:53:01Z、success）**: `CoViewingProductDeviceTest.thirtyMinuteCoViewingTrial` が **1 test passed / 0 failed / 0 skipped**（1860.062 s、`BUILD SUCCESSFUL in 31m 19s`）。
  - `coving_final`: `minutes=31 elapsedMs=1860000 frames=620 engineSteps=620 decisions=620 spoken=1 speechCandidates=1 bodyOnly=0 repeatSuppressed=0 interruptGuards=0 quietBody=0 memoryBackedKept=1 modelRequests=50 actualApiCalls=0 actualCostUsd=0.0 engineMeanMs=1.1184 engineMaxMs=9.350 engineBytes=45294 warmPssKb=35264 finalPssKb=37285 warmJavaKb=4052 finalJavaKb=4772 warmNativeKb=7573 finalNativeKb=7852`。
  - 成果物: artifact `Engawa-phase9-soak-results`（id 17251702786、29,026 bytes）に `coving_progress-*.txt` **30 個**（minute 1〜30、30 分時点で frames=601・spoken=1・modelRequests=49）と `coving_final-1911641.txt`、Android test XML を収録。31 分目の完了値は `coving_final` に記録される。オフライン計数モデルのため **API 0 回・費用 $0**。
  - 対象 commit は cadence 修正前の `974aa93`。`CoViewingProductDeviceTest` は `MuseOverlay`/`AdaptiveTurbo` を通らないため、修正 `bb00ac9` の検証は §4.1 の run 50350908007 が担う。
- **修正後 再実行 run 50355671134（commit `fcdd2f5c5ee8c37a7d07a6a17a95bf2f69d8ea7e` = アプリコード `bb00ac9` + ドキュメント/検証記録 + soak workflow の concurrency、run 作成 2026-12-18T18:00:47Z、job 18:00:53Z〜18:34:18Z、success）**: `CoViewingProductDeviceTest.thirtyMinuteCoViewingTrial` が **1 test passed / 0 failed / 0 skipped**（XML 1860.553 s、case 1860.066 s、`Finished 1 tests` 18:34:14Z、`BUILD SUCCESSFUL in 31m 14s`）。
  - `coving_final`: `minutes=31 elapsedMs=1860000 frames=620 engineSteps=620 decisions=620 spoken=1 speechCandidates=1 bodyOnly=0 repeatSuppressed=0 interruptGuards=0 quietBody=0 memoryBackedKept=1 modelRequests=44 actualApiCalls=0 actualCostUsd=0.0 engineMeanMs=0.7119 engineMaxMs=5.572 engineBytes=43729 warmPssKb=35264 finalPssKb=36989 warmJavaKb=4084 finalJavaKb=4588 warmNativeKb=7565 finalNativeKb=7681`。
  - PSS は warmup（minute 2）後 **+1,725 KB（+4.9%）**、Java heap +504 KB、native +116 KB。620 フレーム、spoken 1、memoryBackedKept 1、モデル要求 44・**API 0 回・$0**、エンジン平均 0.712 ms / 最大 5.572 ms、エンジン状態 43,729 bytes。オフライン計数モデル。
  - 成果物: artifact `Engawa-phase9-soak-results`（id 17256670192、28,903 bytes、18:34:16Z 作成）に `coving_progress-*.txt` **30 個**（minute 1〜30、30 分時点で frames=601・spoken=1・modelRequests=43）、`coving_final-1897085.txt`、Android test XML・logcat を収録。
  - 同じ commit `fcdd2f5` の Engawa APK CI（run 50355671315、18:00:47Z〜18:06:56Z、success）も確認: debug-apk / upgrade-from-051 / android-tests（49 tests・0 failed・6 skipped、`AdaptiveTurboDeviceTest` 55.64 s、`Phase9DeviceTest` 0.303 s）/ release-signed-apk。アプリコードは `bb00ac9` から変更していない。

## 5. 検証済み APK（run 50350908007、commit `bb00ac9`）

- artifact: `Engawa-0.6.0-dev-bb00ac9-debug`（id 17251570800、2026-12-18T17:37:14Z 作成、47,275,990 bytes zip）。
- ファイル: `Engawa-0.6.0-dev-bb00ac9-debug.apk`、**107,651,388 bytes**、SHA-256 **`66451802edc949947b415ffc966498522424dc78de2219a810faf601ab67b6c4`**。同梱 `.sha256` および `Engawa-apk-for-signing/app-debug.apk` の実測 SHA-256 と一致。
- `apksigner verify --verbose --print-certs`（Android build-tools 35.0.0）: exit 0、**APK Signature Scheme v2: true**（v1/v3/v4 は false）、signer #1 DN `C=US, O=Android, CN=Android Debug`、証明書 SHA-256 `fa3c24e4bfaa797da0bd4585c581273c0c0ebc803826d0f8033eadba6d2252e9`、RSA 2048、公開鍵 SHA-256 `c8d52ce5a376a74ac5851f38ea7f13c2b757424437cd508d9b46010d57ee82a2`。
- これは **デバッグ署名**（CI 実行ごとの一時デバッグ鍵）であり、継続署名の本番鍵ではない。将来の継続署名 APK との上書き更新はできない。`release-signed-apk` は secrets 未登録のため `signed=false` で、リリース署名 APK は未生成（Phase 8 と同じ、`engawa/SIGNING.md` 参照）。
- 検証ログと APK のローカル控え: `C:\Users\junca\.cline\data\workspaces\chat\engawa-phase9-verified\`（`APK_VERIFY.txt`、`.sha256`、APK）。

## 6. 未検証事項・残課題・次回の最優先作業

- **実機（Motorola edge 40 / Android 14+）:** 未接続・未検証。実機の Silero/SenseVoice 実デコード遅延、`AudioPlaybackCapture` のアプリ別可否（DRM/オプトアウト）、スピーカー/イヤホン切替、実マイク回り込みと AEC の実効性、ML Kit OCR の精度・遅延、画面変化の誤発火、60 fps の実フレーム時間・CPU・電池・発熱、30/60/120 分の実時間安定性は未測定。`DEVICE_TEST_REPORT.md` の手順を実機で実施する。
- **実 DeepSeek API:** 有料 API は 0 回・$0。実 API での `ApiCostGate` の節約率、費用・キャッシュヒット率、発言品質・過剰抑制・不適切な割り込みは未検証。承認済み予算で実機/保存済み実応答を使って検証する。
- **Stage 6 モデル:** 接続口（`PerceptionBackends` の fail-closed ゲート）とガイドのみ。実モデルの精度・端末内レイテンシ・電池・発熱は未検証であり、STAGE6 成果物が `DEVICE_VERIFIED` になるまで本番採用しない。Stage 5 の蒸留モデル（500 件）と実映像追跡（proxy-IDF1 .23〜.36）は本番判断に使わない。
- **Stage 5 の制約:** 実映像の画面変化 F1 .63〜.73、CLAP 重複音源 top1 .44/.33、Whisper BGM SNR0 CER .23、証拠隠し reject の過剰回答 .72 は未解決の研究課題であり、Android 側の `ScreenChangeAnalyzer`/`AudioEchoGuard` はこれらを置き換えるものではない。
- **音声経路:** 現行は再生音のみでマイク入力を新設していない。`AudioEchoGuard` は将来のマイク経路と実機 AEC のための防御であり、実機での誤抑制/割り込み率は未検証。AudioPlaybackCapture が拒否されるアプリでは音声イベントを出さず縮退する。
- **記憶:** ベンチマークは JVM の合成データ。実機 SQLite の起動時間・ストレージ・電池、実作品での人物/作品記憶の長期更新・訂正・日記/人物/思い出タブとの実機整合は未検証。人物同定は Stage 5 の実映像結果を踏まえ確定判断に使わない。
- **継続署名:** `ENGAWA_KEYSTORE_B64` / `ENGAWA_KEYSTORE_PASSWORD` は未登録のまま（`release-signed-apk` は `signed=false`）。今回の検証済み APK はデバッグ署名だが、SHA-256 整合と APK Signature Scheme v2 検証（`apksigner` exit 0）は確認済み。
- **次回の最優先作業:** 1) Motorola edge 40 実機で `DEVICE_TEST_REPORT.md` の手順（AudioPlaybackCapture/DRM/FLAG_SECURE、実マイク・AEC、画面変化、30/60 分実時間、電池・発熱・FPS）を実施、2) 承認済み予算で実 DeepSeek API の費用・品質・`ApiCostGate` 効果を測定、3) Stage 6 の成果物を `STAGE6_MODEL_INTEGRATION_GUIDE.md` に従って `LOCAL_ONLY` → 実機 `DEVICE_VERIFIED` へ段階検証、4) 実機で長期記憶の更新・訂正・削除とタブ整合を確認。

## 7. 成果物・ブランチ

- ブランチ: `feature/phase9-cognition`（基準 `6a40059`）。実装・テスト commit **`974aa93`**、cadence 修正 commit **`bb00ac9`**、検証記録・soak workflow 更新 commit **`fcdd2f5`**（アプリコードは `bb00ac9` から不変）、結果追記は後続のドキュメント commit（`main` へのマージなし、公開リリースなし）。
- 必須ドキュメント: `PHASE9_ANDROID_REPORT.md`（本ファイル）、`COGNITION_INTEGRATION.md`、`MEMORY_BENCHMARK.md`、`AUDIO_ECHO_TEST.md`、`EMOTION_AND_ANIMATION_REPORT.md`、`API_COST_REPORT.md`、`DEVICE_TEST_REPORT.md`、`STAGE6_MODEL_INTEGRATION_GUIDE.md`、`PROGRESS.md`。
- 研究ブランチ・`research/` は未変更。`main`・過去開発ブランチも未変更。


