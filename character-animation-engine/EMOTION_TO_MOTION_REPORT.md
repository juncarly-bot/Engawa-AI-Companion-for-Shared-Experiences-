# 感情→動作 レポート (Temporal Emotion-to-Motion)

## 1. 何を変えたか

Phase 1 の感情は「`emotion = 'happy'`, `power = 0.9` を入れると即座にスタイル目標が変わる」静的な切替だった。Phase 2 では **20 の感情シナリオ (`EMOTION_SPECS`)** を定義し、1 回の感情イベントが時間方向に

`onset（立ち上がり） → peak（ピーク） → sustain（維持） → release（解放） → afterglow（余韻） → baseline（基準）`

と推移するようにした。JS (`EmotionDynamics` in `engine.js`) と Java (`EmotionDynamics.java`) に同じ仕様を実装している。手動の `setEmotion` API は Phase 1 互換として残し、動的エピソードとは別扱い（手動は身体 posture を動かさない）。

## 2. 20 シナリオ一覧

`CHARACTER_MOTION_CATALOG.md` の表を参照。内訳:

| family | 件数 | シナリオ |
| --- | --- | --- |
| positive | 5 | `joy_small`, `joy_big`, `comeback_victory`, `joke_idea`, `mischievous_smile` |
| negative | 5 | `unexpected_defeat`, `anger`, `disappointment`, `moved`, `prediction_miss` |
| surprise | 1 | `surprise` |
| tension | 3 | `tension`, `suspicion`, `exasperated` |
| calm | 4 | `relief`, `shyness`, `focus`, `quiet_empathy` |
| curious | 2 | `confusion`, `curiosity` |

（`moved` は family=negative だが valence=+0.2 の感動、`exasperated` は family=tension。`prediction_miss` は「過去の予想が外れた反応」）

## 3. エンベロープと数式

`local = now - start`、`total = (attack + peak + sustain + release + afterglow) * durationScale`。

| フェーズ | 条件 | 重み `w` | `afterglow` 値 |
| --- | --- | --- | --- |
| baseline（開始前） | `now < start` | 非アクティブ・`style='idle'` | 0 |
| onset | `local < attack*ds` | `easeOutCubic(local / (attack*ds))` | 0 |
| peak | `< (attack+peak)*ds` | 1.0 | 0 |
| sustain | `< (attack+peak+sustain)*ds` | `lerp(1.0, 0.82, smoothstep(u))` | 0 |
| release | `< (...+release)*ds` | `lerp(0.82, afterglowLevel, smoothstep(u))` | `w / afterglowLevel` |
| afterglow | `< total` | `afterglowLevel * (1 - smoothstep(u))` | `1 - smoothstep(u)` |
| baseline（完了） | `local >= total` | 非アクティブ、`idle` に復帰 | 0 |

- `stylePower = clamp(spec.stylePower * w, 0, 1.2)`
- `effectivePower = clamp(spec.stylePower * intensityScale * w, 0, 1.5)`
- `intensityScale ∈ [0.05, 1.5]`、`durationScale ∈ [0.25, 3.0]`。非有限入力は既定値 1.0 にフォールバック。
- 例: `joy_small` は attack 0.18s / peak 0.15s / sustain 1.2s / release 0.7s / afterglow 0.8s（合計 3.03s 基準）。`surprise` は attack 0.06s / sustain 0.45s / release 0.55s の短い立ち上がり。`focus` は sustain 3.2s、`quiet_empathy` は attack 0.65s + sustain 3.0s + afterglow 1.6s の緩やかな持続。

## 4. 数値 OCC インターフェース

`OccAppraisal.Reading`（Java）の数値のみを読み、変更せずにシナリオへ写像する。`EmotionDynamics.triggerFromOcc(intensity, valence, arousal, expectationGap, payoff, predictionHit, predictionMiss, correction, now)` の分岐順:

1. `correction` → `surprise`
2. `payoff` → 負の valence (`< -0.15`) なら `moved`、それ以外は arousal ≥ 0.65 または intensity ≥ 0.75 で `comeback_victory`、違えば `joy_big`
3. `predictionHit` → valence ≥ 0.2 なら `joy_big`、違えば `relief`
4. `predictionMiss` → `prediction_miss`
5. `valence ≤ -0.4 && arousal ≥ 0.55` → `anger`
6. `valence ≤ -0.25` → intensity ≥ 0.65 なら `unexpected_defeat`、違えば `disappointment`
7. `valence ≥ 0.45 && arousal ≥ 0.65` → `joy_big`
8. `expectationGap ≥ 0.6 && arousal ≥ 0.55` → `surprise`
9. `expectationGap ≥ 0.5` → `confusion`
10. `arousal ≥ 0.7 && intensity ≥ 0.55` → `surprise`
11. `valence ≥ 0.2` → `joy_small`
12. `intensity ≤ 0.35 && arousal ≤ 0.45` → `focus`
13. それ以外 → `curiosity`

