# 第三者コードの表示

採用コードと改修箇所は [OSS_DEPENDENCIES.md](OSS_DEPENDENCIES.md) を参照してください。APK の `assets/notices/` に Miru、xiaokeai、gdx-ai の Apache-2.0 ライセンスと該当する著作者表示、WhalePet の MIT ライセンスを収録しています。llama.cpp は 0.6 で APK から削除したため、その表示も同梱していません。

キャラクターの画像・音声・モデルはそれぞれの配布条件が適用されます。東北イタコの PNG は、利用条件を確認したユーザーが端末から ZIP でインポートできます。

## Integrated cognition

Project AIRI, Copyright (c) 2024-PRESENT Neko Ayaka. MIT license in app/src/main/assets/notices/AIRI-MIT.txt. Modified temporal detector in Cognition.java.
TensorFlow Lite runtime and API, Apache License 2.0. License files in app/src/main/assets/notices/tensorflow-lite-LICENSE.txt and tensorflow-lite-api-LICENSE.txt.
Google YAMNet is a separate optional download under Apache License 2.0. No ESC-50 recordings, AIRI character content, voice packs or benchmark LLM weights are redistributed.

## Narrative memory

mem0, Graphiti, Letta, N.E.K.O. and Generative Agents (Apache License 2.0), and RAPTOR, A-MEM and LongMemEval (MIT) were studied; only algorithms and parameters were re-implemented in Java. Sources, pinned commits and adapted parts are listed in app/src/main/assets/notices/Memory-algorithms-SOURCES.txt and [MEMORY_RESEARCH.md](MEMORY_RESEARCH.md). No datasets or model weights are redistributed.

## Perception integration (feature/perception-integration)

Silero VAD v5, Copyright (c) 2020-present Silero Team. MIT license in app/src/main/assets/notices/Silero-VAD-MIT.txt.
The silero_vad.onnx speech-activity model is an optional user-consented download (SoundModel.install / installVad) verified by size 643,854 bytes and SHA-256 9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6 from https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx. It runs through the existing sherpa-onnx 1.12.14 AAR (no new ONNX Runtime, no new native library) and is not bundled in the APK or Git.
The Phase 5 distilled TFLite / PyTorch checkpoints and reading OCR cache of research/perception-lab are NOT used by the app: they are excluded from Git and were trained with CC-BY-NC-3.0 ESC-50 stems. No Phase 5 checkpoint, YOLO/Ultralytics model (AGPL-3.0) or Demucs model is included.
