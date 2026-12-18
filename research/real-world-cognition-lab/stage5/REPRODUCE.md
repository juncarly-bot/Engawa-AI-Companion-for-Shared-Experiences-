# Stage 5 再現手順

## 0. 環境・前提
- ワークツリー `Engawa-research-stage5`、ブランチ `research/integrated-real-world-stage5`、起点 `c40e1ae`。Stage4 の成果物・データは兄弟ディレクトリ `research/real-world-cognition-lab/stage4/` を読み取り専用参照（Stage4 は変更しない）。
- ローカル CPU: `C:\Users\junca\AppData\Local\Temp\opencode\venv\Scripts\python.exe`（Python 3.15, numpy/scipy/sklearn/torch CPU/PIL）。日本語Windowsのため `PYTHONIOENCODING=utf-8`、PowerShellログは UTF-16LE になる点に注意（Pythonで読むときは `utf-16`）。
- GPU: Colab T4（`engawa-stage5-t4`, `engawa-stage5-tr` 等）。transformers/torch/torchaudio/librosa/soundfile/scikit-learn。映像・音声は公開URLから `/content/s5_work` へ一時取得し、**生メディアはコミットしない**。

## 1. Phase 0（CPU・0 CU）
```
python scripts/phase0_audit.py                # 数値3問原因・索引込み容量・10k外挿・Stage4 CU差分 -> results/phase0_audit.json
python scripts/phase0_lowdim_distill.py       # 30次元低次元蒸留 + 強L2 -> results/phase0_lowdim_distill.json
```
- Phase 0 の乱数seed: 低次元蒸留 fold seed 42/101、source/ジャンル分割固定。教師v2ラベルは Stage3 `gpu/outputs/stage3_teacher_labels_v2.jsonl`（500件）を参照。

## 2. GPU 実映像・実音声（T4、各exec直後に必ずdownload）
- アップロード（ASCII一時パス経由）: `gpu/s5_video_gpu.py`, `gpu/s5_audio_gpu.py`, `gpu/s5_tracking_gpu.py`, `stage4/data/fleurs_whisper_40.json`, Stage3線形重みJSON 2件。
- 実行順（1セッション内でexec→即download→次のexec、を連鎖させる）:
  1. `s5_video_gpu.py`: 映画3本を `/content/s5_work/media` へ一時取得（BBB `https://media.w3.org/2010/05/bunny/movie.mp4`、TOS `https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov`、ED `https://archive.org/download/ElephantsDream/ed_1024_512kb.mp4`）。ffmpegで2fps 160×90フレーム取り出し→ scene metrics／ffmpeg参照カット／適応選択。**注意**: このスクリプトの YOLOS/CLIP追跡部分は fp16入力cast漏れで失敗するため、追跡は `s5_tracking_gpu.py` を使用。出力 `media_info.json`, `video_scene_metrics.json`, `video_scene_signals.npz` を即download。
  2. `s5_audio_gpu.py`: `/content/s5_work/media/{bbb,tos,ed}.wav`（スクリプト1がffmpegで抽出）を使用。Silero VAD（初回 `pip install silero-vad`）→ Whisper tiny/base/small clean＋実映画音声SNR混合 → ESC-50 zip一時取得＋CLAP zero-shot（単発/バッチ/重複/onset/映画タグ）→ ONNX/TFLite変換（`pip install onnx onnxruntime`、tensorflow-cpuが無ければ導入）。出力 `audio_vad.json`, `whisper_stress.json`, `clap_stream.json`, `android_conversion.json`, ONNX/TFLiteファイルを即download。**注意**: CLAP/CLIPの `get_*_features` は環境により `BaseModelOutputWithPooling` を返すため `pooler_output`/`last_hidden_state` 分岐が必要。ESC-50は48kHz入力。PowerShellの `*>` ログはUTF-16LE。
  3. `s5_tracking_gpu.py`: 新規セッションでも動くよう映画を再取得（mediaが無ければ）。YOLOS-tiny＋CLIP ViT-B/32。24フレーム/映画のCOCO外ドメイン検出挙動、45秒@4fpsの追跡proxy（IoU / Kalman+IoU / appearance / combined、高信頼YOLOS+Hungarian参照）。fp16入力cast（pixel_values）と `get_image_features` のpooler分岐、Hungarianコストの行列向き `(hc, active)` に注意。出力 `tracking_metrics.json`（media SHA-256含む）を即download、直後に `colab stop -s <session>`。

## 3. 後処理（CPU）
```
python scripts/build_mini_gt.py               # 実映像ミニGT(answerable+reject), ablation, v2 conversion, prediction proxy -> results/mini_gt_eval.json, mini_gt_*.jsonl, annotations_review_template.csv
python scripts/run_memory_update_rejection.py # 実本の更新/類似/削除/保留較正 -> results/memory_update_rejection_eval.json
python scripts/run_spontaneous_echo_stress.py # VADエコーproxy -> results/spontaneous_echo_stress.json
python scripts/test_submission_v2_local.py    # 公開Stage2パイロット+疑似reject+PNG/WAV/破損 -> results/independent_submission_v2_local_test.json
python scripts/validate_annotations.py        # 人手レビュー用テンプレート検証（human_verified=0）
python scripts/build_stage5_manifest.py       # DATASET_MANIFEST.json
python scripts/build_stage5_comparison_tables.py # MODEL_COMPARISON.csv, ABLATION_RESULTS.csv
```
- 固定seed: FLEURS選択404、ESC-50テスト選択505、重複混合606/612、ミニGTは決定的、低次元蒸留42/101、保留分割は作品固定（坊っちゃん=calib / こころ=test）。
- ハッシュ確認: `results/SHA256SUMS.txt` を `python` で全件照合（`.gitattributes * -text` により改行変換なし）。
- CU確認: `colab sessions` 空、`colab usage` Active 0 / rate 0.00/hr を最終確認（`CU_USAGE.md`）。
