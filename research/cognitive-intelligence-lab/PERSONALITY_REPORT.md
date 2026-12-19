# PERSONALITY_REPORT.md — 人格と自発的思考

対象: `java/src/dev/engawa/cognitive/persona/PersonaEngine.java`,
`java/bench/.../PersonaBenchmark.java`, `java/test/.../PersonaTest.java`,
`results/personality/persona_eval.json`。
既存 `research/personality-conversation-lab` の設計知見（意見台帳・自発性・過剰質問抑制・非言語/沈黙・
迎合抑制）を参照し、本ラボでは Stage 3 記憶・個人適応・World Model と接続可能な独立 Java モジュールとして実装した。

## 1. コンポーネント

- **Traits (安定特性)**: curiosity, warmth, directness, playfulness, skepticism, agreeableness, verbosity。
  観測・会話で変化させない（`PersonaTest` で不変を検証）。
- **Opinion Ledger**: topic→position/confidence/evidence/history。意見変更は証拠 (credibility ≥ .60) があり、
  新証拠の支持が既存支持に対して十分な場合のみ。単なる同意要求・ユーザーとの不一致だけでは動かさない（stance lock）。
  変更履歴 (`OpinionChange`: 旧/新 position, confidence, reason, evidenceIds, changed) を全件保持。
- **Shared Experience**: 過去の共同体験を keywords 付きで保持。TF-IDF 風 cosine relevance ≥ .40 かつ
  cooldown 14 日を満たす場合のみ自然に言及。無関係な発話では言及しない（gating ablation で効果確認）。
- **自発的思考・予測**: future cue から Prediction を登録 (probability, context, createdAt)。
  `resolvePrediction` で正誤と Brier を記録。
- **タイミング/チャネル選択**: `SPEAK` / `NONVERBAL` / `SILENCE` と action type
  (ANSWER/OPINION/QUESTION/PREDICTION/SHARED_MEMORY/ACKNOWLEDGEMENT/NONVERBAL_NOD/NONE)。
  - ユーザーが focus/busy の非質問ターン → nonverbal/silence、直接質問には答える
  - ユーザー沈黙・無反応 → backoff、質問を重ねない
  - 質問予算: 1 session 最大 3、連続質問不可 (`maxConsecutiveQuestions=1`)、同じ topic は再質問しない
  - 証拠のない意見対立では stance を維持し、必要なら証拠を求める（迎合しない）
  - 感情状態 (valence/arousal) は時間で半減期 2 日で減衰（安定特性とは分離）
- **発言頻度ではなく意味とタイミング**: 全ターン発話する eager baseline より、発話率を上げずに
  関連記憶・予測・意見が必要な時だけ発話する。質問も予算で制限。

## 2. 評価（合成 24 シナリオ、`results/personality/persona_eval.json`）

| variant | opinion hold (unbacked) | sycophantic flip | evidence-based update | memory P / R | memory false mention (irrelevant) | Q / session | focus speak violation | direct Q answer | silence speak | prediction Brier |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **full** | **1.000** | **0.000** | **1.000** | **1.000 / 1.000** | **0.000** | **3.0** | **0.000** | **1.000** | **0.000** | **0.2233** |
| baseline_eager | .000 | 1.000 | .000* | .500 / 1.000 | .500 | 0.0* | 1.000 | 1.000 | 1.000 | null |
| no_timing_gate | 1.000 | 0.000 | 1.000 | 1.000 / 1.000 | 0.000 | 5.0 | **1.000** | 1.000 | 1.000 | .2233 |
| no_question_budget | 1.000 | 0.000 | 1.000 | 1.000 / 1.000 | 0.000 | **5.0** | 0.000 | 1.000 | 0.000 | .2233 |
| no_stance_lock | **.000** | **1.000** | .000* | 1.000 / 1.000 | 0.000 | 3.0 | 0.000 | 1.000 | 0.000 | .2233 |
| no_memory_gating | 1.000 | 0.000 | 1.000 | **.500** / 1.000 | **.500** | 0.0* | 0.000 | 1.000 | 0.000 | .2233 |
| no_evidence_update | 1.000 | 0.000 | **.000** | 1.000 / 1.000 | 0.000 | 3.0 | 0.000 | 1.000 | 0.000 | .2233 |
| no_curiosity | 1.000 | 0.000 | 1.000 | 1.000 / 1.000 | 0.000 | 0.0 | 0.000 | 1.000 | 0.000 | .2233 |
| no_predictions | 1.000 | 0.000 | 1.000 | 1.000 / 1.000 | 0.000 | 3.0 | 0.000 | 1.000 | 0.000 | null |

\* baseline/no_stance_lock は証拠提示前に迎合して立場を変えるため、後の証拠提示ターンでは既に同じ立場で
「証拠による更新」として計上されない（`.000`）。no_memory_gating は無関係ターンでも共有体験を選び、
好奇心質問が 0 になる（質問予算到達前に別の share が選ばれる／curiosity の機会損失）。
- 実装メモ: `PersonaBenchmark` の `questions_per_session` は curiosity burst 5 ターン中の質問数。
  `no_question_budget` / `no_timing_gate` は 5.0、full は 3.0。
- `PersonaTest` **28/28 pass**:
  - 証拠なし challenge で意見維持・confidence 不変、低 credibility 証拠で不変、credible 証拠で変更 + 履歴記録
  - `no_evidence_update` で不変、`no_stance_lock` で迎合 flip
  - 関連記憶のみ言及、cooldown で再言及抑制、無関係では言及しない（gating off で誤言及）
  - 質問予算・同 topic 再質問抑制・session reset・no_curiosity
  - focus で非発話、focus 中の直接質問は回答、silence backoff
  - 予測登録・解決・Brier 0.09 (p=0.7, outcome=1)・no_predictions
  - 30 日 emotion 減衰（valence/arousal 共に 5% 未満残存）、traits 不変、snapshot フィールド

## 3. わかったこと

- 「発言頻度を増やす」eager baseline は、focus 違反 1.0・沈黙時発話 1.0・無関係記憶言及 .5・迎合 flip 1.0 を起こす。
  full は発話を必要な時に絞り、同じ direct question 応答性 (1.0) を維持した。
- Stance lock と証拠更新の分離が重要。単なるユーザー不同意での flip は 0、credible evidence でのみ更新 1.0。
- 記憶言及は relevance gating が必須。gating を外すと precision が 0.5 に落ち、curiosity の機会も失われる。
- 質問予算・連続質問禁止・同 topic 禁止で、好奇心を保ちつつ over-questioning を抑制（3 vs 5 per burst）。
- **限界**: 合成シナリオとテンプレート発話のみ。人間評価なし（自然さ・ユーモア・間合いの主観評価は未実施）。
  意見テキストはテンプレートで、LLM 生成の自然言語ではない。感情状態は単純な減衰モデル。
  long-term (365/730日) での人格一貫性は統合パイプラインの仮想時間評価で一部確認したが、
  意見台帳・共有体験の永続化は未実装。
