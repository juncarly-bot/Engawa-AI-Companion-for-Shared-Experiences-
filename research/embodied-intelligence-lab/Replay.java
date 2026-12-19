package dev.muse.plus;
import java.io.*;
import java.util.*;
import java.lang.management.ManagementFactory;
import static dev.muse.plus.Scheduler.*;
class Replay {
    static final com.sun.management.ThreadMXBean bean=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
    static long allocated(){return bean.getThreadAllocatedBytes(Thread.currentThread().getId());}
    static long used(){System.gc();return Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();}
    static long q(long[] x,int n,double p){return x[Math.max(0,(int)Math.ceil(n*p)-1)];}
    static String bench(char model,int hours,Preference pref)throws Exception{
        Scheduler s=new Scheduler(model,pref,false);
        int count=hours==0?36000:hours*216000;
        long[] times=new long[count/30+10];
        int n=0,maxSeen=0,maxQueue=0,overlap=0,lost=0,measured=0;
        long before=used(),mem=allocated(),cpu=bean.getCurrentThreadCpuTime(),start=System.nanoTime(),decisions=0;
        String lastOutcome="";long next=0;int cursor=0,row=0,cycle=0;
        for(int f=0;f<count;f++){
            long t=f*1000L/60;
            if(t>=next){
                var seq=Lab.scenes.get(cursor).inputs();var o=seq.get(row).e();
                var e=new Event(t,cycle+"/"+cursor+"/"+o.evidence(),o.kind(),o.activity(),o.semantic(),o.emotion(),o.side(),o.vertical(),o.thermal(),o.userSpeaking(),o.speaking(),o.powerSave());
                boolean valid=(o.kind().equals("win")||o.kind().equals("loss"))&&!lastOutcome.equals(e.evidence())&&!s.paused;
                if(valid)lastOutcome=e.evidence();
                if(s.active!=null)overlap++;
                long a=System.nanoTime();s.event(e);long dt=System.nanoTime()-a;
                times[n++]=dt;decisions+=dt;
                if(valid){measured++;if((!s.source.equals(e.evidence())||s.active==null)&&s.queue.stream().noneMatch(c->c.source().equals(e.evidence())))lost++;}
                maxSeen=Math.max(maxSeen,s.seen.size());maxQueue=Math.max(maxQueue,s.queue.size());
                row++;
                if(row<seq.size())next=t+seq.get(row).e().ms()-o.ms();
                else{
                    if(++cursor==Lab.scenes.size()){cursor=0;cycle++;}
                    row=0;next=t+(cursor==19?65000:cursor%4==0?1100:6800)+Lab.scenes.get(cursor).inputs().get(0).e().ms();
                }
            }
            s.frame(t);
        }
        long wall=System.nanoTime()-start,ns=bean.getCurrentThreadCpuTime()-cpu,bytes=allocated()-mem,after=used();
        Arrays.sort(times,0,n);
        assert s.log.isEmpty()&&maxSeen<=64&&maxQueue<=4;
        return String.format(Locale.ROOT,"%s,%d,%.2f,%d,%d,%d,%d,%d,%.3f,%.3f,%.3f,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d",
            model,hours,pref.frequency(),count,n,q(times,n,.5),q(times,n,.95),q(times,n,.99),
            ns/1e6,wall/1e6,(double)bytes/count,bytes,after-before,(wall-decisions)/count,maxSeen,maxQueue,
            s.starts,s.draws,s.lipFrames,s.overflow,overlap,lost,measured,s.abrupt);
    }
    static void run()throws Exception{
        try(PrintWriter p=new PrintWriter("performance.csv")){
            p.println("variant,hours,frequency,ticks,decisions,p50ns,p95ns,p99ns,threadCPUms,wallms,allocatedPerTickB,allocatedB,retainedDeltaB,nonDecisionWallNsPerTick,maxRecent,maxQueue,starts,drawRequests,lipConflictTicks,proxyOverflowTicks,arrivalDuringClip,unacceptedFreshOutcomes,eligibleOutcomes,earlyCuts");
            for(char m:"ABCD".toCharArray()){
                bench(m,0,Lab.NORMAL);
                for(int h:new int[]{1,8,24}){String r=bench(m,h,Lab.NORMAL);p.println(r);p.flush();System.out.println(r);}
            }
            for(double d:new double[]{.45,1.45})p.println(bench('D',1,new Preference(true,d,d,d)));
        }
    }
}
