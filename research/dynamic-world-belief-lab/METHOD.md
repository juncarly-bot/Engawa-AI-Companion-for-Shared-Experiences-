# 手法（METHOD）— 信念更新・因果・予測・自発的考察

## 1. 信念更新（`dwb/belief.py`, Java `BeliefEngine`）

### 1.1 証拠とエピソード

変数 `V`（例 `location:ミオ`, `possession:青い鍵`, `topic:橋の点検結果`）ごとに全証拠アイテムを保持する。各アイテムは `(evidence_id, value, event_time, available_time, claimed_conf, source, source_type, state, is_transition, expires_at, supersedes, depth, roots)` を持つ。

- **遷移 (transition)**: `location/possession/emotion/relation/member_of` の `observed/confirmed` 入力、`confirmation`、観測された `observation`、`topic/value` 付き `action`。状態が変わり得るObservation。
- **非遷移証拠**: 証言 `statement`/`claim`、弱い主張、`state=uncertain`、`inferred`、派生イベント。
- **現在エピソード**: 可視（`available<=now`, `event_time<=cap`）で撤回・misrecognition・上書き・期限切れでない遷移のうち最新時刻 `t_last` を求め、`event_time >= t_last` の証拠だけで現在値を計算する。遅延観測が古い時刻で届いても `t_last` より前なら現在値に影響しない。
- **初期値** `initial(V)`: 上書き・期限切れを含む可視非撤回証拠のうち遷移（なければ全証拠）の最小 `event_time` 時点の証拠で事後分布を計算。
- **直前値** `previous(V)`: 最新遷移の 1 つ前の遷移区間。

### 1.2 有効正確度

```
eff(it) = clip( claimed_conf * (0.4 + 0.6 * reliability(source, source_type, now)), 0.03, 0.995 )
```
`reliability` は source_type 事前分布（sensor .92 … rumor .55）を強さ 6 の事前として、その source に対する撤回ペナルティ（`at_ms <= now` のみ）で減点する。ペナルティは時刻付きで、撤回前の時刻のクエリには影響しない。

### 1.3 ベイズ更新と重複排除

候補値集合 `C` は観測値（1 種類しかなければ `__unknown__` を追加）、`K=|C|`、事前は一様。独立証拠集合 `A` に対し

```
logit_score(v) = -log K + Σ_{it∈A} w_it * log P(it.value | v)
P(it.value | v) = eff(it)                 (v = it.value)
                = (1 - eff(it)) / (K-1)   (それ以外)
```
- `w_it = decay_weight(it) * depth_discount(it)`。`decay_weight = 0.5^(max(0, now - event_time)/half_life)`（`half_life = 600,000 ms`）。`depth_discount = 0.6^depth`（証拠グラフ有効時）。
- **独立集合 `A`**: `evidence_dedup` 有効時、root 集合が互いに素になるよう `|LLR| * decay * depth_discount` 降順の貪欲選択。同一 root（転載・派生・同一証言者の繰り返し）は最強 1 件のみ加算。無効時は全証拠を独立として加算（重複加算が発生）。
- `P(v|e) = softmax(logit_score)`。`MAP = argmax`、`confidence = P(MAP)`（生の値）。

### 1.4 状態決定

| 条件（ベイズ・複数仮説有効時） | 状態 |
|---|---|
| MAP が `__unknown__` | `unresolved`（value=null） |
| `top < 0.62` または `top - second < 0.10` | `unresolved`（保留） |
| 採用証拠がすべて派生（depth≥1 または inferred） | `inferred` |
| `top ≥ 0.90` かつ MAP 支持の独立証拠 ≥ 2 | `confirmed_fact` |
| それ以外 | `observed` |

`multi_hypothesis=False` では低信頼・僅差でも MAP を断言する。`mode=rule` では遷移イベント（なければ全証拠）の最新 1 件の値と主張信頼度をそのまま採用する（上書き・期限切れ・`state=retracted` 入力のみ考慮し、ベイズ統合・重複排除・矛盾解消は行わない）。

### 1.5 矛盾と回復

