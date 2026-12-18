# Stage 6 人物・物体追跡再構築レポート（MOT17 人手GT・実映像）

実行: `gpu/s6_tracking_reid.py`（T4 GPU）→ `results/tracking_metrics_mot17.json`, `results/reid_eval.json`, `weights/s6_reid_head_*.pt`。MOT17動画・画像はColab一時取得で**生メディアは非コミット**。MOT17はMOTChallengeの研究・非商用条件（CC BY-NC-SA系）に従い、学習したReIDヘッドも**非商用研究限定**。

## 1. データ・独立性・GT
- **学習（ReIDヘッド）**: MOT17 train `MOT17-02-FRCNN`（600フレーム）・`MOT17-05-FRCNN`（837フレーム）の人手GT人物トラック（class=1、可視GT）。IDは132、サンプリングGTクロップ **2,442**（IDあたり最大14クロップ、フレームを分散）。
- **独立評価**: MOT17 `MOT17-10-FRCNN`（654フレーム、GT検出12,836）・`MOT17-13-FRCNN`（750フレーム、GT検出11,642）。学習に使っていない別映像・別人物。
- 検出器: **MOT17公開FRCNN検出（det.txt）**（スコア付き、FP/FN含む）を使用。これにより **検出誤差と追跡誤差を分離**するため、同じ追跡器を**GT検出（オラクル検出）**でも評価した（追跡のみの上限）。
- 指標定義: IoU≥0.5のフレーム毎Hungarianマッチング。MOTA=1−(FN+FP+IDSW)/GT数。IDF1はマッチ済み検出のGT-ID×予測-ID共起行列からHungarianでIDTPを最大化し `2IDTP/(2IDTP+IDFP+IDFN)`。IDSWは各GTの連続マッチ予測IDの変化数。再登場率はGTマッチ列のフレームギャップ≥10の再登場で同一予測IDを維持した率。HOTAは `sqrt(DetA×IDF1)` の**近似**（公式HOTAではない）。人手动画GTはMOT17公式GT、追跡は我々の簡易実装であり公式TrackEvalと完全一致しない可能性がある。
- **Stage5との違い**: Stage5のproxy-IDF1 .239〜.313は高信頼YOLOS＋Hungarianの**循環的pseudo-GT**だった。Stage6はMOT17の**人手GT**で独立評価し、同条件（FRCNN検出・4fps相当の45秒切り出しではなく連続シーケンス全体）で追跡を再構築した。

## 2. 軽量ReID学習（MobileNetV3-small特徴＋学習ヘッド）
- バックボーン: ImageNet事前学習 `MobileNetV3-small`（特徴576次元、state_dict **3,846,757 B** ≈3.85MB、パラメータ約2.5M? 実測はstate_dictサイズ）。GTクロップを128×64にリサイズしL2正規化特徴を抽出（学習2442クロップ、T4）。
- ヘッド: Linear(576→256)+BN+ReLU+Linear(256→128)、L2正規化。**Triplet（batch-hard, margin .3）／SupCon（温度 .1）／CrossEntropy＋Triplet補助**を各900ステップ（P=16,K=4、AdamW lr2e-3）で学習。保存重みは各 **799,340 / 799,259 / 799,191 B**（T4で各3〜5秒）。
- **学習の結果（失敗を含む）**: 学習ロスは triplet .094、supcon 1.25、ce .025 まで低下したが、**held-out人物IDでのReIDランク1は訓練ヘッドが事前学習MobileNet特徴より悪化**した。
| 埋め込み | MOT17-10 rank1 / mAP | MOT17-13 rank1 / mAP |
|---|---:|---:|
| 色ヒストグラム48次元 | .3632 / .1677 | .3272 / .1618 |
| MobileNetV3 raw（学習なし） | **.4620 / .1918** | **.4456 / .2072** |
| Triplet head（学習） | .2914 / .1211 | .3138 / .1219 |
| SupCon head（学習） | .2481 / .1068 | .2397 / .0942 |
| CE+Triplet head（学習） | .3495 / .1601 | .3496 / .1440 |
- 原因: 学習は132の学習ID上の識別・距離学習に過適合し、未知IDへの汎化が弱い（学習クロップわずか2442、IDあたり~18、同一人物の多様な遮蔽・視点変化が不足）。**「学習すればReIDが良くなる」とは言えない**という実測結果。MobileNet raw が最良の汎用埋め込み。

