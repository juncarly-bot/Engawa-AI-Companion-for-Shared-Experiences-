#!/usr/bin/env bash
# Run the production drawable against privately staged WebP files, outside the app build.
set -eu
cd "$(dirname "$0")/../.."
export ARTWORK="$(realpath "${1:?provide staged asset directory}")"
test -f "$ARTWORK/engawa/expansion/manifest-expansion.json"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work"/app/src/{test,main}/java/dev/muse/plus
cp settings.gradle gradle.properties "$work/"
cp tools/render/DrawTest.java "$work/app/src/test/java/dev/muse/plus/"
cp app/src/main/java/dev/muse/plus/{WebpMascot,BodyMotion,Expansion,MascotTrack}.java "$work/app/src/main/java/dev/muse/plus/"
echo '<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application/></manifest>' >"$work/app/src/main/AndroidManifest.xml"
cp tools/render/render.gradle "$work/app/build.gradle"
./gradlew -p "$work" :app:testDebugUnitTest
grep 'rendered ' "$work"/app/build/test-results/testDebugUnitTest/*.xml
