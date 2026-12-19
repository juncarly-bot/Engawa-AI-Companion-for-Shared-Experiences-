# Stage 9 — オープンソース技術の徹底調査（OSS_TECHNOLOGY_SURVEY）

- 調査日: 2026-12-20 / 担当: Engawa GPU研究所（Stage 9, branch `research/stage9-integrated-perception`）
- 調査方法: 公式 GitHub リポジトリ・Hugging Face モデルカード・Kaggle/TF Hub・各プロジェクト公式 README を直接確認（ライセンスは API/README の実表示を優先）。性能数値は「公開ベンチマーク値（出典側の主張）」と「本Stage 9で実測した値」を区別して記載。
- 区分: **直接利用**（そのままアプリ/パイプラインに組み込む）/ **特徴抽出器**（凍結埋め込み・前段特徴）/ **教師モデル**（ラベル・軟疑似ラベル生成）/ **知識蒸留**（教師→小型生徒）/ **アルゴリズム再実装**（設計のみ参考にして自前実装）/ **設計のみ参考**（実装・重みは使わない）。

## 0. 対象端末と選抜基準
- 想定端末: Motorola edge 40（Dimensity 8020 / RAM 8GB クラス、Android）。ただし研究環境は Colab L4 のみで、**実機でのレイテンシ・RAM・発熱・NPU は一切測定していない**。以下「Android負荷」はパラメータ数・入力解像度・CPU 推論実測からの**代理見積り**。
- 選抜基準: (1) ライセンスが研究・再配布と両立するか（コード/重み/学習データを分離）、(2) L4 23GB VRAM に収まるか、(3) INT8/FP16 化と ONNX/LiteRT/ncnn 経路の現実性、(4) 既存 Stage 8 資産（Tesseract OCR・SenseVoiceSmall・S8-CNN/HGB8・Conformer音響生徒）と重複しないか。
- 有料APIは 0 回。クラウドVLMはすべてローカル重みのオープンモデル（Qwen3-VL 等）のみ。

## 1. 視覚・画像特徴

| 技術 | 規模・入力 | ライセンス（コード/重み・データ） | 強み | Android 負荷の見積り | 利用方法 | Stage 9 採否 |
|---|---|---|---|---|---|---|
| **DINOv2** (`facebook/dinov2-small/base/large`, ViT-S/14=22.1M, ViT-B/14=86M) | 224–518px 画像埋め込み | コード Apache-2.0 / HF重み Apache-2.0（学習データ LVD-142M は公開データ由来、再配布は重みのみ） | 自己教師あり汎用特徴、小変化・領域類似に強い | ViT-S/14 22M: fp32 88MB, INT8 22MB, 中位端末で数百ms/枚の想定（未実機） | 特徴抽出器・教師 | **採用（教師/蒸留）**: Stage 9 の変化スコア教師・部分蒸留に使用。端末本命は小型CNNで、DINOv2は端末非搭載 |
| **CLIP ViT-B/32** (`openai/clip-vit-base-patch32`, 151M) | 224px 画像-テキスト | コード MIT（OpenAI/CLIP）/ 重みは OpenAI 公開（HFカードに明示ライセンス無し→MIT準拠と解釈、要法務確認） | ゼロショット概念分類 | 151M: fp32 605MB, INT8 151MB, 端末常駐は非現実的 | 教師・特徴抽出器 | **採用（教師比較）**: ゼロショットイベント/重要度プローブ |
| **SigLIP base** (`google/siglip-base-patch16-224`, 203M) | 224px 画像-テキスト | コード/重み Apache-2.0 | CLIP系ゼロショット、sigmoid対照学習 | 203M 端末非搭載 | 教師 | **採用（教師比較）**: CLIP との比較 |
| **MobileNetV3** (torchvision 公式, Small 2.54M / Large 5.48M) | 224px 画像分類・埋め込み | コード BSD-3-Clause / 重み ImageNet-1K（torchvision 配布、学習データは研究利用条件を確認） | 軽量・省電力・量子化容易 | Small INT8 約2.5MB、端末 CPU 数ms〜十数ms/枚（想定） | 特徴抽出器・生徒骨格 | **採用（生徒）**: S9-MobileNet 実験（MobileNetV3-small 骨格）を使用 |
| **MobileViT** (`apple/ml-cvnets`) | 1.3M–5.6M | コードは Apple の研究ライセンス（要確認、MIT ではない） | 軽量ViT系 | 小 | 参考 | **不採用**（ライセンス確認コストに見合う優位が不明） |
| **EfficientNet系** (torchvision B0 5.3M) | 224px | BSD-3-Clause / ImageNet重み | 精度/計算バランス | 中 | 特徴抽出器候補 | 参考（MobileNetV3で代替） |
| **YOLO11 / Ultralytics** | YOLO11s 9.4M | **AGPL-3.0** / Ultralytics 商用ライセンスあり | 高速物体検出 | 中〜高 | Stage 8 既存（人物検出） | **継続参考のみ**（AGPLのため製品組み込みは法務判断。Stage 9では新規採用せず） |
| **RT-DETR** (`PaddlePaddle/PaddleDetection`) | R18/R50系 | Apache-2.0（PaddleDetection） | NMS不要の end-to-end 検出 | 中〜高 | 将来の検出器候補 | 調査のみ（人物検出は Stage 8 資産を再利用） |
| **YOLOX** (`megvii-model/YOLOX`) | X/S/M | Apache-2.0 | AGPL回避可能な物体検出 | 中 | 将来候補 | 調査のみ |

