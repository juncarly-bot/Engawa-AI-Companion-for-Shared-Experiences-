package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Working memory for the companion: fuses screen, playback audio, user speech and conversation signals
 * into one situation. Pure Java and single-threaded (main looper) so it can be replayed in JVM tests.
 * All timestamps share one monotonic clock (SystemClock.uptimeMillis on Android).
 */
final class ContextEngine {
    static final long WINDOW_MS = 10 * 60 * 1000L;
    private static final int CAPACITY = 48;
    static final long USER_HOLD_MS = 12000, DIALOGUE_HOLD_MS = 3500, TENSE_HOLD_MS = 4000;

    record Item(String text, boolean observed, int confidence) {}

    record Situation(long at, String app, String activity, int activityConfidence, boolean activityManual,
                     List<SceneEvent> fresh, int importance, int novelty, boolean userSpeaking,
                     boolean mediaDialogue, boolean tense, boolean audioVisual, long sinceUtterance,
                     long sinceChange, long sinceConsult, int recentUtterances, Map<String, String> sensors,
                     List<Item> items) {
        boolean has(SceneEvent.Kind kind) { return fresh.stream().anyMatch(e -> e.kind() == kind); }

        boolean focusActivity() {
            return "ゲーム".equals(activity) || "動画".equals(activity) || "勉強".equals(activity) || "読書".equals(activity);
        }

        /** Bounded block for the model. Audio-derived items are omitted unless the user allowed sharing them. */
        String prompt(boolean includeAudio) {
            StringBuilder observed = new StringBuilder(), inferred = new StringBuilder();
            for (Item item : items) {
                if (!includeAudio && item.text().startsWith("音:")) continue;
                StringBuilder target = item.observed() ? observed : inferred;
                if (target.length() > 260) continue;
                if (target.length() > 0) target.append("; ");
                target.append(item.text());
                if (!item.observed()) target.append("（確信度").append(item.confidence()).append("）");
            }
            StringBuilder out = new StringBuilder("端末内の状況判定（観測と推測を区別。推測は断定しない）\n観測: ")
                    .append(observed.length() == 0 ? "なし" : observed);
            if (inferred.length() > 0) out.append("\n推測: ").append(inferred);
            List<String> missing = new ArrayList<>();
            sensors.forEach((name, state) -> {
                if (!state.startsWith("利用可") && !state.equals("未使用")) missing.add(name + "（" + state + "）");
            });
            if (!missing.isEmpty()) out.append("\n使えない情報源: ").append(String.join("、", missing)).append("。その情報は不明として扱う");
            return out.toString();
        }

        String debug() {
            StringBuilder out = new StringBuilder();
            out.append("アプリ ").append(app.isEmpty() ? "-" : app)
                    .append(" / 活動 ").append(activity).append(activityManual ? "（手動）" : "（推定" + activityConfidence + "）")
                    .append("\n重要度 ").append(importance).append(" / 新規性 ").append(novelty)
                    .append(" / 最後の変化 ").append(sinceChange < 0 ? "-" : sinceChange / 1000 + "秒前")
                    .append(" / 前回の発言 ").append(sinceUtterance < 0 ? "-" : sinceUtterance / 1000 + "秒前")
                    .append(" / 10分間の発言 ").append(recentUtterances).append("回")
                    .append("\n利用者の発話中 ").append(userSpeaking ? "はい" : "いいえ")
                    .append(" / 再生音の会話 ").append(mediaDialogue ? "あり" : "なし")
                    .append(" / 緊迫 ").append(tense ? "あり" : "なし")
                    .append(audioVisual ? " / 画面と音の同時変化" : "")
                    .append("\n新しい出来事 ");
            if (fresh.isEmpty()) out.append("なし");
            for (SceneEvent event : fresh) out.append("\n ・").append(event.kind()).append(" ").append(event.describe())
                    .append(" 重要度").append(event.importance());
            out.append("\n情報源 ");
            sensors.forEach((name, state) -> out.append(name).append("=").append(state).append(" "));
            return out.toString().strip();
        }
    }

    private final EventDetector detector = new EventDetector();
    private final ArrayDeque<SceneEvent> working = new ArrayDeque<>();
    private final ArrayDeque<Long> utterances = new ArrayDeque<>();
    private final Map<String, String> sensors = new LinkedHashMap<>();
    private final Map<String, Long> seen = new HashMap<>();
    private String app = "";
    private String activity = "自動";
    private int activityConfidence;
    private boolean activityManual;
    private long activityAt = Long.MIN_VALUE;
    private long consumedAt = Long.MIN_VALUE;
    private long userUntil = Long.MIN_VALUE, dialogueUntil = Long.MIN_VALUE, tenseUntil = Long.MIN_VALUE;
    private long lastChange = Long.MIN_VALUE, lastUtterance = Long.MIN_VALUE, lastConsult = Long.MIN_VALUE;

