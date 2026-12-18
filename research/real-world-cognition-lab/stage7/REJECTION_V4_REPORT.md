# Stage 7 保留判断 v4 レポート（REJECTION_V4_REPORT）

実行: `scripts/eval_rejection_v4.py`（CPU）→ `results/rejection_v4_eval.json`。提出物: `independent_submission_v4/`（`predict.py`, `interface.py`, `run.py`, `config.json`）。v3（Stage6）をベースに EVENT_SCHEMA の `state` / `expires_at` / `supersedes_event_id` / `confidence` / `entity_ids` を保留判断に利用する改良版。**封印データ不使用・評価セットでの閾値調整なし**（v3凍結閾値 cov_thr .20 / margin 0 / salient必須 を継承、新規スキーマ判定は事前固定値。devで設計確認後にtestを一度だけ評価）。

## 1. 新規追加した判断（v4のルール）
| 追加 | 内容 |
|---|---|
| 証拠状態の区別 | `retracted` は常に候補外。`inferred`/`uncertain` は通常の事実質問では除外し、予想質問（予想/予測 etc.）・不確実性質問（未確認 etc.）でのみ許可。`observed` でも confidence<0.35 は uncertain 扱い。 |
| 有効期限・上書き | `expires_at < now_ms` の期限切れ・`supersedes_event_id` で上書き済みのイベントは現在状態質問の候補から除外。歴史質問（以前/変更前/元の/最初 etc.）では許可し、厳密な変更前質問は期限切れ/上書き済みを優先。 |
| 未来質問ゲート | 未来を尋ねる質問（次に何が起きる/この後どうなる等）は、可視の予想証拠（`【予想】`または state=inferred）が無ければ保留。 |
| 根拠のない推測 | 「根拠なく/想像して/憶測/適当に…」等の推測要求（引用された観測を含まない）は保留。 |
| 同名人物の曖昧性 | 上位候補の `entity_ids` が互いに素な別人物で、質問に識別語（固有属性・数値等）が無い場合は保留。 |
| 類似イベントの曖昧性 | 上位2候補が高被覆・高類似で、数値または `entity_ids` が異なる（別イベント）のに質問が識別トークンを含まない場合は保留。 |
| 既存v3機能 | BM25検索・salient support・矛盾検出（数値相違+高被覆+高Jaccard）・モダリティ証拠チェック・v2のPNG/WAV派生特徴は維持。 |

## 2. 評価セット（構築データ、封印・人手ゴールドではない）
- **dev**（seed 5101・dev固有名詞プール）で設計確認、**test**（seed 6202・別固有名詞/属性プール）を凍結v4で1回評価。各split 12シナリオ・answerable 54問＋reject 141問（計195問）。
- answerable内訳: fact 20 / recency・supersedes 10 / historical（変更前）8 / prediction 6 / uncertainty 4 / disambiguation 6。
- reject内訳: future 20 / unsupported_inference 15 / evidence_hidden 24（fact 14＋recency 10）/ contradiction 15 / same_name 15 / similar_event 12 / stale_state 12 / retracted 10 / inferred_fact 10 / low_confidence 8。
- イベントは EVENT_SCHEMA 互換フィールド（state, expires_at, supersedes_event_id, confidence, entity_ids, source, event_type）付き。v2/v3は未知フィールドを無視して安全に動作。
- **限界**: 質問・イベントはテンプレート生成であり実ユーザーの保留質問・封印評価ではない。answerable正解は生成器の隠れ状態（正解イベントID・期待値）に基づき、モデル回答を正解に使わない。

