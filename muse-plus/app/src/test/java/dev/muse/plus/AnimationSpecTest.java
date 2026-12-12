package dev.muse.plus;

import static org.junit.Assert.*;
import org.json.JSONObject;
import org.junit.Test;

public class AnimationSpecTest {
    @Test public void framesAdvanceAndStop() throws Exception {
        JSONObject json = new JSONObject("{\"expressions\":{\"idle\":\"i.png\",\"happy\":\"h.png\"},\"animations\":{\"pet\":[{\"expression\":\"happy\",\"ms\":400},{\"expression\":\"idle\",\"ms\":200}]}}");
        AnimationSpec.validate(json);
        AnimationSpec spec = AnimationSpec.parse(json, "pet");
        assertEquals("happy", spec.frameAt(0));
        assertEquals("idle", spec.frameAt(400));
        assertNull(spec.frameAt(600));
    }
    @Test public void rejectsMissingExpressionAndUnboundedFrames() throws Exception {
        for (String frame : new String[]{"{\"expression\":\"happy\",\"ms\":400}", "{\"expression\":\"idle\",\"ms\":1}", "{\"expression\":\"idle\",\"ms\":999999}"}) {
            JSONObject json = new JSONObject("{\"expressions\":{\"idle\":\"i.png\"},\"animations\":{\"pet\":[" + frame + "]}}");
            assertThrows(Exception.class, () -> AnimationSpec.validate(json));
        }
    }
}
