# Stage 7 蒸留・軽量化レポート（DISTILLATION_REPORT）

実行: frame蒸留は`gpu/s7_frame.py`（T4）、重み復元 `scripts/recover_frame_mlp_stage7.py`（CPU）、軽量化・量子化・ONNX/TFLite/プルーニング・fixtureは`gpu/s7_android.py`（Colab VM CPU/T4セッション）、結果統合`scripts/apply_android_results_stage7.py`。結果: `results/android_lightweight_s7.json`, `results/frame_s7.json`, `results/frame_mlp80_recovery.json`, `results/audio_s7.json`, `results/game_real_metrics.json`, `results/rejection_v4_eval.json`, `results/world_model_s7.json`。量子化済み成果物: `weights/android/`（43ファイル・19,189,155B）＋`weights/s7_frame_mlp80.{pt,onnx}` / `s7_frame_mlp80_int8.onnx` / `s7_frame_mlp80_pruned50.pt`。

**測定区分の注意**: サイズは実測ファイルバイト数、レイテンシは**Colab VM CPU**（ONNX Runtime CPUExecutionProvider / PyTorch CPU / TFLiteインタプリタ）での実測。**Android実機・NNAPI・XNNPACK・GPU delegateは未検証**。量子化の精度評価はframe蒸留MLPのheld-out蒸留val（1,121行）のみで、他モデルのparityはランダム入力に対する数値差であり**タスク精度の検証ではない**。

## 1. 蒸留の全体像
| 対象 | 教師/元モデル | 生徒/軽量モデル | 蒸留・学習データ | 状態 |
|---|---|---|---|---|
| 画面変化（Phase 4/9） | HGB7（80特徴、220本、JSON 1,246,802B、parity 0.0） | MLP 80→64→32→1（**7,297パラメータ**、閾値.38） | OLD映画＋OLD合成イベントのHGB7ソフト確率＋ハードラベル **7,479行（陽性459）**、seed 11、60エポック、batch256、AdamW lr3e-3 | 実施（重み復元あり、下記1.1） |
| 画面変化（Phase 9） | 上記MLP | プルーニング50%（64→32, 32→16、**3,137パラメータ**）＋20エポック再学習（ソフト＋ハードBCE） | 同じ蒸留データの学習split 6,358行 | 実施（閾値は.38のまま再調整なし） |
| 音響イベント（Phase 5） | AST / CLAP 凍結埋め込み＋学習MLPヘッド | Conformer-lite（**571,906パラメータ**、2,321,229B） | 生徒はESC-50 fold1-2の**クラスラベルからの直接教師あり学習**（教師ソフトラベル・frame蒸留は未実施）。教師ヘッドはfold1-2のclean800＋混合2,000の埋め込みで学習 | 部分実施（教師＝凍結埋め込みのプローブ。教師→生徒のソフト蒸留は未実施） |
| ReID（Phase 2） | MobileNetV3-small（ImageNet） | 同一backboneのfull fine-tune＋BNNeck（4,947,219B） | MOT17 train 6seq GTクロップ 19,005/363 ID | 蒸留ではなく転移学習。ONNX 4,449,664Bへ変換 |
| ゲーム時系列（Phase 3） | なし（直接OCR-proxy教師あり） | 単一フレームMLP 74,369、GRU 62,145、Temporal Transformer 111,809 | dev 3タイトル761フレームのOCR-proxyラベル | 軽量化対象としてONNX化。教師蒸留は未実施 |
| 世界モデル（Phase 7） | 構造化ルール（正答率1.0） | GRU 50,305（test .4792）、Temporal Transformer 96,385（test .5167） | dev 600問（train_acc .98〜1.0だがtest低） | ニューラルは不採用（ONNX化なし） |
| 保留判断v4（Phase 8） | v3ルール | ルール改良v4（**学習パラメータ0**、stdlibのみ） | 学習なし | 蒸留不要。v4はtest reject .9858/answerable .963 |

