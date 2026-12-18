# Stage 7 Androidモデル引き渡し（ANDROID_MODEL_HANDOFF）

実行: `gpu/s7_android.py`（Colab T4セッション内CPU、Colab VM上でONNX Runtime/PyTorch/TFLite計測）。結果: `results/android_lightweight_s7.json`、`results/frame_mlp80_recovery.json`、`weights/android/`（43ファイル・19,189,155B、`android_bundle.tar.gz`と同一内容）、`weights/s7_frame_mlp80.pt/.onnx`、`weights/s7_frame_mlp80_int8.onnx`、`weights/s7_frame_mlp80_pruned50.pt`。**Android本体・アプリ・APKは変更・作成していない**。以下は研究試作モデルの引き渡し仕様であり、実機検証は未実施。

## 1. 引き渡し成果物一覧（`weights/android/`）
| グループ | ファイル（主なもの） | サイズ | ライセンス/制約 |
|---|---|---:|---|
| 画面変化 蒸留MLP | `frame_mlp80_fp32.tflite` 31,176B / `frame_mlp80_dynamic_int8.tflite` 10,904B / `frame_mlp80_full_int8.tflite` 12,192B / `frame_mlp80_fp16.onnx` 16,298B / `frame_mlp80_int8_static.onnx` 10,568B / `frame_mlp80_pruned50.onnx` 13,340B / `frame_mlp80_pruned50_int8.onnx` 7,207B / `fixture_frame_mlp80.npz` | 10KB〜31KB | 映画CC-BY由来の特徴・自作重み。研究利用可 |
| 画面変化 蒸留MLP（メイン） | `weights/s7_frame_mlp80.pt`（31,957B, 復元重み）、`weights/s7_frame_mlp80.onnx`（30,284B, fp32）、`weights/s7_frame_mlp80_int8.onnx`（12,278B, 動的INT8） | 12KB〜32KB | 同上。**fp32 ONNX推奨**（静的INT8は精度破綻） |
| 音響イベント | `audio_conformer_s7.onnx` 2,306,459B / `_int8_dynamic.onnx` 686,254B / `_int8_static.onnx` 640,598B / `_fp16.onnx` 1,174,068B / `fixture_audio_conformer_s7.npz` | 0.64〜2.3MB | **ESC-50 CC BY-NC 4.0・非商用研究限定** |
| ReID | `reid_mobilenetv3_s7.onnx` 4,449,664B / `_int8_dynamic.onnx` 1,303,992B / `_int8_static.onnx` 1,265,075B / `_fp16.onnx` 2,256,958B / `fixture_reid_mobilenetv3_s7.npz` | 1.27〜4.45MB | **MOT17研究限定（非商用）** |
| ゲーム時系列 | `game_gru{5,30,120}.onnx` 各251,238B＋int8_dynamic 142,614B＋int8_static 142,527〜530B＋fp16 128,098B、`game_transformer{30,120}.onnx` 450,249/473,291B＋int8_dynamic 163,033/186,075B＋int8_static 166,820/172,588B＋fp16 248,017/259,537B、fixture各npz | 0.13〜0.47MB | 実ゲーム動画GPL/CC BY-SA由来のOCR-proxy学習。研究試作（精度低） |
| Fixtures | `fixture_*.npz` 8ファイル（入力と期待出力の完全な配列） | 1.5KB〜258KB | 検証用 |
| テキストルール | `independent_submission_v4/`（`predict.py`等、stdlibのみ） | 0B（重みなし） | 研究試作。v4採用推奨 |

