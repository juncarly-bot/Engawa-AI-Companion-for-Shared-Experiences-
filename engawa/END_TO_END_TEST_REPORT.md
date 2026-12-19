# Phase 10 エンドツーエンド統合試験レポート

対象ブランチ: `feature/phase10-integrated-companion`
環境: Windows 11 + Android SDK（platform-tools、emulator 37.x、build-tools 35.0.0、API 35 x86_64 system-image）、
新規 AVD `MuseCI10`（320×640 / density 160、CI と同一の `system-images;android-35;default;x86_64`）、
WHPX 加速・SwiftShader。実機（Motorola edge 40 / Android 14+）は未接続のため、以下はすべて
**Android 15 エミュレーターまたは JVM** の結果であり、実機性能・電池・発熱を保証しない。

モデルはすべてオフライン計数モデル（`AutonomyEngine.Model` が `Reply(null,false)` を返す）または
オフライン/モック経路。**有料 API 呼び出し 0 回・費用 $0。**

---

## 1. 実時間トライアル（15 / 31 / 61 分）

### 1.1 ハーネス `Phase10EndToEndTrialDeviceTest.integratedRealTimeTrial`

実時間で Phase 10 実行時スタックを同時に動かす:

- v3 自律エンジン（`AutonomyHost.config()` = `v3_optimized_config.json`、`perception_hygiene=true`）に
  実行時と同じ `PersonalityLayer(true, true)` を接続。
- シーンは Phase 9 共同鑑賞と同一の 3 秒フレーム × 4 活動（ゲーム/動画/読書/勉強）サイクル。
- `PerceptionPacket.build`、`NarrativeMemory`/`NarrativeLink`、`AutonomyBridge.Sessions`、`CoViewingDirector`。
- 共有長期記憶 `CompanionMemory.get()`（実 Android SQLite `AndroidSqliteStore`、検索モード `episodic`）:
  毎分 1 件の耐久記憶を `remember()` で書き込み、2 分目以降は毎分 `search()` で直前分の記憶を想起。
- `EventTimeline`（gzip JSONL 永続化）: シーン変化ごとに `CommonEvent`（`visual_object`/`asr_segment`）を投入。
- `AdaptiveTurbo`: 30 秒ごとのシーン変化トリガーとその間の静止ページで観察間隔を決定。
- `RuntimeBudget`: 毎分、実機（エミュレーター）の熱ステータス・省電力・電池残量・画面状態を入力。
- 毎分 `Phase7Metrics.write("trial_progress", ...)` と logcat、終了時に `trial_final` を出力。
- 合否: 経過時間 ≥ 設定分 − 1 秒、フレーム数 ≥ 分 × 20 − 10（かつ +5 以下）、API 呼び出し 0、
  エンジン状態 < 2 MB、記憶書込み ≥ 分 − 1・失敗 0、想起プローブ実行 & ヒット > 0、タイムラインイベント > 0・
  gzip 永続化・再読込件数一致、関係サマリ非空、Adaptive のバーストと非バーストの両方が発生、
  warmup（2 分）後の PSS 増加 < 96 MB・Java ヒープ増加 < 48 MB・native ヒープ増加 < 64 MB。

### 1.2 15 分トライアル（実測）

実行: 2026-12-19 13:59:22〜14:14:22（端末時計）、`Time: 900.596 s`、**OK (1 test)**。

`trial_final`:

```
trial_final device=Android SDK built for x86_64 sdk=35 minutes=15 elapsedMs=900007 frames=300 engineSteps=300
decisions=300 spoken=0 speechCandidates=0 bodyOnly=0 repeatSuppressed=0 interruptGuards=0 quietBody=0
memoryBackedKept=0 memoryWrites=15 memoryFailures=0 recallRuns=14 recallHits=53 timelineEvents=300
timelineRejected=0 adaptiveBurst=24 adaptiveNormal=66 adaptiveStatic=210 adaptiveSlow=0 budgetUpdates=14
modelRequests=28 actualApiCalls=0 actualCostUsd=0.0 engineMeanMs=2.7659 engineMaxMs=35.395
memoryMeanMs=15.432 memoryMaxMs=41.198 recallMeanMs=2.562 recallMaxMs=5.090 engineBytes=27227
warmPssKb=37127 finalPssKb=39378 warmJavaKb=3364 finalJavaKb=4680 warmNativeKb=7079 finalNativeKb=7684
memoryReady=true relationshipChars=16 timelinePersistedBytes=5532 timelineReloaded=300
```

