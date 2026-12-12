package dev.muse.plus;

import static org.junit.Assert.*;
import org.json.JSONObject;
import org.junit.Test;

public class UsageBudgetTest {
    @Test public void reservesAtPublishedUpperRates() {
        assertEquals(1500001, UsageBudget.estimate(1000000, 1000000));
        assertEquals(1, UsageBudget.estimate(0, 0));
        assertEquals(1500000, UsageBudget.reportedEstimate(1000000, 1000000));
        assertEquals(0, UsageBudget.reportedEstimate(0, 0));
    }
    @Test public void acceptsOnlyBoundedIntegerUsage() throws Exception {
        assertArrayEquals(new long[] {123, 45}, UsageBudget.reportedTokens(new JSONObject(
                "{\"usage\":{\"prompt_tokens\":123,\"completion_tokens\":45}}")));
        assertNull(UsageBudget.reportedTokens(new JSONObject("{}")));
        assertNull(UsageBudget.reportedTokens(new JSONObject("{\"usage\":{\"prompt_tokens\":-1,\"completion_tokens\":2}}")));
        assertNull(UsageBudget.reportedTokens(new JSONObject("{\"usage\":{\"prompt_tokens\":1.5,\"completion_tokens\":2}}")));
        assertNull(UsageBudget.reportedTokens(new JSONObject("{\"usage\":{\"prompt_tokens\":10000001,\"completion_tokens\":2}}")));
    }
}
