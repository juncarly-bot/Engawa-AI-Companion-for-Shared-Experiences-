# Stage 4 OOD 評価レポート

## 1. 評価条件
- 教師v2ラベル 500件（old314 = Stage2由来、new186 = Stage3合成16ジャンル）。
- 交差評価: `old→new`（Stage2分布で学習し合成多様16ジャンルでテスト）、`new→old`、`leave-one-genre-out`（合成16ジャンルの1つを抜いてテスト、平均・最小）、`source-grouped 5-fold CV`（source/ジャンル単位で分割）。
- ラベルは教師モデル生成で、人手ゴールドではない（自己整合バイアスを含む）。実作品・封印評価のOODではない。
- 実行: `scripts/run_distill_stage4.py` → `results/stage4_distill_eval.json`。

## 2. 結果（macro F1、Stage4 578次元特徴）
| タスク | モデル | sourceグループCV | old→new | new→old | leave-one-genre-out平均 |
|---|---|---|---|---|---|
| reaction | Rule | — | .4513* | .5671* | — |
| reaction | LogisticRegression | .4782 | .1579 | .3752 | .5302 |
| reaction | DecisionTree | .4870 | .4701 | .5611 | .4371 |
| reaction | GBDT | .4874 | .5269 | .5329 | .4604 |
| reaction | MLP | **.6006** | .3317 | .4666 | **.6059** |
| remember | Rule | — | .4188* | .5667* | — |
| remember | LogisticRegression | .4142 | .2185 | .3360 | .4755 |
| remember | DecisionTree | .5802 | .5355 | .5268 | .5705 |
| remember | GBDT | .4354 | .4369 | .3583 | .4140 |
| remember | MLP | **.5776** | **.5424** | .3291 | **.6279** |
（* Rule の old→new / new→old は Stage3 評価時の同一ラベルに対する値）

## 3. 知見
- **独立ソース Macro-F1 の最高値は .6279（MLP, remember leave-one-genre-out）だが、平均 .6006（MLP, reaction sourceグループCV）、線形では .16〜.48**。研究目標 .70 は未達。
- Stage3 の単純特徴（線形 old→new .362 / .546）から Stage4 改良特徴は old→new で悪化（.158 / .219）。特徴量を増やしても転移は改善せず、むしろ source 固有の語彙に過適合した。
- MLP は sourceグループ CV で最も高いが、約907KB・OOD方向依存が大きく、Android常時実行には重い。軽量線形は OOD が弱すぎる。
- Stage3 で確認した「ランダムCVとOODの大きな差」はStage4でも再確認された。**データ拡張より先に、独立ソース・実作品ラベルの整備が必要**。

## 4. 未実施・限界
- 実作品（アニメ・映画・ゲーム）での独立ソース評価は未実施。
- 人手ゴールド、時系列モデル、別教師モデルとの比較は未実施。
- 数値はすべて教師モデル生成ラベルに対する自己整合的評価であり、真の人間判断への汎化を保証しない。
