package dev.muse.plus;

import androidx.test.platform.app.InstrumentationRegistry;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.*;
import java.util.concurrent.*;
import org.junit.*;
import static org.junit.Assert.*;

public class PlaybackTest {
    @Test public void jniLoads() throws Exception {
        Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer");
        assertEquals("会話",SoundWindow.event("<|Speech|>"));
    }
    @Test public void japanesePcmWithoutMicrophone() throws Exception {
        Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("engawaPcm")));
        var runner=InstrumentationRegistry.getInstrumentation();
        var context=runner.getTargetContext();
        File folder=SoundModel.folder(context);
        Assume.assumeFalse(folder.exists());
        assertTrue(folder.mkdirs());
        PlaybackWords words=new PlaybackWords();
        try{
            for(String f:new String[]{"model.int8.onnx","tokens.txt","ja.wav","yamnet.tflite"}){
                try(var pipe=new ParcelFileDescriptor.AutoCloseInputStream(runner.getUiAutomation()
                        .executeShellCommand("cat /data/local/tmp/engawa-pcm/"+f));
                    var out=new FileOutputStream(new File(folder,f))){pipe.transferTo(out);}
            }
            assertTrue(SoundModel.ready(context));
            var wav=java.nio.file.Files.readAllBytes(new File(folder,"ja.wav").toPath());
            assertEquals(230444,wav.length);
            var pcm=new short[115200];
            ByteBuffer.wrap(wav,44,wav.length-44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm);
            try(var engine=new org.tensorflow.lite.Interpreter(new File(folder,"yamnet.tflite"), YamNet.interpreterOptions())){
                float[] frame=new float[15600];
                float[][] scores=new float[1][521];
                float peak=0;
                for(int i=0;i+frame.length<=pcm.length;i+=frame.length){
                    for(int j=0;j<frame.length;j++)frame[j]=pcm[i+j]/32768f;
                    engine.run(frame,scores);
                    peak=Math.max(peak,scores[0][0]);
                }
                assertTrue("speech score "+peak,peak>.56f);
            }
            var result=new ArrayBlockingQueue<PlaybackWords.Result>(1);
            words.start(context,pcm,result::offer);
            var output=result.poll(90,TimeUnit.SECONDS);
            assertNotNull(output);
            assertTrue(output.text(),output.text().contains("弁当") && output.text().contains("パン"));
        }finally{
            words.close();
            for(File f:folder.listFiles())f.delete();
            folder.delete();
        }
    }
}
