package dev.muse.plus;

import dev.engawa.policy.DeepSeekContextBridge;
import dev.engawa.policy.SpontaneousSpeechGate;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Runtime Reliability & Replay Evaluation (Work 2): six synthetic scenarios (game, anime, reading, study, chat,
 * idle) passed through the latest Phase 12/13 integrated product classes at commit-level source:
 *
 *   SIMULATED perception input (synthetic screen/ASR text) -> PRODUCT ContextEngine recognition
 *   -> PRODUCT WorldModelSession + Phase 13 CognitiveCompanion (truth/narrative)
 *   -> PRODUCT MemoryArchive search
 *   -> PRODUCT OccAppraisal / CognitiveCompanion appraisal
 *   -> PRODUCT CompanionPolicy.dispatchGate + SpontaneousSpeechIntegration (gate observation)
 *   -> PRODUCT EmbodiedBody (via shipped-animation bridge / event arbitration)
 *   -> PRODUCT DeepSeekContextBridge plan + DeepSeekProtocol wire request (no network call)
 *
 * Every trace entry is tagged PRODUCT or SIMULATED. A swappable ReplayHooks implementation allows future Stage 9
 * models / personality research to be connected to the same scenarios and compared without changing the harness
 * or the product code. Pure JVM; no Android, no network, no paid API.
 */
public class RuntimeReplayTest {
    private static final long T0 = 1_800_000_000_000L;

    static final class MapPersistence implements NarrativeMemory.Persistence {
        final Map<String, String> map = new LinkedHashMap<>();
        @Override public String read(String key) { return map.get(key); }
        @Override public void write(String key, String value) { map.put(key, value == null ? "" : value); }
        @Override public void delete(String key) { map.remove(key); }
        @Override public List<String> keys(String prefix) {
            List<String> out = new ArrayList<>();
            for (String k : map.keySet()) if (k.startsWith(prefix)) out.add(k);
            return out;
        }
    }

    /** Extension point: replace/compare a future Stage 9 model or personality module on identical inputs. */
    interface ReplayHooks {
        String name();
        String modelId();
        String guardProposal(String proposal);
        boolean allowSpontaneous(String activity);
    }

    static final class BaselineHooks implements ReplayHooks {
        @Override public String name() { return "baseline-product"; }
        @Override public String modelId() {
            Stage9ModelContract.Decision d = Stage9ModelContract.decide(false, Stage9ModelContract.Capability.CHAT);
            return d.candidateUsed() ? d.selectedId() : "existing_ai_mode";
        }
        @Override public String guardProposal(String proposal) { return proposal; }
        @Override public boolean allowSpontaneous(String activity) { return true; }
    }

    static final class PersonalityGuardHook implements ReplayHooks {
        @Override public String name() { return "personality-guard-variant"; }
        @Override public String modelId() {
            // A future Stage 9 adapter would register a bundled/verified candidate here; today the contract must
            // fail closed to the existing model even when the flag is on.
            Stage9ModelContract.Decision off = Stage9ModelContract.decide(false, Stage9ModelContract.Capability.CHAT);
            Stage9ModelContract.Decision on = Stage9ModelContract.decide(true, Stage9ModelContract.Capability.CHAT);
            if (on.candidateUsed()) throw new AssertionError("Stage 9 candidate must not be used without bundled/verified spec");
            return off.selectedId();
        }
        @Override public String guardProposal(String proposal) { return PersonalityLayer.guardChatAnswer(proposal); }
        // Demonstration variant: a future personality policy that suppresses silent embodied hints entirely.
        // It exercises the same scenario fixtures and product stages as baseline and must differ only here.
        @Override public boolean allowSpontaneous(String activity) { return false; }
    }

    private static String hex(byte[] data) {
        StringBuilder b = new StringBuilder();
        for (byte x : data) b.append(String.format("%02x", x));
        return b.toString();
    }

