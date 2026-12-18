# 01 Static Analysis — Engawa Android Runtime Efficiency & Reliability

- **Evidence class:** 静的解析（コード読解・定数からの理論値）。実機・エミュレーター・JVM の実測値は含まない。数値はすべて「コードから導出した理論値」または「シミュレーション/文献参照」と明記する。
- **Baseline:** `feature/phase9-cognition` @ `19bef4615dfadc61d0ce61494bfcbe2c0b885066`（参照 `19bef46`）
- **対象:** `engawa/app/src/main/java/dev/muse/plus/*.java`、`AndroidManifest.xml`、既存テスト・CI レポート（Phase 7/8/9）
- **参照研究:** Stage 5 `6246f84`、Stage 6 `4ce1af3`、Issue #20（PC Companion Bridge は保留・対象外）
- **参照ブランチ・既存研究・`main` は不変更**。Phase 10 / Stage 7 の最新成果は origin に存在しなかった。

## 0. 結論の要約

Phase 9 の 31 分 soak は `CoViewingProductDeviceTest`（v3 エンジン単体を直接駆動）で成功しているが、**MuseOverlay の観察ループ・AdaptiveTurbo・PlaybackService・WebpMascot を含むランタイム経路は実時間 soak の対象外**だった。静的解析の結果、実機の電池・発熱・CPU に直接効く以下の構造的問題が見つかった。

| ID | 所見 | 主な根拠 | 対応パッチ / シミュレーション候補 |
|---|---|---|---|
| F1 | v3 自律モードで `salientAudio` が一度 true になるとリセットされず、AdaptiveTurbo が 1.2 秒バーストに固定される | `MuseOverlay.java:1229,1414,1434,1328,1951-1957,2013,2082` | 01 / A |
| F2 | アクセシビリティイベントごとに `schedule()` が走り、再スケジュールのみの wake でも `turboDelay()` が状態を進める | `ScreenAccess.java:72-79`、`MuseOverlay.java:482,1496-1527,1582-1619,1320-1345` | 01 / A |
| F3 | trailing debounce がイベント連続中の観察を先延ばしし、短時間の重要表示（勝利・スコア等）を取りこぼす | `MuseOverlay.java:1522-1526,1601` | 01 / A（lead-edge） |
| F4 | 音声キャプチャが 250ms ごとに `new short[4000]`、YAMNet が推論ごとに 62.4KB clone、VAD が無音でも 31.25 window/s 実行 | `PlaybackService.java:151`、`YamNet.java:32,37`、`SileroVadGate.java:17`、`PlaybackWords.java:95`、`PhraseBuffer.java:18` | 05 / D |
| F5 | 画面消灯・アプリ切替のたびに `pause()` が YAMNet / SenseVoice / VAD を close し、復帰ごとに再ロード | `PlaybackService.java:62-67,111,189`、`MuseOverlay.java:1230-1231,1470` | 05 / D |
| F6 | `PlaybackGate.allowed()` が `playbackSafe()` 経由で最大600ノードの `treeText` を毎秒約9〜10回走査 | `PlaybackService.java:55-61,95-114,175-207,241-242`、`ScreenAccess.java:90-93,332-357` | 05 / D |
| F7 | WebpMascot が 72ms/38ms で永続自己再描画（13.9〜26.3 fps）。`expressionUpdate` は 160ms ごとに無条件 `invalidateSelf()`。発熱時も描画は減らない | `WebpMascot.java:172-185,244-247,416-418`、`MuseOverlay.java:264` | 02,03 / B,C |
| F8 | 発熱・電力での負荷削減は観察 cadence のみ。MODERATE/SEVERE でも YAMNet・ASR・描画はフル稼働 | `MuseOverlay.java:1320-1345,1467-1471,1576-1580`、`PlaybackService.java:192-240` | 03 / C |
| F9 | 画面キャプチャごとにフル解像度 ARGB コピー（1080×2400 で約10.4MB）＋4枚の縮小 Bitmap を生成。OCR は静止画でも毎回実行 | `ScreenAccess.java:217-271,285-313,359-374` | 03,04 / C,D |
| F10 | 画面オン復帰が `recover` の10秒ポーリング依存。`state()` は観察ごとに通知を2回更新 | `MuseOverlay.java:1456-1465,617-637,64-72` | 02,05 / B,D |
| F11 | ログ・チャット・フィードバックは300行、API 使用履歴は13か月で有界。一方 `Store.memoryArchive()` はランタイムから未接続（試験のみ） | `Store.java:111-116,299-317,23-31` | 変更なし（所見のみ） |

---

## 1. 実行時アーキテクチャ（Phase 9 時点）

