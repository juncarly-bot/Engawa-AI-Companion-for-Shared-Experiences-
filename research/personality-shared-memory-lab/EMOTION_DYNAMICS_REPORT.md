# EMOTION_DYNAMICS_REPORT.md — 感情の時間発展モデル比較

## 1. 3 モデル

1. **exponential:** 各感情が単一の 45 分相当の時定数（65 分前後）で減衰し、slow 層がより遅く減衰。既存 OCC の指数減衰に近い対照。
2. **multi_tau:** 感情ごとに異なる fast 時定数（例: surprise 3 分、tension 6 分、joy 9 分、sadness 40 分）と slow 時定数（180–1440 分）。fast+slow の重み付き和を表出。
3. **bounded_ode（提案）:** slow 層を先に減衰させ、fast 層が更新後 slow へ緩和する有界力学系。tanh 飽和インパルス、fast 層の軽い相互作用（joy×distress、tension×surprise）、気分 valence/arousal は別時定数でベースラインへ回復。全状態を [0,1] / [-1,1] にクランプ。
- 身体キューの写像は既存語彙のみ: `tense`, `win`, `interesting`, `emotional_silence`, `surprise`, `curious_lean`, `rest`, `idle_alive`。新規アセットなし。

## 2. 比較結果（`results/emotion_eval.json`）

| モデル | bounds 違反 | 最大絶対値 | イベント平均距離 | 1h 後余韻距離 | 48h 回復距離 | 1h 後の優勢感情/キュー |
|---|---|---|---|---|---|---|
| exponential | 0 | 1 | 0.4754 | 0.2909 | 0.0001 | tension / curious_lean |
| multi_tau | 0 | 0.9708 | 0.4252 | 0.4306 | 0.0048 | joy / curious_lean |
| bounded_ode | 0 | 0.9306 | 0.4639 | 0.5403 | 0.0122 | interest / curious_lean |

- multi_tau の 20 分後: surprise=0.1174, sadness=0.5099, joy=0.2821。急な驚きは早く収まり、悲しみ・喜びは残る感情別減衰を確認。
- bounded_ode の極端な tension 入力後の身体キュー: `tense`。強い緊張が既存 `tense` クリップへ写像される。
- 極端入力（±1e9, NaN, Inf）20 連続でも bounds 違反 0、NaN 防御が働き全状態が有界。30 日放置で全モデルがベースラインへ回復（48h 回復距離は bounded_ode 0.0122、シミュレーション平均 0.0007）。
- 長期 eval シミュレーション: bounds 違反 **0 件**、48h 回復距離平均 **0.00071**。

## 3. 限界と注意

- 感情の数値は主観的体験や生理反応の実測ではなく、会話・身体表現の制御用近似。OCC の評価変数（期待・望ましさ等）は既存 `OccAppraisal` と将来統合する。
- 時定数・相互作用係数は合成イベント列で決めた研究値であり、実ユーザーごとの個人差・文化差・体調・薬物等の影響は扱わない。臨床・診断用途は禁止。
- 実機 `EmbodiedBody` との接続は既存 ID 写像のみ。実際の表情・音声・モーションのタイミングは未検証。
