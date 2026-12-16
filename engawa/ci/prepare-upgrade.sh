#!/usr/bin/env bash
# Prepares the 0.5.1-preview -> this build upgrade check (ci/check-upgrade.sh).
# - Downloads the published 0.5.1-preview APK and checks it against the pinned and the published SHA-256.
# - Builds a test APK from the 0.5.1-preview sources (1bf2881) that only adds ci/upgrade/SeedFrom051.java.
#   The native llama.cpp build is removed from that checkout: the test APK carries no native code, and the app
#   under test is the published APK, not a rebuild.
# Run from engawa/ after :app:assembleDebug :app:assembleDebugAndroidTest.
set -euo pipefail

release=https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/releases/download/v0.5.1-preview
pinned=09940282e8784df164e707b978ab6786fe6b62c86dd5de5bed3366c80e2e8879
source_commit=1bf2881158df8561df76c004b1d5af6d7d097a95
work="${RUNNER_TEMP:-/tmp}/engawa-upgrade"
mkdir -p "$work"

curl --proto '=https' --fail --silent --show-error --location --retry 3 -o "$work/Engawa-0.5.1-preview.apk" "$release/Engawa-0.5.1-preview.apk"
published=$(curl --proto '=https' --fail --silent --show-error --location --retry 3 "$release/Engawa-0.5.1-preview.apk.sha256" | cut -d' ' -f1)
actual=$(sha256sum "$work/Engawa-0.5.1-preview.apk" | cut -d' ' -f1)
[[ "$actual" == "$pinned" && "$published" == "$pinned" ]] || { echo "::error::0.5.1-preview APK checksum mismatch ($actual)"; exit 1; }

old="$work/old051"
rm -rf "$old"
git init -q "$old"
git -C "$old" fetch -q --depth 1 https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-.git "$source_commit"
git -C "$old" checkout -q FETCH_HEAD
[[ $(git -C "$old" rev-parse HEAD) == "$source_commit" ]]
python3 - "$old/engawa/app/build.gradle" <<'PY'
import re, sys
path = sys.argv[1]
text = open(path, encoding="utf-8").read()
text = text.replace("    ndkVersion '28.2.13676358'\n", "")
text = re.sub(r"\n    externalNativeBuild \{\n        cmake \{\n.*?\n        \}\n    \}\n", "\n", text, count=1, flags=re.S)
text = text.replace('        ndk { abiFilters "arm64-v8a", "x86_64" }\n', "")
text = re.sub(r"\n        externalNativeBuild \{\n            cmake \{\n.*?\n            \}\n        \}\n", "\n", text, count=1, flags=re.S)
if "externalNativeBuild" in text or "ndkVersion" in text:
    raise SystemExit("could not remove the native build from the 0.5.1 checkout")
open(path, "w", encoding="utf-8").write(text)
PY
cp ci/upgrade/SeedFrom051.java "$old/engawa/app/src/androidTest/java/dev/muse/plus/"
(cd "$old/engawa" && ./gradlew --no-daemon -q :app:assembleDebugAndroidTest)

{
  printf 'OLD_APK=%s\n' "$work/Engawa-0.5.1-preview.apk"
  printf 'OLD_TEST_APK=%s\n' "$old/engawa/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
  printf 'NEW_APK=%s\n' "$PWD/app/build/outputs/apk/debug/app-debug.apk"
  printf 'NEW_TEST_APK=%s\n' "$PWD/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
} >> "${GITHUB_ENV:-/dev/stdout}"
