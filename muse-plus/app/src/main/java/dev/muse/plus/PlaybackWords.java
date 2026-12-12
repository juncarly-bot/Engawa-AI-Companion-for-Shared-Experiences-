package dev.muse.plus;

import android.content.*;
import android.os.*;
import android.speech.*;
import java.nio.*;
import java.util.function.Consumer;

/** On-device recognizer only. One bounded PCM pipe per request. No network fallback. */
final class PlaybackWords implements RecognitionListener {
    private SpeechRecognizer engine;
    private ParcelFileDescriptor source, sink;
    private Consumer<String> result;
    private final Handler handler = new Handler(Looper.getMainLooper());
    void start(Context c, short[] clip, Consumer<String> callback) {
        if (engine!=null || !SpeechRecognizer.isOnDeviceRecognitionAvailable(c)) return;
        try {
            result=callback;
            var pipe=ParcelFileDescriptor.createPipe();
            source=pipe[0]; sink=pipe[1];
            engine=SpeechRecognizer.createOnDeviceSpeechRecognizer(c);
            engine.setRecognitionListener(this);
            engine.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE,"ja-JP")
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE,source)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT,1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING,2)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE,16000));
            var writer=sink;
            new Thread(()->{
                try(var out=new ParcelFileDescriptor.AutoCloseOutputStream(writer)){
                    var data=ByteBuffer.allocate(clip.length*2).order(ByteOrder.LITTLE_ENDIAN);
                    data.asShortBuffer().put(clip);
                    out.write(data.array());
                } catch(Exception ignored){}
            },"PlaybackClip").start();
            handler.postDelayed(this::close,9000);
        } catch(Exception e){close();}
    }
    void close(){
        handler.removeCallbacksAndMessages(null);
        result=null;
        if(engine!=null){engine.destroy(); engine=null;}
        try{if(source!=null)source.close();}catch(Exception ignored){}
        try{if(sink!=null)sink.close();}catch(Exception ignored){}
    }
    public void onResults(Bundle b){
        var values=b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if(result!=null && values!=null && !values.isEmpty())result.accept(values.get(0));
        close();
    }
    public void onError(int e){close();}
    public void onReadyForSpeech(Bundle b){}
    public void onBeginningOfSpeech(){}
    public void onEndOfSpeech(){}
    public void onRmsChanged(float v){}
    public void onBufferReceived(byte[] b){}
    public void onPartialResults(Bundle b){}
    public void onEvent(int e,Bundle b){}
}
