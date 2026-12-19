# Stage 8 Android 統合仕様書（STAGE8_ANDROID_INTEGRATION_SPEC）

- **文書種別**: Android 統合仕様（モデル選抜・既存認識との重複排除・`RuntimeBudget` 配置・`SpontaneousSpeechGate` 入力マッピング契約）
- **作成日**: 2026-12-20
- **対象アプリ**: Engawa Android（Motorola edge 40 / Android 14+ を想定。**実機未接続・未検証**）
- **参照研究（変更禁止・読み取りのみ）**: `research/active-perception-stage8` = `20198ca56bd0b8b09fb4507a07b44ff3a95b390a`（`origin/research/active-perception-stage8` と一致）
  - `research/real-world-cognition-lab/stage8/FINAL_REPORT.md`
  - `research/real-world-cognition-lab/stage8/MODEL_COMPARISON.csv`
  - `research/real-world-cognition-lab/stage8/ABLATION_RESULTS.csv`
  - `research/real-world-cognition-lab/stage8/FAILURE_ANALYSIS.md`
  - 補足参照: `ANDROID_MODEL_HANDOFF.md`, `LICENSE_AUDIT.md`, `VISUAL_ATTENTION_REPORT.md`, `AUDIO_EVENT_REPORT.md`, `SPEECH_RECOGNITION_REPORT.md`, `MULTIMODAL_FUSION_REPORT.md`, `GAME_AND_UI_UNDERSTANDING_REPORT.md`, `TEACHER_DISTILLATION_REPORT.md`, `END_TO_END_REPORT.md`
- **統合ベース（本仕様の基点）**: `origin/integration/phase13-embodied-speech-gate` = `4e840575fdbb6b5bd3e72ede9ccd37a805daac21`（`63a01f9` の Phase 12/13/自発発話研究統合に、`SpontaneousSpeechGate` 本体・`SpontaneousSpeechGateBridge`・Android 統合テストを追加したコミット。親: `feature/phase13-cognitive-companion` `7058105`、`feature/phase12-personal-companion` `b7cb0f6`、`feature/spontaneous-speech-policy-distillation` `38d4ad5` を含む）
- **本タスクの変更範囲**: `engawa/STAGE8_ANDROID_INTEGRATION_SPEC.md` の追加のみ。コード・アセット・Gradle・研究リポジトリ・他ブランチは変更しない。
- **構造的制約**: 新規 GPU 学習なし／有料 API 0 回／研究ブランチ全体のマージなし／PC 連携（Issue #20）保留／VOICEVOX・端末内汎用 LLM・有料 API 依存・公開リリース禁止／実機未検証の性能を保証しない。

> **区分の原則**: 本仕様の数値には必ず評価区分を付す。Stage 8 の視覚イベントは**合成・制御イベント**、映画カットは **ffmpeg proxy**、ゲーム UI は **OCR 数値トークン proxy**、融合は**構築シミュレーション**、ASR は**読み上げ音声**、Android 変換は **Colab VM CPU 実測（実機ではない）** である。Android 実機（Motorola edge 40）のレイテンシ・RAM・発熱・電池・実画面/実再生音での精度はすべて**未検証**である。

---

## 0. 結論サマリ（選抜結果）

### 0.1 採用候補（すべて条件付き・既定 OFF・非同梱）

| 区分 | 採用候補 | 状態 | 用途 | 主な根拠（区分付き） |
|---|---|---|---|---|
| 新規モデル | **S8-CNN fp32 ONNX**（`vis_cnn_fp32.onnx`、79,537 params、326,855 B） | **採用候補（研究試作・opt-in・既定 OFF・非同梱）** | `visual_event_score` の主ソース | 合成・制御イベント 36 クリップで macro recall **.9889** / precision **.9036**（thr .81）。NEW 映画 proxy F1 は .3825 と低く、scene transition 用途には使わない。Colab VM CPU 0.766 ms/frame、fp32 parity 0.0 |
| 条件付き採用候補 | **S8-HGB8 JSON**（`s8_vis_hgb.json`、1,693,766 B） | **条件付き採用候補（映画シーン遷移専用・opt-in・既定 OFF・非同梱）** | 映画/動画再生時の `scene_transition` | NEW5 映画 scene-cut proxy（ffmpeg scene>0.25）で F1 **.7108** / FA .408 ep/min（S8-CNN は F1 .3825 / .937）。ただし拡張イベント recall は .3750、200 特徴抽出器は Android 未移植、ゲーム UI への零ショットは不転移 |
| 既存経路を継続利用 | **SenseVoiceSmall int8 ASR**（既存 `sensevoice_asr_int8`、`PlaybackWords` / sherpa-onnx） | **既存検証済み経路を維持（新規モデル追加なし）** | 再生音 ASR → `media_dialogue` 等 | Stage 8 再評価（FLEURS 新規64本/言語、読み上げ音声）で SNR0 CER/WER: ja **.1066** / en **.1291** / zh **.1069**（目標 ≤.18）。Whisper-small より ja/zh で優位、T4 で 0.100–0.114 s/clip。**ASR と環境音経路は分離**（強調・分離なし） |
| 設計パターン | **Gated Fusion（信頼度・可用性ゲート付きスコアフォールバック）** | **採用（写像・方策として実装。学習型融合モデルは不採用）** | `audio_available` による音響特徴の無効化・フォールバック | 構築シミュレーションで naive 連結は missing_audio 時 F1 .3734→**.1849**、cross-attn は .4008→**.0935** に崩壊。score-level 閾値ゲートは missing_audio で **.3590**（visual+subtitle と同等）を維持（ただし clean は .3170 で cross-attn .4008 より低い）。 |
| 既存経路を継続利用 | **YAMNet（既存 `yamnet_tflite`）** | **既存検証済み経路を維持** | `audio_cue_conf` / `media_dialogue` の音響側証拠 | Google YAMNet TFLite（既存）。Stage 8 音響生徒 Conformer-lite は不採用のため、音響イベントは既存 YAMNet を正本とする。YAMNet スコアの gate 特徴量への校正は未実施 |

**重要**: 本仕様で「採用候補」と呼ぶものは、研究実測と選抜判断を示すものであり、**本番既定 ON・APK 同梱・実機検証済みを意味しない**。すべて既定 OFF のオプトイン研究経路であり、`PerceptionModelAcceptance` の fail-closed 方針（未知 ID・研究/保留モデルは非同梱・非既定）を維持する。

### 0.2 不採用・保留（明示）

| 対象 | 判定 | 理由（要約） |
|---|---|---|
| **Conformer-lite MTL 音響生徒**（および弱い音響からの内心・感情断定） | **不採用（品質・ライセンス）** | ESC-50 CC BY-NC 4.0 由来で非商用研究限定。混合 macro-F1 .4606（per-class val 閾値。global .4405、目標 ≥.75）、event P .3962 / R .5000（目標 .70/.65）、onset .471 s（目標 ≤.40）、未知音 AUROC .6247。Sigh/Gasp/Crying/Whispering/Shout/Child_speech は recall 0。**弱い音響的手がかりで内心を断定しない**。既存 YAMNet を維持 |
| **蒸留 v2 TCN**（および v1/v2 の MLP / TCN / GRU / Transformer、量子化・pruning・QAT・TFLite 変種） | **不採用** | v2 TCN が最良でも macro recall **.5972** / precision .7991 / Recall@3 .8278 で S8-CNN（.9889/.9036）に遠く及ばず、Android 変換も未実施。v1 は TCN .1028、MLP .0056 等で崩壊。差分画像 CNN を直接使う S8-CNN が本命 |
| **HGB8 零ショットのゲーム UI 検出** | **不採用** | OCR 数値変化 proxy（11 タイトル・13 動画・1,050 フレーム）で AUROC **.5838** とフレーム差分 **.7075** に劣る。AP .7167 vs .7958、thr .38 F1 .1383、best-F1 .6435 vs .7787。ゲームデータ未学習・proxy ラベルであり、ゲーム画面のシーン遷移/意味理解には使わない |
| dynamic INT8（CNN / audio student 等） | **不採用** | CNN dyn 3.493 ms vs fp32 0.766 ms（VM CPU）、recall .9375。audio dyn 54.044 ms vs fp32 9.077 ms（約6倍遅い）。サイズ減より速度・精度劣化が不利 |
| static INT8（CNN / audio student） | **保留（サイズ制約時の代替候補、既定不使用）** | 実特徴校正で Stage 7 の破綻は解消（CNN .8958/.8421、audio .3998/.1628）。ただし fp32 から精度低下。CNN fp32 は 326,855 B と小さく、置き換える積極理由なし |
| fp16 ONNX | **保留（CPU 未評価）** | CPU ORT でロード不可/ネイティブクラッシュ（GRU）。GPU/NNAPI 向けの変換サイズ・op のみ確認。Android 実機の NNAPI/GPU 検証なし |
| Whisper-small | **保留（不採用、既存 SenseVoice 維持）** | MIT だが約 244M params で常時再生音観測には重い。Stage 8 でも ja/zh は SenseVoice 優位、en は条件付き優位。既存 `sensevoice_asr_int8` を置換する理由なし |
| Tesseract OCR | **不採用** | Stage 8 評価用（長編/ゲーム proxy）。既存 Google ML Kit OCR があり、二重 OCR は容量・速度・保守で不利 |
| ActiveGaze / 固定 6 フレーム / ROI 学習型 | **不採用・保留** | 全5目標同時達成なし（固定6 選択率 16.7% > 15%、固定7 recall .8417 < .85、ActiveGaze ROI 精度 .4306）。固定6 は実機トライアルまで保留 |
| YOLO11s / MOT17 ReID / トラッカー | **不採用（ライセンス・目標未達）** | YOLO11s は AGPL-3.0、MOT17 は研究限定。test11 IDF1 .6241（目標 .70）、再登場 .5625（目標 .60）で未達 |
| Qwen3-VL-4B 教師・長編イベント教師 | **不採用（Android 非搭載・内容未検証）** | GPU 教師モデル。教師イベントはスキーマ 171/171 準拠でも字幕 grounding proxy .275、因果/伏線/予測 0 件。ナラティブ評価は question_only .875 に汚染。Android 統合対象外 |
| Stage 8 バンドル 3 種そのまま | **不採用** | 1.392 MB / 7.273 MB / 20.903 MB のバンドルは不採用変種・ライセンス制限物（ReID, AGPL, ESC-50 由来等）を含む。必要物のみ個別選抜する |

---

## 1. 対象成果物と「33 ファイル」の範囲

参照研究の `research/real-world-cognition-lab/stage8/weights/android/models/` は **33 ファイル**（モデル変換物 **30** ＋検証用 fixture **3**）で構成される（合計 15,047,542 bytes）。研究進捗の「models 33 ファイル＋fixtures」という表現は、このディレクトリの実ファイル数（fixture を含む 33 件）に対応する。加えて選抜判断の対象となる次の 3 件を別枠で扱う。

- **HGB8 JSON**: `weights/visual/s8_vis_hgb.json`（1,693,766 B、SHA-256 `10c190a12b4fc554eb4741bfed43f63aa7982552e242d30874085bd9e2909bab`）— 33 ファイル外。
- **SenseVoiceSmall**: 既存アプリの `sensevoice_asr_int8`（APK 同梱ではなく初回利用時ダウンロード、sherpa-onnx 経由）。33 ファイル外。
- **Gated Fusion**: モデル重みではなく写像・方策。33 ファイル外。

### 1.1 33 ファイル全件マトリクス（`weights/android/models/`）

判定凡例: **採用候補**（opt-in・既定 OFF・非同梱）／**条件付き**／**保留**（将来の条件付き候補）／**不採用**／**検証用**（fixture、非同梱）。