## 3. 追跡器比較（MOT17独立評価・公開FRCNN検出、全フレーム連続、T4/CPU）
| 追跡器（埋め込み） | MOT17-10 IDF1 / MOTA / IDSW / 再登場同ID / ms/frame | MOT17-13 IDF1 / MOTA / IDSW / 再登場同ID / ms/frame |
|---|---|---|
| IoU greedy | .3878 / .4132 / 460 / .206 / 1.69 | .3530 / .3735 / 918 / .063 / 1.76 |
| Kalman+IoU | .3946 / .4069 / 541 / .078 / 2.67 | .4034 / .3862 / 770 / .038 / 3.43 |
| **ByteTrack風（2段階高/低スコア）** | **.4283 / .4397 / 426 / .075 / 3.59** | **.4621 / .4417 / 618 / .051 / 2.93** |
| OC-SORT風（Triplet/SupCon/CE） | .3946 / .4069 / 541 / .078 / 2.95〜3.27 | .4034 / .3862 / 770 / .038 / 2.89〜2.95（方向整合が未実装のためKalman+IoUと同一数値） |
| BoT-SORT風 color / mobilenet / triplet / supcon / ce | .3382/.3492/.3776/.3693/.3756（最良triplet, MOTA .4133） | .3861/.4013/.4292/.4242/.4321（最良ce .4321, MOTA .4084） |
| DeepSORT風 triplet / supcon / ce | .3780/.3811/.3962（ce最良, MOTA .4077） | .4461/.4319/.4459（triplet .4461, ce .4459, IDSW495） |

- **公開FRCNN検出では全追跡器 IDF1 .34〜.46、目標 .70 未達**。最高は ByteTrack風 **.4283（MOT17-10）/ .4621（MOT17-13）**、MOTA .44、IDSW 426/618。検出Recall/Precisionが低く（DetA≈.52〜.53）、追跡器の差は限定的。
- **GT検出（オラクル）での追跡上限**: Kalman+IoU / ByteTrack風 / OC-SORT風 IDF1 **.930（-10）/ .895（-13）**、MOTA **.9928 / .9740**、IDSW 89/303。**BoT-SORT風 CE** は MOTA **.9982 / .9934**、IDSW **20 / 77** とIDスイッチを大幅削減（IDF1 .9185 / .8895）。**追跡器自体は .70 を大きく超えるが、公開検出器の誤りが全体性能を支配**している（検出と追跡の分離結果）。
- 再登場同ID率は FRCNN 条件で .038〜.206 と低く、BoT-SORT/DeepSORT の外観ゲートでも .05〜.14 程度。学習ReIDの汎化不足と検出欠落が原因。色ヒストグラムは BoT-SORT で IDSW をやや減らすが IDF1 は低下。
- 追跡器更新コスト（CPU）は **1.7〜5.8 ms/frame**（FRCNN検出時）。MobileNet特徴抽出は別途 **画像オープン/クロップ12.36 ms + 特徴20.17 ms = 約32.5 ms/frame**（30フレーム計測、T4、ピークVRAM 35.9MB）。エンドツーエンドでは特徴抽出込み約35〜38 ms/frame（T4）。
- モデル容量: MobileNetV3-small state_dict 3.85MB、ReIDヘッド各0.80MB（ONNX量子化は未実施; Phase8で検討）。RAM/VRAMは特徴抽出時35.9MB（T4）。

## 4. 失敗分析と次の改善
- **最大のボトルネックは検出器（FRCNN公開検出）**。Stage5のYOLOS-tinyをMOT17に適用すれば検出は改善する可能性があるが、本実験では公開検出を使用して検出/追跡を分離した。次回はYOLOv8/RT-DETR等のオープン検出器をMOT17でファインチューニングし、検出と追跡を同時改善する必要。
- **ReIDヘッドの過学習**: 学習クロップ2442・ID132では未知IDに汎化しない。MOT17の他シーケンス追加、データ拡張（色・遮蔽・クロップ拡大）、ArcFace/ProxyAnchor等の損失、またはOSNet等のReID専用事前学習モデルの導入が必要。
- **OC-SORT風の方向整合は未実装**のため数値がKalman+IoUと同一。実装の完全性を明記。
- バイトトラックの2段階は有効（FRCNN検出で最高IDF1）。追跡のみならBoT-SORT風CEがIDSW・MOTA最良で、外観特徴は検出が良い条件で効く。
- 未実施: MOT17公式TrackEvalによる厳密MOTA/HOTA/IDF1照合、MOT20/DanceTrack、TAO、実ゲームキャラクター追跡、遮蔽・服装変化・交差のサブセット別分析、Android実機速度。
