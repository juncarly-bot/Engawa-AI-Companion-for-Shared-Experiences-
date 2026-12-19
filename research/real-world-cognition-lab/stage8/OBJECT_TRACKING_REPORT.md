# Stage 8 物体追跡・ReID レポート（OBJECT_TRACKING_REPORT）

- 実行: `gpu/s8_reid_train.py`（Colab T4、MOT17ダウンロード265秒含む）、`gpu/s8_tracking.py`（515秒）、結果: `results/reid/reid_s8_metrics.json`, `results/tracking/{tracking_s8.json, detector_eval_s8.json}`
- 重み: `weights/tracking/s8_reid_mobilenet.pt` (4.81MB)。MOT17 データ・学習重みは **MOT17 research/non-commercial 限定**。YOLO11s-FT は Ultralytics AGPL-3.0 + MOT17 学習重み（研究限定）。
- MOT17 は人手GT（IoU .5）。dev = MOT17-10/13（閾値・構成選択のみ）、test = MOT17-11-FRCNN（選択後に1回のみ評価）。

## 1. データ漏洩の修正（clean split ReID）
- Stage7 の ReID は dev 10/13 を含む6系列で学習していた（Phase0監査で指摘）。Stage8 は **02, 04, 05, 09 の4系列のみ**（13,028 GTクロップ / 266 ID、ID単位15%を検証分割）で MobileNetV3-small ReID（BNNeck 256→128, CE+triplet, 26 epochs）を再学習。
- 未見系列のGT ReID評価（GTクロップ、query/gallery分割はStage7と同一）:

| 系列 | split | rank1 | mAP | n_query / gallery |
|---|---|---:|---:|---:|
| MOT17-10-FRCNN | dev（完全未見） | .5673 | .3334 | 1,745 / 7,722 |
| MOT17-13-FRCNN | dev（完全未見） | .5678 | .3377 | 1,592 / 7,011 |
| **MOT17-11-FRCNN** | **test（完全未見）** | **.7401** | **.5593** | 1,285 / 5,682 |
- 参考: Stage7 ReID（6系列学習）test11 rank1 .7494 / mAP .5905。学習系列を4系列に減らしても test11 rank1 は −0.9pt に留まり、Stage7 の test11 数値への dev 混入の影響は小さいことが確認された。一方、dev 10/13 は Stage7 の数値（.8138/.847 等、公表値）より大幅に低く、**Stage7 の dev 選択は楽観的だった**ことが定量的に示された。

## 2. 検出器（dev選択・test11）
- 検出器: `public_frcnn`（MOT17公開検出、COCO学習FRCNNでMOT17 GT学習なし）、`yolo11s_ft`（Stage7重み: 02,04,05,09,10,13で学習、**dev漏洩あり・test11は未使用**）、`fused_frcnn_yolo`（公開FRCNN + YOLO11s-FT を IoU≥0.55 でWBF風統合、複数検出器支持に +0.03 スコア）。閾値は dev 10/13 のF1で選択。

| 検出器 | dev選択閾値 | dev F1 (Stage7報告/本再計) | test11 Precision | Recall | F1 | AP50 | detA |
|---|---:|---:|---:|---:|---:|---:|---:|
| public_frcnn | .45 | .6926 | .9758 | .5894 | .7349 | .6059 | .5809 |
| yolo11s_ft（dev漏洩注意） | .25 | .7691 | .8632 | .5886 | .6999 | .6291 | .5384 |
| **fused_frcnn_yolo** | .30 | **.7825** | .9127 | **.6983** | **.7912** | **.7366** | **.6546** |
- 融合検出器が test11 で **F1 .7912 / AP50 .7366 / detA .6546** と、公開FRCNN単体（.7349/.6059/.5809）・Stage7 YOLO単体（.6999/.6291/.5384）を大きく上回った。T4検出時間は YOLO11s-FT 16.6–17.3 ms/frame（896px、JPEGデコード除く）、公開FRCNN検出の推論時間は今回は未計測（Stage7報告値）。

## 3. トラッカー S8Tracker（改善点）
Stage7 の ByteTrack 風トラッカーに以下を追加:
1. **カメラ運動補正（CMC）**: 320×180 位相相関でフレーム間グローバル並進を推定（応答<0.05/移動>60pxは0扱い）し、予測前に全トラックをシフト。
2. **速度減衰**: 未マッチフレームで速度を減衰（vel_damp .6採用）。
3. **マルチプロトタイプ ReID ギャラリー**: トラックごとに直近5特徴を保持し最大類似度で再同定（gallery=5）。
4. **低スコア検出の2段目連合**と**再同定ギャラリー**（score_low=0.1、reid_thr .65、最大age 300、min_hits 3、margin .05）。
5. appearance融合連合（BoT-SORT風）も比較したが dev IDF1 が低く不採用。

