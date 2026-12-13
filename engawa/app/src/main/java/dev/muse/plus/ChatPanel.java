package dev.muse.plus;

import android.content.Context;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import org.json.JSONObject;
import java.util.Collections;
import java.util.List;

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
        status = Ui.text(context, label(), 13, Ui.MUTED);
        view.addView(status);
        scroll = new ScrollView(context);
        scroll.setFillViewport(false);
        conversation = Ui.column(context);
        scroll.addView(conversation);
        view.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        screen = new Switch(context);
        screen.setText("画面を参照");
        save = new Switch(context);
        save.setText("この会話を保存");
        save.setChecked(store.flag("history"));
        LinearLayout toggles = Ui.row(context);
        toggles.addView(screen, new LinearLayout.LayoutParams(0, -2, 1));
        toggles.addView(save, new LinearLayout.LayoutParams(0, -2, 1));
        view.addView(toggles);
        input = Ui.input(context, "メッセージ", "");
        input.setMaxLines(3);
        view.addView(input);
        LinearLayout controls = Ui.row(context);
        controls.addView(Ui.button(context, "送信", this::send));
        controls.addView(Ui.button(context, "音声入力", microphone));
        controls.addView(Ui.button(context, "読み上げ", () -> {
            if (!lastAnswer.isEmpty() && !voice.speak(lastAnswer, store.localAudioOnly(), () -> {})) {
                status.setText("端末の日本語音声を確認してください");
            }
        }));
        controls.addView(Ui.button(context, "停止", this::stop));
        view.addView(controls);
        List<JSONObject> saved = store.rows("chat", 16);
        Collections.reverse(saved);
        for (JSONObject row : saved) addLine(row.optString("source").startsWith("user:") ? "あなた" : name(), row.optString("body"));
    }
    private String name() { return store.text("name", CharacterProfile.ITAKO.name()); }
    private String label() {
        return switch (store.text("mode", "mock")) {
            case "mock" -> "モックモード";
            case "embedded" -> "内蔵 Qwen · 完全ローカル";
            case "local" -> "ローカル AI";
            case "auto" -> store.flag("offline") ? "ローカル限定" : "自動切替";
            default -> store.flag("offline") ? "ローカル限定" : "クラウド AI";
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
        TextView line = Ui.text(view.getContext(), speaker + "\n" + body, 15, Ui.TEXT);
        line.setTextIsSelectable(true);
        line.setBackground(Ui.background(view.getContext(), Ui.SURFACE, 14));
        Ui.padding(line, 13, 10);
        Ui.spaced(conversation, line, 8);
        if (conversation.getChildCount() > 40) conversation.removeViewAt(0);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        return line;
    }
    private java.util.function.BiConsumer<String,Boolean> response;
    void quick(String message, java.util.function.BiConsumer<String,Boolean> callback){
        response=callback;
        screen.setChecked(false);
        setInput(message);
        send();
    }
    private void reply(String text,boolean ok){
        var callback=response;
        response=null;
        if(callback!=null)callback.accept(text,ok);
    }
    static String reaction(String answer){
        if(answer.matches("(?s).*(悲しい|つらい|残念).*"))return "sad";
        if(answer.matches("(?s).*(驚|びっくり|まさか).*"))return "surprise";
        if(answer.matches("(?s).*(ふふ|面白い|笑っ).*"))return "funny";
        if(answer.matches("(?s).*(やった|嬉し|おめでとう).*"))return "win";
        return "interesting";
    }
    private void send() {
        String message = draft().strip();
        if (message.isEmpty()) return;
        if (message.length() > 4000) { status.setText("メッセージは4000文字までです"); return; }
        stop();
        if(MuseOverlay.active!=null){MuseOverlay.active.userSpeaking();MuseOverlay.active.userText(message);}
        int attempt = generation;
        if (!screen.isChecked()) { request(message, null, attempt); return; }
        ScreenAccess access = ScreenAccess.active;
        if (access == null) { status.setText("設定から画面参照サービスを有効にしてください"); return; }
        status.setText("画面を取得中");
        String mode = store.text("mode", "mock");
        boolean vision = switch (mode) {
            case "embedded" -> store.flag("embeddedVision");
            case "local" -> store.flag("localVision");
            case "cloud" -> store.flag("offline") ? store.flag("localVision")
                    : store.flag("shareContext") && store.flag("cloudVision")
                    && !store.text("provider", "openai").equals("deepseek") || Ai.localVisionForDeepSeek(store);
            case "auto" -> store.flag("localVision");
            default -> false;
        };
        access.capture(vision, frame -> {
            if (attempt == generation) request(message, frame, attempt);
        }, error -> { if (attempt == generation) status.setText(error); });
    }
    private void request(String message, ScreenAccess.Frame frame, int attempt) {
        String previous = session.isEmpty() ? ContextData.recent(store) : String.join("\n", session);
        String query = frame == null ? message : frame.app() + " " + message + " " + frame.text();
        String related = ContextData.memories(store, query) + ContextData.diary(store, message);
        boolean remember = save.isChecked();
        setInput("");
        addLine("あなた", message);
        pending = addLine(name(), "思考中…");
        status.setText(label() + " · 思考中");
        job = Ai.run(store, new Ai.Request("chat", message, frame == null ? "" : frame.text(),
                previous + "\n" + related, frame == null ? "" : frame.image()),
                partial -> {
                    if (attempt != generation) return;
                    pending.setText(name() + "\n" + partial);
                    scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
                }, answer -> {
                    if (attempt != generation) return;
                    pending.setText(name() + "\n" + answer);
                    pending = null;
                    lastAnswer = answer;
                    reply(answer,true);
                    rememberForSession("あなた", message);
                    rememberForSession(name(), answer);
                    status.setText(label());
                    if (remember) {
                        if(view.getContext() instanceof MuseOverlay overlay)overlay.sharedComment(message);
                        store.add("chat", message, "user", 2);
                        store.add("chat", frame == null ? answer : "画面を参照した回答（本文は保存しません）", "assistant", 2);
                    }
                    if (remember && frame == null && store.flag("extract") && !store.text("mode", "mock").equals("mock")) {
                        extract(message, answer, attempt);
                    }
                }, error -> {
                    if (attempt != generation) return;
                    pending.setText(name() + "\n" + error);
                    reply(error,false);
                    pending = null;
                    if (draft().isBlank()) setInput(message);
                    status.setText(label());
                });
    }
    private void extract(String user, String answer, int attempt) {
        String content = user + "\n" + answer;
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
