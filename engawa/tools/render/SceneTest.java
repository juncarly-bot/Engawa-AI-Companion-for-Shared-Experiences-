package dev.muse.plus;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import android.graphics.*;
import android.view.*;
import java.util.concurrent.TimeUnit;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="ja-rJP-w412dp-h890dp-normal-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SceneTest {
 @Test public void draw() throws Exception {
   var controller=Robolectric.buildActivity(MainActivity.class).setup();
   var a=controller.get();
   var root=(ViewGroup)a.findViewById(android.R.id.content);
   var v=(Veranda)root.getChildAt(0);
   for(int i=0;i<12;i++){
     Thread.sleep(200);
     Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(60,TimeUnit.MILLISECONDS);
   }
   for(int i=0;i<3;i++){
     if(i==1)v.compose();
     int w=i==2?850:412,h=i==0?890:i==1?480:270;
     v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
     v.layout(0,0,w,h);
     var actor=v.getChildAt(1);
     Assert.assertTrue(actor.getBackground() instanceof WebpMascot);
     Assert.assertTrue(actor.getTop()>=0 && actor.getHeight()>0);
     if(i>0)Assert.assertTrue(v.editing() && actor.getBottom()<=v.getChildAt(4).getTop());
     var b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
     v.draw(new Canvas(b));
     try(var f=new java.io.FileOutputStream(System.getenv("PREVIEWS")+"/veranda"+i+".png")){b.compress(Bitmap.CompressFormat.PNG,100,f);}
   }
   controller.pause().stop().destroy();
 }
 @Test public void invitationUsesTheSameClockAsTheActor() throws Exception {
   LifeHost.reset();
   var controller=Robolectric.buildActivity(MainActivity.class).setup();
   var a=controller.get();
   Store.get(a).prefs.edit().putString("mode","mock").apply();
   var root=(ViewGroup)a.findViewById(android.R.id.content);
   var v=(Veranda)root.getChildAt(0);
   var engine=LifeHost.life(a);
   v.getChildAt(1).performClick();
   var input=(Composer)v.getChildAt(4);
   input.field.setText("一緒にお茶にしよう");
   input.field.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
   Assert.assertFalse(v.editing());
   Assert.assertEquals(LifeEngine.Action.TEA,engine.action());
   var looper=Shadows.shadowOf(android.os.Looper.getMainLooper());
   for(int i=0;i<18;i++){
     Thread.sleep(100);
     looper.idleFor(220,TimeUnit.MILLISECONDS);
   }
   var actor=v.getChildAt(1);
   var art=(WebpMascot)actor.getBackground();
   Assert.assertSame(engine,LifeHost.life(a));
   Assert.assertEquals("sip",engine.stage());
   Assert.assertEquals("poses/tea_sip",art.track.choose(android.os.SystemClock.elapsedRealtime(),"idle",engine.stage(),engine.elapsedInAction(),false,false,"").path());
   controller.pause().stop().destroy();
 }
}