| # | ファイル | bytes | 種別 | 判定 | 主な根拠（Stage 8 実測・区分） |
|---:|---|---:|---|---|---|
| 1 | `audio_fixture.npz` | 702,742 | fixture | 検証用 | 音響メル入力・期待確率の parity 用。配布物ではない |
| 2 | `audio_student_dyn_int8.onnx` | 736,828 | 音響生徒 | 不採用 | ライセンス非商用＋VM CPU 54.044 ms（fp32 9.077 ms の約6倍遅い） |
| 3 | `audio_student_fp16.onnx` | 1,249,777 | 音響生徒 | 不採用 | ライセンス非商用＋CPU 未評価 |
| 4 | `audio_student_fp32.onnx` | 2,425,977 | 音響生徒 | 不採用 | ESC-50 CC BY-NC 4.0 由来。混合 macro-F1 .4606（per-class）/ .4405（global）、event P .3962 / R .5000、onset .471 s（すべて目標未達） |
| 5 | `audio_student_static_int8.onnx` | 815,969 | 音響生徒 | 不採用 | 同上。ESC macro-F1 .3998 / FSD .1628 / event F1 .2655 で更に低下 |
| 6 | `fixtures_s8.json` | 1,638,538 | fixture | 検証用 | 視覚 6 種・音響 3 種の sigmoid 後期待値。配布物ではない |
| 7 | `vis_cnn_dyn_int8.onnx` | 101,317 | 視覚 CNN | 不採用 | VM CPU 3.493 ms（fp32 0.766 ms の約4.5倍遅い）、recall .9375 / precision .8947 |
| 8 | `vis_cnn_fp16.onnx` | 172,933 | 視覚 CNN | 保留 | CPU ORT 実行不可。GPU/NNAPI 実機未検証 |
| 9 | `vis_cnn_fp32.onnx` | 326,855 | 視覚 CNN | **採用候補** | 合成制御ベンチ recall **.9889** / precision **.9036**（thr .81）、追加3作品 .8988/.7123、NEW 映画 proxy F1 .3825（scene 用途は不向き）。VM CPU 0.766 ms、parity 0.0 |
| 10 | `vis_cnn_static_int8.onnx` | 114,970 | 視覚 CNN | 保留 | 実特徴校正で破綻せず recall .8958 / precision .8421（fp32 から −10.4pt recall）。VM CPU 0.482 ms。サイズ最優先時のみ |
| 11 | `vis_gru_dyn_int8.onnx` | 207,944 | 視覚時系列 | 不採用 | v1 蒸留 GRU。macro recall .2250 |
| 12 | `vis_gru_fp16.onnx` | 105,243 | 視覚時系列 | 不採用 | 同上・CPU 未評価 |
| 13 | `vis_gru_fp32.onnx` | 206,470 | 視覚時系列 | 不採用 | v1 蒸留 GRU macro recall .2250 / precision .4821 |
| 14 | `vis_gru_static_int8.onnx` | 209,472 | 視覚時系列 | 不採用 | v1 蒸留 GRU static recall .2250 |
| 15 | `vis_mlp_dyn_int8.onnx` | 176,963 | 視覚時系列 | 不採用 | v1 蒸留 MLP recall .0056（QAT/ pruning/TFLite でも改善せず） |
| 16 | `vis_mlp_fp16.onnx` | 332,583 | 視覚時系列 | 不採用 | 同上・CPU 未評価 |
| 17 | `vis_mlp_fp32.onnx` | 644,201 | 視覚時系列 | 不採用 | v1 蒸留 MLP recall .0056 / precision .0800 |
| 18 | `vis_mlp_pruned50.onnx` | 641,560 | 視覚時系列 | 不採用 | 50% pruning+FT recall .0667 / precision .5217 |
| 19 | `vis_mlp_pruned50_static_int8.onnx` | 183,146 | 視覚時系列 | 不採用 | pruning+static INT8 recall .1083 / precision .5342 |
| 20 | `vis_mlp_qat_ste.pt` | 636,853 | 視覚時系列 | 不採用 | FX-QAT recall .0306、STE fake-quant recall .1000 |
| 21 | `vis_mlp_static_int8.onnx` | 187,161 | 視覚時系列 | 不採用 | v1 蒸留 MLP static recall .0139 / precision .1667 |
| 22 | `vis_mlp_tflite_dynint8.tflite` | 162,920 | 視覚時系列 | 不採用 | TFLite 再実装 MLP recall .0056 / precision .0690 |
| 23 | `vis_mlp_tflite_fp32.tflite` | 635,732 | 視覚時系列 | 不採用 | TFLite 再実装 MLP recall .0056 / precision .0800 |
| 24 | `vis_mlp_tflite_fullint8.tflite` | 164,760 | 視覚時系列 | 不採用 | full INT8 recall .0083 / precision .1034 |
| 25 | `vis_tcn_dyn_int8.onnx` | 81,033 | 視覚時系列 | 不採用 | v1 蒸留 TCN recall .1472 |
| 26 | `vis_tcn_fp16.onnx` | 136,152 | 視覚時系列 | 不採用 | v1 蒸留 TCN・CPU 未評価 |
| 27 | `vis_tcn_fp32.onnx` | 257,344 | 視覚時系列 | 不採用 | v1 recall .1028 / precision .5692。v2 でも recall .5972（CNN に遠く及ばず） |
| 28 | `vis_tcn_static_int8.onnx` | 88,474 | 視覚時系列 | 不採用 | v1 static recall .1750 |
| 29 | `vis_transformer_dyn_int8.onnx` | 109,939 | 視覚時系列 | 不採用 | v1 蒸留 Transformer recall .4028（v2 best でも .4056） |
| 30 | `vis_transformer_fp16.onnx` | 139,773 | 視覚時系列 | 不採用 | 同上・CPU 未評価 |
| 31 | `vis_transformer_fp32.onnx` | 229,643 | 視覚時系列 | 不採用 | v1 recall .3833 / precision .5750 |
| 32 | `vis_transformer_static_int8.onnx` | 141,728 | 視覚時系列 | 不採用 | v1 static recall .7889 / precision .4965（precision 低下） |
| 33 | `visual_fixture.json` | 1,082,542 | fixture | 検証用 | 視覚入力・期待値。配布物ではない |

### 1.2 選抜後の最小構成（バイト見積り）

| 構成要素 | バイト数 | 同梱 | 備考 |
|---|---:|---|---|
| `vis_cnn_fp32.onnx` | 326,855 | 将来オプトイン時のみ（本仕様では非同梱） | 新規モデル成果物として唯一の必須候補。実行基盤（ONNX Runtime か TFLite 変換）は未決 |
| `s8_vis_hgb.json` | 1,693,766 | 将来オプトイン時のみ | 映画シーン遷移専用。200 特徴抽出器が未移植のため、現時点では非同梱 |
| `audio_student_*` | 0（全廃） | なし | ライセンス・品質とも不採用 |
| 時系列モデル `vis_*`（CNN 以外） | 0（全廃） | なし | 品質不足 |
| `SenseVoiceSmall int8` | 既存ダウンロード経路 | 既存どおり | `PlaybackWords`。新たな重み追加なし |
| fixtures 3 件（3,423,822 B） | 0 | なし | テスト実行時のみ参照。APK 非同梱 |
| **新規候補合計** | **326,855 B**（CNN fp32 のみ）／HGB8 追加時 **2,020,621 B** | — | ランタイム依存（ONNX Runtime 等）の APK 増加は未計測 |

---

## 2. 参照 Stage 8 の実測サマリ（区分付き）

### 2.1 視覚注意・重要イベント（Phase 2）

評価データ: OLD 映画（bbb/tos）合成オーバーレイ学習、OLD ed 校正、NEW5 映画 765 クリップ＋映画 5,888 フレームでテスト、追加 3 作品（Sita/Night/HGF）357 クリップ。**制御イベントは実映画フレーム上の合成オーバーレイ/モーション**であり、人手の意味ラベルではない。

| モデル | 拡張 macro Recall | Event Precision | Recall@3 | 良性誤発火 | NEW 映画 proxy F1 | NEW 映画 FA (ep/min) | 追加3作品 Recall/Precision |
|---|---:|---:|---:|---:|---:|---:|---:|
| S7-HGB7（再評価） | .3528 | .4568 | .7028 | .3728 | .8128 | 1.773 | .4107 / .3651 |
| **S8-HGB8**（200特徴, 1.69MB JSON） | .3750 | .7988 | .7917 | .0839 | **.7108** | **0.408** | .5536 / .4895 |
| **S8-CNN**（79,537 params） | **.9889** | **.9036** | .7778 | .0938 | .3825 | 0.937 | **.8988 / .7123** |
| S8-MLP（v1） | .0056 | .0800 | .3583 | .0568 | .4806 | 0.876 | .2143 / .3529 |
| S8-TCN（v1） | .1028 | .5692 | .6500 | .0691 | .5026 | 0.999 | .5238 / .4757 |
| S8-GRU（v1） | .2250 | .4821 | .3333 | .2148 | .5894 | 1.100 | .5357 / .4327 |
| S8-Transformer（v1） | .3833 | .5750 | .8333 | .2519 | .5506 | 0.632 | .5952 / .4386 |

- v2 蒸留（特徴標準化＋ハードラベル＋OLD train/val 分割）: TCN **.5972** / precision .7991 / Recall@3 .8278 / strict onset .5194、Transformer .4056/.8323/.8361、GRU .3389、MLP .2028。**CNN に遠く及ばず**、学習クリップ 160 本の規模では時系列蒸留が不利。
- strict Recall@3（onset〜onset+2 の top-3）は CNN .7778 で目標 .90 未達。CNN の拡張 precision は良性の大半が `cut`（.556）で、cut を除く良性 macro は約 .036。
- 追加3作品はオーバーレイ検出の転移を示すだけで、**実作品の自然な重要イベント性能ではない**。良性誤発火率は CNN .323 / HGB8 .513 と高い。

### 2.2 音響イベント（Phase 5）

- 教師（ESC-50 再現）: AST+CLAP ensemble 混合 Macro-F1 .6890（Stage7 と一致）。FSD50K 5,576 実録音（CC0/CC-BY のみ）で ensemble val 閾値 macro-F1 .4704 / mAP .5655。
- 生徒 Conformer-lite MTL（597,706 params）: ESC clean top1 .6275 / macro-F1 .6106、混合 macro-F1 .4405（global）/ .4606（per-class）、event P .3962 / R .5000 / onset .471 s、FSD eval macro-F1 .2212 / mAP .2356、未知音 AUROC .6247。**全目標未達**。
- 弱い音響的手がかり: Laughter F1 .245、Speech .306、Breathing .383 等。Sigh / Gasp / Crying / Whispering / Shout / Child_speech は recall 0。**内心・感情の断定には使えない**。
- ライセンス: ESC-50 CC BY-NC 4.0 由来のため非商用研究限定。Android 配布不可。

### 2.3 ASR（Phase 5）

FLEURS test 新規 64 本/言語（Stage7 非重複、**読み上げ音声**）、CER（ja/zh）・WER（en）:

| モデル | ja clean | ja SNR0 | ja realnoise0 | en clean | en SNR0 | en realnoise0 | zh clean | zh SNR0 | zh realnoise0 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Whisper-small (HF fp16 T4) | .1354 | .1839 | .2412 | **.0658** | .1304 | .2361 | .2491 | .3278 | .3427 |
| **SenseVoiceSmall (funasr T4)** | **.0869** | **.1066** | **.1474** | .0956 | **.1291** | **.2032** | **.0819** | **.1069** | **.1637** |

- 目標 SNR0 ≤ .18 は SenseVoice が 3 言語で達成（Whisper は en のみ）。T4 レイテンシは SenseVoice 0.100–0.114 s/clip、Whisper 0.546–0.901 s/clip。
- TOS 英語映画 35 区間（公式 SRT 参照・参考値）: Whisper WER .1503、SenseVoice .1715（SRT にない台詞・BGM を含むため厳密値ではない）。
- **自然会話・話者交代・ja/zh 映画音声は未実施**。環境音保持は「ASR 経路に強調・分離を適用しない」構造分離で担保（仮に spectral-sub を適用すると音響生徒 Top1 一致率 .825、17.5% 変化）。ASR 経路と環境音経路は分離する。

### 2.4 信頼度付き融合（構築シミュレーション）

Stage 8 実モデル出力（S8-HGB8 視覚確率＋領域変化証拠の擬似字幕＋音響生徒 ESC 確率）による test 765 クリップの構築シミュレーション。**人手マルチモーダル GT ではない**。

| 手法 | clean F1 | missing_audio | noisy_audio | contradictory_audio | noisy_subtitle | missing_audio+noisy_sub |
|---|---:|---:|---:|---:|---:|---:|
| visual_only | .3491 | .3491 | .3491 | .3491 | .3491 | .3491 |
| subtitle_only | .6400 | .6400 | .6400 | .6400 | .6400 | .6400 |
| audio_only | .6356 | .0000 | .3721 | .6056 | .6533 | .0000 |
| visual+subtitle | .3590 | .3590 | .3590 | .3590 | .3590 | .3590 |
| visual+subtitle+audio_naive | .3734 | **.1849** | **.1642** | .3362 | .3478 | .1849 |
| confidence_gated_fusion（学習型） | .2530 | .2488 | .2446 | .2619 | .2613 | .2488 |
| cross_attention_fusion | **.4008** | **.0935** | .1773 | .3632 | .3848 | .0935 |
| confidence_threshold_audio（写像ゲート τ=.2） | .3170 | **.3590** | .2062 | .2960 | .3004 | **.3590** |
| gated+temporal_smoothing | .2530 | .2488 | .2446 | .2619 | .2613 | .2488 |

- 教訓: **単純連結・小型注意融合はモダリティ欠落/ノイズで崩壊**し、学習型ゲートもこの規模・設計では改善しなかった。**可用性・信頼度で音響を無効化できるスコアレベル設計**が欠落耐性に有効（ただし clean 性能は低下）。VMME 45 問の VLM 融合でも実 ASR は理想字幕の代替にならず（.6222→.5778）、音響タグの寄与は非有意（最高 .6444、n=45）。**融合の重みは小さく保ち、未検証の学習融合は導入しない**。

### 2.5 ゲーム UI（代理評価）

11 タイトル・13 動画・1,050 フレーム、ラベルは Tesseract OCR 数値トークン変化 proxy（人手 GT ではない）。

| 指標 | S8-HGB8 零ショット（映画学習・閾値 .38） | フレーム差分 |
|---|---:|---:|
| AUROC | .5838 | **.7075** |
| Average Precision | .7167 | **.7958** |
| 閾値 .38 F1（P/R） | .1383（P .800 / R .0757） | — |
| 診断 best-F1（proxy 上で調整） | .6435 | **.7787** |

**映画＋合成オーバーレイ学習の HGB8 はゲーム HUD に零ショット転移しない**。ゲーム画面では HGB8 を絶対に使わない。

### 2.6 Android 変換（Phase 8、Colab VM CPU のみ）

| モデル | 変換物 | bytes | タスク精度（`MODEL_COMPARISON` / handoff） | VM CPU レイテンシ | 判定 |
|---|---|---:|---|---:|---|
| S8-CNN | fp32 ONNX | 326,855 | recall 1.0 / prec .90（36 NEW クリップ） | 0.766 ms | **採用候補** |
| S8-CNN | dyn INT8 | 101,317 | .9375 / .8947 | 3.493 ms | 不採用 |
| S8-CNN | static INT8 | 114,970 | .8958 / .8421 | 0.482 ms | 保留 |
| S8-CNN | fp16 | 172,933 | 未評価 | CPU 不可 | 保留 |
| 音響生徒 | fp32 ONNX | 2,425,977 | ESC macro-F1 .4169 / FSD .1796 / event F1 .2873 | 9.077 ms/5s | 不採用（ライセンス・精度） |
| 音響生徒 | dyn INT8 | 736,828 | .4176 / .1789 / .2878 | 54.044 ms | 不採用 |
| 音響生徒 | static INT8 | 815,969 | .3998 / .1628 / .2655 | 9.382 ms | 不採用 |
| 音響生徒 | fp16 | 1,249,777 | 未評価 | CPU 不可 | 不採用 |
| 時系列ほか | fp32/dyn/static/fp16 ONNX, TFLite 3 種, QAT, pruning | 表 1.1 のとおり | すべて低精度（CNN 未満） | — | 不採用 |