- 300 フレーム（3 秒 × 300 = 900 秒）を正確に実時間で完了。エンジン平均 2.77 ms / 最大 35.4 ms。
- 記憶: 15 件書込み・失敗 0、想起 14 回・累計ヒット 53 件（平均 3.8 件/回）。記憶書込み平均 15.4 ms / 最大 41.2 ms、
  想起平均 2.56 ms / 最大 5.09 ms。
- タイムライン: 300 イベント全受理・拒否 0、gzip JSONL 5,532 文字（Base64）で永続化、再読込 300 件一致。
- Adaptive: burst 24 / normal 66 / static 210（30 秒ごとのシーン変化でバースト、静止区間で 10–20 秒バックオフ）。
- メモリ: PSS 37,127 → 39,378 KB（+2,251 KB、+6.1%）、Java 3,364 → 4,680 KB（+1,316 KB）、
  native 7,079 → 7,684 KB（+605 KB）。テスト境界内（<96/48/64 MB）。
- 発話 0 回（オフライン計数モデルのため。Phase 9 の 31 分 1 回の原因は §4 参照）。
- 成果物: `trial_progress` 14 ファイル + `trial_final`（`/sdcard/Download/engawa-phase7/` から取得）。

### 1.3 31 分トライアル（実測）

実行: 2026-12-19 14:22:00〜14:53:00（端末時計）、`Time: 1,861.086 s`、**OK (1 test)**。

`trial_final`:

```
trial_final device=Android SDK built for x86_64 sdk=35 minutes=31 elapsedMs=1860010 frames=620 engineSteps=620
decisions=620 spoken=0 speechCandidates=0 bodyOnly=0 repeatSuppressed=0 interruptGuards=0 quietBody=0
memoryBackedKept=0 memoryWrites=31 memoryFailures=0 recallRuns=30 recallHits=117 timelineEvents=620
timelineRejected=0 adaptiveBurst=48 adaptiveNormal=138 adaptiveStatic=434 adaptiveSlow=0 budgetUpdates=30
modelRequests=57 actualApiCalls=0 actualCostUsd=0.0 engineMeanMs=2.5413 engineMaxMs=37.950
memoryMeanMs=16.045 memoryMaxMs=43.480 recallMeanMs=3.018 recallMaxMs=10.582 engineBytes=48685
warmPssKb=37330 finalPssKb=38517 warmJavaKb=3268 finalJavaKb=3472 warmNativeKb=7026 finalNativeKb=6746
memoryReady=true relationshipChars=16 timelinePersistedBytes=10336 timelineReloaded=620
```

- 620 フレーム（3 秒 × 620 = 1,860 秒）を正確に実時間で完了。エンジン平均 2.54 ms / 最大 38.0 ms。
- 記憶: 31 件書込み・失敗 0、想起 30 回・累計ヒット 117 件（平均 3.9 件/回）。書込み平均 16.0 ms / 最大 43.5 ms、
  想起平均 3.02 ms / 最大 10.58 ms。
- タイムライン: 620 イベント全受理・拒否 0、gzip JSONL 10,336 文字、再読込 620 件一致。
- Adaptive: burst 48 / normal 138 / static 434。
- メモリ: PSS 37,330 → 38,517 KB（**+1,187 KB、+3.2%**）、Java 3,268 → 3,472 KB（+204 KB）、
  native 7,026 → 6,746 KB（−280 KB）。31 分連続でも PSS は warmup 比 +3.2% に収まり、単調増加なし
  （分ごとの PSS は 36.7–42.6 MB の範囲で変動）。エンジン状態 48,685 bytes。
- 発話 0 回（オフライン計数モデル、§3 参照）。成果物: `trial_progress` 30 ファイル + `trial_final`。

### 1.4 61 分トライアル（実測・GitHub Actions Android 15 エミュレーター）

