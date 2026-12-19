# Phase 2 アニメーションアーキテクチャ

## 1. 全体像

Phase 2 は **既存の 27 表情 × 13 値スタイルベクトルと 54 動作定義（53 レガシー ID + `sad_extra`）を維持したまま**、時間方向のダイナミクスと層別合成を追加した。実装は 2 系統あり、同じカタログ・同じ設計を共有する。

```
                       ┌──────────────────────────────────────────────────────────┐
                       │ カタログ（JS / Java で同一定義）                          │
                       │  STYLES 27 / ACTIONS_53 54 / EMOTION_SPECS 20            │
                       │  HUMOR_ROUTINES 10 / DEMO_SCENARIOS 4 / PRIORITY         │
                       └──────────────────────────────────────────────────────────┘
                                            │
        ┌───────────────────────────────────┴────────────────────────────────────┐
        │                                                                        │
┌───────▼────────────────────────────┐                     ┌─────────────────────▼──────────────────┐
│ JS: character-animation-engine/    │                     │ Java: engawa/app/src/main/java/        │
│   engine.js (単体 HTML 埋込)       │                     │   dev/engawa/anim/ + dev/muse/plus/    │
│   - CharacterAnimationEngine       │                     │   - CharacterRigState（状態＋層合成）   │
│   - EmotionDynamics                │                     │   - EmotionDynamics                    │
│   - Spring                         │                     │   - HumorRoutines / MotionHash         │
│   - Canvas2D 描画 (27 WebP)        │                     │   - EngawaCharacterRenderer            │
│                                    │                     │     (CanvasAdapter 経由・画像非依存)   │
│ 実描画: ヘッドレス Edge で検証     │                     │ 実描画: JVM 上でモック Canvas 検証      │
│ デモ: demos/phase2/ の 4 本        │                     │ Phase 14 アダプタ: CharacterAnimation- │
└────────────────────────────────────┘                     │  Phase14Adapter + CharacterAnimation-  │
                                                           │  Flags（既定 LEGACY・デバッグ限定）    │
                                                           └────────────────────────────────────────┘
```

- **JS エンジン** (`engine.js`): ブラウザ単体 HTML (`Engawa-Animation-Engine.html`) とデモランナー (`demos/phase2/runner.html`) が使う。描画は Canvas 2D で、埋め込み 27 WebP をそのまま参照する。
- **Java エンジン** (`dev.engawa.anim.*`): 製品アプリの `app` モジュール内へ移設した正規コピー。`android.graphics` に直接依存せず `CanvasAdapter` 越しに描画するため JVM 単体テスト可能。**製品レンダラー (`MuseOverlay` / `WebpMascot` / `CharacterPack`) からはまだ呼ばれていない**。
- **Phase 14 アダプタ** (`dev.muse.plus.CharacterAnimationPhase14Adapter`): 既存の Phase 14 モジュール群と Java リグを接続する独立クラス。フラグは既定 OFF。

## 2. 更新パイプライン (`CharacterAnimationEngine.update(dt)` / `CharacterRigState.step(dt)`)

1. **ライフサイクル**: `paused` / `stopped` なら即 return。`dt` はクランプ（JS: 0.001〜0.05 秒、Java: 上限 0.05 秒等）。
2. **シナリオ進行**（JS のみ）: シーン・字幕・イベント時刻を適用し、行の `talk` から決定的な口パク包絡を `setTalkLevel` へ供給。末尾でシームレスに先頭へループ。
3. **感情ダイナミクス**: `EmotionDynamics.step(dt)` で残差を指数減衰。進行中エピソードは `evaluate(time)` で 6 フェーズの重み・スタイル・姿勢オフセットを算出し、完了時は `idle` 基準へ復帰。
4. **層エンベロープ**:
   - 緊急 (`EMERGENCY`, 優先度 100): 高速立ち上げ（0.055s + easeOutCubic）、保持、解放 0.28s、回復。発動時にルーティンとアクションをキャンセル。
   - ルーティン (`ROUTINE`, 55): カタログ時刻 `local = t / timeScale` で pre/during/post を判定。各ステップの style 寄与と身体/視線/眉/耳オフセットを合成。
   - アクション (`ACTION`, 40): `MotionHash` によるバリエーション（振幅・時間スケール・左右/傾きバイアス）付きで attack/hold/release エンベロープを計算し、アフターグロー（二乗コサイン減衰）を残す。
   - 感情 (`EMOTION`, 50): スタイルベクトル + 動的エピソード時のみ姿勢アクセント。
