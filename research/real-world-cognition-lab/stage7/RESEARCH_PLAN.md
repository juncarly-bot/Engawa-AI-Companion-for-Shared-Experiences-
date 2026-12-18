# Stage 7 研究計画 — Real-World Multimodal Intelligence & Generalization

## 0. 環境・制約（固定）
- リポジトリ: `kizoku777/Engawa-AI-Companion-for-Shared-Experiences-`、起点 `research/perception-stage6` 固定コミット `4ce1af3736bcb82070041771b3093e065d343c3a`、新規ブランチ `research/multimodal-stage7`、保存先 `research/real-world-cognition-lab/stage7/`。
- 開始CU残高（2026-12-19確認）: **121.00 CU**（sessions空、Active 0、Usage rate 0.00/hr、Stage6終了時と一致）。Stage7上限消費40 CU、最低予備28 CU（残高≥28維持）、有料外部API・追加課金禁止。
- 使用GPU: Colab T4/L4等を処理に応じ選定。各exec直後に出力をdownload・確認し、長時間学習はcheckpoint/学習曲線/重みを保存。終了時 sessions空・Active 0・Usage rate 0.00/hr確認。
- Android本体・main・Stage1〜6ディレクトリは変更禁止。Astra封印データへのアクセス禁止。生メディア・再配布不可データ・秘密情報は非コミット。
- Stage6の重み・コード・評価環境・失敗分析を再利用。Stage6知見: (a) 学習ReIDヘッドは小規模IDで過学習、(b) 公開FRCNN検出が追跡の律速、(c) 合成ゲームのみ、(d) ffmpeg scene参照の循環性、(e) CRNN precision .186、(f) U-Net音声強調の低SNR悪化と環境音破壊、(g) v3 future/evidence-hidden .233。
- 測定区分を全成果物で明記: **実測 / 代理評価 / 推計 / 研究試作 / 未検証 / 未実施**。

## 1. Stage7 データ分割の固定（Phase 0で確定、以降変更しない）
| 研究 | 開発用（既知・閾値/設計判断に使用） | 新規独立評価（Stage7で初使用） | 学習 | 備考 |
|---|---|---|---|---|
| 追跡・ReID | MOT17 train FRCNN `10`,`13`（Stage6評価済み） | **`MOT17-11-FRCNN`（Stage6未使用、新規独立）**。GT検出は診断用に分離 | ReID/MOT17核: `02,04,05,09,10,13`のGTクロップ（11は除外）。検出器はCOCO事前学習（MOT17非学習） | 検出閾値・ReIDハイパラ・追跡パラメータは10/13で決定し11へ固定適用。公開FRCNN検出=Stage6ベースライン、COCO学習の複数検出器と同一追跡器で比較 |
| 実ゲーム | 開発タイトル（実オープンソースゲーム）でOCR/特徴/時系列モデルを設計・検証 | **完全未見タイトル**（学習・閾値調整に不使用） | タイトル単位で完全分離。ラベルはゲーム内部状態/ログまたはOCR由来proxy（人手GTと区別） | Stage6の合成ゲームHUD CNNは合成ベースラインとして別掲し実ゲーム性能に混ぜない |
| 画面変化 | Stage6映画 `bbb,tos,ed`（3本33.07分、ffmpeg proxy）で学習したHGBをそのまま再利用 | **新規CC映画**（Blenderオープンムービー、Stage6未使用）＋**人手注釈ショット境界データ**（取得できた場合）＋**制御イベントGT**（通知/字幕更新/スクロール/パン/ズーム/ゲームHUDを実映像へ合成注入し時刻ラベルを正確に保持） | HGBはStage6学習済み重み/設定を再現し新規映画・イベントGTで独立評価。蒸留・軽量化は訓練映画のみ | 重要イベントと単なる画素変化を分離。ffmpeg proxyは補助参照として分離 |
| 音響イベント | ESC-50公式fold3（400本、Stage6学習に使用歴あり→開発用）、Stage6混合条件 | **ESC-50 fold4-5**（800本clean＋Stage6と同一決定的人工混合285本 seed607）。新規データはFSD50K等を試行 | ESC-50 fold1-2（800本）＋人工混合のみで学習（fold3を閾値校正・early-stop用val） | Stage6テストfold4-5を同一条件で比較継続。大規模追加データは別途明記 |
| ASR | FLEURS ja_jp **dev** 40本（Stage6使用済み→開発用） | **FLEURS test split**（新規取得、ja_jp 16本＋en_us/zh_cn各12〜16本、BGM/SNR条件は決定的混合） | 事前学習モデル中心（追加学習なし）、選択ロジックはdevで設計 | 同一独立テストで全方式比較。環境音経路（ESC-50 fold4-5）の保持も確認 |
| 世界モデル | 実映画タイムラインイベント（cut/VAD）から構築したdevシナリオQA | 独立シナリオ（別テンプレート・別時刻）＋新規実ゲーム/映画イベント | 構造化ルール/イベントグラフ/GRU/Temporal Transformerをdevで比較 | 質問時点より後の情報禁止。自動QAは生成器の隠れ状態を正解に使い、モデル回答を正解にしない |
| 保留v4 | Stage2公開パイロット・Stage6構築reject（既知）＋v4 devセット（EVENT_SCHEMAフィールド付き） | **v4 testセット**（テンプレート・seed分離、封印ではない） | v3をベースにルール改良、追加学習なし | 評価セットで閾値調整禁止。devで設計後testを一度だけ評価 |
| 統合試験 | — | 連続実映像（CC映画追加で合計60分以上を目標）＋音声 | — | 15/30/60分の実時間/オフラインを区別して報告 |

