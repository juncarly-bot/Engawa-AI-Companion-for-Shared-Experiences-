#!/usr/bin/env bash
# Upgrade check on a disposable emulator: the published 0.5.1-preview APK -> this build.
# Called by ci/run-android-tests.sh with UPGRADE_CHECK=1 after ci/prepare-upgrade.sh.
# A throwaway key made here signs every APK of the check, so that the same-key update path can be exercised;
# it is not the release key and is deleted with the temporary directory. Synthetic data only.
set -euo pipefail
[[ "$ANDROID_SERIAL" == emulator-5556 ]]
[[ $(adb shell getprop ro.kernel.qemu | tr -d '\r') == 1 || $(adb shell getprop ro.boot.qemu | tr -d '\r') == 1 ]]
: "${OLD_APK:?}" "${OLD_TEST_APK:?}" "${NEW_APK:?}" "${NEW_TEST_APK:?}"

pkg=dev.muse.plus
runner=dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
signer="$ANDROID_HOME/build-tools/35.0.0/apksigner"
lab=$(mktemp -d)
trap 'rm -rf "$lab"' EXIT
report=()

key() {
  local pass
  pass=$(python3 -c 'import secrets; print(secrets.token_hex(24))')
  keytool -genkeypair -storetype PKCS12 -keystore "$lab/$1.p12" -storepass "$pass" -alias check -keyalg RSA -keysize 3072 \
    -validity 2 -dname "CN=Engawa upgrade check (disposable)" >/dev/null 2>&1
  printf '%s\n' "$pass" > "$lab/$1.pass"  # apksigner reads one line per use of the file
}
sign() { # key input output
  "$signer" sign --ks "$lab/$1.p12" --ks-key-alias check --ks-pass "file:$lab/$1.pass" --out "$3" "$2"
}
expect_rejected() { # apk
  local out
  if out=$(adb install -r "$1" 2>&1); then echo "::error::An APK with another key replaced the installed app"; exit 1; fi
  grep -q INSTALL_FAILED_UPDATE_INCOMPATIBLE <<<"$out" || { echo "$out"; exit 1; }
}
instrument() { # class stage
  local out
  out=$(adb shell am instrument -w -e class "$1" ${2:+-e upgradeStage "$2"} "$runner" 2>&1 | tr -d '\r')
  printf '%s\n' "$out" | tail -40
  grep -q '^OK (1 test)' <<<"$out" || { echo "::error::$1 failed"; exit 1; }
}
done_marker() { # stage
  adb shell run-as "$pkg" test -f "files/upgrade-051/done-$1" || { echo "::error::stage $1 did not run (skipped?)"; exit 1; }
}

key check; key other
sign check "$OLD_APK" "$lab/old.apk"
sign check "$OLD_TEST_APK" "$lab/old-test.apk"
sign check "$NEW_APK" "$lab/new.apk"
sign check "$NEW_TEST_APK" "$lab/new-test.apk"
sign other "$NEW_APK" "$lab/other.apk"

# 1. The published 0.5.1 (CI debug key) cannot be updated by a build with any other key.
adb uninstall "$pkg" >/dev/null 2>&1 || true
adb install "$OLD_APK" >/dev/null
expect_rejected "$lab/new.apk"
adb uninstall "$pkg" >/dev/null
report+=("published 0.5.1-preview -> 0.6 with another key: rejected (INSTALL_FAILED_UPDATE_INCOMPATIBLE)")

# 2. 0.5.1 writes its own data, with the permissions a user would have granted.
adb install "$lab/old.apk" >/dev/null
adb install -r -t "$lab/old-test.apk" >/dev/null
adb shell pm grant "$pkg" android.permission.RECORD_AUDIO
adb shell pm grant "$pkg" android.permission.POST_NOTIFICATIONS
adb shell appops set "$pkg" SYSTEM_ALERT_WINDOW allow
adb shell settings put secure enabled_accessibility_services "$pkg/$pkg.ScreenAccess"
adb shell settings put secure accessibility_enabled 1
instrument dev.muse.plus.SeedFrom051#seedAsA051User
for f in export.json entries.json narrative.json prefs.json; do
  adb exec-out run-as "$pkg" cat "files/upgrade-051/$f" > "$lab/$f"
done
memories=$(python3 -c 'import json,sys; print(len(json.load(open(sys.argv[1]))))' "$lab/export.json")
report+=("0.5.1-preview wrote its data and exported $memories memories as JSON")

# 3. Another key still cannot replace it, and the data is untouched.
expect_rejected "$lab/other.apk"
adb shell run-as "$pkg" test -f databases/muse.db

# 4. Same key: update in place, then the 0.6 checks.
adb install -r "$lab/new.apk" >/dev/null
adb shell dumpsys package "$pkg" | grep -q 'versionName=0.6.0-dev'
adb install -r -t "$lab/new-test.apk" >/dev/null
instrument dev.muse.plus.UpgradeFrom051Test#updatedOver051 updated
done_marker updated
report+=("same-key update 0.5.1 -> 0.6.0-dev: data, settings, permissions, budget, device-only, retired-model question: passed")

# 5. Force stop: a new process reads the persona state back.
adb shell am force-stop "$pkg"
sleep 1
[[ -z $(adb shell pidof "$pkg" | tr -d '\r') ]]
instrument dev.muse.plus.UpgradeFrom051Test#restartedAfterForceStop restarted
done_marker restarted
report+=("persona state after force stop: identical")

# 6. The path for a 0.5.1 with another key: uninstall, fresh install, import the 0.5.1 JSON.
adb uninstall "$pkg" >/dev/null
adb install "$lab/new.apk" >/dev/null
adb shell run-as "$pkg" mkdir -p files/upgrade-051
adb shell -T "run-as $pkg sh -c 'cat > files/upgrade-051/export.json'" < "$lab/export.json"
instrument dev.muse.plus.UpgradeFrom051Test#reinstalledAndImported051Export reinstalled
done_marker reinstalled
report+=("fresh install + import of the 0.5.1 JSON: all $memories memories restored, no duplicates on a second import")

printf '%s\n' "${report[@]}"
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
  { echo "### Upgrade check: 0.5.1-preview -> 0.6.0-dev (Android 15 emulator)"; printf -- '- %s\n' "${report[@]}"; } >> "$GITHUB_STEP_SUMMARY"
fi
