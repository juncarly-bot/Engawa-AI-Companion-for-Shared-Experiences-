# Stage 7 進捗ログ（PROGRESS）

対象日: 2026-12-19。ブランチ `research/multimodal-stage7`、起点 `4ce1af3736bcb82070041771b3093e065d343c3a`、保存先 `research/real-world-cognition-lab/stage7/`。時刻はローカル（JST目安）。すべてのGPU作業はT4セッション `engawa-stage7-b`（1セッション）で実行し、execごとに成果物をdownload・検証した。

## タイムライン
| 時刻 | フェーズ | 実施内容・結果 | 主成果物 |
|---|---|---|---|
| 03:05 | Phase 0 | Stage6監査（33チェック全一致）、研究計画・ライセンス・リーク監査・再現手順の初版作成 | `results/stage6_audit.json`, `STAGE6_AUDIT.md`, `RESEARCH_PLAN.md`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`, `REPRODUCE.md` |
| 03:26 | Phase 2 (ReID) | MOT17 train 6seq（11除外）GTクロップ22,257/427 ID、MobileNetV3-small full fine-tune 30ep（T4 449s）。新規11 rank1 .749/mAP .591 | `results/reid_stageA_metrics.json`, `weights/s7_reid_mobilenet.pt` |
| 03:41 | Phase 8 | 保留判断v4評価（構築dev/test各195問、封印不使用・閾値固定）。test reject micro .9858 / answerable .963 | `independent_submission_v4/`, `results/rejection_v4_eval.json` |
| 03:55 | Phase 2 (検出器) / Phase 7 | YOLO11s-MOT17-FT（6seq奇数2,162枚・6ep・T4 496s、11除外; dev F1 .769/AP50 .806）。CPU並行で世界モデル評価（dev600/test240問、未来リーク0、ルール1.0/検索.725/GRU .479/Transformer .517） | `results/yolo_ft_train_metrics.json`, `weights/s7_yolo11s_mot17_best.pt`, `results/world_model_s7*.json`, `weights/s7_world_*.pt` |
| 03:26–04:17 | Phase 2 (追跡) | StageBを5回反復（ReIDNet.forward・類似度転置・新規トラック・ギャラリーindex等のバグ修正）。検出器6種×追跡器×ReID6種をdev 10/13で選択し新規11固定評価。選択構成 test11 IDF1 .5323/IDSW36/再登場.440（目標未達） | `results/tracking_s7.json`, `reid_eval_s7.json`, `detector_eval_s7.json`, logs B〜B5 |
| 04:20–05:13 | Phase 3 | Commons実オープンソースゲーム6動画5タイトル（dev3/unseen2）、Tesseract OCR数値proxyラベル、MLP/GRU/Transformer（5/30/120s）。未見AUROC .40〜.64、OCR検出は0 A.D.で.90〜.97 | `results/game_real_metrics.json`, `game_real_ocr_samples.json`, `game_real_contact.png`, `weights/s7_game_*.pt` |
| 03:05–05:30頃 | レポート整備 | Stage6監査・追跡・実ゲーム・世界モデル・v4・ライセンス/リーク監査の各レポート作成 | 各`*_REPORT.md` |
| 05:26–05:56 | Phase 4 (画面変化) | OLD映画3本33.07分・NEW映画5本49.07分（sintel/spring/cosmos/spritefright/agent327、当初候補chargeはagent327へ差し替え）、80特徴、HGB6/HGB7、合成制御イベント60クリップ、蒸留MLP（元実行NEW F1 .8057）。HGB JSON exportの`isnan`バグ→同一カーネルのglobalsから修正export（HGB6 parity 8.5e-22/HGB7 0.0）。MLP exportは`requires_grad`例外で中断し学習済み重み未保存（後に復元、06:58参照） | `results/frame_s7.json`, `frame_hgb_*.json`, `frame_fixture.json`, `frame_distill_data.npz`, `FRAME_SELECTION_REPORT.md` |
| 06:14 | Phase 5 (音響) | ESC-50 fold1-2学習/fold3val/fold4-5test、AST/CLAP教師＋MLPヘッド、Conformer-lite 4,200step（T4 170.3s）、デコード校正・PR曲線。アンサンブル混合macro-F1 .6890（校正、目標.70未達）、event P .447/R .518/onset .454s | `results/audio_s7.json`, `weights/s7_audio_*.pt`, `MULTI_SOURCE_AUDIO_REPORT.md` |
| 06:22 | Phase 10 (offline) | 7映画78.3分タイムライン、offline 15/30/60分（`S7_INT_ONLY=offline`）。RTF .0378/.0373/.0374、HGB JSON parity 4.8e-7 | `results/integrated_trial_s7.json`, `integrated_trial_s7_events_sample.jsonl`, `integrated_media_meta.json` |
| 06:24–06:39 | Phase 6 / Phase 10 (realtime) | `s7_run_parallel.py`でASR本体＋realtime 15分を並行実行。ASR本体: Whisper-small HF/SenseVoice/スペクトルサブ（faster-whisper CUDA・DeepFilterNet・Demucs初回はエラー）。realtime 15分は壁時計900.0s・busy 5.38%・backlog .0123s・offlineとイベント完全一致 | `results/asr_s7.json`, 更新`integrated_trial_s7.json`, `INTEGRATED_TRIAL_REPORT.md` |
| 06:42–06:51 | Phase 6 (addon) | 初回addon実行は長時間化したためカーネル再起動で中断（※この時点でframeのカーネルglobalsも消失）。`s7_asr_addon.py`をja_jpのみ・既存結果スキップに修正して再実行。faster-whisper CPU int8 ja（.0823/.0960/.0948/.1347、5.9s/本）、Demucs vocals修正版（.0985/.1097/.1160/.1796、悪化）、DeepFilterNet再試行も`df`不在 | 更新`results/asr_s7.json`, `ASR_REPORT.md` |
| 06:51–06:59 | Phase 9 (Android) | `s7_android.py`を反復実行。バグ修正（parity異入力比較、静的INT8入力shape、frame MLP評価の形状、TFLite sigmoid、プルーニング次元・loss squeeze、ONNX再エクスポート）。初回Androidで蒸留MLPの重みが不良（蒸留val F1 .035）と判明 | `gpu/s7_android.py`, 初回`android_lightweight_s7.json` |
| 06:58 | Phase 4/9 (重み復元) | `scripts/recover_frame_mlp_stage7.py`で蒸留データから同一コード・seed11・60epをCPU再学習し重み復元（2.6s、蒸留val F1 .8136）。復元重みをアップロードしAndroid最終実行（06:59完了）: frame MLP fp32 .8136/動的INT8 .7748/静的INT8 0.0/プルーニング50% .7517、TFLite 3種、QATは環境エラー、全モデル量子化比較・バンドル・fixture完成 | `results/frame_mlp80_recovery.json`, `results/android_lightweight_s7.json`, `weights/android/`（43ファイル19.19MB）, 更新`frame_mlp80.*`, `DISTILLATION_REPORT.md`, `ANDROID_MODEL_HANDOFF.md`, `FAILURE_ANALYSIS.md` |
| 06:55–07:02 | 最終整備・監査 | `scripts/apply_android_results_stage7.py`で`frame_s7.json`統合、各レポート更新、`build_tables_stage7.py`/`build_manifest_stage7.py`/`verify_deliverables_stage7.py`実行、LF正規化・SHA256SUMS生成、Stage5/6の未追跡`__pycache__`削除、`colab stop`・usage確認 | `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `DATASET_MANIFEST.json`, `CU_USAGE.md`, `PROGRESS.md`, `RESEARCH_STATE.json`, `FINAL_REPORT.md`, `results/SHA256SUMS.txt` |
| 07:02以降 | Phase 11 | git add→commit→push（`research/multimodal-stage7`）、コミット後blob SHA照合、メタコミットでコミットハッシュ記録・SHA更新 | メインコミット `21087096c5904591d42eaee4fb0062733335a66d`（直後にハッシュ記録・SHA更新のメタコミット） |

