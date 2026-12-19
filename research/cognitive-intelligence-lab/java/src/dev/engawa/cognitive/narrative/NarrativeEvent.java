package dev.engawa.cognitive.narrative;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Observed chapter/scene fact fed to {@link NarrativeEngine}. Only information available in the chapter
 * being read is placed here; no future-work knowledge or general prior knowledge is mixed in.
 */
public final class NarrativeEvent {
    public String id, type;
    public int chapter;

    // mystery / foreshadow fields
    public String mysteryId, foreshadowId, linkedMysteryId, polarity, text;
    public List<String> cues = new ArrayList<>();
    public double stakes = 0.0, strength = 1.0;

    // goal fields
    public String character, target, actionType, goalId, by;
    public double priority = 0.0;

    // conflict fields
    public String a, b, issue, resolution;
    public double intensity = 0.0;

    // surprise / stakes fields
    public double surprise = 0.0, magnitude = 0.0;

    public Map<String, Object> attrs = new LinkedHashMap<>();

    public NarrativeEvent() {}

    public NarrativeEvent(String id, String type, int chapter) {
        this.id = id;
        this.type = type;
        this.chapter = chapter;
    }

    public NarrativeEvent cues(String... tokens) {
        for (String t : tokens) if (t != null && !t.isEmpty()) cues.add(t);
        return this;
    }

    public NarrativeEvent text(String text) { this.text = text; return this; }
}
