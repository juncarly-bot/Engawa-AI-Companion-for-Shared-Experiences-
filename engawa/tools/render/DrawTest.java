package dev.muse.plus;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import android.graphics.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class DrawTest {
 @Test public void drawAll() throws Exception {
   var art=new WebpMascot(RuntimeEnvironment.getApplication().getAssets(),()->true);
   art.setBounds(0,0,160,160);
   var b=Bitmap.createBitmap(160,160,Bitmap.Config.ARGB_8888);
   var c=new Canvas(b);
   var all=new java.util.HashSet<>(art.track.sequences.keySet());
   all.addAll(art.track.expansion.clips.keySet());
   Assert.assertEquals(53,all.size());
   int frames=0;
   for(String key:all) {
     var clip=art.track.expansion.clips.get(key);
     int duration=clip==null?art.track.sequences.get(key).total():clip.duration();
     for(int ms=0;ms<duration;ms+=100){
       art.track.preview(key,android.os.SystemClock.elapsedRealtime()-ms);
       b.eraseColor(0);
       art.draw(c);
       int count=0;
       for(int y=0;y<160;y+=2)for(int x=0;x<160;x+=2)if((b.getPixel(x,y)>>>24)>128)count++;
       Assert.assertTrue(key+" "+ms+" "+count,count>200 && count<6100);
       frames++;
     }
   }
   System.out.println("rendered "+frames);
 }
}
