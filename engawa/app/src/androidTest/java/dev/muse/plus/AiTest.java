package dev.muse.plus;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class AiTest {
    @Test public void observationImageUsesLocalMockWithoutCloud() throws Exception {
        Store store = Store.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        var prefs = store.prefs;
        String oldMode = prefs.getString("mode", null), oldUrl = prefs.getString("localUrl", null);
        boolean oldOffline = store.flag("offline"), oldVision = store.flag("localVision"), oldObserveVision = store.flag("observeVision");
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(20000);
            AtomicReference<Throwable> error = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try (var client = server.accept()) {
                    client.setSoTimeout(15000);
                    var in = new java.io.BufferedInputStream(client.getInputStream());
                    var headers = new java.io.ByteArrayOutputStream();
                    int state = 0, value;
                    while (state < 4 && (value = in.read()) != -1) {
                        headers.write(value);
                        state = (state == 0 || state == 2) && value == '\r' ? state + 1
                                : (state == 1 || state == 3) && value == '\n' ? state + 1 : 0;
                    }
                    String header = headers.toString(StandardCharsets.UTF_8);
                    assertFalse(header.toLowerCase(java.util.Locale.ROOT).contains("authorization:"));
                    int length = 0;
                    for (String line : header.split("\r\n")) if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:"))
                        length = Integer.parseInt(line.substring(line.indexOf(':') + 1).strip());
                    String body = new String(in.readNBytes(length), StandardCharsets.UTF_8);
                    var sent = new org.json.JSONObject(body);
                    assertEquals("data:image/jpeg;base64,YWJj", sent.getJSONArray("messages").getJSONObject(1)
                            .getJSONArray("content").getJSONObject(1).getJSONObject("image_url").getString("url"));
                    byte[] reply = "{\"choices\":[{\"message\":{\"content\":\"{\\\"act\\\":\\\"wait\\\",\\\"score\\\":0,\\\"text\\\":\\\"\\\"}\"}}]}".getBytes(StandardCharsets.UTF_8);
                    var output = client.getOutputStream();
                    output.write(("HTTP/1.1 200 OK\r\nContent-Length: " + reply.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    output.write(reply);
                    output.flush();
                } catch (Throwable failure) { error.set(failure); }
            });
            worker.start();
            prefs.edit().putString("mode", "local").putBoolean("offline", true).putBoolean("localVision", true)
                    .putBoolean("observeVision", true).putString("localUrl", "http://127.0.0.1:" + server.getLocalPort() + "/v1").commit();
            String reply = request(store, new Ai.Request("observe", "", "test screen", "", "YWJj"), null);
            worker.join(20000);
            assertFalse(worker.isAlive());
            if (error.get() != null) throw new AssertionError("mock server failed", error.get());
            assertEquals("wait", new org.json.JSONObject(reply).getString("act"));
        } finally {
            prefs.edit().putString("mode", oldMode).putString("localUrl", oldUrl).putBoolean("offline", oldOffline)
                    .putBoolean("localVision", oldVision).putBoolean("observeVision", oldObserveVision).commit();
        }
    }
    @Test public void mockAndOfflineLoopbackStreamThenShowConnectionError() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Store store = Store.get(instrumentation.getTargetContext());
        var prefs = store.prefs;
        String oldMode = prefs.getString("mode", null);
        String oldUrl = prefs.getString("localUrl", null);
        boolean hadOffline = prefs.contains("offline");
        boolean oldOffline = store.flag("offline");

        try {
            prefs.edit().putString("mode", "mock").apply();
            String mock = request(store, new Ai.Request("chat", "hello", "", "", ""), null);
            assertTrue(mock, mock.startsWith("【モック】"));
            var silent = new org.json.JSONObject(request(store, new Ai.Request(
                    "observe", "", "別の画面内容", "", ""), null));
            var engaged = new org.json.JSONObject(request(store, new Ai.Request(
                    "observe", "", "ガウスの法則", "", ""), null));
            assertEquals("wait", silent.getString("act"));
            assertEquals("question", engaged.getString("act"));
            var simulated = ObservationDecision.parse(request(store, new Ai.Request(
                    "observe", "", "【模擬勝利】", "", ""), null));
            assertEquals("ゲーム", Rules.activityMode("自動", simulated.activity(), simulated.activityConfidence()));
            assertEquals("win", Rules.silentEmotion(simulated.action(), simulated.score(), simulated.emotion()));
            AtomicReference<Throwable> serverError = new AtomicReference<>();
            int port;
            try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                port = server.getLocalPort();
                server.setSoTimeout(15000);
                Thread worker = new Thread(() -> {
                    try (var client = server.accept()) {
                        client.setSoTimeout(10000);
                        var reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                        assertEquals("POST /v1/chat/completions HTTP/1.1", reader.readLine());
                        int contentLength = 0;
                        for (String header; !(header = reader.readLine()).isEmpty();) {
                            String normalized = header.toLowerCase(java.util.Locale.ROOT);
                            assertFalse(normalized.startsWith("authorization:"));
                            if (normalized.startsWith("content-length:")) {
                                contentLength = Integer.parseInt(header.substring(header.indexOf(':') + 1).strip());
                            }
                        }
                        assertTrue(contentLength > 0);
                        // This test request uses UTF-8; send a response after the client has written its body.
                        StringBuilder sent = new StringBuilder();
                        while (sent.toString().getBytes(StandardCharsets.UTF_8).length < contentLength) {
                            int next = reader.read();
                            if (next < 0) throw new java.io.EOFException();
                            sent.append((char) next);
                        }
                        assertTrue(sent.toString().contains("hello"));
                        byte[] body = ("data: {\"choices\":[{\"delta\":{\"content\":\"確認\"}}]}\n\n"
                                + "data: {\"choices\":[{\"delta\":{\"content\":\"完了\"}}]}\n\n"
                                + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
                        client.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n"
                                + "Connection: close\r\nContent-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                        client.getOutputStream().write(body);
                        client.getOutputStream().flush();
                    } catch (Throwable error) { serverError.set(error); }
                });
                worker.start();
                // Even when cloud is selected, offline forces the local transport.
                prefs.edit().putString("mode", "cloud").putBoolean("offline", true)
                        .putString("localUrl", "http://127.0.0.1:" + port + "/v1").apply();
                AtomicReference<String> progress = new AtomicReference<>("");
                assertEquals("確認完了", request(store, new Ai.Request("chat", "hello", "", "", ""), progress));
                assertEquals("確認完了", progress.get());
                worker.join(16000);
                assertFalse(worker.isAlive());
                assertNull(serverError.get());
            }
            String failure = request(store, new Ai.Request("chat", "hello", "", "", ""), null);
            assertTrue(failure, failure.startsWith("エラー:AI 接続エラー"));
        } finally {
            var reset = prefs.edit().putString("mode", oldMode).putString("localUrl", oldUrl);
            if (hadOffline) reset.putBoolean("offline", oldOffline); else reset.remove("offline");
            reset.apply();
        }
    }

    private static String request(Store store, Ai.Request req, AtomicReference<String> progress) throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var finished = new CountDownLatch(1);
        var answer = new AtomicReference<String>();
        instrumentation.runOnMainSync(() -> Ai.run(store, req, part -> {
            if (progress != null) progress.set(part);
        }, value -> {
            answer.set(value);
            finished.countDown();
        }, error -> {
            answer.set("エラー:" + error);
            finished.countDown();
        }));
        assertTrue("AI callback timed out", finished.await(45, TimeUnit.SECONDS));
        return answer.get();
    }
}
