# Stage 4 Android 向け実現可能性レポート

> **注意**: Android 実機・エミュレータ・Android SDK は本環境になく、**実機評価は未実施**。以下の CPU 数値は Windows デスクトップ CPU 上の Python 計測であり、GPU 数値は Colab L4/T4 の実測である。Android 実機の速度・RAM・電池・発熱・APK増加量とは区別する。ONNX/TFLite/LiteRT/MediaPipe への変換・ビルドは未実施（静的解析のみ）。

## 1. 軽量ゲートのデスクトップCPU実測（`scripts/run_android_api_eval.py` → `results/android_feasibility.json`）
| モデル | 次元 | JSONサイズ | INT8重みサイズ | 特徴抽出µs | 線形ドットµs | 合計 ms/sample（デスクトップCPU） | INT8ドットµs |
|---|---|---|---|---|---|---|---|
| Stage3 reaction 線形 | 289 | 3,082 B | 314 B | 64.6 | 2.05 | **0.067** | 7.08 |
| Stage3 remember 線形 | 289 | 3,063 B | 314 B | 68.1 | 2.17 | **0.070** | 8.65 |
| Stage4 線形（578次元） | 578 | 5,997 B / 6,003 B | 618 B | 未計測（Stage4は特徴抽出重め） | 未計測 | 未計測 | 未計測 |
- 289次元モデルはデスクトップCPUで 1サンプル約0.07ms。Java/Kotlin実装でも同オーダーが期待できるが、**Android実機での検証は必須**。
- 精度面: Stage3/4線形モデルは OOD Macro-F1 .16〜.48 と低く、単独で記憶・発話判断を任せるのは危険（`OOD_EVALUATION_REPORT.md`）。常時実行はルール＋軽量ゲートの補助に限定。

## 2. 技術分類（A: 常時端末内 / B: 必要時端末内 / C: 外部API・研究GPU）
| 分類 | 技術 | 根拠・サイズ | 状態 |
|---|---|---|---|
| **A 常時実行候補** | ルール＋289/578次元線形ゲート（3〜6 KB、INT8 314〜618 B） | デスクトップCPU 0.07ms/sample（289次元）。OOD弱く補助限定 | 研究試作・CPU実測 |
| **A** | Silero VAD（ONNX, 約2MB） | 文献値・未計測（本環境に未導入） | 候補・未検証 |
| **A** | ML Kit OCR / Text Recognition（Google Play Services） | システム提供・APKモデル増加なし（推定）。画面テキスト・字幕・HUD数値の読み取りに有力 | 未検証（Stage1-3でML Kitは実機未使用） |
| **A** | 領域差分・dHash・パン補正・適応的フレーム選択（Stage3合成F1 .937、選択10.4%） | 軽量CPU。実画面での検証は未実施 | 研究試作（合成のみ） |
| **B 必要時端末内** | YOLOS-tiny（COCO, 6.3M params, 約25MB fp32/13MB fp16） | 最小の実測検出器。COCO val 120枚の実測は `REAL_WORLD_VISUAL_REPORT.md`。モバイルCPU/GPU速度は未計測 | 研究試作・GPU実測のみ |
| **B** | 小型CLAP/AST蒸留モデル、量子化Whisper tiny/base、軽量画像埋め込み（MobileNet/MobileViT等） | 本セッションでは未学習・未変換。候補 | 未実施 |
| **C 外部API・研究GPU** | DETR-ResNet50（41M, 約160MB）、AST（86.7M, 約350MB）、CLAP HTSAT（約150M, 約600MB）、Whisper small（244M, 約500MB）、Qwen2-Audio-7B（bf16約16GB）、Qwen3-VL-8B（bf16約16.8GB） | L4/T4実測のレイテンシ・VRAMは各レポート参照。端末常駐非現実的 | 研究GPU実測 |

## 3. 推定リソース（明示的に推定、未計測）
- APK増加: ルール＋線形重みのみバンドルなら **約3〜6 KB**。任意モデルは初回オンデマンドダウンロード推奨（10MB超は同梱しない）。ONNX Runtime Mobile AAR を同梱する場合 **約8〜15MB**（未ビルドの推定）。
- RAM: 常時ルール＋線形 **<5MB推定**。YOLOS-tiny量子化を必要時ロード **50〜150MB推定**。LLM 7〜8Bは16GB超で端末非現実的。
- 電池・発熱・CPU使用率: **未計測**（実機なし）。画面変化検出・VADを常時動かす場合の電力は実機プロファイル必須。

## 4. 移植可能性（静的評価）
- **ML Kit OCR**: 既存Androidで字幕・HUDのHP/MP/スコア/資源/メニュー数値を読む最有力候補。画面全体の大型VLM送信を避け、OCRテキスト＋軽量検出＋適応サンプリングでAPI呼び出しを削減。
- **MediaPipe / TFLite / LiteRT**: MobileNet系・MobileViT系の量子化画像分類/埋め込み、YAMNet/軽量音響分類、Silero VAD の移植が現実的。本セッションではモデル変換・ベンチマーク未実施。
- **ONNX Runtime Mobile**: 線形ゲート・小型Whisper・軽量CLAPのCPU実行候補。Python 3.15環境に onnxruntime wheel がなく本セッションでは未検証。
- **ボトルネック**: 実映像追跡のIDF1・実ゲームHUD理解・実AV融合は実機以前に研究評価が未達（`FAILURE_ANALYSIS.md`）。Android移植は「軽量ゲート＋OCR＋VAD＋適応サンプリング」を先行し、大型モデルは教師/サーバに留めるのが妥当。

## 5. プライバシー・データ取得
- 画面・音声はローカルで前処理（VAD/OCR/差分）し、外部APIへはユーザー許可時のみ派生テキスト/特徴を送る設計を推奨。生フレーム・生音声は既定で保存しない。機密UIは許可リスト/リダクションで除外。本セッションでは実装・実機検証は未実施（設計提言）。
