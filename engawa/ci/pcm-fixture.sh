# Disposable runner only. Inputs are verified before adb push and never uploaded as artifacts.
prepare_pcm() {
    local base=https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07
    local d="$RUNNER_TEMP/engawa-pcm"
    mkdir -p "$d" || return 1
    for file in tokens.txt model.int8.onnx test_wavs/ja.wav; do
        curl --proto '=https' -fsSL --retry 2 --max-time 120 "$base/$file" -o "$d/${file##*/}" || return 1
    done
    curl --proto '=https' -fsSL --retry 2 --max-time 90 https://storage.googleapis.com/mediapipe-models/audio_classifier/yamnet/float32/1/yamnet.tflite -o "$d/yamnet.tflite" || return 1
    # Phase 7: Silero VAD v5 (MIT) from the same sherpa-onnx release family as the bundled AAR. Pinned SHA-256.
    curl --proto '=https' -fsSL --retry 2 --max-time 120 https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx -o "$d/silero_vad.onnx" || return 1
    (cd "$d" && sha256sum -c - <<'SUM'
4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf  yamnet.tflite
c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51  model.int8.onnx
f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc  tokens.txt
460bd8dccb0d2a5f4e29c628f837be4082d13defc64c3fc21dd1b6bb0e119095  ja.wav
9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6  silero_vad.onnx
SUM
    ) || return 1
    adb push "$d" /data/local/tmp/
}
if [[ "${GITHUB_EVENT_NAME:-}" == workflow_dispatch && "${GITHUB_ACTIONS:-}" == true ]]; then
    if prepare_pcm; then
        gradle_args+=(-Pandroid.testInstrumentationRunnerArguments.engawaPcm=true)
        gradle_args+=(-Pandroid.testInstrumentationRunnerArguments.engawaVad=true)
        # Phase 8: real SenseVoice decode measurement (AsrRealDecodeDeviceTest); distinct from the pseudo-load timing test.
        gradle_args+=(-Pandroid.testInstrumentationRunnerArguments.engawaAsrReal=true)
    else
        echo "::warning::Verified Japanese PCM / Silero VAD test inputs unavailable; skipping model tests"
    fi
fi
