# Phase 14 統合ハンドオフ (独立アダプタ + 段階フラグ)

対象の Phase 14 統合ブランチ `integration/phase14-unified-companion` は `9b9745e96f0a9539ba8987e569b0092eb11f888f` のまま **一切変更していない**。本ブランチ `feature/character-animation-engine-v2` は Phase 14 を土台に、新エンジンを「既定 OFF・デバッグ限定・独立アダプタ」でのみ接続する。製品の既定描画経路 (`MuseOverlay` / `WebpMascot` / `CharacterPack`) は変更していない。

## 1. 追加ファイル（すべて本ブランチの新規）

| パス | 役割 | 可視性 |
| --- | --- | --- |
| `engawa/app/src/main/java/dev/muse/plus/CharacterAnimationFlags.java` | ステージドフラグ解決（LEGACY/V2、サブフラグ 3 種） | package-private |
| `engawa/app/src/main/java/dev/muse/plus/CharacterAnimationPhase14Adapter.java` | Phase 14 各モジュール ↔ Java リグの接続 | package-private |
| `engawa/app/src/main/java/dev/engawa/anim/*.java` | Phase 1 Java エンジン移設 + Phase 2 拡張（`EmotionDynamics`, `HumorRoutines`, `MotionHash` 新規） | public（app 内） |
| `engawa/app/src/test/java/dev/engawa/anim/*Test.java` | 31 テスト（Rig 14, Emotion 6, Humor 6, Renderer 5） | test |
| `engawa/app/src/test/java/dev/muse/plus/CharacterAnimationPhase14AdapterTest.java` | 10 テスト | test |

- **変更なし**: `MuseOverlay.java`, `WebpMascot.java`, `CharacterPack.java`, `MascotTrack.java`, `EmbodiedBody.java`, `BodyEvidenceGate.java`, `EmbodiedReactionScheduler.java`, `SpontaneousEmbodiedBridge.java`, `RuntimeBudget.java`, `OccAppraisal.java`, `Voice.java`, `ItakoVoice.java`, `AutonomyPersona.java`, `SpontaneousSpeechGate.java`、および Phase 14 の他ファイル・リソース・Gradle 設定。
- 現時点でアダプタを呼ぶ製品コードはない（テストからのみ参照）。したがって製品ビルドの動作は Phase 14 と同一で、既存 623 テスト + 新規 41 テスト = 664 テストが全通過する。

## 2. ステージドロールアウトとロールバック

### 2.1 フラグ

| プリファレンスキー | 既定 | 役割 |
| --- | --- | --- |
| `characterAnimationV2` | `false` | マスタースイッチ。`BuildConfig.DEBUG && pref` のときだけ `Mode.V2`。release ビルドでは常に `LEGACY` |
| `characterAnimationLayeredMotion` | `false` | アクションを Phase 2 層別リグ（エンベロープ・variation・アフターグロー）で駆動。OFF なら Phase 1 `Action53Bridge.apply` 経路 |
| `characterAnimationEmotionDynamics` | `false` | `OccAppraisal.Reading` の数値 OCC 写像による感情エピソードを有効化 |
| `characterAnimationHumor` | `false` | 非言語ユーモアルーティン (`onHumorRoutine`) を有効化 |

`CharacterAnimationFlags.resolve(debugBuild, masterPref)` は純関数。release では masterPref が true でも `LEGACY` を返す（フェイルクローズ）。

### 2.2 推奨ステージ

| ステージ | フラグ | 有効になるもの | 前提条件 / 検証 |
| --- | --- | --- | --- |
| 0: 現行 (既定) | すべて OFF / release | なし（アダプタは不活性、`lifecycle=STOPPED`） | 現在の製品と同一。ロールバック先 |
| 1: アダプタ試運転 | debug + V2 のみ | アダプタが `EmbodiedBody` のアクティブクリップを観測し、Phase 1 ブリッジ経路でリグに反映（`layered=false`） | **まずホスト描画の接続が必要**（§4）。実機でアクション ID と見た目を確認 |
| 2: 層別モーション | + layeredMotion | アクション 54 定義が `triggerAction53` のエンベロープ + variation + アフターグローで動く | 実機で遷移・割り込み・低電力を確認 |
| 3: 感情ダイナミクス | + emotionDynamics | `applyOcc` が `OccAppraisal.Reading` を時間エピソードへ写像 | 既存 `OccAppraisal` 呼び出し箇所へ `applyOcc` を接続。Reading は不変 |
| 4: ユーモア | + humor | `onHumorRoutine` が 10 ルーティンを再生可能 | 発話/間との同期ルールを実機で調整 |

- **ロールバック**: `characterAnimationV2=false` にする（または release を配布する）だけで即座に LEGACY。永続データ・DB マイグレーション・署名変更はない。リグ状態はメモリ内のみ。
- 各サブフラグ OFF 時の挙動はテスト済み（`applyOcc`/`onHumorRoutine` は `false` を返しリグ不変、`layered` OFF では `legacyBridgeActions` が増える）。

