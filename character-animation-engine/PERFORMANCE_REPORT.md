# 性能・負荷・APK 影響レポート (Phase 2)

## 1. 計測方法と正直な前提

- **実 Android 端末での計測は行っていない**（端末なし）。共有エミュレータは使用許可がないため **未使用**。したがって「実機 FPS」「実機の熱/電池」「APK の実機起動時間」は **未検証**。
- 代替として 3 系統の CPU のみの計測を実施した:
  1. **JVM 仮想時間負荷ハーネス** (`perf/CharacterAnimationPerf.java`, OpenJDK 17.0.20.1): 実エンジン `CharacterRigState.step()` + `EngawaCharacterRenderer.render(mock CanvasAdapter)`。Canvas は命令数を数えるモックで、画素描画は含まない。30fps/60fps × 30 分/2 時間相当の仮想時間を高速に回し、状態遷移・例外・有界性を確認する目的。
  2. **ヘッドレス Edge 159 (Edg/159.0.4402.55) の実 JS エンジン** (`tools/bench_runtime.mjs`): `--headless=new --disable-gpu` のソフトウェア Canvas 2D、640×640 RGBA。`engine.update(dt)` + `engine.render(ctx,640,640)` の JS 実行時間を計測。GPU 描画・Android 実機とは別物。
  3. **ヘッドレス Edge の JS ヒープ** (`tools/bench_memory.mjs`): 強制 GC 後の `performance.memory.usedJSHeapSize`。埋め込み 27 WebP を含むランナーページ全体であり、Android ART ヒープではない。
- 計測生データ: `measurements/java_perf.json`, `measurements/edge_perf.json`, `measurements/edge_memory.json`。マシン負荷・時刻で数値は変動する。

## 2. JVM 仮想時間負荷（Java リグ + モック描画）

| 設定 | フレーム数 | 平均 ms/frame | p50 | p95 | p99 | 最大 | 達成仮想 FPS | Lip-sync 競合 | 無効 ID | 非有限 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 30fps × 30 分 (1800s) | 54,000 | 0.00391 | 0.00270 | 0.00850 | 0.01640 | 3.3845 | 255,542 | 0 | 0 | なし |
| 60fps × 30 分 | 108,000 | 0.00186 | 0.00090 | 0.00800 | 0.00950 | 1.7616 | 539,010 | 0 | 0 | なし |
| 30fps × 2 時間 (7200s) | 216,000 | 0.00147 | 0.00120 | 0.00230 | 0.00590 | 1.9025 | 680,390 | 0 | 0 | なし |
| 60fps × 2 時間 | 432,000 | 0.00072 | 0.00060 | 0.00100 | 0.00110 | 1.7347 | 1,379,790 | 0 | 0 | なし |
| 60fps × 30 分・低電力 | 108,000 | 0.00158 | 0.00120 | 0.00230 | 0.00590 | 1.0064 | 634,139 | 0 | 0 | なし |

- 負荷内容: 53 レガシー ID を巡回（`uniqueActions: 53`）、20 感情（`uniqueEmotions: 20`）、10 ルーティン（`uniqueRoutines: 10`）、緊急、発話 ON/OFF を仮想時間上でランダム間隔に近い順序で実行。2 時間走行では 7,059 アクション・1,600 感情・800 ルーティン・266 緊急を処理。
- 出力検証: 全実行で `allFinite: true`、`invalidActions: 0`、`lipSyncConflicts: 0`（発話レベル > 0.5 かつ開口スプリング > 0.5 のとき `mouthOpenEffective < 4.75` を競合と定義）。
- フレーム間ポーズ変化量の最大 (`maxPerFramePoseDelta`): 1.518〜3.299（5 チャンネル絶対差の合計。スプリングで滑らかに追従。瞬間的なテレポートなし）。
- アクション開始レイテンシ（開始から可視閾値超過までの step 時間, 160 サンプル）: p50 0.0065ms / p95 0.0165ms / p99 0.0486ms / 平均 0.0085ms（JVM マイクロベンチであり実機の体感遅延ではない）。
- フレームあたり割当: **448.26 B/frame**（`ThreadMXBean.getThreadAllocatedBytes`、12,000 フレーム、mock Canvas）。定常状態で一時オブジェクトをほぼ作らない。
- キュー最大: 0（固定スロット構成: アクション 1 + ルーティン 1 + 緊急 1。無制限キューなし）。

