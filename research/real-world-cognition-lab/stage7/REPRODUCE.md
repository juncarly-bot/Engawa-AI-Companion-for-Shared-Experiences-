# Stage 7 再現手順（REPRODUCE）

## 0. 前提
- ベース: `research/perception-stage6` 固定コミット `4ce1af3736bcb82070041771b3093e065d343c3a`。ブランチ `research/multimodal-stage7`。作業ディレクトリ `research/real-world-cognition-lab/stage7/`。
- 生メディア（MOT17画像/GT、ESC-50/FLEURS音声、映画動画、ゲーム動画）はリポジトリ外。GPUスクリプトがColab一時領域（`/content/s7_work`, `/content/s7_outputs`）へ取得する。実行後に自動破棄・非コミット。
- GPU: Google Colab T4（1セッションのみ）。Colab CLI: `wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc ...`。ローカルASCIIパス `C:\Users\junca\AppData\Local\Temp\opencode\` 経由でupload/download。PowerShellログ `*>` はUTF-16LE。
- ローカルCPU: `C:\Users\junca\AppData\Local\Temp\opencode\venv\Scripts\python.exe`（numpy, torch CPU, scikit-learn等）。
- 有料API・追加課金なし。seedは各スクリプト内（707, 808, 909, 1010, 1212等）。完全なbitwise再現はGPU/ライブラリ差で保証されない。

## 1. GPUスクリプト実行順（各 `exec` 後に成果物をdownloadし、サイズ/ロード/推論一致を確認）
| 順 | スクリプト | 内容 | 主出力（→ `results/`, `weights/`） |
|---:|---|---|---|
| 1 | `gpu/s7_tracking_stageA.py` | MOT17 snapshot（7 FRCNN seq）、ReIDクロップ22,257/427 ID、MobileNetV3-small ReID full fine-tune 30ep | `reid_stageA_metrics.json`, `s7_reid_mobilenet.pt` |
| 2 | `gpu/s7_yolo_ft_train.py` | YOLO11sをMOT17 train 6seq奇数フレーム2,162枚で6ep学習（11除外） | `yolo_ft_train_metrics.json`, `s7_yolo11s_mot17_best.pt` |
| 3 | `gpu/s7_tracking_stageB.py` | 検出器6種×追跡器、dev 10/13で閾値スイープ・選択、test 11固定評価、ReID・ギャラリー再同定 | `tracking_s7.json`, `reid_eval_s7.json`, `detector_eval_s7.json` |
| 4 | `gpu/s7_game_real.py` | Commons実オープンソースゲーム動画6本、Tesseract OCR proxyラベル、単一フレームMLP/GRU/Transformer（5/30/120s） | `game_real_metrics.json`, `game_real_ocr_samples.json`, `game_real_contact.png`, `s7_game_*.pt` |
| 5 | `gpu/s7_frame.py` | OLD映画3本・NEW映画5本（CC-BY）、80特徴、HGB v6/v7、合成イベント、JSON決定木、蒸留MLP+ONNX/INT8 | `frame_s7.json`, `frame_hgb_*.json`, `frame_fixture.json`, `frame_distill_data.npz`, `frame_mlp80*` |
| 6 | `gpu/s7_audio.py` | ESC-50 train fold1-2/val fold3/test fold4-5、AST/CLAP教師、Conformer-lite（4,200 steps）、閾値・平滑化・ヒステリシス校正、PR曲線 | `audio_s7.json`, `s7_audio_conformer.pt`, `s7_audio_conformer_last.pt`, `s7_audio_*_head.pt` |
| 7 | `gpu/s7_asr.py` → `gpu/s7_asr_addon.py` | FLEURS test 3言語×16本×4条件（clean/SNR10/5/0）。本体: Whisper-small HF（3言語）、SenseVoiceSmall funasr（3言語）、スペクトルサブ（ja_jp）、DeepFilterNet3・Demucs・faster-whisper（当環境で失敗→`errors`記録）。アドオン（同じセッション・既存`asr_s7.json`へマージ）: faster-whisper small CPU int8（ja_jp）、Demucs htdemucs vocals（ステレオ複製修正、ja_jp）、DeepFilterNet3 pip再試行 | `asr_s7.json` |
| 8 | `gpu/s7_integrated.py`（`s7_run_int_offline.py` / `s7_run_int_realtime.py` / `s7_run_parallel.py` 経由） | **7映画78.3分**タイムライン先頭15/30/60分offline（`S7_INT_ONLY=offline`）＋15分real-time（`S7_INT_ONLY=realtime`、壁時計900秒）。realtimeは`run_parallel`でASR本体と並行実行し、両ログを`/content/asr_run.log`, `/content/int_rt_run.log`へ保存。HGB JSON+Conformer+状態・記憶・反応 | `integrated_trial_s7.json`, `integrated_trial_s7_events_sample.jsonl`, `integrated_media_meta.json` |
| 9 | `gpu/s7_android.py` | FP32/動的INT8/静的INT8/FP16/QAT/Pruning/TFLite/ONNX変換、ORT CPUレイテンシ、fixture、5/10/25/50MBバンドル。frame MLP ONNXをSigmoid出力・dynamic batchで再エクスポートし`frame_s7.json`の誤パリティ値を修正 | `android_lightweight_s7.json`, `android_bundle.tar.gz` → `weights/android/`、更新`frame_mlp80.onnx/int8` |

実行例:
```powershell
Copy-Item 'gpu\s7_frame.py' 'C:\Users\junca\AppData\Local\Temp\opencode\s7_frame.py' -Force
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc upload /mnt/c/Users/junca/AppData/Local/Temp/opencode/s7_frame.py /content/s7_frame.py -s engawa-stage7-trk
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc exec -s engawa-stage7-trk -f /mnt/c/Users/junca/AppData/Local/Temp/opencode/s7_frame.py --timeout 2400 *> 'gpu\s7_frame.log'
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc download "/content/s7_outputs/frame_s7.json" "/mnt/c/Users/junca/AppData/Local/Temp/opencode/s7_frame_s7.json" -s engawa-stage7-trk
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc usage
```
`s7_integrated.py` 実行前に `/content/` へ `frame_s7.json`, `frame_hgb_stage7_features_80.json`, `frame_fixture.json`, `audio_s7.json`, `s7_audio_conformer.pt` を、`/content/s7_outputs/` へ `frame_mlp80.pt`, `frame_mlp80.onnx`, `frame_distill_data.npz` をuploadする。`s7_run_int_offline.py`（`S7_INT_ONLY=offline`）を先に実行し、`integrated_trial_s7.json`が保存された状態で `s7_run_parallel.py`（ASR本体＋`S7_INT_ONLY=realtime`を同時実行）を走らせる。`s7_integrated.py`は`/content/frame_*.json`・`/content/audio_s7.json`・`/content/s7_audio_conformer.pt`を絶対パスで読む。`s7_tracking_stageB.py` は事前に `s7_reid_mobilenet.pt`, `s7_yolo11s_mot17_best.pt` が `/content/s7_outputs/` に存在する状態で実行（Stage A/YOLO学習と同一セッション）。`s7_android.py` は `/content/s7_outputs/` に `frame_s7.json`, `frame_mlp80.pt`, `frame_mlp80.onnx`, `frame_distill_data.npz`, `s7_game_*.pt`(5), `s7_reid_mobilenet.pt`, `audio_s7.json`, `s7_audio_conformer.pt` が揃っている状態で実行（`/content/s7_asr_addon.py`は`/content/s7_work/asr/`のキャッシュwav・`bbb.wav`と`/content/s7_outputs/asr_s7.json`を読むため、ASR本体と同じVMで実行する）。

## 2. ローカルCPU実行順
```powershell
$py = 'C:\Users\junca\AppData\Local\Temp\opencode\venv\Scripts\python.exe'
& $py scripts\stage6_audit_stage7.py        # -> results/stage6_audit.json
& $py scripts\world_model_stage7.py         # -> results/world_model_s7*.json/jsonl, weights/s7_world_*.pt
& $py scripts\eval_rejection_v4.py          # -> results/rejection_v4_eval.json
& $py scripts\recover_frame_mlp_stage7.py   # -> weights/s7_frame_mlp80.pt（蒸留データから決定的に再学習）, results/frame_mlp80_recovery.json
& $py scripts\apply_android_results_stage7.py # -> results/frame_s7.jsonへAndroid最終結果・復元重みを統合（android_lightweight_s7.json, frame_mlp80_recovery.json依存）
& $py scripts\build_manifest_stage7.py      # -> DATASET_MANIFEST.json
& $py scripts\build_tables_stage7.py        # -> MODEL_COMPARISON.csv, ABLATION_RESULTS.csv（最終版）
& $py scripts\verify_deliverables_stage7.py # -> results/SHA256SUMS.txt 生成・必須成果物確認
```
`independent_submission_v4/` は標準ライブラリのみ。評価は `scripts/eval_rejection_v4.py`。

## 3. 既知の再現上の注意（Stage7で実際に起きた問題）
- **torchvision検出器重み**: MobileNet版は `COCO_V1` のみ（`COCO_V2` は存在せずAttributeError）。`s7_tracking_stageB.py`は`COCO_V1`を使用。
- **Stage7追跡スクリプトのバグ修正履歴**: (a) ReIDNetに`forward`未定義→追加、(b) 外観類似度行列の転置（`Ft@Fd.T`）、(c) `sim[~has,:]`の軸、(d) kalman_iou/ocsortで新規トラック生成漏れ、(e) ギャラリー再同定のpairインデックス。修正版がリポジトリの最終スクリプト。
- **Colab exec接続切れ**: `colab exec` が `RuntimeError: Connection was lost` を返してもJupyterカーネル/VMのファイルは残ることがある（probeで確認）。ただしカーネル状態は失われるため、長時間execは成果物を逐次 `sj()` 保存し、再実行でキャッシュを利用する設計。
- **ゲームスクリプト**: `FEAT=579`（MobileNet 576 + frame diff 3）。初回はpytesseract未導入でOCRが空になったため、`pip install pytesseract`を明示し空OCRキャッシュを無効化する修正済み。Tesseractは日本語`jpn`データ導入（Colab既存）。
- **フレームHGB JSON**: `s7_frame.py` の `export_hgb`/`json_predict` はsklearn `HistGradientBoostingClassifier._predictors` の木ノードをJSON化。初回のexportは`isnan`未定義で失敗したため、同一セッションのkernel globals（`hgb6`/`hgb7`）から修正スクリプトで再exportし、HGB6 180本・parity 8.5e-22、HGB7 220本・parity 0.0を確認。`frame_s7.json`の`export_verification`と`results/frame_hgb_stage6_features_56.json`(649,172B)が最新。`s7_integrated.py` は同じJSONを木配列化して推論し、fixtureパリティ4.8e-7を確認。
- **フレーム蒸留MLPの重み消失と復元（重要）**: 元の`gpu/s7_frame.py`実行ではMLP学習とNEW映画評価（`frame_s7.json`の`distilled_mlp_80`: NEW平均F1 .8057、閾値.38、3行の学習後ログ`MLP80 NEW`に記録）は完了したが、その後のONNX export検証で`torch.sigmoid(mcpu(...)).numpy()`が`requires_grad`エラーになり、**`torch.save(mcpu.state_dict())`の行に到達する前に例外終了**した。後から同一カーネルで走らせた`fix_frame_export.py`は`/content/s7_outputs/frame_mlp80.pt`が既存だったためそちらを優先ロードし、実学習モデルではなく未学習に近い古いチェックポイント（val F1 .035、ほぼ定数出力）を保存・fixture化してしまった（NEW映画の特徴量はカーネル内メモリのみで未保存、カーネル再起動で学習済み重みは消失）。そこで`scripts/recover_frame_mlp_stage7.py`で、保存済み蒸留データ`results/frame_distill_data.npz`（7,479行）に対し`gpu/s7_frame.py`と同一のアーキテクチャ・損失・最適化・seed 11・60エポック・batch 256をCPUで適用し、決定的に再学習して`weights/s7_frame_mlp80.pt`を復元した（2.6秒、held-out蒸留val 1,121行で F1 .814/P .906/R .739、元のNEW映画指標.806と整合）。**NEW映画での元の指標は元実行の学習済みモデルの実測値**であり、復元重みは蒸留valで検証し、ONNX/INT8/Android評価は復元重みで再実行した（`frame_s7.json`の`models.distilled_mlp_80.export_recovered`と`results/frame_mlp80_recovery.json`参照）。元のexportエラー前に書き出されたraw-logit・静的batch1の旧ONNXと、`frame_s7.json`の旧`onnx_vs_torch_max_abs_diff`=10.18（raw-logitとsigmoid済みtorchの比較による誤値）は破棄した。
- **フレーム蒸留MLP ONNX（復元後）**: `s7_android.py`が復元済み`frame_mlp80.pt`からSigmoid wrapper＋`dynamic_axes`付きbatch可変でONNX fp32を再exportし、dynamic INT8・static INT8・fp16・TFLite（fp32/dynamic INT8/full INT8）を生成、held-out蒸留val 1,121行でF1・parityを評価する。`weights/s7_frame_mlp80.onnx` / `s7_frame_mlp80_int8.onnx` と `results/android_lightweight_s7.json`の`frame_mlp_eval`が最終値。
- **Androidスクリプトのバグ修正履歴**: (1) 量子化前後のmax_abs_diffを異なる入力で比較していた→同一入力xfに対するfp32 ORT出力と比較、(2) 静的INT8のキャリブレーション入力shapeがバッチ次元欠落→`tuple(dummy.shape)`に修正、(3) frame MLP評価で`bench()`のリスト戻り値と`y[va]`全件の不整合→200行でレイテンシ計測・全1,121行でF1/parityを計算、(4) TFLite出力はraw logitのためsigmoid変換後にONNX fp32と比較、(5) 構造的プルーニングの重要度計算・重みコピーの次元取り違え→正しい`||W1[j,:]||*||W2[:,j]||`、`W2p[keep2]`等に修正、(6) プルーニング学習のlossで出力shape `(N,1)`を`squeeze(-1)`。QATはこのColab PyTorchビルドで`quantized::linear`がCPU backend未対応の`NotImplementedError`となり**未計測**（`errors`に記録）。
- **Androidパリティ比較の修正**: 当初の`s7_android.py`は量子化前後のmax_abs_diffを異なる入力（dummyとxf）で比較していたため、同一入力xfに対するfp32 ORT出力と量子化出力を比較するよう修正した。
- **音響Conformer**: 入力は16kHz 5秒（80,000サンプル）→ n_fft512/hop160/64メル→log→サンプル毎平均0・分散1→[1,1,64,501]→出力[1,125,50]。教師埋め込みはキャッシュ `emb_{ast,clap}.npz`（初回のみHFダウンロード）。学習は`esc50_emb_{ast,clap}.npz`等のキャッシュと`audio_s7.json`を逐次保存。
- **ASR**: FLEURS test tarは450MB級・各言語必要クリップのみ抽出しtar削除。`ENH_LANGS=["ja_jp"]`のため強調・選択式は日本語のみ。本体実行では (1) faster-whisper が`libcublas.so.12`欠落で失敗（CTranslate2 CUDA）、(2) `df`モジュール未導入（DeepFilterNetのpipがタイムアウト/失敗）、(3) Demucsがモノラル入力1chを渡してチャネル不一致、の3エラーが`errors`に記録された。`s7_asr_addon.py`でfaster-whisperを**CPU int8**（ja_jpのみ、約90秒/条件）へ変更、Demucsは`[1,2,T]`ステレオ複製に修正、DeepFilterNetはpip再試行（成否は`asr_s7.json`の`errors`参照）。アドオンは結果を`methods`へ追加マージし、`summary_metric_by_method_lang_cond`を再計算する。DeepFilterNetは48kHz、Demucs `htdemucs`は44.1kHz経由（リサンプル）。
- **改行コード**: テキストはLF正規化後にSHA256SUMS生成。Windowsの`write_text`既定CRLFに注意。

## 4. データ取得元（詳細は DATASET_MANIFEST.json / LICENSE_AUDIT.md）
- MOT17: HuggingFace `Lekim89/MOT17`（`train/<seq>/{img1,gt,det,seqinfo.ini}`）。非商用研究限定。
- ESC-50: `https://codeload.github.com/karoldvl/ESC-50/zip/refs/heads/master`（CC BY-NC 4.0）。
- FLEURS: `https://huggingface.co/datasets/google/fleurs/resolve/main/data/{ja_jp,en_us,cmn_hans_cn}/{test.tsv,audio/test.tar.gz}`（CC-BY-4.0）。
- 映画（軽量版を使用）: bbb `https://media.w3.org/2010/05/bunny/movie.mp4`、tos `https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov`、ed `https://archive.org/download/ElephantsDream/ed_1024_512kb.mp4`、sintel `https://archive.org/download/Sintel/sintel-2048-stereo_512kb.mp4`、spring `https://archive.org/download/spring_blenderopenmovie/Spring%20-%20Blender%20Open%20Movie%20-%20YouTube.mp4`、cosmos `https://archive.org/download/cosmos-laundromat-first-cycle.-official-blender-foundation-release./Cosmos%20Laundromat%20-%20First%20Cycle.%20Official%20Blender%20Foundation%20release..mp4`、spritefright `https://archive.org/download/sprite-fright-2021/Sprite%20Fright%20%282021%29.mp4`、agent327 `https://archive.org/download/cosmos-laundromat-first-cycle.-official-blender-foundation-release./Agent%20327_%20Operation%20Barbershop.mp4`。
- 実ゲーム動画: `gpu/s7_game_real.py` の `TITLES`（Wikimedia Commonsの各URL・ページ・ライセンス）。
- YOLO事前学習: `yolo11s.pt` / `rtdetr-l.pt`（Ultralyticsが自動取得）。ReID OSNet: `https://huggingface.co/paulosantiago/osnet_x0_25_msmt17/resolve/main/osnet_x0_25_msmt17.pt`。
- 事前学習モデル: `MIT/ast-finetuned-audioset-10-10-0.4593`, `laion/clap-htsat-unfused`, `openai/whisper-small`, `Systran/faster-whisper-small` 等（HuggingFace）。