実行: GitHub Actions run **`50449448376`**（commit `7eb2ffc`、workflow `Engawa Phase 10 soak`、run 作成
2026-12-19T05:33:09Z、ジョブ 05:33:17Z〜06:37:10Z、**success**）。Android 15 x86_64 エミュレーター（KVM）、
同じ `Phase10EndToEndTrialDeviceTest` を `TRIAL_MINUTES=61` で実行。artifact
`Engawa-phase10-soak-results`（id 17296441534、55,513 bytes）に `trial_progress` 60 件 + `trial_final` +
Android test XML + logcat を収録。テスト XML: `tests=1 failures=0 errors=0 skipped=0 time=3660.87`。

`trial_final`:

```
trial_final device=Android SDK built for x86_64 sdk=35 minutes=61 elapsedMs=3660000 frames=1220 engineSteps=1220
decisions=1220 spoken=0 speechCandidates=0 bodyOnly=0 repeatSuppressed=0 interruptGuards=0 quietBody=0
memoryBackedKept=0 memoryWrites=61 memoryFailures=0 recallRuns=60 recallHits=237 timelineEvents=1220
timelineRejected=0 adaptiveBurst=94 adaptiveNormal=272 adaptiveStatic=854 adaptiveSlow=0 budgetUpdates=60
modelRequests=112 actualApiCalls=0 actualCostUsd=0.0 engineMeanMs=0.9314 engineMaxMs=10.041
memoryMeanMs=3.808 memoryMaxMs=10.687 recallMeanMs=0.833 recallMaxMs=1.452 engineBytes=92235
warmPssKb=36082 finalPssKb=39442 warmJavaKb=3272 finalJavaKb=4144 warmNativeKb=7021 finalNativeKb=6818
memoryReady=true relationshipChars=16 timelinePersistedBytes=18480 timelineReloaded=1220
```

- 1,220 フレーム（3 秒 × 1,220 = 3,660 秒 = 61 分）を実時間で完了。エンジン平均 0.93 ms / 最大 10.04 ms
  （高速な CI KVM ランナー）。
- 記憶: 61 件書込み・失敗 0、想起 60 回・累計ヒット 237 件（平均 4.0 件/回）。書込み平均 3.81 ms / 最大 10.69 ms、
  想起平均 0.83 ms / 最大 1.45 ms。エンジン状態 92,235 bytes。
- タイムライン: 1,220 イベント全受理・拒否 0、gzip JSONL 18,480 文字、再読込 1,220 件一致。
- Adaptive: burst 94 / normal 272 / static 854。
- メモリ: PSS warmup（2 分）36,082 → 最終 39,442 KB（**+3,360 KB、+9.3%**）、Java 3,272 → 4,144 KB（+872 KB）、
  native 7,021 → 6,818 KB（−203 KB）。60 分間の分次 PSS は 35.5–41.2 MB で頭打ち・単調増加なし。
  テスト境界（<96/48/64 MB）内。
- API 0 回・$0。成果物は artifact `Engawa-phase10-soak-results` に保存（CI よりダウンロードして確認）。

---

## 2. 仮想時間 長期試験（8 時間 / 30 日 / 365 日）

### 2.1 JVM（`Phase10LongHorizonTest`, 3 件）

- **8 時間ランタイム**（9,600 スロット = 3 秒 × 8 時間、AdaptiveTurbo + RuntimeBudget 4,800 ステップ）:
  `virtual8h slots=9600 normal=73 burst=688 static=8107 slow=732 maxIntervalMs=20000 minBurstMs=1200
  pausedBudgetSteps=0 yamnetOffSteps=0 yamnetSlowedSteps=456 asrPrioritySteps=40 elapsedMs=28`
  - 通常・バースト・静止・スロー（省電力/熱/低電池/バックプレッシャー）の 4 種がすべて発生。
  - 観察間隔は 1,100–20,000 ms、バーストは 1,200 ms。対話的・SEVERE 未満では一度も観察停止しない。
  - 省電力 10 分 + 熱警告 3 分 + 低電池 3 分 + バックプレッシャーで、YAMNet が 456 ステップで 2,000–2,500 ms に減速、
    ASR が 40 ステップで priority のみになる。
