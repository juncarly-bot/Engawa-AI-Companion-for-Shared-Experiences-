# Stage 3 OOD 汎化レポート（Phase 8/9）

> **注意**: 教師 v2 ラベル 500 件内の source 分割（old314 vs new186、および合成 16 ジャンル）による交差評価。実作品・封印評価の OOD 性能ではない。ラベル自体がモデル生成で人手ゴールドではない。

## 1. 実施内容
- スクリプト: `scripts/run_ood_generalization.py`、結果: `results/ood_generalization_eval.json`。
- 条件:
  - `old -> new`: Stage2 既存 314 件で学習し、Stage3 合成多様 186 件でテスト。
  - `new -> old`: 逆方向。
  - `leave-one-genre-out`: 合成 186 件を 16 ジャンルに分け、1 ジャンルを抜いて学習・テスト（マクロ F1 平均）。
  - ルールベース・多数派ベースラインと比較。

## 2. 結果（macro F1）
### reaction_non_silent
| モデル | old→new | new→old | leave-one-genre-out 平均 |
|---|---|---|---|
| 多数派ベースライン | .4513 | — | — |
| Rule baseline | .4513 | .5671 | — |
| LogisticRegression | .3616 | .2940 | .4331 |
| DecisionTree | .3759 | .5170 | .4959 |
| GBDT | .4464 | .5548 | .4270 |
| MLP | .2947 | .4150 | .4820 |

### remember_true
| モデル | old→new | new→old | leave-one-genre-out 平均 |
|---|---|---|---|
| 多数派ベースライン | .2185 | — | — |
| Rule baseline | .4188 | .5667 | — |
| LogisticRegression | **.5458** | .3291 | .4022 |
| DecisionTree | .4058 | .4749 | **.6299** |
| GBDT | .4132 | .4802 | .4451 |
| MLP | .5458 | .3321 | .4726 |

- ランダム CV の .72〜.78 は OOD では再現されず、**reaction_non_silent は多数派ベースライン（.451）と同程度以下**（線形 .362、GBDT .446、ルール .451）に落ちた。
- `remember_true` は old→new で線形/MLP .546、ルール .419 を上回るが、new→old では .329 に低下。ジャンルをまたぐと DecisionTree .63 が最も高いが、方向・タスクで大きく変動する。
- `new -> old` が全体的に低い（モデル .29〜.55）: 合成多様データ 186 件だけでは Stage2 既存分布に転移しにくい。

## 3. 知見
- **Stage3 の蒸留モデルは、同一 source 内のランダム CV では良く見えるが、source/ジャンルをまたぐと実用精度に届かない**。OOD 評価を必須にすべきという Stage2 の教訓を、v2 ラベルでも再確認した。
- ルールベースが OOD で線形を上回る場面（reaction old→new .451 vs .362）があり、「軽量学習モデルが常にルールより優れる」わけではない。
- source グループ CV（`DISTILLATION_REPORT.md`: 線形 .40〜.42、DT .53〜.57）と本 OOD の低さは整合的。
- したがって、蒸留モデルを独立評価・実機の主経路に据えるべきではない（現時点）。ルール＋検索＋明示的構造化が主、学習モデルは補助という位置づけ。

## 4. 限界
- ラベルはすべて教師モデル v2 生成であり、OOD の「正解」が教師自身の判断である（自己整合バイアス）。
- 真の実作品 OOD・人間ラベル OOD・多言語 OOD は未実施。Astra 封印評価は未実施。
