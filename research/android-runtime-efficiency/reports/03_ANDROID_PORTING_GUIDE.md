# 03 Android Porting Guide — Runtime Efficiency Patches (unapplied)

> この文書は移植手順書です。**本ブランチは Android 本体（`engawa/` アプリコード）へパッチを適用していません。**
> `patches/` のパッチは `feature/phase9-cognition` @ `19bef46` に対する未適用の差分で、順番に `git apply` する前提です。

## 0. 前提と禁止事項

- 統合作業は別ブランチ（例: `feature/runtime-efficiency-integration`）を `feature/phase9-cognition` から切り、そこで行う。本ブランチ・他担当ブランチ・`main` へ直接マージしない。
- 新しい依存ライブラリ・権限・有料 API・端末内 LLM・VOICEVOX・PC Companion Bridge は追加しない。パッチは既存の Android API と既存依存のみを使う。
- パッチ適用後のコミットは既存 CI（`.github/workflows/engawa-android.yml` 等）で JVM/Android 15 lint/APK を再検証する。本ブランチでは Gradle/エミュレーターを多重起動しなかったため、**Gradle ビルド・lint・APK・実機試験は未実施**。
- 実機 Motorola edge 40 での確認は `04_DEVICE_TEST_CHECKLIST.md` と `tools/adb_measure.*` を使う。

## 1. 検証済みの範囲（本ブランチ）

| 検査 | 方法 | 結果 |
|---|---|---|
| パッチ適用 | 一時 detached worktree（`19bef46`）へ 01→05 を `git apply --check` / `git apply` | すべて exit 0（`results/patches_apply_check.txt`） |
| 構文・型チェック | `javac --release 17`（android-35 `android.jar` + Gradle キャッシュの AAR/JAR 展開 + 生成した `R`/`BuildConfig` スタブ） | アプリ本体 140 ソース exit 0、テスト 85 ソース exit 0 |
| 既存純 JVM テスト | JUnitCore で `AdaptiveTurboIntervalTest`(8), `SileroVadGateTest`, `AudioFanoutTest`, `ScreenChangeAnalyzerTest` | **26 tests OK** |
| 未実施 | Gradle `:app:testDebugUnitTest` 全件、`lintDebug`、APK、Android 15 instrumentation、実機 | 未実施。統合ブランチの CI で必須 |

注意: `javac` チェックはリソース・Manifest マージ・AGP/Kotlin・lint を検証しない。生成スタブ `R` は参照 ID を 0 にしただけ。

## 2. パッチ一覧（適用順）

```bash
# 統合ブランチ（feature/phase9-cognition 19bef46 起点）で:
PATCH_DIR=<this research dir>/patches
for p in "$PATCH_DIR"/0*.patch; do
  git apply --check "$p" && git apply "$p"
done
```

