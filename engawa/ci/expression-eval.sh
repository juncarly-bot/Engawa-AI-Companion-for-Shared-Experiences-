#!/usr/bin/env bash
# Real-model experience evaluation (tools/eval). Usage: ci/expression-eval.sh <4B|2B|0.8B|github> <configs>
# Research only: builds llama-server at the llama.cpp commit the app pinned before 0.6, downloads the pinned
# Qwen3.5 GGUF and verifies its SHA-256, or uses GitHub Models with the job token as a cloud-class model.
set -euo pipefail
model="$1"; configs="$2"
work="${RUNNER_TEMP:-/tmp}/engawa-eval"; mkdir -p "$work"
out="$PWD/build/eval"; mkdir -p "$out"

json="$work/json-20240303.jar"
curl -fsSL --retry 3 -o "$json" https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar
expected=$(curl -fsSL https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar.sha1 | cut -c1-40)
echo "$expected  $json" | sha1sum -c
classes="$work/classes"; mkdir -p "$classes"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}/platforms/android-35/android.jar"
javac --release 17 -nowarn -cp "$json:$sdk" -sourcepath app/src/main/java:app/src/test/java:app/src/sharedTest/java -d "$classes" \
  tools/eval/ExpressionEval.java tools/eval/PredictionEval.java tools/eval/Phase8Eval.java

if [[ "$model" == github ]]; then
  export LLM_URL=https://models.github.ai/inference LLM_MODEL="${GITHUB_MODEL:-openai/gpt-4.1-mini}" LLM_KEY="$GITHUB_TOKEN"
  export LABEL="github-${LLM_MODEL//\//-}"
  curl -sS -o "$work/probe.json" -w 'probe HTTP %{http_code} %{content_type}\n' -X POST "$LLM_URL/chat/completions" \
    -H "Authorization: Bearer $LLM_KEY" -H 'Content-Type: application/json' -H 'Accept: application/json' \
    -d "{\"model\":\"$LLM_MODEL\",\"messages\":[{\"role\":\"user\",\"content\":\"OK と返して\"}],\"max_tokens\":5}" || true
  head -c 300 "$work/probe.json"; echo
else
  src="$work/llama"
  curl -fsSL --retry 3 -o "$work/llama.tgz" https://codeload.github.com/ggml-org/llama.cpp/tar.gz/62e9a6c5690a52758c4c0e0ae2512b3f5ddb6d1c
  echo "7401564c7315114c54ab7ad26ae7663ceb06fcccbda218bf0b4848da0f9e9fec  $work/llama.tgz" | sha256sum -c
  mkdir -p "$src" && tar -xzf "$work/llama.tgz" -C "$src" --strip-components=1
  cmake -S "$src" -B "$src/build" -DCMAKE_BUILD_TYPE=Release -DLLAMA_CURL=OFF -DGGML_NATIVE=ON >/dev/null
  cmake --build "$src/build" --target llama-server -j "$(nproc)" >/dev/null
  read -r url size sha < <(python3 ci/qwen_file.py "$model")
  gguf="$work/qwen-$model.gguf"
  # Several jobs download from Hugging Face at once; it answers 429 under load.
  curl -fsSL --retry 6 --retry-delay 40 --retry-all-errors -o "$gguf" "$url"
  echo "$sha  $gguf" | sha256sum -c
  serve="$src/build/bin/llama-server"
  "$serve" -m "$gguf" -c 6144 -t "$(nproc)" --port 8080 --jinja >"$work/server.log" 2>&1 &
  pid=$!
  trap 'kill $pid 2>/dev/null || true' EXIT
  for _ in $(seq 150); do curl -fs http://127.0.0.1:8080/health >/dev/null && break; sleep 2; done
  export LLM_URL=http://127.0.0.1:8080/v1 LLM_MODEL="qwen3.5-$model" THINK_OFF=1 LABEL="qwen3.5-$model-$configs"
fi
if [[ "$configs" == phase8 ]]; then
  # Phase 8 sessions with the model answering the v3 think/reflect calls (tools/eval/phase8), plus the answer-check sets.
  OUT="$out" java -cp "$classes:$json:$sdk" dev.muse.plus.Phase8Eval > "$out/stdout-phase8-${LABEL//\//-}.txt"
  { echo "### $LABEL phase8"; sed -n '1,40p' "$out"/phase8-*.md; } >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
  exit 0
fi
if [[ "$configs" == predictions ]]; then
  # Labelled answer checks (tools/eval/predictions): device, device+model and model alone.
  OUT="$out" MAX_TOKENS=450 java -cp "$classes:$json" dev.muse.plus.PredictionEval > "$out/stdout-predictions-${LABEL//\//-}.txt"
  { echo "### $LABEL predictions"; sed -n '1,/^各列/p' "$out"/predictions-*.md; } >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
  exit 0
fi
CONFIGS="$configs" OUT="$out" MAX_TOKENS=550 java -cp "$classes:$json" dev.muse.plus.ExpressionEval > "$out/stdout-${LABEL//\//-}.txt"
{
  echo "### $LABEL"
  sed -n '1,/^指標/p' "$out"/report-*.md | head -40
} >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