## 2. 動画・時系列理解・VLM

| 技術 | 規模・入力 | ライセンス | 強み/限界 | Android 負荷 | 利用方法 | Stage 9 採否 |
|---|---|---|---|---|---|---|
| **Qwen3-VL-4B-Instruct** (4.44B params) | 画像列・動画・長文 | コード/重み **Apache-2.0** | 動画理解・時間定位・OCR・多言語・構造化出力。Stage 8 で 2,410 予測の実績 | 9GB級 fp16、端末非搭載（クラウド教師） | 教師モデル | **採用（主教師）**: 構造化イベント生成・Teacher比較・Narrative評価 |
| **Qwen3-VL-2B-Instruct** (2.13B) | 同上 | Apache-2.0 | 軽量VLM（比較用） | 5GB級 | 教師候補 | **採用（比較）** |
| **Qwen2.5-VL-3B-Instruct** (3.75B) | 画像列・動画 | **qwen-research ライセンス**（Apache ではない） | 高精度だが研究限定条項 | 8GB級 | 教師候補 | **比較のみ**（ライセンス上、製品利用は不可。数値は研究比較に限定） |
| **VideoMAE** (`MCG-NJU/VideoMAE`, base 94.2M) | 16frame×224 | コード/重み **CC-BY-NC-4.0**（HFカード・README明記） | 動画自己教師あり特徴。研究限定 | 94M→端末不適 | 特徴抽出器・教師 | **採用（教師比較、研究限定）**: 凍結特徴＋線形プローブ |
| **TimeSformer** (`facebookresearch/TimeSformer`) | 8frame×224 | コードリポジトリは Apache 系の表示だが HF 重み `facebook/timesformer-base-finetuned-k400` は **CC-BY-NC-4.0** | 時空間注意の代表 | 121M | 参考 | 調査のみ（VideoMAEと重複、NC） |
| **LongVideoBench / Video-MME** | 公開長編QA | CC-BY-NC-SA 4.0 / 研究利用 | Stage 8 で使用済み | — | 評価データ | 再利用（Stage 8結果を比較基準に固定） |

## 3. 物体追跡・再識別
| 技術 | ライセンス | 内容 | 利用方法 | Stage 9 |
|---|---|---|---|---|
| **ByteTrack** (`ifzhang/ByteTrack`) | MIT | 低スコア検出も活用する関連付け | アルゴリズム再実装/参考 | 設計参考（Stage 8 S8Tracker の比較対象） |
| **BoT-SORT** (`NirAharon/BoT-SORT`) | MIT | ReID・CMC・カメラ補正統合 | 設計参考 | 設計参考 |
| **軽量ReID (MobileNetV3, OSNet等)** | OSNet 系は MIT/研究条件を個別確認 | Stage 8 で self-trained clean ReID 重みあり（MOT17 research/non-commercial） | 特徴抽出器 | **Stage 8 重みを再利用**（新規学習なし）。Stage 9 では追跡精度改善より知覚・イベント統合を優先 |