- バンドル: `ultra_light_5mb` 1,459,823 B（5 ファイル）、`standard_15mb` 7,626,028 B（13）、`high_accuracy_30mb` 21,918,674 B（30）。**すべてサイズ目標内だが不採用物・制限物を含むためそのままは採用しない**。
- バンドル/変換物のライセンス: 視覚 CNN/HGB/時系列は Blender CC-BY＋合成イベント（研究の自作物）。音響生徒は ESC-50 CC BY-NC 4.0。Stage7 ReID は MOT17 研究限定、YOLO は AGPL-3.0。
- **Android 実機レイテンシ・RAM・発熱・電池・NNAPI/XNNPACK・APK 統合は未実施**。VM CPU の値を実機性能として扱わない。

### 2.7 長編・統合評価の要約（Android 非搭載）

- Qwen3-VL-4B の QA-520: frames32 .5692、字幕追加 .5635、question_only .3776（98 問、汚染シグナル p=.0059）、ナラティブは question_only .875 が映像条件を上回る。教師イベント 171 件はスキーマ 171/171 準拠だが字幕 grounding proxy .275、因果/伏線/予測 0 件。**Android 統合対象外・内容未検証**。
- 統合評価（offline 15/30/60 分・2fps、realtime 3 本）: 視覚注入 recall .27–.44 / precision .08–.12、音響 recall 0–.25 に誤発火 6–20/min、イベント総数 24–31/min と過多、realtime 15 分は dropped 34。**実ライブ・Android 実機・意味理解・欠落耐性は未実施**。HGB8 の閾値 .38 と 640×360 注入→160×90 縮小の分布ギャップ、5 秒窓・閾値 .475 の高誤発火が原因として記録されている。

---

## 3. 選抜理由（採用候補の詳細）

### 3.1 S8-CNN fp32 ONNX（視覚イベントスコアの主ソース）

- **採用するもの**: `vis_cnn_fp32.onnx`（79,537 params、326,855 B、SHA-256 `0a31cd579149facbb51245b4b319dfdf1381906c9876f399e2399e0a3d1901cc`）。
- **理由**:
  1. 制御ベンチで recall .9889 / precision .9036 を達成し、v1/v2 蒸留時系列モデルを大幅に上回る。入力が 4ch 差分マップ（54×96）で、200 特徴の抽出（MobileNet/flow 等）が不要。
  2. 79.6k params・326 KB と小さく、既存 TFLite 依存へ変換できれば追加ネイティブ依存を避けられる可能性がある。ONNX のままでも VM CPU 0.766 ms/frame と軽い。
  3. fp32 が精度・速度・実装単純さで最良。static INT8 は精度低下（recall −10.4pt）、dynamic INT8 は遅く精度も低下、fp16 は CPU 未評価。
- **採用しないもの**: 他の CNN 量子化物、MLP/TCN/GRU/Transformer 全変種。
- **用途限定**:
  - 使う: `visual_event_score`（合成オーバーレイ/UI 変化の確率）。イベント通知の `importance_event` 候補。
  - 使わない: 映画 scene cut 検出（proxy F1 .3825 で HGB8 に劣る）、ゲーム HUD 意味理解、OCR テキスト読取（ML Kit が正本）。
- **実装上の注意**:
  - 学習/評価前処理と同じ 4ch 生成（現グレー、前グレー、`sqrt(max_channel |cur-prev|/255)`、Canny(80,160) 差分、96×54、uint8→/255）を Android で厳密に再現する。解像度・リサイズ・Canny の差は精度を落とす（統合評価の HGB8 分布ギャップの教訓）。
  - ONNX 出力はロジットなので**必ず sigmoid** を適用する（ロジットをそのまま閾値・特徴量に使わない）。
  - 閾値 .81 は OLD ed 校正値。Android 実画面で再校正するまでは変更しない。
  - **実行基盤は未決**: アプリは現在 ONNX Runtime を同梱していない（TFLite 2.16.1 は同梱済み）。ONNX Runtime Mobile 追加（MIT、APK 増・ABI 別ネイティブ）か、TFLite への CNN 変換（CPU 変換・GPU 学習不要、要 parity 検証）かを比較して決める。本仕様ではどちらも未実施。

### 3.2 S8-HGB8 JSON（映画シーン遷移専用・条件付き採用候補）

- **採用するもの**: `s8_vis_hgb.json`（HistGradientBoosting ツリー JSON、1,693,766 B、SHA-256 `10c190a12b4fc554eb4741bfed43f63aa7982552e242d30874085bd9e2909bab`、閾値 .38）。**33 ファイル外**。
- **理由**:
  1. NEW5 映画 scene-cut proxy で F1 **.7108** / FA **0.408 ep/min**、選択率 3.2%。S8-CNN（F1 .3825 / FA .937）や既存 HGB7（F1 .8128 だが FA 1.773）より映画シーン遷移のバランスが良い。
  2. ツリー JSON は既存 `HgbScreenChangeModel`（HGB7）と同じく純 Java で評価可能（追加推論エンジン不要）。JSON 1.69 MB も小さい。
- **条件・限界（採用の前提）**:
  1. **映画/動画再生時のみ**（activity `"動画"`）に限定。ゲーム/一般アプリ画面には使わない（零ショット不転移: AUROC .5838 < frame diff .7075）。
  2. HGB8 は 200 特徴（50 信号×4 文脈）を要求し、MobileNetV3-small 埋め込み距離、flow、SSIM、dHash、領域別差分、エッジ変化等を含む。**Android 用の 200 特徴抽出器は未移植**。既存 `Hgb7Shadow` も MobileNet 埋め込みを「端末にモデルがなければ 0」としており、HGB8 の完全一致には MobileNetV3-small（torchvision BSD-3、ImageNet 重み条件を再確認）の同梱/実行と抽出器移植が必要。
  3. 実装・検証が終わるまで `scene_transition` は既存 `ScreenChangeAnalyzer` の SCENE_CUT（legacy fallback）を使い、HGB8 は **opt-in の研究試作（既定 OFF・非同梱）** に留める。
  4. HGB8 は拡張重要イベント recall が .3750 と低く、イベント検出全般には使わない。`scene_transition` 専用。
  5. 実機での 200 特徴抽出コスト（特に MobileNet 埋め込み）・発熱は未計測。RuntimeBudget の `LIGHT` 以下では実行しない。

### 3.3 SenseVoiceSmall（既存 ASR 経路の継続利用、新規追加なし）

- **採用するもの**: 既存の `sensevoice_asr_int8`（`PlaybackWords`、sherpa-onnx 1.12.14、`SoundModel` が初回ダウンロード）。Stage 8 の `S8-sensevoice_small_funasr` 評価は**既存経路の妥当性確認**であり、新しい重み・二重 ASR は追加しない。
- **理由**:
  1. FLEURS 新規 64 本/言語（読み上げ音声）の SNR0 で ja CER .1066 / en WER .1291 / zh CER .1069 と目標 ≤ .18 を 3 言語達成。ja/zh は Whisper-small より大幅に良く、速度も T4 で約5–8倍速い。
  2. 既存アプリで Phase 8/9 から区間 `[start,end]`・テキストを `CommonEvent`（`asr_segment` / `source=asr`）へ流す検証済み経路がある。端末実機の実再生音 ASR は未検証だが、エミュレーターの実デコードテスト（`AsrRealDecodeDeviceTest`、Phase 9 報告 mean 228.75 ms / max 336 ms）がある。
  3. **環境音分離**: ASR 経路には音声強調・音源分離（spectral-sub / Demucs 等）を適用しない。`PlaybackService` の再生音を VAD/YAMNet と `PlaybackWords` に分岐し、環境音認識経路は元音声のまま使う。spectral-sub を仮適用すると音響生徒 Top1 が 17.5% 変化したため、分離を導入しない。
- **条件・注意**:
  - 自然会話・話者交代・ja/zh 映画音声は未評価であり、精度保証しない。
  - モデル重みの配布条件は ModelScope/HF モデルカードで商用配布時に再確認（未確認事項）。`sherpa-onnx` は Apache-2.0。
  - `PlaybackWords` の `out.getEvent()` の感情タグは OOD Macro-F1 .078 のため**使用しない**（既存コードでも不使用）。感情・内心の断定に使わない。
  - Android の `SpeechRecognizer`（MainActivity の音声入力）はユーザー発話用の別経路であり、再生音 ASR と混同しない（`user_speaking` と `media_dialogue` を分離）。

### 3.4 Gated Fusion（可用性・信頼度ゲート付きフォールバック）

- **採用するもの**: 学習モデルではなく、**`audio_available` を明示フラグとして音響特徴をゲートし、欠落・低信頼時は音響を 0 として視覚・認知・文脈のみで判断する写像方策**。
- **理由（構築シミュレーション、人手 GT なし）**: naive 連結・cross-attention は missing_audio で F1 が半減以下に崩壊した。音響確率 ≥ τ のときだけ音響をブレンドする score-level 閾値ゲート（τ=.2）は missing_audio で visual+subtitle と同等（.3590）を維持した。ただし clean 性能は cross-attn より低く、学習型 confidence-gated MLP は clean でも劣った。したがって**学習型融合は採用しない**。
- **Android での適用**: `audio_available=0` のとき `audio_cue_conf=0`、`media_dialogue=0` とし、`SpontaneousSpeechGate` 側で音響が Salience を押し上げない。低信頼（`audio_cue_conf < 0.20`）も 0 に落とす。視覚・音響矛盾時（既存 `PerceptionPacket.abstainDueToConflict`）は音響を無効化し、呼び出し側で API 相談を抑止する。
- **限界**: clean 時の音響併用利得は未検証（シミュレーションは代理字幕が強すぎる設定）。重み・τ は実機データで校正するまで固定・初期値扱い。

---

## 4. 既存 Google 系認識・既存検証済み経路との比較と重複排除

### 4.1 既存経路（変更しない正本）

| 既存コンポーネント | 実体・ライセンス | 役割（正本） | 既存状態 |
|---|---|---|---|
| `mlkit_ocr` | Google ML Kit Text Recognition ja/zh 16.0.1（Gradle、Google 利用条件） | 画面 OCR テキスト・字幕抽出 | 既定 ON（`EXISTING_VERIFIED_PATH`） |
| `screen_change_analyzer` | 純 Java `ScreenChangeAnalyzer` | 画面変化種別（STATIC/SUBTITLE/HUD/SCROLL/CAMERA_PAN/SCENE_CUT/MOTION）の権威 | 既定 ON |
| `silero_vad_v5` | Silero VAD v5 ONNX（MIT、sherpa-onnx 経由、初回DL） | 再生音の音声区間検出・ASR 前段 | 既定 ON |
| `sensevoice_asr_int8` | SenseVoiceSmall int8（sherpa-onnx 1.12.14 Apache-2.0、初回DL、要ライセンス再確認） | 再生音 ASR（`PlaybackWords`）→ `asr_segment` / dialogue | 既定 ON |
| `yamnet_tflite` | Google YAMNet TFLite（521 AudioSet クラス、初回DL） | 再生音の音響イベント（`AcousticEvents` → `ContextEngine.acoustic`） | 既定 ON |
| Android `SpeechRecognizer` | Android システム音声認識（`MainActivity`、オンデバイス優先・未対応時は同意の上クラウドあり） | ユーザー音声入力（chat/voiceText） | 既存・別経路 |
| `hgb7_screen_change` | HGB7 JSON 1,246,802 B（`HgbScreenChangeModel` / `Hgb7Shadow`） | 比較記録のみ（既定 OFF `hgb7Shadow`） | shadow・既定 OFF |
| `uncertainty_policy_v3` | `UncertaintyPolicy` | 不確実性・棄権 | 既定 ON |
| 共通イベント/時間軸 | `CommonEvent` / `EventTimeline` / `PerceptionPacket` | イベントエンベロープ・矛盾棄権（`PerceptionIntegration`） | 既定 ON |

### 4.2 重複排除マトリクス

| 採用候補 | 重複・競合する既存機能 | 重複排除の決定 | 実装ルール |
|---|---|---|---|
| **S8-CNN**（視覚イベント） | ML Kit OCR、`ScreenChangeAnalyzer`、`Hgb7Shadow` | **テキストは読まない・画面変化の権威を置換しない**。視覚イベント確率の追加ソースに限定 | 既存の OCR → `visual_object` と内部 `SceneEvent.Kind.TEXT_CHANGE`、`ScreenChangeAnalyzer` の変化イベントはそのまま。S8-CNN は同一フレームから `visual_event_score` を算出するだけ（イベント化する場合は `source=vision_model`, `model_version` 付きで 1 件に抑え、`BodyEvidenceGate` の 30 秒重複と `ScreenChangeAnalyzer` の同一フレーム判定で二重反応を防ぐ）。S8-CNN 用に OCR や追加キャプチャを走らせない |
| **HGB8**（映画シーン遷移） | `ScreenChangeAnalyzer`（SCENE_CUT）、HGB7 shadow、S8-CNN | **動画再生時のみの `scene_transition` ソース**。画面変化の権威は置換しない。ゲーム/一般 UI には使わない | HGB8 opt-in 時も `scene_cut` イベントの発行元は 1 つに統一（HGB8 優先または legacy のみ。二重 `trackEvent("scene_cut", ...)` 禁止）。HGB7 shadow はそのまま比較専用。HGB8 無効時は既存 `ScreenChangeAnalyzer` SCENE_CUT を fallback |
| **SenseVoiceSmall** | 既存 `sensevoice_asr_int8`、Android `SpeechRecognizer`、ML Kit OCR 字幕 | **既存再生音 ASR を再利用し、新しい ASR を追加しない**。ユーザー発話用 `SpeechRecognizer` と再生音 ASR を混同しない | `PlaybackWords` 経路のみ。Whisper-small は採用しない。ASR 結果は `media_dialogue` と既存 `asr_segment` にのみ使用し、OCR テキストの代用にしない。字幕 OCR と ASR の発話が重なる場合は `PerceptionRules.conflict` / 既存重複処理に従う |
| **Gated Fusion** | `PerceptionPacket.build` の既存簡易融合、`ContextEngine.audioVisual`、`PerceptionIntegration` の矛盾棄権 | **学習型融合を追加しない**。可用性フラグによる写像ゲートのみ追加。既存の矛盾棄権を維持 | `audio_available` は明示フラグとして 1 箇所で算出。`audio_available=0` なら音響由来 3 特徴を 0。既存 `PerceptionPacket` の confidence/importance/novelty は変更しない。`SpontaneousSpeechGate` 用の特徴量にのみ適用 |
| **YAMNet（既存）** | Stage 8 Conformer-lite 音響生徒、音響教師 | **Conformer-lite を採用しない**。既存 YAMNet を `audio_cue_conf` の音響証拠源にする | `AcousticEvents.Hit` の `strong()` かつ `SALIENT_AUDIO` 6 分類のみを対象。会話は `media_dialogue` に分離。YAMNet のない環境では音響特徴 0 |
| Tesseract OCR（Stage 8 評価） | ML Kit OCR | **Tesseract を追加しない** | 長編/ゲームの研究評価専用。Android には持ち込まない |
| Qwen3-VL 教師イベント | 既存 `EventTimeline` / `NarrativeEventProfile` | **Android 非搭載・教師出力を正解にしない** | イベント契約（Common Event v1）のみ利用。教師イベントの内容 grounding .275 のため学習・判断に使わない |

