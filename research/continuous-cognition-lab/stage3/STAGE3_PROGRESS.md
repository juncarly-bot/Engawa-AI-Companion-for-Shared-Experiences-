# Stage 3 進捗ログ

- ブランチ: `research/continuous-cognition-stage3`（起点 `origin/research/continuous-cognition-stage2` = `33580f3`）
- 作業場所: `Engawa-research-stage3/research/continuous-cognition-lab/stage3/`
- CU: 開始 125.25 → 最終 124.03（消費 1.22 CU / 上限 90 CU、予備 28 CU 確保）。GPU セッション 1 回（`engawa-stage3-l4`）のみ、最終 `sessions` 空・`usage` rate 0.00/hr・Active 0。

## 完了項目（すべて実測・保存済み）
| Phase | 実施スクリプト | 主な結果・成果物 | 状態 |
|---|---|---|---|
| 0 | `scripts/phase0_baseline.py` | Stage2 資産 SHA、独立スイート 297/272/272/0、M_v1 272/272 一致、all_query .8456 再現、未取得資産記録。`results/phase0_reproduction.json` | 完了 |
| 1 | `scripts/build_dev_worlds.py` | 合成開発コーパス 32作品・16ジャンル・64セッション（visual 23,040 / audio 11,520 / AV 5,760 / events 5,760。source=synthetic_oracle, split=train_dev_synthetic_procedural）。`data/dev_worlds/` | 完了（合成のみ） |
| 2 | `scripts/run_visual_change_eval.py` | 合成 160×90 画面変化 8 seq。領域最大セル F1 .937、ローカライズ .911、適応選択 10.4% フレームで捕捉率 .829。`results/visual_change_eval.json` | 完了（合成） |
| 3 | `scripts/run_tracking_eval.py` | 合成 MOT 64 seq/15,360 frames。combined IDF1 .930/HOTA .945/IDSW 0.94/再登場 .813/混同 .034/2.36ms/frame/2.91MB。`results/tracking_eval.{json,csv}` | 完了（合成） |
| 4 | `gpu/stage3_audio_teacher_l4.py`、`scripts/run_audio_timing_eval.py` | Qwen2-Audio-7B FLEURS dev 実音声 10 本: 5.66 秒/clip、p95 8.41、14.74 tok/s、ピーク VRAM 16.5 GB、util 68.9%、bigram Jaccard .139。合成 ASR 欠落 5/15/30%、AV シフト ±0.5/1/3 秒、窓別対応率。`gpu/outputs/*`、`results/audio_timing_eval.json` | 完了 |
| 5 | `scripts/run_world_model_eval.py` | 合成潜在ルール 32×240 step。structured Brier .093/Acc .895/因果同定 .969、介入 .093/.894/.906、ルール変化 Acc .852/因果 .688/ドリフト .875、ECE .0079。`results/world_model_eval.{json,csv}` | 完了（合成） |
| 6 | `scripts/run_memory_rehydration_eval.py` | 90/180/365 日、アクティブのみ detail .530/order .333 → 再水和 .882/.830、低重要 0→.849、重要 .934、gzip でアーカイブ −90.9%・全体生比 .772、削除/再起動再出現 0。`results/memory_rehydration_eval.{json,csv}` | 完了（合成） |
| 7 | `scripts/run_autonomy_emotion_eval.py` | 即時 VAD 抑制で遅延+15%欠落時の割り込み率 .300→.000、カバー .833 維持。感情減衰 10 秒半減期で余韻 .060・相関 .514。`results/autonomy_emotion_eval.json` | 完了（proxy） |
| 8 | `gpu/stage3_teacher_labels_v2.py`、`scripts/run_teacher_quality_distill.py`、`scripts/run_ood_generalization.py` | v2 500/500 有効 JSON、1.84 秒/件（L4）。remember=true 93.0%→51.0%（共通314）。蒸留 CV・source グループ CV・INT8・SmallTransformer・OOD 交差評価。線形重み 3KB JSON。`gpu/outputs/*`、`results/teacher_quality_eval.json`、`stage3_distill_eval.json`、`ood_generalization_eval.json`、重み JSON | 完了（500件。5000-15000 未達） |
| 9 | `scripts/stage3_memory.py`、`scripts/run_stage3_retrieval.py`、`independent_submission/*`、`scripts/test_independent_submission_local.py`、`scripts/build_*` | M_v3 .860（M_v1 .853）・causal .571・foreshadow .333（探索的）。Astra 公開 interface 準拠の純標準ライブラリ提出物、ローカル 272 問変換テスト（スキーマ 1.0、id-hit@6 .966、3.96ms/問）。統一比較 70 行・アブレーション 90 行。マニフェスト・監査・全レポート | 完了（封印評価は未実施） |

## 未実施・未達（明記）
- 64 作品/32 封印/1280 問の実作品セット構築: 未達（合成 32 作品のみ）。
- Astra 独立封印評価: 未実施（提出物と引継ぎのみ）。
- 教師ラベル 5000〜15000 件拡張: 未実施（500 件で品質改善を確認し停止）。
- 人手評価（自然さ・感情・教師正解率）: 未実施。
- Android 実機評価: 未実施。
- 15000 件データ・Drive 重み: 未取得・未アクセス（Phase 0 記録）。
- 画像/音声 base64 の独立提出物内デコード: 未実装。
