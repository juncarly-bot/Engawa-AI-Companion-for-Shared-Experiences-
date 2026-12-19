package dev.engawa.episodic;

/** Current multimodal context used for spontaneous recall and relationship-aware topic candidates. */
public final class ContextSignal {
    public String screenText = "";
    public String audioText = "";
    public String conversationText = "";
    public String work = "";
    public String person = "";
    public String personId = "";
    public String activity = "";
    public long now;
    public long mediaMs;
    public String sessionKey = "default";

    public static ContextSignal at(long now) {
        ContextSignal c = new ContextSignal();
        c.now = now;
        return c;
    }
    public ContextSignal screen(String v) { screenText = v == null ? "" : v; return this; }
    public ContextSignal audio(String v) { audioText = v == null ? "" : v; return this; }
    public ContextSignal conversation(String v) { conversationText = v == null ? "" : v; return this; }
    public ContextSignal scope(String work, String personDisplay, String personId) {
        this.work = work == null ? "" : work;
        this.person = personDisplay == null ? "" : personDisplay;
        this.personId = personId == null ? "" : personId;
        return this;
    }
    public ContextSignal activity(String v) { activity = v == null ? "" : v; return this; }
    public ContextSignal mediaMs(long v) { mediaMs = v; return this; }
    public ContextSignal session(String v) { sessionKey = v == null ? "default" : v; return this; }

    public boolean hasScope() { return !work.isBlank() || !personId.isBlank() || !person.isBlank(); }
    public boolean hasText() { return !combinedText().isBlank(); }

    public String combinedText() {
        StringBuilder b = new StringBuilder();
        append(b, screenText); append(b, audioText); append(b, conversationText); append(b, activity);
        return b.toString().strip();
    }
    private static void append(StringBuilder b, String s) {
        if (s != null && !s.isBlank()) { if (b.length() > 0) b.append(' '); b.append(s.strip()); }
    }
}
