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
    private final AtomicBoolean busy=new AtomicBoolean();
    private final Handler main=new Handler(Looper.getMainLooper());
    private OfflineRecognizer engine;
    private volatile boolean closed;
    record Result(String text,String event) {}

    private final AudioBacklog<Consumer<Result>> queue=new AudioBacklog<>();
    private String previous="";
    private long previousEnd;
    private volatile long decodeMs;
    boolean loaded(){return queue.depth()>1 || decodeMs>3000;}
    void start(Context c,short[] pcm,Consumer<Result> callback){
        start(c,pcm,android.os.SystemClock.uptimeMillis(),false,callback);
    }
    void start(Context context,short[] pcm,long at,boolean priority,Consumer<Result> callback){
        if(closed || !SoundModel.ready(context))return;
        queue.offer(new AudioBacklog.Clip<>(pcm,at,priority,callback));
        dispatch(context);
    }
    private void dispatch(Context context){
        if(closed || !busy.compareAndSet(false,true))return;
        worker.execute(()->{
            long now=android.os.SystemClock.uptimeMillis();
            var clip=queue.poll(now);
            try{
                if(closed || clip==null)return;
                short[] pcm=clip.pcm();
                if(engine==null){
                    var config=new OfflineRecognizerConfig();
                    var model=config.getModelConfig();
                    File folder=SoundModel.folder(context);
                    model.setTokens(new File(folder,"tokens.txt").getPath());
                    model.setNumThreads(2);
                    model.getSenseVoice().setModel(new File(folder,"model.int8.onnx").getPath());
                    model.getSenseVoice().setLanguage("ja");
                    engine=new OfflineRecognizer(null,config);
                }
                if(closed)return;
                var stream=engine.createStream();
                try{
                    float[] samples=new float[pcm.length];
                    for(int i=0;i<pcm.length;i++)samples[i]=pcm[i]/32768f;
                    stream.acceptWaveform(samples,16000);
                    engine.decode(stream);
                    var out=engine.getResult(stream);
                    String text=out.getText().strip();
                    decodeMs=android.os.SystemClock.uptimeMillis()-now;
                    String novel=AudioBacklog.join(previous,text,previousEnd-clip.start());
                    previous=text;previousEnd=clip.end();
                    var result=new Result(novel,SoundWindow.classification(out.getEvent(),novel));
                    main.post(()->{if(!closed)clip.delivery().accept(result);});
                }finally{stream.release();}
            }catch(RuntimeException | LinkageError | OutOfMemoryError e){
                main.post(()->{if(!closed)android.widget.Toast.makeText(context,"端末内音声認識を停止しました",android.widget.Toast.LENGTH_LONG).show();});
                queue.clear();release();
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
