# Stage 8 Android モデル引き渡し（ANDROID_MODEL_HANDOFF）

- 実行: `gpu/s8_android.py`（Colab T4 セッションの **CPU** 上で ONNX Runtime / TFLite / PyTorch を実行。**Android実機・APK は未作成・未計測**）。
- 結果: `results/android/android_s8.json`（全数値）, `fixtures_s8.json`（1.6MB）, `results/android/models/` に変換モデル・fixture（`weights/android/` に回収）。`docs/EVENT_SCHEMA.json`（Common Event v1 スキーマ）, `docs/v4_predict.py`（保留v4参照実装）。
- **重要**: サイズは成果物ファイルの実バイト数。レイテンシは Colab VM CPU（ONNX Runtime CPUExecutionProvider / TFLite interpreter）での実測であり、**Android端末の速度ではない**。fp16 ONNX は CPU ORT での実行が不安定（GRUでネイティブクラッシュ）だったため、変換サイズ・op のみ検証し CPU タスク精度は未評価（GPU/NNAPI向け）。

## 1. 成果モデルの仕様（入出力・前処理・閾値・タスク精度）

### 1.1 視覚 S8-CNN（推奨・本命の軽量視覚注意モデル）
- 構造: 差分マップ CNN（79,537 params, 3 conv blocks + adaptive pool(2,3) + FC 48 + FC 1）。入力は2フレームから作る4ch特徴マップ。
- 入力: `input` float32 `[B, 4, 54, 96]`（値域 0–1、uint8 特徴マップを /255）。160×90 の現フレーム/前フレーム RGB から:
  1. 現グレー（cv2 で 54×96 にリサイズし /255）
  2. 前グレー（同上）
  3. `sqrt(max_channel |cur_u8 - prev_u8| / 255)` を 54×96 にリサイズし ×255 して /255
  4. `|Canny(cur_gray,80,160) - Canny(prev_gray,80,160)|` を 54×96 にリサイズし /255
  （`s8_visual.py` の `cnn_input_pair` と同一。88×89 ではなく 54行×96列）
- 出力: `out` float32 `[B, 24]`。**ONNX 出力はロジット**なので sigmoid を適用して確率（0–1）にする。
- 閾値: **0.81**（OLD ed 校正）。イベント判定は onset 窓（学習/評価と同じ 24フレーム=12秒クリップなら frame 10–12 の最大確率≥.81；実運用では任意の最短持続で）。
- タスク精度（36 NEW 評価クリップ、T4不要・CPU ORT実測）:
  | 変換 | bytes | macro_recall | event_precision | parity vs torch(fp32) |
  |---|---:|---:|---:|---:|
  | fp32 ONNX | 326,855 | **1.0000** | **0.9000** | **0.0** |
  | dynamic INT8 ONNX | 101,317 | 0.9375 | 0.8947 | 0.0564 |
  | static INT8 QDQ ONNX（実特徴校正80本） | 114,970 | 0.8958 | 0.8421 | 0.6245 |
  | fp16 ONNX | 172,933 | —（CPU未実行） | — | — |
- CPU レイテンシ（VM）：fp32 0.77ms / dynINT8 3.49ms / staticINT8 0.48ms（batch1・ウォームアップ後）。**dynamic INT8 は fp32 より遅い**、static INT8 が最速だが精度 −10.4pt。**fp32 326KB が精度・速度・実装単純さのバランス最良**。サイズ最優先なら static INT8（114,970B）または dynamic（101,317B）。
- Stage7 の static INT8 破綻（F1 0.0）は再現せず、**実特徴校正＋正しい `calibrate_method=MinMax` で static QDQ が機能**することを確認（CNN .8958、ただし fp32 より低下する変換もある: MLP .0056→.0139 は改善、TCN .1028→.175、GRU 同等 .225、Transformer .3833→.7889/精度低下あり）。

