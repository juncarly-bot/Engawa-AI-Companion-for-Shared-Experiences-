# Stage 9 研究計画 — Integrated Perception, Temporal Cognition & Open-Source Knowledge Distillation

- 開始: 2026-12-20 / ブランチ `research/stage9-integrated-perception`（起点 `origin/main` 4a61653、参照 Stage 8 最終 `7b54684`）
- 作業ディレクトリ: `research/real-world-cognition-lab/stage9/`
- 参照ブランチ（変更しない）: Stage 8 最終 7b54684、Android統合仕様 71f58df、Phase 12 b7cb0f6、Phase 13 7058105、SpontaneousSpeechGate 38d4ad5、Phase 13統合 4e84057、独立監査 505e3eb、speech gate 最新 5f7cd87
- GPU: Colab L4（A100 は HTTP 503 で確保できず、L4 23,034 MiB / 12 vCPU / RAM 56.9GB）。CUレート 2.73/hr、開始残高 95.47 CU、追加消費上限 65 CU、最低予備残高 30 CU（残高の下限は30 CU、Stage 8 の予約 28 CU とは別に今回の指示に従う）。
- 原則: 実測と推定/proxy/構築シミュレーションを明記。教師モデル出力を人手GT扱いしない。有料API 0回。Astra封印データ未使用。生メディアは非コミット。CPUのみで完結する作業・文書化・集計ではGPUセッションを停止する。