    ContextEngine() {
        sensors.put("画面", "未接続");
        sensors.put("再生音", "未使用");
        sensors.put("再生音の認識", "未使用");
        sensors.put("マイク", "未使用");
    }

    /** Clears scene evidence when the app or permission changes. Utterance pacing survives app switches. */
    void reset() {
        detector.reset();
        working.clear();
        sensors.replaceAll((name,value)->name.equals("画面")?"未接続":"未使用");
        seen.clear();
        app = "";
        consumedAt = Long.MIN_VALUE;
        dialogueUntil = tenseUntil = Long.MIN_VALUE;
        lastChange = Long.MIN_VALUE;
        if (!activityManual) { activity = "自動"; activityConfidence = 0; }
    }

    void sensor(String name, boolean available, String detail) {
        String reason = detail == null || detail.isBlank() ? "" : detail.substring(0, Math.min(detail.length(), 40));
        sensors.put(name, available ? "利用可" : reason.isEmpty() ? "利用不可" : reason);
    }

    void bind(String nextApp) {
        if (nextApp != null && !nextApp.equals(app)) {
            reset();
            app = nextApp;
        }
    }

    List<SceneEvent> frame(long at, String nextApp, String text, long hash) {
        bind(nextApp);
        sensor("画面", true, "");
        List<SceneEvent> events = detector.frame(at, nextApp, text, hash);
        for (SceneEvent event : events) {
            if (event.kind() != SceneEvent.Kind.STATIC) { lastChange = at; add(event); }
        }
        return events;
    }

    List<SceneEvent> sound(long at, String label, boolean busy, boolean salient) {
        sensor("再生音", true, "");
        if (salient) tenseUntil = Math.max(tenseUntil, at + TENSE_HOLD_MS);
        List<SceneEvent> events = detector.sound(at, label, busy, salient);
        events.forEach(this::add);
        return events;
    }

    List<SceneEvent> words(long at, long receivedAt, String transcript, String event) {
        sensor("再生音の認識", true, "");
        List<SceneEvent> events = detector.words(at, transcript, event);
        for (SceneEvent item : events) {
            if (item.kind() == SceneEvent.Kind.MEDIA_DIALOGUE) dialogueUntil = Math.max(dialogueUntil, Math.max(at, receivedAt) + DIALOGUE_HOLD_MS);
            add(item);
        }
        return events;
    }

    void acoustic(long at,List<AcousticEvents.Hit> hits){
        sensor("YAMNet",hits!=null,"分類失敗");
        if(hits==null)return;
        for(var hit:hits){
            if(hit.category().equals("会話"))dialogueUntil=Math.max(dialogueUntil,at+DIALOGUE_HOLD_MS);
            if(hit.duration()>1600)continue; // one onset per continuous label
            switch(hit.category()){
                case "警報音","爆発音" -> {
                    tenseUntil=Math.max(tenseUntil,at+TENSE_HOLD_MS);
                    add(new SceneEvent(at,SceneEvent.Kind.AUDIO_EVENT,hit.category()+"候補",30,40,false));
                }
                default -> detector.words(at,"",hit.category()).forEach(this::add);
            }
        }
    }

    void userSpeech(long at) {
        userUntil = Math.max(userUntil, at + USER_HOLD_MS);
        sensor("マイク", true, "");
        add(new SceneEvent(at, SceneEvent.Kind.USER_SPEECH, "利用者が話し始めた", 0, 100, true));
    }

    void userChat(long at) {
        userUntil = Math.max(userUntil, at + USER_HOLD_MS);
        add(new SceneEvent(at, SceneEvent.Kind.USER_CHAT, "利用者が会話した", 0, 100, true));
    }

    /** Manual modes are facts set by the user. Automatic proposals expire after 90 seconds. */
    void activity(String mode, int confidence, boolean manual, long at) {
        activity = mode == null || mode.isBlank() ? "自動" : mode;
        activityConfidence = manual ? 100 : Math.max(0, Math.min(100, confidence));
        activityManual = manual && !"自動".equals(activity);
        activityAt = at;
    }

    void clearManual() {
        if (!activityManual) return;
        activityManual = false;
        activity = "自動";
        activityConfidence = 0;
    }

    /** A model call was made for the current evidence. */
    void consulted(long at) { lastConsult = at; }

    void spoke(long at) {
        lastUtterance = at;
        utterances.addLast(at);
        while (utterances.size() > 32) utterances.removeFirst();
    }

    boolean userSpeaking(long now) { return now < userUntil; }
    boolean mediaDialogue(long now) { return now < dialogueUntil; }
    boolean tense(long now) { return now < tenseUntil; }

    int utterancesWithin(long now, long window) {
        int count = 0;
        for (long at : utterances) if (at <= now && now - at <= window) count++;
        return count;
    }

    /** Marks the current evidence as used by a decision so that the next decision only sees new events. */
    void consumed(long at) {
        consumedAt = at;
        for (SceneEvent event : working) if (event.at() <= at) seen.put(event.fingerprint(), event.at());
    }

