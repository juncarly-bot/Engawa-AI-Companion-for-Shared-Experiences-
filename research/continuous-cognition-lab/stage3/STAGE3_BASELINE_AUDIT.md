# Stage 3 ベースライン監査（Phase 0）

## 実施内容
- 実行スクリプト: `scripts/phase0_baseline.py`、結果: `results/phase0_reproduction.json`。
- 使用 Python: 3.15.2（研究ワークツリーの venv）。Stage2 資産は `research/continuous-cognition-lab/stage2/` を読み取り専用で参照（SHA-256 記録済み）。
- Stage2 独立パイロット（`stage2/data/independent_v2`）は 297 records / 272 queries / 272 answerable / 0 reject。Stage2 学習プール（254 distill labels 等）と独立スイート本文の完全一致重複は **0**。
- `M_v1_lex` を Stage3 ワークツリー内で再実行し、保存済み `stage2_independent.json` の予測と **272/272 問 top-10 一致**。all-query success は再計算 **0.8456**、保存値 **0.845588** と一致。
- 独立スイート質問種別: single_hop 13, alias 5, knowledge_update 14, temporal 1, causal 14, prediction_fact 20, opinion_holder 10, foreshadow 3, number_span 21, av_visual 15, av_audio 8, order 126, proper_span 12, keyword_lookup 10。

## 未取得・未アクセス資産（正直な記録）
- 15000 件データセット: リポジトリ内に存在せず未取得（Stage1/Stage2 探索で確認できたのは 1,911 件の凍結マニフェスト等のみ）。
- Drive 重み: 本環境からアクセス不能。Drive マウント未検証。
- Stage3 封印テスト: 設計上未アクセス。Astra 公開 `STAGE3_RESEARCH_HANDOFF.md` と `interface.py` のみ `astra_handoff/` に UTF-8 で保存・確認。

## 再現性の注意
- Stage2 独立スイートは「独立探索パイロット」であり封印評価ではない。Stage3 の検索比較はこの公開パイロットでの回帰・改善確認であり、汎化性能の独立証明ではない。
- M_v3 の因果・伏線リゾルバは Stage2 独立パイロットの質問種別（causal/foreshadow）を見て設計した経緯があるため、このパイロット上の改善は**探索的・開発内改善**として扱う。
