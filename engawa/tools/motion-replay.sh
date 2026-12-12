#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")/.."
classes=app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
javac -cp "$classes" -d "$scratch" tools/MotionReplay.java tools/PolicyReplay.java
java -cp "$classes:$scratch" dev.muse.plus.MotionReplay
java -cp "$classes:$scratch" dev.muse.plus.PolicyReplay
