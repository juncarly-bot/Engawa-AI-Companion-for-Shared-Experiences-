package lab;
import static lab.Context.*;
import java.util.*;
/** No network. Recreate for each work/persona. Invalidate before processing changes. */
public final class Adapter {
 private final Ideas ideas=new Ideas();
 private long epoch;
 private boolean allowed;
 public synchronized long change(boolean consent){ideas.reset();allowed=consent;return ++epoch;}
 public record Plan(long epoch,Packet packet,Idea idea,Motion motion){}
 public synchronized Plan plan(long generation,Request r,List<E> rows,E current,String activity,
    int thermal,boolean saving,boolean userSpeaking,boolean speaking,int limit){
  if(!allowed||!r.consent()||generation!=epoch)throw new IllegalStateException("revoked");
  Idea idea=r.asked()?new Idea("answer",r.purpose(),""):ideas.propose(current,r);
  boolean body=idea.action().equals("body");
  Motion event=body?new Motion(r.now(),current.id(),"flash",activity,"","",0,0,thermal,userSpeaking,speaking,saving):null;
  if(!r.asked()&&!idea.action().equals("thought"))return new Plan(epoch,null,idea,event);
  Request actual=new Request(r.question(),idea.purpose(),r.now(),r.cap(),r.asked(),r.consent(),r.busy(),r.complexity(),r.imageNeeded(),r.imageAllowed());
  return new Plan(epoch,dynamic(rows,actual,limit),idea,event);
 }
 public synchronized boolean valid(Plan plan){return allowed&&plan.epoch()==epoch;}
 public static int depth(boolean asked,boolean salient,boolean related,boolean cause,boolean conflicting){
  return conflicting?4:cause?3:related?2:salient||asked?1:0;
 }
}
