#!/usr/bin/env bash
# Render the production activity outside the app test suite. Keep private images outside Git.
set -eu
cd "$(dirname "$0")/../.."
assets=$(realpath "${1:-app/src/main/assets}")
test -f "$assets/engawa/expansion/manifest-expansion.json"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
dest="$work/app/src/test/java/dev/muse/plus"
mkdir -p "$dest"
cp settings.gradle gradle.properties "$work/"
if [[ "$assets" == "$(realpath app/src/main/assets)" ]]; then
    ln -s "$PWD/app/src/main" "$work/app/src/main"
else
    cp -R app/src/main "$work/app/src/main"
    rm -rf "$work/app/src/main/assets/engawa"
    cp -R "$assets/engawa" "$work/app/src/main/assets/"
fi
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
./gradlew -p "$work" :app:testDebugUnitTest
echo "$PREVIEWS"
