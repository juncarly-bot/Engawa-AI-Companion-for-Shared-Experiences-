# イベントスキーマ・出力契約（EVENT_SCHEMA）

機械可読スキーマは `data/schemas/` に置く。

| ファイル | 内容 |
|---|---|
| `event.schema.json` | 正規化観測イベント `ObservationEvent` v1 |
| `scene_graph.schema.json` | 動的シーングラフ（ノード・関係・有効期間・根拠） |
| `belief.schema.json` | 信念状態（7 状態）、矛盾記録、改訂記録 |
| `causal_edge.schema.json` | 因果候補エッジ（決して確定事実にしない） |
| `outputs.schema.json` | 予測台帳、確率予測、未解決質問、自発的考察候補 |

## 1. 時間の約束

- `media_ms`: 出来事が起きた物語内・メディア内時刻。
- `available_ms`: その情報が**知り得るようになった**リプレイ時刻。`available_ms >= media_ms`（遅延観測は合法）。
- 推論・検索・発話候補は常に `available_ms <= now_ms` かつ `media_ms <= cap_ms` のイベントのみを使う。`cap_ms` は Stage 7 の互換用（既定 `10^15`）。
- 状態変数の現在値は「最新（event_time 最大）の有効な遷移イベント `t_last` 以降のエピソード」のみから計算する。遅れて届いた古い時刻の観測は歴史を更新するが現在値を汚さない。

## 2. 認識論的状態（7 区分）

| コード | 日本語 | 意味 |
|---|---|---|
| `confirmed_fact` | 確定事実 | 独立した root が 2 つ以上一致し、事後確率 ≥ 0.90 |
| `observed` | 観測 | 単一の直接観測など、閾値以上だが未確証 |
| `inferred` | 推測 | 派生証拠のみ（depth ≥ 1）から導出。確定事実へ自動昇格しない |
| `predicted` | 予測 | 未来に関する確率（予測台帳・確率予測） |
| `misrecognition` | 誤認 | 誤りと判明した観測・証言（入力 `state=misrecognition` は証拠にしない） |
| `unresolved` | 未解決 | 証拠不足・矛盾タイ・低マージン。**value=null で棄権** |
| `retracted` | 撤回 | 撤回された主張。履歴には残すが現在信念から除外 |

入力イベントの `state` は `observed / inferred / uncertain / retracted / confirmed / misrecognition / predicted` を取る。`uncertain` は低信頼の非遷移証拠として弱く寄与し、`retracted` / `misrecognition` は証拠として取り込まない。撤回イベント（`event_type=retraction` または `retracts_event_id` 付き）は矛盾解消を有効にしたバリアントでのみ対象証拠を撤回する。

## 3. イベント型と `attrs`

| イベント型 | 主な `attrs` | 役割 |
|---|---|---|
| `location` | `person, place` | 人物の場所遷移 |
| `possession` | `owner, object` | 物体の所有者遷移 |
| `emotion` | `person, emotion` | 感情状態遷移 |
| `relation` | `a, b, relation∈{cooperates, conflicts, talks_to, near}` | 人物間関係 |
| `member_of` | `person, organization` | 所属 |
| `confirmation` / `observation` | `topic, value` | 強い状態遷移（確認・直接観測） |
| `statement` / `claim` | `topic, value, speaker?` | 非遷移証言。`speaker` があれば発言と行動の矛盾・隠蔽候補の対象 |
| `action` | `person, topic?, value?, speaker?` | 行動。`topic/value` があれば直接観測として遷移を作る |
| `causal_goal` | `person, cause, place?, effect?, effect_event_id?` | 主体が述べた目的（`stated_goal`。因果法則ではなく理由の帰属） |
| `causal_claim` | `cause, effect, cause_event_id?, effect_event_id?, claim_type∈{cause,mechanism,necessity,sufficiency}, polarity∈{support,refute}, implicit?` | 因果証言・仕組み・条件主張 |
| `causal_evidence` | `cause, effect, cause_event_id?, effect_event_id?, kind, counts?, blocking?` | 共変（n11/n10/n01/n00）、共起、反例、無し、仕組み、時間のみ |
| `foreshadow_hint` | `hint` | 伏線・疑問の登録 |
| `payoff` | `hint, outcome` または `kind="prediction_outcome", proposition_id, occurs` | 伏線回収または予測結果 |
| `issue` / `resolution` | `issue` / `resolves, resolution` | 未解決問題と解決 |
| `prediction` / `prediction_revision` | `person|predictor, proposition, proposition_id?, probability, target_ms?, supersedes_event_id?` | 人物・エンジンの予測台帳 |
| `prediction_evidence` | `proposition, proposition_id?, direction∈{support,oppose}, strength, base_rate?, target_ms?` | 確率予測の手がかり（独立 root ごとに 1 つだけ採用） |
| `retraction` | （`retracts_event_id` を使用） | 撤回 |

### 情報源と来歴

