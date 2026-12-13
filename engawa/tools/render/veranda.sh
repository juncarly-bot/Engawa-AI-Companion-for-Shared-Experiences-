#!/usr/bin/env bash
# Render the production activity outside the app test suite. Keep private images outside Git.
set -eu
cd "$(dirname "$0")/../.."
assets=$(realpath "${1:?provide staged asset directory}")
test -f "$assets/engawa/expansion/manifest-expansion.json"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
dest="$work/app/src/test/java/dev/muse/plus"
mkdir -p "$dest"
cp settings.gradle gradle.properties "$work/"
ln -s "$PWD/app/src/main" "$work/app/src/main"
cp tools/render/SceneTest.java "$dest/"
cp app/build.gradle "$work/app/"
cat >>"$work/app/build.gradle" <<'GRADLE'
dependencies {testImplementation 'org.robolectric:robolectric:4.14.1'}
android.testOptions.unitTests.includeAndroidResources=true
android.testOptions.unitTests.all {
    if(System.getenv("ROBO_JARS"))systemProperty 'robolectric.dependency.dir',System.getenv("ROBO_JARS")
}
GRADLE
export PREVIEWS=$(mktemp -d)
./gradlew -p "$work" -PengawaPrivateAssets="$assets" :app:testDebugUnitTest
echo "$PREVIEWS"
