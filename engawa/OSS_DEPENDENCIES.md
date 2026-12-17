# OSS の採用一覧

| プロジェクト | 確認したコミット／採用版 | 採用ファイルと扱い |
|---|---|---|
| [gdx-ai](https://github.com/libgdx/gdx-ai) | 調査 `6726e345248ddcad7cec0737f6ad83e4e028266d`、採用 `1.8.2` / `1e4973cda599f7740c9803f8eb4a60c027526b00` | Apache-2.0。 `fsm/{DefaultStateMachine,State,StateMachine}.java`、`msg/{Telegram,Telegraph}.java` を抽出。Telegram の Poolable 依存を外し、ゲーム描画ランタイムなしで生活行動の開始・更新・終了を制御。 |
| [WhalePet](https://github.com/tianshen579/WhalePet) | `0d05fc1f7d5baec380a9c4cf619ce5be4cf03c93` | MIT。 `PetService.java` の画面座標によるドラッグと GestureDetector の調停を MuseOverlay に移植。brain.js と pet.js も確認し、生活の目的とタイミングは Muse+ の人格データを使用。 |
| [OpenCV](https://github.com/opencv/opencv) | `4071f770472f2157f69f6f67fc3b27c5389c8647`、Android AAR 検討版 4.13.0 | Apache-2.0。AAR の JNI を確認。arm64 と x86_64 の OpenCV 本体が展開前で約83 MB、既存 NDK ランタイムと同名ライブラリも含むため、現版は差分ハッシュと ML Kit を使用。 |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) | `7fd561790ecf1a9f112e1e495ba87c200d3cd44f` | Apache-2.0。Android AAR とストリーミング認識・VAD、日本語 ReazonSpeech の手順を確認。モデルごとの配布条件、容量、端末発熱の比較は未測定。Android の既存音声 API を使用。 |
| [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) | `5cf92330404ea5860077b488557bdce2268e980e` | Apache-2.0。Android デモと Paddle Lite の追加を確認。日本語／中国語には既存 ML Kit があるため精度比較が必要になった時点で再評価。 |
| Miru、xiaokeai、N.E.K.O.、Mochi、Droy | [取得したコミットと比較](OSS_RESEARCH.md) | Miru の感情・注意管理と xiaokeai のタイムラインを移植。N.E.K.O. の共同体験設計と Mochi の生活表現を調査。Droy のソースは AGPL-3.0-only。 |

ML Kit、Android 音声 API の経路は継続使用します。llama.cpp は 0.6 で Android アプリから削除し、研究用の評価（tools/eval）にのみ残します。

## 旧版 23a88bc の再生音・音声表現の選定（2026-12-12）

採用は Android SDK の AudioPlaybackCapture、MediaProjection、端末内 SpeechRecognizer と既存 TTS。新たなモデルや第三者コードの配布なし。以下は比較対象のみ。日本語の認識率、負荷の実測比較は未実施。

- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models) は Apache-2.0。配布アーカイブの例は日本語対応 SenseVoice int8 約163 MB、日本語 ReazonSpeech 2024-08-01 約713 MB。モデル個別条件・JNI・メモリ評価が必要。
- [whisper.cpp](https://github.com/ggml-org/whisper.cpp/tree/master/models) は MIT。多言語 tiny 75 MiB、base 142 MiB。日本語での CPU 推論負荷と同梱 llama.cpp とのネイティブ統合は要検証。
- [YAMNet](https://github.com/tensorflow/models/tree/master/research/audioset/yamnet) は521分類、約960ms単位の音響イベント候補。発話の文字起こしは別途必要。重みの配布条件・端末での誤検出率未確認。
- [VOICEVOX ENGINE](https://github.com/VOICEVOX/voicevox_engine) は README 上 LGPL v3 と別ライセンスのデュアル。通常は HTTP サービス。Android 内蔵には別途コア・辞書・音声モデルと権利確認が必要。東北イタコ専用音声の提供可否・規約は未確認。外部サーバー依存を増やさず既存 TTS を継続。

## 現在の音声実装（705bd14）

- [sherpa-onnx v1.12.14](https://github.com/k2-fsa/sherpa-onnx/tree/26aa2fa93210376a89de3a65a1a4dd320c37f5e9) の Android AAR を無改変で利用。app/build.gradle が公式リリースを SHA-256 5a629a899888cb2760e245d9d5340858b15591aee7fa13644cf57199ff2829b9 で検証。PlaybackWords が OfflineRecognizer、OfflineStream、OfflineSenseVoiceModelConfig を直接利用。Apache-2.0。Kotlin stdlib 2.0.21 は Apache-2.0。AAR 内の ONNX Runtime 1.17.1 は MIT。ライセンスと ThirdPartyNotices は app/src/main/assets/notices に格納。初回取得後は Gradle ユーザー領域の engawa/ にキャッシュ。
- [SenseVoice Small 変換済みモデル](https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/tree/2365baeacb507f821a0c8120fcee3d484dba7a07) の model.int8.onnx と tokens.txt は SoundModel が個別に取得・検証します。モデルの LICENSE が指す [FunASR モデル利用条件](https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE) は推論コードとは別です。APK・Git にモデルとテスト音声は含めません。手動 CI は同じ配布元の ja.wav を検証環境だけに取得します。
- **VOICEVOX:東北イタコ**。[公式ポリシー](https://github.com/VOICEVOX/voicevox_resource/blob/220c978b81c02419831bc84644ba5f2ded877131/character_info/東北イタコ_ab4c31a3-8769-422a-b412-708f5ae637e8/policy.md) と [音源利用規約](https://zunko.jp/con_ongen_kiyaku.html) を参照。生成した音声を使う場合は上記クレジットを表示し各用途の制限を守ってください。ItakoVoice は /speakers で UUID を照合し /audio_query と /synthesis を呼びます。ENGINE、モデル、人物素材、音声サンプルは配布しません。
- [whisper.cpp v1.7.6](https://github.com/ggml-org/whisper.cpp/tree/v1.7.6) は MIT。ホスト比較にのみ使用。YAMNet は多種の音響ラベルに有利ですが追加のモデルと推論経路を必要とするため保留。sherpa-onnx のオフライン話者分離は区間分割と話者埋め込みモデルが別途必要です。匿名の話者交代も未導入で、実在人物の本人識別は行いません。

## 統合認知ブランチの追加分

| 配布物 | 版・取得元 | SHA-256 | 扱い |
|---|---|---|---|
| tensorflow-lite | [2.16.1 AAR](https://repo.maven.apache.org/maven2/org/tensorflow/tensorflow-lite/2.16.1/tensorflow-lite-2.16.1.aar) | 34b065817e294e7dd3569504e8b9454938ceae453b6a459da54d5f6e45d3c94e | Apache-2.0、JNI 同梱 |
| tensorflow-lite-api | [2.16.1 AAR](https://repo.maven.apache.org/maven2/org/tensorflow/tensorflow-lite-api/2.16.1/tensorflow-lite-api-2.16.1.aar) | 885b95bc9e47a4aa5cf8e71523aed9b05e397cfef1ea09773f13fea8b649fcee | Apache-2.0、API 同梱 |
| Google YAMNet | [MediaPipe float32/1](https://storage.googleapis.com/mediapipe-models/audio_classifier/yamnet/float32/1/yamnet.tflite) | 4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf | メタデータに Apache-2.0。4,126,810 bytes、任意取得、APK 外 |
| Project AIRI | [5d6f9a0](https://github.com/moeru-ai/airi/tree/5d6f9a0c65c7afc520624bd0dc3eb1aba8bc9308) | ソースはコミットで固定 | MIT、時間窓を移植。詳細は OSS_RESEARCH.md |

Gradle はダウンロード済み AAR も毎回検証する。YAMNet は SoundModel が HTTPS、サイズ、ハッシュを検査してから配置し、ラベルはモデル内 yamnet_label_list.txt の0始まりの行番号を用いる。端末の録音処理を共用するため MediaPipe の独立録音サンプルや全ランタイムは追加しない。

### 実験専用、APK 外

- [Qwen3-0.6B Q8_0 GGUF](https://huggingface.co/Qwen/Qwen3-0.6B-GGUF/resolve/23749fefcc72300e3a2ad315e1317431b06b590a/Qwen3-0.6B-Q8_0.gguf) Apache-2.0、639446688 bytes、SHA-256 9465e63a22add5354d9bb4b99e90117043c7124007664907259bd16d043bb031。
- [Qwen3-0.6B dynamic_wi4b32_afp32](https://huggingface.co/litert-community/Qwen3-0.6B/resolve/8d42ab5f1db14cad987fac57aeb17d070f9e180d/Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm) Apache-2.0、343490560 bytes、SHA-256 bf1aba9ce8d963124407353c6aa4cbf72eba78db21ae133de983eac672ce83e0。
- llama.cpp の既存固定版 62e9a6c5690a52758c4c0e0ae2512b3f5ddb6d1c の llama-simple、PyPI litert-lm 0.20.1、ai-edge-litert 2.4.1、numpy 2.5.5 を検証環境でのみ使用。Android 版には追加しない。

## 物語記憶（feature/narrative-memory）

新しいライブラリ、モデル、サーバー、ベクトル DB、グラフ DB は追加していない。mem0、Graphiti、Letta、RAPTOR、A-MEM、N.E.K.O.、Generative Agents の処理を Java と既存の SQLite に移植した。固定コミット、ライセンス、移植箇所、比較結果と採否は [MEMORY_RESEARCH.md](MEMORY_RESEARCH.md)、APK 内の表示は assets/notices/Memory-algorithms-SOURCES.txt。FTS5 は Android 標準で保証されないため使わず、FTS4 は 100,000 件の順位付けが遅いため使わない（同資料の比較表）。

## 知覚統合（feature/perception-integration）

- [Silero VAD v5](https://github.com/snakers4/silero-vad) は MIT（Copyright (c) 2020-present Silero Team）。モデル `silero_vad.onnx` は sherpa-onnx の asr-models リリース（https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx ）から SoundModel が任意取得し、サイズ 643,854 bytes・SHA-256 `9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6` を検証する。APK・Git には同梱しない。推論は既存の sherpa-onnx 1.12.14 AAR（ONNX Runtime 1.17.1 同梱）の `Vad` / `SileroVadModelConfig` をそのまま使う。ライセンス表示は `app/src/main/assets/notices/Silero-VAD-MIT.txt`。
- ライセンス監査: `research/perception-lab/reports/LICENSE_AUDIT.md`。Phase 5 の蒸留 TFLite / PyTorch チェックポイントと読書 OCR キャッシュ（CC-BY-NC-3.0 ESC-50 由来）は Git から除外され、アプリにも組み込まない。YOLO11（AGPL-3.0）、Demucs、端末内汎用 LLM は追加しない。
- 追加の実行時依存（新しい AAR / ネイティブライブラリ）はない。Adaptive Turbo、PerceptionPacket v1、可視化統計、音声ファンアウト、Astra 状態フィードは既存の Java / Android API のみで実装した。

