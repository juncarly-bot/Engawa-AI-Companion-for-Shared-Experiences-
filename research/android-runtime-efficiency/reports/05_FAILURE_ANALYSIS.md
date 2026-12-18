# 05 Failure Analysis & Limitations

このファイルは「うまく行かなかった手法・不採用にした設計・実測できなかった事項・モデルの穴」を記録する。成功した数値だけを残さないための文書。

## 1. 既存検証が F1（`salientAudio` 固定）を検出できなかった理由

- `Phase9LongRunTest`（JVM 仮想 30/60/120 分）と `CoViewingProductDeviceTest`（31 分実時間、Android 15 エミュレーター）は **エンジン・イベントバス・記憶・ディレクターを直接呼んでおり、`MuseOverlay` の Looper / `AdaptiveTurbo` / `ScreenAccess` / `PlaybackService` / `WebpMascot` を通らない**。
- `AdaptiveTurboDeviceTest` は `mode=mock` を prefs に設定する（テスト内 `:66`）。`MuseOverlay.autonomous()` は `!mock` を条件とするため false になり、legacy 経路のみ検証していた。legacy の `evaluate()` は `salientAudio` をリセットするので、v3 自律経路の固定バグは露見しない。
- Phase 9 の 31 分 soak の PSS は +1,725 KB（+4.9%）で安定していたが、これはエンジン単体の値であり、キャプチャ・OCR・描画・音声の同時負荷を含まない。
- 教訓: 「soak 成功」は**実際に製品サービス経路を通したか**で意味が変わる。統合ブランチでは `MuseOverlay` を v3 自律モードで通す実時間 test を追加する必要がある（`04_DEVICE_TEST_CHECKLIST.md` と `03_ANDROID_PORTING_GUIDE.md` §3）。

## 2. 試作・候補の不採用 / 修正履歴

| 試した案 | 結果 | 判断 |
|---|---|---|
| アクション描画を 30 fps（33 ms）、待機 15 fps（66 ms）にする | シミュレーションの video/study で baseline より描画回数が**増えた**（コンテンツ変化が頻繁で 10 秒静止判定に届かず、66 ms > 72 ms の短縮が効いた） | 不採用。最終案はアクション 38 ms 維持（平滑性を落とさない）、待機 84 ms、10 秒以上変化なしで 160 ms |
| 常時 60 fps / 30 fps 切替 | baseline 26 fps より大幅に増える。省電力と逆行 | 60 fps は明示的高モーション用に定数（16 ms）だけ残し、既定不使用 |
| `RuntimeBudget` の 60 秒復帰ヒステリシスを画面消灯→点灯にも適用 | 画面点灯直後 60 秒間 tier=SEVERE が残り、OCR 再利用停止・YAMNet/ASR 停止・描画低速が続く機能後退（シミュレーション `mixed_8h` の SEVERE tick が 62,400→68,400 に増加）。画面 on が毎時の場合、音声解析が最大 1 分止まる | 修正採用。`wasInteractive` を追加し、**画面 on は raw tier へ即時復帰**。ヒステリシスは熱/電力からの復帰のみに限定。シミュレータ・Java プロトタイプ・パッチ 03 を同時修正して再評価（mixed SEVERE tick 63,600、ASR/OCR の不要停止を解消） |
| WebpMascot の単一 `renderCapMs` | アクション/待機/静止の 3 状態を表現できず、LIGHT の cap 66 が待機 84 を遅くしない | 不採用。`setRenderCaps(active, idle, idleStatic)` の 3 値に変更 |
| OCR 用に縮小 Bitmap もプールする | ML Kit の `InputImage` → OCR 完了が非同期のため、キャプチャ完了時に Bitmap を再利用すると OCR 実行中の画素を上書きする危険。タイムアウト時にプールが枯れて追加確保が続く可能性 | 不採用。縮小 Bitmap 1 枚はキャプチャごとに確保（2.95 MB）、フル解像度コピー（10.4 MB）と小型 3 枚＋配列だけ削減（パッチ 04） |
| LIGHT tier で YAMNet/ASR を停止 | 電池 ≤20% / 省電力 / 軽度発熱は日常的に起きる。ここで音声認識を止めると基本機能が失われる | 不採用。LIGHT は YAMNet 間隔 2.0 秒のみ。ASR 停止は MODERATE の priority 制限と SEVERE に限定 |
| A（イベント合流＋lead-edge＋turbo 純化）単体を採用 | 検出率は 46%→100%（game）等に改善したが、捕捉増で proxy が game +31%、video +12.7%、thermal +17.1% と**悪化** | 単体では不採用（エネルギー目的では逆効果）。他の削減（B/C/D）と組み合わせた `ALL` でのみ proxy が baseline を下回る（game -13.7〜-14.5%、video -36.6〜-36.8%）。統合時は A の捕捉増を許容できるかプロダクト判断が必要 |
| `PlaybackService.poll` をイベント駆動のみにして安全ポーリングを廃止 | 画面 on/off や権限変更の一部を取りこぼすと音声解析が停止したままになる | 不採用。3000 ms の安全ポーリングを残し、`kick()` で即時評価 |
| SQLite のログ削除をバッチ化（パッチ化） | 300 行上限で既に有界。DELETE サブクエリのコストは行数 300 で小さく、変更による回帰リスク（削除漏れ・トランザクション）が効果を上回ると判断 | 保留（追加候補）。`Store.write` の毎回 DELETE は理論上改善余地あり |
| `MemoryArchive` をランタイムに接続 | 機能追加であり本テーマ（効率・信頼性）の範囲外。Phase 9 の設計として別途判断 | 対象外。所見としてのみ記録（ランタイム未接続） |

## 3. 悪い結果・トレードオフの明示