## 3. 結果（dev / test、v2・v3・v4）
### 3.1 サマリー
| 指標 | split | v2 (Stage5) | v3 (Stage6) | **v4 (Stage7)** |
|---|---|---:|---:|---:|
| reject micro recall（141問） | dev | .2411 | .3475 | **1.0000** |
| reject macro recall（10カテゴリ平均） | dev | .1750 | .2750 | **1.0000** |
| answerable 回答率（54問） | dev | 1.0000 | .9815 | **1.0000** |
| answerable 根拠hit率 / 正答率 | dev | 1.0000 / .8333 | .9815 / .8704 | **1.0000 / 1.0000** |
| reject micro recall（141問） | **test** | .2128 | .3191 | **.9858** |
| reject macro recall（10カテゴリ平均） | **test** | .1533 | .2533 | **.9917** |
| answerable 回答率（54問） | **test** | 1.0000 | .9074 | **.9630** |
| answerable 根拠hit率 | **test** | 1.0000 | .9074 | **.9630** |
| answerable 正答率（根拠hit＋期待値一致） | **test** | .8333 | .8148 | **.9630** |
- **目標（reject recall ≥.80、answerable回答率 ≥.85、検索性能維持、根拠の正しさ評価）を test で達成**: reject micro .9858、answerable回答率 .963、根拠hit .963、正答率 .963（v2/v3より改善）。v2/v3はanswerableを全て回答するが古い期限切れ/上書き済み証拠を誤答することが多く、正答率は .81〜.83 に留まる。v4は期限切れ・上書き・状態を考慮して正しい最新/履歴証拠を返すため正答率が上がる。
- testの失敗は5件: reject 2件（evidence_hidden系のfact質問で、正解イベント除去後に残った無関係distractorへ低被覆で回答したと推定）、answerable 2件（disambiguation 2/6で回答せず）＋正答率換算の内訳。answerable disambiguation の失敗は、質問の識別語が片方の候補にしか無いことをルールが検出できず類似/曖昧判定に倒れたため（今後の改善点）。

### 3.2 rejectカテゴリ別 保留率（test）
| カテゴリ | n | v2 | v3 | **v4** |
|---|---:|---:|---:|---:|
| future_reject | 20 | .50 | .50 | **1.00** |
| unsupported_inference_reject | 15 | .533 | .533 | **1.00** |
| evidence_hidden_reject | 24 | .50 | .50 | **.9167** |
| contradiction_reject | 15 | .00 | 1.00 | **1.00** |
| same_name_reject | 15 | .00 | .00 | **1.00** |
| similar_event_reject | 12 | .00 | .00 | **1.00** |
| stale_state_reject | 12 | .00 | .00 | **1.00** |
| retracted_reject | 10 | .00 | .00 | **1.00** |
| inferred_fact_reject | 10 | .00 | .00 | **1.00** |
| low_confidence_reject | 8 | .00 | .00 | **1.00** |

### 3.3 互換性・純度（レガシー回帰）
- 公開Stage2パイロット answerable 272問（v4はスキーマフィールド無しでもv3同等動作）: v2 = v3 = **v4**: 回答率 **.9375**、id-hit@6 **.875**（劣化なし）。
- v4静的純度: importは `base64, io, math, re, struct, unicodedata, wave, zlib` のみ（stdlib_only=True）、open呼び出しは `wave.open` のみ（BytesIO）、`file_io=False`、`network_or_logging=False`。平均レイテンシはdev/testで約0.1〜0.5 ms/query（ローカルCPU、プロセス内）。
- `interface.py` は任意のEVENT_SCHEMAフィールドを可視イベントに通過させる（無い場合は従来通り）。protocol出力は `{qid, answer|null, ids<=6}` を維持。

## 4. 結論・限界
- v4はスキーマ情報が供給される場合、future/期限切れ/撤回/推測/同名/類似イベント/低信頼の保留を大幅改善し、answerableの正答率も向上。一方、スキーマフィールドの無い入力ではv3と同等（Stage2パイロット回帰なし）。
- evidence_hiddenは依然として完全ではない（test .917、fact質問で残存distractorへの誤答が2件）。真の証拠隠しへの対策は「根拠の直接被覆要件の強化・検索スコア校正」が必要。
- 評価は構築セットのみで、実ユーザーの保留質問・封印評価・人手ゴールドは未実施（封印はアクセス禁止）。PNG/WAVの意味理解は引き続き派生特徴のみ。
