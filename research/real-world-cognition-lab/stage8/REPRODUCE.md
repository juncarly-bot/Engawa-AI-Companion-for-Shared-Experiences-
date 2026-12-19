# Stage 8 再現手順（REPRODUCE）

- 作業ディレクトリ: `research/real-world-cognition-lab/stage8/`
- ブランチ: `research/active-perception-stage8`（起点 `3c7b11402918d754f870baec31c1290b8d9d4330`）
- GPU/データ実行環境: Colab CLI（WSL `Ubuntu` 上の `/home/sou/.local/bin/colab --auth adc`）、T4 セッション `engawa-s8`。ローカルは Windows + Python 3.15（numpy/pillow/requests/pyarrow 程度）で CPU 集計・監査を実行。
- 生メディアはエフェメラル VM の `/content/s8_work` のみ。リポジトリにはメタデータ・特徴量・重み・結果のみ保存。データ取得URL・ライセンス・SHA256は `DATASET_MANIFEST.json` / `results/data/`。

## 0. 前提: Colab セッションと CU 確認
```bash
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc usage
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc sessions
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc new -s engawa-s8 --gpu T4
```
（開始時: balance 112.42 CU / Active 0 / sessions 空。終了時に `colab stop -s engawa-s8` と `usage`/`sessions` 再確認。）
- **引継ぎ注記（2026-12-19 14:47–15:00 JST）**: 旧GPUセッション `engawa-s8` がカーネルOOM再起動後に停止されたため、後続作業は T4 セッション **`engawa-s8-lead`** で実施した。`s8_outputs/`・`lvb_frames`(212)・`vmme_frames`(15)・`vmme`(wav/srt)・`s8_prev/`・保存済み予測132件を移行し、新VMで `gpu/s8_restore_data.py`（映画4本・ESC-50・SenseVoiceSmall・yolo11s・pip/aptパッケージ）と `gpu/s8_restore_games.py`（ゲーム13動画、HTTP 429対策で逐次取得）を実行して復元した。Qwen3-VL-4B-Instruct は `device_map={"": "cuda"}, low_cpu_mem_usage=True` でロード（CPU RAM 8.9GBコピー＋bf16→fp16キャストのOOMを回避、VRAM 8.89GB）。
- **データ修正**: (1) LongVideoBench字幕JSONは `{"start","end","line"}` 形式のため `gpu/s8_fix_lvb_subs.py` で212/212動画の字幕を復旧（`s8_media_prep.py` の `fmt_lvb_subs` も修正済み）。(2) VMME音声タグは `gpu/s8_fix_vmme_tags.py` でフレーム出力→クリップ最大に修正（15動画）。(3) VMME fusionサブセットの実取得数は **15動画・45問**（当初計画の24動画72問から）。
- **新VM復元手順（セッション消失対策、`engawa-s8-lead` 再作成時に使用）**: `gpu/s8_restore_data.py`（映画4本・ESC-50・SenseVoiceSmall・yolo11s.pt・pip/apt、約212秒）、`gpu/s8_restore_games.py`（ゲーム逐次取得、失敗時 `s8_restore_games2.py` で480p transcodedへフォールバック）、`gpu/s8_recover_pipeline.py`（移行tarアップロード待ち→展開→固定 `media_meta.json` 適用→上記復元を1本の長寿命execで実行）。**注意**: `colab upload` は親ディレクトリを自動作成しない（事前に `mkdir -p` を exec で作る）。`colab exec -f` には必ずローカル側パス（`/mnt/c/...`）を渡す。評価予測は `backup_eval_loop.sh` で5分毎にローカルへpullし、セッション消失に備える。

## 1. Phase 0（ローカル CPU）
```powershell
python -X utf8 scripts\phase0_audit_stage8.py
```
→ `results/phase0_audit_stage8.json`（Stage7 157ファイル検証、主要指標再計算、Long-Video Lab 136ファイル検証・字幕/音響タグ効果再計算、重み復元・量子化監査）。`BASELINE_AUDIT.md` の数値はこの JSON に基づく。

