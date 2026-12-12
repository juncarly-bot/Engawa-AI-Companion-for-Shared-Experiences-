package dev.muse.plus;

import android.os.*;
import java.io.File;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.tensorflow.lite.Interpreter;

/** One outstanding inference across all capture sessions. Never enqueue audio behind it. */
final class YamNet implements AutoCloseable {
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final AtomicBoolean busy=new AtomicBoolean();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final AcousticEvents events=new AcousticEvents();
    private final float[] window=new float[15600];
    private final File model;
    private int samples;
    private long last;
    private Interpreter engine;
    private volatile boolean closed;
    YamNet(File model){this.model=model;}
    void push(short[] block,long at,boolean active,boolean game,Consumer<List<AcousticEvents.Hit>> deliver){
        if(closed)return;
        int offset=window.length-block.length;
        System.arraycopy(window,block.length,window,0,offset);
        for(int i=0;i<block.length;i++)window[offset+i]=block[i]/32768f;
        samples=Math.min(window.length,samples+block.length);
        if(!active || samples<window.length || at-last<(game?1500:1000) || !busy.compareAndSet(false,true))return;
        last=at;
        float[] audio=window.clone();
        worker.execute(()->{
            try{
                if(closed||SystemClock.uptimeMillis()-at>2000)return;
                if(engine==null)engine=new Interpreter(model,new Interpreter.Options().setNumThreads(1));
                float[][] scores=new float[1][521];
                engine.run(audio,scores);
                var hits=events.accept(scores[0],at);
                main.post(()->{if(!closed && SystemClock.uptimeMillis()-at<2500)deliver.accept(hits);});
            }catch(RuntimeException|LinkageError|OutOfMemoryError error){
                main.post(()->{if(!closed){deliver.accept(null);close();}});
            }finally{java.util.Arrays.fill(audio,0);busy.set(false);}
        });
    }
    public void close(){
        closed=true;java.util.Arrays.fill(window,0);
        worker.execute(()->{if(engine!=null)engine.close();engine=null;});
    }
}