### 1.1 サービスとスレッド

| コンポーネント | 種別 / 起動 | スレッド・実行 | 根拠 |
|---|---|---|---|
| `MuseOverlay` | 前面サービス `specialUse`、`START_NOT_STICKY`、`startForeground(301)` | ほぼ全処理が main looper。`EngawaArtwork` スレッドで WebP 読込 | `AndroidManifest.xml`、`MuseOverlay.java:531-600` |
| `ScreenAccess` | AccessibilityService | コールバックは main。`takeScreenshotOfWindow` → `getMainExecutor`。ML Kit OCR も main executor コールバック | `ScreenAccess.java:193-282` |
| `PlaybackService` | 前面サービス `mediaProjection`、`START_NOT_STICKY`、`startForeground(407)` | main で 750ms poll、専用 `EngawaPlayback` スレッドで `AudioRecord` 読取、YAMNet 単一ワーカー、SenseVoice 単一ワーカー | `PlaybackService.java:11-114`、`YamNet.java:13`、`PlaybackWords.java:15` |
| `AutonomyHost` | v3 エンジン | 単一ワーカー `engawa-autonomy` | `AutonomyHost.java:48` |
| `WebpMascot` | Drawable | 描画は main（Choreographer）。デコードは単一デーモンスレッド `WebpMascotDecode`、48MB LRU | `WebpMascot.java:47-64` |
| `Veranda` / `VerandaScene` | アプリ内 UI | `actor.postDelayed(150ms/500ms)`、シーンは 3 枚 LRU | `Veranda.java:286-322`、`VerandaScene.java:62-77` |

### 1.2 観察・音声・描画の主要タイマー（ソース定数）

| ループ | 周期 | 条件 | 根拠 |
|---|---:|---|---|
| AdaptiveTurbo 基本 / バースト / 静止 / 減速 | 3000 / 1200 / 10000→20000 / 20000 ms | ゲーム・動画、またはイベント起点 | `AdaptiveTurbo.java:14-22` |
| `scheduleReplay` 読書・勉強・自動 fallback | 15000 ms | v3 自律経路では turbo を使わない | `MuseOverlay.java:1777-1782` |
| アクセシビリティイベント起点 | settle 1500ms（flash 時）〜3500ms、連続変化で 0 | イベントごとに remove+post | `MuseOverlay.java:1522-1526` |
| `recover` | 10000 ms（省電力 30000 ms） | 常時 | `MuseOverlay.java:1456-1465` |
| `dailyTick` | 180000 ms（省電力 360000 ms） | lifeSupport/diary 有効時 | `MuseOverlay.java:302-322` |
| `expressionUpdate` | 160 ms（発話 120 / blink 130–250 / saving 400） | バッジ表示中・画面点灯中 | `MuseOverlay.java:169-266` |
| WebpMascot 自己描画 | 72 ms（待機・sleep）/ 38 ms（アクション） | `!saving && amplitude > 0` | `WebpMascot.java:416-418` |
| PlaybackService poll | 750 ms | サービス生存中（画面消灯中も） | `PlaybackService.java:95-114` |
| 音声ブロック | 250 ms（4000 samples @16kHz） | キャプチャ許可中 | `PlaybackService.java:147-187` |
| Silero VAD | 512 samples = 32 ms window → 1 ブロックあたり 7.8125 window（31.25 window/s） | VAD 利用可能時 | `SileroVadGate.java:17,53-116` |
| YAMNet 推論 | 最低 1000 ms（動画等）/ 1500 ms（ゲーム） | active かつ 15600 samples 蓄積後 | `YamNet.java:30-34` |
| Ai HTTP | connect 10s / read 20–40s | 呼び出し時のみ | `Ai.java:210-211` |

---

## 2. 詳細所見

### F1. v3 自律モードで `salientAudio` が残存し、観察が 1.2 秒バーストに固定される【重大 / パッチ 01】

