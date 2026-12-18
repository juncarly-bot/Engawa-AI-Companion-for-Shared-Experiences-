# Stage 6 モデル統合ガイド（Android Phase 9）

Stage 6 の研究成果（研究ブランチ `research/*`）を Android 本体へ持ち込むときの境界・契約・検証手順を定める。Phase 9 では研究ブランチを変更せず、Android 側に fail-closed の接続口だけを用意した。Stage 5 の蒸留モデル（500 件由来）や実映像追跡（proxy-IDF1 .23〜.36）は本番判断に採用しない。

## 1. 現在の接続口

- `PerceptionBackend`: `Availability`（`NOT_IMPLEMENTED` / `AVAILABLE`）、`Verification`（`UNVERIFIED` / `LOCAL_ONLY` / `DEVICE_VERIFIED`）、`ModuleInfo`（id, version, modelSha256, verification, deviceOnly, requiresShareContext, requiresAudioContext, provenance）。
- `PerceptionBackends.apply(backend, localPacket, Consent)` が唯一の採用ゲート。以下はすべて拒否しローカル `PerceptionPacket` を維持する。
  1. メタデータ不足・空の SHA-256
  2. `DEVICE_VERIFIED` 未満（`LOCAL_ONLY` / `UNVERIFIED`）
  3. Store の `researchPerceptionModules` が無効（既定 false）
  4. オフライン時に `deviceOnly=false`
  5. `shareContext` / `audioContext` の同意不足
  6. refine 結果の timestamp/session 不一致、未知の `event_type`、不正 confidence、例外
- `MuseOverlay.packetFor` はこのゲートを通過した洗練だけを採用する。洗練モデルはパケットの「解釈」だけを返し、ローカルの観測事実・時刻・同意を書き換えない。
- Stage 6 が新しいモデルや特徴量を追加しても、Android 側のイベント形式（`CognitionEvent`）と `PerceptionPacket v1` の互換性を壊さない。変換が必要な場合は `PerceptionBackends` のアダプターで行う。

## 2. Stage 6 側が出すべき成果物

1. モデル本体（`.onnx` / `.tflite` など）と SHA-256、ファイルサイズ、ライセンス、学習データ出所（`provenance`）。
2. 入出力契約: 入力（画像/音声/テキスト/イベント列のどれか）、前処理、出力クラス/スコア/時刻、最大レイテンシ。
3. 検証区分: 合成のみ = `LOCAL_ONLY`、実機（Motorola edge 40 / Android 14+）で精度・遅延・メモリ・電池・発熱を確認 = `DEVICE_VERIFIED`。GPU 研究のみの段階では `LOCAL_ONLY` のまま。
4. 公平性・漏洩監査、OOD 結果、失敗事例。Stage 5 の教訓（重複音源で CLAP top1 .93→.44/.33、実映像追跡 IDF1 .23〜.36、次カット予測の Brier 悪化、証拠隠し reject の過剰回答 .72）を再発させないこと。
5. Stage 6 のモデルは自動ダウンロードしない。Android リポジトリへ研究データセットやノートブックを持ち込まない。

## 3. 採用カテゴリ（Stage 5 までの知見）

- A: 常時端末内（ルール、線形ゲート 1〜2 KB、Silero VAD、ML Kit OCR、画面変化、salient 索引＋gzip 記憶）。Phase 9 の `MemoryArchive` / `ScreenChangeAnalyzer` / `AudioEchoGuard` / `EmotionContinuity` / `ApiCostGate` がここに相当。
- B: 必要時端末内（量子化 Whisper tiny/base、小型 CLAP/AST 蒸留、軽量検出）。実機速度・電池が未計測の間は `LOCAL_ONLY` として補助信号のみ。
- C: 外部/研究 GPU（Whisper-small、CLAP/AST 原モデル、DETR、Qwen2-Audio、Qwen3-VL）。Android から直接呼ばず、研究側で生成した派生テキスト/特徴だけを同意下で受け取る。

## 4. 接続手順（Stage 6 → Android）

1. 研究ブランチで成果物を固定コミットにし、SHA-256 とメタデータを発行する。
2. Android 側 `feature/phase9-cognition` に `PerceptionBackend` 実装を追加する（`ModuleInfo` を完全に記入）。既定は `NOT_IMPLEMENTED` のまま。
3. JVM テストで `PerceptionBackendsTest` と同等の fail-closed（未検証・同意なし・オフライン・例外・時刻改変）を追加する。
4. 実機で `DEVICE_VERIFIED` 用の計測（精度、p50/p95 レイテンシ、PSS、CPU、電池、発熱、30/60 分安定性）を行い、`DEVICE_TEST_REPORT.md` に追記する。実機が無い間は `LOCAL_ONLY` のまま。
5. Store の `researchPerceptionModules` は開発者向けに既定オフ。一般ユーザー向けの複雑な研究設定画面は追加しない。

