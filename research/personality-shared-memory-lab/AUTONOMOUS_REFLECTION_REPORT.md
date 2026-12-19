# AUTONOMOUS_REFLECTION_REPORT.md — 自発考察・仮説・予測・訂正

## 1. 設計

`src/psmlab/reflection.py` は内部処理を構造化された証拠・仮説・判断・不確実性として管理する。

- **Evidence:** evidence_id, event_id, subject, attribute, value, source, confidence, polarity (+1 支持 / -1 反証), time, available_at, text, explicit_causal, cause, effect, work, person, memory_id。
- **Hypothesis:** hypothesis_id, question, claim, subject, attribute, expected_value, status (`open`/`supported`/`refuted`/`corrected`), confidence, prior, evidence_ids, counter_ids, created_at/updated_at, revisions 履歴, prediction フラグ。
- **未来イベント拒否:** `time > now` または `available_at > now` の証拠は `add_evidence` で拒否（`evidence_rejected_future`）。`open_questions`/`prompt_context`/`causal_candidates` も now 以前のみ。
- **偶然と因果の分離:** `explicit_causal=True` かつ cause/effect がある証拠のみ `asserted_causal=True`。同一主体の共起は `asserted_causal=False` の `association_candidate`（確信度 0.15）に留める。
- **確信度更新:** 現在の証拠集合だけから log-odds を再計算（支持・反証の重み付き）。同じ時刻で何度 `reflect()` を呼んでも確信度・履歴は不変（冪等）。**反復考察だけで確信度は上昇しない。**
- **予測と自己訂正:** 予測仮説に期待値と反する観測が来ると `corrected`/`refuted`、予測 miss を記録。以前 `supported` だった仮説が強い反証で 0.5 未満になると `corrected` とし `self_corrections` を増やす。
- **未解決の保持:** 証拠のない疑問も `open` として保持し、新しい証拠が来た時に再評価。削除された証拠は `forget_evidence` で除去し、影響仮説を prior/open に再計算。
- **複雑な考察の委譲:** `delegate_complex(ids, now, client=None)` はプロセス内モックのみ。実 DeepSeek 呼び出し・ネットワークは行わない。製品では既存 `Ai` / `CallBudget` / 同意経路に限定する設計（Handoff 参照）。

## 2. 検証結果（合成・自動）

### 2.1 シナリオ（`results/reflection_eval.json` scenario）

| 検査 | 結果 |
|---|---|
| 未来証拠 accepted | no |
| 同一時刻 50 回 reflect で冪等 | yes |
| 共起を因果と断定 | no |
| 明示因果証拠を因果と認識 | yes |
| 削除前 (status, conf) | ['supported', 0.6739] |
| 削除後 (status, conf) | ['open', 0.35] |
| モック委譲 mock フラグ | yes |

### 2.2 eval seed 長期シミュレーション集計

| 指標 | 値 |
|---|---|
| 仮説（保留予測を除く評価対象） | 7353 |
| 根拠付き率 平均 | 1 |
| 具体性（specificity）平均 | 0.8961 |
| 未来リーク | 0 |
| 根拠のない supported/corrected 率 最大 | 0 |
| 予測 hits / misses | 4817 / 2088 |
| 予測的中率（重み付き） | 0.6976 |

- 予測的中率は合成 RNG の的中確率（約 68%）を反映しており、モデルの実予測能力ではない。重要なのは、予測→結果→修正の台帳が構造化され、未来リーク 0・捏造主張率 0 で追跡できること。
- **限界:** 実 DeepSeek 委譲の品質・プロンプト長・コスト・レイテンシは未検証。複雑な因果推論の正しさは保証しない。仮説の重要度・優先順位付け、ユーザーへの提示タイミングは製品統合時に既存 `ReflectionTiming` と合わせて設計する必要がある。