## 4. OCR
| 技術 | ライセンス | 規模/速度 | 利用方法 | Stage 9 |
|---|---|---|---|---|
| **Tesseract (pytesseract)** | Apache-2.0 | CPU、導入容易 | 直接利用 | **継続利用**（Stage 8 パイプライン実績、字幕Recall 0.875–1.0） |
| **PaddleOCR / PP-OCRv4/v5 mobile** | Apache-2.0 | 検出+認識、多言語、端末向け軽量 | 直接利用/再実装 | **導入候補として調査**（Stage 9 では依存サイズ・実行時間の観点から既存Tesseractを基準に据え、ROI前処理・キャッシュで改善を検証） |
| **RapidOCR (ONNXRuntime)** | Apache-2.0 | PaddleOCRモデルのONNX実行、軽量 | 直接利用 | Android移行の有力候補として調査（本Stageでは未統合、handoffに記載） |
| **ML Kit Text Recognition** | プロプライエタリ（Google Play services 利用規約） | 端末内OCR、高精度 | 直接利用（製品時） | **比較対象外**（オープンソース要件・再現性・オフライン研究のため不採用） |

## 5. 音響認識・音イベント
| 技術 | 規模・入力 | ライセンス | 強み/限界 | Android負荷 | 利用方法 | Stage 9 |
|---|---|---|---|---|---|---|
| **AST** (`MIT/ast-finetuned-audioset-10-10-0.4593`, 86.6M) | 10s, 128-mel, AudioSet 527クラス | 重み BSD-3-Clause / AudioSet ontology CC-BY-4.0 | AudioSetで強い（mAP ~0.485 報告） | 86M→端末単体は重い | 教師・特徴抽出器 | **採用（教師比較・蒸留）** |
| **CLAP** (`laion/clap-htsat-unfused`) | 10s 音声-テキスト | Apache-2.0 | ゼロショット音概念、テキスト柔軟 | ~150M、重い | 教師・特徴抽出器 | **採用（教師比較）** |
| **YAMNet** (`google/yamnet` TF Hub) | 16kHz波形→521 AudioSet | コード/重み Apache-2.0（AudioSet ontology CC-BY-4.0） | 軽量MobileNetV1 4M級、端末向け、TF/TFLite | 小（数MB INT8、端末CPU可） | 直接利用/教師/生徒 | **採用（教師比較）**: Esc-50テストでゼロショット比較 |
| **PANNs CNN14** (`qiuqiangkong/audioset_tagging_cnn`) | 81M | コード MIT（重みは AudioSet 学習） | AudioSet 527、mAP .431 | 大 | 教師候補 | 調査のみ（AST/CLAP/YAMNetで3系統確保） |
| **BEATs** (`microsoft/unilm`, BEATs) | base 90M級 | コード MIT（重みは AudioSet 学習、配布条件個別確認） | 強い audio representation | 大 | 教師候補 | 調査のみ（導入コストとVRAM対効果から優先度低） |
| **Silero VAD** (`snakers4/silero-vad`) | 1MB級 ONNX | MIT | 発話開始/終了、8k/16k、端末向け | 極小 | 直接利用 | **採用**: 会話開始/終了・ASR前段の検証 |
| **SceneSound / YAMNet location** | — | 研究 | 環境音重複・誤発火の主因 | — | — | 調査外 |

