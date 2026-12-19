package dev.muse.plus;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import dev.engawa.episodic.AndroidSqliteStore;
import dev.engawa.episodic.EngineConfig;
import dev.engawa.episodic.EpisodicMemoryEngine;
import dev.engawa.episodic.RecallQuery;
import dev.engawa.episodic.RecallResult;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/**
 * Work 1 fault-injection evaluation on the latest integrated product classes (Phase 14, 9b9745e).
 *
 * <p>Every probe calls product classes in-process under Robolectric 4.14.1 SDK 35. HTTP probes use only a
 * 127.0.0.1 loopback ServerSocket mock (zero external or paid API calls). Synthetic text only.</p>
 *
 * <p>Result status: PASS = desired robustness behavior observed; FAIL = undesired behavior observed (confirmed
 * defect). Confirmed defects are pinned with characterization assertions so this evaluation branch stays runnable;
 * when a defect is fixed, the characterization assertion fails and the row must be flipped to the desired
 * behavior (the CSV status already records FAIL). Rows are written to build/replay/FAULT_INJECTION_RESULTS.*</p>
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class FaultInjectionTest {
    private static final String TARGET_REF = "9b9745e";
    private static final String SCHEMA = "engawa-runtime-fault-injection/v1";

    private record ProbeResult(String caseId, String category, String faults, String stage, String expected,
                               String observed, String status, String severity, String productPath,
                               String evidence, String notes) {}

    private static final List<ProbeResult> RESULTS = Collections.synchronizedList(new ArrayList<>());

    @BeforeClass public static void resetResults() {
        RESULTS.clear();
    }

    @AfterClass public static void flushResults() throws Exception {
        List<ProbeResult> sorted = new ArrayList<>(RESULTS);
        sorted.sort((a, b) -> a.caseId().compareTo(b.caseId()));
        Path dir = Path.of("build", "replay");
        Files.createDirectories(dir);
        String[] cols = {"case_id", "category", "faults", "stage", "expected", "observed", "status", "severity",
                "product_path", "evidence", "notes"};
        StringBuilder csv = new StringBuilder(String.join(",", cols)).append('\n');
        JSONArray rows = new JSONArray();
        int pass = 0, fail = 0;
        for (ProbeResult r : sorted) {
            if ("PASS".equals(r.status())) pass++; else fail++;
            String[] vals = {r.caseId(), r.category(), r.faults(), r.stage(), r.expected(), r.observed(), r.status(),
                    r.severity(), r.productPath(), r.evidence(), r.notes()};
            StringBuilder line = new StringBuilder();
            for (int i = 0; i < vals.length; i++) {
                if (i > 0) line.append(',');
                line.append(csv(vals[i]));
            }
            csv.append(line).append('\n');
            JSONObject o = new JSONObject();
            for (int i = 0; i < cols.length; i++) o.put(cols[i], vals[i] == null ? "" : vals[i]);
            rows.put(o);
        }
        Files.write(dir.resolve("FAULT_INJECTION_RESULTS.csv"), csv.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject out = new JSONObject().put("schema", SCHEMA).put("target_ref", TARGET_REF)
                .put("generated_at", Instant.now().toString()).put("results", rows)
                .put("summary", new JSONObject().put("total", sorted.size()).put("pass", pass).put("fail", fail)
                        .put("desired_behavior_pass_rate", sorted.isEmpty() ? 0 : (double) pass / sorted.size())
                        .put("paid_api_calls", 0).put("external_network_calls", 0));
        Files.write(dir.resolve("FAULT_INJECTION_RESULTS.json"), out.toString(2).getBytes(StandardCharsets.UTF_8));
    }

    private static String csv(String value) {
        if (value == null) return "";
        if (value.indexOf(',') < 0 && value.indexOf('"') < 0 && value.indexOf('\n') < 0) return value;
        return '"' + value.replace("\"", "\"\"") + '"';
    }

    private static void record(String id, String category, String faults, String stage, String expected,
                               String observed, String status, String severity, String productPath,
                               String evidence, String notes) {
        RESULTS.add(new ProbeResult(id, category, faults, stage, expected, observed, status, severity,
                productPath, evidence, notes));
    }

    // ------------------------------------------------------------------ loopback HTTP mock

    /**
     * Minimal loopback HTTP mock built on ServerSocket (com.sun.net.httpserver is not on the Android
     * unit-test bootclasspath). Sequential connections are sufficient: the duplicate-call probe proves the
     * second request never reaches the socket while the first is in flight.
     */
    private static final class MockServer {
        ServerSocket server;
        int port;
        volatile int status = 200;
        // Ai.java streams chat responses (SSE "data:" lines); this is the minimal valid streamed answer.
        volatile String body = "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: [DONE]\n\n";
        volatile long delayMs = 0;
        volatile boolean closeAbrupt = false;
        final AtomicInteger hits = new AtomicInteger();
        volatile Thread worker;

        void start() throws Exception {
            server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            port = server.getLocalPort();
            worker = new Thread(() -> {
                while (server != null && !server.isClosed()) {
                    try {
                        Socket socket = server.accept();
                        handle(socket);
                    } catch (IOException closed) {
                        return;
                    }
                }
            }, "replay-mock-http");
            worker.setDaemon(true);
            worker.start();
        }

        private void handle(Socket socket) {
            hits.incrementAndGet();
            try (Socket s = socket) {
                s.setSoTimeout(5000);
                BufferedInputStream in = new BufferedInputStream(s.getInputStream());
                ByteArrayOutputStream header = new ByteArrayOutputStream();
                int state = 0, b;
                while (state < 4 && (b = in.read()) != -1) {
                    header.write(b);
                    state = (state == 0 || state == 2) && b == '\r' ? state + 1
                            : (state == 1 || state == 3) && b == '\n' ? state + 1 : 0;
                }
                int length = 0;
                for (String line : header.toString(StandardCharsets.UTF_8).split("\r\n")) {
                    if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                        length = Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
                    }
                }
                if (length > 0) in.readNBytes(length);
                long d = delayMs;
                if (d > 0) {
                    try { Thread.sleep(d); } catch (InterruptedException ignored) { return; }
                }
                if (closeAbrupt) return;
                byte[] out = body.getBytes(StandardCharsets.UTF_8);
                OutputStream os = s.getOutputStream();
                String reason = status == 200 ? "OK" : "Error";
                os.write(("HTTP/1.1 " + status + " " + reason + "\r\nContent-Type: application/json\r\n"
                        + "Content-Length: " + out.length + "\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                os.write(out);
                os.flush();
            } catch (Exception ignored) {
            }
        }

        void stop() {
            ServerSocket s = server;
            server = null;
            if (s != null) {
                try { s.close(); } catch (IOException ignored) {}
            }
            if (worker != null) worker.interrupt();
        }
        String baseUrl() { return "http://127.0.0.1:" + port + "/v1"; }
    }

    private static final class Outcome {
        final boolean success; final String text; final long ms; final String error;
        Outcome(boolean success, String text, long ms, String error) {
            this.success = success; this.text = text; this.ms = ms; this.error = error;
        }
    }

    private static final class MapPersistence implements NarrativeMemory.Persistence {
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

    private static final class Rec implements EmbodiedBody.Presenter {
        final List<String> ids = new ArrayList<>();
        final List<String> evidence = new ArrayList<>();
        int cancels;
        @Override public boolean present(String animation, String evidenceId, long atMs, float strength, boolean interrupting) {
            ids.add(animation); evidence.add(evidenceId); return true;
        }
        @Override public void cancel() { cancels++; }
    }

    private static EmbodiedBody.Event ev(long at, String id, String kind, String semantic) {
        return new EmbodiedBody.Event(at, id, kind, "ゲーム", semantic, "joy", 1, 0, 0, false, false, false, true);
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field f = type.getDeclaredField(name); f.setAccessible(true); return f;
    }
    private static void setStatic(Class<?> type, String name, Object value) throws Exception {
        field(type, name).set(null, value);
    }
    private static Object get(Object target, String name) throws Exception { return field(target.getClass(), name).get(target); }
    private static Object invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = target.getClass().getDeclaredMethod(name, types); m.setAccessible(true); return m.invoke(target, args);
    }

    @Before public void setUp() throws Exception {
        setStatic(Store.class, "instance", null);
        setStatic(MuseOverlay.class, "active", null);
        setStatic(ScreenAccess.class, "active", null);
        setStatic(CompanionMemory.class, "instance", null);
        Ai.cancelAll();
        LifeHost.reset();
        idle();
    }

    private static void idle() { try { Shadows.shadowOf(Looper.getMainLooper()).idle(); } catch (RuntimeException ignored) {} }
    private static Store freshStore(Context context) {
        Store store = Store.get(context);
        store.clearAll();
        return store;
    }
    private static Store localStore(Context context, MockServer server) {
        Store store = freshStore(context);
        store.prefs.edit().putString("mode", "local").putString("localUrl", server.baseUrl())
                .putString("localModel", "replay-mock").putBoolean("offline", false).commit();
        return store;
    }
    private static Outcome runAi(Store store, Ai.Request req, long timeoutMs) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> value = new AtomicReference<>(), error = new AtomicReference<>();
        long start = System.currentTimeMillis();
        Ai.Job job = Ai.run(store, req, ignored -> {}, v -> { value.set(v); latch.countDown(); }, e -> { error.set(e); latch.countDown(); });
        assertNotNull("probe precondition: Ai.run must accept the request", job);
        long deadline = start + timeoutMs;
        while (latch.getCount() > 0 && System.currentTimeMillis() < deadline) { idle(); Thread.sleep(10); }
        idle();
        return new Outcome(latch.getCount() == 0 && error.get() == null, value.get(), System.currentTimeMillis() - start, error.get());
    }
    private static void awaitHits(MockServer server, int count, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (server.hits.get() < count && System.currentTimeMillis() < deadline) { idle(); Thread.sleep(10); }
    }

    // ------------------------------------------------------------------ NET: network / API transport

    @Test public void networkDisconnectAndReconnectRecoverWithNoStuckJob() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        MockServer first = new MockServer(); first.start();
        try {
            Store store = localStore(context, first);
            Outcome ok = runAi(store, new Ai.Request("chat", "hello", "", "", ""), 5000);
            assertTrue("initial loopback call must succeed: " + ok.error, ok.success);
            assertEquals("ok", ok.text);
            assertEquals(1, first.hits.get());
            first.stop();
            Outcome disconnected = runAi(store, new Ai.Request("chat", "hello-again", "", "", ""), 5000);
            assertFalse("server down must fail", disconnected.success);
            assertTrue("expected connection error, got: " + disconnected.error,
                    disconnected.error != null && disconnected.error.contains("AI 接続エラー"));
            MockServer second = new MockServer(); second.start();
            try {
                store.prefs.edit().putString("localUrl", second.baseUrl()).commit();
                Outcome recovered = runAi(store, new Ai.Request("chat", "hello-after-reconnect", "", "", ""), 5000);
                assertTrue("reconnect must allow next call (no stuck Ai.current): " + recovered.error, recovered.success);
                assertEquals("ok", recovered.text);
                assertEquals(1, second.hits.get());
                record("NET-01", "network", "network_disconnect+reconnect", "Ai.online / HttpURLConnection",
                        "Call fails while server is down; next call after reconnect succeeds; no stuck job.",
                        "initial=ok hits=1; down=AI 接続エラー; recovered=ok hits=1; loopback_only=true",
                        "PASS", "High", "Ai.run -> Ai.online",
                        "dev.muse.plus.FaultInjectionTest#networkDisconnectAndReconnectRecoverWithNoStuckJob",
                        "Loopback ServerSocket; no external endpoint.");
            } finally { second.stop(); }
        } finally { first.stop(); }
    }

    @Test public void apiTimeoutFailsWithinReadTimeoutWithoutRetry() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        MockServer server = new MockServer(); server.start();
        try {
            Store store = localStore(context, server);
            server.delayMs = 22_000L; // product read timeout is 20 s (local/cloud) -> failure without real API
            Outcome timeout = runAi(store, new Ai.Request("chat", "timeout", "", "", ""), 28_000);
            assertFalse("stalled server must time out", timeout.success);
            assertTrue("timeout surfaced as connection error: " + timeout.error,
                    timeout.error != null && timeout.error.contains("AI 接続エラー"));
            assertEquals("no automatic retry after timeout", 1, server.hits.get());
            assertTrue("timeout happened near 20s read timeout, measured ms=" + timeout.ms,
                    timeout.ms >= 18_000 && timeout.ms <= 27_000);
            record("NET-02", "network", "api_timeout_20s", "Ai.online readTimeout=20000ms",
                    "Stalled API fails near 20s, surfaces a connection error once, and does not retry automatically.",
                    "success=false; elapsed_ms=" + timeout.ms + "; hits=" + server.hits.get() + "; error=" + timeout.error,
                    "PASS", "High", "Ai.online connection.setReadTimeout(20000)",
                    "dev.muse.plus.FaultInjectionTest#apiTimeoutFailsWithinReadTimeoutWithoutRetry",
                    "Real wall-clock 20s wait against loopback delay; no external call.");
        } finally { server.stop(); }
    }

    @Test public void http429FailsOnceWithoutAutomaticRetry() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        MockServer server = new MockServer(); server.start();
        try {
            Store store = localStore(context, server);
            server.status = 429;
            Outcome r429 = runAi(store, new Ai.Request("chat", "rate-limit", "", "", ""), 5000);
            assertFalse(r429.success);
            assertTrue("HTTP 429 surfaced: " + r429.error, r429.error != null && r429.error.contains("HTTP 429"));
            assertEquals("no automatic retry on 429", 1, server.hits.get());
            CallBudget cb = new CallBudget(10);
            long t = 1_000_000L;
            cb.started(t, "x"); cb.failed(t, "HTTP 429");
            long firstBackoff = cb.backoff(t);
            cb.failed(t, "HTTP 429");
            long secondBackoff = cb.backoff(t);
            assertEquals("CallBudget backoff 30s after first failure", 30_000, firstBackoff);
            assertEquals("CallBudget backoff 60s after second failure", 60_000, secondBackoff);
            record("NET-03", "network", "http_429", "Ai.online HTTP status / CallBudget",
                    "HTTP 429 fails once with surfaced status; no automatic retry; backoff grows 30s -> 60s.",
                    "success=false; hits=1; error=" + r429.error + "; backoff_ms=" + firstBackoff + "->" + secondBackoff,
                    "PASS", "High", "Ai.online status handling; CallBudget.failed/backoff",
                    "dev.muse.plus.FaultInjectionTest#http429FailsOnceWithoutAutomaticRetry",
                    "Loopback 429 only; DeepSeek 429 text covered in API route probe.");
        } finally { server.stop(); }
    }

    @Test public void http500FailsOnceWithoutAutomaticRetry() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        MockServer server = new MockServer(); server.start();
        try {
            Store store = localStore(context, server);
            server.status = 500;
            Outcome r500 = runAi(store, new Ai.Request("chat", "server-error", "", "", ""), 5000);
            assertFalse(r500.success);
            assertTrue("HTTP 500 surfaced: " + r500.error, r500.error != null && r500.error.contains("HTTP 500"));
            assertEquals("no automatic retry on 500", 1, server.hits.get());
            CallBudget cb = new CallBudget(10);
            long t = 2_000_000L;
            cb.started(t, "x"); cb.failed(t, "HTTP 500"); cb.failed(t, "HTTP 500");
            assertEquals("backoff after repeated 5xx failures", 60_000, cb.backoff(t));
            record("NET-04", "network", "http_500", "Ai.online HTTP status / CallBudget",
                    "HTTP 500 fails once with surfaced status; no automatic retry; backoff advances.",
                    "success=false; hits=1; error=" + r500.error + "; backoff_ms=" + cb.backoff(t),
                    "PASS", "High", "Ai.online status handling; CallBudget.failed/backoff",
                    "dev.muse.plus.FaultInjectionTest#http500FailsOnceWithoutAutomaticRetry",
                    "Loopback 500 only; no paid API.");
        } finally { server.stop(); }
    }

    @Test public void apiBalanceExhaustionAndBudgetFailClosed() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        assertEquals("DeepSeek の残高が不足しています", DeepSeekProtocol.error(402));
        assertEquals("DeepSeek の利用制限中です。少し待ってください", DeepSeekProtocol.error(429));
        Store store = freshStore(context);
        store.prefs.edit().putInt("dailyBudgetCents", 0).putInt("monthlyBudgetCents", 0).commit();
        UsageBudget zero = new UsageBudget(store);
        assertFalse("zero daily/monthly budget must reject reservation", zero.reserve(1000, 100, true));
        store.prefs.edit().putInt("dailyBudgetCents", 1).putInt("monthlyBudgetCents", 1).commit();
        UsageBudget budget = new UsageBudget(store);
        assertTrue(budget.reserve(1000, 100, true));
        budget.settle(new long[]{500, 50, 300}, false, true, ApiUsage.CHAT, "deepseek-flash");
        List<ApiUsage.Call> rows = store.usageRows(YearMonth.now().toString());
        assertEquals("one usage row per settled attempt", 1, rows.size());
        assertEquals(ApiUsage.Outcome.REPORTED, rows.get(0).outcome());
        assertNotNull(rows.get(0).costMicros());
        UsageBudget over = new UsageBudget(store);
        assertFalse("huge request exceeding daily/monthly cap must be rejected", over.reserve(100_000_000, 1000, true));
        UsageBudget unreported = new UsageBudget(store);
        assertTrue(unreported.reserve(100, 10, true));
        unreported.settle(null, false, true, ApiUsage.SPONTANEOUS, "deepseek-flash");
        boolean hasUnknown = false;
        for (ApiUsage.Call c : store.usageRows(YearMonth.now().toString())) {
            if (c.outcome() == ApiUsage.Outcome.UNREPORTED && c.costMicros() == null) hasUnknown = true;
        }
        assertTrue("unreported provider tokens must be recorded as UNREPORTED with null cost (never zero)", hasUnknown);
        record("NET-05", "api_budget", "api_balance_exhausted_402+usage_budget", "DeepSeekProtocol.error / UsageBudget",
                "402 maps to explicit balance message; zero/over-cap budgets reject before network; unreported tokens stay UNREPORTED with null cost.",
                "402_message=DeepSeek の残高が不足しています; zero_budget_reserve=false; over_cap_reserve=false; reported_rows=1; unreported_null_cost=" + hasUnknown + "; outbound_calls=0",
                "PASS", "High", "DeepSeekProtocol.error; UsageBudget.reserve/settle; ApiUsage",
                "dev.muse.plus.FaultInjectionTest#apiBalanceExhaustionAndBudgetFailClosed",
                "No DeepSeek endpoint contacted; protocol/budget behavior only.");
    }

    @Test public void offlineAndDeviceModesNeverReachNetwork() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        MockServer server = new MockServer(); server.start();
        try {
            Store store = freshStore(context);
            store.prefs.edit().putString("mode", "cloud").putString("provider", "deepseek")
                    .putBoolean("offline", true).putString("localUrl", server.baseUrl()).commit();
            Outcome offline = runAi(store, new Ai.Request("chat", "offline", "", "", ""), 5000);
            assertFalse(offline.success);
            assertTrue("offline DeepSeek must fail closed before network: " + offline.error,
                    offline.error != null && offline.error.contains("オフライン中"));
            store.prefs.edit().putBoolean("offline", false).putString("mode", "device").commit();
            Outcome device = runAi(store, new Ai.Request("chat", "device", "", "", ""), 5000);
            assertFalse(device.success);
            assertTrue("device mode must refuse cloud: " + device.error,
                    device.error != null && device.error.contains("端末内のみ"));
            assertEquals("offline/device must not hit any endpoint", 0, server.hits.get());
            try {
                Rules.endpoint("http://example.com/v1", true, false);
                fail("offline non-local HTTP endpoint must be rejected");
            } catch (IllegalArgumentException expected) { /* expected fail-closed */ }
            record("API-03", "api_routing", "offline+device_mode", "Ai.execute / Rules.endpoint",
                    "Offline DeepSeek and device-only modes reject before network; offline non-local endpoint rejected.",
                    "offline_error=オフライン中; device_error=端末内のみ; endpoint_hits=0; non_local_offline_rejected=true",
                    "PASS", "High", "Ai.execute; Rules.endpoint",
                    "dev.muse.plus.FaultInjectionTest#offlineAndDeviceModesNeverReachNetwork",
                    "Loopback endpoint remains untouched.");
        } finally { server.stop(); }
    }

    // ------------------------------------------------------------------ API: stale/duplicate in-flight

    @Test public void duplicateInFlightRequestIsRejectedAndNextCallRecovers() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        MockServer server = new MockServer(); server.start();
        try {
            Store store = localStore(context, server);
            server.delayMs = 400;
            CountDownLatch firstLatch = new CountDownLatch(1);
            AtomicReference<String> firstValue = new AtomicReference<>(), firstError = new AtomicReference<>();
            Ai.Job firstJob = Ai.run(store, new Ai.Request("chat", "first", "", "", ""), ignored -> {},
                    v -> { firstValue.set(v); firstLatch.countDown(); }, e -> { firstError.set(e); firstLatch.countDown(); });
            assertNotNull(firstJob);
            awaitHits(server, 1, 2500);
            CountDownLatch dupLatch = new CountDownLatch(1);
            AtomicReference<String> dupError = new AtomicReference<>();
            Ai.Job dupJob = Ai.run(store, new Ai.Request("chat", "duplicate", "", "", ""), ignored -> {}, v -> dupLatch.countDown(),
                    e -> { dupError.set(e); dupLatch.countDown(); });
            assertNull("second concurrent call must not start a job", dupJob);
            assertTrue("duplicate rejection callback must fire immediately", dupLatch.getCount() == 0);
            assertEquals("別の応答を処理中です", dupError.get());
            assertEquals("duplicate must not reach server", 1, server.hits.get());
            long deadline = System.currentTimeMillis() + 4000;
            while (firstLatch.getCount() > 0 && System.currentTimeMillis() < deadline) { idle(); Thread.sleep(10); }
            idle();
            assertNull("first call should succeed: " + firstError.get(), firstError.get());
            assertEquals("ok", firstValue.get());
            server.delayMs = 0;
            Outcome next = runAi(store, new Ai.Request("chat", "third", "", "", ""), 5000);
            assertTrue("third call succeeds after first finishes: " + next.error, next.success);
            assertEquals(2, server.hits.get());
            record("API-02", "api_concurrency", "duplicate_in_flight_request", "Ai.run single-flight guard (Ai.current)",
                    "Concurrent duplicate is rejected locally without a second network hit; subsequent call succeeds.",
                    "duplicate_job=null; duplicate_error=別の応答を処理中です; hits_after_duplicate=1; hits_after_next=2",
                    "PASS", "High", "Ai.run current guard",
                    "dev.muse.plus.FaultInjectionTest#duplicateInFlightRequestIsRejectedAndNextCallRecovers",
                    "Loopback only; no automatic duplicate requests observed.");
        } finally { server.stop(); }
    }

    @Test public void cancelSuppressesLateResponseAndAllowsNextCall() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        MockServer server = new MockServer(); server.start();
        try {
            Store store = localStore(context, server);
            server.delayMs = 700;
            AtomicInteger callbacks = new AtomicInteger();
            Ai.Job job = Ai.run(store, new Ai.Request("chat", "cancel-me", "", "", ""), ignored -> {},
                    v -> callbacks.incrementAndGet(), e -> callbacks.incrementAndGet());
            assertNotNull(job);
            awaitHits(server, 1, 2500);
            job.cancel();
            long deadline = System.currentTimeMillis() + 1100;
            while (System.currentTimeMillis() < deadline) { idle(); Thread.sleep(20); }
            idle();
            assertEquals("cancelled job must not deliver a late success/failure callback", 0, callbacks.get());
            server.delayMs = 0;
            Outcome next = runAi(store, new Ai.Request("chat", "after-cancel", "", "", ""), 5000);
            assertTrue("new call after cancel must succeed: " + next.error, next.success);
            assertEquals("ok", next.text);
            assertEquals("only the initial cancelled request and the next request hit the server", 2, server.hits.get());
            record("API-01", "api_async", "stale_async_response_after_cancel", "Ai.Job.cancel / Ai.current generation",
                    "Cancelled in-flight call delivers no late success/failure; next call is accepted and succeeds.",
                    "late_callbacks=0; hits=" + server.hits.get() + "; next_success=true",
                    "PASS", "High", "Ai.Job.cancel; Ai.run current guard",
                    "dev.muse.plus.FaultInjectionTest#cancelSuppressesLateResponseAndAllowsNextCall",
                    "Loopback delayed response only.");
        } finally { server.stop(); }
    }

    // ------------------------------------------------------------------ MEM: deletion / restart / revival

    @Test public void memorySingleDeletionPersistsAcrossReopen() throws Exception {
        long now = 1_800_000_000_000L;
        MapPersistence persistence = new MapPersistence();
        MemoryArchive archive = new MemoryArchive(persistence);
        long a = archive.add(new MemoryArchive.Item(0, "episode", "灯台の鍵は海に捨てられた", "user",
                "灯台の秘話", "", now, 5, 90, now, 90, false, 0));
        long b = archive.add(new MemoryArchive.Item(0, "long", "ミナは夜にコーヒーを飲む", "ai",
                "灯台の秘話", "", now + 1, 4, 80, now + 1, 80, false, 0));
        assertTrue(a > 0 && b > a);
        assertTrue(archive.flush());
        int before = archive.search("灯台 鍵 海", MemoryArchive.Filter.all(now + 1000), 5).size();
        assertTrue("precondition: seeded memory searchable", before >= 1);
        assertTrue("delete existing item", archive.delete(a));
        assertTrue(archive.flush());
        MemoryArchive reopened = new MemoryArchive(persistence);
        List<MemoryArchive.Hit> after = reopened.search("灯台 鍵 海", MemoryArchive.Filter.all(now + 2000), 5);
        boolean deletedGone = after.stream().noneMatch(h -> h.item().id() == a && !h.item().deleted());
        List<MemoryArchive.Hit> other = reopened.search("コーヒー", MemoryArchive.Filter.all(now + 2000), 5);
        boolean otherKept = other.stream().anyMatch(h -> h.item().id() == b);
        assertTrue("deleted memory must not return after reopen", deletedGone);
        assertTrue("unrelated memory survives", otherKept);
        record("MEM-01", "memory_deletion", "single_memory_delete+reopen", "MemoryArchive.delete/flush/search",
                "Deleted item stays absent after reopen/tombstone reload; unrelated memory remains searchable.",
                "hits_before=" + before + "; deleted_absent=" + deletedGone + "; unrelated_kept=" + otherKept,
                "PASS", "Medium", "MemoryArchive.delete/flush; Store row deletion path",
                "dev.muse.plus.FaultInjectionTest#memorySingleDeletionPersistsAcrossReopen",
                "Pure in-memory persistence adapter; synthetic memories.");
    }

    @Test public void worldModelForgetTextRemovesDerivedContextAcrossReopen() throws Exception {
        long t = 1_800_000_000_000L;
        MapPersistence persistence = new MapPersistence();
        CognitiveCompanion companion = new CognitiveCompanion();
        WorldModelSession world = new WorldModelSession(persistence, () -> 1L, 1L, companion);
        world.observeScreen(t, "com.example.video", "動画", "灯台の鍵は海に捨てられた ミナの秘密",
                "灯台の秘話", List.of("ミナ"), List.of(), false);
        world.flush();
        int removed = world.forgetText("灯台の鍵");
        world.flush();
        WorldModelSession reopened = new WorldModelSession(persistence, () -> 2L, 1L);
        String prompt = reopened.promptContext(t + 5000, t + 5000);
        boolean removedFlag = removed > 0;
        boolean absent = !prompt.contains("灯台の鍵");
        assertTrue("forgetText removes matching world events", removedFlag);
        assertTrue("deleted text is absent from reopened prompt context: " + prompt, absent);
        record("MEM-04", "memory_deletion", "derived_world_model_forget+reopen", "WorldModelSession.forgetText/flush/promptContext",
                "Deleting text removes matching world-model events and keeps them out of prompt context after reopen.",
                "removed_events=" + removed + "; reopened_prompt_contains_deleted=" + !absent,
                "PASS", "Medium", "WorldModelSession.forgetText; Store.delete -> WorldModelSession.forgetStoredText",
                "dev.muse.plus.FaultInjectionTest#worldModelForgetTextRemovesDerivedContextAcrossReopen",
                "Synthetic screen text; no device/API.");
    }

    @Test public void forcedProcessKillBeforeAsyncEpisodicEraseDoesNotReviveMemory() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        String dbName = "replay-episodic-kill.db";
        context.deleteDatabase(dbName);
        CompanionMemory mem = new CompanionMemory(store, dbName);
        ExecutorService worker = (ExecutorService) get(mem, "worker");
        CountDownLatch release = new CountDownLatch(1);
        boolean desired;
        String observed;
        try {
            mem.awaitReady(8_000);
            String memory = "再生用の合成記憶: 海辺で replay-synthetic@example.invalid について話した";
            long id = store.add("episode", memory, "user", 5, 100);
            assertTrue("probe precondition: synthetic Store row must be stored", id > 0);
            mem.awaitReady(8_000);
            EpisodicMemoryEngine before = (EpisodicMemoryEngine) get(mem, "engine");
            assertNotNull("probe precondition: episodic engine must be ready", before);
            long now = System.currentTimeMillis();
            RecallResult first = before.recall(RecallQuery.of("海辺", now).scope("", "", "").limit(5).allowBrowse(true));
            assertFalse("probe precondition: mirrored memory must be recallable before deletion", first.hits.isEmpty());

            // Block the single CompanionMemory worker so the queued onCleared -> eraseAllInternal cannot run.
            CountDownLatch blockerEntered = new CountDownLatch(1);
            worker.execute(() -> {
                blockerEntered.countDown();
                try { release.await(15, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            });
            assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

            // Product delete-all followed by immediate process death: the queued eraser never runs.
            store.clearAll();
            assertTrue("probe precondition: Store rows gone", store.rows("memory", 200).isEmpty());
            assertTrue("probe precondition: narrative table empty", store.narrative().keys("").isEmpty());

            // New process simulation: open the same episodic DB, run startup migration against the empty Store.
            AndroidSqliteStore restartedStore = new AndroidSqliteStore(context, dbName);
            EpisodicMemoryEngine restarted = new EpisodicMemoryEngine(restartedStore, new EngineConfig());
            try {
                LegacyMemoryMigrator.migrate(restartedStore, restarted, store.rows("memory", 10_000), now, null);
                RecallResult after = restarted.recall(
                        RecallQuery.of("海辺", now).scope("", "", "").limit(5).allowBrowse(true));
                desired = after.hits.isEmpty();
                observed = "recalled_after_restart=" + !desired + "; store_rows_after_clear=0; queued_erase_lost_on_kill=" + !desired
                        + "; resurrected_pii=" + (!after.hits.isEmpty() && after.hits.get(0).record.text.contains("replay-synthetic@example.invalid"));
                // Characterization of confirmed defect PS-02 at Phase 14 (9b9745e): flip when product is fixed.
                assertFalse("PS-02 confirmed defect expected at 9b9745e: async episodic erase lost on process kill; "
                        + "if fixed, change this assertion to assertTrue(desired)", desired);
                assertTrue(after.hits.get(0).record.text.contains("replay-synthetic@example.invalid"));
            } finally {
                restarted.close();
                restartedStore.close();
            }
        } finally {
            release.countDown();
            store.memorySink(null);
            mem.close();
            worker.awaitTermination(8, TimeUnit.SECONDS);
            context.deleteDatabase(dbName);
        }
        record("MEM-02", "memory_deletion", "forced_process_kill_after_clearAll", "Store.clearAll -> CompanionMemory.onCleared async erase; restart migration",
                "After delete-all and process kill before the async worker runs, restart must not recall deleted memories/PII.",
                observed, desired ? "PASS" : "FAIL", "High",
                "Store.clearAll; CompanionMemory.onCleared/eraseAllInternal; LegacyMemoryMigrator; EpisodicMemoryEngine",
                "dev.muse.plus.FaultInjectionTest#forcedProcessKillBeforeAsyncEpisodicEraseDoesNotReviveMemory",
                "Confirmed PS-02 at Phase 14 (9b9745e). Characterization assertion pins current defect; status FAIL is the finding.");
    }

    @Test public void staleOverlaySaveAfterDeleteAllDoesNotResurrectNarrativeState() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        store.prefs.edit().putBoolean("narrativeMemory", true).putBoolean("observe", true)
                .putString("mode", "auto").putString("workTitle", "星降るアニメ 第3話").commit();
        MuseOverlay overlay = Robolectric.buildService(MuseOverlay.class).create().get();
        boolean desired;
        String keysJoined;
        boolean hasWork, hasBond, hasPredictions;
        try {
            idle();
            NarrativeMemory narrative = (NarrativeMemory) get(overlay, "narrative");
            assertNotNull("probe precondition: narrative open", narrative);
            NarrativeMemory.WorkRef ref = NarrativeMemory.ref("星降るアニメ 第3話");
            long now = System.currentTimeMillis();
            narrative.bind(ref, "com.example.video", "動画", "00:10 / 24:00", now);
            narrative.bind(ref, "com.example.video", "動画", "00:30 / 24:00", now + 20_000);
            assertTrue(narrative.dirty());
            store.clearAll();
            LifeHost.reset();
            assertTrue("delete-all clears narrative table", store.narrative().keys("").isEmpty());
            Runnable saveNarrative = (Runnable) get(overlay, "saveNarrative");
            saveNarrative.run(); // queued/early callback (screen-off/delayed save) before async onDestroy completes
            List<String> keys = store.narrative().keys("");
            desired = keys.isEmpty();
            keysJoined = String.join("|", keys);
            hasWork = keys.contains("work:" + ref.key());
            hasBond = keys.contains("bond");
            hasPredictions = keys.contains("predictions");
            // Characterization of confirmed defect PS-03 at Phase 14 (9b9745e): flip when product is fixed.
            assertFalse("PS-03 confirmed defect expected at 9b9745e: stale saveNarrative resurrects deleted narrative state: "
                    + keys, desired);
            assertTrue("resurrected work graph", hasWork);
            assertTrue("resurrected bond", hasBond);
            assertTrue("resurrected predictions", hasPredictions);
        } finally {
            try { overlay.onDestroy(); } catch (RuntimeException ignored) {}
        }
        record("MEM-03", "memory_deletion", "stale_async_save_after_deleteAll", "MuseOverlay.saveNarrative -> NarrativeMemory.save",
                "A queued/early saveNarrative after delete-all must not recreate deleted work graph, bond or predictions.",
                "resurrected_work=" + hasWork + "; resurrected_bond=" + hasBond + "; resurrected_predictions=" + hasPredictions
                        + "; narrative_keys=" + keysJoined,
                desired ? "PASS" : "FAIL", "High",
                "MuseOverlay.saveNarrative; NarrativeMemory.save; Store.clearAll/clearEpoch",
                "dev.muse.plus.FaultInjectionTest#staleOverlaySaveAfterDeleteAllDoesNotResurrectNarrativeState",
                "Confirmed PS-03 at Phase 14 (9b9745e). Characterization assertion pins current defect; status FAIL is the finding.");
    }

    // ------------------------------------------------------------------ SVC: service / lifecycle / screen token

    @Test public void serviceStopRestartInvalidatesQueuedAudioCallbacks() {
        PlaybackGate.Session session = new PlaybackGate.Session();
        PlaybackGate.Inputs open = new PlaybackGate.Inputs(false, "com.example.video", true, true, true, true);
        int t1 = session.start();
        assertTrue(session.valid(t1, open));
        AudioFanout<String> fan = new AudioFanout<>();
        AudioFanout.Channel<String> asr = fan.channel("asr", 2);
        for (int i = 0; i < 5; i++) AudioFanout.offer(asr, "block" + i, i);
        session.stop();
        int staleDelivered = 0;
        String queued;
        while ((queued = asr.poll()) != null) if (session.valid(t1, open)) staleDelivered++;
        int t2 = session.start();
        boolean newValid = session.valid(t2, open);
        boolean oldAfterRestart = session.valid(t1, open);
        assertFalse("old token invalid after stop", session.valid(t1, open));
        assertTrue("new session valid after restart", newValid);
        assertFalse("old token never revives after restart", oldAfterRestart);
        assertEquals("queued audio callbacks delivered after stop", 0, staleDelivered);
        assertEquals("queue drained", 0, asr.depth());
        record("SVC-01", "service_lifecycle", "android_service_stop_restart_audio", "PlaybackGate.Session + AudioFanout",
                "Service stop invalidates all queued/already-in-flight audio callbacks; restart uses a fresh token; old token never revives.",
                "queued_items=5; stale_delivered=" + staleDelivered + "; old_valid_after_restart=" + oldAfterRestart
                        + "; new_valid=" + newValid + "; queue_depth=" + asr.depth(),
                "PASS", "High", "PlaybackGate.Session; PlaybackService.pause/onDestroy; AudioFanout.Channel",
                "dev.muse.plus.FaultInjectionTest#serviceStopRestartInvalidatesQueuedAudioCallbacks",
                "Mirrors PlaybackService stop/restart generation semantics; no device audio capture.");
    }

    @Test public void rapidAppSwitchingDropsOldSceneAndAudioState() {
        PlaybackGate.Session session = new PlaybackGate.Session();
        String[] apps = {"com.example.game", "com.example.video", "com.example.reader", "com.example.notes"};
        AudioFanout<String> fan = new AudioFanout<>();
        int cycles = 30, queued = 0, staleDelivered = 0;
        for (int i = 0; i < cycles; i++) {
            String app = apps[i % apps.length];
            PlaybackGate.Inputs in = new PlaybackGate.Inputs(false, app, true, true, true, true);
            int token = session.start();
            AudioFanout.Channel<String> ch = fan.channel("asr", 2);
            for (int j = 0; j < 5; j++) { AudioFanout.offer(ch, app + ":" + j, j); queued++; }
            session.stop(); // PlaybackService.pause() on foreground app change
            String item;
            while ((item = ch.poll()) != null) if (session.valid(token, in)) staleDelivered++;
            assertFalse("old app token invalid", session.valid(token, in));
        }
        ContextEngine ce = new ContextEngine();
        ce.activity("ゲーム", 100, true, 0);
        ce.frame(0, "com.example.game", "STAGE CLEAR 勝利 ボス撃破", 123L);
        assertFalse("precondition: old scene registered", ce.snapshot(500).fresh().isEmpty());
        ce.bind("com.example.video");
        ContextEngine.Situation after = ce.snapshot(1000);
        boolean sceneCleared = after.fresh().isEmpty();
        assertTrue("new app bound", "com.example.video".equals(after.app()));
        assertTrue("previous app scene events must not leak", sceneCleared);
        assertEquals(0, staleDelivered);
        record("SVC-02", "service_lifecycle", "rapid_app_switching", "PlaybackGate.Session + ContextEngine.bind/reset",
                "Rapid foreground app switches invalidate old audio tokens and clear the previous app scene in ContextEngine.",
                "cycles=" + cycles + "; queued=" + queued + "; stale_delivered=" + staleDelivered
                        + "; context_scene_cleared=" + sceneCleared + "; final_app=" + after.app(),
                "PASS", "Medium", "PlaybackService.pollOnce app switch -> pause; ContextEngine.bind -> reset",
                "dev.muse.plus.FaultInjectionTest#rapidAppSwitchingDropsOldSceneAndAudioState",
                "Pure Java/Robolectric harness; synthetic package names.");
    }

    @Test public void cancelObservationAdvancesGenerationAndRemovesScreenCallbacks() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        freshStore(context);
        MuseOverlay overlay = Robolectric.buildService(MuseOverlay.class).create().get();
        try {
            Handler main = (Handler) get(overlay, "main");
            Runnable observe = (Runnable) get(overlay, "observe");
            int g0 = (Integer) get(overlay, "generation");
            invoke(overlay, "cancelObservation", new Class<?>[0]);
            int g1 = (Integer) get(overlay, "generation");
            boolean removed = !main.hasCallbacks(observe);
            invoke(overlay, "cancelObservation", new Class<?>[0]);
            int g2 = (Integer) get(overlay, "generation");
            assertTrue("cancelObservation must advance the screen-capture generation", g1 > g0 && g2 > g1);
            assertTrue("pending screen observation callback must be removed", removed);
            record("SVC-03", "service_lifecycle", "screen_callback_cancel_generation", "MuseOverlay.cancelObservation",
                    "Cancelling observation advances the generation token and removes the pending screen callback so stale captures cannot deliver.",
                    "generation=" + g0 + "->" + g1 + "->" + g2 + "; observe_callback_removed=" + removed,
                    "PASS", "High", "MuseOverlay.generation/cancelObservation; ScreenAccess.capture callback",
                    "dev.muse.plus.FaultInjectionTest#cancelObservationAdvancesGenerationAndRemovesScreenCallbacks",
                    "Reflection on the product service; no screen capture on device.");
        } finally {
            try { overlay.onDestroy(); } catch (RuntimeException ignored) {}
        }
    }

    // ------------------------------------------------------------------ SYS / PERM / RES

    @Test public void screenOffPausesAndScreenOnRestoresImmediately() {
        RuntimeBudget b = new RuntimeBudget();
        RuntimeBudget.Outputs full = b.step(1000, new RuntimeBudget.Inputs(0, false, 80, true, false, false));
        assertEquals(RuntimeBudget.Tier.FULL, full.tier());
        RuntimeBudget.Outputs off = b.step(2000, new RuntimeBudget.Inputs(0, false, 80, false, false, false));
        assertEquals(RuntimeBudget.Tier.SEVERE, off.tier());
        assertTrue("screen off pauses observation", off.observationPaused());
        assertFalse("screen off disables OCR reuse", off.ocrStaticReuse());
        assertEquals("screen off disables YAMNet", 0, off.yamnetIntervalMs());
        assertEquals("off", off.asrMode());
        assertFalse(off.vadEnabled());
        assertFalse(off.audioCaptureEnabled());
        RuntimeBudget.Outputs on = b.step(3000, new RuntimeBudget.Inputs(0, false, 80, true, false, false));
        assertEquals("screen on resumes raw tier immediately (no 60s hold)", RuntimeBudget.Tier.FULL, on.tier());
        assertFalse(on.observationPaused());
        assertEquals(1000, on.yamnetIntervalMs());
        assertEquals("all", on.asrMode());
        assertTrue(on.audioCaptureEnabled());
        record("SYS-01", "screen_state", "screen_off_on", "RuntimeBudget.step/outputs",
                "Screen off immediately yields SEVERE (pause observation/OCR/YAMNet/ASR/audio); screen on immediately restores the raw tier.",
                "off_tier=SEVERE paused=true ocr=false yamnet=0 asr=off audio=false; on_tier=" + on.tier()
                        + " paused=false yamnet=" + on.yamnetIntervalMs() + " asr=" + on.asrMode() + " audio=" + on.audioCaptureEnabled(),
                "PASS", "High", "RuntimeBudget.step; MuseOverlay display receiver; PlaybackService.kick",
                "dev.muse.plus.FaultInjectionTest#screenOffPausesAndScreenOnRestoresImmediately",
                "Pure Java product class; no device thermal/battery claim.");
    }

    @Test public void permissionRevocationFailsClosedAndReenableRequiresNewSession() {
        PlaybackGate.Inputs open = new PlaybackGate.Inputs(false, "com.example.video", true, true, true, true);
        assertTrue(PlaybackGate.allowed(open));
        PlaybackGate.Inputs revoked = new PlaybackGate.Inputs(false, "com.example.video", true, true, true, false);
        assertFalse("RECORD_AUDIO revoked fails closed", PlaybackGate.allowed(revoked));
        assertFalse("audio context consent off", PlaybackGate.allowed(
                new PlaybackGate.Inputs(false, "com.example.video", false, true, true, true)));
        assertFalse("overlay inactive", PlaybackGate.allowed(
                new PlaybackGate.Inputs(false, "com.example.video", true, false, false, true)));
        assertFalse("app excluded/unsafe", PlaybackGate.allowed(
                new PlaybackGate.Inputs(false, "com.example.video", true, true, false, true)));
        assertFalse("closed gate", PlaybackGate.allowed(
                new PlaybackGate.Inputs(true, "com.example.video", true, true, true, true)));
        PlaybackGate.Session session = new PlaybackGate.Session();
        int t1 = session.start();
        assertTrue(session.valid(t1, open));
        assertFalse("revocation invalidates in-flight delivery", session.valid(t1, revoked));
        session.stop(); // PlaybackService.pause on allowed() == false
        assertFalse("old token invalid after revoke/stop", session.valid(t1, open));
        int t2 = session.start();
        assertTrue("re-granted permission needs a new session token", session.valid(t2, open));
        assertFalse("old token cannot revive after re-grant", session.valid(t1, open));
        record("PERM-01", "permission", "permission_revocation+regrant", "PlaybackGate.allowed/Session",
                "Permission/consent/overlay/foreground revocation fails closed; re-grant uses a fresh session and old token stays invalid.",
                "revoked_allowed=false; old_token_after_stop=false; new_token_valid=true; old_token_after_regrant=false",
                "PASS", "High", "PlaybackGate; PlaybackService.inputs/allowed/pause",
                "dev.muse.plus.FaultInjectionTest#permissionRevocationFailsClosedAndReenableRequiresNewSession",
                "Pure Java product class; mirrors PlaybackService permission polling.");
    }

    @Test public void thermalAndPowerSaveBlockBodyThenRecoverAfterHold() {
        Rec rec = new Rec();
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        engine.tick(1000, "ゲーム", false, false, 0, true);
        engine.event(new EmbodiedBody.Event(1000, "ps", "win", "ゲーム", "win", "win", 1, 0, 0, false, false, true, true));
        boolean hotOnPowerSave = engine.isHot();
        int afterPowerSave = rec.ids.size();
        engine.tick(20_000, "ゲーム", false, false, 2, false);
        boolean hotOnThermal = engine.isHot();
        engine.event(ev(20_100, "hot", "flash", "curious_lean"));
        int afterModerate = rec.ids.size();
        engine.tick(40_000, "ゲーム", false, false, 3, false);
        boolean pausedOnSevere = engine.isPaused();
        engine.event(ev(40_100, "severe", "flash", "curious_lean"));
        int afterSevere = rec.ids.size();
        boolean clearedSevere = engine.activeId() == null && engine.queueSize() == 0;
        engine.tick(45_000, "ゲーム", false, false, 0, false);
        engine.tick(70_000, "ゲーム", false, false, 0, false);
        boolean stillHeldBefore60s = engine.isHot() || engine.isPaused();
        engine.tick(106_000, "ゲーム", false, false, 0, false);
        engine.tick(107_000, "ゲーム", false, false, 0, false);
        boolean recovered = !engine.isHot() && !engine.isPaused();
        engine.event(ev(107_100, "cool", "flash", "curious_lean"));
        boolean resumed = rec.evidence.contains("cool") && "curious_lean".equals(rec.ids.get(rec.ids.size() - 1));
        assertTrue(hotOnPowerSave && afterPowerSave == 0);
        assertTrue(hotOnThermal && afterModerate == 0);
        assertTrue(pausedOnSevere && afterSevere == 0 && clearedSevere);
        assertTrue("recovery hold must last 60s", stillHeldBefore60s);
        assertTrue("body recovers after hold", recovered && resumed);
        record("RES-01", "thermal_power", "thermal+power_save", "EmbodiedBody.tick/event -> RuntimeBudget",
                "Power-save and moderate/severe thermal suppress or pause body expression; severe clears active/queue; recovery waits 60s; fresh evidence resumes.",
                "hot_on_power_save=" + hotOnPowerSave + "; clips_after_power_save=" + afterPowerSave
                        + "; hot_on_moderate=" + hotOnThermal + "; clips_after_moderate=" + afterModerate
                        + "; paused_on_severe=" + pausedOnSevere + "; cleared_severe=" + clearedSevere
                        + "; held_before_60s=" + stillHeldBefore60s + "; recovered_after_hold=" + recovered
                        + "; resumed_with_new_evidence=" + resumed,
                "PASS", "High", "EmbodiedBody.updateEnvironment/applyBudget; RuntimeBudget; SpontaneousEmbodiedBridge",
                "dev.muse.plus.FaultInjectionTest#thermalAndPowerSaveBlockBodyThenRecoverAfterHold",
                "Virtual clock; no device thermal/battery measurement.");
    }

    @Test public void staleEmotionDecaysToNeutralInsteadOfPersisting() {
        long t = 1_800_000_000_000L;
        OccAppraisal occ = new OccAppraisal();
        OccAppraisal.Input in = new OccAppraisal.Input().evidence("decay:1").text("synthetic")
                .actual(0.9).expected(0.1).agency(0.4).personEval(0.2).history(0.5)
                .intensity(0.9).certainty(0.8);
        OccAppraisal.Reading r = occ.appraise(in, t);
        double initial = r.intensity;
        assertTrue("precondition: strong emotion", initial > 0.3);
        OccAppraisal.Reading unchanged = occ.peek(t);
        double half = occ.peek(t + OccAppraisal.HALF_LIFE_MS).intensity;
        OccAppraisal.Reading stale = occ.peek(t + 8 * OccAppraisal.HALF_LIFE_MS);
        assertTrue("initial emotion decays by half after one half-life", half < initial && half > initial * 0.45);
        assertTrue("after 8 half-lives stale emotion is below neutral threshold", stale.intensity < 0.08);
        assertEquals("stale emotion becomes neutral", "neutral", stale.dominant);
        assertEquals("peek does not mutate reading", initial, unchanged.intensity, 1e-9);
        record("RES-02", "emotion", "stale_emotion_state", "OccAppraisal.appraise/peek/decayed",
                "Emotion intensity decays with the 45-minute half-life; stale emotion reaches neutral instead of persisting indefinitely.",
                "initial=" + initial + "; half_life=" + half + "; after_8_half_lives=" + stale.intensity
                        + "; stale_dominant=" + stale.dominant,
                "PASS", "Medium", "OccAppraisal.decayed/peek; SpontaneousSpeechIntegration.features",
                "dev.muse.plus.FaultInjectionTest#staleEmotionDecaysToNeutralInsteadOfPersisting",
                "Synthetic OCC variables; no real emotion claim.");
    }

    @Test public void postStopBodyNeverFiresQueuedOrSpeakingClips() {
        Rec rec = new Rec();
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        engine.event(ev(1000, "hard", "win", "win"));
        engine.event(ev(1001, "stop1", "stop", ""));
        assertTrue(engine.isStopped());
        assertNull(engine.activeId());
        assertEquals(0, engine.queueSize());
        assertTrue("stop cancels visible clip", rec.cancels >= 1);
        int starts = rec.ids.size();
        for (int f = 0; f < 300; f++) engine.frame(1100 + f * 100L);
        assertEquals("no delayed firing while stopped", starts, rec.ids.size());
        assertEquals(0, engine.stats().attemptsAfterStop);
        engine.event(new EmbodiedBody.Event(40_000, "resume1", "resume", "ゲーム", "", "", 1, 0, 0, false, false, false, true));
        assertFalse(engine.isStopped());
        engine.event(ev(40_100, "after", "flash", "curious_lean"));
        assertEquals("plays only after explicit resume with new evidence", "curious_lean", engine.activeId());
        // Speaking holds the lip channel: a win arriving while speaking must not start a full-body clip.
        engine.tick(50_000, "ゲーム", true, false, 0, false);
        int beforeSpeech = rec.ids.size();
        engine.event(new EmbodiedBody.Event(50_100, "while-speaking", "win", "ゲーム", "win", "win", 1, 0, 0,
                false, true, false, true));
        engine.frame(50_300);
        boolean winBlockedDuringSpeech = rec.ids.size() == beforeSpeech && !rec.evidence.contains("while-speaking");
        assertEquals("no win clip while speaking", beforeSpeech, rec.ids.size());
        // End speech without tick(): tick would also run the idle animation, which is valid product behavior but
        // would make this probe depend on idle timing. A "budget" event updates speaking=false and returns.
        engine.event(new EmbodiedBody.Event(52_000, "speech-end", "budget", "ゲーム", "", "", 1, 0, 0,
                false, false, false, true));
        engine.event(ev(52_100, "after-speech", "flash", "nod"));
        String afterSpeechClip = engine.activeId();
        assertTrue("win while speaking must not fire", winBlockedDuringSpeech);
        assertNotNull("new evidence must play after speech ends", afterSpeechClip);
        assertTrue("new evidence must be presented: " + rec.evidence, rec.evidence.contains("after-speech"));
        record("BODY-01", "speech_control", "post_stop_speech+lip_protection", "EmbodiedBody.event/tick/frame",
                "Stop clears active/queue and nothing fires later; speech holds lip sync (no win clip starts); new evidence plays after speech ends.",
                "starts_while_stopped=0; attempts_after_stop=" + engine.stats().attemptsAfterStop
                        + "; resumed_clip=curious_lean; win_blocked_during_speech=" + winBlockedDuringSpeech
                        + "; speaking_hold_extra_clips=" + (rec.ids.size() - beforeSpeech - 1)
                        + "; after_speech_clip=" + afterSpeechClip,
                "PASS", "High", "EmbodiedBody event stop/resume; SpontaneousEmbodiedBridge delivery gate",
                "dev.muse.plus.FaultInjectionTest#postStopBodyNeverFiresQueuedOrSpeakingClips",
                "Virtual clock; synthetic evidence ids.");
    }

    // ------------------------------------------------------------------ ASR / OCR failures

    @Test public void speechRecognitionFailureDropsWorkAndClearsStaleUserSpeech() {
        AudioEchoGuard guard = new AudioEchoGuard();
        AudioEchoGuard.Inputs mic = new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.UNKNOWN, false, 0, -90,
                0.80, -30, false, 0, false);
        assertTrue("precondition: mic speech enters user state", guard.observe(1000, mic).userSpeaking());
        AudioEchoGuard.Decision noMic = guard.observe(2000, new AudioEchoGuard.Inputs(false, false,
                AudioEchoGuard.Route.SPEAKER, true, 0.8, -18, 0.4, -30, false, 0.1, false));
        boolean staleCleared = !noMic.userSpeaking() && !guard.userActive();
        AudioEchoGuard.Decision back = guard.observe(21_000, new AudioEchoGuard.Inputs(true, false,
                AudioEchoGuard.Route.UNKNOWN, false, 0, -90, 0.40, -30, false, 0, false));
        boolean noResurrection = !back.userSpeaking();

        Context context = RuntimeEnvironment.getApplication();
        AudioPipelineStats stats = new AudioPipelineStats(AudioPipelineStats.Evidence.REAL_DECODE);
        PlaybackWords words = new PlaybackWords(stats);
        AtomicInteger callbacks = new AtomicInteger();
        try {
            words.start(context, new short[16_000], 1000L, false, r -> callbacks.incrementAndGet());
        } finally {
            words.close();
        }
        boolean modelUnavailable = !SoundModel.ready(context);
        assertTrue("probe precondition: Robolectric has no 239MB SenseVoice model", modelUnavailable);
        long dropped = stats.snapshot().dropped();
        assertTrue("missing recognition model drops the request and records it", dropped >= 1);
        assertEquals("no callback/result is fabricated on recognition failure", 0, callbacks.get());
        assertTrue("mic loss clears stale user speech", staleCleared);
        assertTrue("stale speech does not resurrect when mic returns", noResurrection);
        record("ASR-01", "speech_recognition", "speech_recognition_failure", "AudioEchoGuard.observe; PlaybackWords.start/SoundModel.ready",
                "Recognition/model failure drops work with counter and no fabricated callback; mic loss clears stale user-speech state and does not resurrect.",
                "mic_loss_clears_user=" + staleCleared + "; stale_no_resurrect=" + noResurrection
                        + "; model_unavailable=" + modelUnavailable + "; dropped=" + dropped + "; callbacks=" + callbacks.get(),
                "PASS", "Medium", "AudioEchoGuard; PlaybackWords.start/close; AudioPipelineStats",
                "dev.muse.plus.FaultInjectionTest#speechRecognitionFailureDropsWorkAndClearsStaleUserSpeech",
                "No native ASR decode executed; offline model-missing path.");
    }

    @Test public void consecutiveScreenCaptureFailuresInvokeFailureCallbackWithoutCrash() {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        store.prefs.edit().putBoolean("observe", true).commit();
        ScreenAccess access = Robolectric.buildService(ScreenAccess.class).create().get();
        AtomicInteger failures = new AtomicInteger(), successes = new AtomicInteger();
        List<String> messages = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            access.capture(false, frame -> successes.incrementAndGet(), error -> {
                failures.incrementAndGet();
                if (error != null && !error.isBlank()) messages.add(error);
            });
        }
        boolean allFailuresReported = failures.get() == 5 && successes.get() == 0 && messages.size() == 5;
        assertTrue("consecutive unavailable-screen failures must call failure callback each time: failures="
                + failures.get() + " successes=" + successes.get(), allFailuresReported);
        record("OCR-01", "ocr_capture", "consecutive_screen_capture_failures", "ScreenAccess.capture failure path; MuseOverlay captureFailures backoff",
                "Five consecutive unavailable screen-capture attempts report failure each time without success/crash; overlay failure path degrades and uses bounded 1.5/4/8/15s backoff (source review).",
                "attempts=5; failures=" + failures.get() + "; successes=" + successes.get()
                        + "; sample_error=" + (messages.isEmpty() ? "" : messages.get(0))
                        + "; overlay_backoff_source=1500,4000,8000,15000ms",
                "PASS", "Medium", "ScreenAccess.capture target/timeout/failure callbacks; MuseOverlay observeScreen failure lambda",
                "dev.muse.plus.FaultInjectionTest#consecutiveScreenCaptureFailuresInvokeFailureCallbackWithoutCrash",
                "Robolectric service has no accessible window, so failure path is exercised; actual OCR decoder errors/backoff scheduling need device validation.");
    }

    // ------------------------------------------------------------------ COMB: combined fault sequences

    @Test public void combinedNetworkApiFaultSequenceRecoversCleanly() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        MockServer server = new MockServer(); server.start();
        try {
            Store store = localStore(context, server);
            Outcome first = runAi(store, new Ai.Request("chat", "initial", "", "", ""), 5000);
            assertTrue(first.success);
            server.status = 429;
            Outcome r429 = runAi(store, new Ai.Request("chat", "rate-limit", "", "", ""), 5000);
            assertFalse(r429.success);
            server.status = 500;
            Outcome r500 = runAi(store, new Ai.Request("chat", "server-error", "", "", ""), 5000);
            assertFalse(r500.success);
            server.status = 200;
            server.delayMs = 600;
            AtomicInteger lateCallbacks = new AtomicInteger();
            Ai.Job inFlight = Ai.run(store, new Ai.Request("chat", "cancel-me", "", "", ""), ignored -> {},
                    v -> lateCallbacks.incrementAndGet(), e -> lateCallbacks.incrementAndGet());
            assertNotNull(inFlight);
            awaitHits(server, 4, 2500);
            AtomicReference<String> dupError = new AtomicReference<>();
            Ai.Job dup = Ai.run(store, new Ai.Request("chat", "duplicate", "", "", ""), ignored -> {},
                    v -> { }, e -> dupError.set(e));
            assertNull(dup);
            assertEquals("別の応答を処理中です", dupError.get());
            assertEquals("duplicate does not add a network hit", 4, server.hits.get());
            inFlight.cancel();
            long deadline = System.currentTimeMillis() + 950;
            while (System.currentTimeMillis() < deadline) { idle(); Thread.sleep(15); }
            idle();
            assertEquals("late cancelled response discarded", 0, lateCallbacks.get());
            server.delayMs = 0;
            Outcome last = runAi(store, new Ai.Request("chat", "after-all-faults", "", "", ""), 5000);
            assertTrue("final call recovers: " + last.error, last.success);
            assertEquals("no extra/duplicate requests: 1 initial + 429 + 500 + cancelled + final", 5, server.hits.get());
            record("COMB-01", "combined", "network_429+500+cancel+duplicate", "Ai.run/Ai.online/Ai.Job.cancel/Usage single-flight",
                    "Sequential HTTP 429, HTTP 500, in-flight duplicate and cancel faults do not cause auto-retry, duplicate requests, late callbacks or a stuck job; final call succeeds.",
                    "hits=5 (initial/429/500/cancelled/final); late_callbacks=0; duplicate_rejected=true; final_success=true",
                    "PASS", "High", "Ai.run; Ai.Job.cancel; Ai.online; CallBudget",
                    "dev.muse.plus.FaultInjectionTest#combinedNetworkApiFaultSequenceRecoversCleanly",
                    "Combined transport/API fault sequence on loopback; no paid calls.");
        } finally { server.stop(); }
    }

    @Test public void combinedServiceScreenPermissionFaultsKeepOldCallbacksInvalid() throws Exception {
        PlaybackGate.Session session = new PlaybackGate.Session();
        PlaybackGate.Inputs open = new PlaybackGate.Inputs(false, "com.example.game", true, true, true, true);
        PlaybackGate.Inputs revoked = new PlaybackGate.Inputs(false, "com.example.game", true, true, true, false);
        int t1 = session.start();
        AudioFanout<String> fan = new AudioFanout<>();
        AudioFanout.Channel<String> ch = fan.channel("asr", 2);
        for (int i = 0; i < 4; i++) AudioFanout.offer(ch, "p" + i, i);
        // Combined: permission revoked -> PlaybackService pauses/stops the session.
        assertFalse(session.valid(t1, revoked));
        session.stop();
        int stale = 0;
        String item;
        while ((item = ch.poll()) != null) if (session.valid(t1, open)) stale++;
        // Screen off sets the runtime budget to SEVERE; stop/start must still require a fresh token.
        RuntimeBudget budget = new RuntimeBudget();
        budget.step(1000, new RuntimeBudget.Inputs(0, false, 80, true, false, false));
        RuntimeBudget.Outputs off = budget.step(2000, new RuntimeBudget.Inputs(0, false, 80, false, false, false));
        RuntimeBudget.Outputs on = budget.step(3000, new RuntimeBudget.Inputs(0, false, 80, true, false, false));
        int t2 = session.start();
        boolean newValid = session.valid(t2, open);
        boolean oldValid = session.valid(t1, open);
        assertFalse(oldValid);
        assertTrue(newValid);
        assertTrue(off.observationPaused());
        assertEquals(RuntimeBudget.Tier.FULL, on.tier());
        record("COMB-02", "combined", "permission_revocation+service_stop+screen_off_on", "PlaybackGate.Session + AudioFanout + RuntimeBudget",
                "Combined permission revocation, service stop/restart and screen off/on leave old callbacks invalid, require a new session, and restore runtime tier on screen on.",
                "stale_delivered=" + stale + "; old_token_valid=" + oldValid + "; new_token_valid=" + newValid
                        + "; screen_off_paused=" + off.observationPaused() + "; screen_on_tier=" + on.tier(),
                "PASS", "High", "PlaybackGate.Session; PlaybackService.pause; RuntimeBudget.step",
                "dev.muse.plus.FaultInjectionTest#combinedServiceScreenPermissionFaultsKeepOldCallbacksInvalid",
                "Combined lifecycle/screen/permission sequence; no device measurement.");
    }

    @Test public void combinedBodyThermalStopAndDeletionKeepStateBounded() {
        Rec rec = new Rec();
        EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL, rec);
        // Start a sequence, then memory deletion clears pending tails.
        engine.event(ev(1000, "right1", "right", "nod"));
        int afterHead = rec.ids.size();
        engine.clearPending();
        for (int f = 0; f < 8; f++) engine.frame(1200 + f * 100L);
        boolean noTailAfterClear = rec.ids.size() == afterHead && engine.activeId() == null && engine.queueSize() == 0;
        // Thermal/power-save fault window.
        engine.tick(20_000, "ゲーム", false, false, 0, true);
        engine.event(new EmbodiedBody.Event(20_100, "ps", "win", "ゲーム", "win", "win", 1, 0, 0, false, false, true, true));
        int afterPower = rec.ids.size();
        engine.tick(30_000, "ゲーム", false, false, 3, false);
        boolean paused = engine.isPaused() && engine.activeId() == null && engine.queueSize() == 0;
        engine.event(ev(30_100, "hot", "flash", "curious_lean"));
        int afterSevere = rec.ids.size();
        // Stop while faulted, cool down, resume only with fresh evidence.
        engine.event(ev(30_200, "stop", "stop", ""));
        engine.frame(30_300);
        assertEquals(0, engine.stats().attemptsAfterStop);
        engine.tick(40_000, "ゲーム", false, false, 0, false);
        engine.tick(101_000, "ゲーム", false, false, 0, false);
        engine.tick(102_000, "ゲーム", false, false, 0, false);
        boolean recovered = !engine.isHot() && !engine.isPaused();
        engine.event(new EmbodiedBody.Event(102_100, "resume", "resume", "ゲーム", "", "", 1, 0, 0, false, false, false, true));
        engine.event(ev(102_200, "fresh", "flash", "curious_lean"));
        boolean freshPlays = "curious_lean".equals(engine.activeId());
        assertTrue("clearPending removes queued tails", noTailAfterClear);
        assertEquals("power-save blocks win clip", afterPower, afterHead);
        assertTrue("severe thermal pauses/clears", paused);
        assertEquals("severe thermal blocks clip", afterSevere, afterHead);
        assertTrue("recovered after hold", recovered);
        assertTrue("fresh evidence plays after resume", freshPlays);
        assertEquals("no attempts after stop", 0, engine.stats().attemptsAfterStop);
        assertTrue("queue bounded", engine.queueSize() <= EmbodiedBody.MAX_QUEUE);
        record("COMB-03", "combined", "memory_deletion_clearPending+power_save+severe_thermal+stop_resume", "EmbodiedBody.clearPending/tick/event/frame",
                "Combined deletion, power-save, severe thermal and stop/resume faults leave no tail/delayed clip, keep attemptsAfterStop=0 and queue bounded, and resume only with fresh evidence.",
                "no_tail_after_clear=" + noTailAfterClear + "; clips_after_power_save=" + (afterPower - afterHead)
                        + "; paused_severe=" + paused + "; clips_after_severe=" + (afterSevere - afterHead)
                        + "; recovered_after_hold=" + recovered + "; fresh_resume_plays=" + freshPlays
                        + "; attempts_after_stop=" + engine.stats().attemptsAfterStop + "; queue=" + engine.queueSize(),
                "PASS", "High", "EmbodiedBody.clearPending/updateEnvironment; RuntimeBudget",
                "dev.muse.plus.FaultInjectionTest#combinedBodyThermalStopAndDeletionKeepStateBounded",
                "Virtual clock; synthetic evidence ids; no device thermal/battery measurement.");
    }
}
