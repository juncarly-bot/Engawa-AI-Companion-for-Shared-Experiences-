# 再現手順（REPRODUCE）

- 対象: `research/personality-shared-memory-lab/`（branch `research/personality-shared-memory-gpu-lab`）。
- 環境: Windows 11 + PowerShell、Python 3.15.2（CPU）、OpenJDK 17.0.20.1、WSL Ubuntu-24.04 上の `colab` CLI（`/home/sou/.local/bin/colab`、`--auth adc`）、SQLite（Python 標準）。
- 有料 API 0、A100 GPU は未使用（割当拒否）。すべて CPU で再現可能。ただし公開モデル pilot は Colab CPU VM / Hugging Face 接続が必要。

## 1. 依存関係
```powershell
python -m pip install -r requirements.txt
# 任意（意味検索ベースライン用、512MB モデルを HF から一時キャッシュへ。リポジトリには入れない）
$env:HF_HOME = "C:\Users\junca\AppData\Local\Temp\opencode\hf_cache"
python -c "from huggingface_hub import snapshot_download; snapshot_download('minishlab/potion-multilingual-128M', allow_patterns=['model.safetensors','config.json','tokenizer.json','tokenizer_config.json','modules.json','special_tokens_map.json'], local_dir=r'C:\Users\junca\AppData\Local\Temp\opencode\hf_cache\potion-multilingual-128M')"
```
- `numpy`, `scikit-learn`, `scipy` は必須。`model2vec`, `huggingface_hub` は意味検索・教師 pilot 用。ネット接続不可でもハッシュ特徴フォールバック（`--skip-model2vec`）で CPU 実験の大部分は再現可能。

## 2. 全 CPU 実験（データ生成→検索→忘却→ユーモア→内省→人格→長期→スケール→小型モデル）
```powershell
$ROOT = "C:\Users\junca\AppData\Local\Temp\opencode\psm-gpu-lab\research\personality-shared-memory-lab"
python -X utf8 "$ROOT\scripts\run_cpu_experiments.py" --scales 1000,10000,30000,100000
# 主要出力: data/synthetic/{memories.jsonl,queries.jsonl,personas.json}, results/{memory_retrieval,forgetting,consolidation,humor,inside_joke,reflection,personality,long_term,scale_benchmark,tiny_models,conversation_comparison}.json, models/exported/*
```
- 所要時間: 約 2.5–4 分（model2vec キャッシュ済み、CPU 8 コア級 Windows）。スケール 100k は FTS5 投入に約 48 秒、検索評価に約 2 分。`--skip-scale` で短縮可能。

## 3. LoCoMo 公開データ（検索のみ、CC BY-NC 4.0・研究用）
```powershell
# 一時領域にのみ取得（リポジトリには入れない）
Invoke-WebRequest "https://raw.githubusercontent.com/snap-research/LoCoMo/main/data/locomo10.json" -OutFile "C:\Users\junca\AppData\Local\Temp\opencode\psm_raw_locomo10.json"
python -X utf8 "$ROOT\scripts\eval_locomo.py"
# → results/locomo_eval.json（1,986 問、gold in corpus 1,977、evidence hit@10 .457/.350/.459）
```

## 4. 小型モデル → Java パリティ
```powershell
python -X utf8 "$ROOT\scripts\export_parity_vectors.py"
javac -encoding UTF-8 -d "$ROOT\java\classes" "$ROOT\java\TinyLinearModel.java"
foreach ($n in "humor_gate","humor_candidate","memory_reranker","reflection_selector") {
  java "-Dfile.encoding=UTF-8" -cp "$ROOT\java\classes" TinyLinearModel "$ROOT\models\exported\$n.tsv" "$ROOT\models\exported\parity_vectors.tsv"
}
# 期待: 各モデル vectors=4 fail=0、max_abs_float < 1e-4、max_abs_int8 < 1e-4
```
- `-Dfile.encoding=UTF-8` は PowerShell で引用符が必要。

## 5. 教師モデル pilot（CPU Colab・任意）
```bash
# WSL 上。15 プロンプト×2 小モデル。約 8–10 分。0 CU。
# まず colab CLI が認証済み（colab --auth adc sessions）であること。他セッションを止めない。
colab --auth adc new -s engawa-psm-cpu
# ローカルパスは WSL の /mnt/c/...。ファイルをアップロード
colab --auth adc upload /mnt/c/.../data/teacher/pilot_prompts.jsonl /content/psm_teacher/pilot_prompts.jsonl -s engawa-psm-cpu
colab --auth adc upload /mnt/c/.../data/teacher/teacher_runner_incremental.py /content/psm_teacher/teacher_runner_incremental.py -s engawa-psm-cpu
colab --auth adc upload /mnt/c/.../data/teacher/launch_teacher.py /content/psm_teacher/launch_teacher.py -s engawa-psm-cpu
colab --auth adc upload /mnt/c/.../data/teacher/status_teacher.py /content/psm_teacher/status_teacher.py -s engawa-psm-cpu
colab --auth adc exec -s engawa-psm-cpu --env PSM_MODELS=Qwen/Qwen3-0.6B,Qwen/Qwen3-1.7B --env PSM_TAG=qwen2 -f /mnt/c/.../data/teacher/launch_teacher.py
# ポーリング
colab --auth adc exec -s engawa-psm-cpu -f /mnt/c/.../data/teacher/status_teacher.py
# 完了後 download → results/teacher/qwen_qwen3_0.6b_outputs.json / qwen_qwen3_1.7b_outputs.json
colab --auth adc stop -s engawa-psm-cpu
# 協力: CPU セッション停止を確認し、Stage 9 セッションには触れない。
```
- A100 で実行する場合: `colab --auth adc new -s engawa-psm-a100 --gpu A100` の後、同じ runner に `Qwen/Qwen3-14B` 等を渡す（ただし本ラボ時点では Stage 9 L4 稼働のため `Allocation refused (precondition failed)`。`CU_USAGE.md` 参照）。
- CPU pilot 出力からの採点: `python -X utf8 scripts/score_teacher_pilot.py` → `TEACHER_MODEL_COMPARISON.csv`, `results/teacher/scored_*.json`。

## 6. ドキュメント・マニフェスト・チェックサム再生成
```powershell
python -X utf8 "$ROOT\scripts\build_reports.py"
python -X utf8 "$ROOT\scripts\build_manifests.py"
python -X utf8 "$ROOT\scripts\score_teacher_pilot.py"
# SHA256SUMS.txt はリポジトリ内の research/personality-shared-memory-lab 配下（自身を除く）を走査して生成
```
- モデル重み（model2vec, Qwen3）・生 LoCoMo データ・Hugging Face キャッシュは**リポジトリに保存しない**。再取得は上記手順/`data/DATASET_MANIFEST.json` に従う。
- 実機・有料 API・人間評価は未実施。再現してもそれらの結果は得られない。