- 新しい**非遷移証拠**（または同一時刻の遷移）が、現在断言されている値と異なり、新証拠の有効正確度 ≥ 0.55 または主張信頼度 ≥ 0.5 のとき矛盾レコードを作成（既存値・新値・両証拠・検出時刻・解決）。正当な状態遷移（より後の時刻の遷移、`supersedes`）は矛盾として数えない。
- 解決は事後分布に委ね、`revised_to_new` / `kept_existing_rejected_new` / `unresolved_hold` / `retracted_claim` / `third_value` を記録。
- `retracts_event_id` による撤回は、矛盾解消有効時のみ対象証拠を `retracted_at[target] = now` で無効化し、撤回時刻以降のクエリで元の値を回復する。撤回前の時刻のクエリには影響しない。撤回された証拠の source には時刻付きペナルティ。
- 変更のたびに `revision`（prev/new の値・状態・原因イベント・時刻・種別）を記録。

### 1.6 校正

- `Calibrator`: `identity` / `platt`（logit 上のロジスティック回帰、L2 正則化）/ `isotonic`（PAV）。
- `method=auto` は**校正分割（dev）内の層化 5-fold out-of-fold Brier** で手法を選び、選ばれた手法を dev 全体で再 fit する。test ラベルは使用しない。
- 状態回答は `Answer.confidence = calibrate("state", raw_confidence)`、因果 QA は `calibrate("causal", posterior)`、確率予測は `Forecast.probability = calibrate("prediction", raw_probability)`。**棄権の判断は生の事後確率の閾値で行い、校正は報告確信度のみに適用**する。

## 2. 因果推論（`dwb/causal.py`, Java `CausalEngine`）

- ノードはイベント ID（`event:<id>`）または概念ラベル（`concept:<label>`）。時間は graph のイベント時刻。
- 事前 logit: 通常 `logit(0.12)`、`causal_goal` 由来の辺は `logit(0.55)`（主体の理由帰属は通常の暗黙候補より確かな証言として扱うが、確定事実にはしない）。
- 証拠種別ごとの log-odds 寄与（独立 root ごとに 1 件、root 重複は最強のみ）:
  - `goal`: +1.45（`stated_goal` 用）
  - `mechanism`: `1.15 * logit(source_reliability)`（上限 ±2.0）
  - `claim`: `0.95 * logit(reliability)`（`implicit`/teacher は強さ 0.55）。`refute` は負号。
  - `causal_evidence`: 共変は 2×2 表に +0.5 補正した対数オッズ比を `n/(n+4)` で縮小。`cause_without_effect`（非ブロック）は -1.15（十分条件の反証）、ブロック付きは -0.10、`effect_without_cause` は -0.55（必要条件の反証）、`absence` は +0.35、`cooccurrence` は +0.65（反例種別の分岐内）、`mechanism` は +1.15·logit(rel)。※合成データ生成器の `kind="cooccurrence"` 単独イベントは Python/Java とも既定の `claim` 分岐（`0.8*logit(rel)`）に入る（実装の現状をそのまま明記。`sufficiency/necessity` は `sufficiency_claim`/`necessity_claim` と反例で判定される）。
  - 時間: cause.time <= effect.time なら +0.15、逆転は -3.0。**時間的先行だけの辺はそもそも causal edge を作らず**、`before` 関係はシーングラフにのみ残す。
  - 減衰: 証拠の経過時間と cause→effect ラグ（4·半減期）で寄与を減衰（因果減衰有効時）。
  - 種別ごとの上限（mechanism 2, claim 3, goal 1, covariation 1 など）で弱い同種証拠の積み上げを抑制。
- 状態: `posterior ≥ 0.72` かつ支持ありかつ時間違反なし → `supported`（goal なら `stated_goal`）。`≥0.35` → `candidate`（保留）。反証優勢で `posterior < 0.20` → `refuted`。それ以外 `unknown`。**`confirmed_fact` は存在しない。**
- **共通原因ガード**: `C→A` と `C→B` が支持/候補（≥0.45）で、直接辺 `A→B` もある場合、`A→B` に `confounded_by=[C]` を付け logit から `1.4 * min(2, |confounders|)` を減じる。閾値を下回れば `supported` → `candidate` に降格。ガード無効アブレーションでは降格しない。
- **間接原因**: 支持/候補（≥0.5）辺の DAG で長さ 2–3 の経路を探索し、直接辺のない `(A,C)` に `indirect_causal_candidate`（事後確率 = 経路最小事後 × 0.75^長さ、≥0.35 で採用）を作る。
- **必要条件/十分条件**: `effect_without_cause` は necessary を `refuted`、`cause_without_effect`（非ブロック）は sufficient を `refuted`。明示クレーム + 支持証拠（absence/cooccurrence）または 2 件以上の支持で `supported_candidate`、それ以外 `unknown`。
- **保留**: 証拠不足の因果質問は `answer_question` が棄権（「判断できない」）を返す。介入・反実仮想は扱わない（限界）。