## 2. モデルカード（入出力・前処理・閾値・精度）
### 2.1 画面変化 蒸留MLP（`s7_frame_mlp80`）
- 入力: `features` float32 `[B,80]`（Stage7 80特徴: 14シグナル×4文脈＋8構造シグナル×3文脈。仕様は`frame_fixture.json`の`feature_names`、`frame_distill_data.npz`の`feature_names`、`gpu/s7_frame.py`の`SIG_NAMES`/`EXTRA_NAMES`/`extract_signals`）。160×90 RGBを[0,1]・2fpsで算出し**正規化なし**の生値。
- 出力: `prob` float32（Sigmoid済み確率、`[B]`）。閾値 **0.38**（OLD映画で選択）。
- 精度: 元実行NEW映画5本でF1 .8057/P .8807/R .7597/FA .55/min（元メモリ内モデル、`FRAME_SELECTION_REPORT.md`参照）。**配布重みは復元再学習版**（元実行のexport例外で学習済み重みが未保存だったため。詳細は`DISTILLATION_REPORT.md` 2.2）。復元重みのheld-out蒸留val 1,121行: **fp32 ONNX F1 .8136/P .9057/R .7385**、動的INT8 F1 .7748、静的INT8 F1 0.0（**使用不可**）、プルーニング50%（3,137パラメータ）F1 .7517/P .6667/R .8615（閾値再調整なし）。
- 数値検証: ONNX fp32 vs PyTorch最大差 **1.2e-7**、動的INT8 vs fp32最大差 .8497（飽和外れ値）、static .9423、pruned50(fp32) 1.2e-7。TFLite fp32出力（sigmoid後）vs ONNX fp32 最大差 **0.0**（8行）。TFLite dynamic/full INT8は**サイズ・変換のみで精度未評価**。
- サイズ/レイテンシ: ONNX fp32 30,284B・0.062ms/200行呼び出し、動的INT8 12,278B・0.067ms、プルーニングfp32 13,340B・0.033ms、TFLite fp32 31,176B・0.0069ms/1行（いずれもColab VM CPU、200行バッチ/呼び出しまたはTFLite1行）。
- 推奨: **ONNX fp32（30KB）を第一候補**。さらに精度を取るなら`frame_hgb_stage7_features_80.json`（1.25MB、parity 0.0）をJava/Kotlinの木走査で実装。TFLite full INT8（12KB）は実機で精度検証してから。
- 未解決: 重要イベント（通知/字幕/HUD）macro recallは元モデルで.0667（教師HGB7でも.4389）と低く、意味的イベント検出には別途HGB7/時系列設計が必要。

### 2.2 音響イベント Conformer-lite（`audio_conformer_s7`）
- 入力: `mel` float32 `[B,1,64,501]`。16kHzモノラル5秒（80,000サンプル）→ n_fft512/hop160/64メル→log→サンプル毎に平均0・分散1正規化。
- 出力: `logits` float32 `[B,125,50]`（50クラス、sigmoidでマルチラベル確率）。フレーム確率の校正デコード（smoothing3/hysteresis low.15/thr.5）が`audio_s7.json`の推奨（既定thr.4から校正でevent precision .172→.447、誤発火5.59→1.42/混合物）。
- 精度: clean top1 .6150/macro-F1 .5821/mAP .6911、混合macro-F1 .4703（校正.4631）/mAP .5223、event P .4466/R .5175/F1 .4794/onset MAE .454s（テストfold4-5、人工混合285本）。教師AST/CLAPアンサンブル（clean top1 .9587、混合校正macro-F1 .6890）には大差。
- サイズ/レイテンシ（Colab VM CPU）: fp32 ONNX 2,306,459B・7.387ms/5秒クリップ（torch差5.72e-6、T4 PyTorchは3.444ms/5秒）、動的INT8 686,254B・94.5ms（遅）、静的INT8 640,598B・11.2ms、fp16 1,174,068Bは**ORT CPU読込失敗**。
- ライセンス: **ESC-50 CC BY-NC 4.0（非商用研究限定）**。ESC-50由来の重み・教師ヘッドは再配布制約に注意。

