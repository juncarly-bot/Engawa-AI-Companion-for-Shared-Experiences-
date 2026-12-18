# Stage 6 研究計画 — Real-World Perception Learning & Domain Adaptation

## 目的
Stage5で露出した実環境の認識不足（実映像追跡 proxy-IDF1 .239〜.313、画面変化F1 .625〜.726、CLAP重複音源 top1 .4375、onset検出 .0833、Whisper-small BGM SNR0 CER .2313、保留過剰回答 .771、低次元蒸留 source CV .473）を、**公開人手GT・学習・再学習・特徴抽出・蒸留・圧縮・実データ比較**で改善する。

## 制約・運用
- 起点 `research/integrated-real-world-stage5` 最終 `6246f844a8d4f2cd05b63e2e687956ee94c67e3b` → 新規ブランチ `research/perception-stage6`。保存先 `research/real-world-cognition-lab/stage6/`。
- Android本体・main・Stage1〜5ディレクトリは変更禁止。Astra封印評価データにはアクセス禁止。`.gitattributes * -text` 維持。
- 開始残高 122.20 CU。Stage6最大消費40 CU、最低予備28 CU維持。有料API禁止。CPUで足りる処理はCPU。GPUは学習・特徴抽出・蒸留・大規模推論に使用し、**各exec直後に出力をdownload・確認**。長時間学習はcheckpoint保存。
- 生メディア（MOT17画像、映画、ESC-50音声、FLEURS音声、ゲーム画面）はリポジトリに保存せず、出典・ライセンス・SHA-256・商用可否をマニフェストに記録。利用条件が非商用限定のデータ（MOT17、ESC-50）から学習した重みは**非商用研究限定**と明記する。

## Phase 構成
| Phase | 内容 | 成果物 |
|---|---|---|
| 0 | Stage5監査（数値再現、循環性・リーク・指標妥当性）、Stage6データ/GPU計画 | `STAGE5_BASELINE_AUDIT.md`, `results/stage5_baseline_audit.json` |
| 1 | 人手GT公開データの調査・取得: MOT17（train 02/05→ReID学習、held-out 10/13→独立評価）、ESC-50公式fold、FLEURS転写、自作検証ゲーム（内部状態GT、6ジャンル）、映画3本（画面変化の比較用・代理参照明記） | `DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md` |
| 2 | 追跡再構築: MobileNetV3特徴＋ReIDヘッドを Triplet(batch-hard)/SupCon/CE で学習、color/raw/trained埋め込みで IoU/Kalman/ByteTrack風/BoT-SORT風/OC-SORT風/DeepSORT風をMOT17 held-outで比較。検出誤差と追跡誤差を分離（公開検出vsGT検出上限）。IDF1/HOTA近似/MOTA/IDSW/再登場率/ms/model容量/VRAM | `TRACKING_REPORT.md`, `gpu/s6_tracking_reid.py`, `results/tracking_metrics.json`, `results/reid_eval.json`, `results/reid_head_*.pt` |
| 3 | ゲーム画面理解: 自作検証ゲーム6ジャンル（RPG/戦略/アクション/パズル/シミュレーション/プラットフォーマー）でHUD・状態・イベントを内部状態から正解生成。未知タイトル分離。軽量CNNでHUD状態（HP/MP/score/resource/minimap等）・画面状態/イベントを学習し、古典的画素/色ベースラインと比較 | `GAME_UNDERSTANDING_REPORT.md`, `gpu/s6_game_*.py`, `results/game_*.json`, 重み |
| 4 | 画面変化・重要イベント: 実映画3本（ffmpeg参照は代理と明記）で、8×8/マルチスケール/SSIM/OpticalFlow/埋め込み差分/学習分類器/適応閾値を比較。カット検出F1・誤発火/分・フレーム選択率・API費用トレードオフ | `FRAME_SELECTION_REPORT.md`, `results/frame_selection.json` |
| 5 | 聴覚イベント: ESC-50公式fold＋人工混合（SNR -10〜20dB/clean、onset/SNR保持）で軽量CRNNをマルチラベル学習、CLAP zero-shotと比較。Macro-F1/mAP/event-F1/onset誤差/見逃し/誤検出/RTF/単発・バッチ速度。実録音（ESC-50 clean）と人工混合物を分離 | `AUDIO_EVENT_REPORT.md`, `gpu/s6_audio_event.py`, `results/audio_event_*.json`, 重み |
| 6 | 音源分離・ノイズ抑制・ASR: FLEURS＋実映画BGM混合物で、スペクトルサブトラクションと学習マスクU-Net（小規模）を学習。Whisper-small CER改善を実測、環境音(ESC-50)保持も測定。DeepFilterNet等は導入可否を記録 | `AUDIO_SEPARATION_REPORT.md`, `ASR_REPORT.md`, `gpu/s6_enhance_asr.py`, `results/enhancement_*.json`, 重み |
| 7 | 保留判断v3（別ブランチ内 `independent_submission_v3/`）: 根拠種別・有効期限/未来情報・矛盾保持・証拠不足保留・過剰保留抑制。future/nonexistent/evidence-hidden/contradictionを分離評価。封印データ不使用・封印での閾値調整禁止 | `REJECTION_CALIBRATION_REPORT.md`, `independent_submission_v3/`, `results/rejection_v3_*.json` |
| 8 | Engawa向け軽量モデル: 学習したReIDヘッド/ゲームCNN/音響CRNN/音声強調U-Netの容量・INT8/FP16・量子化・Pruning・ONNX/TFLite変換を実測。**Stage3/5由来のreaction/remember重みは凍結・本番不使用** | `DISTILLATION_REPORT.md`, `ANDROID_MODEL_HANDOFF.md`, 変換モデル |
| 9 | 統合評価: 同一実映像で5/15/30/60分の連続処理（実時間と高速オフラインを区別、60分は構成/ループの明記）、モジュール別アブレーション、Stage5同一条件比較 | `INTEGRATED_BENCHMARK.md`, `results/integrated_benchmark.json` |
| 10 | Android連携: 共通イベントJSON Schema、observed/inferred/uncertain/retracted、入力/出力/失敗例/テストフィクスチャ、検証ツール | `EVENT_SCHEMA.json`, `results/event_fixtures/*.jsonl`, `scripts/validate_events.py` |
| 11 | 総合監査・SHA256SUMS・commit/push・最終報告 | 必須24成果物 |
