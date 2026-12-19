package dev.muse.plus;

import java.util.*;
import org.json.*;
import java.nio.file.*;

/** Research only. All times use one monotonic millisecond clock. */
final class Scheduler {
    static String omit="";
    static Map<String,Meta> library=new LinkedHashMap<>();
    record Meta(int length,boolean interruptible,int cool,String emotion){}
    static JSONObject light,extra;
    static void load() throws Exception {
        Path root=Path.of("../../engawa/app/src/main/assets/engawa");
        light=new JSONObject(Files.readString(root.resolve("manifest-light.json"))).getJSONObject("sourceManifest").getJSONObject("animations");
        extra=new JSONObject(Files.readString(root.resolve("expansion/manifest-expansion.json")));
        for(Object o:new JSONArray(Files.readString(Path.of("ANIMATION_CATALOG.json")))){
            JSONObject x=(JSONObject)o;
            library.put(x.getString("id"),new Meta(x.getInt("durationMs"),x.getBoolean("interruptible"),x.getInt("cooldownMs"),x.getString("emotion")));
        }
    }
    record Preference(boolean confirmed,double expressiveness,double intensity,double frequency){
        double safe(double x){return !confirmed||!Double.isFinite(x)?1:Math.min(1.5,Math.max(0,x));}
    }
    record Event(long ms,String evidence,String kind,String activity,String semantic,String emotion,
                 int side,int vertical,int thermal,boolean userSpeaking,boolean speaking,boolean powerSave){}
    record Clip(String id,String source,long start,int min,int max,int priority,boolean interruptible,
                double strength,String emotion,String target,int cooldown,String compatible,String end){}
    final char mode;
    final Preference pref;
    final BodyReflex reflex=new BodyReflex();
    final BodyPresence presence=new BodyPresence();
    final BodyMotion motor=new BodyMotion();
    final EmotionContinuity affect=new EmotionContinuity();
    ViewingPosture posture=new ViewingPosture();
    final RuntimeBudget budget=new RuntimeBudget();
    final MascotTrack track;
    final ArrayDeque<Clip> queue=new ArrayDeque<>();
    final LinkedHashMap<String,Long> seen=new LinkedHashMap<>();
    final HashMap<String,Long> last=new HashMap<>();
    final ArrayDeque<String> history=new ArrayDeque<>();
    final ArrayList<Clip> log=new ArrayList<>();
    final boolean record;
    Clip active;
    BodyMotion.Cue cue;
    String path="expressions/idle";
    long talkEnded=-2000;
    int idleStep,lipBlocks;
    double lift,tilt,gazeY,secondary;
    
