package dev.muse.plus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 11 personality / anti-sycophancy / spontaneous timing / adaptation-port tests. Character: Tohoku Itako
 * (わたくし/ですわ/かしら) with evidence-based stances, no hollow agreement, and a neutral default adaptation port
 * that keeps Phase 10 budgets and prompt bytes unchanged.
 */
public class PersonalityPhase11Test {
    @Test public void hollowFlatteryIsDetectedAndRewrittenButSubstantiveDisagreementSurvives() {
        assertTrue(ConversationGuard.isSycophantic("おっしゃる通りです。"));
        assertTrue(ConversationGuard.isSycophantic("仰る通りですわ！"));
        assertTrue(ConversationGuard.isSycophantic("あなたはいつも正しいです"));
        assertTrue(ConversationGuard.isSycophantic("何でも言うことを聞きます"));
        assertFalse("polite prefix with own stance is not pure sycophancy",
                ConversationGuard.isSycophantic("おっしゃる通りです。ただ、わたくしはそうは思いません。"));
        assertFalse("ordinary agreement with content is not sycophancy",
                ConversationGuard.isSycophantic("ええ、灯台の場面は綺麗でしたわね。"));

        String replaced = PersonalityLayer.guardChatAnswer("おっしゃる通りです。");
        assertTrue("pure flattery is replaced with a balanced in-character reply: " + replaced,
                replaced.contains("思ったことをそのままお伝えしますわ"));
        assertFalse(ConversationGuard.isSycophantic(replaced));
        String kept = PersonalityLayer.guardChatAnswer("おっしゃる通りです。ただ、わたくしはトウマの選択は違うと思いますわ。");
        assertTrue("hollow prefix stripped", kept.startsWith("ただ、"));
        assertTrue("own stance preserved", kept.contains("違うと思いますわ"));
        String stripped = ConversationGuard.stripSycophancy("もちろんです、何でも言うことを聞きます");
        assertTrue("pure form strips to empty", stripped.isEmpty());
    }

    @Test public void personalityLayerSuppressesSycophancyAndUsesAdaptationPort() {
        PersonalityLayer layer = new PersonalityLayer(true, true);
        assertEquals("PERSONALITY_SYCOPHANCY",
                layer.suppressionReason("おっしゃる通りです。", "impression", 100, false, "動画", .4, 0));
        assertEquals("PERSONALITY_DEPENDENCY",
                layer.suppressionReason("ずっと一緒にいて", "impression", 100, false, "動画", .4, 0));
        assertNull("ordinary in-character observation is allowed",
                layer.suppressionReason("灯台の明かりが消えましたわね。", "observation", 100, false, "動画", .4, 0));

        // Custom adaptation port: conservative mode holds spontaneous speech and scales timing.
        PersonalAdaptationPort quiet = new PersonalAdaptationPort() {
            @Override public double timingScale() { return 1.5; }
            @Override public boolean allowSpontaneous(String intent, double confidence) { return false; }
            @Override public double priorityWeight(String intent, double salience) { return 0.25; }
        };
        layer.adaptation(quiet);
        assertEquals("PERSONALITY_ADAPTATION_HOLD",
                layer.suppressionReason("灯台の明かりが消えましたわね。", "observation", 100, false, "動画", .4, 0));
        layer.adaptation(PersonalAdaptationPort.NEUTRAL);
        assertNull("neutral port restores Phase 10 behaviour",
                layer.suppressionReason("灯台の明かりが消えましたわね。", "observation", 100, false, "動画", .4, 0));
        assertEquals(1.0, PersonalAdaptationPort.NEUTRAL.timingScale(), 0.0);
        assertEquals(1.0, PersonalAdaptationPort.NEUTRAL.priorityWeight("any", .5), 0.0);
        assertTrue(PersonalAdaptationPort.NEUTRAL.allowSpontaneous("any", .5));
        assertEquals("", PersonalAdaptationPort.NEUTRAL.toneHint());
        assertEquals(0, PersonalAdaptationPort.NEUTRAL.version());
    }