### 4.3 出力・イベントの重複防止

- CommonEvent の `event_type` / `source` / `model_version` は既存語彙を守る（`source` は `vad/asr/audio_model/vision_model/ocr/tracker/heuristic/memory/game_internal/teacher_model/user/cloud_perception`）。新規 `source` は作らない。
- 1 つのフレーム変化に対して `scene_cut` と `visual_object` を重複発行しない。S8-CNN のイベントを使う場合も `trackEvent` は 1 フレーム 1 回、`BodyEvidenceGate` の 30 秒重複ゲートと `PerceptionIntegration.abstains()` を通す。
- `model_version` 例（実装時に命名を統一）: `s8-cnn-fp32-v1`、`s8-hgb8-movie-v1`、`yamnet-v1`、`sensevoice-v1`、`legacy-screen-change-v1`。診断・shadow では数値のみ記録し、OCR/ASR の生テキストを含めない。

---

## 5. RuntimeBudget 内配置

### 5.1 既存 `RuntimeBudget` の出力（変更しない）

`RuntimeBudget.step(nowMs, Inputs)` は `FULL / LIGHT / MODERATE / SEVERE` を返し、昇格は即時、降格は 60 秒（`RECOVERY_HOLD_MS`）待つ。画面消灯は即時 SEVERE。`Outputs` は `observationPaused`, `ocrStaticReuse`, `yamnetIntervalMs`, `asrMode`, `vadEnabled`, `audioCaptureEnabled`, `conserveBattery`, `reason`。描画上限は `renderCaps`（通常時 FULL 38/84/160 ms、LIGHT 66/132/250、MODERATE 100/200/333、SEVERE 132/333/500。`conserveBattery` 時は 400/400/400）。

| Tier | observationPaused | ocrStaticReuse | yamnetIntervalMs | asrMode | vadEnabled | audioCaptureEnabled |
|---|---|---:|---:|---|---|---|
| FULL | false | true | 1000（`speaking` 時 1500。`MuseOverlay` のキャッシュ条件でゲーム時 1500 扱いあり） | all | true | true |
| LIGHT（省電力/低電池≤20%/軽度発熱） | false | true | 2000 | all | true | true |
| MODERATE（中度発熱/重度発熱+省電力/バックプレッシャー） | false | true | 2500 | priority | true | true |
| SEVERE（重度発熱/CRITICAL、画面 ON） | **true** | false | **0** | **off** | true | true |
| 画面消灯（`!interactive`） | **true** | false | **0** | **off** | false | **false** |

（表記は `RuntimeBudget.java` の実装に基づく。`SEVERE` 画面 ON では `observationPaused=true` を返す。本仕様ではこれを観測停止として扱い、Stage 8 特徴を 0 にする。）

### 5.2 Stage 8 機能の配置（提案）

**原則**: 既存フィールドの意味を変えない。Stage 8 機能は既存 `Outputs` から導出する別ポリシー（例: `Stage8RuntimePolicy`）で制御し、`RuntimeBudget.Outputs` の互換性を壊さない。全機能はオプトイン・既定 OFF とし、下表の「無効化」時はモデル推論を行わず、安全な 0/legacy フォールバックを返す。

| Runtime 状態 | S8-CNN（視覚） | HGB8（映画シーン遷移） | SenseVoice ASR（既存） | YAMNet / 音響証拠 | `SpontaneousSpeechGate` 評価 | `visual_event_score` ほか Stage 8 特徴 |
|---|---|---|---|---|---|---|
| **FULL**（画面 ON・観測中、opt-in 有効） | 撮影済みフレームごとに推論（追加キャプチャなし・最大 1 推論 in-flight） | **「動画」再生中のみ** opt-in で実行（重い抽出は間引き、既定は未実装） | 既存どおり `all` | 既存 `yamnetIntervalMs`（1000/1500）に従う | SHADOW 診断は評価可（既定 LEGACY） | CNN/HGB8/音響の新鮮値。欠落時は 0/legacy fallback |
| **LIGHT**（省電力・低電池・軽度発熱） | 許可（撮影済みフレームのみ。実機で計測し負荷超過なら OFF へ調整） | **OFF**（legacy `ScreenChangeAnalyzer` fallback のみ） | 既存どおり `all` | 既存 `yamnetIntervalMs=2000` | SHADOW は評価可（既定 LEGACY） | CNN または fallback、HGB8 fallback、音響は 2000 ms 間隔 |
| **MODERATE**（中度発熱・バックプレッシャー） | **OFF**（legacy 特徴のみ） | **OFF** | 既存どおり `priority` のみ | 既存 `yamnetIntervalMs=2500` の範囲で音響証拠は利用可 | SHADOW は評価可（負荷なら停止） | `visual_event_score=0`、`scene_transition`=legacy fallback、`audio_cue_conf` は新鮮 YAMNet のみ、`audio_available` は新鮮証拠がある場合のみ 1 |
| **SEVERE / 画面消灯** | **OFF・推論なし** | **OFF・推論なし** | 既存どおり `off` | 既存どおり `yamnetIntervalMs=0`、画面消灯時は audioCapture も false | **評価しない**（呼ばれた場合は全ゼロ特徴で fail-closed） | 全 Stage 8 特徴 **0**、`audio_available=0` |
| **バックプレッシャー**（観測ジョブ/自律エンジン busy、`turboSignals` の backpressure） | 新規推論をスキップ（既存フレーム処理を優先） | スキップ | 既存 `AudioBacklog` の priority に従う | 既存に従う | 既存特徴キャッシュが新鮮な範囲でのみ評価 | 古い値は TTL で 0 に失効 |
| **停止・権限/同意撤回・アプリ切替・保護画面** | 推論停止・状態リセット | 推論停止・状態リセット | 既存停止 | 既存停止 | 評価しない／LEGACY は既存動作 | 全 0 にリセット、古い結果を再利用しない |

### 5.3 導出ポリシー（擬似コード、実装時の契約）

```java
boolean visionEnabled = optInStage8Cnn && (tier == FULL || tier == LIGHT)
        && !observationPaused && !backpressure;
boolean hgb8Enabled = optInStage8Hgb8 && tier == FULL
        && "動画".equals(activity) && !backpressure && !observationPaused;
boolean audioEvidenceAllowed = !observationPaused && outputs.audioCaptureEnabled()
        && (outputs.yamnetIntervalMs() > 0 || !"off".equals(outputs.asrMode()));
// SEVERE/画面消灯: stage8 特徴はすべて 0、gate 評価なし。
```

- **SEVERE かつ画面 ON** では `audioCaptureEnabled` が true のままだが `observationPaused=true`・`yamnetIntervalMs=0`・`asrMode="off"` なので、上記 `audioEvidenceAllowed=false` により音響特徴は 0、`audio_available=0` となる。
- `RuntimeBudget` に新規フィールドを追加する場合も、既存 4 ティアの既存出力（`observationsPaused`, `yamnetIntervalMs`, `asrMode` 等）を変えないこと。追加が必要なら `RuntimeBudget` の JVM テストにティア別期待値を追加する。
- **電池・発熱の扱い**: VM CPU の 0.766 ms/frame を実機性能として扱わない。実機で S8-CNN の 30/60 分連続時の電池・発熱・フレーム落ちを測り、LIGHT の扱い（許可継続か OFF か）を決める。HGB8 は重いため FULL の動画再生 opt-in に限定し、`conserveBattery` 時は無効化する。

---

## 6. `SpontaneousSpeechGate` 入力マッピング契約（22 特徴量）

### 6.1 契約の対象と前提

- **ゲート本体**: `spontaneous-speech-gate/android/SpontaneousSpeechGate.java`（`dev.engawa.policy`、`Features` 22 次元、`SpontaneousSpeechGateWeights.IN_DIM=22`、627 float32 パラメータ、温度 T=0.5）。統合ベース `4e84057` では `engawa/app/src/main/java/dev/engawa/policy/SpontaneousSpeechGate.java` ほかとしてアプリ側に取り込み済み。参照研究の `features.py` が特徴定義の正本。
- **統合ベースの接続状態（4e84057）**: `SpontaneousSpeechGateBridge` が `CompanionPolicy.dispatchGate(...)` 直後に接続され、`Mode.LEGACY` が既定、`Mode.SHADOW` はデバッグビルドかつ `spontaneousSpeechGateShadow=true` のときのみ。`Mode.DISTILLED` は製品設定から到達不可。ブリッジの `features()` は既存 `ContextEngine.Situation` / `OccAppraisal.Reading` から 22 特徴を組み立てるが、**Stage 8 由来 5 特徴と `recency_norm` は暫定近似**であり、本仕様 §6.3〜§6.7 の契約で置き換える。
- **教師・検証区分**: ゲートの蒸留教師は `CompanionPolicy`・Phase 12/13・Stage 8 仕様から構成した**合成セッションのドメイン教師オラクル**（`teacher_dataset.py`）であり、実機・人手評価ログではない。Python/Java parity 32/32、24h 仮想ベンチ p50 1.40 µs / p95 4.70 µs / p99 11.70 µs、API 呼出 12,178→2,051（83.2% 削減）、安全違反 0 は**合成データ・JVM の結果**。実機性能・実利用の削減率は未検証。
- **導入モード**:
  - `LEGACY`（既定）: 既存 `CompanionPolicy.Gate` を一切変更しない。`SpontaneousSpeechGate.evaluate(LEGACY)` は `legacyDecision` をそのまま返す。
  - `SHADOW`（デバッグビルド限定・`spontaneousSpeechGateShadow` 明示時のみ）: legacy gate をそのまま返し、数値カウンタ（`shadowCalls` / `shadowAgree` / `shadowAvoidedApi`）のみ加算。身体反応・API 呼出に使わない。
  - `DISTILLED`: **製品設定から選択不可**。テスト・将来の実機検証後のみ。本仕様では既定 OFF のまま。
- **本契約の範囲**: `visual_event_score`, `scene_transition`, `audio_cue_conf`, `audio_available`, `media_dialogue` の 5 特徴を、採用モデル/既存検証済み経路の出力から決定的に算出する。残り 17 特徴は既存の `ContextEngine.Situation`・`OccAppraisal.Reading`・身体/予算状態から供給する（所有境界を明確化）。

### 6.2 出力データ契約（提案インターフェース）

実装クラス名は他ブランチとの整合で調整可能だが、意味・範囲・欠落規則は固定する。

```java
/** 1 観測時点の Stage 8 知覚特徴スナップショット（数値のみ・テキストなし・不変）。 */
record Stage8GateSignals(
    float visualEventScore,   // 0..1
    float sceneTransition,    // 0..1
    float audioCueConf,       // 0..1
    float audioAvailable,     // 0 or 1
    float mediaDialogue,      // 0..1
    String visualSource,      // "s8_cnn_fp32" | "none"
    String sceneSource,       // "s8_hgb8" | "legacy_screen_change" | "none"
    String audioSource,       // "yamnet_v1" | "none"
    long capturedAtMs,        // フレーム取得時刻（uptimeMillis）
    long sampledAtMs,         // 特徴確定時刻（uptimeMillis）
    boolean degraded          // いずれかが欠落・フォールバック・TTL 切れ
) {}
```

不変条件:
1. すべてのスコアは有限かつ `[0,1]`。NaN/Inf/null → `0`（fail-closed）。
2. `audioAvailable < 0.5` のとき、**必ず** `audioCueConf = 0` かつ `mediaDialogue = 0`。
3. 欠落・無効・TTL 切れのスコアを過去値で延命しない（TTL 内のみ保持）。
4. 生の画面テキスト・ASR テキスト・画像・音声をこのレコードやログに含めない（数値と列挙のみ）。
5. Stage 8 特徴は `SHADOW` / `DISTILLED` でのみ算出・渡す（`LEGACY` では既存動作のみ）。エラー時は例外を投げず `0` と `degraded=true` を返す。

### 6.3 Stage 8 由来 5 特徴の算出契約

#### (0) `visual_event_score` — 0..1

| 項目 | 契約 |
|---|---|
| 正本ソース | **S8-CNN fp32 ONNX**（`vis_cnn_fp32.onnx`）。モデル有効条件: `optInStage8Cnn` かつ `RuntimeBudget` が FULL/LIGHT かつ観測中・画面 ON・バックプレッシャーなし・保護画面/機密画面でない |
| 入力 | `ScreenAccess` が既に取得した 160×90 フレーム（追加キャプチャ禁止）。前フレームとの 2 フレームから 4ch 特徴 `[4,54,96]` を生成（現グレー、前グレー、`sqrt(max_channel abs(cur-prev)/255)`、Canny(80,160) 差分。各 96×54・uint8・/255）。前処理は参照 `gpu/s8_visual.py` の `cnn_input_pair` と同一 |
| 推論 | 出力ロジット `z` に **sigmoid** を適用: `p = 1/(1+exp(-z))`。`p` を `[0,1]` に clamp。出力形状・入力名は実装時に ONNX/TFLite 成果物で確認（fixture は 4 フレームペアの入力と sigmoid 後期待値） |
| 時間集約 | 直近 **1500 ms** の評価済みフレームの `p` の最大値。`visual_event_score = clamp01(max_p_in_1500ms)`。窓内に有効評価がなければ `0` |
| TTL・無効化 | 最終評価から 1500 ms を超えたら `0`。モデル未ロード/無効/SEVERE/画面消灯/停止/アプリ切替/保護画面/推論エラー/タイムアウトは `0`。`degraded=true` |
| しきい値 | イベント判定（`importance_event` 等を出す場合）は **0.81**（OLD ed 校正）。特徴量自体はしきい値で 0/1 化せず sigmoid 確率の連続値を渡す。しきい値の再校正は実機データ取得後に別途行う |
| 既存プレースホルダとの関係 | 統合時に暫定特徴（`importance/100` 等）を使う場合も**混在させない**。Stage 8 プロバイダ有効時は本式で置換し、無効時は `0`（`visualSource="none"`, `degraded=true`）。LEGACY は既存動作のみ、SHADOW でも legacy gate の戻り値は不変 |
| 診断・イベント | `model_version="s8-cnn-fp32-v1"`。イベント化する場合も既存 OCR/画面変化の二重発行禁止（§4.2）。フレーム・画像は保存しない |

