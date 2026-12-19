# Phase 10 実行時最適化レポート（Runtime Efficiency 研究の Android 統合）

対象研究: `Engawa-android-runtime-efficiency`（参照 SHA `73e3a1ca48a4cba62badb8ded468817397065175`、
パッチ 01–05 とレポート `01_STATIC_ANALYSIS.md` / `03_ANDROID_PORTING_GUIDE.md`）。研究ブランチの一括マージは
行わず、パッチを手動で統合し、各機能を個別フラグで無効化可能にした。統合 commit: `aab8a46`、
修正 `6091577` / `e0fd6e0` / `8363880` / `10dacab`。

> **重要な注記:** 研究が報告した「43% 削減」は、描画ティック・不要な再スケジュール・重複通知・
> オーディオ再確保などの **処理負荷・フレーム描画の削減率** であり、**電池消費が 43% 減るという主張ではない**。
> 電池持続時間・発熱・実機フレーム時間は実機未検証であり、本 Phase では電池削減率として報告しない。

## 1. 機能フラグと既定値（`RuntimeFlags`）

| フラグ（SharedPreferences キー） | 既定 | 対象 | 内容 |
|---|---|---|---|
| `optA11yCoalescing` | ON | `ScreenAccess` | アクセシビリティイベントを 250 ms 窓で合流。窓内の異なるパッケージを順序どおり最大 16 件転送（最後の 1 件だけにしない）。 |
| `optLeadEdgeDebounce` | ON | `MuseOverlay.schedule` | 先端デバウンス。新しいイベントは保留中の観察を「前倒し」のみでき、初回の落ち着き待ちを延ばさない。 |
| `optTurboPreview` | ON | `MuseOverlay` / `AdaptiveTurbo` | 再スケジュール専用の呼び出しでは `AdaptiveTurbo.preview()`（状態不変）を使い、実キャプチャ時のみ `next()` で確定。 |
| `optRenderCadence` | ON | `WebpMascot` / `MuseOverlay` | 描画ティックを blink/発話/アニメーション/通常で可変化（通常 160→300 ms）、dirty 判定、`RuntimeBudget` の描画上限（FPS 相当）適用、通知の重複排除（緊急状態は即時、通常は最大 1 秒に 1 回）。 |
| `optNotificationDedupe` | ON | `MuseOverlay.state()` | 同一状態・短時間の通知更新を抑止。 |
| `optThermalBudget` | ON | `MuseOverlay` / `RuntimeBudget` | 熱・省電力・電池・バックプレッシャーによる段階予算（後述）。OFF 時は従来動作。 |
| `optOcrReuse` + `ocrStaticReuse` | ON | `ScreenAccess` | 視覚的に同一のフレームで OCR 結果を再利用（連続 4 回・最大 60 秒）。判定は後述の面積平均シグネチャ。 |
| `optScreenBufferReuse` | **OFF** | `ScreenAccess` | HW バッファから直接スケール描画し、統計/グリッド/ハッシュ用ビットマップと画素配列を再利用。dHash 校正が未完了のため既定 OFF。 |
| `optAudioBlockPool` | ON | `PlaybackService` / `AudioBlockPool` | 250 ms PCM ブロック（4,000 サンプル）の配列を再利用（容量 24、溢れはカウント）。 |
| `optVadSilenceGate` | ON | `PlaybackService` / `VadSilenceGate` | デジタル無音が 2 ブロック続いたときだけ Silero VAD 推論をスキップし、少しでも信号があれば即時復帰。 |
| `optAudioRetention` | ON | `PlaybackService` | 一時停止後も Silero VAD / YAMNet / SenseVoice を 300 秒まで保持し、300 秒無操作でアンロード。OFF なら即アンロード。 |
| `optPollKick` | ON | `PlaybackService` / `MuseOverlay.recover` | ポーリングを 750 ms → 3,000 ms に延長し、アプリ切替・画面 ON/OFF・ユーザー発話で `PlaybackService.kick()` を呼んで即時再評価。`recover` も 10 秒 → 20 秒。 |
| `optPlaybackSafeCache` | ON | `ScreenAccess.playbackSafe` | 1 秒間の playbackSafe キャッシュ（権限・アプリ切替で無効化）。 |
| `optScreenOnImmediate` | ON | `MuseOverlay` 画面 ON 受信 | 画面 ON 時に許可された前景アプリがいれば観察を即時スケジュール。 |

