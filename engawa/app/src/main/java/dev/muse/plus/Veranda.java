package dev.muse.plus;

import android.content.Context;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.time.LocalTime;

/** Separate scene, actor, bubble and input layers. All coordinates are local to the usable viewport. */
final class Veranda extends FrameLayout {
    private final Store store;
    private final VerandaScene sky;
    private final TextView actor,bubble;
    private final LinearLayout dock;
    private final Composer editor;
    private final ChatPanel chat;
    private final LifeEngine life;
    private final Mood mood;
    private final PowerManager power;
    private WebpMascot art;
    private boolean resumed,thinking;
    private String shown="";
    private int safeTop;
    private long blinkAt;
    private final BodyMotion motion=new BodyMotion();
    private final Runnable hide=()->hideBubble();

    Veranda(Context c, ChatPanel panel,LinearLayout controls,LifeEngine routine,Mood state){
        super(c);
        chat=panel;dock=controls;store=Store.get(c);power=c.getSystemService(PowerManager.class);
        life=routine;mood=state;
        sky=new VerandaScene(c,store.flag("verandaRain"));
        addView(sky,new LayoutParams(-1,-1));
        actor=Ui.text(c,"☕",68,Ui.TEXT);
        actor.setGravity(Gravity.CENTER);
        actor.setContentDescription("キャラクターに話しかける");
        actor.setOnClickListener(v->compose());
        actor.setOnLongClickListener(v->{react("pet");return true;});
        addView(actor);
        bubble=Ui.text(c,"",16,0xff382734);
        bubble.setGravity(Gravity.CENTER);
        bubble.setBackground(Ui.background(c,0xfafdf6ec,18));
        Ui.padding(bubble,16,11);
        bubble.setMaxLines(3);
        bubble.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bubble.setOnClickListener(v->history());
        addView(bubble);
        bubble.setVisibility(GONE);
        addView(dock,new LayoutParams(-1,-2,Gravity.BOTTOM));
        editor=new Composer(c,this::send,this::close);
        addView(editor,new LayoutParams(-1,-2,Gravity.BOTTOM));
        editor.setVisibility(GONE);
        setOnApplyWindowInsetsListener((v,insets)->{
            var bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
            safeTop=bars.top;
            setPadding(bars.left,0,bars.right,bars.bottom);
            return insets;
        });
        if(store.text("characterPack","").isEmpty()||store.flag("useWebp")){
            var assets=c.getAssets();
            new Thread(()->{
                try{
                    var drawable=new WebpMascot(assets,()->resumed && isShown() && power.isInteractive());
                    new Handler(Looper.getMainLooper()).post(()->{
                        if(!isAttachedToWindow())return;
                        art=drawable;
                        actor.setBackground(art);actor.setText("");
                        art.invalidateSelf();
                    });
                }catch(Exception|OutOfMemoryError absent){ /* Keep the imported PNG or cup. */ }
            },"VerandaArt").start();
        }
    }
    private void history(){
        if(chat.view.getParent()!=null)return;
        var dialog=new android.app.AlertDialog.Builder(getContext()).setTitle("会話").setView(chat.view)
                .setPositiveButton("閉じる",null).create();
        dialog.setOnDismissListener(d->{
            if(chat.view.getParent() instanceof ViewGroup parent)parent.removeView(chat.view);
        });
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
    void showHistory(){history();}
    private void hideBubble(){bubble.setVisibility(GONE);}
    private void say(String line){
        removeCallbacks(hide);
        bubble.setText(line);bubble.setVisibility(VISIBLE);
        bubble.setAlpha(0);bubble.animate().alpha(1).setDuration(170).start();
        if(!thinking)postDelayed(hide,Math.min(24000,6000+line.length()*130L));
    }
    void compose(){
        if(editing())return;
        hideBubble();
        dock.setVisibility(GONE);
        editor.setVisibility(VISIBLE);
        editor.focus();
        if(MuseOverlay.active!=null)MuseOverlay.active.userSpeaking();
    }
    boolean editing(){return editor.getVisibility()==VISIBLE;}
    private void close(){
        editor.dismiss();editor.setVisibility(GONE);dock.setVisibility(VISIBLE);
    }
    boolean back(){if(!editing())return false;close();return true;}
    private void send(String text){
        thinking=true;say("考え中…");
        chat.quick(text,(answer,ok)->{
            thinking=false;
            if(!ok && editor.field.length()==0)editor.field.setText(text);
            if(!editing())say(answer);
            if(ok)react(ChatPanel.reaction(answer));
        });
    }
    private void react(String event){
        var current=MuseOverlay.active==null?mood:MuseOverlay.active.moodState();
        current.event(event);
        var cue=motion.choose(event,SystemClock.elapsedRealtime(),false,store.number("gestureRate",75),
                store.number("gestureAmplitude",75),store.number("expressionStrength",60),current.activation(),.8f);
        if(art!=null && cue!=null){art.track.trigger(cue);art.invalidateSelf();}
    }
    void refreshControls(){
        if(dock.getChildAt(0) instanceof TextView label)
            if(!label.getText().toString().equals(MuseOverlay.active==null?"一緒に過ごす":"常駐を停止"))
                label.setText(MuseOverlay.active==null?"一緒に過ごす":"常駐を停止");
    }
    void running(boolean value){
        MuseOverlay.homeVisible(value);
        resumed=value;sky.running(value);actor.removeCallbacks(tick);
        if(value){refreshControls();actor.post(tick);}
        else life.pause(SystemClock.elapsedRealtime());
    }
    @Override protected void onDetachedFromWindow(){running(false);removeCallbacks(hide);super.onDetachedFromWindow();}
    @Override public void onVisibilityAggregated(boolean visible){
        super.onVisibilityAggregated(visible);
        if(visible && resumed){actor.removeCallbacks(tick);actor.post(tick);}
    }
    private final Runnable tick=new Runnable(){
        @Override public void run(){
            if(!resumed||!isShown()||!power.isInteractive())return;
            long now=SystemClock.elapsedRealtime();
            var service=MuseOverlay.active;
            refreshControls();
            var current=service==null?mood:service.moodState();
            String face=thinking?"think":current.expression();
            var engine=service==null?life:service.routine();
            if(service==null)life.tick(now,new LifeEngine.Context(LocalTime.now().getHour(),current.energy(),
                    current.curiosity(),current.calmness(),current.sleepiness(),"自動",!store.flag("disableTea"),
                    !store.flag("disableReading"),!store.flag("disableSleep"),store.number("lifeFrequency",45)));
            if(now>blinkAt+160)blinkAt=now+3000+(long)(Math.random()*3000);
            boolean blink=now>=blinkAt&&!store.flag("disableBlink");
            if(art!=null)art.update(face,thinking?"idle":engine.stage(),engine.elapsedInAction(),false,false,"",
                    blink,!store.flag("disableBreathing"),power.isPowerSaveMode(),store.number("gestureAmplitude",75)/75f);
            else if(!shown.equals(face)){
                shown=face;
                var image=CharacterPack.expression(getContext(),face);
                if(image!=null){actor.setBackground(image);actor.setText("");}
            }
            actor.postDelayed(this,power.isPowerSaveMode()?500:150);
        }
    };
    @Override protected void onMeasure(int width,int height){
        super.onMeasure(width,height);
        int w=getMeasuredWidth(),h=getMeasuredHeight();
        int room=Math.max(0,h-getPaddingBottom()-safeTop-(editing()?editor:dock).getMeasuredHeight());
        int size=Math.min((int)(w*.78f),(int)(room*.64f));
        actor.measure(MeasureSpec.makeMeasureSpec(size,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(size,MeasureSpec.EXACTLY));
        bubble.measure(MeasureSpec.makeMeasureSpec((int)(w*.78),MeasureSpec.AT_MOST),MeasureSpec.makeMeasureSpec((int)(room*.32),MeasureSpec.AT_MOST));
    }
    @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
        super.onLayout(changed,l,t,r,b);
        int w=r-l,h=b-t;
        sky.layout(0,0,w,h);
        int bottom=Math.min((int)(h*.775),h-getPaddingBottom()-(editing()?editor:dock).getMeasuredHeight());
        int size=actor.getMeasuredWidth(),left=(w-size)/2;
        actor.layout(left,bottom-size,left+size,bottom);
        int by=Math.max(safeTop,bottom-size-bubble.getMeasuredHeight());
        int bx=(w-bubble.getMeasuredWidth())/2;
        bubble.layout(bx,by,bx+bubble.getMeasuredWidth(),by+bubble.getMeasuredHeight());
    }
}
