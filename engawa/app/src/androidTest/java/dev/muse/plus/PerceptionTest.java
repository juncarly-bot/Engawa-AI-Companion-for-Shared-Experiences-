package dev.muse.plus;

import android.graphics.*;
import android.view.animation.Transformation;
import android.widget.TextView;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

public class PerceptionTest {
    @Test public void multilingualCaptions() throws Exception {
        ScreenAccess.ensureOcr(InstrumentationRegistry.getInstrumentation().getTargetContext());
        ScreenAccess.ensureOcr(InstrumentationRegistry.getInstrumentation().getTargetContext());
        for(String label:new String[]{"勝利","得分","SCORE"}){
            Bitmap image=Bitmap.createBitmap(960,540,Bitmap.Config.ARGB_8888);
            var canvas=new Canvas(image);
            canvas.drawColor(Color.BLACK);
            Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(Color.WHITE);
            paint.setTextSize(78);
            canvas.drawText(label+" 123",150,450,paint);
            try(var reader=label.equals("得分")?TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build()):
                    TextRecognition.getClient(new JapaneseTextRecognizerOptions.Builder().build())){
                var text=Tasks.await(reader.process(InputImage.fromBitmap(image,0)),40,TimeUnit.SECONDS);
                String result=text.getText().replaceAll("\\s+","");
                System.out.println("Engawa OCR fixture "+label+" -> "+result);
                assertTrue(result,result.contains("123"));
                assertTrue(text.getTextBlocks().get(0).getBoundingBox().centerY()>320);
            }finally{image.recycle();}
        }
    }
    @Test public void motionKeepsTouchTarget(){
        var runner=InstrumentationRegistry.getInstrumentation();
        runner.runOnMainSync(()->{
            var view=new TextView(runner.getTargetContext());
            view.layout(0,0,100,140);
            var cue=new BodyMotion().choose("win",0,false,100,90,90,.9,1);
            var anim=new GestureAnimation(view,cue);
            Transformation tr=new Transformation();
            anim.applyTransformation(.25f,tr);
            assertFalse(tr.getMatrix().isIdentity());
            assertEquals(140,view.getHeight());
            assertEquals(0,view.getTop());
        });
    }
}
