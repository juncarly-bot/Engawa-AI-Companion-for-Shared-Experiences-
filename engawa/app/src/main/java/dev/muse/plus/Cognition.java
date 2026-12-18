package dev.muse.plus;

import java.util.*;
import java.util.regex.Pattern;

/** Main-thread, transient evidence only. Each instance belongs to one viewing scope. */
final class Cognition {
    // Adapted from AIRI temporal-detector.ts (MIT, see assets/notices/AIRI-MIT.txt).
    static final class Window {
        final int[] slots=new int[6];
        long tick=-1;
        int total;
        boolean add(long ms){
            long next=ms/1000;
            if(next<tick)return false;
            if(next-tick>=slots.length){Arrays.fill(slots,0);total=0;}
            else for(long i=tick+1;i<=next;i++){
                int index=(int)(i%slots.length);
                total-=slots[index];slots[index]=0;
            }
            tick=next;
            slots[(int)(tick%slots.length)]++;
            return ++total>=2;
        }
    }

    record Event(long id,long session,String source,long at,String kind,float score,long parent){}
    private final Deque<Event> queue=new ArrayDeque<>();
    private final Window changes=new Window();
    private static final Pattern SCORE=Pattern.compile("(?i)(?:score|スコア|得点|分数)\\s*[:：]?\\s*([0-9]{1,9})");
    private static final Pattern RESULT=Pattern.compile("(?i)勝利|敗北|胜利|失败|\\b(?:victory|defeat|game over)\\b");
    private String scope="",caption="",score="",result="";
    private long session,id,burst,cooldown,lastSpeech=-10000,lastSpeechStart=-10000,lastSpeechEnd=-10000,lastHighlight=-10000,lastFrame=-1,lastSalientAt=-10000;
    private int stable,textHash,unchanged,lastCutBits;
    private long hash;
    private boolean lastCut;
    private VisualStats.Stats stats=VisualStats.Stats.EMPTY;
    private String state="待機";
    /** Research Phase 2: a hard scene cut needs dHash >= 20 (F1 0.636 vs 0.225 precision at >= 8). */
    static final int HARD_CUT=20, SOFT_CUT=8;
    void bind(String app,String title){
        String key=app+"\n"+title;
        if(!key.equals(scope)){clear();scope=key;}
    }
    void clear(){
        queue.clear();scope=caption=score=result="";
        lastFrame=-1;lastSpeech=lastSpeechStart=lastSpeechEnd=lastHighlight=lastSalientAt=-10000;stable=0;burst=cooldown=0;
        unchanged=0;lastCutBits=0;lastCut=false;stats=VisualStats.Stats.EMPTY;
        Arrays.fill(changes.slots,0);changes.tick=-1;changes.total=0;session++;state="待機";
    }
    private Event record(String source,long at,String kind,float value,long parent){
        queue.removeIf(e->at-e.at>30000);
        if(queue.size()>=32)queue.removeFirst();
        Event e=new Event(++id,session,source,at,kind,value,parent);
        queue.add(e);
        return e;
    }
    private boolean request(long at){
        if(!changes.add(at)||at<cooldown)return false;
        burst=at+12000;cooldown=at+60000;return true;
    }
    boolean sounds(long at,List<AcousticEvents.Hit> hits){
        if(hits==null){state="音響モデル停止";return false;}
        boolean salient=false;
        for(var hit:hits){
            record("YAMNet",at,hit.category(),hit.score(),0);
            switch(hit.category()){
                case "会話" -> lastSpeech=at;
                case "歓声","拍手","警報音","爆発音","笑い声","泣き声" -> salient=true;
            }
        }
        if(salient)lastSalientAt=at;
        return salient && request(at);
    }
    void speech(long at){speech(at,at);}
    /**
     * Phase 8: speech is an utterance interval [start,end] of the decoded audio, not the (later) delivery time.
     * The event is recorded at its content start so audio/video correlation (3.5 s window) matches the scene.
     */
    void speech(long start,long end){
        long lo=Math.min(start,end),hi=Math.max(start,end);
        lastSpeechStart=lo;
        lastSpeechEnd=Math.max(lastSpeechEnd,hi);
        lastSpeech=Math.max(lastSpeech,hi);
        record("SenseVoice",lo,"会話候補",-1,0);
    }
    boolean talking(long at){return at-lastSpeech<2200;}
    long speechEnd(){return lastSpeechEnd;}
    long interval(long normal,long at){
        return normal==0?0:at<burst?Math.min(normal,3000):stable>=3?20000:normal;
    }
    void screen(long at,String text,String lower,long pixels){
        screen(at,text,lower,pixels,VisualStats.Stats.EMPTY);
    }
    /**
     * Screen update with the pure-Java visual statistics of the frame. A hard cut needs dHash >= 20; a 8-19 bit
     * delta only counts as a cut with corroboration (border red / recent salient audio), which removes most false
     * scene-cut triggers caused by camera motion (research Phase 2: dHash >= 8 precision 0.225 -> >= 20 0.486).
     */
    void screen(long at,String text,String lower,long pixels,VisualStats.Stats visual){
        if(at<=lastFrame)return;
        stats=visual==null?VisualStats.Stats.EMPTY:visual;
        int bits=lastFrame>=0?Long.bitCount(pixels^hash):0;
        boolean corroborated=stats.borderRedRatio()>=.06 || at-lastSalientAt<=3500;
        boolean cut=lastFrame>=0 && (bits>=HARD_CUT || bits>=SOFT_CUT && corroborated);
        lastCutBits=bits;lastCut=cut;
        int fingerprint=Rules.sceneTextHash(text);
        unchanged=lastFrame>=0 && bits<SOFT_CUT && textHash==fingerprint?unchanged+1:0;
        stable=lastFrame>=0&&!cut&&textHash==fingerprint?stable+1:0;
        lastFrame=at;textHash=fingerprint;hash=pixels;
        String kind=cut?"画面転換":stable>0?"静止":"画面";
        if(lower==null)kind="OCR未取得";
        else if(!lower.equals(caption)){
            kind=lower.isEmpty()?"字幕消失":caption.isEmpty()?"字幕出現":"字幕変更";
            caption=lower;
        }
        var number=SCORE.matcher(text);
        if(number.find()){
            if(!score.isEmpty()&&!score.equals(number.group(1)))kind="得点変化";
            score=number.group(1);
        }
        var match=RESULT.matcher(text);
        String outcome=match.find()?match.group():"";
        if(!outcome.isEmpty()&&!outcome.equals(result))kind="勝敗表示候補";
        result=outcome;
        long parent=0;
        boolean important=kind.equals("得点変化")||kind.equals("勝敗表示候補");
        if(important||cut){
            for(Event e:queue)if(Math.abs(at-e.at)<=3500 && e.source.equals("YAMNet")
                    && (e.kind.equals("歓声")||e.kind.equals("拍手")))parent=e.id;
            request(at);
            if(important)lastHighlight=at;
        }
        record("画面",at,kind,-1,parent);
        state=kind+(parent==0?"":"・歓声/拍手候補と近接");
    }
    VisualStats.Stats stats(){return stats;}
    int unchangedFrames(){return unchanged;}
    int lastCutBits(){return lastCutBits;}
    boolean lastCut(){return lastCut;}
    boolean salientRecently(long now){return now-lastSalientAt<=3000;}
    boolean highlighted(long now){return now-lastHighlight<15000;}
    String debug(){return state+" / 直近 "+queue.size()+" 件";}
}
