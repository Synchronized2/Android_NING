package cloud.pcie.openaiq;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class RequestContextTest {
    @Test public void keepsRecentIncludingPicturesAndSummarizesOlder() {
        List<ChatMessage> all = new ArrayList<>();
        for (int i=0; i<80; i++) {
            ChatMessage m = new ChatMessage(i%2==0 ? "user":"assistant","msg"+i);
            if (i%2==0) m.imageUri = "file:///photo";
            all.add(m);
        }
        all.add(new ChatMessage("user","现在的问题"));
        List<ChatMessage> limited = RequestContext.build(all, "中文");
        assertTrue(limited.size()<=25);
        assertTrue(limited.get(0).content.contains("中文"));
        assertTrue(limited.get(0).content.contains("msg55"));
        assertEquals(2,limited.stream().filter(ChatMessage::hasImage).count());
        assertEquals(40,all.stream().filter(ChatMessage::hasImage).count());
        assertEquals("现在的问题",limited.get(limited.size()-1).content);
    }
    @Test public void ignoreErrorsAndKeepLongCurrentQuestion() {
        ChatMessage failed = new ChatMessage("assistant","失败");
        failed.error = true;
        ChatMessage current = new ChatMessage("user","X".repeat(15000));
        assertEquals(Collections.singletonList(current),RequestContext.build(Arrays.asList(failed,current),""));
    }
    @Test public void onlyFallbackForExplicitUnsupportedParameter() {
        assertEquals("", RequestContext.unsupported(400,"bad tools argument"));
        assertEquals("", RequestContext.unsupported(401,"unsupported tools"));
        assertEquals("tools", RequestContext.unsupported(400,"Tools are not supported"));
        assertEquals("stream", RequestContext.unsupported(422,"不支持流式"));
        assertEquals("vision", RequestContext.unsupported(400,"Unsupported image input"));
    }
}
