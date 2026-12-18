# REPRODUCE — 再現手順・固定版・seed・検証

## 1. 固定バージョン
- 研究起点: `feature/perception-integration` @ `3887832f0f52fe058cc6e45840c77152f94f34a7`（研究ブランチ `research/continuous-cognition-lab`）
- ローカル: Windows 11 / Python 3.15.2 (venv) / numpy 2.5.5 / scipy 1.18.1 / scikit-learn 1.10.0 / torch 2.16.0+cpu / transformers 5.27.1 / sentence-transformers 6.3.0 / huggingface-hub 2.8.0 / tokenizers 0.23.3
- GPU: Google Colab CLI 0.8.1、NVIDIA L4 22.03 GB VRAM、Python 3.13.18、PyTorch 2.14.1+cu130（`gpu/`のログ・metrics JSON参照）
- 埋め込みモデル: `cl-nagoya/ruri-v3-30m`（Apache-2.0、37M params、256 dim、CPU）
- GPU教師: `Qwen/Qwen3-VL-8B-Instruct`（Apache-2.0、bf16）、`Qwen/Qwen2-Audio-7B-Instruct`（Apache-2.0、bf16）
- 乱数seed: 統制コーパス `[42, 101, 202, 303, 404]`、蒸留CV `[42, 101, 202, 303, 404]`、FLEURSサンプル `42`、その他は各スクリプト内に固定値を明記。
- 依存関係: `requirements.txt`（ローカルCPU評価用）

## 2. ローカルCPU評価
```powershell
cd research/continuous-cognition-lab
python -m venv .venv
.venv\Scripts\pip install -r requirements.txt
# 生データ取得（data_raw/ はGit未追跡）
python scripts\fetch_sources.py     # Tears of Steel字幕・FLEURS test.tsv・青空文庫2作を取得
python scripts\real_suites.py       # data/suites/{tos,fleurs,aozora}.json を生成（GPU観測があれば自動統合）
python scripts\run_memory_eval.py --seeds 42,101,202,303,404 --embed-model cl-nagoya/ruri-v3-30m --output controlled_memory_eval_ruri
python scripts\run_real_eval.py --suites tos,fleurs,aozora --embed-model cl-nagoya/ruri-v3-30m --output real_memory_eval_ruri
python scripts\run_forgetting_eval.py
python scripts\run_scale_bench.py
python scripts\run_autonomy_eval.py
python scripts\run_distill_eval.py
```
- 結果は `results/` に CSV/JSON で出力。
- 既存Java実装との対応: `scripts/engawa_memory.py` の `terms`, `rules_tokens`, `relevance`, `b0_score`, `BM25Index`, `normalize_bm25` は `MemoryIndex.java` / `Rules.java` / `MemoryRank.java` / `NarrativeRecall.java` を忠実に移植。既存`research/perception-lab/tests/test_baseline_parity.py` は今回実行していない（別の知覚ルールのパリティテスト）。

## 3. GPU再現（L4）
```powershell
# 実行前にCU確認（必須）
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc usage
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc sessions
# 新しいL4セッション（1台のみ）
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc new -s engawa-research-l4 --gpu L4
# スクリプトを /content へアップロード（ASCIIパス経由）
Copy-Item gpu\run_tos_l4.py C:\Users\junca\AppData\Local\Temp\opencode\run_tos_l4.py
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc upload /mnt/c/Users/junca/AppData/Local/Temp/opencode/run_tos_l4.py /content/run_tos_l4.py -s engawa-research-l4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc exec -s engawa-research-l4 -f /mnt/c/Users/junca/AppData/Local/Temp/opencode/run_tos_l4.py --timeout 600
# 結果回収
mkdir gpu\outputs
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc download /content/tos_outputs/metrics.json gpu\outputs\metrics.json -s engawa-research-l4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc download /content/tos_outputs/vision_obs.jsonl gpu\outputs\vision_obs.jsonl -s engawa-research-l4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc download /content/tos_outputs/audio_obs.jsonl gpu\outputs\audio_obs.jsonl -s engawa-research-l4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc download /content/tos_outputs/temporal_obs.jsonl gpu\outputs\temporal_obs.jsonl -s engawa-research-l4
# 教師ラベル生成（同じセッションで2本目）
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc upload .../tos_lines.json /content/tos_outputs/tos_lines.json -s engawa-research-l4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc exec -s engawa-research-l4 -f .../run_teacher_labels_l4.py --timeout 600
# 必ず停止・確認
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc stop -s engawa-research-l4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc sessions
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc usage
```
- 出力は `/content/tos_outputs/` に逐次JSONL保存。異常終了時も途中結果を回収可能。
- GPUスクリプトは `PIL.Image` を直接Qwen3-VLプロセッサへ渡す（`file://`は不可）。動画は `download.blender.org` の公式720p、ffmpegで52フレーム（15秒間隔＋重要時刻）と16kHz音声を抽出。

## 4. 成果物の検証
```powershell
Get-FileHash results\*.csv, results\*.json -Algorithm SHA256 | Out-File results\SHA256SUMS.txt
```
`results/` の生JSONには per-seed / per-query の top10 と失敗例が含まれる。`data/suites/` のSHA-256は `DATASET_AUDIT.md` に記載。