#### (1) `scene_transition` — 0..1

| 項目 | 契約 |
|---|---|
| 正本ソース | **S8-HGB8 JSON**（`s8_vis_hgb.json`、1,693,766 B、閾値 .38）。有効条件: `optInStage8Hgb8` かつ **`activity == "動画"`（映画/動画再生）** かつ `RuntimeBudget` FULL、画面 ON、バックプレッシャーなし、保護画面でない。**ゲーム/一般アプリ/自動判定なしでは実行・使用しない** |
| 入力・推論 | 200 特徴（50 信号×4 文脈）を参照 `gpu/s8_visual.py` と同一に抽出し、JSON ツリーを純 Java 評価（既存 `HgbScreenChangeModel` と同様に baseline + 葉値 → sigmoid）。200 特徴抽出器と MobileNetV3 埋め込みは**未移植**であり、移植・parity 検証完了まで本ソースは有効化しない |
| 時間集約 | 直近 **2500 ms** の評価済み HGB8 確率の最大値を `[0,1]` に clamp。有効評価がなければフォールバックへ |
| フォールバック | HGB8 が無効・未実装・エラー・TTL 切れの場合、既存 `ScreenChangeAnalyzer` の `Kind.SCENE_CUT` を利用: 現在フレームの変化が `SCENE_CUT` かつ鮮度 **1500 ms** 以内なら `clamp(screenChange.confidence())`（既存の 0..1 確信度）、それ以外は `0`。`sceneSource="legacy_screen_change"`。HGB8 の古い値へのフォールバックは禁止 |
| TTL・無効化 | HGB8 最終評価から 2500 ms 超で失効。SEVERE/画面消灯/停止/アプリ切替/保護画面は `0` |
| しきい値・イベント | HGB8 の cut 判定は **0.38**。`scene_cut` の CommonEvent を出す場合は HGB8/legacy のどちらか一方のみ（`model_version` を付与）。HGB8 は映画 proxy（ffmpeg scene>0.25）評価であり、人手の重要シーン GT ではない |
| ゲーム制約 | HGB8 零ショットはゲーム UI で AUROC .5838（frame diff .7075）のため使用禁止。ゲームでは legacy `ScreenChangeAnalyzer` fallback のみ |

#### (2) `audio_cue_conf` — 0..1

| 項目 | 契約 |
|---|---|
| 正本ソース | **既存 Google YAMNet（`yamnet_tflite`）** の `AcousticEvents.Hit`。Stage 8 音響生徒 Conformer-lite はライセンス・精度のため**使わない**（`audio_cue_conf` に Conformer の値を入れてはならない） |
| 対象カテゴリ | 既存 `AutonomyPerception.SALIENT_AUDIO` と同一の 6 分類: `歓声`, `拍手`, `警報音`, `爆発音`, `笑い声`, `泣き声`。`会話` は `media_dialogue` に分離し、ここでは 0。`音楽`・`足音`・`動物`・`環境音` 等は使わない |
| 対象ヒット | `AcousticEvents.Hit.strong()` を満たすヒットのみ（score ≥ .56、または duration > 975 ms かつ score ≥ .29）。直近 **2500 ms** のヒットの最大 `score` を `raw` とする。ヒットなしは `0` |
| 可用性ゲート | `audio_available < 0.5` → `0`。`raw < 0.20`（初期 τ、Stage 8 fusion sim の τ=.2 に由来）→ `0`。それ以外 `audio_cue_conf = clamp01(calibrateAudioCue(raw))`。校正関数は初期状態では恒等写像（`calibrateAudioCue(x)=x`）とし、実機の YAMNet 分布取得後にのみ置換する |
| TTL・無効化 | 最終 YAMNet 評価から `max(3000, 2 * yamnetIntervalMs + 975) ms` を超えたら失効し `0`。`yamnetIntervalMs <= 0`（SEVERE/画面消灯）または `audioCaptureEnabled=false` は `0`。YAMNet 未ロード/エラー/モデルクローズ時は `0` |
| 更新間隔 | 既存 `RuntimeBudget` の `yamnetIntervalMs`（FULL 1000/1500、LIGHT 2000、MODERATE 2500、SEVERE 0）に従う。独自の高頻度推論を追加しない |
| 意味論の注意 | この値は YAMNet AudioSet グループスコアの最大値（`strong` ヒット）であり、**ゲート教師の `audio_conf` 確率分布へ校正済みではない**。弱い音響的手がかりから内心・感情を断定しない。SHADOW で分布を収集するまで恒等写像・初期 τ のまま扱う |

#### (3) `audio_available` — 0 or 1

| 項目 | 契約 |
|---|---|
| 定義 | 音響モダリティがその観測時点で**利用可能かつ信頼できる**ことを示す明示フラグ（Gated Fusion 用）。`1` のときのみ `audio_cue_conf` / `media_dialogue` を非ゼロにできる |
| `1` の条件（すべて） | (a) 観測セッションが有効（観測 ON・画面 ON・停止/同意撤回/アプリ切替直後でない）; (b) `RuntimeBudget.Outputs.observationPaused == false`; (c) `audioCaptureEnabled == true`; (d) 再生音キャプチャが利用可能（`PlaybackService.active` の再生音ルートが生きている。マイク入力は使わない）; (e) `yamnetIntervalMs > 0` または `asrMode != "off"`; (f) 保護画面/プライバシー制限なし; (g) 直近 **5000 ms** 以内に YAMNet / ASR / VAD のいずれかの有効な結果がある |
| それ以外 | `0`。SEVERE、画面消灯、停止、`audioCaptureEnabled=false`、`yamnetIntervalMs<=0 && asrMode=="off"`、音声出力なし、キャプチャ失敗、YAMNet/ASR/VAD すべての結果が 5 秒以上古い、`PerceptionPacket.abstainDueToConflict` 時は **0** |
| 注意 | YAMNet が `yamnetIntervalMs=0` でも ASR/VAD が生きていれば `audio_available=1` になり得る（`media_dialogue` 用）。ただし `audio_cue_conf` は YAMNet 由来なので `0`。フラグは 1 箇所のプロバイダで算出し、他コンポーネントが勝手に再定義しない |
| 型 | boolean を `0f` / `1f` で渡す（教師データと同じ） |

#### (4) `media_dialogue` — 0..1

| 項目 | 契約 |
|---|---|
| 正本ソース | 既存の再生音 ASR（SenseVoiceSmall int8 / `PlaybackWords`）と既存 `ContextEngine` の会話状態（`awareness.mediaDialogue(now)`）。音響 `AcousticEvents` の `会話` ヒットも既存 `ContextEngine.acoustic` 経由で反映される。**新しいダイアライザー/音声区間検出器/ASR は追加しない** |
| 算出 | `audio_available < 0.5` → `0`。それ以外: (1) 直近 3500 ms（`ContextEngine.DIALOGUE_HOLD_MS`）以内に、空白でなく機密扱いでない SenseVoice ASR テキスト結果があり、その発話区間 `[startMs,endMs]` が現在から 3500 ms 以内なら **0.90**; (2) それ以外で `awareness.mediaDialogue(now) == true`（YAMNet `会話` ヒットまたは既存検出の会話保持）なら **0.85**; (3) それ以外 **0.0** |
| 時間・TTL | `ContextEngine.DIALOGUE_HOLD_MS = 3500 ms` に従う。保持切れ・アプリ切替・停止で `0`。ASR 結果の `[startMs,endMs]` は既存 `PlaybackWords.Result` の区間（デコード完了時刻ではなく発話区間）を使う |
| プライバシー | 既存 `Rules.confidential(result.text())` の機密判定に該当するテキストは保持・ログ・特徴に使わない。ただし「会話があった」という数値的事実のみを扱う（テキストなし） |
| ユーザー発話との分離 | `user_speaking` は `MicInput`/ユーザー入力由来のみ。再生音の人物会話を `user_speaking` に絶対に入れない。`media_dialogue` は再生音のみ |
| 意味論の注意 | 0.85/0.90 は初期の政策スコア（教師の active 時分布 0.55–0.98 の範囲内、閾値 0.55/0.65 を確実に超える）。連続確率への校正は実機データ取得後。会話検出は「メディア内の会話・発話がある」のであり、内容理解や感情断定ではない |

### 6.4 残り 17 特徴の供給契約

| # | 特徴 | 範囲 | 供給元（既存） | 算出・欠落規則 |
|---:|---|---|---|---|
| 5 | `occ_intensity` | 0..1 | `OccAppraisal.Reading.intensity`（Phase 13、opt-in） | `clamp01(intensity)`。companion OFF/Reading なしは 0 |
| 6 | `occ_arousal` | 0..1 | `OccAppraisal.Reading.arousal` | `clamp01(arousal)`。なしは 0 |
| 7 | `occ_valence_abs` | 0..1 | `OccAppraisal.Reading.valence` | `clamp01(abs(valence))`。なしは 0 |
| 8 | `expectation_gap` | 0..1 | `OccAppraisal.Reading.expectationGap` | `clamp01(abs(expectationGap))`。なしは 0 |
| 9 | `foreshadow_payoff` | 0/1 | `OccAppraisal.Reading.foreshadowPayoff` | true=1 / false=0。なしは 0 |
| 10 | `prediction_event` | 0/1 | `OccAppraisal.Reading.predictionHit` または `predictionMiss` | 的中または外れで 1、それ以外 0。なしは 0 |
| 11 | `truth_correction` | 0/1 | `OccAppraisal.Reading.correction` | true=1 / false=0。なしは 0 |
| 12 | `user_speaking` | 0/1 | `ContextEngine.Situation.userSpeaking()`（`USER_HOLD_MS=12000`、`MicInput`/ユーザー入力） | true=1 / false=0。**再生音 ASR から設定しない** |
| 13 | `tense_scene` | 0/1 | `ContextEngine.Situation.tense()`（`TENSE_HOLD_MS=4000`、既存の緊張・警報音等） | true=1 / false=0。閾値 .55/.70 は 1 で満たす |
| 14 | `activity_video` | 0/1 | `Situation.activity()` | `"動画".equals(activity)` → 1、それ以外 0 |
| 15 | `activity_game` | 0/1 | `Situation.activity()` | `"ゲーム".equals(activity)` → 1、それ以外 0 |
| 16 | `activity_reading` | 0/1 | `Situation.activity()` | `"読書".equals(activity)` または `"勉強".equals(activity)` → 1、それ以外 0（`"自動"` は 0） |
| 17 | `recency_norm` | 0..1 | `Situation.sinceUtterance()`（最後の発話からの経過 ms、未発話は -1） | `sinceUtterance < 0 ? 1.0f : clamp01(sinceUtterance / 90000f)`。**`sinceChange` や 600 秒で代用しない**（`features.py`: `min(1, seconds_since_last_utterance / 90s)`） |
| 18 | `utterance_load_10m` | 0..1 | `Situation.recentUtterances()`（10 分ウィンドウの発話数） | `clamp01(recentUtterances / 8f)`（teacher_dataset の cap=8） |
| 19 | `embodied_ready` | 0/1 | `EmbodiedBody` の cooldown/準備状態（呼び出し側が注入） | ready=1 / 不明・OFF=0（fail-closed） |
| 20 | `evidence_duplicate` | 0/1 | `BodyEvidenceGate`（30 秒・同一証拠 ID 重複） | 重複=true=1 / なし・不明=0。true のときゲートは必ず IGNORE ガード |
| 21 | `budget_ok` | 0..1 | API 予算（`ApiCostGate`/既存 budgetAvailable）と `preferSilent` | 予算ありかつ `preferSilent` でないなら `clamp01(remainingBudgetFraction)`（分数未提供なら 1.0）。予算なしは 0.0。`preferSilent` 時は `min(value, 0.1f)`（features.py の prefer_silent penalty）。**0.15 未満はゲートのハードガードで SPEAK 禁止** |

> 統合ベース `4e84057` の `SpontaneousSpeechGateBridge.features()` は現時点で暫定値（`visual=importance/100`、`scene=novelty/100`、`audioCue=max(event.confidence)/100`、`audioAvailable=s.audioVisual() || sensor`、`mediaDialogue=boolean?1:0`、`recency=1-sinceChange/600000`）を使っている。本契約の実装時に上表の正本へ置き換え、既存 `SpontaneousSpeechGateIntegrationTest.featureBuilderReflectsSituationOccReadingAndCaps` の期待値（現行 `recencyNorm=.9f` 等）も特徴定義に合わせて更新する（§6.7）。

### 6.7 統合ベース（4e84057）のブリッジとの差分・置換計画

