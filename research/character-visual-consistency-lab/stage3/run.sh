#!/bin/bash
set -eu
cd "$(dirname "$0")"
mkdir -p .build
bash ../stage2/dependencies.sh
python3 extract.py
java -jar .build/ecj.jar -17 -proc:none -d .build *.java
java -ea -cp .build lab.Audit > timing.csv
python3 compare.py
python3 metrics.py
python3 coverage.py
bash android/verify.sh
