package cloud.pcie.openaiq;

import okhttp3.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class NetworkTest {
    private int read(String text, Network.Scope scope) throws Exception {
        AtomicInteger count = new AtomicInteger();
        ChatStream.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), scope,
                chunk -> { assertTrue(chunk.has("choices")); count.incrementAndGet(); });
        return count.get();
    }

    @Test public void sseAndDone() throws Exception {
        assertEquals(1, read("\ufeff:hi\r\ndata: {\"choices\":[]}\r\n\r\ndata: [DONE]\r\n\r\n", new Network.Scope()));
        assertEquals(0, read("data:[DONE]", new Network.Scope()));
    }
    @Test public void multilineAndFinishReason() throws Exception {
        assertEquals(1, read("data: {\"choices\":\ndata: [{\"finish_reason\":\"stop\"}]}\n\n", new Network.Scope()));
    }
    @Test public void errorsAndDisconnect() {
        for (String text : new String[]{"event:error\ndata: bad\n\n","data:{\"error\":{\"message\":\"bad\"}}\n\n",
                "data:{\"choices\":[]}\n\n", ""})
            assertThrows(IOException.class, () -> read(text, new Network.Scope()));
    }
    @Test public void cancelledStream() {
        Network.Scope scope = new Network.Scope();
        scope.cancel();
        assertThrows(InterruptedIOException.class, () -> read("data:[DONE]", scope));
    }
    @Test public void strictHttpsAndNormalization() throws Exception {
        assertEquals("https://example.org/v1/models", OpenAiClient.buildModelsEndpoint(" https://example.org/v1/chat/completions/// "));
        assertEquals("https://example.org/v1/images/generations", OpenAiClient.buildImagesEndpoint("https://example.org/"));
        for (String url : new String[]{"http://example.org","https://name@example.org","invalid"})
            assertThrows(IOException.class, () -> Network.request(url, ""));
    }
    @Test public void secretsAndClassification() {
        String result = Network.explain(new IOException("123456 Bearer TOKEN sk-xxx"), 500, "123456");
        for (String secret : new String[]{"123456", "TOKEN", "sk-xxx"}) assertFalse(result.contains(secret));
        assertEquals(Network.Failure.TIMEOUT, Network.classify(new SocketTimeoutException(),0,false));
        assertEquals(Network.Failure.AUTHENTICATION, Network.classify(null,403,false));
        assertEquals(Network.Failure.SERVER, Network.classify(null,502,false));
        assertEquals(Network.Failure.OFFLINE, Network.classify(new UnknownHostException(),0,false));
        assertEquals(Network.Failure.CANCELLED, Network.classify(null,0,true));
    }
    @Test public void retryGetOnlyAndCancel() throws Exception {
        for (String type : new String[]{"get","post","stop"}) {
            AtomicInteger calls = new AtomicInteger();
            Network.Scope scope = new Network.Scope();
            OkHttpClient transport = Network.defaults().addInterceptor(chain -> {
                calls.incrementAndGet();
                if ("stop".equals(type)) scope.cancel();
                throw new SocketTimeoutException();
            }).build();
            Request.Builder request = Network.request("https://example.org/", "");
            if ("post".equals(type)) request.post(RequestBody.create("{}", MediaType.get("application/json")));
            assertThrows(InterruptedIOException.class, () -> scope.execute(transport, request.build()));
            assertEquals("get".equals(type) ? 3 : 1, calls.get());
        }
    }
}
