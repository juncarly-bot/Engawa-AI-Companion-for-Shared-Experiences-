from pathlib import Path
s=Path('../../engawa/app/src/main/java/dev/muse/plus/EventTimeline.java').read_text()
Path('.build/Phase.java').write_text('''package lab;
import java.util.*;
import java.text.Normalizer;
class Phase {
 static final double AUDIO_PROMPT_MIN_CONFIDENCE=.45;
 int promptSkippedLowConfidence,promptDeduped;
 record Attr(){String optString(String a,String b){return b;}}
 static class CommonEvent {
  String eventId,eventType,source,state,body;long mediaMs;double confidence;
  List<String> entityIds=List.of(); Attr attributes=new Attr();
  String text(){return body;}boolean isHypothesis(){return !state.equals("fact");}
  CommonEvent(Context.E e){eventId=e.id();eventType=e.kind();source=e.src();state=e.type();mediaMs=e.time();body=e.text();confidence=e.conf();}
 }
 List<CommonEvent> pool=new ArrayList<>();
 List<CommonEvent> visible(long t,long cap){return pool;}
'''+s[s.index('    synchronized String promptContext'):s.index('    }',s.index('        return out;',s.index('    private static Set<String> bigrams')))+5]+'\n}')