    private static String sha(String text) {
        try { return hex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static JSONObject loadFixture() throws Exception {
        try (InputStream in = RuntimeReplayTest.class.getResourceAsStream("/replay/scenarios.json")) {
            assertNotNull("test resource /replay/scenarios.json must exist", in);
            return new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static OccAppraisal.Input appraisalInput(JSONObject a, String evidence) {
        OccAppraisal.Input in = new OccAppraisal.Input()
                .evidence(evidence).text("synthetic appraisal input")
                .actual(a.optDouble("actual", 0)).expected(a.optDouble("expected", 0))
                .agency(a.optDouble("agency", -.5))
                .personEval(a.optDouble("person_eval", 0))
                .history(a.optDouble("history", 0))
                .intensity(a.optDouble("intensity", 1))
                .certainty(a.optDouble("certainty", .6));
        if (a.optBoolean("payoff", false)) in.payoff();
        if (a.optBoolean("hit", false)) in.hit();
        if (a.optBoolean("miss", false)) in.miss();
        if (a.optBoolean("correction", false)) in.correction();
        return in;
    }

    @Test public void sixScenarioReplayTracesProductStagesAndComparesHookVariants() throws Exception {
        JSONObject fixture = loadFixture();
        JSONArray scenarios = fixture.getJSONArray("scenarios");
        assertEquals("six scenario families required", 6, scenarios.length());
        SpontaneousSpeechGate.resetShadowCounters();
        Path out = Path.of("build", "replay");
        Files.createDirectories(out);
        JSONObject result = new JSONObject();
        result.put("schema", "engawa-runtime-replay/v1");
        result.put("fixture", "fixtures/scenarios.json");
        result.put("note", "Perception text/ASR input is SIMULATED; all downstream stages call product code in-process. No network/API call.");
        JSONArray runs = new JSONArray();
        StringBuilder csv = new StringBuilder("variant,model_id,scenario,activity,recognition_events,memory_hits,world_model_ops,appraisal_dominant,appraisal_intensity,legacy_consult,legacy_local,shadow_decision,policy_decision,policy_hint,body_clips,body_sequence,api_should_call,api_route,api_json_len,api_prefix_sha,stages\n");
        int baselineRuns = 0, variantRuns = 0, totalApiPlans = 0, totalBodyClips = 0;
        for (ReplayHooks hooks : new ReplayHooks[]{new BaselineHooks(), new PersonalityGuardHook()}) {
            for (int si = 0; si < scenarios.length(); si++) {
                JSONObject sc = scenarios.getJSONObject(si);
                String id = sc.getString("id"), activity = sc.getString("activity"), app = sc.getString("app");
                String work = sc.optString("work", "");
                long base = T0 + si * 1_000_000L;
                JSONArray events = sc.getJSONArray("events");
                ContextEngine engine = new ContextEngine();
                Stage8GateSignalState gateSignalState = new Stage8GateSignalState();
                MapPersistence persistence = new MapPersistence();
                CognitiveCompanion companion = new CognitiveCompanion();
                WorldModelSession world = new WorldModelSession(persistence, () -> 1L, 1L, companion);
                MemoryArchive archive = new MemoryArchive(new MapPersistence());
                JSONArray memories = sc.optJSONArray("memories");
                for (int m = 0; m < (memories == null ? 0 : memories.length()); m++) {
                    archive.add(new MemoryArchive.Item(m + 1, m == 0 ? "episode" : "long", memories.getString(m),
                            m == 0 ? "user" : "ai", work, "", base, 4, 80, base, 80, false, 0));
                }
                archive.flush();
                JSONArray trace = new JSONArray();
                List<String> presented = new ArrayList<>();
                EmbodiedBody body = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL,
                        (animation, evidenceId, atMs, strength, interrupting) -> { presented.add(animation); return true; });
                int recognitionEvents = 0, memoryHits = 0, apiPlans = 0, worldModelOps = 0;
                String lastText = "", lastAudio = "";
                String dominant = "neutral";
                double intensity = 0;
                boolean lastDialogue = false;
                boolean legacyConsult = false;
                String legacyLocal = "", shadowDecision = "", policyDecision = "", policyHint = "";
                boolean apiShouldCall = false;
                String apiRoute = "NONE", apiPrefixSha = "";
                int apiJsonLen = 0;
                String previousText = "";
                boolean lastStage8Degraded = true;
                // Seed foreshadow / prediction through shared WorldModelSession (product).
                String predictionId = "";
                if (!sc.optString("foreshadow", "").isEmpty()) {
                    world.recordForeshadow(sc.getString("foreshadow"), base, List.of("ミナ"));
                    worldModelOps++;
                    trace.put(new JSONObject().put("stage", "world_model").put("source", "PRODUCT")
                            .put("op", "recordForeshadow").put("evidence_id", "world:foreshadow"));
                }
                JSONObject pred = sc.optJSONObject("prediction");
                if (pred != null) {
                    predictionId = world.recordPrediction("engawa", pred.getString("proposition"),
                            pred.getDouble("probability"), base + 40_000, base, work);
                    worldModelOps++;
                }
                for (int ei = 0; ei < events.length(); ei++) {
                    JSONObject ev = events.getJSONObject(ei);
                    long now = base + ev.getLong("dt_ms");
                    String text = ev.optString("text", ""), audio = ev.optString("audio", "");
                    boolean dialogue = ev.optBoolean("dialogue", false);
                    // SIMULATED perception input (screen OCR / ASR transcript fixtures) -> PRODUCT ContextEngine.
                    engine.activity(activity, 100, true, now);
                    int rec = engine.frame(now, app, text, text.isEmpty() ? 0 : text.hashCode()).size();
                    if (!audio.isEmpty()) rec += engine.sound(now, audio, false, true).size();
                    if (dialogue) rec += engine.words(now, now, text, "会話").size();
                    if (ev.has("user_chat")) { engine.userChat(now); rec++; lastText = ev.getString("user_chat"); }
                    else lastText = text;
                    lastAudio = audio; lastDialogue = dialogue;
                    recognitionEvents += rec;
                    ContextEngine.Situation situation = engine.snapshot(now);
                    trace.put(new JSONObject().put("stage", "recognition").put("source", "PRODUCT+SIMULATED_INPUT")
                            .put("op", "ContextEngine.frame/sound/words/userChat").put("events", rec)
                            .put("simulated_input", true).put("activity", situation.activity())
                            .put("importance", situation.importance()).put("novelty", situation.novelty()));
                    // Phase 14 Stage 8 gate signals: product Stage8GateSignalState consumes synthetic numeric
                    // perception events (scene cut on new text, YAMNet-like salient audio hits, ASR dialogue,
                    // VAD evidence); no raw media/model inference is claimed.
                    if (!text.isEmpty() && !text.equals(previousText)) gateSignalState.acceptLegacySceneCut(0.75f, now);
                    if (!audio.isEmpty()) {
                        gateSignalState.recordVadEvidence(now);
                        if (dialogue) {
                            gateSignalState.recordAsrDialogue(text, Math.max(0, now - 1000), now, now);
                        } else if (Stage8GateSignalState.SALIENT_AUDIO.contains(audio)) {
                            gateSignalState.acceptYamnet(now, List.of(new AcousticEvents.Hit(audio, now, 1200, 0.90f)));
                        }
                    }
                    RuntimeBudget.Outputs fullBudget = new RuntimeBudget().step(now,
                            new RuntimeBudget.Inputs(0, false, 80, true, false, false));
                    Stage8GateSignals stage8 = gateSignalState.snapshot(now, fullBudget, true, true, false,
                            situation.mediaDialogue(), false, false, situation.activity(), false);
                    lastStage8Degraded = stage8.degraded();
                    trace.put(new JSONObject().put("stage", "stage8_signals").put("source", "PRODUCT+SIMULATED_INPUT")
                            .put("op", "Stage8GateSignalState.acceptLegacySceneCut/recordVadEvidence/acceptYamnet/recordAsrDialogue/snapshot")
                            .put("simulated_input", true).put("visual", stage8.visualEventScore())
                            .put("scene", stage8.sceneTransition()).put("audio_available", stage8.audioAvailable())
                            .put("audio_cue_conf", stage8.audioCueConf()).put("media_dialogue", stage8.mediaDialogue())
                            .put("degraded", stage8.degraded()));
                    previousText = text;
                    // PRODUCT world model + Phase 13 companion on the shared Ev/event_id log.
                    List<String> people = text.contains("ミナ") ? List.of("ミナ") : List.of();
                    world.observeScreen(now, app, activity, text, work, people,
                            audio.isEmpty() ? List.of() : List.of(audio), dialogue);
                    worldModelOps++;
                    if (pred != null && ei == events.length() - 1) {
                        world.resolvePrediction(predictionId, pred.getString("proposition"), pred.optBoolean("occurs", true), now, work);
                        worldModelOps++;
                    }
                    List<WorldModelSession.Highlight> highlights = world.drainHighlights(now, now);
                    worldModelOps++;
                    String worldStats = world.statsJson(now);
                    String worldPrompt = world.promptContext(now, now);
                    trace.put(new JSONObject().put("stage", "world_model").put("source", "PRODUCT")
                            .put("op", "WorldModelSession.observeScreen/drainHighlights/promptContext")
                            .put("highlights", highlights.size()).put("prompt_chars", worldPrompt.length())
                            .put("cognitive_present", worldStats.contains("\"cognitive\"")));
                    // PRODUCT memory search (MemoryArchive; legacy default index).
                    MemoryArchive.Hit[] hits = archive.search(text + " " + work, MemoryArchive.Filter.all(now), 4)
                            .toArray(new MemoryArchive.Hit[0]);
                    memoryHits = Math.max(memoryHits, hits.length);
                    trace.put(new JSONObject().put("stage", "memory_search").put("source", "PRODUCT")
                            .put("op", "MemoryArchive.search").put("hits", hits.length)
                            .put("top_chars", hits.length == 0 ? 0 : hits[0].item().body().length()));
                    // PRODUCT Phase 13 OCC appraisal (explicit synthetic appraisal input -> product OccAppraisal).
                    OccAppraisal.Reading reading = companion.appraisal().appraise(
                            appraisalInput(sc.getJSONObject("appraisal"), "replay:" + id + ":" + ei), now);
                    dominant = reading.dominant;
                    intensity = reading.intensity;
                    trace.put(new JSONObject().put("stage", "appraisal").put("source", "PRODUCT")
                            .put("op", "CognitiveCompanion.appraisal().appraise").put("dominant", dominant)
                            .put("intensity", intensity).put("valence", reading.valence).put("arousal", reading.arousal)
                            .put("expectation_gap", reading.expectationGap));
                    // PRODUCT speech judgment (legacy CompanionPolicy gate) + gate observation in LEGACY/SHADOW.
                    boolean budget = true, quiet = false, past = memoryHits > 0;
                    CompanionPolicy.Gate gate = CompanionPolicy.dispatchGate(situation, budget, quiet, past, 45, false);
                    SpontaneousSpeechGate.Features features = SpontaneousSpeechIntegration.features(
                            situation, stage8, budget, -1f, false,
                            SpontaneousSpeechIntegration.embodiedReady(true, body), false, companion, now);
                    SpontaneousSpeechGate.Outcome shadow = SpontaneousSpeechIntegration.observe(
                            SpontaneousSpeechGate.Mode.SHADOW, features, gate);
                    SpontaneousSpeechGate.Outcome distilled = SpontaneousSpeechGate.inferDistilled(features);
                    legacyConsult = gate.consult();
                    legacyLocal = gate.local().name();
                    shadowDecision = shadow.decision().name();
                    policyDecision = distilled.decision().name();
                    policyHint = distilled.embodiedHint().name();
                    trace.put(new JSONObject().put("stage", "speech_policy").put("source", "PRODUCT")
                            .put("op", "CompanionPolicy.dispatchGate+SpontaneousSpeechIntegration").put("consult", gate.consult())
                            .put("local", gate.local().name()).put("shadow_decision", shadow.decision().name())
                            .put("shadow_mode", shadow.mode().name()).put("policy_eval_decision", distilled.decision().name())
                            .put("policy_eval_hint", distilled.embodiedHint().name()));
                    // PRODUCT EmbodiedBody (B+D hybrid; existing shipped ids). Win/loss events from observed synthetic
                    // frame; silent hints delivered through SpontaneousEmbodiedBridge (DISTILLED outcome only).
                    boolean win = text.contains("勝利") || text.contains("STAGE CLEAR");
                    boolean loss = text.contains("敗北") || text.contains("GAME OVER");
                    if (win || loss) {
                        body.event(new EmbodiedBody.Event(now, "replay:" + id + ":" + ei, win ? "win" : "loss",
                                activity, win ? "win" : "lose", win ? "win" : "loss", 1, 0, 0, false, false, false, true));
                    } else if (distilled.shouldEmbodySilently() && hooks.allowSpontaneous(activity)) {
                        SpontaneousEmbodiedBridge.deliver(body, distilled, now, activity, 1, false, false, 0, false);
                    } else {
                        body.event(new EmbodiedBody.Event(now, "replay:" + id + ":" + ei, "flash", activity,
                                "interesting", "focus", 1, 0, 0, false, false, false, true));
                    }
                    body.tick(now + 100, activity, false, false, 0, false);
                    trace.put(new JSONObject().put("stage", "body").put("source", "PRODUCT")
                            .put("op", "EmbodiedBody.event/tick(+SpontaneousEmbodiedBridge)").put("active", body.activeId())
                            .put("starts", body.stats().starts).put("invalid_id", body.stats().invalidId)
                            .put("blocked_inferred", body.stats().blockedInferred));
                    // PRODUCT API consult plan + DeepSeek wire format (NO network; loopback API tests cover HTTP).
                    String summary = text.isEmpty() ? (ev.has("user_chat") ? ev.getString("user_chat") : "静かな時間")
                            : text.substring(0, Math.min(40, text.length()));
                    List<String> mems = new ArrayList<>();
                    for (MemoryArchive.Hit h : hits) if (mems.size() < 2) mems.add(h.item().body());
                    DeepSeekContextBridge.SceneContext ctx = new DeepSeekContextBridge.SceneContext(activity, summary,
                            dominant, (float) Math.max(0, Math.min(1, intensity)), worldPrompt, mems);
                    DeepSeekContextBridge.RequestPlan plan = DeepSeekContextBridge.buildPlan(distilled, ctx);
                    int jsonLen = 0; String prefixSha = ""; String route = plan.route().name();
                    if (plan.shouldCallDeepSeek()) {
                        String guarded = hooks.guardProposal(plan.canonicalUserJson());
                        // The product guard is deterministic; the plan is rebuilt after the hook so a future
                        // personality/Stage 9 adapter sees the same canonical wire contract.
                        plan = DeepSeekContextBridge.buildPlan(distilled, ctx);
                        String userJson = plan.canonicalUserJson();
                        jsonLen = userJson.length();
                        prefixSha = sha(plan.systemPrompt());
                        JSONObject wire = DeepSeekProtocol.request("deepseek-flash", plan.systemPrompt(), userJson, "", false, false);
                        assertEquals("deepseek-flash", wire.getString("model"));
                        assertEquals("system", wire.getJSONArray("messages").getJSONObject(0).getString("role"));
                        assertNotNull(guarded);
                        apiPlans++;
                    } else {
                        assertEquals(DeepSeekContextBridge.Route.NONE, plan.route());
                        assertEquals("", plan.canonicalUserJson());
                    }
                    apiShouldCall = plan.shouldCallDeepSeek(); apiRoute = plan.route().name();
                    apiJsonLen = jsonLen; apiPrefixSha = prefixSha;
                    trace.put(new JSONObject().put("stage", "api_consult").put("source", "PRODUCT_PLAN+NO_NETWORK")
                            .put("op", "DeepSeekContextBridge.buildPlan+DeepSeekProtocol.request")
                            .put("should_call", plan.shouldCallDeepSeek()).put("route", route)
                            .put("max_tokens", plan.maxOutputTokens()).put("timeout_ms", plan.readTimeoutMs())
                            .put("json_len", jsonLen).put("prefix_sha256", prefixSha));
                }
                totalApiPlans += apiPlans;
                int bodyClips = body.stats().starts;
                totalBodyClips += bodyClips;
                if (hooks instanceof BaselineHooks) baselineRuns++; else variantRuns++;
                JSONObject run = new JSONObject().put("variant", hooks.name()).put("model_id", hooks.modelId())
                        .put("scenario", id).put("activity", activity)
                        .put("stages", trace.length()).put("trace", trace)
                        .put("metrics", new JSONObject().put("recognition_events", recognitionEvents)
                                .put("memory_hits_max", memoryHits).put("world_model_ops", worldModelOps)
                                .put("appraisal_dominant", dominant).put("appraisal_intensity", intensity)
                                .put("legacy_consult", legacyConsult).put("legacy_local", legacyLocal)
                                .put("shadow_decision", shadowDecision).put("policy_decision", policyDecision)
                                .put("policy_hint", policyHint).put("body_clips", bodyClips)
                                .put("body_sequence", new JSONArray(presented)).put("body_stats", body.stats().starts)
                                .put("api_plans_offered", apiPlans).put("api_should_call_last", apiShouldCall)
                                .put("api_route_last", apiRoute).put("api_json_len_last", apiJsonLen)
                                .put("api_prefix_sha_last", apiPrefixSha)
                                .put("stage8_degraded_last", lastStage8Degraded));
                runs.put(run);
                csv.append(hooks.name()).append(',').append(hooks.modelId()).append(',').append(id).append(',')
                        .append(activity).append(',').append(recognitionEvents).append(',').append(memoryHits).append(',')
                        .append(worldModelOps).append(',').append(dominant).append(',')
                        .append(String.format(java.util.Locale.ROOT, "%.2f", intensity))
                        .append(',').append(legacyConsult).append(',').append(legacyLocal).append(',')
                        .append(shadowDecision).append(',').append(policyDecision).append(',').append(policyHint).append(',')
                        .append(bodyClips).append(',').append(String.join(";", presented)).append(',')
                        .append(apiShouldCall).append(',').append(apiRoute).append(',').append(apiJsonLen).append(',')
                        .append(apiPrefixSha).append(',').append(trace.length()).append('\n');
                // Required stage coverage and product-vs-simulated labels for every scenario/variant.
                List<String> stages = new ArrayList<>();
                for (int ti = 0; ti < trace.length(); ti++) stages.add(trace.getJSONObject(ti).getString("stage"));
                for (String needed : List.of("recognition", "world_model", "memory_search", "appraisal", "speech_policy", "body", "api_consult")) {
                    assertTrue(hooks.name() + "/" + id + " missing stage " + needed + " in " + stages, stages.contains(needed));
                }
                for (int ti = 0; ti < trace.length(); ti++) {
                    String stage = trace.getJSONObject(ti).getString("stage");
                    String src = trace.getJSONObject(ti).getString("source");
                    if ("recognition".equals(stage) || "stage8_signals".equals(stage)) {
                        assertEquals("PRODUCT+SIMULATED_INPUT", src);
                    } else {
                        assertTrue("product stage expected: " + stage + " -> " + src, src.startsWith("PRODUCT"));
                    }
                }
            }
        }
        result.put("runs", runs);
        result.put("summary", new JSONObject().put("baseline_runs", baselineRuns).put("variant_runs", variantRuns)
                .put("scenarios", scenarios.length()).put("api_plans_offered", totalApiPlans)
                .put("body_clips", totalBodyClips).put("network_calls", 0).put("paid_api_calls", 0)
                .put("shadow_counters", new JSONObject().put("calls", SpontaneousSpeechGate.shadowCalls())
                        .put("agree", SpontaneousSpeechGate.shadowAgree())
                        .put("avoidedApi", SpontaneousSpeechGate.shadowAvoidedApi())));
        Files.write(out.resolve("REPLAY_TRACE.json"), result.toString(2).getBytes(StandardCharsets.UTF_8));
        Files.write(out.resolve("REPLAY_METRICS.csv"), csv.toString().getBytes(StandardCharsets.UTF_8));
        assertEquals(6, baselineRuns);
        assertEquals(6, variantRuns);
        assertTrue("shadow telemetry must record calls for every scenario event", SpontaneousSpeechGate.shadowCalls() >= 30);
    }
}