## 3. 予測・伏線（`dwb/prediction.py`, `dwb/foresight.py`）

- 予測台帳: 予測イベントを追記し、`supersedes` で改訂履歴を保持（初回予測と最新予測を別々に取得可能）。結果イベント（`resolves_prediction` / `proposition_id + occurs`）で hit/miss と Brier を確定し、誤り記憶 `error_memory` に保存。
- 確率予測: 命題ごとに事前 `base_rate`（既定 0.5）の logit に、独立な手がかり（`prediction_evidence`）の `sign * strength * logit(eff)` を加算。`eff = clip(conf*(0.4+0.6*rel), .08,.95)`。重複 root は最強 1 件のみ、派生は深さ割引 0.6^depth。減衰は手がかり経過時間と目標時刻までの距離で shrink。改訂は確率変化 ≥ 0.03 で記録。校正器は raw→calibrated。
- 未解決質問: `foreshadow_hint` / `issue` で登録し、`payoff` / `resolution` を hint/issue の完全一致・包含・類似度（≥0.62）または明示参照で対応付けて解決。`open_questions(now)` は `resolved_ms > now` の質問を still-open として扱う（時間遡及安全）。
- 回収時検索: 可視イベントのみを候補に、語彙類似度・トークン被覆・エンティティ被覆・イベント型ボーナス・未解決質問ボーナスを合成。構造化検索（rule_graph 以降）は `0.25*lexical + 0.10*token + 0.45*entity + 0.15*type + 0.05*open`、語彙ベースライン（bm25）は `0.70*lexical + 0.30*token`。エンティティ連続性が言い換え回収の主要信号。

## 4. 自発的考察（`dwb/deliberation.py`, Java `WorldModel.deliberation`）

- `earlier_prediction_wrong`: 誤り記憶（方向外れ）を参照。`full` のみ有効。
- `statement_action_contradiction`: 人物の発言（`statement/claim` + `speaker` + `topic/value`）と、現在の高い信頼度の話題信念（≥0.70、`observed/confirmed_fact/inferred`）が食い違い、その支持証拠に同じ人物の `action`（直接観測の遷移）が含まれる場合。
- `possible_concealment`: 発言が独立した観測・確認証拠と矛盾する場合、または自分の過去発言を撤回した場合（`retraction`）。確信度は現在信念の確信度 × (1 − 主張の事後確率)。ヘッジ必須・`requires_confirmation=true`。
- `related_to_previous_event`: 未解決の伏線質問と、直近 10 分以内の可視イベントとの関連（類似度・トークン被覆・エンティティ被覆の合成 `0.45*sim+0.35*ov+0.20*ent`、閾値 `sim≥0.16` または `ov≥0.25 & ent≥0.5`）。構造化検索が有効なバリアントのみ。
- `cannot_judge_yet`: 未解決/僅差の信念変数（最大 3 件）、保留中の因果候補（事後 ≥0.3）最大 1 件、未回収の伏線質問。
- 各候補は会話文（ヘッジ付き）、非言語反応（`head_tilt`, `curious_gaze`, `thoughtful_pause`, `quiet_nod`, `thinking_pause`）、長期記憶候補（要約・重要度 0–100・種別）を同時に持つ。全証拠が可視かつ非撤回であることを検証し、`spoiler_safe` を付与。優先度順・重複排除・最大 12 件。

## 5. 質問応答（`dwb/query.py`）

自然文の日本語質問のみを読み、見出し語（人名・場所・物体・組織・話題ラベル）と引用句「」を抽出して、状態・関係・話題・因果・条件・予測・伏線・順序の各意図へ決定論的にマップする。ベンチマークの `qtype` ラベルは一切参照しない。解釈できない質問・証拠不足・保留は明示的に棄権（「判断できない」）を返す。Java コアは構造化クエリ API を公開し、自然文パーサは Android 側の既存会話層または Python アダプタと同等のものを移植する想定（`ANDROID_INTEGRATION_SPEC.md`）。
