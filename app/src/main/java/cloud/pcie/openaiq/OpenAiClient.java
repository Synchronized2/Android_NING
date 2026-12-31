package cloud.pcie.openaiq;

import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import okhttp3.*;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;

final class OpenAiClient {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private final Context context;

    OpenAiClient(Context context) {
        this.context = context.getApplicationContext();
    }

    interface Listener {
        void onDelta(String text);
        void onToolCall(ToolCall call);
        void onComplete();
        void onError(String message);
    }

    interface ModelsListener {
        void onSuccess(List<String> models);
        void onError(String message);
    }

    static final class ImageResult {
        final String uri;
        final String mime;
        final String name;

        ImageResult(String uri, String mime, String name) {
            this.uri = uri;
            this.mime = mime;
            this.name = name;
        }
    }

    static final class ToolCall {
        final String name;
        final String arguments;

        ToolCall(String name, String arguments) {
            this.name = name == null ? "" : name;
            this.arguments = arguments == null ? "" : arguments;
        }
    }

    static final class RequestHandle extends Network.Scope {
        int status;
        boolean submitted;
        String requestId;
        Runnable beforeUpload;
    }

    // OkHttp must never replay a billable body, even on an automatic HTTP follow-up.
    private static RequestBody once(RequestHandle handle, RequestBody body) {
        return new RequestBody() {
            @Override public MediaType contentType() { return body.contentType(); }
            @Override public long contentLength() throws IOException { return body.contentLength(); }
            @Override public boolean isOneShot() { return true; }
            @Override public void writeTo(okio.BufferedSink sink) throws IOException {
                handle.check();
                if (handle.beforeUpload != null) handle.beforeUpload.run();
                handle.submitted = true;
                handle.check();
                body.writeTo(sink);
            }
        };
    }

    private Response send(RequestHandle handle, OkHttpClient client, Request request) throws IOException {
        handle.status = 0;
        handle.submitted = false;
        Response response = handle.execute(client, request);
        handle.status = response.code();
        return response;
    }

    RequestHandle stream(
            ExecutorService executor,
            AppSettings settings,
            List<ChatMessage> conversation,
            Listener listener) {
        RequestHandle handle = new RequestHandle();
        executor.execute(() -> execute(handle, settings, conversation, listener));
        return handle;
    }

    RequestHandle listModels(
            ExecutorService executor,
            String baseUrl,
            String apiKey,
            ModelsListener listener) {
        RequestHandle handle = new RequestHandle();
        executor.execute(() -> {
            try {
                List<String> models = performListModels(handle, baseUrl, apiKey);
                if (!handle.isCancelled()) {
                    listener.onSuccess(models);
                }
            } catch (Exception exception) {
                if (!handle.isCancelled()) {
                    listener.onError(Network.explain(exception, handle.status, apiKey));
                }
            }
        });
        return handle;
    }

    ImageResult generateImage(RequestHandle handle, AppSettings settings, String prompt,
                              ChatMessage reference, ImageGenerationOptions options) throws Exception {
        String url = buildImagesEndpoint(settings.imageBaseUrl);
        RequestBody body;
        if (reference != null && reference.hasImage()) {
            Uri uri = Uri.parse(reference.imageUri);
            ImageFileUtils.validate(context, uri);
            if (ImageGenerationOptions.ORIGINAL.equals(options.size)) {
                options = new ImageGenerationOptions(referenceSize(uri), options.quality);
                prompt += "\n保持参考图的原始宽高比和画面方向。";
            }
            url = buildImageEditsEndpoint(settings.imageBaseUrl);
            String boundary = "NING-" + UUID.randomUUID();
            String description = prompt;
            ImageGenerationOptions selected = options;
            body = new RequestBody() {
                @Override public MediaType contentType() {
                    return MediaType.get("multipart/form-data; boundary=" + boundary);
                }
                @Override public void writeTo(okio.BufferedSink sink) throws IOException {
                    try {
                        OutputStream output = sink.outputStream();
                        writeMultipartText(output, boundary, "model", settings.imageModel);
                        writeMultipartText(output, boundary, "prompt", description);
                        writeImageOptions(output, boundary, selected);
                        writeMultipartImage(output, boundary, reference);
                        writeUtf8(output, "--" + boundary + "--\r\n");
                    } catch (Exception error) { throw new IOException(error.getMessage(), error); }
                }
            };
        } else {
            body = RequestBody.create(imagePayload(settings.imageModel, prompt, options).toString(), JSON);
        }
        Request request = Network.request(url, settings.imageApiKey).header("Accept", "application/json")
                .header("Idempotency-Key", handle.requestId).post(once(handle, body)).build();
        try (Response response = send(handle, Network.IMAGE, request)) {
            if (!response.isSuccessful()) throw new ApiException(formatHttpError(response.code(),
                    readLimited(response.body().byteStream(), 16384)));
            return readImageResult(handle, response.body());
        }
    }

