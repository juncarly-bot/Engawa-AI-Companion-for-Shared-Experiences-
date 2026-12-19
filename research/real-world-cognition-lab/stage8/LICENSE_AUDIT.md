# Stage 8 ライセンス監査（LICENSE_AUDIT）

- 監査日: 2026-12-19 / ブランチ `research/active-perception-stage8`
- 原則: 生メディアはリポジトリに保存しない。取得URL・ページ・ライセンス・SHA256・用途を `DATASET_MANIFEST.json` と `results/data/` に記録する。商用利用可否を区別し、研究限定・非商用データ由来の重みは Android 引き渡しで明示する。
- 有料API: 0件。Astra 封印データ: 未アクセス。

## 1. Stage 7 監査（継承）
- Stage 7 の 157 ファイル SHA256 を全件再計算し一致（`BASELINE_AUDIT.md`）。Stage 7 のライセンス記録（MOT17 研究限定、YOLO11s-FT AGPL-3.0 + MOT17、ESC-50 CC BY-NC 4.0、FLEURS CC-BY-4.0、Blender CC-BY、ゲーム動画 GPL/CC BY-SA）を継承。
- Stage 7 の Long-Video Teacher Lab (`669436f`) の 136 ファイル SHA256 も一致。LongVideoBench CC-BY-NC-SA 4.0（研究・非商用）、Video-MME 公開評価セット（研究用）。

## 2. Stage 8 新規データ（Phase 1 で実取得・SHA256記録済み）

### 2.1 実映像 19 作品（合計 32,624.1 秒 = 9.07 時間、3,667,400,550 bytes）
| key | 作品 | ドメイン | ライセンス（取得時点） | 出典 |
|---|---|---|---|---|
| bbb | Big Buck Bunny | 3Dアニメ | CC-BY-3.0 (Blender Foundation) | media.w3.org |
| tos | Tears of Steel | SF実写/対話 | CC-BY-3.0 (Blender Foundation) | download.blender.org |
| ed | Elephants Dream | 3Dアニメ | CC-BY-2.5 (Blender Foundation) | archive.org |
| sintel | Sintel | 3Dアニメ | CC-BY-3.0 (Blender Foundation) | archive.org |
| spring | Spring | 3Dアニメ | CC-BY-4.0 (Blender Animation Studio) | archive.org |
| cosmos | Cosmos Laundromat: First Cycle | 3Dアニメ | CC-BY-4.0 (Blender Foundation) | archive.org |
| spritefright | Sprite Fright | 3Dアニメ | CC-BY-4.0 (Blender Studio) | archive.org |
| agent327 | Agent 327: Operation Barbershop | 3Dアニメ | CC-BY-4.0 (Blender Foundation) | archive.org |
| sita | Sita Sings the Blues | 2Dアニメ/音楽/対話 | **CC0**（Wikimedia Commons ページ表示; 原作品は Nina Paley CC BY-SA 3.0） | Wikimedia Commons (480p transcode) |
| night | Night of the Living Dead (1968) | 実写映画/対話 | Public Domain | archive.org |
| hgf | His Girl Friday (1940) | 実写映画/対話 | Public Domain | archive.org |
| general | The General (1926) | 実写無声映画 | Public Domain（1926年公開） | archive.org |
| plan9 | Plan 9 from Outer Space (1959) | 実写映画/対話 | CC0 / Public Domain（archive.org item） | archive.org |
| caminandes1-3 | Caminandes 1/2/3 | 3Dアニメ | CC-BY-3.0 (Blender Foundation) | archive.org |
| nasa_ice | NASA Weekly Arctic Sea Ice Age 1984-2019 | 教育/科学 | Public Domain (NASA) | Wikimedia Commons |
| nasa_comet | NASA Interstellar Comet 2I/Borisov Hubble | 教育/科学 | Public Domain (NASA) | Wikimedia Commons |
| nasa_oceans | Draining the Oceans (NASA) | 教育/科学 | CC-BY-3.0 (NASA) | Wikimedia Commons |

- 注: `sita` の 480p vp9 transcode は映像トラックのみ（音声なし）。音声付き検証には使用していない。`nasa_oceans` も音声なし。その他は音声トラックあり（ffprobe 実測）。
- Blender 映画8本のうち bbb/tos/ed は Stage7 学習、sintel/spring/cosmos/spritefright/agent327 は Stage7 新規評価と同一。Stage8 では bbb/tos を学習、ed を校正、NEW5 をテスト、sita/night/hgf はクリップ評価のみ（学習不使用）。

### 2.2 実ゲーム 11 タイトル・13 動画（2,450.9 秒 = 40.8 分、954,028,407 bytes）
Wikimedia Commons の各ファイルページの `extmetadata` から取得（`results/data/games_meta.json` に artist/URL/SHA256 記録）:
- SuperTux (GPL), Hedgewars (GPLv2), Minetest/Luanti (CC BY-SA 4.0; ゲーム本体 LGPL), 0 A.D. 2本 (CC BY-SA 4.0 / 3.0; ゲーム GPL), SuperTuxKart (CC BY-SA 4.0; ゲーム GPL)
- 新規: Xonotic (GPLv3), OpenArena (GPLv3), Tux Racer 2本 (GPL), Red Eclipse (CC BY 3.0), Gigalomania (GPLv2), Anarch (Public domain)
- 用途: 実ゲーム画面の OCR-proxy 評価・動的シーングラフ（ゲーム2本）。動画由来の制約とゲーム本体ライセンスを分離して記録。

