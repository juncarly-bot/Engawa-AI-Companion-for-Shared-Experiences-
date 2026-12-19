set -eu
for pair in cpu:83cbfe0 gpu:fa72c5b;do
 d=.build/${pair%:*};mkdir -p "$d"
 git -C ../.. archive "${pair#*:}" research/personality-shared-memory-lab |tar -xf - -C "$d" --strip-components=2
done
git -C ../.. archive 9b9745e engawa/app/src/main/java/dev/engawa/episodic|tar -xf - -C .build
java -jar .build/ecj.jar -17 -warn:none -proc:none -d .build/classes $(find .build/engawa -name '*.java' ! -name AndroidSqliteStore.java) Probe.java
java -jar .build/ecj.jar -17 -proc:none -d .build/classes $(find .build/gpu -name TinyLinearModel.java)
d=.build/gpu/models/exported
for name in humor_candidate humor_gate reflection_selector memory_reranker;do
  java -cp .build/classes TinyLinearModel "$d/$name.tsv" "$d/parity_vectors.tsv" || test "$name" = memory_reranker
done > parity.txt
mkdir -p .build/check/scripts .build/check/models/exported
cp .build/gpu/scripts/export_parity_vectors.py .build/check/scripts/
cp "$d"/*.json .build/check/models/exported/
python3 .build/check/scripts/export_parity_vectors.py
java -cp .build/classes TinyLinearModel "$d/memory_reranker.tsv" .build/check/models/exported/parity_vectors.tsv > regenerated.txt
java -jar .build/ecj.jar -17 -proc:none -cp .build/classes -d .build/classes Lifecycle.java
java -cp .build/classes Lifecycle > lifecycle.txt
j=../../engawa/app/src/main/java/dev/muse/plus
java -jar .build/ecj.jar -17 -warn:none -proc:none -cp .build/json.jar -d .build/classes "$j/Rules.java" "$j/MemoryRank.java" Legacy.java