## 2. 画面変化 蒸留MLP（Phase 4 → 9）
### 2.1 元の蒸留結果（元の`s7_frame.py`実行の学習済みモデル、NEW映画5本・2fps）
- 教師HGB7: NEW平均F1 **.8779** / P .8608 / R .8987 / FA .798/min（閾値.28、JSON 220本・1,246,802B、sklearnとのparity **0.0**）。Stage6特徴HGB6: F1 .8913 / P .8361 / R .9562 / FA 1.018/min（JSON 180本・649,172B、parity 8.5e-22）。
- 蒸留MLP（元実行の記録、`frame_s7.json`の`models.distilled_mlp_80`）: NEW平均F1 **.8057** / P .8807 / R .7597 / FA **.550/min**（閾値.38、OLD映画F1 .9329）、7,297パラメータ。教師HGB7比で **F1 −7.2pt**、FA −.248/min。制御イベント（合成）では重要macro recallが教師 **.4389 → .0667**、良性誤発火クリップ率 .033〜.05。小さいMLPはカット/目立つ変化は捉えるが、通知・字幕・HUDのような意味的イベントはほぼ学習しきれなかった。
- **限界**: MLPのNEW映画指標は元実行のメモリ内モデルの実測値であり、後述の重み復元後にNEW映画特徴量（保存なし）で再評価することはできていない。蒸留valでの復元モデル検証は2.2。

### 2.2 重み消失インシデントと復元（正直な記録）
- 元の`s7_frame.py`はMLP学習・NEW映画評価（ログ`MLP80 NEW {... 0.8057 ...}`）を完了したが、ONNX export検証の`torch.sigmoid(mcpu(torch.tensor(xin))).numpy()`が`RuntimeError: Can't call numpy() on Tensor that requires grad`となり、**`torch.save(mcpu.state_dict(), OUT/"frame_mlp80.pt")`の行に到達する前に例外終了**した。
- 後から同一カーネルで実行した`fix_frame_export.py`は`/content/s7_outputs/frame_mlp80.pt`が存在したため（未学習に近い古いチェックポイント）そちらを優先ロードして保存し、`frame_s7.json`の`mlp_fixture`もそのモデルで更新された。この不良重み（蒸留val F1 **.035**、ほぼ定数0.3〜0.5、閾値.38で陽性率71%）が初回のAndroid評価（F1 .035）を経て判明した。NEW映画の特徴量はカーネル内メモリのみで未保存、その後カーネル再起動で学習済み重みは失われた。
- **復元**: `scripts/recover_frame_mlp_stage7.py`で、保存済み`results/frame_distill_data.npz`（7,479行、HGB7教師確率`prob`・ラベル`y`、80特徴）に対し、`gpu/s7_frame.py`と同一の`FrameMLP`・損失（`BCEWithLogits(logits, teacher_prob) + 0.5*BCEWithLogits(logits, y, pos_weight=3)`）・AdamW(lr3e-3, wd1e-4)・seed 11・60エポック・batch256を**CPUで決定的に再学習**し、`weights/s7_frame_mlp80.pt`（31,957B、SHA256 `c49dd7e2…eb079b`）として復元した（学習2.58秒、最終loss .1316）。元のNEW映画指標は`frame_s7.json`に保持しつつ、`export`・`mlp_fixture`・`weights_recovery`を復元重みと最終Android結果で更新した。
- 復元モデルのheld-out蒸留val（`RandomState(3).permutation(7479)`の先頭15%=**1,121行**、陽性65、MLP学習から除外）: 閾値.38で **F1 .8136 / P .9057 / R .7385**（陽性率.0473）。元のNEW映画F1 .8057（P .8807/R .7597）と整合し、正常な蒸留モデルが復元されたことを確認（学習split 6,358行でもF1 .813）。

