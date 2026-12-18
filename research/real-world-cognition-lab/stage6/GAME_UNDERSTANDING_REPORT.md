# Stage 6 ゲーム画面理解レポート

実行: `gpu/s6_game.py`（T4、学習7.3秒）、`gpu/s6_export_game.py`（ONNX/INT8）。結果: `results/game_metrics.json`, `results/game_export.json`, `weights/s6_game_hud_cnn.pt`（337,093 B）・`weights/s6_game_hud_cnn.onnx`・`weights/s6_game_hud_cnn_int8.onnx`、`results/game_sample_frames.png`。

## 重要な前提（実ゲームではない）
- **すべて自己作成の合成レンダリング**（`gpu/s6_game.py` のPILプロシージャル描画）であり、**実商用ゲーム・実録画ではない**。実ゲーム理解性能ではない。
- 6ジャンル（rpg, strategy, action, puzzle, simulation, platformer）は**同一の内部状態生成器・HUD描画プリミティブ（HP/MP/resourceバー、スコア、進捗バー、危険アイコン、イベント枠）を共有**し、色・HUDレイアウト・背景シーンだけを変えたもの。したがって「未知タイトル」評価（simulation, platformer）は**別スタイルの未見レンダリングへの汎化**であり、未知のUI文法・未知のゲーム機構への汎化ではない。
- 正解ラベルは生成器の内部状態（HP, MP, resource, score, progress, item_count, danger, event 8種）。入力は128×128→96×96にリサイズしたRGB画像のみ。

## 1. 学習設定
- 学習: 4タイトル（rpg, strategy, action, puzzle）各420フレーム＝**1,680フレーム**。独立評価: 未見2タイトル（simulation, platformer）各420＝**840フレーム**。
- モデル: `GameCNN` **80,847パラメータ**（Conv3×3 ×4段 16/32/64/96＋AdaptiveAvgPool＋FC）。出力: 6状態回帰（sigmoidスケール）、danger 1、event 8クラス。学習12エポック・batch64（T4で7.3秒、色jitter軽微）。
- 比較: 画素線形（16×16間引き画素→RidgeでHP、LogisticRegressionでevent）、フレーム差分（連続フレーム平均絶対差の閾値を学習で校正→any-event二値検出）。

## 2. 結果（未見2タイトル840フレーム、T4実測）
### 2.1 状態回帰・分類
| 指標 | GameCNN | 画素線形 / フレーム差分 |
|---|---:|---:|
| HP MAE（0-100） | **15.50** | 15.95（Ridge） |
| MP MAE | 27.54 | — |
| resource MAE | 5.74 | — |
| score MAE（0-9999） | 1335.8 | — |
| progress MAE（0-100） | 26.34 | — |
| item_count MAE（0-5） | 1.42 | — |
| danger accuracy | .769 | — |
| danger F1 | .804 | — |
| event accuracy | **.9869** | .8381（Logistic） |
| event macro-F1（8クラス平均） | **.874** | .114（Logistic） |
| any-event binary F1 | — | .6984（precision .546 / recall .971、閾値.005） |

- イベント別F1: none .992 / damage 1.0 / heal 1.0 / item_get 1.0 / victory 1.0 / defeat 1.0 / combat_start 1.0 / **combat_end 0.0**（未見タイトルでcombat_endサンプルが11件あるが学習4タイトルに少なく（3〜7件）、一度も正しく当てられなかった）。
- 未見タイトル別: simulation（HP MAE 15.36 / MP 11.67 / score 981.9 / event macro-F1 .874）、platformer（HP 15.63 / MP 43.42 / score 1689.8 / event macro-F1 .874）。
- **読み方**: イベント・dangerは高いが、HP/MP/score/progressの連続値回帰はMAEが大きく、数値の精密読み取りはできていない（HP±15点、progress±26点）。HUDバーの大まかな状態は捉えるが、正確な残量・スコア読取には不十分。**画素線形（event macro-F1 .114）よりCNNが明確に優位**だが、これは同一レンダラ文法の合成画像内での結果。
- 推論（T4）: 単発 **1.161ms/フレーム**、batch128で0.119ms/フレーム、モデル状態337KB。
- 圧縮（`results/game_export.json`）: state fp32 323,388 B（fp16概算 161,694 B）。**ONNX fp32 325,873 B**、**動的INT8 ONNX 96,068 B**。ONNX Runtime CPU単発は fp32 **1.18ms** / INT8 **10.76ms**（INT8は約9倍遅い）。ONNX fp32とPyTorchの最大絶対差 6e-6。ONNX/INT8のCPU計測はColab VM上であり**Android端末実測ではない**。

## 3. 限界・未実施
- **実商用ゲーム・実録画は未評価**。実ゲームの多様なUI（テキスト・ミニマップ・アイコン・動的HUD・解像度差・圧縮歪み）への汎化は不明。
- 同一レンダラ由来のため、スタイル違いへの汎化は測れても「未知タイトル」への真の汎化の証拠にはならない。実ゲームのスクリーンショット取得・ライセンス・ラベル作成が必要。
- HP/MP/score等の精密回帰は弱い。テキストOCR・HUD要素検出・時系列平滑化（前フレームとの整合）は未導入。
- 未実施: 時系列モデル（ConvLSTM/Transformer）による状態追跡、イベント不均衡対策（combat_end F1 0）、複数seed・ハイパラ探索、Androidでのレイテンシ実測。
