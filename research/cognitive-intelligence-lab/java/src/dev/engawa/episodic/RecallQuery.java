package dev.engawa.episodic;

import java.util.ArrayList;
import java.util.List;

/** Recall request. {@code text} may be empty when {@code context} supplies screen/audio/conversation text. */
public final class RecallQuery {
    public enum HistoryMode { AUTO, CURRENT_ONLY, INCLUDE_HISTORY }

    public String text = "";
    public ContextSignal context;
    public int limit = 0;                 // 0 -> EngineConfig.defaultRecallLimit
    public long now;
    public String work = "";
    public String person = "";
    public String personId = "";
    public List<MemoryRecord.Layer> layers = new ArrayList<>();
    public HistoryMode historyMode = HistoryMode.AUTO;
    public boolean includeOpenItems = false;  // predictions/unresolved unless cue or layers are present
    public boolean allowBrowse = false;       // empty query returns top important/current memories
    public boolean spontaneous = false;
    public ContextSignal mentionContext;      // non-null => apply mention control and record mentions

    public static RecallQuery of(String text, long now) {
        RecallQuery q = new RecallQuery();
        q.text = text == null ? "" : text;
        q.now = now;
        return q;
    }
    public RecallQuery context(ContextSignal c) { context = c; return this; }
    public RecallQuery limit(int v) { limit = v; return this; }
    public RecallQuery scope(String work, String personDisplay, String personId) {
        this.work = work == null ? "" : work; this.person = personDisplay == null ? "" : personDisplay;
        this.personId = personId == null ? "" : personId; return this;
    }
    public RecallQuery layer(MemoryRecord.Layer l) { layers.add(l); return this; }
    public RecallQuery history(HistoryMode m) { historyMode = m; return this; }
    public RecallQuery includeOpenItems(boolean v) { includeOpenItems = v; return this; }
    public RecallQuery allowBrowse(boolean v) { allowBrowse = v; return this; }
    public RecallQuery spontaneous(boolean v) { spontaneous = v; return this; }
    public RecallQuery mentionContext(ContextSignal c) { mentionContext = c; return this; }
}
