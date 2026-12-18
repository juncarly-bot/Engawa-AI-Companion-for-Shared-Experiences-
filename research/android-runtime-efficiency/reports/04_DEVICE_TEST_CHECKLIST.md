# 04 Motorola edge 40 (Android 14+) 実機試験チェックリスト

- **対象:** Motorola edge 40、Android 14 以上（主要検証は Android 15 系）。
- **現状:** 本ブランチ作業時点で**実機は未接続**。このチェックリストの項目はすべて**未実施・未測定**であり、結果を得るまで電池・温度・CPU・PSS・fps を実測として報告しない。
- **準備:** USB デバッグ有効、`adb`（`%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`）、Engawa デバッグ APK（統合ブランチの CI artifact）、`tools/adb_measure.sh` または `tools/adb_measure.ps1`、`dumpsys` 読み取りのみ（スクリプトは端末状態を変更しない）。

> 注意: 同じ PC に接続された共有エミュレーターや他担当の実機がある場合、`ANDROID_SERIAL` / `-Serial` で必ず対象 Motorola を指定し、他端末へ誤って計測を向けないこと。

## 1. 事前記録（必須）

- [ ] `tools/adb_measure.ps1 -Adb ... -Serial <serial> -DurationSeconds 1 -IntervalSeconds 1 -Tag preflight` で `meta.txt` を生成し、`model=Motorola edge 40`、`sdk>=34` を確認。
- [ ] `ro.build.display.id`、`wm size`、`wm density`、画面輝度設定、（取得できれば）`dumpsys battery` の charge counter / cycle を記録。
- [ ] アプリ: 統合ブランチの署名済みまたはデバッグ APK の SHA-256、インストール日時、`dumpsys package dev.muse.plus | grep version`。
- [ ] 設定: 観察対象アプリ（許可リスト）、`audioContext`、`ocrStaticReuse`、`observeVision`/クラウド画像の ON/OFF、省電力モード、画面タイムアウトを明記。
- [ ] 端末状態: 充電状態（AC/USB/未充電）、電池残量、室温（可能なら別途温度計）、他アプリ常駐状況、モバイル/画面輝度/音量/イヤホン有無。

## 2. 計測クラスと合格/比較の見方

| 指標 | 取得元 | 判定の見方 |
|---|---|---|
| CPU（アプリ合計） | `dumpsys cpuinfo`（`tools/adb_measure.*` は生 dump 保存） | 同一画面・同一操作の baseline/候補を比較。絶対値ではなく差分。`%` は端末全体 |
| PSS / Java heap / Native heap / Graphics | `dumpsys meminfo dev.muse.plus`（`TOTAL PSS:`、`Java Heap:`、`Native Heap:`、`Graphics:`） | 起動後 warmup（2 分）と最終の差、最大値、単調増加の有無。LLM 不使用・エンジン保持の影響を見る |
| フレーム時間/描画 | `dumpsys gfxinfo dev.muse.plus`（`Janky frames`、percentile、`HISTOGRAM`） | 候補の描画間引きで Janky が増えていないこと。`gfxinfo reset` は使わない（読み取りのみ） |
| 温度 / thermal status | `dumpsys thermalservice`（`Thermal Status`、`temperature` 各センサ） | 時間推移を 30–60 秒ごとに記録。`thermalservice` の値は端末により単位・センサ名が異なるため生 dump を保存 |
| 電池 | `dumpsys battery` の `level`、`voltage`、`charge counter`（対応機種のみ） | 30/60/120 分および 8 時間の残量差。充電中は電池消費の評価に使わない。`charge counter` が無い場合は level 差分のみ（粗い） |
| 電源状態 | `dumpsys power`（`mInteractive`、`mWakefulness`、`mPowerSave`） | 画面消灯/点灯・省電力の時刻を記録し、区間ごとに集計 |
| 観察・通知・音声の動作 | logcat の `EngawaPhase7`/`Engawa` タグ、`dumpsys notification --noredact`、画面録画・目視 | エネルギー削減で機能が壊れていないことを先に確認 |
| プライバシー | 画面消灯/ロック/IME/`FLAG_SECURE`/除外アプリ/銀行アプリ | 取得されないこと。OCR 再利用で別画面のテキストが混ざらないこと |

## 3. シナリオ（baseline / 候補で同一条件）

各シナリオの前に `dumpsys battery reset` は不要（状態を変えない）。開始時にスクリプトを起動し、raw dump と `summary.csv` を保存する。

1. **S1: 30 分ゲーム** — 許可したゲームアプリを前面でプレイ（勝利/スコア表示を複数回、アニメーションの多い場面を含む）。`adb_measure ... -DurationSeconds 1800 -IntervalSeconds 15 -Tag lge40_s1_game_baseline` → 候補 APK で同じ操作を再度実施。
   - 確認: 重要表示（勝利/得点）に対する観察・反応、描画の滑らかさ、温度上昇、PSS、電池。
