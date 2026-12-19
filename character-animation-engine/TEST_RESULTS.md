# テスト・検証結果 (`feature/character-animation-engine-v2`)

実行日: 2026-12-19〜20（JST）。環境: OpenJDK 17.0.20.1 / Gradle 同梱 wrapper (`--offline`) / Edge 159 ヘッドレス / Node 26.13.0 / Python 3.15。

## 1. 単体 HTML とデモランナー

```text
$ python character-animation-engine/build.py
Built Engawa-Animation-Engine.html: 27 embedded WebP assets, 1,607,847 bytes

$ python character-animation-engine/build_demo_runner.py
Built ...\character-animation-engine\demos\phase2\runner.html: 27 assets, 1,631,615 bytes
```

## 2. JS 回帰テスト (`node character-animation-engine/tests/engine_v2.test.mjs`)

```text
12 passed, 0 failed
```

- カタログ維持（27 スタイル / 54 動作定義・一意 ID 54・`sad_extra` を除くレガシー 53 / 36 秒レガシーデモ）、20 感情 / 10 ルーティン / 4 シナリオ、6 フェーズ完走と baseline 復帰、開始前 evaluate の baseline、強度・時間スケールとクランプ、18 OCC ベクトル、4 シナリオ完走（NaN なし・ループ）、54 動作 + 10 ルーティン起動、口パク保護、緊急割り込みと回復、決定性・一時停止・停止・低電力、36 秒デモ互換。

## 3. 単体 HTML UI スモーク (`node character-animation-engine/tests/ui_smoke.mjs`)

```json
{ "chips": 4, "routineOptions": 10, "exceptions": 0 }
```

- 再構築した `Engawa-Animation-Engine.html` をヘッドレス Edge で開き、シナリオボタン 4 件・ルーティン選択肢 10 件・シナリオ再生（時計 `0.6 / 38s`、テレメトリ更新）・ルーティン再生ボタンを確認。JS 例外 0。

## 4. スタンドアロン Java テスト (`character-animation-engine/android/EngineTest.java`)

```text
PASS: 27 styles, 54 action defs (53 IDs), 8 independent channels, 36s render (5396 draw ops)
```

- 移設後の `engawa/app/src/main/java/dev/engawa/anim/*.java` と一緒にコンパイルして実行（コマンドは `REPRODUCE.md` §5.1）。

## 5. Android Gradle (`engawa` で実行)

```powershell
.\gradlew.bat --offline :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain
# BUILD SUCCESSFUL in 3m 11s
```

| 項目 | 結果 |
| --- | --- |
| JVM テスト | **664 tests / 0 failures / 0 errors / 0 skipped**（124 クラス。既存 623 + 新規 41） |
| 新規テスト内訳 | `CharacterRigStateTest` 14 / `EmotionDynamicsTest` 6 / `HumorRoutinesTest` 6 / `EngawaCharacterRendererTest` 5 / `CharacterAnimationPhase14AdapterTest` 10 = 41、すべて成功 |
| `lintDebug` | **0 errors, 40 warnings**（既存 Phase 14 と同数） |
| `assembleDebug` | 成功。`app-debug.apk` = **108,936,069 bytes**（Phase 14 108,870,533 bytes 比 **+65,536 bytes / +0.0602%**）、SHA-256 `c788a530af4cea3df1df2febdc633548fe8ee4f82c7a97b94bf2e988b9d582c5` |
| レポート | `engawa/app/build/test-results/testDebugUnitTest/TEST-*.xml`, `engawa/app/build/reports/lint-results-debug.txt` |

## 6. 性能・メモリ

- `measurements/java_perf.json`: 5 走行（30/60fps × 30 分/2 時間 + 低電力）、すべて `invalidActions=0`, `lipSyncConflicts=0`, `allFinite=true`。平均 0.00072〜0.00391 ms/frame（JVM + モック Canvas）。割当 448.26 B/frame。アクション開始レイテンシ p50 0.0065ms。
- `measurements/edge_perf.json`: 実 JS エンジン（ヘッドレス Edge、ソフトウェア Canvas 640×640）で v2 平均 1.1887〜1.4395 ms/frame、p99 1.9〜3.6 ms。rAF は v2/v1 とも 60fps 維持、25ms 超フレーム 0。
- `measurements/edge_memory.json`: GC 後ヒープ v2 3.65→4.06 MB (+0.41 MB / 2,400 フレーム)、v1 3.89→4.04 MB (+0.15 MB)。
- 詳細と注意は `PERFORMANCE_REPORT.md`。数値はデスクトップ CPU の代替指標であり実機計測ではない。

## 7. デモ

- `demos/phase2/` に 4 シナリオ分の v2 MP4/GIF、legacy MP4、compare MP4/PNG、contact PNG、transparent PNG、events JSON を生成。MP4 実時間 37.96 / 39.96 / 37.96 / 33.96 秒（v2）、37.92 / 39.92 / 37.92 / 33.92 秒（legacy）、compare 38 / 40 / 38 / 34 秒。合計 47,941,601 bytes。
- 透過 PNG は RGBA 640×640、アルファ 0〜255（約 62% が完全透明）。イベント JSON 4 本は JSON として解釈可能。

## 8. 未実施

- 実 Android 端末・共有エミュレータでの実行（端末なし・エミュレータ未許可）。
- `androidTest`（instrumented tests）、release ビルド、署名、実機性能・熱・電池。

## 9. 履歴（Phase 1 `feature/character-animation-engine`）

Phase 1 時点では `Engawa-Animation-Engine.html` 1,538,947 bytes、`demo_coviewing_36s.gif` 7,951,682 bytes（**Python/Pillow 近似**）、`EngineTest` 5,040 draw ops だった。Phase 1 の Java ソースは `character-animation-engine/android/` から `engawa/app/src/main/java/dev/engawa/anim/` へ移設され、上記のとおり Phase 2 で拡張・再検証している。`demo_coviewing_36s.gif` は実エンジン描画ではないため Phase 2 の証拠には使用しない。