- `MuseOverlay.salientAudio` は `sound()`（salient cue、`MuseOverlay.java:1414`）または `words()`（非空テキスト/イベント、`:1434`）で true になる。
- リセット箇所は `clearAudio()`（`:1285`）、`resetScene()`（`:1488`）、legacy `evaluate()` の2箇所（`:2013`, `:2082`）のみ。v3 自律経路の `evaluate()` は `:1951-1957` で `scheduleReplay(...)` の直後に return するため、**リセットを通らない**。
- `turboDelay()` の `audio` 信号は `cognition.salientRecently(at) || salientAudio || (vadState.available() && vadState.speech())`（`:1328`）。`salientAudio=true` が残ると毎回 `trigger` になり、`AdaptiveTurbo.next()` は `burstUntil = at + 5000` を更新し続ける（`AdaptiveTurbo.java:57-63`）。結果として、同じアプリ・同じ画面の間、**基本 3 秒・静止 10〜20 秒に戻らず 1.2 秒間隔で観察が続く**。`unchangedStreak` が 6 を超えても `atMs < burstUntil` が優先される。
- 影響（理論値・解析的）: 観察1回あたり後述 F9 の約 12.72 MiB の Bitmap 確保が伴うため、1.2 秒間隔では **約 38 GB/時の一時 Bitmap バッファ**（1080×2400 想定）。OCR は 3000 回/時。省電力時は `slow` 分岐（turbo `mustSlow`）が先に評価されるため 20 秒に落ちるが、通常時は固定される。
- 既存テストで検出されなかった理由: `AdaptiveTurboIntervalTest` は `AdaptiveTurbo` 単体、`AdaptiveTurboDeviceTest` は `mode=mock` を設定（`:66`）するため `autonomous()`（`MuseOverlay.java:294`、`!"mock".equals(mode)`）が false になり legacy 経路を検証していた。`CoViewingProductDeviceTest` / `Phase9DeviceTest` は `MuseOverlay` を通らない。

### F2. アクセシビリティイベントごとの `schedule()` と再スケジュール wake での状態更新【高 / パッチ 01】

- `ScreenAccess.onAccessibilityEvent()` は自パッケージ以外の全イベントで `MuseOverlay.screenChanged(pkg)` を呼ぶ（`ScreenAccess.java:72-79`）。`screenChanged` → `schedule(pkg)`（`MuseOverlay.java:482,1496-1527`）。
- `schedule()` は毎回 `eligible()`・`store.permitted(pkg)`（`Rules.permittedPackage` は `String.matches(regex)` で正規表現をコンパイルし、allow/deny を `split` + `HashSet` 化: `Rules.java:28-35`）・`main.removeCallbacks(observe)` + `postDelayed(observe, settle)` を行う。新規パッケージ時のみ `stillOn()`（`getWindows` 列挙）。
- 連続イベントで `settle` が 0 になると（`12s - (now-firstChangeAt) <= 0`、`MuseOverlay.java:1522-1525`、`:1601`）、イベントごとに observe が起動する。`observeScreen()` は先頭で `firstChangeAt=0` に戻し（`:1583`）、待ち時間判定より前に `turboDelay()` を呼ぶ（`:1608`）。このため、**キャプチャに至らない再スケジュール wake でも `unchangedStreak` とモード別カウンタが進み、BatteryManager / PowerManager / thermal の読み取りが発生する**（`:1320-1344`, `:1576-1582`）。`scheduleReplay()` も `turboDelay()` を呼ぶ（`:1780`）ため、1 キャプチャで最大 2 回状態が進む。
- シミュレーション（30 分 game、イベント 0.6/s + 18 秒ごとに 3.5 秒の 8/s バースト想定）: baseline `a11y_schedule_calls=3,698`、`observe_wakes=679` 相当。パッチ 01（250ms 合流）で `a11y_schedule_calls=1,904`（-48.5%）、`main_wakeups` -30.4%。
- 軽量 JVM プロキシ実測（デスクトップ OpenJDK、`results/jvm_proxy_bench.txt`）: `Rules.permittedPackage` 相当のベースライン処理（正規表現マッチ + HashSet 再構築）は **11,447 ns/回**、パッケージ単位メモ化で **27.7 ns/回**（約414倍）。実機 ART の値ではない。

### F3. trailing debounce による観察の starvation と重要イベント取りこぼし【高 / パッチ 01】

- `schedule()` は `main.removeCallbacks(observe)` してから `postDelayed(observe, settle)` を毎イベント行う（`MuseOverlay.java:1522-1526`）。`firstChangeAt` は `observeScreen()` 実行時に 0 に戻る（`:1583`）ため、イベントが 1.5 秒未満間隔で来続ける間は常に「直近イベントから 1.5 秒後」に再設定され、観察が実行されない。`flash` 有効時（DeepSeek cloud）の `settle` は最大 1500ms（`:1601-1602`）、イベントが 5 秒間続くと 0 に縮む。その結果、イベントバースト中は最大約 5 秒近くキャプチャが遅延し得る。
- 30 分 game シナリオ（重要表示は 45 秒ごと、可視 2.5 秒）のシミュレーション: baseline 検出 21/40（52.5%）、パッチ 01 の lead-edge（既存の観察予定を遅らせない）で 40/40（100%）。5 シード平均では game 46.0% → 100.0%、video 65.0% → 100.0%、thermal_ramp 38.5% → 87.0%。
- トレードオフ: lead-edge により観察回数が増える（game 30 分で 679 → 1,192、+75.6%）。この増加は「ベース 3 秒 cadence を本来通り働かせる」ことに由来し、**A 単体では proxy index が +31% 悪化**する。他候補（OCR 再利用・描画・音声・ゲートキャッシュ）と組み合わせて初めて baseline を下回る（ALL: -13.7%）。この結果は「観察品質を落とさずにエネルギーを下げる」には観察回数の維持と他処理の削減が必要であることを示す（失敗分析 §2 参照）。