## 3. アダプタ API 契約

```java
CharacterAnimationPhase14Adapter a = CharacterAnimationPhase14Adapter.forStore(store);
```

| メソッド | 受理条件 | 拒否時 | 効果 |
| --- | --- | --- | --- |
| `onEmbodiedAction(actionId, nowMs, variation)` | フラグ ON、ACTIVE/LOW_POWER、`Action53Bridge.ACTIONS` に存在 | `actionsRejected++`、リグ不変 | layered ON: `rig.triggerAction53`。OFF: `Action53Bridge.apply` + `legacyBridgeActions++` |
| `syncEmbodiedBody(body, nowMs)` | フラグ ON、body 非 null、STOPPED でない | 何もしない | `body.snapshot(nowMs).activeId()` が前回と異なり空でなければ `onEmbodiedAction` |
| `offerScheduledReaction(outcome, scheduled, gate, nowMs)` | 受理可能、outcome が `DISTILLED` かつ `shouldEmbodySilently()`、clip が既知、`gate.contains` が false | 拒否 or `duplicates++` | `SpontaneousEmbodiedBridge.evidenceId(hint, nowMs)` をゲートに `markAttempt` → `onEmbodiedAction` → `commit` |
| `applyOcc(reading, nowMs)` | 受理可能、`emotionDynamics` ON、reading 非 null | `false`、リグ不変 | `rig.triggerEmotionFromOcc(...)` 数値のみ使用。`occUpdates++` |
| `setLipSync(speaking, mouthAsset, lipSyncEnabled, nowMs)` | フラグ ON かつ ACTIVE/LOW_POWER | 口パク 0 | `talk_large`→0.9、`talk_small`→0.55、その他→0.75。OFF/停止/一時停止時は 0 |
| `onHumorRoutine(routineId, amplitude, variation)` | 受理可能、`humor` ON、既知ルーティン | `false`、リグ不変 | `rig.playHumorRoutine`、`routines++` |
| `triggerEmergency(style, power, durationSec, recoverySec)` | 受理可能 | `false` | 緊急レイヤー起動（ルーティン・アクションをキャンセル）、`emergencies++` |
| `applyRuntimeBudget(outputs, interactive, background, consent)` | 常に呼び出し可 | — | §3.1 のライフサイクル遷移 |
| `stop()` / `resetSession()` | — | — | 停止（STOPPED）/ 新規セッション（ACTIVE, リグ初期化） |
| `step(dtSec)` | 受理可能（ACTIVE/LOW_POWER） | `false` | リグを進める。PAUSED/STOPPED では進めない |

### 3.1 `applyRuntimeBudget` 遷移規則

1. フラグ OFF → `STOPPED`（`stops++`）
2. `consent == false` → `stop()`（`stops++`、同意撤回・ワイプ）
3. `outputs == null || background || !interactive || outputs.observationPaused() || outputs.tier() == SEVERE` → `PAUSED`（`rig.setPaused(true)`、口パク 0。PAUSED への新規遷移で `pauses++`）
4. `tier == LIGHT || tier == MODERATE || outputs.conserveBattery()` → `LOW_POWER`（`rig.setLowPower(true)`、`setPaused(false)`）
5. それ以外 → `ACTIVE`（`lowPower=false`）。PAUSED/LOW_POWER から ACTIVE/LOW_POWER への復帰で `resumes++`

- `Stats` は `actionsAccepted, actionsRejected, duplicates, routines, emergencies, occUpdates, lipsyncFrames, pauses, resumes, stops, legacyBridgeActions` を copy で返す診断用。
- 拒否はすべて fail-closed で、リグ状態・進行中モーションを変更しない（テストで確認）。

## 4. ホスト側の接続点（Phase 15 以降の実装者向け）

アダプタは「状態機械 + 変換」のみで、描画とフレーム駆動はホストが行う必要がある。以下は想定配線であり、本ブランチでは未実施。

