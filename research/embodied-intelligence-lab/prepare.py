"""Construct JVM-only edges from the exact production source."""
from pathlib import Path
j=Path('../../engawa/app/src/main/java/dev/muse/plus')
tmp=Path('.build');tmp.mkdir(exist_ok=True)
(t:=tmp/'PowerManager.java').write_text('package android.os; public final class PowerManager {public static final int THERMAL_STATUS_LIGHT=1, THERMAL_STATUS_MODERATE=2, THERMAL_STATUS_SEVERE=3;}')
for name,start,end in [('AutonomyBridge','    static String gestureCue(', '    static List<String> distinct('),('AutonomyPersona','    static final List<String> BASE_ANIMATIONS','    static String validAnimation(')]:
    s=(j/(name+'.java')).read_text()
    (tmp/(name+'.java')).write_text('package dev.muse.plus; import java.util.*; final class '+name+' {\n'+s[s.index(start):s.index(end,s.index(start))]+'}\n')
