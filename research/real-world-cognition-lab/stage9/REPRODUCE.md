# Stage 9 再現手順（REPRODUCE）

- 環境: Colab L4（`engawa-s9-lead`, 23,034 MiB VRAM, 12 vCPU, RAM 56.9GB, 253GB disk, Python 3.13, torch 2.14.1+cu130）。A100 は HTTP 503 で確保できず L4 を使用。Apple/Android実機は未使用。
- ブランチ: `research/stage9-integrated-perception`（起点 `origin/main` 4a61653、Stage 8 最終 `7b54684`）。Stage 9 ディレクトリ: `research/real-world-cognition-lab/stage9/`。
- Colab CLI（WSL Ubuntu）: `colab --auth adc new -s engawa-s9-lead --gpu L4` / `exec -f <WSLパス> --timeout 0 --env ...` / `download`。非ASCII宛先は `/tmp` 経由で `cp`。長時間 exec は client が切断されても VM カーネル側で継続し得るため、出力はファイルへ逐次書き出し、ローカルへ Pull する。

## 1. 入力とセットアップ
1. Stage 9 リポジトリの `inputs/` を tar 化して `/content/s9_inputs.tar.gz` にアップロードし `/content` で展開（展開後 `/content/s9_inputs/{videos_meta.json, fsd50k_selected_manifest.csv, baseline_stage8/*, weights_baseline_s8/*}` になる。tar は `s9_inputs` ディレクトリ名で作ること）。
2. コードを `/content/s9_code/` へアップロード（`gpu/s9_common.py`, `s9_s8_compat.py`, `s9_setup*.py`, `s9_phase*.py`）。`docs/v4_predict.py` は `/content/s9_inputs/v4_predict.py`。ゲーム評価用 `inputs/games_s9_frames.npz` を `/content/s9_inputs/` へ、Stage 8 `audio_eval_data.npz` を `/content/s9_inputs/` へ。
3. `gpu/s9_setup.py` → パッケージ導入、映画10本（SHA256検証: bbb/ed/tos/sintel/spring/cosmos/spritefright/agent327/night/hgf）、ESC-50、FSD50K CC0/CC-BY サブセット 5,576クリップ。night/hgf が stall した場合は `gpu/s9_setup_resume.py`（HTTP Range 再開）と `gpu/s9_fsd_retry.py`（欠落クリップ再取得）を実行。最終状態は ESC 2,000 wav / FSD 5,576 wav / 10 films。
4. `gpu/s9_phase0.py` → `results/phase0/phase0_audit_hgb8.json`。`gpu/s9_phase0b.py` → `fixtures/s9_visual_fixture_full.npz`（生 uint8 フレーム + 完全精度特徴量 + 期待値）と `results/phase0/phase0_fullfixture_verification.json`（reload_recompute_max_abs_diff=0.0）。

## 2. 各 Phase の実行
- **Phase 3 視覚**: `gpu/s9_phase3.py`（環境変数なし）。train bbb/tos/ed 935クリップ、val 748、test Sintel S8/S9/hard 各204、domain night/hgf は後日 `gpu/s9_phase3_games_domain.py` で評価。ベースライン S8-CNN/HGB8、S9-CNN(8 epoch, AdamW 2e-3)、HN 4 epoch、MobileNet 5 epoch、DINOv2-small 蒸留 4 epoch。出力 `results/phase3/visual_s9_results.json`, `visual_s9_baselines.json`, `visual_s9_sintel_preds.npz`, `weights/phase3/s9_vis_{cnn,cnn_hn,mobilenet,cnn_distill}.pt`、教師比較用サブセット `/content/s9_work/s9_teacher_visual_{subset,val}.npz`。
  - `gpu/s9_phase3_games_domain.py` → 実ゲーム13本1,050フレームの OCR-numeric 変化 proxy（人手GTではない）と night/hgf S8スタイル注入238クリップのドメイン評価。出力 `results/phase3/visual_s9_games_domain.json`。