## 2. `RuntimeBudget`（熱・電力・電池・バックプレッシャー予算）

`RuntimeBudget.step(nowMs, Inputs(thermalStatus, powerSave, batteryPct, interactive, speaking, backpressure))`:

| ティア | 条件（エスカレーションは即時） | YAMNet 間隔 | ASR | OCR 静的再利用 | 観察 | 描画上限 (active, idle, idleStatic ms) |
|---|---|---|---|---|---|---|
| FULL | 通常 | 1000 ms（発話中 1500 ms） | all | 可 | 継続 | 38 / 84 / 160 |
| LIGHT | 省電力 / 電池 ≤ 20% / 熱 LIGHT | 2000 ms | all | 可 | 継続 | 66 / 132 / 250（省電力・低電池時は 400/400/400） |
| MODERATE | 熱 ≥ MODERATE、または LIGHT+省電力、またはバックプレッシャー | 2500 ms | priority のみ | 可 | 継続 | 100 / 200 / 333 |
| SEVERE | 画面 OFF、または熱 ≥ SEVERE | 0（停止） | off | 不可 | 一時停止 | 132 / 333 / 500 |

- 熱・電力による緩和（降格）は **60 秒の回復ホールド** 後にのみ実施。画面 OFF は即時 SEVERE、画面 ON は
  ホールドなしで生ティアへ復帰。`MuseOverlay.runtimeTier()` は 5 秒キャッシュ。
- 実機の熱ステータス・省電力モード・電池残量をそのまま入力する（テストではモック入力）。
- 注意: エミュレーターでは熱・電池が通常状態のため MODERATE/SEVERE への実遷移は発火しない。段階遷移は
  JVM 単体テスト（`RuntimeOptimizationTest`）と仮想 8 時間試験で検証した。

## 3. 個別最適化の内容と修正点

### 3.1 観察スケジューリング（`AdaptiveTurbo` / `MuseOverlay`）

- `preview()`（状態不変）と `next()`（確定）を分離。再スケジュール覚醒で burst/不変連続数/決定カウンタを
  進めない。`nextTurboDelayAfterCapture()` で直前に開始したモデル呼び出し・観察を「持続的バックプレッシャー」と
  誤認しないようにし（E2E/CI で 20 秒スローに誤遷移していた問題、`c86d4e2`）、評価を伴わない定期キャプチャ後も
  `AudioPacing` を消費して `adaptiveMode` を更新（`8363880`）。
- 画面の変化による観察促進は `ScreenChangeAnalyzer` の visual/important トリガーと `Cognition.lastCut()` のみ。
  グリッド未取得の初回から STATIC バックオフしない（Phase 9 修正を維持）。
- YAMNet の推論間隔は `RuntimeBudget` の `yamnetIntervalMs()` を `YamNet.push(..., minIntervalMs, ...)` に渡す。
  0 以下なら推論を一時停止。

### 3.2 画面取得・OCR（`ScreenAccess`）

- OCR 再利用: 連続スキップ最大 4 回、60 秒で期限切れ。再利用の可否は
  1) 64-bit dHash が一致、2) フル解像度の全画素を面積平均した 32×18 輝度シグネチャ（`ocrSignature`）で
  最大セル差 ≤ 2/255 かつ平均差 ≤ 0.1/255、3) `RuntimeBudget` が OCR 再利用を許可、4) `optOcrReuse` と
  `ocrStaticReuse` が ON、のすべてを満たすときのみ。
  **研究パッチからの修正:** 粗い 32×18 バイリニア格子と dHash は細い文字変化（`CAPTION ALPHA`→`CAPTION BETA`）を
  検出できず（差分 0）、古い字幕を返し続けた。面積平均シグネチャでは最大 26/255 の差となり検出可能。