- **30 日 記憶・タイムライン・人格予算**:
  `virtual30d memories=150 hot=96 cold=54 works=3 prefs=1 timeline=32 questionAttempts=43200
  questionsAllowed=4320 praiseAllowed=8640 elapsedMs=846`
  - エピソード記憶 151 件（+好み 1 件）、ホット上限 96 でコールド 54 件。削除済み記憶は想起されず、
    関係プロファイルは作品 3 件・確定好み 1 件を保持。
  - タイムライン 30 日分（30 日次 + 訂正 + 撤回 = 32 件）を gzip JSONL で永続化・再読込。
    期限切れ・撤回・上書きを可視集合とプロンプトから除外し、訂正後字幕のみを含む。
  - 人格予算: 43,200 回の質問候補は 4,320 回だけ許可（600 秒間隔・窓制約どおり）、称賛は 8,640 回だけ許可
    （300 秒間隔どおり）。依存表現・定型接頭辞は常時抑止。
- **365 日 エピソード記憶**:
  `virtual365d records=105 hot=64 cold=41 tombstones=1 coldChunks=11 blobBytes=8554 rawBytes=8529
  storeBytes=22738 anchorFound=true anchorRestored=true elapsedMs=68`
  - 1 年後も最初の記憶（`あおいひかり 合言葉`）を想起可能、削除記憶は非想起、スナップショット復元後も
    件数・想起・削除状態を保持。ホット 64 件・コールド 41 件（11 gzip チャンク）。

### 2.2 Android 15 エミュレーター（`Phase10LongHorizonDeviceTest`, 実 SQLite、仮想時間）

`longhorizon device=Android SDK built for x86_64 sdk=35 runtime8hSlots=9600 normal=74 burst=704 static=8150
slow=672 budgetSteps=4800 maxStepUs=3003.1 runtime8hMs=582 days=365 records=105 hot=64 cold=41 tombstones=1
coldChunks=11 blobBytes=8554 rawBytes=8529 anchorFound=true anchorAfterReopen=true coldRehydrated=true
coldRecallMs=53 memory365Ms=1334 dbFilesBytes=184320 pssBeforeKb=35681 pssAfterKb=49609`

- ART 上で 8 時間仮想の 9,600 スロット + 4,800 予算ステップを 582 ms（最大 1 ステップ 3.0 ms）で完走。
- 1 年分のエピソード記憶を Android SQLite で処理（1,334 ms、DB 184 KB）。削除済み記憶は DB 再オープン後も
  想起されず、コールド記憶は 53 ms で再水和、アンカー記憶は再オープン後も想起可能。

---

## 3. Phase 9 の 31 分トライアル「発言 1 回」の原因調査

### 3.1 結論（先に）

Phase 9 の 31 分共同鑑賞トライアル（`CoViewingProductDeviceTest.thirtyMinuteCoViewingTrial`、run
50347904255 / 50355671134）で `spoken=1 / speechCandidates=1` だったのは、
**オフライン計数モデルが常に `Reply(null, false)`（生成テキストなし）を返すため v3 エンジンが端末内フォールバックで
判断しており、そのシーンサイクルでは 620 フレーム中 1 フレームだけが発話基準を満たした** ためである。
**`AudioEchoGuard` はこのハーネスの実行経路に含まれておらず、原因ではない。**

### 3.2 再現と内訳（`Phase10CoViewingDiagnosticsTest`、JVM 仮想時間・決定的）

Phase 9 のハーネスと同じ 620 フレーム（3 秒 × 31 分、同じシーン列・同じ `wall/1000` 時刻・同じ
`PerceptionPacket`・`NarrativeMemory`/`NarrativeLink`・`CoViewingDirector`・`perception_hygiene=true`）を
JVM 上で再生した結果:

```
coving_diag frames=620 engineSteps=620 modelRequests=50 speechCandidates=1 spoken=1 adjusted=0
audioEchoGuardUses=0 phaseCandidates={phase2=1}
actions={phase0:BODY_GESTURE=62, phase0:DEFER=23, phase0:SILENCE=75, phase1:BODY_GESTURE=56,
phase1:SILENCE=104, phase2:BODY_GESTURE=49, phase2:SILENCE=110, phase2:SPEAK=1, phase3:SILENCE=140}
reasons={phase0:PASS_BELOW_THINK_THRESHOLD=71, phase0:PASS_HUD_OSCILLATION=1, phase0:PASS_MEDIA_DIALOGUE=38,
phase0:PASS_NO_CANDIDATE=20, phase0:AUTONOMOUS_BOREDOM_SHIFT=30, phase1:PASS_BELOW_THINK_THRESHOLD=104,
phase1:AUTONOMOUS_BOREDOM_SHIFT=54, phase2:PASS_BELOW_THINK_THRESHOLD=110, phase2:CHAT_DELIVERED=1, ...}
speech f=132 読書/第4章 灯台の秘密 action=SPEAK reason=CHAT_DELIVERED salience=0.15 think=0.47
text=[さっき気になっていたのですが、先ほどの「GAME OVER 敗北」を思い出すと、ミナの見え方が少し変わりますわね。]
```

- Phase 9 の実測（620 フレーム、spoken=1）を完全に再現。
- 唯一の発話はフレーム 132（読書 / 第4章 灯台の秘密）で、理由は `CHAT_DELIVERED`。モデルがテキストを返さない
  ため、エンジンが過去の観戦文脈（GAME OVER 敗北）を参照する端末内フォールバック文を生成したもの。
- 残り 619 フレームは SILENCE / BODY_GESTURE / DEFER:
  - `PASS_BELOW_THINK_THRESHOLD` 425 回（思考閾値未満）、`PASS_MEDIA_DIALOGUE` 38 回、`PASS_NO_CANDIDATE` 23 回、
    `PASS_HUD_OSCILLATION` 1 回、思考は行われたが発話に至らなかった `AUTONOMOUS_BOREDOM_SHIFT` 132 回。
  - 発話基準・思考閾値・メディア会話中の抑制という **エンジン自身の設計どおりの静観** が大半。
- `audioEchoGuardUses=0`: このハーネスは `PlaybackService`・`MuseOverlay`・`AudioEchoGuard` を
  一切生成しない。`AudioEchoGuard` は `PlaybackService` が再生音キャプチャ時に生成し、
  `MuseOverlay` の音声出力・発話前チェック（`echoAllowsSpeechOutput`、E2E-005）と `PlaybackService` 内の
  `echoDecision` にのみ作用する。したがって 31 分トライアルの発話回数とは無関係。
- 参考: Phase 9 の実行ログでも `modelRequests=44–50 / actualApiCalls=0` で、オフライン計数モデルが呼ばれ
  テキストを返していない。実 LLM を使う実運用では、同じシーンでもモデルの思考・発話候補が生成され、
  `PersonalityLayer`/`CoViewingDirector` がそれを抑制・採用する。今回の Phase 10 実時間トライアル
  （§1）でも同じオフライン計数モデルを使ったため `spoken=0` になっている（フレーム 132 の条件が
  Phase 10 の会話ガード/`PersonalityLayer` で定型接頭辞 `さっき気になっていたのですが、` として抑止された
  可能性があり、`speechCandidates=0`）。**Phase 10 の実時間トライアルは静観と身体反応の連続安定性を見るもので
  あり、発話頻度の評価ではない。**

### 3.3 再発防止・確認

- `Phase10CoViewingDiagnosticsTest` が 620 フレームの内訳と `audioEchoGuardUses=0` を固定し、
  `spoken` が 1〜3 の範囲であること・AudioEchoGuard が経路にないことを回帰確認する。
- 実 LLM での発話頻度・間隔・過剰抑制の検証は未実施（実 API 0 回・$0）であり、`PERSONALITY_INTEGRATION_REPORT.md`
  §4 の未検証事項に含まれる。

---

## 4. 端末テスト（新規 AVD `MuseCI10`、Android 15、API 35）

### 4.1 全スイート（PCM フィクスチャなし、最終ビルド）

`am instrument -w -r -e rebindFixtureService true -e notClass dev.muse.plus.UpgradeFrom051Test ...`:

- **56 テスト: 49 成功 / 7 スキップ（引数・モデル依存）/ 失敗 0**（`Time: 233.167`、`OK (56 tests)`）。
  Phase 10 の追加テスト 2 クラス（`Phase10LongHorizonDeviceTest`, `Phase10EndToEndTrialDeviceTest`）を
  加える前のビルドでは 54 テスト 48 成功 / 6 スキップ（`Time: 277.063`）だった。
- スキップ 7 件: `AsrRealDecodeDeviceTest`（engawaPcm）・`CoViewingProductDeviceTest`（engawaCoViewing）・
  `ContinuousSoakTest`（engawaSoak）・`Phase10EndToEndTrialDeviceTest`（engawaTrial）・
  `PlaybackTest.japanesePcmWithoutMicrophone`（PCM フォルダ前提）・`SileroVadDeviceTest`（engawaVad）・
  `WalkTest.tenMinutes`（experience）。
- 含まれる主要テスト: `ScreenObservationTest` 一式（`permittedReaderScreenReachesMockObservation`,
  `periodicViewingReadsBothQuietCaptionsWithoutAnExtraAiEvaluation`（ALPHA→BETA、OCR 再利用の修正確認）,
  `oneTapSeesReaderAndConversationOperatesIt`（UI 操作・確認ダイアログ・ページ送り実証）,
  `autonomousEngineReactsOnTheDeviceWithoutAModel`）、`AdaptiveTurboDeviceTest`、
  `Phase10AutonomousDeviceTest`、`Phase10MemoryDeviceTest`（4）、`Phase10PersonalityDeviceTest`、
  `Phase10LongHorizonDeviceTest`、`Phase9DeviceTest`、`AutonomyDeviceParityTest`、`ConsentDeviceTest`、
  `ApiUsageStoreTest`、`NarrativeTest` 等。
- CI run `50446253905`（commit `828cc70`）でも同じ **49 成功 / 7 スキップ / 失敗 0**（56 テスト）を確認。
- 個別実行: `Phase10LongHorizonDeviceTest` + `Phase10MemoryDeviceTest` + `Phase10PersonalityDeviceTest` は
  **OK (5 tests)**（3.819 秒）。

### 4.2 PCM・Silero VAD・SenseVoice・YAMNet モデルテスト（固定 SHA-256 フィクスチャ）

- `PlaybackTest`: **OK (2 tests)**（14.528 s）。`jniLoads` と `japanesePcmWithoutMicrophone`
  （ja.wav 115,200 サンプル→YAMNet 音声スコア 0.988、SenseVoice で「弁当」「パン」を含む発話を認識）。
  TFLite XNNPACK の WHPX エミュレーター SIGSEGV は `YamNet.interpreterOptions()` により回避。
- `SileroVadDeviceTest`: **成功**。`silero_vad device=Android SDK built for x86_64 sdk=35 modelBytes=643854
  modelSha=9e2449e10874 blocks=29 meanMs=3.88 p95Ms=4.71 maxMs=6.47 speechBlocks=23 speechMsPeak=1.000
  silentPeak=0.0283 onset=true`。
- `AsrRealDecodeDeviceTest`: **成功**。`asr_real evidence=real_decode offered=8 delivered=8 dropped=0
  maxDepth=1 lastDepth=0 decodeCount=8 decodeMeanMs=173.13 decodeMaxMs=246.00 latencyMeanMs=175.75
  latencyMaxMs=248.00 simulatedDecodeMs=0`、`asr_real_meta realModel=true modelBytes=239233841 utterances=8
  elapsedMs=4042 delivered=8 spansOk=8 textReturned=8 pending=0`。
- これらはエミュレーターの数値（SenseVoice デコード平均 173 ms 等）であり、実機の速度ではない。

### 4.3 主要な実機相当 E2E（エミュレーター実測）