| 特徴 | 現行 `SpontaneousSpeechGateBridge.features()`（4e84057） | 本契約で置換 | 理由 |
|---|---|---|---|
| `visual_event_score` | `clamp(s.importance()/100f)` | S8-CNN sigmoid 確率（1500 ms 窓、無効時 0） | 現行は視覚・音響・OCC 混在の状況重要度で、Stage 8 モデル出力ではない |
| `scene_transition` | `clamp(s.novelty()/100f)` | HGB8（動画限定）/ legacy `ScreenChangeAnalyzer` SCENE_CUT 確信度 | 現行 novelty はイベント混在で scene cut 確率ではない |
| `audio_cue_conf` | `max(SceneEvent.audio().confidence())/100f`（fresh の音声イベント） | YAMNet `strong()` の `SALIENT_AUDIO` 6 分類最大スコア（利用可能時のみ） | 現行は `SceneEvent` 重要度由来で YAMNet 音響確信度の校正写像ではない |
| `audio_available` | `s.audioVisual()` または sensors の「再生音/YAMNet=利用可」 | §6.3 の明示条件（RuntimeBudget・キャプチャ・新鮮証拠・プライバシー） | 現行は AV 同時変化でしか立たず、古い音響や停止状態を排除できない |
| `media_dialogue` | `s.mediaDialogue() ? 1f : 0f` | 0.90（新鮮 ASR 区間）/ 0.85（既存 dialogue hold）/ 0（音響不可・なし） | 教師分布（active 0.55–0.98）に合わせ、音響可用性でゲートする |
| `recency_norm` | `sinceChange < 0 ? 1 : clamp(1 - sinceChange/600000)` | `sinceUtterance < 0 ? 1 : clamp(sinceUtterance/90000)` | **`features.py` の定義は「最後の発話からの経過 / 90 秒」**。現行は画面変化基準・600 秒で逆方向のため不一致 |
| `utterance_load_10m` | `clamp(s.recentUtterances()/8f)` | 同じ（維持） | 教師の cap=8 と一致 |
| その他 17→11 特徴 | OCC 7 特徴・activity 3・user_speaking・tense・embodied_ready・evidence_duplicate・budget_ok | 維持（§6.4 の範囲・欠落処理に合わせる） | 既存実装と整合。`budget_ok` は 0/1 で受け渡し可（連続分数があれば優先） |

- **テストへの影響**: `SpontaneousSpeechGateIntegrationTest`（4e84057 で 7 テスト）のうち `featureBuilderReflectsSituationOccReadingAndCaps` は現行暫定値（`visual .7`、`scene .4`、`audioCue .8`、`recency .9` 等）を期待している。Stage 8 プロバイダ無効時の fallback を 0 に固定する場合、同テストの期待値を本契約に合わせて更新し、LEGACY/SHADOW の同一 `Gate` 返却・パリティ 32/32・安全不変条件のテストはそのまま維持する。
- **置換の単位**: まず `SpontaneousSpeechGateBridge.features(...)` に `Stage8GateSignals` を渡すオーバーロードを追加し、既定では全ゼロの `Stage8GateSignals`（= 0 特徴、`degraded=true`）を注入して既存挙動と切り離す。`Stage8GateSignals` が有効な場合のみ 5 特徴（および `recency_norm`）を上書きする。LEGACY では `features(...)` を呼ばない／結果を無視する現行構造を維持する。

### 6.5 Gated Fusion とフェイルクローズ規則（適用順序）

```text
1. 入力の健全性: すべてのスコアを clamp01、NaN/Inf/欠落は 0。
2. Runtime/停止: SEVERE・画面消灯・停止・観測一時停止なら audio_available=0、
   Stage 8 特徴（visual/scene 含む）は 0 または legacy fallback、degraded=true。
3. 音響ゲート:
   if (audio_available < 0.5) { audio_cue_conf = 0; media_dialogue = 0; }
   else {
       if (audio_cue_conf < 0.20) audio_cue_conf = 0;
       // 視覚と音響の重大矛盾時は PerceptionIntegration.abstains(packet) を尊重し、
       // audio_available=0, audio_cue_conf=0, media_dialogue=0 に落とし、
       // 呼び出し側で API 相談（SPEAK）を禁止。
   }
4. ゲート本体のハードガード（SpontaneousSpeechGate.inferDistilled、変更しない）:
   - evidence_duplicate > 0.5            -> IGNORE（guard_duplicate_evidence）
   - user_speaking > 0.5 && 予測==SPEAK  -> SPEAK 禁止（guard_user_speaking）
   - budget_ok < 0.15 && 予測==SPEAK     -> SPEAK 禁止; embodied_ready>0.5 かつ
                                             probs[1]>=0.25 なら SILENT_EMBODIED、他は IGNORE
5. ラッパー（呼び出し側）:
   - LEGACY / SHADOW: 既存 CompanionPolicy.Gate をそのまま返す（SHADOW は数値カウンタのみ）。
   - DISTILLED（製品非選択）: SILENT_EMBODIED は既存 EmbodiedBody のシップ済みアニメーション
     ID にのみ写像（tense / nod / read / surprise / curious_lean）。新規アセットは追加しない。
   - PerceptionIntegration.abstains(packet)==true のフレームでは shouldCallApi() を強制 false、
     API へ進まない。例外・タイムアウト時は LEGACY の結果を維持し、新規 API を呼ばない。
```

- **全特徴が 0 の場合**: `budget_ok=0` のガードにより SPEAK は選ばれず、`embodied_ready=0` なので SILENT_EMBODIED にもならず、実質 IGNORE（安全）。
- **Gated Fusion の要点**: 音響欠落時は `audio_cue_conf=0`・`media_dialogue=0` により、視覚・scene・OCC 文脈だけの判定に一致する（教師オラクルの `gated_audio = audio_conf * audio_avail` と同じ構造）。音響が低信頼のとき音響で Salience を押し上げない。
- **既存の `PerceptionPacket` との整合**: `PerceptionPacket.build` の confidence/uncertainty/important 計算や `PerceptionIntegration` の矛盾棄権は変更しない。ゲート特徴は別レイヤーで算出し、二重に同じ判定を書き換えない。

### 6.6 状態管理・スレッド安全性・停止時挙動

| コンポーネント | 状態 | スレッド | 欠落・エラー時 | 停止・リセット時 |
|---|---|---|---|---|
| Stage 8 特徴プロバイダ（新規） | 最終 visual 確率・時刻、scene 確率・時刻・ソース、audio 最終評価・証拠時刻、最終 dialogue 時刻、session/generation、TTL 窓 | 状態更新は main または synchronized。読み出しは不変スナップショット。`SpontaneousSpeechGate.Features` は値レコード | 例外・NaN・タイムアウトは 0 と `degraded=true`。ログは数値コードのみ | `reset()` で全窓・TTL・generation をクリア。停止・権限/同意撤回・アプリ切替・`invalidatePrivacyCaches`・画面消灯で呼ぶ |
| S8-CNN 推論 | モデルインタプリタ（1 個）、入力バッファ再利用、in-flight フラグ | **単一ワーカースレッド**（メインスレッド禁止）。同時 1 推論、キューは最新 1 件のみ（古いフレームは破棄）。結果は `capturedAtMs` とフレームハッシュ照合後に採用 | ロード失敗はセッション中 1 回だけ試行し以後無効。推論例外は捕捉して 0、インタプリタは安全に閉じる | 進行中の結果を世代番号で破棄。`close()` は冪等。Bitmap/バッファを解放（画面バッファ再利用フラグとは独立） |
| HGB8 推論（将来） | 前フレーム履歴・抽出器状態 | 専用ワーカー、FULL・動画・opt-in のみ。MobileNet 埋め込み等の重処理は 1 推論 in-flight | 失敗・未実装・重み不一致は legacy `ScreenChangeAnalyzer` fallback | 停止/アプリ切替/シーンリセットで履歴クリア |
| 音響（YAMNet / ASR / VAD 既存） | 既存の `AcousticEvents.previous`、`PlaybackWords` キュー、`ContextEngine` の hold タイマー | 既存どおり（YamNet 単一 worker、PlaybackWords 単一 worker、メインへ post） | YAMNet 未ロード/失敗は `audio_cue_conf=0`。ASR 失敗は `media_dialogue` を既存状態のみに | 既存 `close()` / `PlaybackService` 停止 / `resetScene` でクリア。新規スレッド・無限キューは追加しない |
| ゲート本体（`SpontaneousSpeechGate`） | 重みは static 定数、shadow カウンタは `AtomicLong` | 任意スレッドから純粋評価可（数 µs）。状態はシャドウカウンタのみ | 例外を出さず IGNORE/LEGACY へ | `resetShadowCounters()`。身体・API への副作用なし（呼び出し側が制御） |
| 呼び出し側統合 | `CompanionPolicy.Gate` と `SpontaneousSpeechGate.Outcome` | 既存ゲート決定と同じスレッド（メイン/表示スレッド想定） | 例外時は LEGACY 結果を維持。API 呼出を増やさない | 停止・削除でカウンタ/状態をクリア（既存シャドウ流儀） |

- **推論予算**: メインスレッドでモデル推論をしない。S8-CNN のワーカーは at-most-one in-flight、期限（初期目安 80 ms/frame、実機で校正）を超えた結果は採用しない。HGB8 はさらに重いため FULL・動画・opt-in 以外では起動しない。
- **メモリ**: CNN 入力 4×54×96 float32 = 82,944 B/フレーム、モデル 326,855 B。フレームごとの新規配列確保を避け、再利用バッファを使う（既存 Runtime 最適化の方針と整合）。HGB8 の特徴抽出は一時配列が多いため、LIGHT 以下・非動画では絶対に動かさない。
- **保護画面・プライバシー**: 既存 `ScreenAccess` の保護画面/入力欄/機密テキスト判定でフレームが拒否・マスクされた場合、S8-CNN/HGB8 を実行せず `0` を返す。`Rules.confidential` のテキストを特徴・ログ・イベントに載せない。`PlaybackService` はマイクを録音せず再生音のみ（既存方針）。

---

## 7. キャリブレーション・評価・ロールアウト

### 7.1 現時点で未検証のもの（明示）

1. S8-CNN の **Android 実機** レイテンシ・RAM・発熱・電池（Colab VM CPU 0.766 ms/frame は実機値ではない）。
2. S8-CNN の ONNX Runtime モバイルまたは TFLite 変換の **実機推論・op 互換・parity**（現時点で CNN の TFLite 変換物は存在しない）。
3. HGB8 の **Android 200 特徴抽出器**（MobileNetV3 埋め込み・flow 等）と実機性能・精度。
4. YAMNet スコア → `audio_cue_conf` の分布校正、`media_dialogue` の実再生音精度。
5. `SpontaneousSpeechGate` の実機・実セッションでの精度（合成教師オラクルのみ）。特に実データでの precision/recall、ECE、無駄 API 削減、安全違反、SILENT_EMBODIED の体感品質。
6. モダリティ欠落・ノイズ・矛盾時の実機挙動（構築シミュレーションのみ）。
7. 権限・DRM アプリの再生音キャプチャ可否、AEC/マイク経路、実機での電池・発熱。

### 7.2 ロールアウト段階（新規 GPU 学習なし）

1. **仕様固定（本タスク）**: 選抜・写像・フォールバック・RuntimeBudget 配置を文書化。コード・アセット変更なし。既存 `Stage8AdoptionPolicyTest` が禁止トークン（`s8_`, `hgb8`, `conformer` 等）の混入を引き続き防止する。
2. **offline parity 実装（将来）**: S8-CNN の前処理・sigmoid・時間集約・fixture parity（`fixtures_s8.json` の `vis_cnn_fp32` 等）、写像単体テスト（下記 §8）。TFLite/ONNX 実行基盤と依存サイズを比較して決定。
3. **opt-in・SHADOW（デバッグ限定）**: `optInStage8Cnn` 等の既定 OFF フラグ + `SpontaneousSpeechGate` `Mode.SHADOW` をデバッグビルド限定で有効化。数値カウンタのみ収集（テキスト・画像なし）。LEGACY の動作・API 呼出は不変。
4. **実機キャリブレーション（Motorola edge 40、別途承認・実機接続後）**: 実機で S8-CNN/音響写像の分布・レイテンシ・電池・発熱を計測。YAMNet→`audio_cue_conf`、`media_dialogue` の校正定数を CPU 統計処理で決定（学習は行わない）。閾値 .81/.38 はデータなしに変更しない。
5. **限定的な DISTILLED 検証**: 実機データで macro-F1 / 安全違反 0 / 応答品質 / ユーザー設定（`preferSilent` 等）との整合を確認してから、別途承認の上で限定的に解禁。**本仕様では DISTILLED を製品選択不可のままとする**。

### 7.3 品質ゲート（DISTILLED 解禁の最低条件、未達なら既定 LEGACY を維持）

- ハードガード安全違反 0（`user_speaking` 中の SPEAK、`evidence_duplicate` 時の反応、`budget_ok<0.15` の SPEAK、矛盾フレームの API 相談）。
- LEGACY/SHADOW で既存 `CompanionPolicy.Gate` と既存テストが完全不変。SHADOW は数値カウンタ以外の副作用なし。
- S8-CNN/HGB8/音響写像の parity テスト成功（許容差は fp32 CNN 1e-4 程度、fixture の丸めを考慮）。HGB8 は丸め fixture ではなく完全精度ベクトルで判定。
- 実機で 30/60 分の連続観測・画面消灯/復帰・熱遷移・アプリ切替・停止/削除・権限撤回を完走し、クラッシュ・ANR・メモリリーク・CPU 暴走なし。
- 実機の電池・発熱が既存経路（新規モデルなし）に対して許容範囲（別途定義）に収まる。VM 値で代用しない。
- ライセンス確認（特に SenseVoiceSmall 重み条件、MobileNetV3/ImageNet、ONNX Runtime/TFLite の配布条件）とプライバシー監査完了。

---

## 8. 受入テスト仕様（本タスクでは未実施）

本仕様書タスクではコード変更を行わないため、以下のテストは**すべて未実施（0 件実行）**である。将来実装時の受入基準として定義する。

