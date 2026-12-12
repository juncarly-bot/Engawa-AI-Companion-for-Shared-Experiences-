# OSS の採用一覧

| プロジェクト | 確認したコミット／採用版 | 採用ファイルと扱い |
|---|---|---|
| [gdx-ai](https://github.com/libgdx/gdx-ai) | 調査 `6726e345248ddcad7cec0737f6ad83e4e028266d`、採用 `1.8.2` / `1e4973cda599f7740c9803f8eb4a60c027526b00` | Apache-2.0。 `fsm/{DefaultStateMachine,State,StateMachine}.java`、`msg/{Telegram,Telegraph}.java` を抽出。Telegram の Poolable 依存を外し、ゲーム描画ランタイムなしで生活行動の開始・更新・終了を制御。 |
| [WhalePet](https://github.com/tianshen579/WhalePet) | `0d05fc1f7d5baec380a9c4cf619ce5be4cf03c93` | MIT。 `PetService.java` の画面座標によるドラッグと GestureDetector の調停を MuseOverlay に移植。brain.js と pet.js も確認し、生活の目的とタイミングは Muse+ の人格データを使用。 |
| [OpenCV](https://github.com/opencv/opencv) | `4071f770472f2157f69f6f67fc3b27c5389c8647`、Android AAR 検討版 4.13.0 | Apache-2.0。AAR の JNI を確認。arm64 と x86_64 の OpenCV 本体が展開前で約83 MB、既存 NDK ランタイムと同名ライブラリも含むため、現版は差分ハッシュと ML Kit を使用。 |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) | `7fd561790ecf1a9f112e1e495ba87c200d3cd44f` | Apache-2.0。Android AAR とストリーミング認識・VAD、日本語 ReazonSpeech の手順を確認。モデルごとの配布条件、容量、端末発熱の比較は未測定。Android の既存音声 API を使用。 |
| [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) | `5cf92330404ea5860077b488557bdce2268e980e` | Apache-2.0。Android デモと Paddle Lite の追加を確認。日本語／中国語には既存 ML Kit があるため精度比較が必要になった時点で再評価。 |
| Miru、xiaokeai、N.E.K.O.、Mochi、Droy | [取得したコミットと比較](OSS_RESEARCH.md) | Miru の感情・注意管理と xiaokeai のタイムラインを移植。N.E.K.O. の共同体験設計と Mochi の生活表現を調査。Droy のソースは AGPL-3.0-only。 |

既存の llama.cpp、ML Kit、Android 音声 API の経路は継続使用します。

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