## 6. 音声認識・区間検出
| 技術 | ライセンス | 特徴 | 利用方法 | Stage 9 |
|---|---|---|---|---|
| **SenseVoiceSmall** (`FunAudioLLM/SenseVoiceSmall`) | コード MIT / 重み **model-license**（FunASR MODEL_LICENSE、商用・再配布条件の確認が必要） | 非自己回帰で高速（0.10–0.11s/10s、L4実測）、ja/en/zh/yue/ko、感情・イベントタグ | 直接利用 | **継続利用**: Stage 8 の非重複評価（ja/en/zh SNR0 ≤.18）を基準に、Stage 9 は区間検出・環境音分離・利用条件確認を追加 |
| **Whisper small** | MIT（コード/重み） | 244M、多言語、遅め（0.55–0.90s/10s） | 比較/フォールバック | Stage 8 比較値を維持（新規推論なし） |
| **sherpa-onnx** (`k2-fsa/sherpa-onnx`) | Apache-2.0 | ONNX/NCNN で SenseVoice/Whisper/Paraformer/VAD を端末実行 | Android 直接利用候補 | **Android配備の本命**として調査・handoff記載（実機未検証） |
| **FunASR** (`modelscope/FunASR`) | MIT | SenseVoice配布元・ツール | 配布/前処理 | 利用 |
| **Silero VAD** | MIT | 上記 | 直接利用 | **採用**（会話区間） |

## 7. AIコンパニオン・自律行動
| 技術 | ライセンス | 内容 | 利用方法 | Stage 9 |
|---|---|---|---|---|
| **Project AIRI** (`moeru-ai/airi`) | MIT | 自己ホスト型AIコンパニオン（Live2D/VRM、記憶、発話、デスクトップ/モバイル志向） | 設計参考（会話・キャラクター表現・記憶の layering） | **設計参考のみ**（コード/モデルは組み込まず、Stage 13 の SpontaneousSpeechGate / EmbodiedBody との役割分担を整理） |
| **Open-LLM-VTuber / Amica 等** | 個別確認 | ローカル音声対話コンパニオン | 設計参考 | 参考 |
| **Engawa Phase 13 既存成果** | repo 内 | TruthMaintenanceLayer / NarrativeUnderstanding / OccAppraisal / WorldModelSession / SpontaneousSpeechGate / DeepSeekContextBridge | 直接接続 | **接続対象**（`docs/` と `SPEECH_GATE_INTEGRATION.md`） |

## 8. 端末内推論
| 技術 | ライセンス | 内容 | Stage 9 |
|---|---|---|---|
| **ONNX Runtime** | MIT | クロスプラットフォーム推論、INT8 QDQ、XNNPACK/NNAPI EP | **採用**: 量子化・CPU遅延・parityの実測基盤 |
| **LiteRT (旧TFLite)** | Apache-2.0 | Android標準、GPU/NPU delegate | **採用**: TFLite変換/遅延検証（Stage 8 方式踏襲） |
| **ncnn** (`Tencent/ncnn`) | BSD-3-Clause | 軽量C++推論、端末CPU最適化 | 調査のみ（ONNX Runtime/LiteRTで足りる） |
| **MediaPipe** | Apache-2.0 | 端末内タスク（顔・手・音声等） | 重複排除のため既存Google系認識との役割整理に記載 |
| **TensorRT** | Apache-2.0（NVIDIA SDK） | サーバ/GPU向け高速化 | L4 計測では PyTorch/ORT を使用（必須ではない） |

## 9. ライセンス分離サマリ（コード / 重み / データ）
- **商用・制限に注意（研究限定）**: VideoMAE / TimeSformer 重み（CC-BY-NC-4.0）、ESC-50（CC BY-NC 4.0、Stage 8 音響生徒の学習データ）、MOT17系 ReID 重み（研究・非商用）、Ultralytics YOLO11（AGPL-3.0）、Qwen2.5-VL（qwen-research）、SenseVoiceSmall 重み（FunASR MODEL_LICENSE）、LongVideoBench（CC-BY-NC-SA 4.0）。
- **比較的制約が軽い**: Qwen3-VL（Apache-2.0）、DINOv2/CLAP/SigLIP（Apache-2.0）、AST（BSD-3）、Whisper（MIT）、Silero VAD（MIT）、ONNX Runtime（MIT）、LiteRT（Apache-2.0）、ncnn（BSD-3）、Tesseract（Apache-2.0）、PaddleOCR/RapidOCR（Apache-2.0）、ByteTrack/BoT-SORT（MIT）、Project AIRI（MIT）、CLIP コード（MIT、重みは要確認）。
- **学習データ**: AudioSet ontology（CC-BY-4.0）だが音声本体は YouTube 由来で再配布不可。ImageNet 重みは研究利用条件を確認。Stage 9 の自前生成クリップ（合成オーバーレイ）は映画フレーム（CC-BY/PD/CC0）から生成し、生メディアはリポジトリに保存しない。

