package dev.muse.plus;

import java.util.regex.Pattern;

/** Only explicit result banners in game mode. No OCR text is retained. */
final class RoundReaction {
    private static final Pattern WIN=banner("勝利|優勝|ステージクリア|victory|you win|胜利");
    private static final Pattern LOSS=banner("敗北|ゲームオーバー|defeat|game over|you lose|失败");
    private static Pattern banner(String words){
        return Pattern.compile("(?im)^\\h*(?:"+words+")[!！]*\\h*$");
    }
    private String scope="",last="";
    private int losses;
    private long seen;
    record Reaction(String event,float weight,int precedingLosses){}
    void reset(){scope="";last="";losses=0;seen=0;}
    Reaction accept(String app,String title,String mode,String text,long at){
        String key=app+"\n"+title;
        if(!scope.equals(key)||at<seen||at-seen>1200000)reset();
        if(!mode.equals("ゲーム")){reset();return null;}
        scope=key;
        boolean win=WIN.matcher(text).find(),loss=LOSS.matcher(text).find();
        if(win==loss){
            if(!win && !text.isBlank() && at-seen>2500)last="";
            return null;
        }
        String event=win?"win":"loss";
        if(event.equals(last)){seen=at;return null;}
        last=event;seen=at;
        int before=losses;
        losses=win||title.isBlank()?0:Math.min(10,losses+1);
        return new Reaction(event,win?(before>=2?1.35f:.72f):.75f,before);
    }
}