## Phase 構成と実施内容
- **Phase 0 再監査**: Stage 8 SHA256/成果物検証、HGB8 fixture の完全精度化。Stage 8 fixture は丸め入力で .0296 の差分、L4 で Sintel から再計算するとフレーム/実行系差で特徴量が約0.003ずれ HGB8 は .0544 となり、Stage 8 記録値は L4 上でビット再現できないことが判明。そこで **生 uint8 フレーム + 完全精度 float32 特徴量 + 期待値** を保存する canonical fixture (`fixtures/s9_visual_fixture_full.npz`, 4.09MB) を構築し、再ロード・再計算差 **0.0** を確認した。
- **Phase 1 OSS調査**: `OSS_TECHNOLOGY_SURVEY.md`。DINOv2/CLIP/SigLIP/MobileNetV3/VideoMAE/TimeSformer/Qwen3-VL/Qwen2.5-VL/YOLO/RT-DETR/ByteTrack/BoT-SORT/PaddleOCR/RapidOCR/ML Kit/AST/CLAP/YAMNet/PANNs/BEATs/SenseVoice/Whisper/sherpa-onnx/Silero VAD/Project AIRI/ONNX Runtime/LiteRT/ncnn をコード・重み・データのライセンス分離つきで整理。
- **Phase 2 大規模教師比較**: 視覚は CLIP ViT-B/32・SigLIP-base・DINOv2-small・VideoMAE-base（CC-BY-NC-4.0）・Qwen3-VL-4B・Qwen3-VL-2B・Qwen2.5-VL-3B（qwen-research）を Stage 9 制御イベントクリップ（Sintel, S9 style）で比較。音響は AST（BSD-3）・CLAP（Apache-2.0）教師ヘッドを Stage 8 同一プロトコルで再計算し、Stage 9 生徒へ蒸留。教師出力は構造化イベント生成（Phase 7）にも使用する。
- **Phase 3 視覚改善**: 実映画フレーム 2fps 160x90 に制御オーバーレイを注入（S8 互換スタイル / S9 ランダムスタイル：スケール・フォント・色・位置・不透明度・背景・テキスト・圧縮/ぼかし/暗所/ノイズ/低解像度）。train bbb/tos/ed、val spring/cosmos/spritefright/agent327、test Sintel（clean S8/S9/hard 各204クリップ）、domain night/hgf（後日追加）。モデル: 凍結 S8-CNN/HGB8、S9-CNN-v2（482k, 7ch, 領域プーリング）、S9-CNN-HN（hard negative mining）、S9-MobileNet（ImageNet MobileNetV3-small 4ch）、S9-CNN+部分蒸留（DINOv2-small 変化スコアを陰性フレームに軟蒸留）。ゲーム実フレーム1,050枚（OCR数値変化 proxy）で未知ドメイン評価。
- **Phase 4 音響改善**: ESC-50（CC BY-NC 4.0、研究限定）・FSD50K CC0/CC-BY サブセット。AST/CLAP 教師埋め込み→ヘッド→生徒蒸留。Stage 9 生徒は Conformer-lite 597k を mixup・FSD背景混合・noise/gain・長時間学習で改善し、イベント P/R/onset、per-class 閾値+ヒステリシス、校正 ECE、未知音 AUROC（confidence/entropy/prototype cosine）を評価。Silero VAD / SenseVoice 再利用は別途実施・明記。
- **Phase 5 非同期待機**: Stage 9 積分実行の実測ステージ別レイテンシから離散イベント・スケジューラを構築（sync 2fps / async bounded queues / adaptive event-driven）。フレーム落ち率・遅延・キュー破棄・CPU/GPU バッチ性能を区別。
- **Phase 6 融合・重要度・Context Compiler**: Stage 9 統合トレースの生検出イベント（フレーム毎視覚・2.5秒毎音響・OCR・ASR）に対し、confidence gate・ルール重複統合・gated fusion・temporal attention・学習ロジスティック選択・Gated Context Compiler を比較。重要イベント保持率・重複削減率・文脈トークン削減・v4 QA/棄却・矛盾保留を評価。
- **Phase 7 長期叙事・因果**: Sintel 15分・Night 60分（+Stage 8 の Night 30分/TOS/LVB 教師イベント）について Qwen3-VL-4B で構造化イベントを生成。イベントDBに対する時系列順序・時刻検索・棄却・未来情報マスク（leakage control）を 60s/15分/30分/60分窓で評価。教師イベントはモデル出力であり人手GTではない。
- **Phase 8 自発発話ゲート統合**: `spontaneous-speech-gate` (5f7cd87) の 627-param gate 重み・独立評価 CSV を再利用。22特徴のうち実測・近似・欠損を分離し、Stage 9 統合トレースへ写像。LEGACY / SHADOW / DISTILLED(+safety guard) を mock API（有料API 0）と EmbodiedBody クールダウンで比較し、API削減・機会損失・誤発火伝播・重複反応を測定。
- **Phase 9 軽量化・Android準備**: S9-CNN / S9-MobileNet / S9音響生徒を ONNX FP32/FP16/dynINT8/staticINT8(QDQ, 実特徴校正) へ変換し、Colab VM CPU のレイテンシ・パリティ・サイズ・タスク精度を測定。実機（Motorola edge 40）は未検証と明記。
- **Phase 10 最終統合評価**: Stage 9 固定評価（Sintel 独立テスト + 制御注入GT）と Phase 6/5 シミュレーションを集約し、目標（視覚 R≥.80/P≥.75、音響 R≥.65/P≥.70/FA≤1/min、OCR R≥.95、重要保持≥.90、重複削減≥.70、QA≥.70/棄却≥.85、処理落ち<0.1%）に対する達成/部分/未達を信頼区間つきで明記。`STAGE8_VS_STAGE9.md` を作成。

## 制約・リスク
- L4 23GB VRAM は Qwen3-VL-4B fp16 (~9GB) 1モデル常駐は可能だが複数同時は不可。逐次ロード・gc・empty_cache。
- Colab セッションは消失し得るため、こまめに `/content/s9_outputs` をローカルへ Pull し、git commit/push する。
- Stage 9 の一部目標（未知ゲームUI、音響イベント高精度、実機）は難しい見込み。未達を隠さず記録する。
- 評価セットは学習・閾値選択・最終評価で分離（train: bbb/tos/ed、val: spring/cosmos/spritefright/agent327、test: sintel/night/hgf/実ゲーム frames/ESC fold4-5/FSD eval）。
