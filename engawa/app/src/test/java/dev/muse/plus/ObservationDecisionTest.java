package dev.muse.plus;

import static org.junit.Assert.*;
import org.junit.Test;

public class ObservationDecisionTest {
    @Test public void validatesReactionAndActivityBeforeUse() throws Exception {
        var d = ObservationDecision.parse("{\"act\":\"react\",\"score\":92,\"text\":\"\",\"emotion\":\"happy\",\"self_valence\":0.6,\"self_arousal\":0.7,\"activity\":\"game\",\"activity_confidence\":85}");
        assertEquals("ゲーム", Rules.activityMode("自動", d.activity(), d.activityConfidence()));
        assertEquals("win", Rules.silentEmotion(d.action(), d.score(), d.emotion()));
        assertEquals(.6, d.valence(), .0001);
        assertEquals(.7, d.arousal(), .0001);
        assertEquals("", Rules.silentEmotion("react", 74, "happy"));
        assertEquals("自動", Rules.activityMode("自動", "game", ObservationDecision.parse(
                "{\"act\":\"wait\",\"score\":0,\"activity\":\"game\",\"activity_confidence\":\"95\"}").activityConfidence()));
    }
    @Test public void ignoresInvalidEmotionValues() throws Exception {
        var d = ObservationDecision.parse("{\"act\":\"react\",\"score\":90,\"emotion\":\"happy\",\"self_valence\":2,\"self_arousal\":\"0.5\"}");
        assertNull(d.valence());
        assertNull(d.arousal());
    }
    @Test public void rejectsMalformedAndOversizedOutput() {
        for (String raw : new String[]{"{\"act\":\"click\",\"score\":90}", "{\"act\":\"react\",\"score\":\"99\"}",
                "{\"act\":\"speak\",\"score\":101}", "{\"act\":\"speak\",\"score\":80,\"text\":{}}",
                "{\"act\":\"speak\",\"score\":80,\"text\":\"" + "x".repeat(361) + "\"}"}) {
            assertThrows(Exception.class, () -> ObservationDecision.parse(raw));
        }
    }
}
