package dev.muse.plus;

import android.content.res.AssetManager;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import org.json.JSONObject;
import java.util.*;

/** Private, read-only WebP pack. Decode once off the main thread, never during drawing. */
final class WebpMascot extends Drawable {
    private static final String ROOT="engawa/webp512/";
    final MascotTrack track;
    private static java.lang.ref.WeakReference<Map<String,Bitmap>> cached=new java.lang.ref.WeakReference<>(null);
    private final Map<String,Bitmap> images;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final Rect canvas=new Rect(0,0,1024,1024);
    private String face="idle",stage="idle",mouth="";
    private long lifeStart;
    private boolean speaking,walking,blink,breathing=true,saving;
    private float amplitude=1;
    private final Runnable tick=this::invalidateSelf;
    private static final Set<String> GAZE=Set.of("expressions/idle","expressions/curious","expressions/relaxed");
    private final java.util.function.BooleanSupplier interactive;

    WebpMascot(AssetManager assets,java.util.function.BooleanSupplier interactive) throws Exception{
        this.interactive=interactive;
        JSONObject source;
        try(var stream=assets.open("engawa/manifest-light.json")){
            source=new JSONObject(new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8))
                    .getJSONObject("sourceManifest");
        }
        track=new MascotTrack(source.getJSONObject("animations"));
        var options=new BitmapFactory.Options();
        options.inSampleSize=2;
        var folders=new ArrayList<>(List.of("expressions","poses","layers"));
        try(var stream=assets.open("engawa/expansion/manifest-expansion.json")){
            track.expansion=new Expansion(new JSONObject(new String(stream.readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8)));
            folders.add("expansion/poses");
            folders.add("expansion/layers");
        }catch(java.io.FileNotFoundException absent){ /* Base pack only. */ }
        synchronized(WebpMascot.class){
        var shared=cached.get();
        if(shared!=null){images=shared;return;}
        images=new HashMap<>();
        for(String folder:folders){
            String base=folder.startsWith("expansion/")?"engawa/":ROOT;
            for(String path:assets.list(base+folder)){
                if(!path.endsWith(".webp"))continue;
                try(var input=assets.open(base+folder+"/"+path)){
                    var bitmap=BitmapFactory.decodeStream(input,null,options);
                    if(bitmap==null)throw new java.io.IOException(path);
                    images.put(folder+"/"+path.replace(".webp",""),bitmap);
                }
            }
        }
        if(track.expansion!=null)for(var clip:track.expansion.clips.values())for(var phase:clip.phases())
            if(!images.containsKey(phase.path()) || !images.keySet().containsAll(phase.layers()))
                throw new java.io.IOException(phase.path());
        for(var clip:track.sequences.values())for(var path:clip.paths())
            if(!images.containsKey(path))throw new java.io.IOException(path);
        cached=new java.lang.ref.WeakReference<>(images);
        }
    }

    void update(String expression,String stage,long life,boolean walk,boolean speaking,String mouth,
                boolean blink,boolean breathing,boolean saving,float amplitude){
        face=expression;this.stage=stage;lifeStart=SystemClock.elapsedRealtime()-life;
        this.walking=walk;this.speaking=speaking;this.mouth=mouth;this.blink=blink;
        this.breathing=breathing;this.saving=saving;this.amplitude=amplitude;
        invalidateSelf();
    }
    private void render(Canvas c,String key){
        var bitmap=images.get(key);
        if(bitmap!=null)c.drawBitmap(bitmap,null,canvas,paint);
    }
    private static float wave(long t,int period){return (float)Math.sin(2*Math.PI*(t%period)/period);}
    @Override public void draw(Canvas c){
        unscheduleSelf(tick);
        if(!interactive.getAsBoolean())return;
        long now=SystemClock.elapsedRealtime();
        var frame=track.choose(now,face,stage,now-lifeStart,walking,speaking,mouth);
        long t=frame.elapsed();
        float power=amplitude*frame.strength();
        float w=wave(now,3200), breath=breathing?(1+w)*.5f:0;
        float angle=.7f*w,x=0,y=-7*breath,zoom=.011f*breath;
        switch(frame.action()){
            case "pet" -> {angle=2.4f*wave(t,1800);y=-4*(1+wave(t,900));}
            case "win" -> y=-40*Math.abs(wave(t,760));
            case "surprise" -> y=-26*(float)Math.exp(-t/350.)*Math.max(0,wave(t,320));
            case "sad","lose" -> {float p=Math.min(1,t/2800f);y=16*p;zoom=-.01f*p;}
            case "sleep" -> {zoom=breathing?.005f*(1+wave(t,4500)):0;y=angle=0;}
            case "read" -> angle=.8f*wave(t,2600);
            case "rest" -> {zoom=.008f*breath;y=-5*breath;}
            case "angry","pout" -> {x=6*wave(t,190);angle=-3;zoom=.025f;}
            case "shy","blush","tear" -> {angle=4*wave(t,2400);y=9*wave(t,2300);}
            case "worry" -> {x=5*wave(t,170);zoom=-.025f;}
            case "curious","interesting" -> {angle=4*wave(t,2900);zoom=.025f;}
            case "laugh","laugh_big" -> {angle=4*wave(t,640);y=-12*Math.abs(wave(t,640));}
            case "music" -> {angle=5*wave(t,1140);y=-14*Math.abs(wave(t,1140));}
            case "tense" -> x=3*wave(t,150);
            case "walk" -> y=-14*Math.abs(wave(t,420));
        }
        var extra=track.expansion==null?null:track.expansion.clips.get(frame.action());
        var sample=extra==null?null:extra.at(t);
        if(sample!=null){
            var m=sample.phase().motion();
            float arc=(float)Math.sin(Math.PI*sample.progress());
            float beat=wave(t,580);
            if(m.contains("dy -")||m.contains("sink")||m.contains("bob")){
                int size=m.contains("60px")?60:m.contains("55px")?55:m.contains("50px")?50:
                        m.contains("40px")?40:m.contains("35px")?35:m.contains("30px")?30:
                        m.contains("20px")?20:m.contains("14px")?14:m.contains("10px")?10:7;
                float pulse=m.contains("x2")?Math.abs(wave(t,sample.phase().ms())):arc;
                if(m.contains("beat"))pulse=Math.abs(beat);
                if(m.contains("stomp"))pulse=wave(t,Math.max(1,sample.phase().ms()/3));
                y+=size*1.65f*pulse*(m.contains("sink")||m.contains("+8px")?1:-1);
            }
            if(m.contains("rotate")||m.contains("sway")){
                int degrees=m.contains("6deg")?6:m.contains("5deg")?5:m.contains("2deg")?2:m.contains("3deg")?3:4;
                angle+=degrees*wave(t,m.contains("0.27")?270:m.contains("fast")?360:m.contains("beat")?580:800);
            }
            if(m.contains("dx"))x+=wave(t,m.contains("slow")?1600:160)*(m.contains("4px")?8:4);
            if(m.contains("scale"))zoom+=arc*(m.contains("0.9")?-.035f:m.contains("breathing")?0:.03f);
            if(m.contains("gaze"))angle+=3*wave(t,1800);
            if(m.contains("translate")||m.contains("screen edge"))x+=20*arc;
        }
        int saved=c.save();
        var bounds=getBounds();
        c.translate(bounds.left,bounds.top);
        c.scale(bounds.width()/1024f,bounds.height()/1024f);
        c.translate(x*power,y*power);
        c.rotate(angle*power,512,972);
        c.scale(1+zoom*power,1+zoom*power,512,972);
        String key=images.containsKey(frame.path())?frame.path():"expressions/idle";
        boolean gaze=GAZE.contains(key);
        if(blink && !speaking && (gaze||key.equals("expressions/sleepy")))key="expressions/blink";
        render(c,key);
        if(sample!=null)for(String layer:sample.phase().layers())render(c,layer);
        if(gaze && !blink && !speaking){
            render(c,"layers/eyes_normal");
            int eyes=c.save();
            c.translate(10*wave(now,5100)*power,7*wave(now,7200)*power);
            render(c,"layers/pupil_left");
            render(c,"layers/pupil_right");
            c.restoreToCount(eyes);
        }
        c.restoreToCount(saved);
        if(!saving && amplitude>0)scheduleSelf(tick,SystemClock.uptimeMillis()+
                (frame.action().isEmpty()||frame.action().equals("sleep")?80:40));
    }
    @Override public void setAlpha(int alpha){paint.setAlpha(alpha);}
    @Override public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);}
    @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