5. **スタイル目標合成**: `idle + (style - idle) * emotionPower` にルーティンの加重スタイルベクトルを合成し、緊急時は緊急スタイルへ `styleWeight` で lerp。13 本の `styleSprings` をステップ。
6. **身体オフセット適用**: 層の優先度で `combined` を決め、外部から直接設定された `.target` を保存しつつ加算（`applyLayer`）。範囲はチャンネル別にクランプ（例: 身体揺れ ±18、視線 ±9、眉 ±8/±12）。
7. **サッケード**: タイマーで微小視線を更新（低電力時は 0.55 倍）。
8. **口パク**: `talkLevel` を `talkOpen` スプリングへ。発話中は `mouthOpenEffective = max(rawH, speech*9.5)` で開口を保護。
9. **身体・頭**: 各スプリングをステップ。
10. **二次運動**: 髪・リボンのばねを速度結合 + 微風で駆動（低電力時は振幅 0.55 倍）。
11. **舞台**: `stageX/Y/Scale` スプリング。
12. **瞬き**: シード付き不等間隔 + 二重瞬き。緊急時は 0.28 秒抑制。
13. **テレメトリ** (`getTelemetry`) / Java の公開フィールドと getter 群。

## 3. 優先度と合成規則

| 層 | 優先度 | スタイルへの寄与 | 身体オフセットへの寄与 | 他層との関係 |
| --- | --- | --- | --- | --- |
| EMERGENCY | 100 | 緊急スタイルへ `styleWeight` で lerp（最大 1.0） | 緊急オフセットで置換 | ルーティン・アクションをキャンセル。回復フェーズ後に通常へ戻る |
| ROUTINE | 55 | 加重平均スタイル（influence ≤ 0.95） | アクションに優先して加算 | バースト中はアクション姿勢オフセットを抑制（`action && !routineActive`） |
| EMOTION | 50 | 13 値スタイル目標と動的姿勢アクセント | `intensity * posture` | 手動感情 (`setEmotion`) は身体を動かさない互換モード |
| ACTION | 40 | 開始/終了時の感情ブレンド（withEmotion） | attack/hold/release 包絡 + variation | ルーティン進行中は身体寄与を抑制 |
| AMBIENT | 10 | なし | 微風・サッケード・瞬き・二次運動 | 低電力で減衰 |

- 実行時キューは「アクション 1 スロット + ルーティン 1 スロット + 緊急 1 スロット」の固定構成で、無制限キューを持たない（`queueMax: 0` は別キューの不存在を表す）。
- 同じアクション ID でも `variation`（省略時は内部カウンタ）と FNV-1a ハッシュで振幅・時間・左右バイアスが決まり、乱数を使わないため再現可能。

## 4. 感情→動作の時間モデル

20 の `EmotionSpec` は `attack, peak, sustain, release, afterglow`（秒）、`style, stylePower`、`valence, arousal, family`、`posture {sway,bob,tilt,turn,nod,ear,gazeX,gazeY,browLift,browAngle}` を持つ。

- エンベロープ:
  - onset: `easeOutCubic(local / attack)`
  - peak: 1.0
  - sustain: `lerp(1.0, 0.82, smoothstep(u))`
  - release: `lerp(0.82, afterglowLevel, smoothstep(u))`
  - afterglow: `afterglowLevel * (1 - smoothstep(u))`
  - 完了後: baseline
- スケール: `intensityScale ∈ [1.0 相当 0.05, 1.5]`、`durationScale ∈ [0.25, 3.0]`（無効値は既定値・クランプ）。
- 残差: `positive / negative / tension / surprise / calm` を `exp(-dt/τ)` で減衰（τ = 10/12/9/5/14 秒）。直近の反応スケール `reactionScale ∈ [0.65, 1.25]` を次動作の振幅に反映。
- 数値 OCC インターフェース: `OccAppraisal.Reading` の数値のみを読み、18 通りの検証ベクトルで分岐順が決定的であることを JS テストで確認（Java も同順）。

## 5. 口パク保護

発話中（`speech > 0.02`）は `mouthOpenEffective = max(rawH, speech * 9.5)` とし、感情スタイルが開口を閉じようとしても最低開口を確保する。`lipsyncProtected = speaking && speech > 0.02`。発話終了後はスプリングが 0 に戻り通常の表情口へ復帰する。Java テスト (`lipSyncMouthProtectedDuringEmotionChangesAndEmergency`, `lipsyncBridgeProtectsMouthAndHonorsDisableFlag`) と JS テスト、JVM 性能テスト 0 コンフリクトで確認。

## 6. 描画

