package cloud.pcie.openaiq;

import android.os.Handler;
import android.os.Looper;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import org.json.JSONObject;

/** One VAD utterance. PCM captured during the handshake is drained before commit. */
final class QwenAsr extends WebSocketListener {
    interface Listener {
        void partial(String text);
        void result(String text);
        void error(String reason);
    }

    private final Listener listener;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final QwenSpeech.Transcript transcript = new QwenSpeech.Transcript();
    private final ArrayDeque<String> pending = new ArrayDeque<>();
    private WebSocket socket;
    private boolean configured, ready, stopped, closed;

    QwenAsr(Listener listener) { this.listener = listener; }

    void open(QwenSpeech options) { open(options, QwenSpeech.client()); }

    synchronized void open(QwenSpeech options, WebSocket.Factory factory) {
        if (closed) return;
        try {
            socket = factory.newWebSocket(options.request(true), this);
            timer.postDelayed(() -> fail("Qwen 识别连接超时"), 8000);
        } catch (RuntimeException invalid) {
            fail("请检查 Token Plan Key 格式");
        }
    }

    synchronized void append(short[] frame) {
        if (closed || stopped) return;
        ByteBuffer pcm = ByteBuffer.allocate(frame.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        pcm.asShortBuffer().put(frame);
        String data = ByteString.of(pcm.array()).base64();
        String event = "{\"type\":\"input_audio_buffer.append\",\"audio\":\"" + data + "\"}";
        if (ready) send(event);
        else pending.add(event);
    }

    synchronized void finish() {
        if (closed || stopped) return;
        stopped = true;
        if (ready) commit();
    }

    private void commit() {
        transcript.finishing = true;
        timer.postDelayed(() -> fail("Qwen 识别结果超时"), 30000);
        send("{\"type\":\"input_audio_buffer.commit\"}");
    }

    private void send(String data) {
        if (!closed && !socket.send(data)) fail("Qwen 识别连接已中断");
    }

    @Override public synchronized void onMessage(WebSocket ws, String message) {
        if (closed) return;
        try {
            JSONObject event = new JSONObject(message);
            switch (event.optString("type")) {
                case "session.created":
                    if (!configured) {
                        configured = true;
                        send(QwenSpeech.setup().toString());
                    }
                    break;
                case "session.updated":
                    if (!configured || ready) return;
                    timer.removeCallbacksAndMessages(null);
                    ready = true;
                    while (!closed && !pending.isEmpty()) send(pending.remove());
                    if (stopped && !closed) commit();
                    break;
                case "conversation.item.input_audio_transcription.delta":
                    String partial = event.optString("text","") + event.optString("stash","");
                    if (!partial.trim().isEmpty()) listener.partial(partial);
                    break;
                case "error":
                case "conversation.item.input_audio_transcription.failed":
                    fail("Qwen 转写失败，请检查 Token Plan 权限及额度");
                    break;
                default:
                    String result = transcript.accept(event);
                    if (result == null) return;
                    if (result.isEmpty()) { fail("未识别到语音"); return; }
                    closed = true;
                    timer.removeCallbacksAndMessages(null);
                    socket.close(1000, "done");
                    listener.result(result);
            }
        } catch (Exception e) { fail("Qwen 识别响应异常"); }
    }

    @Override public void onFailure(WebSocket ws, Throwable error, Response response) {
        fail(response == null ? "Qwen 识别网络异常" : "Qwen 识别连接失败 HTTP " + response.code());
    }

    @Override public void onClosing(WebSocket ws, int code, String reason) {
        fail("Qwen 识别连接提前关闭");
    }

    private synchronized void fail(String reason) {
        if (closed) return;
        cancel();
        listener.error(reason);
    }

    synchronized void cancel() {
        if (closed) return;
        closed = true;
        timer.removeCallbacksAndMessages(null);
        pending.clear();
        if (socket != null) socket.cancel();
    }
}
