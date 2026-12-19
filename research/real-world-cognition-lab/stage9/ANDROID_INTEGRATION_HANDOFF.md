# Stage 9 Android 統合ハンドオフ（ANDROID_INTEGRATION_HANDOFF）

- 目的: Stage 9 の採用候補モデルを Android（Motorola edge 40 クラス想定）へ渡すための変換・計測・フォールバック仕様。**実機（Android）・APK・NNAPI/XNNPACK・発熱/RAM は一切未検証**。以下の CPU 数値はすべて **Colab L4 VM の CPU（ONNX Runtime CPU EP, intra_threads=4）** の proxy であり、端末性能ではない。
- 参照: 既存 Android 統合仕様 `engawa/STAGE8_ANDROID_INTEGRATION_SPEC.md`（71f58df）と Stage 8 ハンドオフ `ANDROID_MODEL_HANDOFF.md` を継承。実装変更は行っていない。

## 1. 変換モデルと計測結果（`results/phase9/android_s9.json`）
入力: S9-CNN/S9-MobileNet はフレーム 160×90 RGB の 7ch/4ch テンソル、音響生徒は log-mel `[1,1,64,501]`（16kHz, n_fft 512, hop 160, n_mels 64, fmin40/fmax8000, 平均0分散1正規化）。ONNX opset 17、出力はロジット（評価時 sigmoid）。静的INT8は QDQ（QUInt8 活性・QInt8 重み、MinMax、実特徴校正）、動的INT8は ORT `quantize_dynamic`。

| モデル（params） | 変種 | バイト数 | 相対サイズ | CPU レイテンシ（mean/p95 ms） | ONNX–PyTorch parity（max abs diff） | サブセット精度 |
|---|---|---:|---:|---|---:|---|
| **S9-CNN (482,329)** 7ch 90×160 | FP32 | 1,943,040 | 1.00× | 0.819 / 0.836（/frame） | .001055 | 102クリップ: P 1.0 / R .9792 / F1 **.9895** / AUROC **.9938** |
| | FP16（変換のみ） | 989,318 | 0.51× | 未評価 | — | — |
| | dynamic INT8 | 524,781 | 0.27× | **6.818 / 10.378**（FP32の8.3倍遅い） | **.1921** | P1.0 / R.9792 / F1 .9895 / AUROC .9938（閾値判定は不変だが出力誤差大） |
| | static INT8 QDQ（80フレーム校正） | 533,908 | 0.27× | 0.974 / 1.011 | .1391 | P .9792 / R .9792 / F1 .9792 / AUROC .9946 |
| S9-MobileNet (1,519,025) 4ch | FP32 | 6,085,714 | 1.00× | 0.930 / 0.950（/frame） | .009171 | P1.0 / R .9167 / AUROC .9996 |
| | FP16 | 3,071,120 | 0.50× | 未評価 | — | — |
| | dynamic INT8 | 1,691,188 | 0.28× | 10.257 / 10.317 | .9999 | **R .4167（劣化）** / AUROC .9606 |
| | static INT8 QDQ | 1,719,305 | 0.28× | 1.198 / 1.226 | 1.0000 | **R .1042 / AUROC .8362（破綻）** |
| **S9-Audio Conformer-lite (597,706)** | FP32 | 2,425,964 | 1.00× | 3.963 / 5.181（/5秒窓） | .000196 | ESC mix-subset(90) top1 .3444 / macroF1@.5 .4012、FSD subset(160) macroF1@.5 .0102 |
| | FP16 | 1,249,805 | 0.52× | 未評価 | — | — |
| | dynamic INT8 | 736,804 | 0.30× | 16.989 / 17.176 | **.8944** | **top1 0.0 / F1 0.0（破綻）** |
| | static INT8 QDQ（fixture+ノイズ16本校正） | 785,302 | 0.32× | 3.297 / 4.173 | **.8848** | **top1 0.0 / F1 0.0（破綻）** |

- 注: 音響タスク数値は Stage 8 の `audio_eval_data.npz` サブセット（ESC 混合メル90、FSDメル160）に対する**簡易比較**であり、Phase 4 のフルテスト macro-F1（ESC mix .4595、FSD .2552）とは評価集合・閾値が異なる。重要比較は **FP32 と量子化変種の相対劣化**。
- **FP16 は変換のみ**（CPU ORT での実行は Stage 8 でネイティブクラッシュ実績があるため未実行）。
- 校正ランク不一致（visual calib 3D、audio calib 3D）は校正入力を `[1,C,H,W]`/`[1,1,64,501]` に修正して再実行し static INT8 生成に成功。それでも audio static/dynamic は出力破綻（Conformer の MHA/Conv 量子化、校正不足）。Stage 8 の旧 student では static INT8 が動作したため、**モデル更新時は必ず変換後パリティとタスク精度を再測定する**（Stage 9 の教訓）。