- **Phase 4 音響**: `gpu/s9_phase4_audio.py`。ESC-50（folds1-2 train, fold3 val, folds4-5 test, seed607 test mix 285）、FSD50K（dev 400 val / 残 train、eval 2,300 test、mix 400）。AST/CLAP 埋め込み→MLPヘッド（教師再現・蒸留）、Conformer-lite 250クラス（8,000 steps, mixup p=.3, FSD背景混合 p=.35, SpecAugment/noise, teacher soft loss）→評価。出力 `results/phase4/audio_s9.json`, `weights/phase4/s9_audio_student_improved.pt`。`gpu/s9_phase4_vad.py` → `results/phase4/vad_s9.json`（Silero VAD、FSD speech + ESC bg 合成、閾値0.5）。
- **Phase 2 教師比較（視覚）**: `gpu/s9_phase2_teachers.py`（Phase 3 の教師サブセット使用）。CLIP ViT-B/32, SigLIP-base, DINOv2-small, VideoMAE-base のフレーム/2区間埋め込み変化検出、Qwen3-VL-4B/2B, Qwen2.5-VL-3B の VLM 判定（51クリップ、4フレーム、JSON出力）。出力 `results/phase2/teachers_visual_s9.json`。音響教師は Phase 4 の `audio_s9.json` に含まれる。
- **Phase 7 長期叙事・教師イベント**: `gpu/s9_phase7_teacher_events.py`（Qwen3-VL-4B fp16, Sintel 15min 3チャンク + Night 60min 12チャンク、5分毎最大8イベント、フレームのみ）→ `results/phase7/teacher_events_s9.jsonl` / `teacher_events_s9_summary.json`。ローカル `python scripts/s9_narrative_eval.py` → `results/phase7/narrative_s9.json`（60s/15/30/60分窓、未来情報マスク、v4/det reasoner）。
- **Phase 5/6/8/10 統合・融合・ゲート**: `gpu/s9_integrated.py`（`--env S9_INT_DURS=15,30,60`、`S9_VIS_WEIGHT=/content/s9_outputs/phase3/s9_vis_cnn.pt`、`S9_VIS_MODEL_NAME=s9_cnn`、`S9_AUD_WEIGHT=/content/s9_outputs/phase4/s9_audio_student_improved.pt`）。Sintel 15分/HGF 30分/Night 60分、Stage 8 と同じ注入スケジュール・質問。出力 `results/integrated/integrated_s9.json`, `detail_*_offline.json`, `events_*_offline.jsonl`。
  - ローカル解析（CPU）: `python scripts/s9_fusion_compiler.py` → `results/phase6/fusion_compiler_s9.{json,csv}`。`python scripts/s9_async_sim.py` → `results/phase5/async_scheduler_s9.json`。`python scripts/s9_speech_gate_eval.py` → `results/phase8/speech_gate_s9.json`。`python scripts/s9_final_eval.py` → `results/phase10/final_eval_s9.json`。
- **Phase 9 Android proxy**: `gpu/s9_phase9_android.py`（S9-CNN 4.09? `s9_vis_cnn*.pt`, MobileNet, 音響生徒を ONNX FP32/FP16/dynINT8/staticINT8(QDQ) 変換、Colab VM CPU でレイテンシ/パリティ/サブセット精度）。出力 `results/phase9/android_s9.json` と `phase9/models/`（重みは研究用・非配布方針に従い必要なもののみ保存）。
- **集計・検証**: `python scripts/s9_build_tables.py` → `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`。`python -m unittest discover -s tests -p "test_*.py"`。`python scripts/verify_deliverables_stage9.py` → `results/SHA256SUMS.txt`（`--check` で検証）。`python scripts/s9_final_eval.py` は結果回収後に再実行。

## 3. 固定評価・注意
- 映画フレーム・音響イベント・字幕は **制御注入による合成GT** であり人手自然イベントGTではない。ゲームUIは Stage 8 と同じ OCR 数値トークン変化 proxy。教師イベント（Qwen3-VL-4B）はモデル出力であり GT ではない。
- Phase 3/4 の val（spring/cosmos/spritefright/agent327、ESC fold3、FSD dev 400）のみで閾値・温度を選択し、test（Sintel、ESC fold4-5 mix seed607、FSD eval 2,300）は最終評価にのみ使用。DINOv2 蒸留は train 映画の陰性フレームのみを教師対象とし val/test を使わない。
- Stage 9 の目標判定は `results/phase10/final_eval_s9.json` に集約。未達・未実施（実機、未知ゲームUI、台湾華語ASR新規評価、など）を明記。