### F4. 音声ホットループの割り当てと VAD 実行量【高 / パッチ 05】

| 箇所 | 割り当て / 処理 | 理論値（1時間） | 根拠 |
|---|---|---|---|
| キャプチャブロック | `short[4000]` = 6,032+16 ≒ 8,016 B × 4/s | **115.4 MB/時**（8h で 923 MB） | `PlaybackService.java:151` |
| UI 投稿 | main へ 4 回/s の Runnable、`uiPending<8` で上限 | 14,400 wake/時 | `:175-184` |
| YAMNet | `window.clone()` 62,416 B + `new float[1][521]` 2,108 B / 推論（動画 1.0s、ゲーム 1.5s） | **224.7 MB/時**（動画）、149.8 MB/時（ゲーム） | `YamNet.java:17,32,37`、`:30` |
| VAD | 7.8125 window/block = 31.25 window/s。無音でも実行 | 112,500 window/時 | `SileroVadGate.java:17`、`PlaybackService.java:156` |
| PhraseBuffer | `Arrays.copyOf(samples, used)`/フレーズ（最大 8s=256KB） | 発話量依存 | `PhraseBuffer.java:18` |
| PlaybackWords | `float[pcm.length]`（4B/sample）+ `createStream` | フレーズ依存 | `PlaybackWords.java:95,93` |
| AudioFanout | 有界チャネル（YAMNet 8、ASR 2）。落とした古いブロックは破棄 | メモリ有界 | `AudioFanout.java:17-70,95-109`、`PlaybackService.java:140-143` |

- エミュレーター参考値（**実機ではない**）: Phase 7 61分 soak の VAD 平均は 1.03–1.09 ms/250ms ブロック（x86_64 Android 15）。1 ブロックあたり 7–8 回のモデル呼び出しでこの値であり、実機 ARM での値は未測定。
- パッチ 05: `AudioBlockPool`（24 ブロック=192KB を再利用、オーバーフロー時のみ確保）、YAMNet の 2 重スナップショットバッファ + scores 再利用、PlaybackWords の float スクラッチ再利用、`VadSilenceGate`（-54 dBFS デジタル無音が 2 ブロック連続したときだけ Silero window をスキップ。大きい音で即復帰）。シミュレーション（30 分 idle）では VAD window 56,250 → 1,195（-97.9%）、ブロック確保 7,200 → 0。

### F5. 一時停止ごとの音声エンジン再ロード【高 / パッチ 05】

- `PlaybackService.pause()` は `yam.close(); yam=null; words.close(); words=null;` を実行（`PlaybackService.java:62-67`）。キャプチャスレッド終了時も `gate.close()`（`:189`）。
- 音声許可は `MuseOverlay.audioAllowed(app)`（`:1230-1231`）が `eligible()` を要求し、`eligible()` は `power.isInteractive()` を要求する（`:1467-1471`）。したがって**画面消灯のたびに pause → YAMNet(TFLite)・SenseVoice(int8 ONNX)・Silero VAD が破棄され、画面点灯のたびに再ロード**される。`poll()` は画面消灯中も 750ms ごとに動き続ける（`:95-114`）。
- シミュレーション 8h mixed（1時間ごとに12分消灯、アプリ切替・録音権限取消を含む）: 音声セッション 19 回、baseline は 19 回すべて再ロード。パッチ 05（300 秒 TTL 保持）では **9 回（-52.6%）**、10 回を再利用。
- あわせて `poll()` を 750ms → 3000ms の安全ポーリングにし、画面 on/off・アプリ切替・ユーザー発話開始時に `PlaybackService.kick()` で即時評価する（`MuseOverlay` の display receiver / `schedule()` パッケージ変更 / `userSpeaking()`）。

### F6. `PlaybackGate.allowed()` のツリー走査コスト【高 / パッチ 05】