- `AdaptiveTurboDeviceTest.actualObservationIntervalsAndAudioBurst`（旧 AVD 1080×2400 での実測、修正後）:
  `staticSamples=5 staticIntervalsMs=[20170, 3151, 3155, 10194] minMs=3151 maxMs=20170 modeBefore=静止/10000
  countsBefore=4/0/1/0 postTriggerIntervalsMs=[4289, 1336, 1360, 1375, 1337] postMinMs=1336
  modeAfter=静止/20000 countsAfter=4/5/1/0`。新 AVD の全スイートでも成功（CI では 36.794 s）。
- `Phase10AutonomousDeviceTest`（v3 自律経路・`mode=offline`）: 音声キューで `audioPacing` が発火し、
  バースト後は基本/静止間隔へ復帰（初回実測: `modeBefore=通常観察/3000 modeAfter=通常観察/3000
  cueToFirstMs=2767 postBurstIntervalsMs=[16520] postMax=16520 memoryReady=true timeline=timeline events=6`）。
  `8363880` の F1 追加修正後は CI/ローカルで `modeAfter=静止/20000` を確認。共有記憶 ready・
  共通イベント 6 件・デバッグレポートの「共通イベント」「判断v4」行も確認。

---

## 5. 独立品質評価ラボ再実行（Phase 10）

`Engawa-quality-lab` の `BENCHMARK_RUNNER` をリポジトリ外へ汚染しないようコピーして実行
（`--new-ref feature/phase10-integrated-companion --phase10-ref feature/phase10-integrated-companion`、
評価コミット `828cc70`、所要 298 秒、ラボ自己テスト 11/11 成功）。

### 5.1 能力別スコア（0–100、証拠区分付き）

| 能力 | main (旧) | Phase 8 (mid) | **Phase 10 (new/phase10)** |
|---|---:|---:|---:|
| 視覚認識 | N/A | 91.0 | **98.9** |
| 音声認識 | N/A | 100.0 | **100.0** |
| 時間同期 | 100.0 | 100.0 | **100.0** |
| 自発発話 | N/A | 100.0 | **100.0** |
| 長期記憶 | N/A | 99.8 | **100.0** |
| 人格 | N/A | 86.7 | **100.0** |
| 感情 | 100.0 | 100.0 | **100.0** |
| 非言語反応 | N/A | 100.0 | **99.7** |
| API 使用 | N/A | 100.0 | **100.0** |
| プライバシー | 95.9 | 92.9 | **99.3** |
| アプリの安定性 | 100.0 | 100.0 | **100.0** |
| 会話（代理） | 83.0 | 83.0 | **83.0** |

- 561 シナリオすべて完了（`scenarios_completed=561`）、例外 0。発話期待 540/540 成功、
  保留期待 164/164 遵守、応答率 1.0、誤沈黙率 0、誤発話率 0（証拠区分 `measured_jvm`）。
- 長期シミュレーション（仮想時間、`measured_jvm_virtual_time`、Phase 10 = `new`）:
  365 日で `frames_processed=328500`, `memory_unique_added=4470`, `archive_active=500`（上限で頭打ち）,
  `archive_compressed_bytes=133808`, `archive_index_bytes_est=1336712`, `archive_ram_bytes_est=2271234`,
  `recall_queries=2190`, `recall_hit_rate=1.0`, `recall_mean_us=1160.35`, `recall_p95_us=2656.3`,
  `cross_work_labeled_line_rate=0.0025`。30 日: 715 記憶・active 500・recall 180 回すべてヒット。
- プローブ失敗: Phase 10（`new`）は 46 プローブ中 7 ケースが不一致（Phase 8 の 34 プローブでは 24 ケース失敗）。
  失敗 24 → 7 に減少し、品質ラボが指摘した F-003〜F-008/F-015/F-016/F-017 のプローブは Phase 10 では
  すべて通過した（`FAILURE_CASES.json` の証拠は mid 時点のもの）。
  残る 7 ケースは以下の 2 種で、いずれも意図した仕様変更・ポリシー差によるもの:
  1. `rules.permitted_explicit`「banking package rejected even if allowed」1 件:
     ラボは金融系を明示許可しても拒否されることを期待するが、Phase 10 の F-007 は
     「常時拒否クラス（パスワード管理・2FA・SMS・IME・システム）」は明示許可でも拒否、
     「金融・決済・証券・暗号資産・メール・政府」はワイルドカード時は拒否・**ユーザーが明示的に許可した場合のみ許可**、
     という設計。安全側の常時拒否は維持しつつ、ユーザーの明示同意を尊重するポリシー差。
  2. `nonverbal.body_presence` 6 件: `c86d4e2` の E2E 修正で、旧 1 引数 `tick(Inputs)`（真偽値の outcome）は
     勝敗を区別できないため勝利アニメーションを推測しない仕様に変更し、実行時は
     `tick(Inputs, Result.WIN/LOSS)` を使う。ラボの `Phase9Ext` プローブは旧 1 引数 API を呼ぶため
     MAJOR が出ず OBSERVE になる。実行時経路の `BodyPresenceTest`（明示 WIN/LOSS）は成功。
