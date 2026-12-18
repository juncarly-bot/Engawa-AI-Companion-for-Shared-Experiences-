# Stage 4 再現手順

## 0. 環境
- 研究ワークツリー: `Engawa-research-stage4`、ブランチ `research/real-world-cognition-stage4`、起点 `4d00f9d1a2c5de7ef3b4d8bbfa7a356363af548a`。
- ローカル Python: `C:\Users\junca\AppData\Local\Temp\opencode\venv\Scripts\python.exe`（Python 3.15, numpy/scipy/sklearn/torch CPU/transformers/pillow）。Stage3/Stage2 は兄弟ワークツリー `Engawa-research-stage3` を読み取り専用参照。
- GPU: Google Colab（T4 または L4）。transformers/torch/torchaudio/librosa/soundfile/pycocotools/sklearn。重み・音声・画像は全て公開URLから一時取得し、リポジトリには保存しない。

## 1. CPU 実験（`stage4/` で実行）
```
python scripts/phase0_baseline.py                 # Stage3監査・再現 -> results/phase0_baseline_audit.json
python scripts/prep_stage4_inputs.py              # FLEURS選択・ESC-50メタ -> data/*
python scripts/run_memory_stage4_eval.py          # 実本730日＋合成5seed -> results/memory_stage4_eval.{json,csv}
python scripts/run_causal_real_text.py            # 実本自動因果プローブ -> results/causal_real_text_eval.json
python scripts/run_distill_stage4.py              # 教師v2蒸留再解析 -> results/stage4_distill_eval.json, 線形重み
python scripts/run_android_api_eval.py            # CPUベンチ・A/B/C分類・API費用推計 -> results/android_*.json
python scripts/extract_gpu_log_metrics.py         # GPUログからWhisper/Qwenメトリクス回収 -> results/whisper_*_s4_metrics.json
python scripts/build_stage4_manifest.py           # DATASET_MANIFEST.json
python scripts/build_stage4_comparison_tables.py  # MODEL_COMPARISON.csv, ABLATION_RESULTS.csv
```
- 乱数seed: FLEURS選択 seed404（男女層化）、実本クエリ seed404、因果ペア seed404、蒸留 fold seed42/101、同期検証 seed42/101/202/303/404。

## 2. GPU 実験（Colab CLI、1セッションのみ）
- 準備: ローカル一時 ASCII パスへコピー（`C:\Users\junca\AppData\Local\Temp\opencode\`）。`colab upload` で inputs/scripts を `/content/` へ。
- 音声 L4（Whisper 40本 + Qwen2-Audio 10本 + ESC 初回）: `gpu/s4_audio_gpu.py`。**各タスク完了直後に outputs を download すること**（アイドル放置でセッション喪失・生成物消失の事故あり）。Qwen2-Audio は L4 必須（16.6GB VRAM）。`restart-kernel` か明示削除で前モデルの VRAM を解放。
- ESC-50 再評価（T4/L4）: `gpu/s4_esc_gpu.py`。ESC-50 zip を `/content/s4_work` へ取得し、log-mel/AST/CLAP 埋め込み → 線形プローブ/zero-shot/5-fold CV → `esc50_metrics.json`, `esc50_embeddings.npz`。**CLAP は 48kHz 入力、`processor(audio=...)`、`get_audio_features` の返り値の `pooler_output` 分岐に注意。**
- 視覚（T4/L4）: `gpu/s4_visual_gpu.py`。COCO val2017.zip＋annotations zip を一時取得 → 120枚選択 → YOLOS-tiny / DETR-ResNet50 → pycocotools COCOeval → `coco_*_metrics.json`。`from pycocotools.coco import COCO as COCOApi` と別名にする（グローバル変数 `COCO` パスとの衝突回避）。
- `colab exec -s <name> -f <local script path> --timeout 1800`。PowerShell の `*>` ログは UTF-16LE になるため Python で読む際は `utf-16` を使用。
- 終了: outputs download → `colab stop -s <name>` → `colab sessions` 空・`colab usage` Active 0 / rate 0.00 を確認。
- 接続が切れて CLI を kill した場合、リモートに孤立ランタイムが残る。`colab sessions` の runtime ID を `colab stop -s <endpoint>` で停止する。

## 3. 出力・ハッシュ
- 結果: `results/`（JSON/CSV/埋め込み npz/重み/log）。GPU ログ: `gpu/l4_s4_audio.log`（Whisper/Qwen/初回ESC）, `gpu/l4_s4_esc2.log`（ESC最終）, `gpu/l4_s4_visual2.log`（COCO最終）。
- ハッシュ一覧: `results/SHA256SUMS.txt`（Stage4 は `.gitattributes * -text` により改行変換なし。元の生バイトSHA256で検証可能）。
- 注意: Stage3 SHA256SUMS は元ワークツリーでは86/86一致するが、`core.autocrlf=true` のWindows新規チェックアウトでは53テキストファイルがCRLFになり生バイトハッシュが変わる（LF正規化で一致）。
