package dev.muse.plus;

import org.json.JSONObject;
import java.util.*;

/** View-side port of EngawaAssets and EngawaAnimationLogic. Times use elapsedRealtime. */
final class MascotTrack {
    record Sequence(String[] paths,int[] ends,boolean loop,int total) {
        String at(long ms) {
            if(ms<0 || !loop && ms>=total)return null;
            int t=(int)(ms%total);
            for(int i=0;i<ends.length;i++)if(t<ends[i])return paths[i];
            return null;
        }
    }
    final Map<String,Sequence> sequences=new HashMap<>();
    MascotTrack(JSONObject definitions) throws Exception {
        for(var keys=definitions.keys();keys.hasNext();){
            String name=keys.next();
            var entry=definitions.getJSONObject(name);
            var frames=entry.getJSONArray("frames");
            var durations=entry.getJSONArray("durationsMs");
            var paths=new String[frames.length()];
            var ends=new int[paths.length];
            int total=0;
            for(int i=0;i<paths.length;i++){
                String path=frames.getString(i).replace(".png","");
                paths[i]=path.contains("/")?path:"expressions/"+path;
                total+=durations.getInt(i);
                ends[i]=total;
            }
            sequences.put(name,new Sequence(paths,ends,entry.getBoolean("loop"),total));
        }
    }

