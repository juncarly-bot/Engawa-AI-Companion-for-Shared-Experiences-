#!/bin/bash
set -eu
cd "$(dirname "$0")"
mkdir -p .build
if [ ! -f .build/lme ];then curl -fLsS https://huggingface.co/datasets/xiaowu0162/longmemeval-cleaned/resolve/98d7416c24c778c2fee6e6f3006e7a073259d48f/longmemeval_oracle.json -o .build/lme;fi
python3 data.py
python3 phase.py
if command -v javac >/dev/null;then cc=(javac --release 17);else
test -f .build/ecj.jar || curl -fsSL https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.38.0/ecj-3.38.0.jar -o .build/ecj.jar
echo '97c566b120009c203a2fc8b291f4a9adbc171cf1ccb70f06f6b4e1828c00ce8e  .build/ecj.jar'|sha256sum -c -
cc=(java -jar .build/ecj.jar -17 -proc:none)
fi
"${cc[@]}" -encoding UTF-8 -d .build *.java .build/Phase.java
java -ea -Xmx192m -cp .build lab.Bench
python3 paired.py
java -ea -Xmx192m -cp .build lab.Checks
python3 audit.py
bash patch_test.sh
java -ea -cp .build lab.EnvelopeTest > transport.csv
java -ea -Xmx192m -cp .build lab.Stress