## 5. Stage 6 を受け入れる準備状況（Phase 9 完了時点）

- 共通イベント形式（`CognitionEvent` / `CognitionEventBus`）と bounded queue・遅延/期限/矛盾/取消の扱いを実装済み。
- fail-closed ゲートと互換性検査を実装済み。`RetiredModels` と `PerceptionBackends` の既定は研究モデルを採用しない。
- 長期記憶は gzip アーカイブ・salient 索引・選択的再水和・削除墓標・移行を実装済み。
- 音声は再生音のみの現行経路を維持し、マイク/AEC を含む経路は実機検証待ち。
- 未検証: Stage 6 の実モデル精度・端末内レイテンシ・電池/発熱、実機での AudioPlaybackCapture/DRM/FLAG_SECURE 挙動、AEC の実効性。

## 6. Stage 6 研究成果の確認（2026-12-19 時点、受け入れ準備）

- 研究側の完了状態: `research/perception-stage6` 最終 `4ce1af3736bcb82070041771b3093e065d343c3a`（主要成果物 `13e6963`、ベース `research/integrated-real-world-stage5` `6246f84`）。成果物は `research/real-world-cognition-lab/stage6/`。Android 本体・APK・`research/` は研究側でも未変更。SHA-256 は `results/SHA256SUMS.txt`、ハンドオフは `ANDROID_MODEL_HANDOFF.md`、最終報告は `FINAL_REPORT.md`。
- 受け入れ区分（Phase 9 では**どのモデルも未採用**。`PerceptionBackends` は既定 `NOT_IMPLEMENTED`、`researchPerceptionModules` は既定 false のまま）:
  - **保留判断 v3**（`independent_submission_v3/`、テキストのみ・標準ライブラリ依存なし）: 第一候補。answerable 回答率 .9375 / id-hit@6 .875 は Stage 5 から不変、矛盾保留 recall は .133→.300 に改善。ただし future / evidence-hidden reject は .233 のまま。`CognitionEvent` の observed/inferred/uncertain/retracted・`expires_at`・`evidence_ids` を入出力に取り込むアダプターと、実機応答時間・過剰回答の検証が受け入れ条件。
  - **音響イベント CRNN v2**（fp32 ONNX 1.22 MB / fp16 概算 0.61 MB）: 研究試作。clean top1 .5425、混合 macro-F1 .4147、precision .1856・誤発火 5.19/混合物、onset MAE .465 s。動的 INT8 は CPU で 6.6 倍遅く不採用。ESC-50 由来重みは CC BY-NC 4.0（非商用研究限定）のため、再学習・権利整理まで商用 APK へ同梱しない。`LOCAL_ONLY` かつ補助信号専用。
  - **蒸留生徒 CRNN**: clean 精度・precision は改善するが event recall が .475→.297 に低下し、fp32 ONNX の外部データ未回収のため保留。
  - **ReID（raw MobileNetV3-small 推奨、学習ヘッドは未知 ID で悪化）/ ゲーム HUD CNN（合成ゲームのみ）/ 音声強調 U-Net（低 SNR で ASR 悪化・環境音 −19pt）/ CLAP＋ヘッド（backbone 614 MB で Android 不可）**: `ANDROID_MODEL_HANDOFF.md` の判断どおり、Phase 9 では採用しない。MOT17 由来重みも非商用研究限定。
  - Stage 6 の追跡 IDF1 .43〜.46（目標 .70 未達）、BGM 下 ASR SNR0 CER .205（目標 .18 未達）、合成ゲーム理解、proxy GT による画面変化評価は**実機・実運用の性能保証ではない**。実機（Motorola edge 40）での精度・レイテンシ・PSS・電池・発熱・30/60 分安定性は未計測であり、`DEVICE_VERIFIED` へ昇格させない。
- 受け入れ手順: §4 の 1〜5 に加え、(a) Stage 6 成果物の commit と SHA-256 を固定し `FAILURE_ANALYSIS.md` の制約をテスト計画へ反映、(b) `PerceptionBackend` 実装と `ModuleInfo`（id/version/modelSha256/provenance/verification）を追加、(c) fail-closed（未検証・同意なし・オフライン・例外・時刻 container 改変）を JVM テストで追加、(d) 実機計測の結果だけを `DEVICE_TEST_REPORT.md` に追記、(e) モデルは自動ダウンロードせず、研究データセット・ノートブックを Android リポジトリへ持ち込まない。受け入れ完了までは既定オフ・fail-closed を維持する。
