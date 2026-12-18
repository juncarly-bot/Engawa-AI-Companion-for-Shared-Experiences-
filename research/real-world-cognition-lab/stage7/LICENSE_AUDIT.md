# Stage 7 ライセンス監査（LICENSE_AUDIT）

Stage7で使用・生成したデータ、事前学習モデル、コード、派生重みの利用条件を記録する。**生メディア・再配布不可データ・秘密情報はリポジトリに保存していない**（Colab一時領域のみ）。法務判断ではなく研究利用のための確認記録。

## 1. データセット・メディア
| データ | 取得元 | ライセンス/条件 | 商用可否 | 生データ保存 | 派生物への注意 |
|---|---|---|---|---|---|
| MOT17（train FRCNN 7シーケンス：02,04,05,09,10,11,13） | HuggingFace `Lekim89/MOT17`（MOTChallenge配布のミラー） | MOTChallengeの**研究・非商用利用条件**（配布元ライセンスは"other"表記）。人手GT付き | **不可（非商用研究限定）** | 非コミット（Colab一時） | ReID重み `s7_reid_mobilenet.pt`、YOLO11s-MOT17ファインチューン重みは**非商用研究限定**。MOT17由来部分の商用利用には再学習・差し替えが必要 |
| ESC-50（2,000クリップ、公式fold） | `github.com/karoldvl/ESC-50`（Colab一時取得） | **CC BY-NC 4.0** | 不可（非商用） | 非コミット | Stage7 Conformer/教師ヘッド等は非商用研究限定（Stage7ではConformer本体を新規学習。AST/CLAPは事前学習モデル） |
| FLEURS ja_jp / en_us / cmn_hans_cn **test** split（各16クリップ抽出） | HuggingFace `google/fleurs`（`data/{lang}/audio/test.tar.gz`, `test.tsv`） | **CC-BY-4.0** | 可（出典表示） | 非コミット（16クリップのみ一時抽出） | 評価結果・CERの報告に留める。生音声は保存しない |
| 映画（OLD: Big Buck Bunny, Tears of Steel, Elephants Dream / NEW: Sintel, Spring, Cosmos Laundromat: First Cycle, Sprite Fright, Agent 327: Operation Barbershop） | W3C, download.blender.org, archive.org（各Blenderオープンムービー、解析には軽量エンコードを使用） | bbb/tos CC-BY-3.0、ed CC-BY-2.5、sintel CC-BY-3.0、spring CC-BY-4.0、cosmos/spritefright/agent327 は公式Blenderオープンムービー（CC-BY-4.0。archive.orgアイテムによってはlicenseurl未記載のため原配布元の表記を正とする） | 可（出典表示・改変表示） | 非コミット（Colab一時） | 特徴量・メトリクス・HGB JSON・小型MLP重みのみ保存。映画のフレーム画像は非保存 |
| 実オープンソースゲームのプレイ映像（6本：SuperTux 8分, Hedgewars, Minetest/Luanti, 0 A.D. Gameplay-Test, 0 A.D. Alpha 12, SuperTuxKart benchmark） | Wikimedia Commons（各Fileページの転載。ManifestにURL・ページ・ライセンス記載） | SuperTux: GPL、Hedgewars: GPLv2、Minetest動画: CC BY-SA 4.0、0 A.D.動画2本: CC BY-SA 4.0 / 3.0、SuperTuxKart動画: CC BY-SA 4.0（いずれもCommonsのLicenseShortName表記） | 条件付き（GPL/CC BY-SAの帰属・同一条件遵守） | 非コミット（Colab一時。フレームJPEG・OCR・特徴量も非コミット） | `results/game_real_contact.png`（6本のサムネイル合成、出典はManifest/ゲームレポートに明記）と集計メトリクス、学習重み（GRU/Transformer）のみ保存。再配布時は帰属・ライセンス表示を保持 |
| オープンソースゲームの制作物 | 上記各ゲーム | SuperTux (GPL), Hedgewars (GPLv2), Minetest/Luanti (LGPL系), 0 A.D. (GPL), SuperTuxKart (GPL) | 条件付き | — | 画面はゲームの著作物。研究目的の分析・特徴量のみ保存 |