    long now,lastTime=-1,end,nextIdle=8000,nextBlink=3300,blinkEnd,lookUntil,glowUntil,nextDraw,lastStart=-100000;
    int conflicts,blocked,repeats,abrupt,failed,duplicate,lipFrames,draws,overflow,starts,blinks,side,vertical;
    int cap=38,quietCap=84,stillCap=160;
    double x,v,y,vy,angle,intensity,glow,breath,mouth;
    String previous="",source="",activity="鑑賞",target="正面",stage="",lastKind="",reason="待機",owner="";
    boolean talk,user,hot,paused,blink,stopped;
    long gazeUntil;
    int deferred;
    Scheduler(char m,Preference p,boolean trace)throws Exception{
        mode=m;pref=p;record=trace;track=new MascotTrack(light);track.expansion=new Expansion(extra);
    }
    static boolean victory(String id){return id.equals("win")||id.startsWith("victory");}
    void clear(){
        reason="待機";
        track.clear();queue.clear();last.clear();history.clear();seen.clear();active=null;
        reflex.reset();presence.reset();motor.clear();affect.reset();posture=new ViewingPosture();
        cue=null;path="expressions/idle";gazeY=lift=tilt=secondary=0;talkEnded=-2000;glowUntil=blinkEnd=lookUntil=gazeUntil=end=0;side=vertical=0;talk=user=blink=false;
        angle=x=v=y=vy=glow=mouth=breath=intensity=0;stage=lastKind=owner=previous=source="";
        target="正面";nextIdle=now+8000;nextBlink=now+3300;lastStart=now-10000;
    }
    void cancel(){
        if(active!=null&&now-active.start()<active.min())abrupt++;
        active=null;owner="";cue=null;end=now;queue.clear();track.clear();motor.clear();
    }
    void event(Event e){
        if(e.ms()<now)throw new IllegalArgumentException("out of order");
        now=e.ms();String k=e.kind();
        if(k.equals("stop")){clear();stopped=true;return;}
        if(stopped&&!k.equals("resume"))return;
        if(k.equals("switch")||k.equals("resume")){clear();stopped=false;}
        if(stopped)return;
        if(!activity.equals(e.activity())){cancel();nextIdle=now+7000;}
        activity=e.activity();stage=switch(activity){case "読書"->"read";case "勉強"->"ponder";case "休息"->"rest";case "睡眠"->"sleep";default->"";};
        var output=budget.step(now,new RuntimeBudget.Inputs(e.thermal(),e.powerSave(),80,true,e.speaking(),false));
        int[] caps=RuntimeBudget.renderCaps(output);cap=caps[0];quietCap=caps[1];stillCap=caps[2];
        hot=output.conserveBattery()||output.tier().ordinal()>=2;
        paused=output.observationPaused();
        if((talk||user)&&!e.speaking()&&!e.userSpeaking())talkEnded=now;
        user=e.userSpeaking();talk=e.speaking();
        side=Integer.signum(e.side());vertical=Integer.signum(e.vertical());gazeUntil=now+2600;
        if(paused||stage.equals("sleep")){cancel();blinkEnd=0;glowUntil=0;return;}
        if(mode!='A'&&(talk||user||hot)){if(active!=null)lipBlocks++;cancel();blinkEnd=0;}
        if(k.equals("prepare")&&mode=='D'){lookUntil=now+650;reason="発話準備";return;}
        if(k.equals("prepare")||k.equals("switch")||k.equals("resume")||k.equals("unknown")||k.equals("budget"))return;
        if(k.equals("correct")){cancel();affect.reset();glowUntil=0;last.clear();seen.remove(e.evidence());}
        if(mode!='A'&&(talk||user||hot)){
            if(k.equals("urgent")){posture.attend(now);lookUntil=now+500;reason="発話を優先・注意のみ";}
            return;
        }
        if(mode!='A'&&seen.getOrDefault(e.evidence(),-100000L)>now-30000){duplicate++;return;}
        if(mode!='A'){
            seen.put(e.evidence(),now);
            if(seen.size()>64)seen.remove(seen.keySet().iterator().next());
        }
        boolean win=k.equals("win"),loss=k.equals("loss")||k.equals("correct");
        boolean flash=k.equals("flash"),sound=k.equals("sound")||k.equals("urgent");
        boolean listening=k.equals("line");
        var reaction=reflex.choose(now,new BodyReflex.Inputs(activity,win?"win":loss?"loss":"",
            sound?"爆発音":"",flash,false,listening,"",.8,listening,k.equals("tense"),hot,false));
        var ambient=presence.tick(new BodyPresence.Inputs(now,activity,"",talk,false,hot,true,false,listening,
            k.equals("tense"),user,win||loss,sound,flash,listening,false),
            win?BodyPresence.Result.WIN:loss?BodyPresence.Result.LOSS:BodyPresence.Result.NONE);
        var prior=affect.snapshot(now);
        boolean hard=win&&prior.value(EmotionContinuity.TENSE)>.28;
        var state=affect.observe(now,e.emotion(),.9);
        if(mode=='A'){
            if(!hot&&reaction!=null)direct(reaction.animation(),e.evidence(),.75,50);
            if(ambient!=null)direct(ambient.animation(),e.evidence(),ambient.intensity(),45);
            if(!e.semantic().isEmpty())direct(e.semantic(),e.evidence(),.8,60);
            return;
        }
        String id=!e.semantic().isEmpty()?e.semantic():reaction!=null?reaction.animation():ambient!=null?ambient.animation():"";
        if(id.isEmpty()||!library.containsKey(id)){if(!id.isEmpty())failed++;return;}
        int pri=loss||win?90:sound?85:listening?30:65;
        boolean alternative=false;
        if(now-last.getOrDefault(id,-100000L)<library.get(id).cool()&&!k.equals("correct")){
            if(omit.equals("alternate")||mode!='D'||!(win||loss)){blocked++;return;}
            id=win?"victory":"sad";alternative=true;
            if(now-last.getOrDefault(id,-100000L)<library.get(id).cool()){blocked++;return;}
        }
        double amp=Math.min(1,(.42+.48*state.intensity())*pref.safe(pref.intensity())*pref.safe(pref.expressiveness()));
        if(amp<=0)return;
        if(active!=null&&now<end){
            if(pri<active.priority()||!active.interruptible()||now-active.start()<active.min()){
                if(!omit.equals("defer")&&mode=='D'&&(win||loss)&&pri>=active.priority()&&end-now<=3200){
                    queue.clear();
                    Meta meta=library.get(id);
                    queue.add(clip(id,e.evidence(),end,meta.length(),pri,amp));
                    deferred++;lastKind=k;glowUntil=end+meta.length()+2800;
                    return;
                }
                blocked++;return;
            }
            cancel();
        }
        if(activity.equals("読書")||activity.equals("勉強"))amp*=.5;
        String[] seq=mode=='B'||alternative?new String[]{id}:switch(k){
            case "win" -> hard?new String[]{"surprise","victory_comeback","clap","nod"}:new String[]{"win","nod"};
            case "reveal" -> new String[]{"interesting","surprise","realization","nod"};
            case "wrong" -> new String[]{"surprise","head_shake","curious_lean"};
            case "checked" -> new String[]{"realization","nod"};
            case "sad" -> new String[]{"sad","emotional_silence"};
            case "loss","correct" -> new String[]{"lose","emotional_silence"};
            case "reunion" -> new String[]{"surprise","moved"};
            case "right" -> new String[]{"nod","clap"};
            case "sound" -> new String[]{"startled","scared_watch"};
            default -> new String[]{id};
        };
        long at=now;
        for(int i=0;i<seq.length;i++){
            var meta=library.get(seq[i]);
            int duration=meta.length();
            if(i==0&&seq.length>1&&meta.interruptible()&&seq[i].equals("surprise"))duration=620;
            double level=Math.min(1,amp*(hard?1.32:1)*(i==seq.length-1&&i>0?.60:1));
            if(i>0&&now-last.getOrDefault(seq[i],-100000L)<meta.cool())continue;
            queue.add(clip(seq[i],e.evidence(),at,duration,i==0?pri:40,level));
            at+=duration;
        }
        lastKind=k;nextIdle=at+6000;
        if(mode=='D'){
            glowUntil=at+(hard?9000:k.equals("sad")?11000:3000);
            if(k.equals("reveal")||k.equals("right"))lookUntil=at+1200;
            if(k.equals("tense")||flash)posture.peek(now);
        }
        advance();
    }
    Clip clip(String id,String ev,long at,int duration,int pri,double strength){
        Meta m=library.get(id);
        return new Clip(id,ev,at,Math.min(380,duration),duration,pri,m.interruptible(),strength,m.emotion(),
            user||talk?"user":side==0?"neutral":"screen",m.cool(),"gaze+breath","timeout / correction / stop");
    }
    void direct(String id,String ev,double level,int priority){
        Meta m=library.get(id);
        if(m==null){failed++;return;}
        if(active!=null&&now<end){conflicts++;if(source.equals(ev))duplicate++;}
        play(clip(id,ev,now,m.length(),priority,level));
    }
    void play(Clip c){
        if(!track.perform(c.id(),now,(float)c.strength())){blocked++;return;}
        if(active!=null&&now<end&&now-active.start()<active.min())abrupt++;
        if(previous.equals(c.id())&&now-lastStart<c.cooldown())repeats++;
        starts++;lastStart=now;previous=c.id();source=c.source();active=c;end=now+c.max();
        last.put(c.id(),now);history.addLast(c.id());if(history.size()>4)history.removeFirst();
        if(record)log.add(c);owner=c.id();reason=c.source();
        cue=motor.choose(AutonomyBridge.gestureCue(c.id()),now,false,75,75,65,.55,(float)c.strength());
    }
    void advance(){
        if(active!=null&&now>=end){active=null;owner="";track.clear();}
        if(active==null&&!queue.isEmpty()&&now>=queue.peek().start()){
            Clip c=queue.remove();
            play(new Clip(c.id(),c.source(),now,c.min(),c.max(),c.priority(),c.interruptible(),c.strength(),c.emotion(),c.target(),c.cooldown(),c.compatible(),c.end()));
        }
    }
    void idle(){
        if(now<nextIdle||talk||user||hot||active!=null||!queue.isEmpty())return;
        double rate=mode=='D'?pref.safe(pref.frequency()):1;
        nextIdle=now+Math.round((7300+(idleStep*1949L%5200))/Math.max(.2,rate));idleStep++;
        if(rate==0||pref.safe(pref.expressiveness())==0||pref.safe(pref.intensity())==0)return;
        var motion=presence.tick(new BodyPresence.Inputs(now,activity,"",false,false,false,true,true,false,false,false,false,false,false,false,false));
        String id=motion==null?"":motion.animation();
        if(mode=='D'){
            if(activity.equals("読書")||activity.equals("勉強"))id=idleStep%2==0?"nod":"book_react";
            else if(activity.equals("音楽"))id=idleStep%2==0?"nod":"head_bob";
            else if(now<glowUntil&&lastKind.equals("sad"))return;
            else if(id.isEmpty())id=idleStep%2==0?"look_around":"head_bob";
            if(history.contains(id)&&history.size()<4&&rate<=1)return;
            if(id.equals(previous)||now-last.getOrDefault(id,-100000L)<6500)return;
        }
        if(!id.isEmpty())direct(id,"idle-"+idleStep,.32*pref.safe(pref.expressiveness()),10);
    }
    double peak;
    void frame(long t){
        if(t<now)throw new IllegalArgumentException("negative dt");
        now=t;
        double dt=lastTime<0?.016:Math.min(.05,(now-lastTime)/1000.0);lastTime=now;
        if(stopped||paused||stage.equals("sleep")){
            path=stage.equals("sleep")?"expressions/sleep":"expressions/idle";
            owner="";target="正面";angle=lift=tilt=glow=mouth=breath=intensity=gazeY=secondary=0;blink=false;
            x=y=v=vy=0;return;
        }
        advance();if(!omit.equals("idle"))idle();
        boolean focus=mode=='D'&&(now<lookUntil&&queue.isEmpty()&&(active==null||active.id().equals("nod")));
        boolean facingUser=talk||user||focus||now-talkEnded<1500;
        boolean located=side!=0&&now<gazeUntil;
        if(t>=nextDraw){
            posture.tick(t,new ViewingPosture.Input(!stage.equals("rest"),talk||user,side));
            MascotTrack.Frame frame=track.choose(t,"idle",stage,t,false,talk,mouth>.55?"talk_large":"talk_small");
            path=frame.path();
            draws++;nextDraw=t+(active!=null||talk?cap:t-lastStart>10000?stillCap:quietCap);
        }
        target=facingUser?"利用者":located?(side<0?"左":"右")+(vertical<0?"上":vertical>0?"下":""):activity.equals("休息")?"正面":"画面・位置未確定";
        if(talk&&active!=null)lipFrames++;
        mouth=talk?.55+.43*Math.sin(t*.031):0;
        if(now>=nextBlink&&!talk&&!user&&active==null&&!hot){
            blinkEnd=t+135;nextBlink=t+3000+((long)blinks*977%2700);blinks++;
        }
        blink=now<blinkEnd&&!talk&&!user&&active==null;
        double wanted=located&&!facingUser?posture.angle():0;
        double down=mode=='D'&&!facingUser&&now<gazeUntil?vertical:0;
        if(mode=='D'&&lastKind.equals("sad")&&now<glowUntil&&!facingUser)down=.65;
        if(mode=='D'){
            // Damped 2nd-order response, stable for the clamped 50 ms step.
            v+=(105*(wanted-x)-18*v)*dt;x+=v*dt;
            vy+=(90*(down-y)-17*vy)*dt;y+=vy*dt;
            angle=Math.max(-26,Math.min(26,x));gazeY=y;
        }else{angle=wanted;gazeY=0;}
        glow=mode=='D'?Math.min(.38,Math.max(0,(glowUntil-now)/10000.0)):0;
        double u=active==null?0:Math.min(1,(now-active.start())/(double)active.max());
        double envelope=mode=='A'||mode=='B'?1:Math.min(1,Math.min(u/.15,(1-u)/.25));
        intensity=active==null?glow:active.strength()*envelope;
        breath=hot?0:Math.sin(now*.0018)*.75;
        BodyMotion.Pose p=cue==null||now>=cue.start()+cue.duration()?null:cue.at(now);
        lift=p==null?0:Math.max(0,p.rise());tilt=p==null?0:p.tilt();secondary=p==null?0:p.hair();
        if(mode=='D'&&active!=null){
            double spring=Math.sin(9*u)*Math.exp(-3*u);
            secondary+=3*spring*intensity;
            if(victory(active.id()))lift+=12*Math.max(0,Math.sin(4*Math.PI*(u-.08)))*intensity;
        }
        if(hot){lift=tilt=secondary=breath=0;}
        // Padded proxy canvas: origin at foot, 512px square, 420px tall, 155px half-width.
        double extent=420*Math.cos(Math.toRadians(tilt))+155*Math.abs(Math.sin(Math.toRadians(tilt)));
        lift=Math.min(lift,Math.max(0,480-extent));
        if(extent+lift>480.001||155+420*Math.abs(Math.sin(Math.toRadians(tilt)))>256)overflow++;
        peak=Math.max(peak,lift);
    }
}
