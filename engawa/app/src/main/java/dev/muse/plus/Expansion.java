package dev.muse.plus;

import org.json.JSONObject;
import java.util.*;

/** Namespaced phases so that the original sad animation remains available. */
final class Expansion {
    record Phase(String path,int ms,String motion,List<String> layers){}
    record Sample(Phase phase,float progress){}
    record Clip(List<Phase> phases,int duration,boolean loop,boolean interruptible) {
        Sample at(long elapsed){
            if(elapsed<0 || (!loop && elapsed>=duration))return null;
            long t=elapsed%duration;
            for(var p:phases){
                if(t<p.ms)return new Sample(p,t/(float)p.ms);
                t-=p.ms;
            }
            return null;
        }
    }
    final Map<String,Clip> clips=new LinkedHashMap<>();
    Expansion(JSONObject root)throws Exception{
        var defs=root.getJSONObject("animations");
        var layers=root.getJSONObject("newLayers");
        for(var it=defs.keys();it.hasNext();){
            String key=it.next();
            var spec=defs.getJSONObject(key);
            var phases=spec.getJSONArray("phases");
            int duration=0;
            var list=new ArrayList<Phase>();
            for(int i=0;i<phases.length();i++){
                var p=phases.getJSONObject(i);
                String path=p.getString("asset").replace("existing:","").replace("expansion:","expansion/").replace(".webp","");
                String motion=p.optString("transform","");
                var overlays=new ArrayList<String>();
                for(var keys=layers.keys();keys.hasNext();){
                    String layer=layers.getString(keys.next());
                    if(motion.contains(layer))overlays.add("expansion/"+layer.replace(".webp",""));
                }
                int ms=p.getInt("durationMs");
                if(ms<=0||ms>10000)throw new IllegalArgumentException(key);
                duration+=ms;
                list.add(new Phase(path,ms,motion,List.copyOf(overlays)));
            }
            if(duration==0)throw new IllegalArgumentException(key);
            clips.put("extra/"+key,new Clip(List.copyOf(list),duration,spec.getBoolean("loop"),spec.getBoolean("interruptible")));
        }
    }

    static String select(BodyMotion.Cue cue,String mode,boolean comeback){
        boolean strong=cue.intensity()>=.8f, again=cue.previous().equals(cue.event());
        boolean book="読書".equals(mode),study="勉強".equals(mode);
        String key=switch(cue.event()){
            case "win" -> comeback?"victory_comeback":study?"realization":strong?"victory_double_jump":"victory";
            case "funny" -> book?"book_react":strong?"laugh_hard":"laugh_shoulder";
            case "loss","frustrated","disappointed" -> again?"head_shake":"frustrated";
            case "angry" -> strong?"angry_big":"angry";
            case "sad" -> book?"book_sad":strong?"cry":"sad";
            case "moved" -> strong?"moved":"emotional_silence";
            case "surprise" -> book?"book_react":"startled";
            case "scared" -> again?"trembling":strong?"hide_peek":"scared_watch";
            case "tense","worry" -> "nervous";
            case "interesting" -> book?"book_react":study?"explain":"curious_lean";
            case "relief" -> "realization";
            case "glance" -> "look_around";
            case "music" -> strong?"dance_excited":again?"head_bob":"dance";
            case "pet" -> again?"ticklish":"pet_shy";
            case "nod","debate","explain","music_end","sit_down","stand_up","lifted","walk_left" -> cue.event();
            default -> "";
        };
        return key.isEmpty()?"":"extra/"+key;
    }
}
