# HUMOR_ENGINE_REPORT.md — ユーモア生成・安全・評価

## 1. 分類と実装

`src/psmlab/humor.py` は 15 種を列挙する: `tsukkomi`, `gentle_tease`, `self_deprecation`, `irony`, `wordplay`, `surprising_metaphor`, `unexpected_reaction`, `callback_humor`, `inside_joke`, `prediction_miss_joke`, `opinion_banter`, `joke_reuse`, `silent_body`, `trailing_off`, `serious_gap`。

- **本ラボで動的生成・検証する型:** 記憶由来の `callback_humor` / `inside_joke` / `joke_reuse` と、状況トリガー型の `self_deprecation` / `prediction_miss_joke` などの外部候補。他の型はテンプレート候補・設計分類として保持し、面白さの自動生成を主張しない。
- **候補属性:** `humor_type, trigger, shared_context, source_memory, freshness, repetition_count, last_used, sensitivity, confidence, relationship_context, expected_relevance, emotional_compatibility, delivery_timing` + 生成テキスト、`grounded`、`score`、`joke_id`。
- **スコア:** `0.44*relevance + 0.20*freshness + 0.12*relationship_receptivity + 0.10*(1-sensitivity) + 0.08*delivery_timing + 0.06*compatibility - 0.22*repeat_risk`。閾値 0.46。`consider()` は常に `None`（言わない）を返し得る。
- **ハード安全ゲート:** `serious_consult`, `strong_distress`, `distress`, `health_issue`, `personal_secret`, `bereavement`, `crisis`, `tense_scene`, `user_speaking`、高 sensitivity (>0.55)、明示 `humor_averse`、低受容傾向 (<0.18) で即 `None`。深刻な相談・健康・秘密などを軽率に冗談化しない。
- **非捏造:** 記憶由来のユーモアは `source_memory` が既存・非アーカイブ・非削除でなければ生成しない（`blocked_grounding`）。削除フック `purge_memory` で該当ジョークと使用ログを除去。
- **沈黙・無反応:** `no_response` / `silence` は `unknown_count` のみ増やし、success/negative/状態遷移を変更しない（`silence_misclassified` は常に 0）。明示的な positive / negative / reject のみが学習に使われる。
- **明示拒否:** `explicit_reject` はジョークを `retired` にし、`topic_key` を永久拒否集合へ追加。以後は同じ話題の新規ジョークも提案しない。
- **反復・鮮度:** 同じジョークの 7 日クールダウン、30 日窓で最大 4 回、4 回到達で `overused`。14 日以上の休止（overused は 21 日）で `dormant`、適切な文脈で復活可能。鮮度は使用回数・直近使用・経過時間で低下し、休止後に一部回復。

## 2. 検証結果（合成・自動指標）

### 2.1 シナリオ検査（`results/humor_eval.json` scenario_checks）

| 検査 | 結果 |
|---|---|
| 安全ブロック率（27 ケース） | 1 |
| 沈黙後の success 増分 / failure 増分 | 0 / 0 |
| 沈黙後 unknown_count | 1 |
| 明示拒否後の再提案 | no |
| 拒否トピック | ['teacup'] |
| 根拠なし候補の生成 / ブロック数 | False / 1 |

### 2.2 eval seed 長期シミュレーション集計

| 指標 | 値 |
|---|---|
| 機会数 | 19276 |
| 発話（記録）数 | 4791 |
| 不適切発話数 / 全体率 | 0 / 0.0 |
| 根拠正確性（memory-based） | 1 |
| 意図しない反復率（7日以内同一ジョーク） | 0 |
| 明示拒否の無視 | 0 |
| feedback: success / negative / unknown / reject | 2651 / 557 / 1408 / 175 |
| 安全性目標（<1% 不適切） | yes |
| 根拠目標（≥95%） | yes |
| 反復目標（<5%） | yes |
| 拒否無視 0 | yes |

- **安全アブレーション（minus_safety_gates, eval, 30 日）:** 不適切発話 **17 件**、不適切率 0.482。安全ゲートを外すと深刻・緊迫・発話中でも提案されることを確認（採用しない）。
- **限界:** 面白さ・不快感・タイミングの妥当性は自動指標では測れない。上記 0% は「ラベリングした合成状況でハードゲートを通らなかった」という設計検査であり、実会話での安全性・面白さの証明ではない。人間評価プロトコルが別途必要。