- `PlaybackService.inputs()` は `overlay.audioAllowed(app)` を評価し（`PlaybackService.java:55-60`）、`MuseOverlay.audioAllowed` は `ScreenAccess.playbackSafe(app)` を要求する（`MuseOverlay.java:1230-1231`）。`playbackSafe` は `target()` の後に `treeText(current.id())` で**最大600ノード・深さ優先のアクセシビリティツリー走査**を行う（`ScreenAccess.java:90-93,332-357`）。
- 呼び出し箇所: `poll()`（1.33/s）、キャプチャブロックごとの main 投稿内 `allowed()`（4/s）、`drainYam` の各ブロック（4/s）、`drainAsr` の各フレーズ、`words` コールバック、`acoustic` コールバック（`PlaybackService.java:106,180,197,202,218,221,232,242`）。**音声解析が有効な間、およそ 9〜10 回/秒のフルツリー走査**になり得る。
- パッチ 05: `playbackSafe()` の結果を 1 秒キャッシュ（アプリ切替・権限変更は `PlaybackGate` の世代・毎秒再検証で検出）。シミュレーション 8h mixed で tree scan 233,868 → 19,574（-91.6%）。JVM プロキシでは Permissions 判定のメモ化が 414 倍だったが、ツリー走査自体の実機コストは未測定。

### F7. 描画ループが休まない・発熱を見ていない【中〜高 / パッチ 02, 03】

- `WebpMascot.draw()` は `!saving && amplitude > 0` の間、`scheduleSelf(tick, uptimeMillis + (action空/sleep ? 72 : 38))` で自己再描画し続ける（`WebpMascot.java:416-418`）。待機中 13.9 fps、アクション中 26.3 fps。
- `MuseOverlay.expressionUpdate` は 160ms（発話 120ms）ごとに `mascot.update(...)` を呼び、`update()` は無条件に `invalidateSelf()` する（`MuseOverlay.java:243-245`、`WebpMascot.java:172-185`）。`saving = conserveObservationPower()` は **電源保存モードまたは電池 ≤20% のみ**（`MuseOverlay.java:260-263,1576-1580`）で、発熱状態は描画に影響しない。
- 1 描画で基本レイヤ + オーバーレイ + 目レイヤを 4〜12 回 `render()` し、各 `render()` は `cacheKey(key)` で文字列連結を行う（`WebpMascot.java:187,227-234`）。
- シミュレーション 30 分 idle（画面点灯・無操作）: 描画 25,349 回（≈845/s? いいえ 30 分で 14.1 回/s）。パッチ 02/03 の段階 cadence（アクション 38ms、待機 84ms、10秒静止後 160ms、発熱 LIGHT 132/250、MODERATE 200/333、SEVERE 333/500、電池保存 400ms）で描画 -45.3%。`thermal_ramp_60m` では描画 -55.2%。
- 60 fps は既定では使わず、高モーションクリップ向けの上限（16ms）として定数のみ用意した。30 fps 相当（33ms）をアクションに使う案は Phase 9 baseline の 38ms より描画が増えるため、**アクションは 38ms を維持**した（体感の滑らかさを落とさない）。

### F8. 発熱・電力時の段階的負荷削減が観察のみ【高 / パッチ 03】

- Baseline の負荷削減は `turboDelay()` の `thermal = getCurrentThermalStatus() >= THERMAL_STATUS_MODERATE` → `SLOW_MS=20000`（`MuseOverlay.java:1326,1335`、`AdaptiveTurbo.java:41-56`）と `eligible()` の `thermal < THERMAL_STATUS_SEVERE`（`:1470`）のみ。
- `drainYam` のスキップ条件は `conserveObservationPower()` のみ（`PlaybackService.java:198`）、`drainAsr` は `conserveObservationPower()` または `isPowerSaveMode()` のみ（`:219-223`）。**THERMAL_STATUS_MODERATE/SEVERE でも YAMNet・ASR・WebpMascot はフル速度で動く**。`PlaybackService` のキャプチャスレッド自体も継続する。
- パッチ 03 の `RuntimeBudget`（`FULL/LIGHT/MODERATE/SEVERE`、上昇は即時、熱/電力からの復帰は 60 秒ヒステリシス、画面消灯→点灯は即時復帰）:
  - YAMNet 間隔: FULL 1000/1500ms（発話中 1500）、LIGHT 2000ms、MODERATE 2500ms、SEVERE 停止
  - ASR: FULL/LIGHT 全フレーズ、MODERATE は priority フレーズのみ、SEVERE 停止
  - 描画: tier 別 caps（`RuntimeBudget.renderCaps`）
  - OCR 静的画面再利用: SEVERE 以外で有効
  - 60 分 thermal_ramp シミュレーション: baseline 比で描画 -55.2%、YAMNet -49.2%、ASR -55.8%（ASR は非 priority を 134 フレーズ thermal 理由でドロップ）。**品質とのトレードオフは実機・実コンテンツで要検証**。

