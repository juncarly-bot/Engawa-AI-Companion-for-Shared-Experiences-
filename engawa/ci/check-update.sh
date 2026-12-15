#!/usr/bin/env bash
# Disposable signing identity and synthetic data only. No production keys here.
set -euo pipefail
[[ "$ANDROID_SERIAL" = emulator-5556 ]]
adb shell getprop | grep -E "\[(ro.boot.qemu|ro.kernel.qemu)\]: \[1\]"
lab=$(mktemp -d)
trap 'rm -rf "$lab"' EXIT
export ENGAWA_SIGNING_SEED=$(openssl rand -hex 48)
pin=$(python3 ci/sign_preview.py app/build/outputs/apk/debug/app-debug.apk "$lab/first.apk" bootstrap)
python3 ci/sign_preview.py app/build/outputs/apk/debug/app-debug.apk "$lab/second.apk" "$pin"
if ENGAWA_SIGNING_SEED=$(openssl rand -hex 48) python3 ci/sign_preview.py app/build/outputs/apk/debug/app-debug.apk "$lab/wrong.apk" "$pin"; then exit 1; fi
unset ENGAWA_SIGNING_SEED
adb install "$lab/first.apk"
adb shell run-as dev.muse.plus mkdir -p databases shared_prefs
python3 - "$lab" <<'PY'
import sqlite3,pathlib,sys
path=pathlib.Path(sys.argv[1])
with sqlite3.connect(path/'sample.db') as db:
    db.execute('create table episode(text)')
    db.execute("insert into episode values ('灯台の約束')")
(path/'check.xml').write_text('<map><boolean name="turbo" value="true"/></map>')
PY
for pair in databases/sample.db shared_prefs/check.xml; do
  adb shell -T "run-as dev.muse.plus sh -c 'cat > $pair'" < "$lab/${pair##*/}"
done
adb install -r "$lab/second.apk"
for pair in databases/sample.db shared_prefs/check.xml; do
  adb exec-out run-as dev.muse.plus cat "$pair" | cmp - "$lab/${pair##*/}"
done
echo "Two independent signatures, reinstall preserved database and preferences"