1. **生成**: `CharacterAnimationPhase14Adapter.forStore(store)` を既存の身体/反応ブリッジ生成箇所で 1 個保持。
2. **フレーム駆動**: 既存の描画フレームで `if (adapter.step(dtSec)) { /* rig を描画 */ }`。
3. **アクション観測**: `EmbodiedBody` のスナップショット取得箇所で `adapter.syncEmbodiedBody(body, nowMs)`、またはクリップ開始時に `onEmbodiedAction(id, nowMs, variation)`。
4. **DISTILLED 無言反応**: `SpontaneousEmbodiedBridge` 相当の経路で、`SpontaneousSpeechGate.Outcome` が `DISTILLED / SILENT_EMBODIED` のとき `adapter.offerScheduledReaction(outcome, scheduled, bodyEvidenceGate, nowMs)`。証拠 ID は `SpontaneousEmbodiedBridge.evidenceId` と同一規則なので二重発火しない。
5. **OCC 感情**: `OccAppraisal.Reading` を生成している箇所で `if (adapter.emotionEnabled()) adapter.applyOcc(reading, nowMs);`（Reading は不変）。
6. **口パク**: `Voice.mouth` / `ItakoVoice.mouth` の値（`talk_small` / `talk_large` / 空）を `adapter.setLipSync(speaking, mouth, lipSyncEnabled, nowMs)` に渡す。
7. **ランタイム予算**: 既存の `RuntimeBudget.Outputs` と `interactive / background / consent` を `applyRuntimeBudget` へ。画面 OFF・背景・同意撤回・stop の既存呼び出し箇所にフック。
8. **描画**: 新エンジンを有効にする場合のみ、`EngawaCharacterRenderer.render(canvasAdapter, adapter.rig(), w, h)` を `android.graphics.Canvas` 実装の `CanvasAdapter` で呼ぶ。`MuseOverlay`/`WebpMascot` の既存描画はフラグ OFF 時にそのまま使う。段階 1 では従来描画のままでもリグのテレメトリ検証は可能。
9. **UI**: フラグはデバッグ設定画面等から `store.prefs` に書き込む想定。release では解決結果が常に LEGACY。ユーザー向け説明と同意（画面観察・音声・低電力制御）を既存ポリシーに従って維持。

### 4.1 描画に必要なリグ出力

`CharacterRigState` の公開フィールド/getter: `styleTargetVector[13]` と `styleSprings[i].value`、`effectiveBlink()`、`mouthOpenEffective()` / `mouthWidthEffective()`、`gazeOffsetX/Y.value`、`browLiftOffset/browAngleOffset.value`、`earMood.value`、`hairSway/hairBounce/ribbonSway/ribbonBounce.value`、`bodySwayX/bodyBobY/bodyTilt/headTurnX/headNodY.value`、`stageX/stageY/stageScale.value`、`activeAction`、`actionPhase()`、`afterglowValue()`、`humorPhase()`、`currentRoutineId()`、`emergencyActive()`、`recoveryValue()`、`emotionPhase()`、`emotionWeight()`、`lipsyncProtected()`、`reactionScale`。

## 5. テスト（新規 41 件の内訳）

- `CharacterRigStateTest` 14: カタログ不変（27/54/レガシー 53 ID）、スプリング収束、感情強度、8 チャンネル独立、アクション層、未知アクション、視線先行、自然瞬き、口パク保護、緊急割り込み、舞台クランプ、低電力、一時停止/停止/リセット、全 20 感情 + 10 ルーティン。
- `EmotionDynamicsTest` 6: 20 シナリオ、6 フェーズ、強度/時間クランプ、OCC 写像、残差と振幅変調、全完走。
- `HumorRoutinesTest` 6: 10 ルーティン、pre/during/post、振幅、variation、未知拒否、優先度/緊急。
- `EngawaCharacterRendererTest` 5: 基本描画、舞台変換、瞬き/口パク描画、54 アクション、低電力/二次運動。
- `CharacterAnimationPhase14AdapterTest` 10: フラグ既定 LEGACY、不活性アダプタ、53 レガシー ID 受理/未知・停止拒否、層別 vs ブリッジ、DISTILLED スケジューラ + 証拠ゲート、EmbodiedBody 同期、OCC フラグと不変性、口パク、RuntimeBudget ライフサイクル、ユーモア + 緊急。

実行結果: `:app:testDebugUnitTest` = **664 tests / 0 failures / 0 errors / 0 skipped**（既存 623 + 新規 41）。`:app:lintDebug` = **0 errors / 40 warnings**（Phase 14 と同数）。`:app:assembleDebug` 成功。詳細は `PROGRESS.md`。

## 6. 残作業・リスク

- 実機検証（表示・フレーム時間・熱・電池・タッチ・Canvas 描画）は未実施。Phase 15 で必須。
- `MuseOverlay`/`WebpMascot` への実配線と `CanvasAdapter` の Android Canvas 実装は未着手。
- release ビルド・署名・リリース APK 検証は未実施。
- ルーティンと実会話音声の同期、ユーザー適応（表情の好み・強度）、A11y（動きを減らす設定）は未実装。
- OCC 写像・20 感情の自然さは著者設計のヒューリスティックで、実ユーザー評価は未実施。
- 手・腕・小道具の非言語ジェスチャーは新規原画が必要（`HUMOR_ROUTINES.needsNewArt`）。
- 既存 Phase 1 研究の `renderer.patch`（`MascotTrack`/`WebpMascot` の既知不具合修正）は未適用のまま。本ブランチのスコープ外。