- キャッシュ無効化: 前景アプリ切替・`privacyGeneration` 変化（権限/同意変更）・設定更新・
  OCR 言語切替・機密検出・`invalidateOcrCache()` 呼び出しで本文とシグネチャを破棄。
- バッファ再利用（`optScreenBufferReuse`、既定 OFF）: HW バッファから 1 枚のスケール済み ARGB_8888 へ直接描画し、
  統計（≤64×36）・グリッド（32×18）・dHash（9×8）用の小さな Bitmap と int[] を再利用。dHash の画素値が
  既存経路と完全一致するかの校正が未完了のため既定では使わない。
- アクセシビリティ合流は「窓内の異なるパッケージを順序どおり転送」へ修正。`MuseOverlay.schedule` の未許可
  パッケージ分岐は `stillOn(packageHint)` を確認してからリセットする（一時的なシステムバー/IME イベントで
  観察中の許可アプリのシーンを消去しない）。
- 画面取得の一時失敗は 1.5 s / 4 s / 8 s の有界再試行（`10dacab`）。

### 3.3 描画・通知（`WebpMascot` / `MuseOverlay`）

- `WebpMascot`: 変更があったときだけ再描画（dirty）、描画間隔を `setCadenceEnabled(true)` と
  `setRenderCaps(activeMs, idleMs, idleStaticMs)` で制御。アニメーション・瞬き・発話中は従来の滑らかさを維持。
- `expressionUpdate` のループ間隔を状態に応じて可変化（通常 300 ms、瞬き予定に合わせる、アニメーション/発話中は短く）。
- `state()` の通知は同じ状態の連続更新を抑止し、通常は最短 1 秒間隔。観察中・発言中は即時。
- アダプティブなモード・予算は `debugReport` と `PerceptionFeed` に数値として反映。

### 3.4 音声パイプライン（`PlaybackService` / `YamNet` / `PlaybackWords`）

- `AudioBlockPool` で PCM ブロック配列を再利用。`YamNet` は送信ごとに `window.clone()` していたのを、
  事前確保した 2 本のスナップショットバッファ（推論は同時 1 本）と再利用スコア配列に変更。
- `PlaybackWords` はデコード用 float 配列をワーカー上で再利用（使用後ゼロ埋め）。
- `VadSilenceGate`: ピーク振幅が閾値未満のデジタル無音ブロックが 2 回続いた場合のみ Silero VAD をスキップし、
  `SileroVadGate.State.quiet()`（利用可能・非発話）を返す。信号が入れば即時復帰。
- エンジン保持: 一時停止で即クローズせず、300 秒無操作でアンロード。Silero VAD ゲートは再利用。
- ポーリング: 3 秒間隔＋イベント駆動 `kick()`（アプリ切替・画面 ON/OFF・ユーザー発話）。画面 ON 即時再開。
- YAMNet/TFLite のエミュレーター修正: TFLite 2.16.1 の XNNPACK が x86_64 エミュレーター（WHPX）で
  SIGSEGV するため、`YamNet.interpreterOptions()` はエミュレーター判定時のみ `setUseXNNPACK(false)` を使う
  （実機は既定の XNNPACK を維持）。`PlaybackTest` も同じオプションを使用。

## 4. 検証結果

### 4.1 JVM テスト

- `RuntimeOptimizationTest` 4 件:
  - `runtimeBudgetTiersHysteresisAndRenderCaps`: FULL/LIGHT/MODERATE/SEVERE の境界（熱・省電力・電池・
    バックプレッシャー・発話中）、60 秒回復ホールド、画面 OFF→SEVERE/ON→即時復帰、各ティアの
    YAMNet 間隔・ASR モード・描画上限。
  - `audioBlockPoolReusesAndBoundsOverflow`: 容量・再利用・溢れカウント・不正長の拒否。
  - `vadSilenceGateSkipsOnlyAfterTwoQuietBlocksAndWakesImmediately`: 2 ブロック無音後のみスキップ、信号で即時復帰。
  - `adaptiveTurboPreviewDoesNotMutateStateAndMatchesNextDecision`: preview の純粋性と確定結果一致。