- 入力は `i∈[0,1], v∈[-1,1], a∈[0,1], g∈[0,1]` にクランプ。
- 起動時スケールは `intensityScale = 0.75 + 0.35 * i`、`durationScale = 1.0`。
- JS テストは 18 個の固定ベクトル、Java テストは 15 個の固定ベクトル + NaN/Inf 入力で分岐結果を確認（`numeric OCC interface maps deterministically (18 scenarios)` / `numericOccInterfaceMapsDeterministicallyToAuthoredScenarios`）。両者合わせて payoff の `moved`/`comeback_victory`、predictionHit の `joy_big`/`relief`、predictionMiss、anger、defeat/disappointment、expectationGap による surprise/confusion、arousal による surprise、joy_small、focus、curiosity の主要分岐を網羅する（`payoff` で `joy_big` になる分岐は専用ベクトル未設定）。
- `OccAppraisal.Reading` 自体は不変。アダプタの `applyOcc` は `emotionDynamics` サブフラグ ON かつ受理可能状態のときだけ呼ばれる（OFF では `false` を返しリグ不変）。

## 5. 残差 (residue) と反応振幅

- 感情カテゴリごとの残差 `positive / negative / tension / surprise / calm` を持ち、エピソード起動時に `+0.55 * intensityScale`（上限 1.0）。
- 毎ステップ `residue *= exp(-dt / τ)`（τ: positive 10s, negative 12s, tension 9s, surprise 5s, calm 14s）。
- `reactionScale(actionId, emotion)` が次アクションの振幅を決める:
  - 明るいアクション（happy/laugh/laugh_big/excited）: `1 + 0.18*positive - 0.22*negative - 0.08*tension`
  - 驚き系（surprise/worry/serious）: `1 + 0.12*tension + 0.06*positive - 0.05*negative`
  - 沈静・悲しみ系（sad/tear/relaxed/sleep）: `1 + 0.10*negative + 0.04*calm - 0.08*positive`
  - その他: `1 + 0.05*positive + 0.04*calm`
  - クランプ `[0.65, 1.25]`。同じアクションでも直前の感情履歴で振幅が変わる（`residuesDecayAndModulateReactionAmplitudeForSameAction` で検証）。

## 6. デモ内での現れ方

| デモ | 主な感情イベント | 見どころ |
| --- | --- | --- |
| A `game_coplay` (38s) | `tension` 4.5s / `exasperated` 13.4s / emergency `surprise` 10.2s / `comeback_victory` 23s / `joy_small` 30.5s | 逆転勝利の `laugh_big` スタイルが onset→peek→sustain と立ち上がり、afterglow の余韻で柔らかく戻る。余韻中に `laugh_shoulder` アクションが `reactionScale` で増幅 |
| B `anime_coview` (40s) | `curiosity` 5s / `suspicion` 10.5s・16s / `surprise` 22.6s / `moved` 27.5s / `quiet_empathy` 34.5s | `moved` の緩やかな attack 0.55s と長い afterglow 1.8s、`quiet_empathy` の持続 |
| C `study_focus` (38s) | `focus` 6s / `confusion` 13s / `joy_big` 19s / `joy_small` 24s / `quiet_empathy` 30s | 集中の維持 → 困惑 → 閃きの喜び → 静かな共感への戻り |
| D `humor_inside_joke` (34s) | `exasperated` 7.5s・12.5s / `joy_big` 18.2s / `joy_small` 24s | 呆れと笑いの感情対比。ルーティン（priority 55）が感情より優先される区間を確認できる |

デモは `demos/phase2/<id>_v2.mp4` および `*_compare.mp4` で確認できる。

## 7. 検証結果

- **Java (`EmotionDynamicsTest`, 6/6 pass)**: 20 シナリオ存在と有効スタイル/有限タイミング、6 フェーズ通過と baseline 復帰、強度・時間スケールとクランプ、OCC 数値写像の決定性、残差減衰と振幅変調、全 20 シナリオ完走と途中差し替えの有界性。
- **JS (`tests/engine_v2.test.mjs`, 関連 4/4 pass)**: 6 フェーズ、開始前 baseline、スケール/クランプ、18 OCC ベクトル。
- **JVM 長期負荷**: 30 分・2 時間相当の仮想時間で 400〜1,600 エピソードをランダム起動し、全出力が有限、範囲外なし、OCC/感情の例外なし。
- **アダプタ**: `occNumericInterfaceOnlyRunsWhenFlaggedAndLeavesReadingImmutable` で ON/OFF・Reading 不変を確認。

## 8. 未検証・限界

- 20 シナリオのタイミング・強度・posture は **著者による手設計のヒューリスティック** であり、人間による自然さ評価や統計的検証は行っていない（被験者実験 0 件）。
- OCC 写像は 18 個の固定ベクトルで分岐を確認したが、実ユーザーの評価データでの妥当性は未検証。
- JS と Java は同じカタログと式を実装しているが、全フレームの数値一致を照合するクロス言語テストはない。
- 発話中の口パク保護は口の開口を優先するため、強い悲しみ/怒り表情と発話が同時に起きると口元の感情表現は弱まる（意図したトレードオフ）。