- **JS**: Canvas 2D。27 WebP を埋め込み、`safe` 顔パスでクリップした顔領域、笑い/発話口、眉クリップ、髪マスク、左ガード、二次運動の髪・リボン変位、瞬きレイヤー、身体/頭/舞台変換を描く。複数の `Path2D` をクリップ/ストロークに使用。
- **Java**: `EngawaCharacterRenderer.render(CanvasAdapter, CharacterRigState, width, height)`。`save/restore/translate/rotate/scale/drawBitmapRegion/fillOval/strokeQuad` の 8 種の呼び出しに変換し、アセットキーは `idle` 等の文字列で渡す。`android.graphics.Canvas` 実装は Phase 15 で `CanvasAdapter` を実装するだけ。
- **テクスチャ注記**: 発話口・笑顔口などの口形状はプロシージャル描画（`fillOval`/`strokeQuad`/パス）。既存 27 スタイルの口形状を完全に再現するものではなく、Phase 1 由来の近似を継承している。

## 7. ファイル構成

| パス | 役割 |
| --- | --- |
| `character-animation-engine/engine.js` | JS エンジン本体（カタログ、EmotionDynamics、CharacterAnimationEngine、描画） |
| `character-animation-engine/legacy/engine_v1.js` | Phase 1 `6cfc0c4` の `engine.js`（`EngawaEngineV1` として保存、比較専用） |
| `character-animation-engine/template.html`, `build.py` | 単体 HTML テンプレートとビルド（27 アセット埋込） |
| `character-animation-engine/demo_runner_template.html`, `build_demo_runner.py` | 4 シナリオを旧/新両エンジンで動かすデモランナー |
| `character-animation-engine/tools/*` | ヘッドレス Edge キャプチャ、エンコード、性能/メモリ計測 |
| `character-animation-engine/tests/*` | JS 回帰テスト 12 件、単体 HTML の UI スモーク |
| `character-animation-engine/demos/phase2/*` | 実エンジン描画の MP4/GIF/コンタクトシート/イベント/透過 PNG |
| `character-animation-engine/measurements/*` | 性能・メモリ・カタログの計測結果 |
| `character-animation-engine/perf/CharacterAnimationPerf.java` | JVM 性能ハーネス |
| `engawa/app/src/main/java/dev/engawa/anim/CharacterRigState.java` | Java リグ状態、層合成、スプリング、瞬き、口パク保護 |
| `.../EmotionDynamics.java` | 20 感情シナリオ、6 フェーズ、残差、OCC 写像 |
| `.../HumorRoutines.java` | 10 ルーティン定義 |
| `.../MotionHash.java` | FNV ハッシュ、バリエーション、アクション・エンベロープ |
| `.../Action53Bridge.java` | 54 動作定義、`LEGACY_53_IDS`（53）、Phase 1 適用経路 |
| `.../EngawaCharacterRenderer.java`, `CanvasAdapter.java` | プラットフォーム非依存描画 |
| `engawa/app/src/main/java/dev/muse/plus/CharacterAnimationFlags.java` | ステージドフラグ（既定 LEGACY、デバッグ限定） |
| `engawa/app/src/main/java/dev/muse/plus/CharacterAnimationPhase14Adapter.java` | Phase 14 接続アダプタ |

## 8. JS と Java の関係（正直な差分）

- カタログ値（27 スタイル、54 動作、20 感情、10 ルーティン、優先度、OCC 分岐順、アクション/感情の式）は両言語で一致させている。
- ただし両者の一致は **それぞれの単体テストと同一テストベクトルによる確認** であり、全フレームの数値完全一致を保証するクロス言語パリティ試験は行っていない。
- Java は JS の描画（Canvas パス）を持たず、`CanvasAdapter` 呼び出しに抽象化している。JS はシナリオ・字幕・Canvas 描画を持つ。Java の `CharacterRigState` には `EngawaCharacterRenderer` 用の描画座標変換がある。
- Java の時間刻み上限は 0.05 秒、JS は 0.001〜0.05 秒。Java の `step` は `paused/stopped` で凍結する。
- 既知の未検証: Android 実機での Java 描画と JS プレビューの見た目一致は未確認。

## 9. ライフサイクル

| 状態 | 動作 | 遷移元 |
| --- | --- | --- |
| ACTIVE | 全層動作、通常速度 | 初期状態、LOW_POWER/PAUSED からの復帰 |
| LOW_POWER | 二次運動・サッケード減衰、リグは継続 | `RuntimeBudget` Tier LIGHT/MODERATE または節電 |
| PAUSED | 時間凍結、口パク 0 | 背景、非対話、観察一時停止、SEVERE、熱制限 |
| STOPPED | 時間凍結、層クリア、口パク 0 | 同意撤回、明示 stop、フラグ OFF |

アダプタの `applyRuntimeBudget` は `consent=false` で即 STOPPED、`background || !interactive || observationPaused || SEVERE` で PAUSED、`LIGHT/MODERATE/conserveBattery` で LOW_POWER、それ以外は ACTIVE。`resetSession()` で STOPPED から ACTIVE へ新規セッション開始。
