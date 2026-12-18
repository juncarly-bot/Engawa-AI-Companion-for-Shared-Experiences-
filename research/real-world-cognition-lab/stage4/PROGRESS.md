# Stage 4 進捗ログ

- ブランチ: `research/real-world-cognition-stage4`（起点 `4d00f9d1a2c5de7ef3b4d8bbfa7a356363af548a`）
- 作業ディレクトリ: `Engawa-research-stage4/research/real-world-cognition-lab/stage4/`
- CU: 開始 124.03 → 最終 122.45（消費 1.58 CU / 上限 90 CU、予備 28 CU 確保）。最終 `sessions` 空、`usage` Active 0 / rate 0.00/hr。

## 完了した作業
| 段階 | 内容 | 成果物 |
|---|---|---|
| Phase 0 | Stage3資産・SHA・主要結果再現（M_v1 .853 / M_v3 .860 / causal .5714 / foreshadow .3333）。CRLFによるSHA不一致53件を発見し `.gitattributes * -text` 導入 | `scripts/phase0_baseline.py`, `results/phase0_baseline_audit.json`, `BASELINE_AUDIT.md` |
| Phase 1 | 実データ4ソース（FLEURS dev 実音声、ESC-50 実環境音2,000、COCO val2017 120画像、公共ドメイン小説2冊1,252チャンク）のライセンス・リーク監査、マニフェスト | `DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`, `data/*`, `data_raw/*` |
| Phase 2 | 実画像 COCO val 120枚で YOLOS-tiny / DETR-R50 実測（AP50-95 .4066 / .4974、16.7 / 80.6 ms）。実映像追跡・実ゲーム画面は未実施（Stage3合成参考を分離） | `gpu/s4_visual_gpu.py`, `results/coco_*`, `REAL_WORLD_VISUAL_REPORT.md`, `OBJECT_TRACKING_REPORT.md`, `GAME_UNDERSTANDING_REPORT.md` |
| Phase 3 | 実音声 Whisper-base CER .2626 / small .1179（FLEURS 40本）、Qwen2-Audio 10本 Jaccard .2786、ESC-50 AST .9380 / CLAP .9673 / zero-shot .9203 / log-mel .4081 | `gpu/s4_audio_gpu.py`, `gpu/s4_esc_gpu.py`, `results/whisper_*`, `qwen2_audio_s4_metrics.json`, `esc50_metrics.json`, `esc50_embeddings.npz`, `AUDIO_RECOGNITION_REPORT.md` |
| Phase 4-5 | 実AV融合・実世界モデル・伏線・予測は未実施（明記）。実本の自動接続表現因果プローブ160問で M_v3 配線確認（1.0は因果理解の証拠ではない）。Stage3合成参考を分離 | `results/causal_real_text_eval.json`, `AUDIOVISUAL_FUSION_REPORT.md`, `WORLD_MODEL_REPORT.md`, `CAUSAL_REASONING_REPORT.md`, `FORESHADOWING_REPORT.md`, `PREDICTION_REPORT.md` |
| Phase 6 | 実本1,252チャンク・121問・90/180/365/730日漸増記憶。730日 rehyd_indexed detail .942 / 数値 .893 / 順序 .857、容量比 .524（gzipアーカイブ77.6%削減）。合成5seedでも数値保持 .628→1.000、全体 detail .850 | `scripts/stage4_memory.py`, `scripts/run_memory_stage4_eval.py`, `results/memory_stage4_eval.{json,csv}`, `LONG_TERM_MEMORY_REPORT.md` |
| Phase 7 | 新規実ユーザー/実作品評価は未実施。Stage3 proxy結果とStage4実データからの設計示唆を整理 | `SPONTANEOUS_BEHAVIOR_REPORT.md` |
| Phase 8 | 教師v2 500件で特徴量578次元に改良。ランダムCV .722/.762、sourceグループCV .478/.414、OOD .16〜.63。独立ソース .70 未達のため 2,000件以上への拡張を停止。ルール一致 .616/.542 | `scripts/run_distill_stage4.py`, `results/stage4_distill_eval.json`, `results/stage4_*_linear_weights.json`, `TEACHER_QUALITY_REPORT.md`, `DISTILLATION_REPORT.md`, `OOD_EVALUATION_REPORT.md` |
| Phase 9 | 軽量線形ゲートのデスクトップCPUベンチマーク（0.067-0.070 ms/sample、INT8 314B）、モデルA/B/C分類、仮定ベースAPI費用推計（実API費用0） | `scripts/run_android_api_eval.py`, `results/android_feasibility.json`, `results/api_cost_estimate.json`, `ANDROID_FEASIBILITY_REPORT.md`, `API_COST_REPORT.md`, `ANDROID_INTEGRATION_HANDOFF.md` |
| Phase 10 | 統一比較表・アブレーション・失敗分析・独立評価引継ぎ・再現手順・最終報告 | `MODEL_COMPARISON.csv`(44行), `ABLATION_RESULTS.csv`(38行), `FAILURE_ANALYSIS.md`, `INDEPENDENT_EVALUATION_HANDOFF.md`, `REPRODUCE.md`, `CU_USAGE.md`, `RESEARCH_STATE.json`, `FINAL_REPORT.md` |

## 未実施・未達（明記）
- 実作品32以上・独立ソース32以上・統一QA1280問・長時間連続認識（10/30/60/120分）・人手注釈は未達/未実施。
- 実映像追跡・実ゲーム画面理解・実AV融合・実世界モデル・伏線・予測・実ユーザー自発行動の実作品評価は未実施。
- 画像/音声base64対応の独立評価提出物の改善は未実施（Stage3提出物維持）。
- Android実機/エミュレータ評価、ONNX/TFLite変換は未実施。
- 教師ラベル2,000件以上への拡張は独立ソース性能未達のため停止。