1. **A 単体はエネルギー悪化**: 捕捉（captures）game +75.6%、video +29.5%、thermal +62.2%、mixed +33.6%。「重要イベント検出を上げる」ことと「捕捉を減らす」ことは両立しない。`ALL` でも game の捕捉は baseline より多い（4,761 vs 2,771 / 120 分）。game での proxy 削減率は -13.7〜-14.5% と、video/study/idle（-36.6〜-76.6%）より小さい。
2. **センサー読み取りの増加**: `ALL` は game_30 で `sensor_reads` 4,115→7,708（+87.3%）、thermal_ramp_60m で 4,616→8,356（+81.0%）。A で観察 wake が増え、各 wake で `conserveObservationPower()` + `turboSignals()`（BatteryManager/PowerManager 読み取り）が走るため。**1〜5 秒のキャッシュが次の改善候補**（今回未実装）。proxy では 1 read = 1 重みで小さく出るが、実機の Binder 負荷は未測定。
3. **OCR 再利用の効き目はコンテンツ依存**: study_30 で -65.9%、idle_30 で -67.4%、video_30 で -41.9% だが、game_30 では 0%（画面が常に変化）。thermal_ramp（game ベース）でも 0%。「ゲームで OCR が大きく減る」とは言えない。
4. **熱による ASR ドロップ**: thermal_ramp_60m で 134 フレーズ、mixed_8h で 329 フレーズが `asr_drops_thermal` として落ちる。priority 判定は `Phrase.priority`（salient/onset 起点）で、非優先発話が失われる。実機で「聞き逃し」として許容できるか要検証。イベント検出の proxy とは別に、会話理解の質を測る必要がある。
5. **VAD 無音バイパスの境界**: 2 ブロック（500 ms）連続 -54 dBFS 未満でのみ Silero window をスキップ。静かな環境音（-54 dB 付近）ではバイパスされず効果が減る。逆に 500 ms の無音直後に始まる非常に弱い発話は、最初の数 window がスキップされる可能性がある（`filled` 部分窓もリセットしないため最大 31 ms の古いサンプル混入の余地）。実機での検出率確認が必要。**未検証**。
6. **`light_scans` は proxy 重みに含めていない**: baseline のフルツリー走査が候補で軽量な window/root チェックに置き換わる設計だが、`cost_model.PROXY_WEIGHTS` に `light_scans` が無い。仮に light scan 重みを 0.5 として再加算しても、game_30 +1,229（+0.4%）、mixed_8h +12,711（+0.5%）で結論は変わらない。ただし実際の cost 比（tree BFS vs window 列挙）は実機測定が必要。
7. **`store_writes` をシミュレータで計上していない**: `PROXY_WEIGHTS` にキーはあるが、シミュレーションループで `store_writes` を加算していない。ログ有効時の SQLite 書き込みコストは proxy に含まれない。静的解析で有界性（300 行/13 か月）を示したのみ。モデルの穴として明記する。
8. **シミュレーションの抽象化**:
   - 100 ms tick と ms クロックの併用。Android の Choreographer による invalidate 合流（vsync 単位）、Binder IPC、GC 停止、GPU 描画コスト、実際の ML Kit OCR 時間、ART の JIT/GC 挙動はモデル化していない。
   - アクセシビリティイベントレート・重要イベント頻度・発話率・熱遷移は合成シナリオ。実アプリの値ではない。
   - `proxy_index` の重みは恣意的な相対値。物理エネルギー（mJ）・電池 %・温度とは対応しない。**電池・温度の実測値は本ブランチに存在しない**。
   - 4 章の「未実施」のとおり、Gradle ビルド・lint・APK・Android instrumentation は実行していない。`javac` チェックは `R`/`BuildConfig` スタブによる構文・型確認であり、リソース/Manifest/AGP 検証ではない。
9. **既存研究との関係**: Stage 5/6 の成果（実映像 F1、蒸留、音響、モデルハンドオフ）は参照のみで、本テーマの性能推定に使っていない。Stage 6 成果物の `DEVICE_VERIFIED` 未達、Stage 5 の制約は Phase 9 レポートの記載どおり。Phase 10 / Stage 7 は origin に存在しないため比較不能。
10. **Gradle/エミュレーターを動かさなかった制約**: 作業開始時点で共有エミュレーター（`emulator-5556`、AVD `EngawaP7`）と他担当の長時間 Java プロセスが稼働していた。多重起動による競合を避ける指示に従い、Gradle ビルドとエミュレーター試験は行っていない。したがって統合前の必須作業として CI での全テスト・lint・APK・実機検証が残る。

## 4. 次回の改善候補（今回未実施）

1. BatteryManager/PowerManager/thermal 読み取りの短時間キャッシュ（`turboSignals` / `conserveObservationPower` / `RuntimeBudget`）。
2. `Store.write` のログ/チャット削除を N 件ごとのバッチにし、`store_writes` をシミュレータに計上して再評価。
3. アクセシビリティイベント種別の絞り込み（コンテンツ/ウィンドウ/スクロール以外のイベントを落とす）の実機検証。250 ms 合流の遅延影響と合わせて測定。
4. `MuseOverlay` を v3 自律モードで通す実時間 instrumentation soak（30/60 分、画面消灯・アプリ切替・熱を含む）を統合ブランチに追加。
5. OCR 再利用の強制更新間隔と差分しきい値の実機キャリブレーション（`ScreenObservationTest` 拡張）。
6. パッチ 04 の dHash ビット一致検証と、HardwareBuffer Canvas 非対応端末でのフォールバック試験。
7. 8 時間実機試験でのエンジン保持 TTL（300 秒）の PSS 影響と電池影響の比較（TTL 0/60/300 秒）。
