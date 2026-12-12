package dev.muse.plus;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import java.util.Locale;
import java.util.UUID;

final class Voice implements SpeechOutput {
    private record Utterance(String text, boolean offline, Runnable finished) {}
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextToSpeech engine;
    private Utterance pending;
    private boolean ready;
    private boolean closed;
    private java.util.function.Consumer<Boolean> speaking = ignored -> {};
    private final ItakoVoice itako=new ItakoVoice();
    private String currentId;
    private long rangeAt;
    private int rangeEnd;
    String mouth(long now){
        String wave=itako.mouth();
        if(wave!=null)return wave;
        if(now-rangeAt<300)return (rangeEnd&1)==0?"talk_large":"talk_small";
        return (now/250)%2==0?"talk_small":"talk_large";
    }

    void onSpeaking(java.util.function.Consumer<Boolean> listener) { speaking = listener; }
    Voice(Context context) { this.context = context.getApplicationContext(); }

    @Override public boolean speak(String text, boolean offline, Runnable finished) {
        if (closed) return false;
        var settings=Store.get(context);
        if(settings.flag("itakoVoice")){
            stop();
            String face=MuseOverlay.active==null?"":MuseOverlay.active.moodState().expression();
            itako.speak(text.substring(0,Math.min(1000,text.length())),Prosody.of(text,face),
                    settings.number("voiceVolume",100)/100f,speaking,finished,
                    ()->android.widget.Toast.makeText(context,"端末内の VOICEVOX:東北イタコ に接続できません",android.widget.Toast.LENGTH_SHORT).show());
            return true;
        }
        Utterance request = new Utterance(text, offline, finished);
        if (ready) return play(request);
        pending = request;
        if (engine == null) {
            engine = new TextToSpeech(context, result -> main.post(() -> initialized(result)));
        }
        return true;
    }

    private void initialized(int result) {
        if (closed || engine == null) return;
        ready = result == TextToSpeech.SUCCESS;
        if (ready) {
            engine.setLanguage(Locale.JAPANESE);
            var voices = engine.getVoices();
            if (voices != null) {
                for (var voice : voices) {
                    if (!voice.isNetworkConnectionRequired() && voice.getLocale().getLanguage().equals("ja")) {
                        engine.setVoice(voice);
                        break;
                    }
                }
            }
        } else {
            engine.shutdown();
            engine = null;
        }
        Utterance request = pending;
        pending = null;
        if (request != null && (!ready || !play(request))) request.finished.run();
    }

    private boolean play(Utterance request) {
        var voice = engine.getVoice();
        if (request.offline && (voice == null || voice.isNetworkConnectionRequired())) return false;
        String utteranceId = UUID.randomUUID().toString();
        currentId = utteranceId;
        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onRangeStart(String id,int start,int end,int frame){
                main.post(()->{if(id.equals(currentId)){rangeAt=android.os.SystemClock.elapsedRealtime();rangeEnd=end;}});
            }
            @Override public void onStart(String id) {
                main.post(() -> { if ((id.equals(currentId) || id.equals(currentId+"-lead")) && !closed) speaking.accept(true); });
            }
            private void end(String id) {
                main.post(() -> {
                    if (!id.equals(currentId)) return;
                    currentId = null;
                    speaking.accept(false);
                    request.finished.run();
                });
            }
            @Override public void onDone(String id) { end(id); }
            @Override public void onError(String id) { end(id); }
            @Override public void onStop(String id, boolean interrupted) { end(id); }
        });
        String text = request.text.substring(0, Math.min(request.text.length(), 3900));
        Store settings = Store.get(context);
        float energy = MuseOverlay.active == null ? .5f : MuseOverlay.active.moodState().energy();
        float tone = (energy - .5f) * settings.number("expressionStrength", 60) / 100f;
        var style=Prosody.of(text,MuseOverlay.active==null?"":MuseOverlay.active.moodState().expression());
        engine.setSpeechRate(style.speed() + tone * .22f);
        engine.setPitch(style.pitch() + tone * .16f);
        android.os.Bundle options = new android.os.Bundle();
        options.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, style.volume()*settings.number("voiceVolume", 100) / 100f);
        int punctuation=text.indexOf('、');
        boolean split=punctuation>0 && punctuation<=6 && punctuation+1<text.length();
        boolean accepted;
        if(split){
            accepted=engine.speak(text.substring(0,punctuation+1),TextToSpeech.QUEUE_FLUSH,options,utteranceId+"-lead")==TextToSpeech.SUCCESS
                    && engine.playSilentUtterance(style.pauseMs(),TextToSpeech.QUEUE_ADD,utteranceId+"-pause")==TextToSpeech.SUCCESS
                    && engine.speak(text.substring(punctuation+1),TextToSpeech.QUEUE_ADD,options,utteranceId)==TextToSpeech.SUCCESS;
            if(!accepted)engine.stop();
        }else accepted=engine.speak(text, TextToSpeech.QUEUE_FLUSH, options, utteranceId)==TextToSpeech.SUCCESS;
        if (!accepted) currentId = null;
        return accepted;
    }

    @Override public void stop() {
        itako.stop();
        pending = null;
        currentId = null;
        speaking.accept(false);
        if (engine != null) engine.stop();
    }
    void close() {
        closed = true;
        stop();
        if (engine != null) engine.shutdown();
        engine = null;
    }
}
