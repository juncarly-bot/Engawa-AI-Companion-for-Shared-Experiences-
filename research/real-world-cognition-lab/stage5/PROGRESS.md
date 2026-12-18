# Stage 5 進捗ログ

- ブランチ: `research/integrated-real-world-stage5`（起点 `c40e1ae`）
- 作業ディレクトリ: `research/real-world-cognition-lab/stage5/`
- CU: 開始 122.45 CU。Stage5最終残高・消費は `CU_USAGE.md` 参照（上限25 CU、予備28 CU、有料API 0、終了時 sessions 空/Active 0/rate 0.00）。

## 完了作業
| Phase | 内容 | 主な成果物 |
|---|---|---|
| 0 | 実本730日の数値3問失敗原因（単一漢数字がbigram化で語彙重なり0）。Stage4容量.524は索引未算入（索引JSON 15,013B/コンパクト4,481B、索引込み.536/.528、10k外挿 索引約36KB/メモリ0.39MB）。低次元30特徴＋強L2でも独立ソースCV最高 .4729で目標 .70 未達→蒸留重み本番採用を**凍結**。Stage4 CU 0.13差分は二重計上と特定し1.58に整合 | `BASELINE_AUDIT.md`, `results/phase0_audit.json`, `results/phase0_lowdim_distill.json` |
| 1 | 実CC映像3本（BBB 596.4s / TOS 734.2s / ED 653.8s、計約33分）を一時取得。参照カット324（機械支援）、VAD区間189、CLAPタグ要約、YOLOS検出、ミニGT 117問（answerable 87＋reject 30=25.6%）。人手検証0（テンプレート・検証ツール提供） | `DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`, `results/mini_gt_eval.json`, `results/mini_gt_*.jsonl`, `results/annotations_review_template.csv` |
| 2 | 実映像: 画面変化F1（BBB校正→TOS/ED）global .726/.656、region .652/.625、pan .695/.663、dHash .357/.298（対照: 合成 .937）。適応選択10〜12%・precision .50〜.70・誤発火3.7〜6.5/min。実追跡proxy・YOLOSコストは `REAL_VIDEO_TRACKING_AND_SCENE_REPORT.md`。音声: VAD実映画発話率 .023/.131/.249（平均.134→ASR費−86.6%仮定）、Whisper clean/base .263・small .118→SNR0 .435/.231、CLAP重複top1 .933→.438/.325、onset検出率.083、単発56〜116ms/window、映画タグ誤り。ONNX/TFLite変換成功（1〜2.2KB）。 | `REAL_VIDEO_TRACKING_AND_SCENE_REPORT.md`, `STREAMING_AUDIO_AND_VAD_COST_REPORT.md`, `results/video_scene_metrics.json`, `results/audio_vad.json`, `results/whisper_stress.json`, `results/clap_stream.json`, `results/android_conversion.json` |
| 2-3 | 実本記憶: 更新top1 .8846/stale .0577、類似混同0、削除再出現0、保留calib/held は recall .756/1.000・answerable回答 .654/.650。VADエコーproxy: 尾3s・エコー率1.0でVAD音声反応 .17→.000、ジェスチャ.833・割り込み.000維持。v2提出物: PNG/WAV安全デコード・破損5種フォールバック、Stage2公開パイロット id-hit .875・reject recall .275、ミニGT id-hit .9655・reject .7333 | `MEMORY_UPDATE_AND_REJECTION_REPORT.md`, `AUDIOVISUAL_FUSION_AND_WORLD_MODEL_REPORT.md`, `results/memory_update_rejection_eval.json`, `results/spontaneous_echo_stress.json`, `independent_submission_v2/`, `results/independent_submission_v2_local_test.json` |
| 3-4 | Androidハイブリッド設計・制約・チェックリスト、比較表・失敗分析・最終報告・SHA・commit/push | `ANDROID_INTEGRATION_HANDOFF.md`, `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `FAILURE_ANALYSIS.md`, `RESEARCH_STATE.json`, `FINAL_REPORT.md` |

## 未実施・未達（明記）
- 独立した人手アノテーション（human_verified=0）、Astra封印評価、Android実機/エミュレータ・電池/発熱、実機VAD/AEC、実映画のセリフ書き起こしCER、意味的因果/伏線/予測の実作品人手GT。
- 実映像の特徴抽出込みIDF1/IDSWの人手GT（高信頼YOLOS+Hungarianの代理pseudo-GT）。実音声の話者交代・イベントonsetの映画GT（ESC-50構成ストリームのみ）。
- 蒸留データ拡張（500件のまま停止）、蒸留重みの本番採用（凍結）。
