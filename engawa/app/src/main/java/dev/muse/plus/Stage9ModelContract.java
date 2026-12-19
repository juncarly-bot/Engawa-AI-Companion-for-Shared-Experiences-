package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Phase 12 Stage 9 model contract (preparation only).
 *
 * <p>No Stage 9 research model artifact or branch exists as of 2026-12-19 (all remote research branches were
 * re-checked). This contract fixes the requirements a future Stage 9 candidate must satisfy before it may replace
 * an existing path, and exposes the developer-only feature flag {@code stage9Models} (default false, no new user
 * setting). Fail-closed policy:</p>
 * <ul>
 *   <li>feature flag off: existing fallback is used, flag checked in the chat model selection path;</li>
 *   <li>unknown capability or candidate: existing fallback;</li>
 *   <li>candidate must be registered, bundled, license-cleared for distribution, device-verified, versioned and
 *       hash-pinned with a 64-hex SHA-256 that matches the bundled asset;</li>
 *   <li>no Stage 9 model is bundled or eligible in this build, so every capability resolves to the existing
 *       Phase 11 path unchanged; emulator/JVM evidence is never recorded as a device measurement.</li>
 * </ul>
 */
final class Stage9ModelContract {
    static final String PREF_ENABLE = "stage9Models";
    static final int CONTRACT_VERSION = 1;

    enum Capability {
        CHAT("chat"), REFLECTION("reflect"), OBSERVATION("observe"), EMBEDDING("embedding"), ASR("asr"), VISION("vision");
        final String key;

        Capability(String key) { this.key = key; }

        static Capability byKey(String key) {
            for (Capability c : values()) if (c.key.equals(key)) return c;
            return null;
        }
    }

    enum Status { EXISTING_FALLBACK, CANDIDATE_NOT_BUNDLED, CANDIDATE_UNVERIFIED, CANDIDATE_DEFERRED }

    record ModelSpec(String id, Capability capability, Status status, String version, String sha256, boolean bundled,
                     boolean licenseAllowsDistribution, boolean deviceVerified, boolean deviceMeasured, String license,
                     String reason) {}

    record Decision(Capability capability, String selectedId, boolean stage9Enabled, boolean candidateUsed,
                    String reason) {
        boolean isFallback() { return !candidateUsed; }
    }

    private static final Map<Capability, String> FALLBACKS = new LinkedHashMap<>();
    private static final Map<String, ModelSpec> CANDIDATES = new LinkedHashMap<>();

    static {
        // Existing verified Phase 11 paths stay authoritative until Stage 9 clears every gate.
        FALLBACKS.put(Capability.CHAT, "existing_ai_mode");
        FALLBACKS.put(Capability.REFLECTION, "existing_autonomy_v3");
        FALLBACKS.put(Capability.OBSERVATION, "existing_autonomy_v3");
        FALLBACKS.put(Capability.EMBEDDING, "existing_autonomy_embedder");
        FALLBACKS.put(Capability.ASR, "sensevoice_asr_int8");
        FALLBACKS.put(Capability.VISION, "existing_ocr_vision_mode");

        // Stage 9 candidate slots: no artifact, no weights, no license review, no device evaluation yet.
        add("stage9_companion_chat", Capability.CHAT, "No Stage 9 chat model artifact, adapter, token/cache evaluation or device trial; existing AI mode selection stays unchanged");
        add("stage9_reflection", Capability.REFLECTION, "No Stage 9 reflection model artifact; existing v3 autonomy + DeepSeek/mock/offline reflection timing stays");
        add("stage9_observation", Capability.OBSERVATION, "No Stage 9 observation model artifact; existing v3 observation prompts and uncertainty policy stay");
        add("stage9_memory_embedding", Capability.EMBEDDING, "No Stage 9 embedding model artifact; existing hashed embedder and Stage 2 reranker stay");
        add("stage9_asr", Capability.ASR, "No Stage 9 ASR model artifact; existing SenseVoice int8 path stays");
        add("stage9_vision", Capability.VISION, "No Stage 9 vision model artifact; existing OCR/placeholder vision paths stay");
    }

    private static void add(String id, Capability capability, String reason) {
        CANDIDATES.put(id, new ModelSpec(id, capability, Status.CANDIDATE_NOT_BUNDLED, "", "", false, false, false,
                false, "none (not bundled; no research artifact received)", reason));
    }

