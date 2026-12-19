#!/usr/bin/env bash
set -euo pipefail

log_dir="${RUNNER_TEMP:-/tmp}/muse-android"
mkdir -p "$log_dir"
emulator_log="$log_dir/emulator.log"
adb_log="$log_dir/adb.log"
export ANDROID_SERIAL=emulator-5556
# Hosted runner images can provide separate defaults for the SDK and emulator.
export ANDROID_USER_HOME="${RUNNER_TEMP:-/tmp}/muse-android-user"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
adb start-server
avdmanager create avd --name MuseCI --path "$ANDROID_AVD_HOME/MuseCI.avd" \
  --package 'system-images;android-35;default;x86_64' <<< no
if [[ -n "${EXPERIENCE:-}" ]]; then
  sed -i '/^disk\.dataPartition\.size=/d' "$ANDROID_AVD_HOME/MuseCI.avd/config.ini"
  printf '\ndisk.dataPartition.size=10G\n' >>"$ANDROID_AVD_HOME/MuseCI.avd/config.ini"
fi
if ! emulator -list-avds | grep -Fxq MuseCI; then
  printf '::error::The emulator cannot find the MuseCI AVD in ANDROID_AVD_HOME.\n'
  exit 1
fi

acceleration=()
if [[ -e /dev/kvm ]]; then sudo chmod a+rw /dev/kvm; fi
if ! emulator -accel-check; then
  acceleration=(-accel off)
  export ANDROID_I_WANT_MY_TCG=yes
fi
emulator -avd MuseCI -port 5556 -no-window -gpu swiftshader -no-snapshot \
  -no-audio -no-boot-anim -memory "${MUSE_EMULATOR_MEMORY:-2560}" "${acceleration[@]}" >"$emulator_log" 2>&1 &
emulator_pid=$!
trap 'timeout 15 adb logcat -d -b all -t 1200 >"$log_dir/logcat.txt" 2>&1 || true; kill "$emulator_pid" 2>/dev/null || true' EXIT

boot_failure() {
  printf '::error::%s\n' "$1"
  # Annotations remain visible when a runner fails before it can produce test results.
  while IFS= read -r line; do
    printf '::warning::%s\n' "${line//%/%25}"
  done < <(tail -12 "$emulator_log")
  tail -70 "$emulator_log"
  adb devices -l
  exit 1
}

deadline=$((SECONDS + 900))
until [[ $(timeout 12 adb shell getprop sys.boot_completed 2>>"$adb_log" | tr -d '\r' || true) == 1 ]]; do
  if ! kill -0 "$emulator_pid" 2>/dev/null; then
    emulator_status=0
    wait "$emulator_pid" || emulator_status=$?
    boot_failure "Android emulator exited during boot (status $emulator_status; acceleration: ${acceleration[*]:-default})"
  fi
  (( SECONDS < deadline )) || boot_failure 'Android emulator did not complete boot in 15 minutes'
  sleep 5