### 2.3 ReID MobileNetV3-small（`reid_mobilenetv3_s7`）
- 入力: `image` float32 `[B,3,128,64]`（RGB、64(W)×128(H)、[0,1]後にImageNet mean/std正規化）。
- 出力: `embedding` float32 `[B,128]`（L2正規化済み）。追跡時のReIDギャラリー照合閾値の目安 `.65`（追跡設定依存）、rank1は新規MOT17-11で.749/mAP .591（10 .814/.759、13 .847/.785）。
- サイズ/レイテンシ（CPU、batch1）: fp32 ONNX 4,449,664B・0.744ms（torch差1.9e-7）、動的INT8 1,303,992B・**8.135ms（約11倍遅）**、静的INT8 1,265,075B・1.059ms、fp16 2,256,958B・0.774ms。動的INT8の最大差.266、静的.237。
- ライセンス: **MOT17研究限定（非商用）**、backboneはtorchvision MobileNetV3-small（BSD系）。on-device ReIDは17〜18ms/frame検出に追加コストになるため間引き推奨。

### 2.4 ゲーム時系列（研究試作、精度低）
- 入力: `window_features` float32 `[B,W,579]`（W=5/30/120。1fpsのMobileNetV3-small 576次元＋フレーム差分3次元）。出力: `logits` float32 `[B]`（OCR-proxy `hud_numeric_change`、sigmoidして閾値: gru5 .3949, gru30 .4295, gru120 .3827, transformer30 .5787, transformer120 .3965）。
- 未見タイトルF1/AUROC: gru5 .8338/.6256、gru30 .6528/.4845、gru120 .6690/.4895、tr30 .6678/.3962、tr120 .5234/.5462、フレーム差分閾値（0パラメータ）.9551/.6390。**いずれもOCR-proxyラベルでAUROCが低く、実運用推奨には至らない**（OCR＋ルールベース状態抽出が現実的）。
- サイズ: セクション1の通り。fp32 ONNX vs torch差 ≤2.86e-6。動的/静的INT8の最大差はGRU5で1.55/1.36、Transformer静的で.60と大きい（出力logitsのダイナミックレンジ大）。
- ライセンス: 実ゲーム動画はCommonsのGPL/CC BY-SA（出典は`DATASET_MANIFEST.json`）。重みは研究試作。

### 2.5 参考（handoff外）
- HGB7 JSON（1,246,802B、220本、parity 0.0、閾値.28）/HGB6 JSON（649,172B、180本、parity 8.5e-22、閾値.07）は`results/`にあり、そのままJava/Kotlinで木走査実装可能。OR Tree Ensemble変換は未実施。
- 統合パイプラインはColab T4でオフラインRTF 0.037（real-time 15分は計算busy 5.38%、最大backlog 0.0123s）。ただし実測はColab CPU/GPU上のPyTorch/ORTであり、Android実機性能ではない。

## 3. Fixturesと検証方法
- `weights/android/fixture_<name>.npz`: `input`（期待入力形状の完全なfloat32配列）と`expected`（PyTorch出力。`expected_prob_fp32`形式のframe MLPは`sigmoid`済み確率）。`results/android_lightweight_s7.json`の`fixtures`には形状・入力名・出力名・シード・一部の先頭値・期待出力形状と先頭16値・注意書きを収録。**`.npz`の完全配列を使って検証すること**（JSONの`inputs`は一部平坦化値のみ）。
- 具体的な入力名/出力名: frame_mlp80 `features`→`prob`（shape `[B,80]`→`[B]`、threshold .38）、reid `image`→`embedding`（`[1,3,128,64]`→`[1,128]`）、audio `mel`→`logits`（`[1,1,64,501]`→`[1,125,50]`）、game `window_features`→`logits`（`[1,W,579]`→`[1]`）。
- 検証の目安: 各ONNXをORT/端末ランタイムで実行し`expected`と比較（fp32はtorch差 1e-7〜6e-6程度、量子化版は上記最大差を許容）。TFLiteは`frame_mlp80_fp32.tflite`がONNX fp32とsigmoid後0.0一致を確認済み。fixtureはランダム/蒸留val行ベースで、**実映像・実音声のエンドツーエンド検証ではない**。