## 主な失敗と是正（詳細は FAILURE_ANALYSIS.md）
- 追跡: 独立MOT17-11でIDF1 .70/再登場.60/IDSW50%減は未達（dev 10/13ではIDSW −79%/−65%）。Stage6等価ベースライン（公開FRCNN）が新規11で最良。
- 画面変化: 重要イベントrecall .4389で目標.90未達。ffmpeg proxy参照・合成イベントのみ。蒸留MLPの重み消失→蒸留データから決定的再学習で復元し、蒸留val F1 .8136で検証。
- 音響: 混合macro-F1 .6890（目標.70まで−1.1pt）、event P/R/onset未達。データは実録音800本のみ。教師→生徒のframe蒸留・融合は不採用。
- ASR: Whisper-small HF・SenseVoiceでSNR0 CER≤.18達成。強調（スペクトルサブ・Demucs）は悪化、DeepFilterNetはpip失敗、faster-whisper CUDAはライブラリ不足でCPU代替。
- 軽量化: 静的INT8はMLPでF1 0.0、QATは環境エラー、動的INT8はCPUで大きく低速化、Android実機・APK未検証。
- 統合: realtime 15分は完走・offlineと一致したが、イベント精度・誤反応率の正解評価なし、検出/追跡/ASR/ルールは未統合、矛盾検出0は単一路経路のため。

## 現在の状態
- 全必須成果物（22文書＋`results/SHA256SUMS.txt`＋`DATA_LEAKAGE_AUDIT.md`）、コード（`gpu/`, `scripts/`, `independent_submission_v4/`）、重み（`weights/`, `weights/android/`）、結果JSON、ログを作成済み。
- Colab自セッション`engawa-stage7-b`は停止済み。残高116.30 CU（消費4.70 CU、上限40・予備28遵守）。外部セッション`engawa-lv1`が残存（`CU_USAGE.md`参照）。
- コミット・push: メインコミット `21087096c5904591d42eaee4fb0062733335a66d`（158ファイル、Stage7外の変更0、SHA256SUMS 157件のコミット後blob照合一致）、直後にハッシュ記録・SHA更新のメタコミットを同一ブランチ`research/multimodal-stage7`へpush（詳細は`RESEARCH_STATE.json`・`FINAL_REPORT.md`）。
