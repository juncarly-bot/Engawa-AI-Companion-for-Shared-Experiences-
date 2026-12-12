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
    private static final AtomicBoolean busy=new AtomicBoolean();
    private final Handler main=new Handler(Looper.getMainLooper());
    private OfflineRecognizer engine;
    private volatile boolean closed;
    record Result(String text,String event) {}

    void start(Context context, short[] pcm, Consumer<Result> callback){
        if(closed || !SoundModel.ready(context) || !busy.compareAndSet(false,true))return;
        worker.execute(()->{
            try{
                if(closed)return;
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
                    var result=new Result(text,SoundWindow.classification(out.getEvent(),text));
                    main.post(()->{if(!closed)callback.accept(result);});
                }finally{stream.release();}
            }catch(RuntimeException | LinkageError | OutOfMemoryError e){
                main.post(()->{if(!closed)android.widget.Toast.makeText(context,"端末内音声認識を停止しました",android.widget.Toast.LENGTH_LONG).show();});
                worker.execute(this::release);
            }finally{busy.set(false);}
        });
    }
    private void release(){if(engine!=null){engine.release();engine=null;}}
    void close(){closed=true;worker.execute(this::release);}
}