### 1.2 視覚 S8-HGB8（参照・高精度重視）
- `s8_vis_hgb.json`（sklearn HistGradientBoosting の JSON エクスポート、1,693,766B、sha256 `10c190a12b4fc554eb4741bfed43f63aa7982552e242d30874085bd9e2909bab`）。200特徴（50信号×4文脈）。
- 閾値 0.38。拡張macro recall .375 / precision .799、映画scene proxy F1 .7108（`VISUAL_ATTENTION_REPORT.md`）。木構造のため JSON を Java/Kotlin で読むか ONNX TreeEnsemble 変換が必要（未実施）。200特徴抽出（flow/SSIM/MobileNet埋め込み等）が重く、Androidでは CNN が推奨。

### 1.3 軽量時系列モデル（v1蒸留・補助候補）
- 入力共通: `input` float32 `[B,24,200]`（Stage8 200特徴シーケンス）。出力 `out` `[B,24]` ロジット→sigmoid。閾値は各モデル（mlp .63 / tcn .63 / gru .29 / transformer .30）。
- **注意**: いずれも v1 蒸留モデルで性能は低い（v2 はチェックポイントのみで本変換対象外）。CNN が本命。
  | モデル (params) | fp32 bytes | dynINT8 bytes | staticINT8 bytes | fp32 recall/prec | dyn recall/prec | static recall/prec |
  |---|---:|---:|---:|---|---|---|
  | MLP (158,401) | 644,201 | 176,963 | 187,161 | .0056/.0800 | .0056/.0690 | .0139/.1667 |
  | TCN (62,849) | 257,344 | 81,033 | 88,474 | .1028/.5692 | .1472/.5889 | .1750/.5575 |
  | GRU (51,137) | 206,470 | 207,944 | 209,472 | .2250/.4821 | .2250/.4821 | .2250/.4850 |
  | Transformer (83,969) | 229,643 | 109,939 | 141,728 | .3833/.5750 | .4028/.5709 | .7889/.4965 |
  - fp32 ONNX パリティ: MLP 7.3e-7 / TCN 5e-7 / GRU 1.8e-7 / Transformer 3.4e-7（良好）。
  - レイテンシ（CPU, ms/call）: MLP .29/.20/.16、TCN .15/.54/.07、GRU .14/.14/.15、Transformer .25/.28/.25（fp32/dyn/static）。
- MLP の追加検証（Stage7 の検証課題への回答）:
  - **50% プルーニング＋fine-tune**: fp32 641,560B（recall .0667/prec .5217、parity .475）、static INT8 183,146B（recall .1083/prec .5342）。MLP 自体が弱いため絶対性能は低いが、破綻はしない。
  - **QAT**: torch FX-QAT 成功（recall .0306/prec .3235）、STE fake-quant（重み対称int8）成功（recall .1000/prec .5373）。CPU backend 不在の Stage7 失敗は解消。
  - **TFLite（Keras 再実装、sigmoid 出力、parity 1e-6）**: fp32 635,732B（recall .0056/prec .0800）、dynamic INT8 162,920B（.0056/.0690）、full INT8（int8入出力、代表300窓、164,760B、.0083/.1034）。

### 1.4 音響 Conformer-lite MTL（250クラス：ESC-50 0–49 + FSD50K 50–249）
- 入力: `input` float32 `[B, 1, 64, 501]`。16kHz・5秒(80,000サンプル)、n_fft=512/hop=160/n_mels=64/f_min=40/f_max=8000 のメルパワー、`log(m+1e-5)`、クリップ単位で mean/std 正規化。
- 出力: `logits` float32 `[B, 125, 250]`。sigmoid 後、ESC は最初の50クラス、FSD は残り200クラス。ESC閾値 0.475（global val）、FSD閾値 0.275。イベントデコード（ESC）は平滑化・ヒステリシス・per-class閾値（`AUDIO_EVENT_REPORT.md`）。
- 精度・サイズ（held-out: ESC 90混合 + FSD 160メル、CPU実測）:
  | 変換 | bytes | ESC macro-F1 | FSD macro-F1 | ESC event F1 (P/R) | onset MAE | parity | CPU latency/5s |
  |---|---:|---:|---:|---|---:|---:|---:|
  | fp32 ONNX | 2,425,977 | .4169 | .1796 | .2873 (.229/.385) | .566 s | 1e-6 | **9.08 ms** |
  | dynamic INT8 | 736,828 | .4176 | .1789 | .2878 (.230/.385) | .579 s | .0829 | **54.04 ms（約6倍遅い）** |
  | static INT8 QDQ（実メル16本校正） | 815,969 | .3998 | .1628 | .2655 (.208/.366) | .641 s | .8848 | 9.38 ms |
  | fp16 ONNX | 1,249,777 | —（CPU未実行） | — | — | — | — | — |