## 4. サイズ予算別バンドル構成（APKサイズではなく成果物ファイル合計）
| 予算 | 合計 | 内訳（優先順に貪欲充填） |
|---|---:|---|
| **5MB** | **4,896,152B（4.669MB）**、予算内 | frame_mlp80_int8_dynamic(12,278B), game_gru30_int8_dynamic(142,614B), reid_mobilenetv3_s7_int8_dynamic(1,303,992B), audio_conformer_s7_int8_dynamic(686,254B), game_transformer30_int8_dynamic(163,033B), frame_mlp80_fp32(30,284B), game_gru30_fp32(251,238B), audio_conformer_s7_fp32(2,306,459B) |
| **10MB** | **9,796,065B（9.342MB）**、予算内 | 上記5MBの8点＋reid_mobilenetv3_s7_fp32(4,449,664B), game_transformer30_fp32(450,249B)。動的INT8版を外しfp32版に置換した構成（優先リスト方式のため） |
| **25MB** | 9,796,065B（9.342MB） | 利用可能成果物の優先リスト合計が9.34MBで上限のため10MBと同一 |
| **50MB** | 9,796,065B（9.342MB） | 同上（より大きな未列挙成果物はない） |
- 別途 v4テキスト提出物（`independent_submission_v4/`）は純Python stdlib・重み0バイト。HGB JSON 1.25MB、ゲームGRU5/120・Transformer120、TFLite full INT8 12KB、プルーニング版13KBは上記バンドル計算の優先リスト外だが`weights/android/`に存在する。
- **APKは未ビルド**。予算は「モデル成果物のファイルサイズ」であり、APK圧縮・ネイティブORT/XNNPACKライブラリ（通常数MB〜）・assetsオーバーヘッドは含まない。実機NNAPI/NPU対応も未検証。

## 5. 既知の失敗・注意・未実施
- **静的INT8**: frame MLPはF1 0.0（破綻）、汎用モデルも最大差.24〜1.36と大きく、実データ・キャリブレーション改善とタスク精度評価が必須。**動的INT8**: CPUではReID/Conformerで10倍以上遅く、最大差も大きい（特にGRU5で1.55）。fp16: Conformer/TransformerのONNX fp16はORT CPUでロード不可（モバイルGPU/NNAPIは未検証）。**QAT**: ColabのPyTorchビルドで`quantized::linear` CPU backend未対応の`NotImplementedError`となり未計測。
- **TFLite**: tensorflow-cpuを実行時pip導入して変換成功。fp32精度パリティとサイズのみ確認、dynamic/full INT8の精度・実機速度は未評価。TFLite版プルーニングの変換は未実施。
- **Android実機**: レイテンシ・メモリ・発熱・NNAPI/XNNPACK/GPU delegate・カメラ/マイク入力統合・バッテリーは一切未計測。レイテンシはColab VM CPUの目安で実行毎に±2倍程度変動し得る（例: Conformer動的INT8 48ms→95ms）。
- **重み復元**: 蒸留MLPは元実行のexport例外で学習済み重みが未保存となり、初回Android評価は不良な既存ファイルで実施された。復元重み（蒸留val F1 .8136）で再エクスポート・再評価済み（`DISTILLATION_REPORT.md` 2.2、`FAILURE_ANALYSIS.md`）。NEW映画でのMLP再評価は未実施（特徴量未保存）。
- **推奨次ステップ**: (1) Android実機でONNX fp32/量子化版のレイテンシ・精度をfixture＋実映像で比較、(2) HGB7 JSONのKotlin木走査実装と速度検証、(3) 静的INT8の実データ校正・QAT再試行（別PyTorch環境）、(4) Conformerのframe蒸留・改良（精度不足）、(5) ライセンス確認（MOT17/ESC-50由来の非商用制約、ゲーム動画のGPL/CC BY-SA）。