- `Phase10LongHorizonTest.virtual8HoursRuntimePacingAndBudgetStayBounded`（仮想 8 時間 = 9,600 スロット）:
  `normal=73 burst=688 static=8107 slow=732 maxIntervalMs=20000 minBurstMs=1200 pausedBudgetSteps=0
  yamnetOffSteps=0 yamnetSlowedSteps=456 asrPrioritySteps=40 elapsedMs=28`。全 4 種類の間隔が出て、
  バーストは 1,200 ms、区間は 1,100–20,000 ms に収まり、対話的かつ SEVERE 未満では観察を停止しない。
- `Phase10RegressionTest.v3AutonomousObservationConsumesSalientAudioAndReturnsFromBurstToBase`（F1）。

### 4.2 Android 15 エミュレーター（実測）

- `AdaptiveTurboDeviceTest.actualObservationIntervalsAndAudioBurst`（新規 AVD `MuseCI10`、PCM なし）:
  `staticSamples=5 staticIntervalsMs=[20170, 3151, 3155, 10194] minMs=3151 maxMs=20170 modeBefore=静止/10000
  countsBefore=4/0/1/0 postTriggerIntervalsMs=[4289, 1336, 1360, 1375, 1337] postMinMs=1336 modeAfter=静止/20000
  countsAfter=4/5/1/0` → バースト（約 1.2–1.4 秒）から静止バックオフ（10–20 秒）へ復帰。
- `Phase10AutonomousDeviceTest`（実 MuseOverlay v3 自律経路）: 音声キュー後 `cueToFirstMs=2767`、
  `postBurstIntervalsMs=[16520]`、`modeAfter=通常観察/3000`（CI 修正後は `modeAfter=静止/20000` で復帰）、
  共有記憶 ready・共通イベント 6 件を受信。
- `Phase10EndToEndTrialDeviceTest`（実時間 15/31/61 分）: 各分の `adaptiveBurst/Normal/Static/Slow` と
  PSS/Java/native ヒープを記録（`END_TO_END_TEST_REPORT.md`）。2 分スモークでは
  `adaptiveBurst=6 adaptiveNormal=6 adaptiveStatic=28 adaptiveSlow=0`。
- `PlaybackTest`（PCM フィクスチャ、エミュレーター修正後）: `jniLoads` と `japanesePcmWithoutMicrophone` 成功
  （YAMNet 音声スコア 0.988、実 PCM の SenseVoice デコードテキストに「弁当」「パン」を含む）。
- `SileroVadDeviceTest`: `blocks=29 meanMs=3.88 p95Ms=4.71 maxMs=6.47 speechPeak=1.000 silentPeak=0.0283 onset=true`。
- `AsrRealDecodeDeviceTest`: `offered=8 delivered=8 dropped=0 maxDepth=1 decodeMeanMs=173.13 decodeMaxMs=246.00
  latencyMeanMs=175.75 latencyMaxMs=248.00 spansOk=8 textReturned=8`（エミュレーター値）。

### 4.3 検証できていないこと

- **実機での電池・発熱・フレーム時間・OCR 再利用ヒット率・YAMNet 推論時間（XNNPACK 有効時）は未測定。**
  エミュレーター（SwiftShader、WHPX）の数値は実機性能ではない。
- **43% 削減は電池削減ではない。** 描画/スケジュール処理の削減率としてのみ扱い、電池持続時間の改善は
  主張しない（実機計測が必要）。
- `optScreenBufferReuse` は実装済みだが既定 OFF。dHash の画素一致校正と実機検証が完了するまで採用しない。
- 熱・電力による予算遷移の実機での体感（MODERATE/SEVERE での観察休止・ASR 制限）は未検証。