    Situation snapshot(long now) {
        prune(now);
        List<SceneEvent> fresh = new ArrayList<>();
        for (SceneEvent event : working) if (event.at() > consumedAt && event.at() <= now) fresh.add(event);
        int importance = 0, novel = 0, counted = 0;
        boolean visual = false, sound = false;
        for (SceneEvent event : fresh) {
            if (event.kind() == SceneEvent.Kind.USER_SPEECH || event.kind() == SceneEvent.Kind.USER_CHAT) continue;
            counted++;
            Long before = seen.get(event.fingerprint());
            boolean isNew = before == null || now - before > WINDOW_MS;
            if (isNew) novel++;
            int weight = isNew ? event.importance() : event.importance() / 2;
            // Pictures and subtitles change all the time in a video; only stronger cues stand out.
            if ((event.kind() == SceneEvent.Kind.SCENE_CHANGE || event.kind() == SceneEvent.Kind.TEXT_CHANGE
                    || event.kind() == SceneEvent.Kind.NUMBER_CHANGE)
                    && "動画".equals(currentActivity(now))) weight /= 2;
            importance = Math.max(importance, weight);
            if (event.visual() && event.importance() >= 25) visual = true;
            if (event.kind() == SceneEvent.Kind.AUDIO_SPIKE || event.kind() == SceneEvent.Kind.AUDIO_EVENT) sound = true;
        }
        boolean audioVisual = visual && sound && coincide(fresh);
        if (audioVisual) importance = Math.min(100, importance + 15);
        if (counted > 2) importance = Math.min(100, importance + Math.min(10, (counted - 2) * 3));
        int novelty = counted == 0 ? 0 : 100 * novel / counted;
        String mode = currentActivity(now);
        int confidence = activityManual ? 100 : "自動".equals(mode) ? 0 : activityConfidence;
        return new Situation(now, app, mode, confidence, activityManual, List.copyOf(fresh), importance, novelty,
                userSpeaking(now), mediaDialogue(now), tense(now), audioVisual,
                lastUtterance == Long.MIN_VALUE ? -1 : now - lastUtterance,
                lastChange == Long.MIN_VALUE ? -1 : now - lastChange,
                lastConsult == Long.MIN_VALUE ? -1 : now - lastConsult, utterancesWithin(now, WINDOW_MS),
                new LinkedHashMap<>(sensors), items(now, fresh, mode, confidence));
    }

    private String currentActivity(long now) {
        if (activityManual) return activity;
        return now - activityAt <= 90000 && activityAt != Long.MIN_VALUE ? activity : "自動";
    }

    private static boolean coincide(List<SceneEvent> fresh) {
        for (SceneEvent a : fresh) {
            if (!a.visual() || a.importance() < 25) continue;
            for (SceneEvent b : fresh) {
                if ((b.kind() == SceneEvent.Kind.AUDIO_SPIKE || b.kind() == SceneEvent.Kind.AUDIO_EVENT)
                        && Math.abs(a.at() - b.at()) <= 3000) return true;
            }
        }
        return false;
    }

    private List<Item> items(long now, List<SceneEvent> fresh, String mode, int confidence) {
        List<Item> items = new ArrayList<>();
        if (!app.isEmpty()) items.add(new Item("許可アプリを表示中", true, 100));
        if (lastChange != Long.MIN_VALUE) items.add(new Item("最後の画面変化は" + Math.max(0, (now - lastChange) / 1000) + "秒前", true, 100));
        if (userSpeaking(now)) items.add(new Item("利用者が話している、または直前に話した", true, 100));
        if (activityManual) items.add(new Item("活動モード " + mode + "（利用者が指定）", true, 100));
        else if (!"自動".equals(mode)) items.add(new Item("活動は " + mode, false, confidence));
        int shown = 0;
        for (int i = fresh.size() - 1; i >= 0 && shown < 6; i--) {
            SceneEvent event = fresh.get(i);
            if (event.kind() == SceneEvent.Kind.USER_SPEECH || event.kind() == SceneEvent.Kind.USER_CHAT) continue;
            String age = Math.max(0, (now - event.at()) / 1000) + "秒前 ";
            items.add(new Item((event.audio() ? "音: " : "画面: ") + age + event.detail(), event.observed(), event.confidence()));
            shown++;
        }
        if (mediaDialogue(now)) items.add(new Item("音: 再生音の会話が続いている可能性", false, 60));
        return items;
    }

    private void add(SceneEvent event) {
        working.addLast(event);
        while (working.size() > CAPACITY) working.removeFirst();
    }

    private void prune(long now) {
        working.removeIf(event -> now - event.at() > WINDOW_MS || event.at() > now + 1000);
        seen.values().removeIf(at -> now - at > WINDOW_MS);
    }

    String summary(long now) {
        return String.format(Locale.ROOT, "作業記憶 %d件 / 発言 %d回（10分）", working.size(), utterancesWithin(now, WINDOW_MS));
    }
}
