package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;

/** Bounded in-memory scene digests. Only explicit titles may bridge sessions. */
final class ViewingSession {
    record Scene(long at,int confidence,String summary){}
    private final List<Scene> scenes=new ArrayList<>();
    private String title="",app="";
    private long latest;
    static String clean(String name){
        name=name.replaceAll("[\\p{Cntrl}「」]"," ").strip();
        return name.substring(0,Math.min(90,name.length()));
    }
    static String tag(String name){return "作品指定「"+clean(name)+"」";}
    static boolean matches(String name,String body){
        return !clean(name).isEmpty() && body.lines().skip(1).findFirst().orElse("").equals(tag(name));
    }
    void bind(String source,String name,long now){
        String titleNow=clean(name);
        if(!source.equals(app)||!titleNow.equals(title)||now<latest||now-latest>900000)scenes.clear();
        title=titleNow;app=source;latest=now;
    }
    void add(long at,int confidence,String summary){
        if(title.isEmpty()||confidence<75||confidence>100||summary.isBlank()||at<latest)return;
        latest=at;
        String shortText=summary.substring(0,Math.min(180,summary.length()));
        if(scenes.stream().anyMatch(s->s.summary.equals(shortText)))return;
        scenes.add(new Scene(at,confidence,shortText));
        // Preserve opening and recent context. Thin out low-confidence middle scenes.
        if(scenes.size()>36){
            int weakest=1;
            for(int i=2;i<scenes.size()-6;i++)if(scenes.get(i).confidence<scenes.get(weakest).confidence)weakest=i;
            scenes.remove(weakest);
        }
    }
    String recall(long now,String current){
        if(title.isEmpty()||now-latest>900000)return "";
        List<String> lines=new ArrayList<>();
        for(int i=0;i<scenes.size();i++){
            var s=scenes.get(i);
            if(s.at>now)continue;
            if(i==0||i>=scenes.size()-3||Rules.relevance(current,s.summary)>0 && lines.size()<4)
                lines.add((now-s.at)/1000+"秒前・推測"+s.confidence+" "+s.summary);
        }
        return tag(title)+"\n"+String.join("\n",lines);
    }
}
