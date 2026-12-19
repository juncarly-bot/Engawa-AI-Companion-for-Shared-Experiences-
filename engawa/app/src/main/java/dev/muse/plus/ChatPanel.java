package dev.muse.plus;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/** Warm storybook conversation log and expanded chat panel shared by Veranda and Overlay. */
final class ChatPanel {
    final LinearLayout view;
    private final Store store;
    private final EditText input;
    private final TextView status;
    private final LinearLayout conversation;
    private final ScrollView scroll;
    private final Switch screen;
    private final Switch save;
    private final SpeechOutput voice;
    private Ai.Job job;
    private int generation;
    private TextView pending;
    private String lastAnswer = "";
    private final java.util.ArrayDeque<String> session = new java.util.ArrayDeque<>();

    ChatPanel(Context context, SpeechOutput voice, Runnable microphone) {
        this.voice = voice;
        store = Store.get(context);
        view = Ui.column(context);
        view.setBackgroundColor(Ui.BG);
        Ui.padding(view, 12, 8);

        status = Ui.text(context, label(), 12, Ui.MUTED);
        Ui.padding(status, 4, 4);
        view.addView(status);

        scroll = new ScrollView(context);
        scroll.setFillViewport(false);
        conversation = Ui.column(context);
        Ui.padding(conversation, 2, 6);
        scroll.addView(conversation);
        view.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        screen = new Switch(context);
        screen.setText("画面を見る");
        screen.setTextSize(13);
        screen.setTextColor(Ui.TEXT);
        save = new Switch(context);
        save.setText("会話を残す");
        save.setTextSize(13);
        save.setTextColor(Ui.TEXT);
        save.setChecked(store.flag("history"));
        LinearLayout toggles = Ui.row(context);
        Ui.padding(toggles, 4, 4);
        toggles.addView(screen, new LinearLayout.LayoutParams(0, -2, 1));
        toggles.addView(save, new LinearLayout.LayoutParams(0, -2, 1));
        view.addView(toggles);

        input = Ui.input(context, "メッセージを書く…", "");
        input.setMaxLines(3);
        Ui.spaced(view, input, 4);

        LinearLayout controls = Ui.row(context);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        var sendBtn = Ui.pillButton(context, "送信", Ui.ACCENT, 0xFFFFFDF9, 0, this::send);
        var micBtn = Ui.pillButton(context, "音声", Ui.SURFACE, Ui.WOOD, Ui.BORDER, microphone);
        var speakBtn = Ui.pillButton(context, "読む", Ui.SURFACE, Ui.WOOD, Ui.BORDER, () -> {
            if (!lastAnswer.isEmpty() && !voice.speak(lastAnswer, store.localAudioOnly(), () -> {})) {
                status.setText("端末の日本語音声を確認してください");
            }
        });
        var stopBtn = Ui.pillButton(context, "停止", Ui.SURFACE_TINT, Ui.MUTED, 0, this::stop);
        for (var b : new android.widget.Button[]{sendBtn, micBtn, speakBtn, stopBtn}) {
            b.setTextSize(13);
            Ui.padding(b, 10, 6);
            var lp = new LinearLayout.LayoutParams(0, Ui.dp(context, 42), 1);
            lp.setMargins(Ui.dp(context, 3), 0, Ui.dp(context, 3), 0);
            controls.addView(b, lp);
        }
        Ui.spaced(view, controls, 8);

        List<JSONObject> saved = store.rows("chat", 16);
        Collections.reverse(saved);
        for (JSONObject row : saved) {
            addLine(row.optString("source").startsWith("user:") ? "あなた" : name(), row.optString("body"));
        }
    }

    private String name() { return store.text("name", CharacterProfile.ITAKO.name()); }

    private String label() {
        return switch (store.text("mode", Ai.DEFAULT_MODE)) {
            case "mock" -> "お試しモード";
            case "device" -> "端末内のみ";
            case "local" -> "ローカル AI";
            case "auto" -> store.flag("offline") ? "端末内のみ" : "自動切替";
            default -> store.flag("offline") ? "端末内のみ" : "クラウド AI";
        };
    }

    void setInput(String text) { input.setText(text); input.setSelection(input.length()); }
    String draft() { return input.getText().toString(); }

    void stop() {
        generation++;
        if (job != null) job.cancel();
        job = null;
        voice.stop();
        if (pending != null) {
            conversation.removeView(pending);
            pending = null;
        }
        status.setText(label());
    }

    void showSuggestion(String text, boolean alreadySaved) {
        if (!alreadySaved) addLine(name(), text);
        lastAnswer = text;
        rememberForSession(name(), text);
    }

