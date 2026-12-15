package dev.muse.plus;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Path;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.AlarmClock;
import java.util.function.Consumer;

final class PhoneTools {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static int generation;
    private static boolean running;
    private static android.app.AlertDialog confirmation;
    private static Consumer<String> pending;
    private static Ai.Job proposal;
    private static boolean maySuggest(Store store){
        return Ai.flash(store) && !store.flag("offline") && store.flag("shareContext")
                && store.flag("tools") && store.flag("observe");
    }

    private static void suggest(Context c,ScreenAccess access,ScreenAccess.Snapshot before,String arg,int id){
        // Use only the original user's requested label and visible buttons from the permitted window.
        access.capture(false,frame->{
            if(id!=generation)return;
            if(!before.equals(access.snapshot()) || !maySuggest(Store.get(c))){
                finish("画面または設定が変わりました");return;
            }
            var labels=access.buttonLabels(before);
            if(labels.isEmpty()){finish("候補が見つかりません。表示名で頼んでください");return;}
            proposal=Ai.run(Store.get(c),new Ai.Request("selectTool",arg+"を押して",
                    new org.json.JSONArray(labels).toString(),"",""),ignored->{},answer->{
                if(id!=generation)return;
                proposal=null;
                int index=Integer.parseInt(answer);
                if(index<0 || index>=labels.size() || access!=ScreenAccess.active
                        || !before.equals(access.snapshot()) || !maySuggest(Store.get(c))){
                    finish("対象を確認できなかったため操作していません");return;
                }
                prepare(c,new PhoneRequest("select",labels.get(index)),id,false);
            },error->{if(id==generation)finish(error);});
        },error->{if(id==generation)finish(error);});
    }

    static void stop() {
        if(proposal!=null){proposal.cancel();proposal=null;}
        generation++;
        running=false;
        if(confirmation!=null){confirmation.dismiss();confirmation=null;}
        finish("操作を中断しました");
    }
    private static void finish(String message){
        running=false;
        var cb=pending;
        pending=null;
        if(MuseOverlay.active!=null)MuseOverlay.active.operationState(false);
        if(cb!=null)cb.accept(message);
    }

