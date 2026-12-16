package dev.muse.plus;

import android.media.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.nio.*;
import org.json.*;

/** Optional user-run loopback engine. No file output, no redirects, no voice samples bundled. */
final class ItakoVoice {
    private static final String UUID="ab4c31a3-8769-422a-b412-708f5ae637e8";
    private final Handler main=new Handler(Looper.getMainLooper());
    private volatile int generation;
    private volatile float amplitude;
    private volatile boolean playing;
    String mouth(){return !playing?null:amplitude<.015?"":amplitude<.10?"talk_small":"talk_large";}
    void stop(){generation++;playing=false;amplitude=0;}
    private byte[] request(int id,String path,String body)throws Exception{
        if(generation!=id)throw new InterruptedIOException();
        var con=(HttpURLConnection)new URL("http://127.0.0.1:50021/"+path).openConnection();
        try{
            con.setInstanceFollowRedirects(false);
            con.setConnectTimeout(1500);con.setReadTimeout(8000);
            if(body!=null){
                con.setRequestMethod("POST");
                con.setRequestProperty("Content-Type","application/json");
                con.setDoOutput(true);
                try(var out=con.getOutputStream()){out.write(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
            }
            if(con.getResponseCode()!=200)throw new IOException();
            try(var in=con.getInputStream();var bytes=new ByteArrayOutputStream()){
                byte[] buf=new byte[16384];
                for(int n;(n=in.read(buf))!=-1;){
                    if(id!=generation||bytes.size()+n>8*1024*1024)throw new IOException();
                    bytes.write(buf,0,n);
                }
                return bytes.toByteArray();
            }
        }finally{con.disconnect();}
    }
    static int style(JSONArray speakers)throws Exception{
        for(int i=0;i<speakers.length();i++){
            var person=speakers.getJSONObject(i);
            if(!UUID.equals(person.optString("speaker_uuid")))continue;
            var styles=person.getJSONArray("styles");
            for(int j=0;j<styles.length();j++){
                var item=styles.getJSONObject(j);
                if("talk".equals(item.optString("type","talk")))return item.getInt("id");
            }
        }
        throw new IOException("VOICEVOX:東北イタコ 未導入");
    }
    static int pcmOffset(byte[] bytes)throws IOException{
        ByteBuffer b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if(bytes.length<44||b.getInt(0)!=0x46464952||b.getInt(8)!=0x45564157)throw new IOException();
        boolean ok=false;
        for(int p=12;p<=bytes.length-8;){
            int type=b.getInt(p),n=b.getInt(p+4);
            if(n<0||n>bytes.length-p-8)throw new IOException();
            if(type==0x20746d66 && n>=16)ok=b.getShort(p+8)==1&&b.getShort(p+10)==1&&b.getInt(p+12)==24000&&b.getShort(p+22)==16;
            if(ok&&type==0x61746164&&n==bytes.length-p-8&&n%2==0)return p+8;
            p+=8+n+(n&1);
        }
        throw new IOException();
    }
    void speak(String text,Prosody style,float volume,java.util.function.Consumer<Boolean> speaking,
               Runnable done,Runnable error){
        int id=++generation;
        long start=SystemClock.elapsedRealtime();
        new Thread(()->{
            AudioTrack player=null;
            boolean failed=false;
            try{
                int voice=style(new JSONArray(new String(request(id,"speakers",null),java.nio.charset.StandardCharsets.UTF_8)));
                String arg="speaker="+voice;
                String url="audio_query?"+arg+"&text="+URLEncoder.encode(text,"UTF-8");
                var query=new JSONObject(new String(request(id,url,""),java.nio.charset.StandardCharsets.UTF_8))
                        .put("speedScale",style.speed()).put("intonationScale",style.pitch())
                        .put("pitchScale",(style.pitch()-1)*.25).put("volumeScale",style.volume()*volume)
                        .put("prePhonemeLength",style.pauseMs()/1000.0).put("outputSamplingRate",24000).put("outputStereo",false);
                byte[] data=request(id,"synthesis?"+arg,query.toString());
                int offset=pcmOffset(data);
                if(id!=generation||SystemClock.elapsedRealtime()-start>6000)return;
                player=new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(new AudioFormat.Builder().setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(24000).build())
                        .setBufferSizeInBytes(Math.max(9600,AudioTrack.getMinBufferSize(24000,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT))).build();
                player.play();
                main.post(()->{if(id==generation){playing=true;speaking.accept(true);}});
                for(int p=offset;p<data.length&&id==generation;){
                    int n=player.write(data,p,Math.min(2400,data.length-p));
                    if(n<=0)throw new IOException();
                    double sum=0;
                    for(int j=p;j+1<p+n;j+=2)sum+=Math.abs((short)((data[j]&255)|(data[j+1]<<8)));
                    amplitude=(float)(sum*2/n/32768);
                    p+=n;
                }
                long until=SystemClock.elapsedRealtime()+800;
                while(id==generation && player.getPlaybackHeadPosition()<(data.length-offset)/2 && SystemClock.elapsedRealtime()<until)Thread.sleep(20);
            }catch(Exception e){failed=true;}
            finally{
                if(player!=null)player.release();
                boolean failure=failed;
                main.post(()->{if(id==generation){playing=false;speaking.accept(false);if(failure)error.run();done.run();}});
            }
        },"Itako-synthesis").start();
    }
}
