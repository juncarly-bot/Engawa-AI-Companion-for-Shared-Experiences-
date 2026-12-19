package lab;
import java.util.*;
import java.nio.file.*;
import java.io.*;
import static lab.Context.*;
class Bench {
 static Map<String,String> phase(List<E> rows){
  Phase p=new Phase();Map<String,String> result=new LinkedHashMap<>();
  rows.stream().filter(e->e.src().equals("memory")).sorted(Comparator.comparingDouble(E::relevance).reversed()).limit(4).forEach(e->result.put(e.id(),line(e)));
  for(E e:rows)if(!e.src().equals("memory"))p.pool.add(new Phase.CommonEvent(e));
  for(String s:p.promptContext(0,0,6).split("\n"))if(s.startsWith("["))result.put(s.substring(1,s.indexOf(']')),s+"\n");
  return result;
 }
 static PrintWriter log;
 static PrintWriter autoLog;
 static void run(String[] q,List<E> rows){
  Request r=new Request(q[5],q[4],Long.parseLong(q[2]),Long.parseLong(q[3]),true,true,false,3,false,false);
  int level=switch(r.purpose()){case "因果","予想","伏線"->3;case "学習","意見"->4;default->2;};
  var auto=dynamic(rows,new Request(r.question(),r.purpose(),r.now(),r.cap(),true,true,false,level,false,false),4096);
  autoLog.println(q[1]+"\t"+level+"\t"+auto.tokens()+"\t"+String.join(",",auto.rows().keySet()));
  for(int cap:new int[]{256,512,1024,2048,4096}){
   for(char m:"ABCDEFGH".toCharArray()){
    long t=System.nanoTime();Packet packet=compile(rows,r,m,cap,Bench::phase);long ns=System.nanoTime()-t;
    assert packet.tokens()<=cap&&units(packet.full())<=cap;
    List<String> full=new ArrayList<>();
    for(E e:rows)if(packet.rows().containsKey(e.id())){
     assert e.visible(r.now(),r.cap());
     if(packet.rows().get(e.id()).contains(clean(e.text())))full.add(e.id());
    }
    log.println(q[1]+"\t"+m+"\t"+cap+"\t"+packet.tokens()+"\t"+ns+"\t"+String.join(",",packet.rows().keySet())+"\t"+String.join(",",full));
   }
  }
 }
 public static void main(String[] a)throws Exception{
  Locale.setDefault(Locale.ROOT);
  String[] q=null;List<E> rows=new ArrayList<>();Set<String> grams=null;
  try(var autoWriter=new PrintWriter(".build/auto");var in=Files.newBufferedReader(Path.of(".build/input"));var writer=new PrintWriter(".build/out")){
   log=writer;autoLog=autoWriter;String s;
   while((s=in.readLine())!=null){
    var x=s.split("\t",-1);
    if(x[0].equals("Q")){
     if(q!=null)run(q,rows);
     q=x;rows.clear();grams=grams(q[5]);
    }else rows.add(new E(x[1],Long.parseLong(x[2]),Long.parseLong(x[3]),x[4],x[5],x[6],x[7],Double.parseDouble(x[8]),Double.parseDouble(x[9]),x[10],Long.parseLong(x[11]),x[12],overlap(grams,x[12])));
   }
   run(q,rows);
  }
 }
}
