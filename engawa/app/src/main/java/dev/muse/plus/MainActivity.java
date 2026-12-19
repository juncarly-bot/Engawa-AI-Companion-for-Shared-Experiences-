package dev.muse.plus;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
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
import org.json.JSONObject;
import dev.engawa.policy.SpontaneousSpeechGate;

public final class MainActivity extends Activity {
    private static final int EXPORT = 41, IMPORT = 42, MIC = 43, NOTIFY = 44, IMPORT_CHARACTER = 46;
    private static final String[] KINDS = {"long", "study", "episode", "project", "open", "summary"};
    private static final String[] KIND_LABELS = {"好み・目標", "学習", "エピソード", "プロジェクト", "未完了の話題", "要約"};

    private Store store;
    private LinearLayout root;
    private ChatPanel chat;
    private Voice voice;
    private SpeechRecognizer recognizer;
    private boolean overlayVoice;
    private boolean foreground;
    private String page = "";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private java.time.YearMonth usageMonth;
    private Veranda veranda;
    private WebpMascot profileArt;

    private DiaryPort diary = new DiaryPort() {
        public List<Day> days(int limit) {
            var result = new ArrayList<Day>();
            for (var d : CompanionData.diaryDays(MainActivity.this, limit)) {
                result.add(new Day(d.date(), d.body(), d.edited() ? "訂正済み" : d.writtenBy()));
            }
            return result;
        }
        public boolean edit(String date, String body) { return CompanionData.editDiary(MainActivity.this, date, body); }
        public void delete(String date) { CompanionData.deleteDiary(MainActivity.this, date); }
    };

    void diarySource(DiaryPort source) { diary = source; }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        store = Store.get(this);
        SettingsMigration.migrate(store.prefs);
        // Phase 10: start the shared memory store early (legacy archive + episodic DB migration run on its worker).
        CompanionMemory.get(this);
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, () -> {
            if (veranda != null && veranda.back()) return;
            if ("home".equals(page)) moveTaskToBack(true); else home();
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
        String action = intent == null ? null : intent.getAction();
        if ("settings".equals(action)) settings();
        // Notifications of pre-0.6 model downloads may still open this action.
        else if ("models".equals(action)) settings();
        else if ("voice".equals(action) && MuseOverlay.consumeVoiceRequest(intent.getStringExtra("museVoiceRequest"))) {
            home();
            overlayVoice = true;
            startSpeech();
        } else home();
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        if(starting) ui.postDelayed(this::advanceStart, 400);
        if(awaitingOverlay)ui.post(this::readyWhenBound);
        if (veranda != null) veranda.running(true);
        offerRetiredModelCleanup();
    }

    @Override protected void onPause() {
        foreground = false;
        if (veranda != null) veranda.running(false);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (chat != null) chat.stop();
        stopVoiceInput();
        if (recognizer != null) recognizer.destroy();
        voice.close();
        super.onDestroy();
    }