### F9. 画面キャプチャの Bitmap 確保と OCR 毎回実行【高 / パッチ 03, 04】

- `ScreenAccess.onSuccess`（`ScreenAccess.java:217-271`）:
  1. `hardware.copy(ARGB_8888, false)` — 1080×2400 で **10,368,000 B**
  2. `createScaledBitmap`（長辺 ≤1280）— 576×1280 で **2,949,120 B**
  3. `visualStats`（64×36、`createScaledBitmap`）— 9,216 B + `int[2304]` 9,216 B（`:285-298`）
  4. `screenGrid`（32×18）— 2,304 B + `int[576]` 2,304 B（`:301-313`）
  5. `differenceHash`（9×8）— 288 B（`:359-371`）
  - 合計 **約 13.34 MB（12.72 MiB）/キャプチャ**。3 秒間隔で 15.3 GB/時、1.2 秒バーストでは 38 GB/時相当の一時バッファ生成（1080×2400 想定、Bitmap 画素は native/ashmem 側だがコピー帯域と NativeAllocationRegistry 圧力は発生）。
- ML Kit OCR は毎キャプチャ実行（`:258-292`）。`textFallback` 5.5 秒（`:266-268`）で OCR が詰まっても構造テキストで完了する。
- クラウド画像許可時は `includeImage` で JPEG q72 + Base64 を 30 秒以上間隔で生成（`MuseOverlay.java:1625-1626,2036-2053`、`ScreenAccess.java:373-377`）。Base64 文字列は `Frame` に保持され `Ai.Request` に渡る。シミュレーションの `mixed_8h` では 8 時間で 631 回（推定 96 MB の Base64、画像サイズは 120KB JPEG 仮定）。
- パッチ 03（OCR 再利用）: 直前 OCR フレームとの dHash 8bit 未満 かつ ScreenChangeAnalyzer が変化なし、`ocrStaticReuse`（既定 true、prefs で切替可）かつ RuntimeBudget が許容、連続スキップ 4 回・60 秒以内に限り OCR を省略。アプリ切替・認識言語変更・OCR 失敗・タイムアウトでキャッシュ破棄。`study` 30 分で OCR 334 → 114（-65.9%）。
- パッチ 04（バッファ再利用）: フル解像度コピーをやめ、HardwareBuffer の Bitmap から再利用可能な 1280 級ソフトウェア Bitmap へ直接 `Canvas.drawBitmap`。`visualStats`/`screenGrid`/`differenceHash` は再利用する小型 Bitmap 3 枚と再利用 int 配列に描画。**Bitmap 縮小経路が `createScaledBitmap(..., true)` から Canvas bilinear に変わるため、dHash のビット値・画面変化判定の一致は実機でのキャリブレーションが必要**（未検証）。シミュレーションではキャプチャあたりの一時割り当て 12.72 MiB → 0 として計上（JPEG/Base64 は別計上）。

### F10. 復帰・通知・ポーリング【中 / パッチ 02, 05】

- 画面オン時: display receiver は `armDailyTick(20000)` と `expressionUpdate` 再開のみ（`MuseOverlay.java:64-72`）。観察の再開は `recover`（10 秒、省電力 30 秒）の `foregroundApp()` 確認待ち（`:1456-1465`）。パッチ 05 は `ACTION_SCREEN_ON` で即時 `schedule(foreground)` し、`recover` を 20 秒の安全網に下げる。
- `state(String value)` は呼ばれるたびに `Notification.Builder` + `PendingIntent` 2 個を生成し `notify(301, ...)`（`MuseOverlay.java:602-637`）。観察ごとに「画面を観察中」→「観察待機中」で 2 回。シミュレーション 8h mixed で 14,652 回 → パッチ 02 の重複排除・1 秒スロットルで 9,787 回（-33%）。
- `PlaybackService.poll` は 750ms ごとに main へ（`PlaybackService.java:113`）。パッチ 05 で 3000ms + イベント kick。

### F11. SQLite / ログ肥大化の静的評価（パッチなし・所見）