    static void conversation(Context c,PhoneRequest request,Consumer<String> result){
        if(request.tool().equals("help")){
            Store store=Store.get(c);
            String screen=store.flag("observe") && ScreenAccess.active!=null?"許可された画面は「この画面を説明して」で一緒に見られますわ。":"画面参照は今オフです。";
            result.accept(screen+(store.flag("tools")?"「YouTubeを開いて」「下にスクロールして」「次へを押して」のように頼んでくださいね。":"操作はオフです。設定から許可できます。"));
            return;
        }
        if(running){result.accept("操作中です。タップで中断できます");return;}
        if(!Store.get(c).flag("tools")){result.accept("設定で「会話で頼んだ操作」を許可してください");return;}
        running=true;
        pending=result;
        int id=++generation;
        if(MuseOverlay.active!=null)MuseOverlay.active.operationState(true);
        // Wait for the input window to leave before examining the foreground.
        MAIN.postDelayed(()->prepare(c,request,id,true),450);
    }
    private static String resolve(Context c,String label){
        var pm=c.getPackageManager();
        String app=null;
        for(var info:pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)){
            String name=info.activityInfo.packageName;
            if(!info.loadLabel(pm).toString().equalsIgnoreCase(label))continue;
            if(app!=null && !app.equals(name))return null;
            app=name;
        }
        return app;
    }
    private static void prepare(Context c,PhoneRequest r,int id,boolean allowProposal){
        if(id!=generation)return;
        Store store=Store.get(c);
        if(!store.flag("tools") || !c.getSystemService(android.os.PowerManager.class).isInteractive()
                || c.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked()){stop();return;}
        try{
            var access=ScreenAccess.active;
            var before=access==null?null:access.snapshot();
            String arg=r.arg();
            if(r.tool().equals("launch")){
                arg=resolve(c,arg);
                if(arg==null || !store.permitted(arg)){finish("アプリ名が一致しないか、操作の対象外です");return;}
            } else if(r.tool().equals("search")){
                if(Rules.confidential(arg)){finish("機密情報を含む可能性があるため、検索しませんでした");return;}
                if(store.flag("offline")){finish("オフライン中は検索できません");return;}
            } else if(!java.util.Set.of("volume","copy","timer").contains(r.tool()) && before==null){
                finish("対象が見えません。ユーザー補助と対象アプリを確認してください");return;
            }
            if(r.tool().equals("select") || r.tool().equals("media")){
                var button=access.control(before,arg);
                if(button==null && allowProposal && "select".equals(r.tool()) && maySuggest(store)
                        && ScreenAccess.safeLabel(arg) && !arg.matches(".*[「」].*")){
                    suggest(c,access,before,arg,id);
                    MAIN.postDelayed(()->{if(id==generation && running && confirmation==null)stop();},20000);
                    return;
                }
                if(button==null){finish("「"+arg+"」を一つに特定できません。操作ボタンを表示してください");return;}
                boolean media=r.tool().equals("media") && "com.google.android.youtube".equals(before.target().app())
                        && "android.widget.ImageButton".contentEquals(String.valueOf(button.getClassName()));
                if(!media){
                    confirmation=new android.app.AlertDialog.Builder(c,android.R.style.Theme_Material_Light_Dialog_Alert)
                        .setTitle("このボタンを押しますか？").setMessage(before.target().app()+"\n「"+arg+"」")
                        .setNegativeButton("中止",(d,w)->stop()).setOnCancelListener(d->stop())
                        .setPositiveButton("押す",(d,w)-> MAIN.postDelayed(()->{
                            if(id==generation)press(access,before,button,r,id);
                        },350)).create();
                    if(!(c instanceof android.app.Activity))confirmation.getWindow().setType(android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
                    confirmation.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
                    confirmation.show();
                    MAIN.postDelayed(()->{if(id==generation && running && confirmation!=null && confirmation.isShowing())stop();},20000);
                } else press(access,before,button,r,id);
                return;
            }
            int volume=c.getSystemService(AudioManager.class).getStreamVolume(AudioManager.STREAM_MUSIC);
            if(r.tool().equals("scroll"))access.beginScrollCheck();
            apply(c,r.tool(),arg,store.flag("offline"));
            verify(c,before,r.tool(),arg,volume,id);
        }catch(RuntimeException failure){finish("操作できませんでした。権限と対象を確認してください");}
    }
    private static void press(ScreenAccess access,ScreenAccess.Snapshot before,
            android.view.accessibility.AccessibilityNodeInfo button,PhoneRequest r,int id){
        confirmation=null;
        try{
            var current=access.control(before,r.arg());
            if(access!=ScreenAccess.active || !Store.get(access).flag("tools") || !button.equals(current)
                    || !current.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)){
                finish("対象が変わったか、ボタンを押せませんでした");return;
            }
            verify(access,before,r.tool(),r.arg(),0,id);
        }catch(RuntimeException failure){finish("ボタンの操作を確認できませんでした");}
    }
    private static void verify(Context c,ScreenAccess.Snapshot before,String tool,String arg,int volume,int id){
        MAIN.postDelayed(()->{
            if(id!=generation)return;
            var access=ScreenAccess.active;
            if(!Store.get(c).flag("tools")){stop();return;}
            var after=access==null?null:access.snapshot();
            if(tool.equals("launch") && after!=null && after.target().app().equals(arg))finish("指定のアプリが開いています");
            else if(tool.equals("volume") && c.getSystemService(AudioManager.class).getStreamVolume(AudioManager.STREAM_MUSIC)!=volume)finish("音量が変わりました");
            else if(tool.equals("scroll") && after!=null && before.target().equals(after.target()) && access.didScroll(after.target()))
                finish("ページのスクロールを確認しました");
            else if(tool.equals("back") && after!=null && !before.target().equals(after.target()))finish("別の画面に移りました");
            else if(tool.equals("search") && after!=null && !after.equals(before) && access.containsText(after.target(),arg))
                finish("検索語が移動先に表示されています");
            else if(tool.equals("select") && after!=null && before.target().equals(after.target()) &&
                    !before.equals(after) && !access.containsText(after.target(),arg))
                finish("押したボタンが消え、表示が変わりました");
            else if(tool.equals("media") && after!=null && before.target().equals(after.target()) &&
                    access.control(after,arg.equals("再生")?"一時停止":"再生")!=null)finish("再生ボタンの切り替わりを確認しました");
            else if(after!=null && before!=null && !before.equals(after))finish("画面が変化しました。目的の操作が完了したかは未確認です");
            else finish("操作を要求しましたが、結果を確認できませんでした");
        },1150);
    }

    static boolean running() { return running; }

    private static void apply(Context c, String tool, String arg, boolean offline) {
        ScreenAccess service = ScreenAccess.active;
        switch (tool) {
            case "launch" -> {
                Intent intent = c.getPackageManager().getLaunchIntentForPackage(arg);
                if (intent == null) throw new IllegalArgumentException();
                launch(c, intent);
            }
            case "back", "home", "recents" -> {
                int action = switch (tool) {
                    case "back" -> AccessibilityService.GLOBAL_ACTION_BACK;
                    case "home" -> AccessibilityService.GLOBAL_ACTION_HOME;
                    default -> AccessibilityService.GLOBAL_ACTION_RECENTS;
                };
                if (service == null || !service.performGlobalAction(action)) throw new IllegalStateException();
            }
            case "scroll", "swipe" -> {
                if (service == null || !service.gestureAllowed()) throw new IllegalStateException();
                var display = c.getResources().getDisplayMetrics();
                float x = display.widthPixels * 0.5f;
                float top = display.heightPixels * 0.31f;
                float bottom = display.heightPixels * 0.69f;
                boolean up = arg.equals("up");
                Path path = new Path();
                path.moveTo(x, up ? bottom : top);
                path.lineTo(x, up ? top : bottom);
                var gesture = new GestureDescription.Builder()
                        .addStroke(new GestureDescription.StrokeDescription(path, 0, 310)).build();
                if (!service.dispatchGesture(gesture, null, null)) throw new IllegalStateException();
            }
            case "copy" -> c.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Engawa", arg));
            case "search" -> {
                if (offline) throw new IllegalStateException();
                launch(c, new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search").buildUpon()
                        .appendQueryParameter("q", arg).build()));
            }
            case "volume" -> c.getSystemService(AudioManager.class).adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    arg.equals("up") ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
            case "timer" -> launch(c, new Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, Integer.parseInt(arg)).putExtra(AlarmClock.EXTRA_SKIP_UI, false));
            default -> throw new IllegalArgumentException();
        }
    }
    private static void launch(Context c, Intent intent) { c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
}
