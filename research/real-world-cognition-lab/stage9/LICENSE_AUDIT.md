# Stage 9 ライセンス監査（LICENSE_AUDIT）

- 監査日: 2026-12-20 / Branch `research/stage9-integrated-perception`
- 方針: **コード・モデル重み・学習/評価データを分離**し、「直接利用 / 教師利用 / 生徒学習データ / 設計参考」ごとに制約を明記。Stage 9 は研究目的（非商用）で行われ、商用配布・Android製品統合の可否は別途法務確認を前提とする。
- 有料API 0回、Astra封印データ未使用、生メディアはリポジトリに保存しない。

## 1. Stage 9 で新たに利用したモデル・重み
| モデル/成果物 | コード/重み | 学習データ・付随条件 | Stage 9 での用途 | 制約・注意 |
|---|---|---|---|---|
| **Qwen3-VL-4B-Instruct** | Apache-2.0 | Qwen3-VL 公開データ/モデル | 教師イベント生成（Phase 7）、VLM教師比較、構造化出力 | 端末非搭載。Apache-2.0 だが学習データ由来の第三権利は一般条項に従う。 |
| **Qwen3-VL-2B-Instruct** | Apache-2.0 | 同上 | VLM教師比較 | 同上。 |
| **Qwen2.5-VL-3B-Instruct** | **qwen-research ライセンス**（HFモデルカード明記） | 同上 | VLM教師比較（研究数値のみ） | **研究限定**。製品・商用利用不可。比較結果は研究報告に限定。 |
| **CLIP ViT-B/32** (`openai/clip-vit-base-patch32`) | コード MIT (openai/CLIP)。HFモデルカードに license 明示なし | OpenAI CLIP 公開重み | 教師比較（埋め込み変化検出） | 重みライセンスは HF カード未明示のため、**MIT準拠と解釈**したが商用時は要確認。 |
| **SigLIP base** (`google/siglip-base-patch16-224`) | Apache-2.0 | WebLI等（Google公開） | 教師比較 | 研究・商用可（Apache-2.0）。端末非搭載。 |
| **DINOv2-small** (`facebook/dinov2-small`, 22.1M) | Apache-2.0 | LVD-142M（公開画像） | 教師比較・部分蒸留（陰性フレームの変化スコア） | 研究・商用可。蒸留結果は生徒CNN重みに反映（Phase 3 `s9_vis_cnn_distill.pt`）。 |
| **VideoMAE-base** (`MCG-NJU/videomae-base`, 94.2M) | **CC-BY-NC-4.0**（HFカード・README明記） | Kinetics-400等 | 教師比較（2区間凍結特徴の変化スコア） | **非商用研究限定**。重み・派生特徴を製品に含めない。 |
| **AST** (`MIT/ast-finetuned-audioset-10-10-0.4593`, 86.6M) | BSD-3-Clause | AudioSet（YouTube音声、再配布不可） | 音響教師（埋め込み→ヘッド→生徒蒸留） | 重みはBSD-3。AudioSetラベル体系は CC-BY-4.0。 |
| **CLAP** (`laion/clap-htsat-unfused`) | Apache-2.0 | LAION-Audio等 | 音響教師（同上） | 研究・商用可。 |
| **Silero VAD** | MIT（pip `silero-vad` / ONNXモデル） | 公開音声 | VAD評価（Phase 4b） | 研究・商用可。 |
| **SenseVoiceSmall** (`FunAudioLLM/SenseVoiceSmall`) | コード MIT / **重み model-license**（FunASR MODEL_LICENSE） | 公開音声 | Stage 9 統合パイプラインのASR（Stage 8から継続） | 重み再配布・商用条件は **MODEL_LICENSE を法務確認**。Stage 9 では統合評価のみに使用。 |
| **MobileNetV3-small** (torchvision) | コード BSD-3-Clause / ImageNet-1K 重み | ImageNet | S9-MobileNet 生徒の初期化 | 重みは torchvision 配布。ImageNet 利用条件は研究目的の範囲で使用。 |
| **OpenAI CLIP/DINOv2 等の派生重み** | 上記各ライセンス継承 | — | 教師比較・蒸留の成果物 | 蒸留モデル（`s9_vis_cnn.pt`, `s9_vis_cnn_distill.pt` 等）は自前学習だが、教師由来の制約（DINOv2 Apache、CLIP MIT、AST BSD-3、CLAP Apache、ESC-50 CC BY-NC）を引き継ぐ可能性があるため、**研究利用限定**として扱う。 |