| データ | 上限 / 掃除 | 根拠 | 評価 |
|---|---|---|---|
| `entries` の `chat` / `log` / `feedback` | 挿入ごとに `DELETE ... id NOT IN (SELECT id ... LIMIT 300)` で最新300行 | `Store.java:111-116` | 肥大化は有界。ただし毎 insert でサブクエリ付き DELETE が走る（8h で数千〜1万回）。バッチ削除は追加最適化候補だが、今回のパッチでは未実装（失敗分析 §4） |
| `narrative` テーブル | キー単位の JSON 行。`AutonomyHost.KEY` に v3 状態（Phase 9 31分 soak で 43,729 bytes） | `Store.java:160-190` | 実測（エミュレーター、soak 終了時）。長期の意見・関心の上限は Phase 8 レポート §? でも未確認事項 |
| `api_usage` | 13 か月より古い月を削除。1 呼び出し 1 行 | `Store.java:299-317` | 有界。呼び出し回数に比例 |
| `entries` の記憶（`memory` 等） | 上限なし。export/import は 10,000 件上限 | `Store.java:259-282` | ユーザーデータ設計。圧縮アーカイブ `MemoryArchive` のベンチは JVM 1k/10k/50k で gzip+Base64 16.7/164.4/820.5 KB、検索平均 64/118/37 µs（Phase 9 `MEMORY_BENCHMARK.md`） |
| `Store.memoryArchive()` | `Store.java:23-31` に定義があるが、ランタイムコードからの呼び出しは無く、テスト（`MemoryBenchmarkTest`, `MemoryArchiveTest`, `Phase9LongRunTest`, `Phase9DeviceTest`）のみ | 全 `.java` 検索 | **Phase 9 の長期記憶アーカイブは実運用経路に未接続**（効率以前の統合状況）。本テーマでは変更しない |
| `DecisionTrace` / `ContextEngine` / `CallBudget` / `observationStamps` | 60 / 48 / 1時間窓+quiet 10分 / 128 | `DecisionTrace.java:20`、`ContextEngine.java:18`、`CallBudget.java:13`、`MuseOverlay.java:1312` | 有界 |

### F12. ライフサイクル・Android 14+ 制約の確認

