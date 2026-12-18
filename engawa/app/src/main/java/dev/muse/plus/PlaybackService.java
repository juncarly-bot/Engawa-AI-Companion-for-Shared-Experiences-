package dev.muse.plus;

import android.app.*;
import android.content.Intent;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import android.widget.Toast;

public final class PlaybackService extends Service {
    private final Handler main=new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private AudioPlaybackCaptureConfiguration config;
    private String app;
    private final PlaybackGate.Session session=new PlaybackGate.Session();
    private boolean running, closed;

    private YamNet yam;
    private PlaybackWords words;
    private volatile boolean loaded;
    public IBinder onBind(Intent i){return null;}
    public int onStartCommand(Intent i,int flags,int id){
        if(i==null || projection!=null){stopSelf();return START_NOT_STICKY;}
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("playback","再生音の分析",NotificationManager.IMPORTANCE_LOW));
            app="";
            var stop=PendingIntent.getService(this,42,new Intent(this,PlaybackService.class),PendingIntent.FLAG_IMMUTABLE);
            startForeground(407,new Notification.Builder(this,"playback").setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle("Engawa · 再生音の分析").setContentText("許可された前面アプリのみ")
                    .setOngoing(true).addAction(new Notification.Action.Builder(null,"停止",stop).build()).build());
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK,i.getParcelableExtra("grant",Intent.class));
            projection.registerCallback(new MediaProjection.Callback(){
                @Override public void onStop(){shutdown();stopSelf();}
            },main);
            poll();
        }catch(Exception e){failed();}
        return START_NOT_STICKY;
    }
    private void failed(){
        Toast.makeText(this,"再生音を取得できません。対象アプリと権限を確認してください",Toast.LENGTH_LONG).show();
        shutdown();stopSelf();
    }
    private PlaybackGate.Inputs inputs(){
        var overlay=MuseOverlay.active;
        return new PlaybackGate.Inputs(closed,app,Store.get(this).flag("audioContext"),overlay!=null,
                overlay!=null && overlay.audioAllowed(app),
                checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED);
    }
    private boolean allowed(){ return PlaybackGate.allowed(inputs()); }
    private void pause(){
        running=false;session.stop();
        if(yam!=null){yam.close();yam=null;}
        if(words!=null){words.close();words=null;}
    }
    private boolean bind(String candidate){
        try {
            int uid=getPackageManager().getPackageUid(candidate,0);
            String[] names=getPackageManager().getPackagesForUid(uid);
            if(uid==android.os.Process.myUid() || names==null || names.length!=1 || !candidate.equals(names[0]))return false;
            config=new AudioPlaybackCaptureConfiguration.Builder(projection).addMatchingUid(uid)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_MEDIA).build();
            app=candidate;
            return true;
        }catch(Exception unavailable){return false;}
    }
    private void poll(){
        if(closed)return;
        if(MuseOverlay.active==null || !Store.get(this).flag("observe")){shutdown();stopSelf();return;}
        var access=ScreenAccess.active;
        String next=access==null?"":access.foregroundApp();
        if(!app.equals(next)){
            if(running)pause();
            if(!app.isEmpty())MuseOverlay.active.clearAudio();
            app="";
            if(!next.isEmpty())bind(next);
        }
        if(!allowed()){if(running)pause();}
        else if(!running){
            running=true;
            int token=session.start();
            var bound=config;
            new Thread(()->capture(token,bound),"EngawaPlayback").start();
        }
        main.postDelayed(this::poll,750);
    }
    /** One 250 ms PCM block for a consumer channel (read-only after the capture thread publishes it). */
    private record Block(short[] pcm,long at,boolean active){}
    /** One VAD-gated utterance for SenseVoice. */
    private record Phrase(short[] pcm,long at,boolean priority){}

    @android.annotation.SuppressLint("MissingPermission")
    private void capture(int token,AudioPlaybackCaptureConfiguration bound){
        AudioRecord record=null;
        SileroVadGate gate=null;
        try{
            record=new AudioRecord.Builder().setAudioPlaybackCaptureConfig(bound)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(16000)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(64000).build();
            record.startRecording();
            var sound=new SoundWindow();
            boolean installed=SoundModel.yam(this).isFile(), asr=SoundModel.ready(this);
            // Silero VAD v5 through the bundled sherpa-onnx AAR; missing model or failure keeps the -49 dB energy gate.
            gate=SileroVadGate.of(SileroVad.open(this));
            final SileroVadGate vadGate=gate;
            boolean priority=false;
            PhraseBuffer phrases=new PhraseBuffer();
            // Bounded per-consumer queues (Tier 1E): a slow decode can never stall capture or VAD.
            var yamFan=new AudioFanout<Block>();
            var yamQueue=yamFan.channel("yamnet",8);          // 2 s of 250 ms blocks
            var asrFan=new AudioFanout<Phrase>();
            var asrQueue=asrFan.channel("asr",2);             // AudioBacklog also caps at 4 / 8.5 s
            var yamBusy=new java.util.concurrent.atomic.AtomicBoolean();
            var asrBusy=new java.util.concurrent.atomic.AtomicBoolean();
            var uiPending=new java.util.concurrent.atomic.AtomicInteger();
            while(session.current(token)){
                short[] block=new short[4000];
                int n=record.read(block,0,block.length);
                if(n!=block.length)throw new IllegalStateException();
                var cue=sound.analyze(block);
                var vad=vadGate.accept(block);
                boolean active=vad.available()?vad.active():cue.busy();
                priority|=cue.salient()||vad.onset();
                short[] sample=phrases.push(block,active,loaded);
                boolean important=priority;
                if(sample!=null)priority=false;
                long at=SystemClock.uptimeMillis();
                if(installed && Store.get(this).flag("yamnet"))AudioFanout.offer(yamQueue,new Block(block,at,active),at);
                if(asr && sample!=null)AudioFanout.offer(asrQueue,new Phrase(sample,at,important),at);
                if(uiPending.get()<8){
                    uiPending.incrementAndGet();
                    main.post(()->{
                        uiPending.decrementAndGet();
                        if(!session.current(token) || MuseOverlay.active==null)return;
                        if(SystemClock.uptimeMillis()-at>1000 || !allowed()){pause();return;}
                        MuseOverlay.active.sound(app,at,cue);
                        MuseOverlay.active.vad(app,at,vad);
                    });
                }
                if(installed && yamQueue.depth()>0 && yamBusy.compareAndSet(false,true))drainYam(token,yamQueue,yamBusy);
                if(asr && asrQueue.depth()>0 && asrBusy.compareAndSet(false,true))drainAsr(token,asrQueue,asrBusy);
            }
        }catch(Exception e){main.post(()->{if(session.current(token))failed();});}
        finally{if(gate!=null)gate.close();if(record!=null)record.release();}
    }
    /** Pushes bounded blocks to YamNet on the main thread; inference stays on YamNet's single worker. */
    private void drainYam(int token,AudioFanout.Channel<Block> queue,java.util.concurrent.atomic.AtomicBoolean busy){
        main.post(()->{
            try{
                Block item;
                while(session.current(token) && (item=queue.poll())!=null){
                    if(!allowed())break;
                    if(item==null || MuseOverlay.active==null || MuseOverlay.active.conserveObservationPower())continue;
                    if(SystemClock.uptimeMillis()-item.at()>2000)continue;
                    if(yam==null)yam=new YamNet(SoundModel.yam(this));
                    final Block block=item;
                    yam.push(block.pcm(),block.at(),block.active(),"ゲーム".equals(MuseOverlay.active.viewingStatus()),hits->{
                        if(session.current(token) && allowed())MuseOverlay.active.acoustic(app,block.at(),hits);
                    });
                }
            }finally{
                busy.set(false);
                if(session.current(token) && queue.depth()>0 && busy.compareAndSet(false,true))drainYam(token,queue,busy);
            }
        });
    }
    /** Offers VAD-gated utterances to PlaybackWords; SenseVoice decodes on its own worker thread. */
    private void drainAsr(int token,AudioFanout.Channel<Phrase> queue,java.util.concurrent.atomic.AtomicBoolean busy){
        main.post(()->{
            try{
                Phrase item;
                while(session.current(token) && (item=queue.poll())!=null){
                    if(!allowed())break;
                    if(item==null || MuseOverlay.active==null || MuseOverlay.active.conserveObservationPower()
                            || !Store.get(this).flag("playbackWords") || getSystemService(PowerManager.class).isPowerSaveMode())continue;
                    if(SystemClock.uptimeMillis()-item.at()>8500)continue;
                    if(words==null)words=new PlaybackWords();
                    loaded=words.loaded();
                    final Phrase phrase=item;
                    words.start(this,phrase.pcm(),phrase.at(),phrase.priority(),text->{
                        if(session.current(token) && allowed())MuseOverlay.active.words(app,phrase.at(),text);
                    });
                }
            }finally{
                busy.set(false);
                if(session.current(token) && queue.depth()>0 && busy.compareAndSet(false,true))drainAsr(token,queue,busy);
            }
        });
    }
    private void shutdown(){
        if(closed)return;
        closed=true;pause();main.removeCallbacksAndMessages(null);
        if(MuseOverlay.active!=null)MuseOverlay.active.clearAudio();
        if(projection!=null)projection.stop();
    }
    @Override public void onDestroy(){shutdown();super.onDestroy();}
}