- **dev選択**（fused検出器 + s8_reid_clean 埋め込み）: ベース Stage7風（reidのみ, CMCなし）dev IDF1 .4075 → CMC ON .4320 → **combo_a（CMC+vel_damp .6+gallery5+score_low .1）dev IDF1 .4762** を選択。score_low .1 を足した combo_b は同値 .4762 のため combo_a（同値のうちシンプルな方）を主構成とした。
- **テスト11（選択後に1回評価）**:

| 構成 | 検出器 / 埋め込み | dev平均 IDF1 | test11 IDF1 | MOTA | IDSW | 再登場同ID率 | 再登場gap30 | detA | HOTA近似 |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| B0 Stage6等価 ByteTrack | public_frcnn / – | .4609 | .5874 | .5697 | 60 | .3000 | .303 | .5849 | .587 |
| S7風 (public_frcnn + s7_reid) | public_frcnn / s7_reid | .4956 | **.6257** | .5705 | **46** | **.6207** | – | .5836 | .604 |
| S7風 (fused + s8_reid) | fused / s8_reid_clean | .4075 | .5747 | .5988 | 68 | .4194 | – | .6408 | .607 |
| **S8選択 combo_a** | fused / s8_reid_clean | .4762 | **.6241** | **.6313** | 62 | **.5625** | – | **.6578** | **.641** |
| S8 combo_c (score_high .5) | fused / s8_reid_clean | .4605 | .6008 | .6211 | 79 | .5000 | – | .6552 | .627 |
| S8 combo_botsort | fused / s8_reid_clean | .3546 | （未評価） | – | – | dev再登場 .3225 | – | – | – |

（test11 HOTA近似 = sqrt(detA×IDF1)。表内の値は `tracking_s8.json` の実測。Stage7 報告の test11 再登場 .440、IDF1 .5323、IDSW 36 と比較。）
- **判定**:
  - 目標 **独立映像 IDF1 ≥ .70**: 選択 combo_a **.6241**（Stage6 B0 .5874 から +.037、Stage7 選択 .5323 から +.092）。**未達**。ただし test11 HOTA近似 .641、MOTA .631、detA .658 は改善。
  - 目標 **再登場識別 Recall ≥ .60**: 選択 combo_a **.5625**（Stage7 .440 から +.123）。**未達**（+3.8pt 不足）。一方、S7風 public_frcnn+s7_reid は test11 で **.6207** と目標を上回ったが、この構成は dev 選択ではなく（s7_reid が dev 学習済み）、参考値に留める（test11 は s7_reid 未学習なので test11 の .6207 自体は有効な測定）。public_frcnn は YOLO より精度が高く FP が少なく、ReID再同定が効きやすい。
  - IDSW: 選択 combo_a 62（Stage6等価 60 から +2、悪化）。Stage7 の 36 は IDSW を明示的に減らす別構成。**IDSW 50%削減目標は未達**。
  - 処理時間: トラッカー更新は 0.3–0.6 ms/frame（dev、Stage7計測）＋CMC込み。今回 CMC 事前計算は別途（フレーム読み込み含む）。検出器16.6–17.3 ms/frame、ReID特徴抽出は検出ボックス数に依存（fused検出 3系列で埋め込み抽出に約150秒 = 平均65ms/frame相当、T4）。**画面取得（JPEGデコード）→検出→ReID→追跡の合計は単一ストリームで概算80–100ms/frame（T4）で、Android実機では未計測**。
- **失敗・考察**: 検出器融合で recall が .59→.70 に改善したが、追跡のIDF1改善は限定的（+.037）。detA .658 でも IDTP が伸びず、ReIDのドメインギャップ（4系列学習→新規11）と、低スコア検出の過剰な新規ID生成（IDSW 62）がボトルネック。dev選択 combo_a の dev IDF1 .476 は S7風 public+s7reid .496 より低く、**fused検出器はdevで有利でも追跡精度に直結しない**（検出精度とID一貫性の分離）。BoT-SORT 風 appearance 融合は dev IDF1 を下げたが IDSW は 688（Stage6等価 864）と減らしており、IDSW と再登場を優先する用途では再検討の価値がある。