    private void execute(
            RequestHandle handle,
            AppSettings settings,
            List<ChatMessage> conversation,
            Listener listener) {
        try {
            ToolAccumulator toolAccumulator = new ToolAccumulator();
            performRequest(
                    handle,
                    settings,
                    conversation,
                    listener,
                    toolAccumulator);
            if (!handle.isCancelled()) {
                for (ToolCall call : toolAccumulator.toCalls()) {
                    listener.onToolCall(call);
                }
                listener.onComplete();
            }
        } catch (Exception exception) {
            if (!handle.isCancelled()) {
                listener.onError(Network.explain(exception, handle.status, settings.activeChatKey()));
            }
        }
    }

    private List<String> performListModels(
            RequestHandle handle,
            String baseUrl,
            String apiKey) throws Exception {
        Request request = Network.request(buildModelsEndpoint(baseUrl), apiKey)
                .header("Accept", "application/json").build();
        try (Response result = send(handle, Network.READ, request)) {
            InputStream input = result.body().byteStream();
            if (!result.isSuccessful()) throw new ApiException(formatHttpError(result.code(), readLimited(input, 16384)));
            JSONObject response = new JSONObject(readStrict(input, 4 * 1024 * 1024, "模型列表过大"));
            JSONArray data = response.optJSONArray("data");
            if (data == null) {
                throw new ApiException("模型列表响应中缺少 data 字段");
            }
            List<String> models = new ArrayList<>();
            for (int index = 0; index < data.length(); index++) {
                JSONObject item = data.optJSONObject(index);
                String id = item == null ? "" : item.optString("id").trim();
                if (!id.isEmpty() && !models.contains(id)) {
                    models.add(id);
                }
            }
            Collections.sort(models, String.CASE_INSENSITIVE_ORDER);
            if (models.isEmpty()) {
                throw new ApiException("节点没有返回可用模型");
            }
            return models;
        }
    }