- `source`: 例 `sensor:cam_a`, `doc:archive1`, `witness:多襄丸`, `teacher:session`, `inference:analyst`。
- `source_type`: 事前信頼度 `sensor/direct 0.92, document 0.86, teacher 0.80, testimony/witness 0.72, inference 0.70, rumor 0.55, system 0.95`。`source` 名からも推定（`camera/sensor→sensor`, `doc/log/record→document`, `teacher/model→teacher`, `rumor/gossip→rumor`, `witness/testimony→testimony` など。`witness:gossip` のように `gossip` を含む場合は `rumor` が優先）。
- **lineage root**: 証拠の独立性判定に使う根。`derived_from` があれば参照先の root 集合を継承し深さ +1。`lineage_roots` は明示 root、`independence_key` は明示グループ。証言・主張（`statement/claim/causal_claim` で `source_type ∈ testimony/witness/rumor`）は同一 `source` × 同一話題で 1 root にまとめ、同じ証人の繰り返しを独立証拠と数えない。それ以外は既定で `evt:<event_id>`。
- 独立証拠選択は root 集合が互いに素になるよう、スコア降順の貪欲重み付き独立集合で行う。採用されなかった証拠は `duplicate_evidence_ids` に記録される。

## 4. シーングラフ

- ノード: `person`, `object`, `place`, `organization`, `event`, `concept`（話題）, `entity`（未解決の固有名）。イベントごとに `event:<event_id>` ノードを作る。
- 関係（すべて `rel_id, type, src, dst, valid_from_ms, valid_to_ms, observed_at_ms, available_ms, confidence, source, evidence_event_ids, status, attributes` を持つ）:
  - 所有 `owns` / 位置 `located_at` / 移動 `moves_to` / 所属 `member_of` / 協力 `cooperates_with` / 対立 `conflicts_with` / 会話 `talks_to` / 接近 `near`
  - 状態変化 `state_change`（人物・話題の遷移ごと。`prev_value`, `new_value` を属性に持つ）
  - 行動主体 `agent`（event→person）/ 対象 `patient`（event→object）
  - 時間的先行 `before`（同一エンティティを共有する可視イベント間。**因果ではない**ことを属性に明記）
  - 因果候補 `causal_candidate` / `indirect_causal_candidate` / `confounded_by` / `necessary_for` / `sufficient_for`
- 状態由来の関係は信念エピソードから生成され、過去エピソードは `status=ended` と `valid_to_ms` を保持する。

## 5. 信念・因果・予測・考察の出力

- 信念: `variable = location:<person> | possession:<object> | emotion:<person> | relation:<a>|<b> | member_of:<person> | topic:<topic>`。`value=null` は保留、`posterior` に全候補、`hypotheses` に上位候補、`independent_evidence_ids` と `duplicate_evidence_ids` を分離。
- 因果: `status ∈ {supported, candidate, refuted, unknown, stated_goal}`、`never_confirmed_fact=true` 固定。`features` に log-odds 寄与（`mechanism`, `claim`, `claim_implicit`, `goal`, `covariation`, `cooccurrence`, `counter_sufficiency`, `counter_cause`, `absence`, `temporal_ok`, `temporal_violation`, `confounded_discount`）、`confounded_by`、`necessary/sufficient ∈ {unknown, refuted, supported_candidate}`。間接候補は `path` を持つ。
- 予測: 台帳 `PredictionRecord`（`supersedes`, `basis_evidence_ids`, `status ∈ {open,hit,miss,void,superseded}`, `brier`, 改訂履歴）と確率予測 `Forecast`（`probability`（校正済みがあり得る）, `raw_probability`, `prior`, `revision_count`, 独立/重複証拠）。
- 未解決質問: `kind ∈ {hint, issue}`、`status ∈ {open, resolved}`、`opened_event_id`, `resolution_event_id`, `resolved_ms`。過去時刻クエリでは未来の解決を無視する。
- 自発的考察候補: `type ∈ {earlier_prediction_wrong, statement_action_contradiction, possible_concealment, related_to_previous_event, cannot_judge_yet}`。必ず `conversation`（`text`, `hedge`, `must_not_assert_as_fact`）、`nonverbal`（`type`, `intensity`, `duration_ms_hint`）、`memory`（`summary`, `importance`, `kind`, `evidence_ids`, `hedge`）の 3 チャネルと `spoiler_safe`, `requires_confirmation`, `priority`, `target_key` を持つ。

## 6. 参照データの読み替え

- Stage 7 イベント（`id, media_ms, available_ms, event_type, text, state, confidence, expires_at, supersedes_event_id, attrs`）→ `from_stage7_event()`。
- Long-Video Narrative Event Profile v1（`event_id, attributes.text/participants/location/object/links`, `state ∈ observed/inferred/uncertain/retracted`）→ `from_narrative_event()`。英語テキストからは `extract.py` が保守的な暗黙因果候補（`implicit=true`）を抽出する。
- 青空文庫注釈 → 正規化イベントそのまま（`event_from_dict`）。ナレーター事実は `source_type=direct`、証言は `source_type=testimony` + `speaker`。
