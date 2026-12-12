package dev.muse.plus;

import org.json.JSONArray;
import org.json.JSONObject;

/** Wire format shared by the Android client and local protocol tests. */
final class DeepSeekProtocol {
    static JSONObject request(String model, String system, String payload, String image, boolean stream) throws Exception {
        Object content = payload;
        if (!image.isEmpty()) content = new JSONArray()
                .put(new JSONObject().put("type", "text").put("text", payload))
                .put(new JSONObject().put("type", "image_url").put("image_url",
                        new JSONObject().put("url", "data:image/jpeg;base64," + image)));
        JSONObject body = new JSONObject().put("model", model).put("stream", stream).put("messages",
                new JSONArray().put(new JSONObject().put("role", "system").put("content", system))
                        .put(new JSONObject().put("role", "user").put("content", content)))
                .put("thinking", new JSONObject().put("type", "disabled"));
        body.put("max_tokens", stream ? 1200 : 550);
        if (stream) body.put("stream_options", new JSONObject().put("include_usage", true));
        else body.put("response_format", new JSONObject().put("type", "json_object"));
        return body;
    }

    static String content(JSONObject response, boolean stream) throws Exception {
        JSONArray choices = response.optJSONArray("choices");
        if (choices == null || choices.length() == 0) return "";
        Object content = choices.getJSONObject(0).getJSONObject(stream ? "delta" : "message").opt("content");
        return content instanceof String ? (String) content : "";
    }
}