### 2.3 実録音音響 5,576 クリップ（12.68 時間、4,026,185,448 bytes）
- **FSD50K**（Zenodo record 4060432、HF mirror `Fhrozen/FSD50k`）。公式メタデータのクリップ別ライセンスを記録し、**CC0 1.0 (2,789) と CC-BY 3.0 (2,787) のみ**を取得。CC-BY-NC 3.0 と Sampling+ は**不取得**（商用配慮）。全 51,197 クリップ中 dev 3,300 選択中 3,276 取得・eval 2,300 全取得。ライセンス・SHA256・バイト数・URL は `results/data/fsd50k_selected_manifest.csv`（5,576行）に記録。
- ESC-50 2,000 本（CC BY-NC 4.0、非商用研究限定）は Stage7 比較・混合ベンチ・統合のイベント注入に使用。ESC-50 由来の混合学習は非商用研究限定。
- FLEURS test（CC-BY-4.0）と BBB 音声（CC-BY-3.0）、FSD50K 実録音ノイズを ASR 評価に使用。

### 2.4 独立意味理解 QA 520 問（LongVideoBench validation）
- ライセンス: **CC-BY-NC-SA-4.0（研究・非商用）**。HF mirror `Jialuo21/LongVideoBench`（注釈・動画）と `lccshunli/LongVideoBench`（subtitles.tar, 117MB）を使用。Long-Video Teacher Lab が使用した15動画IDを除外した212動画・520問（10分以下229問 / 10〜60分291問、全動画に字幕あり）。動画合計 13.98 GB はエフェメラルVMのみ、SHA256・尺・URLを `results/longvideo_prep/qa520_video_meta.json` に記録。
- **Video-MME** 公開評価セット（研究用）から、音声・字幕付きの独立サブセット **15動画・45問**（short 36 / medium 9、全動画に音声・SRTあり）を fusion 用に選択（`results/longvideo_prep/vmme_fusion_questions.json`。当初計画は24動画72問だったが、音声・字幕が揃う動画に限定した実取得数は15動画45問）。ミラー `vid-modeling/videomme` と `lmms-eval/Video-MME` 注釈を使用。
- 字幕・ASR・OCR: 字幕は LongVideoBench 公開字幕、Video-MME 公開 SRT。実 ASR は SenseVoiceSmall、実 OCR は Tesseract の出力（自動生成であり正解字幕ではない）。Night of the Living Dead の SRT は archive.org の ASR 生成字幕（人手検証なし）であり正解字幕として扱わない。

### 2.5 モデル・重みのライセンス
| モデル/重み | ライセンス | 用途・制約 |
|---|---|---|
| Qwen3-VL-4B-Instruct | Apache-2.0 | 教師 VLM（fp16 T4） |
| Whisper-small | MIT | ASR 比較 |
| SenseVoiceSmall (FunASR/ModelScope) | モデルカードに準拠（FunASR は MIT、SenseVoice 重みは ModelScope 配布条件を確認要） | ASR 比較・統合。**商用配布時は再確認が必要（未確認事項）** |
| AST (`MIT/ast-finetuned-audioset-10-10-0.4593`) | BSD-3-Clause（モデルカード） | 教師埋め込み（重みは再配布せず、埋め込み/ヘッドのみ保存） |
| CLAP (`laion/clap-htsat-unfused`) | モデルカード要確認（LAION CLAP; 研究用） | 教師埋め込み |
| YOLO11s (Ultralytics) / s7_yolo11s_mot17_best.pt | **AGPL-3.0** + MOT17 研究限定 | 検出・追跡・シーングラフ・統合。Android 商用配布には不適（研究限定） |
| MOT17 データ由来 ReID (`s8_reid_mobilenet.pt`, s7_reid) | MOT17 research/non-commercial | 研究限定 |
| MobileNetV3-small (torchvision ImageNet) | BSD-3-Clause（torchvision）/ ImageNet 重みはモデルカード条件 | 特徴抽出・ReID 初期化 |
| Stage8 視覚モデル（HGB/MLP/TCN/GRU/Transformer/CNN） | 本研究成果（学習データ: Blender CC-BY + 合成イベント）。コードは研究成果物 | バンドル可（映画は CC-BY、合成イベント） |
| Stage8 音響生徒（Conformer-lite MTL） | ESC-50 CC BY-NC 4.0 + FSD50K CC0/CC-BY 混在学習 → **非商用研究限定**（ESC-50 由来のため） | 商用化には ESC-50 を除いた再学習が必要 |
| Stage8 教師ヘッド（AST/CLAP 線形ヘッド） | 学習は ESC-50（非商用）+ FSD50K | バックボーンは別途取得が必要。研究限定（ESC ヘッド） |
| Tesseract OCR | Apache-2.0 | OCR |
| PyTorch / ONNX Runtime / TensorFlow | BSD系 / MIT / Apache-2.0 | 変換・推論 |

- データ漏洩・分離は `DATA_LEAKAGE_AUDIT.md` を参照。
- Stage8 成果物（コード・レポート・メタデータ・重み）は研究用であり、商用 Android 統合前に上記の非商用/AGPL/研究限定項目の整理が必要である。
