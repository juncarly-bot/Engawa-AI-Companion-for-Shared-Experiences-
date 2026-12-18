# Stage 3 蒸留レポート（Phase 8）

> **注意**: 蒸留データは教師 v2 ラベル 500 件（Stage2 既存 314 ＋ Stage3 合成 186）。**人手ゴールドではない**。評価はランダム 5-fold CV（seed 42/101）と source グループ 5-fold CV（GroupKFold）で、Astra 封印評価や実作品性能ではない。

## 1. 設定
- スクリプト: `scripts/run_teacher_quality_distill.py`、結果: `results/stage3_distill_eval.json`、`results/teacher_quality_eval.json`。
- 特徴量: 256 次元文字/文字 bigram ハッシュ＋手作り特徴（長さ・！？・数字数・kind one-hot・位置・感情/重要語 26 語カウント）＝289 次元、CPU。
- タスク:
  1. `reaction_non_silent`（positive 160 / negative 340; abstain は negative 扱い）
  2. `remember_true`（positive 212 / negative 288）
- モデル: Rule baseline、LogisticRegression（C=0.5, balanced）、DecisionTree（depth 4）、GBDT（80 trees, depth 2, lr .05）、MLP（32 hidden）、SmallTransformer（1 layer, d_model 32, 4 heads, 60 epochs, CPU, seed42 5-fold）。
- INT8 量子化: 線形重みを対称 8bit 量子化（per-vector scale）。

## 2. 結果（macro F1）
### reaction_non_silent
| モデル | ランダム CV | source グループ CV | INT8 後 | サイズ |
|---|---|---|---|---|
| Rule baseline | .5775 | — | — | 0 B |
| LogisticRegression | .6492 | .4198 | .6495（低下なし） | **3,082 B** |
| DecisionTree | **.7209** | **.5294** | — | 6,503 B |
| GBDT | .7251 | .4694 | — | 271,886 B |
| MLP | **.7293** | .4867 | — | 320,422 B |
| SmallTransformer | .6913 | 未計測 | — | — |

### remember_true
| モデル | ランダム CV | source グループ CV | INT8 後 | サイズ |
|---|---|---|---|---|
| Rule baseline | .5608 | — | — | 0 B |
| LogisticRegression | .6924 | .4005 | .6984（低下なし） | **3,063 B** |
| DecisionTree | **.7781** | **.5731** | — | 6,279 B |
| GBDT | **.7817** | .4536 | — | 271,886 B |
| MLP | .7521 | .4143 | — | 319,413 B |
| SmallTransformer | .7093 | 未計測 | — | — |

## 3. 知見
- ランダム CV では GBDT / MLP / DecisionTree が .72〜.78 と高いが、**source グループ CV では全モデルが .40〜.57 に急落**。ランダム CV の高スコアは同一 source 内のテンプレート/語彙相関に依存しており、新 source への汎化を意味しない。
- 線形モデル（LogisticRegression）は 3 KB の JSON 重みで、ランダム CV .65〜.69、source グループ CV .40〜.42。INT8 量子化で性能低下は実質ゼロ（反而 +0.0003〜+0.006）。ルールベース（.58/.56）は線形より低い。
- DecisionTree は小さめ（6.3 KB）で source グループ CV が最も高い（.53/.57）が、それでも実用精度とは言い難い。
- SmallTransformer は .69〜.71 で軽量線形より高いが GBDT/MLP 級ではなく、重みサイズ・CPU/端末コストを考えると決定打ではない。
- Stage2 蒸留（314 件、v1 ラベル、speak ゲート 2 クラス）の参考値: ルール .4495、線形 .7331±.0522（3,003 B、INT8 低下 0）、DT .6622、GBDT .7417、MLP .7841、leave-one-source-out 線形 .235〜.455 / GBDT .380〜.612。**Stage2 から改善したのはラベル品質（remember バイアス低減）と source グループ CV の明示であり、蒸留モデルの実力が大きく向上したわけではない**。

## 4. 保存モデル（軽量重み）
- `results/distilled_stage3_reaction_non_silent_linear_weights.json`（3,082 B）
- `results/distilled_stage3_remember_true_linear_weights.json`（3,063 B）
- 形式: `task`, `model`, `feature_dim` 289, `hash_dim` 256, `lexicon`, `coef`(289), `intercept`。**注意**: 本重みは独立評価提出物 `independent_submission/` には使っていない（汎化未検証のため。`config.json` 参照）。

## 5. 未実施・限界
- 蒸留ラベルは 500 件のみ（5000〜15000 未達）。人手ゴールド・実作品ラベルなし。
- 重みは文字ハッシュ特徴に依存し、分布外の語彙・言語・作品には弱い（OOD 評価参照）。
- Android 実機での量子化重み推論速度・メモリは未計測。