## 3. ヘッドレス Edge 実 JS エンジン（仮想固定 dt・640×640）

`engine.update(1/60) + engine.render(ctx, 640, 640)` の 1 フレームあたり JS 実行時間:

| バージョン / シナリオ | 条件 | フレーム数 | 平均 ms | p50 | p95 | p99 | 最大 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Phase 2 v2 `game_coplay` | 通常 | 2,280 | 1.4395 | 1.3 | 2.2 | 3.6 | 24.6 |
| v2 `anime_coview` | 通常 | 2,400 | 1.3913 | 1.3 | 1.9 | 2.8 | 28.5 |
| v2 `study_focus` | 通常 | 2,280 | 1.3082 | 1.3 | 1.6 | 2.2 | 28.9 |
| v2 `humor_inside_joke` | 通常 | 2,040 | 1.1887 | 1.2 | 1.4 | 1.9 | 14.9 |
| v2 `game_coplay` | 低電力 | 3,600 | 1.2070 | 1.2 | 1.5 | 2.2 | 10.6 |
| v2 `humor_inside_joke` | 低電力 | 3,600 | 1.2053 | 1.2 | 1.5 | 2.3 | 10.9 |
| Phase 1 v1 `game_coplay` | 通常 | 1,800 | 1.0344 | 1.0 | 1.3 | 1.9 | 7.1 |
| v2 `anime_coview` 描画のみ | 更新抜き | 600 | 0.8668 | 0.8 | 1.2 | 1.5 | 2.1 |

- スクエア Canvas 640×640、ソフトウェアラスタ。Phase 2 は Phase 1 比で平均 **+0.17〜+0.40ms/frame**（+16〜+39%）だが、依然として 60fps 予算 16.67ms の 10% 未満。p99 は 1.9〜3.6ms。
- 最大値 14.9〜28.9ms は GC や JIT による単発スパイクで、シナリオ開始直後に発生しやすい。中央値・p95 は安定。

### 3.1 リアルタイム requestAnimationFrame ループ（約 8 秒、実ブラウザ、ソフトウェア描画）

| 実行 | 実時間 | 有効 FPS | フレーム間隔平均 | update+render 平均 | p95 | p99 | 最大 | 25ms 超フレーム |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| v2 `game_coplay` | 8,016ms | 60.0 | 16.666ms | 1.447ms | 1.8 | 2.4 | 5.9 | 0 |
| v2 `anime_coview` | 8,016ms | 60.0 | 16.666ms | 1.335ms | 1.7 | 2.0 | 2.4 | 0 |
| v1 `game_coplay` (legacy) | 8,016ms | 60.0 | 16.666ms | 1.112ms | 1.5 | 1.7 | 6.8 | 0 |

- ヘッドレス環境でも rAF は 60Hz で安定し、フレーム処理は予算内。**これはデスクトップ CPU のヘッドレス Edge の結果**であり、Android 実機の FPS ではない。

### 3.2 ライフサイクル（実 JS エンジン）

| 検査 | 結果 |
| --- | --- |
| 低電力 ON/OFF 切替後 1.0s 進行 | 時間 +0.1s（dt クランプ 0.05 × 2 回、正常進行） |
| `setPaused(true)` 中に `update(0.5)` | 時間増分 0.0000、`paused=true` |
| 再開後 `update(0.25)` | 時間 +0.05（クランプ上限、正常再開） |
| `stop()` 後 `update(0.5)` | 時間増分 0.0000、`stopped=true` |

## 4. JS ヒープ（ヘッドレス Edge、GC 後）

| バージョン | ベース | 2,400 フレーム後 | 増分 | 平均 ms/frame |
| --- | --- | --- | --- | --- |
| v2 `anime_coview` | 3.65 MB | 4.06 MB | +0.41 MB | 1.175 |
| v1 `anime_coview` (legacy) | 3.89 MB | 4.04 MB | +0.15 MB | 0.909 |

