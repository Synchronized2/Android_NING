package cloud.pcie.openaiq;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class QwenSpeechTest {
    @Test public void defaultOffAndIndependentOptIn() {
        assertFalse(QwenSpeech.OFF.asr);
        assertFalse(QwenSpeech.OFF.tts);
        QwenSpeech options = new QwenSpeech(true, false, " test ", "unknown", 0, 900, 300);
        assertTrue(options.asr);
        assertFalse(options.tts);
        assertEquals("longanlingxin", options.voice);
        assertEquals(50, options.rate);
        assertEquals(100, options.volume);
        assertEquals(200, options.pitch);
        assertEquals("Bearer test", options.request(true).header("Authorization"));
        assertEquals("token-plan.cn-beijing.maas.aliyuncs.com", options.request(true).url().host());
        assertEquals("/api-ws/v1/realtime", options.request(true).url().encodedPath());
        assertEquals("qwen-audio-3.0-realtime-plus", options.request(true).url().queryParameter("model"));
        assertEquals("/api-ws/v1/inference", options.request(false).url().encodedPath());
    }

    @Test(expected=IllegalArgumentException.class) public void noKeyNoConnection() {
        QwenSpeech.OFF.request(false);
    }

    @Test public void transcriptionOnly() throws Exception {
        JSONObject setup = QwenSpeech.setup();
        assertEquals("session.update", setup.getString("type"));
        JSONObject session = setup.getJSONObject("session");
        assertEquals("pcm", session.getString("input_audio_format"));
        assertTrue(session.has("turn_detection") && session.isNull("turn_detection"));
        assertEquals("fun-asr", session.getJSONObject("input_audio_transcription").getString("model"));
    }

    @Test public void onlyMatchingFinalAfterCommit() throws Exception {
        QwenSpeech.Transcript turn = new QwenSpeech.Transcript();
        JSONObject ack = new JSONObject().put("type", "input_audio_buffer.committed").put("item_id", "a");
        JSONObject result = new JSONObject().put("type", "conversation.item.input_audio_transcription.completed")
                .put("transcript", " 你好 ").put("item_id", "a");
        assertNull(turn.accept(ack));
        assertNull(turn.accept(result));
        turn.finishing = true;
        assertNull(turn.accept(result));
        assertNull(turn.accept(ack));
        assertNull(turn.accept(ack.put("item_id","b")));
        assertNull(turn.accept(result.put("item_id","b")));
        assertEquals("你好", turn.accept(result.put("item_id","a")));
    }

    @Test public void speechSynthesisEvents() throws Exception {
        QwenSpeech speech = new QwenSpeech(false, true, "test", QwenSpeech.MALE, 135, 40, 95);
        JSONObject event = new JSONObject(speech.ttsEvent("abc","run-task",null));
        JSONObject payload = event.getJSONObject("payload");
        assertEquals("qwen-audio-3.0-tts-plus", payload.getString("model"));
        assertEquals("SpeechSynthesizer", payload.getString("function"));
        JSONObject params = payload.getJSONObject("parameters");
        assertEquals("longanlufeng", params.getString("voice"));
        assertEquals("pcm", params.getString("format"));
        assertEquals(24000, params.getInt("sample_rate"));
        assertEquals(1.35,params.getDouble("rate"),0.001);
        assertEquals(0.95,params.getDouble("pitch"),0.001);
        assertEquals(40,params.getInt("volume"));
        JSONObject next = new JSONObject(speech.ttsEvent("abc", "continue-task", "Hello！"));
        assertEquals("Hello！",next.getJSONObject("payload").getJSONObject("input").getString("text"));
        JSONObject end = new JSONObject(speech.ttsEvent("abc", "finish-task", null));
        assertEquals("abc",end.getJSONObject("header").getString("task_id"));
        assertEquals(0,end.getJSONObject("payload").getJSONObject("input").length());
    }
}
