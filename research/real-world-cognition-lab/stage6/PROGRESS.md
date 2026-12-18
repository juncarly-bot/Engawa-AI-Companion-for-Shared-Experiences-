# Stage 6 進捗（PROGRESS）

最終更新: 2026-12-19（全Phase完了、commit/pushは `FINAL_REPORT.md` と `RESEARCH_STATE.json` 参照）。

## Phase別ステータス
| Phase | 内容 | 状態 | 主な結果・成果物 |
|---:|---|---|---|
| 0 | Stage5監査・数値再現 | **完了** | Stage5保存JSONの全数値一致（`results/stage5_baseline_audit.json`）。循環性・リーク・指標妥当性を記録（`STAGE5_BASELINE_AUDIT.md`） |
| 1 | データ・ライセンス・リーク管理 | **完了** | MOT17（人手GT、HF一時取得）、ESC-50公式fold、FLEURS 24/16、映画3本CC、自作ゲーム。生メディア非コミット。`DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md` |
| 2 | 追跡・ReID学習（MOT17 T4） | **完了（目標未達）** | 公開FRCNN検出 ByteTrack風 IDF1 **.428/.462**（目標.70未達、検出律速）。GT検出上限 IDF1 .930/.895、MOTA .9928/.9740。学習ReIDヘッドは未知IDで raw MobileNet（.462/.446）より悪化（triplet .291/.314、supcon .248/.240、ce .350/.350）。`TRACKING_REPORT.md` |
| 3 | ゲーム画面理解（自作合成6ジャンル T4） | **完了（研究試作、実ゲーム未評価）** | GameCNN 80,847パラメータ。未見2タイトルで event accuracy .9869・macro-F1 .874、danger acc .769、HP MAE 15.50。画素線形 event macro-F1 .114に大差。合成・同一レンダラ文法のため実ゲーム性能ではない。`GAME_UNDERSTANDING_REPORT.md` |
| 4 | 画面変化・フレーム選択（映画3本 T4） | **完了（参照は機械proxy）** | leave-one-film-out: HGB F1 **.9139**・precision .9099・recall .9185・選択率8.33%・誤発火0.84/min（ベースライン閾値F1 .7195）。ffmpeg scene>0.25参照で循環性注意。`FRAME_SELECTION_REPORT.md` |
| 5 | 音響イベント・重複音源（ESC-50 T4） | **完了（軽量は精度不足）** | CLAP zero-shot clean .93・混合macro-F1 .0904。CLAP＋MLPヘッド clean .9575・混合macro-F1 .5848・mAP .6898（SNR0 top1 .325）。軽量CRNN v1→v2で clean top1 .163→**.543**、混合macro-F1 .121→**.415**、イベントrecall .210→.543（precision .186、誤発火5.19/混合）、RTF .00012。`AUDIO_EVENT_REPORT.md` |
| 6 | 音声強調・ASR（FLEURS＋BBB BGM T4） | **完了（SNR0目標未達）** | Whisper-small CER: SNR10 .122・SNR5 .1445（目標.18達成）、**SNR0 .205（未達）**。学習U-NetはSNR5/0で悪化（.172/.218）、環境音CLAP保持 .92→.73（−19pt）。スペクトルサブトラクション改善なし。`AUDIO_SEPARATION_REPORT.md`, `ASR_REPORT.md` |
| 7 | 保留判断v3（ローカルCPU） | **完了（部分的改善）** | answerable性能維持（回答率 .9375、id-hit@6 .875）。矛盾保留 recall .133→**.300**。future/evidence-hidden .233のまま。`independent_submission_v3/`, `REJECTION_CALIBRATION_REPORT.md` |
| 8 | 蒸留・圧縮・ONNX/INT8・ハンドオフ | **完了** | 蒸留生徒（98,258パラメータ）: clean top1 .536→**.606**、混合mAP .361→.397、precision .159→.343、誤発火5.46→1.21/混合物だが混合macro-F1 .348→.274・event recall .475→.297に低下（トレードオフ）。ONNX/INT8は全モデル動的INT8がCPUで6.6〜11.4倍遅く不採用推奨。`DISTILLATION_REPORT.md`, `ANDROID_MODEL_HANDOFF.md` |
| 9 | 統合ベンチマーク（5/15/30/60分オフラインreplay） | **完了（オフラインreplay）** | RTF ≈ **.1302**（5/15/30/60分すべて同じ）。30分=234.42s、60分（構築ループ）=468.79s。支配的コストはフレーム選択73%。`INTEGRATED_BENCHMARK.md` |
| 10 | 共通イベントスキーマ・fixtures | **完了** | `EVENT_SCHEMA.json`、`results/event_fixtures/*.jsonl` 4種、`scripts/validate_events.py` で正常3ファイル0エラー（`results/event_schema_validation.json`） |
| 11 | 総合監査・SHA256・commit/push・最終報告 | **完了** | `results/SHA256SUMS.txt`、commit/push、`FINAL_REPORT.md`、`RESEARCH_STATE.json`。CU消費1.20/40、残高121.00、sessions空・Active 0・rate 0.00/hr |

## 未達成・未実施（要約）
- 未達: 追跡IDF1目標.70（実測最高.46）、ASR SNR0 CER目標.18（実測.205）、学習ReIDヘッドの未知ID改善、CLAP軽量端末モデル。
- 未実施: 実商用ゲーム評価、人手カットGTでの画面変化評価、実多音源同時収録GT、DeepFilterNet/Demucs等の比較、Pruning/QAT/TFLite変換（Stage6モデル）、Android実機計測、有料API比較（禁止）、Astra封印評価（アクセス禁止）。
- 研究試作/未検証: ゲームHUD CNN、フレーム選択HGB、蒸留生徒、音響CRNN v2のAndroid常駐運用。

## 生成物一覧
- 必須24成果物: `RESEARCH_PLAN.md`, `PROGRESS.md`, `STAGE5_BASELINE_AUDIT.md`, `DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`, `TRACKING_REPORT.md`, `GAME_UNDERSTANDING_REPORT.md`, `FRAME_SELECTION_REPORT.md`, `AUDIO_EVENT_REPORT.md`, `AUDIO_SEPARATION_REPORT.md`, `ASR_REPORT.md`, `REJECTION_CALIBRATION_REPORT.md`, `DISTILLATION_REPORT.md`, `INTEGRATED_BENCHMARK.md`, `ANDROID_MODEL_HANDOFF.md`, `EVENT_SCHEMA.json`, `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `CU_USAGE.md`, `FAILURE_ANALYSIS.md`, `REPRODUCE.md`, `RESEARCH_STATE.json`, `FINAL_REPORT.md`。
- コード: `gpu/s6_*.py`（学習・評価・変換）、`scripts/*.py`（CPU監査・評価・検証・ベンチ・集計・マニフェスト）、`independent_submission_v3/`（v3提出物）。
- ログ: `gpu/*.log`（Colabログ, UTF-16LE）、`results/rejection_v3.log`。生ログは実行記録として保存。
- 重み: `weights/`（22ファイル：学習重み・ONNX/INT8変換物、非商用限定を明記）。
- 結果: `results/*.json`, `*.csv`, `event_fixtures/`, `game_sample_frames.png`。
- `results/SHA256SUMS.txt`: 成果物のSHA-256（コミット前ワーキングツリー基準、全件一致検証済み）。
