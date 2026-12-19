import dev.engawa.episodic.*;
public class Lifecycle {
 public static void main(String[]args){
  try(var e=Probe.engine()){
   long now=1000000000;
   long a=Probe.add(e,"白波 森の合言葉は月",now);
   long b=Probe.add(e,"白波 森の合言葉は月という要約",now+1);
   if(!e.delete(a,now+2))throw new AssertionError();
   for(var h:e.recall(RecallQuery.of("白波 森の合言葉は月",now+3)).hits)
    System.out.println(h.record.id==b?"unlinked_summary_returned":"other");
   e.eraseAll();
   System.out.println("after_erase="+e.recall(RecallQuery.of("白波 森の合言葉は月",now+4)).hits.size());
  }
 }
}
