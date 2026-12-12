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
    private volatile int generation;
    private boolean running, closed;

    private PlaybackWords words;
    private long nextWords;
    public IBinder onBind(Intent i){return null;}
    public int onStartCommand(Intent i,int flags,int id){
        if(i==null || projection!=null){stopSelf();return START_NOT_STICKY;}
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("playback","再生音の分析",NotificationManager.IMPORTANCE_LOW));
            app=i.getStringExtra("app");
            var stop=PendingIntent.getService(this,42,new Intent(this,PlaybackService.class),PendingIntent.FLAG_IMMUTABLE);
            startForeground(407,new Notification.Builder(this,"playback").setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle("Engawa · 再生音の分析").setContentText(app+" の表示中のみ")
                    .setOngoing(true).addAction(new Notification.Action.Builder(null,"停止",stop).build()).build());
            int uid=getPackageManager().getPackageUid(app,0);
            String[] names=getPackageManager().getPackagesForUid(uid);
            if(uid==android.os.Process.myUid() || names==null || names.length!=1)throw new IllegalArgumentException();
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK,i.getParcelableExtra("grant",Intent.class));
            projection.registerCallback(new MediaProjection.Callback(){
                @Override public void onStop(){shutdown();stopSelf();}
            },main);
            config=new AudioPlaybackCaptureConfiguration.Builder(projection).addMatchingUid(uid)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_MEDIA).build();
            poll();
        }catch(Exception e){failed();}
        return START_NOT_STICKY;
    }
    private void failed(){
        Toast.makeText(this,"再生音を取得できません。対象アプリと権限を確認してください",Toast.LENGTH_LONG).show();
        shutdown();stopSelf();
    }
    private boolean allowed(){
        var overlay=MuseOverlay.active;
        return !closed && overlay!=null && overlay.audioAllowed(app)
                && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED;
    }
    private void pause(){
        running=false;generation++;
        if(words!=null){words.close();words=null;}
    }
    private void poll(){
        if(closed)return;
        if(MuseOverlay.active==null || !Store.get(this).flag("observe")){shutdown();stopSelf();return;}
        if(!allowed()){if(running)pause();}
        else if(!running){
            running=true;
            int token=++generation;
            new Thread(()->capture(token),"EngawaPlayback").start();
        }
        main.postDelayed(this::poll,750);
    }
    @android.annotation.SuppressLint("MissingPermission")
    private void capture(int token){
        AudioRecord record=null;
        try{
            record=new AudioRecord.Builder().setAudioPlaybackCaptureConfig(config)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(16000)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(64000).build();
            record.startRecording();
            var sound=new SoundWindow();
            short[] block=new short[16000],clip=new short[64000];
            int offset=0;
            boolean audible=false;
            while(token==generation){
                int n=record.read(block,0,block.length);
                if(n!=block.length)throw new IllegalStateException();
                var cue=sound.analyze(block);
                audible|=cue.busy();
                System.arraycopy(block,0,clip,offset,block.length);
                offset+=block.length;
                short[] sample=offset==clip.length && audible?clip:null;
                if(offset==clip.length){clip=new short[64000];offset=0;audible=false;}
                long at=SystemClock.uptimeMillis();
                main.post(()->{
                    if(token!=generation || SystemClock.uptimeMillis()-at>1000 || !allowed())return;
                    MuseOverlay.active.sound(app,at,cue);
                    if(sample!=null && at>=nextWords && Store.get(this).flag("playbackWords")
                            && !getSystemService(PowerManager.class).isPowerSaveMode()){
                        nextWords=at+3900;
                        if(words==null)words=new PlaybackWords();
                        words.start(this,sample,text->{
                            if(token==generation && allowed())MuseOverlay.active.words(app,at,text);
                        });
                    }
                });
            }
        }catch(Exception e){main.post(()->{if(token==generation)failed();});}
        finally{if(record!=null)record.release();}
    }
    private void shutdown(){
        if(closed)return;
        closed=true;pause();main.removeCallbacksAndMessages(null);
        if(MuseOverlay.active!=null)MuseOverlay.active.clearAudio();
        if(projection!=null)projection.stop();
    }
    @Override public void onDestroy(){shutdown();super.onDestroy();}
}
