import dev.engawa.episodic.*;
import java.io.*;
import java.util.*;
public class Probe {
 static EpisodicMemoryEngine engine(){return new EpisodicMemoryEngine(new InMemoryStore(),new EngineConfig());}
 static long add(EpisodicMemoryEngine e,String x,long t){
 var r=new RememberRequest().text(x);r.allowMerge=false;return e.remember(r,t).id;}
 public static void main(String[] args)throws Exception{
 long start=1000000000L;
 if(args.length==0){
 var br=new BufferedReader(new InputStreamReader(System.in));
 for(String s;(s=br.readLine())!=null;)try(var e=engine()){
 var f=s.split("\t");long now=start+Long.parseLong(f[3])*86400000;
 long a=add(e,f[0],start),b=add(e,f[1],now-1);
 var r=e.recall(RecallQuery.of(f[2],now).limit(6));
 System.out.println(r.abstained||r.hits.isEmpty()?"-":r.hits.get(0).record.id==a?"a":"b");
 }return;}
 int n=Integer.parseInt(args[0]);var e=engine();e.beginBatch();
 long a=add(e,"白波 北門で青鍵",start);
 for(int i=1;i<n;i++)add(e,"白波 南門で赤鍵 記録"+i,start+i);
 long now=start+86400000L;e.endBatch(now);
 long[] times=new long[20];int hit=0,miss=0,hold=0;
 for(int i=-2;i<20;i++){
 long t=System.nanoTime();var r=e.recall(RecallQuery.of("白波 北門で拾ったもの",now+i+3).limit(6));
 if(i<0)continue;times[i]=System.nanoTime()-t;
 if(r.abstained||r.hits.isEmpty())hold++;else if(r.hits.get(0).record.id==a)hit++;else miss++;
 }
 var stats=e.stats();Arrays.sort(times);System.out.println(n+","+times[9]/1e6+","+times[18]/1e6+","+hit+","+miss+","+hold+","+stats.hot+","+stats.cold);
 }}
