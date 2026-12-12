package dev.muse.plus;

import java.util.*;

/** Indexes follow the embedded yamnet_label_list.txt of the pinned 521-class model. */
final class AcousticEvents {
    record Hit(String category,long at,long duration,float score) {
        boolean strong(){return score>=.56f || duration>975 && score>=.29f;}
    }
    private static final Map<String,int[]> GROUPS=Map.ofEntries(
        Map.entry("会話",new int[]{0,1,2,3}),Map.entry("笑い声",new int[]{13,14,15,16,17,18}),
        Map.entry("泣き声",new int[]{19,20}),Map.entry("足音",new int[]{48}),
        Map.entry("歓声",new int[]{61}),Map.entry("拍手",new int[]{62}),
        Map.entry("動物",new int[]{67,68,69,81,103,106}),Map.entry("音楽",new int[]{132}),
        Map.entry("楽器",new int[]{133,134,148,180,184,190}),Map.entry("環境音",new int[]{277,280,282,283,301}),
        Map.entry("警報音",new int[]{382,389}),Map.entry("爆発音",new int[]{420}));
    private final Map<String,Hit> previous=new HashMap<>();
    List<Hit> accept(float[] scores,long at){
        var output=new ArrayList<Hit>();
        GROUPS.forEach((name,indexes)->{
            float raw=0;
            for(int i:indexes)if(Float.isFinite(scores[i])&&scores[i]<=1)raw=Math.max(raw,scores[i]);
            Hit old=previous.get(name);
            boolean continuous=old!=null && at>old.at && at-old.at<=2500;
            if(raw<.16f){previous.remove(name);return;}
            float score=continuous?.68f*raw+.32f*old.score:raw;
            Hit next=new Hit(name,at,continuous?old.duration+at-old.at:975,score);
            previous.put(name,next);
            // ESC-50: lower onset thresholds improved recall only for these two cues.
            // Weak detections drive orientation only, never speech or model context.
            boolean soft=name.equals("笑い声")||name.equals("拍手");
            if(score>=(soft?.38f:.56f) || continuous && score>=(soft?.21f:.29f))output.add(next);
        });
        return output.stream().sorted(Comparator.comparingDouble(Hit::score).reversed()
                .thenComparing(Hit::category)).limit(3).toList();
    }
}