## 10. Stage 9 の採択方針（結論）
1. **教師**: Qwen3-VL-4B（主）＋ Qwen3-VL-2B / Qwen2.5-VL-3B（比較、後者は研究限定）、視覚埋め込み教師として DINOv2-small / CLIP ViT-B/32 / SigLIP-base / VideoMAE-base（NC・研究限定）、音響教師として AST / CLAP / YAMNet（3系統）。
2. **生徒候補**: Stage 9 の軽量視覚 CNN（自前マルチスケール＋領域プーリング）、MobileNetV3-small 骨格の事前学習転移モデル、軽量音響 Conformer/CRNN の改良版。教師全体の丸ごと蒸留はせず、**能力別部分蒸留**（変化スコア蒸留、AudioSet 527 補助蒸留、テキストイベントは構造化ラベルのみ利用）。
3. **直接利用**: Tesseract OCR（Stage 9 でも基準）、Silero VAD、SenseVoiceSmall（既存評価）、ONNX Runtime/LiteRT（量子化・配備検証）。
4. **アルゴリズム再実装/設計参考**: ByteTrack/BoT-SORT の追跡設計、Project AIRI のコンパニオン設計、PaddleOCR/RapidOCR・sherpa-onnx は Android handoff の移行先として記載。
5. **不採用・保留**: MobileViT（ライセンス/優位性不明）、BEATs/PANNs（AST/CLAP/YAMNet と重複、導入コスト）、ML Kit（プロプライエタリ・再現性）、TimeSformer（VideoMAE と重複・NC）、YOLO 新規学習（AGPL）。

## 11. 出典（確認先）
- https://github.com/facebookresearch/dinov2 , https://huggingface.co/facebook/dinov2-base
- https://github.com/openai/CLIP , https://huggingface.co/openai/clip-vit-base-patch32
- https://huggingface.co/google/siglip-base-patch16-224
- https://github.com/pytorch/vision , https://pytorch.org/vision/stable/models.html
- https://github.com/ultralytics/ultralytics , https://github.com/PaddlePaddle/PaddleDetection , https://github.com/megvii-model/YOLOX
- https://github.com/MCG-NJU/VideoMAE , https://huggingface.co/MCG-NJU/videomae-base (CC-BY-NC-4.0)
- https://github.com/facebookresearch/TimeSformer , https://huggingface.co/facebook/timesformer-base-finetuned-k400
- https://github.com/QwenLM/Qwen3-VL , https://huggingface.co/Qwen/Qwen3-VL-4B-Instruct , https://huggingface.co/Qwen/Qwen2.5-VL-3B-Instruct
- https://github.com/ifzhang/ByteTrack , https://github.com/NirAharon/BoT-SORT
- https://github.com/tesseract-ocr/tesseract , https://github.com/PaddlePaddle/PaddleOCR , https://github.com/RapidAI/RapidOCR
- https://huggingface.co/MIT/ast-finetuned-audioset-10-10-0.4593 , https://huggingface.co/laion/clap-htsat-unfused , https://github.com/tensorflow/models/tree/master/research/audioset/yamnet , https://github.com/qiuqiangkong/audioset_tagging_cnn , https://github.com/microsoft/unilm
- https://github.com/FunAudioLLM/SenseVoice , https://huggingface.co/FunAudioLLM/SenseVoiceSmall , https://github.com/k2-fsa/sherpa-onnx , https://github.com/snakers4/silero-vad , https://github.com/openai/whisper
- https://github.com/moeru-ai/airi
- https://github.com/microsoft/onnxruntime , https://github.com/google-ai-edge/LiteRT , https://github.com/Tencent/ncnn , https://github.com/google-ai-edge/mediapipe
