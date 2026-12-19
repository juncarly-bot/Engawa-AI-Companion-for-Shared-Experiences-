package dev.engawa.cognitive.extract;

import dev.engawa.world.Ev;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight Java raw-observation -> world-event extractor for the integrated architecture.
 * Mirrors the Python reference extractor on common patterns (location/possession/emotion/relation,
 * pronoun resolution, prediction/foreshadow/causal cues, modality cleanup). It is deliberately
 * small for on-device use; the Python module remains the research reference for richer parsing.
 */
public final class EventExtractorLite {
    private static final String PERSON = "(?:[A-Z][a-zA-Z]+|[Ii]|[Hh]e|[Ss]he|[Tt]hey|[Ww]e|[Yy]ou|[\u4e00-\u9fffァ-ヶー]{1,8})";
    private static final Pattern LOC = Pattern.compile("(?<![A-Za-z])(" + PERSON + ")\\s+(?:is|was|went|moved|walked|arrived|entered|returned|stayed|came)\\s+(?:to|at|in|into|near|from|for)?\\s*(?:the\\s+|a\\s+|an\\s+)?([A-Za-z0-9][A-Za-z0-9' -]{0,40}?)(?=\\s*(?:$|[.,;!?]|\\s+(?:and|then|but|because|after|while|when)\\b))", Pattern.CASE_INSENSITIVE);
    private static final Pattern POS = Pattern.compile("(?<![A-Za-z])(" + PERSON + ")\\s+(?:bought|got|received|picked up|found|took|holds?|has|owns|carries|acquired)\\s+(?:a|an|the|some)?\\s*([A-Za-z0-9][A-Za-z0-9' -]{0,40}?)(?=\\s*(?:$|[.,;!?]|\\s+(?:and|then|but|because|after|while|when|from|to|for|at|in)\\b))", Pattern.CASE_INSENSITIVE);
    private static final Pattern GIVE = Pattern.compile("(?<![A-Za-z])(" + PERSON + ")\\s+(?:gave|handed|passed|sent|lent)\\s+(?:a|an|the)?\\s*([A-Za-z0-9][A-Za-z0-9' -]{0,40}?)\\s+to\\s+(" + PERSON + ")", Pattern.CASE_INSENSITIVE);
    private static final Pattern EMO = Pattern.compile("(?<![A-Za-z])(" + PERSON + ")\\s+(?:is|was|feels?|felt|became|looks?|seems?)\\s+(?:very\\s+|really\\s+|a bit\\s+)?(happy|glad|sad|angry|afraid|scared|anxious|excited|surprised|calm|tired|worried|nervous|proud|lonely|confused|relieved|upset)", Pattern.CASE_INSENSITIVE);
    private static final Pattern REL = Pattern.compile("(?<![A-Za-z])(" + PERSON + ")\\s+(met|talked to|spoke to|greeted|helped|thanked|argued with|fought with|befriended|visited|hugged|called)\\s+(" + PERSON + ")", Pattern.CASE_INSENSITIVE);
    private static final Pattern JP_LOC = Pattern.compile("([\\u4e00-\\u9fffァ-ヶーA-Za-z]{1,8})(?:は|が)([^。、！？\\sはがをにへで]{1,15})(?:に|へ)(?:いる|ある|行った|移動した|着いた|来た|戻った)");
    private static final Pattern JP_POS = Pattern.compile("([\\u4e00-\\u9fffァ-ヶーA-Za-z]{1,8})(?:は|が)([^。、！？\\sを]{1,15})を(?:買った|手に入れた|拾った|持っている|借りた)");
    private static final Set<String> NON_PERSON = Set.of("the", "a", "an", "this", "that", "i", "it", "he", "she", "they", "we", "you", "then", "later", "today", "yesterday", "tomorrow", "after", "before", "when", "while", "and", "but", "there", "here");
    private static final Set<String> FIRST = Set.of("i", "me", "my", "we", "us", "our", "私", "僕", "俺", "わたし");
    private static final Set<String> SECOND = Set.of("you", "your", "あなた", "君");
    private static final Set<String> THIRD = Set.of("he", "she", "they", "him", "her", "them", "his", "their", "彼", "彼女");

    private final String prefix;
    private final List<String> recentPeople = new ArrayList<>();
    private final Map<String, String> pronounResolved = new LinkedHashMap<>();
    private int seq = 0;

    public EventExtractorLite() { this("pipe"); }
    public EventExtractorLite(String prefix) { this.prefix = prefix; }

