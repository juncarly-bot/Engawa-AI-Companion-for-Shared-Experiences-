# Stage 6 Android モデルハンドオフ

## 0. 基本方針と注意
- Stage6では **Android本体・APK・main・Stage1〜5ディレクトリを一切変更していない**。APKはビルドしておらず、下記の容量影響は**同梱した場合のパッケージサイズ試算（推計）**であり、実APKサイズの実測ではない。
- 量子化サイズ・ONNX Runtime CPUレイテンシは**Colab VM (T4セッションのCPU) 上での実測**であり、**Android端末での実測ではない**。端末性能・NNAPI/QNN対応・発熱・メモリは未検証。
- 学習重みの利用条件: MOT17由来（ReID）は非商用研究限定、ESC-50由来（音響CRNN/CLAPヘッド）はCC BY-NC 4.0非商用研究限定。FLEURS＋BBB由来の音声強調U-NetはCC-BY系の出典表示対象。ゲームHUD CNNは自己作成合成データのみ。**商用APK同梱・配布前にライセンス再確認と再学習/差し替えが必要**。詳細は `LICENSE_AUDIT.md`。

## 1. Stage6で新規に作ったモデルとハンドオフ適性
| モデル | ファイル | サイズ実測 | 推論コスト実測 | 入力/出力 | Android適性 | ライセンス |
|---|---|---:|---|---|---|---|
| 保留判断 v3（ルール/軽量提出物） | `independent_submission_v3/` | テキストのみ（重みなし） | CPU数ms/クエリ（Stage5 v2同様、Stage6評価はローカルCPU） | テキスト質問/証拠→回答/保留 | **最優先でハンドオフ可**（標準ライブラリのみ、依存なし） | 研究試作 |
| ReID MobileNetV3-small＋CEヘッド | `weights/s6_reid_mobilenetv3_ce.onnx` / `_int8.onnx` | fp32 4,449,060 B / 動的INT8 **1,298,946 B**（1.30MB） | ONNX CPU batch1: fp32 0.75ms / INT8 8.57ms。T4特徴抽出: open+crop 12.36ms＋MobileNet 20.17ms/フレーム | 画像 3×128×64 → 128次元L2正規化埋め込み | **条件付き**。未知IDで学習ヘッドはraw MobileNetより悪化（rank1 .35 vs .46）。まずはヘッドなしのImageNet MobileNetV3-small raw埋め込み（backbone 3.85MB）推奨。INT8はCPUで遅く不向き | 非商用研究限定（MOT17） |
| 音響イベント CRNN v2 | `weights/s6_audio_crnn_v2.onnx` / `_int8.onnx` / `.pt` | ONNX fp32 **1,216,332 B**（1.22MB）、INT8 706,928 B（0.71MB）、fp16概算 607,924 B、pt 1,227,044 B | T4 単発2.04ms/5秒、batch16 0.58ms/clip（RTF .00012）。ONNX CPU: fp32 7.15ms / INT8 46.99ms（**INT8は6.6倍遅い**） | ログメル [B,1,64,501]（16kHz 5秒）→ [B,125,50] イベント確率 | **推奨（fp32 ONNXまたはfp16）**。軽量・高速だが精度はclean top1 .54・混合macro-F1 .41、誤発火多め。研究試作段階 | 非商用研究限定（ESC-50 CC BY-NC 4.0） |
| 音声強調 U-Net | `weights/s6_speech_unet.pt` | 992,238 B（0.99MB） | T4で小（STFT＋小さなConv、Whisper全体の一部） | STFT 257×Tマスク | **非推奨（現状）**。SNR5/0でWhisper CERを悪化、環境音CLAP top1を−19pt破壊。ASR専用でも低SNR改善なし | 出典表示対象（FLEURS CC-BY-4.0、BBB CC-BY-3.0） |
| ゲームHUD CNN | `weights/s6_game_hud_cnn.pt` / `.onnx` / `_int8.onnx` | pt 337,093 B（0.34MB）、ONNX fp32 325,873 B（0.33MB）、動的INT8 96,068 B（0.096MB）、fp16概算 161,694 B | T4 単発1.161ms/フレーム、batch128 0.119ms/フレーム。ONNX CPU 1.18ms fp32 / 10.76ms INT8（PyTorchとの最大差 6e-6） | 画像 1×3×96×96 → 状態6値・danger・event8 | **研究試作のみ**。自己作成合成ゲームで学習しており実ゲーム未検証 | 自己作成 |
| CLAP線形ヘッド | `weights/s6_clap_linear_head.pt` | 104,621 B（0.10MB） | 併用するCLAP backboneが約614MB・VRAM 1,027MB | CLAP埋め込み512→50 | **Android不可（サーバ/研究用）**。backboneが重すぎる。MLPヘッドは重み未保存（数値のみ） | 非商用研究限定（ESC-50） |

## 2. 推奨ハンドオフ構成（研究試作）
1. **テキスト保留判断**: `independent_submission_v3/` をそのまま採用（Stage5 v2から矛盾保留 recall .133→.300、answerable性能は不変）。APK容量増はほぼゼロ。
2. **軽量な視覚・音響の研究モデルを同梱する場合の試算**（実APK未ビルドのため**推計**）:
   - 音声U-Net（0.99MB）とCLAPは除外推奨。3モデル（ReID＋音響CRNN v2＋ゲームHUD〕を同梱する場合:
   - **サイズ最小構成（動的INT8×3）**: ReID 1,298,946 B＋CRNN 706,928 B＋HUD 96,068 B＝約 **2.10MB**。ただしCPU推論は遅い（ReID 8.57ms、CRNN 46.99ms、HUD 10.76ms）。
   - **fp32 ONNX構成（速度優先）**: ReID 4,449,060 B＋CRNN 1,216,332 B＋HUD 325,873 B＝約 **5.99MB**（ONNX CPU: ReID 0.75ms、CRNN 7.15ms、HUD 1.18ms）。
   - 参考: Stage5の軽量ONNX/TFLite線形は1〜2KB規模、Stage6追加分は上記の通り。**実APKへの影響は未計測**。
3. 量子化方針: **動的INT8はGRU/Conv系でCPUレイテンシが悪化**（ReID 0.75→8.57ms、CRNN 7.15→46.99ms、HUD 1.18→10.76ms）したため、サイズ優先でなければfp32 ONNXまたはfp16（概算: ReID約2.4MB、CRNN 0.61MB、HUD 0.16MB）を推奨。Android NNAPI/QNN向けINT8は未検証。
4. 入力前処理（再現用）:
   - ReID: 画像クロップ→128×64 RGB→[0,1]→ImageNet正規化（学習時と同一前処理を `gpu/s6_tracking_reid.py` 参照）。
   - 音響CRNN: 16kHzモノラル5秒→n_fft512/hop160/64メル(40-8000Hz)→log→サンプル毎平均0・分散1正規化。ONNX入力名`mel` shape[B,1,64,501]。
   - ゲームHUD: 128×128→96×96 RGB /255。ONNX出力は sigmoid(reg), sigmoid(danger), eventロジット。

## 3. 将来の本番化に必要な作業（未実施）
- 商用利用可能なデータでの再学習（MOT17/ESC-50依存の除去）、実ゲーム・実端末データでの検証、Android実機でのレイテンシ/消費電力/メモリ測定、NNAPI/TFLite変換と精度検証、APKへの実組み込みと容量実測、Astra封印評価（本Stage6では設計上アクセス禁止・未実施）。