    @Test public void reflectionTimingIsNonIntrusiveCooldownRepeatAndRateLimited() {
        ReflectionTiming timing = new ReflectionTiming(90_000, 300_000, 600_000, 2);
        long t = 1_000_000L;
        assertEquals("BUSY", timing.blockReason(t, "k1", true, false, false, false, false, false, false, null));
        assertEquals("USER_SPEAKING", timing.blockReason(t, "k1", false, false, false, true, false, false, false, null));
        assertEquals("MEDIA_DIALOGUE", timing.blockReason(t, "k1", false, false, false, false, true, false, false, null));
        assertEquals("TENSE", timing.blockReason(t, "k1", false, false, false, false, false, true, false, null));
        assertEquals("POWER_SAVE", timing.blockReason(t, "k1", false, false, false, false, false, false, true, null));
        assertEquals("allowed initially", "", timing.blockReason(t, "k1", false, false, false, false, false, false, false, null));
        timing.spoken(t, "k1");
        assertEquals("COOLDOWN", timing.blockReason(t + 30_000, "k2", false, false, false, false, false, false, false, null));
        assertEquals("allowed after min gap", "", timing.blockReason(t + 90_000, "k2", false, false, false, false, false, false, false, null));
        timing.spoken(t + 90_000, "k2");
        assertEquals("RATE_LIMIT after two in ten minutes", "RATE_LIMIT",
                timing.blockReason(t + 200_000, "k3", false, false, false, false, false, false, false, null));
        assertEquals("allowed once window frees a slot", "", timing.blockReason(t + 600_001, "k3", false, false, false, false, false, false, false, null));
        timing.spoken(t + 600_001, "k3");
        assertEquals("repeat key waits longer", "REPEAT",
                timing.blockReason(t + 600_001 + 120_000, "k3", false, false, false, false, false, false, false, null));
        assertEquals("different key allowed after min gap", "",
                timing.blockReason(t + 600_001 + 120_000, "k4", false, false, false, false, false, false, false, null));
        // Adaptation port timing scale (conservative 1.5x) lengthens the cooldown.
        PersonalAdaptationPort slow = new PersonalAdaptationPort() { @Override public double timingScale() { return 1.5; } };
        ReflectionTiming scaled = new ReflectionTiming(90_000, 300_000, 600_000, 10);
        scaled.spoken(t, "a");
        assertEquals("COOLDOWN", scaled.blockReason(t + 100_000, "b", false, false, false, false, false, false, false, slow));
        assertEquals("allowed", "", scaled.blockReason(t + 135_000, "b", false, false, false, false, false, false, false, slow));
        timing.reset();
        assertEquals(0, timing.recentCount());
    }

    @Test public void promptAssetsKeepItakoPersonaAndAntiSycophancyRules() throws Exception {
        String base = new String(Files.readAllBytes(Path.of("src/main/assets/personality/prompts/base_persona.json")), StandardCharsets.UTF_8);
        String chat = new String(Files.readAllBytes(Path.of("src/main/assets/personality/prompts/chat.json")), StandardCharsets.UTF_8);
        assertTrue("base persona names Tohoku Itako", base.contains("東北イタコ"));
        assertTrue("first-person persona", base.contains("わたくし"));
        assertTrue("no blind agreement rule", base.contains("盲目") || chat.contains("盲目"));
        assertTrue("stance-based opinion rule", chat.contains("同意を繰り返さず") && chat.contains("立場"));
        assertTrue("shared-experience provenance distinction", base.contains("一緒に体験した") && base.contains("推測"));
        assertTrue("no unchecked spoilers", base.contains("未視聴"));
        assertTrue("avoid empty praise / repeated questions", base.contains("空疎な称賛") && base.contains("毎回の質問"));
    }
}
