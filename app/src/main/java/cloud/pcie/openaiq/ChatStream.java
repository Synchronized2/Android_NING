package cloud.pcie.openaiq;

import java.io.IOException;
import java.io.InputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import okio.BufferedSource;
import okio.Okio;

final class ChatStream {
    interface Receiver { void chunk(JSONObject object) throws Exception; }

    static void read(InputStream input, Network.Scope scope, Receiver receiver) throws Exception {
        StringBuilder data = new StringBuilder();
        String event = "";
        int total = 0;
        try (BufferedSource source = Okio.buffer(Okio.source(input))) {
            while (true) {
                scope.check();
                boolean eof = source.exhausted();
                String line = "";
                if (!eof) {
                    long length = source.indexOf((byte) '\n', 0, 1024 * 1024 + 1L);
                    if (length < 0 && source.getBuffer().size() > 1024 * 1024)
                        throw new IOException("流式回复单行过长");
                    line = source.readUtf8Line();
                    if (line == null) break;
                    if (total == 0 && line.startsWith("\ufeff")) line = line.substring(1);
                    total += line.length();
                    if (total > 4 * 1024 * 1024) throw new IOException("流式回复过长");
                }
                if (line.isEmpty()) {
                    String raw = data.toString().trim();
                    if ("error".equals(event)) throw new IOException("模型节点返回错误：" + raw);
                    if ("[DONE]".equals(raw)) return;
                    if (!raw.isEmpty()) {
                        JSONObject chunk = new JSONObject(raw);
                        JSONObject error = chunk.optJSONObject("error");
                        if (error != null) throw new IOException(error.optString("message", "模型节点返回错误"));
                        JSONArray choices = chunk.optJSONArray("choices");
                        JSONObject first = choices == null ? null : choices.optJSONObject(0);
                        boolean finished = first != null && !first.isNull("finish_reason")
                                && !first.optString("finish_reason").isEmpty();
                        scope.check();
                        receiver.chunk(chunk);
                        if (finished) return;
                    }
                    if (eof) break;
                    data.setLength(0);
                    event = "";
                } else if (line.startsWith("data:") || line.equals("data")) {
                    if (data.length() != 0) data.append('\n');
                    data.append(line.substring(line.startsWith("data: ") ? 6 : Math.min(line.length(), 5)));
                } else if (line.startsWith("event:")) event = line.substring(6).trim();
            }
        }
        throw new IOException("流式回复中断，可重试本轮对话");
    }
}
