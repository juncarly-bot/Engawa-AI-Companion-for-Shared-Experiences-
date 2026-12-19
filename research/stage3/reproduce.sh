#!/usr/bin/env bash
# From research/stage3, with dependencies installed. Does not run any training.
set -euo pipefail
here=$PWD
export PYTHONHASHSEED=0 OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=2 HF_HUB_OFFLINE=1 CUDA_VISIBLE_DEVICES=''
root=$(mktemp -d)
echo "Disposable workspace $root"
export USERPROFILE=$root
rev=33580f3f49411eda05adfb9d476798b6b2dcd220
mkdir "$root/src"
git -C ../.. archive "$rev" research/continuous-cognition-lab engawa/app/src/main/java | tar -x -C "$root/src"
cp -r "$root/src" "$root/replay"
cd "$root"
jar=.gradle/caches/modules-2/files-2.1/org.json/json/json-20240303.jar
mkdir -p "$(dirname "$jar")"
curl -fsSL https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar -o "$jar"
curl -fsSL https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.38.0/ecj-3.38.0.jar -o ecj.jar
echo "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed  $jar" | sha256sum -c -
echo '97c566b120009c203a2fc8b291f4a9adbc171cf1ccb70f06f6b4e1828c00ce8e  ecj.jar' | sha256sum -c -
lab=research/continuous-cognition-lab/stage2
cd "$root/replay/$lab"
java -jar "$root/ecj.jar" -17 -proc:none -encoding UTF-8 -cp "$root/$jar" -d java/classes ../../../engawa/app/src/main/java/dev/muse/plus/{Rules,CallBudget,MemoryRank,MemoryIndex,NarrativeRecall}.java java/dev/muse/plus/*.java
python "$here/probes.py"
python scripts/run_stage2_controlled.py
python scripts/run_stage2_independent.py
python scripts/run_stage2_memory_retention.py
python scripts/evaluate_teacher_stage2.py
for i in {0..9}; do
  PYTHONHASHSEED=$i python scripts/run_stage2_autonomy.py >"$root/auto$i"
  tail -14 "$root/auto$i" | grep interruption_rate
done
if [[ -n "${RURI:-}" ]]; then
  echo "e94155e342cbfc33280c345c6e2912905fb5de6e1a3adeb938f395aafd2f8832  $RURI/model.safetensors" | sha256sum -c -
  python scripts/run_stage2_independent.py --embed-model "$RURI" --output independent_dense
  cd "$root/src/$lab"
  python "$here/dense.py" "$RURI" >"$root/dense.out"
  python "$here/audit.py" "$root/dense.out" "$root/replay/$lab"
else
  cd "$root/src/$lab"
  python "$here/audit.py"
fi