## 2. Stage 9 で利用したデータ
| データ | ライセンス/出所 | 利用 | 注意 |
|---|---|---|---|
| Blender films (Sintel/Tears of Steel/ED/Spring/Cosmos Laundromat/Sprite Fright/Agent 327/Caminandes) | CC-BY-3.0/4.0、CC-BY-2.5 等 | 実フレーム評価・教師イベント・統合タイムライン（ストリーミングのみ） | 作品クレジット保持。生動画はリポジトリ非保存。 |
| Night of the Living Dead / His Girl Friday | Public Domain（archive.org 表記） | Sintel/HGF/Night 統合評価・ドメイン転移 | 生動画非保存。 |
| BBB (Big Buck Bunny) | CC-BY-3.0 | 学習フレーム | 同上。 |
| ゲーム動画13本（11タイトル、Wikimedia Commons） | GPL / CC-BY / CC-BY-SA / PD（Stage 8 manifest に個別記録） | Stage 3b 実ゲームUI OCR-proxy転移評価 | 生動画はローカル/VMのみ、リポジトリ非保存。抽出フレーム npz（1,050枚）は評価fixtureとして保存（出所・ライセンスは `DATASET_MANIFEST` と Stage 8 manifest に従う）。 |
| **ESC-50** | **CC BY-NC 4.0**（非商用） | 音響教師/生徒の学習・評価・統合の音響イベント注入 | 音響生徒重み `s9_audio_student_improved.pt` は ESC 由来のため**研究・非商用限定**。 |
| **FSD50K サブセット 5,576クリップ** | CC0 1.0 / CC-BY 3.0 のみ（NC・Sampling+除外） | 音響マルチラベル学習・評価・背景混合 | 個別クリップの license を `inputs/fsd50k_selected_manifest.csv` に記録。 |
| 音ゲー/擬似会話混合物（FSD speech + ESC background） | 上記由来の合成 | Silero VAD 評価 | 合成タイミングGT、実会話GTではない。 |
| 映画フレーム由来の制御注入クリップ（train/val/test、hard corruption） | 上記映画ライセンス継承 + 合成オーバーレイ | Phase 3/2 評価 | 合成オーバーレイは自前生成。**人手GTではない**。 |
| Stage 8 教師イベント `teacher_events_all.jsonl` | Qwen3-VL-4B 出力（Apache-2.0）由来 | Phase 7 narrative 評価 | 教師モデル出力を人手GTとして扱わない。 |
| SpontaneousSpeechGate 成果物（commit 5f7cd87） | Engawa repo 内の自前研究成果物（コード/重み/合成独立評価CSV） | Phase 8 統合評価・独立評価再現 | `gate/` にコピー。合成評価データ（manifest に synthetic=true）。 |
| LongVideoBench QA-520 / Video-MME 45 | CC-BY-NC-SA 4.0 / 研究利用 | Stage 8 結果を比較基準として引用 | 生動画・生データは非保存。 |
| MOT17 由来 ReID/追跡 | 研究・非商用 | Stage 8 成果を引用（Stage 9 では新規学習なし） | 重みは `weights/` に含めず Stage 8 参照。 |

## 3. コード・ツール
- **ONNX Runtime**（MIT）、**LiteRT**（Apache-2.0）、**ncnn**（BSD-3-Clause）、**Tesseract**（Apache-2.0）、**PyTorch/torchvision**（BSD-3-Clause）、**Hugging Face Transformers**（Apache-2.0）、**timm**（Apache-2.0）、**Pillow/numpy/scipy/librosa** 等は各OSIライセンスに従う。
- **Ultralytics YOLO11**（AGPL-3.0）は Stage 9 の統合評価では使用せず（Stage 8 の追跡/人物検出の記録を参照）。Stage 9 新規コードに AGPL 依存はない。
- 生成した Stage 9 コード・文書は Engawa リポジトリの研究ブランチにコミットする。サードパーティのモデル重みは再配布せず、一部の自前学習重みのみ保存する（上記の継承制約に従う）。

## 4. データ・プライバシー
- 外部有料API送信なし（DeepSeek等への送信なし）。ユーザー実データ・実機画面・音声は未使用。
- 評価は公開映画・公開音声・合成注入のみ。ゲート評価は合成シナリオ/合成特徴であり、実ユーザーの発話ログを含まない。
- 生成物の個人情報: なし。`SpontaneousSpeechGate` は 22 数値特徴と opaque ID のみを想定し、生テキスト/画像を保存しない設計（Stage 8 統合仕様準拠）。

## 5. 結論（Stage 9 時点）
- **研究利用は可**（非商用条件の ESC-50・VideoMAE・LongVideoBench・Qwen2.5-VL を含むため、成果物全体は研究限定）。
- **商用/Android製品統合には**: ESC-50 非依存の音響モデル再学習、VideoMAE/Qwen2.5-VL の除去、SenseVoice 重みライセンス確認、CLIP重みライセンス確認、YOLO AGPL の整理、が必須。
- 自前 CNN（`s9_vis_cnn*.pt`, `s9_vis_mobilenet.pt`）は映画 CC-BY/PD フレーム + 合成オーバーレイ学習だが、DINOv2蒸留版は DINOv2 (Apache-2.0) の派生、MobileNet 版は ImageNet 重み由来のため、いずれも研究用として配布する。