    private Stage9ModelContract() {}

    static boolean enabled(Store store) { return store != null && store.flag(PREF_ENABLE); }

    static Map<Capability, String> fallbacks() { return java.util.Collections.unmodifiableMap(FALLBACKS); }

    static List<ModelSpec> candidates() { return new ArrayList<>(CANDIDATES.values()); }

    static ModelSpec candidateFor(Capability capability) {
        for (ModelSpec spec : CANDIDATES.values()) if (spec.capability() == capability) return spec;
        return null;
    }

    /** Runtime decision using the registered candidate slots and the (absent) bundled Stage 9 artifact. */
    static Decision decide(boolean stage9Enabled, Capability capability) {
        if (capability == null) return new Decision(null, "", stage9Enabled, false, "UNKNOWN_CAPABILITY");
        String fallback = FALLBACKS.getOrDefault(capability, "");
        if (!stage9Enabled) return new Decision(capability, fallback, false, false, "FLAG_OFF");
        ModelSpec candidate = candidateFor(capability);
        if (candidate == null) return new Decision(capability, fallback, true, false, "NO_CANDIDATE");
        // No Stage 9 asset is bundled, so there is no actual SHA-256 to match; the gate rejects the candidate.
        Decision gated = gate(true, candidate, fallback, "");
        if (gated.candidateUsed()) return gated;
        return new Decision(capability, fallback, true, false, gated.reason());
    }

    /**
     * Pure fail-closed gate, also used by contract tests with synthetic eligible specs. Accepts a candidate only
     * when the flag is on and the candidate is a registered-shape stage9 id, bundled, license-cleared,
     * device-verified, versioned and its frozen SHA-256 matches the actual bundled asset digest.
     */
    static Decision gate(boolean stage9Enabled, ModelSpec spec, String fallbackId, String actualAssetSha256) {
        String fallback = fallbackId == null ? "" : fallbackId;
        if (!stage9Enabled) return new Decision(spec == null ? null : spec.capability(), fallback, false, false, "FLAG_OFF");
        if (spec == null) return new Decision(null, fallback, true, false, "UNKNOWN_CANDIDATE");
        Capability cap = spec.capability();
        if (cap == null) return new Decision(null, fallback, true, false, "UNKNOWN_CAPABILITY");
        String fb = FALLBACKS.getOrDefault(cap, fallback);
        if (spec.id() == null || !spec.id().startsWith("stage9_")) return new Decision(cap, fb, true, false, "NOT_STAGE9_ID");
        if (!CANDIDATES.containsKey(spec.id())) return new Decision(cap, fb, true, false, "UNREGISTERED_CANDIDATE");
        if (!spec.bundled()) return new Decision(cap, fb, true, false, "NOT_BUNDLED");
        if (!spec.licenseAllowsDistribution()) return new Decision(cap, fb, true, false, "LICENSE_RESTRICTED");
        if (!spec.deviceVerified()) return new Decision(cap, fb, true, false, "DEVICE_UNVERIFIED");
        if (spec.version() == null || spec.version().isBlank()) return new Decision(cap, fb, true, false, "MISSING_VERSION");
        if (spec.sha256() == null || !spec.sha256().matches("[0-9a-f]{64}")) return new Decision(cap, fb, true, false, "MISSING_SHA256");
        if (actualAssetSha256 == null || !actualAssetSha256.equalsIgnoreCase(spec.sha256()))
            return new Decision(cap, fb, true, false, "SHA256_MISMATCH");
        return new Decision(cap, spec.id(), true, true, "STAGE9_ACCEPTED");
    }

    static String summary() {
        StringBuilder b = new StringBuilder("Phase 12 Stage 9 model contract v").append(CONTRACT_VERSION)
                .append(" (flag ").append(PREF_ENABLE).append(" default=false):");
        for (Capability c : Capability.values()) {
            ModelSpec spec = candidateFor(c);
            b.append("\n- ").append(c.key).append(": fallback=").append(FALLBACKS.get(c))
                    .append(" candidate=").append(spec == null ? "-" : spec.id())
                    .append(" bundled=false deviceVerified=false");
        }
        return b.toString();
    }
}