## 2. Phase 別計画と成功条件
| Phase | 内容 | 成功条件（目標） | 主な成果物 |
|---:|---|---|---|
| 0 | Stage6主要9数値の監査・再現、条件/分割固定 | 保存JSONから全件一致 | `STAGE6_AUDIT.md`, `results/stage6_audit.json` |
| 1 | 実データ・ライセンス・GT調査/取得（MOT17全train、CC映画追加、ESC-50/FSD50K、FLEURS test、オープンソース実ゲーム、人手ショット境界） | データ規模実測、人手GT/公開GT/自動/人工混合/合成を区別 | `DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md` |
| 2 | 検出器比較（SSDLite/FasterRCNN/YOLO/RT-DETR等）＋同一追跡器（ByteTrack/BoT-SORT/OC-SORT/Kalman+IoU/appearance）、大規模ReID学習・OSNet等、再登場・遮蔽・交差評価、全体処理時間 | IDF1 ≥ .70、再登場識別 .60以上、Stage6比IDSW 50%以上削減（新規独立`MOT17-11`で評価） | `TRACKING_REPORT.md`, `gpu/s7_tracking*.py`, `results/tracking_*.json`, `weights/` |
| 3 | **実オープンソースゲーム**複数タイトル（GUI/ジャンル/描画差）を取得、OCR/HUD自動検出/画像特徴/時系列CNN/GRU/Temporal Transformer/差分/状態遷移を比較、完全未知タイトル独立評価、単一フレーム/5秒/30秒/数分履歴 | 実ゲーム5タイトル以上、未見タイトルで頑健なOCR/イベント/状態抽出。手続き・結果を正直に（人手GTなければproxyと明記） | `REAL_GAME_REPORT.md`, `gpu/s7_game*.py`, `results/game_*.json`, モデル |
| 4 | Stage6 HGBを新規映画・人手注釈（取得時）・制御イベントGTで独立評価、重要イベントと画素変化の分離、Android移植（JSON決定木/軽量推論/ONNX/小型NN蒸留/量子化）、56特徴仕様・fixture提供 | 独立評価F1 ≥ .85、重要イベントRecall ≥ .90、誤発火 ≤1/min（新規独立データ、proxyと明記） | `FRAME_SELECTION_REPORT.md`, `results/frame_*.json`, 軽量モデル・仕様 |
| 5 | CRNN改良（Conformer/CRNN+SpecAugment/Focal/背景混合/val校正/クラス別閾値/平滑化/ヒステリシス/連続窓）、AST/PANNs/CLAP等比較、frame-level蒸留・複数教師、PR曲線 | 混合Macro-F1 ≥ .70、event precision ≥ .70、recall ≥ .65、onset MAE ≤ .40s | `MULTI_SOURCE_AUDIO_REPORT.md`, `results/multi_audio_*.json`, 重み |
| 6 | DeepFilterNet/RNNoise/Demucs/faster-whisper/SenseVoice/sherpa-onnx等を同一独立テストで比較、選択式パイプライン、環境音経路維持、英語WER・中国語CER（可能なら） | SNR0 CER ≤ .18（新規FLEURS test）、環境音認識精度維持 | `ASR_REPORT.md`, `results/asr_*.json` |
| 7 | イベントグラフ・状態遷移・信頼度更新/失効・時間制約検索・意味埋め込み・GRU・Temporal Transformer・構造化ルールを比較、因果/伏線/予測修正 | 独立QAでルール/グラフが安定、ニューラル比較、未来情報不使用の検証 | `WORLD_MODEL_REPORT.md`, `results/world_model_*.json` |
| 8 | 保留判断v4（`independent_submission_v4/`）、EVENT_SCHEMAのexpires_at/provenance/type利用、future/evidence-hidden/矛盾/同名/古い状態/類似/根拠なし推測 | reject recall ≥ .80、answerable回答率 ≥ .85、検索性能維持、根拠正しさ評価 | `independent_submission_v4/`, `REJECTION_V4_REPORT.md`, `results/rejection_v4_*.json` |
| 9 | FP32/FP16/静的INT8/動的INT8/QAT/Pruning/ONNX/TFLite比較、5/10/25/50MB構成、モデルカード・fixture・期待出力・ライセンス・SHA256 | 実測サイズ・速度（Colab CPU/GPU、Android実機と区別）、再現可能fixture | `DISTILLATION_REPORT.md`, `ANDROID_MODEL_HANDOFF.md`, `results/distill_*.json`, `model_cards/` |
| 10 | 連続統合試験（実時間15/30/60分目標、オフラインreplayと区別）、遅延・欠落・キュー・RAM・誤反応・重複反応・矛盾測定 | 実時間試験を可能な範囲で実施し、オフラインと明確に区別 | `INTEGRATED_TRIAL_REPORT.md`, `results/integrated_trial_*.json` |
| 11 | 総合監査・SHA256SUMS・commit/push・最終報告 | 必須22成果物＋コード/重み/ログ/設定/テスト/モデル仕様、SHA全一致 | `FINAL_REPORT.md`, `RESEARCH_STATE.json`, `results/SHA256SUMS.txt` |