| ID | 種別 | 検証内容 | 期待結果 |
|---|---|---|---|
| UT-01 | JVM | S8-CNN fp32 の fixture 入力（`fixtures_s8.json#fixtures.vis_cnn_fp32` 4 ペア、または `visual_fixture.json`）で sigmoid 後確率を比較 | 期待値と許容差内（fp32 は ≤1e-4 目安、実装で定義） |
| UT-02 | JVM | 4ch 前処理（グレー・差分 sqrt・Canny 差分・リサイズ順・/255）を Python 出力と比較 | 入力テンソルが参照と一致（または CNN 出力が parity 内） |
| UT-03 | JVM | `visual_event_score` の時間集約（1500 ms 窓・TTL 失効・NaN→0・無効時 0） | 仕様どおりの値、例外なし |
| UT-04 | JVM | HGB8 ツリー評価（既存 `HgbScreenChangeModel` 相当の純 Java）を完全精度の特徴ベクトルで Python と比較 | 確率差 < 1e-6（丸め fixture の .0296 差分は使わない）。scene fallback の SCENE_CUT 写像を検証 |
| UT-05 | JVM | 音響写像: `SALIENT_AUDIO` 6 分類の strong ヒット→スコア、非対象→0、`audio_available=0`→全音響 0、TTL 失効、低信頼 τ=.2 未満→0 | 仕様どおり、fail-closed |
| UT-06 | JVM | Gated Fusion: `audio_available=0` の特徴ベクトルが音響ゼロの視覚/文脈のみと一致し、音響由来で SPEAK が増えない | 一致・SPEAK 増加なし |
| UT-07 | JVM | ゲート 22 特徴の境界: 全特徴の有限性・範囲外 clamp、`user_speaking=1` で SPEAK なし、`evidence_duplicate=1` で IGNORE、`budget_ok<.15` で SPEAK なし、全ゼロ→IGNORE、既存 parity 32/32 不変 | 全アサート成功 |
| UT-08 | JVM | RuntimeBudget 全ティア・画面消灯・バックプレッシャーでの配置表どおりの有効/無効と、SEVERE 時の全 0/非推論 | テーブルと一致 |
| UT-09 | JVM | 状態リセット: アプリ切替・権限撤回・`invalidatePrivacyCaches`・停止・画面消灯で窓/TTL/世代がクリアされ、遅延結果が破棄される | 古い値の再利用なし |
| UT-10 | JVM | 既存 `PerceptionIntegration.abstains()` が true のフレーム/パケットで `shouldCallApi()` が false 強制、音響特徴 0 | API 相談なし |
| UT-11 | JVM | プライバシー: 保護画面フレーム・`Rules.confidential` テキストでモデル非実行/特徴 0、ログ・特徴に生テキストなし | 漏洩なし |
| UT-12 | JVM | 重複排除: OCR/`ScreenChangeAnalyzer` と S8-CNN/HGB8 の同一フレームで `scene_cut`/`visual_object` が二重発行されない | イベント件数・`model_version` が期待どおり |
| UT-13 | JVM | 既存 `Stage8AdoptionPolicyTest` 3 件 + `Stage7AdoptionPolicyTest` が不変（新規アセット非同梱・既定 ID 不変） | 全成功（アセット追加時は意図的にポリシー更新） |
| UT-14 | JVM | 統合ベースの `SpontaneousSpeechGateIntegrationTest`（7 件、4e84057）: LEGACY/SHADOW が同一 `Gate` オブジェクト、カウンタのみ、DISTILLED 非選択、EmbodiedBody 既存 ID 写像、パリティ 32/32、安全不変条件 | 全成功。§6.7 の特徴置換時は `featureBuilderReflectsSituationOccReadingAndCaps` の期待値を本契約に合わせて更新 |
| IT-01 | Android エミュレーター | 既存回帰サブセット（Activity/Store/Phase10/11/12/13/Perception 系）を実行 | 失敗 0（本タスクでは未実行） |
| DT-01 | 実機 Motorola edge 40 | §12 の実機検証項目（レイテンシ/RAM/熱/電池/実再生音/実映像/SHADOW 比較/長時間） | 別途承認・実機接続後に実施。未検証のまま既定 ON にしない |

---

## 9. オープンソース技術の比較と採用・不採用

| 技術・モデル | ライセンス | Android 互換・依存 | APK/メモリ影響 | 採用区分 | 判断理由 |
|---|---|---|---|---|---|
| TensorFlow Lite 2.16.1（既存） | Apache-2.0 | 既存同梱（checksum 固定ダウンロード） | 既存のため追加なし | **直接利用（既存）** | YAMNet で実績。S8-CNN を TFLite 化できれば新規ネイティブ依存なし。ただし CNN の TFLite 変換は未実施 |
| ONNX Runtime Mobile（新規候補） | MIT | 未同梱。ABI 別ネイティブ追加 | 未計測（APK 増・メモリ増の評価必要） | **保留（比較検討）** | `vis_cnn_fp32.onnx` を直接動かせるが、CNN 1 モデルのために依存を増やす前に TFLite 変換との比較が必要 |
| sherpa-onnx 1.12.14（既存） | Apache-2.0 | 既存同梱 AAR | 既存 | **直接利用（既存）** | SenseVoiceSmall ASR と Silero VAD の検証済み経路。新しい ASR ライブラリ不要 |
| SenseVoiceSmall int8（既存） | FunASR コード MIT、**重みは ModelScope/HF モデルカード条件を再確認** | 既存 sherpa-onnx、初回DL | モデル 239,233,841 B（初回DL、APK 非同梱） | **直接利用（既存・条件付き）** | Stage 8 再評価で 3 言語 SNR0 目標達成（読み上げ音声）。商用配布前に重みライセンス確認必須 |
| Silero VAD v5（既存） | MIT | 既存 sherpa-onnx ONNX | 既存 | **直接利用（既存）** | 既存 VAD を継続。二重 VAD を追加しない |
| Google ML Kit Text Recognition ja/zh 16.0.1（既存） | Google SDK 利用条件（OSS ではない） | 既存 Gradle | 既存 | **直接利用（既存）** | OCR の正本。S8-CNN/HGB8 で置換・重複しない |
| Google YAMNet TFLite（既存） | Apache-2.0（Google Research、モデル配布条件確認） | 既存 TFLite、初回DL | 既存 | **直接利用（既存）** | 音響イベントの正本。Conformer-lite を追加しない |
| sklearn HistGradientBoosting エクスポート（S8-HGB8） | 自前研究モデル（学習データ Blender CC-BY＋合成） | 純 Java ツリー評価可（HGB7 パターン） | JSON 1.69 MB＋抽出器（MobileNet 等）は別途 | **再実装（設計参考＋JSON 移植）** | ツリー評価は軽いが 200 特徴抽出が重く未移植。映画 opt-in 限定 |
| MobileNetV3-small（torchvision, HGB8 特徴） | BSD-3-Clause（コード）＋ImageNet 重み条件を再確認 | TFLite 変換/実行は未実施 | 未計測 | **保留** | HGB8 完全一致に必要。ライセンス・サイズ・推論コスト確認まで HGB8 有効化しない |
| PyTorch / ONNX / OpenCV（研究・変換） | BSD-3 / Apache-2.0 / Apache-2.0 | 研究 VM のみ | アプリ非同梱 | **設計・変換参考のみ** | 学習・変換は Stage 8 実施済み。Android 実行には持ち込まない |
| Tesseract OCR | Apache-2.0 | 研究 VM のみ | 重い | **不採用** | 既存 ML Kit OCR と重複。ゲーム/長編 proxy 専用 |
| Whisper-small（HF） | MIT（重み） | Android 未統合 | 約 244M params で過大 | **不採用（保留）** | 既存 SenseVoice が ja/zh で優位・軽量。新規 ASR を増やさない |
| Conformer-lite MTL 音響生徒 | 学習データ ESC-50 CC BY-NC 4.0 → 非商用研究限定 | ONNX 変換あり（実行基盤未定） | 2.43 MB | **不採用** | ライセンス配布不可＋目標未達＋弱音響で内心断定不可 |
| 学習型融合（gated MLP / cross-attention） | 研究のみ | 未実装 | — | **不採用** | シミュレーションで欠落時崩壊・clean でも劣化。写像ゲートのみ採用 |
| Qwen3-VL-4B-Instruct / CLAP / AST | Apache-2.0 / **CLAP は研究条件要確認** / BSD-3 | 研究 GPU のみ | アプリ非同梱 | **不採用** | 教師・評価用。Android 非搭載。CLAP は再配布しない |
| YOLO11s / Ultralytics | **AGPL-3.0** | 未統合 | — | **不採用** | 配布ライセンス不整合・研究限定 |
| Tesseract / FSD50K / ESC-50 / FLEURS 等データ | Apache-2.0 / CC0・CC-BY / **CC BY-NC 4.0** / CC-BY-4.0 | 研究のみ | — | データは非同梱 | ESC-50 非商用、ゲーム動画 GPL/CC BY-SA、LongVideoBench CC-BY-NC-SA は研究限定 |

**結論**: 既存の OSS/検証済み経路（TFLite、sherpa-onnx、Silero、ML Kit、YAMNet）を最大限再利用し、新規依存・新規学習を増やさない。唯一の新規モデルは S8-CNN fp32 を条件付き opt-in 候補とし、実行基盤（TFLite 変換 vs ONNX Runtime）とライセンス・実機性能を比較してから統合する。HGB8 は映画シーン遷移専用の条件付き候補に留める。

---

## 10. ライセンス・プライバシー・制約チェック

### 10.1 ライセンス上の注意点（要点）

- **視覚 CNN / HGB8 / 時系列**: 学習データは Blender CC-BY 映画＋合成イベント。研究の自作物で比較的制約は軽いが、コード・重みの利用条件と商用配布可否は法務確認を行う（Stage 8 は研究用）。
- **ESC-50 由来の音響生徒・教師ヘッド**: **CC BY-NC 4.0（非商用研究限定）**。APK 非同梱・不採用。再配布禁止。
- **MOT17 由来 ReID / 追跡重み**: 研究・非商用限定。不採用・非同梱。
- **YOLO11s / Ultralytics**: **AGPL-3.0**。不採用・非同梱。
- **SenseVoiceSmall 重み**: ModelScope/HF モデルカードの配布条件を商用配布時に再確認（未確認事項）。既存 `sensevoice_asr_int8` は継続利用するが、再確認を完了するまでライセンス確認完了と報告しない。
- **MobileNetV3-small / ImageNet 重み**（HGB8 特徴抽出用）: torchvision BSD-3 と重み条件を再確認。同梱前確認。
- **Google ML Kit Text Recognition**: Google の SDK 利用条件に従う（OSS ではない）。既存利用を維持。
- **YAMNet / TensorFlow Lite / Silero VAD / sherpa-onnx**: Apache-2.0 / MIT / Apache-2.0。既存同梱・ダウンロードの checksum とライセンス表示を維持。
- **評価データ**: LongVideoBench CC-BY-NC-SA 4.0（研究・非商用）、Video-MME（研究用）、FLEURS CC-BY-4.0、ESC-50 CC BY-NC 4.0、ゲーム動画 GPL/CC BY-SA。**データ・生メディア・教師重みは Android アプリに非同梱**。
- **CLAP**: 研究用モデルカード条件。再配布しない。Qwen3-VL-4B は Apache-2.0 だが Android 非搭載。

### 10.2 プライバシー・安全

- `PlaybackService` は**マイクを録音しない**（再生音のみ）。`MicInput` のユーザー発話経路とは分離。常時マイク・常時録音なし。
- ゲート特徴は**数値のみ**。画面テキスト、OCR 結果、ASR テキスト、画像、音声、人物名を含めない。SHADOW カウンタ・診断も数値のみ。
- `Rules.confidential` の機密テキスト・保護画面（パスワード/入力欄）では S8-CNN/HGB8 を実行せず、特徴・イベントに漏らさない。
- ネットワーク送信なし・有料 API 0 回・`DeepSeekContextBridge` の呼び出しは本仕様の対象外（別ブランチの統合に委ねる）。`audio_available`/`media_dialogue` 等で API 呼出を新規に増やさない。
- 身体反応は既存 `EmbodiedBody` のシップ済み ID のみ（`tense`, `nod`, `read`, `surprise`, `curious_lean`）。新規キャラクター素材・アニメーションは追加しない。
- 研究データ・重み・fixture はテスト実行時のみ参照し、APK アセットへは明示的承認とテスト更新なしに追加しない。

### 10.3 制約遵守チェック

- [x] 新規 GPU 学習なし（参照研究の既存成果物のみ。変換・校正の計画も CPU 統計のみ）
- [x] 有料 API 0 回（本仕様タスクでは外部 API 呼び出しなし）
- [x] 研究ブランチ全体のマージなし（参照リポジトリ読み取りのみ）
- [x] PC 連携（Issue #20）に触れない
- [x] VOICEVOX・端末内汎用 LLM・有料 API 依存・公開リリースなし
- [x] 実機未検証を明記、VM CPU/合成/proxy/シミュレーション値を実機性能と混同しない
- [x] 既存評価基準を緩和しない（Stage 8 の目標未達を未達のまま記載）
- [x] 既存機能の削除なし（変更は新規文書 1 ファイルのみ）

---

## 11. 他ブランチとの統合手順・競合予想ファイル

### 11.1 本仕様のブランチ情報

- **作業 worktree（本タスク）**: `C:\Users\junca\AppData\Local\Temp\opencode\stage8-spec`
- **ブランチ**: `feature/stage8-android-integration-spec`
- **基点**: `4e84057`（`origin/integration/phase13-embodied-speech-gate`、親 `63a01f9`）
- **変更ファイル**: `engawa/STAGE8_ANDROID_INTEGRATION_SPEC.md` のみ（新規）
- **push 先**: `origin/feature/stage8-android-integration-spec`（新規ブランチ。`main` へのマージなし）

### 11.2 統合手順（推奨）

1. 本仕様書ブランチをレビューし、`integration/phase13-embodied-speech-gate`（または後継の統合ブランチ）へ **この文書だけをマージ/cherry-pick** する。コンフリクトは新規ファイルのため原則発生しない。
2. 実装は別タスクで、次の順に分割して行う（本仕様では未実施）:
   - (a) `PerceptionModelAcceptance` に `stage8_cnn_visual`（`RESEARCH_PROTOTYPE_NOT_BUNDLED` 相当）等のエントリを追加し、`Stage8AdoptionPolicyTest` を意図的に更新（既定 OFF・非同梱を維持）。
   - (b) 純 Java の特徴写像・時間集約・TTL・Gated Fusion・HGB8 ツリー評価（可能な部分）と UT-01〜UT-14 を追加。
   - (c) 実行基盤の決定（既存 TFLite への CNN 変換＋parity、または ONNX Runtime Mobile 追加の APK 影響測定）と S8-CNN の opt-in ワーカー接続（`ScreenAccess` / `MuseOverlay`）。
   - (d) 統合ベース `4e84057` でコミット済みの `SpontaneousSpeechGateBridge.features(...)` を `Stage8GateSignals` オーバーロードへ接続し、§6.7 のとおり 5 特徴と `recency_norm` を置換する（`featureBuilderReflectsSituationOccReadingAndCaps` の期待値更新を含む）。`SpontaneousSpeechGate` 本体・LEGACY/SHADOW/DISTILLED モード境界は変更しない。
   - (e) エミュレーター回帰 → 実機検証（別途承認）→ SHADOW データ収集 → 解禁判断。