- `FAILURE_CASES.json` の summary は `total=10, high=1, medium=3, low=4, info=2, reproduced=9` だが、
  上記のとおり high/medium/low の 9 件は mid（Phase 8）時点の再現証拠で、Phase 10 の新規回帰ではない。
  info の F-019 はラボの `detect_phase10()` がコピー環境でブランチを自動検出できなかったメタ情報
  （`--phase10-ref` 指定により `phase10` ロール自体は評価済み）。

### 5.2 会話品質・未検証項目

- 会話品質 83.0 は Phase 8/9 と同じ固定候補の代理評価（実 LLM なし、`proxy`）。実 DeepSeek API での
  会話品質は未検証（費用 $0 のため未実行）。
- ラボが列挙する未検証（`device_unverified`）: 実機発熱・温度制御、電池消費、描画負荷/FPS/PSS、
  実カメラ/動画の視覚認識精度、実機マイク/AEC 等。

---

## 6. CI 検証・アップグレード

- **run `50445664649`（commit `10dacab`、2026-12-19T04:52:36Z〜04:58:12Z）: 全 4 ジョブ成功**
  - `debug-apk`: JVM 467 テスト成功（91 ファイル）、`lintDebug` 成功、APK 生成成功。
  - `android-tests`: Android 15 エミュレーターで **48 成功・6 スキップ・失敗 0**（54 テスト。
    `Time: 277 s` 相当、`AdaptiveTurboDeviceTest` 36.794 s、`Phase10AutonomousDeviceTest` 22.603 s、
    `Phase9DeviceTest` 0.273 s、`ScreenObservationTest` 一式成功）。
  - `upgrade-from-051`: 0.5.1-preview からの同一鍵更新・データ移行・別鍵拒否・再インストール/JSON 取り込み成功。
  - `release-signed-apk`: 成功（secrets 未登録のため `signed=false`、リリース署名 APK 成果物なし）。
- これ以前の Phase 10 実行は、Phase 1 の `observe` ゲート、Phase 2〜5 の一時イベントによるシーンリセット、
  Phase 6 の OCR 再利用/バックプレッシャー誤判定、`Phase10AutonomousDeviceTest` の F1、`lintDebug` の
  `MissingPermission`/`ResourceType` エラーで失敗していたが、`c86d4e2`〜`10dacab` で修正し上記 run で緑化した。
- 追加テスト（`828cc70`: JVM 471 件・端末テスト 2 クラス追加）を含む最終コミットの CI 結果は
  `PHASE10_ANDROID_REPORT.md` §4 に記録する。

---

## 7. 未検証・残課題

- **実機（Motorola edge 40 / Android 14+）**: 未接続・未検証。実機の OCR/ASR/VAD/YAMNet 速度、実マイクと AEC、
  `AudioPlaybackCapture` のアプリ別可否、電池・発熱・60 fps、実時間 30/60 分、実 SQLite 長期性能は未測定。
- **実 DeepSeek API**: 0 回・$0。実 API での発話品質・過剰抑制・費用・キャッシュは未検証。
- **実 LLM での人格層・長編動画イベント・JudgementV4**: オフライン計数モデル/モック/合成入力のみ。
- **エミュレーター数値の限界**: SwiftShader/WHPX の性能・タイミングは実機と大きく異なる。
- **アップグレード**: CI の `upgrade-from-051` で確認（ローカルでは 0.5.1-preview APK が必要なため未実行）。
