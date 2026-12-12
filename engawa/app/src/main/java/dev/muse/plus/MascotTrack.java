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
    private String action="";
    private long start,until;
    private float strength;
    private boolean major;
    void clear(){until=0;action="";}
    boolean preview(String key,long now){
        var clip=sequences.get(key);
        if(clip==null)return false;
        start=now;
        until=now+clip.total;
        action=key;
        strength=1;
        major=true;
        return true;
    }
    void trigger(BodyMotion.Cue cue){
        if(major && cue.start()<until && cue.reflex())return;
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
        start=cue.start();
        action=key;
        major=!cue.reflex();
        strength=cue.intensity();
        until=start+(clip==null?cue.duration():clip.loop?Math.max(clip.total,clip.total*2L):clip.total);
    }
    Frame choose(long now,String face,String stage,long life,boolean walking,boolean speaking,String mouth){
        if(now<until && (major || !speaking)){
            Sequence clip=sequences.get(action);
            return new Frame(clip==null?"expressions/"+action:clip.at(now-start),action,now-start,strength);
        }
        if(speaking)return new Frame("expressions/"+(mouth.isEmpty()?face:mouth),"",now,1);
        if(walking)return new Frame(sequences.get("walk").at(now),"walk",now,1);
        if(stage.equals("wake"))return new Frame("poses/sleep_wake","",life,1);
        if(stage.equals("doze"))return new Frame("poses/doze_sway","rest",life,1);
        if(stage.equals("ponder"))return new Frame("poses/think_idle","read",life,1);
        String name=switch(stage){
            case "hold","aroma","lift","sip","satisfied","lower" -> "tea";
            case "read","page","open_book","bookmark" -> "read";
            case "rest","stretch" -> life<2400?"stretch":"rest";
            case "sleep" -> "sleep";
            default -> "";
        };
        if(!name.isEmpty()){
            // Keep the original 3s sip sequence aligned to the longer FSM tea routine.
            long t=name.equals("tea")?Math.max(0,life-2700):name.equals("sleep")?life-3500:life;
            String path=sequences.get(name).at(Math.max(0,t));
            if(path!=null)return new Frame(path,name,Math.max(0,t),1);
        }
        return new Frame("expressions/"+face,"",now,1);
    }
}