## 2. Phase 1 データ取得（Colab T4 VM のネットワーク/CPU、`gpu/s8_data_prep.py`）
```bash
colab --auth adc exec -s engawa-s8 -f gpu/s8_data_prep.py --timeout 5400
```
パート: `videos`（実映像19作品: Blender 11 + Sita/Night/HGF/General/Plan9 + NASA 3）、`games`（Commons 11タイトル13動画）、`qa`（LongVideoBench val から Long-Video Lab 除外の520問・212動画、字幕 tar 展開）、`fsd`（FSD50K CC0/CC-BY 3.0 のみ 5,576 クリップを HF mirror から個別取得、SHA256記録）。
出力: `/content/s8_outputs/data_prep/{videos_meta.json, games_meta.json, qa520_manifest.json, qa520_questions.json, fsd50k_selected_manifest.csv, fsd50k_summary.json}` → ローカル `results/data/`。
- 注意: `colab exec` のクライアントが落ちてもカーネル実行は継続することがある。長時間ジョブはログを小まめに確認し、出力ファイルはジョブごとに `s8_pack_outputs.py` で tar 回収する。
- FSD50K の公式ラベル（`labels/dev.csv`, `labels/eval.csv`, `labels/vocabulary.csv`）は音響学習スクリプトが HF から取得（collection csv はラベル選択用補助）。

## 3. Stage7 参照物のアップロード（`/content/s8_prev/`）
`frame_hgb_stage7_features_80.json`, `s7_frame_mlp80.onnx`, `s7_frame_mlp80_int8.onnx`, `s7_reid_mobilenet.pt`, `s7_yolo11s_mot17_best.pt`, `s6_reid_mobilenetv3_ce_int8.onnx`, `EVENT_SCHEMA.json`, `v4_predict.py` をアップロード（Stage7 から変更なし）。

## 4. Phase 2 視覚注意・重要イベント（`gpu/s8_visual.py`、T4）
```bash
colab --auth adc exec -s engawa-s8 -f gpu/s8_visual.py --timeout 7200
```
- フィルム: 学習 bbb/tos、校正 ed、テスト NEW5（sintel/spring/cosmos/spritefright/agent327）、追加評価 sita/night/hgf（7×12秒ウィンドウ抽出）。
- 制御イベント 17種（重要8+良性9）を 1,768 クリップ生成。S7 互換プロトコルは notification/subtitle/hud_change vs pan/zoom/scroll。
- モデル: S7-HGB7 JSON（再評価）、S8-HGB（200特徴, sklearn HistGradientBoosting）、S8-CNN（差分マップCNN）、因果窓 MLP（win=8）/TCN/GRU/Transformer（教師アンサンブル蒸留）。
- 出力: `/content/s8_outputs/visual/`（`visual_results.json`, `visual_tradeoff.csv`, `visual_clips.json`, `visual_new_films_probs.npz`, `visual_eval_data.npz`, `s8_vis_*.pt`, `s8_vis_hgb.pkl/.json`, `visual_fixture.json`, `film_meta.json`）。

## 5. Phase 3 能動的知覚シミュレーション（ローカル CPU、`scripts/run_active_perception_sim.py`）
```powershell
python -X utf8 scripts\run_active_perception_sim.py
```
`results/visual/*` を読み、固定間隔 / frame-diff / AdaptiveTurbo 忠実移植 / S8-ActiveGaze を比較 → `results/active/active_perception_s8.json`, `active_policy_comparison.csv`。閾値は OLD ed クリップのみで調整。

## 6. Phase 5 音響イベント（`gpu/s8_audio.py`、T4）
```bash
colab --auth adc exec -s engawa-s8 -f gpu/s8_audio.py --timeout 7200
```
ESC-50（folds1-2/3/4-5 + seed607 混合285 + val 300）と FSD50K（dev 3,276→train 2,900/val 400, eval 2,300, eval 混合400）。AST+CLAP 埋め込み→MLPヘッド（ESC 50/FSD 200）、マルチタスク Conformer-lite 250出力を frame-level 教師蒸留 + 実録音混合で学習。閾値・デコードは val のみ、test は最終評価のみ。
出力: `/content/s8_outputs/audio/{audio_s8.json, s8_audio_student_mtl.pt, s8_audio_*_head_*.pt, audio_eval_data.npz, audio_fixture.npz, audio_probs_summary.npz}`。

## 7. Phase 5 ASR（`gpu/s8_asr.py`、T4）
```bash
colab --auth adc exec -s engawa-s8 -f gpu/s8_asr.py --timeout 7200
```
FLEURS test の Stage7 非重複 64本/言語（ja/en/zh）、clean/BBB SNR5/0/FSD 実録音ノイズ SNR0、TOS 公式英字幕 40 区間。SenseVoiceSmall（funasr）と Whisper-small（HF）。環境音保持は Stage8 音響生徒 Top1 で original vs spectral-sub を比較。
出力: `/content/s8_outputs/asr/asr_s8.json`。