    public Map<String, String> pronounLog() { return pronounResolved; }

    private String resolve(String token, String speaker, String interlocutor) {
        String raw = token == null ? "" : token.trim();
        String key = raw.toLowerCase(Locale.ROOT);
        if (FIRST.contains(key)) return speaker == null || speaker.isBlank() ? "speaker" : speaker;
        if (SECOND.contains(key)) return interlocutor == null || interlocutor.isBlank() ? "interlocutor" : interlocutor;
        if (THIRD.contains(key)) {
            String chosen = "unknown_person";
            for (String p : recentPeople) if (speaker == null || !p.equalsIgnoreCase(speaker)) { chosen = p; break; }
            if (chosen.equals("unknown_person") && !recentPeople.isEmpty()) chosen = recentPeople.get(0);
            pronounResolved.put(raw, chosen);
            return chosen;
        }
        if (key.isEmpty() || NON_PERSON.contains(key)) return null;
        if (!Character.isUpperCase(raw.charAt(0)) && raw.chars().allMatch(c -> c < 128)) return null;
        if (!NON_PERSON.contains(key)) {
            recentPeople.removeIf(p -> p.equalsIgnoreCase(raw));
            recentPeople.add(0, raw);
            while (recentPeople.size() > 6) recentPeople.remove(recentPeople.size() - 1);
        }
        return raw;
    }

    private String clean(String raw) {
        if (raw == null) return "";
        String s = raw.trim().replaceAll("^(?:the|a|an)\\s+", "").replaceAll("[,.;:!?]+$", "");
        s = s.replaceAll("\\s+(?:and|then|but|because|after|before|while|when)$", "").trim();
        return s;
    }

