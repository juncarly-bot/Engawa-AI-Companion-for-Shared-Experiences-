#!/usr/bin/env bash
set -euo pipefail
# Called only on a disposable fresh AVD from run-android-tests.sh.
[[ $ANDROID_SERIAL == emulator-5556 ]]
adb shell getprop | grep -E "\[(ro.boot.qemu|ro.kernel.qemu)\]: \[1\]"
mkdir -p build/walk
adb shell wm size 1080x2160
adb shell wm density 420
adb install app/build/outputs/apk/debug/app-debug.apk
adb install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb install tests/screen-fixture/build/outputs/apk/debug/MuseFixture-debug.apk
adb shell appops set dev.muse.plus SYSTEM_ALERT_WINDOW allow
adb shell pm grant dev.muse.plus android.permission.POST_NOTIFICATIONS
adb shell run-as dev.muse.plus mkdir -p no_backup/qwen/2B shared_prefs
adb shell -T "run-as dev.muse.plus sh -c 'cat > no_backup/qwen/2B/weights.gguf'" < "$RUNNER_TEMP/model"
adb shell run-as dev.muse.plus sha256sum no_backup/qwen/2B/weights.gguf | grep "$(python3 ci/qwen_file.py 2B | cut -d' ' -f3)"
# Only the prepared model, requested reaction preset and playback opt-out. No consent or app list.
adb shell -T "run-as dev.muse.plus sh -c 'cat > shared_prefs/muse.xml'" <<'XML'
<map><string name="mode">embedded</string><string name="embeddedModel">2B</string>
<boolean name="audioContext" value="false"/><string name="reactionPreset">lively</string>
<string name="talkStyle">lively</string><int name="frequency" value="76"/><int name="bubbleGapSeconds" value="40"/></map>
XML
adb shell settings put system screen_off_timeout 1800000
adb shell settings put secure enabled_accessibility_services dev.muse.plus/dev.muse.plus.ScreenAccess
adb shell settings put secure accessibility_enabled 1
adb shell am instrument -w -e experience true -e class dev.muse.plus.WalkTest dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner | tee build/walk/run.txt
adb exec-out run-as dev.muse.plus tar cf - cache/walk | tar xf - -C build/walk
grep -F 'OK (1 test)' build/walk/run.txt
