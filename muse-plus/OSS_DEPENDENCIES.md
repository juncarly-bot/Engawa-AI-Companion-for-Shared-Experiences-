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

## 再生音・音声表現の選定（2026-12-12）

採用は Android SDK の AudioPlaybackCapture、MediaProjection、端末内 SpeechRecognizer と既存 TTS。新たなモデルや第三者コードの配布なし。以下は比較対象のみ。日本語の認識率、負荷の実測比較は未実施。

- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models) は Apache-2.0。配布アーカイブの例は日本語対応 SenseVoice int8 約163 MB、日本語 ReazonSpeech 2024-08-01 約713 MB。モデル個別条件・JNI・メモリ評価が必要。
- [whisper.cpp](https://github.com/ggml-org/whisper.cpp/tree/master/models) は MIT。多言語 tiny 75 MiB、base 142 MiB。日本語での CPU 推論負荷と同梱 llama.cpp とのネイティブ統合は要検証。
- [YAMNet](https://github.com/tensorflow/models/tree/master/research/audioset/yamnet) は521分類、約960ms単位の音響イベント候補。発話の文字起こしは別途必要。重みの配布条件・端末での誤検出率未確認。
- [VOICEVOX ENGINE](https://github.com/VOICEVOX/voicevox_engine) は README 上 LGPL v3 と別ライセンスのデュアル。通常は HTTP サービス。Android 内蔵には別途コア・辞書・音声モデルと権利確認が必要。東北イタコ専用音声の提供可否・規約は未確認。外部サーバー依存を増やさず既存 TTS を継続。
