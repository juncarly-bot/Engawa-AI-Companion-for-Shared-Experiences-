package dev.muse.plus;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int EXPORT = 41, IMPORT = 42, MIC = 43, NOTIFY = 44, IMPORT_MODEL = 45, IMPORT_CHARACTER = 46;
    private static final String[] KINDS = {"long","study","episode","project","open","summary"};
    private static final String[] KIND_LABELS = {"好み・目標","学習","エピソード","プロジェクト","未完了の話題","要約"};
    private Store store;
    private LinearLayout root;
    private ChatPanel chat;
    private Voice voice;
    private SpeechRecognizer recognizer;
    private Ai.Job planner;
    private boolean overlayVoice;
    private boolean foreground;
    private String page = "";
    private AlertDialog planDialog;
    private final android.os.Handler modelUi = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable refreshModelUi = this::updateModelUi;
    private TextView modelStatus;
    private android.widget.ProgressBar modelProgress;
    private android.widget.CheckBox modelVision;
    private android.widget.Spinner modelSelector;
    private android.widget.Button modelDownload;
    private String modelChoice;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        store = Store.get(this);
        if(store.prefs.contains("voiceInterval") && !store.prefs.contains("voiceGapSeconds"))
            store.prefs.edit().putInt("voiceGapSeconds",Math.min(3600,60*store.number("voiceInterval",4))).apply();
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0,()->{
            if(veranda!=null && veranda.back())return;
            if("home".equals(page))moveTaskToBack(true);else home();
        });
        voice = new Voice(this);
        handle(getIntent());
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handle(intent);
    }
    private void handle(Intent intent) {
        String action = intent.getAction();
        if ("settings".equals(action)) settings();
        else if ("models".equals(action)) models();
        else if ("voice".equals(action) && MuseOverlay.consumeVoiceRequest(intent.getStringExtra("museVoiceRequest"))) {
            home();
            overlayVoice = true;
            startSpeech();
        } else home();
    }
    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        if(veranda!=null)veranda.running(true);
        if ("models".equals(page)) updateModelUi();
    }
    @Override protected void onPause() {
        foreground = false;
        if(veranda!=null)veranda.running(false);
        modelUi.removeCallbacks(refreshModelUi);
        cancelPlan();
        super.onPause();
    }
    @Override protected void onDestroy() {
        cancelPlan();
        if (chat != null) chat.stop();
        if (recognizer != null) recognizer.destroy();
        voice.close();
        super.onDestroy();
    }
    private void base(String title, boolean scroll) {
        if(veranda!=null)veranda.running(false);
        veranda=null;
        modelUi.removeCallbacks(refreshModelUi);
        if (chat != null) chat.stop();
        chat = null;
        root = Ui.column(this);
        root.setBackgroundColor(Ui.BG);
        getWindow().getDecorView().setBackgroundColor(Ui.BG);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout() | android.view.WindowInsets.Type.ime());
            int x = Ui.dp(this, 18);
            int y = Ui.dp(this, 10);
            view.setPadding(x + bars.left, y + bars.top, x + bars.right, y + bars.bottom);
            return insets;
        });
        Ui.padding(root, 18, 10);
        if (scroll) {
            ScrollView container = new ScrollView(this);
            LinearLayout background = root;
            root = Ui.column(this);
            container.addView(root);
            background.addView(container, new LinearLayout.LayoutParams(-1, -1));
            setContentView(background);
        } else setContentView(root);
        root.addView(Ui.title(this, title, 26));
    }
    private Veranda veranda;
    private DiaryPort diary=new DiaryPort(){
        public List<Day> days(int limit){
            var result=new java.util.ArrayList<Day>();
            for(var d:CompanionData.diaryDays(MainActivity.this,limit))
                result.add(new Day(d.date(),d.body(),d.edited()?"訂正済み":d.writtenBy()));
            return result;
        }
        public boolean edit(String date,String body){return CompanionData.editDiary(MainActivity.this,date,body);}
        public void delete(String date){CompanionData.deleteDiary(MainActivity.this,date);}
    };
    void diarySource(DiaryPort source){diary=source;}
    private LinearLayout tabs(int index){
        var bar=Ui.row(this);
        bar.setBackgroundColor(0xf01c1823);
        String[] names={"縁側","思い出","人物","設定"};
        Runnable[] actions={this::home,this::journal,this::profile,this::settings};
        for(int i=0;i<4;i++){
            var b=Ui.button(this,names[i],actions[i]);
            b.setTextSize(14);b.setSelected(i==index);
            b.setBackground(Ui.background(this,i==index?0xff463646:0x00000000,17));
            b.setTextColor(i==index?0xffffdfbb:Ui.MUTED);
            b.setPadding(0,0,0,0);
            bar.addView(b,new LinearLayout.LayoutParams(0,Ui.dp(this,52),1));
        }
        return bar;
    }
    private void section(String title,int index){
        base(title,true);
        page="section";
        LinearLayout box=(LinearLayout)root.getParent().getParent();
        box.getChildAt(0).setLayoutParams(new LinearLayout.LayoutParams(-1,0,1));
        box.addView(tabs(index));
    }
    private void startOverlay(){
        if(!Settings.canDrawOverlays(this)){
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:"+getPackageName())));
            return;
        }
        startForegroundService(new Intent(this,MuseOverlay.class));
    }
    private void home(){
        page="home";
        if(veranda!=null)veranda.running(false);
        if(chat!=null)chat.stop();
        modelUi.removeCallbacks(refreshModelUi);
        var controls=Ui.column(this);
        controls.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        var together=Ui.button(this,"一緒に過ごす",()->{
            if(MuseOverlay.active!=null)stopAll();else startOverlay();
            if(veranda!=null)veranda.refreshControls();
        });
        together.setBackground(Ui.background(this,0xf3352733,26));
        together.setTextColor(0xffffe1bb);
        Ui.padding(together,24,6);
        var params=new LinearLayout.LayoutParams(-2,Ui.dp(this,48));
        params.bottomMargin=Ui.dp(this,8);
        controls.addView(together,params);
        controls.addView(tabs(0));
        chat=new ChatPanel(this,voice,()->{overlayVoice=false;startSpeech();});
        LifeHost.life(this).profile(CharacterProfile.configured(store));
        veranda=new Veranda(this,chat,controls);
        setContentView(veranda);
        veranda.running(foreground);
        together.setText(MuseOverlay.active==null?"一緒に過ごす":"常駐を停止");
    }
    private void journal(){
        section("思い出",1);
        button("作品ごとの記憶・感想",this::narrativeWorks);
        button("記憶を検索・編集・削除",this::memories);
        button("会話履歴",()->{home();veranda.showHistory();});
        var today=CompanionData.day(this,null);
        heading("今日の様子");
        var summary=new java.util.StringJoiner("　");
        today.minutes().forEach((category,min)->{if(min>0)summary.add(category+" "+min+"分");});
        if(today.won()+today.lost()>0)summary.add(today.won()+"勝 "+today.lost()+"敗");
        if(today.goalMinutes()>0)summary.add("目標 "+today.goalMinutes()+"分"+(today.goalReached()?" 達成":""));
        label(summary.length()>0?summary.toString():"今日はまだ記録がありません");
        if(today.level()>0){
            label(today.snoozed()?"今日は声かけをお休み中":"声かけ "+today.nudges()+"回");
            if(!today.snoozed())button("今日は声かけ不要",()->{CompanionData.snoozeToday(this);journal();});
        }
        heading("日記");
        button("日記を書く・検索する",()->diaryPage(""));
        var days=diary.days(3);
        for(var d:days){
            button(d.date()+"　"+d.by(),()->{
                var edit=Ui.input(this,"日記",d.body());
                new AlertDialog.Builder(this).setView(edit).setPositiveButton("訂正",(dialog,which)->{
                    if(!diary.edit(d.date(),edit.getText().toString()))toast("保存できませんでした");
                    journal();
                }).setNeutralButton("削除",(dialog,which)->new AlertDialog.Builder(this).setMessage("この日の日記を削除しますか？")
                    .setPositiveButton("削除",(x,y)->{diary.delete(d.date());journal();}).setNegativeButton("取消",null).show())
                    .setNegativeButton("取消",null).show();
            });
            label(d.body());
        }
        if(days.isEmpty())label("表示できる日記はまだありません。");
        heading("一緒に過ごした時間");
        var entries=store.rows("episode",30);
        if(entries.isEmpty())label("保存した共同体験がここに並びます。");
        for(var entry:entries){
            button(android.text.format.DateFormat.format("yyyy年M月d日",entry.optLong("updated")).toString(),()->editMemory(entry));
            label(entry.optString("body"));
        }
    }
    private void profile(){
        var who=CharacterProfile.configured(store);
        section(who.name(),2);
        heading("人となり");label(who.personality());
        heading("好きなもの");label(who.interests());
        heading("話し方");label(who.voiceStyle());
        button("個性としぐさ",this::characterOptions);
        button("外見・素材の詳細",this::advanced);
    }
    private void settings(){
        section("設定",3);
        button("常駐・観察・操作を即時停止",this::stopAll);
        button("常駐を開始",()->{ if(Settings.canDrawOverlays(this))startOverlay();else toast("詳細設定から重ねて表示する権限を許可してください"); });
        button("生活サポートと日記",this::supportSettings);
        button("詳細設定",this::advanced);
        heading("過ごし方");
        choice("反応","talkStyle",new String[]{"表現豊か","控えめ"},new String[]{"lively","calm"});
        toggle("自発的な発言を読み上げる","speakProactive");
        toggle("縁側に雨を降らせる","verandaRain");
        heading("プライバシー");
        toggle("画面観察を有効にする","observe");
        toggle("完全オフライン","offline");
        toggle("画面・会話履歴・関連記憶のクラウド送信を許可","shareContext");
        toggle("会話を保存","history");
        toggle("再生音の認識結果を観察・記憶に利用","audioContext");
        button("再生音の取得を停止",()->stopService(new Intent(this,PlaybackService.class)));
        button("アプリ内データをすべて削除",this::confirmDelete);
        button("操作",this::tools);
    }
    private void characterOptions() {
        base("キャラクターの詳細", true);
        button("設定に戻る", this::settings);
        field("話し方", "voiceStyle", CharacterProfile.ITAKO.voiceStyle());
        field("興味", "interests", CharacterProfile.ITAKO.interests());
        slider("お茶の好み", "teaPreference", 0, 100, 30);
        slider("読書の好み", "readingPreference", 0, 100, 20);
        slider("小さな身振りの頻度（100で活発）", "gestureRate", 0, 100, 75);
        slider("身体の動きの大きさ", "gestureAmplitude", 0, 100, 75);
        slider("感情表現の強さ", "expressionStrength", 0, 100, 60);
        slider("まばたきの頻度（%）", "motionTempo", 50, 150, 100);
        slider("移動距離（dp）", "restDistance", 0, 32, 18);
        slider("読み上げ音量（%）", "voiceVolume", 0, 100, 100);
    }

    private void advanced() {
        if (recognizer != null) recognizer.cancel();
        page = "settings";
        base("設定", true);
        button("縁側に戻る", this::home);
        button("内蔵 Qwen の管理", this::models);
        button("一緒に楽しむ設定（感想・感情・作品の記憶をまとめて有効化）", this::enjoySetup);
        heading("常駐と権限");
        label("観察を始めるには、画面参照サービスを有効にし、許可アプリを追加して常駐を開始します。");
        button("ほかのアプリの上に表示する権限", () -> startActivity(new Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))));
        button("アクセシビリティ設定", () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        button("通知を許可", () -> {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                toast("通知は許可されています");
            } else requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFY);
        });
        button("常駐を開始", () -> {
            if (!Settings.canDrawOverlays(this)) { toast("先に重ねて表示する権限を有効にしてください"); return; }
            startForegroundService(new Intent(this, MuseOverlay.class));
            toast("Engawa のフローティングボタンから会話できます");
        });
        button("常駐・観察・操作を即時停止", this::stopAll);

        heading("AI モデルと API 接続");
        choice("モデル切替", "mode", new String[]{"モック","内蔵 Qwen","外部 localhost","クラウド優先","自動切替"},
                new String[]{"mock","embedded","local","cloud","auto"});
        choice("クラウド API", "provider", new String[]{"OpenAI 互換","Gemini","DeepSeek Flash"},
                new String[]{"openai","gemini","deepseek"});
        field("ローカル URL", "localUrl", "http://127.0.0.1:8080/v1");
        field("ローカルモデル名", "localModel", "qwen3.5");
        toggle("ローカルモデルは画像入力対応", "localVision");
        field("クラウド URL", "cloudUrl", "https://api.openai.com/v1");
        field("クラウドモデル名", "cloudModel", "gpt-4.1-mini");
        toggle("クラウドモデルは画像入力対応", "cloudVision");
        toggle("DeepSeek へ端末内 Qwen の画像要約を渡す", "deepseekLocalVision");
        label("画像対応 Qwen の取得と画面送信許可が必要です。送信するのは要約と画面文字です。");
        button("クラウド API キーを登録・消去", this::apiKey);

        heading("人格と音声");
        field("名前", "name", CharacterProfile.ITAKO.name());
        field("人格・口調・一人称・関心・学習方針・カスタム指示", "persona",
                CharacterProfile.ITAKO.personality());
        toggle("VOICEVOX:東北イタコ（別途起動した端末内 127.0.0.1:50021 に読み上げ文を渡す）","itakoVoice");
        toggle("自発的な発言を読み上げる", "speakProactive");
        toggle("端末内音声認識が使えない場合に外部音声サービスを許可", "speechCloud");
        toggle("OCR を中国語に切り替える（既定は日本語）", "ocrChinese");

        heading("キャラクター素材");
        try(var manifest=getAssets().open("engawa/manifest-light.json")){
            label("内蔵 · 東北イタコ（非公式二次創作）｜キャラクター権利者 株式会社SSS LLC。素材制作 Muse。個人・非商用の試作専用。素材・素材入りAPKの再配布は禁止です。");
            if(!store.text("characterPack","").isEmpty())
                toggle("取り込んだ PNG より内蔵 WebP を優先","useWebp");
        }catch(java.io.IOException absent){ /* No private pack in public builds. */ }
        button("キャラクター ZIP をインポート", () -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip");
            startActivityForResult(intent, IMPORT_CHARACTER);
        });
        label("manifest.json と透過 PNG を含む ZIP を選択します。");

        heading("自動観察の API 予算");
        label("DeepSeek の手動利用も概算に含め、上限到達時は自動観察を停止します。画像や実際の料金は異なる場合があります。");
        label(new UsageBudget(store).summary());
        slider("日額上限（セント）", "dailyBudgetCents", 0, 1000, 100);
        slider("月額上限（セント）", "monthlyBudgetCents", 0, 10000, 1000);
        label("送信前の概算を予約額に加算します。通信エラー時も予約額は残ります。");

        heading("キャラクターの生活");
        button("キャラクターの詳細", this::characterOptions);
        slider("キャラクターの大きさ", "characterSize", 64, 160, 110);
        slider("キャラクターの透明度（%）", "characterOpacity", 30, 100, 100);
        toggle("呼吸の動きを停止", "disableBreathing");
        toggle("まばたきを停止", "disableBlink");
        toggle("音声に合わせた口パクを停止", "disableLipSync");
        slider("生活行動の頻度（0で停止）", "lifeFrequency", 0, 100, 45);
        toggle("お茶を飲む行動を休止", "disableTea");
        toggle("読書する行動を休止", "disableReading");
        toggle("うたた寝を休止", "disableSleep");
        toggle("休憩時にキャラクターが画面端で少し移動する", "restMovement");

        heading("共同体験");
        choice("活動モード", "sharedMode",
                new String[]{"自動", "ゲーム", "動画", "読書", "勉強", "音楽"},
                new String[]{"自動", "ゲーム", "動画", "読書", "勉強", "音楽"});
        toggle("ゲーム・動画の画面文字と変化を定期取得", "sampleViewing");
        toggle("ゲーム・動画中は無言の反応を優先", "preferSilent");
        button("YAMNet 音響分類モデルを取得（4.1 MB）",()->{
            if(SoundModel.yam(this).isFile()){toast("導入済みです");return;}
            if(store.flag("offline")){toast("初回取得には通信が必要です");return;}
            SoundModel.installYam(getApplicationContext());
        });
        toggle("YAMNet で再生音を端末内分類","yamnet");
        button(SoundModel.ready(this)?"SenseVoice 導入済み":"音声モデルを取得（約240 MB）",()->{
            if(SoundModel.ready(this)){toast("検証済みのモデルを利用できます");return;}
            if(store.flag("offline")){toast("取得時のみ完全オフラインを解除してください");return;}
            new AlertDialog.Builder(this).setTitle("SenseVoice Small / FunASR")
                    .setMessage("Hugging Face から端末へ取得します。個人・非商用向け。モデル規約をご確認ください。")
                    .setNeutralButton("規約",(d,w)->startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE"))))
                    .setPositiveButton("同意して取得",(d,w)->SoundModel.install(getApplicationContext()))
                    .setNegativeButton("キャンセル",null).show();
        });
        toggle("再生音の日本語認識・音響分類（SenseVoice）", "playbackWords");
        toggle("音響特徴・認識文を観察AIと記憶候補に利用（クラウド許可時は送信）", "audioContext");
        button("再生音の分析を開始", this::startPlayback);
        button("再生音の分析を終了", () -> stopService(new Intent(this,PlaybackService.class)));
        toggle("ゲーム・動画・音楽中の自発発言は吹き出しのみ", "muteViewingVoice");
        slider("気分の持続時間（分）", "moodMinutes", 5, 180, 30);

        heading("観察と自発的な発言");
        toggle("画面観察を有効にする", "observe");
        toggle("文字が少ない共同鑑賞画面を画像でも観察（低頻度）", "observeVision");
        label("画像対応モデルが必要です。DeepSeek は文字情報で観察します。クラウド画像送信には画面送信許可が必要です。");
        button("観察を許可するアプリを選ぶ", this::chooseApps);
        field("許可するパッケージ（空白・カンマ区切り）", "allow", "");
        field("観察を禁止するパッケージ", "deny", "");
        slider("画面変化を AI で評価する最小間隔（秒）", "observeSeconds", 20, 180, 35);
        slider("観察 AI の呼び出し上限（回/時。変化の小さい場面は端末内で見送り）", "observeCallsPerHour", 5, 120, 60);
        choice("話し方の方針", "talkStyle", new String[]{"表現豊か（よく話し、感情を大きく表す）", "控えめ（従来の静観重視）"},
                new String[]{"lively", "calm"});
        slider("吹き出しの最小間隔（秒・表現豊か）", "bubbleGapSeconds", 15, 300, 35);
        slider("音声で話す最小間隔（秒・表現豊か）", "voiceGapSeconds", 20, 3600, 90);
        slider("発言頻度", "frequency", 0, 100, 45);
        slider("発言の最小間隔（分）", "interval", 1, 60, 5);
        field("鑑賞作品名・話数（切替時に変更、空欄で作品想起なし）","workTitle","");
        toggle("作品ごとの物語記憶を端末に保存（人物・関係・出来事。AI の推測として記録）", "narrativeMemory");
        button("物語記憶と関係性の確認・削除", this::narrativeWorks);
        slider("吹き出しの文字サイズ","bubbleText",12,22,14);
        toggle("吹き出しを淡い紫にする","lightBubble");
        slider("吹き出しの最大表示時間（秒）", "bubbleSeconds", 5, 60, 20);
        slider("好奇心", "curiosity", 0, 100, 50);
        slider("雑談の頻度", "smallTalk", 0, 100, 35);
        slider("学習支援", "learning", 0, 100, 60);
        slider("静音開始（時）", "quietFrom", 0, 23, 22);
        slider("静音終了（時。同じ時刻なら無効）", "quietTo", 0, 23, 7);
        label("画面消灯・高温時は観察を停止し、低電力時は観察頻度を下げます。");

        heading("プライバシーとデータ管理");
        toggle("完全オフライン（ローカル API またはモックのみ）", "offline");
        toggle("画面・会話履歴・関連記憶のクラウド送信を許可", "shareContext");
        toggle("会話保存を既定でオンにする", "history");
        toggle("自発的な発言を会話履歴に保存（画面由来の内容を含む場合あり）", "saveProactive");
        toggle("保存した会話から AI の記憶候補を保存", "extract");
        toggle("画面からの記憶候補をパネルに表示（確認して保存）", "screenCandidates");
        toggle("操作代行を許可する（毎回実行前に確認）", "tools");
        toggle("観察・操作をログに記録", "logs");
        button("観察・操作ログと評価", this::logs);
        button("デバッグ情報", this::diagnostics);
        button("記憶の管理・インポート・エクスポート", this::memories);
        button("アプリ内データをすべて削除", this::confirmDelete);
    }

    private void toggle(String title, String key) {
        Switch view = new Switch(this);
        view.setText(title);
        view.setChecked(store.flag(key));
        view.setMinHeight(Ui.dp(this, 48));
        view.setOnCheckedChangeListener((item, checked) -> {
            if (key.equals("offline") || key.equals("shareContext") || key.equals("observeVision")
                    || key.equals("localVision") || key.equals("cloudVision") || key.equals("deepseekLocalVision")) Ai.cancelAll();
            if (key.equals("offline") && recognizer != null) recognizer.cancel();
            if (key.equals("offline") && checked) ModelManager.pause(false);
            store.prefs.edit().putBoolean(key, checked).apply();
            if(key.equals("yamnet") || key.equals("audioContext") || key.equals("playbackWords")){
                Ai.cancelAll();
                stopService(new Intent(this,PlaybackService.class));
                refreshObservation();
            }
            if(key.equals("useWebp") && MuseOverlay.active!=null)MuseOverlay.active.refreshCharacterSize();
            if (key.equals("disableBreathing") && MuseOverlay.active != null) MuseOverlay.active.refreshBreathing();
            if (key.equals("observe") || key.equals("sampleViewing") || key.equals("shareContext") || key.equals("offline")
                    || key.equals("observeVision") || key.equals("localVision") || key.equals("cloudVision") || key.equals("deepseekLocalVision")) refreshObservation();
            if (key.equals("tools") && !checked) PhoneTools.stop();
        });
        root.addView(view);
    }
    private void field(String title, String key, String fallback) {
        button(title, () -> {
            EditText input = Ui.input(this, title, store.text(key, fallback));
            input.setMaxLines(6);
            new AlertDialog.Builder(this).setTitle(title).setView(input).setNegativeButton("取消", null)
                    .setPositiveButton("保存", (d, w) -> {
                        Ai.cancelAll();
                        store.prefs.edit().putString(key, input.getText().toString().strip()).apply();
                        refreshObservation();
                    }).show();
        });
    }
    private void choice(String title, String key, String[] labels, String[] values) {
        TextView current = Ui.text(this, title + " · " + labels[indexOf(values, store.text(key, values[0]))], 14, Ui.MUTED);
        root.addView(current);
        button("変更", () -> new AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(labels, indexOf(values, store.text(key, values[0])), (d, which) -> {
                    Ai.cancelAll();
                    store.prefs.edit().putString(key, values[which]).apply();
                    refreshObservation();
                    current.setText(title + " · " + labels[which]);
                    d.dismiss();
                }).setNegativeButton("取消", null).show());
    }
    /** Life-support level is stored as an int so LifeSupport can read it without parsing labels. */
    private void supportSettings(){
        section("生活サポートと日記",3);
        button("設定に戻る",this::settings);
        label("利用状況へのアクセスを許可すると、アプリごとの利用時間を端末内だけで集計し、夜更かしや長時間の利用に声をかけます。"
                + "アプリ名と時間は送信も長期保存もしません（日ごとの分類別の合計のみ保存）。「今日は不要」と話すとその日は控えます。");
        levelChoice();
        slider("就寝の目安（時。24 は午前0時、26 は午前2時）", "bedHour", 21, 28, 24);
        button(UsageReader.granted(this) ? "利用状況へのアクセス · 許可済み" : "利用状況へのアクセスを許可",
                () -> startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)));
        toggle("共同体験の日記を書く（記録された出来事・感想・予想のみ）", "diary");
        button("日記を読む・検索・訂正・削除", () -> diaryPage(""));

    }

    private void levelChoice() {
        String[] labels = {"オフ", "控えめ（1日3回まで・軽い提案のみ）", "標準（1日5回まで）", "しっかり（1日7回まで・少し厳しい注意あり）"};
        TextView current = Ui.text(this, "生活サポート · " + labels[Math.max(0, Math.min(3, store.number("lifeSupport", 0)))], 14, Ui.MUTED);
        root.addView(current);
        button("変更", () -> new AlertDialog.Builder(this).setTitle("生活サポート")
                .setSingleChoiceItems(labels, Math.max(0, Math.min(3, store.number("lifeSupport", 0))), (d, which) -> {
                    store.prefs.edit().putInt("lifeSupport", which).apply();
                    current.setText("生活サポート · " + labels[which]);
                    if (which > 0 && !UsageReader.granted(this)) toast("利用状況へのアクセスを許可すると働きます");
                    d.dismiss();
                }).setNegativeButton("取消", null).show());
    }

    private static int indexOf(String[] entries, String value) {
        return Math.max(0, java.util.Arrays.asList(entries).indexOf(value));
    }
    private void slider(String title, String key, int low, int high, int fallback) {
        TextView value = Ui.text(this, title + " · " + store.number(key, fallback), 14, Ui.TEXT);
        Ui.spaced(root, value, 9);
        SeekBar bar = new SeekBar(this);
        bar.setMin(low);
        bar.setMax(high);
        bar.setProgress(store.number(key, fallback));
        bar.setContentDescription(title);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean user) {
                value.setText(title + " · " + progress);
                if (user) store.prefs.edit().putInt(key, progress).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                if ((key.equals("characterSize") || key.equals("characterOpacity")) && MuseOverlay.active != null)
                    MuseOverlay.active.refreshCharacterSize();
                else refreshObservation();
            }
        });
        root.addView(bar);
    }
    private void apiKey() {
        EditText field = Ui.input(this, "新しいキー", "");
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(this).setTitle("API キー").setView(field)
                .setPositiveButton("保存", (d, w) -> saveKey(field.getText().toString().strip()))
                .setNeutralButton("登録を消去", (d, w) -> saveKey(""))
                .setNegativeButton("取消", null).show();
    }
    private void saveKey(String key) {
        try { Keys.save(store, key); toast("API キー設定を更新しました"); }
        catch (Exception error) { toast("Android Keystore に保存できませんでした"); }
    }
    private void chooseApps() {
        var intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        ArrayList<String> pkg = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        var entries = getPackageManager().queryIntentActivities(intent, 0);
        entries.sort(new android.content.pm.ResolveInfo.DisplayNameComparator(getPackageManager()));
        for (var item : entries) {
            String name = item.activityInfo.packageName;
            if (!name.equals(getPackageName()) && !pkg.contains(name) && Rules.permittedPackage(name, name, "")) {
                pkg.add(name);
                labels.add(item.loadLabel(getPackageManager()).toString());
            }
        }
        var chosen = new java.util.LinkedHashSet<>(java.util.Arrays.asList(store.text("allow", "").split("[,\\s]+")));
        chosen.remove("");
        boolean[] selected = new boolean[pkg.size()];
        for (int i = 0; i < pkg.size(); i++) selected[i] = chosen.contains(pkg.get(i));
        new AlertDialog.Builder(this).setTitle("観察を許可するアプリ")
                .setMultiChoiceItems(labels.toArray(new String[0]), selected, (d, i, checked) -> {
                    if (checked) chosen.add(pkg.get(i)); else chosen.remove(pkg.get(i));
                }).setPositiveButton("保存", (d, w) -> {
                    store.prefs.edit().putString("allow", String.join(",", chosen)).apply();
                    refreshObservation();
                }).setNegativeButton("取消", null).show();
    }
    private void refreshObservation() { if (MuseOverlay.active != null) MuseOverlay.active.refreshSettings(); }

    private void memories() { showMemories(""); }
    private void showMemories(String query) {
        page = "memories";
        base("記憶", true);
        button("縁側に戻る", this::home);
        EditText search = Ui.input(this, "記憶を検索", query);
        root.addView(search);
        button("検索", () -> showMemories(search.getText().toString().strip()));
        button("新しい記憶を追加", this::newMemory);
        button("JSON エクスポート", () -> document(Intent.ACTION_CREATE_DOCUMENT, EXPORT));
        button("JSON インポート", () -> document(Intent.ACTION_OPEN_DOCUMENT, IMPORT));
        List<String> shared = new ArrayList<>();
        long now = System.currentTimeMillis();
        store.prefs.getAll().forEach((key, value) -> {
            if (!key.startsWith("shared:") || !(value instanceof String raw)) return;
            var visits = SharedHistory.parse(raw);
            if (visits.count() > 0) shared.add(key.substring(7) + " · " + visits.count() + "回 · 最終 "
                    + java.text.DateFormat.getDateInstance().format(new java.util.Date(visits.last())));
        });
        if (!shared.isEmpty()) {
            label("関係性記憶（アプリ別の共同時間。画面内容は含みません）\n" + String.join("\n", shared));
            button("アプリ別の共同時間を消去", () -> {
                var edit = store.prefs.edit();
                store.prefs.getAll().keySet().stream().filter(key -> key.startsWith("shared:")).forEach(edit::remove);
                edit.apply();
                memories();
            });
        }
        List<JSONObject> rows = store.rows("memory", 300);
        for (JSONObject row : rows) {
            if (!query.isBlank() && Rules.relevance(query, row.optString("body")) == 0 && !row.optString("body").contains(query)) continue;
            String modified = java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(row.optLong("updated")));
            boolean off = row.optLong("disabled") != 0;
            button((off ? "【無効】" : "") + KIND_LABELS[indexOf(KINDS, row.optString("kind"))] + " · "
                    + MemoryRank.label(row.optString("kind"), row.optString("source"), row.optInt("confidence", 100))
                    + " · " + row.optString("source") + " · 重要度 " + row.optInt("weight") + "\n" + row.optString("body")
                    + "\n" + modified, () -> editMemory(row));
        }
    }
    private void newMemory() {
        new AlertDialog.Builder(this).setTitle("記憶の分類").setItems(KIND_LABELS,
                (d, i) -> memoryDialog(null, KINDS[i])).show();
    }
    private void editMemory(JSONObject row) { memoryDialog(row, row.optString("kind")); }
    private void memoryDialog(JSONObject row, String kind) {
        EditText input = Ui.input(this, "記憶", row == null ? "" : row.optString("body"));
        input.setMaxLines(8);
        LinearLayout dialogView = Ui.column(this);
        Ui.padding(dialogView, 16, 8);
        dialogView.addView(input);
        TextView marker = Ui.text(this, "重要度 1～5", 14, Ui.MUTED);
        dialogView.addView(marker);
        SeekBar importance = new SeekBar(this);
        importance.setMin(1);
        importance.setMax(5);
        importance.setProgress(row == null ? 3 : row.optInt("weight", 3));
        dialogView.addView(importance);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(row == null ? "新しい記憶" : "記憶の編集")
                .setView(dialogView).setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    String body = input.getText().toString().strip();
                    if (body.isBlank() || body.length() > 4000) { toast("1～4000文字で入力してください"); return; }
                    try {
                        if (row == null) store.add(kind, body, "user", importance.getProgress());
                        else store.edit(row.optLong("id"), body, importance.getProgress());
                        memories();
                    } catch (android.database.sqlite.SQLiteException error) { toast("同じ記憶が存在するか保存できませんでした"); }
                });
        if (row != null) {
            dialog.setNeutralButton("削除", (d, w) -> {
                store.delete(row.optLong("id")); memories();
            });
            boolean off = row.optLong("disabled") != 0;
            var disable = new android.widget.CheckBox(this);
            disable.setText("この記憶を AI に渡さない（削除せず無効化）");
            disable.setTextColor(Ui.TEXT);
            disable.setChecked(off);
            disable.setOnCheckedChangeListener((view, value) -> store.setDisabled(row.optLong("id"), value));
            dialogView.addView(disable);
            // The switch applies immediately, so refresh the list however the dialog closes.
            dialog.setOnDismissListener(d -> { if ("memories".equals(page)) memories(); });
        }
        dialog.show();
    }
    private void document(String action, int code) {
        Intent intent = new Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json");
        if (code == EXPORT) intent.putExtra(Intent.EXTRA_TITLE, "engawa-memories.json");
        startActivityForResult(intent, code);
    }
    private String playbackApp;
    private void startPlayback(){
        if(MuseOverlay.active==null || !store.flag("observe") || ScreenAccess.active==null){
            toast("常駐・画面参照・観察を有効にしてください");return;
        }
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},71);return;
        }
        if(store.flag("yamnet")&&!SoundModel.yam(this).isFile()){toast("先に YAMNet を取得してください");return;}
        String allow=store.text("allow","");
        String[] choices=java.util.Arrays.stream(allow.split("[,\\s]+"))
                .filter(pkg->Rules.permittedPackage(pkg,allow,store.text("deny",""))).distinct().toArray(String[]::new);
        if(choices.length==0){toast("観察対象アプリを登録してください");return;}
        new AlertDialog.Builder(this).setTitle("再生音を分析するアプリ（録音保存なし）")
                .setItems(choices,(dialog,index)->{
                    playbackApp=choices[index];
                    if(store.flag("playbackWords") && !SoundModel.ready(this)){
                        toast("音声モデルを取得するか日本語認識をオフにしてください");return;
                    }
                    grantPlayback();
                }).show();
    }
    private void grantPlayback(){
                    startActivityForResult(getSystemService(android.media.projection.MediaProjectionManager.class)
                            .createScreenCaptureIntent(),72);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if(request==72){
            if(result==RESULT_OK && data!=null && playbackApp!=null)
                startForegroundService(new Intent(this,PlaybackService.class).putExtra("app",playbackApp).putExtra("grant",data));
            playbackApp=null;return;
        }
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        try {
            if (request == IMPORT_CHARACTER) {
                Uri uri = data.getData();
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                new Thread(() -> {
                    try {
                        CharacterPack.install(getApplicationContext(), uri);
                        runOnUiThread(() -> toast("素材を保存しました。常駐を再開すると反映されます"));
                    } catch (Exception error) {
                        runOnUiThread(() -> toast("素材を取り込めませんでした: " + error.getMessage()));
                    } finally {
                        getContentResolver().releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    }
                }, "character-import").start();
                return;
            }
            if (request == IMPORT_MODEL) {
                ModelManager.launch(this, ModelManager.IMPORTED, false, data.getData());
                return;
            }
            if (request == EXPORT) {
                try (var target = getContentResolver().openOutputStream(data.getData(), "wt")) {
                    target.write(store.exportMemories().getBytes(StandardCharsets.UTF_8));
                }
                toast("記憶を書き出しました");
            } else if (request == IMPORT) {
                try (var input = getContentResolver().openInputStream(data.getData())) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    for (int read; (read = input.read(buffer)) != -1;) {
                        if (bytes.size() + read > 4_000_000) throw new IllegalArgumentException();
                        bytes.write(buffer, 0, read);
                    }
                    store.importMemories(bytes.toString(StandardCharsets.UTF_8.name()));
                }
                memories();
                toast("記憶を取り込みました");
            }
        } catch (Exception error) { toast("JSON ファイルを読み書きできませんでした"); }
    }
    private void logs() {
        page = "logs";
        base("観察・操作ログ", true);
        button("設定に戻る", this::settings);
        Map<String, String> feedback = new HashMap<>();
        for (JSONObject item : store.rows("feedback", 100)) feedback.put(item.optString("source"), item.optString("body"));
        List<JSONObject> logs = store.rows("log", 100);
        if (logs.isEmpty()) label("記録はありません");
        for (JSONObject row : logs) {
            String body = row.optString("body");
            String source = body.substring(body.lastIndexOf(" / ") + 3);
            String time = java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(row.optLong("updated")));
            label(time + "\n" + body + (feedback.containsKey(source) ? "\n評価: " + feedback.get(source) : ""));
        }
    }
    private void models() {
        page = "models";
        base("内蔵 Qwen", true);
        button("設定に戻る", this::settings);
        button("会話へ", this::home);
        label("モデルの取得時だけ通信を使います。ダウンロードと確認が完了すると、端末内の CPU 推論に切り替わります。");
        modelChoice = store.text("embeddedChoice", ModelCatalog.DEFAULT);
        modelSelector = new android.widget.Spinner(this);
        var names = new ArrayList<String>();
        var ids = new ArrayList<String>();
        for (var model : ModelCatalog.MODELS) { names.add(model.label()); ids.add(model.id()); }
        if (ModelManager.weights(this, ModelManager.IMPORTED).isFile()) {
            names.add("インポート済み GGUF");
            ids.add(ModelManager.IMPORTED);
        }
        modelSelector.setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
        modelSelector.setSelection(Math.max(0, ids.indexOf(modelChoice)));
        root.addView(modelSelector);
        modelVision = new android.widget.CheckBox(this);
        modelVision.setText("画面画像も解析する（追加ダウンロード。必要なときに読み込み）");
        modelVision.setChecked(store.prefs.getBoolean("embeddedVisionChoice", true));
        modelVision.setOnCheckedChangeListener((view, value) -> {
            store.prefs.edit().putBoolean("embeddedVisionChoice", value).apply();
            updateModelUi();
        });
        root.addView(modelVision);
        modelStatus = Ui.text(this, "", 14, Ui.TEXT);
        root.addView(modelStatus);
        modelProgress = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        modelProgress.setMax(100);
        root.addView(modelProgress);
        modelDownload = Ui.button(this, "ダウンロードして使用開始", this::startModel);
        root.addView(modelDownload);
        modelSelector.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> view, android.view.View item, int position, long row) {
                modelChoice = ids.get(position);
                store.prefs.edit().putString("embeddedChoice", modelChoice).apply();
                updateModelUi();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> view) {}
        });
        LinearLayout controls = Ui.row(this);
        controls.addView(Ui.button(this, "一時停止", () -> ModelManager.pause(false)));
        controls.addView(Ui.button(this, "再開", this::startModel));
        controls.addView(Ui.button(this, "キャンセル", () -> {
            if (ModelManager.busy()) ModelManager.pause(true);
            else ModelManager.discardPartial(this, modelChoice);
        }));
        root.addView(controls);
        button("GGUF をインポート", () -> {
            if (ModelManager.busy()) { toast("モデルを準備中です"); return; }
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/octet-stream"), IMPORT_MODEL);
        });
        button("モデルをアンロード", ModelManager::unload);
        button("選択したモデルを削除", () -> {
            if (ModelManager.busy()) { toast("モデルを準備中です"); return; }
            String id = modelChoice;
            new AlertDialog.Builder(this).setTitle("選択したモデルを端末から削除しますか？")
                    .setNegativeButton("取消", null).setPositiveButton("削除", (dialog, button) -> {
                        ModelManager.delete(this, id);
                    }).show();
        });
        updateModelUi();
    }

    private void startModel() {
        try {
            ModelManager.launch(this, modelChoice, modelVision.isChecked(), null);
        } catch (IllegalStateException error) {
            toast("アプリを開いた状態でモデルの準備を開始してください");
        }
    }

    private void updateModelUi() {
        if (!"models".equals(page) || modelStatus == null || modelDownload == null) return;
        modelUi.removeCallbacks(refreshModelUi);
        boolean vision = modelVision.isChecked() && !ModelManager.IMPORTED.equals(modelChoice);
        var status = ModelManager.status();
        var engine = EmbeddedEngine.status();
        long missing = ModelManager.remaining(this, modelChoice, vision);
        var spec = ModelCatalog.find(modelChoice);
        long space = getNoBackupFilesDir().getUsableSpace();
        long total = spec == null ? ModelManager.weights(this, modelChoice).length()
                : spec.weights().size() + (vision ? spec.projection().size() : 0);
        boolean busy = ModelManager.busy();
        String label = busy || status.state().equals("エラー") || status.state().equals("メモリ不足")
                || status.state().equals("一時停止中") ? status.state()
                : missing > 0 ? "未ダウンロード" : engine.state();
        String current = store.text("mode", "mock").equals("embedded")
                ? store.text("embeddedModel", ModelCatalog.DEFAULT) : "未選択";
        modelStatus.setText(label + "\n配布容量 " + sizeText(total) + " · 残り " + sizeText(missing)
                + "\n空き " + sizeText(space) + (missing == 0 ? "" : " · 準備に必要 " + sizeText(missing + (128L << 20)))
                + "\n使用中の設定 " + current
                + (status.speed() > 0 && busy ? "\n" + sizeText(status.speed()) + "/秒" : "")
                + (status.message().isEmpty() ? "" : "\n" + status.message()));
        modelDownload.setEnabled(!busy);
        modelSelector.setEnabled(!busy);
        modelVision.setEnabled(!busy && !ModelManager.IMPORTED.equals(modelChoice));
        modelDownload.setText(missing > 0 ? "ダウンロードして使用開始" : "このモデルを使用開始");
        modelProgress.setVisibility(busy ? View.VISIBLE : View.GONE);
        modelProgress.setIndeterminate(status.total() <= 0);
        if (status.total() > 0) modelProgress.setProgress((int) (100 * status.bytes() / status.total()));
        if (foreground) modelUi.postDelayed(refreshModelUi, 600);
    }

    private String sizeText(long bytes) {
        return android.text.format.Formatter.formatShortFileSize(this, bytes);
    }

    private void diagnostics() {
        base("デバッグ情報", true);
        button("設定に戻る", this::settings);
        Mood mood = LifeHost.mood(this);
        TextView moodValues = Ui.text(this, mood.summary(), 14, Ui.TEXT);
        root.addView(moodValues);
        try(var pack=getAssets().open("engawa/manifest-light.json")){
            button("内蔵アニメーションを試す（16種）",()->{
                String[] clips={"pet","win","surprise","sad","interesting","sleep","tea","read","rest","laugh","music","tense","lose","walk","stretch","idle_alive"};
                String[] titles={"なでる","勝利","驚き","悲しみ","興味","睡眠","お茶","読書","休憩","笑い","音楽","緊張","敗北","歩行","伸び","待機"};
                new android.app.AlertDialog.Builder(this).setItems(titles,(dialog,index)->{
                    if(MuseOverlay.active==null || !MuseOverlay.active.previewClip(clips[index]))
                        toast("内蔵 WebP で常駐を開始し、会話パネルを閉じてください");
                }).show();
            });
        }catch(java.io.IOException absent){ /* Optional private artwork. */ }
        try(var pack=getAssets().open("engawa/expansion/manifest-expansion.json")){
            button("追加の演技を試す（37種）",()->{
                String[] clips={"victory", "victory_comeback", "victory_double_jump", "laugh_shoulder", "laugh_hard", "angry", "angry_big", "frustrated", "head_shake", "sad", "cry", "moved", "emotional_silence", "startled", "scared_watch", "hide_peek", "trembling", "nervous", "curious_lean", "realization", "explain", "debate", "nod", "book_react", "book_sad", "dance", "dance_excited", "music_end", "head_bob", "walk_left", "sit_down", "stand_up", "look_around", "tea_hot", "pet_shy", "ticklish", "lifted"};
                String[] titles={"勝利", "逆転勝利", "二段ジャンプ", "肩を揺らして笑う", "大笑い", "怒る", "激怒", "悔しがる", "首を振る", "悲しみ", "泣く", "感動", "余韻", "びっくり", "怖々見守る", "隠れてのぞく", "震える", "緊張", "身を乗り出す", "ひらめき", "解説", "意見を述べる", "うなずく", "本に夢中", "切ない読書", "ダンス", "大きく踊る", "余韻に浸る", "リズムをとる", "左歩き", "座る", "立つ", "見回す", "熱いお茶", "照れる", "くすぐったい", "持ち上げられる"};
                new android.app.AlertDialog.Builder(this).setItems(titles,(dialog,index)->{
                    if(MuseOverlay.active==null || !MuseOverlay.active.previewClip("extra/"+clips[index]))
                        toast("内蔵 WebP で常駐を開始し、会話パネルを閉じてください");
                }).show();
            });
        }catch(java.io.IOException absent){ /* Optional expansion. */ }
        String[] events = {"win", "loss", "surprise", "funny", "sad", "interesting", "night", "sleep", "pet", "talk", "glance", "nod", "music", "angry","scared","moved","shy","frustrated"};
        String[] names = {"ゲーム勝利", "ゲーム敗北", "驚き", "面白い場面", "悲しい場面", "興味深い文章", "深夜", "睡眠", "なでる", "発話", "視線", "うなずき", "音楽に揺れる","怒り","恐れ","感動","照れ","悔しさ"};
        for (int i = 0; i < events.length; i++) {
            String event = events[i];
            button("テスト · " + names[i], () -> {
                if (MuseOverlay.active != null && MuseOverlay.active.moodState() == mood) {
                    MuseOverlay.active.previewExpression(event);
                } else mood.event(event);
                moodValues.setText(mood.summary() + "\n表情 " + mood.expression());
            });
        }
        if (MuseOverlay.active != null) {
            label("生活行動 " + MuseOverlay.active.lifeStatus());
            label("共同鑑賞 " + MuseOverlay.active.viewingStatus());
            label("認知 " + MuseOverlay.active.cognition.debug());
        }
        button("AI の判断トレース（観測・判定・API 回数）", this::decisionTrace);
        label(new UsageBudget(store).summary());
        label("Android API " + android.os.Build.VERSION.SDK_INT);
        label("常駐 " + (MuseOverlay.active != null ? "起動中" : "停止"));
        label("重ねて表示 " + (Settings.canDrawOverlays(this) ? "許可済み" : "未許可"));
        label("画面参照サービス " + (ScreenAccess.active != null ? "接続済み" : "未接続"));
        label("端末内音声認識 " + (SpeechRecognizer.isOnDeviceRecognitionAvailable(this) ? "利用可能" : "利用不可"));
        label("モデル設定 " + store.text("mode", "mock") + " / 完全オフライン " + (store.flag("offline") ? "有効" : "無効"));
        var memory = new android.app.ActivityManager.MemoryInfo();
        getSystemService(android.app.ActivityManager.class).getMemoryInfo(memory);
        var engine = EmbeddedEngine.status();
        label("内蔵推論 " + engine.state() + " · " + engine.detail());
        label("現在の空き RAM " + sizeText(memory.availMem) + " / " + sizeText(memory.totalMem));
        var processMemory = new android.os.Debug.MemoryInfo();
        android.os.Debug.getMemoryInfo(processMemory);
        label("Engawa の実使用 RAM（PSS） " + sizeText(processMemory.getTotalPss() * 1024L));
        label("Android 温度状態 " + getSystemService(android.os.PowerManager.class).getCurrentThermalStatus());
        Intent battery = registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery != null && battery.hasExtra(android.os.BatteryManager.EXTRA_TEMPERATURE)) {
            label("バッテリー温度 " + battery.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0 + " °C");
        }
        if (engine.contextLength() > 0) label("コンテキスト " + engine.contextLength());
        if (engine.tokensPerSec() > 0) label(String.format(java.util.Locale.ROOT, "前回の推論 %.1f トークン/秒", engine.tokensPerSec()));
    }
    /**
     * One consent dialog for the features that make shared viewing lively. Every item stays switchable
     * in the settings; nothing is sent to a cloud service unless the existing sharing switch is on.
     */
    private void enjoySetup() {
        var items = new String[]{"表現豊かな話し方（よく感想を言い、喜怒哀楽を大きく表す）",
                "作品ごとの物語記憶（人物・関係・出来事・Engawa の気持ちを端末に保存）",
                "会話パネルで話した感想も記録（会話の保存を含む）",
                "自発的な感想を音声でも話す（重要な台詞や発話中は吹き出しのみ）"};
        boolean[] chosen = {true, true, true, store.flag("speakProactive")};
        new AlertDialog.Builder(this).setTitle("一緒に楽しむ設定")
                .setMultiChoiceItems(items, chosen, (d, i, value) -> chosen[i] = value)
                .setMessage(null)
                .setPositiveButton("同意して有効化", (d, w) -> {
                    var edit = store.prefs.edit().putString("talkStyle", chosen[0] ? "lively" : "calm")
                            .putBoolean("narrativeMemory", chosen[1]).putBoolean("speakProactive", chosen[3]);
                    if (chosen[2]) edit.putBoolean("history", true).putBoolean("screenCandidates", true);
                    edit.apply();
                    refreshObservation();
                    new AlertDialog.Builder(this).setTitle("保存と送信について")
                            .setMessage("物語記憶は端末内の SQLite に保存し、画面の文字・画像・音声そのものは保存しません。AI の推測は推測として記録し、"
                                    + "設定の「物語記憶と関係性の確認・削除」でいつでも確認・削除できます。クラウドの AI を使う場合、"
                                    + "記憶の要約が送られるのは「画面・会話履歴・関連記憶のクラウド送信を許可」がオンのときだけです。\n\n"
                                    + "作品名は「鑑賞作品名・話数」に入力するか、画面に題名が出たときに会話パネルの「一緒に覚える」で選べます。\n\n"
                                    + "内蔵 Qwen は1回の判断に数十秒かかり、感想が場面より遅れることがあります。よく話す使い方には外部 localhost またはクラウドのモデルが向いています。")
                            .setPositiveButton("OK", null).show();
                    settings();
                })
                .setNegativeButton("取消", null).show();
    }

    private Diary.Book diaryBook() {
        MuseOverlay overlay = MuseOverlay.active;
        return overlay != null && overlay.diaryBook() != null ? overlay.diaryBook() : new Diary.Book(store.narrative());
    }

    /** Diary list with search; each entry can be corrected (kept over regeneration) or deleted. */
    private void diaryPage(String query) {
        page = "diary";
        base("共同体験の日記", true);
        button("思い出に戻る", this::journal);
        label("日記は記録された出来事・感想・予想・利用時間の合計だけから書きます。訂正した日記は自動で書き直しません。"
                + "作品や記憶を削除すると、その記録から書いた文も日記から消えます。");
        button("今日の日記を書く（ここまでの記録から）", () -> {
            if (CompanionData.writeToday(this) == null) toast("今日はまだ日記にできる記録がありません");
            diaryPage("");
        });
        EditText search = Ui.input(this, "日記を検索", query);
        root.addView(search);
        button("検索", () -> diaryPage(search.getText().toString().strip()));
        Diary.Book book = diaryBook();
        List<Diary.Entry> entries = query.isEmpty() ? book.days(60) : book.search(query, 30);
        if (entries.isEmpty()) label(query.isEmpty() ? "日記はまだありません" : "見つかりませんでした");
        for (Diary.Entry e : entries) {
            String tag = e.edited() ? "（訂正済み）" : "model".equals(e.by()) ? "（AI が言い回しを整えた版）" : "";
            button(e.date() + tag + "\n" + e.preview(90), () -> diaryEntry(book, e));
        }
        if (query.isEmpty() && !entries.isEmpty()) button("日記をすべて削除", () -> new AlertDialog.Builder(this).setTitle("日記をすべて削除")
                .setMessage("書いた日記をすべて削除します。物語記憶や記憶は残ります。").setNegativeButton("取消", null)
                .setPositiveButton("削除", (d, w) -> { book.clear(); diaryPage(""); }).show());
    }

    private void diaryEntry(Diary.Book book, Diary.Entry e) {
        EditText input = Ui.input(this, "日記", e.body());
        input.setMaxLines(14);
        StringBuilder sources = new StringBuilder();
        for (Diary.Item it : e.items()) sources.append("・").append(it.kind()).append(" ").append(it.ref()).append('\n');
        var view = new android.widget.LinearLayout(this);
        view.setOrientation(android.widget.LinearLayout.VERTICAL);
        view.addView(input);
        if (sources.length() > 0) view.addView(Ui.text(this, "元の記録\n" + sources, 12, Ui.MUTED));
        new AlertDialog.Builder(this).setTitle(e.date()).setView(view).setNegativeButton("閉じる", null)
                .setPositiveButton("訂正を保存", (d, w) -> {
                    if (!book.edit(e.date(), input.getText().toString())) toast("1～4000文字で入力してください");
                    diaryPage("");
                })
                .setNeutralButton("この日を削除", (d, w) -> { book.delete(e.date()); diaryPage(""); }).show();
    }

    private NarrativeMemory narrativeMemory() {
        MuseOverlay overlay = MuseOverlay.active;
        if (overlay != null && overlay.narrative() != null) return overlay.narrative();
        return new NarrativeMemory(store.narrative());
    }

    /** Works, their characters and facts with status, and the relationship guesses; all deletable. */
    private void narrativeWorks() {
        page = "narrative";
        base("物語記憶", true);
        button("設定に戻る", this::settings);
        label("作品名は「鑑賞作品名・話数」で指定したものです。推測は推測として表示し、AI には推測として渡します。生の映像・音声・画面文字は保存しません。");
        NarrativeMemory memory = narrativeMemory();
        long now = System.currentTimeMillis();
        String relation = memory.bond().describe(now);
        if (!relation.isEmpty()) label("関係性（利用者の発言からの推測）\n" + relation);
        button("関係性の推測をすべて消去", () -> new AlertDialog.Builder(this).setTitle("関係性の推測を消去")
                .setMessage("好みの推測と繰り返し話した話題を消去します。作品の記録は残ります。").setNegativeButton("取消", null)
                .setPositiveButton("消去", (d, w) -> { memory.bond().clear(); memory.save(); narrativeWorks(); }).show());
        if (memory.works().isEmpty()) label("記録された作品はありません");
        for (StoryGraph g : new ArrayList<>(memory.works())) {
            Bond.Experience x = memory.bond().experience(g.key);
            button(g.title + "\n最も先の位置 " + StoryGraph.describe(Math.max(0, g.frontier())) + " / 見た話 " + g.watchedEpisodes()
                    + (x == null ? "" : " / 一緒に " + x.sessions + "回") + "\n人物 " + g.entities().size() + " / 事実 " + g.facts().size()
                    + " / 出来事 " + g.events().size(), () -> narrativeWork(memory, g));
        }
    }

    private void predictions(NarrativeMemory memory,StoryGraph g){
        base(g.title+" の予想",true);
        button("作品に戻る",()->narrativeWork(memory,g));
        var entries=CompanionData.predictions(this,g.title,400);
        if(entries.isEmpty())label("この作品の予想はまだありません。");
        var ids=new java.util.HashSet<Long>();
        for(var p:entries)ids.add(p.id());
        for(var p:entries){
            if(ids.contains(p.revisedBy()))continue;
            button(p.statusLabel()+"　"+p.expect(),()->{
                base("予想の経緯",true);
                button("一覧に戻る",()->predictions(memory,g));
                for(var step:CompanionData.predictionHistory(this,p.id())){
                    heading(step.statusLabel()+"　"+step.position());
                    label(android.text.format.DateFormat.format("yyyy/M/d HH:mm",step.made())+"　確信度 "+step.confidence()+"%");
                    label(step.expect());
                    if(!step.basis().isBlank())label("根拠　"+step.basis());
                    if(!step.evidence().isBlank())label("照合　"+step.evidence());
                    if(step.settled()>0)label("判定日時　"+android.text.format.DateFormat.format("yyyy/M/d HH:mm",step.settled()));
                }
            });
        }
    }

    private void narrativeWork(NarrativeMemory memory, StoryGraph g) {
        base(g.title, true);
        button("物語記憶に戻る", this::narrativeWorks);
        button("この作品の記憶を削除（派生記録と共同体験の記憶も削除）", () -> new AlertDialog.Builder(this).setTitle("作品の記憶を削除")
                .setMessage("人物・関係・出来事・印象・感想、この作品から得た好みの推測、作品名の付いた共同体験の記憶を削除します。")
                .setNegativeButton("取消", null).setPositiveButton("削除", (d, w) -> {
                    memory.deleteWork(g.key);
                    int removed = store.deleteWorkEntries(g.title, g.key).size();
                    if (MuseOverlay.active != null) MuseOverlay.active.refreshSettings();
                    toast("削除しました（共同体験の記憶 " + removed + " 件を含む）");
                    narrativeWorks();
                }).show());
        button("予想・答え合わせ",()->predictions(memory,g));
        heading("人物と Engawa の印象");
        for (StoryGraph.Entity e : g.entities()) {
            if (e.disabled) continue;
            String im = g.hasImpression(e.id) ? " / 印象 " + NarrativeMemory.impression(g.impression(e.id)) + "（原因 " + g.impression(e.id).causes.size() + " 件）" : "";
            label(e.label() + (e.provisional ? "（未特定の人物・他と同一視しない）" : "") + (e.aliases.isEmpty() ? "" : " 別名 " + e.aliases) + im);
        }
        heading("事実（状態・確信度・物語上の有効期間）");
        for (StoryGraph.Fact f : g.facts()) {
            if (f.retracted) { label("取り消し済み: " + g.render(f)); continue; }
            String line = (f.disabled ? "【使わない】" : "") + g.render(f);
            button(line, () -> new AlertDialog.Builder(this).setTitle("事実の扱い").setMessage(line)
                    .setPositiveButton("確認済みにする", (d, w) -> { g.confirm(f.id); memory.saveWork(g); narrativeWork(memory, g); })
                    .setNeutralButton(f.disabled ? "再び使う" : "AI に渡さない", (d, w) -> { g.disableFact(f.id, !f.disabled); memory.saveWork(g); narrativeWork(memory, g); })
                    .setNegativeButton("閉じる", null).show());
        }
        heading("未解決の疑問・伏線の可能性");
        for (StoryGraph.Event q : g.open(Long.MAX_VALUE)) label(StoryGraph.describe(q.pos) + " " + q.text);
        heading("感想（利用者と Engawa を区別）");
        for (StoryGraph.Event e : g.events()) if ("opinion".equals(e.kind))
            button(("user".equals(e.holder) ? "あなた: " : "Engawa: ") + e.text + "\n" + StoryGraph.describe(e.pos), () -> {
                memory.forgetEvent(g.key, e.id); new Diary.Book(store.narrative()).forgetEvent(g.key, e.text); narrativeWork(memory, g);
            });
        heading("話ごとの要約（元の出来事の件数）");
        for (StoryGraph.Digest d : g.digests()) if (d.level == 2) label("第" + StoryGraph.episode(d.from) + "話（" + d.sources.size() + " 件）: " + d.text);
        for (StoryGraph.Event e : g.events()) if ("gap".equals(e.kind)) label("未観測: " + e.text);
    }

    /** Inputs, scores, rules and results of recent observation decisions. No screen text or keys. */
    private void decisionTrace() {
        page = "trace";
        base("AI の判断トレース", true);
        button("デバッグ情報に戻る", this::diagnostics);
        button("更新", this::decisionTrace);
        MuseOverlay overlay = MuseOverlay.active;
        if (overlay == null) { label("常駐が停止しています。常駐を開始すると記録されます（記録はメモリ上のみ）。"); return; }
        TextView now = Ui.text(this, overlay.debugReport(), 13, Ui.TEXT);
        now.setTextIsSelectable(true);
        root.addView(now);
        heading("最近の判断");
        var entries = overlay.recentDecisions(40);
        if (entries.isEmpty()) label("まだ判断はありません");
        for (var entry : entries) {
            TextView line = Ui.text(this, DecisionTrace.render(entry), 13, Ui.MUTED);
            line.setTextIsSelectable(true);
            Ui.spaced(root, line, 10);
        }
    }
    private void confirmDelete() {
        new AlertDialog.Builder(this).setTitle("アプリ内データを削除")
                .setMessage("会話、記憶、ログ、API キー、設定、インポートしたキャラクター素材を削除します。書き出した JSON や取り込み元の ZIP は保存先に残ります。")
                .setNegativeButton("取消", null).setPositiveButton("削除", (d, w) -> {
                    stopAll();
                    try { Keys.clear(); CharacterPack.clear(this); store.clearAll(); LifeHost.reset(); home(); }
                    catch (Exception error) { toast("データの削除に失敗しました"); }
                }).show();
    }
    private void tools() {
        page = "tools";
        base("スマートフォン操作", true);
        button("縁側に戻る", this::home);
        label("操作の内容を確認してから実行します。例「音量を少し下げて」。");
        EditText input = Ui.input(this, "具体的な操作を入力", "");
        root.addView(input);
        button("操作案を作成", () -> {
            if (!store.flag("tools")) { toast("設定で操作代行を許可してください"); return; }
            String command = input.getText().toString().strip();
            if (command.isBlank() || command.length() > 1000) { toast("操作は1～1000文字で入力してください"); return; }
            cancelPlan();
            String apps = installedApps();
            planner = Ai.run(store, new Ai.Request("tools", command, "", apps, ""), ignored -> {}, raw -> {
                if (!foreground || !page.equals("tools")) return;
                try { confirmTools(Rules.checkedTools(raw)); }
                catch (Exception error) { toast("対応できる明確な操作がありません"); }
            }, this::toast);
        });
        button("操作を中断", () -> {
            cancelPlan();
            PhoneTools.stop();
            if (MuseOverlay.active != null) MuseOverlay.active.operationState(false);
            toast("操作を中断しました");
        });
    }
    private String installedApps() {
        // Local planner can use this list. Cloud planner only receives it when sharing is enabled.
        var launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        StringBuilder result = new StringBuilder();
        for (var app : getPackageManager().queryIntentActivities(launcher, 0)) {
            if (result.length() > 3000) break;
            result.append(app.loadLabel(getPackageManager())).append(": ").append(app.activityInfo.packageName).append('\n');
        }
        return result.toString();
    }
    private void confirmTools(JSONArray steps) {
        StringBuilder summary = new StringBuilder();
        for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.optJSONObject(i);
            summary.append(i + 1).append(". ").append(step.optString("tool")).append("  ")
                    .append(step.optString("arg")).append('\n');
        }
        planDialog = new AlertDialog.Builder(this).setTitle("操作内容を確認")
                .setMessage(summary + "\n表示した操作のみ実行します。")
                .setNegativeButton("取消", null).setPositiveButton("実行", (d, w) -> {
                    if (!foreground || !store.flag("tools")) return;
                    if (steps.length() > 1 && MuseOverlay.active == null) {
                        toast("複数操作には、中断ボタンを使えるよう先に常駐を開始してください。");
                        return;
                    }
                    PhoneTools.execute(this, steps, value -> {
                        if (MuseOverlay.active != null) MuseOverlay.active.operationState(false);
                        toast(value);
                    });
                }).show();
    }
    private void cancelPlan() {
        if (planner != null) planner.cancel();
        planner = null;
        if (planDialog != null) planDialog.dismiss();
        planDialog = null;
    }
    private void stopAll() {
        cancelPlan();
        if (recognizer != null) recognizer.cancel();
        PhoneTools.stop();
        Ai.cancelAll();
        store.prefs.edit().putBoolean("observe", false).apply();
        stopService(new Intent(this, MuseOverlay.class));
        voice.stop();
        toast("常駐・観察・操作を停止しました");
    }
    private void startSpeech() {
        if(MuseOverlay.active!=null)MuseOverlay.active.userSpeaking();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC);
            return;
        }
        boolean onDevice = SpeechRecognizer.isOnDeviceRecognitionAvailable(this);
        if (!onDevice && store.localAudioOnly()) { toast("端末内の音声認識を利用できません"); return; }
        if (!onDevice && !store.flag("speechCloud")) {
            new AlertDialog.Builder(this).setTitle("音声入力")
                    .setMessage("端末内の認識が利用できません。Android の音声サービスが音声を外部に送る場合があります。")
                    .setNegativeButton("取消", null).setPositiveButton("許可して開始", (d, w) -> {
                        store.prefs.edit().putBoolean("speechCloud", true).apply();
                        startSpeech();
                    }).show();
            return;
        }
        if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("端末に音声入力サービスがありません"); return;
        }
        if (recognizer != null) recognizer.destroy();
        recognizer = onDevice ? SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
                : SpeechRecognizer.createSpeechRecognizer(this);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle values) { toast("話してください"); }
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float value) {}
            @Override public void onBufferReceived(byte[] data) {}
            @Override public void onEndOfSpeech() {}
            @Override public void onError(int error) { toast("音声を認識できませんでした (" + error + ")"); }
            @Override public void onPartialResults(Bundle result) {}
            @Override public void onEvent(int type, Bundle data) {}
            @Override public void onResults(Bundle values) {
                var matches = values.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (matches == null || matches.isEmpty()) return;
                if (overlayVoice && MuseOverlay.active != null) {
                    startService(new Intent(MainActivity.this, MuseOverlay.class).putExtra("voiceText", matches.get(0)));
                    finish();
                } else if (chat != null) chat.setInput(matches.get(0));
            }
        });
        recognizer.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ja-JP").putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, onDevice));
    }
    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        super.onRequestPermissionsResult(request, names, results);
        if(request==71 && results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED) startPlayback();
        if (request == MIC && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startSpeech();
    }
    private void button(String title, Runnable action) { root.addView(Ui.button(this, title, action)); }
    private void heading(String value) { Ui.spaced(root, Ui.title(this, value, 19), 20); }
    private void label(String value) {
        TextView view = Ui.text(this, value, 14, Ui.MUTED);
        Ui.padding(view, 0, 6);
        root.addView(view);
    }
    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }
}
