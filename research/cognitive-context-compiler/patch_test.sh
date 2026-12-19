#!/bin/bash
set -eu
cd "$(dirname "$0")"
root=engawa/app/src/main/java/dev/muse/plus
src=$PWD
(cd ../.. && git apply --check "$src/phase11.patch")
temp=$(mktemp -d .build/patch.XXXXXX)
mkdir -p "$temp/$root"
cp "../../$root/ApiCostGate.java" "$temp/$root/"
patch -p1 -d "$temp" <phase11.patch
cat > "$temp/Test.java" <<'JAVA'
package dev.muse.plus;
class Test {
 public static void main(String[] args) {
  assert !ApiCostGate.acceptContext(true,false,3,3,5,6,256,512);
  assert !ApiCostGate.acceptContext(true,true,3,4,5,6,256,512);
  assert !ApiCostGate.acceptContext(true,true,3,3,7,6,256,512);
  assert !ApiCostGate.acceptContext(true,true,3,3,5,6,513,512);
  assert !ApiCostGate.acceptContext(false,true,3,3,5,6,256,512);
  assert ApiCostGate.acceptContext(true,true,3,3,5,6,256,512);
 }
}
JAVA
if command -v javac >/dev/null;then cc=(javac --release 17);else cc=(java -jar .build/ecj.jar -17 -proc:none);fi
"${cc[@]}" -d "$temp" "$temp/$root/ApiCostGate.java" "$temp/Test.java"
java -ea -cp "$temp" dev.muse.plus.Test
