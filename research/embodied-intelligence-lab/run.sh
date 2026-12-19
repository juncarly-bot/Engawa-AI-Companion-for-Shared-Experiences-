#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
python3 catalog.py
python3 prepare.py
jar=${JSON_JAR:-.build/json.jar}
if ! test -f "$jar";then
 curl -fsSL https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar -o "$jar"
fi
echo "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed  $jar"|sha256sum -c -
J=../../engawa/app/src/main/java/dev/muse/plus
compiler=(javac --release 17)
if ! command -v javac >/dev/null;then
 test -f .build/ecj.jar || curl -fsSL https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.38.0/ecj-3.38.0.jar -o .build/ecj.jar
 echo "97c566b120009c203a2fc8b291f4a9adbc171cf1ccb70f06f6b4e1828c00ce8e  .build/ecj.jar"|sha256sum -c -
 compiler=(java -jar .build/ecj.jar -17 -proc:none)
fi
"${compiler[@]}" -encoding UTF-8 -cp "$jar" -d .build .build/*.java "$J"/{BodyMotion,BodyReflex,BodyPresence,EmotionContinuity,ViewingPosture,RuntimeBudget,MascotTrack,Expansion}.java *.java
java -Xms64m -Xmx192m -ea -cp ".build:$jar" dev.muse.plus.Lab "$@"
python3 diagnostics.py