## 8. Phase 4 追跡・ReID・シーングラフ（`gpu/s8_reid_train.py` → `gpu/s8_tracking.py`、T4）
```bash
colab --auth adc exec -s engawa-s8 -f gpu/s8_reid_train.py --timeout 5400
colab --auth adc exec -s engawa-s8 -f gpu/s8_tracking.py --timeout 7200
```
- ReID clean split: train 02,04,05,09 のみ、dev 10/13・test 11 未見。MOT17 は `Lekim89/MOT17` から取得。
- 検出器: public FRCNN / Stage7 YOLO11s-FT / WBF融合。S8Tracker（CMC, velocity damping, appearance association, multi-prototype ReID gallery）を dev で選択し test 11 は選択後に評価。
- シーングラフ: night/sintel/0ad_test/supertux 各90秒、YOLO11s COCO + IoU tracker → `scene_graph_events.jsonl`, `scene_graph_s8.json`, `relation_review_candidates.csv`。
- 出力: `/content/s8_outputs/reid/`, `/content/s8_outputs/tracking/`。

## 9. Phase 6/7 長編動画 QA（`gpu/s8_longvideo_prep.py` → `gpu/s8_media_prep.py` → `gpu/s8_longvideo_eval.py` → `gpu/s8_teacher_events.py`）
```bash
colab --auth adc exec -s engawa-s8-lead -f gpu/s8_longvideo_prep.py --timeout 10800   # QA-520 動画 13.98GB + VMME 15動画/45問
colab --auth adc exec -s engawa-s8-lead -f gpu/s8_media_prep.py --timeout 7200       # 64 frames/subtitles + VMME ASR/OCR/audio tags
colab --auth adc exec -s engawa-s8-lead -f gpu/s8_fix_lvb_subs.py --timeout 180      # 字幕スキーマ修正（既存メタへの適用）
colab --auth adc exec -s engawa-s8-lead -f gpu/s8_fix_vmme_tags.py --timeout 420    # VMME音声タグ修正
colab --auth adc exec -s engawa-s8-lead -f gpu/s8_longvideo_eval.py --timeout 0      # Qwen3-VL-4B fp16 (resumable)
colab --auth adc exec -s engawa-s8-lead -f gpu/s8_teacher_events.py --timeout 0      # event extraction + narrative suite
```
- `s8_longvideo_eval.py`: LVB QA-520 全問 [frames32, subs_only, frames32_subs] + 100問サブセット [frames16, frames64, frames32_time, adaptive32, question_only] + VMME fusion 8条件×45問（frames32, subs_only_ideal, frames32_subs_ideal, asr_only, frames32_subs_asr, +audio_raw, +audio_gated, +audio_random）。`S8_LV_JOBS` / `S8_LV_LIMIT` で部分実行可能。結果は `/content/s8_outputs/longvideo/eval_predictions.json` に逐次保存。モデルは `device_map={"": "cuda"}, low_cpu_mem_usage=True` でGPU直接ロード。
- `s8_teacher_events.py`: 6動画（LVB 4 + TOS + Night 0-30min）を5分チャンクで構造化イベント抽出（数値秒、max 8 events, 650 tokens）。スキーマ検証（Common Event v1投影）、根拠プロキシ、レビュー候補CSV。ナラティブ評価（AI作問16 MC+4自由記述、question_only対照）。
- ローカル集計: `python -X utf8 scripts\analyze_longvideo_s8.py` → `results/longvideo/longvideo_summary.json`。

## 10. Phase 8 Android 軽量化（`gpu/s8_android.py`、T4/Colab CPU）
```bash
colab --auth adc exec -s engawa-s8 -f gpu/s8_android.py --timeout 5400
```
ONNX FP32/FP16/動的INT8/静的INT8（QDQ, 実特徴校正）、TFLite FP32/dynamic/full INT8（視覚MLP）、50%プルーニング+fine-tune、QAT（FX-QAT試行 + STE fake-quant）。各変換で held-out タスク精度を測定。3バンドル（≤5/15/30MB）と SHA256/ライセンス/オペレータ/fixture を `/content/s8_outputs/android/` に出力。
- 実装注意（Stage8で修正済み）: `quantize_static` の引数は `calibrate_method`（`calibration_method` はTypeError）。FrameCNN の adaptive_avg_pool2d は ONNX 非対応のため固定境界 `[(0,4),(3,7)]×[(0,4),(4,8),(8,12)]` の手動平均プールに置換（PyTorchと数値一致）。可視ONNX出力はロジット、評価/ fixture は sigmoid 後確率。音響 static 校正は `[1,1,64,501]` の4D入力を16本渡す。fp16 GRU の CPU ORT 実行はネイティブクラッシュするため fp16 は変換のみ（CPU未評価）。`S8_ANDROID_ONLY=all` で全モデル再実行、`S8_ANDROID_ONLY=vis_cnn,...` で部分再実行。モデル一式は `gpu/s8_pack_android.py` で `weights/android/` に回収。