## 2. 推奨構成（段階的）
1. **視覚**: `S9-CNN FP32 ONNX`（1.94MB, 0.82ms/frame CPU）を第一候補。サイズを優先するなら `static INT8 QDQ`（534KB, 0.97ms, サブセット F1 .9792・AUROC .9946）を**実機パリティ確認後に**採用。動的INT8は遅く parity も悪いので不採用。MobileNet は FP32 のみ候補（精度は高いが 3.15倍サイズ・3倍パラメータで既定は S9-CNN）。FP16 は実機 GPU/NPU 検証時のみ。
2. **音響**: **FP32 のみ**（2.43MB, 3.96ms/5秒窓）。量子化変種は破綻するため不採用。イベント閾値は Phase 4 の **.325 をそのまま使わない**（統合で誤発火 23/min）。クラス別閾値+ヒステリシス+背景校正を再設計するまで音響イベントは confidence 低め・世界モデル入力はゲート付きに限定。
3. **音声認識/OCR**: 既存 Stage 8 経路（SenseVoiceSmall / Tesseract）を継続。Android では sherpa-onnx / RapidOCR 等の ONNX 経路を候補（未検証）。Google 系（ML Kit / SpeechRecognizer）と重複させず、**S9-CNN は既存 Stage 8 視覚イベント検出（S8-CNN/HGB8）を置換**、音響生徒は新規経路（重複なし）。
4. **SpontaneousSpeechGate**: 627 パラメータの数値 MLP（既存 Java 実装・commit 5f7cd87）。**LEGACY デフォルト・SHADOW で記録のみ**を維持。DISTILLED は Phase 13 認知特徴（OCC/expectation/foreshadow/etc）と `user_speaking`/`scene_transition` を実測接続するまで有効化しない（Stage 9 写像評価で important SPEAK 率 0.0）。`evidence_duplicate`・`budget_ok`・`user_speaking` の fail-closed guard は維持。
5. **RuntimeBudget 配置案**: 既存 `RuntimeBudget` に S9-CNN（フレームスレッド、0.82ms proxy、閾値0.30）、音響生徒（2.5秒毎ワーカー、4ms proxy）、OCR/ASR（非同期・bounded queue、stale drop）を登録。`audio_available=0` や timeout 時は `audio_cue_conf=0`・`audio_available=0` として欠落を明示。SILENT_EMBODIED の事前フィルタ（min 20s / 同一ヒント 60s / 4.2s cooldown）は維持。

## 3. 統合負荷の見積り（proxy）
- モデルファイル合計（S9-CNN fp32 1.94MB + 音響 fp32 2.43MB + gate JSON 数KB）= **約 4.4MB**。MobileNet を加えると約 10.5MB（Stage 8 の ultra 5MB 予算には S9-CNN+audio+gate で収まるが、TFLite/Java ラッパを含めると 5MB 超の可能性）。Stage 8 の 3 バンドル思想（≤5/15/30MB）は踏襲可能。
- レイテンシ: S9-CNN 0.82ms/frame（2fpsで0.16% duty）、音響 3.96ms/2.5s（0.16% duty）。**OCR（Colab VM CPU で平均178–265ms/8s）と ASR（SenseVoice L4 GPU 85ms/10s、端末CPUではより重い）が依然ボトルネック**。Stage 9 の非同期有界キューではシミュレーション上フレームドロップ 0%（ただし Android 実測ではない）。
- メモリ: 統合 L4 プロセスで RSS ピーク 10.4GB / VRAM ピーク 23.29GB（SenseVoice/funasr含む）。これは端末 RAM の代理にならない。Android では TFLite/ONNX のモデル別ロード＋解放、画像バッファ再利用、ワーカー数を 1–2 に制限し、RSS 200–400MB 級を目標に実機計測が必要（未実施）。
- 実機未検証: NNAPI/XNNPACK 委譲、CPU コア割当、発熱によるスロットリング、電力、RAM プレッシャー、Java/Kotlin パリティ、APK サイズ、ProGuard/R8。**「Colab VM CPU で動いた」を実機性能として扱わない**。

## 4. フォールバックと安全設計
- 視覚モデル読込失敗/例外: フレームをスキップせず `visual_event_score=0` / イベント未発行、ログに理由。既存 Stage 8 S8-CNN（fp32 ONNX）または frame-diff proxy に切替可能なら切替。
- 音響モデル失敗/マイク権限なし: `audio_available=0`、`audio_cue_conf=0`、音響イベントを出さない（無音と欠落を混同しない）。
- OCR/ASR 失敗: 該当イベントを出さず、`ocr_available/asr_available` フラグを false に。タイムアウト時は古い結果を再利用（キャッシュ）し、stale キューは最大1件で上書き。
- ゲート/予算: `budget_ok<0.15` または `user_speaking` または `evidence_duplicate` で SPEAK を fail-closed に抑止。有料API利用不可/未同意時は常に SILENT_EMBODIED/IGNORE。SHADOW のカウンタはセッション開始/停止でリセット。
- プライバシー: 端末内でテキスト/画像を保持し続けない。イベントは opaque evidence ID + 数値特徴のみ送信。クラウド送信は既存の DeepSeekContextBridge の同意・PII 除去・予算ガードに従う（Stage 9 では有料API 0回）。

## 5. ライセンス・引き渡し物
- 引き渡す自前学習重み（研究限定）: `weights/phase3/s9_vis_cnn.pt`（＋HN/MobileNet/Distill は比較用）、`weights/phase4/s9_audio_student_improved.pt`、`weights/phase9/s9_vis_cnn_{fp32,fp16,dyn_int8,static_int8}.onnx`（4ファイルはローカル回収済み。他の ONNX は `gpu/s9_phase9_android.py` で再生成可能）。
- 注意: S9-CNN は CC-BY/PD 映画 + 自前オーバーレイ学習、DINOv2-distill 版は Apache-2.0 教師由来。S9-MobileNet は ImageNet 事前学習重み（torchvision BSD-3 / 学習データ研究条件）。音響生徒は ESC-50 (CC BY-NC 4.0) 由来で**非商用研究限定**。SenseVoice 重みは model-license 要確認。詳細 `LICENSE_AUDIT.md`。
- 未実施: Android 実機ベンチ（Motorola edge 40）、APK ビルド/署名、NNAPI/XNNPACK/TFLite 変換比較（Stage 9 では ONNX のみ新規変換；Stage 8 の TFLite/QAT/pruning は S8 モデルで実施済み）、Java パリティ。Stage 9 の判断はすべて Colab VM CPU proxy に基づく。
