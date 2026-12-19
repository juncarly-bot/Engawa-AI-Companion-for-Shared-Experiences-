package dev.muse.plus;
import java.nio.file.*;
import java.util.*;
import org.json.*;
import java.io.*;
import static dev.muse.plus.Scheduler.*;

class Lab {
    static final Preference NORMAL=new Preference(true,1,1,1);
    record Trial(Event e,String expect){}
    record Scene(String label,List<Trial> inputs){}
    static List<Scene> scenes=new ArrayList<>();
    static void read()throws Exception{
        for(String line:Files.readAllLines(Path.of("scenarios.tsv"))){
            var a=line.split("\t");List<Trial> ts=new ArrayList<>();
            boolean speaking=false,user=false;
            int thermal=0;boolean power=false;
            for(String t:a[2].split(";")){
                var z=t.split(":");String kind=z[1];
                if(kind.equals("user"))user=true;
                if(kind.equals("prepare"))user=false;
                if(kind.equals("speak"))speaking=true;
                if(kind.equals("return"))speaking=false;
                if(kind.equals("save"))power=true;
                if(kind.equals("hot"))thermal=3;
                if(kind.equals("budget")){thermal=0;power=false;}
                String key=kind.equals("correct")?"win":kind;
                if(!z[6].equals("-")&&!kind.equals("correct"))key+="-"+ts.size();
                else if(!ts.isEmpty()&&(kind.equals("correct")||ts.get(ts.size()-1).e.kind().equals(kind)))key=ts.get(ts.size()-1).e.evidence();
                if(!z[2].isEmpty()&&!library.containsKey(z[2]))throw new IllegalArgumentException(z[2]);
                ts.add(new Trial(new Event(Long.parseLong(z[0]),key,kind,a[1],z[2],z[3],Integer.parseInt(z[4]),Integer.parseInt(z[5]),thermal,user,speaking,power),z[6]));
            }
            scenes.add(new Scene(a[0],ts));
        }
    }
    static double round(double v){return Math.round(v*1000)/1000.;}
    static class Stats {
        int total,ok,reverse,attempts,repeats,abrupt,conflict,failed,lip,bounds,draws,starts,prevented;
        List<Long> latency=new ArrayList<>();
        void add(Scheduler s){
            repeats+=s.repeats;abrupt+=s.abrupt;failed+=s.failed;conflict+=s.conflicts;
            lip+=s.lipFrames;bounds+=s.overflow;draws+=s.draws;starts+=s.starts;prevented+=s.blocked;
            Set<String> keys=new HashSet<>();
            for(Clip c:s.log)if(!keys.add(c.source()+"#"+c.id()))attempts++;
        }
        void write(PrintWriter p,String name){
            Collections.sort(latency);
            p.println(name+","+ok+","+total+","+round(ok/(double)total)+","+reverse+","+conflict+","+attempts+","+abrupt+","+failed+","+repeats+","+lip+","+bounds+","+draws+","+starts+","+prevented+","+latency.size()+","+(latency.isEmpty()?"NA":latency.get((int)Math.ceil(.95*latency.size())-1)));
        }
    }
    static final String HEADER="model,matched,probes,rate,reversal,overlapRequests,sameEvidenceClipReplay,earlyCut,invalidId,repeatInsideCooldown,lipConflictTicks,proxyOverflowTicks,drawRequests,starts,rejected,matchLatencyN,p95MatchMs";
    static JSONObject replay(Scene scene,char m,Stats stats,PrintWriter details)throws Exception{
        Scheduler s=new Scheduler(m,NORMAL,true);
        JSONArray frames=new JSONArray();int i=0;
        Map<Trial,Boolean> special=new HashMap<>();
        for(int f=0;f<1440;f++){
            long t=f*1000L/60;
            while(i<scene.inputs.size()&&scene.inputs.get(i).e.ms()<=t){
                Trial z=scene.inputs.get(i++);
                s.event(z.e);
                if(z.expect.equals("empty"))special.put(z,s.active==null&&s.queue.isEmpty());
                if(z.expect.equals("user"))special.put(z,s.user);
                if(z.expect.equals("mouth"))special.put(z,s.talk&&s.active==null);
            }
            s.frame(t);
            if(f%6==0)frames.put(new JSONArray(List.of(t,s.owner,s.path,round(s.angle),round(s.gazeY),round(s.lift),round(s.tilt),round(s.secondary),round(s.intensity),round(s.glow),s.blink,round(s.mouth),s.target,s.reason,round(s.breath),s.hot,s.stage)));
        }
        for(Trial z:scene.inputs){
            if(z.expect.equals("-"))continue;
            stats.total++;boolean hit=special.getOrDefault(z,false);long delay=-1;
            if(!special.containsKey(z)){
                Set<String> valid=Set.of(z.expect.split("\\|"));
                for(Clip c:s.log){
                    if(!c.source().equals(z.e.evidence())||c.start()<z.e.ms())continue;
                    if(c.start()-z.e.ms()>7500)continue;
                    if(z.e.kind().equals("win")&&c.id().equals("lose")&&scene.inputs.stream().noneMatch(o->o.e.kind().equals("correct")&&o.e.ms()<=c.start()))stats.reverse++;
                    if((z.e.kind().equals("loss")||z.e.kind().equals("correct"))&&victory(c.id()))stats.reverse++;
                    if(!hit&&valid.contains(c.id())){delay=c.start()-z.e.ms();stats.latency.add(delay);hit=true;}
                }
            }
            if(hit)stats.ok++;
            details.println(scene.label+","+z.e.activity()+","+m+","+z.e.ms()+","+z.e.kind()+","+z.expect+","+hit+","+delay);
        }
        stats.add(s);
        return new JSONObject().put("frames",frames).put("starts",s.starts).put("lip",s.lipFrames).put("draws",s.draws);
    }
    static void evaluate()throws Exception{
        JSONArray rows=new JSONArray();
        try(var summary=new PrintWriter("MODEL_COMPARISON.csv");var abl=new PrintWriter("ABLATION_RESULTS.csv");var detail=new PrintWriter("probes.csv")){
            detail.println("scenario,activity,model,time,event,expected,matched,delayMs");
            summary.println(HEADER);abl.println(HEADER);
            for(Scene sc:scenes){
                JSONArray input=new JSONArray();
                for(Trial z:sc.inputs)input.put(List.of(z.e.ms(),z.e.kind(),z.e.evidence()));
                rows.put(new JSONObject().put("name",sc.label).put("activity",sc.inputs.get(0).e.activity()).put("events",input));
            }
            for(char m:"ABCD".toCharArray()){
                Stats all=new Stats();int i=0;
                for(Scene scene:scenes)rows.getJSONObject(i++).put(""+m,replay(scene,m,all,detail));
                all.write(summary,""+m);all.write(abl,switch(m){case 'A'->"phase11-components";case 'B'->"arbitration";case 'C'->"plus-sequences";default->"plus-attention-tail-idle";});
            }
        }
        try(var out=new PrintWriter("isolation.csv");var sink=new PrintWriter(java.io.Writer.nullWriter())){
            out.println(HEADER);
            for(String removed:List.of("alternate","defer","idle")){
                Scheduler.omit=removed;Stats stats=new Stats();
                for(Scene scene:scenes) replay(scene,'D',stats,sink);
                stats.write(out,"D-without-"+removed);
            }
            Scheduler.omit="";
        }
        Files.writeString(Path.of("preview-data.js"),"const scenes="+rows+";\n");
    }
    static void staticRun()throws Exception{
        try(PrintWriter p=new PrintWriter("static.csv")){
            p.println("frequency,seconds,starts,blinks,drawRequests");
            for(double rate:new double[]{.45,1,1.45}){
                var s=new Scheduler('D',new Preference(true,rate,rate,rate),false);
                for(int i=0;i<216000;i++)s.frame(i*1000L/60);
                p.println(rate+",3600,"+s.starts+","+s.blinks+","+s.draws);
            }
        }
    }
    public static void main(String[] args)throws Exception{
        load();read();Checks.run();evaluate();staticRun();if(args.length>0)Replay.run();
    }
}