## 11. Phase 6 融合シミュレーション（`gpu/s8_fusion_sim.py`、T4/CPU）
```bash
colab --auth adc exec -s engawa-s8 -f gpu/s8_fusion_sim.py --timeout 1800
```
出力: `/content/s8_outputs/fusion/fusion_sim_s8.json`, `fusion_results.csv`。

## 12. ゲーム/UI 評価（`gpu/s8_games.py`、T4/CPU）
```bash
colab --auth adc exec -s engawa-s8 -f gpu/s8_games.py --timeout 3600
```
13動画（11タイトル）先頭90秒 1fps、Tesseract OCR 数値トークン変化 proxy に対する HGB8 zero-shot と frame-diff baseline、領域分布、レビュー候補。出力: `/content/s8_outputs/games/`。

## 13. Phase 9 統合評価（`gpu/s8_integrated.py`、T4）
```bash
colab --auth adc exec -s engawa-s8 -f gpu/s8_integrated.py --timeout 0
```
15分 Sintel / 30分 His Girl Friday 先頭 / 60分 Night of the Living Dead 先頭。制御イベント（視覚オーバーレイ・ESC音響イベント）を注入。offline と realtime（2fpsペーシング）を実行。`S8_INT_DURS=15,30,60`、`S8_INT_MODES=offline,realtime`、`S8_INT_FAST=1`（90秒スモーク）で制御。**再開可能**: 既存 `integrated_s8.json` の `runs` にあるキーはスキップするため、realtime を `S8_INT_MODES=realtime S8_INT_DURS=15`→`=30`→`=60` と分割実行し各回でローカル回収できる。出力: `/content/s8_outputs/integrated/`。
- 実装注意（Stage8で修正済み）: v4 は `modality=="text"` のイベントのみ text を読むため、統合から渡すイベントは `modality:"text"` に変換しモダリティ手がかり（`【映像】画面`, `【音声】`, `OCR` 等）を先頭付与。v4 は質問文中の数字・引用トークンが根拠テキストに全て含まれることを要求するため、スクリプト質問は分単位数字を含めない（`Subtitle? ...`, `Notification? NEW MSG`, `HUD? HP`, `Sound? <class>`）。視覚イベント評価は持続窓ベース（±1s）、strict onset 指標も併記。音響GTマッチは5秒窓・top1クラス・閾値0.475。前処理で `ANARCH/GIGALOMANIA` は 480p transcoded ゲーム動画を使用（他11本は原本）。
- 統合評価用の事前復元: `gpu/s8_restore_data.py`（映画・ESC-50・SenseVoiceSmall・yolo11s・pip/apt）と `gpu/s8_restore_games.py`（+`s8_restore_games2.py`）を先に実行する。

## 14. 出力回収・集計・検証
```bash
# ローカルから: /content/s8_outputs を tar 化してダウンロードし results/ へ展開（pull_outputs.sh）
# 集計（ローカル）
python -X utf8 scripts\build_tables_stage8.py
python -X utf8 scripts\build_manifest_stage8.py
# SHA256SUMS 生成（results と主要成果物）
```
- 各ジョブ後に `gpu/s8_pack_outputs.py` で tar 回収。重みは `weights/` に保存し、SHA256・再ロード・推論照合を実施（`results/SHA256SUMS.txt`）。
- 実行ログは `logs/`（Colab stdout/エラーログ）に保存。

## 15. 既知の注意点
- Colab の T4/L4 は割当が変わる可能性がある。CU は `colab usage` の実測差で記録（`CU_USAGE.md`）。
- `s8_media_prep.py`/ASR/統合は `funasr`, `pytesseract`, `tesseract-ocr`, `ultralytics`, `decord` を必要に応じ pip/apt で導入する（無料・公開）。
- 統合評価の入力は ffmpeg パイプのフレームと事前抽出した音声バッファ（シミュレートされたライブキャプチャ）であり、Android 実機ではない。
- 生メディア・元の Stage7 重みの一部（消失した MLP）は復元不能。Stage7 の NEW 映画 MLP 指標は元記録値のみ。
