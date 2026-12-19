package dev.muse.plus;

import android.app.*;
import android.content.Intent;
import android.media.*;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.projection.*;
import android.os.*;
import android.widget.Toast;

public final class PlaybackService extends Service {
    private final Handler main=new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private AudioPlaybackCaptureConfiguration config;
    private String app;
    private final PlaybackGate.Session session=new PlaybackGate.Session();
    /** Phase 8: ASR input/real-decode counters (numbers only; reset only with a new service). */
    private final AudioPipelineStats asrStats=new AudioPipelineStats(AudioPipelineStats.Evidence.REAL_DECODE);
    AudioPipelineStats asrStats(){return asrStats;}
    private boolean running, closed;

    private YamNet yam;
    private PlaybackWords words;
    // Runtime optimization D(5): retain VAD/YAMNet/SenseVoice across short pauses; unload after 300 s idle.
    private SileroVadGate retainedVadGate;
    private final VadSilenceGate vadSilenceGate=new VadSilenceGate();
    private final AudioBlockPool blockPool=new AudioBlockPool(24);
    private long pausedAt;
    private static final long ENGINE_IDLE_UNLOAD_MS=300_000L;
    private static final long POLL_MS=3_000L;
    static volatile PlaybackService active;
    private boolean pollScheduled;
    private final Runnable pollRunnable=()->{pollScheduled=false;pollOnce();};
    /** Phase 9 item 4: route/AEC aware echo guard. Current capture is playback-only (no microphone path). */
    private final AudioEchoGuard echoGuard=new AudioEchoGuard();
    private volatile AudioEchoGuard.Decision echoDecision;
    private volatile AudioEchoGuard.Route echoRoute=AudioEchoGuard.Route.UNKNOWN;
    private volatile boolean aecAvailable;
    AudioEchoGuard.Decision echoDecision(){return echoDecision;}
    String echoSummary(){var d=echoDecision;return d==null?"echo pending":d.describe();}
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
            active=this;
            pollOnce();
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
    private boolean allowed(){
        // F-007: playback capture is only for the currently permitted foreground app; permission changes fail closed.
        if(app==null || app.isEmpty() || !Store.get(this).permitted(app))return false;
        return PlaybackGate.allowed(inputs());
    }
    private void pause(){
        running=false;session.stop();
        echoGuard.reset();echoDecision=null;
        pausedAt=SystemClock.uptimeMillis();
        if(retainedVadGate!=null)retainedVadGate.reset();
        vadSilenceGate.reset();
        if (!Store.get(this).prefs.getBoolean(RuntimeFlags.AUDIO_RETENTION, true)) unloadEngines();
    }
    private void unloadEngines(){
        if(yam!=null){yam.close();yam=null;}
        if(words!=null){words.close();words=null;}
        if(retainedVadGate!=null){retainedVadGate.close();retainedVadGate=null;}
    }
    /** Output route and AEC availability, used only to classify audio; no microphone is captured by PlaybackService. */
    private AudioEchoGuard.Route detectRoute(){
        try{
            AudioManager am=getSystemService(AudioManager.class);
            if(am==null)return AudioEchoGuard.Route.UNKNOWN;
            boolean speaker=false,headset=false,bluetooth=false;
            for(var device:am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)){
                int type=device.getType();
                if(type==AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type==AudioDeviceInfo.TYPE_BLUETOOTH_SCO)bluetooth=true;
                else if(type==AudioDeviceInfo.TYPE_WIRED_HEADSET || type==AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                        || type==AudioDeviceInfo.TYPE_USB_HEADSET)headset=true;
                else if(type==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)speaker=true;
            }
            return AudioEchoGuard.routeOf(speaker,headset,bluetooth);
        }catch(RuntimeException unavailable){return AudioEchoGuard.Route.UNKNOWN;}
    }
    private boolean bind(String candidate){
        try {
            if(candidate==null || candidate.isBlank() || !Store.get(this).permitted(candidate))return false;
            int uid=getPackageManager().getPackageUid(candidate,0);
            String[] names=getPackageManager().getPackagesForUid(uid);
            if(uid==android.os.Process.myUid() || names==null || names.length!=1 || !candidate.equals(names[0]))return false;
            config=new AudioPlaybackCaptureConfiguration.Builder(projection).addMatchingUid(uid)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_MEDIA).build();
            app=candidate;
            return true;
        }catch(Exception unavailable){return false;}
    }
    /** Event-driven wake from MuseOverlay (app change, screen on/off, user speech) without restarting the timer chain. */
    static void kick(){
        PlaybackService service=active;
        if(service==null)return;
        service.main.post(()->{
            if(service.closed)return;
            service.main.removeCallbacks(service.pollRunnable);
            service.pollScheduled=false;
            service.pollOnce();
        });
    }
    private void schedulePoll(long delayMs){
        if(closed || pollScheduled)return;
        pollScheduled=true;
        main.postDelayed(pollRunnable,delayMs);
    }
    private void pollOnce(){
        if(closed)return;
        if(MuseOverlay.active==null || !Store.get(this).flag("observe")){shutdown();stopSelf();return;}
        if(!running && pausedAt>0 && SystemClock.uptimeMillis()-pausedAt>=ENGINE_IDLE_UNLOAD_MS
                && (yam!=null || words!=null || retainedVadGate!=null)) unloadEngines();
        var access=ScreenAccess.active;
        String next=access==null?"":access.foregroundApp();
        if(!next.isEmpty() && !Store.get(this).permitted(next))next="";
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
        // 3 s safety poll when the optimization flag is on; all real transitions call kick() and resume immediately.
        schedulePoll(Store.get(this).prefs.getBoolean(RuntimeFlags.POLL_KICK, true) ? POLL_MS : 750);
    }
    /** One 250 ms PCM block for a consumer channel (read-only after the capture thread publishes it). */
    private record Block(short[] pcm,long start,long end,boolean active){}
    /** One VAD-gated utterance for SenseVoice; [start,end] is the utterance span on the uptimeMillis clock. */
    private record Phrase(short[] pcm,long start,long end,boolean priority){}

    @android.annotation.SuppressLint("MissingPermission")
    private void capture(int token,AudioPlaybackCaptureConfiguration bound){
        AudioRecord record=null;
        SileroVadGate localGate=null;
        boolean retain=Store.get(this).prefs.getBoolean(RuntimeFlags.AUDIO_RETENTION,true);
        AudioBlockPool pool=Store.get(this).prefs.getBoolean(RuntimeFlags.AUDIO_BLOCK_POOL,true)?blockPool:null;
        boolean useSilenceGate=Store.get(this).prefs.getBoolean(RuntimeFlags.VAD_SILENCE_GATE,true);
        boolean thermalBudget=Store.get(this).prefs.getBoolean(RuntimeFlags.THERMAL_BUDGET,true);
        try{
            record=new AudioRecord.Builder().setAudioPlaybackCaptureConfig(bound)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(16000)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(64000).build();
            record.startRecording();
            var sound=new SoundWindow();
            boolean installed=SoundModel.yam(this).isFile(), asr=SoundModel.ready(this);
            // Silero VAD v5: retained across pauses when enabled; missing model or failure keeps the -49 dB energy gate.
            SileroVadGate vadGate;
            if(retain){
                synchronized(this){
                    if(retainedVadGate==null || (!retainedVadGate.available() && SoundModel.vadReady(this)))
                        retainedVadGate=SileroVadGate.of(SileroVad.open(this));
                    retainedVadGate.reset();
                    vadGate=retainedVadGate;
                }
            }else{
                localGate=SileroVadGate.of(SileroVad.open(this));
                vadGate=localGate;
            }
            vadSilenceGate.reset();
            aecAvailable=AcousticEchoCanceler.isAvailable();
            echoRoute=detectRoute();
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
                // Phase 8: audio events are intervals on the same uptimeMillis clock as video observations. A block is
                // [blockStart, blockEnd]; the UI/acoustic/memory timestamps use the content start, not post-decode time.
                long blockStart=SystemClock.uptimeMillis();
                short[] block=pool!=null?pool.acquire():new short[4000];
                int n=record.read(block,0,block.length);
                if(n!=block.length)throw new IllegalStateException();
                long blockEnd=SystemClock.uptimeMillis();
                var cue=sound.analyze(block);
                SileroVadGate.State vad;
                if(useSilenceGate){
                    int peak=0;
                    for(short sample16:block){int v=sample16;if(v<0)v=-v;if(v>peak)peak=v;}
                    vad=vadSilenceGate.onBlock(peak/32768f)?SileroVadGate.State.quiet():vadGate.accept(block);
                }else vad=vadGate.accept(block);
                boolean active=vad.available()?vad.active():cue.busy();
                // E2E-005: playback capture stays playback-only. A separate push-to-talk microphone probe (MicInput)
                // reports its own level and onset only while the user holds the voice button, so AudioEchoGuard can
                // tell USER_MIC from PLAYBACK/echo instead of receiving a hard-coded micAvailable=false.
                boolean micOn = MicInput.active();
                double micProb = micOn ? MicInput.probability() : 0;
                double micDb = micOn ? MicInput.rmsDb() : -90;
                boolean micOnset = micOn && MicInput.consumeOnset();
                echoDecision=echoGuard.observe(blockStart,new AudioEchoGuard.Inputs(micOn,aecAvailable || MicInput.aecAvailable(),echoRoute,
                        active,vad.available()?vad.probability():(cue.busy()?.5:0),cue.db(),micProb,micDb,false,0,micOnset));
                priority|=cue.salient()||vad.onset();
                short[] sample=phrases.push(block,active,loaded);
                boolean important=priority;
                if(sample!=null)priority=false;
                long at=blockStart;
                boolean yamOffered=false;
                if(installed && Store.get(this).flag("yamnet")){
                    AudioFanout.offer(yamQueue,new Block(block,blockStart,blockEnd,active),blockEnd);
                    yamOffered=true;
                }
                if(!yamOffered && pool!=null)pool.release(block);
                if(asr && sample!=null){
                    long phraseEnd=blockEnd;
                    long phraseStart=phraseEnd-Math.max(0,sample.length*1000L/16000L);
                    int lostBefore=asrQueue.dropped();
                    AudioFanout.offer(asrQueue,new Phrase(sample,phraseStart,phraseEnd,important),phraseEnd);
                    asrStats.offered(asrQueue.depth());
                    int lost=asrQueue.dropped()-lostBefore;
                    if(lost>0)asrStats.dropped(lost);
                }
                if(uiPending.get()<8){
                    uiPending.incrementAndGet();
                    main.post(()->{
                        uiPending.decrementAndGet();
                        if(!session.current(token) || MuseOverlay.active==null)return;
                        if(SystemClock.uptimeMillis()-blockStart>1000 || !allowed()){pause();return;}
                        MuseOverlay.active.sound(app,blockStart,cue);
                        MuseOverlay.active.vad(app,blockStart,vad);
                    });
                }
                if(installed && yamQueue.depth()>0 && yamBusy.compareAndSet(false,true))drainYam(token,yamQueue,yamBusy,pool,thermalBudget);
                if(asr && asrQueue.depth()>0 && asrBusy.compareAndSet(false,true))drainAsr(token,asrQueue,asrBusy,thermalBudget);
            }
        }catch(Exception e){main.post(()->{if(session.current(token))failed();});}
        finally{if(localGate!=null)localGate.close();if(record!=null)record.release();}
    }
    /** Pushes bounded blocks to YamNet on the main thread; inference stays on YamNet's single worker. */
    private void drainYam(int token,AudioFanout.Channel<Block> queue,java.util.concurrent.atomic.AtomicBoolean busy,
                          AudioBlockPool pool,boolean thermalBudget){
        main.post(()->{
            try{
                Block item;
                while(session.current(token) && (item=queue.poll())!=null){
                    try{
                        if(!allowed())break;
                        if(MuseOverlay.active==null || MuseOverlay.active.conserveObservationPower())continue;
                        if(SystemClock.uptimeMillis()-item.end()>2000)continue;
                        int interval;
                        if(thermalBudget){
                            var budget=MuseOverlay.active.budgetState();
                            if(budget==null || budget.yamnetIntervalMs()<=0)continue;
                            interval=budget.yamnetIntervalMs();
                        }else interval="ゲーム".equals(MuseOverlay.active.viewingStatus())?1500:1000;
                        if(yam==null)yam=new YamNet(SoundModel.yam(this));
                        final Block block=item;
                        yam.push(block.pcm(),block.start(),block.active(),interval,hits->{
                            if(session.current(token) && allowed())MuseOverlay.active.acoustic(app,block.start(),hits);
                        });
                    }finally{
                        if(pool!=null)pool.release(item.pcm());
                    }
                }
            }finally{
                busy.set(false);
                if(session.current(token) && queue.depth()>0 && busy.compareAndSet(false,true))drainYam(token,queue,busy,pool,thermalBudget);
            }
        });
    }
    /** Offers VAD-gated utterances to PlaybackWords; SenseVoice decodes on its own worker thread. */
    private void drainAsr(int token,AudioFanout.Channel<Phrase> queue,java.util.concurrent.atomic.AtomicBoolean busy,boolean thermalBudget){
        main.post(()->{
            try{
                Phrase item;
                while(session.current(token) && (item=queue.poll())!=null){
                    if(!allowed())break;
                    if(item==null || MuseOverlay.active==null || MuseOverlay.active.conserveObservationPower()
                            || !Store.get(this).flag("playbackWords") || getSystemService(PowerManager.class).isPowerSaveMode()){
                        asrStats.dropped(1);
                        continue;
                    }
                    if(thermalBudget){
                        var budget=MuseOverlay.active.budgetState();
                        if("off".equals(budget.asrMode())
                                || ("priority".equals(budget.asrMode()) && !item.priority())){
                            asrStats.dropped(1);
                            continue;
                        }
                    }
                    if(SystemClock.uptimeMillis()-item.end()>8500){
                        asrStats.dropped(1);
                        continue;
                    }
                    if(words==null)words=new PlaybackWords(asrStats);
                    loaded=words.loaded();
                    final Phrase phrase=item;
                    words.start(this,phrase.pcm(),phrase.end(),phrase.priority(),text->{
                        if(session.current(token) && allowed())MuseOverlay.active.words(app,phrase.end(),text);
                    });
                }
            }finally{
                busy.set(false);
                if(session.current(token) && queue.depth()>0 && busy.compareAndSet(false,true))drainAsr(token,queue,busy,thermalBudget);
            }
        });
    }
    private void shutdown(){
        if(closed)return;
        closed=true;pause();unloadEngines();main.removeCallbacks(pollRunnable);main.removeCallbacksAndMessages(null);pollScheduled=false;
        if(active==this)active=null;
        if(MuseOverlay.active!=null)MuseOverlay.active.clearAudio();
        if(projection!=null)projection.stop();
    }
    @Override public void onDestroy(){shutdown();super.onDestroy();}
}
