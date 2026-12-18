# Stage 4 蒸留レポート

## 1. 方針
- 指示: 教師データの量より品質・多様性を優先し、500→2,000→5,000→10,000→15,000 と段階拡張し、各段階で独立ソース評価を行い、汎化が改善しなければ追加を停止する。
- **Stage4 の判断: 500件から先へ拡張せず**。Stage3 の 500件教師v2ラベル上で特徴量を改良して再評価したが、独立ソース（sourceグループCV / old↔new / leave-one-genre-out）の Macro-F1 は目標 .70 に遠く、追加データ拡張の前提（改善確認）を満たさなかったため。**2,000件以上は未実施**。

## 2. 実施内容（CPU、`scripts/run_distill_stage4.py` → `results/stage4_distill_eval.json`）
- 特徴量: 578次元 = 文字 unigram/bigram/trigram ハッシュ 512次元 + 手作り14特徴（長さ・感嘆/疑問符・引用符・数字・カタカナ/漢字量・モダリティ・型マーカー） + 感情/重要語52語カウント。
- タスク: `reaction_non_silent`（陽性率 .320）、`remember_true`（陽性率 .424）。500件、sourceグループ = old314 vs 合成16ジャンル。
- モデル: Rule、LogisticRegression、DecisionTree(depth5)、GBDT(100 trees, depth2)、MLP(48)。
- 保存重み: `results/stage4_reaction_non_silent_linear_weights.json`（5,997 B）、`results/stage4_remember_true_linear_weights.json`（6,003 B）。INT8量子化サイズ 618 B。**独立評価提出物には未使用**（OOD未達のため）。

## 3. 結果（macro F1）
### reaction_non_silent
| モデル | ランダム5-fold平均±std | sourceグループ5-fold | old→new | new→old | leave-one-genre-out平均 | 備考 |
|---|---|---|---|---|---|---|
| Rule | .6163（教師一致F1） | — | — | — | — | 参考 |
| LogisticRegression | **.7218** ± .0432 | **.4782** ± .0670 | .1579 | .3752 | .5302 | JSON 6.0 KB, INT8 .7209 (618 B) |
| DecisionTree | .6847 ± .0584 | .4870 ± .0426 | .4701 | .5611 | .4371 | 約10 KB相当 |
| GBDT | .7373 ± .0305 | .4874 ± .0450 | .5269 | .5329 | .4604 | 569 KB相当 |
| MLP | **.7643** ± .0329 | **.6006** ± .0932 | .3317 | .4666 | **.6059** | 907 KB相当 |

### remember_true
| モデル | ランダム5-fold平均±std | sourceグループ5-fold | old→new | new→old | leave-one-genre-out平均 | 備考 |
|---|---|---|---|---|---|---|
| Rule | .5416（教師一致F1） | — | — | — | — | 参考 |
| LogisticRegression | **.7621** ± .0329 | **.4142** ± .0553 | .2185 | .3360 | .4755 | JSON 6.0 KB, INT8 .7590 (618 B) |
| DecisionTree | .7019 ± .0301 | .5802 ± .0823 | .5355 | .5268 | .5705 | 約11.5 KB相当 |
| GBDT | .7516 ± .0388 | .4354 ± .0644 | .4369 | .3583 | .4140 | 569 KB相当 |
| MLP | **.7720** ± .0331 | **.5776** ± .1379 | .5424 | .3291 | **.6279** | 907 KB相当 |

## 4. Stage3 からの変化・知見
- ランダムCVでは Stage3 の線形（reaction .649 / remember .692）から Stage4 改良特徴で **.722 / .762** に改善。INT8 でも低下なし（.721 / .759）。
- しかし **sourceグループCV は reaction .42〜.60、remember .41〜.58**、**old→new / new→old は .16〜.56**。ランダムCVの向上は主に同一source内の語彙相関への適合であり、独立ソース性能は目標 .70 に未達。
- 最良の独立ソース指標でも MLP .6006（reaction）、.5776（remember）/ DT .5802（remember）。MLPはパラメータ約907KBでAndroid常時実行には重く、線形は6KBで軽いがOOD .16〜.38と弱い。
- **結論**: 独立ソース評価が改善しないため、指示に従いデータ拡張（2,000件以上）を停止。蒸留モデルはルール＋構造化検索の補助に留め、本番判断・独立評価の主経路には置かない。

## 5. 未実施・限界
- 2,000 / 5,000 / 10,000 / 15,000件の段階拡張は未実施。
- 時系列モデル・小型Transformer（Stage4新規）・枝刈り・FP16量子化の比較は未実施（Stage3の小型Transformer参考値: reaction .691 / remember .709）。
- 人手ゴールドによる蒸留精度検証、Android実機での推論速度は未実施。重みは文字ハッシュ特徴に依存し、ドメイン外で崩れやすい。
