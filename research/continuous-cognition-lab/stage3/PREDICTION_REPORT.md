# Stage 3 予測レポート（Phase 5・検索予測質問）

## 1. 世界モデルのオンライン予測（合成潜在ルール環境、32×240 step）
- スクリプト: `scripts/run_world_model_eval.py`、結果: `results/world_model_eval.json`。
| バリアント | Brier | Accuracy | 後半成功率 | 復帰平均 step | ドリフト検出 |
|---|---|---|---|---|---|
| majority_markov | .2541 | .4991 | .4917 | 2.004 | .000 |
| observational_correlation | .1287 | .8049 | .8094 | 1.364 | .000 |
| structured_no_intervention | .0934 | .8946 | .8945 | 1.113 | .156 |
| structured_with_intervention | **.0927** | .8943 | .8466 | 1.155 | .188 |
| structured_intervention_rule_change | .1232 | .8523 | .7760 | 1.361 | **.875** |

- 較正: `structured_with_intervention` の ECE **.0079**（平均確信度 .6926 / 平均正解率 .6990、n=7680）。確信度は過大・過小に大きく偏っていない（合成内）。
- 予測は介入により短期の後半成功率が低下（.895→.847）したが、ルール変化時のドリフト検出は .875 に向上。予測の不確実性を保留（保留率 .060〜.073）として表現できる。
- 状態変化からの復帰平均 step は structured_no_intervention が最短 1.113、majority 2.004。

## 2. 検索における予測 vs 事実の区別（Stage2 独立パイロット）
- M_v3_full: `prediction_fact` 20 問の all_query_success **.900**（M_v1_lex と同等、型的フィルタに依存）。
- 型フィルタ除去（M_v3_no_type）では全体 −5.3pt。予測と結果の混同を避ける型情報が重要。
- Stage2 メモリ評価（統制 v2 5seed）: 統制 full_raw で `prediction_fact_confusion_rate` **.000**、全会話で予測-事実混同なし（合成）。

## 3. 検索の予測質問（Stage2 独立 272 問のうち prediction_fact 20 問）
- M_v1_lex（再現）**.900**、M_v3_full **.900**（改善なし、20 問中 18 問）。予測質問では M_v3 の因果・伏線リゾルバは寄与しなかった。
- 型フィルタ除去時は全体が .853→.798 に低下し、予測/事実の型区別の重要性が示唆される（合成・公開パイロット内）。

## 4. 未実施・限界
- 実ゲーム・実映像での未来予測評価は未実施。
- 合成潜在ルール環境のみの精度・較正であり、現実の非定常環境を代表しない。
- 予測の長期ホライズン・反事実予測・人手評価は未実施。