- 推奨: **fp32 ONNX（2.43MB）が精度・速度最良**。サイズ削減なら static INT8（−1.7pt ESC/−1.7pt FSD、同速度）または dynamic INT8（精度同等だが**6倍遅い**ので非推奨）。ESC-50 由来のため**非商用研究限定**。

### 1.5 ReID / Stage7成果物（参考）

- `weights/tracking/s8_reid_mobilenet.pt`（4.81MB、MOT17 clean split 研究限定）と `s6_reid_mobilenetv3_ce_int8.onnx`（Stage7）は high-accuracy バンドルに同梱。ONNX変換は本Phaseでは未実施（前バンドルは Stage7 変換物を参照）。MOT17 non-commercial。

## 2. バンドル（3段階、すべてサイズ目標達成・重複ファイルなし）
| バンドル | 実バイト | MB | ファイル数 | ねらい |
|---|---:|---:|---:|---|
| ultra_light_5mb | **1,459,823** | 1.392 | 5 | INT8/TFLite のみ: vis_mlp_static_int8.onnx, vis_mlp_dyn_int8.onnx, vis_mlp_tflite_fullint8.tflite, vis_cnn_static_int8.onnx, audio_student_static_int8.onnx |
| standard_15mb | **7,626,028** | 7.273 | 13 | 上記 + vis_mlp_fp32/tflite_fp32, vis_tcn/gru/transformer_static_int8, vis_cnn_fp32, audio_student_fp32, s8_vis_hgb.json |
| high_accuracy_30mb | **21,918,674** | 20.903 | 30 | standard + pruned50(mlp fp32/static), tcn/gru/transformer fp32, vis_cnn_dyn_int8, audio_student dyn_int8/fp16, Stage7 frame MLP/HGB7, 教師ヘッド4種, Stage6/7 ReID |

- **注意**: ultra/standard の vis_mlp 系は性能が非常に低い（v1蒸留MLP）。視覚注意の実用候補は `vis_cnn_*`。バンドル内容の詳細は `android_s8.json` の `bundles[tier].files[]`（file/bytes/sha256/license）。
- **ライセンス**: 視覚 CNN/時系列/HGB は Blender CC-BY + 合成イベント学習で比較的自由（研究成果物）。**音響生徒・教師ヘッドは ESC-50 CC BY-NC 4.0 由来で非商用研究限定**。MOT17 重み・YOLO 重み（AGPL-3.0/MOT17）は研究限定。Android商用統合前に ESC-50 を除いた再学習・AGPL の整理が必要（`LICENSE_AUDIT.md`）。

