package dev.muse.plus;

import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.util.*;
import org.junit.*;

/** Black-box walk on an empty lab AVD. No app classes, reflection, mocks, or calls to app services. */
public final class WalkTest {
    private UiAutomation ui;
    private File dir;
    private PrintWriter log;
    private long start;
    private String last="";
    private int serial;
    private void dump(AccessibilityNodeInfo n,List<AccessibilityNodeInfo> list){
        if(n==null || list.size()>=350)return;
        if(n.isVisibleToUser())list.add(n);
        for(int i=0;i<n.getChildCount();i++)dump(n.getChild(i),list);
    }
    private List<AccessibilityNodeInfo> nodes(){
        List<AccessibilityNodeInfo> list=new ArrayList<>();
        for(var w:ui.getWindows())dump(w.getRoot(),list);
        StringBuilder b=new StringBuilder();
        for(var n:list){
            if(!"dev.muse.plus".contentEquals(String.valueOf(n.getPackageName())))continue;
            if(n.getContentDescription()!=null)b.append(n.getContentDescription()).append('|');
            else if(n.getText()!=null)b.append(n.getText()).append('|');
        }
        if(!last.contentEquals(b)){
            last=b.toString();
            log.println((SystemClock.elapsedRealtime()-start)+" "+last.replace('\n',' '));
        }
        return list;
    }
    private AccessibilityNodeInfo find(String name){
        for(var n:nodes()){
            if(name.equals(String.valueOf(n.getText())) || name.equals("input") && n.isEditable()
                    || name.equals("actor") && "dev.muse.plus".contentEquals(String.valueOf(n.getPackageName())) && String.valueOf(n.getContentDescription()).startsWith("Engawa "))return n;
        }
        return null;
    }
    private AccessibilityNodeInfo waitFor(String name){
        for(int i=0;i<40;i++){
            var n=find(name);
            if(n!=null)return n;
            SystemClock.sleep(400);
        }
        for(var n:nodes())log.println("window "+n.getPackageName()+" "+n.getText());
        throw new AssertionError("Missing "+name+" "+last);
    }
    private void tap(String name){
        var n=waitFor(name);
        Rect r=new Rect();
        n.getBoundsInScreen(r);
        log.println("TAP "+name+" "+r);
        long t=SystemClock.uptimeMillis();
        for(int action:new int[]{0,1}){
            var event=MotionEvent.obtain(t,SystemClock.uptimeMillis(),action,r.centerX(),r.centerY(),0);
            event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            Assert.assertTrue(ui.injectInputEvent(event,true));
            event.recycle();
            SystemClock.sleep(75);
        }
        SystemClock.sleep(600);
    }
    private void shot()throws Exception{
        // Android redacts FLAG_SECURE windows. Only use the synthetic non-secure reader for PNGs.
        var bitmap=ui.takeScreenshot();
        if(bitmap==null)return;
        try(var stream=new FileOutputStream(new File(dir,"reader"+serial+++".png"))){
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,stream);
        }finally{bitmap.recycle();}
    }
    private void launch(String args)throws Exception{
        try(var fd=ui.executeShellCommand("am start -W -n "+args);
            var in=new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)){in.readAllBytes();}
        SystemClock.sleep(1200);
    }
    private void readTrace()throws Exception{
        log.println("TRACE");
        launch("dev.muse.plus/.MainActivity");
        tap("設定");
        String diagnostics="開発者向け設定・デバッグ情報";
        for(int i=0;i<15 && find(diagnostics)==null;i++){
            for(var n:nodes())if(n.isScrollable() && n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))break;
            SystemClock.sleep(500);
        }
        tap(diagnostics);
        // The command reply may still cover the bottom of settings.
        for(int i=0;i<40 && last.contains("返答 ");i++){SystemClock.sleep(500);nodes();}
        tap("AI の判断トレース");
        waitFor("開発者向け設定に戻る");
        for(int i=0;i<30;i++){
            boolean more=false;
            for(var n:nodes())if(n.isScrollable() && n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)){more=true;break;}
            if(!more)break;
            SystemClock.sleep(500);
        }
    }
    @Test public void tenMinutes()throws Exception{
        Assume.assumeTrue("isolated AVD", "true".equals(InstrumentationRegistry.getArguments().getString("experience")));
        var ins=InstrumentationRegistry.getInstrumentation();
        boolean live="true".equals(InstrumentationRegistry.getArguments().getString("flash"));
        boolean rapid="true".equals(InstrumentationRegistry.getArguments().getString("rapid"));
        boolean av="true".equals(InstrumentationRegistry.getArguments().getString("av"));
        if(live){
            var automation=ins.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            boolean emulator=false;
            for(String prop:new String[]{"ro.boot.qemu","ro.kernel.qemu"}) {
                try(var in=new android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("getprop "+prop))) {
                    emulator |= "1".equals(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).trim());
                }
            }
            Assert.assertTrue("QEMU guest required",emulator);
            var target=ins.getTargetContext();
            var store=Store.get(target);
            var tokenFile=new File(target.getCacheDir(),"lab-token");
            String token=new String(java.nio.file.Files.readAllBytes(tokenFile.toPath()),java.nio.charset.StandardCharsets.UTF_8).strip();
            Assert.assertTrue(tokenFile.delete());
            Assert.assertFalse(token.isBlank());
            store.prefs.edit().putString("mode","cloud").putString("provider","deepseek")
                    .putBoolean("turbo","true".equals(InstrumentationRegistry.getArguments().getString("turbo")))
                    .putBoolean("shareContext",true).putBoolean("deepseekImages",true).putBoolean("observeVision",true)
                    .putInt("dailyBudgetCents",25).putInt("monthlyBudgetCents",25)
                    .putBoolean("audioContext",av).putInt("frequency",76).putInt("bubbleGapSeconds",40).commit();
            Keys.save(store,token);
        }
        dir=new File(ins.getTargetContext().getCacheDir(),"walk");
        Assert.assertTrue(dir.mkdirs());
        log=new PrintWriter(new FileOutputStream(new File(dir,"ui.txt")),true);
        ui=ins.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        var info=ui.getServiceInfo();
        info.flags|=android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        ui.setServiceInfo(info);
        start=SystemClock.elapsedRealtime();
        try{
            launch("dev.muse.plus/.MainActivity");
            for(String cmd:new String[]{"enabled_accessibility_services dev.muse.plus/dev.muse.plus.ScreenAccess","accessibility_enabled 1"}){
                try(var fd=ui.executeShellCommand("settings put secure "+cmd); var in=new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)){in.readAllBytes();}
            }
            SystemClock.sleep(3500);
            tap("一緒に過ごす");
            tap("同意して開始");
            if(av){
                SystemClock.sleep(2200);
                // Standard system projection permission. Only on the empty QEMU fixture.
                for(String s:new String[]{"A single app","A single app only","Share one app","One app","1 つのアプリ","1 つのアプリのみ"}){
                    if(find(s)!=null){tap(s);break;}
                }
                for(String s:new String[]{"Entire screen","Share entire screen","画面全体"}){
                    if(find(s)!=null){tap(s);break;}
                }
                for(String s:new String[]{"Start now","Share screen","Share","今すぐ開始","共有"}){
                    if(find(s)!=null){tap(s);break;}
                }
                SystemClock.sleep(1500);
                for(var n:nodes())if("com.android.systemui".equals(String.valueOf(n.getPackageName())) && n.getText()!=null)
                    log.println("SYSTEM "+n.getText());
            }
            waitFor("常駐を停止");
            SystemClock.sleep(2300);
            if(rapid){
                start=SystemClock.elapsedRealtime();
                launch("dev.muse.fixture/.Reader --ez rapid true");
                log.println("FILM");
                while(SystemClock.elapsedRealtime()-start<147000){nodes();SystemClock.sleep(160);}
            }else{
            launch("dev.muse.fixture/.Reader --ez film true"+(live?" --ez mixed true":""));
            start=SystemClock.elapsedRealtime();
            log.println("FILM");
            for(int scene=0;scene<10;scene++){
                shot();
                while(SystemClock.elapsedRealtime()-start<(scene+1)*60000L){
                    nodes();
                    SystemClock.sleep(850);
                }
            }
            }
            log.println("COMMAND");
            for(int attempt=0;attempt<3 && find("input")==null;attempt++){
                tap("actor");
                SystemClock.sleep(1250);
                shot();
            }
            var field=waitFor("input");
            var args=new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,live?"続きを見るボタンを押して":"次のページを押して");
            Assert.assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args));
            tap("送信");
            tap("押す");
            waitFor("前のページ");
            SystemClock.sleep(2400);
            nodes();shot();
            readTrace();
            if(live){
                var store=Store.get(ins.getTargetContext());
                log.println("Audio busy blocks "+PlaybackService.activeBlocks.get());
                log.println("Vision observation responses "+Ai.visionResponses.get());
                log.println("BUDGET "+new UsageBudget(store).summary());
                Assert.assertTrue("Missing real API usage",store.prefs.getLong("reportedOutput",0)>0);
            }
        }catch(AssertionError failure){
            log.println("FAIL "+failure);
            try { readTrace(); }catch(Throwable ignored){log.println("trace unavailable "+ignored);}
            throw failure;
        }finally{log.close();if(live)Keys.clear();}
    }
}