done
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell rm -rf /sdcard/Download/engawa-phase7
if [[ -n "${SOAK_MINUTES:-}" ]]; then
  # Phase 7: 60+ minute continuous soak (single instrumentation class; metrics pulled before the emulator stops).
  gradle_args=()
  source ci/pcm-fixture.sh
  if [[ ${#gradle_args[@]} -eq 0 ]]; then
    # push-triggered soak: the workflow_dispatch-only helper did not prepare fixtures itself.
    if prepare_pcm; then
      gradle_args+=(-Pandroid.testInstrumentationRunnerArguments.engawaPcm=true -Pandroid.testInstrumentationRunnerArguments.engawaVad=true)
    else
      echo "::error::Verified PCM / Silero VAD fixtures unavailable; cannot run the soak"
      exit 1
    fi
  fi
  result=0
  ./gradlew :app:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=dev.muse.plus.ContinuousSoakTest \
    -Pandroid.testInstrumentationRunnerArguments.engawaSoak=true \
    -Pandroid.testInstrumentationRunnerArguments.engawaSoakMinutes="${SOAK_MINUTES}" \
    "${gradle_args[@]}" || result=$?
  mkdir -p build/phase7
  adb pull /sdcard/Download/engawa-phase7 build/phase7 >/dev/null 2>&1 || true
  exit "$result"
fi
if [[ -n "${COVIEW_MINUTES:-}" ]]; then
  # Phase 8 item 5: 30+ minute real-time co-viewing product trial (offline counting model; no paid API).
  result=0
  ./gradlew :app:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=dev.muse.plus.CoViewingProductDeviceTest \
    -Pandroid.testInstrumentationRunnerArguments.engawaCoViewing=true \
    -Pandroid.testInstrumentationRunnerArguments.engawaCoViewingMinutes="${COVIEW_MINUTES}" || result=$?
  mkdir -p build/phase7
  adb pull /sdcard/Download/engawa-phase7 build/phase7 >/dev/null 2>&1 || true
  exit "$result"
fi
if [[ -n "${TRIAL_MINUTES:-}" ]]; then
  # Phase 10: 15/31/61-minute real-time integrated companion trial (v3 + PersonalityLayer + CompanionMemory
  # over Android SQLite + EventTimeline + AdaptiveTurbo + RuntimeBudget; offline counting model, no paid API).
  result=0
  ./gradlew :app:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=dev.muse.plus.Phase10EndToEndTrialDeviceTest \
    -Pandroid.testInstrumentationRunnerArguments.engawaTrial=true \
    -Pandroid.testInstrumentationRunnerArguments.engawaTrialMinutes="${TRIAL_MINUTES}" || result=$?
  mkdir -p build/phase7
  adb pull /sdcard/Download/engawa-phase7 build/phase7 >/dev/null 2>&1 || true
  exit "$result"
fi
if [[ "${EXPERIENCE:-}" == 1 ]]; then bash ci/walk.sh; exit; fi
if [[ "${UPGRADE_CHECK:-}" == 1 ]]; then bash ci/check-upgrade.sh; exit; fi
# The upgrade test needs the 0.5.1 data written by ci/check-upgrade.sh; it runs only there.
gradle_args=(:app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.notClass=dev.muse.plus.UpgradeFrom051Test)
./gradlew -p tests/screen-fixture assembleDebug
adb install tests/screen-fixture/build/outputs/apk/debug/MuseFixture-debug.apk
# Android can discard an enabled-service entry for a package that is not installed yet.
# The isolated instrumentation run enables it after Gradle installs Muse+.
gradle_args+=(-Pandroid.testInstrumentationRunnerArguments.rebindFixtureService=true)
source ci/pcm-fixture.sh
result=0
./gradlew "${gradle_args[@]}" || result=$?
mkdir -p build/phase7
adb pull /sdcard/Download/engawa-phase7 build/phase7 >/dev/null 2>&1 || true
python3 - <<'PYTHON'
from collections import Counter
from pathlib import Path
import xml.etree.ElementTree as ET

totals = Counter()
screen_result = "not run"
viewing_result = "not run"
for path in Path("app/build/outputs/androidTest-results").rglob("TEST-*.xml"):
    for case in ET.parse(path).iter("testcase"):
        issue = next((child for child in case if child.tag in ("failure", "error", "skipped")), None)
        result = {"failure": "failed", "error": "failed", "skipped": "skipped"}[issue.tag] if issue is not None else "passed"
        totals[result] += 1
        if case.get("name") == "permittedReaderScreenReachesMockObservation":
            screen_result = result
        if case.get("name") == "periodicViewingReadsBothQuietCaptionsWithoutAnExtraAiEvaluation":
            viewing_result = result
        if result == "failed":
            message = issue.get("message") or (issue.text or "").split("\n", 1)[0]
            detail = (case.get("name", "") + ": " + message[:700]).replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
            print("::error::" + detail)

if totals:
    print(f"::notice::Android 15 device results: {totals['passed']} passed, "
          f"{totals['failed']} failed, {totals['skipped']} skipped; screen fixture: {screen_result}; "
          f"periodic captions: {viewing_result}")
PYTHON
exit "$result"
