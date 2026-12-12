package dev.muse.plus;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class MoodTest {
    @Test public void moodPersistsButShortEmotionDoesNotSurviveRestart() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var prefs = Store.get(context).prefs;
        String[] names = {"joy", "curiosity", "calmness", "energy", "concern", "concentration", "affection", "boredom", "sleepiness", "relaxation"};
        float[] baseline = {.48f, .62f, .68f, .52f, .24f, .48f, .48f, .15f, .25f, .55f};
        Map<String, ?> before = new HashMap<>(prefs.getAll());
        try {
            var edit = prefs.edit().putLong("moodUpdated", System.currentTimeMillis()).putInt("moodMinutes", 30)
                    .putFloat("miru_valence", 0).putFloat("miru_arousal", .2f).putLong("miru_updated", System.currentTimeMillis());
            for (int i = 0; i < names.length; i++) edit.putFloat("mood_" + names[i], baseline[i]);
            edit.commit();
            Mood mood = new Mood(context);
            mood.event("surprise");
            assertEquals("surprise", mood.expression());
            float storedCuriosity = prefs.getFloat("mood_curiosity", 0);
            assertTrue(storedCuriosity > baseline[1]);
            assertEquals(.09f, prefs.getFloat("miru_valence", 0), .001f);
            assertEquals(.56f, prefs.getFloat("miru_arousal", 0), .001f);
            Mood restarted = new Mood(context);
            assertNotEquals("surprise", restarted.expression());
            var values = Mood.class.getDeclaredField("values");
            values.setAccessible(true);
            assertEquals(storedCuriosity, ((float[]) values.get(restarted))[1], .01f);
            prefs.edit().putLong("moodUpdated", System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000).commit();
            Mood later = new Mood(context);
            assertEquals(baseline[1], ((float[]) values.get(later))[1], .001f);
        } finally {
            var restore = prefs.edit();
            for (String name : names) {
                String key = "mood_" + name;
                if (before.containsKey(key)) restore.putFloat(key, (Float) before.get(key)); else restore.remove(key);
            }
            if (before.containsKey("moodUpdated")) restore.putLong("moodUpdated", (Long) before.get("moodUpdated")); else restore.remove("moodUpdated");
            if (before.containsKey("moodMinutes")) restore.putInt("moodMinutes", (Integer) before.get("moodMinutes")); else restore.remove("moodMinutes");
            for (String key : new String[]{"miru_valence", "miru_arousal"}) {
                if (before.containsKey(key)) restore.putFloat(key, (Float) before.get(key)); else restore.remove(key);
            }
            if (before.containsKey("miru_updated")) restore.putLong("miru_updated", (Long) before.get("miru_updated")); else restore.remove("miru_updated");
            restore.commit();
        }
    }
}
