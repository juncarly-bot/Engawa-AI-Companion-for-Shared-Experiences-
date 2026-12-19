# 非言語ユーモア・ツッコミ レポート

## 1. 目的と範囲

Phase 2 では、発話に頼らずに「間・呆れ・ツッコミ・照れ笑い・内輪ネタの微笑み」を表現する **10 の非言語ルーティン (`HUMOR_ROUTINES`)** を追加した。既存の 27 表情スタイルと身体・視線・眉・耳のチャンネルだけを時間順に組み合わせ、**新規原画は 0 点**。手・腕・小道具・漫画記号が必要な要素は `needsNewArt` に明記して未実装のままにしている。

- JS: `HUMOR_ROUTINES` + `_routineLayer` + `playHumorRoutine(routineId, amplitude, variation)`（`engine.js`）
- Java: `HumorRoutines.java` + `CharacterRigState.playHumorRoutine(...)`
- アダプタ: `CharacterAnimationPhase14Adapter.onHumorRoutine(...)`（`characterAnimationHumor` サブフラグ ON 時のみ受理）

## 2. ルーティン一覧（pre / during / post）

| ID | ラベル | pre | during | post | 合計 | 使用スタイル | ステップ数 | 新規原画が必要な要素 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `side_glance_pause` | 一瞬の沈黙からの横目 | 450ms | 650ms | 550ms | 1.65s | idle, smug, relaxed | 3 | 腰に手/人差し指を立てる腕ポーズ、「…」吹き出し |
| `exasperated_shake` | 呆れた顔と小さな首振り | 200ms | 950ms | 750ms | 1.90s | pout, relaxed | 5 | 肩をすくめる、ため息マーク |
| `frozen_fail` | 予想外の失敗で固まる | 80ms | 620ms | 750ms | 1.45s | surprise, worry | 2 | 全身の硬直ポーズ、ガーン背景 |
| `look_away_laugh` | 視線を外してから笑う | 350ms | 900ms | 750ms | 2.00s | shy, smug, laugh, happy | 4 | 口元を隠す手、肩を揺らす腕 |
| `idea_spark` | 思いついた瞬間に表情が変わる | 120ms | 400ms | 480ms | 1.00s | surprise_mild, happy | 2 | 電球アイコン、指を鳴らす手 |
| `smug_pride` | 得意げな表情 | 200ms | 850ms | 750ms | 1.80s | smug, relaxed | 2 | 腕組み、胸を張る全身ポーズ |
| `wry_chuckle` | 冗談を言った後の含み笑い | 150ms | 800ms | 650ms | 1.60s | smug, laugh, happy | 3 | 肩を震わせる腕、口元を隠す手 |
| `silent_tsukkomi` | 言葉を使わないツッコミ | 220ms | 780ms | 650ms | 1.65s | pout, relaxed | 5 | 手刀ツッコミ、指差し、呆れマーク |
| `awkward_pause` | 予想が外れた際の気まずさ | 250ms | 950ms | 800ms | 2.00s | confused, worry, shy | 3 | 後ろ頭を掻く手、冷や汗マーク |
| `inside_joke_smile` | 内輪ネタを思い出したような微笑み | 300ms | 950ms | 850ms | 2.10s | relaxed, happy | 3 | くすっと笑う口元を隠す手 |

（`pre + during + post` は `post` 終了時刻と一致。カタログ時刻は `local = 経過秒 / timeScale`。）

## 3. 時間構造とエンベロープ

- 各ルーティンは `pre`（溜め）/ `during`（主動作）/ `post`（余韻・表情の戻り）の 3 区間を持ち、実行中はテレメトリ `routinePhase` が `pre` / `during` / `post` を返す。
- 各ステップは `{t0, t1, style, stylePower, amplitude, gazeX, gazeY, browLift, browAngle, tilt, turn, nod, sway, bob, ear}` を持ち、区間内で `smoothstep` のフェードイン/アウト（最大 0.10s）を掛けたパルスを生成する。
- **style の合成**: 重なっているステップの style を `pulse * stylePower * amplitude` で加重平均し、influence は `clamp(totalWeight, 0, 0.95)`。感情スタイルより優先（priority 55 > 50）だが、緊急（100）にはキャンセルされる。
- **身体オフセット**: 各ステップの gaze/brow/tilt/turn/nod/sway/bob/ear をパルス加算。ルーティン進行中はアクション層の身体オフセットを抑制する（`action && !routineActive` の規則）。
- **振幅**: `playHumorRoutine(id, amplitude)` の `amplitude` は概ね 0.4〜1.15 を想定（テストは 0.5 と 1.1 で比較）。振幅を下げると身体オフセットと style 寄与が比例して縮む。
- **バリエーション**: アクションと同じ FNV-1a ベースの `variation` で `sideBias` / `tiltBias` が決まり、同じ ID でも実行ごとにわずかに揺れるが、同じ `variation` なら完全に再現可能。