3. `Phase 11/12/13` の統合ドキュメント（`RESEARCH_ADOPTION_MATRIX.md`、`PHASE13_ANDROID_REPORT.md`、`PROGRESS.md` 等）への追記は、統合ブランチ側で本仕様のマージ後に実施する（本仕様タスクでは他ドキュメントを変更しない）。

### 11.3 競合・注意が必要なファイル（将来の実装時）

| ファイル | 競合・注意点 |
|---|---|
| `engawa/app/src/main/java/dev/muse/plus/SpontaneousSpeechGateBridge.java`（および `dev/engawa/policy/*`） | 統合ベース `4e84057` でコミット済み。§6.7 のとおり `features()` の 5 特徴と `recency_norm` を置換する際、`SpontaneousSpeechGateIntegrationTest` の期待値と同時更新。他作業と競合しやすい |
| `engawa/app/src/main/java/dev/muse/plus/MuseOverlay.java` | 観測ループ・`rememberFrame`・`words`/`acoustic`・`RuntimeBudget` 使用・ゲート呼び出しが集中。他ブランチの変更と競合しやすい |
| `engawa/app/src/main/java/dev/muse/plus/ScreenAccess.java` | 160×90 フレーム取得・HGB7 shadow・`invalidatePrivacyCaches`。S8-CNN/HGB8 の接続点。他変更と競合注意 |
| `engawa/app/src/main/java/dev/muse/plus/PlaybackService.java` / `PlaybackWords.java` / `YamNet.java` / `AcousticEvents.java` | 音響・ASR 経路。既存変更（Runtime 最適化、Phase 12/13）と競合注意 |
| `engawa/app/src/main/java/dev/muse/plus/ContextEngine.java` / `SceneEvent.java` / `OccAppraisal.java` | `mediaDialogue`・`tense`・`sinceUtterance`・OCC 特徴の供給元 |
| `engawa/app/src/main/java/dev/muse/plus/RuntimeBudget.java` / `RuntimeFlags.java` | 新規フィールド追加・フラグ追加は既定挙動を変えないこと。テスト必須 |
| `engawa/app/src/main/java/dev/muse/plus/PerceptionModelAcceptance.java` / `Stage8AdoptionPolicyTest.java` | 既定 ON リスト・禁止トークン（`s8_`, `hgb8`, `conformer`, `static_int8` 等）を管理。アセット追加時はポリシーとテストを意図的に更新 |
| `engawa/app/src/main/java/dev/muse/plus/PerceptionPacket.java` / `PerceptionIntegration.java` | 既存の矛盾棄権・不確実性処理。壊さない |
| `engawa/app/src/main/java/dev/muse/plus/EmbodiedBody.java` / `BodyEvidenceGate.java` | 身体表現の既存 ID・重複ゲート。新規アセット・新規スレッドを追加しない |
| `engawa/app/build.gradle` | ONNX Runtime 等の依存追加は APK サイズ・ABI・checksum 固定・ライセンスを確認してから。本仕様では変更しない |
| `engawa/app/src/main/assets/models/` | 現行 `Stage8AdoptionPolicyTest` が `s8_` / `hgb8` 等を禁止。新規アセットは承認・テスト更新なしに置かない |

### 11.4 ブランチ運用制約

- `main` への直接マージ、force push、既存タグ変更、他 worktree/ブランチの変更・削除は禁止。
- 他エージェントの worktree（例: `phase13-integration`、`spont-gate-eval`、`Engawa-phase13` 等）は変更しない。未コミット変更を本仕様に取り込まない（参照はコミット済み `38d4ad5` / `7058105` / `b7cb0f6` / `4e84057` のみ）。
- 研究ブランチ（`research/active-perception-stage8` 等）は読み取り専用。全体マージはしない。

---

## 12. 実機検証が必要な項目（Motorola edge 40 / Android 14+ 想定）

| 項目 | 検証内容 | 現状 | 完了条件（案） |
|---|---|---|---|
| S8-CNN 実機実行基盤 | ONNX Runtime Mobile 実行または TFLite 変換後の実機推論、op 互換、入力前処理 parity | 未実施（VM CPU のみ） | fixture parity 成功、実機でクラッシュなし |
| S8-CNN レイテンシ/RAM/発熱/電池 | 1 フレーム推論、30/60 分連続観測、FULL/LIGHT/MODERATE/SEVERE 遷移、画面消灯/復帰 | 未実施 | フレーム予算内、メモリ増なし、熱/電池が許容内（別途基準） |
| S8-CNN 実画面精度 | 実アプリ UI・通知・字幕・動画オーバーレイでの検出精度・誤発火（人手ラベル） | 未実施（合成イベントのみ） | 実データで precision/recall/誤発火を計測し、閾値 .81 の妥当性確認 |
| HGB8 200 特徴抽出器 | MobileNetV3 埋め込み・flow・SSIM 等の移植と TFLite/Java 実行、実機コスト、映画 scene 精度 | 未実施（JSON のみ） | 完全精度 feature で tree parity、映画実データで F1/FA、発熱許容 |
| SenseVoice 実再生音 | 映画/アニメ/ゲーム/音楽の実再生音での CER/WER、遅延、誤認識、機密フィルタ、DRM アプリ | 未実施（エミュレーター実デコード・FLEURS 読み上げのみ） | 実再生音で精度・遅延・安定性確認 |
| YAMNet→`audio_cue_conf` 校正 | 実機の YAMNet 出力分布と、`strong()` 6 分類の校正、`media_dialogue` の精度 | 未実施（既存 YAMNet は既存検証済みだが gate 特徴への校正なし） | キャリブレーション曲線、誤発火/再現率、gate との整合 |
| 音響捕捉・経路 | AudioPlaybackCapture の可否、AEC、マイクなし再生音のみ、イヤホン/Bluetooth、音量ゼロ、画面消灯 | 未実施 | 実機で再生音キャプチャ・VAD/YAMNet/ASR 動作確認 |
| `SpontaneousSpeechGate` SHADOW 実データ | 実セッションでの legacy との一致率、SPEAK/IGNORE/SILENT_EMBODIED 分布、ECE、安全違反、無駄 API 削減、体感 | 未実施（合成教師オラクルのみ） | SHADOW 30/60 分試験、安全違反 0、解禁基準充足 |
| Gate 特徴校正（22 次元） | `recency_norm`・`utterance_load_10m`・`budget_ok`・OCC 特徴の実データ分布、閾値 .55 等の妥当性 | 未実施 | 実機特徴分布とゲート出力の検証、必要なら CPU 統計再校正 |
| モダリティ欠落・ノイズ・矛盾 | 音響 OFF/遅延/低信頼/矛盾時のゲート・身体・API 挙動 | 未実施（構築シミュレーションのみ） | 欠落時 SPEAK 増なし、矛盾時 API 0、身体反応のみ |
| 長時間・停止・削除 | 30/60 分連続、アプリ切替、権限撤回、停止、全削除、スリープ/復帰、メモリリーク | 未実施 | クラッシュ/ANR/リークなし、状態リセット確認 |
| 統合回帰 | 統合ベースの `Stage8AdoptionPolicyTest`・`SpontaneousSpeechGateIntegrationTest`（7 件）・Phase10–13 端末回帰 | 本タスク未実行（参照のみ） | 統合ブランチで全件成功 |

---

## 13. 参照一覧

- Stage 8 研究リポジトリ: `research/active-perception-stage8`（`origin/research/active-perception-stage8`）= `20198ca56bd0b8b09fb4507a07b44ff3a95b390a`
  - 必須 4 成果物: `FINAL_REPORT.md`, `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `FAILURE_ANALYSIS.md`
  - 数値・仕様の補足: `ANDROID_MODEL_HANDOFF.md`, `LICENSE_AUDIT.md`, `VISUAL_ATTENTION_REPORT.md`, `AUDIO_EVENT_REPORT.md`, `SPEECH_RECOGNITION_REPORT.md`, `MULTIMODAL_FUSION_REPORT.md`, `GAME_AND_UI_UNDERSTANDING_REPORT.md`, `LONG_VIDEO_UNDERSTANDING_REPORT.md`, `TEACHER_DISTILLATION_REPORT.md`, `END_TO_END_REPORT.md`, `results/android/android_s8.json`, `results/SHA256SUMS.txt`, `weights/visual/s8_vis_hgb.json`
- 自発発話ゲート研究モジュール: `spontaneous-speech-gate/`（`feature/spontaneous-speech-policy-distillation` = `38d4ad559eaedc7407ec6d40ddb43f2ee8173ec3`）
  - `README.md`, `features.py`, `teacher_dataset.py`, `eval_report.json`, `noise_stress_report.json`, `java_parity_vectors.json`, `android/SpontaneousSpeechGate.java`, `android/SpontaneousSpeechGateWeights.java`
- Android アプリ（本仕様の統合ベース）: `origin/integration/phase13-embodied-speech-gate` = `4e840575fdbb6b5bd3e72ede9ccd37a805daac21`（親 `63a01f9`、統合レポート `engawa/PHASE13_EMBODIED_SPEECH_GATE_INTEGRATION.md`）
  - `engawa/app/src/main/java/dev/muse/plus/RuntimeBudget.java`, `RuntimeFlags.java`, `PerceptionModelAcceptance.java`, `PerceptionPacket.java`, `PerceptionIntegration.java`, `ScreenAccess.java`, `MuseOverlay.java`, `PlaybackService.java`, `PlaybackWords.java`, `YamNet.java`, `AcousticEvents.java`, `ContextEngine.java`, `OccAppraisal.java`, `CompanionPolicy.java`, `HgbScreenChangeModel.java`, `Hgb7Shadow.java`, `BodyEvidenceGate.java`, `EmbodiedBody.java`, `CommonEvent.java`
  - `engawa/app/src/main/java/dev/muse/plus/SpontaneousSpeechGateBridge.java`, `engawa/app/src/main/java/dev/engawa/policy/SpontaneousSpeechGate.java`, `SpontaneousSpeechGateWeights.java`, `DeepSeekContextBridge.java`
  - `engawa/app/src/test/java/dev/muse/plus/Stage8AdoptionPolicyTest.java`, `Stage7AdoptionPolicyTest.java`, `SpontaneousSpeechGateIntegrationTest.java`
  - `engawa/RESEARCH_ADOPTION_MATRIX.md`, `STAGE7_INTEGRATION_REPORT.md`, `PHASE11_RESEARCH_ADOPTION.md`, `PHASE12_ANDROID_REPORT.md`, `PHASE13_ANDROID_REPORT.md`, `PHASE13_EMBODIED_SPEECH_GATE_INTEGRATION.md`, `PERCEPTION_INTEGRATION_REPORT.md`

---

## 14. 本仕様書タスクの完了報告（要約）

- **実装済み機能**: なし（コード・アセット変更なし）。本仕様書 `engawa/STAGE8_ANDROID_INTEGRATION_SPEC.md` を新規作成し、33 ファイルの全件選抜、Stage 8 実測の区分付き要約、既存 Google 系認識・既存 ASR との重複排除、`RuntimeBudget` 配置、`SpontaneousSpeechGate` 22 特徴量の入力マッピング契約、受入テスト仕様、OSS 比較、ライセンス・統合手順・実機検証項目を明文化した。
- **テスト**: 本タスクではコード変更がないためテスト未実施（新規実行 0、成功 0、失敗 0）。受入テスト 14 件（UT-01〜UT-14）と IT/DT を仕様として定義（すべて未実施）。参照研究・既存レポートの数値は出典と SHA を確認して引用した。
- **性能測定**: 本タスクでの新規測定なし。引用値はすべて Stage 8 の区分付き実測（合成・制御イベント、proxy、構築シミュレーション、Colab VM CPU）。Android 実機性能は未計測。
- **残存不具合・未解決事項**: Android 実装は未着手のため、実行基盤（ONNX Runtime vs TFLite 変換）、HGB8 200 特徴抽出器、YAMNet→`audio_cue_conf` 校正、SHADOW 実機データ、SenseVoiceSmall 重みライセンス確認が未解決。既存 `PerceptionModelAcceptance` の Stage 8 CNN 説明文は旧 WIP（simulation-only）のままであり、実装時に更新が必要。
- **他ブランチとの統合**: 本仕様書は新規 1 ファイルのみ。`origin/integration/phase13-embodied-speech-gate`（`4e84057`）系へマージ後、§11 の順に `SpontaneousSpeechGateBridge.features()` の置換（§6.7）・ModelAcceptance/テスト更新・実行基盤決定・実機検証を行う。他 worktree の未コミット変更や研究ブランチには触れていない（参照はコミット済み `38d4ad5` / `7058105` / `b7cb0f6` / `4e84057` のみ）。
- **ライセンス**: 採用候補は Stage 8 視覚（Blender CC-BY＋合成、要法務確認）、既存 SenseVoice（重み条件再確認）、既存 YAMNet/TFLite/Silero/Sherpa（Apache/MIT）、Google ML Kit（SDK 条件）。ESC-50 由来音響生徒（CC BY-NC 4.0）、MOT17、YOLO11s（AGPL-3.0）、長編データ（CC BY-NC-SA）等は不採用・非同梱。
- **実機検証が必要な項目**: §12 のとおり（S8-CNN 実行基盤・レイテンシ・RAM・発熱・電池、HGB8 抽出器、実再生音 ASR/YAMNet、SHADOW 実データ、長時間・停止・削除・統合回帰）。