    record Frame(String path,String action,long elapsed,float strength){}
    /** Phase 8: short cross-fade window when the displayed sprite path changes, and a minimum dwell for major clips. */
    static final long TRANSITION_MS=140, MIN_MAJOR_DWELL_MS=160;
    Expansion expansion;
    private Expansion.Clip extra;
    private String action="";
    private long start,until;
    private float strength;
    private boolean major;
    private String returnedPath="",previousReturnedPath="";
    private long returnedSwitchAt=-1;
    void clear(){extra=null;until=0;action="";returnedPath="";previousReturnedPath="";returnedSwitchAt=-1;}
    void welcome(String pose,long now) {
        if (now < until || !(pose.equals("wave") || pose.equals("greeting"))) return;
        extra=null;
        start=now;
        until=now+1450;
        action=pose;
        strength=.72f;
        major=false;
    }
    boolean preview(String key,long now){
        extra=expansion==null?null:expansion.clips.get(key);
        if(extra!=null){
            start=now;
            until=now+extra.duration();
            action=key;
            strength=1;
            major=true;
            return true;
        }
        var clip=sequences.get(key);
        if(clip==null)return false;
        start=now;
        until=now+clip.total;
        action=key;
        strength=1;
        major=true;
        return true;
    }
    /**
     * Plays a clip chosen by the autonomous engine by its id (one of the 53 manifest clips). Expansion clips win over
     * base sequences of the same name. A clip that must not be interrupted keeps playing. False when nothing was played.
     */
    boolean perform(String id,long now,float level){
        if(extra!=null && now<until && !extra.interruptible())return false;
        // Phase 8: do not visibly replace a major clip inside its first dwell window (avoids abrupt cutting).
        if(major && now<until && now-start<MIN_MAJOR_DWELL_MS)return false;
        String key=expansion!=null && expansion.clips.containsKey("extra/"+id)?"extra/"+id:sequences.containsKey(id)?id:null;
        if(key==null || !preview(key,now))return false;
        strength=Math.max(.2f,Math.min(1f,level));
        return true;
    }
    void trigger(BodyMotion.Cue cue){trigger(cue,"",false);}
    void trigger(BodyMotion.Cue cue,String mode,boolean comeback){
        if(extra!=null && cue.start()<until && !extra.interruptible())return;
        if(major && cue.start()<until && cue.reflex())return;
        if(major && cue.start()<until && cue.start()-start<MIN_MAJOR_DWELL_MS)return;
        if(expansion!=null){
            String selected=Expansion.select(cue,mode,comeback);
            if(expansion.clips.containsKey(selected)){
                preview(selected,cue.start());
                strength=cue.intensity();
                major=!cue.reflex();
                if(extra.loop() && selected.startsWith("extra/dance"))until+=extra.duration();
                return;
            }
        }
        String key=switch(cue.event()){
            case "funny" -> cue.previous().equals("funny")?"laugh_big":"laugh";
            case "scared" -> "worry";
            case "frustrated" -> "pout";
            case "moved" -> "tear";
            case "shy" -> cue.intensity()>.65?"blush":"shy";
            case "loss" -> "lose";
            case "night" -> "sleep";
            case "win" -> cue.intensity()>.5f?"win":"happy";
            case "surprise" -> cue.intensity()>.42f?"surprise":"surprise_mild";
            case "glance" -> "curious";
            default -> cue.event();
        };
        Sequence clip=sequences.get(key);
        if(clip==null && !Set.of("happy","surprise_mild","curious","angry","blush","shy","pout","tear","worry","laugh_big").contains(key))return;
        extra=null;
        start=cue.start();
        action=key;
        major=!cue.reflex();
        strength=cue.intensity();
        until=start+(clip==null?cue.duration():clip.loop?Math.max(clip.total,clip.total*2L):clip.total);
    }
    /** Path of the previous sprite during the short cross-fade window, or "" when no blend is active. */
    String previousPath(long now){
        return returnedSwitchAt>=0 && now-returnedSwitchAt<TRANSITION_MS?previousReturnedPath:"";
    }
    /** 0..1 progress of the cross-fade after a sprite path change (1 when settled). */
    float transitionBlend(long now){
        if(returnedSwitchAt<0)return 1f;
        return Math.max(0f,Math.min(1f,(now-returnedSwitchAt)/(float)TRANSITION_MS));
    }
    private Frame out(String path,String action,long elapsed,float strength,long now){
        if(path!=null && !path.equals(returnedPath)){
            if(!returnedPath.isEmpty()){previousReturnedPath=returnedPath;returnedSwitchAt=now;}
            returnedPath=path;
        }
        return new Frame(path,action,elapsed,strength);
    }
    Frame choose(long now,String face,String stage,long life,boolean walking,boolean speaking,String mouth){
        if(now<until && (major || !speaking)){
            if(extra!=null){
                var sample=extra.at(now-start);
                if(sample!=null)return out(sample.phase().path(),action,now-start,strength,now);
            }
            if (action.equals("wave") || action.equals("greeting"))
                return out("poses/"+action,action,now-start,strength,now);
            Sequence clip=sequences.get(action);
            return out(clip==null?"expressions/"+action:clip.at(now-start),action,now-start,strength,now);
        }
        if(speaking)return out("expressions/"+(mouth.isEmpty()?face:mouth),"",now,1,now);
        if(walking)return out(sequences.get("walk").at(now),"walk",now,1,now);
        if(stage.equals("wake"))return out("poses/sleep_wake","",life,1,now);
        if(stage.equals("doze"))return out("poses/doze_sway","rest",life,1,now);
        if(stage.equals("ponder"))return out("poses/think_idle","read",life,1,now);
        // The short preview loops have a different clock. Follow the real sip and page turns.
        String pose = switch(stage){
            case "hold","aroma" -> "tea";
            case "lift" -> "tea_raise";
            case "sip" -> "tea_sip";
            case "satisfied","lower" -> "tea_relax";
            case "open_book","bookmark","page","read" -> "read";
            case "sleep" -> "sleep";
            default -> "";
        };
        if (pose.equals("sleep")) return out("expressions/sleep","sleep",life,1,now);
        if (!pose.isEmpty()) return out("poses/"+pose,pose.equals("read")?"read":"tea",life,1,now);
        String name=switch(stage){
            case "rest","stretch" -> life<2400?"stretch":"rest";
            default -> "";
        };
        if(!name.isEmpty()){
            long t=life;
            String path=sequences.get(name).at(Math.max(0,t));
            if(path!=null)return out(path,name,Math.max(0,t),1,now);
        }
        return out("expressions/"+face,"",now,1,now);
    }
}
