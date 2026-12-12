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
            for(String f:new String[]{"model.int8.onnx","tokens.txt","ja.wav"}){
                try(var pipe=new ParcelFileDescriptor.AutoCloseInputStream(runner.getUiAutomation()
                        .executeShellCommand("cat /data/local/tmp/engawa-pcm/"+f));
                    var out=new FileOutputStream(new File(folder,f))){pipe.transferTo(out);}
            }
            assertTrue(SoundModel.ready(context));
            var wav=java.nio.file.Files.readAllBytes(new File(folder,"ja.wav").toPath());
            assertEquals(230444,wav.length);
            var pcm=new short[115200];
            ByteBuffer.wrap(wav,44,wav.length-44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm);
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