    public List<Ev> extract(String rawText, String modality, String speaker, String interlocutor,
                            long timeMs, long availableMs, String source, double confidence) {
        List<Ev> out = new ArrayList<>();
        if (rawText == null || rawText.isBlank()) return out;
        String mod = modality == null ? "text" : modality.toLowerCase(Locale.ROOT);
        String text = rawText.replace("\r", "\n");
        if (mod.equals("subtitle")) {
            text = text.replaceFirst("^\\s*\\[?\\d{1,2}:\\d{2}(?::\\d{2})?\\]?\\s*", "");
            text = text.replaceFirst("^\\s*[A-Z][a-zA-Z0-9 _-]{0,20}:\\s*", "");
        } else if (mod.equals("asr")) {
            text = text.replaceAll("(?i)^(?:um+|uh+|er+|ah+|erm+)[,\\s]+", "");
            text = text.replaceAll("(?i)\\b(um+|uh+|erm+|ah+)\\b[,\\s]*", "");
        } else if (mod.equals("ocr")) {
            text = text.replaceFirst("(?i)^\\s*\\[OCR\\]\\s*", "").replaceAll("\\s*\\n\\s*", " ");
        }
        double modalityQ = switch (mod) { case "subtitle" -> 0.94; case "ocr" -> 0.82; case "asr" -> 0.78; default -> 0.96; };
        double conf = Math.max(0.05, Math.min(0.99, confidence * modalityQ));
        String srcType = switch (mod) { case "asr" -> "witness"; case "subtitle", "ocr" -> "document"; default -> "document"; };
        String[] sentences = text.split("(?<=[.!?。！？])\\s+|\\n+");
        int idx = 0;
        for (String sent : sentences) {
            if (sent.isBlank()) continue;
            idx++;
            boolean any = false;
            String[] spl = {sent};
            for (String s : spl) {
                Matcher m = LOC.matcher(s);
                while (m.find()) {
                    String person = resolve(m.group(1), speaker, interlocutor);
                    String place = clean(m.group(2));
                    if (person != null && !place.isEmpty()) {
                        out.add(ev("location", s, timeMs, availableMs, source, srcType, conf, Map.of("person", person, "place", place)));
                        any = true;
                    }
                }
                m = GIVE.matcher(s);
                while (m.find()) {
                    String giver = resolve(m.group(1), speaker, interlocutor);
                    String obj = clean(m.group(2));
                    String recv = resolve(m.group(3), speaker, interlocutor);
                    if (recv != null && !obj.isEmpty()) {
                        out.add(ev("possession", s, timeMs, availableMs, source, srcType, conf, Map.of("owner", recv, "object", obj, "giver", giver == null ? "" : giver)));
                        any = true;
                    }
                }
                m = POS.matcher(s);
                while (m.find()) {
                    String person = resolve(m.group(1), speaker, interlocutor);
                    String obj = clean(m.group(2));
                    if (person != null && !obj.isEmpty()) {
                        out.add(ev("possession", s, timeMs, availableMs, source, srcType, conf, Map.of("owner", person, "object", obj)));
                        any = true;
                    }
                }
                m = EMO.matcher(s);
                while (m.find()) {
                    String person = resolve(m.group(1), speaker, interlocutor);
                    if (person != null) {
                        out.add(ev("emotion", s, timeMs, availableMs, source, srcType, conf, Map.of("person", person, "emotion", m.group(2).toLowerCase(Locale.ROOT))));
                        any = true;
                    }
                }
                m = REL.matcher(s);
                while (m.find()) {
                    String a = resolve(m.group(1), speaker, interlocutor);
                    String b = resolve(m.group(3), speaker, interlocutor);
                    if (a != null && b != null && !a.equalsIgnoreCase(b)) {
                        out.add(ev("relation", s, timeMs, availableMs, source, srcType, conf, Map.of("a", a, "b", b, "relation", m.group(2).toLowerCase(Locale.ROOT))));
                        any = true;
                    }
                }
                m = JP_LOC.matcher(s);
                while (m.find()) {
                    out.add(ev("location", s, timeMs, availableMs, source, srcType, conf, Map.of("person", m.group(1), "place", clean(m.group(2)))));
                    any = true;
                }
                m = JP_POS.matcher(s);
                while (m.find()) {
                    out.add(ev("possession", s, timeMs, availableMs, source, srcType, conf, Map.of("owner", m.group(1), "object", clean(m.group(2)))));
                    any = true;
                }
                String low = " " + s.toLowerCase(Locale.ROOT) + " ";
                if (low.contains(" because ") || low.contains(" led to ") || low.contains(" caused ")) {
                    int pos = low.indexOf(" because ");
                    if (pos > 0) {
                        String effect = s.substring(0, pos).trim(), cause = s.substring(pos + 9).replaceAll("[.!?]+$", "").trim();
                        out.add(ev("causal_claim", s, timeMs, availableMs, source, srcType, conf * 0.8,
                                Map.of("cause", cause, "effect", effect, "implicit", true, "cue_pattern", "because")));
                        any = true;
                    }
                }
                if (low.contains(" will ") || low.contains(" going to ") || low.contains(" predict")) {
                    String subj = firstPerson(s);
                    Map<String, Object> attrs = new LinkedHashMap<>();
                    attrs.put("proposition", s.trim());
                    attrs.put("predictor", subj == null ? (speaker == null ? "unknown" : speaker) : subj);
                    attrs.put("probability", low.contains(" will ") ? 0.75 : 0.6);
                    out.add(ev("prediction", s, timeMs, availableMs, source, srcType, conf * 0.85, attrs));
                    any = true;
                }
                if (low.contains("clue") || low.contains("foreshadow") || low.contains("strange") || s.contains("伏線") || s.contains("奇妙")) {
                    out.add(ev("foreshadow_hint", s, timeMs, availableMs, source, srcType, conf * 0.85, Map.of("hint", s.trim())));
                    any = true;
                }
                if (!any) {
                    String et = (mod.equals("subtitle") || mod.equals("asr")) ? "dialogue" : "action";
                    Map<String, Object> attrs = new LinkedHashMap<>();
                    attrs.put("text", s.trim()); attrs.put("person", speaker == null ? "" : speaker);
                    out.add(ev(et, s, timeMs, availableMs, source, srcType, conf, attrs));
                }
            }
        }
        return out;
    }

    private static String firstPerson(String s) {
        Matcher m = Pattern.compile("^\\s*(?:(?:Then|Later|Yesterday|Today|Tomorrow)\\s+)?([A-Z][a-z]+|I)\\b").matcher(s);
        if (m.find()) { String w = m.group(1); if (!NON_PERSON.contains(w.toLowerCase(Locale.ROOT))) return w; }
        return null;
    }

    private Ev ev(String type, String text, long mediaMs, long availableMs, String source, String sourceType,
                  double confidence, Map<String, Object> attrs) {
        Ev e = new Ev();
        e.eventId = prefix + ":" + (++seq);
        e.eventType = type; e.text = text == null ? "" : text.trim();
        e.mediaMs = mediaMs; e.availableMs = Math.max(mediaMs, availableMs);
        e.source = source == null ? "raw" : source; e.sourceType = sourceType;
        e.confidence = confidence; e.state = "observed";
        e.attrs = new LinkedHashMap<>(attrs);
        return e;
    }
}
