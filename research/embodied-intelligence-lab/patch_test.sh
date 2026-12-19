#!/bin/bash
set -eu
cd "$(dirname "$0")"
base=$PWD
(cd ../.. && git apply --check "$base/patches/evidence.patch")
dir=$(mktemp -d .build/check.XXXXXX)
j=engawa/app/src/main/java/dev/muse/plus
mkdir -p "$dir/$j"
cp ../../$j/{BodyReflex,BodyPresence}.java "$dir/$j/"
patch -d "$dir" -p1 < patches/evidence.patch
cat > "$dir/Test.java" <<'JAVA'
package dev.muse.plus;
class Test {
 public static void main(String[] args){
  var gate=new BodyEvidenceGate();
  var r=new BodyReflex();
  var p=new BodyPresence();
  var in=new BodyReflex.Inputs("ゲーム","win","",true,false,false,"",.9,false,false,false,false);
  var a=new BodyPresence.Inputs(10,"ゲーム","",false,false,false,true,false,false,false,false,true,false,true,false,false);
  assert r.choose(0,in,gate,"a")!=null;
  assert !gate.contains(1,"a");
  gate.commit(1,"a");
  assert p.tick(a,BodyPresence.Result.WIN,gate,"a")==null;
  assert p.tick(a,BodyPresence.Result.WIN,gate,"b")!=null;
  assert !gate.contains(30001,"a");
  gate.commit(30001,"a");gate.reset();assert !gate.contains(30002,"a");
 }
}
JAVA
if command -v javac >/dev/null;then compiler=(javac --release 17);else compiler=(java -jar .build/ecj.jar -17 -proc:none);fi
"${compiler[@]}" -encoding UTF-8 -cp .build -d "$dir" "$dir/$j/"*.java "$dir/Test.java"
java -ea -cp "$dir:.build" dev.muse.plus.Test
echo 'patch OK'