- ヒープ上限 4,192 MB、DOM ノード 12。シーンは全 27 WebP を data URL として読み込むランナーページを含む。2,400 フレーム程度では GC 後増分は 0.5MB 未満で、目立ったリークは観測されなかった。長時間（実機・数時間）のリーク検証は未実施。

## 5. デモ生成（実エンジン描画キャプチャ）

| デモ | v2 フレーム (24fps) | v2 キャプチャ時間 | legacy フレーム (12fps) | legacy キャプチャ時間 |
| --- | --- | --- | --- | --- |
| `game_coplay` (38s) | 911 | 19.6s (最終実行) | 455 | 8.9s |
| `anime_coview` (40s) | 959 | 18.8s | 479 | 8.5s |
| `study_focus` (38s) | 911 | 19.8s | 455 | 8.4s |
| `humor_inside_joke` (34s) | 815 | 15.1s | 407 | 7.4s |

- キャプチャは `toDataURL('image/jpeg', 0.9)` のエンコード + CDP 転送 + ディスク書込を含むため、実時間再生より遅い（~16〜22ms/フレーム）。デモ MP4 は事前レンダリングであり、リアルタイム性能の証拠ではない（性能は §2〜3 を参照）。
- 生成物のサイズは `demos/phase2/demo_assets_manifest.json` を参照（v2 MP4 は約 1.08〜1.24MB、GIF は約 6.0〜6.8MB、比較 MP4 は約 0.64〜0.72MB）。

## 6. APK サイズ影響

| 項目 | 値 |
| --- | --- |
| Phase 14 時点 debug APK (`9b9745e`) | 108,870,533 bytes |
| Phase 2 後 debug APK (`assembleDebug`) | **108,936,069 bytes** |
| 差分 | **+65,536 bytes (+0.0602%)** |
| SHA-256 (Phase 2 debug APK) | `c788a530af4cea3df1df2febdc633548fe8ee4f82c7a97b94bf2e988b9d582c5` |
| 追加ライブラリ / ネイティブ / 新規素材 | 0（追加依存なし、27 WebP は既存埋め込み・Java ソースのみ増加） |

- debug ビルドの比較。release ビルドは本フェーズでは未実行（署名設定・難読化の影響は未検証）。+65,536 は zip アラインメント由来の丸めを含む。
- APK 内訳の厳密な dex サイズ増分は未計測（`classes.dex` の差分分析は未実施）。

## 7. 状態・安全性の検証（性能以外）

- `RuntimeBudget` 連携（アダプタテスト）: 背景/非対話/観測一時停止/SEVERE → PAUSED、LIGHT/MODERATE/節電 → LOW_POWER、FULL → ACTIVE、同意撤回 → STOPPED、`resetSession` → ACTIVE。PAUSED/STOPPED 中は `step`・アクション・ルーティン・OCC が拒否されリグ不変。
- 無効 ID/未知ルーティン/未知感情/非 DISTILLED/重複証拠は拒否され Stats に記録、リグ不変。
- 低電力では二次運動・サッケードが減衰する一方、口パク保護は維持（`lowPowerReducesSecondaryMotionWhileKeepingLipSync`）。

## 8. 再現

`REPRODUCE.md` の §3〜§5 を参照。主要コマンド:

```powershell
# JVM 性能ハーネス
javac -encoding UTF-8 -d $env:TEMP\anim_perf_classes (Get-ChildItem engawa\app\src\main\java\dev\engawa\anim\*.java).FullName character-animation-engine\perf\CharacterAnimationPerf.java
java -cp $env:TEMP\anim_perf_classes dev.engawa.anim.perf.CharacterAnimationPerf character-animation-engine\measurements\java_perf.json

# ヘッドレス Edge 性能・メモリ（character-animation-engine で実行）
node tools\bench_runtime.mjs
node tools\bench_memory.mjs
```

## 9. 未検証・残課題

- **Android 実機での FPS・フレーム時間・発熱・電池・メモリ（ART）・タッチ応答・起動時間はすべて未検証**。
- release APK のサイズ・署名・最適化は未検証。
- 長時間（数時間）ブラウザ連続稼働のヒープ安定性は未検証。
- 実機での描画品質（Canvas 実装差、WebP デコード、ハードウェアアクセラレーション）は未検証。
