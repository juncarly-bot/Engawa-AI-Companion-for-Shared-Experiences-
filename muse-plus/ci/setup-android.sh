#!/usr/bin/env bash
set -euo pipefail

sdk_root="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$RUNNER_TEMP/android-sdk}}"
sdkmanager=$(command -v sdkmanager || true)
if [[ -z "$sdkmanager" && -x "$sdk_root/cmdline-tools/latest/bin/sdkmanager" ]]; then
  sdkmanager="$sdk_root/cmdline-tools/latest/bin/sdkmanager"
fi
if [[ -z "$sdkmanager" ]]; then
  mkdir -p "$sdk_root/cmdline-tools"
  archive="$RUNNER_TEMP/muse-android-tools.zip"
  curl --fail --silent --show-error --location --retry 2 \
    https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip -o "$archive"
  printf '%s  %s\n' 2d2d50857e4eb553af5a6dc3ad507a17adf43d115264b1afc116f95c92e5e258 "$archive" | sha256sum -c
  extract=$(mktemp -d "$RUNNER_TEMP/muse-tools.XXXXXX")
  unzip -q "$archive" -d "$extract"
  mv "$extract/cmdline-tools" "$sdk_root/cmdline-tools/muse-11076708"
  sdkmanager="$sdk_root/cmdline-tools/muse-11076708/bin/sdkmanager"
fi
# Preserve sdkmanager's actual status even when yes receives SIGPIPE.
"$sdkmanager" --sdk_root="$sdk_root" --licenses < <(yes)
"$sdkmanager" --sdk_root="$sdk_root" 'platforms;android-35' 'build-tools;35.0.0' "$@"
printf 'ANDROID_HOME=%s\nANDROID_SDK_ROOT=%s\n' "$sdk_root" "$sdk_root" >> "$GITHUB_ENV"
printf '%s\n%s\n%s\n' "$(dirname "$sdkmanager")" "$sdk_root/platform-tools" "$sdk_root/emulator" >> "$GITHUB_PATH"