### 2.3 軽量化バリアント（復元重み、Android再評価、Colab VM CPU / ORT）
| バリアント | パラメータ | サイズ | held-out蒸留val F1 / P / R（閾値.38） | 数値差 | レイテンシ |
|---|---:|---:|---|---|---:|
| ONNX fp32（Sigmoid出力・dynamic batch） | 7,297 | 30,284B | **.8136 / .9057 / .7385** | torchとの最大差 **1.2e-7** | 0.062ms/200行呼び出し |
| ONNX 動的INT8（重みQInt8） | 7,297 | 12,278B | .7748 / .9348 / .6615（−3.9pt） | fp32との最大差 **.8497**（飽和外れ値） | 0.067ms/200行呼び出し |
| ONNX 静的INT8（QUInt8活性、200行で校正） | 7,297 | 10,568B | **.0000 / .0000 / .0000（失敗）** | 最大差 .9423 | 0.050ms/200行呼び出し |
| ONNX fp16 | 7,297 | 16,298B | 未評価（サイズのみ） | — | — |
| QAT（PyTorch eager、8エポック） | 7,297 | — | **未計測**（`NotImplementedError: quantized::linear ... CPU backend`） | — | — |
| 構造的プルーニング50%＋20ep再学習（ONNX fp32） | **3,137** | 13,340B（INT8 7,207B） | .7517 / .6667 / .8615（閾値未再調整） | torchとの最大差 **1.2e-7** | 0.033ms/200行呼び出し |
| TFLite fp32（Keras変換） | 7,297 | 31,176B | 重みはONNX fp32と同一。fp32出力のsigmoid後ONNX fp32差 **0.0**（8行） | 0.0 | 0.0069ms/1行（TFLiteインタプリタCPU） |
| TFLite dynamic INT8 / full INT8 | 7,297 | **10,904B** / 12,192B | **サイズのみ・精度未評価** | — | 未計測 |
- 注目点: **静的INT8は完全に失敗**（ランダムでない学習データ200行で校正したが出力が壊れF1 0）。動的INT8は実用に近いが最大誤差.85とログット外れ値への感度が高く、閾値周辺の再校正が必要。プルーニングは3,137パラメータ・fp32 13KB・int8 7KBまで縮小しF1 .752（リコール高・プレシジョン低、閾値未再調整）。TFLite full INT8は10.9KB（dynamic）/12.2KB（full）と最小だが**精度未検証**。
- 元のONNX export（raw-logit・静的batch1、30,157B/11,965B）と`frame_s7.json`の旧parity 10.18は無効として`export_original_run_invalid`に退避した。旧単発レイテンシ0.0177ms/0.0298msは1行呼び出しのORTオーバーヘッド値であり、現行測定は200行バッチ呼び出しの値。

## 3. 音響イベント（Phase 5）の蒸留・融合の検証
- 教師はAST（約86M）・CLAP（約150M）の**凍結埋め込み＋MLPヘッド**（768/512→256→50、fold1-2 clean800＋混合2,000、40エポック）。教師単独の混合macro-F1は既定閾値.5でAST .6311（校正.6677）、CLAP .5519（.6027）、等平均アンサンブル **.6053（val校正 .6890）**、clean top1はアンサンブル .9587。
- 生徒Conformer-lite（571,906パラメータ、2,321,229B）はESC-50ラベルからの直接学習（オンライン混合・SpecAugment・4,200ステップ・T4 170.3秒）。clean top1 .6150 / 混合macro-F1 .4703（校正.4631）で教師アンサンブルに大差。**教師ソフト確率によるframe単位蒸留は未実施**（時間制約）。
- **教師アンサンブル＋生徒の重み付き融合**をvalで探索したが、最適生徒重み **0.0**（val macro-F1 .6058は教師単独と同等）となり融合は不採用。教師教師の方が強く、軽量生徒の単独性能が課題。
- 軽量化: Conformer ONNX fp32 2,306,459B（torch差5.72e-6、ORT CPU 7.387ms/5秒=RTF 0.0015相当）、動的INT8 686,254B（94.5msと遅く、最大差.132）、静的INT8 640,598B（11.2ms、最大差.238）、fp16ファイル1,174,068BはORT CPUでロード不可。T4上の学習済みPyTorchは単発3.444ms/5秒（`audio_s7.json`の実測、RTF 0.00013）。

## 4. ゲーム時系列・ReID・その他の軽量化結果
- ゲーム（Phase 3）: フレーム差分閾値（0パラメータ）F1 .9551/AUROC .6390が最良F1。学習モデルはGRU 62,145が5秒窓F1 .8338/AUROC .6256、30秒 .6528/.4845、120秒 .6690/.4895、Transformer 111,809が30秒 .6678/.3962、120秒 .5234/.5462。ONNX fp32はGRU 251,238B、Transformer 450,249〜473,291B（151〜473KB）、動的INT8 142,614B/163,033〜186,075B、fp16 128,098B/248,017〜259,537B。精度は低く研究試作。
- ReID（Phase 2）: s7_mobilenet 4,947,219B → ONNX fp32 4,449,664B、動的INT8 1,303,992B、静的INT8 1,265,075B、fp16 2,256,958B。ORT CPU fp32 0.744ms/クロップ。MOT17由来のため**非商用研究限定**。
- 世界モデル（Phase 7）: ニューラルGRU/Transformerはtest .479/.517とルール1.0に大敗し不採用（チェックポイントのみ保存、ONNX化なし）。保留v4は0パラメータ・stdlibのみでAPK追加バイト実質0。

