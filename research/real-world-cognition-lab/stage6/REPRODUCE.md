# Stage 6 再現手順（REPRODUCE）

## 0. 前提
- ベースコミット: `research/integrated-real-world-stage5` 最終 `6246f844a8d4f2cd05b63e2e687956ee94c67e3b`。ブランチ `research/perception-stage6`。
- 作業ディレクトリ: `research/real-world-cognition-lab/stage6/`（本ディレクトリ）。生メディア（MOT17/ESC-50/FLEURS/映画）は**リポジトリに含まれない**ため、各GPUスクリプトがColab上で一時取得する（`/content/s6_work` 等）。実行後に自動削除/破棄され、コミットされない。
- ローカルCPU用: Python venv（numpy, scikit-learn等）。本Stage6のCPUスクリプト実行先: `C:\Users\junca\AppData\Local\Temp\opencode\venv\Scripts\python.exe`（環境により読み替え）。
- GPU: Google Colab T4（Colab CLI: `wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc ...`）。有料API・追加課金なし。
- Colab CLIの制約: アップロード/ダウンロードはローカルASCIIパス `C:\Users\junca\AppData\Local\Temp\opencode\` 経由。PowerShellのログリダイレクト（`*>`）はUTF-16LE。各 `exec` 後は必ず出力をdownloadし、`stop` 後に `usage`/`sessions` を確認。
- 乱数seed: tracking=606系、audio event test mixtures=607、CLAP train mixtures=909、distillation train mixtures=910、student=611、game=606/100+idx。完全なbitwise再現はGPU/ライブラリ版差で保証されない（数値は数%変動し得る）。

## 1. 実行順序（GPU: T4）
各スクリプトは `/content/s6_outputs/` に成果物を保存し、`FINAL_*=...` を出力する。

| 順 | スクリプト | 概要 | 主な出力（→ `results/` / `weights/`） |
|---:|---|---|---|
| 1 | `gpu/s6_tracking_reid.py` | MOT17（HF `Lekim89/MOT17`）train 02/05 でReID学習、held-out 10/13 で追跡・ReID評価。公開FRCNN検出とGT検出上限 | `tracking_metrics_mot17.json`, `reid_eval.json`, `s6_reid_head_{triplet,supcon,ce}.pt` |
| 2 | `gpu/s6_audio_event.py` | ESC-50 fold1-3学習/fold4-5評価、CRNN v1＋CLAP zero-shot、人工混合285本 | `audio_event_metrics_v1.json`, `s6_audio_crnn_v1.pt`（v1は学習途中の履歴版） |
| 3 | `gpu/s6_audio_event2.py`（要 `prev_audio_event_metrics.json` アップロード） | CRNN v2（2,200ステップ）＋CLAP MLP/線形ヘッド学習、ONNX/INT8出力 | `audio_event_metrics_v2.json`, `s6_audio_crnn_v2.pt/.onnx/_int8.onnx`, `s6_clap_linear_head.pt` |
| 4 | `gpu/s6_enhance_asr.py`＋`research/real-world-cognition-lab/stage4/data/fleurs_whisper_40.json` | FLEURS 24/16クリップ分割＋BBB BGMでU-Net音声強調学習、Whisper small/base CER、ESC-50環境音保持 | `enhancement_asr_metrics.json`, `s6_speech_unet.pt` |
| 5 | `gpu/s6_game.py` | 自作合成ゲーム6タイトル（学習4/未見2）でHUD CNN学習・評価・古典比較 | `game_metrics.json`, `s6_game_hud_cnn.pt`, `game_sample_frames.png` |
| 6 | `gpu/s6_export_game.py`（`/content/game_hud_cnn.pt` にアップロード） | HUD CNNのONNX/動的INT8書き出し・CPUレイテンシ | `game_export.json`, `s6_game_hud_cnn.onnx`, `_int8.onnx` |
| 7 | `gpu/s6_frame.py` | 映画3本（BBB/ToS/ED）2fps特徴抽出、ffmpeg scene参照、leave-one-film-outでHGB/LogReg評価 | `frame_selection.json` |
| 8 | `gpu/s6_export_reid.py`（ReIDヘッド3つを `/content/` にアップロード） | MobileNetV3-small＋ReIDヘッドのONNX/INT8書き出し | `reid_export.json`, `s6_reid_mobilenetv3_{triplet,supcon,ce}{,_int8}.onnx` |
| 9 | `gpu/s6_distill_audio.py` | CLAP＋MLP教師→軽量CRNN生徒の蒸留（hard-only vs distill）、folds4-5評価、ONNX出力 | `audio_distill_metrics.json`, `audio_student_{hard,distill}.pt`, `audio_student_distilled{,_int8}.onnx` |

Colab CLI実行例（1スクリプト）:
```powershell
Copy-Item 'gpu\s6_frame.py' 'C:\Users\junca\AppData\Local\Temp\opencode\s6_frame.py' -Force
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc new -s engawa-stage6-x --gpu T4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc upload /mnt/c/Users/junca/AppData/Local/Temp/opencode/s6_frame.py /content/s6_frame.py -s engawa-stage6-x
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc exec -s engawa-stage6-x -f /mnt/c/Users/junca/AppData/Local/Temp/opencode/s6_frame.py --timeout 1800 *> 'gpu\s6_frame.log'
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc download "/content/s6_outputs/frame_selection.json" "/mnt/c/Users/junca/AppData/Local/Temp/opencode/s6_frame_selection.json" -s engawa-stage6-x
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc stop -s engawa-stage6-x
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc usage
```
その後、必要なJSON/重みを `results/`・`weights/` へコピーする。

## 2. 実行順序（CPU: ローカル）
```powershell
$py = 'C:\Users\junca\AppData\Local\Temp\opencode\venv\Scripts\python.exe'
& $py scripts\stage5_baseline_audit.py        # -> results/stage5_baseline_audit.json
& $py scripts\eval_rejection_v3.py            # -> results/rejection_v3_eval.json
& $py scripts\validate_events.py              # -> results/event_schema_validation.json
& $py scripts\run_integrated_benchmark.py     # -> results/integrated_benchmark.json
& $py scripts\build_comparison_tables_stage6.py  # -> MODEL_COMPARISON.csv, ABLATION_RESULTS.csv
& $py scripts\build_manifest_stage6.py        # -> DATASET_MANIFEST.json
```
`independent_submission_v3/` は構成ファイル＋純Python（標準ライブラリのみ）で、外部依存なし。`results/event_fixtures/*.jsonl` は `EVENT_SCHEMA.json` 準拠の入出力・失敗例fixture。

## 3. 既知の再現上の注意（Stage6で実際に起きた問題）
- **ONNX export**: PyTorch 2.9では既定のdynamo exporterが `onnxscript` を要求し、未導入だと `ModuleNotFoundError: No module named 'onnxscript'`。`s6_export_game.py` と `s6_distill_audio.py` は `onnx`, `onnxruntime`, `onnxscript` をpip導入し、`dynamo=False`（対応時）で回避。`s6_game.py` 内蔵exportは失敗したため重み保存後に別スクリプトで再exportした。
- **動的INT8**: `quantize_dynamic(..., QuantType.QInt8)` はGRU/Conv系でCPU推論が大幅に遅くなる（CRNN 7.15→46.99ms、ReID 0.75→8.57ms）。サイズだけを目的にする場合はfp16/ONNX fp32を推奨。
- **デバイス不一致**: `s6_frame.py` の初期版は `frame_embeddings` でCPUテンソルとCUDA正規化定数を演算して失敗→ `.to(device)` を追加して修正済み（本リポジトリのスクリプトは修正版）。
- **istft次元**: `s6_enhance_asr.py` は初期版でU-Net出力のチャネル次元をsqueezeせず失敗→ `squeeze(1)` を追加済み。
- **音響イベントのフレーム数**: CRNN出力は25fps=125フレーム。ラベル生成・評価も `FPS_OUT=125/5.0` に統一済み。
- **ファイル名不一致**: v2 CLAP MLPヘッドは `/content/s6_outputs/clap_mlp_head.pt` に保存されたが、ダウンロード指定を `clap_head_mlp.pt` と誤記したため重みファイル未回収（指標は `audio_event_metrics_v2.json` に記録）。再現時は正しいファイル名で取得すること。
- **改行コード**: テキストはLFで統一し、`results/SHA256SUMS.txt` はワーキングツリーとコミット後blobの両方で検証すること。
- **タイミング値**: レイテンシ・VRAM・CUはColab T4/VMの実測であり、再実行時は変動する。CU残量・GPU消費は `CU_USAGE.md` 参照。

## 4. データ取得元
- MOT17: HuggingFace `Lekim89/MOT17`（`train/MOT17-{02,05,10,13}-FRCNN/{img1,gt,det}`）。非商用研究限定。
- ESC-50: `https://codeload.github.com/karoldvl/ESC-50/zip/refs/heads/master`（CC BY-NC 4.0）。
- FLEURS ja_jp dev: Stage4の記述子JSON（`stage4/data/fleurs_whisper_40.json`）に従い音声取得（CC-BY-4.0）。
- 映画: Big Buck Bunny `https://media.w3.org/2010/05/bunny/movie.mp4`（CC-BY-3.0）、Tears of Steel `https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov`（CC-BY-3.0）、Elephants Dream（CC-BY-2.5）。詳細URLは `gpu/s6_frame.py` の `FILMS` 定義。
- ゲーム: 追加データ不要（`s6_game.py` が自己生成）。
