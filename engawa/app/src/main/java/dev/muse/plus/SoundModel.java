package dev.muse.plus;

import android.content.Context;
import java.io.*;
import java.net.URL;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;

final class SoundModel {
    static final String BASE="https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/";
    // Silero VAD v5 (MIT, see assets/notices/Silero-VAD-MIT.txt). Pinned size and SHA-256; served from the
    // sherpa-onnx release the bundled AAR comes from, so the same ONNX Runtime runs it (no new native library).
    static final String VAD_NAME="silero_vad.onnx";
    static final int VAD_SIZE=643854;
    static final String VAD_SHA="9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6";
    static final String VAD_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx";
    private static final AtomicBoolean busy=new AtomicBoolean();
    static File folder(Context c){return new File(c.getNoBackupFilesDir(),"sense-20240717");}
    static boolean ready(Context c){
        return new File(folder(c),"model.int8.onnx").length()==239233841 && new File(folder(c),"tokens.txt").length()==315894;
    }
    static File vad(Context c){return new File(folder(c),VAD_NAME);}
    static boolean vadReady(Context c){return vad(c).length()==VAD_SIZE;}
    static void install(Context c){
        if(!busy.compareAndSet(false,true)){notify(c,"取得中です");return;}
        notify(c,"音声モデルを取得中です。完了まで設定画面を開いてください");
        new Thread(()->{
            try{
                folder(c).mkdirs();
                fetch(c,"tokens.txt",315894,"f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc");
                fetch(c,"model.int8.onnx",239233841,"c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51");
                try{fetchVad(c);}catch(Exception vadFailed){/* SenseVoice alone still works with the -49 dB gate */}
                notify(c,"日本語音声モデルを検証しました。再生音の分析時に使えます");
            }catch(Exception e){notify(c,"取得または検証に失敗。通信と空き容量をご確認ください");}
            finally{busy.set(false);}
        },"SenseVoice-install").start();
    }
    /** Silero VAD v5 only (speech gate for the existing SenseVoice model). */
    static void installVad(Context c){
        if(!busy.compareAndSet(false,true)){notify(c,"取得中です");return;}
        new Thread(()->{
            try{
                folder(c).mkdirs();
                fetchVad(c);
                notify(c,"音声区間検出モデルを検証しました。話者の切れ目と無音の誤認識を抑えます");
            }catch(Exception e){notify(c,"音声区間検出モデルの取得・検証に失敗しました。従来の音量判定で続けます");}
            finally{busy.set(false);}
        },"SileroVad-install").start();
    }
    private static void fetchVad(Context c)throws Exception{
        fetch(c,VAD_NAME,VAD_SIZE,VAD_SHA,VAD_URL);
    }
    private static void notify(Context c,String text){
        new android.os.Handler(android.os.Looper.getMainLooper()).post(()->android.widget.Toast.makeText(c,text,android.widget.Toast.LENGTH_LONG).show());
    }
    static File yam(Context c){return new File(folder(c),"yamnet.tflite");}
    static void installYam(Context c){
        if(!busy.compareAndSet(false,true)){notify(c,"モデル取得中です");return;}
        new Thread(()->{
            try{
                folder(c).mkdirs();
                fetch(c,"yamnet.tflite",4126810,"4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf",
                        "https://storage.googleapis.com/mediapipe-models/audio_classifier/yamnet/float32/1/yamnet.tflite");
                notify(c,"音の分類モデルを検証しました。再生音の分析時に使えます");
            }catch(Exception e){notify(c,"YAMNet の取得・検証に失敗しました");}
            finally{busy.set(false);}
        },"yamnet-install").start();
    }
    private static void fetch(Context c,String name,int size,String expected)throws Exception{
        fetch(c,name,size,expected,BASE+name);
    }
    private static void fetch(Context c,String name,int size,String expected,String address)throws Exception{
        File part=new File(folder(c),name+".part");
        var digest=MessageDigest.getInstance("SHA-256");
        var url=new URL(address);
        try{
            for(int hop=0;hop<6;hop++){
                if(!url.getProtocol().equals("https") || Store.get(c).flag("offline"))throw new IOException();
                var conn=(javax.net.ssl.HttpsURLConnection)url.openConnection();
                conn.setConnectTimeout(15000);conn.setReadTimeout(30000);conn.setInstanceFollowRedirects(false);
                try{
                    int status=conn.getResponseCode();
                    if(status>=300 && status<400){url=new URL(url,conn.getHeaderField("Location"));continue;}
                    if(status!=200)throw new IOException();
                    try(var in=conn.getInputStream();var out=new FileOutputStream(part)){
                        byte[] buf=new byte[65536];
                        for(int n;(n=in.read(buf))!=-1;){
                            if((size-=n)<0 || Store.get(c).flag("offline"))throw new IOException();
                            digest.update(buf,0,n);out.write(buf,0,n);
                        }
                    }
                    String hash=String.format(java.util.Locale.ROOT,"%064x",new java.math.BigInteger(1,digest.digest()));
                    if(size!=0 || !hash.equals(expected) || !part.renameTo(new File(folder(c),name)))throw new IOException();
                    return;
                }finally{conn.disconnect();}
            }
            throw new IOException();
        }finally{part.delete();}
    }
}
