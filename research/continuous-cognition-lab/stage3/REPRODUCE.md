# Stage 3 再現手順

## 0. 環境
- 研究ワークツリー: `Engawa-research-stage3`（ブランチ `research/continuous-cognition-stage3`、起点 `origin/research/continuous-cognition-stage2` = `33580f3`）。
- Python: 3.12+（実行環境は 3.15.2 の venv: Windows の `C:\Users\junca\AppData\Local\Temp\opencode\venv\Scripts\python.exe`）。必要パッケージ: numpy, scipy, scikit-learn, torch（CPU）, transformers, sentence-transformers, pillow。GPU 実行は Colab L4 + transformers。
- Stage2 資産は `research/continuous-cognition-lab/stage2/` を参照（変更しない）。`data_raw/` は Stage2 からコピーした未追跡データ（FLEURS TSV 等）。

## 1. CPU 実験（すべて `stage3/` で実行）
```
python scripts/phase0_baseline.py                  # -> results/phase0_reproduction.json
python scripts/build_dev_worlds.py                 # -> data/dev_worlds/*（合成 32作品・16ジャンル）
python scripts/run_tracking_eval.py                # -> results/tracking_eval.{json,csv}
python scripts/run_world_model_eval.py             # -> results/world_model_eval.{json,csv}
python scripts/run_visual_change_eval.py           # -> results/visual_change_eval.json
python scripts/run_audio_timing_eval.py            # -> results/audio_timing_eval.json
python scripts/run_stage3_retrieval.py             # -> results/stage3_retrieval_eval.json（M_v3・アブレーション）
python scripts/run_memory_rehydration_eval.py      # -> results/memory_rehydration_eval.{json,csv}
python scripts/run_autonomy_emotion_eval.py        # -> results/autonomy_emotion_eval.json
python scripts/prep_stage3_gpu_inputs.py           # -> data/teacher_quality_items.jsonl, data/audio_clips.json
python scripts/run_teacher_quality_distill.py      # GPU 出力が必要 -> results/teacher_quality_eval.json, results/stage3_distill_eval.json, 線形重み JSON
python scripts/run_ood_generalization.py           # -> results/ood_generalization_eval.json
python scripts/build_stage3_manifest.py            # -> DATASET_MANIFEST.json
python scripts/build_comparison_tables.py          # -> MODEL_COMPARISON.csv, ABLATION_RESULTS.csv
python scripts/test_independent_submission_local.py# -> results/independent_submission_local_test.json
```
- 実行順は上記の通り（`prep` は `build_dev_worlds` の後、`distill`/`ood`/`manifest`/`comparison` は GPU 出力取得後）。
- 結果 JSON の数値は実行ごとに完全再現する（乱数 seed 固定: dev_worlds 等）。

## 2. GPU 実験（Colab L4、1 セッションのみ、逐次実行）
- 前提: ローカル一時 ASCII パス（例 `C:\Users\junca\AppData\Local\Temp\opencode\`）にファイルをコピーしてから `colab upload`（日本語パス不可）。
```
colab --auth adc new -s engawa-stage3-l4 --gpu L4
colab --auth adc upload .../teacher_quality_items.jsonl /content/teacher_quality_items.jsonl -s engawa-stage3-l4
colab --auth adc upload .../audio_clips.json /content/audio_clips.json -s engawa-stage3-l4
colab --auth adc upload .../stage3_audio_teacher_l4.py /content/stage3_audio_teacher_l4.py -s engawa-stage3-l4
colab --auth adc upload .../stage3_teacher_labels_v2.py /content/stage3_teacher_labels_v2.py -s engawa-stage3-l4
colab --auth adc exec -s engawa-stage3-l4 -f /mnt/c/.../stage3_audio_teacher_l4.py --timeout 600
colab --auth adc download /content/stage3_outputs/stage3_audio_teacher.jsonl ...
colab --auth adc download /content/stage3_outputs/stage3_audio_teacher_metrics.json ...
colab --auth adc restart-kernel -s engawa-stage3-l4        # 前モデルの VRAM 解放（重要）
colab --auth adc exec -s engawa-stage3-l4 -f /mnt/c/.../stage3_teacher_labels_v2.py --timeout 600
colab --auth adc download /content/stage3_outputs/stage3_teacher_labels_v2.jsonl ...
colab --auth adc download /content/stage3_outputs/stage3_teacher_v2_metrics.json ...
colab --auth adc stop -s engawa-stage3-l4
colab --auth adc sessions && colab --auth adc usage
```
- 注意点:
  - 各 exec 後は必ず `gpu/outputs/` へ download・保存し、モデルが VRAM に残ったまま次のモデルをロードしない（OOM の原因）。`restart-kernel` で解放するがファイルは `/content` に残る。
  - Qwen3-VL は `device_map={"": 0}` を明示（`auto` は CPU オフロードで 16 秒/件に遅延）。
  - FLEURS 音声 WAV は IEEE float のため Python `wave` では読めない。`scipy.io.wavfile.read` を使う（`gpu/stage3_audio_teacher_l4.py` は修正済み）。
  - Colab exec が Connection lost になったら WSL 側の stale `colab exec` pid を確認・kill し、リモートカーネルがまだ動いていないか確認してから再実行。CU はセッション起動中課金され続けるため、必ず `stop` する。

## 3. 独立評価提出物の固定確認
```
cd independent_submission
python run.py < requests.jsonl > responses.jsonl
```
- 出力の SHA-256 一覧: `results/SHA256SUMS.txt`（生成コマンドは `REPRODUCE.md` 末尾の手順、または下記）。
- ハッシュ再生成例:
```
python - <<'PY'
import hashlib, pathlib
root = pathlib.Path('.')
files = sorted([p for p in root.rglob('*') if p.is_file() and '__pycache__' not in p.parts])
for p in files:
    if p.name == 'SHA256SUMS.txt': continue
    print(hashlib.sha256(p.read_bytes()).hexdigest(), p.as_posix())
PY
```
