#!/bin/bash
set -eu
mkdir -p .build
fetch(){
 test -f .build/$1.jar || curl -fsSL "https://repo.maven.apache.org/maven2/$2" -o ".build/$1.jar"
 echo "$3  .build/$1.jar"|sha256sum -c -
}
fetch ecj org/eclipse/jdt/ecj/3.38.0/ecj-3.38.0.jar 97c566b120009c203a2fc8b291f4a9adbc171cf1ccb70f06f6b4e1828c00ce8e
fetch json org/json/json/20240303/json-20240303.jar 3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed
fetch sdk org/robolectric/android-all/4.4_r1-robolectric-1/android-all-4.4_r1-robolectric-1.jar d41d3ffa6c89398c9e8c3c3659de405994151c040b4a898fc4c885c226732e28