    private void rememberForSession(String speaker, String value) {
        session.addLast(speaker + ": " + value.substring(0, Math.min(500, value.length())));
        if (session.size() > 8) session.removeFirst();
    }

    private TextView addLine(String speaker, String body) {
        Context c = view.getContext();
        boolean isUser = "あなた".equals(speaker);
        TextView line = Ui.text(c, speaker + "\n" + body, 14, Ui.TEXT);
        line.setTextIsSelectable(true);
        line.setBackground(isUser
                ? Ui.outlined(c, Ui.ACCENT_SOFT, 0xFFF3CED9, 18)
                : Ui.outlined(c, Ui.SURFACE, Ui.BORDER, 18));
        Ui.padding(line, 14, 10);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(c, 8);
        lp.leftMargin = Ui.dp(c, isUser ? 28 : 0);
        lp.rightMargin = Ui.dp(c, isUser ? 0 : 28);
        conversation.addView(line, lp);
        if (conversation.getChildCount() > 40) conversation.removeViewAt(0);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        return line;
    }

    private java.util.function.BiConsumer<String, Boolean> response;

    void quick(String message, java.util.function.BiConsumer<String, Boolean> callback) {
        response = callback;
        screen.setChecked(view.getContext() instanceof MuseOverlay && store.flag("observe")
                && message.matches("(?s).*(この画面|今の画面|画面を見て|この動画|この問題|この式|このページ|ここに書いて).*"));
        setInput(message);
        send();
    }

    private void reply(String text, boolean ok) {
        var callback = response;
        response = null;
        if (callback != null) callback.accept(text, ok);
    }

    static String reaction(String answer) {
        return Together.expression(answer);
    }

    private void send() {
        String message = draft().strip();
        if (message.isEmpty()) return;
        if (message.length() > 4000) { status.setText("メッセージは4000文字までです"); return; }
        stop();
        try { store.adaptation().observeUserMessage(message, System.currentTimeMillis()); } catch (RuntimeException ignored) {}
        if (MuseOverlay.active != null) { MuseOverlay.active.userSpeaking(); MuseOverlay.active.userText(message); }
        int attempt = generation;
        PhoneRequest action=PhoneRequest.parse(message);
        if(action!=null){
            setInput("");
            addLine("あなた",message);
            status.setText("操作を確認中…");
            PhoneTools.conversation(view.getContext(),action,result->{
                if(attempt!=generation)return;
                addLine(name(),result);
                status.setText(label());
                reply(result,true);
            });
            return;
        }
        if (!screen.isChecked()) { request(message, null, attempt); return; }
        ScreenAccess access = ScreenAccess.active;
        if (access == null) { status.setText("ユーザー補助で Engawa をオンにしてください"); reply(status.getText().toString(),false); return; }
        status.setText("画面を確認中…");
        String mode = store.text("mode", Ai.DEFAULT_MODE);
        boolean vision = switch (mode) {
            case "local" -> store.flag("localVision");
            case "cloud" -> store.flag("offline") ? store.flag("localVision")
                    : Ai.cloudImage(store);
            case "auto" -> store.flag("localVision");
            default -> false;
        };
        view.getContext().getMainExecutor().execute(()->capture(access,vision,message,attempt,0));
    }
    private void capture(ScreenAccess access,boolean vision,String message,int attempt,int tries){
        if(attempt!=generation)return;
        if(access!=ScreenAccess.active || response!=null && !store.flag("observe")){reply("画面参照を停止しました",false);return;}
        access.capture(vision, frame -> {
            if (attempt == generation) request(message, frame, attempt);
        }, error -> {
            if(attempt!=generation)return;
            if(tries<2 && (error.contains("間隔")||error.contains("観察できる")))
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(()->capture(access,vision,message,attempt,tries+1),650);
            else { status.setText(error); reply(error,false); }
        });
    }

