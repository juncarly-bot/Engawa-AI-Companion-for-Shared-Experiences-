#!/bin/bash
set -eu
cd "$(dirname "$0")/.."
J=../../../engawa/app/src/main/java/dev/muse/plus
mkdir -p .build/policy
echo 'package android.os; public final class PowerManager {public static final int THERMAL_STATUS_LIGHT=1,THERMAL_STATUS_MODERATE=2,THERMAL_STATUS_SEVERE=3;}' > .build/PowerManager.java
java -jar .build/ecj.jar -17 -proc:none -d .build/policy android/*.java .build/PowerManager.java "$J/RuntimeBudget.java"
java -ea -cp .build/policy dev.muse.plus.CheckPolicy