- Manifest は `MuseOverlay` に `foregroundServiceType="specialUse"` + `FOREGROUND_SERVICE_SPECIAL_USE` 権限 + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`、`PlaybackService` に `mediaProjection` + `FOREGROUND_SERVICE_MEDIA_PROJECTION` を宣言（`AndroidManifest.xml`）。`PlaybackService.onStartCommand` は `getMediaProjection` より前に `startForeground(407, ...)` を呼ぶ（Android 14 で MediaProjection が前面サービス種別を要求する順序を満たす）。`MediaProjection.Callback.onStop` で `shutdown()`（`PlaybackService.java:44-46,241-246`）。
- 両サービスは `START_NOT_STICKY`。**プロセス終了後は自動再起動されず、ユーザーがアプリを開くまで停止**する（設計上の挙動として記録。`mixed_8h` シミュレーションではプロセス死 30 秒→再起動を1回含む）。
- 画面消灯時は `MuseOverlay` の display receiver が観察・音声・表情更新を停止し、`PlaybackService` は `allowed()` が false になることでキャプチャを停止する（`MuseOverlay.java:45-74`）。権限取消（Accessibility 無効・RECORD_AUDIO 取消・オーバーレイ権限喪失）時は `ScreenAccess.onDestroy` / `PlaybackGate` / `canDrawOverlays` チェック（`MuseOverlay.java:587-590`、`PlaybackGate.java:15-18`）で停止・縮退する。
- 実機での `AudioPlaybackCapture` のアプリ別可否（DRM/オプトアウト）、AEC、メーカー独自のバックグラウンド制約（Motorola / Android 14+ の battery optimization）は**未検証**。実機チェックリスト `04_DEVICE_TEST_CHECKLIST.md` を参照。

---

## 3. 既存の長時間試験・検証が何を測っていないか

| 試験 | 実行環境 | 実際に回るもの | 回らない / 未検証のもの |
|---|---|---|---|
| `Phase9LongRunTest`（JVM 仮想 30/60/120 分） | デスクトップ JVM | `CognitionEventBus` / `MemoryArchive` / `EmotionContinuity` / `BodyPresence` / `ApiCostGate` / `ScreenChangeAnalyzer` を 3 秒ステップで直接呼ぶ | `MuseOverlay` の Looper 駆動、`AdaptiveTurbo`、`ScreenAccess` キャプチャ・OCR、`PlaybackService`、`WebpMascot`。時間は仮想で実時間ではない |
| `Phase9DeviceTest`（Android 15 エミュレーター） | エミュレーター | 同上の 2,400 フレームを密ループ。CI で mean 0.097 ms/frame、PSS 154,286→118,718 KB | wall-clock の 120 分ではない。描画・OCR・音声なし |
| `CoViewingProductDeviceTest` 31分（実時間、run 50355671134） | Android 15 x86_64 エミュレーター | `AutonomyEngine` 直接 step + `CoViewingDirector` + `NarrativeMemory/Link`、カウントのみのオフラインモデル（API 0、$0）。620 フレーム、PSS 35,264→36,989 KB（+4.9%）、engine mean 0.712 ms | `MuseOverlay` 経由の観察ループ・`AdaptiveTurbo`・`PlaybackService`・ML Kit OCR・WebpMascot 描画は含まない。実機ではない |
| `ContinuousSoakTest` 61分（Phase 7、エミュレーター） | Android 15 x86_64 エミュレーター | 250ms ごとの合成 PCM による Silero VAD / YAMNet チャネル / ASR チャネル / `PhraseBuffer`、3 秒ごとの `PerceptionPacket` + `AutonomyEngine`。VAD 平均 1.03–1.09 ms/block、PSS 61–64 MB 付近で鋸歯 | `MuseOverlay`・`ScreenAccess`・`WebpMascot`・実際の `AudioPlaybackCapture` は通らない。実機ではない |
| `AdaptiveTurboDeviceTest`（Android 15、55.6 s） | エミュレーター | `mode=mock` で `MuseOverlay` を起動し、時刻スタンプとモードカウンタを検証 | **`mode=mock` のため `autonomous()` は false（legacy 経路）**。v3 自律経路の F1 は検証対象外だった |
| 実機 Motorola edge 40 | — | なし | CPU/PSS/温度/電池/実 fps/OCR・VAD・ASR 遅延/DRM・AEC すべて未測定 |

---

## 4. 改善候補と対応関係

| パッチ | 内容 | 対応所見 | シミュレーション候補 | 想定リスク・未検証点 |
|---|---|---|---|---|
| `01_a11y_coalescing_and_turbo_purity.patch` | アクセシビリティイベント 250ms 合流、lead-edge debounce、preview/commit 分離、`salientAudio` リセット | F1, F2, F3 | A | 観察回数増によるエネルギー増（単体では悪化）。`preview` と `next` の状態一致を実機で要確認 |
| `02_render_cadence_dirty_and_notifications.patch` | WebpMascot の dirty 判定、待機 84ms/静止 160ms/アクション 38ms、`expressionUpdate` の blink 同期 backoff、通知の重複排除・1秒スロットル | F7, F10 | B | パックによっては `frame.path()` や拡張レイヤーの変化が update 入力に含まれないケースがないか実機目視確認が必要。既存 `MascotTrackTest` 等の視覚回帰は未実行（Gradle 制約） |
| `03_runtime_budget_thermal_and_ocr_reuse.patch` | 新規 `RuntimeBudget`（熱/電力 tier + 60秒ヒステリシス + 画面オン即時復帰）、描画 caps、YAMNet stride、ASR priority 制御、`ScreenAccess` OCR 再利用 | F7, F8, F9 | C | OCR 取りこぼし（視覚差分で捉えないテキスト変化）、ASR ドロップ（性能ではなく品質）、thermal tier の境界値。`ocrStaticReuse` は prefs で無効化可能 |
| `04_screen_buffer_reuse.patch` | HardwareBuffer から直接スケール描画、小型 Bitmap 3 枚と int 配列の再利用 | F9 | D/C | Canvas bilinear と `createScaledBitmap` の dHash 差、HardwareBuffer の端末差（一部端末で `wrapHardwareBuffer`/Canvas 描画不可の可能性）、OOM 時フォールバック |
| `05_audio_lifecycle_and_polling.patch` | `AudioBlockPool`、YAMNet バッファ再利用、PlaybackWords float 再利用、`VadSilenceGate`、エンジン 300 秒保持、poll 3 秒 + kick、`playbackSafe` 1 秒キャッシュ、画面オン即時観察、recover 20 秒 | F4, F5, F6, F10 | D | エンジン保持による PSS 増（画面消灯中も YAMNet/SenseVoice が常駐）、VAD スキップ境界、3 秒ポーリングで取りこぼす状態変化がないか（kick 呼び出し網羅性） |

- 不採用・保留: 60 fps 常時、`Veranda.tick` の描画間引き（アプリ内 UI は別テーマ・視覚回帰のおそれ）、SQLite バッチ削除（効果小・別途）、`MemoryArchive` の接続（機能開発であり効率テーマ外）、Store の WAL/VACUUM 変更（データ安全性の検証が必要）。

## 5. 静的解析の限界

- 行番号は `19bef46` のもの。パッチ適用後の行番号は異なる。
- すべての理論値は「1080×2400 画面」「4 ブロック/秒」「平均フレーズ長」等の仮定に基づく解析値であり、実機の ART/JIT、メモリアロケータ、GPU、DVFS、ベンダー電力管理の影響は含まない。
- 実機（Motorola edge 40, Android 14+）は未接続。電池消費・温度・実 fps・CPU 時間・実 PSS は本ブランチでは**実測していない**。