| # | ファイル | 変更ファイル | 概要 | 主なリスク |
|---|---|---|---|---|
| 01 | `01_a11y_coalescing_and_turbo_purity.patch` | `ScreenAccess.java`, `AdaptiveTurbo.java`, `MuseOverlay.java` | アクセシビリティイベントを 250 ms ウィンドウに合流（`ScreenAccess.foregroundNotify`）。`schedule()` を lead-edge 化し予定観察を遅らせない。`AdaptiveTurbo.preview()` 追加（状態非変更）、`observeScreen()` は preview→キャプチャ時のみ `turboDelay()` で commit。`turboDelayPreview()` を reschedule/replay で使用。v3 自律 `evaluate()` の早期 return で `salientAudio=false` をリセット | 観察回数が増える（意図した基本 cadence 復帰）。`preview` と `next` の状態等式は `AdaptiveTurboIntervalTest` にケース追加して確認。250 ms 合流で極短イベントの反応が最大 250 ms 遅れる可能性（ただし従来 debounce 1.5 s より早い） |
| 02 | `02_render_cadence_dirty_and_notifications.patch` | `WebpMascot.java`, `MuseOverlay.java` | `WebpMascot.update()` の dirty 判定（contentKey と fullKey=blink 含む）。`draw()` 間隔: アクション 38 ms（不変）、待機 84 ms、10 秒以上内容変化なしで 160 ms。`expressionUpdate` の待機を blink 期限同期（idle 300 ms）に。`state()` の通知重複排除＋過渡状態 1 秒スロットル | パック/拡張アニメーションで update 入力が変わらないが再描画を要するケースがないか目視確認。`breathe()` 等の別アニメーションは不変。通知の過渡状態は最大 1 秒遅れて追従 |
| 03 | `03_runtime_budget_thermal_and_ocr_reuse.patch` | 新規 `RuntimeBudget.java`, `WebpMascot.java`, `MuseOverlay.java`, `ScreenAccess.java`, `PlaybackService.java`, `YamNet.java` | `RuntimeBudget`（FULL/LIGHT/MODERATE/SEVERE、即時昇格、60 秒復帰ヒステリシス、画面 on は即時復帰）。描画 caps（`setRenderCaps`）。YAMNet 間隔 1000/1500→LIGHT 2000→MODERATE 2500→SEVERE 停止。ASR all→priority（MODERATE）→off（SEVERE）。`ScreenAccess` OCR 再利用（dHash 8bit + `ScreenChangeAnalyzer`、最大4連続/60秒、アプリ切替・言語変更・失敗で無効化、prefs `ocrStaticReuse` 既定 true） | ① OCR 取りこぼし（dHash/grid で捉えない視覚変化）→ `ocrStaticReuse=false` で無効化可能。② ASR ドロップ（品質トレードオフ）。③ `RuntimeBudget` は `MuseOverlay.runtimeTier()` を main スレッド前提で呼ぶ（現行呼び出し元は main のみ）。④ SEVERE 時は YAMNet/ASR 停止、VAD は継続 |
| 04 | `04_screen_buffer_reuse.patch` | `ScreenAccess.java` | `hardware.copy(ARGB_8888)` を廃止し、`Bitmap.wrapHardwareBuffer` → `Canvas.drawBitmap(hardware, srcRect, dstRect, FILTER_BITMAP_FLAG)` で 1280 級ソフトウェア Bitmap に直接描画。`visualStats`/`screenGrid`/`differenceHash` は再利用する 64×36 / 32×18 / 9×8 Bitmap と再利用 int 配列へ描画（`downscale`）。`onDestroy` で小型 Bitmap を recycle | ⚠ **dHash の値が `createScaledBitmap(..., true)` と完全一致する保証なし**。`ScreenChangeAnalyzerTest` / 実機フレームでしきい値一致を確認すること。HardwareBuffer を Canvas 描画できない端末・構成では失敗時 scaled=null で「保護された画面…」縮退になる → 機種差分確認必須。scaled の 1 枚（1280級、約2.95 MB）は従来どおりキャプチャごとに確保（OCR が非同期参照するため） |
| 05 | `05_audio_lifecycle_and_polling.patch` | 新規 `AudioBlockPool.java`, `VadSilenceGate.java`, `PlaybackService.java`, `YamNet.java`, `PlaybackWords.java`, `SileroVadGate.java`, `ScreenAccess.java`, `MuseOverlay.java` | 4000-sample ブロックを 24 枚プール（192 KB、オーバーフロー時のみ確保）。YAMNet 2 重スナップショット + scores 再利用。PlaybackWords float スクラッチ再利用（decode 後ゼロ埋め）。無音 2 ブロック連続（-54 dBFS 未満）で Silero window をスキップ（`State.quiet()`、大きい音で即再開）。VAD/YAMNet/SenseVoice を pause で閉じず 300 秒 TTL で unload。poll 750 ms→3000 ms + `PlaybackService.kick()`（`MuseOverlay` の画面 on/off、アプリ切替、`userSpeaking`）。`playbackSafe()` 1 秒キャッシュ。`recover` 10 s→20 s、`ACTION_SCREEN_ON` で即時 `schedule(foreground)` | ① エンジン保持で画面消灯中の PSS が増える（TTL 300 s は調整可）。② `drainYam` は queue から poll した全ブロックを `finally` で pool に返す。session 終了で queue に残ったブロックは GC 任せ（pool も session と共に破棄）。③ `VadSilenceGate` は `filled` 部分窓をリセットしないため、無音スキップ後の最初の 1 窓に最大 31 ms の古いサンプルが混ざる可能性→実機で VAD 検出率を確認。④ `PlaybackWords.decode` 例外時の `floatScratch` ゼロ埋めは finally で実施済み。⑤ `kick()` は main スレッドへ post（呼び出し元も main） |

## 3. 統合時の必須確認

