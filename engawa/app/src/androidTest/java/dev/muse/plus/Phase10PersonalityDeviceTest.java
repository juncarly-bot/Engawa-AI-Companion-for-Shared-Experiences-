package dev.muse.plus;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Phase 10: split prompt library assets load on Android and keep the base persona byte-stable. */
@RunWith(AndroidJUnit4.class)
public class Phase10PersonalityDeviceTest {
    @Test public void promptLibraryAssemblesBaseAndModeModules() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        for (String mode : new String[]{"base_persona", "chat", "co_viewing", "game", "reading", "study", "memory_update", "prediction_revision"}) {
            assertNotNull("prompt module asset: " + mode, PersonalityPromptAssembler.module(context, mode));
        }
        CharacterProfile profile = CharacterProfile.ITAKO;
        String chat = PersonalityPromptAssembler.chatSystem(context, profile);
        assertTrue(chat.contains(profile.name()));
        assertTrue(chat.contains("【会話】"));
        assertTrue("anti-sycophancy rule included", chat.contains("盲目的に同意せず"));
        assertTrue("chat stays plain text (no JSON output schema)", !chat.contains("\"ch\":\"speak|bubble\""));
        String think = PersonalityPromptAssembler.thinkSystem(context, profile, "ゲーム");
        assertTrue(think.contains("【ゲーム】"));
        assertTrue(think.startsWith("日本語で話す。あなたは" + profile.name()));
        assertEquals(270, PersonalityPromptAssembler.maxTokens(context, "chat"));
        assertEquals(340, PersonalityPromptAssembler.maxTokens(context, "co_viewing"));
        // Same profile -> byte-stable base prefix across calls and modes (DeepSeek prefix cache).
        String base1 = PersonalityPromptAssembler.baseSystem(context, profile);
        String base2 = PersonalityPromptAssembler.baseSystem(context, profile);
        assertEquals(base1, base2);
        assertTrue(think.startsWith(base1));
        assertTrue(chat.startsWith(base1));
    }
}