## 2. 事前学習モデル・ツール
| 名称 | 用途 | ライセンス（確認範囲） | 重みのコミット |
|---|---|---|---|
| torchvision `mobilenet_v3_small` / `ssdlite320` / `fasterrcnn_mobilenet_v3_large_fpn`（ImageNet/COCO_V1） | フレーム・ReID特徴、検出器比較、学習初期化 | BSD-3-Clause（torchvisionコード・重み配布） | コミットせず。派生元の条件に従う |
| Ultralytics YOLO11s（`yolo11s.pt`、COCO）＋MOT17ファインチューン | 検出器・軌跡 | **AGPL-3.0**（コード・重み）、MOT17データは研究限定 | `s7_yolo11s_mot17_best.pt`（19.2MB）を研究記録として保存。**AGPL-3.0の条件（ソース提供・同一条件）に注意**。商用配布にはUltralyticsライセンスまたは別検出器が必要 |
| RT-DETR-l（ultralytics配布） | 検出器比較 | AGPL-3.0（Ultralyticsラッパー）、RT-DETR原実装はApache-2.0 | 非コミット |
| OSNet x0.25 MSMT17（HF `paulosantiago/osnet_x0_25_msmt17`） | ReID比較 | モデルカード GPL-3.0 表記、MSMT17学習（研究利用） | 非コミット |
| `MIT/ast-finetuned-audioset-10-10-0.4593`（AST） | 音響クリップ教師埋め込み | モデルカード BSD-3-Clause | 非コミット |
| `laion/clap-htsat-unfused` | 音響教師埋め込み | モデルカードのライセンスに従う（要確認） | 非コミット |
| `openai/whisper-small`、`Systran/faster-whisper-small`、DeepFilterNet3、Demucs `htdemucs`、SenseVoiceSmall（funasr）、DeepFilterNet | ASR・強調比較 | Whisper MIT、faster-whisper MIT(CTranslate2)、DeepFilterNet オープンソース（MIT/Apache系、要確認）、Demucs MIT、SenseVoice はモデル配布条件に従う | 非コミット（評価のみ） |
| Tesseract OCR（`tesseract-ocr`, `tesseract-ocr-jpn`, `pytesseract`） | 実ゲームOCR | Apache-2.0（Tesseract）、pytesseract Apache-2.0 | 非コミット（ツール） |
| scikit-learn / torch / transformers / onnxruntime 等 | 学習・評価 | BSD/MIT/Apache系 | — |

## 3. Stage7が新規保存する重み・モデル成果物
| ファイル（予定） | 由来 | 条件 |
|---|---|---|
| `weights/s7_reid_mobilenet.pt` | MOT17 GTクロップで学習（MOT17 + ImageNet初期化） | **非商用研究限定** |
| `weights/s7_yolo11s_mot17_best.pt` | YOLO11s(AGPL) + MOT17 train | **AGPL-3.0＋非商用研究限定** |
| `weights/s7_game_*.pt` | Wikimedia CommonsのGPL/CC BY-SAゲーム映像のOCR-proxyラベルで学習 | 研究利用。映像ライセンスの帰属・同一条件に注意 |
| `weights/s7_world_*.pt` | 自作テンプレート生成データ | 自作・制限なし |
| `weights/s7_audio_conformer.pt`、`weights/s7_frame_mlp80*.pt`、`weights/s7_speech_*`（未作成ならなし） | ESC-50（CC BY-NC）/旧Blender映画（CC-BY）/FLEURS＋BBB（CC-BY） | **非商用研究限定**（ESC-50由来）、CC-BYは出典表示 |
| `weights/android/*`（ONNX/INT8/pruned/QAT/TFLite変換） | 上記各モデルの派生 | 元モデルと同じ条件 |
| `independent_submission_v4/`、EVENT_SCHEMA、評価・学習スクリプト、集計JSON/CSV、ログ | 自己作成 | 研究用途。第三者モデルの重み同梱なし |

## 4. 遵守事項
- 生メディア（MOT17画像/GT、ESC-50/FLEURS音声、映画動画、ゲーム動画・フレームJPEG）は非コミット。`DATASET_MANIFEST.json` にURL・ライセンス・取得方法・非コミットを明記。
- 有料API・追加課金なし。Astra封印データへのアクセスなし。Android本体・main・Stage1〜6ディレクトリは未変更。
- 第三者モデル重みの再配布（ONNX再エクスポート等）は行わず、Stage7モデル（自作派生）のみ保存する。YOLO11s-FT重みはAGPL-3.0の研究記録として同梱し、商用配布時のライセンス確認を必須と明記。
- ゲーム映像のスナップショット（contact sheet）には出典タイトルとManifest参照を付す。