2. **S2: 60 分動画** — 許可した動画アプリで再生（字幕・会話・静かな場面を含む）。
   - 確認: 字幕更新時の観察、静かな場面での描画/OCR 減、YAMNet/ASR の作動、音声ルーティング（スピーカー/イヤホン/Bluetooth）。
3. **S3: 読書・勉強 60 分** — 読書アプリ/ノートアプリでページ送り・スクロール。
   - 確認: 静止画面での OCR 再利用（同一テキスト再利用で更新が止まらないこと、ページ送りで即時更新されること）、描画 backoff。
4. **S4: 120 分連続** — 動画 + ゲームを混在。画面点灯を継続。
5. **S5: 8 時間生活シナリオ（仮想リプレイ `mixed_8h` の実機版）** — 画面消灯（1 時間ごとに 12 分等）、アプリ切替、ホーム、除外アプリ（銀行アプリ等）、回転 4 回、権限取消。
   - 確認: 画面消灯中の音声エンジン保持/アンロード、再点灯後の復帰時間、通知の重複、PSS の単調増加がないこと。
6. **S6: 発熱ランプ** — 高負荷ゲーム/充電併用で端末を温め、`dumpsys thermalservice` の status 遷移（NONE→LIGHT→MODERATE→SEVERE→CRITICAL）を記録。RuntimeBudget の tier ごとの挙動（描画間隔、YAMNet/ASR の間引き、観察 20 秒、SEVERE 停止と復帰 60 秒）を確認。**無理に加熱しない。端末が熱くなりすぎたら中止する。**
7. **S7: 電池低下・省電力** — 電池 ≤20% と省電力モードで、描画・観察・ASR・YAMNet の縮退、画面点灯/消灯、電池残量の戻りを確認。
8. **S8: 割込み・障害** —
   - 画面消灯→点灯（3 回以上）、回転（縦横）、別アプリへ切替→戻る（3 回）。
   - アクセシビリティサービスを設定で OFF→ON、オーバーレイ権限取消→再付与、RECORD_AUDIO 取消→再付与。
   - ネットワーク遮断（機内モード/ルーター OFF）中の観察縮退、復帰後の回復、バックオフ。
   - 最近のアプリから Engawa をスワイプしてプロセス終了→アプリ再起動。`START_NOT_STICKY` のため自動再開しないことを確認し、再起動後の状態復元・クラッシュループが無いことを確認。
   - `adb shell am kill dev.muse.plus`（可能なら）でも同様に確認。

## 4. 試験前後のチェック

- [ ] 開始前に `dumpsys meminfo dev.muse.plus`、`dumpsys gfxinfo dev.muse.plus`（累積値）、`dumpsys battery` を保存。
- [ ] 各シナリオ終了時に `raw/final_gfx_mem.txt` が生成されていることを確認。
- [ ] logcat はクリアせず、必要なら別途 `adb logcat -d -s Engawa:V EngawaPhase7:I AndroidRuntime:E` を保存（`adb logcat -c` は端末状態変更なので他作業と共有する端末では行わない）。
- [ ] baseline と候補で同じ画面輝度・音量・充電状態・バッテリー開始残量・室温に揃える。揃えられない項目は記録し、比較の制限として明記する。
- [ ] 実験後に `adb shell dumpsys battery reset` は使わない（読み取りのみ）。

## 5. 報告テンプレート

```
[実機計測]
device: Motorola edge 40 / Android XX (SDK XX) / build XXXX
apk_sha256: ...
scenario: S1 30min game / baseline vs patch... / 開始時刻・終了時刻 / 室温・充電状態・輝度・音量
battery: start XX% -> end XX% (charge_counter があれば uAh 差分), 充電中=No
thermal: NONE→LIGHT→MODERATE... の時刻と最高温度、`dumpsys thermalservice` 生 dump 保存先
PSS: warm(2min) X KB -> final Y KB (Δ = +Z KB, +P%) / max
java/native/graphics: ...
cpuinfo: dev.muse.plus XX% (baseline YY%)
gfxinfo: Janky frames X%, P50/P90/P95/P99 ..., total frames
functional: 重要イベント検出 W/N、ASR 率、再起動復帰、権限取消時の縮退
battery/thermal class: 実機計測 (device_measured) — emulator 値は含めない
```

## 6. 既知の未検証（実機待ち）

- Motorola edge 40 実機での Silero VAD / SenseVoice 実デコード遅延、`AudioPlaybackCapture` のアプリ別可否（DRM/オプトアウト）、スピーカー/イヤホン/Bluetooth 切替、AEC 実効性、ML Kit OCR の精度・遅延、60 fps の実フレーム時間、30/60/120 分・8 時間の実時間安定性、電池・発熱・PSS。
- パッチ 04 の `Canvas.drawBitmap(hardware)` の端末差と dHash 一致。
- パッチ 03 の thermal tier と ASR 優先度制御の主観品質・実コンテンツでの取りこぼし。
- 統合ブランチでの Gradle 全テスト・lint・APK 検証。
