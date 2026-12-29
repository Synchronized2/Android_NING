package cloud.pcie.openaiq;

import org.junit.Test;
import static org.junit.Assert.*;
public class VoiceTimingTest {
    @Test public void firstClauseStartsEarly() {
        String s = "这个问题很有趣，我们先从这里开始";
        SpeechController.ChunkResult first = SpeechController.streamChunks(s,true);
        assertEquals("这个问题很有趣，",first.chunks.get(0));
        assertEquals(s, first.chunks.get(0) + first.rest);
        assertTrue(SpeechController.streamChunks(s,false).chunks.isEmpty());
    }
    @Test public void shortReplyAndEmoji() {
        assertTrue(SpeechController.streamChunks("你好。",true).chunks.isEmpty());
        assertEquals("你好。",SpeechController.takeSpeechChunks("你好。",true).chunks.get(0));
        assertEquals("",SpeechController.speechText("🥳"));
        assertEquals(2,SpeechController.prefetch(300));
        assertEquals(3,SpeechController.prefetch(900));
    }
}
