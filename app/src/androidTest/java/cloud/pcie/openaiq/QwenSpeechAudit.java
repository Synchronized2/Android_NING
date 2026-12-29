package cloud.pcie.openaiq;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.view.View;
import android.widget.Spinner;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.Request;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import org.json.JSONObject;

/** Offline protocol and playback exercise. No settings writes or connections to remote services. */
final class QwenSpeechAudit {
    private final Instrumentation test;
    private final QwenSpeech options = new QwenSpeech(true, true, "fixture", QwenSpeech.MALE, 100, 50, 100);

    QwenSpeechAudit(Instrumentation test) { this.test = test; }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    void run() throws Exception {
        asr();
        pcm(4800);
        pcm(16384);
        settings();
    }

    private void asr() throws Exception {
        Socket socket = new Socket();
        List<String> results = new ArrayList<>();
        QwenAsr client = new QwenAsr(new QwenAsr.Listener() {
            public void partial(String text) { results.add("partial:" + text); }
            public void result(String text) { results.add(text); }
            public void error(String error) { throw new AssertionError(error); }
        });
        client.open(options, socket);
        client.append(new short[] { 1, 256 });
        client.finish();
        check(socket.sent.isEmpty(), "audio leaked before setup");
        socket.event("session.created");
        check(socket.sent.size() == 1, "missing setup");
        socket.event("session.updated");
        check(socket.sent.size() == 3, "missing queued audio or commit");
        check("AQAAAQ==".equals(new JSONObject(socket.sent.get(1)).getString("audio")), "incorrect byte order");
        check(socket.sent.get(2).contains("input_audio_buffer.commit"), "no manual commit");
        client.onMessage(socket, "{\"type\":\"conversation.item.input_audio_transcription.delta\",\"text\":\"你\",\"stash\":\"好\"}");
        client.onMessage(socket, "{\"type\":\"input_audio_buffer.committed\",\"item_id\":\"a\"}");
        String done = "{\"type\":\"conversation.item.input_audio_transcription.completed\",\"item_id\":\"a\",\"transcript\":\"你好。\"}";
        client.onMessage(socket, done);
        client.onMessage(socket, done);
        check(results.toString().equals("[partial:你好, 你好。]"), "unexpected transcript");
        client = new QwenAsr(new QwenAsr.Listener() {
            public void partial(String text) { throw new AssertionError("late partial"); }
            public void result(String text) { throw new AssertionError("late result"); }
            public void error(String text) { throw new AssertionError("late error"); }
        });
        client.open(options, socket);
        client.cancel();
        socket.event("error");
        check(socket.cancelled, "cancel did not reach socket");
    }

    private void pcm(int bytes) throws Exception {
        Socket socket = new Socket();
        CountDownLatch drained = new CountDownLatch(1);
        AtomicReference<String> outcome = new AtomicReference<>("waiting");
        QwenTts tts = new QwenTts(options, "你好", new QwenTts.Listener() {
            public void buffered() { outcome.set("buffered"); }
            public void playing() { outcome.compareAndSet("buffered", "playing"); }
            public void drained() { outcome.compareAndSet("playing", "done"); drained.countDown(); }
            public void failed(String message) { outcome.set(message); drained.countDown(); }
        });
        tts.start(socket);
        tts.onOpen(socket, null);
        socket.task("task-started");
        check(socket.sent.size() == 3 && socket.sent.get(1).contains("你好"), "TTS events");
        tts.onMessage(socket, ByteString.of(new byte[bytes]));
        test.waitForIdleSync();
        if (bytes > 11520) check("buffered".equals(outcome.get()), "waiting for file before playing");
        socket.task("task-finished");
        test.waitForIdleSync();
        check("buffered".equals(outcome.get()), "short audio not flushed");
        tts.play();
        check(drained.await(8, TimeUnit.SECONDS) && "done".equals(outcome.get()), outcome.get());
        tts.cancel();
    }

    private void settings() {
        Activity screen = test.startActivitySync(new Intent(test.getTargetContext(), SettingsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            Spinner asr = screen.findViewById(R.id.asrProvider);
            Spinner tts = screen.findViewById(R.id.ttsProvider);
            Spinner voice = screen.findViewById(R.id.qwenVoice);
            Spinner edge = screen.findViewById(R.id.ttsVoiceSpinner);
            test.waitForIdleSync();
            int saved = edge.getSelectedItemPosition();
            for (int pair : new int[]{0,1,2,3,0}) {
                test.runOnMainSync(() -> {
                    asr.setSelection(pair & 1);
                    tts.setSelection(pair >> 1);
                });
                test.waitForIdleSync();
                test.runOnMainSync(() -> {
                    check(screen.findViewById(R.id.qwenCredentials).isShown() == (pair != 0), "credentials");
                    check(voice.isShown() == (pair >= 2) && edge.isShown() == (pair < 2), "wrong voice controls");
                    check(voice.getCount() == 2 && saved == edge.getSelectedItemPosition(), "lost voice choice");
                    if (pair == 2) voice.setSelection(1);
                });
            }
        } finally { test.runOnMainSync(screen::finish); }
    }

    private static final class Socket implements WebSocket, WebSocket.Factory {
        final List<String> sent = new ArrayList<>();
        WebSocketListener listener;
        Request request;
        boolean cancelled;
        public WebSocket newWebSocket(Request request, WebSocketListener listener) {
            this.request = request;
            this.listener = listener;
            return this;
        }
        void event(String type) { listener.onMessage(this, "{\"type\":\"" + type + "\"}"); }
        void task(String event) { listener.onMessage(this, "{\"header\":{\"event\":\"" + event + "\"}}"); }
        public Request request() { return request; }
        public long queueSize() { return 0; }
        public boolean send(String data) { sent.add(data); return true; }
        public boolean send(ByteString data) { throw new AssertionError("unexpected binary upload"); }
        public boolean close(int code, String reason) { return true; }
        public void cancel() { cancelled = true; }
    }
}