## 3. 必須成果物（22文書＋SHA256SUMS）
`RESEARCH_PLAN.md`, `PROGRESS.md`, `STAGE6_AUDIT.md`, `DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `TRACKING_REPORT.md`, `REAL_GAME_REPORT.md`, `FRAME_SELECTION_REPORT.md`, `MULTI_SOURCE_AUDIO_REPORT.md`, `ASR_REPORT.md`, `WORLD_MODEL_REPORT.md`, `REJECTION_V4_REPORT.md`, `DISTILLATION_REPORT.md`, `ANDROID_MODEL_HANDOFF.md`, `INTEGRATED_TRIAL_REPORT.md`, `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `FAILURE_ANALYSIS.md`, `REPRODUCE.md`, `CU_USAGE.md`, `RESEARCH_STATE.json`, `FINAL_REPORT.md`（+ `results/SHA256SUMS.txt`、`DATA_LEAKAGE_AUDIT.md`）。研究コード・重み・ログ・テスト・モデル仕様・fixtureも保存する。

## 4. データ規模目標（水増ししない）
- 人物追跡クロップ **20,000件以上**、独立人物ID **500以上**（MOT17 train 7シーケンス合計546 ID・112,297 GT boxes見込み。学習は11を除く471 ID・約10万boxesからサンプル）。
- 音響学習 **10,000クリップ以上**（ESC-50 fold1-2=800＋人工混合多数＋FSD50K等の追加実クリップ取得を試行。実クリップ数と人工混合物数を別集計）。
- **実ゲーム5タイトル以上**（オープンソースゲームの実画面/録画。合成・自作は含めない）。
- 実映像連続評価 **合計60分以上**（Stage6 33.07分＋新規CC映画で60分超を目標）。
- 意味的イベントQA **300問以上**（テンプレート自動生成の場合はその旨と非循環性を明記）。
- 到達できなかった目標は不足数を正直に記録し、取得データで有効な研究を継続する。

## 5. 実行順序（概略）
Phase 0→1（データ調査・取得準備）→2（追跡: T4）→3（実ゲーム: T4/取得）→5（音響: T4）→6（ASR: T4/L4）→4（画面変化: T4/CPU）→9（軽量化: T4）→10（統合: T4）→7・8（CPU+T4補助）→11（監査・commit/push）。各GPU実行は直後にdownload・検証し、定期commit/pushする。
