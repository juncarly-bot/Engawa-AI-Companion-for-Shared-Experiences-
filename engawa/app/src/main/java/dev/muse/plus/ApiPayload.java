package dev.muse.plus;

import org.json.JSONObject;

/**
 * PS-01/PS-06/RR-03 outbound payload builder (pure Java, no Android dependency so it is contract-testable).
 *
 * <p>The live chat {@code user_input} stays as typed (the UI can warn), while screen/world context, autonomy
 * context and derived memory-extraction input are sanitized by the central PrivacySanitizer. Screen/context
 * fields are omitted (empty) unless the caller passed share consent.</p>
 */
final class ApiPayload {
    private ApiPayload() {}

    static String build(String task, String user, String screen, String memory, boolean share, boolean autonomy)
            throws Exception {
        if (autonomy) return Rules.redact(user);
        String outboundUser = "chat".equals(task) ? (user == null ? "" : user) : Rules.redact(user);
        return new JSONObject().put("user_input", outboundUser)
                .put("external_screen_data", share ? Rules.redact(screen) : "")
                .put("context_data", share ? Rules.redact(memory) : "").toString();
    }
}