## 3. Fixtures と検証方法
- `fixtures_s8.json`: 視覚5種（vis_mlp_fp32/dyn/static, vis_tcn_fp32/static）+ vis_cnn_fp32 の入力例4件と **sigmoid後 expected_prob**、音響3種（fp32/dyn/static）の入力メル2件（fp16 JSON）と `expected_esc_clip_top5`・出力形状。
- 追加: `visual_fixture.json`（visual_eval_dataのX8入力＋torch期待値）, `audio_fixture.npz`（audio_eval_dataのメル入力＋期待確率）、`results/android/fixtures_s8.json`。
- 検証水位: fp32 ONNX は PyTorch と最大絶対誤差 1e-6 以下（視覚: MLP 7e-7 / CNN 0.0 / TCN 5e-7 / GRU 1.8e-7 / Transformer 3.4e-7、音響 1e-6）。量子化後は parity が大きくなる（static CNN .62 等）ため、**タスク指標（recall/precision/F1）で判断する**こと。
- 注意: 視覚 ONNX の生出力はロジット。fixture の `expected_prob` は sigmoid 適用後。Android実装では logits→sigmoid を忘れない。

## 4. イベントスキーマと Android 移植手順（構造化イベント出力）
1. **イベントスキーマ**: `docs/EVENT_SCHEMA.json`（Engawa Common Event v1, JSON Schema 2020-12）。必須: `event_id, session_id, event_type, media_ms, available_ms, source, confidence, entity_ids, attributes, evidence_ids, expires_at, model_version, state`。`state` は observed/inferred/uncertain/retracted。イベント種別は scene_cut, screen_change, visual_object, person_track, person_reentry, speech_segment, speaker_turn, audio_event, audio_overlap, asr_segment, game_state, hud_value, game_event, contradiction, retraction, memory_item, memory_retrieval, reaction_candidate, importance_event。`source` は vad/asr/audio_model/vision_model/ocr/tracker/heuristic/memory/game_internal/teacher_model/user/cloud_perception。
2. **Android 側の推奨構成**:
   - 画面: `vis_cnn_fp32.onnx`（326,855B、閾値 .81、24フレーム=12秒毎に評価、または 2fps で 4ch 特徴を生成）で `importance_event`（`screen_change`/UI変化）を生成。TensorFlow Lite 化する場合は CNN の ONNX→TFLite 変換が必要（本PhaseはMLPのみTFLite化実証）。CPUなら ONNX Runtime Mobile または NNAPI 経由。
   - 音響: `audio_student_fp32.onnx`（2.43MB、5秒窓・2.5秒hop）で `audio_event`（attributes: label, confidence, esc/fsd class index, interval）。ESC閾値 .475/FSD .275。asr_segment は別経路（Whisper/SenseVoice等の端末ASR）と分離。
   - イベント出力: 上記 Common Event v1 に従い、`media_ms`/`available_ms` を分離、`confidence` は校正値、`state` を observed/inferred で区別。`model_version` に `s8-cnn-fp32-onnx-v1` 等を記録。
   - メモリ/反応: 保留 v4 相当の棄却ロジックは `docs/v4_predict.py`（pure stdlib）を参照可能（Android移植は Kotlin 等で再実装）。
3. **移植チェックリスト**:
   - [ ] 入力前処理を Python と一致（CNN の 4ch 生成・/255、音響の log-mel 正規化）。
   - [ ] ONNX/TFLite の入出力名・形状・ロジット→sigmoid を確認。
   - [ ] `fixtures_s8.json` / `audio_fixture.npz` で parity（fp32 は 1e-5 以下、量子化は許容差を決めてタスク指標で確認）。
   - [ ] 閾値・校正は開発セットで固定し、端末実測（CPU/NNAPI）でレイテンシ・RAM・発熱を再計測（本Phaseは VM CPU のみ）。
   - [ ] ライセンス確認（音響は非商用、ReID/YOLO は研究限定、ESC-50 除去再学習の要否）。
4. **本Phaseの限界**: Android実機・APKなし。NNAPI/XNNPACK/CPU 実機レイテンシ未計測。fp16 ONNX は CPU 未評価。TFLite は視覚 MLP のみ。A/Vイベント統合の端末実装・E2E電力は未実施。**サイズだけでモデルを採用せず、タスク精度・遅延・RAM・変換パリティで選ぶこと**（推奨: 視覚は CNN fp32、音響は fp32、サイズ制約時は CNN static INT8 + audio static INT8）。