## 4. 優先度と割り込み

| 状況 | 挙動 |
| --- | --- |
| ルーティン実行中に通常アクション開始 | ルーティンが優先。アクションの身体オフセットは抑制されるが、アクション状態自体は保持 |
| ルーティン実行中に `playHumorRoutine` を再呼び出し | 新しいルーティンで置き換え（前の状態は破棄） |
| 緊急 (`triggerEmergency`) | ルーティンを即キャンセル（`routineState = null`, `humorPhase = 'none'`）し、アクションも解除。緊急の回復後に通常状態へ戻る |
| 一時停止 / 停止 | 時間凍結。停止時はルーティンを含む層をクリア |
| 低電力 | ルーティンは動作を継続（二次運動・サッケードのみ減衰） |
| アダプタで `humor` サブフラグ OFF | `onHumorRoutine` は `false` を返しリグ不変 |

## 5. デモ D「ユーモア・内輪ネタ」での使われ方

`demos/phase2/humor_inside_joke_v2.mp4`（34 秒、24fps 実エンジン描画）:

| 時刻 | 出来事 |
| --- | --- |
| 0–4.5s | ユーザーの失敗。4.2s に emergency `surprise`、4.5s に `side_glance_pause` を開始 |
| 7.5–12.5s | `exasperated` 感情 + 7.8s `exasperated_shake`（呆れ顔 + 小さな首振り） |
| 12.5–17.5s | `exasperated` 感情 + 12.7s `silent_tsukkomi`（言葉なしのツッコミ）+ 13.0s `head_shake` アクション |
| 17.5–24s | 17.5s `look_away_laugh`（照れ笑い）、18.2s `joy_big`、18.6s `laugh_shoulder` |
| 24–29s | 24.0s `joy_small`、24.2s `inside_joke_smile`、27.0s `wry_chuckle` |
| 29–34s | `relaxed` に戻り、`emotional_silence`、舞台配置イベント（31.5s） |

比較用 `humor_inside_joke_legacy.mp4` は Phase 1 エンジンに同じイベントを「対応する単一アクション/表情」へ写像して駆動したもの。旧エンジンでは pre/during/post の段階やルーティン優先が存在しないため、同じ箇所でも動きの持続と重なりが異なる。`humor_inside_joke_compare.png` で 6 時点の並置を確認できる。

## 6. テストと検証

- **`HumorRoutinesTest` (Java, 6/6 pass)**
  1. `tenRoutinesExistWithPreDuringPostAndNewArtNotes` — 10 件、正の pre/during/post、`needsNewArt` 必須
  2. `allTenRoutinesReachPreDuringPostThenClear` — 全ルーティンが pre→during→post→none を通過
  3. `amplitudeScalesBodyOffsetsForRestrainedAndExaggerated` — 振幅で身体オフセットが比例
  4. `variationIsDeterministicAndChangesLayering` — 同一 variation 再現・異なる variation で変化
  5. `unknownRoutineIsRejectedWithoutDisturbingActiveRoutine` — 未知 ID は拒否され進行中ルーティン不変
  6. `routineTakesPriorityOverPostureActionAndEmergencyCancelsRoutine` — 優先度と緊急キャンセル
- **`CharacterAnimationPhase14AdapterTest.humorRoutineAdapterRequiresHumorFlagAndEmergencyCancelsRoutine`** — フラグ OFF 拒否・ON 受理・Stats 加算・緊急キャンセル。
- **JS (`tests/engine_v2.test.mjs`)** — 全 10 ルーティン起動と 54 動作の連続起動、緊急によるキャンセルを確認（12/12 pass の一部）。
- **JVM 長期負荷** — 30 分で 200 回、2 時間で 800 回のルーティンをランダム起動し、すべて受理・出力有限・範囲内。リグ単体で `lipSyncConflicts=0`。

## 7. 未解決・限界

- 新規原画が必要な手・腕・小道具・漫画記号は **未実装**（本フェーズの制約: 新規アセットなし）。現状は顔・視線・眉・耳・身体・髪の動きによる「動きの含み」であり、大きな笑いの全身アクションや手刀ツッコミの視覚的説得力は限定的。
- 自然さ・面白さの人間評価は行っていない（被験者評価 0 件）。テストは仕様・境界・優先度の確認に留まる。
- 実機での見え方（表情 WebP と身体変換の合成、フレームレート）は未検証。
- ルーティンは発話音声と独立して時間駆動されるため、実際の会話音声の間（ま）に同期する仕組みは Phase 15 以降の課題（現状はシナリオ側の時刻で同期）。
