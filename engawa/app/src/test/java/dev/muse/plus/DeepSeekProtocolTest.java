package dev.muse.plus;

import static org.junit.Assert.*;
import java.net.ServerSocket;
import java.io.BufferedInputStream;
import java.net.InetSocketAddress;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.Test;

public class DeepSeekProtocolTest {
    @Test public void mockServerReceivesStructuredRequestAndReturnsUsage() throws Exception {
        AtomicReference<String> received = new AtomicReference<>();
        ServerSocket server = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
        Thread worker = new Thread(() -> {
            try (var socket = server.accept()) {
                BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
                java.io.ByteArrayOutputStream header = new java.io.ByteArrayOutputStream();
                int state = 0, value;
                while (state < 4 && (value = in.read()) != -1) {
                    header.write(value);
                    state = (state == 0 || state == 2) && value == '\r' ? state + 1
                            : (state == 1 || state == 3) && value == '\n' ? state + 1 : 0;
                }
                String headers = header.toString(StandardCharsets.UTF_8);
                int length = 0;
                for (String line : headers.split("\r\n")) {
                    if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:"))
                        length = Integer.parseInt(line.substring(line.indexOf(':') + 1).strip());
                }
                received.set(new String(in.readNBytes(length), StandardCharsets.UTF_8));
                byte[] reply = "{\"choices\":[{\"message\":{\"content\":\"{\\\"act\\\":\\\"wait\\\",\\\"score\\\":80}\"}}],\"usage\":{\"prompt_tokens\":123,\"completion_tokens\":9}}".getBytes(StandardCharsets.UTF_8);
                var out = socket.getOutputStream();
                out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + reply.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(reply);
                out.flush();
            } catch (Exception error) { throw new RuntimeException(error); }
        });
        worker.start();
        try {
            HttpURLConnection connection = (HttpURLConnection) new URL("http://127.0.0.1:" + server.getLocalPort() + "/chat/completions").openConnection();
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setReadTimeout(5000);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Authorization", "Bearer test-key");
            JSONObject request = DeepSeekProtocol.request("deepseek-flash", "system", "screen", "", false);
            try (var out = connection.getOutputStream()) { out.write(request.toString().getBytes(StandardCharsets.UTF_8)); }
            assertEquals(200, connection.getResponseCode());
            JSONObject response = new JSONObject(new String(connection.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            JSONObject parsed = new JSONObject(DeepSeekProtocol.content(response, false));
            assertEquals("wait", parsed.getString("act"));
            assertArrayEquals(new long[]{123, 9}, UsageBudget.reportedTokens(response));
            JSONObject sent = new JSONObject(received.get());
            assertEquals("deepseek-flash", sent.getString("model"));
            assertEquals("disabled", sent.getJSONObject("thinking").getString("type"));
            assertEquals(550, sent.getInt("max_tokens"));
            assertEquals("json_object", sent.getJSONObject("response_format").getString("type"));
            connection.disconnect();
        } finally { server.close(); worker.join(2000); }
    }
    @Test public void streamingAndImageWireFormat() throws Exception {
        JSONObject request = DeepSeekProtocol.request("deepseek-flash", "system", "payload", "YWJj", true);
        assertTrue(request.getJSONObject("stream_options").getBoolean("include_usage"));
        assertEquals(1200, request.getInt("max_tokens"));
        assertEquals("data:image/jpeg;base64,YWJj", request.getJSONArray("messages").getJSONObject(1)
                .getJSONArray("content").getJSONObject(1).getJSONObject("image_url").getString("url"));
        assertEquals("こんにちは", DeepSeekProtocol.content(new JSONObject("{\"choices\":[{\"delta\":{\"content\":\"こんにちは\"}}]}"), true));
        assertEquals("", DeepSeekProtocol.content(new JSONObject("{\"choices\":[],\"usage\":{}}"), true));
    }
    @Test public void reasoningIsExplicitAndPrivate()throws Exception{
        assertTrue(DeepSeekProtocol.deliberate("chat","じっくり考えて"));
        assertFalse(DeepSeekProtocol.deliberate("observe","じっくり考えて"));
        assertFalse(DeepSeekProtocol.deliberate("chat","おはよう"));
        var req=DeepSeekProtocol.request("deepseek-flash","system","test","",true,true);
        assertEquals("enabled",req.getJSONObject("thinking").getString("type"));
        assertEquals("",DeepSeekProtocol.content(new JSONObject("{\"choices\":[{\"delta\":{\"reasoning_content\":\"secret\"}}]}"),true));
        assertTrue(DeepSeekProtocol.error(402).contains("残高"));
    }
    @Test public void onlyOneValidProposedButton()throws Exception{
        JSONObject req=DeepSeekProtocol.selection("次のページを押して","[\"戻る\",\"次へ\"]");
        assertFalse(req.has("response_format"));
        assertEquals(1,req.getJSONArray("tools").length());
        JSONObject value=new JSONObject("""
            {"choices":[{"finish_reason":"tool_calls","message":{"tool_calls":[
            {"type":"function","function":{"name":"propose_button","arguments":"{\\"index\\":1}"}}]}}]}
            """);
        assertEquals(1,DeepSeekProtocol.selected(value,2));
        assertEquals(-1,DeepSeekProtocol.selected(value,1));
        var calls=value.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getJSONArray("tool_calls");
        var fn=calls.getJSONObject(0).getJSONObject("function");
        fn.put("arguments","{\"index\":1,\"intent\":true}");
        assertEquals(-1,DeepSeekProtocol.selected(value,2));
        fn.put("arguments","{\"index\":1}").put("name","delete");
        assertEquals(-1,DeepSeekProtocol.selected(value,2));
        fn.put("name","propose_button");
        calls.put(calls.getJSONObject(0));
        assertEquals(-1,DeepSeekProtocol.selected(value,2));
    }
    @Test public void cacheDiscountUsesReportedHitsOnly()throws Exception{
        assertEquals(6000L,UsageBudget.peakMicros(new long[]{1000000,0,1000000}));
        assertEquals(1500000L,UsageBudget.peakMicros(new long[]{1000000,1000000}));
        assertArrayEquals(new long[]{7,1,5},UsageBudget.reportedTokens(new JSONObject("{\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":1,\"prompt_cache_hit_tokens\":5}}")));
    }
}
