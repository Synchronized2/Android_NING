package cloud.pcie.openaiq;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import org.json.JSONObject;

/** One short speech segment. Synthesis can run ahead of playback; only the head segment plays. */
final class QwenTts extends WebSocketListener {
    interface Listener {
        void buffered();
        void playing();
        void drained();
        void failed(String message);
    }

    private static final int RATE = 24000;
    private static final int PREROLL_BYTES = RATE * 2 * 240 / 1000;
    private static final byte[] END = new byte[0];
    private final LinkedBlockingQueue<byte[]> frames = new LinkedBlockingQueue<>();
    private final String taskId = UUID.randomUUID().toString();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> fail("Qwen 语音合成超时");
    private final Listener listener;
    private final QwenSpeech options;
    private final String text;
    private WebSocket socket;
    private volatile boolean cancelled;
    private boolean started, finished, buffered;
    private int total;
    private Thread playback;

    QwenTts(QwenSpeech options, String text, Listener listener) {
        this.options = options;
        this.text = text;
        this.listener = listener;
    }

    void start() { start(QwenSpeech.client()); }

    synchronized void start(WebSocket.Factory factory) {
        try {
            main.postDelayed(timeout, 12000);
            socket = factory.newWebSocket(options.request(false), this);
        } catch (RuntimeException invalid) {
            fail("请检查 Token Plan Key 格式");
        }
    }

    @Override public synchronized void onOpen(WebSocket ws, Response response) {
        if (cancelled) return;
        send("run-task", null);
    }

    private void send(String action, String content) {
        if (cancelled) return;
        try {
            if (!socket.send(options.ttsEvent(taskId, action, content))) fail("Qwen 合成请求发送失败");
        } catch (Exception e) { fail("Qwen 合成参数异常"); }
    }

    @Override public synchronized void onMessage(WebSocket ws, String data) {
        if (cancelled || finished) return;
        try {
            JSONObject header = new JSONObject(data).getJSONObject("header");
            if (!taskId.equals(header.optString("task_id", taskId))) return;
            switch (header.optString("event")) {
                case "task-started":
                    if (started) return;
                    started = true;
                    send("continue-task", text);
                    send("finish-task", null);
                    break;
                case "task-finished":
                    if (total == 0) { fail("Qwen 未返回音频"); return; }
                    finished = true;
                    main.removeCallbacks(timeout);
                    frames.offer(END);
                    notifyBuffered();
                    ws.close(1000, "done");
                    break;
                case "task-failed":
                    fail("Qwen 合成失败，请检查套餐权限、额度和音色");
                    break;
            }
        } catch (Exception e) { fail("Qwen 合成响应异常"); }
    }

    @Override public synchronized void onMessage(WebSocket ws, ByteString bytes) {
        if (cancelled || finished || bytes.size() == 0) return;
        if (!started || bytes.size() % 2 != 0 || bytes.size() > RATE * 2 * 90 - total) {
            fail("Qwen 音频格式或长度异常");
            return;
        }
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, 20000);
        total += bytes.size();
        frames.offer(bytes.toByteArray());
        if (total >= PREROLL_BYTES) notifyBuffered();
    }

    private void notifyBuffered() {
        if (buffered) return;
        buffered = true;
        main.post(() -> { if (!cancelled) listener.buffered(); });
    }

    @Override public synchronized void onFailure(WebSocket ws, Throwable t, Response response) {
        if (!finished) fail(response == null ? "Qwen 合成连接失败" : "Qwen 合成连接失败 HTTP " + response.code());
    }

    @Override public synchronized void onClosing(WebSocket ws, int code, String reason) {
        if (!finished) fail("Qwen 合成连接提前关闭");
    }

    synchronized void play() {
        if (cancelled || playback != null) return;
        playback = new Thread(this::writeAudio, "ning-qwen-playback");
        playback.start();
    }

    private void writeAudio() {
        AudioTrack track = null;
        try {
            int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) throw new IllegalStateException();
            int buffer = Math.max(min, PREROLL_BYTES);
            track = new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(buffer).build();
            int written = 0;
            if (cancelled) return;
            track.play();
            while (!cancelled) {
                byte[] data = frames.take();
                if (data == END) break;
                int offset = 0;
                while (!cancelled && offset < data.length) {
                    int count = track.write(data, offset, Math.min(1920, data.length - offset), AudioTrack.WRITE_BLOCKING);
                    if (count <= 0) throw new IllegalStateException();
                    if (written == 0) main.post(() -> { if (!cancelled) listener.playing(); });
                    written += count;
                    offset += count;
                }
            }
            // A short reply may not fill AudioTrack's startup threshold.
            if (!cancelled && written < buffer) track.write(new byte[buffer - written], 0, buffer - written);
            long deadline = SystemClock.elapsedRealtime() + 3000;
            while (!cancelled && track.getPlaybackHeadPosition() < written / 2) {
                if (SystemClock.elapsedRealtime() > deadline) throw new IllegalStateException();
                Thread.sleep(10);
            }
            main.post(() -> { if (!cancelled) listener.drained(); });
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException error) {
            fail("Qwen 音频播放失败");
        } finally {
            if (track != null) {
                try { track.pause(); track.flush(); } catch (IllegalStateException ignored) { }
                track.release();
            }
        }
    }

    private synchronized void fail(String reason) {
        if (cancelled) return;
        cancel();
        main.post(() -> listener.failed(reason));
    }

    synchronized void cancel() {
        if (cancelled) return;
        cancelled = true;
        main.removeCallbacksAndMessages(null);
        if (socket != null && !finished) socket.cancel();
        if (playback != null) playback.interrupt();
        frames.clear();
    }
}