    private void stopVoiceInput() {
        ui.removeCallbacks(micHold);
        MicInput.stop();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            VerandaScene.trimCache();
            if (MuseOverlay.active == null) WebpMascot.trimCache();
        }
    }

    /** Clean warm parchment page shell for sub-screens and non-veranda tabs. */
    private void base(String title, boolean scroll) {
        if (veranda != null) veranda.running(false);
        veranda = null;
        profileArt = null;
        if (chat != null) chat.stop();
        chat = null;

        LinearLayout outer = Ui.column(this);
        outer.setBackgroundColor(Ui.BG);
        getWindow().getDecorView().setBackgroundColor(Ui.BG);

        if (scroll) {
            ScrollView scroller = new ScrollView(this);
            scroller.setClipToPadding(false);
            root = Ui.column(this);
            Ui.padding(root, 18, 12);
            scroller.addView(root, new ScrollView.LayoutParams(-1, -2));
            outer.addView(scroller, new LinearLayout.LayoutParams(-1, 0, 1));
            outer.setOnApplyWindowInsetsListener((view, insets) -> {
                var bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
            setContentView(outer);
        } else {
            root = outer;
            Ui.padding(root, 18, 12);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                var bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                int x = Ui.dp(this, 18);
                view.setPadding(x + bars.left, Ui.dp(this, 12) + bars.top, x + bars.right, Ui.dp(this, 12) + bars.bottom);
                return insets;
            });
            setContentView(root);
        }

        TextView heading = Ui.title(this, title, 24);
        Ui.padding(heading, 2, 6);
        root.addView(heading);
    }

    static final int TAB_HOME = 0, TAB_MEMORIES = 1, TAB_PROFILE = 2, TAB_API = 3, TAB_SETTINGS = 4;

    /** Frosted warm ivory 5-tab bar with crisp vector icons and soft sakura active pill. */
    private LinearLayout tabs(int index) {
        LinearLayout wrapper = Ui.column(this);
        wrapper.setBackgroundColor(Ui.TAB_BAR);
        View topBorder = new View(this);
        topBorder.setBackgroundColor(Ui.BORDER);
        wrapper.addView(topBorder, new LinearLayout.LayoutParams(-1, Math.max(1, Ui.dp(this, 1))));

        LinearLayout bar = Ui.row(this);
        Ui.padding(bar, 8, 6);
        String[] names = {"縁側", "思い出", "人物", "API", "設定"};
        int[] icons = {
                R.drawable.ic_tab_veranda,
                R.drawable.ic_tab_memories,
                R.drawable.ic_tab_profile,
                R.drawable.ic_tab_api,
                R.drawable.ic_tab_settings
        };
        Runnable[] actions = {this::home, this::journal, this::profile, this::apiUsage, this::settings};
        for (int i = 0; i < names.length; i++) {
            boolean active = i == index;
            Button b = Ui.button(this, names[i], actions[i]);
            b.setTextSize(12);
            b.setAllCaps(false);
            b.setSingleLine(true);
            b.setTypeface(Typeface.DEFAULT, active ? Typeface.BOLD : Typeface.NORMAL);
            b.setSelected(active);
            b.setGravity(Gravity.CENTER);
            b.setBackground(active ? Ui.background(this, Ui.ACCENT_SOFT, 20) : null);
            b.setTextColor(active ? Ui.ACCENT : Ui.MUTED);
            Drawable icon = getDrawable(icons[i]);
            if (icon != null) {
                icon = icon.mutate();
                icon.setTint(active ? Ui.ACCENT : Ui.MUTED);
                int s = Ui.dp(this, 20);
                icon.setBounds(0, 0, s, s);
                b.setCompoundDrawables(null, icon, null, null);
                b.setCompoundDrawablePadding(Ui.dp(this, 2));
            }
            Ui.padding(b, 4, 6);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 56), 1);
            lp.setMargins(Ui.dp(this, 3), 0, Ui.dp(this, 3), 0);
            bar.addView(b, lp);
        }
        wrapper.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        return wrapper;
    }

    private void section(String title, int index) {
        base(title, true);
        page = "section";
        LinearLayout outer = (LinearLayout) root.getParent().getParent();
        outer.addView(tabs(index), new LinearLayout.LayoutParams(-1, -2));
    }

    private boolean starting;
    private int waiting;
    private boolean awaitingOverlay;
    private int bindingRetries;
    String setupHint(){
        if(!store.flag("observe"))return "画面の観察はオフです";
        if(ScreenAccess.active==null)return "ユーザー補助で Engawa をオンにしてください";
        if(!store.flag("ordinaryApps") && store.text("allow","").isBlank())return "対象を広げるには設定で再同意してください";
        String mode=store.text("mode", Ai.DEFAULT_MODE);
        if("mock".equals(mode))return "お試し中 · 実際の感想にはAIを選んでください";
        if(Ai.DEVICE.equals(mode))return "端末内のみ · 表情と生活で一緒に過ごします";
        if("cloud".equals(mode)){
            if(store.flag("offline"))return "オフライン中 · 表情と生活で一緒に過ごします";
            if(!store.flag("shareContext"))return "画面の感想にはクラウドへの送信許可が必要です";
            if(store.text("encryptedKey","").isBlank() || !store.text("keyEndpoint","").equals(Keys.endpointBinding(store)))
                return "この接続先のAPIキーを登録してください";
        }
        return "";
    }
    private void readyWhenBound(){
        if(!awaitingOverlay || !foreground)return;
        if(MuseOverlay.active==null || ScreenAccess.active==null && store.flag("observe")){
            if(++bindingRetries<15){ui.postDelayed(this::readyWhenBound,200);return;}
        }
        awaitingOverlay=false;
        if(MuseOverlay.active==null){toast("常駐できません。重ねて表示する権限を確認してください");return;}
        if(veranda!=null)veranda.refreshControls(); else if("settings".equals(page))settings();
        String hint=setupHint();
        toast(hint.isEmpty()?"一緒に見るアプリを開いてください":hint+"（設定）");
        if(store.flag("observe") && ScreenAccess.active!=null && store.flag("audioContext"))startPlayback();
    }
    /** First-run setup: one clear choice between demo, on-device (default) and DeepSeek-connected modes. */
    private static final class OnboardingSetup {
        final ScrollView dialogView;
        final android.widget.RadioGroup modeGroup;
        final android.widget.CheckBox[] checks = new android.widget.CheckBox[3];
        final String[] modeVals = {"mock", Ai.DEVICE, "cloud"};
        OnboardingSetup(android.content.Context context, boolean[] choices) {
            LinearLayout box = Ui.column(context);
            Ui.padding(box, 20, 8);
            box.addView(Ui.text(context, "過ごし方（あとで設定から変更できます）", 13, Ui.MUTED));
            modeGroup = new android.widget.RadioGroup(context);
            modeGroup.setOrientation(LinearLayout.VERTICAL);
            String[] labels = {"デモ（お試し）", "端末内（おすすめ）", "DeepSeek接続"};
            String[] help = {"固定文のデモ応答。実際の会話の品質は評価できません。",
                    "AI会話なし。表情・生活・記憶は端末内で豊かに動きます。",
                    "クラウドAIと会話します。APIキーと送信の許可が必要です。"};
            String current = Store.get(context).text("mode", Ai.DEFAULT_MODE);
            int checked = "mock".equals(current) ? 0 : ("cloud".equals(current) || "local".equals(current) || "auto".equals(current)) ? 2 : 1;
            for (int i = 0; i < labels.length; i++) {
                android.widget.RadioButton radio = new android.widget.RadioButton(context);
                radio.setId(100 + i);
                radio.setText(labels[i] + "\n" + help[i]);
                radio.setTextSize(13);
                modeGroup.addView(radio);
                if (i == checked) modeGroup.check(100 + i);
            }
            box.addView(modeGroup);
            box.addView(Ui.text(context, "デモ=固定文 / 端末内=AI会話なし・非言語反応と記憶は動作 / DeepSeek接続=クラウド会話", 12, Ui.MUTED));
            box.addView(Ui.text(context, "許可すること", 13, Ui.MUTED));
            String[] consent = {"画面を読み、感想を吹き出しで表示",
                    "前面の再生音を分析（常時のマイク入力なし・音声ボタン押下時のみOS音声入力）",
                    "会話で頼んだ操作を許可"};
            for (int i = 0; i < consent.length; i++) {
                android.widget.CheckBox check = new android.widget.CheckBox(context);
                check.setText(consent[i]);
                check.setTextSize(13);
                check.setChecked(choices[i]);
                checks[i] = check;
                box.addView(check);
            }
            dialogView = new ScrollView(context);
            dialogView.addView(box);
        }
        String mode() {
            int id = modeGroup.getCheckedRadioButtonId();
            if (id != android.view.View.NO_ID) {
                android.view.View checked = modeGroup.findViewById(id);
                for (int i = 0; i < modeGroup.getChildCount() && i < modeVals.length; i++)
                    if (modeGroup.getChildAt(i) == checked) return modeVals[i];
            }
            return modeVals[1];
        }
    }

    private OnboardingSetup onboardingSetup(boolean[] choices) {
        return new OnboardingSetup(this, choices);
    }

    private void startOverlay() {
        if (starting || awaitingOverlay) return;
        if (!store.flag("joinedV1")) {
            boolean[] choices = {store.prefs.getBoolean("observe", true),
                    store.prefs.getBoolean("audioContext", true), store.prefs.getBoolean("tools", true)};
            boolean legacy=store.prefs.contains("allow") || store.prefs.contains("ordinaryApps");
            var setup = onboardingSetup(choices);
            new AlertDialog.Builder(this).setTitle(legacy?"以前の対象範囲で一緒に過ごす":"一緒に過ごす · 機密・除外アプリを除く")
                    .setView(setup.dialogView)
                    .setPositiveButton("同意して開始", (d,w)->{
                        String mode = setup.mode();
                        var edit=store.prefs.edit().putBoolean("joinedV1",true)
                            .putBoolean("observe",setup.checks[0].isChecked())
                            .putBoolean("audioContext",setup.checks[0].isChecked() && setup.checks[1].isChecked())
                            .putBoolean("tools",setup.checks[2].isChecked())
                            .putString("mode",mode)
                            .putBoolean("ordinaryApps",store.prefs.getBoolean("ordinaryApps",!legacy));
                        if("cloud".equals(mode) && store.text("provider","").isBlank())edit.putString("provider","deepseek");
                        boolean screen=setup.checks[0].isChecked();
                        for(String key:new String[]{"sampleViewing","observeVision","yamnet","playbackWords"})
                            if(!store.prefs.contains(key))edit.putBoolean(key,key.equals("observeVision")
                                    ? screen && !store.flag("cloudVision") : true);
                        edit.apply();
                        startOverlay();
                    }).setNegativeButton("やめる",null).show();
            return;
        }
        starting=true;
        advanceStart();
    }

    private void advanceStart() {
        if(!foreground || !starting)return;
        if(!Settings.canDrawOverlays(this)){
            if(waiting==1){starting=false;waiting=0;toast("他のアプリの上に表示を許可してください");return;}
            waiting=1;
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName())));
            return;
        }
        if((store.flag("observe") || store.flag("tools")) && ScreenAccess.active==null && waiting!=2){
            waiting=2;
            toast("ユーザー補助で Engawa をオンにして戻ってください");
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        starting=false;
        waiting=0;
        startForegroundService(new Intent(this,MuseOverlay.class));
        bindingRetries=0;
        awaitingOverlay=true;
        ui.post(this::readyWhenBound);
    }
    // ==================== TAB 1: 縁側 (VERANDA) ====================

    void home() {
        page = "home";
        if (veranda != null) veranda.running(false);
        if (chat != null) chat.stop();
        profileArt = null;

        LinearLayout controls = Ui.column(this);
        controls.setGravity(Gravity.CENTER_HORIZONTAL);
        boolean active = MuseOverlay.active != null;
        Button together = Ui.pillButton(this,
                active ? "常駐を停止" : "一緒に過ごす",
                active ? Ui.DANGER_SOFT : 0xF2FFFDF9,
                active ? Ui.DANGER : Ui.WOOD,
                active ? 0xFFE6B5BF : Ui.BORDER,
                () -> {
                    if (MuseOverlay.active != null) stopAll(); else startOverlay();
                    if (veranda != null) veranda.refreshControls();
                });
        together.setElevation(Ui.dp(this, 4));
        together.setTextSize(15);
        Ui.padding(together, 28, 10);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, Ui.dp(this, 48));
        params.bottomMargin = Ui.dp(this, 10);
        controls.addView(together, params);
        TextView guide=Ui.chip(this,"",0xF2FFFDF9,Ui.WOOD);
        guide.setOnClickListener(v->settings());
        guide.setVisibility(View.GONE);
        controls.addView(guide);
        controls.addView(tabs(TAB_HOME), new LinearLayout.LayoutParams(-1, -2));

        chat = new ChatPanel(this, voice, () -> { overlayVoice = false; startSpeech(); });
        LifeHost.life(this).profile(CharacterProfile.configured(store));
        veranda = new Veranda(this, chat, controls);
        setContentView(veranda);
        veranda.running(foreground);
    }

    Veranda currentVeranda() { return veranda; }

    // ==================== TAB 2: 思い出 (MEMORIES) ====================

    void journal() {
        section("思い出", TAB_MEMORIES);

        // 1. Stationery Diary Card (今日の日記・最近の日記)
        LinearLayout diaryCard = Ui.stationeryCard(this);
        var days = diary.days(3);
        LinearLayout diaryHeader = Ui.row(this);
        diaryHeader.setGravity(Gravity.CENTER_VERTICAL);
        diaryHeader.addView(Ui.title(this, "今日の日記", 17), new LinearLayout.LayoutParams(0, -2, 1));
        if (!days.isEmpty()) {
            diaryHeader.addView(Ui.chip(this, days.get(0).date(), Ui.ACCENT_SOFT, Ui.ACCENT));
        }
        diaryCard.addView(diaryHeader);

        if (days.isEmpty()) {
            TextView empty = Ui.text(this, "一緒に過ごした出来事や作品の感想が、ここに日記として綴られます。", 14, Ui.MUTED);
            Ui.spaced(diaryCard, empty, 10);
        } else {
            for (int i = 0; i < days.size(); i++) {
                var d = days.get(i);
                if (i > 0) {
                    diaryCard.addView(Ui.divider(this));
                    TextView dateRow = Ui.text(this, d.date() + ("訂正済み".equals(d.by()) ? " · 訂正済み" : ""), 12, Ui.MUTED);
                    diaryCard.addView(dateRow);
                }
                TextView body = Ui.text(this, d.body(), 14, Ui.TEXT);
                body.setOnClickListener(v -> openDiaryEditDialog(d));
                Ui.spaced(diaryCard, body, i == 0 ? 10 : 4);
            }
        }
        LinearLayout diaryActions = Ui.row(this);
        Button writeBtn = Ui.pillButton(this, "日記を書く・検索する", Ui.ACCENT_SOFT, Ui.ACCENT, 0, () -> diaryPage(""));
        writeBtn.setTextSize(13);
        diaryActions.addView(writeBtn, new LinearLayout.LayoutParams(-2, Ui.dp(this, 42)));
        Ui.spaced(diaryCard, diaryActions, 12);
        Ui.spaced(root, diaryCard, 10);

        // 2. Works & Co-Viewing Memories Card (作品ごとの思い出)
        LinearLayout worksCard = Ui.card(this);
        worksCard.addView(Ui.title(this, "作品ごとの思い出", 17));
        NarrativeMemory memory = narrativeMemory();
        var works = new ArrayList<>(memory.works());
        if (works.isEmpty()) {
            Ui.spaced(worksCard, Ui.text(this, "一緒に観た動画や本・ゲームの感想や予想が、作品ごとにまとまります。", 13, Ui.MUTED), 6);
        } else {
            int show = Math.min(3, works.size());
            for (int i = 0; i < show; i++) {
                StoryGraph g = works.get(i);
                Bond.Experience x = memory.bond().experience(g.key);
                String meta = StoryGraph.describe(Math.max(0, g.frontier()))
                        + (x == null ? "" : " · 一緒に " + x.sessions + "回");
                Button row = Ui.subtleRowButton(this, g.title + "\n" + meta, () -> narrativeWork(memory, g));
                Ui.spaced(worksCard, row, 8);
            }
        }
        Ui.spaced(worksCard, Ui.pillButton(this, "作品ごとの記憶・感想", Ui.LAVENDER_SOFT, Ui.LAVENDER_TEXT, 0, this::narrativeWorks), 10);
        Ui.spaced(root, worksCard, 14);

        // 3. Today's Gentle Rhythm Card (今日の様子 — supportive, NOT a heavy dashboard)
        var today = CompanionData.day(this, null);
        LinearLayout rhythmCard = Ui.card(this);
        rhythmCard.addView(Ui.title(this, "今日の様子", 17));
        LinearLayout chipFlow = Ui.row(this);
        boolean hasChips = false;
        int chipIdx = 0;
        int[] fills = {Ui.SAGE_SOFT, Ui.ACCENT_SOFT, Ui.LAVENDER_SOFT, Ui.WOOD_SOFT};
        int[] inks = {Ui.SAGE_TEXT, Ui.ACCENT, Ui.LAVENDER_TEXT, Ui.WOOD};
        for (var entry : today.minutes().entrySet()) {
            if (entry.getValue() <= 0 || chipIdx >= 3) continue;
            TextView c = Ui.chip(this, entry.getKey() + " " + entry.getValue() + "分", fills[chipIdx % 4], inks[chipIdx % 4]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = Ui.dp(this, 6);
            chipFlow.addView(c, lp);
            hasChips = true;
            chipIdx++;
        }
        if (hasChips) {
            Ui.spaced(rhythmCard, chipFlow, 8);
        } else {
            Ui.spaced(rhythmCard, Ui.text(this, "今日はまだ記録がありません", 13, Ui.MUTED), 6);
        }
        var extra = new java.util.StringJoiner(" · ");
        if (today.won() + today.lost() > 0) extra.add(today.won() + "勝 " + today.lost() + "敗");
        if (today.goalMinutes() > 0) extra.add("目標 " + today.goalMinutes() + "分" + (today.goalReached() ? " 達成" : ""));
        if (today.level() > 0) extra.add(today.snoozed() ? "今日は声かけをお休み中" : "声かけ " + today.nudges() + "回");
        if (extra.length() > 0) Ui.spaced(rhythmCard, Ui.text(this, extra.toString(), 13, Ui.MUTED), 6);
        if (today.level() > 0 && !today.snoozed()) {
            Ui.spaced(rhythmCard, Ui.pillButton(this, "今日は声かけ不要", Ui.SURFACE_TINT, Ui.WOOD, Ui.BORDER, () -> {
                CompanionData.snoozeToday(this);
                journal();
            }), 8);
        }
        Ui.spaced(root, rhythmCard, 14);

        // 4. Recent Shared Moments (最近の共同体験)
        LinearLayout episodesCard = Ui.card(this);
        episodesCard.addView(Ui.title(this, "最近の共同体験", 17));
        var entries = store.rows("episode", 12);
        if (entries.isEmpty()) {
            Ui.spaced(episodesCard, Ui.text(this, "保存した共同体験がここに並びます。", 13, Ui.MUTED), 6);
        } else {
            for (var entry : entries) {
                String dateStr = android.text.format.DateFormat.format("yyyy年M月d日", entry.optLong("updated")).toString();
                String body = entry.optString("body");
                String preview = body.length() > 90 ? body.substring(0, 90) + "…" : body;
                Ui.spaced(episodesCard, Ui.subtleRowButton(this, dateStr + "\n" + preview, () -> editMemory(entry)), 8);
            }
        }
        LinearLayout footerBtns = Ui.row(this);
        Button histBtn = Ui.pillButton(this, "会話履歴", Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> { home(); veranda.showHistory(); });
        Button memBtn = Ui.pillButton(this, "記憶を検索・編集", Ui.SURFACE, Ui.WOOD, Ui.BORDER, this::memories);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1);
        flp.rightMargin = Ui.dp(this, 8);
        footerBtns.addView(histBtn, flp);
        footerBtns.addView(memBtn, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1));
        Ui.spaced(episodesCard, footerBtns, 12);
        Ui.spaced(root, episodesCard, 14);
        Ui.spaced(root, new View(this), 16);
    }

    private void openDiaryEditDialog(DiaryPort.Day d) {
        EditText edit = Ui.input(this, "日記", d.body());
        edit.setMaxLines(12);
        new AlertDialog.Builder(this).setTitle(d.date()).setView(edit)
                .setPositiveButton("訂正を保存", (dialog, which) -> {
                    if (!diary.edit(d.date(), edit.getText().toString())) toast("保存できませんでした");
                    journal();
                })
                .setNeutralButton("削除", (dialog, which) -> new AlertDialog.Builder(this)
                        .setMessage("この日の日記を削除しますか？")
                        .setPositiveButton("削除", (x, y) -> { diary.delete(d.date()); journal(); })
                        .setNegativeButton("取消", null).show())
                .setNegativeButton("閉じる", null).show();
    }

    // ==================== TAB 3: 人物 (CHARACTER PROFILE BOOK) ====================

    void profile() {
        CharacterProfile who = CharacterProfile.configured(store);
        var life = CompanionData.life(this);
        section("プロフィール帳", TAB_PROFILE);

        // 1. Hero Portrait Card
        LinearLayout hero = Ui.column(this);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setBackground(Ui.outlined(this, Ui.SURFACE, 0xFFF0C6D4, 24));
        Ui.padding(hero, 20, 18);

        ImageView portrait = new ImageView(this);
        portrait.setScaleType(ImageView.ScaleType.FIT_CENTER);
        portrait.setBackground(Ui.outlined(this, Ui.ACCENT_SOFT, 0xFFF3D2DD, 22));
        Ui.padding(portrait, 8, 8);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(Ui.dp(this, 168), Ui.dp(this, 168));
        hero.addView(portrait, plp);
        loadPortraitInto(portrait);

        TextView nameView = Ui.title(this, who.name(), 22);
        nameView.setGravity(Gravity.CENTER);
        Ui.spaced(hero, nameView, 12);

        // Real current mood & veranda activity (no numeric scores!)
        String moodText = life.mood() == null || life.mood().isBlank() ? "おだやか" : life.mood();
        String activityText = life.label() == null || life.label().isBlank() ? "" : " · 縁側で" + life.label();
        TextView moodChip = Ui.chip(this, moodText + activityText, Ui.ACCENT_SOFT, Ui.ACCENT);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-2, -2);
        mlp.topMargin = Ui.dp(this, 6);
        hero.addView(moodChip, mlp);
        Ui.spaced(root, hero, 10);

        // 2. Personality Card (人となり)
        LinearLayout personaCard = Ui.card(this);
        personaCard.addView(Ui.title(this, "人となり", 16));
        Ui.spaced(personaCard, Ui.text(this, who.personality(), 14, Ui.TEXT), 6);
        personaCard.addView(Ui.divider(this));
        personaCard.addView(Ui.text(this, "話し方", 13, Ui.MUTED));
        Ui.spaced(personaCard, Ui.text(this, who.voiceStyle(), 13, Ui.TEXT), 4);
        Ui.spaced(root, personaCard, 14);

        // 3. Interests Card (好きなもの — pastel chips)
        LinearLayout likesCard = Ui.card(this);
        likesCard.addView(Ui.title(this, "好きなもの", 16));
        String[] tags = who.interests().split("[、,・]+");
        LinearLayout currentRow = null;
        int[] fills = {Ui.ACCENT_SOFT, Ui.WOOD_SOFT, Ui.SAGE_SOFT, Ui.LAVENDER_SOFT};
        int[] inks = {Ui.ACCENT, Ui.WOOD, Ui.SAGE_TEXT, Ui.LAVENDER_TEXT};
        int count = 0;
        for (String rawTag : tags) {
            String t = rawTag.strip();
            if (t.isEmpty()) continue;
            if (count % 3 == 0) {
                currentRow = Ui.row(this);
                Ui.spaced(likesCard, currentRow, 8);
            }
            TextView chip = Ui.chip(this, t, fills[count % 4], inks[count % 4]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = Ui.dp(this, 6);
            currentRow.addView(chip, lp);
            count++;
        }
        Ui.spaced(root, likesCard, 14);

        // 4. Recent Interests & Real Memories with User (NEVER fabricated!)
        LinearLayout memCard = Ui.card(this);
        memCard.addView(Ui.title(this, "最近興味を持ったこと・あなたとの思い出", 16));
        NarrativeMemory narrative = narrativeMemory();
        var recentWorks = new ArrayList<>(narrative.works());
        var recentMemories = store.rows("memory", 4);
        if (recentWorks.isEmpty() && recentMemories.isEmpty()) {
            Ui.spaced(memCard, Ui.text(this, "これから一緒に観た作品や話した思い出が、ここに増えていきます。", 13, Ui.MUTED), 6);
        } else {
            if (!recentWorks.isEmpty()) {
                LinearLayout workChips = Ui.row(this);
                for (int i = 0; i < Math.min(3, recentWorks.size()); i++) {
                    TextView wc = Ui.chip(this, recentWorks.get(i).title, Ui.LAVENDER_SOFT, Ui.LAVENDER_TEXT);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                    lp.rightMargin = Ui.dp(this, 6);
                    workChips.addView(wc, lp);
                }
                Ui.spaced(memCard, workChips, 8);
            }
            for (var m : recentMemories) {
                String body = m.optString("body");
                if (body.length() > 75) body = body.substring(0, 75) + "…";
                Ui.spaced(memCard, Ui.text(this, "・" + body, 13, Ui.TEXT), 6);
            }
        }
        Ui.spaced(root, memCard, 14);

        // 4b. Phase 10: same episodic memory store summary (preferences, promises, works) shared with chat/co-viewing.
        LinearLayout memoryBookCard = Ui.card(this);
        memoryBookCard.addView(Ui.title(this, "記憶に残った好み・約束", 16));
        String rel = "";
        try { rel = CompanionMemory.get(this).relationshipSummary(); } catch (RuntimeException ignored) {}
        Ui.spaced(memoryBookCard, Ui.text(this, rel.isBlank() ? "まだ記憶がありません。チャットや思い出から一緒に育ちます。" : rel, 13, Ui.TEXT), 6);
        Ui.spaced(root, memoryBookCard, 14);

        // 4c. Phase 12: opt-in personal adaptation (inspect / correct / delete / pause), kept next to the profile book.
        LinearLayout adaptCard = Ui.card(this);
        adaptCard.addView(Ui.title(this, "あなたに合わせた接し方", 16));
        AdaptiveProfile adaptation = store.adaptation();
        Ui.spaced(adaptCard, Ui.text(this, adaptation.summaryLine(), 13, Ui.TEXT), 6);
        Ui.spaced(adaptCard, Ui.text(this, adaptation.enabled()
                ? "端末内の統計だけで学びます。内容は確認・訂正・削除・停止できます。"
                : "オフのあいだは学習も個別調整も行いません。オンにすると、明示した好みと端末内の統計だけを使います。", 12, Ui.MUTED), 4);
        Ui.spaced(adaptCard, Ui.pillButton(this, adaptation.enabled() ? "学習内容を確認・訂正" : "個人適応をオンにする",
                Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> {
                    if (!adaptation.enabled()) {
                        adaptation.setEnabled(true, System.currentTimeMillis());
                        profile();
                    } else adaptationSettings();
                }), 8);
        Ui.spaced(root, adaptCard, 14);

        // 5. Gentle Character Customization Button
        LinearLayout editActions = Ui.row(this);
        Button editBtn = Ui.pillButton(this, "プロフィール・話し方を整える", Ui.SURFACE, Ui.WOOD, Ui.BORDER, this::characterOptions);
        editActions.addView(editBtn, new LinearLayout.LayoutParams(-1, Ui.dp(this, 46)));
        Ui.spaced(root, editActions, 14);
        Ui.spaced(root, new View(this), 16);
    }

    private void loadPortraitInto(ImageView portrait) {
        if (!store.text("characterPack", "").isEmpty() && !store.flag("useWebp")) {
            Drawable imported = CharacterPack.expression(this, "happy");
            if (imported != null) { portrait.setImageDrawable(imported); return; }
        }
        new Thread(() -> {
            try {
                var mascot = new WebpMascot(getAssets(), () -> true, 512);
                mascot.update("happy", "idle", 0, false, false, "", false, false, true, 0f);
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (!isDestroyed()) {
                        profileArt = mascot;
                        portrait.setImageDrawable(mascot);
                    }
                });
            } catch (Exception | OutOfMemoryError absent) {
                new Handler(Looper.getMainLooper()).post(() -> portrait.setImageResource(R.drawable.ic_tab_profile));
            }
        }, "ProfileArt").start();
    }

    /** Phase 12: concise inspect / correct / delete / pause UI for the opt-in personal adaptation profile. */
    private void adaptationSettings() {
        base("個人適応", true);
        button("人物に戻る", this::profile);
        AdaptiveProfile ap = store.adaptation();
        long now = System.currentTimeMillis();

        LinearLayout stateCard = Ui.card(this);
        stateCard.addView(Ui.title(this, "端末内で学んだ接し方", 16));
        Ui.spaced(stateCard, Ui.text(this, ap.paused()
                ? "学習を一時停止中です。すでに学んだ設定は使われます。"
                : "学習中です。明示した設定・訂正は、学習した推定より常に優先されます。", 12, Ui.MUTED), 4);
        Ui.spaced(stateCard, Ui.pillButton(this, ap.paused() ? "学習を再開する" : "学習を一時停止する",
                Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> {
                    long t = System.currentTimeMillis();
                    if (ap.paused()) ap.resume(t); else ap.pause(t);
                    adaptationSettings();
                }), 8);
        Ui.spaced(stateCard, Ui.pillButton(this, "個人適応をオフにする", Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> {
            ap.setEnabled(false, System.currentTimeMillis());
            profile();
        }), 6);
        Ui.spaced(stateCard, Ui.pillButton(this, "学習内容をすべて消す", Ui.SURFACE, Ui.DANGER, 0xFFE8B4BF, () ->
                new AlertDialog.Builder(this).setTitle("学習内容をすべて消す")
                        .setMessage("個人適応で学んだ好み・明示設定・根拠をすべて消します。記憶や会話そのものは消えません。")
                        .setNegativeButton("やめる", null)
                        .setPositiveButton("消す", (d, w) -> {
                            ap.eraseAll(System.currentTimeMillis());
                            toast("個人適応の学習内容を消しました");
                            adaptationSettings();
                        }).show()), 8);
        Ui.spaced(root, stateCard, 12);

        for (String domain : new String[]{AdaptiveProfile.DOMAIN_FREQ, AdaptiveProfile.DOMAIN_DETAIL, AdaptiveProfile.DOMAIN_FOCUS}) {
            LinearLayout card = Ui.card(this);
            AdaptiveProfile.Item current = null;
            for (AdaptiveProfile.Item it : ap.items()) if (it.domain().equals(domain)) { current = it; break; }
            card.addView(Ui.title(this, AdaptiveProfile.labelOf(domain), 15));
            String currentText = current == null || current.value().isBlank() ? "未設定（学んだ設定もありません）"
                    : current.valueLabel() + "（" + current.source() + "）";
            Ui.spaced(card, Ui.text(this, "いま: " + currentText + " ／ タップで訂正できます", 12, Ui.MUTED), 4);
            LinearLayout row = Ui.row(this);
            for (String value : AdaptiveProfile.valuesFor(domain)) {
                boolean selected = current != null && value.equals(current.value());
                Button chip = Ui.pillButton(this, AdaptiveProfile.valueLabel(domain, value),
                        selected ? Ui.ACCENT_SOFT : Ui.SURFACE, selected ? Ui.ACCENT : Ui.WOOD,
                        selected ? Ui.ACCENT : Ui.BORDER, () -> {
                            ap.setExplicit(domain, value, System.currentTimeMillis());
                            adaptationSettings();
                        });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 40), 1);
                if (row.getChildCount() > 0) lp.leftMargin = Ui.dp(this, 6);
                row.addView(chip, lp);
            }
            Ui.spaced(card, row, 8);
            if (current != null && current.explicit()) {
                Ui.spaced(card, Ui.subtleRowButton(this, "明示設定を解除して自動学習に戻す", () -> {
                    ap.clearExplicit(domain, System.currentTimeMillis());
                    adaptationSettings();
                }), 6);
            }
            Ui.spaced(root, card, 12);
        }

        LinearLayout topicCard = Ui.card(this);
        topicCard.addView(Ui.title(this, "好き・苦手（根拠つき）", 15));
        List<AdaptiveProfile.Item> topics = new ArrayList<>();
        for (AdaptiveProfile.Item it : ap.items()) if (it.domain().startsWith(AdaptiveProfile.TOPIC_PREFIX)) topics.add(it);
        if (topics.isEmpty()) {
            Ui.spaced(topicCard, Ui.text(this, "まだ好みは学習していません。チャットで「音楽が好き」のように話すか、下から明示できます。", 12, Ui.MUTED), 6);
        } else {
            int shown = 0;
            for (AdaptiveProfile.Item it : topics) {
                if (shown++ >= 8) break;
                String basis = it.basis().isEmpty() ? "根拠: 設定" : "根拠: " + it.basis().get(0);
                String label = "・" + it.label() + ": " + it.valueLabel() + "（" + it.source() + "）\n" + basis;
                Ui.spaced(topicCard, Ui.subtleRowButton(this, label, () ->
                        new AlertDialog.Builder(this).setTitle(it.label())
                                .setItems(new String[]{"好き・興味に訂正", "苦手・嫌いに訂正", "この好みを忘れる", "閉じる"}, (d, which) -> {
                                    long t = System.currentTimeMillis();
                                    if (which == 0) ap.setExplicit(it.domain(), "like", t);
                                    else if (which == 1) ap.setExplicit(it.domain(), "dislike", t);
                                    else if (which == 2) ap.delete(it.domain(), null, t);
                                    if (which != 3) adaptationSettings();
                                }).show()), 6);
            }
            if (topics.size() > 8) Ui.spaced(topicCard, Ui.text(this, "ほか " + (topics.size() - 8) + " 件（端末内に保存）", 12, Ui.MUTED), 4);
        }
        topicCard.addView(Ui.divider(this));
        Ui.spaced(topicCard, Ui.subtleRowButton(this, "話題の好みを明示的に追加", () -> {
            EditText input = Ui.input(this, "話題（例: 音楽）", "");
            new AlertDialog.Builder(this).setTitle("好きな話題・苦手な話題を追加").setView(input)
                    .setNegativeButton("やめる", null)
                    .setNeutralButton("苦手", (d, w) -> {
                        ap.declareTopic(input.getText().toString(), false, System.currentTimeMillis());
                        adaptationSettings();
                    })
                    .setPositiveButton("好き", (d, w) -> {
                        ap.declareTopic(input.getText().toString(), true, System.currentTimeMillis());
                        adaptationSettings();
                    }).show();
        }), 8);
        Ui.spaced(root, topicCard, 12);
        Ui.spaced(root, Ui.text(this, "端末内の統計（EMA）と明示設定だけを使い、沈黙や無反応は好みとして学習しません。", 12, Ui.MUTED), 8);
        Ui.spaced(root, new View(this), 16);
    }

    private void characterOptions() {
        base("プロフィール・話し方", true);
        button("人物に戻る", this::profile);
        LinearLayout card = Ui.card(this);
        card.addView(Ui.title(this, "キャラクターの個性", 16));
        addFieldTo(card, "名前", "name", CharacterProfile.ITAKO.name());
        addFieldTo(card, "人となり", "persona", CharacterProfile.ITAKO.personality());
        addFieldTo(card, "話し方", "voiceStyle", CharacterProfile.ITAKO.voiceStyle());
        addFieldTo(card, "好きなもの", "interests", CharacterProfile.ITAKO.interests());
        Ui.spaced(root, card, 12);

        LinearLayout packCard = Ui.card(this);
        packCard.addView(Ui.title(this, "キャラクター素材", 16));
        try (var manifest = getAssets().open("engawa/manifest-light.json")) {
            Ui.spaced(packCard, Ui.text(this, "内蔵 · 東北イタコ（非公式・非商用二次創作）\nキャラクター権利者：株式会社 SSS LLC。公式ガイドラインに基づき非商用・無料で配布しています。", 12, Ui.MUTED), 6);
            if (!store.text("characterPack", "").isEmpty()) {
                addToggleTo(packCard, "取り込んだ PNG より内蔵素材を優先", null, "useWebp");
            }
        } catch (java.io.IOException absent) { /* Public build without private artwork. */ }
        Ui.spaced(packCard, Ui.pillButton(this, "キャラクター ZIP を読み込む", Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip");
            startActivityForResult(intent, IMPORT_CHARACTER);
        }), 10);
        Ui.spaced(root, packCard, 14);
    }

    // ==================== TAB 4: 設定 (SIMPLIFIED 4-CARD SETTINGS) ====================

    void settings() {
        section("設定", TAB_SETTINGS);
        page = "settings";

        // ---- CARD 1: 一緒に過ごす ----
        LinearLayout togetherCard = Ui.card(this);
        togetherCard.addView(Ui.title(this, "一緒に過ごす", 17));
        Ui.spaced(togetherCard, Ui.text(this, "他アプリの上での常駐と、普段の反応の多さを選びます。", 13, Ui.MUTED), 4);

        boolean overlayOn = MuseOverlay.active != null;
        LinearLayout overlayRow = Ui.row(this);
        Button startStopBtn = Ui.pillButton(this,
                overlayOn ? "常駐を停止" : "常駐を開始",
                overlayOn ? Ui.DANGER_SOFT : Ui.ACCENT,
                overlayOn ? Ui.DANGER : 0xFFFFFDF9,
                0,
                () -> {
                    if (MuseOverlay.active != null) {
                        stopAll();
                        settings();
                    } else startOverlay();
                });
        overlayRow.addView(startStopBtn, new LinearLayout.LayoutParams(-1, Ui.dp(this, 44)));
        Ui.spaced(togetherCard, overlayRow, 10);
        if (!Settings.canDrawOverlays(this)) {
            Ui.spaced(togetherCard, Ui.subtleRowButton(this, "ほかのアプリの上に表示する権限を許可",
                    () -> startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())))), 8);
        }

        togetherCard.addView(Ui.divider(this));
        togetherCard.addView(Ui.text(this, "反応の多さ", 14, Ui.TEXT));
        String currentPreset = store.text(SettingsMigration.KEY_PRESET, SettingsMigration.PRESET_BALANCED);

        String[] options={SettingsMigration.PRESET_QUIET,SettingsMigration.PRESET_BALANCED,SettingsMigration.PRESET_LIVELY};
        String[] labels=java.util.Arrays.stream(options).map(SettingsMigration::presetLabel).toArray(String[]::new);
        Ui.spaced(togetherCard,Ui.subtleRowButton(this,SettingsMigration.presetLabel(currentPreset),()->
                new AlertDialog.Builder(this).setTitle("反応の多さ").setItems(labels,(dialog,index)->{
                    SettingsMigration.applyPreset(store.prefs,options[index]);
                    refreshObservation();
                    settings();
                }).show()),6);

        togetherCard.addView(Ui.divider(this));
        addToggleTo(togetherCard, "自発的な発言を声で読み上げる", "台詞や会話中は自動で控えます", "speakProactive");
        addToggleTo(togetherCard, "縁側に雨を降らせる", "しっとりとした雨の庭に切り替えます", "verandaRain");

        // Compact 3-choice character size selector for overlay
        Ui.spaced(togetherCard, Ui.text(this, "常駐キャラクターの大きさ", 13, Ui.MUTED), 12);
        LinearLayout sizeRow = Ui.row(this);
        int curSize = store.number("characterSize", 112);
        String[] sizeLabels = {"小さめ", "標準", "大きめ"};
        int[] sizeVals = {90, 112, 136};
        for (int i = 0; i < 3; i++) {
            int val = sizeVals[i];
            boolean sel = (i == 0 && curSize < 100) || (i == 1 && curSize >= 100 && curSize <= 124) || (i == 2 && curSize > 124);
            Button sb = Ui.pillButton(this, sizeLabels[i], sel ? Ui.WOOD_SOFT : Ui.SURFACE, sel ? Ui.WOOD : Ui.MUTED, sel ? Ui.WOOD : Ui.BORDER, () -> {
                store.prefs.edit().putInt("characterSize", val).apply();
                if (MuseOverlay.active != null) MuseOverlay.active.refreshCharacterSize();
                settings();
            });
            sb.setTextSize(13);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 40), 1);
            if (i < 2) lp.rightMargin = Ui.dp(this, 6);
            sizeRow.addView(sb, lp);
        }
        Ui.spaced(togetherCard, sizeRow, 6);
        Ui.spaced(root, togetherCard, 10);

        // ---- CARD 2: 生活サポート ----
        LinearLayout lifeCard = Ui.card(this);
        lifeCard.addView(Ui.title(this, "生活サポート", 17));
        String[] levelNames = {"オフ", "控えめ", "標準", "しっかり"};
        int curLevel = Math.max(0, Math.min(3, store.number("lifeSupport", 0)));
        int curBed = store.number("bedHour", 24);
        Ui.spaced(lifeCard, Ui.text(this,
                "現在の声かけ：" + levelNames[curLevel] + " · 就寝目安 " + SettingsMigration.formatBedHour(curBed),
                13, Ui.MUTED), 4);
        Ui.spaced(lifeCard, Ui.subtleRowButton(this, "生活サポートと日記", this::supportSettings), 10);
        addToggleTo(lifeCard, "共同体験の日記を書く", "記録された出来事・感想・予想だけから書きます", "diary");
        Ui.spaced(root, lifeCard, 14);

        // ---- CARD 3: AIの利用 ----
        LinearLayout aiCard = Ui.card(this);
        aiCard.addView(Ui.title(this, "AIの利用", 17));
        String mode = store.text("mode", Ai.DEFAULT_MODE);
        Ui.spaced(aiCard, Ui.text(this, "デモ（お試し）: 固定文のみ / 端末内: AI会話なし・表情と生活と記憶は端末内で動作 / クラウド: DeepSeek等のAPIキーと送信許可が必要", 12, Ui.MUTED), 4);
        if(Ai.flash(store) || "mock".equals(mode) && store.text("encryptedKey","").isEmpty())
            Ui.spaced(aiCard,Ui.pillButton(this,Ai.flash(store)?"DeepSeek Flash · 送信範囲と利用額":"DeepSeek Flash を設定",Ui.LAVENDER_SOFT,Ui.LAVENDER_TEXT,0,this::flashSettings),8);
        String[] modeLabels = {"デモ（お試し・固定文）", "端末内（AI会話なし・非言語反応）", "クラウドAI（DeepSeek接続）", "外部ローカル"};
        String[] modeVals = {"mock", Ai.DEVICE, "cloud", "local"};
        int modeIdx = Math.max(0, java.util.Arrays.asList(modeVals).indexOf(mode.equals("auto") ? "cloud" : mode));
        Ui.spaced(aiCard, Ui.subtleRowButton(this, "AIの接続先 · " + modeLabels[modeIdx], () -> new AlertDialog.Builder(this)
                .setTitle("AIの接続先")
                .setSingleChoiceItems(modeLabels, modeIdx, (d, which) -> {
                    Ai.cancelAll();
                    store.prefs.edit().putString("mode", modeVals[which]).apply();
                    refreshObservation();
                    d.dismiss();
                    settings();
                }).setNegativeButton("取消", null).show()), 8);

        if ("mock".equals(mode)) {
            Ui.spaced(aiCard, Ui.text(this, "デモ表示中: 固定文の応答です。実際の会話の品質は評価できません。", 12, Ui.MUTED), 6);
        } else if (Ai.DEVICE.equals(mode)) {
            Ui.spaced(aiCard, Ui.text(this, "端末内モード: AI へは何も送りません。会話は行わず、表情・生活・記憶などの豊かな非言語反応を端末内で続けます。会話には DeepSeek 接続などを選んでください。", 12, Ui.MUTED), 6);
        } else if ("cloud".equals(mode) || "auto".equals(mode)) {
            String[] provLabels = {"OpenAI 互換", "Gemini", "DeepSeek"};
            String[] provVals = {"openai", "gemini", "deepseek"};
            int pIdx = indexOf(provVals, store.text("provider", "openai"));
            Ui.spaced(aiCard, Ui.subtleRowButton(this, "クラウドサービス · " + provLabels[pIdx], () -> new AlertDialog.Builder(this)
                    .setTitle("クラウドサービス")
                    .setSingleChoiceItems(provLabels, pIdx, (d, which) -> {
                        Ai.cancelAll();
                        store.prefs.edit().putString("provider", provVals[which]).apply();
                        refreshObservation();
                        d.dismiss();
                        settings();
                    }).setNegativeButton("取消", null).show()), 8);
            if(!Ai.flash(store)){
            Ui.spaced(aiCard, Ui.pillButton(this, "API キーを登録・消去", Ui.SURFACE, Ui.WOOD, Ui.BORDER, this::apiKey), 8);
            Ui.spaced(aiCard, Ui.subtleRowButton(this, "クラウドモデル・利用上限の設定", this::cloudDetailsDialog), 8);
            }
        } else if ("local".equals(mode)) {
            addFieldTo(aiCard, "ローカル URL", "localUrl", "http://127.0.0.1:8080/v1");
            addFieldTo(aiCard, "ローカルモデル名", "localModel", "qwen3.5");
        }
        addToggleTo(aiCard, "完全オフラインで使う", "外部サーバーへ通信しません", "offline");
        long leftover = RetiredModels.size(RetiredModels.directory(getNoBackupFilesDir()));
        if (leftover > 0) Ui.spaced(aiCard, Ui.subtleRowButton(this, "使われなくなった端末内AIモデルを削除 · " + sizeText(leftover),
                () -> confirmRetiredModelDeletion(leftover)), 8);
        Ui.spaced(root, aiCard, 14);

        // ---- CARD 4: プライバシーと記憶 ----
        LinearLayout privacyCard = Ui.card(this);
        privacyCard.addView(Ui.title(this, "プライバシーと記憶", 17));
        Ui.spaced(privacyCard, Ui.text(this, "画面や音声の観察・外部送信は、あなたの許可なく有効になりません。", 12, Ui.MUTED), 4);

        addToggleTo(privacyCard, "画面の観察を許可する",
                ScreenAccess.active != null ? "画面参照サービス：接続済み" : "使うにはアクセシビリティ権限が必要です", "observe");
        if (ScreenAccess.active == null) {
            Ui.spaced(privacyCard, Ui.subtleRowButton(this, "アクセシビリティ設定を開く",
                    () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))), 6);
        }
        if(!store.flag("ordinaryApps") && (store.prefs.contains("allow") || store.prefs.contains("ordinaryApps"))){
            Ui.spaced(privacyCard,Ui.subtleRowButton(this,"以前の対象制限を解除する",()->
                    new AlertDialog.Builder(this).setTitle("通常のアプリを対象にしますか？")
                            .setMessage("以前の指定範囲を広げ、画面・再生音・操作の許可を通常アプリに適用します。機密画面と除外リストは維持します。")
                            .setPositiveButton("同意する",(d,w)->{
                                store.prefs.edit().putBoolean("ordinaryApps",true).apply();
                                refreshObservation();
                                settings();
                            }).setNegativeButton("以前のまま",null).show()),6);
        }
        Ui.spaced(privacyCard,Ui.subtleRowButton(this,"観察・操作から除外するアプリ",this::excludeApps),6);

        addToggleTo(privacyCard, "再生音の認識を観察に利用する", "録音ファイルは保存しません", "audioContext");
        addToggleTo(privacyCard, "会話で頼んだ操作を許可する", "画面のボタンは押す前に確認します", "tools");
        if(store.flag("deepseekImages") || store.flag("cloudVision") || store.flag("localVision"))
            addToggleTo(privacyCard,"画像理解を許可","外部画像送信は別の許可が必要です","observeVision");
        if(store.flag("audioContext")) Ui.spaced(privacyCard,Ui.subtleRowButton(this,"音の種類・日本語の認識を追加",()->{
            var box=Ui.column(this);
            soundModels(box);
            new AlertDialog.Builder(this).setTitle("端末で使う音声モデル").setView(box).setPositiveButton("閉じる",null).show();
        }),6);
        privacyCard.addView(Ui.divider(this));
        addToggleTo(privacyCard, "クラウドへのデータ送信を許可", "画面の文字・許可した再生音の認識文・履歴・関連記憶を共有", "shareContext");
        addToggleTo(privacyCard, "会話を端末に保存する", null, "history");
        addToggleTo(privacyCard, "保存した会話から記憶候補を作る", "会話を保存しているときだけ候補を作ります", "extract");
        addToggleTo(privacyCard, "画面から記憶候補を作る", "確認した候補だけを記憶に保存します", "screenCandidates");
        addToggleTo(privacyCard, "作品ごとの物語記憶を保存する", "人物・関係・予想を端末内SQLiteに記録", "narrativeMemory");
        addFieldTo(privacyCard, "鑑賞中の作品名（任意）", "workTitle", "");

        privacyCard.addView(Ui.divider(this));
        Ui.spaced(privacyCard, Ui.subtleRowButton(this, "記憶の管理・バックアップ（JSON）", this::memories), 6);
        Ui.spaced(privacyCard, Ui.pillButton(this, "常駐・観察・操作を即時停止", Ui.DANGER_SOFT, Ui.DANGER, 0xFFE8B4BF, () -> {
            stopAll();
            settings();
        }), 10);
        Ui.spaced(privacyCard, Ui.pillButton(this, "アプリ内データをすべて削除", Ui.SURFACE, Ui.DANGER, 0xFFE8B4BF, this::confirmDelete), 8);
        Ui.spaced(root, privacyCard, 14);

        // ---- DEBUG-BUILD-ONLY DEVELOPER SETTINGS (SEPARATED!) ----
        if (BuildConfig.DEBUG) {
            LinearLayout devCard = Ui.card(this);
            devCard.addView(Ui.text(this, "開発ビルド専用", 12, Ui.MUTED));
            Ui.spaced(devCard, Ui.subtleRowButton(this, "開発者向け設定・デバッグ情報", this::developerSettings), 6);
            Ui.spaced(root, devCard, 14);
        }
        Ui.spaced(root, new View(this), 16);
    }

    private void cloudDetailsDialog() {
        LinearLayout box = Ui.column(this);
        Ui.padding(box, 16, 10);
        EditText url = Ui.input(this, "クラウド URL", store.text("cloudUrl", "https://api.openai.com/v1"));
        EditText model = Ui.input(this, "モデル名", store.text("cloudModel", "gpt-4.1-mini"));
        Switch vision = new Switch(this);
        vision.setText("クラウドモデルで画像も送る");
        vision.setChecked(store.flag("cloudVision"));
        box.addView(Ui.text(this, "API URL（OpenAI 互換用）", 12, Ui.MUTED));
        Ui.spaced(box, url, 4);
        Ui.spaced(box, Ui.text(this, "モデル名", 12, Ui.MUTED), 10);
        Ui.spaced(box, model, 4);
        Ui.spaced(box, vision, 10);
        Ui.spaced(box, Ui.text(this, new UsageBudget(store).summary(), 12, Ui.MUTED), 8);
        new AlertDialog.Builder(this).setTitle("クラウド詳細").setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    Ai.cancelAll();
                    store.prefs.edit()
                            .putString("cloudUrl", url.getText().toString().strip())
                            .putString("cloudModel", model.getText().toString().strip())
                            .putBoolean("cloudVision", vision.isChecked())
                            .apply();
                    refreshObservation();
                }).setNegativeButton("取消", null).show();
    }

    /** Debug-build-only developer tools, separated completely from regular user Settings. */
    private void developerSettings() {
        if (!BuildConfig.DEBUG) return;
        page = "developer";
        base("開発者向け設定", true);
        button("設定に戻る", this::settings);

        LinearLayout diagCard = Ui.card(this);
        diagCard.addView(Ui.title(this, "検証・デバッグツール", 16));
        Ui.spaced(diagCard, Ui.subtleRowButton(this, "デバッグ情報・53動作プレビュー", this::diagnostics), 8);
        Ui.spaced(diagCard, Ui.subtleRowButton(this, "AI の判断トレース", this::decisionTrace), 8);
        Ui.spaced(diagCard, Ui.subtleRowButton(this, "観察・操作ログ", this::logs), 8);
        Ui.spaced(root, diagCard, 12);

        LinearLayout expCard = Ui.card(this);
        expCard.addView(Ui.title(this, "実験・認識モデル管理", 16));
        addFieldTo(expCard, "鑑賞作品名・話数（手動指定）", "workTitle", "");

        addToggleTo(expCard, "観察・操作をログに記録", null, "logs");
        addToggleTo(expCard, "画面からの記憶候補を表示", null, "screenCandidates");
        addToggleTo(expCard, "吹き出しを淡い紫にする", null, "lightBubble");
        addToggleTo(expCard, "旧来の発話判断（0.5）を使う", "自律人格エンジン v3 を止めて以前の判断に戻します。常駐の再開後に反映", "legacyCompanion");
        // Phase 12 embodied-intelligence-lab (d186021) adoption: opt-in flags; existing expression stays the default.
        addToggleDefaultTo(expCard, "既存の身体表現（従来経路）",
                "オフにすると従来の即時反応・気配を停止します（発話・口形・生活動作は維持）。新方式と併用時は新方式が身体動作を担当",
                EmbodiedBody.PREF_LEGACY, true);
        addToggleTo(expCard, "B方式の身体調停（実験）",
                "共通イベントIDの重複防止と競合調停のみ。実機・人間評価前のため既定オフ", EmbodiedBody.PREF_B);
        addToggleTo(expCard, "B+D ハイブリッド身体表現（実験）",
                "即時反応＋余韻・複合動作・視線/残響の並行チャネル。実機・人間評価前のため既定オフ", EmbodiedBody.PREF_HYBRID);
        // Phase 13 spontaneous-speech distilled gate: LEGACY by default; SHADOW compares counters only.
        SpontaneousSpeechGate.Mode speechGateMode = SpontaneousSpeechIntegration.mode(store);
        Ui.spaced(expCard, Ui.subtleRowButton(this,
                "自発発話ゲート（実験）: " + (speechGateMode == SpontaneousSpeechGate.Mode.SHADOW ? "併記比較（SHADOW）" : "従来（LEGACY）")
                        + " · " + SpontaneousSpeechIntegration.shadowSummary(),
                () -> {
                    SpontaneousSpeechGate.Mode current = SpontaneousSpeechIntegration.mode(store);
                    SpontaneousSpeechIntegration.setDeveloperMode(store, current == SpontaneousSpeechGate.Mode.SHADOW
                            ? SpontaneousSpeechGate.Mode.LEGACY : SpontaneousSpeechGate.Mode.SHADOW);
                    developerSettings();
                }), 8);
        // Phase 14: optional privacy-minimized numeric SHADOW log (debug-only, default OFF; cleared on stop/wipe).
        addToggleTo(expCard, "自発発話ゲート SHADOW 数値ログ（実験・任意）",
                "SHADOW 時のみ許可された数値だけを内部保存（最大2000件/1MB・7日・停止/削除で消去。生画面/音声/本文なし）",
                ShadowEvaluationLog.PREF_ENABLED);
        Ui.spaced(root, expCard, 14);
    }

    /** Life-support level & bedtime sub-screen (keeps ActivityTest compatibility). */
    private void supportSettings() {
        section("生活サポートと日記", TAB_SETTINGS);
        button("設定に戻る", this::settings);
        LinearLayout card = Ui.card(this);
        card.addView(Ui.text(this,
                "利用状況へのアクセスを許可すると、アプリごとの利用時間を端末内だけで集計し、夜更かしや長時間の利用にやさしく声をかけます。"
                        + "アプリ名や個別時間は外部へ送信しません。「今日は不要」と伝えると当日は控えます。", 13, Ui.MUTED));
        String[] labels = {"オフ", "控えめ（1日3回まで・軽い提案）", "標準（1日5回まで）", "しっかり（1日7回まで・少し注意あり）"};
        int cur = Math.max(0, Math.min(3, store.number("lifeSupport", 0)));
        TextView current = Ui.text(this, "声かけの程度 · " + labels[cur], 14, Ui.TEXT);
        Ui.spaced(card, current, 10);
        Ui.spaced(card, Ui.pillButton(this, "声かけの程度を変更", Ui.ACCENT_SOFT, Ui.ACCENT, 0, () -> new AlertDialog.Builder(this)
                .setTitle("生活サポート")
                .setSingleChoiceItems(labels, Math.max(0, Math.min(3, store.number("lifeSupport", 0))), (d, which) -> {
                    store.prefs.edit().putInt("lifeSupport", which).apply();
                    current.setText("声かけの程度 · " + labels[which]);
                    if (which > 0 && !UsageReader.granted(this)) toast("利用状況へのアクセスを許可すると働きます");
                    d.dismiss();
                }).setNegativeButton("取消", null).show()), 8);

        int bed = store.number("bedHour", 24);
        TextView bedLabel = Ui.text(this, "就寝の目安 · " + SettingsMigration.formatBedHour(bed), 14, Ui.TEXT);
        Ui.spaced(card, bedLabel, 14);
        SeekBar bedBar = new SeekBar(this);
        bedBar.setMin(21);
        bedBar.setMax(28);
        bedBar.setProgress(bed);
        bedBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean user) {
                bedLabel.setText("就寝の目安 · " + SettingsMigration.formatBedHour(progress));
                if (user) store.prefs.edit().putInt("bedHour", progress).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        card.addView(bedBar);

        Ui.spaced(card, Ui.subtleRowButton(this,
                UsageReader.granted(this) ? "利用状況へのアクセス · 許可済み" : "利用状況へのアクセスを許可する",
                () -> startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))), 12);
        addToggleTo(card, "共同体験の日記を書く", "記録された出来事・感想・予想だけから書きます", "diary");
        Ui.spaced(card, Ui.pillButton(this, "日記を読む・検索する", Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> diaryPage("")), 8);
        Ui.spaced(root, card, 12);
    }

    // ==================== HELPER WIDGETS ====================

    private void addToggleTo(LinearLayout container, String title, String subtitle, String key) {
        addToggleDefaultTo(container, title, subtitle, key, false);
    }
    private void addToggleDefaultTo(LinearLayout container, String title, String subtitle, String key, boolean defaultOn) {
        LinearLayout row = Ui.column(this);
        Switch view = new Switch(this);
        view.setText(title);
        view.setTextSize(14);
        view.setTextColor(Ui.TEXT);
        view.setChecked(store.prefs.getBoolean(key, defaultOn));
        view.setMinHeight(Ui.dp(this, 44));
        view.setOnCheckedChangeListener((item, checked) -> {
            if (key.equals("shareContext") && !checked) store.prefs.edit().putBoolean("deepseekImages", false).apply();
            if (key.equals("offline") || key.equals("shareContext") || key.equals("observeVision")
                    || key.equals("localVision") || key.equals("cloudVision")) Ai.cancelAll();
            if (key.equals("offline") && recognizer != null) recognizer.cancel();
            store.prefs.edit().putBoolean(key, checked).apply();
            if(key.equals("observe") && !checked) stopService(new Intent(this, PlaybackService.class));
            if(key.equals("observe") && !checked) {
                SpontaneousSpeechIntegration.resetSession();
                // PS-03/PS-02 consent withdrawal: bump the log generation so surviving writers fail closed.
                ShadowEvaluationLog.bumpEpoch();
                ShadowEvaluationLog.clearAll(ShadowEvaluationLog.dirFor(this));
            }
            if (key.equals(ShadowEvaluationLog.PREF_ENABLED) && !checked) {
                ShadowEvaluationLog.bumpEpoch();
                ShadowEvaluationLog.clearAll(ShadowEvaluationLog.dirFor(this));
            }
            if (key.equals("narrativeMemory") && !checked) {
                // PS-02 consent withdrawal: durably delete story/relationship/prediction rows and invalidate
                // in-flight narrative handles without wiping unrelated life/chat settings.
                store.withdrawNarrativeConsent();
                if (MuseOverlay.active != null) MuseOverlay.active.clearNarrativeConsent();
                refreshObservation();
            }
            if (key.equals("yamnet") || key.equals("audioContext") || key.equals("playbackWords")) {
                Ai.cancelAll();
                stopService(new Intent(this, PlaybackService.class));
                refreshObservation();
            }
            if(key.equals("audioContext")){
                settings();
                if(checked && MuseOverlay.active!=null && store.flag("observe"))startPlayback();
            }
            if (key.equals("useWebp") && MuseOverlay.active != null) MuseOverlay.active.refreshCharacterSize();
            if (key.equals("disableBreathing") && MuseOverlay.active != null) MuseOverlay.active.refreshBreathing();
            if (key.equals("observe") || key.equals("sampleViewing") || key.equals("shareContext") || key.equals("offline")
                    || key.equals("observeVision") || key.equals("localVision") || key.equals("cloudVision")) refreshObservation();
            if (key.equals(EmbodiedBody.PREF_LEGACY) || key.equals(EmbodiedBody.PREF_B) || key.equals(EmbodiedBody.PREF_HYBRID))
                refreshObservation();
            if ((key.equals("tools") || key.equals("observe") || key.equals("shareContext")) && !checked
                    || key.equals("offline") && checked) PhoneTools.stop();
        });
        row.addView(view);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = Ui.text(this, subtitle, 12, Ui.MUTED);
            Ui.padding(sub, 2, 0);
            row.addView(sub);
        }
        Ui.spaced(container, row, 6);
    }

    private void addFieldTo(LinearLayout container, String title, String key, String fallback) {
        String current = store.text(key, fallback);
        String preview = current.length() > 32 ? current.substring(0, 32) + "…" : current;
        Ui.spaced(container, Ui.subtleRowButton(this, title + "\n" + preview, () -> {
            EditText input = Ui.input(this, title, store.text(key, fallback));
            input.setMaxLines(6);
            new AlertDialog.Builder(this).setTitle(title).setView(input).setNegativeButton("取消", null)
                    .setPositiveButton("保存", (d, w) -> {
                        Ai.cancelAll();
                        store.prefs.edit().putString(key, input.getText().toString().strip()).apply();
                        refreshObservation();
                    }).show();
        }), 8);
    }

    private void addSliderTo(LinearLayout container, String title, String key, int low, int high, int fallback) {
        TextView value = Ui.text(this, title + " · " + store.number(key, fallback), 13, Ui.TEXT);
        Ui.spaced(container, value, 8);
        SeekBar bar = new SeekBar(this);
        bar.setMin(low);
        bar.setMax(high);
        bar.setProgress(Math.max(low, Math.min(high, store.number(key, fallback))));
        bar.setContentDescription(title);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean user) {
                value.setText(title + " · " + progress);
                if (user) store.prefs.edit().putInt(key, progress).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) { refreshObservation(); }
        });
        container.addView(bar);
    }

    private static int indexOf(String[] entries, String value) {
        return Math.max(0, java.util.Arrays.asList(entries).indexOf(value));
    }

    private Switch consent(String label,boolean value){
        Switch option=new Switch(this);
        option.setText(label);
        option.setTextColor(Ui.TEXT);
        option.setChecked(value);
        return option;
    }

    private void flashSettings(){
        boolean registered="deepseek\nhttps://api.deepseek.com".equals(store.text("keyEndpoint",""))
                && !store.text("encryptedKey","").isBlank();
        var box=Ui.column(this);
        Ui.padding(box,18,8);
        EditText key=Ui.input(this,registered?"登録済み（空欄で維持）":"DeepSeek API キー","");
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setSaveEnabled(false);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        box.addView(key);
        box.addView(Ui.text(this,"手入力した会話を DeepSeek に送ります。自動の感想には下の共有許可が必要です。画像は別に選べます。",13,Ui.MUTED));
        Switch share=consent("画面の文字・再生音の認識結果・履歴・関連記憶を共有",store.flag("shareContext"));
        Switch pictures=consent("許可した画面の画像も DeepSeek へ送信",store.flag("deepseekImages"));
        box.addView(share);
        box.addView(pictures);
        box.addView(Ui.text(this,"利用上限（米セント・0で停止）",13,Ui.MUTED));
        EditText day=Ui.input(this,"日額",String.valueOf(store.number("dailyBudgetCents",100)));
        EditText month=Ui.input(this,"月額",String.valueOf(store.number("monthlyBudgetCents",1000)));
        day.setInputType(InputType.TYPE_CLASS_NUMBER);
        month.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(Ui.text(this,"1日",12,Ui.MUTED));box.addView(day);
        box.addView(Ui.text(this,"1か月",12,Ui.MUTED));box.addView(month);
        box.addView(Ui.text(this,new UsageBudget(store).summary(),12,Ui.MUTED));
        ScrollView scroll=new ScrollView(this);
        scroll.addView(box);
        var dialog=new AlertDialog.Builder(this).setTitle("DeepSeek Flash")
                .setView(scroll).setNegativeButton("取消",null).setPositiveButton("保存",null);
        if(registered)dialog.setNeutralButton("キーを消去",(d,w)->{Ai.cancelAll();PhoneTools.stop();saveKey("");refreshObservation();settings();});
        var window=dialog.create();
        window.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        window.show();
        window.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(pictures.isChecked()&&!share.isChecked()){toast("画像送信にはデータ共有の同意が必要です");return;}
            String value=key.getText().toString().strip();
            if(!registered&&value.isEmpty()){key.setError("API キーを入力してください");return;}
            if(!day.getText().toString().matches("[0-9]{1,7}")||!month.getText().toString().matches("[0-9]{1,7}")){
                toast("上限は7桁以内の整数です");return;
            }
            Ai.cancelAll();PhoneTools.stop();
            try{
                if(!value.isEmpty())Keys.save(store,value,"deepseek\nhttps://api.deepseek.com");
            }catch(Exception failure){toast("キーを安全に保存できませんでした");return;}
            var edit=store.prefs.edit().putString("mode","cloud").putString("provider","deepseek")
                    .putBoolean("shareContext",share.isChecked()).putBoolean("deepseekImages",pictures.isChecked())
                    .putInt("dailyBudgetCents",Integer.parseInt(day.getText().toString()))
                    .putInt("monthlyBudgetCents",Integer.parseInt(month.getText().toString()));
            if(pictures.isChecked()&&!store.flag("deepseekImages"))edit.putBoolean("observeVision",true);
            edit.apply();
            window.dismiss();
            refreshObservation();
            settings();
            if(store.flag("offline"))toast("完全オフライン設定を維持しています");
        });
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

    private void excludeApps() {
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
        String listKey="deny";
        var chosen = new java.util.LinkedHashSet<>(java.util.Arrays.asList(store.text(listKey, "").split("[,\\s]+")));
        chosen.remove("");
        boolean[] selected = new boolean[pkg.size()];
        for (int i = 0; i < pkg.size(); i++) selected[i] = chosen.contains(pkg.get(i));
        new AlertDialog.Builder(this).setTitle("チェックしたアプリは除外")
                .setMultiChoiceItems(labels.toArray(new String[0]), selected, (d, i, checked) -> {
                    if (checked) chosen.add(pkg.get(i)); else chosen.remove(pkg.get(i));
                }).setPositiveButton("保存", (d, w) -> {
                    PhoneTools.stop();
                    store.prefs.edit().putString(listKey, String.join(",", chosen)).apply();
                    refreshObservation();
                }).setNegativeButton("取消", null).show();
    }

    private void refreshObservation() { if (MuseOverlay.active != null) MuseOverlay.active.refreshSettings(); }

    // ==================== MEMORIES & BACKUP ====================

    private void memories() { showMemories(""); }

    private void showMemories(String query) {
        page = "memories";
        base("記憶とバックアップ", true);
        button("思い出に戻る", this::journal);

        LinearLayout searchCard = Ui.card(this);
        EditText search = Ui.input(this, "記憶を検索…", query);
        searchCard.addView(search);
        LinearLayout actions = Ui.row(this);
        Button findBtn = Ui.pillButton(this, "検索", Ui.ACCENT, 0xFFFFFDF9, 0, () -> showMemories(search.getText().toString().strip()));
        Button addBtn = Ui.pillButton(this, "新しく追加", Ui.ACCENT_SOFT, Ui.ACCENT, 0, this::newMemory);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 42), 1);
        lp.rightMargin = Ui.dp(this, 8);
        actions.addView(findBtn, lp);
        actions.addView(addBtn, new LinearLayout.LayoutParams(0, Ui.dp(this, 42), 1));
        Ui.spaced(searchCard, actions, 8);

        LinearLayout backupRow = Ui.row(this);
        Button expBtn = Ui.pillButton(this, "JSON 書き出し", Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> document(Intent.ACTION_CREATE_DOCUMENT, EXPORT));
        Button impBtn = Ui.pillButton(this, "JSON 読み込み", Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> document(Intent.ACTION_OPEN_DOCUMENT, IMPORT));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, Ui.dp(this, 42), 1);
        blp.rightMargin = Ui.dp(this, 8);
        backupRow.addView(expBtn, blp);
        backupRow.addView(impBtn, new LinearLayout.LayoutParams(0, Ui.dp(this, 42), 1));
        Ui.spaced(searchCard, backupRow, 8);
        Ui.spaced(root, searchCard, 10);

        // Phase 10: shared long-term memory engine (backend selectable: legacy default / episodic / shadow).
        CompanionMemory companionMemory = CompanionMemory.get(this);
        LinearLayout engineCard = Ui.card(this);
        engineCard.addView(Ui.title(this, "長期記憶エンジン", 15));
        String modeLabel = switch (companionMemory.searchMode()) {
            case CompanionMemory.MODE_EPISODIC -> "新方式（episodic）";
            case CompanionMemory.MODE_SHADOW -> "併記比較（shadow）";
            default -> "従来方式（legacy）";
        };
        String engineLine = "検索方式: " + modeLabel + " · 状態: " + (companionMemory.isReady() ? "準備完了" : "準備中");
        String err = companionMemory.lastError();
        if (err != null && !err.isBlank()) engineLine += "\n" + err;
        if (CompanionMemory.MODE_SHADOW.equals(companionMemory.searchMode()))
            engineLine += "\n" + companionMemory.shadowSummary();
        Ui.spaced(engineCard, Ui.text(this, engineLine, 12, Ui.MUTED), 4);
        if (!query.isBlank()) {
            try {
                var result = companionMemory.search(query, ViewingSession.clean(store.text("workTitle", "")), "",
                        System.currentTimeMillis(), 5);
                if (result != null && !result.hits.isEmpty()) {
                    for (var hit : result.hits) {
                        String body = hit.record.text;
                        if (body.length() > 110) body = body.substring(0, 110) + "…";
                        Ui.spaced(engineCard, Ui.text(this, "・" + body, 13, Ui.TEXT), 4);
                    }
                } else if (result != null && result.abstained) {
                    Ui.spaced(engineCard, Ui.text(this, "関連する記憶は見つかりませんでした（推測で補いません）", 12, Ui.MUTED), 4);
                }
            } catch (RuntimeException ignored) {}
        }
        Ui.spaced(engineCard, Ui.pillButton(this, "検索方式を切り替える", Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> {
            String next = switch (companionMemory.searchMode()) {
                case CompanionMemory.MODE_LEGACY -> CompanionMemory.MODE_EPISODIC;
                case CompanionMemory.MODE_EPISODIC -> CompanionMemory.MODE_SHADOW;
                default -> CompanionMemory.MODE_LEGACY;
            };
            companionMemory.setSearchMode(next);
            showMemories(query);
        }), 8);
        Ui.spaced(root, engineCard, 10);

        List<String> shared = new ArrayList<>();
        store.prefs.getAll().forEach((key, value) -> {
            if (!key.startsWith("shared:") || !(value instanceof String raw)) return;
            var visits = SharedHistory.parse(raw);
            if (visits.count() > 0) shared.add(key.substring(7) + " · " + visits.count() + "回 · 最終 "
                    + java.text.DateFormat.getDateInstance().format(new java.util.Date(visits.last())));
        });
        if (!shared.isEmpty()) {
            LinearLayout relCard = Ui.card(this);
            relCard.addView(Ui.title(this, "アプリ別の共同時間", 15));
            Ui.spaced(relCard, Ui.text(this, String.join("\n", shared), 13, Ui.MUTED), 6);
            Ui.spaced(relCard, Ui.pillButton(this, "共同時間を消去", Ui.SURFACE_TINT, Ui.MUTED, 0, () -> {
                var edit = store.prefs.edit();
                store.prefs.getAll().keySet().stream().filter(key -> key.startsWith("shared:")).forEach(edit::remove);
                edit.apply();
                memories();
            }), 8);
            Ui.spaced(root, relCard, 12);
        }

        List<JSONObject> rows = store.rows("memory", 300);
        for (JSONObject row : rows) {
            if (!query.isBlank() && Rules.relevance(query, row.optString("body")) == 0 && !row.optString("body").contains(query)) continue;
            String modified = java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(row.optLong("updated")));
            boolean off = row.optLong("disabled") != 0;
            String title = (off ? "【無効】" : "") + KIND_LABELS[indexOf(KINDS, row.optString("kind"))] + " · " + modified;
            Ui.spaced(root, Ui.subtleRowButton(this, title + "\n" + row.optString("body"), () -> editMemory(row)), 8);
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
        dialogView.addView(Ui.text(this, "大切さ 1〜5", 13, Ui.MUTED));
        SeekBar importance = new SeekBar(this);
        importance.setMin(1);
        importance.setMax(5);
        importance.setProgress(row == null ? 3 : row.optInt("weight", 3));
        dialogView.addView(importance);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(row == null ? "新しい記憶" : "記憶の編集")
                .setView(dialogView).setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    String body = input.getText().toString().strip();
                    if (body.isBlank() || body.length() > 4000) { toast("1〜4000文字で入力してください"); return; }
                    try {
                        if (row == null) store.add(kind, body, "user", importance.getProgress());
                        else store.edit(row.optLong("id"), body, importance.getProgress());
                        if ("memories".equals(page)) memories(); else journal();
                    } catch (android.database.sqlite.SQLiteException error) { toast("同じ記憶が存在するか保存できませんでした"); }
                });
        if (row != null) {
            dialog.setNeutralButton("削除", (d, w) -> {
                String deleted = row.optString("body");
                store.delete(row.optLong("id"));
                if (MuseOverlay.active != null) MuseOverlay.active.memoryDeleted(deleted);
                if ("memories".equals(page)) memories(); else journal();
            });
            boolean off = row.optLong("disabled") != 0;
            var disable = new android.widget.CheckBox(this);
            disable.setText("この記憶を AI に渡さない（削除せず無効化）");
            disable.setTextColor(Ui.TEXT);
            disable.setChecked(off);
            disable.setOnCheckedChangeListener((view, value) -> store.setDisabled(row.optLong("id"), value));
            dialogView.addView(disable);
            dialog.setOnDismissListener(d -> { if ("memories".equals(page)) memories(); });
        }
        dialog.show();
    }

    private void document(String action, int code) {
        Intent intent = new Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json");
        if (code == EXPORT) intent.putExtra(Intent.EXTRA_TITLE, "engawa-memories.json");
        startActivityForResult(intent, code);
    }

    // ==================== DIARY & WORK MEMORIES ====================

    private Diary.Book diaryBook() {
        MuseOverlay overlay = MuseOverlay.active;
        return overlay != null && overlay.diaryBook() != null ? overlay.diaryBook() : new Diary.Book(store.narrative());
    }

    private void diaryPage(String query) {
        page = "diary";
        base("共同体験の日記", true);
        button("思い出に戻る", this::journal);

        LinearLayout topCard = Ui.card(this);
        topCard.addView(Ui.text(this, "一緒に過ごした記録から、東北イタコが日記を綴ります。訂正や削除はいつでも行えます。", 13, Ui.MUTED));
        Ui.spaced(topCard, Ui.pillButton(this, "今日の日記を書く", Ui.ACCENT, 0xFFFFFDF9, 0, () -> {
            if (CompanionData.writeToday(this) == null) toast("今日はまだ日記にできる記録がありません");
            diaryPage("");
        }), 10);
        EditText search = Ui.input(this, "日記を検索…", query);
        Ui.spaced(topCard, search, 10);
        Ui.spaced(topCard, Ui.pillButton(this, "検索", Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> diaryPage(search.getText().toString().strip())), 8);
        Ui.spaced(root, topCard, 10);

        Diary.Book book = diaryBook();
        List<Diary.Entry> entries = query.isEmpty() ? book.days(60) : book.search(query, 30);
        if (entries.isEmpty()) {
            Ui.spaced(root, Ui.text(this, query.isEmpty() ? "日記はまだありません" : "見つかりませんでした", 14, Ui.MUTED), 12);
        }
        for (Diary.Entry e : entries) {
            LinearLayout letter = Ui.stationeryCard(this);
            String tag = e.edited() ? " · 訂正済み" : "";
            letter.addView(Ui.title(this, e.date() + tag, 15));
            Ui.spaced(letter, Ui.text(this, e.preview(120), 14, Ui.TEXT), 6);
            letter.setOnClickListener(v -> diaryEntry(book, e));
            Ui.spaced(root, letter, 10);
        }
        if (query.isEmpty() && !entries.isEmpty()) {
            Ui.spaced(root, Ui.pillButton(this, "日記をすべて削除", Ui.SURFACE, Ui.DANGER, 0xFFE8B4BF, () -> new AlertDialog.Builder(this)
                    .setTitle("日記をすべて削除")
                    .setMessage("書いた日記をすべて削除します。物語記憶や記憶は残ります。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("削除", (d, w) -> { book.clear(); diaryPage(""); }).show()), 14);
        }
    }

    private void diaryEntry(Diary.Book book, Diary.Entry e) {
        EditText input = Ui.input(this, "日記", e.body());
        input.setMaxLines(14);
        LinearLayout view = Ui.column(this);
        Ui.padding(view, 16, 8);
        view.addView(input);
        new AlertDialog.Builder(this).setTitle(e.date()).setView(view).setNegativeButton("閉じる", null)
                .setPositiveButton("訂正を保存", (d, w) -> {
                    if (!book.edit(e.date(), input.getText().toString())) toast("1〜4000文字で入力してください");
                    diaryPage("");
                })
                .setNeutralButton("この日を削除", (d, w) -> { book.delete(e.date()); diaryPage(""); }).show();
    }

    private NarrativeMemory narrativeMemory() {
        MuseOverlay overlay = MuseOverlay.active;
        if (overlay != null && overlay.narrative() != null) return overlay.narrative();
        return new NarrativeMemory(store.narrative());
    }

    private void narrativeWorks() {
        page = "narrative";
        base("作品ごとの思い出", true);
        button("思い出に戻る", this::journal);
        NarrativeMemory memory = narrativeMemory();
        var works = new ArrayList<>(memory.works());
        if (works.isEmpty()) {
            LinearLayout empty = Ui.card(this);
            empty.addView(Ui.text(this, "まだ作品ごとの記録はありません。一緒に動画・ゲーム・読書を楽しんだ記録がここに並びます。", 14, Ui.MUTED));
            Ui.spaced(root, empty, 12);
        }
        for (StoryGraph g : works) {
            Bond.Experience x = memory.bond().experience(g.key);
            LinearLayout card = Ui.card(this);
            card.addView(Ui.title(this, g.title, 17));
            String meta = StoryGraph.describe(Math.max(0, g.frontier())) + " · 見た話 " + g.watchedEpisodes()
                    + (x == null ? "" : " · 一緒に " + x.sessions + "回");
            Ui.spaced(card, Ui.text(this, meta, 13, Ui.MUTED), 4);
            LinearLayout chips = Ui.row(this);
            TextView c1 = Ui.chip(this, "登場人物 " + g.entities().size(), Ui.ACCENT_SOFT, Ui.ACCENT);
            TextView c2 = Ui.chip(this, "出来事 " + g.events().size(), Ui.LAVENDER_SOFT, Ui.LAVENDER_TEXT);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = Ui.dp(this, 6);
            chips.addView(c1, lp);
            chips.addView(c2);
            Ui.spaced(card, chips, 8);
            card.setOnClickListener(v -> narrativeWork(memory, g));
            Ui.spaced(root, card, 10);
        }
    }

    private void narrativeWork(NarrativeMemory memory, StoryGraph g) {
        base(g.title, true);
        button("作品一覧に戻る", this::narrativeWorks);

        // Predictions & Revisions Card (予想・答え合わせ・考え直しの履歴)
        var predEntries = CompanionData.predictions(this, g.title, 400);
        LinearLayout predCard = Ui.card(this);
        predCard.addView(Ui.title(this, "予想と答え合わせ", 16));
        if (predEntries.isEmpty()) {
            Ui.spaced(predCard, Ui.text(this, "この作品の予想はまだありません。", 13, Ui.MUTED), 6);
        } else {
            var ids = new java.util.HashSet<Long>();
            for (var p : predEntries) ids.add(p.id());
            int shownCount = 0;
            for (var p : predEntries) {
                if (ids.contains(p.revisedBy()) || shownCount >= 4) continue;
                Ui.spaced(predCard, Ui.subtleRowButton(this, "【" + p.statusLabel() + "】 " + p.expect(), () -> openPredictionHistory(memory, g, p)), 6);
                shownCount++;
            }
        }
        Ui.spaced(predCard, Ui.pillButton(this, "予想・考え直しの履歴を見る", Ui.LAVENDER_SOFT, Ui.LAVENDER_TEXT, 0, () -> predictions(memory, g)), 10);
        Ui.spaced(root, predCard, 12);

        // Co-viewing summary (共同鑑賞した内容)
        LinearLayout digestCard = Ui.card(this);
        digestCard.addView(Ui.title(this, "共同鑑賞した内容", 16));
        boolean hasDigest = false;
        for (StoryGraph.Digest d : g.digests()) {
            if (d.level == 2) {
                Ui.spaced(digestCard, Ui.text(this, "第" + StoryGraph.episode(d.from) + "話：" + d.text, 13, Ui.TEXT), 6);
                hasDigest = true;
            }
        }
        if (!hasDigest) Ui.spaced(digestCard, Ui.text(this, "これまでの進行：" + StoryGraph.describe(Math.max(0, g.frontier())), 13, Ui.MUTED), 6);
        Ui.spaced(root, digestCard, 12);

        // Opinions (キャラクターの感想)
        LinearLayout opCard = Ui.card(this);
        opCard.addView(Ui.title(this, "感想", 16));
        boolean hasOpinion = false;
        for (StoryGraph.Event e : g.events()) {
            if (!"opinion".equals(e.kind)) continue;
            hasOpinion = true;
            String who = "user".equals(e.holder) ? "あなた" : store.text("name", CharacterProfile.ITAKO.name());
            Ui.spaced(opCard, Ui.subtleRowButton(this, who + "：" + e.text + "\n" + StoryGraph.describe(e.pos), () -> {
                memory.forgetEvent(g.key, e.id);
                new Diary.Book(store.narrative()).forgetEvent(g.key, e.text);
                narrativeWork(memory, g);
            }), 6);
        }
        if (!hasOpinion) Ui.spaced(opCard, Ui.text(this, "記録された感想はまだありません。", 13, Ui.MUTED), 6);
        Ui.spaced(root, opCard, 12);

        // Characters & Impressions (登場人物への印象)
        LinearLayout charCard = Ui.card(this);
        charCard.addView(Ui.title(this, "登場人物への印象", 16));
        boolean hasEnt = false;
        for (StoryGraph.Entity e : g.entities()) {
            if (e.disabled) continue;
            hasEnt = true;
            String im = g.hasImpression(e.id) ? "\n印象：" + NarrativeMemory.impression(g.impression(e.id)) : "";
            Ui.spaced(charCard, Ui.text(this, "・" + e.label() + im, 13, Ui.TEXT), 6);
        }
        if (!hasEnt) Ui.spaced(charCard, Ui.text(this, "まだ登場人物の記録はありません。", 13, Ui.MUTED), 6);
        Ui.spaced(root, charCard, 12);

        Ui.spaced(root, Ui.pillButton(this, "この作品の思い出を削除", Ui.SURFACE, Ui.DANGER, 0xFFE8B4BF, () -> new AlertDialog.Builder(this)
                .setTitle("作品の記憶を削除")
                .setMessage("人物・出来事・印象・感想・関連する共同体験の記憶を削除します。")
                .setNegativeButton("取消", null)
                .setPositiveButton("削除", (d, w) -> {
                    long forgottenAt = System.currentTimeMillis();
                    // PS-08/SRC-03: commit the durable work/entry tombstones and delete tagged rows FIRST, then
                    // remove the local work graph, so a failure/kill cannot leave the graph gone while memories
                    // remain with no deletion marker.
                    int removed;
                    try { removed = store.deleteWorkEntries(g.title, g.key).size(); }
                    catch (RuntimeException failed) { toast("作品の記憶を削除できませんでした"); return; }
                    try { memory.deleteWork(g.key); } catch (RuntimeException ignored) {}
                    CompanionMemory.get(this).forgetWork(g.title, forgottenAt);
                    CompanionMemory.get(this).forgetWork(g.key, forgottenAt);
                    try { EventTimeline.get(this).forgetWork(g.title); EventTimeline.get(this).forgetWork(g.key); } catch (RuntimeException ignored) {}
                    try { WorldModelSession.forgetStored(store, g.title); WorldModelSession.forgetStored(store, g.key); } catch (RuntimeException ignored) {}
                    AutonomyHost.forget(this, store, g.title);
                    AutonomyHost.forget(this, store, g.key);
                    if (MuseOverlay.active != null) MuseOverlay.active.refreshSettings();
                    toast("削除しました（共同体験 " + removed + " 件を含む）");
                    narrativeWorks();
                }).show()), 12);
    }

    private void predictions(NarrativeMemory memory, StoryGraph g) {
        base(g.title + " の予想", true);
        button("作品に戻る", () -> narrativeWork(memory, g));
        var entries = CompanionData.predictions(this, g.title, 400);
        if (entries.isEmpty()) label("この作品の予想はまだありません。");
        var ids = new java.util.HashSet<Long>();
        for (var p : entries) ids.add(p.id());
        for (var p : entries) {
            if (ids.contains(p.revisedBy())) continue;
            Ui.spaced(root, Ui.subtleRowButton(this, "【" + p.statusLabel() + "】 " + p.expect(),
                    () -> openPredictionHistory(memory, g, p)), 8);
        }
    }

    private void openPredictionHistory(NarrativeMemory memory, StoryGraph g, CompanionData.PredictionView p) {
        base("予想と考え直しの履歴", true);
        button("一覧に戻る", () -> predictions(memory, g));
        for (var step : CompanionData.predictionHistory(this, p.id())) {
            LinearLayout card = Ui.card(this);
            card.addView(Ui.chip(this, step.statusLabel() + " · " + step.position(),
                    "hit".equals(step.status()) ? Ui.SAGE_SOFT : "miss".equals(step.status()) ? Ui.DANGER_SOFT : Ui.LAVENDER_SOFT,
                    "hit".equals(step.status()) ? Ui.SAGE_TEXT : "miss".equals(step.status()) ? Ui.DANGER : Ui.LAVENDER_TEXT));
            Ui.spaced(card, Ui.text(this, step.expect(), 15, Ui.TEXT), 8);
            if (!step.basis().isBlank()) Ui.spaced(card, Ui.text(this, "根拠：" + step.basis(), 13, Ui.MUTED), 4);
            if (!step.evidence().isBlank()) Ui.spaced(card, Ui.text(this, "答え合わせ：" + step.evidence(), 13, Ui.WOOD), 4);
            Ui.spaced(root, card, 10);
        }
    }

    // ==================== AUDIO PLAYBACK, MODELS, FILES, TOOLS, DIAGNOSTICS ====================

    private void soundModels(LinearLayout expCard){
        Ui.spaced(expCard, Ui.pillButton(this, "YAMNet 音響モデル取得（4.1 MB）", Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> {
            if (SoundModel.yam(this).isFile()) { toast("導入済みです"); return; }
            if (store.flag("offline")) { toast("初回取得には通信が必要です"); return; }
            SoundModel.installYam(getApplicationContext());
        }), 8);
        Ui.spaced(expCard, Ui.pillButton(this, SoundModel.ready(this) ? "SenseVoice 導入済み" : "SenseVoice 取得（約240 MB）",
                Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> {
                    if (SoundModel.ready(this)) { toast("検証済みのモデルを利用できます"); return; }
                    if (store.flag("offline")) { toast("取得時のみ完全オフラインを解除してください"); return; }
                    new AlertDialog.Builder(this).setTitle("SenseVoice Small / FunASR")
                            .setMessage("Hugging Face から端末へ取得します。個人・非商用向け。モデル規約をご確認ください。")
                            .setNeutralButton("規約", (d, w) -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE"))))
                            .setPositiveButton("同意して取得", (d, w) -> SoundModel.install(getApplicationContext()))
                            .setNegativeButton("キャンセル", null).show();
                }), 8);
    }

    private void startPlayback() {
        if (MuseOverlay.active == null || !store.flag("observe") || ScreenAccess.active == null) {
            toast("常駐・画面参照・観察を有効にしてください");
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 71);
            return;
        }
        grantPlayback();
    }

    private void grantPlayback() {
        startActivityForResult(getSystemService(android.media.projection.MediaProjectionManager.class)
                .createScreenCaptureIntent(), 72);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 72) {
            if (result == RESULT_OK && data != null && store.flag("observe") && store.flag("audioContext") && MuseOverlay.active != null) {
                startForegroundService(new Intent(this, PlaybackService.class).putExtra("grant", data));
            }
            else toast("再生音なしで続けます");
            return;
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
            if (request == EXPORT) {
                try (var target = getContentResolver().openOutputStream(data.getData(), "wt")) {
                    target.write(store.exportMemories().getBytes(StandardCharsets.UTF_8));
                }
                toast("記憶を書き出しました");
            } else if (request == IMPORT) {
                try (var input = getContentResolver().openInputStream(data.getData())) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    for (int read; (read = input.read(buffer)) != -1; ) {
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

    private String sizeText(long bytes) { return android.text.format.Formatter.formatShortFileSize(this, bytes); }

    // ==================== TAB 4: API (read-only usage) ====================

    /** Read-only DeepSeek usage of one month, from the per-call records. All money is an estimate. */
    void apiUsage() {
        section("API", TAB_API);
        page = "api";
        LinearLayout body = Ui.column(this);
        root.addView(body);
        body.addView(Ui.text(this, "集計中…", 13, Ui.MUTED));
        java.time.YearMonth requested = usageMonth == null ? java.time.YearMonth.now() : usageMonth;
        new Thread(() -> {
            store.usageBaseline();
            List<java.time.YearMonth> months = store.usageMonths();
            java.time.YearMonth month = months.contains(requested) ? requested : months.get(0);
            var rows = store.usageRows(month.toString());
            var detail = ApiUsage.detail(rows, month);
            var summary = ApiUsage.summarize(month, rows, java.time.LocalDate.now(),
                    store.usageLegacy(), store.usageLogSince());
            runOnUiThread(() -> {
                if (!"api".equals(page) || body.getParent() != root) return;
                usageMonth = month;
                body.removeAllViews();
                renderUsage(body, summary, months, detail);
            });
        }, "usage-summary").start();
    }

    private void renderUsage(LinearLayout body, ApiUsage.Month m, List<java.time.YearMonth> months, ApiUsage.Detail detail) {
        boolean current = m.month().equals(java.time.YearMonth.now());
        // Month switcher: months are newest first.
        int at = months.indexOf(m.month());
        LinearLayout switcher = Ui.row(this);
        switcher.setGravity(Gravity.CENTER_VERTICAL);
        Button older = Ui.pillButton(this, "‹", Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> { usageMonth = months.get(at + 1); apiUsage(); });
        Button newer = Ui.pillButton(this, "›", Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> { usageMonth = months.get(at - 1); apiUsage(); });
        older.setEnabled(at + 1 < months.size());
        newer.setEnabled(at > 0);
        older.setContentDescription("前の月");
        newer.setContentDescription("次の月");
        older.setAlpha(older.isEnabled() ? 1 : .35f);
        newer.setAlpha(newer.isEnabled() ? 1 : .35f);
        TextView name = Ui.title(this, m.month().getYear() + "年" + m.month().getMonthValue() + "月", 17);
        name.setGravity(Gravity.CENTER);
        switcher.addView(older, new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 40)));
        switcher.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        switcher.addView(newer, new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 40)));
        Ui.spaced(body, switcher, 4);

        LinearLayout total = Ui.card(this);
        total.addView(Ui.text(this, current ? "今月の推定API費用" : "推定API費用", 13, Ui.MUTED));
        TextView amount = Ui.title(this, "約 " + ApiUsage.yen(m.totalYen()), 28);
        Ui.spaced(total, amount, 2);
        LinearLayout stats = Ui.row(this);
        if (current) {
            stats.addView(stat("今日", "約 " + ApiUsage.yen(m.todayYen())), new LinearLayout.LayoutParams(0, -2, 1));
            stats.addView(stat("月末の予測", m.projectionYen() == null ? "—" : "約 " + ApiUsage.yen(m.projectionYen())),
                    new LinearLayout.LayoutParams(0, -2, 1));
        }
        stats.addView(stat("呼び出し", m.calls() + " 回"), new LinearLayout.LayoutParams(0, -2, 1));
        Double rate = m.hitRate();
        stats.addView(stat("キャッシュヒット", rate == null ? "不明" : Math.round(rate * 100) + "%"), new LinearLayout.LayoutParams(0, -2, 1));
        Ui.spaced(total, stats, 12);
        Ui.spaced(body, total, 10);

        LinearLayout measured = Ui.card(this);
        measured.addView(Ui.title(this, "実測値と推計値", 15));
        LinearLayout tokens = Ui.row(this);
        tokens.addView(stat("入力トークン（実測）", detail.reported() == 0 ? "—" : String.format(java.util.Locale.ROOT, "%,d", detail.inputTokens())),
                new LinearLayout.LayoutParams(0, -2, 1));
        tokens.addView(stat("出力トークン（実測）", detail.reported() == 0 ? "—" : String.format(java.util.Locale.ROOT, "%,d", detail.outputTokens())),
                new LinearLayout.LayoutParams(0, -2, 1));
        Ui.spaced(measured, tokens, 8);
        LinearLayout extra = Ui.row(this);
        extra.addView(stat("画像処理（画面理解）", detail.imageCalls() + " 回"), new LinearLayout.LayoutParams(0, -2, 1));
        extra.addView(stat("キャッシュ利用（実測）", detail.cacheTotalTokens() <= 0 ? "不明"
                : detail.cacheHitTokens() + " / " + detail.cacheTotalTokens()), new LinearLayout.LayoutParams(0, -2, 1));
        Ui.spaced(measured, extra, 8);
        LinearLayout outcomes = Ui.row(this);
        outcomes.addView(stat("使用量報告あり", detail.reported() + " 回"), new LinearLayout.LayoutParams(0, -2, 1));
        outcomes.addView(stat("未報告・拒否", (detail.unreported() + detail.rejected()) + " 回"), new LinearLayout.LayoutParams(0, -2, 1));
        Ui.spaced(measured, outcomes, 8);
        Ui.spaced(body, measured, 10);

        LinearLayout daily = Ui.card(this);
        daily.addView(Ui.title(this, "日別の費用", 15));
        int today = current ? java.time.LocalDate.now().getDayOfMonth() - 1 : -1;
        Ui.spaced(daily, new UsageChart.Days(this, m.days(), today), 8);
        daily.getChildAt(daily.getChildCount() - 1).setLayoutParams(new LinearLayout.LayoutParams(-1, Ui.dp(this, 120)));
        Ui.spaced(body, daily, 10);

        LinearLayout purposes = Ui.card(this);
        purposes.addView(Ui.title(this, "用途別の割合", 15));
        double[] parts = ApiUsage.PURPOSES.stream().mapToDouble(p -> m.byPurpose().getOrDefault(p, 0.0)).toArray();
        double logged = java.util.Arrays.stream(parts).sum();
        View share = new UsageChart.Share(this, parts);
        Ui.spaced(purposes, share, 10);
        share.setLayoutParams(new LinearLayout.LayoutParams(-1, Ui.dp(this, 12)));
        for (int i = 0; i < parts.length; i++) {
            LinearLayout line = Ui.row(this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            View dot = new View(this);
            dot.setBackground(Ui.background(this, UsageChart.PURPOSE_COLORS[i], 5));
            line.addView(dot, new LinearLayout.LayoutParams(Ui.dp(this, 10), Ui.dp(this, 10)));
            TextView label = Ui.text(this, ApiUsage.label(ApiUsage.PURPOSES.get(i)), 13, Ui.TEXT);
            label.setPadding(Ui.dp(this, 8), 0, 0, 0);
            line.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            line.addView(Ui.text(this, logged <= 0 ? "—" : Math.round(parts[i] / logged * 100) + "%", 13, Ui.MUTED));
            Ui.spaced(purposes, line, 8);
        }
        Ui.spaced(body, purposes, 10);

        StringBuilder note = new StringBuilder("呼び出し回数・入力/出力トークン・キャッシュ利用は DeepSeek の応答で計測した実測値です。金額は推定です（DeepSeek の公表単価、1 USD = 150円）。公式の請求額とは異なります。");
        note.append("\n画像処理回数は画面・状況理解として送信した呼び出し回数です（画像フラグ別の保存はしていないため用途ベースの集計）。");
        note.append("\n開発用の DeepSeek 利用はアプリ内の集計に含まれません。");
        if (m.unknown() > 0) note.append("\n使用量が返らなかった ").append(m.unknown()).append(" 回は費用不明として金額に含めていません。");
        if (m.legacy() != null) note.append("\n記録開始前の今月分は合計のみで、日別・用途別には含みません。");
        TextView foot = Ui.text(this, note.toString(), 11, Ui.MUTED);
        Ui.spaced(body, foot, 12);
        Ui.spaced(body, new View(this), 16);
    }

    private LinearLayout stat(String label, String value) {
        LinearLayout box = Ui.column(this);
        box.addView(Ui.text(this, label, 11, Ui.MUTED));
        box.addView(Ui.text(this, value, 15, Ui.TEXT));
        return box;
    }

    // ==================== Retired on-device LLM files ====================

    private boolean retiredModelAsked;

    /** Asks once per launch while pre-0.6 model files remain, unless the user chose to keep them. */
    private void offerRetiredModelCleanup() {
        if (retiredModelAsked || store.flag("retiredModelKept")) return;
        retiredModelAsked = true;
        new Thread(() -> {
            long bytes = RetiredModels.size(RetiredModels.directory(getNoBackupFilesDir()));
            runOnUiThread(() -> {
                boolean switched = store.flag(SettingsMigration.KEY_RETIRED_MODEL);
                if (bytes <= 0) {
                    if (switched) store.prefs.edit().remove(SettingsMigration.KEY_RETIRED_MODEL).apply();
                    return;
                }
                if (!foreground || isFinishing()) { retiredModelAsked = false; return; }
                new AlertDialog.Builder(this).setTitle("端末内AIモデルを削除しますか？")
                        .setMessage((switched ? "端末内AI（Qwen）は廃止され、AI へ何も送らない「端末内のみ」に切り替えました。"
                                + "DeepSeek は自動では有効になりません。\n\n" : "端末内AI（Qwen）は廃止されました。\n\n")
                                + "ダウンロード済みのモデル " + sizeText(bytes) + " は使われません。会話・記憶・人格・キャラクター素材・設定は削除しません。")
                        .setPositiveButton("削除", (d, w) -> deleteRetiredModels())
                        .setNegativeButton("残す", (d, w) -> store.prefs.edit().putBoolean("retiredModelKept", true)
                                .remove(SettingsMigration.KEY_RETIRED_MODEL).apply())
                        .setOnCancelListener(d -> retiredModelAsked = true).show();
            });
        }, "retired-model-size").start();
    }

    private void confirmRetiredModelDeletion(long bytes) {
        new AlertDialog.Builder(this).setTitle("端末内AIモデルを削除しますか？")
                .setMessage("使われなくなったモデル " + sizeText(bytes) + " を削除します。会話・記憶・人格・キャラクター素材・設定は削除しません。")
                .setPositiveButton("削除", (d, w) -> deleteRetiredModels()).setNegativeButton("取消", null).show();
    }

    private void deleteRetiredModels() {
        new Thread(() -> {
            boolean done = RetiredModels.delete(RetiredModels.directory(getNoBackupFilesDir()));
            runOnUiThread(() -> {
                if (done) store.prefs.edit().remove(SettingsMigration.KEY_RETIRED_MODEL).remove("retiredModelKept").apply();
                toast(done ? "端末内AIモデルを削除しました" : "一部のファイルを削除できませんでした");
                if ("settings".equals(page)) settings();
            });
        }, "retired-model-delete").start();
    }

    private void logs() {
        page = "logs";
        base("観察・操作ログ", true);
        button("開発者向け設定に戻る", this::developerSettings);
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

    private void diagnostics() {
        base("デバッグ情報", true);
        button("開発者向け設定に戻る", this::developerSettings);
        Mood mood = LifeHost.mood(this);
        TextView moodValues = Ui.text(this, mood.summary(), 13, Ui.TEXT);
        root.addView(moodValues);
        try (var pack = getAssets().open("engawa/manifest-light.json")) {
            button("内蔵アニメーションを試す（16種）", () -> {
                String[] clips = {"pet", "win", "surprise", "sad", "interesting", "sleep", "tea", "read", "rest", "laugh", "music", "tense", "lose", "walk", "stretch", "idle_alive"};
                String[] titles = {"なでる", "勝利", "驚き", "悲しみ", "興味", "睡眠", "お茶", "読書", "休憩", "笑い", "音楽", "緊張", "敗北", "歩行", "伸び", "待機"};
                new AlertDialog.Builder(this).setItems(titles, (dialog, index) -> {
                    if (MuseOverlay.active == null || !MuseOverlay.active.previewClip(clips[index]))
                        toast("内蔵 WebP で常駐を開始し、会話パネルを閉じてください");
                }).show();
            });
        } catch (java.io.IOException absent) { /* Optional private artwork. */ }
        try (var pack = getAssets().open("engawa/expansion/manifest-expansion.json")) {
            button("追加の演技を試す（37種）", () -> {
                String[] clips = {"victory", "victory_comeback", "victory_double_jump", "laugh_shoulder", "laugh_hard", "angry", "angry_big", "frustrated", "head_shake", "sad", "cry", "moved", "emotional_silence", "startled", "scared_watch", "hide_peek", "trembling", "nervous", "curious_lean", "realization", "explain", "debate", "nod", "book_react", "book_sad", "dance", "dance_excited", "music_end", "head_bob", "walk_left", "sit_down", "stand_up", "look_around", "tea_hot", "pet_shy", "ticklish", "lifted"};
                String[] titles = {"勝利", "逆転勝利", "二段ジャンプ", "肩を揺らして笑う", "大笑い", "怒る", "激怒", "悔しがる", "首を振る", "悲しみ", "泣く", "感動", "余韻", "びっくり", "怖々見守る", "隠れてのぞく", "震える", "緊張", "身を乗り出す", "ひらめき", "解説", "意見を述べる", "うなずく", "本に夢中", "切ない読書", "ダンス", "大きく踊る", "余韻に浸る", "リズムをとる", "左歩き", "座る", "立つ", "見回す", "熱いお茶", "照れる", "くすぐったい", "持ち上げられる"};
                new AlertDialog.Builder(this).setItems(titles, (dialog, index) -> {
                    if (MuseOverlay.active == null || !MuseOverlay.active.previewClip("extra/" + clips[index]))
                        toast("内蔵 WebP で常駐を開始し、会話パネルを閉じてください");
                }).show();
            });
        } catch (java.io.IOException absent) { /* Optional expansion. */ }
        label("Android API " + android.os.Build.VERSION.SDK_INT);
        label("常駐 " + (MuseOverlay.active != null ? "起動中" : "停止"));
        var memory = new android.app.ActivityManager.MemoryInfo();
        getSystemService(android.app.ActivityManager.class).getMemoryInfo(memory);
        label("現在の空き RAM " + sizeText(memory.availMem) + " / " + sizeText(memory.totalMem));
        var processMemory = new android.os.Debug.MemoryInfo();
        android.os.Debug.getMemoryInfo(processMemory);
        label("Engawa 実使用 RAM（PSS） " + sizeText(processMemory.getTotalPss() * 1024L));
    }

    private void decisionTrace() {
        page = "trace";
        base("AI の判断トレース", true);
        button("開発者向け設定に戻る", this::developerSettings);
        MuseOverlay overlay = MuseOverlay.active;
        if (overlay == null) { label("常駐が停止しています。常駐を開始すると記録されます。"); return; }
        TextView now = Ui.text(this, overlay.debugReport(), 13, Ui.TEXT);
        now.setTextIsSelectable(true);
        root.addView(now);
        for (var entry : overlay.recentDecisions(40)) {
            TextView line = Ui.text(this, DecisionTrace.render(entry), 12, Ui.MUTED);
            line.setTextIsSelectable(true);
            Ui.spaced(root, line, 8);
        }
    }

    private void confirmDelete() {
        new AlertDialog.Builder(this).setTitle("アプリ内データを削除")
                .setMessage("会話、記憶、日記、ログ、API キー、設定、取り込んだ素材をすべて削除します。書き出した JSON は保存先に残ります。")
                .setNegativeButton("取消", null).setPositiveButton("削除", (d, w) -> performDeleteAll()).show();
    }

    /**
     * PS-04/PS-03: cancel overlay callbacks and mark the overlay wiped BEFORE the data wipe, then run each
     * destructive step independently (data first, then life state, packs, Keystore alias). A failure is reported
     * per step with a retry action; success is never reported unless every step completed.
     */
    private void performDeleteAll() {
        MuseOverlay overlay = MuseOverlay.active;
        if (overlay != null) { try { overlay.prepareForWipe(); } catch (RuntimeException ignored) {} }
        stopAll();
        AppWipe.Result result = AppWipe.execute(new AppWipe.Steps() {
            @Override public void clearData() { store.clearAll(); }
            @Override public void resetLife() { LifeHost.reset(); }
            @Override public void clearPacks() throws Exception { CharacterPack.clear(MainActivity.this); }
            @Override public void clearKeys() throws Exception { Keys.clear(); }
        });
        if (!result.complete()) {
            java.util.List<String> labels = new java.util.ArrayList<>();
            for (String step : result.failedSteps()) {
                labels.add(switch (step) {
                    case AppWipe.DATA -> "会話・記憶・設定";
                    case AppWipe.LIFE -> "生活状態";
                    case AppWipe.PACKS -> "キャラクター素材";
                    case AppWipe.KEYS -> "API キー";
                    default -> step;
                });
            }
            String message = "次の項目を削除できませんでした: " + String.join("、", labels)
                    + "。データは完全には削除されていません。再試行してください。";
            toast(message);
            new AlertDialog.Builder(this).setTitle("削除が完了しませんでした").setMessage(message)
                    .setPositiveButton("再試行", (d, w) -> performDeleteAll())
                    .setNegativeButton("閉じる", null).show();
            return;
        }
        home();
        toast("アプリ内データを削除しました");
    }

    @android.annotation.SuppressLint("ApplySharedPref") // Consent withdrawal must persist before wipe work proceeds.
    private void stopAll() {
        if (recognizer != null) recognizer.cancel();
        stopVoiceInput();
        // E2E-013: stopping must also turn the observation/audio consent flags off so settings, ScreenAccess and
        // PlaybackService stay consistent with the stopped state (the user re-enables them explicitly).
        // E2E-013 / PS-04: persist consent withdrawal synchronously before teardown/wipe work continues.
        store.prefs.edit().putBoolean("observe", false).putBoolean("audioContext", false).commit();
        PhoneTools.stop();
        Ai.cancelAll();
        starting=false; awaitingOverlay=false; waiting=0; stopService(new Intent(this, PlaybackService.class));
        stopService(new Intent(this, MuseOverlay.class));
        voice.stop();
        toast("常駐・観察・操作を停止しました");
    }

    /** E2E-005: mic probe runs only while push-to-talk speech recognition is listening. */
    private final Runnable micHold = new Runnable() {
        @Override public void run() {
            if (!MicInput.active()) return;
            if (MicInput.speech() && MuseOverlay.active != null) MuseOverlay.active.userSpeaking();
            ui.postDelayed(this, 500);
        }
    };

    private void startSpeech() {
        if (MuseOverlay.active != null) MuseOverlay.active.userSpeaking();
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
            toast("端末に音声入力サービスがありません");
            return;
        }
        if (recognizer != null) recognizer.destroy();
        stopVoiceInput();
        recognizer = onDevice ? SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
                : SpeechRecognizer.createSpeechRecognizer(this);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle values) { toast("話してください"); }
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float value) {}
            @Override public void onBufferReceived(byte[] data) {}
            @Override public void onEndOfSpeech() { stopVoiceInput(); }
            @Override public void onError(int error) { stopVoiceInput(); toast("音声を認識できませんでした (" + error + ")"); }
            @Override public void onPartialResults(Bundle result) {}
            @Override public void onEvent(int type, Bundle data) {}
            @Override public void onResults(Bundle values) {
                stopVoiceInput();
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
        MicInput.start(this);
        ui.removeCallbacks(micHold);
        ui.postDelayed(micHold, 500);
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        super.onRequestPermissionsResult(request, names, results);
        if(request==71){
            if(results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED && store.flag("audioContext"))startPlayback();
            else toast("再生音なしで続けます");
        }
        if (request == MIC && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startSpeech();
    }

    private void button(String title, Runnable action) { Ui.spaced(root, Ui.button(this, title, action), 8); }
    private void label(String value) {
        TextView view = Ui.text(this, value, 14, Ui.MUTED);
        Ui.padding(view, 0, 6);
        root.addView(view);
    }
    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }
}