    private void request(String message, ScreenAccess.Frame frame, int attempt) {
        String moment = LifeHost.userTurn(view.getContext(), message);
        String previous = session.isEmpty() ? ContextData.recent(store) : String.join("\n", session);
        String query = frame == null ? message : frame.app() + " " + message + " " + frame.text();
        String related = ContextData.memories(store, query);
        String diary = ContextData.diary(store, message);
        String relation = "";
        try { relation = CompanionMemory.get(store.context()).relationshipSummary(); } catch (RuntimeException ignored) {}
        // Phase 5 / Stage 7: shared event timeline context and switchable v4 event judgement (legacy/shadow/v4).
        String eventContext = "", v4Candidate = "";
        try {
            long nowMs = android.os.SystemClock.uptimeMillis();
            EventTimeline timeline = EventTimeline.get(store.context());
            eventContext = timeline.promptContext(nowMs, Long.MAX_VALUE, 8);
            String work = ViewingSession.clean(store.text("workTitle", ""));
            var judged = JudgementV4Gate.evaluate(store, message, nowMs, Long.MAX_VALUE, work, "");
            if (judged != null && judged.fromV4() && judged.answer() != null && !judged.answer().isBlank())
                v4Candidate = "\n[共通イベント根拠の端末内回答候補]\n" + judged.answer();
        } catch (RuntimeException ignored) {}
        String adaptationHint = "";
        try { adaptationHint = store.adaptation().toneHint(); } catch (RuntimeException ignored) {}
        String context = moment + previous + (relation.isBlank() ? "" : "\n[記憶の関係]\n" + relation)
                + "\n" + diary + related
                + (eventContext.isBlank() ? "" : "\n[共通イベント]\n" + eventContext) + v4Candidate
                + (adaptationHint.isBlank() ? "" : "\n[接し方の好み（ユーザー設定・端末内学習）]\n" + adaptationHint);
        boolean remember = save.isChecked();
        if (remember) try {
            var memory = CompanionMemory.get(store.context());
            String work = ViewingSession.clean(store.text("workTitle", ""));
            memory.observeTurn("user", message, System.currentTimeMillis(), work, "");
            memory.remember("EPISODIC", message, dev.engawa.episodic.MemoryRecord.Provenance.USER_STATED, work, "", "",
                    60, 100, "", "", 0, System.currentTimeMillis(), "chat:" + System.currentTimeMillis());
        } catch (RuntimeException ignored) {}
        setInput("");
        addLine("あなた", message);
        pending = addLine(name(), "考え中…");
        status.setText(label() + " · 考え中");
        job = Ai.run(store, new Ai.Request("chat", message, frame == null ? "" : frame.text(),
                        context, frame == null ? "" : frame.image()),
                partial -> {
                    if (attempt != generation) return;
                    pending.setText(name() + "\n" + partial);
                    scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
                }, answer -> {
                    if (attempt != generation) return;
                    // Phase 10: strip canned prefixes and replace hard dependency wording; keep the chat natural.
                    if (store.prefs.getBoolean("personalityLabChatGuard", true)) answer = PersonalityLayer.guardChatAnswer(answer);
                    pending.setText(name() + "\n" + answer);
                    pending = null;
                    lastAnswer = answer;
                    reply(answer, true);
                    if (MuseOverlay.active != null) MuseOverlay.active.assistantReplied(answer);
                    if (remember) try {
                        CompanionMemory.get(store.context()).observeTurn("assistant", answer,
                                System.currentTimeMillis(), ViewingSession.clean(store.text("workTitle", "")), "");
                    } catch (RuntimeException ignored) {}
                    rememberForSession("あなた", message);
                    rememberForSession(name(), answer);
                    status.setText(label());
                    if (remember) {
                        if (view.getContext() instanceof MuseOverlay overlay) overlay.sharedComment(message);
                        store.add("chat", message, "user", 2);
                        store.add("chat", frame == null ? answer : "画面を参照した回答（本文は保存しません）", "assistant", 2);
                    }
                    if (remember && frame == null && store.flag("extract") && !store.text("mode", Ai.DEFAULT_MODE).equals("mock") && Ai.generative(store)) {
                        extract(message, answer, attempt);
                    }
                }, error -> {
                    if (attempt != generation) return;
                    pending.setText(name() + "\n" + error);
                    reply(error, false);
                    pending = null;
                    if (draft().isBlank()) setInput(message);
                    status.setText(label());
                });
    }

    private void extract(String user, String answer, int attempt) {
        String content = Rules.redact(user + "\n" + answer);
        job = Ai.run(store, new Ai.Request("memory", content.substring(0, Math.min(content.length(), 4500)), "", "", ""),
                ignored -> {}, raw -> {
                    if (attempt != generation || !store.flag("extract")) return;
                    try {
                        JSONObject memory = new JSONObject(raw);
                        String kind = memory.optString("kind");
                        if (Rules.MEMORY_KINDS.contains(kind) && !memory.optString("body").isBlank()) {
                            store.add(kind, memory.getString("body"), "ai", memory.optInt("weight", 3));
                        }
                    } catch (Exception ignored) { status.setText("記憶候補の形式が不正でした"); }
                }, error -> status.setText("記憶候補を作成できませんでした"));
    }
}
