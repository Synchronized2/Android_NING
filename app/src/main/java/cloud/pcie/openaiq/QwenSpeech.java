package cloud.pcie.openaiq;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;

/** Token Plan only. Neither the key nor the hosts are shared with chat/image requests. */
final class QwenSpeech {
    static final String HOST = "wss://token-plan.cn-beijing.maas.aliyuncs.com/api-ws/v1/";
    static final String ASR = "qwen-audio-3.0-realtime-plus";
    static final String TTS = "qwen-audio-3.0-tts-plus";
    static final String FEMALE = "longanlingxin", MALE = "longanlufeng";
    static final QwenSpeech OFF = new QwenSpeech(false, false, "", FEMALE, 100, 50, 100);
    final boolean asr, tts;
    final String key, voice;
    final int rate, volume, pitch;

    QwenSpeech(boolean asr, boolean tts, String key, String voice, int rate, int volume, int pitch) {
        this.asr = asr;
        this.tts = tts;
        this.key = key.trim();
        this.voice = MALE.equals(voice) ? MALE : FEMALE;
        this.rate = Math.min(200, Math.max(50, rate));
        this.volume = Math.min(100, Math.max(0, volume));
        this.pitch = Math.min(200, Math.max(50, pitch));
    }

    private static final class Network {
        static final OkHttpClient CLIENT = new OkHttpClient.Builder()
                .followRedirects(false).retryOnConnectionFailure(false)
                .connectTimeout(8, TimeUnit.SECONDS).pingInterval(15, TimeUnit.SECONDS).build();
    }

    static OkHttpClient client() { return Network.CLIENT; }

    Request request(boolean recognition) {
        if (key.isEmpty()) throw new IllegalArgumentException("请在语音设置中填写 Token Plan Key");
        return new Request.Builder().url(HOST + (recognition ? "realtime?model=" + ASR : "inference"))
                .header("Authorization", "Bearer " + key).build();
    }

    static JSONObject setup() throws JSONException {
        // Manual turn detection. We never send response.create or ask this session to answer.
        JSONObject session = new JSONObject()
                .put("modalities", new JSONArray().put("text").put("audio"))
                .put("voice", FEMALE).put("input_audio_format", "pcm").put("output_audio_format", "pcm")
                .put("input_audio_transcription", new JSONObject().put("model", "fun-asr"))
                .put("turn_detection", JSONObject.NULL);
        return new JSONObject().put("type", "session.update").put("session", session);
    }

    static final class Transcript {
        private String committed = "";
        boolean finishing;
        String accept(JSONObject event) {
            String id = event.optString("item_id");
            if (!finishing || id.isEmpty()) return null;
            if ("input_audio_buffer.committed".equals(event.optString("type")) && committed.isEmpty()) {
                committed = id;
            }
            if (committed.equals(id) && "conversation.item.input_audio_transcription.completed"
                    .equals(event.optString("type"))) return event.optString("transcript", "").trim();
            return null;
        }
    }

    String ttsEvent(String id, String action, String text) throws JSONException {
        JSONObject header = new JSONObject().put("action", action).put("task_id", id).put("streaming","duplex");
        JSONObject input = new JSONObject();
        JSONObject payload = new JSONObject().put("input", input);
        if ("run-task".equals(action)) {
            JSONObject params = new JSONObject().put("text_type", "PlainText").put("voice", voice)
                    .put("format", "pcm").put("sample_rate", 24000).put("volume", volume)
                    .put("rate", rate / 100.0).put("pitch", pitch / 100.0).put("word_timestamp_enabled", false);
            payload.put("task_group", "audio").put("task","tts").put("function","SpeechSynthesizer")
                    .put("model", TTS).put("parameters", params);
        } else if ("continue-task".equals(action)) {
            input.put("text", text);
        }
        return new JSONObject().put("header", header).put("payload", payload).toString();
    }
}
