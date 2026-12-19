package lab;
import static lab.Context.*;
import java.util.*;
import java.nio.file.*;
import java.io.*;
class Checks {
 static E e(int n,long t,String status,String text){return new E("r"+n,t,t,"event","timeline",status,"",.9,.5,"fact",0,text,.1);}
 static Request q(long t,boolean ask,boolean consent,boolean busy,int level){return new Request("根拠は？","確認",t,t,ask,consent,busy,level,true,false);}
 static void tests(){
  var a=e(1,0,"valid","現在");var b=e(2,1,"valid","訂正");
  var r=q(5,true,true,true,0);var p=dynamic(List.of(a),r,512);
  assert p.action().equals("answer")&&p.level()==1&&!p.image();
  var plus=dynamic(List.of(a,b),r,512);
  assert grounded(p,List.of("r1"))&&!grounded(p,List.of("r2"));
  assert transmit(plus,p,true,1,1).payload().equals(plus.header()+line(b));
  assert transmit(plus,p,false,1,1).payload().equals(plus.full());
  assert transmit(p,plus,true,1,1).replace()&&transmit(plus,p,true,2,1).replace();
  assert dynamic(List.of(a),q(6,true,false,false,4),4096).full().isEmpty();
  assert dynamic(List.of(a),q(6,false,true,false,0),4096).action().equals("body");
  assert dynamic(List.of(a),q(6,false,true,true,4),4096).action().equals("defer");
  var ideas=new Ideas();
  assert ideas.propose(a,q(20,false,true,false,1)).action().equals("thought");
  assert ideas.propose(a,q(21,false,true,false,1)).action().equals("watch");
  assert ideas.propose(a,r).action().equals("answer");
  var invalid=List.of(e(3,6,"valid","未来"),e(4,1,"deleted","削除"),e(5,1,"superseded","旧"),
   new E("r6",0,6,"ASR","audio","valid","",1,1,"fact",0,"遅延",1),
   new E("r7",6,0,"OCR","visual","valid","",1,1,"fact",0,"先読み",1),
   new E("r8",1,1,"OCR","visual","valid","",1,1,"fact",2,"失効",1));
  for(char m:"ABCDEFGH".toCharArray()){
   var all=new ArrayList<>(invalid);all.add(a);
   assert compile(all,r,m,512,Bench::phase).full().equals(compile(List.of(a),r,m,512,Bench::phase).full());
  }
  Adapter port=new Adapter();long epoch=port.change(true);
  var plan=port.plan(epoch,q(5,false,true,false,0),List.of(a),a,"読書",0,false,false,false,512);
  assert plan.motion()!=null&&plan.packet()==null;
  port.change(false);assert !port.valid(plan);
  for(int level=1;level<=4;level++)assert dynamic(List.of(a),q(5,true,true,false,level),4096).tokens()<=budget(level);
  System.out.println("guards OK");
 }
 static long heap(){System.gc();return Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();}
 public static void main(String[] args)throws Exception{
  tests();
  ArrayDeque<E> window=new ArrayDeque<>();var ideas=new Ideas();
  int[] cuts={15,60,480,43200,525600};
  int calls=0,repeat=0,previous=0;
  try(var w=new PrintWriter("stability.csv")){
   w.println("minutes,stored,serializedBytes,heapAfterGcB,probes,totalProbes,peakUnits,p95ms,suppressedRepeats");
   for(int cut:cuts){
    List<Long> latencies=new ArrayList<>();int peak=0;
    for(int i=previous+1;i<=cut;i++){
     long now=i*60000L;
     if(i%31==0)window.removeIf(x->x.id().equals("r"+(now/60000-1)));
     var x=e(i,now,"valid","話題"+(i%37)+" 進行 "+i);
     if(window.size()==128)window.removeFirst();window.add(x);
     var r=q(now,false,true,false,2);
     assert ideas.propose(x,r).action().equals("thought");
     if(ideas.propose(x,r).action().equals("watch"))repeat++;
     if(i<=480||i%360==0||i==cut){
      long t=System.nanoTime();var pkt=dynamic(new ArrayList<>(window),r,512);
      latencies.add(System.nanoTime()-t);calls++;
      assert pkt.rows().containsKey(x.id());
      for(String id:pkt.rows().keySet()){
       int n=Integer.parseInt(id.substring(1));
       assert i-n<134&&!(n%31==30&&n<i);
      }
      peak=Math.max(peak,pkt.tokens());
     }
    }
    Collections.sort(latencies);
    Path path=Path.of(".build/window");
    Files.writeString(path,window.stream().map(Context::line).reduce("",String::concat));
    w.println(cut+","+window.size()+","+Files.size(path)+","+heap()+","+latencies.size()+","+calls+","+peak+","+latencies.get((int)Math.ceil(.95*latencies.size())-1)/1e6+","+repeat);
    previous=cut;
   }
  }
 }
}
