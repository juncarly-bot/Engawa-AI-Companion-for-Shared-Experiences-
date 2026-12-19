#!/bin/bash
set -eu
cd "$(dirname "$0")"
here=$PWD
bash dependencies.sh
j=engawa/app/src/main/java/dev/muse/plus
(cd ../../.. && git apply --check "$here/renderer.patch")
t=$(mktemp -d .build/java.XXXXXX)
mkdir -p "$t/$j"
cp ../../../$j/{MascotTrack,WebpMascot,BodyMotion,Expansion}.java "$t/$j/"
patch -d "$t" -p1 <renderer.patch
! grep 'blink_overlay\|render(c, blendPath)' "$t/$j/WebpMascot.java"
cat > "$t/Test.java" <<'JAVA'
package dev.muse.plus;
class Test {
 public static void main(String[] args)throws Exception{
  var track=new MascotTrack(new org.json.JSONObject());
  for(String id:new String[]{"angry","confused","smug","pout","curious"}){
   assert track.choose(100,id,"",0,false,true,"talk_large").path().equals("expressions/"+id);
   assert track.choose(200,id,"",0,false,true,"talk_small").path().equals("expressions/"+id);
   assert track.choose(300,id,"read",0,false,true,"talk_small").path().equals("poses/read");
  }
 }
}
JAVA
unzip -q .build/sdk.jar "android/*" -d "$t"
java -jar .build/ecj.jar -17 -proc:none -cp .build/json.jar:"$t" -d "$t" "$t/$j/"*.java "$t/Test.java"
java -ea -cp "$t":.build/json.jar dev.muse.plus.Test