1. **設定 UI / マイグレーション:** `ocrStaticReuse` は `prefs.getBoolean("ocrStaticReuse", true)`。`SettingsMigration` は新規にプライバシー系フラグを有効化しない方針（`SettingsMigration.java:10`）だが、本フラグは端末内 OCR 再利用のみで外部送信を増やさない。UI トグル（音の種類タブまたは画面観察設定）を追加するか、既定を false にして段階導入するかをプロジェクトオーナーが決めること。`ocrStaticReuse=false` でいつでも旧挙動に戻る。
2. **既存テストの追加（統合ブランチ）:**
   - `AdaptiveTurboIntervalTest`: `preview()` が連続呼び出しで `next()` と同一入力を返し、状態を変えないこと。preview 後 next の commit と、preview のみ連続→commit 1 回の差。
   - `RuntimeBudgetTest`（新規、純 Java）: `simulator/test_simulator.py` の `TestPolicyUnits` と同じ境界（LIGHT/MODERATE/SEVERE、CRITICAL、画面 off→on 即時復帰、60 秒復帰、conserved battery の render caps）。
   - `OcrReuseGate` / `VadSilenceGate` / `AudioBlockPool` の境界テスト（`ScreenAccess` から分離できる部分）。
   - 既存 `AutonomyParityTest`（1,676 tick）、`CoViewingDirectorTest`、`AdaptiveTurboDeviceTest`、`ScreenObservationTest`、`SileroVadGateTest` 等の回帰。特に `ScreenObservationTest` は実機/エミュレーターで `ScreenAccess` の変化検出を検証しているため、**パッチ 04 の dHash 差**を最初に確認。
   - Android instrumentation: 画面オン/オフ、アプリ切替、回転、権限取消、プロセス死→再起動のシナリオ（`04_DEVICE_TEST_CHECKLIST.md` の手順）。
3. **Gradle 側の検証:** `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest` を統合ブランチの CI で実行。本ブランチでは未実行（他担当の Gradle/エミュレーターとの競合回避）。
4. **性能検証（実機 Motorola edge 40 Android 14+）:** `tools/adb_measure.sh` / `.ps1` で同一シナリオ・同一アプリ・同一画面輝度の A/B を取り、PSS/Java/native/Graphics、CPU、`dumpsys thermalservice`、電池残量（`charge counter` がある場合は µAh 差分も）、`gfxinfo` のフレーム統計を記録。30/60/120 分と 8 時間、熱・電池低下・画面消灯・アプリ切替を含める。**エミュレーター値は実機値として報告しない。**
5. **ロールバック:** パッチは 01..05 の独立ファイル差分。統合ブランチで問題が出たパッチから `git revert` 可能（ただし 03 は 02 の `setRenderCaps` を置換するため 02 依存、04 は 03 の ScreenAccess 変更の上、05 は 03/01 の MuseOverlay 変更の上に載る）。順に戻す場合は 05→04→03→02→01。

## 4. パッチ 04 の dHash 互換チェック手順（実装者向け）

- 変更前後で同一の実機画面キャプチャ（固定画像でも可）から `differenceHash` を計算し、ビット差を比較する。完全一致しない場合は、`ScreenChangeAnalyzer` のしきい値（`Cognition.HARD_CUT=20, SOFT_CUT=8`）に対する分布を確認し、`downscale` の paint 設定（filter）や解像度を調整する。一致が確認できるまでパッチ 04 は採用しない。
- `hardware Bitmap` を Canvas に描画できない端末では `drawn=null` となり画面取得失敗として安全に縮退する。`dumpsys` のログ（`画面を取得できない`）で検出できる。

## 5. 参考: 実測ではないが統合時に使う既存 Phase 9 実測値

- 31 分共同鑑賞（Phase 9 再実行 run 50355671134、Android 15 エミュレーター、オフライン計数モデル）: 620 フレーム、API 0 回、engine mean 0.712 ms / max 5.572 ms、warm→final PSS 35,264→36,989 KB（+1,725 KB、+4.9%）、Java +504 KB、native +116 KB、engineBytes 43,729。**MuseOverlay/AdaptiveTurbo/PlaybackService はこの試験に含まれない。**
- 61 分 soak（Phase 7、Android 15 エミュレーター）: VAD 平均 1.03–1.09 ms/250 ms ブロック、PSS 61–64 MB 付近で鋸歯。実機ではない。
- すべての数値は `engawa/PHASE9_ANDROID_REPORT.md`、`engawa/DEVICE_TEST_REPORT.md`、`engawa/PHASE7_VERIFICATION_REPORT.md` の記載に基づく参照。