## 5. 全モデルの量子化比較（`results/android_lightweight_s7.json`、Colab VM CPU・バッチ1・ORT）
| モデル | パラメータ | fp32 ONNX | 動的INT8 | 静的INT8 | fp16 | レイテンシ fp32 / 動的 / 静的 / fp16 [ms] | 数値差 動的 / 静的（最大絶対値） |
|---|---:|---:|---:|---:|---:|---|---|
| reid_mobilenetv3_s7 | 1,201,419 | 4,449,664B | 1,303,992B | 1,265,075B | 2,256,958B | 0.744 / 8.135 / 1.059 / 0.774 | .2656 / .2373（fp32 vs torch 1.9e-7） |
| audio_conformer_s7 | 571,906 | 2,306,459B | 686,254B | 640,598B | 1,174,068B | 7.387 / 94.546 / 11.178 / 読込不可 | .1316 / .2385（5.72e-6） |
| game_gru5 | 62,145 | 251,238B | 142,614B | 142,530B | 128,098B | 0.089 / 0.085 / 0.094 / 0.089 | 1.5518 / 1.3571（1.91e-6） |
| game_gru30 | 62,145 | 251,238B | 142,614B | 142,528B | 128,098B | 0.197 / 0.207 / 0.174 / 0.188 | .2846 / .3718（2.86e-6） |
| game_gru120 | 62,145 | 251,238B | 142,614B | 142,527B | 128,098B | 0.339 / 0.353 / 0.340 / 0.355 | .5028 / .6222（0.0） |
| game_transformer30 | 111,809 | 450,249B | 163,033B | 166,820B | 248,017B | 0.275 / 0.263 / 0.338 / 読込不可 | .0716 / .6032（1.43e-6） |
| game_transformer120 | 111,809 | 473,291B | 186,075B | 172,588B | 259,537B | 1.155 / 1.313 / 1.528 / 読込不可 | .0027 / .0097（1.43e-6） |
- **CPU上の一般的傾向**: 動的INT8は行列積の多いReID（0.744→8.135ms、約11倍遅）・Conformer（7.39→94.55ms、約13倍遅）で**大幅に遅くなる**。GRUはほぼ同等、Transformerはやや速い/同等。静的INT8は重み＋活性量子化で速くなるが（ReID 1.06ms、Conformer 11.2ms）、parity誤差は大きく、タスク精度は未検証。fp16はReID/GRUでは動作するが、Conformer/Transformerのfp16モデルはORT CPUの読込に失敗（`fp16_inference_error`、GPU/NNAPIでは未検証）。
- レイテンシは同一VMでも実行毎に変動（例: Conformer動的INT8は以前の実行で48.2ms→今回は94.5ms）。厳密なベンチマークではなく目安。

## 6. 結論・推奨・未実施
- **配布/移植候補**: (1) 画面変化: 精度優先は**HGB7 JSON（1.25MB, parity 0.0）**、超軽量は**蒸留MLP ONNX fp32 30KB**（蒸留val F1 .814）またはプルーニング版 13KB（F1 .752）。(2) 音響・ReID・ゲーム時系列: fp32 ONNXまたは（精度検証後なら）動的INT8。AndroidではXNNPACK/NNAPIでCPU以外の高速化を再評価すべき。(3) 保留v4はルールのみで追加バイト0。
- **未実施**: QAT（環境エラー）、静的INT8の適切な校正（実データ・キャリブレーション手法）と精度回復、TFLite量子化版の精度評価、ゲーム/音響/ReIDのタスク精度での量子化影響評価、Android実機計測・NNAPI/XNNPACK/GPU delegate、ニューラル世界モデルの蒸留、教師アンサンブル→Conformerのframe蒸留、HGBのONNX木変換、APK統合。
- **ライセンス注意**: ReID・YOLO系（YOLOはhandoffに含めず）・音響はMOT17/ESC-50由来で**非商用研究限定**。配布時は要確認（`LICENSE_AUDIT.md`）。
