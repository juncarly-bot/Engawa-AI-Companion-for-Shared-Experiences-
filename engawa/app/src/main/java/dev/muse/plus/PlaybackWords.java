package dev.muse.plus;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import java.io.File;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** No microphone or recognition service. Decode only UID-filtered PCM supplied by PlaybackService. */
final class PlaybackWords {
    private static final java.util.concurrent.ExecutorService worker=Executors.newSingleThreadExecutor();
    /**
     * SenseVoice language. Research Phase 3 (FLEURS): "auto" keeps Japanese CER unchanged (0.103 -> 0.104) while
     * English and Chinese are recognised without a setting; the value is validated so a stale setting cannot crash.
     */
    static final String DEFAULT_LANGUAGE="auto";
    private static final java.util.Set<String> LANGUAGES=java.util.Set.of("auto","ja","en","zh","ko","yue");
    static String language(android.content.Context context){
        return validLanguage(Store.get(context).text("asrLanguage",DEFAULT_LANGUAGE));
    }
    /** Unknown or stale settings fall back to auto instead of failing recogniser creation. */
    static String validLanguage(String value){
        return value!=null && LANGUAGES.contains(value)?value:DEFAULT_LANGUAGE;
    }
    private final AtomicBoolean busy=new AtomicBoolean();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final AudioPipelineStats stats;
    private OfflineRecognizer engine;
    private volatile boolean closed;
    /**
     * Phase 8: a decoded phrase carries the utterance span [startMs, endMs] on the uptimeMillis clock, the time its
     * decode finished and the measured real decode time. The previous 2-argument form is kept for callers/tests that
     * only need text and event.
     */
    record Result(String text,String event,long startMs,long endMs,long decodedAtMs,long decodeMs){
        Result(String text,String event){this(text,event,0,0,0,0);}
    }

    PlaybackWords(){this(null);}
    PlaybackWords(AudioPipelineStats stats){this.stats=stats;}
    private final AudioBacklog<Consumer<Result>> queue=new AudioBacklog<>();
    private String previous="";
    private long previousEnd;
    private volatile long decodeMs;
    // Runtime optimization D(5): reusable worker-thread float buffer (one decode at a time).
    private float[] floatScratch=new float[0];
    boolean loaded(){return queue.depth()>1 || decodeMs>3000;}
    int pending(){return queue.depth();}
    void start(Context c,short[] pcm,Consumer<Result> callback){
        start(c,pcm,android.os.SystemClock.uptimeMillis(),false,callback);
    }
    void start(Context context,short[] pcm,long at,boolean priority,Consumer<Result> callback){
        if(closed || !SoundModel.ready(context)){
            if(stats!=null)stats.dropped(1);
            return;
        }
        int before=queue.dropped();
        queue.offer(new AudioBacklog.Clip<>(pcm,at,priority,callback));
        if(stats!=null){
            int lost=queue.dropped()-before;
            if(lost>0)stats.dropped(lost);
        }
        dispatch(context);
    }
    private void dispatch(Context context){
        if(closed || !busy.compareAndSet(false,true))return;
        worker.execute(()->{
            long now=android.os.SystemClock.uptimeMillis();
            int droppedBefore=queue.dropped();
            var clip=queue.poll(now);
            if(stats!=null){
                int lost=queue.dropped()-droppedBefore;
                if(lost>0)stats.dropped(lost);
            }
            try{
                if(closed || clip==null)return;
                short[] pcm=clip.pcm();
                long decodeStart=android.os.SystemClock.uptimeMillis();
                if(engine==null){
                    var config=new OfflineRecognizerConfig();
                    var model=config.getModelConfig();
                    File folder=SoundModel.folder(context);
                    model.setTokens(new File(folder,"tokens.txt").getPath());
                    model.setNumThreads(2);
                    model.getSenseVoice().setModel(new File(folder,"model.int8.onnx").getPath());
                    // Multilingual auto (research: JA CER unchanged, EN/ZH work on mixed-language media).
                    model.getSenseVoice().setLanguage(language(context));
                    engine=new OfflineRecognizer(null,config);
                }
                if(closed)return;
                var stream=engine.createStream();
                float[] samples=floatScratch;
                if(samples.length<pcm.length){samples=new float[pcm.length];floatScratch=samples;}
                try{
                    for(int i=0;i<pcm.length;i++)samples[i]=pcm[i]/32768f;
                    stream.acceptWaveform(samples,16000);
                    engine.decode(stream);
                    var out=engine.getResult(stream);
                    String text=out.getText().strip();
                    // out.getEmotion(): never used. Research RAVDESS actor-disjoint OOD Macro-F1 = 0.078; the tag is
                    // not a fact and must not reach the engine, memories or Astra's state.
                    long decodedAt=android.os.SystemClock.uptimeMillis();
                    long measured=Math.max(0,decodedAt-decodeStart);
                    decodeMs=measured;
                    String novel=AudioBacklog.join(previous,text,previousEnd-clip.start());
                    previous=text;previousEnd=clip.end();
                    // Phase 8: the result carries the utterance span [startMs, endMs] on the same uptimeMillis clock as
                    // video observations; the delivery delay (decode latency) no longer shifts the speech timestamp.
                    var result=new Result(novel,SoundWindow.classification(out.getEvent(),novel),
                            clip.start(),clip.end(),decodedAt,measured);
                    final long decodeSpent=measured;
                    main.post(()->{
                        if(closed)return;
                        if(stats!=null)stats.delivered(Math.max(0,android.os.SystemClock.uptimeMillis()-clip.end()),decodeSpent);
                        clip.delivery().accept(result);
                    });
                }finally{
                    java.util.Arrays.fill(samples,0,pcm.length,0f);
                    stream.release();
                }
            }catch(RuntimeException | LinkageError | OutOfMemoryError e){
                main.post(()->{if(!closed)android.widget.Toast.makeText(context,"端末内音声認識を停止しました",android.widget.Toast.LENGTH_LONG).show();});
                int pending=queue.depth();
                queue.clear();
                if(stats!=null)stats.dropped(1+pending);
                release();
            }finally{
                if(clip!=null)clip.erase();
                busy.set(false);
                if(queue.depth()>0)dispatch(context);
            }
        });
    }
    private void release(){if(engine!=null){engine.release();engine=null;}}
    void close(){closed=true;queue.clear();worker.execute(this::release);}
}