    // Called on the image worker. Read only metadata, never decode the full bitmap.
    private String referenceSize(Uri uri) {
        android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            android.graphics.BitmapFactory.decodeStream(input, null, bounds);
        } catch (java.io.IOException | RuntimeException ignored) {
            return ImageGenerationOptions.ORIGINAL;
        }
        boolean rotated = false;
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input != null) {
                android.media.ExifInterface exif = new android.media.ExifInterface(input);
                int orientation = exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1);
                rotated = orientation >= 5 && orientation <= 8;
            }
        } catch (java.io.IOException | RuntimeException ignored) {
            // Some formats have readable dimensions but no EXIF support.
        }
        return rotated ? ImageGenerationOptions.referenceSize(bounds.outHeight, bounds.outWidth)
                : ImageGenerationOptions.referenceSize(bounds.outWidth, bounds.outHeight);
    }

    static JSONObject imagePayload(String model, String prompt, ImageGenerationOptions options) throws Exception {
        JSONObject payload = new JSONObject().put("model", model).put("prompt", prompt);
        if (!options.size.isEmpty()) payload.put("size", options.size);
        if (!options.quality.isEmpty()) payload.put("quality", options.quality);
        return payload;
    }

    void writeImageOptions(OutputStream output, String boundary, ImageGenerationOptions options) throws Exception {
        if (!options.size.isEmpty()) writeMultipartText(output, boundary, "size", options.size);
        if (!options.quality.isEmpty()) writeMultipartText(output, boundary, "quality", options.quality);
    }

    private void writeMultipartText(
            OutputStream output,
            String boundary,
            String name,
            String value) throws Exception {
        writeUtf8(output, "--" + boundary + "\r\n");
        writeUtf8(output, "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n");
        writeUtf8(output, value + "\r\n");
    }

    private void writeMultipartImage(
            OutputStream output,
            String boundary,
            ChatMessage referenceImage) throws Exception {
        String mime = referenceImage.imageMime;
        if (mime == null || !mime.startsWith("image/")) {
            mime = "image/jpeg";
        }
        String fileName = sanitizeFileName(referenceImage.imageName);
        writeUtf8(output, "--" + boundary + "\r\n");
        writeUtf8(
                output,
                "Content-Disposition: form-data; name=\"image[]\"; filename=\""
                        + fileName + "\"\r\n");
        writeUtf8(output, "Content-Type: " + mime + "\r\n\r\n");
        Uri uri = Uri.parse(referenceImage.imageUri);
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) {
                throw new ApiException("无法读取所选参考图片");
            }
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) >= 0) {
                total += read;
                if (total > ImageFileUtils.INPUT_LIMIT) {
                    throw new ApiException("参考图片不能超过 10 MB");
                }
                output.write(buffer, 0, read);
            }
        }
        writeUtf8(output, "\r\n");
    }

    private void writeUtf8(OutputStream output, String value) throws Exception {
        output.write(value.getBytes(StandardCharsets.UTF_8));
    }

    private String sanitizeFileName(String value) {
        String name = value == null || value.trim().isEmpty() ? "reference-image" : value.trim();
        return name.replace('"', '_').replace('\\', '_').replace('\r', '_').replace('\n', '_');
    }

    private ImageResult readImageResult(RequestHandle handle, ResponseBody body) throws Exception {
        if (body.contentLength() > ImageResponse.RESPONSE_LIMIT) throw new ApiException("生图响应超过 72 MB 限制");
        File directory = new File(context.getFilesDir(), "generated_images");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new ApiException("无法创建图片保存目录");
        File temp = File.createTempFile("ning-", ".part", directory);
        try {
            try (FileOutputStream output = new FileOutputStream(temp)) {
                String url = ImageResponse.parse(body.byteStream(), output, ImageResponse.IMAGE_LIMIT);
                if (url != null) {
                    Request request = Network.request(url, "").header("Accept", "image/*").build();
                    try (Response result = handle.execute(Network.DOWNLOAD, request)) {
                        if (!result.isSuccessful()) throw new ApiException("下载生成图片失败：HTTP " + result.code());
                        if (result.body().contentLength() > ImageResponse.IMAGE_LIMIT)
                            throw new ApiException("生成图片超过 50 MB 限制");
                        InputStream in = ImageResponse.bounded(result.body().byteStream(), ImageResponse.IMAGE_LIMIT);
                        byte[] buffer = new byte[16384];
                        for (int n; (n = in.read(buffer)) != -1;) {
                            handle.check();
                            output.write(buffer, 0, n);
                        }
                    }
                }
            }
            android.graphics.BitmapFactory.Options info = new android.graphics.BitmapFactory.Options();
            info.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(temp.getPath(), info);
            ImageFileUtils.validateDimensions(info);
            String mime = info.outMimeType;
            String ext;
            if ("image/png".equals(mime)) ext = ".png";
            else if ("image/jpeg".equals(mime)) ext = ".jpg";
            else if ("image/webp".equals(mime)) ext = ".webp";
            else throw new ApiException("节点返回的数据不是 PNG、JPEG 或 WebP 图片");
            File file = new File(directory, "ning-" + handle.requestId + ext);
            handle.check();
            if (!temp.renameTo(file)) throw new IOException("无法保存生成图片");
            return new ImageResult(Uri.fromFile(file).toString(), mime, file.getName());
        } finally {
            if (temp.exists()) temp.delete();
        }
    }

    private void performRequest(
            RequestHandle handle,
            AppSettings settings,
            List<ChatMessage> conversation,
            Listener listener,
            ToolAccumulator toolAccumulator) throws Exception {
        android.content.SharedPreferences cache = context.getSharedPreferences("model_capabilities", 0);
        String key = java.util.UUID.nameUUIDFromBytes((settings.activeChatUrl() + "\n" + settings.activeChatModel())
                .getBytes(StandardCharsets.UTF_8)).toString();
        long now = System.currentTimeMillis();
        boolean includeTools = cache.getLong(key+"tools",0) <= now;
        boolean stream = cache.getLong(key+"stream",0) <= now;
        if (handle.isCancelled()) return;
        RequestBody payload = RequestBody.create(createPayload(settings, conversation, includeTools, stream)
                .toString(), JSON);
        Request request = Network.request(buildEndpoint(settings.activeChatUrl()), settings.activeChatKey())
                .header("Accept", "text/event-stream, application/json").post(once(handle, payload)).build();
        try (Response response = send(handle, Network.CHAT, request)) {
            int status = response.code();
            InputStream input = response.body().byteStream();
            if (!response.isSuccessful()) {
                String errorBody = readLimited(input, 16_384);
                String unsupported = RequestContext.unsupported(status, errorBody);
                if (("tools".equals(unsupported) && includeTools || "stream".equals(unsupported) && stream)
                        && !handle.isCancelled()) {
                    cache.edit().putLong(key + unsupported, now + 86400000L).apply();
                    response.close();
                    performRequest(handle, settings, conversation, listener, toolAccumulator);
                    return;
                }
                if ("vision".equals(unsupported))
                    throw new ApiException("当前模型不支持图片输入，请切换支持视觉的对话模型。");
                throw new ApiException(formatHttpError(status, errorBody));
            }

            if (response.header("Content-Type", "").toLowerCase(Locale.ROOT).contains("text/event-stream")) {
                ChatStream.read(input, handle, chunk -> {
                    String text = extractText(chunk, toolAccumulator);
                    if (!text.isEmpty() && !handle.isCancelled()) listener.onDelta(text);
                });
            } else {
                String text = extractText(new JSONObject(readStrict(input, 4194304, "回复过大")), toolAccumulator);
                if (!text.isEmpty() && !handle.isCancelled()) listener.onDelta(text);
            }
        }
    }

    private JSONObject createPayload(
            AppSettings settings,
            List<ChatMessage> conversation,
            boolean includeTools, boolean stream)
            throws Exception {
        JSONArray messages = new JSONArray();
        if (!settings.systemPrompt.isEmpty()) {
            messages.put(new JSONObject()
                    .put("role", "system")
                    .put("content", settings.systemPrompt));
        }
        messages.put(new JSONObject()
                .put("role", "system")
                .put("content", includeTools
                        ? "你可以使用提供的设备工具、实时天气工具和图片生成工具。只有当前用户明确要求操作本机时才调用设备工具；"
                                + "应用名称必须使用用户说出的名称，不得猜包名。工具结果由客户端展示，不要声称已执行尚未调用的动作。"
                                + "用户询问当前或未来天气时必须调用 get_weather。若用户明确说出城市或地区，将其放入 location；"
                                + "若用户没有提供地点，设置 use_current_location=true，让客户端通过设备定位查询，不要先追问地点。"
                                + "当用户明确要求生成、绘制或创作图片时，必须调用 generate_image，并把完整、可直接生图的描述放进 prompt；"
                                + "普通图片分析、询问生图方法或非图片内容创作不要调用 generate_image。"
                        : "当前模型节点不支持工具。本轮只能正常回答，不能声称已经执行设备操作或生成图片。"));
        String preferences = context.getSharedPreferences("memory", 0).getString("preferences", "");
        for (ChatMessage message : RequestContext.build(conversation, preferences)) {
            if (message.error || (message.content.trim().isEmpty() && !message.hasImage())) {
                continue;
            }
            messages.put(new JSONObject()
                    .put("role", message.role)
                    .put("content", message.hasGeneratedImage()
                            ? message.content
                            : createContent(message)));
        }
        JSONObject payload = new JSONObject()
                .put("model", settings.activeChatModel())
                .put("messages", messages)
                .put("stream", stream);
        if (settings.usesQwenChat()) payload.put("enable_thinking", false);
        if (includeTools) {
            payload.put("tools", createTools()).put("tool_choice", "auto");
        }
        return payload;
    }

    private JSONArray createTools() throws Exception {
        JSONArray tools = new JSONArray();
        tools.put(functionTool(
                "open_app",
                "Open an installed launcher application when the user explicitly asks to open it.",
                new JSONObject().put("app_name", stringProperty("The app display name spoken by the user.")),
                new JSONArray().put("app_name")));
        tools.put(functionTool(
                "set_media_volume",
                "Set Android media volume to an exact percentage.",
                new JSONObject().put("percent", new JSONObject()
                        .put("type", "integer")
                        .put("minimum", 0)
                        .put("maximum", 100)),
                new JSONArray().put("percent")));
        tools.put(functionTool(
                "adjust_media_volume",
                "Raise or lower Android media volume by a small number of steps.",
                new JSONObject()
                        .put("direction", enumProperty("up", "down"))
                        .put("steps", new JSONObject()
                                .put("type", "integer")
                                .put("minimum", 1)
                                .put("maximum", 5)),
                new JSONArray().put("direction").put("steps")));
        tools.put(functionTool(
                "media_control",
                "Control the active Android media session. Use play for an explicit request to play music.",
                new JSONObject().put("action", enumProperty(
                        "play", "pause", "toggle", "next", "previous", "stop")),
                new JSONArray().put("action")));
        tools.put(functionTool(
                "play_music",
                "Open the default installed music app, search for the explicitly named song or artist, and send play. Use only when the user asks to play a specific song, album, or artist.",
                new JSONObject().put("query", stringProperty("The song title, album, or artist explicitly named by the user.")),
                new JSONArray().put("query")));
        tools.put(functionTool(
                "open_system_settings",
                "Open a supported Android settings page. Wi-Fi and Bluetooth switches must be changed by the user there.",
                new JSONObject().put("panel", enumProperty(
                        "settings", "wifi", "bluetooth", "display", "sound",
                        "apps", "accessibility", "battery")),
                new JSONArray().put("panel")));
        tools.put(functionTool(
                "navigate_to_place",
                "Open Baidu Maps with a route when the user explicitly asks to navigate to a destination.",
                new JSONObject().put(
                        "destination",
                        stringProperty("The destination explicitly named by the user.")),
                new JSONArray().put("destination")));
        tools.put(functionTool(
                "get_weather",
                "Get real-time weather and a forecast for an explicit place or the device's current location.",
                new JSONObject()
                        .put("location", stringProperty(
                                "City or region explicitly provided by the user. Omit for current location."))
                        .put("use_current_location", new JSONObject()
                                .put("type", "boolean")
                                .put("description", "True when the user did not name a location."))
                        .put("forecast_days", new JSONObject()
                                .put("type", "integer")
                                .put("minimum", 1)
                                .put("maximum", 7)),
                new JSONArray()));
        tools.put(functionTool(
                "generate_image",
                "Generate an image only when the user explicitly asks to create, draw, or generate one.",
                new JSONObject().put(
                        "prompt",
                        stringProperty("A complete standalone prompt for the image generation model.")),
                new JSONArray().put("prompt")));
        return tools;
    }

    private JSONObject functionTool(
            String name,
            String description,
            JSONObject properties,
            JSONArray required) throws Exception {
        JSONObject parameters = new JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", required)
                .put("additionalProperties", false);
        return new JSONObject()
                .put("type", "function")
                .put("function", new JSONObject()
                        .put("name", name)
                        .put("description", description)
                        .put("parameters", parameters));
    }

    private JSONObject stringProperty(String description) throws Exception {
        return new JSONObject().put("type", "string").put("description", description);
    }

    private JSONObject enumProperty(String... values) throws Exception {
        JSONArray choices = new JSONArray();
        for (String value : values) {
            choices.put(value);
        }
        return new JSONObject().put("type", "string").put("enum", choices);
    }

    private Object createContent(ChatMessage message) throws Exception {
        if (!message.hasImage()) {
            return message.content;
        }
        JSONArray parts = new JSONArray();
        if (!message.content.trim().isEmpty()) {
            parts.put(new JSONObject()
                    .put("type", "text")
                    .put("text", message.content));
        }
        parts.put(new JSONObject()
                .put("type", "image_url")
                .put("image_url", new JSONObject()
                        .put("url", readImageDataUrl(message))
                        .put("detail", "auto")));
        return parts;
    }

    private String readImageDataUrl(ChatMessage message) throws Exception {
        return ImageFileUtils.vision(context, Uri.parse(message.imageUri));
    }

    private String extractText(JSONObject response, ToolAccumulator toolAccumulator) {
        JSONObject error = response.optJSONObject("error");
        if (error != null) {
            String message = error.optString("message", "模型节点返回错误");
            throw new ApiException(message);
        }

        JSONArray choices = response.optJSONArray("choices");
        if (choices == null || choices.length() == 0) {
            return "";
        }
        JSONObject choice = choices.optJSONObject(0);
        if (choice == null) {
            return "";
        }
        JSONObject delta = choice.optJSONObject("delta");
        if (delta != null) {
            toolAccumulator.accept(delta.optJSONArray("tool_calls"));
            return contentToText(delta.opt("content"));
        }
        JSONObject message = choice.optJSONObject("message");
        if (message == null) {
            return "";
        }
        toolAccumulator.accept(message.optJSONArray("tool_calls"));
        return contentToText(message.opt("content"));
    }

    private String contentToText(Object content) {
        if (content instanceof String) {
            return (String) content;
        }
        if (content instanceof JSONArray) {
            StringBuilder combined = new StringBuilder();
            JSONArray parts = (JSONArray) content;
            for (int index = 0; index < parts.length(); index++) {
                JSONObject part = parts.optJSONObject(index);
                if (part != null && "text".equals(part.optString("type"))) {
                    combined.append(part.optString("text"));
                }
            }
            return combined.toString();
        }
        return "";
    }

    static String buildEndpoint(String baseUrl) {
        return buildApiEndpoint(baseUrl, "chat/completions");
    }

    static String buildModelsEndpoint(String baseUrl) {
        return buildApiEndpoint(baseUrl, "models");
    }

    static String buildImagesEndpoint(String baseUrl) {
        return buildApiEndpoint(baseUrl, "images/generations");
    }

    static String buildImageEditsEndpoint(String baseUrl) {
        return buildApiEndpoint(baseUrl, "images/edits");
    }

    private static String buildApiEndpoint(String baseUrl, String resource) {
        String normalized = baseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        String[] knownResources = {
                "/chat/completions", "/images/generations", "/images/edits", "/models"};
        for (String known : knownResources) {
            if (normalized.endsWith(known)) {
                normalized = normalized.substring(0, normalized.length() - known.length());
                break;
            }
        }
        try {
            URI uri = URI.create(normalized);
            String path = uri.getPath();
            if (path == null || path.isEmpty() || "/".equals(path)) {
                return normalized + "/v1/" + resource;
            }
        } catch (IllegalArgumentException ignored) {
            // Settings validation presents a clearer URL error before this path is reached.
        }
        return normalized + "/" + resource;
    }

    private String formatHttpError(int status, String body) {
        try {
            JSONObject json = new JSONObject(body);
            JSONObject error = json.optJSONObject("error");
            if (error != null) {
                String message = error.optString("message");
                if (!message.isEmpty()) {
                    return "HTTP " + status + "：" + message;
                }
            }
        } catch (Exception ignored) {
            // Fall through to a bounded plain-text error.
        }
        String compact = body == null ? "" : body.replaceAll("\\s+", " ").trim();
        if (compact.length() > 240) {
            compact = compact.substring(0, 240) + "...";
        }
        return compact.isEmpty() ? "HTTP " + status : "HTTP " + status + "：" + compact;
    }

    private String readStrict(InputStream input, int limit, String tooLargeMessage) throws Exception {
        return new String(readStrictBytes(input, limit, tooLargeMessage), StandardCharsets.UTF_8);
    }

    private byte[] readStrictBytes(InputStream input, int limit, String tooLargeMessage) throws Exception {
        if (input == null) {
            return new byte[0];
        }
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = stream.read(buffer)) >= 0) {
                total += read;
                if (total > limit) {
                    throw new ApiException(tooLargeMessage);
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private String readLimited(InputStream input, int limit) throws Exception {
        if (input == null) {
            return "";
        }
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int total = 0;
            int read;
            while (total < limit && (read = stream.read(buffer, 0, Math.min(buffer.length, limit - total))) >= 0) {
                output.write(buffer, 0, read);
                total += read;
            }
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static final class ApiException extends RuntimeException {
        ApiException(String message) {
            super(message);
        }
    }

    private static final class ToolAccumulator {
        private final Map<Integer, ToolBuilder> builders = new TreeMap<>();

        void accept(JSONArray toolCalls) {
            if (toolCalls == null) {
                return;
            }
            for (int arrayIndex = 0; arrayIndex < toolCalls.length(); arrayIndex++) {
                JSONObject item = toolCalls.optJSONObject(arrayIndex);
                if (item == null) {
                    continue;
                }
                int index = item.optInt("index", arrayIndex);
                ToolBuilder builder = builders.computeIfAbsent(index, ignored -> new ToolBuilder());
                JSONObject function = item.optJSONObject("function");
                if (function == null) {
                    continue;
                }
                String name = function.optString("name");
                if (!name.isEmpty()) {
                    builder.name = name;
                }
                String arguments = function.optString("arguments");
                if (!arguments.isEmpty()) {
                    builder.arguments.append(arguments);
                }
            }
        }

        List<ToolCall> toCalls() {
            List<ToolCall> calls = new java.util.ArrayList<>();
            for (ToolBuilder builder : builders.values()) {
                if (!builder.name.isEmpty()) {
                    calls.add(new ToolCall(builder.name, builder.arguments.toString()));
                }
            }
            return calls;
        }
    }

    private static final class ToolBuilder {
        String name = "";
        final StringBuilder arguments = new StringBuilder();
    }
}
